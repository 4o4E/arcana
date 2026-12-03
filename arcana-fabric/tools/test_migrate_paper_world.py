"""Offline regression tests; all region writes use independent temporary fixtures."""

import gzip
import struct
import sys
import tempfile
import unittest
import zlib
from collections import defaultdict
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

if __name__ == '__main__' and sys.flags.isolated:
    sys.path.insert(0, str(Path(__file__).resolve().parent))

import migrate_paper_world as migration
from migration_codec import HEADER, SECTOR, Nbt, Region, Tag, compound, crc, encode_nbt, number, string

ITEM = 'arcana:floo/example'
NEW_ITEM = 'arcana:hub/item/example'
BLOCK = 'minecraft:piston_head[facing=north,short=false,type=normal]'
NEW_BLOCK = 'arcana:hub_state/minecraft/piston_head/test'
CARRIER = 'arcana:hub_decoration_carrier'
MAP = {'items': {ITEM: {'id': CARRIER, 'model': NEW_ITEM},
                 migration.HIDDEN: {'id': CARRIER, 'model': 'arcana:hub/item/hidden'}},
       'blocks': {BLOCK: {'name': NEW_BLOCK, 'properties': {}}}}
UUID = Tag(11, struct.pack('>4i', -1, 2, -3, 4))


def as_list(kind, *entries):
    return Tag(9, (kind, list(entries)))


def stack(material, model=None, count=1, damage=None):
    components = {b'irrelevant': Tag(7, b'\x00\xff')}
    if model is not None:
        components[b'minecraft:item_model'] = string(model)
    if damage is not None:
        components[b'minecraft:damage'] = number(damage)
        components[b'minecraft:unbreakable'] = compound()
    return compound({b'id': string(material), b'count': number(count), b'components': compound(components)})


def entity(kind, **fields):
    return compound({b'id': string(kind), b'UUID': UUID, b'Pos': as_list(6, *[number(n, 6) for n in (1, 2, 3)]),
                     **{k.encode(): v for k, v in fields.items()}})


def nbt(**fields):
    return encode_nbt((b'', compound({key.encode(): tag for key, tag in fields.items()})))


def region_bytes(chunks, *, unpadded=False):
    raw = bytearray(HEADER)
    for slot, method, payload in chunks:
        compressed = gzip.compress(payload, mtime=1) if method == 1 else zlib.compress(payload) if method == 2 else payload
        record = struct.pack('>IB', len(compressed) + 1, method) + compressed
        sectors = (len(record) + SECTOR - 1) // SECTOR
        struct.pack_into('>I', raw, slot * 4, (len(raw) // SECTOR << 8) | sectors)
        struct.pack_into('>I', raw, SECTOR + slot * 4, 123456 + slot)
        raw.extend(record)
        if not unpadded:
            raw.extend(b'\xa5' * (-len(record) % SECTOR))
    return bytes(raw)


def evidence(spawners=None):
    return SimpleNamespace(catalog={}, sources=set(), profiles=defaultdict(set), spawners=spawners or {})


class CodecTests(unittest.TestCase):
    def test_lossless_modified_utf_arrays_and_noncanonical_float(self):
        root = (b'root\xc0\x80', compound({
            b'four\xed\xa0\xbd\xed\xb8\x80': string('hi\0\U0001f600\ud800'),
            b'bytes': Tag(7, b'\x00\x80\xff'), b'uuid': UUID, b'longs': Tag(12, struct.pack('>2q', -1, 3)),
            b'empty_typed_list': as_list(10), b'empty_end_list': as_list(0),
            b'nan_raw': Tag(5, b'\x7f\xa1\x23\x45'), b'negative_zero': Tag(6, b'\x80' + b'\0' * 7),
            b'nested': as_list(10, compound({b'unknown': number(-7, 2)})),
        }))
        raw = encode_nbt(root)
        parsed = Nbt(raw).root()
        self.assertEqual(raw, encode_nbt(parsed))
        self.assertEqual(parsed[1].data[b'uuid'].value(), (-1, 2, -3, 4))
        self.assertEqual(parsed[1].data[b'four\xed\xa0\xbd\xed\xb8\x80'].value(), 'hi\0\U0001f600\ud800')
        with self.assertRaisesRegex(ValueError, 'trailing'):
            Nbt(raw + b'\0').root()
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            Nbt(b'\x0a\x00\x00\x01\x00\x01a\x01\x01\x00\x01a\x02\x00').root()

    def test_rebuild_preserves_untouched_compressed_chunk_padding_and_time(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root) / 'r.-1.2.mca'
            raw = region_bytes([(10, 2, nbt(x=number(1))), (11, 1, nbt(y=number(2))), (15, 3, nbt(z=number(4)))])
            path.write_bytes(raw)
            before = Region(path)
            replacement = {11: nbt(y=number(3))}
            after = Region(path, raw=before.rebuild(replacement))
            self.assertEqual(before.chunks[10].position, (-22, 64))
            before.verify_replacement(after, replacement)
            self.assertEqual(after.chunks[10].sectors, before.chunks[10].sectors)
            self.assertNotEqual(crc(raw), crc(after.data))

    def test_unpadded_last_chunk_valid_but_truncated_or_overlap_not_silent(self):
        path = Path('r.0.0.mca')
        raw = region_bytes([(0, 2, nbt(key=number(1)))], unpadded=True)
        self.assertFalse(Region(path, raw=raw).errors)
        self.assertEqual(Region(path, raw=raw[:len(raw)-1]).errors[0][1], 'invalid or truncated chunk length or external stub')
        overlap = bytearray(raw)
        overlap[4:8] = overlap[0:4]
        self.assertEqual(Region(path, raw=overlap).errors, [((1, 0), 'overlapping chunk sectors')])
        invalid = bytearray(raw)
        invalid[HEADER + 4] = 5
        bad = Region(path, raw=invalid)
        with self.assertRaisesRegex(ValueError, 'unsupported Anvil compression'):
            bad.chunks[0].payload(path)

    def test_external_chunk_read_and_unchanged_preservation(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root) / 'r.0.0.mca'
            original_payload = nbt(x=number(5))
            (path.parent / 'c.0.0.mcc').write_bytes(zlib.compress(original_payload))
            raw = region_bytes([(0, 130, b''), (1, 2, nbt(y=number(1)))])
            region = Region(path, raw=raw)
            self.assertEqual(region.chunks[0].payload(path), original_payload)
            with self.assertRaisesRegex(ValueError, 'external chunk'):
                region.rebuild({0: original_payload})
            changed = {1: nbt(y=number(8))}
            region.verify_replacement(Region(path, raw=region.rebuild(changed)), changed)


class MigrationTests(unittest.TestCase):
    def test_alias_only_matching_provenance_and_false_waterlogging(self):
        self.assertEqual(migration.block_lookup_keys('minecraft:piston_head', BLOCK), (BLOCK, 'minecraft:piston_head'))
        self.assertEqual(migration.block_lookup_keys('minecraft:dead_horn_coral[waterlogged=false]', None),
                         ('minecraft:dead_horn_coral[waterlogged=false]', 'minecraft:dead_horn_coral'))
        self.assertEqual(migration.block_lookup_keys('minecraft:dead_horn_coral[waterlogged=true]',
                                                     'minecraft:dead_horn_coral[waterlogged=false]'),
                         ('minecraft:dead_horn_coral[waterlogged=true]',))

    def make_entities(self):
        item = entity('minecraft:item_display', item=stack('minecraft:paper', ITEM, count=12),
                      transformation=compound({b'artifact': Tag(12, struct.pack('>q', -12))}),
                      BukkitValues=compound({b'arcana:floo_decor_source': string('legacy')}),
                      display_context=string('fixed'), brightness=compound({b'block': number(15)}))
        block = entity('minecraft:block_display', block_state=compound({b'id': string('minecraft:piston_head'),
                                                                        b'unknown_field': UUID}),
                       BukkitValues=compound({b'arcana:hub_furniture_original': string(BLOCK)}))
        seat = entity('minecraft:interaction', Tags=as_list(8, string('arcana_hub_furniture')),
                      PublicBukkitValues=compound({b'arcana:hub_furniture': string('SEAT'),
                                                    b'arcana:hub_furniture_seat_yaw': number(135, 5)}),
                      width=number(0.64, 5), height=number(0.65, 5), response=number(1, 1))
        ambiguous = entity('minecraft:interaction', Tags=as_list(8, string('arcana_hub_furniture')))
        npc = entity('minecraft:villager', Offers=compound({b'unrelated': string('do not modify')}),
                     equipment=compound({b'head': stack('minecraft:diamond_shovel', ITEM, damage=31),
                                          b'mainhand': stack('minecraft:golden_hoe', migration.HIDDEN, damage=3),
                                          b'offhand': stack('minecraft:bread', count=12),
                                          b'chest': stack('minecraft:iron_chestplate')}), Passengers=as_list(10, item))
        return npc, block, seat, ambiguous

    def test_display_stack_seat_npc_and_unknown_fields(self):
        records = self.make_entities()
        raw = nbt(Entities=as_list(10, *records), Outside=UUID)
        state = migration.Migration(evidence(), MAP)
        output = state.chunk(raw, 'entities')
        after = Nbt(output).root()[1].data
        npc, block, seat, ambiguous = migration.elements(after[b'Entities'])
        self.assertEqual(after[b'Outside'], UUID)
        self.assertEqual(npc.data[b'Offers'], records[0].data[b'Offers'])
        self.assertEqual(npc.data[b'UUID'], UUID)
        equip = npc.data[b'equipment'].data
        for key in (b'offhand', b'chest'):
            self.assertEqual(equip[key], records[0].data[b'equipment'].data[key])
        self.assertEqual(migration.get(equip[b'head'].data, b'id'), CARRIER)
        self.assertEqual(migration.stack_model(equip[b'mainhand'].data), 'arcana:hub/item/hidden')
        self.assertEqual(migration.get(equip[b'head'].data[b'components'].data, b'minecraft:damage'), 31)
        old_block = records[1].data[b'block_state'].data
        self.assertEqual(block.data[b'block_state'].data, {b'id': string(NEW_BLOCK), b'unknown_field': old_block[b'unknown_field']})
        self.assertEqual(block.data[b'id'], string(migration.BLOCK_DISPLAY))
        self.assertEqual(seat.data[b'arcana_furniture_kind'], string('seat'))
        self.assertEqual(seat.data[b'arcana_seat_yaw'], number(135, 5))
        self.assertEqual(seat.data[b'arcana_seat_integrated'], number(1, 1))
        for key in (b'width', b'height', b'response', b'PublicBukkitValues'):
            self.assertEqual(seat.data[key], records[2].data[key])
        self.assertEqual(ambiguous, records[3])
        item = migration.elements(npc.data[b'Passengers'])[0].data
        self.assertEqual(item[b'id'], string(migration.ITEM_DISPLAY))
        self.assertEqual(item[b'item'].data[b'count'], number(1))
        self.assertEqual(item[b'transformation'], migration.elements(records[0].data[b'Passengers'])[0].data[b'transformation'])
        self.assertEqual(state.counts['npc_equipment_hidden:converted'], 1)
        self.assertFalse(state.errors)
        rerun = migration.Migration(evidence(), MAP)
        self.assertIsNone(rerun.chunk(output, 'entities'))
        self.assertFalse(rerun.errors)
        self.assertEqual(rerun.counts['npc_equipment_hidden:preexisting_native'], 1)

    def test_spawner_changes_only_verified_preview_stack_both_variants(self):
        position = (1, 64, 1)
        verified = {(position, 'SpawnData'): (1550, ITEM), (position, 'SpawnPotentials[0].data'): (1550, ITEM)}
        source_item = stack('minecraft:diamond_sword', ITEM, damage=1550)
        armor = entity('minecraft:armor_stand', equipment=compound({b'mainhand': source_item,
                                                                    b'head': stack('minecraft:carved_pumpkin')}))
        base = compound({b'entity': armor})
        spawner = compound({b'id': string('minecraft:mob_spawner'), b'x': number(1), b'y': number(64), b'z': number(1),
                            b'RequiredPlayerRange': number(0, 2), b'MaxNearbyEntities': number(0, 2), b'Delay': number(31, 2),
                            b'SpawnData': base, b'SpawnPotentials': as_list(10, compound({b'data': base, b'weight': number(2)}))})
        state = migration.Migration(evidence(verified), MAP)
        state.hub = True
        result = state.chunk(nbt(block_entities=as_list(10, spawner)), 'region')
        expected_item = stack(CARRIER, NEW_ITEM, damage=1550)
        source_item.data.update(expected_item.data)
        self.assertEqual(result, nbt(block_entities=as_list(10, spawner)))
        self.assertFalse(state.report(Path('.'))['errors'])
        second = migration.Migration(evidence(verified), MAP)
        second.hub = True
        self.assertIsNone(second.chunk(result, 'region'))
        self.assertFalse(second.report(Path('.'))['errors'])
        self.assertEqual(second.counts['spawner_preview:preexisting_native'], 2)

    def test_dry_run_apply_and_global_validation_gate_in_fixture(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            directory = root / migration.HUB / 'entities'
            directory.mkdir(parents=True)
            path = directory / 'r.0.0.mca'
            original = region_bytes([(1, 2, nbt(Entities=as_list(10, *self.make_entities()))),
                                     (2, 2, nbt(Entities=as_list(10)))])
            path.write_bytes(original)
            dry = migration.inspect_world(root, migration.Migration(evidence(), MAP), migration.HUB)
            self.assertEqual(path.read_bytes(), original)
            self.assertEqual(dry['changed_regions'][0]['status'], 'dry_run')
            unverified = evidence({((2, 3, 4), 'SpawnData'): (100, ITEM)})
            rejected = migration.inspect_world(root, migration.Migration(unverified, MAP), migration.HUB, apply=True)
            self.assertTrue(rejected['errors'])
            self.assertEqual(path.read_bytes(), original)
            self.assertFalse(list(directory.glob('.arcana-migration-*')))
            result = migration.inspect_world(root, migration.Migration(evidence(), MAP), migration.HUB, apply=True)
            self.assertFalse(result['errors'])
            self.assertEqual(result['changed_regions'][0]['status'], 'verified')
            self.assertEqual(result['changed_regions'][0]['after_crc32'], crc(path.read_bytes()))
            self.assertEqual(dry['changed_regions'][0]['after_crc32'], result['changed_regions'][0]['after_crc32'])
            final = migration.inspect_world(root, migration.Migration(evidence(), MAP), migration.HUB)
            self.assertFalse(final['errors'])
            self.assertFalse(final['changed_regions'])

    def test_copy_gate_rejects_paper_and_requires_real_marker(self):
        with self.assertRaisesRegex(ValueError, 'restricted to the exact Fabric copy'):
            migration.checked_target(migration.PAPER.resolve(), migration.PAPER)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            with patch.object(migration, 'TARGET', root):
                with self.assertRaises(OSError):
                    migration.checked_target(root, root)
                marker = root / migration.MARKER
                marker.write_text('{"purpose":"other","source":"bad"}')
                with self.assertRaisesRegex(ValueError, 'does not attest'):
                    migration.checked_target(root, root)
                with migration.world_lock(root):
                    self.assertTrue((root / 'session.lock').is_file())


if __name__ == '__main__':
    unittest.main()
