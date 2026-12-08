"""Prove the Hub water preview's 5023 wire forms with two private Fabric 26.3 boots.

Creates its own flat world, never opens an existing world, and emits only the
water planner's cold witness, not a GameTest, registry, or migration approval.
"""

import argparse
from collections import Counter
from contextlib import contextmanager
from io import BytesIO
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
import time
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import plan_hub_material_water as plan
from inventory_hub_materials import raw_form
from migration_codec import Region, compound, encode_nbt, string
from plan_hub_material_static import stable_json
from prove_hub16_save import (COMMAND_ERRORS, HOST, JAVA, MINECRAFT, OVERWORLD, TEMPLATE, Console,
                              absolute, check_path, coords, free_port, place, sha256, stage, zip_entry)
from scan_hub_physical import artifact, members


VERSION = '1.7.0'
WORLD = 'arcana-hub17-water-fixture'
PORT = 25573
CHUNK = (256, 256)  # Far from spawn; no persistent ticket may load it before tick freeze.
X, Z = (c * 16 for c in CHUNK)
SLOT = (CHUNK[0] % 32) + 32 * (CHUNK[1] % 32)
REGION_PATH = Path(f'dimensions/minecraft/overworld/region/r.{CHUNK[0] // 32}.{CHUNK[1] // 32}.mca')
EXPLICIT, SCALAR, WRAPPED = plan.WIRES
FIXTURES = {(X + 2 + 3 * (level % 4), 80, Z + 2 + 3 * (level // 4)): (level, EXPLICIT)
            for level in range(16)} | {(X + 2, 96, Z + 2): (0, SCALAR), (X + 2, 112, Z + 2): (0, WRAPPED)}
NEIGHBORS = {(X + 3, 80, Z + 2): 'minecraft:glass', (X + 3, 96, Z + 2): 'minecraft:glass',
             (X + 3, 112, Z + 2): 'minecraft:oak_slab[type=bottom,waterlogged=true]'}
SENTINEL = (X + 13, 120, Z + 13)
REWRITTEN = 'minecraft:gold_block'
MARKER, _ = plan.LOGS['cold_reopen']


def state(block, level):
    return f'{block}[level={level}]'


def wire_form(block, level, wire):
    if wire == EXPLICIT:
        return ('compound', 'id', block, 'properties', (('level', str(level)),))
    if level != 0 or wire not in (SCALAR, WRAPPED):
        raise ValueError('unexpected compact water wire or non-default compact level')
    return ('string' if wire == SCALAR else 'wrapped_string', block)


def wire_tag(block, level, wire):
    form = wire_form(block, level, wire)
    if form[0] == 'compound':
        return compound({b'id': string(block), b'properties': compound({b'level': string(str(level))})})
    return string(block) if form[0] == 'string' else compound({b'': string(block)})


def read_region(path):
    plan.independent(check_path(path))
    region = Region(path)
    row = region.chunks.get(SLOT)
    if region.errors or row is None or row.position != CHUNK or row.external:
        raise ValueError('missing or invalid inline fixture chunk')
    return region, row.payload(path)


def fixture_chunk(payload):
    chunk = plan.decode_chunk(payload, CHUNK)
    if (chunk.version != plan.CURRENT or chunk.status not in ('full', 'minecraft:full')
            or encode_nbt(chunk.root) != payload):
        raise ValueError('fixture is not a lossless 5023 full native chunk')
    return chunk


def cell(chunk, pos):
    x, y, z = pos
    section = chunk.sections.get(y // 16)
    if section is None or not plan.current_wire(chunk, section, CHUNK):
        raise ValueError(f'fixture cell {pos} lacks modern section fields')
    index = (y % 16) * 256 + (z % 16) * 16 + x % 16
    slot = plan.index_at(section.packed, len(section.states), section.padded, index)
    return section, slot, section.states[slot]


def observe(payload, block, *, check_wires=False, sentinel='minecraft:air'):
    chunk = fixture_chunk(payload)
    water, wires, neighbors, ticks = {}, {}, {}, Counter()
    for pos, (level, wire) in FIXTURES.items():
        section, slot, raw = cell(chunk, pos)
        observed = state(raw, 0) if raw == block else raw
        if observed != state(block, level):
            raise ValueError(f'wrong persisted water ID/level at {pos}: {raw!r}')
        water[pos] = observed
        if check_wires:
            form = raw_form(plan.palette_items(section.tag)[slot], raw)
            if form != wire_form(block, level, wire):
                raise ValueError(f'wrong persisted {wire} at {pos}: {form!r}')
            wires[pos] = wire
    for pos, expected in NEIGHBORS.items():
        _, _, observed = cell(chunk, pos)
        if observed != expected:
            raise ValueError(f'wrong persisted vanilla neighbor at {pos}: {observed!r}')
        neighbors[pos] = observed
    if cell(chunk, SENTINEL)[2] != sentinel:
        raise ValueError(f'wrong persisted save sentinel (expected {sentinel})')
    for row in members(chunk.fields.get(b'fluid_ticks'), 10):
        fields = row.data
        fields_of_interest = (fields.get(b'x'), fields.get(b'y'), fields.get(b'z'), fields.get(b'i'))
        if tuple(tag.kind if tag is not None else None for tag in fields_of_interest) != (3, 3, 3, 8):
            raise ValueError('malformed persisted fluid tick')
        x, y, z, ident = (tag.value() for tag in fields_of_interest)
        if (x // 16, z // 16) != CHUNK or ident not in plan.NATIVE_WATER_TICKS:
            raise ValueError(f'unexpected persisted fluid tick: {(x, y, z)} {ident!r}')
        ticks[((x, y, z), ident)] += 1
    for pos, (level, _) in FIXTURES.items():
        expected = 'minecraft:water' if level == 0 else 'minecraft:flowing_water'
        if ticks[(pos, expected)] != 1 or any(ticks[(pos, other)] for other in plan.NATIVE_WATER_TICKS - {expected}):
            raise ValueError(f'expected exactly one native {expected} tick at {pos}')
    return water, wires, neighbors, ticks


def encode_source_wires(payload):
    # Change only the raw representation, not the occupied cells or tick list.
    # The native writer is allowed to canonicalize these forms on the next save.
    chunk = fixture_chunk(payload)
    layouts = {}
    for pos, (level, wire) in FIXTURES.items():
        section, slot, _ = cell(chunk, pos)
        y = pos[1] // 16
        expected_wire, slots = layouts.setdefault(y, (wire, {}))
        if expected_wire != wire or slots.setdefault(slot, level) != level:
            raise ValueError('inconsistent fixture section or palette indices')
    for y, (wire, slots) in layouts.items():
        section = chunk.sections[y]
        palette = section.tag.data[b'block_states'].data[b'palette']
        rows = []
        for index, (raw, tag) in enumerate(zip(section.states, plan.palette_items(section.tag), strict=True)):
            if index in slots:
                rows.append(wire_tag(plan.SOURCE, slots[index], wire))
            elif wire == SCALAR:
                if '[' in raw:
                    raise ValueError('scalar fixture contains a non-default neighbor')
                rows.append(string(raw))
            else:
                rows.append(compound({b'': tag}) if tag.kind == 8 else tag)
        palette.data = (8 if wire == SCALAR else 10, rows)
    return encode_nbt(chunk.root)


def prepare_conversion(payload):
    source, _, neighbors, ticks = observe(payload, plan.SOURCE)
    encoded = encode_source_wires(payload)
    wire_source, wires, wire_neighbors, wire_ticks = observe(encoded, plan.SOURCE, check_wires=True)
    if (source, neighbors, ticks) != (wire_source, wire_neighbors, wire_ticks):
        raise ValueError('wire setup changed the original native fixture observations')
    outcomes = {raw: dict(observed=0, planned=0, retained=Counter()) for raw in plan.RAW_LEVELS}
    updated, counts, native_ticks = plan.transform(encoded, CHUNK, False, Counter(), outcomes)
    expected = Counter(plan.SOURCE if wire != EXPLICIT else state(plan.SOURCE, level)
                       for level, wire in FIXTURES.values())
    if updated is None or counts != expected or native_ticks != len(FIXTURES):
        raise ValueError('preview transformation did not convert precisely the native fixture cells and retain their ticks')
    _, target_wires, target_neighbors, target_ticks = observe(updated, plan.TARGET, check_wires=True)
    if (wires, neighbors, ticks) != (target_wires, target_neighbors, target_ticks):
        raise ValueError('preview transformation changed the wire forms, neighbor IDs or native tick identities')
    return updated, source, wires, neighbors, ticks


def local_loader(work):
    # Start the already installed loader directly; the installer would fall back to downloads.
    config = zip_entry(work / 'fabric-server-launch.jar', 'install.properties').decode('ascii')
    loaders = re.findall(r'^fabric-loader-version=([0-9.]+)\r?$', config, re.M)
    if len(loaders) != 1:
        raise ValueError('missing exact local Fabric loader version')
    relative = Path(f'.fabric/server/fabric-loader-server-{loaders[0]}-minecraft-{MINECRAFT}.jar')
    loader = check_path(work / relative)
    manifest = zip_entry(loader, 'META-INF/MANIFEST.MF').decode('ascii').replace('\r\n', '\n').replace('\n ', '')
    if re.findall(r'^Main-Class: (.*)$', manifest, re.M) != ['net.fabricmc.loader.impl.launch.server.FabricServerLauncher']:
        raise ValueError('unexpected cached Fabric loader entrypoint')
    class_paths = re.findall(r'^Class-Path: (.*)$', manifest, re.M)
    if len(class_paths) != 1 or not class_paths[0].split():
        raise ValueError('missing local Fabric loader classpath')
    for entry in class_paths[0].split():
        tail = entry.removeprefix('../../libraries/')
        if (tail == entry or '..' in tail.split('/') or
                re.fullmatch(r'[A-Za-z0-9_+.-]+(?:/[A-Za-z0-9_+.-]+)*\.jar', tail) is None):
            raise ValueError('unsafe or non-local cached Fabric loader dependency')
        check_path(work / 'libraries' / tail)
    game = check_path(work / f'.fabric/server/{MINECRAFT}-server.jar')
    version = plan.decode_json(zip_entry(game, 'version.json'))
    if (version.get('id'), version.get('world_version')) != (MINECRAFT, plan.CURRENT):
        raise ValueError('cached Fabric game JAR is not 26.3 / 5023')
    return relative, game


class WaterConsole(Console):
    def is_fatal(self, line):
        # JNA reports this Windows metrics lookup during SystemReport startup.
        if re.fullmatch(r'\[\d\d:\d\d:\d\d\] \[main/ERROR\]: Unable to locate English counter names in registry '
                        r'Perflib 009\. Counters may need to be rebuilt:', line):
            return False
        return super().is_fatal(line)

    def record(self, line):
        # The planner uses splitlines(); indent every logical line, not just stdout's lines.
        for fragment in line.splitlines() or ['']:
            super().record('    ' + fragment)


@contextmanager
def boot(work, java, launcher, game, log, phase, *, arcana_version=VERSION):
    free_port(PORT)
    log.write(f'=== {phase} / {HOST}:{PORT} ===\n')
    console = WaterConsole(work, java, log, launcher=launcher, java_args=(
        f'-Dfabric.gameJarPath={game}', '-Djava.net.useSystemProxies=false',
        '-Dminecraft.api.discovery.host=http://127.0.0.1:1', '-Doshi.util.wmi.timeout=3500'))
    try:
        console.expect(lambda line: f'Loading Minecraft {MINECRAFT} with Fabric Loader ' in line, 'Fabric 26.3', 90)
        console.expect(lambda line: line.strip() == f'- arcana {arcana_version}', 'pinned Arcana release listed', 90)
        console.expect(lambda line: line.endswith(f'Starting Minecraft server on {HOST}:{PORT}'), 'loopback binding', 150)
        console.expect(lambda line: line.endswith(f'Preparing level "{WORLD}"'), 'private fixture world', 45)
        console.expect(lambda line: line.endswith('For help, type "help"'), 'server ready', 150)
        require(console, 'tick freeze', 'The game is frozen')
        require(console, f'{OVERWORLD}execute unless loaded {X} 80 {Z}', 'Test passed')
        require(console, f'{OVERWORLD}forceload add {X} {Z}', 'to be force loaded', ('No chunks were marked',))
        deadline = time.monotonic() + 75
        while not console.feedback(f'{OVERWORLD}execute if loaded {X} 80 {Z}', 'Test passed', COMMAND_ERRORS):
            if time.monotonic() >= deadline:
                raise RuntimeError('Private fixture chunk never loaded')
            time.sleep(.2)
        yield console
        require(console, 'save-all flush', 'Saved the game', ('Unable to save the game',), timeout=90)
        require(console, f'{OVERWORLD}forceload remove {X} {Z}', 'for force loading', ('No chunks were removed',))
        console.stop()
    finally:
        console.close()


def require(console, command, success, failures=(), timeout=15):
    if not console.feedback(command, success, (*COMMAND_ERRORS, *failures), timeout=timeout):
        raise RuntimeError(f'Command failed: {command}')


def verify_runtime(console, block):
    states = {pos: state(block, level) for pos, (level, _) in FIXTURES.items()} | NEIGHBORS
    for pos, expected in states.items():
        require(console, f'{OVERWORLD}execute if block {coords(pos)} {expected}', 'Test passed')


def exercise(work, java, staged, expected_sha, log, *, arcana_version=VERSION):
    world = work / WORLD
    if os.path.lexists(world):
        raise ValueError('private fixture world already exists')
    launcher, game = local_loader(work)
    if sha256(staged) != expected_sha:
        raise ValueError('installed release changed before the initial boot')
    log.write(f'Staged Arcana JAR SHA-256: {expected_sha}\n')
    with boot(work, java, launcher, game, log, 'native placement and save', arcana_version=arcana_version) as console:
        for pos, neighbor in NEIGHBORS.items():
            place(console, pos, neighbor)
        for pos, (level, _) in FIXTURES.items():
            # Normal placement calls native liquid onPlace and queues native fluid ticks.
            require(console, f'{OVERWORLD}setblock {coords(pos)} {state(plan.SOURCE, level)}',
                    'Changed the block at ' + ', '.join(map(str, pos)))
        verify_runtime(console, plan.SOURCE)

    region_path = world / REGION_PATH
    region, original = read_region(region_path)
    updated, sources, wires, neighbors, ticks = prepare_conversion(original)
    changed = {SLOT: updated}
    pending = region_path.with_suffix('.water-tmp')
    with pending.open('xb') as writer:
        writer.write(region.rebuild(changed))
    try:
        region.verify_replacement(Region(region_path, staged=pending), changed)
        os.replace(pending, region_path)  # Only inside the private world, after clean process exit.
    finally:
        pending.unlink(missing_ok=True)
    _, staged_payload = read_region(region_path)
    if staged_payload != updated or sha256(staged) != expected_sha:
        raise ValueError('fixture bytes or installed release changed before cold reopen')
    log.write(f'Fixture chunk SHA-256: first save {plan.digest(original)}, converted input {plan.digest(staged_payload)}\n')

    with boot(work, java, launcher, game, log, 'independent cold reopen and resave', arcana_version=arcana_version) as console:
        verify_runtime(console, plan.TARGET)
        # Dirty the same chunk without touching the tested coordinates. A sentinel
        # absent from the first save makes it impossible to verify stale input bytes.
        require(console, f'{OVERWORLD}execute if block {coords(SENTINEL)} minecraft:air', 'Test passed')
        place(console, SENTINEL, REWRITTEN)
    _, final = read_region(region_path)
    targets, _, final_neighbors, final_ticks = observe(final, plan.TARGET, sentinel=REWRITTEN)
    if (final_neighbors, final_ticks) != (neighbors, ticks) or sha256(staged) != expected_sha:
        raise ValueError('cold resave changed vanilla neighbors, native tick IDs or installed release')
    pairs = {source: targets[pos] for pos, source in sources.items()}
    seen_wires = [wire for wire in plan.WIRES if wire in wires.values()]
    if pairs != dict(zip(plan.exact_states(plan.SOURCE), plan.exact_states(plan.TARGET))) or seen_wires != list(plan.WIRES):
        raise ValueError('cold reopen did not prove the complete pair and wire domain')
    log.write(f'Fixture chunk SHA-256: cold resave {plan.digest(final)}\n')
    log.write('Verified occupied input wires: ' + stable_json(Counter(wires.values())) + '\n')
    log.write('Resaved native tick IDs: ' + stable_json(Counter(ident for _, ident in final_ticks.elements())) + '\n')
    return dict(jar_sha256=expected_sha, data_version=plan.CURRENT, pairs=pairs, wires=seen_wires, checks={
        'independent_process_readback': True, 'saved_exact_block_ids_and_levels': True,
        'native_fluid_tick_ids_preserved': True, 'vanilla_neighbor_ids_preserved': True})


def inspect_release(jar, expected, arcana_version=VERSION):
    jar = check_path(absolute(jar))
    if not re.fullmatch(r'1\.7\.(?:0|[1-9][0-9]*)', arcana_version) or jar.name != f'arcana-{arcana_version}.jar':
        raise ValueError('expected a stable Arcana 1.7.x version and its exact arcana-<version>.jar filename')
    if not plan.is_sha(expected):
        raise ValueError(f'the exact Arcana {arcana_version} release JAR SHA-256 is required')
    before = plan.stamp(jar)
    with jar.open('rb') as stream:
        raw = stream.read(256 * 1024 * 1024 + 1)
    if len(raw) > 256 * 1024 * 1024 or plan.digest(raw) != expected:
        raise ValueError('release JAR does not match its independent SHA-256 pin')
    # Inspect only the bytes that were hashed; don't reopen an unbound ZIP after hashing.
    with ZipFile(BytesIO(raw)) as archive:
        names = archive.namelist()
        for entry in ('fabric.mod.json', plan.MAP_ENTRY):
            if names.count(entry) != 1 or archive.getinfo(entry).file_size > 65536:
                raise ValueError('release JAR lacks unambiguous water manifest and map entries')
        manifest = plan.decode_json(archive.read('fabric.mod.json'))
        raw_map = archive.read(plan.MAP_ENTRY)
    if (plan.stamp(jar) != before or (manifest['id'], manifest['version'], manifest['depends']['minecraft']) !=
            ('arcana', arcana_version, MINECRAFT) or plan.decode_json(raw_map) != {'sources': {plan.SOURCE: plan.TARGET}}):
        raise ValueError(f'release JAR is not the exact Arcana {arcana_version} water-only mapping for Minecraft {MINECRAFT}')
    return plan.digest(raw_map)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--jar-sha256', required=True)
    parser.add_argument('--arcana-version', default=VERSION, help='exact stable 1.7.x release (default: %(default)s)')
    parser.add_argument('--log', required=True, type=Path, help='new .log directly in arcana-fabric/build')
    args = parser.parse_args(argv)
    try:
        jar, java = check_path(absolute(args.jar)), check_path(JAVA)
        path = artifact(args.log)
        check_path(path.parent, directory=True)
        if path.suffix != '.log' or os.path.lexists(path):
            raise ValueError('choose a fresh .log path directly under project build/')
        inspect_release(jar, args.jar_sha256, args.arcana_version)
        free_port(PORT)
        with path.open('x', encoding='utf-8', newline='\n', buffering=1) as log:
            with TemporaryDirectory(prefix='arcana-hub17-water-cold-') as temp:
                work = check_path(absolute(temp), directory=True)
                staged = stage(TEMPLATE, None, jar, work, args.jar_sha256, PORT, arcana=args.arcana_version, world=WORLD)
                witness = exercise(work, java, staged, args.jar_sha256, log, arcana_version=args.arcana_version)
            log.write(MARKER + stable_json(witness) + '\n')
        print(f'Cold water witness: {path}\nSHA-256: {sha256(path)}')
        return 0
    except (*plan.ERRORS, RuntimeError, subprocess.SubprocessError) as error:
        print(f'Hub water cold verification stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
