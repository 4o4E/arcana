"""Apply an independently pinned 1.7 static plan only to its exact offline QA clone.

No live path, 1.6 marker, unproved state, stale Anvil file, or partial plan is
accepted. A failed commit leaves its transaction marker; discard that clone.
"""

import argparse
import os
from pathlib import Path
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub_bulk_palette import assert_lock, independent, publish_report, session_lock, stamp_transaction
from apply_hub_extended import fsync_directory
from inventory_hub_materials import anvil_snapshot, checked_bytes, region_directory
from plan_hub_material_static import (DIMENSION, ERRORS, PLAN_SCHEMA, TRANSACTION, check_candidate,
                                     check_marker, collect_plan, evidence_arguments, fresh_report,
                                     is_sha, jar_evidence, load_evidence, read_document, stable_json)

SCHEMA = 'arcana-hub-material-static-apply-v1'


def verify_files(directory, plan, replaced):
    actual = anvil_snapshot(directory)
    rows = plan['regions']
    external = plan['external_files']
    if actual.keys() != rows.keys() | external.keys() or rows.keys() & external.keys() or not replaced <= rows.keys():
        raise ValueError('candidate Anvil region/external file set changed')
    for name, record in actual.items():
        rel = record['path']
        if name in external:
            row = external[name]
            correct = row['path'] == rel and row['before_sha256'] == row['after_sha256'] == record['sha256'] and row['bytes'] == record['bytes']
        else:
            row = rows[name]
            side = 'after' if name in replaced else 'before'
            correct = (row['path'] == rel and row[f'{side}_sha256'] == record['sha256'] and
                       row[f'{side}_bytes'] == record['bytes'])
        if not correct:
            raise ValueError(f'region readback differs from approved Anvil identity: {rel}')


def require_plan(expected, world, evidence, plan_sha, approved_sha):
    if not is_sha(approved_sha) or plan_sha != approved_sha:
        raise ValueError('plan differs from explicit --plan-sha256')
    if (not isinstance(expected, dict) or expected.get('schema') != PLAN_SCHEMA or
            expected.get('world') != world.as_posix() or expected.get('dimension') != DIMENSION or
            expected.get('status') != 'verified_stage_only' or expected.get('promotion_authorized') is not False or
            expected.get('errors') != [] or type(expected.get('changed_cells')) is not int or expected['changed_cells'] <= 0 or
            not isinstance(expected.get('regions'), dict) or not isinstance(expected.get('external_files'), dict) or
            any(expected.get(k) != v for k, v in evidence.metadata.items())):
        raise ValueError('expected independent exact verified stage-only static plan')


def apply(world, evidence, expected, plan_sha, report, lock_fd):
    directory = region_directory(world)
    transaction = world / TRANSACTION
    ledger = dict(evidence.metadata, schema=SCHEMA, status='blocked', dimension=DIMENSION, world=world.as_posix(),
                  plan_sha256=plan_sha, promotion_authorized=False, changed_cells=0, changed_chunks=0,
                  regions={}, external_files={}, changed_states={}, preserved_arcana_states={}, errors=[])
    staged = []
    started = False
    try:
        check_candidate(world)
        assert_lock(world, lock_fd)

        def stage(name, row, path, rebuilt):
            if row != expected['regions'].get(name):
                raise ValueError(f'recomputed region differs from approved static plan: {name}')
            with tempfile.NamedTemporaryFile(dir=path.parent, delete=False, prefix='.hub17-static-stage-') as fd:
                temp = Path(fd.name)
                staged.append((name, row, path, temp))
                fd.write(rebuilt)
                fd.flush()
                os.fsync(fd.fileno())
            checked_bytes(temp, {'sha256': row['after_sha256'], 'bytes': row['after_bytes']})

        current = collect_plan(world, evidence, stage=stage)
        if current['status'] != 'verified_stage_only' or stable_json(current) != stable_json(expected) or not staged:
            raise ValueError('recomputed static plan does not exactly match the independently approved plan')
        verify_files(directory, current, set())
        assert_lock(world, lock_fd)
        check_marker(world)
        jar_evidence(world, evidence.metadata['jar_sha256'], evidence.metadata['map_sha256'])
        stamp_transaction(transaction, report)
        started = True
        fsync_directory(world)
        replaced = set()
        for name, row, path, temp in staged:
            assert_lock(world, lock_fd)
            check_marker(world)
            independent(transaction)
            checked_bytes(path, {'sha256': row['before_sha256'], 'bytes': row['before_bytes']})
            checked_bytes(temp, {'sha256': row['after_sha256'], 'bytes': row['after_bytes']})
            os.replace(temp, path)
            entry = ledger['regions'][name] = dict(row, verified=False)
            checked_bytes(path, {'sha256': row['after_sha256'], 'bytes': row['after_bytes']})
            entry['verified'] = True
            replaced.add(name)
            ledger['changed_cells'] += row['changed_cells']
            ledger['changed_chunks'] += row['changed_chunks']
        fsync_directory(directory)
        verify_files(directory, current, replaced)
        assert_lock(world, lock_fd)
        check_marker(world)
        jar_evidence(world, evidence.metadata['jar_sha256'], evidence.metadata['map_sha256'])
        if (ledger['changed_cells'] != current['changed_cells'] or ledger['changed_chunks'] != current['changed_chunks'] or
                replaced != {name for name, row in current['regions'].items() if row['changed_chunks']}):
            raise ValueError('committed counts/regions do not match the verified plan')
        # Readback covers the entire file set, including unchanged regions and sidecars.
        ledger['regions'] = {name: dict(row, verified=True) for name, row in current['regions'].items()}
        ledger['external_files'] = current['external_files']
        ledger['changed_states'] = current['changed_states']
        ledger['preserved_arcana_states'] = current['preserved_arcana_states']
        ledger['status'] = 'committed_stage_only'
        publish_report(report, ledger)
        fsync_directory(report.parent)
        transaction.unlink()  # Last fallible commit operation; a crash can conservatively leave the marker.
    except ERRORS as error:
        ledger['status'] = 'failed' if started or os.path.lexists(transaction) else 'blocked'
        ledger['errors'].append({'error': str(error)})
        publish_report(report, ledger)
    finally:
        for _, _, _, temp in staged:
            temp.unlink(missing_ok=True)
    return ledger


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    evidence_arguments(parser)
    parser.add_argument('--plan', required=True, type=Path)
    parser.add_argument('--plan-sha256', required=True)
    args = parser.parse_args(argv)
    try:
        world = check_candidate(args.candidate)
        report = fresh_report(args.report)
        expected, plan_sha = read_document(args.plan)
        evidence = load_evidence(world, args)
        require_plan(expected, world, evidence, plan_sha, args.plan_sha256)
        # Acquire an existing independent lock only; never create it.
        with session_lock(world, False) as lock_fd:
            fresh_report(report)
            result = apply(world, evidence, expected, plan_sha, report, lock_fd)
        print(f'{result["status"]}; {result["changed_cells"]:,} verified cells; report: {report}')
        return int(result['status'] != 'committed_stage_only')
    except ERRORS as error:
        print(f'1.7 static apply stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
