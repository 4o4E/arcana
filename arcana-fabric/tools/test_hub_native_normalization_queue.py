"""Queue regression tests using only generated Anvil/NBT in temporary directories."""
from collections import Counter
from contextlib import closing
from pathlib import Path
import sqlite3
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import hub_native_normalization_queue as queue
from hub_material_workflow import MARKER, MARKER_BYTES, MANIFEST, ROOT
from inventory_hub_materials import scan_materials
from migration_codec import Nbt, Tag, compound, encode_nbt, number, string
from test_normalize_hub_legacy_chunks import fixture


class FakeWorker:
    def __init__(self):
        self.calls = []
        self.fail_at = None
        self.binding = {'worker': {'mock_fixture_only': True}}

    def __enter__(self):
        return self

    def __exit__(self, *_):
        pass

    def normalize(self, chunks, *, context_proof_sha256):
        self.calls.append([(c.x, c.z) for c in chunks])
        if self.fail_at == len(self.calls):
            raise ValueError('fixture worker interruption')
        request = queue.native._request(chunks, context_proof_sha256)
        output = {c.slot: modern(c) for c in chunks}
        rows = [{**row, 'normalized_data_version': queue.native.CURRENT, 'normalized_bytes': len(output[row['slot']]),
                 'normalized_sha256': queue.sha(output[row['slot']])} for row in request['chunks']]
        return output, {'chunks': rows, 'worker_binding': self.binding['worker'], 'candidate_write_authority': False,
                        'requests_sha256': queue.sha(queue.native.json_bytes(request)),
                        'context_proof_sha256': context_proof_sha256}


def modern(chunk, arcana='arcana:fixture[facing=north]'):
    repeated = [compound({b'': string('minecraft:stone')}) for _ in range(15)]
    palette = Tag(9, (10, [compound({b'': string('minecraft:short_grass')}), *repeated, compound({b'': string(arcana)})]))
    words = [0] * 342
    words[1] = 16 | (1 << 5)
    section = compound({b'Y': number(3, 1), b'block_states': compound({
        b'palette': palette, b'data': Tag(12, struct.pack('>' + 'Q' * len(words), *words))})})
    return encode_nbt((b'', compound({b'DataVersion': number(queue.native.CURRENT), b'xPos': number(chunk.x),
        b'zPos': number(chunk.z), b'Status': string('minecraft:full'), b'sections': Tag(9, (10, [section]))})))


class Fixture:
    def __init__(self, stack, *, legacy=70, sparse=True, external=False):
        self.root = Path(stack.enterContext(tempfile.TemporaryDirectory(prefix='fabric-hub-material-run-', dir=ROOT)))
        # A scratch build root tests the same filename/directory checks, yet leaves no persistent artifacts.
        self.build = self.root / 'build'
        self.build.mkdir()
        stack.enterContext(patch.object(queue, 'BUILD', self.build))
        stack.enterContext(patch('hub_material_workflow.BUILD', self.build))
        self.world = self.root / 'world'
        self.directory = self.world / queue.REGION_SUBPATH
        self.directory.mkdir(parents=True)
        self.audit = self.build / 'hub-material-audit-fixture.json'
        self.inventory = self.build / 'hub-material-inventory-fixture.json'
        self.db = self.build / 'hub-material-native-fixture.sqlite3'
        self.definition = self.world / queue.DEFINITION
        self.definition.parent.mkdir(parents=True)
        self.def_type = queue.GENERATOR
        self.stored_generator = None
        self.packs = list(queue.PACKS)
        self.old = [fixture(-32 + i % 32, i // 32) for i in range(legacy)]
        current = fixture(-1, 31)
        self.write_region('r.-1.0.mca', [(c, c.raw, external and i == 0) for i, c in enumerate(self.old)]
                          + [(current, modern(current), False)])
        if sparse:
            c = fixture(32, 0, version=2578)
            self.write_region('r.1.0.mca', [(c, c.raw, False)])
        self.write_region('r.2.0.mca', [])
        (self.world / 'session.lock').write_bytes(b'')
        (self.root / MARKER).write_bytes(MARKER_BYTES)
        self.refresh()

    def write_region(self, name, rows):
        data = bytearray(8192)
        for c, raw, external in rows:
            if external:
                (self.directory / f'c.{c.x}.{c.z}.mcc').write_bytes(raw)
                sector = struct.pack('>IB', 1, 128 | 3)
            else:
                sector = struct.pack('>IB', len(raw) + 1, 3) + raw
            sector += bytes(-len(sector) % 4096)
            struct.pack_into('>I', data, c.slot * 4, (len(data) // 4096 << 8) | (len(sector) // 4096))
            data.extend(sector)
        (self.directory / name).write_bytes(data)

    def refresh(self):
        self.definition.write_bytes(queue.json_bytes({'type': 'minecraft:overworld', 'generator':
            {'type': self.def_type, 'settings': {'biome': 'minecraft:plains', 'layers': [{'height': 1, 'block': 'minecraft:bedrock'}]}}}))
        data = {b'DataPacks': compound({b'Enabled': Tag(9, (8, list(map(string, self.packs)))),
                                       b'Disabled': Tag(9, (0, []))})}
        if self.stored_generator is not None:
            data[b'WorldGenSettings'] = compound({b'dimensions': compound({queue.DIMENSION.encode('ascii'): compound({
                b'type': string('minecraft:overworld'), b'generator': compound({b'type': string(self.stored_generator)})})})})
        (self.world / 'level.dat').write_bytes(encode_nbt((b'', compound({b'Data': compound(data)}))))
        files = queue.hash_tree(self.world)
        source = queue.json_bytes({'schema': 'arcana-hub-material-workflow-source-v1', 'world': self.world.as_posix(),
                                   'role': queue.ROLE, 'purpose': 'rehearsal', 'files': files})
        (self.root / MANIFEST).write_bytes(source)
        inv = scan_materials(self.world, world_role=queue.ROLE)
        assert inv['complete'], inv['read_errors']
        inv.update(workflow={'source_manifest_sha256': queue.sha(source), 'world_tree_sha256': queue.tree_sha(files)})
        self.publish(inv)
        self.files = files

    def publish(self, inv):
        inv_raw = queue.json_bytes(inv)
        self.inventory.write_bytes(inv_raw)
        self.inv_sha = queue.sha(inv_raw)
        basis = {'world': self.world.as_posix(), 'world_role': queue.ROLE, 'dimension': queue.DIMENSION,
            'native_data_version': queue.native.CURRENT, 'inventory': {'sha256': self.inv_sha},
            'archive': {'sha256': queue.PACK_SHA}, 'vanilla_client': {'sha256': queue.CLIENT_SHA},
            'regions': len(inv['regions']), 'chunks': inv['chunks']}
        audit = queue.json_bytes({'schema': 'arcana-hub-material-audit-v1', 'basis': basis, 'raw_states': inv['states']})
        self.audit.write_bytes(audit)
        self.audit_sha = queue.sha(audit)

    def prepare(self, **opts):
        return queue.prepare(self.world, self.inventory, self.audit, self.db,
                             inventory_sha256=self.inv_sha, audit_sha256=self.audit_sha, **opts)


class QueueFixtureTest(unittest.TestCase):
    def fake(self):
        fake = FakeWorker()
        self.enterContext(patch.object(queue.native, 'NativeChunkNormalizer', return_value=fake))
        self.enterContext(patch.object(queue, '_binding', return_value=fake.binding))
        return fake

    def test_beyond_64_all_regions_external_and_restart_without_reprocessing(self):
        f, worker = Fixture(self, external=True), self.fake()
        first = f.prepare(batch_chunks=32, max_new_batches=1)
        self.assertFalse(first['complete'])
        self.assertEqual((first['audited_regions'], first['audited_old_chunks'], first['pending_batches']), (3, 71, 3))
        self.assertEqual(first['prepared_old_chunks'], 32)
        rest = f.prepare(batch_chunks=32)
        self.assertTrue(rest['complete'])
        self.assertEqual((rest['prepared_old_chunks'], rest['prepared_external_chunks']), (71, 1))
        self.assertEqual((rest['new_batches'], rest['resumed_batches']), (3, 1))
        self.assertEqual([len(call) for call in worker.calls], [32, 32, 6, 1])
        terrain = rest['changes']['terrain']
        self.assertEqual(terrain['arcana_cells_retained'], 71)
        self.assertEqual(terrain['block_id_changed_cells'], 71 * 4094)
        self.assertEqual(terrain['unchanged_cells'], 71 * 2)
        again = f.prepare(batch_chunks=32)
        self.assertEqual(again['checkpoint_sha256'], rest['checkpoint_sha256'])
        self.assertEqual(again['changes'], rest['changes'])
        self.assertEqual(len(worker.calls), 4)
        self.assertEqual(queue.hash_tree(f.world), f.files)
        with closing(sqlite3.connect(f.db)) as db:
            self.assertEqual(db.execute('SELECT COUNT(*) from artifact').fetchone(), (71,))

    def test_worker_failure_keeps_only_whole_batches_then_restarts(self):
        f, worker = Fixture(self, legacy=5, sparse=False), self.fake()
        worker.fail_at = 2
        budget = len(f.old[0].raw) * 2
        with self.assertRaisesRegex(ValueError, 'fixture worker interruption'):
            f.prepare(batch_bytes=budget)
        with closing(sqlite3.connect(f.db)) as db:
            self.assertEqual(db.execute('SELECT COUNT(*) from batch').fetchone(), (1,))
            self.assertEqual(db.execute('SELECT COUNT(*) from artifact').fetchone(), (2,))
        resumed = f.prepare(batch_bytes=budget)
        self.assertEqual((resumed['new_batches'], resumed['resumed_batches']), (2, 1))
        self.assertEqual([len(call) for call in worker.calls], [2, 2, 2, 1])
        self.assertEqual(queue.hash_tree(f.world), f.files)

    def test_failed_artifact_insert_rolls_back_batch_receipt_and_all_payloads(self):
        f, worker = Fixture(self, legacy=2, sparse=False), self.fake()
        compressed = queue.zlib.compress
        calls = []
        def interrupted(*args, **kwargs):
            calls.append(True)
            if len(calls) == 2:
                raise OSError('fixture checkpoint write interruption')
            return compressed(*args, **kwargs)
        with patch.object(queue.zlib, 'compress', side_effect=interrupted):
            with self.assertRaisesRegex(OSError, 'checkpoint write interruption'):
                f.prepare()
        with closing(sqlite3.connect(f.db)) as db:
            self.assertEqual(db.execute('SELECT COUNT(*) FROM batch').fetchone(), (0,))
            self.assertEqual(db.execute('SELECT COUNT(*) FROM artifact').fetchone(), (0,))
        self.assertTrue(f.prepare()['complete'])
        self.assertEqual(len(worker.calls), 2)

    def test_rejects_snapshot_context_mismatch_and_wrong_pinned_inventory(self):
        f, worker = Fixture(self, legacy=1), self.fake()
        good = f.inv_sha
        f.inv_sha = '0' * 64
        with self.assertRaisesRegex(ValueError, 'explicit SHA-256'):
            f.prepare()
        f.inv_sha = good
        f.def_type = 'minecraft:noise'
        f.refresh()
        with self.assertRaisesRegex(ValueError, 'flat overworld generator'):
            f.prepare()
        f.def_type = queue.GENERATOR
        f.packs.insert(2, 'other_builtin')
        f.refresh()
        with self.assertRaisesRegex(ValueError, 'active Hub registration'):
            f.prepare()
        f.packs = list(queue.PACKS)
        f.stored_generator = 'minecraft:noise'
        f.refresh()
        with self.assertRaisesRegex(ValueError, 'Persisted Hub worldgen conflicts'):
            f.prepare()
        self.assertEqual(worker.calls, [])
        self.assertFalse(f.db.exists())

    def test_rejects_different_checkpoint_batch_binding_and_modified_artifact(self):
        f, worker = Fixture(self, legacy=1, sparse=False), self.fake()
        f.prepare()
        with self.assertRaisesRegex(ValueError, 'exact world/audit/context/worker/batch binding'):
            f.prepare(batch_chunks=4)
        with closing(sqlite3.connect(f.db)) as db, db:
            bogus = queue.zlib.compress(b'X' * len(modern(f.old[0])))
            db.execute('UPDATE artifact SET zlib_nbt=?', (bogus,))
        with self.assertRaisesRegex(ValueError, 'artifact SHA-256 mismatch'):
            f.prepare()
        self.assertEqual(len(worker.calls), 1)

    def test_rejects_audit_that_omits_old_version_even_with_correct_hash_pins(self):
        f, worker = Fixture(self, legacy=2, sparse=False), self.fake()
        inv = queue.strict_json(f.inventory.read_bytes())
        for row in (inv, inv['regions']['r.-1.0.mca']):
            row['data_versions'] = {str(queue.native.CURRENT): row['chunks']}
        f.publish(inv)
        with self.assertRaisesRegex(ValueError, 'DataVersions differ from audited census'):
            f.prepare()
        self.assertEqual(worker.calls, [])

    def test_arcana_membership_and_occupied_index_are_enforced(self):
        c = fixture()
        with self.assertRaisesRegex(ValueError, 'membership/properties changed'):
            queue._typed_changes(c, modern(c, arcana='arcana:fixture[facing=south]'))
        root = Nbt(modern(c)).root()
        layer = root[1].data[b'sections'].data[1][0].data[b'block_states'].data
        data = bytearray(layer[b'data'].data)
        data[15] ^= 0x10
        layer[b'data'] = Tag(12, bytes(data))
        with self.assertRaisesRegex(ValueError, 'Occupied Arcana state changed'):
            queue._typed_changes(c, encode_nbt(root))

    def test_uniform_comparison_counts_duplicate_logical_palette_entries(self):
        uniform = ('minecraft:dirt',), None, None
        blocks = ('minecraft:stone', 'minecraft:stone'), struct.pack('>Q', 1) + bytes(255 * 8), True
        self.assertEqual(queue._pairs(uniform, blocks), Counter({('minecraft:dirt', 'minecraft:stone'): 4096}))


@unittest.skipUnless((queue.native.JDK / 'javac.exe').is_file() and queue.native.BUNDLE.is_file(), 'requires pinned offline runtime')
class NativeFixtureTest(unittest.TestCase):
    def test_pinned_worker_prepares_dense_region_then_resumes_without_launch(self):
        fixture = Fixture(self, legacy=65, sparse=False)
        result = fixture.prepare()
        self.assertTrue(result['complete'])
        self.assertEqual((result['new_batches'], result['prepared_old_chunks']), (1, 65))
        self.assertEqual(result['changes']['terrain']['arcana_cells_retained'], 65)
        self.assertFalse(result['candidate_jar_registry_verified'])
        with patch.object(queue.native, 'NativeChunkNormalizer', side_effect=AssertionError('unexpected JVM')):
            replay = fixture.prepare()
        self.assertEqual(result['checkpoint_sha256'], replay['checkpoint_sha256'])
        self.assertEqual(queue.hash_tree(fixture.world), fixture.files)


if __name__ == '__main__':
    unittest.main()
