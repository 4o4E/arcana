"""Exercise the apply transaction against synthetic temporary candidates only."""

import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import apply_hub_material_water as apply
import test_plan_hub_material_water as fixture
from migration_codec import Region, string
from test_inventory_hub_materials import make_external
from test_scan_hub_physical import list_section, object_state, tags, write_region

plan = apply.plan


class WaterApplyTest(unittest.TestCase):
    def setUp(self):
        self.f = fixture.WaterPlanTest()
        self.addCleanup(self.f.doCleanups)
        self.f.setUp()
        self.preview = self.f.files['report']
        self.report = self.f.build / 'apply.json'
        self.transaction = self.f.world / apply.TRANSACTION

    def prepare(self, *, multiple=False, external=False):
        if multiple:
            self.second = self.f.directory / 'r.1.0.mca'
            self.sidecar = self.f.directory / 'c.33.0.mcc'
            scalar = {b'sections': tags(10, list_section([string(plan.SOURCE)], sy=0))}
            unproved = {b'sections': tags(10, list_section([
                object_state(plan.SOURCE, {'level': '7'}, old=True)], sy=0))}
            write_region(self.second, {(32, 0): scalar, (33, 0): scalar, (34, 0): unproved})
            make_external(self.second, 1, self.sidecar)
            (self.f.directory / 'r.2.0.mca').touch()  # Unallocated but part of the pinned inventory.
        self.f.install_fixture(external=external)
        self.assertEqual(plan.main(self.f.args()), 0, self.f.stderr.getvalue())
        self.preview_sha = plan.digest(self.preview.read_bytes())
        return json.loads(self.preview.read_bytes())

    def args(self, **overrides):
        return self.f.args(**(dict(report=self.report, plan=self.preview, plan_sha256=self.preview_sha) | overrides))

    def assert_no_stage(self):
        self.assertFalse(list(self.f.directory.glob(apply.STAGE_PREFIX + '*')))

    def test_commits_only_verified_region_bytes(self):
        preview = self.prepare(multiple=True)
        saved = self.f.snapshot()
        old_region = Region(self.f.region)
        old_second = Region(self.second)
        preview_bytes = self.preview.read_bytes()
        self.assertEqual(apply.main(self.args()), 0, self.f.stderr.getvalue())
        self.assertEqual(self.preview.read_bytes(), preview_bytes)
        current = self.f.snapshot()
        self.assertEqual(current.keys(), saved.keys())
        self.assertEqual({p for p in current if current[p] != saved[p]},
                         {p.relative_to(self.f.stage).as_posix() for p in (self.f.region, self.second)})
        ledger = json.loads(self.report.read_bytes())
        self.assertEqual(ledger['status'], 'committed_stage_only')
        self.assertFalse(ledger['promotion_authorized'] or ledger['quarantined'])
        self.assertEqual(ledger['plan_sha256'], self.preview_sha)
        self.assertEqual(ledger['changed_cells'], 12290 + 4096)
        self.assertEqual(ledger['changed_chunks'], 2)
        self.assertEqual(ledger['external_files'], preview['external_files'])
        self.assertEqual(ledger['regions'], preview['regions'])
        for path in (self.f.region, self.second):
            raw = path.read_bytes()
            self.assertEqual([plan.digest(raw), len(raw)], preview['regions'][path.name]['after'])
        new_region = Region(self.f.region)
        self.assertEqual(new_region.chunks[1].sectors, old_region.chunks[1].sectors)  # Historical.
        new_second = Region(self.second)
        for slot in (1, 2):  # External and unproved modern wire, respectively.
            self.assertEqual(new_second.chunks[slot].sectors, old_second.chunks[slot].sectors)
        old = plan.decode_chunk(old_region.chunks[0].payload(self.f.region), (0, 0))
        new = plan.decode_chunk(new_region.chunks[0].payload(self.f.region), (0, 0))
        for key in (b'block_ticks', b'fluid_ticks', b'block_entities', b'opaque_marker'):
            self.assertEqual(new.fields[key], old.fields[key])
        self.assertEqual(plan.palette_items(new.sections[1].tag), [string(plan.TARGET)])
        self.assert_no_stage()
        self.assertFalse(self.transaction.exists())
        self.assertEqual(apply.main(self.args(report=self.f.build / 'replay.json')), 1)
        self.assertEqual(self.f.snapshot(), current)

    def test_requires_original_pinned_preview_not_just_matching_region_hashes(self):
        preview = self.prepare()
        saved = self.f.snapshot()
        self.assertEqual(apply.main(self.args(plan_sha256='a' * 64)), 1)
        self.assertFalse(self.report.exists())
        original = self.preview.read_bytes()
        preview['planned_cells'] += 1
        preview['promotion_authorized'] = True
        for raw in (original + b'\n', json.dumps(preview, indent=2, sort_keys=True).encode() + b'\n'):
            with self.subTest(bytes=len(raw)):
                self.preview.write_bytes(raw)
                self.assertEqual(apply.main(self.args(plan_sha256=plan.digest(raw))), 1)
                self.assertIn('does not exactly match the pinned preview bytes', self.f.stderr.getvalue())
                self.assertEqual(json.loads(self.report.read_bytes())['status'], 'blocked')
                self.report.unlink()
                self.assertEqual(self.f.snapshot(), saved)
                self.assert_no_stage()

    def test_full_proof_candidate_path_and_existing_lock_are_required(self):
        self.prepare()
        saved = self.f.snapshot()
        self.assertEqual(apply.main(self.args(candidate=self.f.temp / 'formal' / 'world')), 1)
        self.assertIn('requires an independent direct workspace child', self.f.stderr.getvalue())
        lock_bytes = self.f.lock.read_bytes()
        self.f.lock.unlink()
        self.assertEqual(apply.main(self.args()), 1)
        self.assertFalse(self.f.lock.exists())
        self.f.lock.write_bytes(lock_bytes)
        self.f.files['cold_reopen_log'].write_bytes(b'not the pinned witness')
        self.assertEqual(apply.main(self.args()), 1)
        self.assertIn('cold_reopen log SHA mismatch', self.f.stderr.getvalue())
        self.assertFalse(self.report.exists())
        self.assertEqual(self.f.snapshot(), saved)

    def test_external_only_plan_cannot_start_transaction(self):
        self.assertEqual(self.prepare(external=True)['planned_cells'], 0)
        saved = self.f.snapshot()
        self.assertEqual(apply.main(self.args()), 1)
        self.assertIn('no complete set of proved water changes', self.f.stderr.getvalue())
        self.assertFalse(self.transaction.exists())
        self.assertEqual(self.f.snapshot(), saved)

    def test_rechecks_marker_jar_and_stage_hash_before_commit(self):
        self.prepare()
        saved = self.f.snapshot()
        collect = plan.collect
        original_marker, original_jar = self.f.marker.read_bytes(), self.f.jar.read_bytes()
        marker = json.loads(original_marker)
        marker['nonce'] = 'b2' * 16
        for mutate, message in (
                (lambda: fixture.document(self.f.marker, marker), 'marker changed during apply'),
                (lambda: self.f.jar.write_bytes(original_jar + b'changed'), 'staged JAR SHA'),
                (lambda: next(self.f.directory.glob(apply.STAGE_PREFIX + '*')).write_bytes(b'bad staging'),
                 'Anvil bytes differ')):
            with self.subTest(message=message):
                def collect_and_mutate(*args, **kwargs):
                    result = collect(*args, **kwargs)
                    mutate()
                    return result

                with patch.object(plan, 'collect', side_effect=collect_and_mutate):
                    self.assertEqual(apply.main(self.args()), 1)
                self.assertIn(message, self.f.stderr.getvalue())
                self.assertFalse(self.transaction.exists())
                self.f.marker.write_bytes(original_marker)
                self.f.jar.write_bytes(original_jar)
                self.report.unlink()
                self.assertEqual(self.f.snapshot(), saved)

    def test_second_replace_failure_quarantines_and_never_reports_partial_success(self):
        preview = self.prepare(multiple=True)
        first_before, second_before = self.f.region.read_bytes(), self.second.read_bytes()
        replace = apply.os.replace

        def fail_second(source, destination):
            if destination == self.second:
                raise OSError('synthetic second replacement failure')
            return replace(source, destination)

        with patch.object(apply.os, 'replace', side_effect=fail_second):
            self.assertEqual(apply.main(self.args()), 1)
        self.assertNotEqual(self.f.region.read_bytes(), first_before)
        self.assertEqual(plan.digest(self.f.region.read_bytes()), preview['regions'][self.f.region.name]['after'][0])
        self.assertEqual(self.second.read_bytes(), second_before)
        self.assertEqual(json.loads(self.transaction.read_bytes())['plan_sha256'], self.preview_sha)
        ledger = json.loads(self.report.read_bytes())
        self.assertEqual(ledger['status'], 'failed')
        self.assertTrue(ledger['quarantined'])
        self.assertFalse(ledger['promotion_authorized'])
        self.assertEqual((ledger['changed_cells'], ledger['changed_chunks'], ledger['regions']), (0, 0, {}))
        self.assert_no_stage()
        saved = self.f.snapshot()
        with patch.object(plan, 'load_evidence', side_effect=AssertionError('already quarantined')):
            self.assertEqual(apply.main(self.args(report=self.f.build / 'retry.json')), 1)
        self.assertIn('candidate contains a transaction', self.f.stderr.getvalue())
        self.assertEqual(self.f.snapshot(), saved)

    def test_final_readback_covers_untouched_sidecars_and_lock(self):
        self.prepare(multiple=True)
        replace = apply.os.replace
        assert_lock = apply.assert_lock
        locks_seen = []

        def tamper_after_replace(source, destination):
            replace(source, destination)
            if destination == self.second:
                self.sidecar.write_bytes(b'synthetic external mutation')

        def track_lock(world, fd):
            assert_lock(world, fd)
            locks_seen.append(self.transaction.exists())

        with (patch.object(apply.os, 'replace', side_effect=tamper_after_replace),
              patch.object(apply, 'assert_lock', side_effect=track_lock)):
            self.assertEqual(apply.main(self.args()), 1)
        self.assertIn('final readback differs from the approved Anvil hashes or file set', self.f.stderr.getvalue())
        self.assertGreaterEqual(locks_seen.count(True), 2)
        self.assertTrue(self.transaction.exists())
        self.assertEqual(json.loads(self.report.read_bytes())['status'], 'failed')
        self.assert_no_stage()

    def test_finalization_failure_replaces_success_ledger_with_quarantine(self):
        self.prepare()
        unlink = Path.unlink

        def fail_journal(path, *args, **kwargs):
            if path == self.transaction:
                raise OSError('synthetic transaction finalization failure')
            return unlink(path, *args, **kwargs)

        with patch.object(Path, 'unlink', fail_journal):
            self.assertEqual(apply.main(self.args()), 1)
        self.assertTrue(self.transaction.exists())
        ledger = json.loads(self.report.read_bytes())
        self.assertEqual((ledger['status'], ledger['changed_cells']), ('failed', 0))
        self.assertTrue(ledger['quarantined'])
        self.assertFalse(ledger['promotion_authorized'])
        self.assert_no_stage()


if __name__ == '__main__':
    unittest.main()
