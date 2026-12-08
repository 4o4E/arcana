"""Replace the reviewed Hub sample families on a stopped-formal offline copy."""

import argparse
from collections import Counter
from pathlib import Path
import re
import sys
from zipfile import BadZipFile, ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub_bulk_palette import assert_lock, index_at, occupancy, palette_items, session_lock
from hub_material_batch_writer import _entry_wire, _wire
from hub_material_workflow import HUB_REGION, ROLE, Edit, artifact, hash_tree, json_bytes, new_file, open_candidate, read_document, sha, strict_json, tree_sha, write_regions
from inventory_hub_materials import SCHEMA, CheckedRegionPath, anvil_snapshot, region_directory, scan_materials
from migrate_hub_materials import VANILLA_STATES, bound_tree, catalogue, jar_identity, rebuild_registry
from migration_codec import REGION, Region, compound as nbt_compound, encode_nbt
from plan_hub_extended import decode_chunk, rewrite_section, unrelated_nbt
from scan_hub_physical import canonical, compound, integer, members, parse_state


SOURCES = frozenset('minecraft:' + name for name in '''
    light_gray_stained_glass_pane cyan_stained_glass_pane yellow_stained_glass_pane
    sandstone_stairs black_concrete_powder cobblestone_wall gray_concrete_powder prismarine_bricks
    oak_button dark_oak_fence spruce_stairs oak_fence beacon pink_stained_glass_pane dark_oak_button
    magenta_stained_glass_pane cobblestone_stairs red_sandstone_stairs torch wall_torch birch_sapling
    spruce_sapling acacia_sapling oak_stairs glass_pane orange_tulip oxeye_daisy obsidian fire
    anvil chipped_anvil damaged_anvil
'''.split())


def name(state):
    return state.partition('[')[0]


def visual_followup(block):
    namespace, _, path = block.partition(':')
    return namespace == 'minecraft' and (
        path in {'flower_pot', 'sea_pickle', 'melon', 'bookshelf', 'chiseled_bookshelf', 'sponge', 'wet_sponge', 'lever'}
        or path.startswith('potted_') or path.endswith(('_button', '_carpet'))
    )


def native_rules(jar, registry, sources=SOURCES):
    vanilla = strict_json(VANILLA_STATES.read_bytes())['blocks']
    maps = catalogue(jar)
    with ZipFile(jar) as archive:
        assets = set(archive.namelist())
    return {source: native_rule(source, vanilla, maps, assets, registry) for source in sorted(sources)}


def native_rule(source, vanilla, maps, assets, registry):
    if source not in maps:
        raise ValueError(f'No packaged native replacement for the occupied block {source}')
    target, = maps[source]
    if 'assets/arcana/blockstates/' + target.split(':', 1)[1] + '.json' not in assets:
        raise ValueError(f'Missing packaged blockstate for {target}')
    observed = registry['blocks'][target]
    expected = vanilla[source]
    states = frozenset(expected['states'])
    if (observed['codec_roundtrip'] is not True or observed['native_class'] != expected['class']
            or observed['construction']['source'] != source
            or set(observed['states']) != {target + state[len(source):] for state in states}
            or observed['default_state'] != target + expected['default_state'][len(source):]):
        raise ValueError(f'Native state space does not match {source} -> {target}')
    _, _, defaults = parse_state(expected['default_state'])
    return target, defaults, states


def target_state(saved, rules):
    _, source, props = parse_state(saved)
    target, defaults, states = rules[source]
    if canonical(source, defaults | props) not in states:
        raise ValueError(f'Unrecognized property combination {saved}')
    return target + saved[len(source):]


def tick_wire(fields):
    ticks = fields.get(b'block_ticks')
    return encode_nbt((b'', nbt_compound({b'ticks': ticks}))) if ticks is not None else None


def transform(payload, position, external, rules, exact_states=None):
    chunk = decode_chunk(payload, position)
    edits, cells = {}, Counter()
    for sy, section in chunk.sections.items():
        if not section.states or not any(name(s) in rules for s in section.states):
            continue
        counts = occupancy(len(section.states), section.packed, section.padded, True)
        selected = {index: (section.states[index], count) for index, (count, _) in counts.items()
                    if name(section.states[index]) in rules
                    and (exact_states is None or section.states[index] in exact_states)}
        if not selected:
            continue
        if chunk.version != 5023 or external or not _wire(chunk, section, position):
            raise ValueError(f'Occupied sample state in unsupported chunk {position}, section {sy}')
        palette = palette_items(section.tag)
        edits[sy] = {}
        for index, (saved, count) in selected.items():
            if not _entry_wire(palette[index], saved):
                raise ValueError(f'Unsupported typed palette entry {saved} at {position}, section {sy}')
            edits[sy][index] = target_state(saved, rules), None
            cells[saved] += count
    if not edits:
        return None, cells, 0

    before = unrelated_nbt(chunk, edits)
    originals = []
    for tick in members(chunk.fields.get(b'block_ticks'), 10):
        fields = compound(tick)
        x, y, z = (integer(fields.get(key)) for key in (b'x', b'y', b'z'))
        if (x // 16, z // 16) != position or y // 16 not in edits:
            continue
        section = chunk.sections[y // 16]
        cell = (y & 15) * 256 + (z & 15) * 16 + (x & 15)
        index = index_at(section.packed, len(section.states), section.padded, cell)
        ident = fields.get(b'i')
        if index not in edits[y // 16] or ident is None or ident.kind != 8:
            continue
        reference = ident.value()
        if ':' not in reference:
            reference = 'minecraft:' + reference
        if reference == name(section.states[index]):
            originals.append((ident, ident.data))
            ident.data = name(edits[y // 16][index][0]).encode('ascii')
    expected_ticks = tick_wire(chunk.fields)
    for sy, changes in edits.items():
        rewrite_section(chunk.sections[sy], changes, chunk.version)
    replacement = encode_nbt(chunk.root)
    for tag, old in originals:
        tag.data = old
    result = decode_chunk(replacement, position)
    if expected_ticks != tick_wire(result.fields) or replacement == payload or encode_nbt(result.root) != replacement:
        raise ValueError(f'Typed sample rewrite did not round-trip at {position}')
    if b'block_ticks' in chunk.fields:
        result.fields[b'block_ticks'] = chunk.fields[b'block_ticks']
    if result.sections.keys() != chunk.sections.keys() or before != unrelated_nbt(result, edits):
        raise ValueError(f'Unrelated NBT changed at {position}')
    return replacement, cells, len(originals)


def edit_regions(world, inventory, rules, changed, ticks, exact_states=None):
    directory = region_directory(world)
    snapshot = anvil_snapshot(directory)
    references = {}
    pattern = re.compile(rb'minecraft:(?:' + b'|'.join(sorted(n.split(':')[1].encode() for n in rules))
                         + rb')(?![a-z0-9_./-])')
    for number, name_ in enumerate(sorted(n for n in snapshot if REGION.fullmatch(n)), 1):
        path = CheckedRegionPath(directory / name_, snapshot, references)
        region = Region(path)
        if region.errors:
            raise ValueError(f'Invalid Anvil region {name_}')
        updates, slots = {}, {}
        for slot, chunk in region.chunks.items():
            raw = chunk.payload(path)
            if not pattern.search(raw):
                continue
            replacement, cells, updated_ticks = transform(raw, chunk.position, chunk.external, rules, exact_states)
            if replacement is not None:
                updates[slot] = replacement
                slots[str(slot)] = {'before_sha256': sha(raw), 'after_sha256': sha(replacement), 'replacements': dict(cells),
                                    'block_ticks_retargeted': updated_ticks}
                changed.update(cells)
                ticks[name_] += updated_ticks
        if number % 40 == 0:
            print(f'{number}/{len(inventory["regions"])} Hub regions checked', flush=True)
        if updates:
            image = region.rebuild(updates)
            region.verify_replacement(Region(path, raw=image), updates)
            yield Edit(HUB_REGION + name_, region.data, image, slots)
    expected = Counter({state: data['cells'] for state, data in inventory['states'].items()
                        if name(state) in rules and (exact_states is None or state in exact_states)})
    if changed != expected or references.keys() != inventory['external_files'].keys() or anvil_snapshot(directory) != snapshot:
        raise ValueError(f'Sample placement census differs from independent inventory: {(expected - changed).most_common(10)}')


def read_baseline(world, inventory_path):
    inventory, digest = read_document(artifact(inventory_path))
    observed = inventory['regions'] | inventory['external_files']
    actual = anvil_snapshot(region_directory(world))
    if (inventory['schema'] != SCHEMA or inventory['world_role'] != ROLE or inventory['complete'] is not True
            or observed.keys() != actual.keys() or any(
                any(observed[file].get(key) != value for key, value in row.items()) for file, row in actual.items())):
        raise ValueError('Baseline inventory does not describe the same Hub region bytes')
    inventory['data_versions'] = {int(version): count for version, count in inventory['data_versions'].items()}
    print(f"Verified the baseline inventory against all {len(actual):,} Hub files ({digest})", flush=True)
    return inventory


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--scope', choices=('samples', 'visual-followup'), default='samples')
    parser.add_argument('--baseline', type=Path, help='Reuse a complete inventory if all Hub region bytes match')
    for key in ('world', 'jar', 'registry', 'registry-log', 'output'):
        parser.add_argument('--' + key, type=Path, required=True)
    args = parser.parse_args()
    try:
        world, source, source_sha = open_candidate(args.world)
        output = artifact(args.output, fresh=True)
        jar, jar_sha = jar_identity(args.jar)
        registry, registry_sha = rebuild_registry(jar, args.registry, args.registry_log.absolute())
        if registry['jar_sha256'] != jar_sha:
            raise ValueError('Registry and candidate JAR differ')
        with session_lock(world, False) as lock:
            start = bound_tree(world, source, source_sha, lock)
            before = read_baseline(world, args.baseline) if args.baseline else scan_materials(world, world_role=ROLE)
            if not before['complete'] or hash_tree(world) != start:
                raise ValueError('The input Hub inventory is incomplete or the frozen world changed')
            if set(before['data_versions']) != {5023}:
                raise ValueError(f'Input Hub contains unsupported DataVersions: {before["data_versions"]}')
            selected = (SOURCES if args.scope == 'samples' else
                        {name(state) for state, row in before['states'].items()
                         if row['cells'] and visual_followup(name(state))})
            rules = native_rules(jar, registry, selected)
            changed, ticks = Counter(), Counter()
            receipt = write_regions(world, source_sha, start, edit_regions(world, before, rules, changed, ticks), lock)
            after = scan_materials(world, world_role=ROLE)
            expected = Counter({state: data['cells'] for state, data in before['states'].items()})
            for state, amount in changed.items():
                expected[state] -= amount
                expected[target_state(state, rules)] += amount
            actual = Counter({state: data['cells'] for state, data in after['states'].items()})
            if (not after['complete'] or actual != expected or before['data_versions'] != after['data_versions']
                    or tree_sha(hash_tree(world)) != receipt['after_world_sha256']):
                raise ValueError('Independent post-write census does not match the expected placement changes')
            assert_lock(world, lock)
        totals = Counter()
        examples = {}
        state_examples = {}
        for state, amount in changed.items():
            source_name = name(state)
            totals[source_name] += amount
            target = target_state(state, rules)
            example = {'state': target, 'position': after['states'][target]['example']}
            examples.setdefault(source_name, example)
            if source_name == 'minecraft:sea_pickle':
                _, _, properties = parse_state(state)
                full_state = canonical(name(target), rules[source_name][1] | properties)
                sample = state_examples.setdefault(full_state, {'state': full_state, 'position': example['position'],
                                                                 'changed_cells': 0})
                sample['changed_cells'] += amount
        result = {'scope': args.scope, 'world': world.as_posix(), 'jar_sha256': jar_sha, 'registry_sha256': registry_sha,
                  'before_world_sha256': tree_sha(start), 'after_world_sha256': receipt['after_world_sha256'],
                  'changed_regions': len(receipt['changed_regions']), 'scanned_regions': len(after['regions']),
                  'scanned_chunks': after['chunks'], 'changed_cells': changed.total(), 'block_ticks_retargeted': ticks.total(),
                  'remaining_sample_cells': sum(n for state, n in actual.items() if (
                      name(state) in rules if args.scope == 'samples' else visual_followup(name(state)))),
                  'sea_pickle_states': state_examples,
                  'families': {state: {'target': rules[state][0], 'changed_cells': totals[state],
                                       'example': examples.get(state)} for state in sorted(rules)}}
        new_file(output, json_bytes(result))
        print(f"{result['changed_cells']:,} cells replaced in {result['changed_regions']:,} regions, "
              f"{result['remaining_sample_cells']:,} target cells remaining. Report: {output}", flush=True)
    except (OSError, ValueError, RuntimeError, KeyError, BadZipFile) as error:
        parser.exit(1, f'Hub sample migration stopped: {error}\n')


if __name__ == '__main__':
    main()
