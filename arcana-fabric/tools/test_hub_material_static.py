"""Synthetic-only tests for the 1.7 exact native static plan/transaction gates."""

from contextlib import redirect_stderr, redirect_stdout
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import apply_hub_material_static as apply
import inventory_hub_materials as inventory
import plan_hub_material_static as plan
import scan_hub_physical as scan
from migration_codec import Region, compound, number, string
from test_inventory_hub_materials import make_external
from test_scan_hub_physical import list_section, longs, position, tags, write_region

SOURCE = 'minecraft:andesite'
TARGET = 'arcana:hub_material/andesite'
OLD = 'arcana:hub_block/andesite'


class MaterialStaticTest(unittest.TestCase):
    def setUp(self):
        self.workspace = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.project = self.workspace / 'arcana-fabric'
        self.build = self.project / 'build'
        self.build.mkdir(parents=True)
        self.enterContext(patch.object(plan, 'WORKSPACE', self.workspace))
        self.enterContext(patch.multiple(scan, PROJECT=self.project, BUILD=self.build))
        self.errors = self.enterContext(redirect_stderr(io.StringIO()))
        self.enterContext(redirect_stdout(io.StringIO()))
        self.instance = self.workspace / 'fabric-hub17-stage-test'
        self.world = self.instance / 'world'
        self.directory = self.world / inventory.REGION_SUBPATH
        self.directory.mkdir(parents=True)
        (self.world / plan.MARKER).write_bytes(plan.MARKER_CONTENT)
        (self.world / 'session.lock').touch()
        (self.instance / 'mods').mkdir()
        self.jar = self.instance / 'mods' / plan.JAR_NAME
        self.map_bytes = json.dumps({'sources': {SOURCE: TARGET}}).encode()
        with ZipFile(self.jar, 'w') as archive:
            archive.writestr('fabric.mod.json', json.dumps({'id': 'arcana', 'version': '1.7.0'}))
            archive.writestr(plan.MAP_ENTRY, self.map_bytes)
        self.game_log = self.build / 'test.log'
        self.game_log.write_text('synthetic test fixture, not native evidence', encoding='utf-8')
        self.reopen_log = self.build / 'reopen.log'
        self.reopen_log.write_text('synthetic reopen fixture, not native evidence', encoding='utf-8')
        self.proof = self.build / 'proof.json'
        self.approvals = self.build / 'approvals.json'
        self.audit = self.build / 'audit.json'
        self.audit.write_text('{"synthetic_visual_fixture":true}', encoding='utf-8')
        self.inv = self.build / 'inventory.json'
        self.region = self.directory / 'r.0.0.mca'
        self.region_historical = self.directory / 'r.1.0.mca'
        self.plan_path = self.build / 'plan.json'
        self.ledger = self.build / 'ledger.json'
        self.update_regions()
        self.write_evidence()

    def update_regions(self, *, protected=False, collision=False, external=False):
        palette = [string(state) for state in ('minecraft:air', SOURCE, OLD)]
        if collision:
            palette.append(string(TARGET))  # Even unused slots can collide after an in-place rename.
        values = [0] * 4096
        values[:6] = [1, 0, 2, 1, 1, 2]
        modern = {b'sections': tags(10, list_section(palette, longs(values, 4, True), sy=0)),
                  b'unknown_nonpalette_metadata': string('keep exactly')}
        if protected:
            modern[b'block_ticks'] = tags(10, position(3, 0, 0, i=SOURCE))
        write_region(self.region, {(0, 0): modern})
        if external:
            make_external(self.region, 0, self.directory / 'c.0.0.mcc')
        historical = {b'DataVersion': number(1631), b'Level': compound({b'xPos': number(32), b'zPos': number(0),
                      b'Status': string('full'), b'Sections': tags(10, list_section([string(SOURCE)], sy=0))})}
        write_region(self.region_historical, {(32, 0): historical})

    def write_evidence(self, rule_adjust=None, proof_adjust=None, audit_status='changed'):
        result = inventory.scan_materials(self.world)
        self.assertTrue(result['complete'], result['read_errors'])
        result['world'] = inventory.QA_WORLD.as_posix()  # No real-world access: just the expected artifact metadata.
        self.inv.write_text(plan.stable_json(result), encoding='utf-8')
        inv_sha = scan.sha256_file(self.inv)
        audit = {'schema': plan.AUDIT_SCHEMA, 'basis': {'inventory': {'sha256': inv_sha}, 'world': result['world'],
                 'dimension': result['dimension'], 'native_data_version': 5023, 'inventory_kind': 'isolated-post-1.6'},
                 'raw_states': {SOURCE: {'by_version': {'5023': {'canonical_state': SOURCE, 'cells': 3,
                                                                  'status': audit_status}}}},
                 'states': {SOURCE: {'status': audit_status, 'proof': 'synthetic'}},
                 'proofs': {'synthetic': {'static_status': audit_status, 'native': [], 'has_block_entity': False,
                                            'native_direct_touch': False, 'native_direct_unresolved': False}}}
        self.audit.write_text(plan.stable_json(audit), encoding='utf-8')
        rule = {'source': SOURCE, 'target': TARGET, 'cells': 3, 'decision': plan.DECISION, 'condition': plan.CONDITION}
        approvals = {'schema': plan.APPROVALS_SCHEMA, 'inventory_sha256': inv_sha,
                     'audit_sha256': scan.sha256_file(self.audit), 'map_sha256': plan.digest(self.map_bytes),
                     'rules': {SOURCE: {'by_version': {'5023': rule}}}}
        proof = {'schema': plan.PROOF_SCHEMA, 'minecraft': '26.3', 'data_version': 5023,
                 'map_sha256': plan.digest(self.map_bytes), 'jar_sha256': scan.sha256_file(self.jar),
                 'game_test_log_sha256': scan.sha256_file(self.game_log),
                 'cold_reopen_log_sha256': scan.sha256_file(self.reopen_log),
                 'states': {TARGET: {'source': SOURCE, 'checks': {check: True for check in plan.CHECKS}}}}
        if rule_adjust:
            rule_adjust(approvals)
        if proof_adjust:
            proof_adjust(proof)
        self.approvals.write_text(plan.stable_json(approvals), encoding='utf-8')
        self.proof.write_text(plan.stable_json(proof), encoding='utf-8')

    def args(self, applying=False):
        result = ['--candidate', str(self.world), '--inventory', str(self.inv), '--audit', str(self.audit),
                  '--approvals', str(self.approvals), '--approvals-sha256', scan.sha256_file(self.approvals),
                  '--proof', str(self.proof), '--proof-sha256', scan.sha256_file(self.proof), '--game-test-log',
                  str(self.game_log), '--cold-reopen-log', str(self.reopen_log), '--report',
                  str(self.ledger if applying else self.plan_path)]
        if applying:
            result += ['--plan', str(self.plan_path), '--plan-sha256', scan.sha256_file(self.plan_path)]
        return result

    def test_plan_readonly_then_synthetic_commit_exact_raw_states_and_hashes(self):
        old_bytes = self.region.read_bytes()
        historic_bytes = self.region_historical.read_bytes()
        self.assertEqual(plan.main(self.args()), 0, self.errors.getvalue())
        self.assertEqual(self.region.read_bytes(), old_bytes)
        self.assertEqual(self.region_historical.read_bytes(), historic_bytes)
        self.assertEqual(apply.main(self.args(applying=True)), 0, self.errors.getvalue())
        receipt = json.loads(self.ledger.read_bytes())
        self.assertEqual(receipt['status'], 'committed_stage_only')
        self.assertIs(receipt['promotion_authorized'], False)
        self.assertEqual(receipt['changed_states'][SOURCE]['changed_cells'], 3)
        self.assertEqual(receipt['preserved_arcana_states'], {OLD: {'before_cells': 2, 'after_cells': 2}})
        self.assertEqual(receipt['regions'][self.region.name]['before_sha256'], plan.digest(old_bytes))
        self.assertEqual(receipt['regions'][self.region.name]['after_sha256'], scan.sha256_file(self.region))
        self.assertEqual(receipt['regions'][self.region_historical.name]['before_sha256'],
                         receipt['regions'][self.region_historical.name]['after_sha256'])
        self.assertEqual(self.region_historical.read_bytes(), historic_bytes)
        self.assertFalse((self.world / plan.TRANSACTION).exists())
        old_chunk = Region(self.region, raw=old_bytes).chunks[0]
        post_chunk = Region(self.region).chunks[0]
        old = plan.decode_chunk(old_chunk.payload(self.region), (0, 0))
        new = plan.decode_chunk(post_chunk.payload(self.region), (0, 0))
        self.assertEqual(old.sections[0].packed, new.sections[0].packed)
        self.assertEqual(new.sections[0].states, ('minecraft:air', TARGET, OLD))
        self.assertEqual(old.fields[b'unknown_nonpalette_metadata'], new.fields[b'unknown_nonpalette_metadata'])

    def test_negative_proof_or_changed_log_is_not_authorized(self):
        self.write_evidence(proof_adjust=lambda doc: doc['states'][TARGET]['checks'].update(save_reload=False))
        self.assertEqual(plan.main(self.args()), 1)
        self.assertIn('missing positive exact native static-save proof', self.errors.getvalue())
        self.assertFalse(self.plan_path.exists())
        self.write_evidence()
        self.game_log.write_text('changed', encoding='utf-8')
        self.assertEqual(plan.main(self.args()), 1)
        self.assertFalse(self.plan_path.exists())

    def test_reviewed_approval_cannot_override_unchanged_or_native_visual_audit(self):
        for status in ('unchanged', 'native-render', 'unresolved'):
            with self.subTest(status=status):
                self.write_evidence(audit_status=status)
                self.assertEqual(plan.main(self.args()), 1)
                self.assertIn('audit does not show exact occupied original static visual residue', self.errors.getvalue())
                self.assertFalse(self.plan_path.exists())

    def test_old_version_and_guessed_alias_not_authorized(self):
        def historic(doc):
            by_version = doc['rules'][SOURCE]['by_version']
            by_version['1631'] = by_version.pop('5023')
        self.write_evidence(rule_adjust=historic)
        self.assertEqual(plan.main(self.args()), 1)
        self.assertIn('current-only DataVersion', self.errors.getvalue())
        self.write_evidence(rule_adjust=lambda doc: doc['rules'][SOURCE]['by_version']['5023'].update(source='minecraft:diorite'))
        self.assertEqual(plan.main(self.args()), 1)
        self.assertFalse(self.plan_path.exists())

    def test_protected_external_and_palette_collision_are_explicit_blockers(self):
        for case, reason in (('protected', 'protected_tick_or_block_entity'), ('external', 'external_chunk_is_read_only'),
                             ('collision', 'target_palette_collision')):
            with self.subTest(case=case):
                (self.directory / 'c.0.0.mcc').unlink(missing_ok=True)
                self.plan_path.unlink(missing_ok=True)
                self.update_regions(**{case: True})
                self.write_evidence()
                before = self.region.read_bytes()
                self.assertEqual(plan.main(self.args()), 1, self.errors.getvalue())
                result = json.loads(self.plan_path.read_bytes())
                self.assertEqual(result['status'], 'blocked')
                self.assertEqual(result['changed_states'][SOURCE]['retained'], {reason: 3})
                self.assertEqual(apply.main(self.args(applying=True)), 1)
                self.assertEqual(self.region.read_bytes(), before)
                self.assertFalse(self.ledger.exists())

    def test_rebuilt_bounds_lock_and_explicit_plan_digest_gate(self):
        self.assertEqual(plan.main(self.args()), 0, self.errors.getvalue())
        before = self.region.read_bytes()
        args = self.args(applying=True)
        args[-1] = '0' * 64
        self.assertEqual(apply.main(args), 1)
        self.assertIn('explicit --plan-sha256', self.errors.getvalue())
        (self.world / 'session.lock').unlink()
        self.assertEqual(apply.main(self.args(applying=True)), 1)
        self.assertFalse((self.world / 'session.lock').exists())
        self.assertFalse(self.ledger.exists())
        self.assertEqual(self.region.read_bytes(), before)

    def test_preflight_rejects_stale_untouched_region_and_bad_marker(self):
        self.assertEqual(plan.main(self.args()), 0, self.errors.getvalue())
        old_bytes = self.region.read_bytes()
        self.region_historical.write_bytes(self.region_historical.read_bytes() + b'\x00')
        self.assertEqual(apply.main(self.args(applying=True)), 1)
        result = json.loads(self.ledger.read_bytes())
        self.assertEqual(result['status'], 'blocked')
        self.assertIn('not an exact Anvil clone', result['errors'][0]['error'])
        self.assertEqual(self.region.read_bytes(), old_bytes)
        (self.world / plan.MARKER).write_bytes(b'arcana-hub-1.6-candidate\n')
        with self.assertRaisesRegex(ValueError, 'incorrect 1.7'):
            plan.check_candidate(self.world)
        with self.assertRaisesRegex(ValueError, 'direct workspace child'):
            plan.check_candidate(self.workspace / 'fabric-server' / 'world')

    def test_post_marker_failure_retains_transaction_and_blocks_retry(self):
        self.assertEqual(plan.main(self.args()), 0, self.errors.getvalue())
        actual_replace = apply.os.replace

        def fail_anvil_replace(source, target):
            if Path(target).suffix == '.mca':
                raise OSError('synthetic interruption just before replace')
            return actual_replace(source, target)

        with patch.object(apply.os, 'replace', side_effect=fail_anvil_replace):
            self.assertEqual(apply.main(self.args(applying=True)), 1)
        self.assertTrue((self.world / plan.TRANSACTION).exists())
        self.assertEqual(json.loads(self.ledger.read_bytes())['status'], 'failed')
        self.assertEqual(list(self.directory.glob('.hub17-static-stage-*')), [])
        with self.assertRaisesRegex(ValueError, 'discard the stage'):
            plan.check_candidate(self.world)


if __name__ == '__main__':
    unittest.main()
