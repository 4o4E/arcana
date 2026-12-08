"""Small tests for the unified Hub workflow. No world installation or network."""

from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import hub_material_workflow as workflow
import migrate_hub_materials as migrate


class CensusTests(unittest.TestCase):
    def test_default_expansion_retains_the_saved_property_suffix(self):
        from hub_material_terrain_route import target_for_saved

        source, target = 'minecraft:oak_leaves', 'arcana:hub_material/oak_leaves'
        suffix = '[distance=7,persistent=false,waterlogged=false]'
        exact = {source + suffix: target + suffix}
        compact = {source: (source + suffix, target)}
        saved = '[distance=7,persistent=false]'
        self.assertEqual(target_for_saved(source + saved, exact, compact), (source + suffix, target + saved))
        self.assertEqual(target_for_saved(source + '[waterlogged=true]', exact, compact), (None, None))

    def test_counts_occupied_types_and_does_not_claim_legacy_or_proxy(self):
        samples = {
            'minecraft:black_concrete': {'5023': (3, 'changed', 'minecraft:black_concrete'),
                                         '2578': (1, 'changed', 'minecraft:black_concrete')},
            'minecraft:air': {'5023': (300, 'unchanged', 'minecraft:air')},
            'minecraft:water': {'5023': (11, 'native-render', 'minecraft:water[level=0]')},
            'arcana:hub_state/minecraft/anvil/a': {'5023': (2, 'unresolved', None)},
        }
        states, observed = {}, {}
        for key, forms in samples.items():
            states[key] = {'cells': sum(value[0] for value in forms.values()), 'by_version': {
                version: {'cells': value[0], 'status': value[1], 'canonical_state': value[2]}
                for version, value in forms.items()}}
            observed[key] = {'cells': states[key]['cells'], 'by_version': {
                version: {'cells': value[0], 'example': [1, 2, 3]} for version, value in forms.items()}}
        source, target = 'minecraft:black_concrete', 'arcana:hub_material/black_concrete'
        inventory = {'states': observed, 'stored_cells': 317}
        audit = {'raw_states': states, 'states': {'minecraft:water[level=0]': {'proof': 'water'}},
                 'proofs': {'water': {'static_status': 'unchanged', 'native_direct_touch': True,
                                      'native_direct_unresolved': False}}}
        counts, holds, _, ready = migrate.classify(inventory, audit, {source: [target]}, {source: target})
        self.assertEqual(ready, {source: 3})
        self.assertEqual(counts['arcana_to_verify'], 2)
        self.assertEqual(counts['stored_air'], 300)
        self.assertEqual(holds['native_chunk_normalization_required'], 1)
        self.assertEqual(holds['native_renderer_or_context_proof_required'], 11)
        audit['proofs']['water']['native_direct_touch'] = False
        counts, holds, _, _ = migrate.classify(inventory, audit, {source: [target]}, {source: target})
        self.assertEqual(counts['unchanged'], 11)
        self.assertNotIn('native_renderer_or_context_proof_required', holds)
        states[source]['by_version']['5023']['cells'] = 4
        with self.assertRaisesRegex(ValueError, 'Mismatched occupancy'):
            migrate.classify(inventory, audit, {}, {})

    def test_live_path_is_never_an_input_to_workflow(self):
        with self.assertRaisesRegex(ValueError, 'no other world'):
            workflow.open_candidate(workflow.ROOT / 'fabric-server/world')


class TransactionTests(unittest.TestCase):
    def test_normalized_control_and_arcana_delta_form_one_exact_chain(self):
        with tempfile.TemporaryDirectory(prefix='arcana-synthetic-workflow-') as folder:
            world = Path(folder) / 'world'
            rel = workflow.HUB_REGION + 'r.0.0.mca'
            path = world / rel
            path.parent.mkdir(parents=True)
            path.write_bytes(b'legacy')
            source = {'files': workflow.hash_tree(world)}
            source_sha = 'c' * 64
            with patch.object(workflow, 'assert_lock'):
                base = workflow.write_regions(world, source_sha, source['files'],
                    [workflow.Edit(rel, b'legacy', b'normalized', {'1': {}})], None, phase='legacy_native_normalized')
                control = workflow.phase_tree(world, source, source_sha)
                self.assertEqual(workflow.tree_sha(control), base['after_world_sha256'])
                result = workflow.write_regions(world, source_sha, control,
                    [workflow.Edit(rel, b'normalized', b'arcana', {'1': {}})], None)
            self.assertEqual(result['before_world_sha256'], base['after_world_sha256'])
            self.assertEqual(workflow.phase_tree(world, source, source_sha), workflow.hash_tree(world))

    def test_second_write_failure_restores_first_and_does_not_issue_commit(self):
        with tempfile.TemporaryDirectory(prefix='arcana-synthetic-workflow-') as folder:
            world = Path(folder) / 'world'
            region = world / workflow.HUB_REGION
            region.mkdir(parents=True)
            paths = (region / 'r.0.0.mca', region / 'r.1.0.mca')
            for point in paths:
                point.write_bytes(b'old')
            original = workflow.hash_tree(world)
            edits = [workflow.Edit(p.relative_to(world).as_posix(), b'old', b'new', {'0': {}}) for p in paths]
            replace = workflow.os.replace

            def fault(source, target):
                if source.parent.name == 'after' and target == paths[1]:
                    raise OSError('fixture second file failed')
                return replace(source, target)

            with patch.object(workflow, 'assert_lock'), patch.object(workflow.os, 'replace', side_effect=fault):
                with self.assertRaisesRegex(OSError, 'fixture second'):
                    workflow.write_regions(world, 'a' * 64, original, edits, None)
            self.assertEqual(workflow.hash_tree(world), original)
            journal = world.parent / workflow.TRANSACTION
            self.assertTrue((journal / 'failed.json').is_file())
            self.assertFalse((journal / 'committed.json').exists())


if __name__ == '__main__':
    unittest.main()
