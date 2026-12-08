"""Preview native Hub water conversion; this tool has no apply mode (Python -IB).

Only a freshly marked, offline fabric-hub17-stage-*/world byte-clone of the
pinned post-1.6 Hub Anvil inventory may be read. No old/current world paths
are accepted. The sole output is a fresh JSON report outside the candidate.
"""

import argparse
from collections import Counter
from copy import deepcopy
from datetime import datetime, timezone
from io import BytesIO
import os
from pathlib import Path
import re
import struct
import sys
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub_bulk_palette import (assert_lock, change_id, independent, index_at, packed_width,
                                    palette_items, protected_cells, publish_report, session_lock, stamp)
from audit_hub_materials import CLIENT_SHA, PACK_SHA, load_registry
from inventory_hub_materials import (DIMENSION, EXTERNAL, QA_WORLD, CheckedRegionPath, anvil_snapshot,
                                     raw_form, region_directory)
from migration_codec import REGION, Region, encode_nbt
from plan_hub_extended import decode_chunk, rewrite_section, selected_cells, unrelated_nbt
from plan_hub_material_static import (AUDIT_SCHEMA, ERRORS, JAR_NAME, STAGE, WORKSPACE, check_inventory,
                                      current_wire, decode_json, digest, evidence_file, fresh_report, is_sha,
                                      read_document, require_object)
from scan_hub_physical import CURRENT, occupied, selected_runs, xyz

SOURCE = 'minecraft:water'
TARGET = 'arcana:hub_material/water'
MAP_ENTRY = 'arcana/hub-material-fluids-map.json'
MARKER = '.arcana-hub17-material-water-candidate'
MARKER_SCHEMA = 'arcana-hub-material-water-candidate-v1'
PLAN_SCHEMA = 'arcana-hub-material-water-plan-v1'
PROOF_SCHEMA = 'arcana-hub-material-water-native-proof-v1'
REGISTRY_SCHEMA = 'arcana-hub-material-water-native-registry-v1'
AUDIT_SHA = 'c70fee228c1efd9122ecafda3fc1767da5dbb8f5d8a33e0b93106d6a220ac372'
INVENTORY_SHA = 'b0e7507c301c0ccc4a6aa1df69aa85444aef0cbb14deddf8308683dfa141ab4b'
SOURCE_REGISTRY_SHA = '183f1d3a444dbe1ed52b3bafb234217e570d0497953668d853fa377736ef991d'
NATIVE_WATER_TICKS = frozenset({'minecraft:water', 'minecraft:flowing_water'})
WIRES = ('explicit_5023_all_levels', 'scalar_5023_level_zero', 'wrapped_scalar_5023_level_zero')
GAME_CHECKS = ('side_flow', 'downward_flow', 'renewal', 'drainage', 'mixed_vanilla', 'bucket_round_trip',
               'waterlogged_edge', 'sponge', 'lava', 'bubble_column', 'kelp', 'scheduled_native_fluid_ticks')
COLD_CHECKS = ('independent_process_readback', 'saved_exact_block_ids_and_levels', 'native_fluid_tick_ids_preserved',
               'vanilla_neighbor_ids_preserved')
LOGS = {'game_test': ('ARCANA_HUB17_WATER_GAMETEST ', GAME_CHECKS),
        'cold_reopen': ('ARCANA_HUB17_WATER_COLD_REOPEN ', COLD_CHECKS)}
MARKER_MAX_SECONDS = 24 * 60 * 60


def exact_states(block):
    return [f'{block}[level={value}]' for value in range(16)]


RAW_LEVELS = {raw: i for i, raw in enumerate(exact_states(SOURCE))}
RAW_LEVELS[SOURCE] = 0


def counterpart(raw):
    return TARGET + raw[len(SOURCE):]


def water_name(raw):
    return raw == SOURCE or raw.startswith(SOURCE + '[')


def validate_root(world):
    if not world.is_absolute() or Path(os.path.abspath(world)) != world or world.name != 'world' or (
            world.parent.parent != WORKSPACE or not STAGE.fullmatch(world.parent.name)):
        raise ValueError('requires an independent direct workspace child fabric-hub17-stage-*/world')
    for path in (*reversed(world.parents), world):
        independent(path, directory=True)


def validate_path(world):
    validate_root(world)
    directory = region_directory(world)
    if any(p.name.startswith(('.arcana-migration-', '.hub17-')) for p in directory.iterdir()) or any(
            p.name.startswith('.arcana-') and 'transaction' in p.name for p in world.iterdir()):
        raise ValueError('candidate contains a transaction or temporary stage; use a fresh clone')
    return directory


def marker(world, jar_sha=None):
    path = world / MARKER
    if independent(path).st_size > 4096:
        raise ValueError('oversized water candidate marker')
    raw = path.read_bytes()
    doc = decode_json(raw)
    require_object(doc, ('schema', 'world', 'role', 'created_utc', 'nonce', 'inventory_sha256',
                         'audit_sha256', 'jar_sha256'), 'candidate marker')
    if (doc['schema'] != MARKER_SCHEMA or doc['world'] != world.as_posix() or doc['role'] != 'offline_qa_clone'
            or doc['inventory_sha256'] != INVENTORY_SHA or doc['audit_sha256'] != AUDIT_SHA
            or not is_sha(doc['jar_sha256']) or (jar_sha is not None and doc['jar_sha256'] != jar_sha)
            or not isinstance(doc['nonce'], str)
            or re.fullmatch('[0-9a-f]{32}', doc['nonce']) is None or not isinstance(doc['created_utc'], str)
            or re.fullmatch(r'\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z', doc['created_utc']) is None):
        raise ValueError('bad candidate marker role, path or evidence pins')
    created = datetime.fromisoformat(doc['created_utc'].replace('Z', '+00:00'))
    if not 0 <= (datetime.now(timezone.utc) - created).total_seconds() <= MARKER_MAX_SECONDS:
        raise ValueError('water candidate marker is not fresh (24 hours)')
    return digest(raw)


def map_from_candidate(world, jar_sha, map_sha):
    if not is_sha(jar_sha) or not is_sha(map_sha):
        raise ValueError('invalid staged JAR or packaged water map SHA')
    mods = world.parent / 'mods'
    independent(mods, directory=True)
    jar = mods / JAR_NAME
    before = stamp(jar)
    data = jar.read_bytes()
    if digest(data) != jar_sha:
        raise ValueError('staged JAR SHA does not match runtime proof')
    with ZipFile(BytesIO(data)) as archive:
        if any(archive.namelist().count(name) != 1 for name in ('fabric.mod.json', MAP_ENTRY)):
            raise ValueError('staged JAR lacks unambiguous Arcana and fluid-map metadata')
        manifest = decode_json(archive.read('fabric.mod.json'))
        raw = archive.read(MAP_ENTRY)
    if (manifest.get('id'), manifest.get('version')) != ('arcana', '1.7.0'):
        raise ValueError('not the staged Arcana 1.7.0 JAR')
    if stamp(jar) != before or digest(raw) != map_sha or decode_json(raw) != {'sources': {SOURCE: TARGET}}:
        raise ValueError('packaged fluid map differs from proof or exact water-only mapping')
    for path in mods.iterdir():
        if path == jar or path.suffix.lower() != '.jar':
            continue
        independent(path)
        with ZipFile(path) as archive:
            if path.name.lower().startswith('arcana-') or any(
                    decode_json(archive.read(item)).get('id') == 'arcana' for item in archive.infolist()
                    if item.filename == 'fabric.mod.json'):
                raise ValueError(f'duplicate staged Arcana implementation: {path.name}')


def old_registry(doc):
    blocks, _ = load_registry(doc)
    water = blocks[SOURCE]
    if (set(water['states']) != set(exact_states(SOURCE)) or water['default_state'] != exact_states(SOURCE)[0]
            or water['class'] != 'net.minecraft.world.level.block.LiquidBlock'
            or water['has_fluid_state'] is not True or water['has_block_entity'] is not False):
        raise ValueError('pinned vanilla registry lacks the exact native water block/domain')


def new_registry(doc, jar_sha):
    require_object(doc, ('schema', 'minecraft', 'data_version', 'jar_sha256', 'blocks', 'fluids'), 'runtime registry')
    if ((doc['schema'], doc['minecraft'], doc['data_version'], doc['jar_sha256']) !=
            (REGISTRY_SCHEMA, '26.3', CURRENT, jar_sha) or doc['fluids'] != sorted(NATIVE_WATER_TICKS)):
        raise ValueError('runtime registry does not name the exact JAR and native fluid identities')
    require_object(doc['blocks'], (SOURCE, TARGET), 'runtime registry water pair')
    for block, row in doc['blocks'].items():
        require_object(row, ('default_state', 'states', 'native_liquid_block', 'has_block_entity'), f'registry for {block}')
        if (row['states'] != exact_states(block) or row['default_state'] != exact_states(block)[0]
                or row['native_liquid_block'] is not True or row['has_block_entity'] is not False):
            raise ValueError(f'incomplete runtime exact state domain for {block}')


def verify_log(path, kind, sha, jar_sha):
    path = evidence_file(path)
    info = independent(path)
    if not 0 < info.st_size <= 32 * 1024 * 1024:
        raise ValueError(f'bad size for {kind} log')
    raw = path.read_bytes()
    if digest(raw) != sha:
        raise ValueError(f'{kind} log SHA mismatch')
    prefix, checks = LOGS[kind]
    rows = [line[len(prefix):] for line in raw.decode('utf-8').splitlines() if line.startswith(prefix)]
    if len(rows) != 1:
        raise ValueError(f'{kind} must contain exactly one positive machine-readable water witness')
    witness = decode_json(rows[0].encode('utf-8'))
    require_object(witness, ('jar_sha256', 'data_version', 'pairs', 'wires', 'checks'), f'{kind} witness')
    pairs = dict(zip(exact_states(SOURCE), exact_states(TARGET)))
    if ((witness['jar_sha256'], witness['data_version']) != (jar_sha, CURRENT) or witness['pairs'] != pairs
            or witness['wires'] != list(WIRES) or not isinstance(witness['checks'], dict)
            or set(witness['checks']) != set(checks) or any(value is not True for value in witness['checks'].values())):
        raise ValueError(f'{kind} did not prove every exact water state, modern wire form and behavior')


def verify_audit(audit, inventory):
    basis = audit['basis']
    if (audit['schema'] != AUDIT_SCHEMA or basis['inventory']['sha256'] != INVENTORY_SHA
            or basis['native_registry']['sha256'] != SOURCE_REGISTRY_SHA or basis['archive']['sha256'] != PACK_SHA
            or basis['vanilla_client']['sha256'] != CLIENT_SHA or Path(basis['world']) != QA_WORLD
            or basis['dimension'] != DIMENSION or basis['native_data_version'] != CURRENT
            or basis['inventory_kind'] != 'isolated-post-1.6' or basis['world_role'] != 'verified_post_1_6_qa_reopen'):
        raise ValueError('audit provenance is not the pinned post-1.6 water comparison')
    expected = Counter()
    for raw, state in inventory['states'].items():
        if not water_name(raw):
            continue
        if raw not in RAW_LEVELS or state['scope'] != 'minecraft':
            raise ValueError(f'unrecognized literal water state in reviewed inventory: {raw}')
        for version, row in state['by_version'].items():
            audited = audit['raw_states'][raw]['by_version'][version]
            canonical = exact_states(SOURCE)[RAW_LEVELS[raw]]
            rendered = audit['states'][canonical]
            proof = audit['proofs'][rendered['proof']]
            if (audited['canonical_state'] != canonical or audited['cells'] != row['cells']
                    or audited['status'] != 'native-render' or rendered['status'] != 'native-render'
                    or proof['has_block_entity'] is not False or proof['native_direct_touch'] is not True
                    or proof['native_direct_unresolved'] is not False or len(proof['native']) != 1):
                raise ValueError(f'audit does not prove occupied literal water at {raw}@{version}')
            fluid = audit['native_proofs'][proof['native'][0]]
            expected_sprites = [(f'minecraft:block/water_{name}', role, 'changed') for name, role in (
                ('still', 'still'), ('flow', 'flowing'), ('overlay', 'neighbor-overlay'))]
            if ((fluid['type'], fluid['fluid'], fluid['direct_effect']) != ('fluid-tessellator', 'water', 'changed')
                    or [(d['resource'], d['role'], d['status']) for d in fluid['dependencies']] != expected_sprites):
                raise ValueError('audit does not prove the three changed native water sprites')
            if type(row['cells']) is not int or row['cells'] <= 0 or sum(f['cells'] for f in row['raw_forms']) != row['cells']:
                raise ValueError(f'invalid occupied water count for {raw}@{version}')
            expected[(int(version), raw)] = row['cells']
    if not expected or not any(version == CURRENT for version, _ in expected):
        raise ValueError('pinned evidence has no current literal water cells')
    return expected


def load_evidence(world, args):
    inventory, inv_sha = read_document(args.inventory)
    audit, audit_sha = read_document(args.audit)
    vanilla, vanilla_sha = read_document(args.source_registry)
    if (inv_sha, audit_sha, vanilla_sha) != (INVENTORY_SHA, AUDIT_SHA, SOURCE_REGISTRY_SHA):
        raise ValueError('inventory, audit or source registry does not match the independently reviewed SHA-256 pins')
    baseline = check_inventory(inventory)
    old_registry(vanilla)
    expected = verify_audit(audit, inventory)
    proof, proof_sha = read_document(args.proof)
    required = ('schema', 'minecraft', 'data_version', 'audit_sha256', 'inventory_sha256', 'jar_sha256',
                'map_sha256', 'source_registry_sha256', 'target_registry_sha256', 'game_test_log_sha256',
                'cold_reopen_log_sha256')
    require_object(proof, required, 'water runtime proof')
    if (proof_sha != args.proof_sha256 or (proof['schema'], proof['minecraft'], proof['data_version']) !=
            (PROOF_SCHEMA, '26.3', CURRENT) or (proof['audit_sha256'], proof['inventory_sha256'],
            proof['source_registry_sha256']) != (AUDIT_SHA, INVENTORY_SHA, SOURCE_REGISTRY_SHA)
            or any(not is_sha(v) for k, v in proof.items() if k.endswith('_sha256'))):
        raise ValueError('invalid independent runtime proof pins')
    runtime, runtime_sha = read_document(args.target_registry)
    if runtime_sha != proof['target_registry_sha256']:
        raise ValueError('post-install native registry SHA mismatch')
    jar_sha = proof['jar_sha256']
    new_registry(runtime, jar_sha)
    if proof['game_test_log_sha256'] == proof['cold_reopen_log_sha256']:
        raise ValueError('GameTest and cold reopen must be separate logs')
    for key in LOGS:
        verify_log(getattr(args, key + '_log'), key, proof[key + '_log_sha256'], jar_sha)
    map_from_candidate(world, jar_sha, proof['map_sha256'])
    return baseline, expected, dict(proof, proof_sha256=proof_sha)


def supported_wire(item, raw):
    form = raw_form(item, raw)
    if raw == SOURCE:
        return form in (('string', SOURCE), ('wrapped_string', SOURCE))
    return form == ('compound', 'id', SOURCE, 'properties', (('level', str(RAW_LEVELS[raw])),))


def guard_reason(guards):
    if any(kind in ('block_entity', 'pending_block_entity') for kind, _ in guards):
        return 'block_entity'
    # No block tick can be kept semantically equivalent after changing its Block ID.
    if any(kind in ('block_tick', 'queued_block_tick') for kind, _ in guards):
        return 'block_tick'
    if any(kind != 'fluid_tick' or ident not in NATIVE_WATER_TICKS for kind, ident in guards):
        return 'unknown_or_non_water_fluid_tick'
    return None


def keep_unused_padding(section, new_size):
    # When a split does not change the palette bit width, preserve even the
    # unused high bits of each original long. Width increases are necessarily
    # repacked and checked cell-for-cell by rewrite_section().
    before = section.packed
    width = packed_width(new_size)
    if before is None or not section.padded or packed_width(len(section.states)) != width:
        return
    data = section.tag.data[b'block_states'].data[b'data']
    if len(data.data) != len(before):
        raise ValueError('same-width water split changed packed array length')
    result = bytearray(data.data)
    per_word = 64 // width
    for n, (word,) in enumerate(struct.iter_unpack('>Q', before)):
        remaining = 4096 - n * per_word
        used = min(per_word, remaining) * width
        if used < 64:
            mask = (1 << used) - 1
            at = n * 8
            updated = struct.unpack_from('>Q', result, at)[0]
            struct.pack_into('>Q', result, at, (updated & mask) | (word & ~mask))
    data.data = bytes(result)


def transform(payload, position, external, observed, outcomes):
    chunk = decode_chunk(payload, position)
    sections, guards = {}, None
    native_ticks = 0
    for sy, section in chunk.sections.items():
        old = section.states
        if not old or not any(water_name(s) for s in old):
            continue
        counts = occupied(old, section.packed, section.padded)
        indices = [i for i in counts if water_name(old[i])]
        if not indices:
            continue
        for i in indices:
            observed[chunk.version, old[i]] += counts[i][0]
        if chunk.version != CURRENT:
            continue
        wire_ok = chunk.status in ('full', 'minecraft:full') and current_wire(chunk, section, position)
        items = palette_items(section.tag)
        edits, partial = {}, {}
        # A duplicate source or existing target palette entry is not consolidated or removed.
        existing = Counter(old)
        for i in indices:
            raw = old[i]
            row = outcomes[raw]
            cells, first = counts[i]
            row['observed'] += cells
            row.setdefault('example', xyz(*position, sy, first))
            target = counterpart(raw)
            reason = ('external_chunk_read_only' if external else 'unverified_full_current_layout' if not wire_ok else
                      'unproved_modern_wire' if not supported_wire(items[i], raw) else 'palette_collision' if
                      (existing[target] or existing[raw] != 1) else None)
            if reason:
                row['retained'][reason] += cells
                continue
            if guards is None:
                guards = protected_cells(*position, chunk.fields, native_ticks=True)
            blocked = {}
            for at, entries in guards.get(sy, {}).items():
                if index_at(section.packed, len(old), section.padded, at) != i:
                    continue
                reason = guard_reason(entries)
                if reason:
                    blocked[at] = reason
                else:
                    native_ticks += len(entries)
            row['retained'].update(blocked.values())
            if len(blocked) < cells:
                edits[i] = (target, None)
                if blocked:
                    partial[i] = blocked
                row['planned'] += cells - len(blocked)
        if not edits:
            continue
        if partial:
            runs = selected_runs(old, section.packed, section.padded, set(partial))
            for i, blocked in partial.items():
                moves = [at for at in selected_cells(runs[i]) if at not in blocked]
                if len(moves) != counts[i][0] - len(blocked):
                    raise ValueError('guarded split did not reconcile with decoded occupancy')
                edits[i] = (edits[i][0], moves)
        sections[sy] = (edits, counts)
    if not sections:
        return None, Counter(), 0
    if encode_nbt(chunk.root) != payload:
        raise ValueError('original water chunk does not round-trip losslessly')
    before = unrelated_nbt(chunk, sections)
    changed, desired_palettes = Counter(), {}
    for sy, (edits, counts) in sections.items():
        section = chunk.sections[sy]
        wanted = deepcopy(palette_items(section.tag))
        for i, (target, moves) in edits.items():
            if moves is None:
                change_id(wanted[i], target)
            else:
                item = deepcopy(wanted[i])
                change_id(item, target)
                wanted.append(item)
            changed[section.states[i]] += counts[i][0] if moves is None else len(moves)
        desired_palettes[sy] = wanted
        rewrite_section(section, edits, CURRENT)  # verifies old/new coordinates for every split
        if len(wanted) != len(section.states):
            keep_unused_padding(section, len(wanted))
    updated = encode_nbt(chunk.root)
    after = decode_chunk(updated, position)
    if (updated == payload or encode_nbt(after.root) != updated or after.sections.keys() != chunk.sections.keys()
            or unrelated_nbt(after, sections) != before):
        raise ValueError('non-palette chunk NBT changed (includes full fluid ticks, block ticks, entities and metadata)')
    for sy, wanted in desired_palettes.items():
        if palette_items(after.sections[sy].tag) != wanted:
            raise ValueError('typed palette readback differs from selected ID-only edits')
    return updated, changed, native_ticks


def collect(world, baseline, expected, proof, marker_sha, *, stage=None):
    directory = validate_path(world)
    if anvil_snapshot(directory) != baseline:
        raise ValueError('candidate is not an exact MCA/MCC clone of the pinned inventory')
    outcomes = {raw: dict(target=counterpart(raw), level=RAW_LEVELS[raw], expected=count, observed=0,
                          planned=0, retained=Counter()) for (version, raw), count in expected.items() if version == CURRENT}
    seen, references, rows, sidecars = Counter(), {}, {}, {}
    names = sorted((k for k in baseline if REGION.fullmatch(k)), key=lambda k: baseline[k]['position'])
    for ordinal, name in enumerate(names, 1):
        entry = baseline[name]
        source = CheckedRegionPath(directory / name, baseline, references)
        region = Region(source)
        if region.errors:
            raise ValueError(f'{name}: malformed region allocations: {region.errors[:10]}')
        replacements, tally, native_ticks = {}, Counter(), 0
        for slot, chunk in sorted(region.chunks.items()):
            try:
                payload, counts, ticks = transform(chunk.payload(source), chunk.position, chunk.external, seen, outcomes)
            except ERRORS as error:
                raise ValueError(f'{name} chunk {chunk.position}: {error}') from error
            if payload is not None:
                replacements[slot] = payload
                tally.update(counts)
                native_ticks += ticks
        before = [entry['sha256'], entry['bytes']]
        after = before
        if replacements:
            raw = region.rebuild(replacements)
            region.verify_replacement(Region(source, raw=raw), replacements)
            after = [digest(raw), len(raw)]
        rows[name] = dict(path=entry['path'], before=before, after=after, changed_chunks=len(replacements),
                          planned_cells=tally.total(), by_raw=tally, native_fluid_ticks_preserved=native_ticks)
        if replacements and stage is not None:
            stage(name, rows[name], directory / name, raw)
        if ordinal == 1 or ordinal % 20 == 0 or ordinal == len(names):
            print(f'{ordinal}/{len(names)} water candidate regions', file=sys.stderr, flush=True)
    for name, entry in baseline.items():
        if EXTERNAL.fullmatch(name):
            if name not in references:
                raise ValueError(f'unreferenced external payload {name}')
            original = [entry['sha256'], entry['bytes']]
            sidecars[name] = dict(path=entry['path'], before=original, after=original)
    if seen != expected or anvil_snapshot(validate_path(world)) != baseline:
        raise ValueError('water occupancy or candidate file hashes changed from the pinned inventory')
    map_from_candidate(world, proof['jar_sha256'], proof['map_sha256'])
    if marker(world, proof['jar_sha256']) != marker_sha:
        raise ValueError('candidate marker changed during the scan')
    total = sum(row['planned_cells'] for row in rows.values())
    if total != sum(row['planned'] for row in outcomes.values()) or any(
            row['expected'] != row['observed'] or row['observed'] != row['planned'] + row['retained'].total()
            for row in outcomes.values()):
        raise ValueError('water outcome totals failed exact reconciliation')
    return dict(schema=PLAN_SCHEMA, status='preview_only', world=world.as_posix(), dimension=DIMENSION,
                world_writes=False, promotion_authorized=False, apply_supported=False, marker_sha256=marker_sha,
                evidence=proof, region_tuple_order=['sha256', 'bytes'], tuple_after_is_hypothetical=True,
                literal_water_cells_by_version=Counter({str(v): sum(c for (dv, _), c in seen.items() if dv == v)
                                                        for v, _ in seen}),
                planned_cells=total, planned_chunks=sum(row['changed_chunks'] for row in rows.values()),
                current_states=outcomes, regions=rows, external_files=sidecars)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ('candidate', 'inventory', 'audit', 'source-registry', 'target-registry', 'proof',
                'game-test-log', 'cold-reopen-log', 'report'):
        parser.add_argument('--' + key, type=Path, required=True)
    parser.add_argument('--proof-sha256', required=True)
    args = parser.parse_args(argv)
    try:
        world = args.candidate
        validate_root(world)
        initial_marker_sha = marker(world)
        validate_path(world)
        report = fresh_report(args.report)
        with session_lock(world, apply=False) as lock:
            baseline, expected, proof = load_evidence(world, args)
            marker_sha = marker(world, proof['jar_sha256'])
            if marker_sha != initial_marker_sha:
                raise ValueError('candidate marker changed while validating evidence')
            result = collect(world, baseline, expected, proof, marker_sha)
            assert_lock(world, lock)
        publish_report(report, result)
        print(f'{result["planned_cells"]:,} hypothetical water conversions; offline report only: {report}')
        return 0
    except ERRORS as error:
        print(f'Hub water planning stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
