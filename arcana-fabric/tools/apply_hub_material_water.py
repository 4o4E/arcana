"""Apply an exact Hub water preview only to its marked offline QA candidate (Python -IB).

Requires independently pinned preview and native proof bytes. A transaction
marker is authoritative: if it remains, discard the candidate, even if a
ledger was published. This tool never authorizes promotion.
"""

import argparse
import json
import os
from pathlib import Path
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub_bulk_palette import assert_lock, publish_report, session_lock
from apply_hub_extended import fsync_directory
from inventory_hub_materials import anvil_snapshot, checked_bytes, region_directory
import plan_hub_material_water as plan
from plan_hub_material_static import stable_json

SCHEMA = 'arcana-hub-material-water-apply-v1'
TRANSACTION = '.arcana-hub17-material-water-transaction'
# The planner's validation must still run during staging. This private prefix
# is ignored by the Anvil inventory; apply rejects any files left by an old run.
STAGE_PREFIX = '.hub-water-stage-'


def identity(pair):
    sha, size = pair
    return {'sha256': sha, 'bytes': size}


def require_unstarted(world):
    directory = plan.validate_path(world)
    if os.path.lexists(world / TRANSACTION) or any(
            path.name.casefold().startswith(STAGE_PREFIX) for path in directory.iterdir()):
        raise ValueError('abandoned water transaction or staging files found; discard this candidate')


def check_binding(world, lock, marker_sha, proof):
    plan.validate_root(world)
    assert_lock(world, lock)
    if plan.marker(world, proof['jar_sha256']) != marker_sha:
        raise ValueError('water candidate marker changed during apply')
    return region_directory(world)


def _apply(world, lock, baseline, expected, proof, marker_sha, preview_path, preview, preview_sha, report):
    transaction = world / TRANSACTION
    ledger = dict(schema=SCHEMA, status='blocked', world=world.as_posix(), dimension=plan.DIMENSION,
                  plan_sha256=preview_sha, marker_sha256=marker_sha, evidence=proof,
                  promotion_authorized=False, quarantined=False, changed_cells=0, changed_chunks=0,
                  regions={}, external_files={}, errors=[])
    staged = {}
    published = False
    committed = False
    try:
        require_unstarted(world)
        directory = check_binding(world, lock, marker_sha, proof)
        approval = plan.decode_json(preview)
        if (not isinstance(approval, dict) or approval.get('schema') != plan.PLAN_SCHEMA or
                approval.get('status') != 'preview_only' or approval.get('world') != world.as_posix() or
                approval.get('marker_sha256') != marker_sha or approval.get('evidence') != proof or
                not isinstance(approval.get('regions'), dict)):
            raise ValueError('not a water preview for this candidate and full native proof')

        def stage(name, row, path, rebuilt):
            if stable_json(row) != stable_json(approval['regions'].get(name)):
                raise ValueError(f'recomputed region differs from pinned water preview: {name}')
            with tempfile.NamedTemporaryFile(dir=path.parent, delete=False, prefix=STAGE_PREFIX) as stream:
                temp = Path(stream.name)
                staged[name] = (path, temp)
                stream.write(rebuilt)
                stream.flush()
                os.fsync(stream.fileno())

        # collect verifies typed ID-only changes, unchanged slots, and every
        # occupancy count. The on-disk copies must match those exact bytes.
        current = plan.collect(world, baseline, expected, proof, marker_sha, stage=stage)
        original_format = json.dumps(current, ensure_ascii=True, indent=2, sort_keys=True) + '\n'
        if preview != original_format.encode('utf-8'):
            raise ValueError('recomputed water preview does not exactly match the pinned preview bytes')
        changes = {name: row for name, row in current['regions'].items() if row['changed_chunks']}
        if not changes or changes.keys() != staged.keys() or current['planned_cells'] <= 0:
            raise ValueError('no complete set of proved water changes to apply')

        plan.validate_path(world)
        if anvil_snapshot(directory) != baseline:
            raise ValueError('candidate Anvil files changed before commit')
        for name, (_, temp) in staged.items():
            checked_bytes(temp, identity(changes[name]['after']))
        plan.map_from_candidate(world, proof['jar_sha256'], proof['map_sha256'])
        check_binding(world, lock, marker_sha, proof)
        checked_bytes(preview_path, identity((preview_sha, len(preview))))
        plan.fresh_report(report)

        journal = (stable_json(dict(schema=SCHEMA, world=world.as_posix(), plan_sha256=preview_sha,
                                    marker_sha256=marker_sha, report=report.as_posix())) + '\n').encode('utf-8')
        with transaction.open('xb') as stream:
            stream.write(journal)
            stream.flush()
            os.fsync(stream.fileno())
        fsync_directory(world)
        journal_identity = identity((plan.digest(journal), len(journal)))

        after = dict(baseline)
        for name, (path, temp) in staged.items():
            check_binding(world, lock, marker_sha, proof)
            checked_bytes(transaction, journal_identity)
            row = changes[name]
            checked_bytes(path, baseline[name])
            checked_bytes(temp, identity(row['after']))
            os.replace(temp, path)
            after[name] = baseline[name] | identity(row['after'])
            checked_bytes(path, after[name])
        fsync_directory(directory)
        if anvil_snapshot(directory) != after:
            raise ValueError('final readback differs from the approved Anvil hashes or file set')
        plan.map_from_candidate(world, proof['jar_sha256'], proof['map_sha256'])
        check_binding(world, lock, marker_sha, proof)
        checked_bytes(transaction, journal_identity)
        checked_bytes(preview_path, identity((preview_sha, len(preview))))
        plan.fresh_report(report)

        success = dict(ledger, status='committed_stage_only', changed_cells=current['planned_cells'],
                       changed_chunks=current['planned_chunks'], regions=current['regions'],
                       external_files=current['external_files'])
        publish_report(report, success)
        published = True
        fsync_directory(report.parent)
        transaction.unlink()  # Last fallible commit operation, as in static apply.
        committed = True
    except plan.ERRORS as error:
        quarantined = os.path.lexists(transaction)
        ledger.update(status='failed' if quarantined else 'blocked', quarantined=quarantined,
                      errors=[{'error': str(error)}])
        if published or not os.path.lexists(report):
            publish_report(report, ledger)
        return ledger
    finally:
        if not committed:
            for _, temp in staged.values():
                temp.unlink(missing_ok=True)
    return success


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ('candidate', 'inventory', 'audit', 'source-registry', 'target-registry', 'proof',
                'game-test-log', 'cold-reopen-log', 'report'):
        parser.add_argument('--' + key, type=Path, required=True)
    parser.add_argument('--proof-sha256', required=True)
    parser.add_argument('--plan', required=True, type=Path, help='original JSON from the water preview planner')
    parser.add_argument('--plan-sha256', required=True, help='independently reviewed SHA-256 of the preview file')
    args = parser.parse_args(argv)
    try:
        world = args.candidate
        require_unstarted(world)
        marker_sha = plan.marker(world)
        report = plan.fresh_report(args.report)
        preview_path = plan.evidence_file(args.plan)
        preview = preview_path.read_bytes()
        if not plan.is_sha(args.plan_sha256) or plan.digest(preview) != args.plan_sha256:
            raise ValueError('preview differs from explicit --plan-sha256')
        # Never create or replace the candidate's existing session.lock.
        with session_lock(world, apply=False) as lock:
            require_unstarted(world)
            baseline, expected, proof = plan.load_evidence(world, args)
            result = _apply(world, lock, baseline, expected, proof, marker_sha,
                            preview_path, preview, args.plan_sha256, report)
        if result['status'] != 'committed_stage_only':
            suffix = '; discard the quarantined candidate' if result['quarantined'] else ''
            raise ValueError(result['errors'][0]['error'] + suffix)
        print(f'{result["status"]}; {result["changed_cells"]:,} verified water cells; report: {report}')
        return 0
    except plan.ERRORS as error:
        print(f'Hub water apply stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
