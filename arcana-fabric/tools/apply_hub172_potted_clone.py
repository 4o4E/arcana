"""Apply the three verified pot states to a cage-cleared, fresh 1.7.2 QA clone."""

import argparse
from collections import Counter
from copy import deepcopy
import json
import os
from pathlib import Path
import re
import runpy
import sys
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub_bulk_palette import (assert_lock, change_id, independent, palette_items,
                                    protected_cells, session_lock)
from apply_hub_extended import fsync_directory
from inventory_hub_materials import REGION, CheckedRegionPath, anvil_snapshot, checked_bytes, region_directory
from migration_codec import Region, encode_nbt
from plan_hub_extended import current_wire, decode_chunk, full_chunk, rewrite_section, selected_cells, unrelated_nbt
from plan_hub_material_static import ERRORS, WORKSPACE, digest, stable_json
from scan_hub_physical import selected_runs

JAR_SHA = '576585e3af68271b2513fbb5e9c5663e9fd02c4b237b1ef2407fb4e7a0573760'
MARKER = b'arcana-hub172-formal-clone-v1\n'
EXPECTED = {f'minecraft:potted_{name}_sapling': n for name, n in [('spruce', 497), ('acacia', 433), ('birch', 77)]}
TARGETS = {name: name.replace('minecraft:', 'arcana:hub_material/') for name in EXPECTED}
RAW_NAMES = tuple(name.encode('ascii') for name in EXPECTED)


def load_json(path):
    independent(path)
    return json.loads(path.read_bytes())


def store(path, data):
    with path.open('xb') as stream:
        stream.write(data)
        stream.flush()
        os.fsync(stream.fileno())


def manifest_sha(files):
    return digest(stable_json(files).encode('utf-8'))


def verify_stage(world):
    stage = world.parent
    if (world != world.absolute() or world.name != 'world' or stage.parent != WORKSPACE
            or not re.fullmatch(r'fabric-hub172-live-qa-[a-z0-9_]+', stage.name)):
        raise ValueError('Only a fresh, isolated formal clone is supported')
    for path in (*reversed(world.parents), world):
        independent(path, directory=True)
    marker = stage / '.arcana-hub172-formal-clone'
    independent(marker)
    if marker.read_bytes() != MARKER:
        raise ValueError('Wrong fresh candidate marker')
    manifest = load_json(stage / 'formal-source-sha256.json')
    if (manifest['world'], manifest['role'], manifest['jar_sha256']) != (world.as_posix(), 'offline_verified_formal_clone', JAR_SHA):
        raise ValueError('Wrong candidate identity or pinned JAR')
    jar = stage / 'mods/arcana-1.7.2.jar'
    independent(jar)
    if digest(jar.read_bytes()) != JAR_SHA:
        raise ValueError('Candidate JAR hash differs')
    with ZipFile(jar) as archive:
        sources = json.loads(archive.read('arcana/hub-material-saplings-map.json'))['sources']
        if any(sources.get(source) != target for source, target in TARGETS.items()):
            raise ValueError('Candidate has different native pot registrations')
    cage = stage / '.arcana-hub172-cage-transaction'
    independent(cage, directory=True)
    receipt_path = cage / 'receipt.json'
    independent(receipt_path)
    raw = receipt_path.read_bytes()
    receipt = json.loads(raw)
    state = load_json(cage / 'state.json')
    if (state.get('state') != 'committed' or state.get('receipt_sha256') != digest(raw)
            or receipt.get('status') != 'verified_qa_only' or receipt.get('verified_zero_cages') is not True):
        raise ValueError('The cage transaction is not committed and independently verified')
    return stage, manifest, receipt


def rewrite(raw, position, external):
    if not any(token in raw for token in RAW_NAMES):
        return None, Counter()
    chunk = decode_chunk(raw, position)
    edits, palettes, counts = {}, {}, Counter()
    for sy, section in chunk.sections.items():
        selected = {i for i, name in enumerate(section.states) if name in TARGETS}
        if not selected:
            continue
        for i, runs in selected_runs(section.states, section.packed, section.padded, selected).items():
            if not runs:
                continue
            source = section.states[i]
            target = TARGETS[source]
            if (external or chunk.version != 5023 or not full_chunk(chunk) or not current_wire(chunk, section, position)
                    or section.states.count(source) != 1 or target in section.states):
                raise ValueError(f'Unproved potted state encoding, version, or palette in {position}/{sy}: {source}')
            guarded = protected_cells(*position, chunk.fields).get(sy, {})
            if any(at in guarded for at in selected_cells(runs)):
                raise ValueError(f'Potted sapling shares a guarded cell in {position}/{sy}: {source}')
            edits.setdefault(sy, {})[i] = (target, None)
            counts[source] += sum(length for _, length in runs)
    if not edits:
        return None, counts
    if encode_nbt(chunk.root) != raw:
        raise ValueError(f'Source chunk does not losslessly round-trip: {position}')
    unrelated = unrelated_nbt(chunk, edits)
    for sy, changes in edits.items():
        section = chunk.sections[sy]
        expected = deepcopy(palette_items(section.tag))
        for i, (target, _) in changes.items():
            change_id(expected[i], target)
        rewrite_section(section, changes, 5023)
        palettes[sy] = expected
    updated = encode_nbt(chunk.root)
    check = decode_chunk(updated, position)
    if (updated == raw or unrelated_nbt(check, edits) != unrelated
            or any(palette_items(check.sections[sy].tag) != value for sy, value in palettes.items())):
        raise ValueError(f'Changed chunk does not preserve its non-palette data: {position}')
    return updated, counts


def migrate(world):
    stage, _, cage = verify_stage(world)
    tree = runpy.run_path(str(WORKSPACE / 'fabric-server/setup-tools/stage-native-blocks.py'),
                         run_name='arcana_potted_stage_helpers')['hash_tree']
    transaction = stage / '.arcana-hub172-potted-transaction'
    with session_lock(world, False) as lock:
        start = tree(world)
        if manifest_sha(start) != cage['after_world_manifest_sha256']:
            raise ValueError('Potted migration input differs from verified cage output')
        transaction.mkdir()
        store(transaction / 'pending', b'Arcana QA only. Retain and never promote an incomplete candidate.\n')
        directory = region_directory(world)
        before = anvil_snapshot(directory)
        seen, rows, references = Counter(), {}, {}
        for name in sorted(n for n in before if REGION.fullmatch(n)):
            file = CheckedRegionPath(directory / name, before, references)
            region = Region(file)
            if region.errors:
                raise ValueError(f'Malformed Anvil slots in {name}')
            updates, count = {}, Counter()
            for slot, chunk in region.chunks.items():
                updated, found = rewrite(chunk.payload(file), chunk.position, chunk.external)
                if updated is not None:
                    updates[slot] = updated
                    count.update(found)
            if updates:
                raw = region.rebuild(updates)
                region.verify_replacement(Region(file, raw=raw), updates)
                store(transaction / name, raw)
                seen.update(count)
                rows[name] = dict(path=before[name]['path'], before_sha256=before[name]['sha256'],
                                  after_sha256=digest(raw), after_bytes=len(raw), cells=dict(count))
        if seen != EXPECTED or len(rows) != 34 or before != anvil_snapshot(directory):
            raise ValueError(f'Unexpected latest occupied counts or changed preimage: {seen}')
        expected = dict(start)
        for name, row in rows.items():
            assert_lock(world, lock)
            wanted = {'sha256': row['after_sha256'], 'bytes': row['after_bytes']}
            checked_bytes(directory / name, before[name])
            checked_bytes(transaction / name, wanted)
            os.replace(transaction / name, directory / name)
            checked_bytes(directory / name, wanted)
            expected[row['path']] = wanted
        fsync_directory(directory)
        final = tree(world)
        assert_lock(world, lock)
        if final != expected:
            raise ValueError('The readback is not exactly the approved pot-only delta')
        receipt = {'schema': 'arcana-hub172-potted-transaction-v1', 'status': 'verified_qa_only',
                   'world': world.as_posix(), 'jar_sha256': JAR_SHA, 'promotion_authorized': False,
                   'before_world_manifest_sha256': manifest_sha(start), 'after_world_manifest_sha256': manifest_sha(final),
                   'placements': dict(seen), 'changed_regions': rows}
        store(transaction / 'receipt.json', (stable_json(receipt) + '\n').encode('utf-8'))
        fsync_directory(transaction)
        (transaction / 'pending').unlink()
    print(f'{sum(seen.values())} exact potted saplings migrated in {len(rows)} regions of {world}')


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--world', required=True, type=Path)
    args = cli.parse_args()
    try:
        migrate(args.world)
    except ERRORS as e:
        cli.exit(1, f'Potted candidate migration refused or quarantined: {e}\n')


if __name__ == '__main__':
    main()
