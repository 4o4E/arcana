"""Check occupied cages and typed decoration data in an isolated Hub copy (Python -IB)."""

import argparse
from collections import Counter, defaultdict
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub_bulk_palette import assert_lock, independent, publish_report, session_lock
from apply_hub_spawner_decorations import MARKER, MARKER_BYTES, PLAN_SHA, STAGE, TARGET
from audit_hub_unused_spawners import fields, value
from inventory_hub_materials import DIMENSION, EXTERNAL, QA_WORLD, CheckedRegionPath, anvil_snapshot, region_directory
from migration_codec import REGION, Region
from plan_hub_extended import decode_chunk, selected_cells
from plan_hub_material_static import ERRORS, WORKSPACE, fresh_report, read_document
from scan_hub_physical import CURRENT, field, members, selected_runs, xyz

CAGES = frozenset({'minecraft:spawner', 'minecraft:mob_spawner', 'minecraft:trial_spawner', 'arcana:hub_material/spawner'})
CAGE_ENTITIES = CAGES | {'MobSpawner'}
WATCHED_BLOCKS = CAGES | {TARGET}
SCHEMA = 'arcana-hub-no-spawners-v1'
KEYS = (b'item', b'model', b'damage')


def inputs(path):
    plan, sha = read_document(path)
    if (sha != PLAN_SHA or plan.get('schema') != 'arcana-hub-spawner-read-only-replacement-proposal-v1'
            or type(plan.get('world_writes')) is not int or plan['world_writes'] != 0):
        raise ValueError('expected the exact no-write authored Hub cage proposal')
    expected = {}
    for row in plan['coordinate_proposals']:
        target = row['target']
        if target['block'] != TARGET or target['properties'] != {}:
            raise ValueError('authored plan does not require a property-free decoration')
        preview = target['typed_block_entity']['value']['preview']['value']
        descriptor = tuple(preview[key.decode()]['value'] for key in KEYS)
        pos = tuple(row['xyz'])
        if (pos in expected or len(pos) != 3 or any(type(part) is not int for part in pos)
                or not all(isinstance(part, str) and part.startswith('arcana:') for part in descriptor[:2])
                or type(descriptor[2]) is not int):
            raise ValueError('invalid authored cage coordinate or typed preview')
        expected[pos] = descriptor
    if len(expected) != 501 or len(set(expected.values())) != 36:
        raise ValueError('authored proposal does not cover all known coordinates and profiles')
    return expected


def validate_world(world, baseline):
    world = world.absolute()
    if baseline:
        if world != QA_WORLD:
            raise ValueError('baseline verification is limited to the pinned post-1.6 reopen copy')
    elif world.name != 'world' or world.parent.parent != WORKSPACE or not STAGE.fullmatch(world.parent.name):
        raise ValueError('expected a Hub 1.7 QA stage, not a formal world or server path')
    for path in (*reversed(world.parents), world):
        independent(path, directory=True)
    if not baseline:
        marker = world / MARKER
        if independent(marker).st_size != len(MARKER_BYTES) or marker.read_bytes() != MARKER_BYTES:
            raise ValueError('wrong spawner rehearsal marker')
        if any(path.name.startswith('.arcana-') and 'transaction' in path.name for path in world.iterdir()):
            raise ValueError('candidate is quarantined by a transaction marker')
    return world


def descriptor(tag):
    data = fields(tag)
    remainder = set(data) - {b'x', b'y', b'z', b'id', b'preview', b'components', b'keepPacked'}
    components = data.get(b'components')
    preview = data.get(b'preview')
    # Vanilla adds this Byte to active block entities when serializing a saved chunk.
    unpacked = data.get(b'keepPacked')
    if (remainder or preview is None or preview.kind != 10 or set(preview.data) != set(KEYS)
            or (unpacked is not None and value(unpacked, 1) != 0)
            or (components is not None and (components.kind != 10 or components.data))):
        raise ValueError('decoration has missing preview data, spawn data, or unexpected fields')
    result = tuple(value(preview.data[k], kind) for k, kind in zip(KEYS, (8, 8, 3)))
    if None in result:
        raise ValueError('decoration preview must have two Strings and one Int')
    return result


def assess_chunk(data, position, profiles, errors, counts, decorations):
    if data.version > CURRENT:
        raise ValueError('unsupported future DataVersion')
    marked = {}
    for sy, section in data.sections.items():
        selected = {i for i, state in enumerate(section.states) if state.partition('[')[0] in WATCHED_BLOCKS}
        if not selected:
            continue
        for idx, runs in selected_runs(section.states, section.packed, section.padded, selected).items():
            state = section.states[idx]
            for cell in selected_cells(runs):
                pos = tuple(xyz(*position, sy, cell))
                marked[pos] = state
                if state.partition('[')[0] in CAGES:
                    counts['cage_blocks'] += 1
                    errors.append({'coordinate': pos, 'cage_block': state})
    by_pos = defaultdict(list)
    entity_list = field(data.fields, b'block_entities', b'TileEntities')
    for entity in members(entity_list, 10):
        values = fields(entity)
        block_id = value(values.get(b'id'), 8)
        coords = [values.get(key) for key in (b'x', b'y', b'z')]
        pos = tuple(tag.value() if tag is not None and tag.kind in (1, 2, 3, 4) else None for tag in coords)
        if block_id in CAGE_ENTITIES:
            counts['cage_block_entities'] += 1
            errors.append({'coordinate': pos, 'cage_block_entity': block_id})
        if block_id in CAGE_ENTITIES or block_id == TARGET or pos in marked:
            if any(tag is None or tag.kind != 3 for tag in coords) or (pos[0] // 16, pos[2] // 16) != position:
                errors.append({'chunk': position, 'invalid_relevant_block_entity': block_id, 'coordinate': pos})
                continue
            by_pos[pos].append((block_id, entity))
    for pos in set(marked) | set(by_pos):
        state = marked.get(pos)
        if (state is None or state.partition('[')[0] != TARGET) and not any(block_id == TARGET for block_id, _ in by_pos[pos]):
            continue
        entries = by_pos[pos]
        if state != TARGET or len(entries) != 1 or entries[0][0] != TARGET:
            errors.append({'coordinate': pos, 'invalid_decoration_state_or_entity': state, 'entity_count': len(entries)})
            continue
        stored = descriptor(entries[0][1])
        if stored not in profiles:
            errors.append({'coordinate': pos, 'unrecognized_preview': stored})
            continue
        counts['valid_decorations'] += 1
        decorations[pos] = stored


def scan(world, expected, locked, observer=None):
    """Scan occupied cage cells and optionally observe each independently decoded chunk."""
    directory = region_directory(world)
    before = anvil_snapshot(directory)
    references, counts, errors, decorations = {}, Counter(), [], {}
    profiles = set(expected.values())
    names = sorted(name for name in before if REGION.fullmatch(name))
    for index, name in enumerate(names, 1):
        path = CheckedRegionPath(directory / name, before, references)
        region = Region(path)
        errors.extend({'region': name, 'chunk': pos, 'error': issue} for pos, issue in region.errors)
        for chunk in region.chunks.values():
            counts['chunks'] += 1
            try:
                data = decode_chunk(chunk.payload(path), chunk.position)
                assess_chunk(data, chunk.position, profiles, errors, counts, decorations)
                if observer is not None:
                    observer(data, chunk.position)
            except ERRORS as error:
                errors.append({'region': name, 'chunk': chunk.position, 'error': str(error)})
        if index == 1 or index % 40 == 0 or index == len(names):
            print(f'{index}/{len(names)} Hub regions; {counts["cage_blocks"]:,} occupied cages', flush=True)
    if before != anvil_snapshot(directory) or {name for name in before if EXTERNAL.fullmatch(name)} != references.keys():
        raise ValueError('unstable candidate or unreferenced external Anvil payload')
    assert_lock(world, locked)
    missing = [pos for pos, required in expected.items() if decorations.get(pos) != required]
    return {'schema': SCHEMA, 'dimension': DIMENSION, 'world': world.as_posix(), 'plan_sha256': PLAN_SHA,
            'candidate_only': True, 'formal_promotion_authorized': False, 'regions': before,
            'counts': {k: counts[k] for k in ('chunks', 'cage_blocks', 'cage_block_entities', 'valid_decorations')},
            'authored_decorations_missing_or_changed': sorted(missing), 'errors': errors,
            'verified_zero_cages': bool(counts['chunks']) and not (errors or missing)}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('world', 'proposal', 'report'):
        parser.add_argument('--' + name, required=True, type=Path)
    parser.add_argument('--baseline', action='store_true', help='inspect the pinned QA baseline, which is expected to fail the zero check')
    args = parser.parse_args(argv)
    try:
        world, expected, report = validate_world(args.world, args.baseline), inputs(args.proposal), fresh_report(args.report)
        with session_lock(world, apply=False) as locked:
            result = scan(world, expected, locked)
        publish_report(report, result)
        print(('verified_zero_cages' if result['verified_zero_cages'] else 'cage_check_incomplete') + f': {result["counts"]}; {report}')
        return int(not result['verified_zero_cages'])
    except ERRORS as error:
        print(f'Hub cage audit stopped: {error}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())
