"""Only disposable synthetic Anvil fixtures; never a Minecraft process or copied real world."""

from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
import apply_hub172_formal_clone as app
import apply_hub_spawner_decorations as raw
from migration_codec import Nbt, Region, SECTOR, compound, encode_nbt, number, string
from test_apply_hub_spawner_decorations import Stage, POS, ITEMS, listing, synth_root


def rewrite(path, slot, root):
    packed = zlib.compress(encode_nbt((b'', root)))
    header = bytearray(2 * SECTOR)
    struct.pack_into('>I', header, 4 * slot, (2 << 8) | 1)
    record = struct.pack('>IB', len(packed) + 1, 2) + packed
    path.write_bytes(header + record.ljust(SECTOR, b'\0'))


class Fixture:
    def __init__(self, folder):
        self.early = Stage(folder)
        self.root = folder
        self.world = folder / 'fabric-hub172-live-qa-fixture/world'
        self.world.parent.mkdir()
        self.early.world.rename(self.world)
        (self.world / raw.MARKER).unlink()
        (self.world.parent / app.MARKER).write_bytes(app.MARKER_BYTES)
        (self.world.parent / 'mods').mkdir()
        self.jar = self.world.parent / 'mods' / app.JAR
        self.jar.write_bytes(b'synthetic guard artifact')
        self.jar_sha = app.sha(self.jar.read_bytes())
        self.tx = self.world.parent / app.JOURNAL
        self.marker = self.world.parent / app.MARKER
        self.context = self.early.audit['known_uses_and_commands']
        self.context['enabled_datapacks'] = app.PACKS
        lvl = compound({b'Data': compound({b'DataPacks': compound({
            b'Enabled': listing(8, *(string(p) for p in app.PACKS)), b'Disabled': listing(8, string('file/hp'))})})})
        (self.world / 'level.dat').write_bytes(encode_nbt((b'', lvl)))
        (self.world / 'datapacks/disabled_pack').rename(self.world / 'datapacks/arcana_map_registration')
        pack = 'datapacks/arcana_map_registration/pack.mcmeta'
        self.context['files']['datapacks'] = [pack]
        self.context['inspected_script_files'] = [{'path': pack, 'sha256': app.sha((self.world / pack).read_bytes())}]
        self.groups, _ = raw.require_plan(self.early.plan, self.early.audit, self.early.policy)
        self.projection = {'regions': {}}
        for p, (origin, slot, original, selected, neighbor) in self.early.layout.items():
            pos = [p[0] // 16, p[2] // 16]
            path = self.world / origin.relative_to(self.early.world)
            root = Nbt(original).root()[1]
            storage = root.data[b'sections'].data[1][0].data[b'block_states'].data
            _, width, words = raw.packed_indices(storage, storage[b'palette'].data[1])
            storage[b'data'] = raw.pack_indices(width, words, [(neighbor, 0)])
            root.data[b'UnrelatedCurrentWorldEdit'] = number(4321)
            rewrite(path, slot, root)
            self.projection['regions'][path.name] = {'projected_slots': {str(slot): {
                'before_sha256': app.sha(original), 'projected_sha256': 'a' * 64}}}
            if p == POS:
                self.path, self.slot, self.pos = path, slot, pos
        self.save_manifest()

    def save_manifest(self):
        self.snapshot = app.hash_tree(self.world)
        (self.world.parent / app.SOURCE_MANIFEST).write_bytes(app.stable(dict(
            source=(self.root / 'fabric-server/world').as_posix(), world=self.world.as_posix(), role=app.ROLE,
            jar_sha256=self.jar_sha, files=self.snapshot)))

    def load_chunk(self):
        return Nbt(Region(self.path).chunks[self.slot].payload(self.path)).root()[1]

    def mutate(self, root):
        rewrite(self.path, self.slot, root)
        self.save_manifest()

    def run(self, apply=False, fault=None):
        actual_commit = app.commit
        with (patch.object(app, 'JAR_SHA', self.jar_sha),
              patch.object(app, 'evidence', return_value=(self.early.audit, self.groups, self.projection, {})),
              patch.object(app, 'artifact', return_value=ITEMS),
              patch.object(app, 'commit', side_effect=lambda *args: actual_commit(*args, hook=fault))):
            return app.run(self.world, apply, self.root, self.root / 'arcana-fabric/build')


class FormalCloneTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.fixture = Fixture(Path(temp.name).resolve())

    def test_read_only_then_commit_rebound_chunks_and_on_disk_zero(self):
        f = self.fixture
        before = dict(f.snapshot)
        result = f.run()
        self.assertTrue(result['projected_zero_cages'])
        self.assertFalse(result['verified_zero_cages'])
        self.assertFalse(f.tx.exists())
        self.assertEqual(app.hash_tree(f.world), before)
        result = f.run(apply=True)
        self.assertEqual((result['changed_cells'], result['changed_chunks'], result['rebound_chunks']), (2, 2, 2))
        self.assertTrue(result['verified_zero_cages'])
        self.assertFalse(result['promotion_authorized'])
        self.assertFalse(result['command_policy']['historical_unresolved_functions_cleared'])
        after = app.hash_tree(f.world)
        self.assertEqual(result['after_world_manifest_sha256'], app.sha(app.stable(after)))
        self.assertEqual({k for k in before if before[k] != after[k]}, set(result['changed_region_sha256']))
        state = app.document((f.tx / 'state.json').read_bytes())
        self.assertEqual(state['state'], 'committed')
        self.assertEqual(state['receipt_sha256'], app.sha((f.tx / 'receipt.json').read_bytes()))
        self.assertEqual(f.load_chunk().data[b'UnrelatedCurrentWorldEdit'].value(), 4321)
        with self.assertRaisesRegex(ValueError, 'already attempted'):
            f.run()

    def test_failure_after_swap_retains_stage_and_backup(self):
        f = self.fixture
        def fault(rel):
            raise OSError('interrupt after first swap')
        with self.assertRaisesRegex(OSError, 'first swap'):
            f.run(apply=True, fault=fault)
        self.assertEqual(app.hash_tree(f.world), f.snapshot)
        self.assertEqual(app.document((f.tx / 'state.json').read_bytes())['state'], 'rolled_back')
        self.assertTrue((f.tx / '0.before').is_file())
        self.assertFalse((f.tx / 'receipt.json').exists())

    def test_reject_extra_occupied_cage_and_quarantine_without_touching_world(self):
        f = self.fixture
        root, *_ = synth_root(POS, 16, True)  # leaves a second occupied cage without provenance
        f.mutate(root)
        with self.assertRaisesRegex(ValueError, 'unknown cage/decoration'):
            f.run(apply=True)
        self.assertEqual(app.hash_tree(f.world), f.snapshot)
        self.assertEqual(app.document((f.tx / 'state.json').read_bytes())['state'], 'retained_quarantined')

    def test_reject_conflicting_block_entity_and_pending_block_tick(self):
        f = self.fixture
        root = f.load_chunk()
        root.data[b'block_entities'].data[1].append(compound({b'id': string('minecraft:chest'),
            b'x': number(POS[0]), b'y': number(POS[1]), b'z': number(POS[2])}))
        f.mutate(root)
        with self.assertRaisesRegex(ValueError, 'conflicting old cage state or BE'):
            f.run()
        root.data[b'block_entities'].data[1].pop()
        root.data[b'block_ticks'] = listing(10, compound({b'x': number(POS[0]), b'y': number(POS[1]),
            b'z': number(POS[2]), b'i': string('minecraft:spawner')}))
        f.mutate(root)
        with self.assertRaisesRegex(ValueError, 'pending tick'):
            f.run()

    def test_reject_pending_postprocess_slot(self):
        f = self.fixture
        root = f.load_chunk()
        code = (POS[0] & 15) | ((POS[1] & 15) << 4) | ((POS[2] & 15) << 8)
        root.data[b'yPos'] = number(POS[1] // 16)
        root.data[b'PostProcessing'] = listing(9, listing(2, number(code, 2)))
        f.mutate(root)
        with self.assertRaisesRegex(ValueError, 'pending.*PostProcessing'):
            f.run()
        self.assertFalse(f.tx.exists())

    def test_reject_changed_live_script_or_unknown_hp_pack(self):
        f = self.fixture
        pack = f.world / 'datapacks/arcana_map_registration/pack.mcmeta'
        pack.write_bytes(b'new data')
        f.save_manifest()
        with self.assertRaisesRegex(ValueError, 'datapack content differs'):
            f.run()
        (f.world / 'datapacks/hp').mkdir()
        f.save_manifest()
        with self.assertRaisesRegex(ValueError, 'filesystem pack'):
            f.run()

    def test_reject_changed_saved_command(self):
        f = self.fixture
        root = f.load_chunk()
        root.data[b'block_entities'].data[1][0].data[b'Command'] = string('function hp:fixture')
        f.mutate(root)
        with self.assertRaisesRegex(ValueError, 'saved command content differs'):
            f.run()

    def test_reject_live_path_marker_with_crlf_and_manifest_drift(self):
        f = self.fixture
        with self.assertRaisesRegex(ValueError, 'fresh direct'):
            app.validate_world(f.root / 'fabric-server/world', f.root)
        f.marker.write_bytes(app.MARKER_BYTES.replace(b'\n', b'\r\n'))
        with self.assertRaisesRegex(ValueError, 'exact formal-clone'):
            f.run()
        f.marker.write_bytes(app.MARKER_BYTES)
        (f.world / 'unexpected-file').write_bytes(b'drift')
        with self.assertRaisesRegex(ValueError, 'byte-identical'):
            f.run()
        self.assertFalse(f.tx.exists())


if __name__ == '__main__':
    unittest.main()
