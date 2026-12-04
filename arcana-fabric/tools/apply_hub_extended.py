"""Apply a SHA-256-pinned Hub 1.6 plan to an explicitly marked offline candidate.

Run with python -IB. This tool writes only the planned dimension's region
files, transient candidate-local staging/transaction files and a build ledger.
Never promote a clone with a transaction marker or a failed/missing ledger.
"""

import argparse
import os
from pathlib import Path
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub_bulk_palette import assert_lock, session_lock, stamp_transaction
from plan_hub_extended import (
    DIMENSION, HUB_REGION, IO_ERRORS, MARKER, MARKER_CONTENT, PLAN_SCHEMA, TRANSACTION,
    check_candidate, check_jar, collect_plan, digest_matches, evidence_file, file_sha256,
    fingerprint, fresh_report, independent, json_digest, load_proof, path_snapshot,
    project_map, publish_report, read_json, relative_region, stamp,
)

SCHEMA = 'arcana-hub-extended-apply-v1'


def fsync_directory(directory):
    # Windows does not expose a flushable directory handle via os.open().
    if os.name != 'nt':
        fd = os.open(directory, os.O_RDONLY | getattr(os, 'O_DIRECTORY', 0))
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def check_marker(world):
    marker = world / MARKER
    if independent(marker).st_size != len(MARKER_CONTENT) or marker.read_bytes() != MARKER_CONTENT:
        raise ValueError('offline candidate marker changed')


def verify_files(directory, records, external, replaced):
    """Check every input hash, including untouched .mca and every .mcc."""
    baseline = path_snapshot(directory)
    if {relative_region(name) for name in baseline} != (records.keys() | external.keys()):
        raise ValueError('candidate region/external file set differs from approved plan')
    for name, state in baseline.items():
        full = directory / name
        rel = relative_region(name)
        if rel in external:
            if file_sha256(full) != external[rel]['before_sha256']:
                raise ValueError(f'external region source changed: {rel}')
        else:
            row = records[rel]
            side = 'after' if rel in replaced else 'before'
            if fingerprint(full.read_bytes()) != (row[f'{side}_crc32'], row[f'{side}_sha256']):
                raise ValueError(f'region {side} fingerprint differs from approved plan: {rel}')
        if stamp(full) != state:
            raise ValueError(f'candidate changed during verification: {rel}')
    if path_snapshot(directory) != baseline:
        raise ValueError('candidate Hub changed during fingerprint verification')
    return baseline


def apply(world, expected, plan_sha, mapping, verified, metadata, report, lock_fd):
    directory = world / HUB_REGION
    transaction = world / TRANSACTION
    ledger = dict(metadata, schema=SCHEMA, dimension=DIMENSION, world=str(world), plan_sha256=plan_sha,
                  status='blocked', changed_regions=[], changed_chunks=0, changed_cells=0, errors=[])
    staged = []
    try:
        check_candidate(world)
        assert_lock(world, lock_fd)
        check_jar(world, metadata['jar_sha256'], metadata['map_sha256'])
        expected_regions = {row['path']: row for row in expected['regions']}
        if len(expected_regions) != len(expected['regions']):
            raise ValueError('plan has duplicate region records')

        def stage(row, path, rebuilt):
            if row != expected_regions.get(row['path']):
                raise ValueError(f'recomputed stage does not match approved region {row["path"]}')
            with tempfile.NamedTemporaryFile(dir=path.parent, delete=False, prefix='.arcana-migration-') as stream:
                temp = Path(stream.name)
                staged.append((row, path, temp))
                stream.write(rebuilt)
                stream.flush()
                os.fsync(stream.fileno())
            if fingerprint(temp.read_bytes()) != (row['after_crc32'], row['after_sha256']):
                raise ValueError(f'staged readback fingerprint differs: {row["path"]}')

        current = collect_plan(world, mapping, verified, metadata, stage=stage)
        if current['errors']:
            ledger['errors'].extend(current['errors'])
            raise ValueError('candidate preflight raised errors, no regions replaced')
        if current['status'] != 'verified' or json_digest(current) != json_digest(expected) or not staged:
            raise ValueError('recomputed candidate plan differs from the approved plan; no regions replaced')
        records = {row['path']: row for row in current['regions']}
        externals = {row['path']: row for row in current['external_files']}
        baseline = verify_files(directory, records, externals, set())
        assert_lock(world, lock_fd)
        check_marker(world)
        check_jar(world, metadata['jar_sha256'], metadata['map_sha256'])
        stamp_transaction(transaction, report)
        fsync_directory(world)
        replaced = set()
        for row, path, temp in staged:
            assert_lock(world, lock_fd)
            check_marker(world)
            # Recheck both fingerprints just before the atomic per-region rename.
            if (stamp(path) != baseline[path.name] or
                    fingerprint(path.read_bytes()) != (row['before_crc32'], row['before_sha256']) or
                    fingerprint(temp.read_bytes()) != (row['after_crc32'], row['after_sha256'])):
                raise ValueError(f'original or staged region changed immediately before replace: {row["path"]}')
            os.replace(temp, path)
            entry = dict(row, verified=False)
            ledger['changed_regions'].append(entry)
            if fingerprint(path.read_bytes()) != (row['after_crc32'], row['after_sha256']):
                raise ValueError(f'written region failed readback: {row["path"]}')
            entry['verified'] = True
            replaced.add(row['path'])
            ledger['changed_chunks'] += row['changed_chunks']
            ledger['changed_cells'] += row['changed_cells']
        fsync_directory(directory)
        verify_files(directory, records, externals, replaced)
        assert_lock(world, lock_fd)
        check_marker(world)
        check_jar(world, metadata['jar_sha256'], metadata['map_sha256'])
        if (ledger['changed_cells'] != current['changed_cells'] or ledger['changed_chunks'] != current['changed_chunks'] or
                len(replaced) != len(staged)):
            raise ValueError('post-write ledger does not match the approved change counts')
        ledger['status'] = 'committed'
        publish_report(report, ledger)
        fsync_directory(report.parent)
        transaction.unlink()
        return ledger
    except IO_ERRORS + (KeyError, AttributeError) as error:
        ledger['status'] = 'failed' if os.path.lexists(transaction) else 'blocked'
        ledger['errors'].append({'error': str(error)})
        publish_report(report, ledger)
        return ledger
    finally:
        for _, _, temp in staged:
            temp.unlink(missing_ok=True)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--candidate', '--world', type=Path, required=True, help='explicit marked offline candidate world')
    parser.add_argument('--proof', type=Path, required=True, help='same independent JSON proof used during planning')
    parser.add_argument('--plan', type=Path, required=True, help='verified read-only plan directly under project build/')
    parser.add_argument('--plan-sha256', required=True, help='exact independently recorded plan SHA-256')
    parser.add_argument('--report', type=Path, required=True, help='fresh apply ledger directly under project build/')
    args = parser.parse_args(argv)
    try:
        world = check_candidate(args.candidate)
        report = fresh_report(args.report)
        expected, plan_sha = read_json(evidence_file(args.plan))
        if not digest_matches(args.plan_sha256) or plan_sha != args.plan_sha256:
            raise ValueError('plan differs from the explicit --plan-sha256')
        mapping, map_hash = project_map(required=True)
        verified, metadata = load_proof(evidence_file(args.proof), mapping, map_hash)
        if (not isinstance(expected, dict) or expected.get('schema') != PLAN_SCHEMA or
                expected.get('world') != str(world) or expected.get('dimension') != DIMENSION or
                expected.get('status') != 'verified' or expected.get('errors') != [] or
                not isinstance(expected.get('regions'), list) or
                any(expected.get(key) != value for key, value in metadata.items())):
            raise ValueError('plan is not verified for this exact candidate, proof, map, JAR and Hub dimension')
        # Never create even a candidate lock. An existing independent empty
        # candidate lock is fine. No invocation ever opens any live-world lock.
        with session_lock(world, False) as lock_fd:
            if os.path.lexists(report):
                raise ValueError('apply report path already exists')
            ledger = apply(world, expected, plan_sha, mapping, verified, metadata, report, lock_fd)
        print(f'{ledger["status"]}; {ledger["changed_cells"]:,} cells; {len(ledger["changed_regions"])} regions; '
              f'{len(ledger["errors"])} errors; report: {report}')
        return int(ledger['status'] != 'committed')
    except IO_ERRORS as error:
        print(f'Extended Hub apply stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
