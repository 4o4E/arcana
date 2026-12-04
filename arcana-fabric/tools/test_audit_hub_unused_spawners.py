"""Typed and byte-for-byte read-only fixtures for the offline spawner audit."""

from copy import deepcopy
import gzip
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
from audit_hub_unused_spawners import (EVIDENCE, HUB, PREVIEW, audit, classify, command_refs,
                                         evidence_rows, scoped_world, unchanged_prestate)
from migration_codec import Tag, compound, encode_nbt, number, string

ITEM = 'arcana:decor/statues/knight0'
MODEL = 'arcana:hub/item/custom/statues/knight0'
LEGACY = 'arcana:floo/custom/statues/knight0'
ITEMS = {LEGACY: {'id': ITEM, 'model': MODEL}}
POS = (-1, 47, -1)
CAGE = string(PREVIEW)
POTENTIAL = 'SpawnPotentials[0].data'


def listing(kind, *entries):
    return Tag(9, (kind, list(entries)))


def expected_rows(pos=POS):
    prefix = '\t'.join(map(str, pos))
    return ''.join(f'{prefix}\t{slot}\t1547\tcustom/statues/knight0\t{LEGACY}\n'
                   for slot in ('SpawnData', POTENTIAL)).encode()


def preview():
    item = compound({b'id': string(ITEM), b'count': number(1), b'components': compound({
        b'minecraft:item_model': string(MODEL), b'minecraft:damage': number(1547), b'minecraft:unbreakable': compound()})})
    return compound({b'entity': compound({b'id': string('minecraft:armor_stand'), b'Invisible': number(1, 1),
        b'Pose': compound({b'RightArm': listing(5, number(30, 5), number(0, 5), number(0, 5))}),
        b'equipment': compound({b'mainhand': item})})})


def block_entity(pos=POS):
    return compound({**dict(zip((b'x', b'y', b'z'), map(number, pos))), b'id': string('minecraft:mob_spawner'),
        b'MaxNearbyEntities': number(0, 2), b'RequiredPlayerRange': number(0, 2), b'SpawnData': preview(),
        b'SpawnPotentials': listing(10, compound({b'data': preview(), b'weight': number(1)}))})


def section(size, palette_tag, cell=None):
    palette = [compound({b'': string('minecraft:air')})]
    palette += [compound({b'': string(f'minecraft:fixture_{n}')}) for n in range(1, size - 1)]
    palette.append(palette_tag)
    width = max(4, (size - 1).bit_length())
    per = 64 // width
    data = [0] * ((4096 + per - 1) // per)
    if cell is not None:
        index = ((cell[1] & 15) << 8) | ((cell[2] & 15) << 4) | (cell[0] & 15)
        data[index // per] |= (size - 1) << (index % per * width)
    return compound({b'Y': number(2, 1), b'block_states': compound({b'palette': listing(10, *palette),
        b'data': Tag(12, b''.join(struct.pack('>Q', d) for d in data))})})


def region(world, bes, sec):
    cx, cz = POS[0] // 16, POS[2] // 16
    path = world / f'dimensions/minecraft/witchcraft_and_wizardry/region/r.{cx//32}.{cz//32}.mca'
    path.parent.mkdir(parents=True, exist_ok=True)
    raw = encode_nbt((b'', compound({b'xPos': number(cx), b'zPos': number(cz), b'DataVersion': number(5023),
        b'block_entities': listing(10, *bes), b'sections': listing(10, sec)})))
    payload = zlib.compress(raw)
    sectors = (len(payload) + 5 + 4095) // 4096
    header = bytearray(8192)
    struct.pack_into('>I', header, 4 * ((cz % 32) * 32 + (cx % 32)), (2 << 8) | sectors)
    path.write_bytes(header + struct.pack('>IB', len(payload) + 1, 2) + payload + bytes(sectors * 4096 - len(payload) - 5))
    return path


class ClassifyTest(unittest.TestCase):
    def setUp(self):
        self.expected = evidence_rows(expected_rows())[POS]
        self.be = block_entity()

    def classification(self, tag=None, state=CAGE):
        return classify(POS, state, [self.be if tag is None else tag], self.expected, ITEMS)[0]

    def test_native_two_slot_typed_preview(self):
        result, details, _ = classify(POS, CAGE, [self.be], self.expected, ITEMS)
        self.assertEqual(result, 'verified_visual_keep')
        self.assertEqual([slot['slot'] for slot in details], ['SpawnData', POTENTIAL])
        self.assertEqual(details[0]['typed_spawn_payload_sha256'], details[1]['typed_spawn_payload_sha256'])

    def test_short_zero_is_not_int_zero_and_hash_is_typed(self):
        changed = deepcopy(self.be)
        changed.data[b'RequiredPlayerRange'] = number(0)
        self.assertEqual(self.classification(changed), 'unresolved_keep')
        self.assertNotEqual(unchanged_prestate(POS, CAGE, [self.be]), unchanged_prestate(POS, CAGE, [changed]))
        self.assertNotEqual(unchanged_prestate(POS, CAGE, [self.be]), unchanged_prestate(POS, compound({b'': CAGE}), [self.be]))

    def test_wrong_visibility_native_model_damage_or_unverified_third_slot_keeps(self):
        for mismatch in ('visibility', 'model', 'damage', 'weight_type', 'extra_slot', 'pose'):
            with self.subTest(mismatch=mismatch):
                changed = deepcopy(self.be)
                record = changed.data[b'SpawnPotentials'].data[1][0].data
                entity = record[b'data'].data[b'entity'].data
                components = entity[b'equipment'].data[b'mainhand'].data[b'components'].data
                if mismatch == 'visibility':
                    entity[b'Invisible'] = number(1)
                elif mismatch == 'model':
                    components[b'minecraft:item_model'] = string(MODEL + '_different')
                elif mismatch == 'damage':
                    components[b'minecraft:damage'] = number(1547, 2)
                elif mismatch == 'weight_type':
                    record[b'weight'] = number(1, 2)
                elif mismatch == 'extra_slot':
                    changed.data[b'SpawnPotentials'].data[1].append(compound(record))
                elif mismatch == 'pose':
                    entity[b'Pose'].data[b'RightArm'].data[1][0] = number(45, 5)
                self.assertEqual(self.classification(changed), 'unresolved_keep')

    def test_orphan_duplicate_wrong_state_and_unproven_empty_keep(self):
        self.assertEqual(self.classification(state=string('minecraft:air')), 'state_missing_or_mismatched_keep')
        self.assertEqual(self.classification(state=compound({b'Name': CAGE, b'Properties': number(0)})),
                         'state_missing_or_mismatched_keep')
        for tags in ([], [self.be, self.be]):
            self.assertEqual(classify(POS, CAGE, tags, self.expected, ITEMS)[0],
                             'block_entity_missing_duplicate_or_mismatched_keep')
        self.be.data[b'SpawnData'] = compound({b'entity': compound()})
        self.be.data[b'SpawnPotentials'] = listing(0)
        self.assertEqual(classify(POS, CAGE, [self.be], {}, ITEMS)[0], 'no_explicit_payload_keep')

    def test_tsv_duplicate_and_wrong_variant_rejected(self):
        raw = expected_rows()
        for bad in (raw + raw, raw.replace(POTENTIAL.encode(), b'SpawnPotentials[01].data')):
            with self.assertRaisesRegex(ValueError, 'invalid verified TSV row'):
                evidence_rows(bad)

    def test_command_screen_reports_reversed_box_and_clone_destination(self):
        self.assertEqual(command_refs('execute if block -1 47 -1 minecraft:spawner', {POS}),
                         [{'xyz': POS, 'signals': ['literal_xyz']}])
        self.assertEqual(command_refs('fill 2 50 2 -2 40 -2 air', {POS}),
                         [{'xyz': POS, 'signals': ['fill_absolute_cuboid']}])
        self.assertEqual(command_refs('clone 0 0 0 3 3 3 -3 45 -3', {POS}),
                         [{'xyz': POS, 'signals': ['clone_absolute_destination']}])
        self.assertEqual(command_refs('function hp:unknown_dependency', {POS}, (-1, 47, -2)),
                         [{'xyz': POS, 'signals': ['stored_command_within_16_blocks']}])

    def test_cli_scope_rejects_other_world_without_opening_it(self):
        with self.assertRaisesRegex(ValueError, 'only the nominated offline'):
            scoped_world(EVIDENCE.parent / 'not_the_snapshot/world')


class AnvilFixtureTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        base = Path(temp.name).resolve()
        self.world = base / 'offline_fixture'
        self.world.mkdir()
        self.resources = base / 'resources'
        (self.resources / 'arcana').mkdir(parents=True)
        (self.resources / 'arcana/hub-decoration-map.json').write_text(json.dumps({'items': ITEMS}), encoding='utf-8')
        self.ev = base / 'verified.tsv'
        self.ev.write_bytes(expected_rows())
        self.file_pack = self.world / 'datapacks/fixture/data/fixture/function/entry.mcfunction'
        self.file_pack.parent.mkdir(parents=True)
        self.file_pack.write_text('execute if block -1 47 -1 minecraft:spawner\nfunction hp:missing\n', encoding='utf-8')
        level = compound({b'Data': compound({b'DataPacks': compound({b'Enabled': listing(8, string('file/fixture'))})})})
        (self.world / 'level.dat').write_bytes(gzip.compress(encode_nbt((b'', level))))

    def test_cold_read_mixed_palette_negative_coords_5bit_padded_and_commands(self):
        saved = block_entity()
        cage = compound({b'': CAGE})
        command = compound({b'x': number(-2), b'y': number(47), b'z': number(-1), b'id': string('minecraft:command_block'),
                            b'Command': string('function hp:nearby')})
        region(self.world, [saved, command], section(17, cage, POS))
        before = {p: p.read_bytes() for p in self.world.rglob('*') if p.is_file()}
        result = audit(self.world, self.ev, self.resources)
        self.assertEqual(result['scan_errors'], [])
        self.assertEqual(result['counts']['verified_slots'], 2)
        self.assertEqual(result['counts']['proven_redundant'], 0)
        self.assertEqual(result['counts']['occupied_spawner_cells'], 1)
        self.assertFalse(result['apply_supported'])
        row = result['inventory'][0]
        self.assertEqual(row['xyz'], POS)
        self.assertEqual(row['typed_palette_entry']['type'], 'Compound')
        self.assertEqual(row['prestate_sha256'], unchanged_prestate(POS, cage, [saved]))
        self.assertEqual(row['disposition'], 'retain')
        profile = result['replacement_profiles'][row['profile']]
        self.assertEqual(profile['typed_block_entity_without_xyz']['value']['RequiredPlayerRange'], {'type': 'Short', 'value': 0})
        self.assertEqual(profile['next_real_block_profile']['status'], 'candidate_assets_only_not_equivalence')
        context = result['known_uses_and_commands']
        self.assertEqual(context['stored_commands_by_dimension'], {HUB: 1})
        self.assertEqual(context['defined_functions'], ['fixture:entry'])
        self.assertEqual(context['unresolved_function_references'], {'hp:nearby': 1, 'hp:missing': 1})
        self.assertEqual(row['command_signals'][0]['signals'], ['stored_command_within_16_blocks'])
        self.assertEqual(row['command_signals'][1]['signals'], ['literal_xyz'])
        self.assertEqual({p: p.read_bytes() for p in self.world.rglob('*') if p.is_file()}, before)

    def test_unused_palette_entry_and_duplicate_wrong_type_are_not_verified(self):
        path = region(self.world, [block_entity()], section(2, compound({b'': CAGE})))
        result = audit(self.world, self.ev, self.resources)
        self.assertEqual(result['counts']['occupied_spawner_cells'], 0)
        self.assertEqual(result['inventory'][0]['block_state'], 'minecraft:air')
        self.assertEqual(result['inventory'][0]['classification'], 'state_missing_or_mismatched_keep')
        duplicate = block_entity()
        duplicate.data[b'x'] = number(-1, 2)
        duplicate.data[b'id'] = string('minecraft:chest')
        region(self.world, [block_entity(), duplicate], section(2, compound({b'': CAGE}), POS))
        result = audit(self.world, self.ev, self.resources)
        self.assertEqual(result['inventory'][0]['block_entity_count'], 2)
        self.assertEqual(result['inventory'][0]['classification'], 'block_entity_missing_duplicate_or_mismatched_keep')
        self.assertTrue(path.is_file())


if __name__ == '__main__':
    unittest.main()
