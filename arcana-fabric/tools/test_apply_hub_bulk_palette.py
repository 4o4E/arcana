"""Synthetic fixtures only; run with python -IB from any working directory."""

import base64
import gzip
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
import apply_hub_bulk_palette as bulk
from migration_codec import HEADER, SECTOR, Nbt, Region, Tag, compound, encode_nbt, number, string
from scan_hub_physical import CELLS

STONE = 'minecraft:stone'
BRICKS = 'minecraft:bricks'
TARGET = 'arcana:hub_block/stone'
AIR = 'minecraft:air'
RULES = {STONE: (STONE, TARGET, None)}


def list_tag(values, kind=10):
    return Tag(9, (kind, list(values)))


def long_indices(size, indexes, padded):
    width = max(4, (size - 1).bit_length())
    per = 64 // width
    words = [0] * ((CELLS + per - 1) // per if padded else CELLS * width // 64)
    for i, state in enumerate(indexes):
        j, bit = divmod(i, per) if padded else divmod(i * width, 64)
        bit = bit * width if padded else bit
        words[j] |= (state << bit) & ((1 << 64) - 1)
        if bit + width > 64:
            words[j + 1] |= state >> (64 - bit)
    return struct.pack(f'>{len(words)}Q', *words)


def legacy_entry(state):
    return compound({b'Name': string(state)})


def wrapped(state):
    return compound({b'': string(state)})


def section(entries, packed=None, modern=True, y=0):
    fields = {b'Y': number(y, 1), b'BlockLight': Tag(7, bytes(range(256))),
              b'biomes': compound({b'palette': list_tag([string('minecraft:plains')], 8)})}
    names = (b'palette', b'data') if modern else (b'Palette', b'BlockStates')
    data = {names[0]: list_tag(entries, entries[0].kind)}
    if packed is not None:
        data[names[1]] = Tag(12, packed)
    if modern:
        fields[b'block_states'] = compound(data)
    else:
        fields.update(data)
    return compound(fields)


def payload(sections, version=5023, pos=(0, 0), extra=None):
    modern = version == 5023
    root = {b'DataVersion': number(version)}
    chunk = root if modern else {}
    chunk.update({b'xPos': number(pos[0]), b'zPos': number(pos[1]),
                  (b'sections' if modern else b'Sections'): list_tag(sections),
                  b'Heightmaps': compound({b'WORLD_SURFACE': Tag(12, bytes(range(64)))}),
                  b'other': string('unchanged\0\U0001f600')})
    chunk.update(extra or {})
    if not modern:
        root[b'Level'] = compound(chunk)
    return encode_nbt((b'root', compound(root)))


def guard(x, y, z, be=False, dummy=False):
    return compound({b'x': number(x), b'y': number(y), b'z': number(z),
                     (b'id' if be else b'i'): string('DUMMY' if dummy else 'minecraft:irrelevant')})


def region_file(path, chunks):
    result = bytearray(HEADER)
    for slot, data, method in chunks:
        struct.pack_into('>I', result, SECTOR + 4 * slot, 123456 + slot)
        if method == 1:
            data = gzip.compress(data, mtime=0)
        if method == 2:
            data = zlib.compress(data)
        start = len(result) // SECTOR
        chunk = struct.pack('>IB', len(data) + 1, method) + data
        chunk += bytes(-len(chunk) % SECTOR)
        struct.pack_into('>I', result, slot * 4, (start << 8) | (len(chunk) // SECTOR))
        result.extend(chunk)
    path.write_bytes(result)


class PaletteTests(unittest.TestCase):
    def test_every_version_keeps_packing_and_unrelated_bytes(self):
        for version in sorted(bulk.VERSIONS):
            with self.subTest(version=version):
                modern = version == 5023
                padded = version >= 2529
                make = string if modern else legacy_entry
                # 5-bit index 12 spans two longs in the contiguous format.
                states = [AIR] + [f'minecraft:unrelated_{i}' for i in range(1, 16)] + [STONE]
                codes = [0] * CELLS
                changed_cells = (12, 24, 4095)
                for i in changed_cells:
                    codes[i] = 16
                packed = long_indices(len(states), codes, padded)
                original = payload([section([make(s) for s in states], packed, modern, -4)], version, (-2, -3))
                repl, ver, count, targets, rows = bulk.chunk_plan(original, (-2, -3), RULES, {TARGET})
                old_wire = struct.pack('>H', len(STONE)) + STONE.encode('ascii')
                new_wire = struct.pack('>H', len(TARGET)) + TARGET.encode('ascii')
                self.assertEqual(original.replace(old_wire, new_wire), repl)
                self.assertEqual((version, CELLS, {}), (ver, count, targets))
                self.assertEqual(3, rows[0]['indices'][0]['count'])
                self.assertEqual('padded' if padded else 'contiguous', rows[0]['packing'])
                self.assertEqual(packed, base64.b64decode(rows[0]['packed_indices_be64']))
                self.assertEqual(changed_cells, tuple(i for i in range(CELLS)
                    if bulk.index_at(packed, len(states), padded, i) == 16))

    def test_mixed_modern_wrapped_id_properties_and_light_only(self):
        old = 'minecraft:log[axis=z,growth=old]'
        target = 'arcana:hub_block/log[axis=z,growth=old]'
        modern_id = compound({b'id': string('minecraft:log'),
                              b'properties': compound({b'growth': string('old'), b'axis': string('z')}),
                              b'unrelated': number(9)})
        cells = [0, 1, 2] + [2] * (CELLS - 3)
        packed = long_indices(3, cells, True)
        light = compound({b'Y': number(1, 1), b'SkyLight': Tag(7, bytes(2048))})
        original = payload([section([wrapped(STONE), modern_id, wrapped(AIR)], packed), light])
        result, _, _, _, rows = bulk.chunk_plan(original, (0, 0), dict(RULES, **{old: (old, target, None)}),
                                               {TARGET, target})
        self.assertEqual([1, 1], [item['count'] for item in rows[0]['indices']])
        original_typed = Nbt(original).root()
        a = original_typed[1].data[b'sections'].data[1][0].data[b'block_states'].data[b'palette'].data[1]
        a[0].data[b''].data = TARGET.encode()
        a[1].data[b'id'].data = b'arcana:hub_block/log'
        self.assertEqual(encode_nbt(original_typed), result)

    def test_guarded_palette_duplicate_target_and_unused(self):
        target2 = 'arcana:hub_block/bricks'
        rules = dict(RULES, **{BRICKS: (BRICKS, target2, None)})
        for key, special, reason in (
            (b'block_ticks', guard(3, 0, 0), 'block_tick'),
            (b'fluid_ticks', guard(3, 0, 0), 'fluid_tick'),
            (b'block_entities', guard(3, 0, 0, be=True), 'block_entity'),
            (b'block_entities', guard(3, 0, 0, be=True, dummy=True), 'pending_block_entity'),
            (b'ToBeTicked', list_tag([number(3, 2)], 2), 'queued_block_tick'),
            (b'LiquidsToBeTicked', list_tag([number(3, 2)], 2), 'queued_fluid_tick'),
        ):
            with self.subTest(key=key, reason=reason):
                # Stone index 1 is used 4,092 times and one member is protected.
                # Bricks cannot become target2 since its unused entry is present.
                indices = [0, 2, 0] + [1] * (CELLS - 4) + [0]
                p = payload([section([string(s) for s in (AIR, STONE, BRICKS, target2)], long_indices(4, indices, True))],
                            extra={key: list_tag([special], special.kind)})
                repl, _, _, targets, rows = bulk.chunk_plan(p, (0, 0), rules, {TARGET, target2})
                self.assertIsNone(repl)
                self.assertFalse(targets)
                stone, bricks = rows[0]['indices']
                self.assertEqual((4092, 'protected_palette_index'), (stone['count'], stone['reason']))
                self.assertEqual([3, 0, 0], stone['protected'][0]['pos'])
                self.assertEqual(reason, stone['protected'][0]['records'][0][0])
                self.assertEqual((1, 'target_already_in_palette'), (bricks['count'], bricks['reason']))
        p = payload([section([string(AIR), string(STONE)], long_indices(2, [0] * CELLS, True))])
        repl, _, _, _, rows = bulk.chunk_plan(p, (0, 0), RULES, {TARGET})
        self.assertIsNone(repl)
        self.assertEqual([], rows[0]['indices'])
        self.assertEqual([{'index': 1, 'observed': STONE}], rows[0]['unused_bulk_entries'])

    def test_two_sources_cannot_create_duplicate_target(self):
        rules = {**RULES, BRICKS: (BRICKS, TARGET, None)}
        packing = long_indices(2, [1] * (CELLS - 1) + [0], True)
        p = payload([section([string(STONE), string(BRICKS)], packing)])
        repl, _, _, _, rows = bulk.chunk_plan(p, (0, 0), rules, {TARGET})
        self.assertIsNone(repl)
        self.assertEqual([(1, 'would_create_duplicate_target'), (CELLS - 1, 'would_create_duplicate_target')],
                         [(item['count'], item['reason']) for item in rows[0]['indices']])

    def test_guard_on_other_index_and_external_chunk(self):
        p = payload([section([wrapped(AIR), wrapped(STONE)], long_indices(2, [0] + [1] * (CELLS - 1), True))],
                    extra={b'block_ticks': list_tag([guard(0, 0, 0)])})
        self.assertIsNotNone(bulk.chunk_plan(p, (0, 0), RULES, {TARGET})[0])
        repl, _, _, _, rows = bulk.chunk_plan(p, (0, 0), RULES, {TARGET}, external=True)
        self.assertIsNone(repl)
        self.assertEqual('external_chunk_not_atomically_writable', rows[0]['indices'][0]['reason'])

    def test_detects_bad_index_absent_rule_malformed_length_and_versions(self):
        for entries, packed in (([AIR], long_indices(1, [1] + [0] * (CELLS - 1), True)),
                                ([AIR, STONE], bytes(8)), ([AIR, STONE], None)):
            with self.subTest(entries=entries, size=None if packed is None else len(packed)):
                with self.assertRaises(ValueError):
                    bulk.chunk_plan(payload([section([string(s) for s in entries], packed)]),
                                    (0, 0), RULES, {TARGET})
        with self.assertRaisesRegex(ValueError, 'unsupported DataVersion'):
            bulk.chunk_plan(payload([], 3000), (0, 0), RULES, {TARGET})
        with self.assertRaisesRegex(ValueError, 'duplicate section'):
            bulk.chunk_plan(payload([section([string(STONE)]), section([string(AIR)])]), (0, 0), RULES, {TARGET})


class TransactionTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name).resolve()
        self.world = self.root / 'stage' / 'world'
        self.directory = self.world / bulk.HUB_REGION
        self.directory.mkdir(parents=True)
        (self.world / bulk.MARKER).write_bytes(bulk.MARKER_CONTENT + b'\r\n')
        self.lock = self.world / 'session.lock'
        self.mods = self.world.parent / 'mods'
        self.mods.mkdir()
        self.jar = self.mods / bulk.ARCANA_JAR
        self.jar.write_bytes(b'synthetic JAR fingerprint, no Java runtime')
        self.report, self.coords = self.root / 'run.json', self.root / 'run.coordinates.jsonl.gz'
        self.map, self.proof = self.root / 'map.json', self.root / 'proof.json'
        self.metadata = {'map_sha256': 'map', 'verified_sha256': 'proof', 'jar_sha256': hashlib.sha256(self.jar.read_bytes()).hexdigest()}

    def test_proof_requires_exact_pair_and_provenance(self):
        rows = {STONE: {'name': TARGET, 'properties': {}, 'bulk': True},
                BRICKS: {'name': 'arcana:hub_block/bricks', 'properties': {}, 'bulk': True},
                'minecraft:dirt': {'name': 'arcana:hub_block/dirt', 'properties': {'mode': 'a'}, 'bulk': True},
                'minecraft:oak_log': {'name': 'arcana:hub_block/oak_log', 'properties': {}, 'bulk': True,
                                      'source': 'minecraft:oak_log[axis=y]'},
                'minecraft:grass_block': {'name': 'arcana:hub_block/grass_block', 'properties': {}}}
        self.map.write_text(json.dumps({'blocks': rows}), encoding='utf-8')
        proof = {'minecraft': '26.3', 'map_sha256': hashlib.sha256(self.map.read_bytes()).hexdigest(),
                 'jar_sha256': self.metadata['jar_sha256'], 'pairs': [
                     {'source': STONE, 'target': TARGET}, {'source': BRICKS, 'target': TARGET},
                     {'source': 'minecraft:oak_log[axis=y]', 'target': 'arcana:hub_block/oak_log'},
                     {'source': 'minecraft:dirt', 'target': 'arcana:hub_block/dirt[mode=a]'},
                     {'source': 'minecraft:grass_block', 'target': 'arcana:hub_block/grass_block'}]}
        self.proof.write_text(json.dumps(proof), encoding='utf-8')
        rules, _ = bulk.load_rules(self.map, self.proof)
        self.assertEqual(RULES[STONE], rules[STONE])
        self.assertEqual('missing_exact_verified_pair', rules[BRICKS][2])
        self.assertEqual('source_override_not_exact_on_disk', rules['minecraft:oak_log'][2])
        self.assertEqual('target_properties_differ', rules['minecraft:dirt'][2])
        self.assertNotIn('minecraft:grass_block', rules)
        self.map.write_bytes(self.map.read_bytes() + b'\n')
        with self.assertRaisesRegex(ValueError, 'exact registry map bytes'):
            bulk.load_rules(self.map, self.proof)
        rows[STONE]['bulk'] = 1
        self.map.write_text(json.dumps({'blocks': rows}), encoding='utf-8')
        proof['map_sha256'] = hashlib.sha256(self.map.read_bytes()).hexdigest()
        self.proof.write_text(json.dumps(proof), encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'bulk map row or flag'):
            bulk.load_rules(self.map, self.proof)

    def test_world_gate_hardlinks_and_readonly_missing_lock(self):
        with patch.object(bulk, 'WORLD', self.world):
            self.assertEqual(self.world, bulk.check_world(self.world))
            with self.assertRaisesRegex(ValueError, 'restricted'):
                bulk.check_world(self.root / 'elsewhere')
            with self.assertRaisesRegex(ValueError, 'existing independent'):
                with bulk.session_lock(self.world, False):
                    self.fail('read-only run must not create its lock')
            self.assertFalse(self.lock.exists())
            with bulk.session_lock(self.world, True):
                self.assertTrue(self.lock.exists())
            (self.world / bulk.MARKER).write_bytes(bulk.MARKER_CONTENT + b' extra')
            with self.assertRaisesRegex(ValueError, 'incorrect candidate marker'):
                bulk.check_world(self.world)
        p = self.directory / 'r.0.0.mca'
        p.touch()
        os.link(p, self.root / 'distinct-world-region.mca')
        with self.assertRaisesRegex(ValueError, 'independent'):
            bulk.snapshot(self.directory)

    def test_nonblocking_session_lock(self):
        self.lock.touch()
        child = ('import sys; sys.path.insert(0,sys.argv[1]); from pathlib import Path; '
                 'from apply_hub_bulk_palette import session_lock; '
                 'ctx=session_lock(Path(sys.argv[2]),False); ctx.__enter__(); print("locked",flush=True); '
                 'sys.stdin.read(); ctx.__exit__(None,None,None)')
        with subprocess.Popen([sys.executable, '-IB', '-c', child, str(Path(__file__).parent), str(self.world)],
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as proc:
            self.assertEqual('locked', proc.stdout.readline().strip())
            with self.assertRaisesRegex(ValueError, 'candidate is in use'):
                with bulk.session_lock(self.world, True):
                    self.fail('nested cross-process lock unexpectedly succeeded')
            _, stderr = proc.communicate(timeout=10)
            self.assertEqual(0, proc.returncode, stderr)

    def perform(self, apply):
        self.lock.touch(exist_ok=True)
        with bulk.session_lock(self.world, apply) as lock_fd:
            return bulk.run(self.world, apply, RULES, self.metadata, self.report, self.coords, lock_fd)

    def fixture(self, rx=0):
        p = self.directory / f'r.{rx}.0.mca'
        changed = payload([section([string(STONE)])], pos=(rx * 32, 0))
        unchanged = payload([section([string(TARGET)])], pos=(rx * 32 + 1, 0))
        region_file(p, [(0, changed, 2), (1, unchanged, 1)])
        return p, changed, unchanged

    def test_dry_run_then_apply_exact_result_and_report(self):
        path, changed, untouched = self.fixture()
        initial = Region(path)
        dry_run = self.perform(False)
        self.assertFalse(dry_run['promotable'])
        self.assertEqual({}, dry_run['applied_by_target'])
        self.assertEqual(CELLS, dry_run['replaced_cells'])
        self.assertEqual(initial.data, path.read_bytes())
        self.report.unlink()
        self.coords.unlink()
        result = self.perform(True)
        self.assertTrue(result['promotable'], result['errors'])
        self.assertFalse((self.world / bulk.TRANSACTION).exists())
        self.assertEqual({TARGET: CELLS}, result['applied_by_target'])
        self.assertEqual({TARGET: CELLS}, result['target_before'])
        self.assertEqual({TARGET: CELLS * 2}, result['target_expected_after'])
        updated = Region(path)
        self.assertEqual(untouched, updated.chunks[1].payload(path))
        self.assertEqual(initial.chunks[1].sectors, updated.chunks[1].sectors)
        self.assertEqual(initial.data[SECTOR:HEADER], updated.data[SECTOR:HEADER])
        self.assertEqual(payload([section([string(TARGET)])]), updated.chunks[0].payload(path))
        self.assertEqual(bulk.fingerprint(updated.data)[0], result['regions'][0]['after_crc32'])
        self.assertEqual(bulk.file_sha256(self.coords), result['coordinates_sha256'])
        with gzip.open(self.coords, 'rt', encoding='ascii') as stream:
            header, row = map(json.loads, stream)
        self.assertEqual(bulk.COORD_SCHEMA, header['schema'])
        self.assertEqual(0, row['uniform_index'])
        self.assertEqual(CELLS, row['indices'][0]['count'])
        self.assertEqual([], list(self.directory.glob('.arcana-migration-*')))

    def test_bad_later_region_blocks_all_writes(self):
        path, *_ = self.fixture()
        bad = self.directory / 'r.1.0.mca'
        bad.write_bytes(b'bad')
        old = path.read_bytes()
        result = self.perform(True)
        self.assertFalse(result['promotable'])
        self.assertTrue(result['errors'])
        self.assertEqual({}, result['applied_by_target'])
        self.assertEqual(old, path.read_bytes())
        self.assertEqual(b'bad', bad.read_bytes())
        self.assertEqual([], list(self.directory.glob('.arcana-migration-*')))

    def test_bad_stage_jar_hash_and_extra_arcana_jar(self):
        path, *_ = self.fixture()
        original = path.read_bytes()
        self.jar.write_bytes(b'mismatched')
        with self.assertRaisesRegex(ValueError, 'does not match jar_sha256'):
            self.perform(True)
        (self.mods / 'arcana-1.1.0.jar').touch()
        with self.assertRaisesRegex(ValueError, 'expected only'):
            self.perform(True)
        self.assertEqual(original, path.read_bytes())

    def test_partial_write_is_tainted_and_cannot_be_rerun(self):
        path0, *_ = self.fixture()
        path1, *_ = self.fixture(1)
        old0, old1 = path0.read_bytes(), path1.read_bytes()
        replace = os.replace

        def fail_second(src, dst):
            if Path(dst) == path1:
                raise OSError('simulated region commit failure')
            return replace(src, dst)

        with patch.object(bulk.os, 'replace', side_effect=fail_second):
            result = self.perform(True)
        self.assertFalse(result['promotable'])
        self.assertTrue(result['errors'])
        self.assertEqual({TARGET: CELLS}, result['applied_by_target'])
        self.assertTrue((self.world / bulk.TRANSACTION).exists())
        self.assertNotEqual(old0, path0.read_bytes())
        self.assertEqual(old1, path1.read_bytes())
        with self.assertRaisesRegex(ValueError, 'discard this candidate'):
            self.perform(True)


if __name__ == '__main__':
    unittest.main()
