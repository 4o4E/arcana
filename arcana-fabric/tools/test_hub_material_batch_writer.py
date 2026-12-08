"""In-memory synthetic chunk tests; no Anvil or other world files are opened."""

from collections import Counter
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub_bulk_palette import index_at, palette_items, packed_width
from hub_material_batch_writer import Neighbor, Rule, transform_chunk
from migration_codec import Nbt, Tag, compound, encode_nbt, number, string
from plan_hub_extended import decode_chunk
from test_scan_hub_physical import list_section, longs, object_state, position, tags

CHUNK = (-1, 2)
AIR = 'minecraft:air'
STONE = 'minecraft:stone'
GRANITE = 'minecraft:granite'
WATER = 'minecraft:water'
POTTED = 'minecraft:potted_spruce_sapling'
FLUID_TICK = 'minecraft:flowing_water'


def target(source):
    return source.replace('minecraft:', 'arcana:hub_material/', 1)


def wrapped(value):
    return compound({b'': string(value)})


def local(p):
    return ((p[1] & 15) << 8) | (p[2] << 4) | p[0]


def world(p):
    return (CHUNK[0] * 16 + p[0], p[1], CHUNK[1] * 16 + p[2])


def record(p, **extra):
    return position(*world(p), **extra)


def section(palette, slots, sy=0):
    indices = [0] * 4096
    for p, idx in slots.items():
        indices[local(p)] = idx
    return list_section(palette, longs(indices, packed_width(len(palette)), True), sy=sy)


def chunk(*sections, version=5023, status='minecraft:full', fields=None):
    return encode_nbt((b'exact-root', compound({
        b'xPos': number(CHUNK[0]), b'zPos': number(CHUNK[1]), b'DataVersion': number(version),
        b'Status': string(status), b'sections': tags(10, *sections), **(fields or {}),
    })))


def rule(source, policy='dry', **options):
    return Rule(target(source), policy, **options)


class BatchWriterTest(unittest.TestCase):
    def test_mixed_palette_changes_only_four_exact_typed_id_strings(self):
        log = 'minecraft:stripped_oak_log[axis=z]'
        water = WATER + '[level=5]'
        mushroom = 'minecraft:brown_mushroom_block[down=false,north=true]'
        potted_at, water_at, log_at, mushroom_at = (3, 3, 3), (7, 3, 3), (11, 3, 3), (7, 8, 7)
        palette = [wrapped(AIR), object_state('minecraft:stripped_oak_log', {'axis': 'z'}),
                   object_state(WATER, {'level': '5'}), wrapped(POTTED),
                   wrapped('minecraft:brown_mushroom_block[north=true,down=false]'), wrapped(STONE),
                   compound({b'id': string('test:unknown'), b'opaque': number(91, 2)})]
        palette.extend(wrapped(f'test:unused_{n}') for n in range(10))  # 5-bit words with nonzero pad bits.
        selected = {potted_at: 3, water_at: 2, log_at: 1, mushroom_at: 4, (11, 11, 12): 6,
                    (3, 2, 3): 5, (7, 7, 7): 5}
        blocks = section(palette, selected)
        blocks.data[b'BlockLight'] = Tag(7, b'\x80\0\x7f')
        blocks.data[b'biomes'] = compound({b'palette': tags(8, string('minecraft:forest'))})
        ticks = {b'fluid_ticks': tags(10, record(water_at, i=FLUID_TICK, opaque='\0\U0001F680')),
                 b'block_ticks': tags(10, record((1, 8, 9), i='test:unknown_tick')),
                 b'block_entities': tags(10, record((1, 9, 9), id='minecraft:chest')),
                 b'opaque': Tag(5, b'\x7f\x80\x00\x01')}
        untouched = list_section([string('minecraft:basalt')], sy=-3)
        raw = chunk(blocks, untouched, fields=ticks)
        rules = {log: rule(log, positions=frozenset({world(log_at)})),
                 water: rule(water, 'free_water', neighbors=frozenset({AIR}), fluid_ticks=frozenset({FLUID_TICK})),
                 POTTED: rule(POTTED, 'potted', neighbors=frozenset({AIR}), support=frozenset({STONE})),
                 mushroom: rule(mushroom, 'ordinary', neighbors=frozenset({AIR}), support=frozenset({STONE}))}
        result, ledger = transform_chunk(raw, CHUNK, rules=rules)
        self.assertIsNotNone(result)
        self.assertEqual(ledger['changed'], Counter(dict.fromkeys(rules, 1)))
        self.assertEqual(ledger['retained']['test:unknown'], {'no_exact_rule': 1})
        self.assertEqual({row['source']: row['runs'] for row in ledger['edits']}, {
            log: ((local(log_at), 1),), water: ((local(water_at), 1),),
            POTTED: ((local(potted_at), 1),), mushroom: ((local(mushroom_at), 1),),
        })

        # Independent typed expected bytes, including original property spelling/order,
        # a custom-namespace unknown with opaque tags, tick data, float payload and padding.
        name, root = Nbt(raw).root()
        expected_section = root.data[b'sections'].data[1][0]
        expected_palette = expected_section.data[b'block_states'].data[b'palette'].data[1]
        expected_palette[1].data[b'id'] = string('arcana:hub_material/stripped_oak_log')
        expected_palette[2].data[b'id'] = string(target(WATER))
        expected_palette[3].data[b''] = string(target(POTTED))
        expected_palette[4].data[b''] = string('arcana:hub_material/brown_mushroom_block[north=true,down=false]')
        self.assertEqual(result, encode_nbt((name, root)))
        before, after = (decode_chunk(payload, CHUNK) for payload in (raw, result))
        self.assertEqual(after.sections[0].packed, before.sections[0].packed)
        self.assertTrue(after.sections[0].packed[0] & 0x80)
        for p, idx in selected.items():
            self.assertEqual(index_at(after.sections[0].packed, 17, True, local(p)), idx)

    def test_protected_occurrence_holds_whole_index_without_holding_other_entries(self):
        guarded, sibling, safe = (4, 4, 4), (6, 6, 6), (9, 9, 9)
        palette = list(map(string, (AIR, STONE, GRANITE)))
        blocks = section(palette, {guarded: 1, sibling: 1, safe: 2})
        for key, at, payload, expected in (
            (b'block_entities', guarded, {'id': 'DUMMY'}, 'block_entity'),
            (b'block_entities', (4, 5, 4), {'id': 'minecraft:chest'}, 'neighbor_block_entity'),
            (b'block_ticks', guarded, {'i': STONE}, 'pending_tick'),
            (b'fluid_ticks', (3, 4, 4), {'i': WATER}, 'neighbor_pending_tick'),
        ):
            with self.subTest(key=key, at=at):
                guard_nbt = tags(10, record(at, **payload))
                raw = chunk(blocks, fields={key: guard_nbt})
                result, ledger = transform_chunk(raw, CHUNK, rules={STONE: rule(STONE), GRANITE: rule(GRANITE)})
                self.assertEqual(ledger['retained'][STONE], {expected: 2})
                self.assertEqual(ledger['changed'], {GRANITE: 1})
                saved = decode_chunk(result, CHUNK)
                self.assertEqual(saved.sections[0].states, (AIR, STONE, target(GRANITE)))
                self.assertEqual(saved.fields[key], guard_nbt)

    def test_inert_dry_opt_in_carries_adjacent_states_and_records_byte_for_byte(self):
        source, terrain, chest = (0, 5, 5), (1, 5, 5), (0, 6, 5)
        palette = list(map(wrapped, (AIR, STONE, 'arcana:hub_block/basalt', 'minecraft:chest', GRANITE)))
        slots = {source: 1, terrain: 2, chest: 3, (8, 8, 8): 4}
        raw = chunk(section(palette, slots), fields={
            b'block_entities': tags(10, record(chest, id='minecraft:chest', opaque='carry')),
            b'block_ticks': tags(10, record(chest, i='minecraft:chest')),
            b'fluid_ticks': tags(10, record(chest, i=WATER)),
        })
        result, ledger = transform_chunk(raw, CHUNK, rules={STONE: rule(STONE)})
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][STONE], {'protected_neighbor_state': 1})
        result, ledger = transform_chunk(raw, CHUNK, rules={STONE: rule(STONE, 'inert_dry')},
                                         outside=lambda _: self.fail('inert_dry must not inspect adjacent cells'))
        self.assertEqual(ledger['changed'], {STONE: 1})
        self.assertEqual(ledger['retained'][GRANITE], {'no_exact_rule': 1})
        name, root = Nbt(raw).root()
        expected_palette = root.data[b'sections'].data[1][0].data[b'block_states'].data[b'palette'].data[1]
        expected_palette[1] = wrapped(target(STONE))
        self.assertEqual(result, encode_nbt((name, root)))

    def test_inert_dry_own_cell_guards_hold_entire_palette_index(self):
        guarded, sibling, safe = (4, 4, 4), (6, 6, 6), (9, 9, 9)
        blocks = section(list(map(string, (AIR, STONE, GRANITE))), {guarded: 1, sibling: 1, safe: 2})
        rules = {state: rule(state, 'inert_dry') for state in (STONE, GRANITE)}
        for key, payload, reason in (
            (b'block_entities', {'id': 'minecraft:chest'}, 'block_entity'),
            (b'block_entities', {'id': 'DUMMY'}, 'block_entity'),
            (b'block_ticks', {'i': STONE}, 'pending_tick'),
            (b'fluid_ticks', {'i': WATER}, 'pending_tick'),
        ):
            with self.subTest(key=key, payload=payload):
                guard_nbt = tags(10, record(guarded, **payload))
                raw = chunk(blocks, fields={key: guard_nbt})
                result, ledger = transform_chunk(raw, CHUNK, rules=rules)
                self.assertEqual(ledger['retained'][STONE], {reason: 2})
                self.assertEqual(ledger['changed'], {GRANITE: 1})
                saved = decode_chunk(result, CHUNK)
                self.assertEqual(saved.sections[0].states, (AIR, STONE, target(GRANITE)))
                self.assertEqual(saved.fields[key], guard_nbt)
        raw = chunk(blocks)
        scoped = {STONE: rule(STONE, 'inert_dry', positions=frozenset({world(guarded)}))}
        result, ledger = transform_chunk(raw, CHUNK, rules=scoped)
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][STONE], {'outside_exact_cell_selector': 2})

    def test_inert_dry_rejects_properties_selectors_and_protected_families(self):
        axis = 'minecraft:quartz_pillar[axis=y]'
        raw = chunk(section(list(map(string, (AIR, STONE, axis, WATER))),
                            {(4, 4, 4): 1, (6, 6, 6): 2, (8, 8, 8): 3}))
        for state, options in (
            (axis, {}), (STONE, {'neighbors': frozenset({AIR})}),
            (STONE, {'support': frozenset({GRANITE})}), (STONE, {'fluid_ticks': frozenset({WATER})}),
        ):
            with self.subTest(state=state, options=options), self.assertRaisesRegex(ValueError, 'inert_dry requires'):
                transform_chunk(raw, CHUNK, rules={state: rule(state, 'inert_dry', **options)})
        result, ledger = transform_chunk(raw, CHUNK, rules={WATER: rule(WATER, 'inert_dry')})
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][WATER], {'protected_source_family': 1})

    def test_boundary_and_explicit_pinned_observation(self):
        edge = (0, 5, 5)
        raw = chunk(section(list(map(string, (AIR, WATER))), {edge: 1}))
        rules = {WATER: rule(WATER, 'free_water', neighbors=frozenset({AIR}))}
        result, ledger = transform_chunk(raw, CHUNK, rules=rules)
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][WATER], {'missing_saved_neighbor_context': 1})
        seen = []

        def observe(at):
            seen.append(at)
            return Neighbor(AIR)

        result, ledger = transform_chunk(raw, CHUNK, rules=rules, outside=observe)
        self.assertEqual(seen, [world((-1, 5, 5))])
        self.assertEqual(ledger['changed'], {WATER: 1})
        self.assertEqual(palette_items(decode_chunk(result, CHUNK).sections[0].tag)[1], string(target(WATER)))
        result, ledger = transform_chunk(raw, CHUNK, rules=rules,
                                        outside=lambda _: Neighbor(AIR, (('block_tick', STONE),)))
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][WATER], {'neighbor_pending_tick': 1})
        # Dry proof can assert no state dependence at an unobserved border (not inferred air).
        dry = chunk(section(list(map(string, (AIR, STONE))), {edge: 1}))
        self.assertEqual(transform_chunk(dry, CHUNK, rules={STONE: rule(STONE)})[1]['changed'], {STONE: 1})

    def test_missing_section_and_protected_support_are_not_assumed_air(self):
        at = (6, 0, 6)
        raw = chunk(section(list(map(string, (AIR, POTTED))), {at: 1}))
        rules = {POTTED: rule(POTTED, 'potted', neighbors=frozenset({AIR}), support=frozenset({STONE}))}
        self.assertEqual(transform_chunk(raw, CHUNK, rules=rules)[1]['retained'][POTTED],
                         {'missing_saved_neighbor_context': 1})
        raw = chunk(section(list(map(string, (AIR, POTTED))), {at: 1}),
                    list_section([string('minecraft:barrier')], sy=-1))
        result, ledger = transform_chunk(raw, CHUNK, rules=rules)
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][POTTED], {'support_state_not_allowed': 1})
        # An unexplained Arcana neighbor cannot be treated as an inert substrate.
        raw = chunk(section(list(map(string, (AIR, STONE, 'arcana:unknown_support'))), {(7, 7, 7): 1, (7, 8, 7): 2}))
        self.assertEqual(transform_chunk(raw, CHUNK, rules={STONE: rule(STONE)})[1]['retained'][STONE],
                         {'protected_neighbor_state': 1})

    def test_existing_but_unverified_neighbor_is_distinct_from_a_dry_border(self):
        palette = [wrapped(AIR), wrapped(STONE), object_state('minecraft:chest', old=True)]
        raw = chunk(section(palette, {(4, 4, 4): 1, (5, 4, 4): 2}))
        result, ledger = transform_chunk(raw, CHUNK, rules={STONE: rule(STONE)})
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][STONE], {'unverified_neighbor_wire': 1})
        self.assertEqual(ledger['retained']['minecraft:chest'], {'no_exact_rule_for_protected_family': 1})

    def test_all_explicit_free_water_levels_keep_their_packed_indexes(self):
        water = [f'{WATER}[level={level}]' for level in range(16)]
        palette = [wrapped(AIR), *(object_state(WATER, {'level': str(level)}) for level in range(16))]
        locations = {(2 + 3 * (level % 4), 5, 2 + 3 * (level // 4)): level + 1 for level in range(16)}
        raw = chunk(section(palette, locations))
        rules = {state: rule(state, 'free_water', neighbors=frozenset({AIR})) for state in water}
        result, ledger = transform_chunk(raw, CHUNK, rules=rules)
        self.assertEqual(ledger['changed'], Counter(dict.fromkeys(water, 1)))
        before, after = (decode_chunk(payload, CHUNK).sections[0] for payload in (raw, result))
        self.assertEqual(after.states, (AIR, *map(target, water)))
        self.assertEqual(after.packed, before.packed)

    def test_adjacent_edits_need_exact_pre_and_post_neighborhood(self):
        one, two = (3, 3, 3), (4, 3, 3)
        raw = chunk(section(list(map(string, (AIR, WATER))), {one: 1, two: 1}), fields={
            b'fluid_ticks': tags(10, record(two, i=FLUID_TICK)),
        })
        allowed = {AIR, WATER}
        options = dict(neighbors=frozenset(allowed), fluid_ticks=frozenset({FLUID_TICK}))
        rules = {WATER: rule(WATER, 'free_water', **options)}
        result, ledger = transform_chunk(raw, CHUNK, rules=rules)
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][WATER], {'neighbor_state_not_allowed': 2})
        options['neighbors'] = frozenset(allowed | {target(WATER)})
        result, ledger = transform_chunk(raw, CHUNK, rules={WATER: rule(WATER, 'free_water', **options)})
        self.assertIsNotNone(result)
        self.assertEqual(ledger['changed'], {WATER: 2})
        options['fluid_ticks'] = frozenset({WATER})  # Not the actual tick observed.
        result, ledger = transform_chunk(raw, CHUNK, rules={WATER: rule(WATER, 'free_water', **options)})
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][WATER], {'neighbor_pending_tick': 2})

    def test_source_policies_do_not_widen_to_other_families_or_properties(self):
        values = (AIR, 'minecraft:chest[facing=north,type=single,waterlogged=false]',
                  'minecraft:birch_stairs[facing=south,half=top,shape=straight,waterlogged=false]',
                  'minecraft:oak_slab[type=top,waterlogged=true]', 'minecraft:lava[level=1]',
                  'minecraft:potted_allium', POTTED, STONE, WATER + '[level=16]', WATER + '[level=7]')
        raw = chunk(section(list(map(string, values)), {(i, 3, 3): i for i in range(1, len(values))}))
        exact_air = frozenset({AIR})
        rules = {state: rule(state) for state in values[1:6]}
        rules |= {POTTED: rule(POTTED, 'potted'), STONE: rule(STONE, 'ordinary'),
                  values[8]: rule(values[8], 'free_water', neighbors=exact_air),
                  WATER + '[level=6]': rule(WATER + '[level=6]', 'free_water', neighbors=exact_air)}
        result, ledger = transform_chunk(raw, CHUNK, rules=rules)
        self.assertIsNone(result)
        for state in values[1:6]:
            self.assertEqual(ledger['retained'][state], {'protected_source_family': 1})
        for state in (POTTED, STONE):
            self.assertEqual(ledger['retained'][state], {'missing_exact_context_policy': 1})
        self.assertEqual(ledger['retained'][values[8]], {'unverified_free_water_state': 1})
        self.assertEqual(ledger['retained'][values[9]], {'no_exact_rule_for_protected_family': 1})

    def test_inexact_rules_reject_before_edits(self):
        raw = chunk(list_section([string(STONE)], sy=0))
        state = 'minecraft:quartz_pillar[axis=y]'
        for rules in ({'minecraft:*': rule('minecraft:*')},
                      {state: Rule('arcana:hub_material/quartz_pillar[axis=x]', 'dry')},
                      {STONE: Rule('arcana:hub_material/granite', 'dry')},
                      {'arcana:hub_material/stone': Rule('arcana:hub_material/stone', 'dry')},
                      {STONE: Rule(target(STONE), 'wildcard')},
                      {STONE: rule(STONE, fluid_ticks=frozenset({WATER}))}):
            with self.subTest(rules=rules), self.assertRaises(ValueError):
                transform_chunk(raw, CHUNK, rules=rules)

    def test_coordinate_scope_and_palette_collisions_leave_packed_data_untouched(self):
        first, second = (5, 5, 5), (7, 7, 7)
        raw = chunk(section(list(map(string, (AIR, STONE))), {first: 1, second: 1}))
        result, ledger = transform_chunk(raw, CHUNK, rules={STONE: rule(STONE, positions=frozenset({world(first)}))})
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][STONE], {'outside_exact_cell_selector': 2})
        for alias in (STONE, target(STONE)):
            raw = chunk(section(list(map(string, (AIR, STONE, alias))), {first: 1}))
            result, ledger = transform_chunk(raw, CHUNK, rules={STONE: rule(STONE)})
            self.assertIsNone(result)
            self.assertEqual(ledger['retained'][STONE], {'palette_collision': 1})

    def test_historical_external_untrusted_and_malformed_data_do_not_get_rewritten(self):
        rules = {STONE: rule(STONE)}
        good = list_section([string(STONE)], sy=0)
        old_wire = list_section([object_state(STONE, old=True)], sy=0)
        for raw, external, expected in (
            (chunk(good, version=2580), False, 'unverified_data_version'),
            (chunk(good), True, 'external_chunk_read_only'),
            (chunk(good, status='minecraft:features'), False, 'chunk_is_not_full'),
            (chunk(old_wire), False, 'unverified_palette_entry_wire'),
            (chunk(good, fields={b'block_ticks': tags(10, position(0, 1, 0, i=STONE))}),
             False, 'untrusted_chunk_guards'),
        ):
            with self.subTest(expected=expected):
                result, ledger = transform_chunk(raw, CHUNK, rules=rules, external=external)
                self.assertIsNone(result)
                self.assertEqual(ledger['retained'][STONE], {expected: 4096})
        broken = section(list(map(string, (AIR, STONE))), {(5, 5, 5): 2})
        with self.assertRaisesRegex(ValueError, 'out of palette range'):
            transform_chunk(chunk(broken), CHUNK, rules=rules)
        with self.assertRaisesRegex(ValueError, 'coordinates'):
            transform_chunk(chunk(good), (0, 0), rules=rules)


if __name__ == '__main__':
    unittest.main()
