"""In-memory tests; no temporary directories, running game, or world writes."""

from collections import defaultdict
from contextlib import redirect_stderr
from hashlib import sha256
from io import StringIO
from pathlib import Path
import json
import struct
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import plan_hub_hopper_door_samples as planner
from migration_codec import Tag, compound, encode_nbt, number, string

HOPPER = planner.HOPPER
DOOR = planner.DOOR
HOPPER_RAW = HOPPER + '[facing=west,enabled=true]'
LOWER = DOOR + '[half=lower,powered=false,hinge=right,facing=north,open=false]'
UPPER = LOWER.replace('half=lower', 'half=upper')


def tag_list(kind, *items):
    return Tag(9, (kind, list(items)))


def wrapped(state):
    return compound({b'': string(state)})


def modern_section(sy, entries, unused=()):
    states = ['minecraft:air'] + list(dict.fromkeys([*entries.values(), *unused]))
    words = [0] * 256
    for pos, state in entries.items():
        word, offset = divmod(planner.cell_index(pos), 16)
        words[word] |= states.index(state) << (offset * 4)
    return compound({b'Y': number(sy, 1), b'block_states': compound({
        b'palette': tag_list(10, *map(wrapped, states)), b'data': Tag(12, struct.pack('>256Q', *words))})})


def at(pos, **fields):
    return compound({**{key: number(value) for key, value in zip((b'x', b'y', b'z'), pos)},
                     **{key.encode(): value for key, value in fields.items()}})


def hopper_entity(pos, ident=HOPPER, stocked=False):
    item = compound({b'id': string('minecraft:stone'), b'count': number(1), b'Slot': number(0, 1),
                     b'components': compound({b'minecraft:custom_data': compound({b'example': number(256, 2)})})})
    return at(pos, id=string(ident), Items=tag_list(10, *([item] if stocked else [])),
              TransferCooldown=number(7), keepPacked=number(0, 1), custom=Tag(7, b'\x00\xff'))


def tick(pos):
    return at(pos, i=string('minecraft:water'), t=number(14), p=number(0))


def payload(blocks, bes=(), block_ticks=(), fluid_ticks=(), dv=5023, chunk=(0, 0), unused=(),
            status='minecraft:full', extra_fields=None):
    sections = defaultdict(dict)
    for pos, state in blocks.items():
        sections[pos[1] // 16][pos] = state
    if unused and not sections:
        sections[0] = {}
    return encode_nbt((b'', compound({b'DataVersion': number(dv), b'xPos': number(chunk[0]), b'zPos': number(chunk[1]),
                                    b'Status': string(status), b'sections': tag_list(10, *(modern_section(sy, items, unused)
                                                                    for sy, items in sorted(sections.items()))),
                                    b'block_entities': tag_list(10, *bes), b'block_ticks': tag_list(10, *block_ticks),
                                    b'fluid_ticks': tag_list(10, *fluid_ticks), **(extra_fields or {})})))


class PlannerTests(unittest.TestCase):
    def test_hopper_preserves_exact_properties_and_entire_typed_be(self):
        pos = (-15, -20, 4)
        be = hopper_entity(pos, stocked=True)
        data = payload({pos: HOPPER_RAW}, bes=[be], chunk=(-1, 0), fluid_ticks=[tick((-14, -20, 4))])
        version, observed, (row,) = planner.read_cases(data, (-1, 0))
        self.assertEqual(version, 5023)
        self.assertEqual(observed, [(HOPPER + '[enabled=true,facing=west]', pos)])
        self.assertEqual(row['decision'], 'sample_proposal')
        self.assertEqual(row['payload_sha256'], sha256(data).hexdigest())
        self.assertTrue(row['typed_roundtrip_exact'])
        self.assertEqual(row['scheduled_ticks_at_cells'], [])
        self.assertEqual(row['tick_lists']['fluid_ticks']['tag_type'], 9)
        cell = row['cells'][0]
        self.assertEqual(cell['pos'], pos)
        self.assertEqual(cell['raw'], {'encoding': 'wrapped_string', 'text': HOPPER_RAW})
        self.assertEqual(cell['proposed_state'], 'arcana:hub_material/hopper[enabled=true,facing=west]')
        original_tag_payload = encode_nbt((b'', be))[3:]
        independently_framed_tag = b'\x0a\x00\x00\x0a\x00\x05value' + original_tag_payload + b'\x00'
        self.assertEqual(row['block_entity']['typed_nbt']['sha256'], sha256(independently_framed_tag).hexdigest())
        self.assertEqual(row['block_entity']['item_entries'], 1)
        self.assertTrue(row['block_entity']['proposed_operation'].startswith('none_'))

    def test_typed_digest_preserves_numeric_types_and_field_order(self):
        first = compound({b'a': number(7, 1), b'b': string('text')})
        second = compound({b'a': number(7, 3), b'b': string('text')})
        third = compound({b'b': string('text'), b'a': number(7, 1)})
        self.assertEqual(len({planner.typed_digest(entry)['sha256'] for entry in (first, second, third)}), 3)

    def test_hopper_holds_missing_wrong_duplicate_and_malformed_block_entities(self):
        pos = (3, 17, 1)
        correct = hopper_entity(pos)
        cases = [([], 'missing_hopper_block_entity'), ([hopper_entity(pos, 'minecraft:chest')], 'wrong_hopper_block_entity_type'),
                 ([correct, correct], 'duplicate_hopper_block_entity'),
                 ([at(pos, id=string(HOPPER), TransferCooldown=number(7))], 'unverified_hopper_block_entity_shape')]
        for entities, reason in cases:
            with self.subTest(reason=reason):
                _, _, (row,) = planner.read_cases(payload({pos: HOPPER_RAW}, bes=entities), (0, 0))
                self.assertEqual(row['reasons'], [reason])
                self.assertNotIn('proposed_state', row['cells'][0])
                self.assertEqual(len(row.get('unaccepted_block_entities', ())), len(entities))

    def test_hopper_name_only_and_partial_are_not_defaulted(self):
        pos = (10, 0, 0)
        for state in (HOPPER, HOPPER + '[enabled=true]'):
            with self.subTest(state=state):
                _, _, (row,) = planner.read_cases(payload({pos: state}, bes=[hopper_entity(pos)]), (0, 0))
                self.assertEqual(row['reasons'], ['source_properties_not_explicit_and_complete'])
                self.assertNotIn('proposed_state', row['cells'][0])
                self.assertIsNotNone(row['block_entity']['typed_nbt'])

    def test_door_together_across_section_boundary(self):
        lo, hi = (1, 15, 3), (1, 16, 3)
        _, observed, (row,) = planner.read_cases(payload({hi: UPPER, lo: LOWER}), (0, 0))
        self.assertEqual(len(observed), 2)
        self.assertTrue(row['atomic_pair'])
        self.assertEqual(row['decision'], 'sample_proposal')
        self.assertEqual([c['pos'] for c in row['cells']], [lo, hi])
        self.assertEqual([c['section_y'] for c in row['cells']], [0, 1])
        for evidence, expected in zip(row['cells'], ('lower', 'upper')):
            self.assertTrue(evidence['proposed_state'].startswith('arcana:hub_material/spruce_door['))
            self.assertEqual(planner.parse_state(evidence['proposed_state'])[2], evidence['properties'])
            self.assertEqual(evidence['properties']['half'], expected)

    def test_door_does_not_fill_defaults_or_infer_an_absent_half(self):
        lo, hi = (2, 1, 3), (2, 2, 3)
        _, _, rows = planner.read_cases(payload({lo: DOOR, hi: UPPER}), (0, 0))
        self.assertEqual([r['reasons'] for r in rows], [['source_properties_not_explicit_and_complete'],
                                                      ['partner_properties_not_explicit_and_complete']])
        self.assertEqual(rows[1]['partner']['observed']['source_state'], DOOR)
        _, _, (row,) = planner.read_cases(payload({lo: LOWER}, unused=(UPPER,)), (0, 0))
        self.assertEqual(row['reasons'], ['missing_saved_door_partner'])
        self.assertEqual(row['partner']['observed']['source_state'], 'minecraft:air')
        self.assertEqual(row['partner']['lookup'], 'stored_cell')
        _, _, (row,) = planner.read_cases(payload({(2, 15, 3): LOWER}), (0, 0))
        self.assertEqual(row['reasons'], ['missing_saved_door_partner'])
        self.assertEqual(row['partner']['lookup'], 'section_not_stored')
        self.assertIsNone(row['partner']['observed'])

    def test_door_mismatch_never_emits_half_proposal(self):
        lo, hi = (2, 1, 3), (2, 2, 3)
        _, _, rows = planner.read_cases(payload({lo: LOWER, hi: UPPER.replace('hinge=right', 'hinge=left')}), (0, 0))
        self.assertEqual(len(rows), 2)
        self.assertTrue(all(r['reasons'] == ['partner_half_or_properties_mismatch'] for r in rows))
        self.assertTrue(all('proposed_state' not in r['cells'][0] for r in rows))

    def test_protected_tick_or_be_holds_whole_door_and_hopper(self):
        lo, hi, hp = (2, 1, 3), (2, 2, 3), (4, 1, 8)
        _, _, (door, hopper) = planner.read_cases(payload({lo: LOWER, hi: UPPER, hp: HOPPER_RAW},
            bes=[at(lo, id=string('DUMMY')), hopper_entity(hp)], block_ticks=[tick(hp)], fluid_ticks=[tick(hi)]), (0, 0))
        self.assertTrue(door['atomic_pair'])
        self.assertEqual(len(door['cells']), 2)
        self.assertEqual(door['reasons'], ['protected_scheduled_tick', 'unexpected_door_block_entity'])
        self.assertEqual(door['scheduled_ticks_at_cells'][0]['pos'], hi)
        self.assertEqual(hopper['reasons'], ['protected_scheduled_tick'])
        self.assertEqual(hopper['scheduled_ticks_at_cells'][0]['list'], 'block_ticks')
        self.assertTrue(all('proposed_state' not in cell for row in (door, hopper) for cell in row['cells']))

    def test_bad_tick_layout_fails_closed(self):
        pos = (3, 1, 4)
        for tick_input, extra_fields, reason in (
            ([at(pos, x=number(3, 2))], None, 'unreadable_guard_records'),
            ([tick((33, 1, 4))], None, 'misplaced_guard_record'),
            ([], {b'ToBeTicked': tag_list(0)}, 'legacy_guard_layout_in_current_chunk'),
        ):
            with self.subTest(reason=reason):
                _, _, (row,) = planner.read_cases(payload({pos: HOPPER_RAW}, bes=[hopper_entity(pos)],
                    block_ticks=tick_input, extra_fields=extra_fields), (0, 0))
                self.assertEqual(row['reasons'], [reason])

    def test_noncurrent_has_census_only_and_unused_palette_never_emits(self):
        pos = (1, 2, 3)
        version, observed, rows = planner.read_cases(payload({pos: LOWER}, dv=2578), (0, 0))
        self.assertEqual(version, 2578)
        self.assertEqual(len(observed), 1)
        self.assertEqual(rows, [])
        self.assertEqual(planner.read_cases(payload({}, unused=(HOPPER_RAW, LOWER, UPPER)), (0, 0)), (5023, [], []))

    def test_unverified_full_layout_held(self):
        pos = (1, 2, 3)
        _, _, (row,) = planner.read_cases(payload({pos: HOPPER_RAW}, bes=[hopper_entity(pos)],
                                                  status='minecraft:carved'), (0, 0))
        self.assertEqual(row['reasons'], ['external_or_unverified_current_full_wire_layout'])

    def test_drift_in_region_outside_decode_scope_rejects_report(self):
        files = {'r.0.0.mca': {'path': 'r.0.0.mca', 'position': [0, 0], 'bytes': 42, 'sha256': 'a' * 64}}
        inventory = {'world': planner.QA_WORLD.as_posix(), 'dimension': planner.DIMENSION,
                     'world_role': 'verified_post_1_6_qa_reopen', 'complete': True, 'sha256_verified_pre_post': True,
                     'read_errors': [], 'external_files': {}, 'regions': files, 'states': {}}
        crosscheck = {'read_errors': [], 'by_region': {'r.0.0.mca': {'states': {}}}}
        drift = {'r.0.0.mca': dict(files['r.0.0.mca'], sha256='b' * 64)}
        with (patch.object(planner, 'read_pin', side_effect=[json.dumps(inventory), json.dumps(crosscheck)]),
              patch.object(planner, 'target_evidence'), patch.object(planner, 'validate_qa_world'),
              patch.object(planner, 'region_directory'),
              patch.object(planner, 'anvil_snapshot', side_effect=[files, drift]) as snapshot,
              self.assertRaisesRegex(ValueError, 'Anvil files differ from the pinned')):
            planner.scan(1)
        self.assertEqual(snapshot.call_count, 2)

    def test_cli_has_no_world_output_or_apply_option(self):
        for args in (['--world', 'elsewhere'], ['--output', 'elsewhere'], ['--apply'], ['--samples-per-outcome', '11']):
            with self.subTest(args=args), redirect_stderr(StringIO()), self.assertRaises(SystemExit) as error:
                planner.main(args)
            self.assertEqual(error.exception.code, 2)


if __name__ == '__main__':
    unittest.main()
