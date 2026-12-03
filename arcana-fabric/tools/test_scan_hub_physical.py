"""Synthetic Anvil coverage for the read-only physical hub scanner."""

import gzip
import io
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))  # Run with Python -IB.
from migration_codec import Tag, compound, encode_nbt, number, string
import scan_hub_physical as scan


def tags(kind, *items):
    return Tag(9, (kind, list(items)))


def longs(values, width, padded):
    if padded:
        floor = 64 // width
        words = [0] * ((len(values) + floor - 1) // floor)
        for idx, value in enumerate(values):
            words[idx // floor] |= value << ((idx % floor) * width)
        # Padding bits must never be decoded as cells.
        if 64 % width:
            for idx in range(len(words)):
                words[idx] |= 1 << 63
    else:
        words = [0] * ((len(values) * width) // 64)
        for idx, value in enumerate(values):
            word, shift = divmod(idx * width, 64)
            words[word] |= (value << shift) & ((1 << 64) - 1)
            if shift + width > 64:
                words[word + 1] |= value >> (64 - shift)
    return Tag(12, b''.join(struct.pack('>Q', word) for word in words))


def list_section(palette, data=None, sy=-3):
    nested = {b'palette': tags(palette[0].kind, *palette)}
    if data is not None:
        nested[b'data'] = data
    return compound({b'Y': number(sy, 1), b'block_states': compound(nested)})


def object_state(name, properties=None, old=False):
    entry = {b'Name' if old else b'id': string(name)}
    if properties is not None:
        entry[b'Properties' if old else b'properties'] = compound({k.encode(): string(v) for k, v in properties.items()})
    return compound(entry)


def position(x, y, z, **extra):
    return compound({**{b'x': number(x), b'y': number(y), b'z': number(z)},
                     **{k.encode(): string(v) for k, v in extra.items()}})


def write_region(path, entries):
    header = bytearray(8192)
    sectors = []
    offset = 2
    for (cx, cz), fields in sorted(entries.items()):
        root = fields if b'Level' in fields else {b'xPos': number(cx), b'zPos': number(cz),
            b'DataVersion': number(5023), b'Status': string('minecraft:full'), **fields}
        payload = zlib.compress(encode_nbt((b'', compound(root))))
        sector = struct.pack('>IB', len(payload) + 1, 2) + payload
        sector += bytes(-len(sector) % 4096)
        count = len(sector) // 4096
        struct.pack_into('>I', header, 4 * ((cz & 31) * 32 + (cx & 31)), (offset << 8) | count)
        sectors.append(sector)
        offset += count
    path.write_bytes(header + b''.join(sectors))


class PackingTests(unittest.TestCase):
    def test_actual_modern_mixed_entries_and_padded_indices(self):
        palette = [compound({b'': string('minecraft:air')}), object_state('minecraft:oak_stairs', {'facing': 'west', 'half': 'top'})]
        palette += [compound({b'': string(f'minecraft:unused_{i}')}) for i in range(15)]
        values = [0] * 4096
        for idx in (11, 12, 23, 4095):
            values[idx] = 1
        sy, states, packed, padded = scan.section_data(list_section(palette, longs(values, 5, True)), 5023)
        self.assertEqual(sy, -3)
        self.assertEqual(states[1], 'minecraft:oak_stairs[facing=west,half=top]')
        self.assertEqual(scan.occupied(states, packed, padded), {0: (4092, 0), 1: (4, 11)})
        self.assertEqual(scan.xyz(-1, -2, -3, 4095), [-1, -33, -17])
        self.assertEqual(scan.selected_runs(states, packed, padded, {1}), {1: [(11, 2), (23, 1), (4095, 1)]})

    def test_legacy_contiguous_straddles_a_long(self):
        states = [object_state(f'minecraft:block_{i}', old=True) for i in range(17)]
        values = [0] * 4096
        values[12] = values[4095] = 16  # Index 12 spans bits 60..64.
        section = compound({b'Y': number(-1, 1), b'Palette': tags(10, *states), b'BlockStates': longs(values, 5, False)})
        _, palette, packed, padded = scan.section_data(section, 1631)
        self.assertFalse(padded)
        self.assertEqual(scan.occupied(palette, packed, padded), {0: (4094, 0), 16: (2, 12)})
        self.assertEqual(scan.selected_runs(palette, packed, padded, {16}), {16: [(12, 1), (4095, 1)]})
        with self.assertRaisesRegex(ValueError, 'padded longs'):
            scan.occupied(palette, packed, True)

    def test_single_palette_and_corrupt_indices(self):
        _, palette, packed, padded = scan.section_data(list_section([string('minecraft:barrier')]), 5023)
        self.assertEqual(scan.occupied(palette, packed, padded), {0: (4096, 0)})
        self.assertEqual(scan.selected_runs(palette, packed, padded, {0}), {0: [(0, 4096)]})
        with self.assertRaisesRegex(ValueError, 'out of palette range'):
            scan.occupied(palette, longs([0] * 4095 + [1], 4, True).data, True)
        with self.assertRaisesRegex(ValueError, 'multi-entry'):
            scan.occupied(('minecraft:air', 'minecraft:stone'), None, True)


class PlanTests(unittest.TestCase):
    def test_end_to_end_plan_publish_and_after_audit(self):
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp).resolve()
            build = project / 'build'
            original, after = project / 'original-fixtures', project / 'after-fixtures'
            for directory in (build, original, after):
                directory.mkdir()
            cx, cz, sy = -5, -5, -3
            palette = [string(name) for name in ('minecraft:air', 'minecraft:stone', 'minecraft:barrier', 'minecraft:oak_slab',
                                                'minecraft:water', 'minecraft:cornflower', 'minecraft:oak_stairs')]
            values = [0] * 4096
            values[:9] = (1, 2, 3, 3, 3, 4, 5, 1, 6)
            fields = {b'sections': tags(10, list_section(palette, longs(values, 4, True), sy)),
                      b'block_entities': tags(10, position(cx * 16 + 2, sy * 16, cz * 16, id='minecraft:chest')),
                      b'block_ticks': tags(10, position(cx * 16 + 3, sy * 16, cz * 16, i='minecraft:water'))}
            entries = {(x, z): {} for x in range(cx - 2, cx + 3) for z in range(cz - 2, cz + 3)}
            entries[cx, cz] = fields
            write_region(original / 'r.-1.-1.mca', entries)
            mapping_path = project / 'map.json'
            target = 'arcana:hub_block/oak_slab'
            bulk = 'arcana:hub_block/stone'
            map_json = {'blocks': {
                'minecraft:stone': {'name': bulk, 'properties': {}, 'bulk': True},
                'minecraft:oak_slab': {'name': target, 'properties': {}, 'source': 'minecraft:oak_slab[type=bottom,waterlogged=false]'},
                'minecraft:oak_stairs': {'name': target, 'properties': {}},
                'minecraft:barrier': {'name': target, 'properties': {}},
                'minecraft:cornflower': {'name': target, 'properties': {}, 'guard': 'unknown'},
            }, 'kept': {'minecraft:water': 'water'}}
            mapping_path.write_text(json.dumps(map_json), encoding='utf-8')
            inv = build / 'inventory.json'
            report = build / 'report.json'
            candidate, final = build / 'candidate.gz', build / 'final.gz'
            residual = build / 'residual.gz'
            with patch.multiple(scan, PROJECT=project, BUILD=build), patch('sys.stderr', new_callable=io.StringIO):
                self.assertEqual(scan.main(['inventory', '--region-dir', str(original), '--output', str(inv)]), 0)
                baseline = scan.load_json(inv)
                self.assertEqual(baseline['states']['minecraft:stone'], 2)
                self.assertEqual(baseline['read_errors'], [])
                paths = scan.region_paths(original, None)
                result = scan.plan_regions(paths, mapping_path, baseline, candidate, residual, report)
                self.assertEqual(result['planned_count'], 1)
                self.assertEqual(result['planned_by_region'], {'r.-1.-1.mca': 1})
                self.assertEqual(result['bulk_routed_count'], 2)
                self.assertEqual(result['residual_count'], 6)
                self.assertEqual(result['guard_records_on_matching_positions'], {'block_entity': 1, 'stale_block_tick': 1})
                with gzip.open(candidate, 'rt', encoding='utf-8') as stream:
                    self.assertEqual(stream.read().splitlines(), [scan.HEADER,
                        f'{cx}\t{cz}\t{sy}\tminecraft:oak_slab[type=bottom,waterlogged=false]\t{target}\t4:1'])
                with gzip.open(residual, 'rt', encoding='utf-8') as stream:
                    holds = stream.read()
                    self.assertIn('minecraft:oak_slab\tstale_block_tick\t3:1', holds)
                    self.assertIn('minecraft:oak_stairs\tprotected_live_connection\t8:1', holds)
                with self.assertRaisesRegex(ValueError, 'reviewed count'):
                    scan.publish_plan(report, final, 2)
                self.assertIn('-Darcana.hubBlocks.expected=1', scan.publish_plan(report, final, 1))
                # Count exact runtime test target and allow separate bulk contributions.
                values[0] = values[7] = 8
                values[4] = 7
                palette += [string(target), string(bulk)]
                entries[cx, cz] = {b'sections': tags(10, list_section(palette, longs(values, 4, True), sy))}
                write_region(after / 'r.-1.-1.mca', entries)
                right = scan.audit_regions(scan.region_paths(after, None), scan.load_json(report), final,
                                           {'applied_by_target': {bulk: 2}})
                self.assertTrue(right['passed'])
                self.assertEqual(right['verified_planned_cells'], 1)
                self.assertEqual(right['target_count_deltas'][bulk], 2)
                self.assertEqual(right['target_count_deltas'][target], 1)
                # Same global target counts but one wrong coordinate must fail.
                values[4], values[10] = values[10], values[4]
                entries[cx, cz] = {b'sections': tags(10, list_section(palette, longs(values, 4, True), sy))}
                write_region(after / 'r.-1.-1.mca', entries)
                wrong = scan.audit_regions(scan.region_paths(after, None), scan.load_json(report), final,
                                           {'applied_by_target': {bulk: 2}})
                self.assertFalse(wrong['passed'])
                self.assertEqual(wrong['unexplained_target_count_deltas'], {})
                self.assertEqual(wrong['exact_cell_mismatch_representatives'][0]['pos'], [-76, -48, -80])

    def test_context_guards_require_positive_artificial_evidence(self):
        pos = (-32, 32, -1)
        x, y, z = pos
        below = x, y - 1, z
        around = {below: 'minecraft:cut_sandstone'}
        at = lambda x, y, z: around.get((x, y, z), 'minecraft:air')
        self.assertIsNone(scan.context_reason('crop', 'minecraft:wheat[age=0]', pos, at))
        around[below] = 'minecraft:farmland[moisture=7]'
        self.assertEqual(scan.context_reason('crop', 'minecraft:wheat[age=0]', pos, at), 'context_plant_substrate_or_unknown')
        around[below] = 'minecraft:soul_sand'
        self.assertTrue(scan.context_reason('crop', 'minecraft:nether_wart[age=0]', pos, at))
        around[below] = 'minecraft:bricks'
        cane = 'minecraft:sugar_cane[age=0]'
        self.assertIsNone(scan.context_reason('sugar_cane', cane, pos, at))
        around[x, y + 1, z] = cane
        self.assertEqual(scan.context_reason('sugar_cane', cane, pos, at), 'context_sugar_cane_column_or_unknown')
        del around[x, y + 1, z]
        around[x + 1, y - 1, z] = 'minecraft:water'
        self.assertEqual(scan.context_reason('sugar_cane', cane, pos, at), 'context_sugar_cane_water_or_unknown')
        coral = 'minecraft:dead_tube_coral_wall_fan[facing=east,waterlogged=false]'
        self.assertEqual(scan.context_reason('dry_coral', coral, pos, at), 'context_coral_attachment_or_unknown')
        around[x - 1, y, z] = 'minecraft:cyan_concrete'
        self.assertIsNone(scan.context_reason('dry_coral', coral, pos, at))
        around[x, y, z + 1] = None
        self.assertEqual(scan.context_reason('dry_coral', coral, pos, at), 'context_coral_not_proven_dry')
        self.assertEqual(scan.context_reason('piston', 'minecraft:piston[facing=east]', pos, at), 'context_guard_unverified')
        around.clear()
        cocoa = 'minecraft:cocoa[age=0,facing=east]'
        around[x - 1, y, z] = 'minecraft:bricks'  # Cocoa must not use wall coral's facing convention.
        self.assertEqual(scan.context_reason('cocoa', cocoa, pos, at), 'context_cocoa_attachment_or_unknown')
        around[x + 1, y, z] = 'minecraft:jungle_log[axis=y]'
        self.assertEqual(scan.context_reason('cocoa', cocoa, pos, at), 'context_cocoa_attachment_or_unknown')
        around[x + 1, y, z] = 'minecraft:stone_bricks'
        self.assertIsNone(scan.context_reason('cocoa', cocoa, pos, at))
        around[x - 1, y - 1, z - 1] = cocoa
        self.assertEqual(scan.context_reason('cocoa', cocoa, pos, at), 'context_cocoa_group_growth_water_or_unknown')

    def test_raw_root_header_requires_exact_names_types_and_version(self):
        pos = -7, -29
        fields = {b'xPos': number(pos[0]), b'zPos': number(pos[1]), b'DataVersion': number(5023),
                  b'Status': string('minecraft:full')}
        self.assertEqual(scan.writer_root_header(fields, pos), 'compatible')
        self.assertEqual(scan.writer_root_header(fields | {b'xPos': number(-7, 2)}, pos), 'wrong_root_tag_type:xPos')
        self.assertEqual(scan.writer_root_header(fields | {b'zPos': number(-28)}, pos), 'root_position_mismatch')
        self.assertEqual(scan.writer_root_header(fields | {b'DataVersion': number(5024)}, pos), 'root_data_version_out_of_range')
        self.assertEqual(scan.writer_root_header({k: v for k, v in fields.items() if k != b'Status'}, pos),
                         'missing_root_fields:Status')
        self.assertEqual(scan.writer_root_header({b'DataVersion': number(2578), b'Level': compound(fields)}, pos),
                         'legacy_level_wrapper')

    def test_full_legacy_target_and_full_outer_halo_are_retained(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp).resolve()
            cx, cz, sy = -7, -29, 0
            path = directory / 'r.-1.-1.mca'
            section = list_section([string('minecraft:oak_slab')], sy=sy)
            old_section = compound({b'Y': number(sy, 1), b'Palette': tags(10, object_state('minecraft:oak_slab', old=True))})
            entries = {(x, z): {} for x in range(cx - 2, cx + 3) for z in range(cz - 2, cz + 3)}
            rules = {'minecraft:oak_slab': ('minecraft:oak_slab', 'arcana:hub_block/slab', None, False)}
            for bad_position, reason in (((cx, cz), 'unsupported_root_header_target'),
                                         ((cx + 2, cz + 2), 'unsupported_root_header_halo')):
                with self.subTest(reason=reason), patch('sys.stderr', new_callable=io.StringIO):
                    shape = dict(entries)
                    shape[cx, cz] = {b'sections': tags(10, section)}
                    x, z = bad_position
                    old_fields = {b'xPos': number(x), b'zPos': number(z), b'Status': string('full')}
                    if bad_position == (cx, cz):
                        old_fields[b'Sections'] = tags(10, old_section)
                    shape[bad_position] = {b'DataVersion': number(2578), b'Level': compound(old_fields)}
                    write_region(path, shape)
                    inv = scan.inventory([path])
                    self.assertEqual(inv['read_errors'], [])
                    self.assertEqual(inv['states'], {'minecraft:oak_slab': 4096})
                    self.assertEqual(inv['writer_root_header_counts'], {'compatible': 24, 'legacy_level_wrapper': 1})
                    inv.update(region_directory=str(directory), region_snapshot=scan.region_snapshot(directory))
                    statuses, headers = scan.persisted_preflight(inv, directory)
                    self.assertEqual(scan.unsafe_neighbors(statuses, cx, cz), [])
                    plan, residual = io.StringIO(), io.StringIO()
                    planner = scan.Planner(rules, {}, plan, residual, statuses, headers)
                    scan.inventory([path], planner)
                    result = planner.summary(inv['states'])
                    self.assertEqual(plan.getvalue(), '')
                    self.assertIn(f'{cx}\t{cz}\t{sy}\tminecraft:oak_slab\t{reason}\t0:4096', residual.getvalue())
                    self.assertEqual(result['unsupported_root_header_cells_by_reason'], {reason: 4096})
                    self.assertEqual(result['unsupported_root_header_chunks'][0]['first_failed_header'],
                                     {'chunk': bad_position, 'root_header': 'legacy_level_wrapper'})

    def test_exact_unsafe_edge_residual_and_tick_queue_nibble_order(self):
        plan, residual = io.StringIO(), io.StringIO()
        planner = scan.Planner({'minecraft:cobblestone': ('minecraft:cobblestone', 'arcana:hub_block/cobble', None, False)},
                               {}, plan, residual, {(0, 0): 'full'}, {(0, 0): 'compatible'})
        fields = {b'ToBeTicked': tags(9, tags(2, number(1 | (2 << 4) | (3 << 8), 2)))}
        planner.begin_chunk(0, 0, fields)
        planner.section(0, 0, 0, 5023, ('minecraft:cobblestone',), None, True, {0: (4096, 0)})
        result = planner.summary({'minecraft:cobblestone': 4096})
        self.assertEqual(plan.getvalue(), '')
        self.assertEqual(result['unsafe_edge_cells'], 4095)
        self.assertEqual(result['unsafe_edge_chunks'][0]['chunk'], (0, 0))
        self.assertEqual(result['guard_representatives']['queued_block_tick'][0]['pos'], [1, 2, 3])
        self.assertIn('unsafe_chunk_neighborhood\t0:561,562:3534', residual.getvalue())
        self.assertEqual(scan.unsafe_neighbors({(x, z): 'full' if max(abs(x), abs(z)) <= 1 else 'initialize_light'
                                                for x in range(-2, 3) for z in range(-2, 3)}, 0, 0), [])


if __name__ == '__main__':
    unittest.main()
