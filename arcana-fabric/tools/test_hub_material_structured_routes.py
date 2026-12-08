"""Synthetic-only hopper and paired-door tests; no world files are opened."""

from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from hub_material_structured_routes import transform_chunk
from migration_codec import Nbt, encode_nbt, number, string
from plan_hub_extended import decode_chunk
from scan_hub_physical import parse_state
from test_plan_hub_hopper_door_samples import (
    DOOR, HOPPER, HOPPER_RAW, LOWER, UPPER, at, hopper_entity, payload, tag_list, tick, wrapped,
)


def rule(raw):
    source = parse_state(raw)[0]
    return source, source.replace('minecraft:', 'arcana:hub_material/', 1)


RULES = dict(map(rule, (HOPPER_RAW, LOWER, UPPER)))
HOPPER_STATE, LOWER_STATE, UPPER_STATE = (parse_state(raw)[0] for raw in (HOPPER_RAW, LOWER, UPPER))


class StructuredRoutesTest(unittest.TestCase):
    def test_stocked_hopper_and_cross_section_door_preserve_every_other_byte(self):
        pos, lower, upper = (-15, -20, 4), (-13, -17, 6), (-13, -16, 6)
        chunk_pos = (-1, 0)
        stored = hopper_entity(pos, stocked=True)
        raw = payload({pos: HOPPER_RAW, lower: LOWER, upper: UPPER}, bes=[stored], chunk=chunk_pos,
                      fluid_ticks=[tick((-14, -20, 4))], extra_fields={b'opaque': string('\0\U0001F680')})
        result, ledger = transform_chunk(raw, chunk_pos, rules=RULES)
        self.assertEqual(ledger['changed'], dict.fromkeys(RULES, 1))
        self.assertEqual(ledger['door_pairs'], [(lower, upper)])
        self.assertEqual(ledger['retained'], {})
        self.assertEqual({edit['section_y'] for edit in ledger['edits']}, {-2, -1})
        root_name, root = Nbt(raw).root()
        expected = {HOPPER_RAW, LOWER, UPPER}
        for section in root.data[b'sections'].data[1]:
            palette = section.data[b'block_states'].data[b'palette'].data[1]
            for idx, entry in enumerate(palette):
                text = entry.data[b''].value()
                if text in expected:
                    palette[idx] = wrapped(text.replace('minecraft:', 'arcana:hub_material/', 1))
        self.assertEqual(result, encode_nbt((root_name, root)))
        self.assertEqual(decode_chunk(result, chunk_pos).fields[b'block_entities'], tag_list(10, stored))

    def test_malformed_or_unproven_hoppers_hold_the_entire_shared_index(self):
        hp, other = (2, 2, 3), (6, 2, 3)
        good = hopper_entity(hp, stocked=True)
        cases = (
            ((), (), 'missing_hopper_block_entity'),
            ((hopper_entity(other, 'minecraft:chest'),), (), 'wrong_hopper_block_entity_type'),
            ((hopper_entity(other, 'DUMMY'),), (), 'wrong_hopper_block_entity_type'),
            ((hopper_entity(other), hopper_entity(other)), (), 'duplicate_hopper_block_entity'),
            ((at(other, id=string(HOPPER), Items=tag_list(10), TransferCooldown=number(7, 2)),), (),
             'unverified_hopper_block_entity_shape'),
            ((at(other, id=string(HOPPER), Items=tag_list(8, string('bad')), TransferCooldown=number(7)),), (),
             'unverified_hopper_block_entity_shape'),
            ((hopper_entity(other),), (tick(other),), 'protected_scheduled_tick'),
        )
        for bes, ticks, reason in cases:
            with self.subTest(reason=reason):
                raw = payload({hp: HOPPER_RAW, other: HOPPER_RAW}, bes=(good, *bes), block_ticks=ticks)
                result, ledger = transform_chunk(raw, (0, 0), rules=RULES)
                self.assertIsNone(result)
                self.assertEqual(ledger['retained'][HOPPER_STATE], {reason: 2})

    def test_door_shared_indexes_propagate_holds_across_sections(self):
        a, b, c = (1, 15, 1), (2, 3, 2), (4, 3, 4)
        au, bu, cu = (1, 16, 1), (2, 4, 2), (4, 4, 4)
        good_lower, good_upper = LOWER.replace('right', 'left'), UPPER.replace('right', 'left')
        raw = payload({a: LOWER, au: UPPER, b: LOWER, bu: UPPER, c: good_lower, cu: good_upper},
                      fluid_ticks=[tick(bu)])
        rules = RULES | dict(map(rule, (good_lower, good_upper)))
        result, ledger = transform_chunk(raw, (0, 0), rules=rules)
        self.assertEqual(ledger['door_pairs'], [(c, cu)])
        self.assertEqual(ledger['retained'][LOWER_STATE], {'atomic_partner_index_held': 2})
        self.assertEqual(ledger['retained'][UPPER_STATE], {'protected_scheduled_tick': 1, 'atomic_partner_index_held': 1})
        before, after = (decode_chunk(data, (0, 0)) for data in (raw, result))
        self.assertEqual(before.fields[b'fluid_ticks'], after.fields[b'fluid_ticks'])
        self.assertEqual(before.sections[1].packed, after.sections[1].packed)
        self.assertEqual(before.sections[1].states, after.sections[1].states)

    def test_door_missing_incoherent_or_uncertified_half_never_changes(self):
        lower, upper = (2, 15, 3), (2, 16, 3)
        alternate = UPPER.replace('open=false', 'open=true')
        for blocks, rules, bes, reason in (
            ({lower: LOWER}, RULES, (), 'missing_saved_door_partner'),
            ({lower: LOWER, upper: DOOR}, RULES, (), 'partner_properties_not_explicit_and_complete'),
            ({lower: LOWER, upper: alternate}, RULES | dict([rule(alternate)]), (), 'partner_half_or_properties_mismatch'),
            ({lower: LOWER, upper: UPPER}, {LOWER_STATE: RULES[LOWER_STATE]}, (), 'atomic_partner_index_held'),
            ({lower: LOWER, upper: UPPER}, RULES, (at(lower, id=string('DUMMY')),), 'unexpected_door_block_entity'),
            ({lower: LOWER, upper: rule(UPPER)[1]}, RULES, (), 'missing_saved_door_partner'),
        ):
            with self.subTest(reason=reason):
                raw = payload(blocks, bes=bes, unused=(UPPER,))
                result, ledger = transform_chunk(raw, (0, 0), rules=rules)
                self.assertIsNone(result)
                self.assertEqual(ledger['retained'][LOWER_STATE], {reason: 1})
                self.assertEqual(ledger['door_pairs'], [])

    def test_existing_target_palette_collision_holds_both_halves(self):
        lower, upper = (3, 15, 2), (3, 16, 2)
        raw = payload({lower: LOWER, upper: UPPER}, unused=(RULES[UPPER_STATE],))
        result, ledger = transform_chunk(raw, (0, 0), rules=RULES)
        self.assertIsNone(result)
        self.assertEqual(ledger['retained'][LOWER_STATE], {'atomic_partner_index_held': 1})
        self.assertEqual(ledger['retained'][UPPER_STATE], {'palette_collision': 1})

    def test_current_owned_guard_layout_and_exact_complete_states_are_required(self):
        hp = (4, 6, 4)
        fixtures = (
            (payload({hp: HOPPER_RAW}, dv=2580), False, HOPPER_STATE, 'unverified_data_version'),
            (payload({hp: HOPPER_RAW}), True, HOPPER_STATE, 'external_chunk_read_only'),
            (payload({hp: HOPPER_RAW}, status='minecraft:features'), False, HOPPER_STATE, 'chunk_is_not_full'),
            (payload({hp: HOPPER_RAW}, bes=[hopper_entity((20, 6, 4))]), False, HOPPER_STATE, 'misplaced_guard_record'),
            (payload({hp: HOPPER_RAW}, extra_fields={b'fluid_ticks': number(0)}), False, HOPPER_STATE,
             'unreadable_guard_records'),
            (payload({hp: HOPPER_RAW}, extra_fields={b'ToBeTicked': tag_list(0)}), False, HOPPER_STATE,
             'legacy_guard_layout_in_current_chunk'),
            (payload({hp: HOPPER}, bes=[hopper_entity(hp)]), False, HOPPER, 'source_properties_not_explicit_and_complete'),
        )
        for raw, external, state, reason in fixtures:
            with self.subTest(reason=reason):
                result, ledger = transform_chunk(raw, (0, 0), rules=RULES, external=external)
                self.assertIsNone(result)
                self.assertEqual(ledger['retained'][state], {reason: 1})

    def test_rule_validation_rejects_noncanonical_defaults_and_changes_to_properties(self):
        raw = payload({})
        for rules in ({HOPPER_RAW: RULES[HOPPER_STATE]}, {HOPPER: 'arcana:hub_material/hopper'},
                      {LOWER_STATE: RULES[UPPER_STATE]}, {UPPER_STATE: 'arcana:elsewhere' + UPPER_STATE[len(DOOR):]},
                      {'minecraft:stone': 'arcana:hub_material/stone'}):
            with self.subTest(rules=rules), self.assertRaises(ValueError):
                transform_chunk(raw, (0, 0), rules=rules)


if __name__ == '__main__':
    unittest.main()
