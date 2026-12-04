"""Read only the fixed historical Hub, auditing button/pickle context against QA hashes.

This diagnostic does not open the candidate named in the QA plan, its lock,
or any live world. The output is not a runtime proof and cannot authorize edits.
"""

import argparse
from collections import Counter, defaultdict
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import plan_hub_extended as plan

SCHEMA = 'arcana-hub-extended-context-inventory-v1'


def cell_observation(neighbours, at, data, chunk, guards):
    raw, version, issue = neighbours.observe(at, data, chunk, guards)
    return {'position': list(at), 'state': raw, 'data_version': version, 'issue': issue}


def inventory(qa, qa_sha, mapping, verified, metadata):
    directory = plan.hub_directory(plan.HISTORY)
    stamps = plan.path_snapshot(directory)
    qa_regions = {r['path']: r['before_sha256'] for r in qa['regions']}
    qa_externals = {r['path']: r['before_sha256'] for r in qa['external_files']}
    paths = plan.region_paths(directory, None)
    neighbours = plan.Neighbourhood(directory, stamps, mapping, metadata.get(plan.CONTEXT_SUPPORT_FIELD, ()), verified)
    region_hashes, entries, observed = {}, [], Counter()
    summary = defaultdict(lambda: {'support': Counter(), 'adjacent': Counter(), 'retained': Counter()})
    for i, path in enumerate(paths, 1):
        region = plan.Region(path)
        if region.errors:
            raise ValueError(f'{path.name}: malformed region allocation {region.errors[:3]}')
        neighbours.primary = region
        rel = plan.relative_region(path.name)
        region_hashes[rel] = plan.fingerprint(region.data)[1]
        for chunk in region.chunks.values():
            data = plan.decode_chunk(plan.payload_at(region, chunk, stamps), chunk.position)
            guards = None
            guards_checked = False
            for sy, section in data.sections.items():
                tracked = {i: s for i, s in enumerate(section.states) if plan.state_name(s) in plan.CONTEXTUAL}
                if not tracked:
                    continue
                counts = plan.occupancy(len(section.states), section.packed, section.padded, True)
                runs = plan.selected_runs(section.states, section.packed, section.padded, tracked)
                for idx, state in tracked.items():
                    count = counts.get(idx, (0, None))[0]
                    if not count:
                        continue
                    observed[state, data.version] += count
                    role, malformed = plan.classify(state)
                    _, name, props = plan.parse_state(state)
                    reason = plan.policy_reason(state, data.version, plan.full_chunk(data), chunk.external, mapping, verified)
                    if reason is None and data.version == plan.CURRENT and not plan.current_wire(data, section, chunk.position):
                        reason = 'unverified_current_chunk_wire_layout'
                    if not guards_checked and malformed is None:
                        guards = plan.guards_for(data, chunk.position)
                        guards_checked = True
                    for at in plan.selected_cells(runs.get(idx, ())):
                        position = tuple(plan.cell_position(chunk.position, sy, at))
                        record = {'region': rel, 'position': position, 'state': state, 'data_version': data.version}
                        result = reason
                        if malformed is None:
                            if result is None and guards is None:
                                result = 'untrusted_local_chunk_guards'
                            if result is None and not plan.tick_allowed(guards.get(sy, {}).get(at), role, state):
                                result = 'pending_tick_or_block_entity'
                            record['local_guard'] = result
                            support_pos, face, points = plan.context_geometry(role, props, position)
                            support = cell_observation(neighbours, support_pos, data, chunk.position, guards)
                            record.update(support_face=face, support=support, neighbours=[
                                cell_observation(neighbours, p, data, chunk.position, guards) for p in sorted(points)])
                            if result is None:
                                result = neighbours.reason(role, state, position, data, chunk.position, guards)
                            stats = summary[name]
                            stats['support'][support['state'] or '<unknown>'] += 1
                            for cell in record['neighbours']:
                                stats['adjacent'][cell['state'] or '<unknown>'] += 1
                        record['qa_policy'] = result or 'eligible'
                        summary[name]['retained'][record['qa_policy']] += 1
                        entries.append(record)
        if i == 1 or i % 40 == 0 or i == len(paths):
            print(f'{i}/{len(paths)} historical regions; {len(entries)} button/pickle cells', file=sys.stderr, flush=True)
    for name in sorted(n for n in stamps if n.endswith('.mcc')):
        region_hashes[plan.relative_region(name)] = plan.file_sha256(directory / name)
    if stamps != plan.path_snapshot(directory):
        raise ValueError('named historical snapshot changed during context inventory')
    qa_hashes = qa_regions | qa_externals
    mismatch = sorted(p for p in region_hashes.keys() | qa_hashes.keys() if region_hashes.get(p) != qa_hashes.get(p))
    for entry in entries:
        points = [entry['position']]
        if 'support' in entry:
            points.extend(cell['position'] for cell in (entry['support'], *entry['neighbours']))
        required = {plan.relative_region(f'r.{p[0] // 512}.{p[2] // 512}.mca') for p in points}
        sidecars = {plan.relative_region(f'c.{p[0] // 16}.{p[2] // 16}.mcc') for p in points}
        required |= sidecars & (region_hashes.keys() | qa_hashes.keys())
        entry['qa_hash_match'] = all(region_hashes.get(path) == qa_hashes.get(path) for path in required)
    qa_counts = {(s, int(v)): row['occupied_cells'] for s, versions in qa['tracked'].items()
                 if plan.state_name(s) in plan.CONTEXTUAL for v, row in versions.items() if row['occupied_cells']}
    qa_policy_matches = {}
    for name, totals in summary.items():
        checks = Counter()
        for s, versions in qa['tracked'].items():
            if plan.state_name(s) == name:
                for row in versions.values():
                    checks.update(row['retained'])
                    if row['changed_cells']:
                        checks['eligible'] += row['changed_cells']
        qa_policy_matches[name] = checks == totals['retained']
    return dict(metadata, schema=SCHEMA, world=str(plan.HISTORY), dimension=plan.DIMENSION, qa_plan_sha256=qa_sha,
                qa_region_scope_matches=not mismatch, qa_mismatched_paths=mismatch,
                qa_occupancy_matches=observed == qa_counts, qa_policy_matches=qa_policy_matches,
                count=len(entries), summary=dict(summary), entries=entries)


def project_receipts(inventory, inventory_sha, mapping, verified, metadata):
    if (inventory.get('schema') != SCHEMA or not inventory.get('qa_region_scope_matches') or
            not inventory.get('qa_occupancy_matches') or
            inventory.get('qa_policy_matches') != {name: True for name in plan.CONTEXTUAL} or
            any(inventory.get(key) != value for key, value in metadata.items())):
        raise ValueError('projection needs a complete, hash-matched audit of the supplied release proof')
    base = plan.SUPPORT - mapping.keys()
    candidates, counts, receipt_counts = [], Counter(), defaultdict(Counter)
    for entry in inventory['entries']:
        if entry.get('local_guard', 'no_exact_state') is not None or not entry['qa_hash_match']:
            continue
        _, block, props = plan.parse_state(entry['state'])
        if props.get('powered') == 'true':
            continue
        wet = block == 'minecraft:sea_pickle' and props['waterlogged'] == 'true'
        attach = entry['support']
        adjacent = entry['neighbours']
        if attach['issue'] is not None or any(other['issue'] is not None for other in adjacent):
            continue
        adjacent_states = {other['state'] for other in adjacent}
        if wet and not adjacent_states & plan.SOURCE_WATER:
            continue
        required = ({attach['state']} | (adjacent_states - (plan.SOURCE_WATER if wet else plan.AIR))) - base
        if any(state is None or not plan.support_scope(state, mapping) or
               (state in mapping and verified.get((state, plan.CURRENT)) != mapping[state]) for state in required):
            continue
        required |= {mapping[state] for state in required if state in mapping}
        category = 'waterlogged_sea_pickle' if wet else block.removeprefix('minecraft:')
        counts[category] += 1
        for state in required:
            receipt_counts[state][category] += 1
        candidates.append({'position': entry['position'], 'state': entry['state'], 'support': attach,
                           'support_face': entry['support_face'], 'requires': sorted(required)})
    return dict(metadata, schema='arcana-hub-extended-context-projection-v1', qa_plan_sha256=inventory['qa_plan_sha256'],
                context_inventory_sha256=inventory_sha, runtime_authorized=False, projected_cells=dict(counts),
                checks_to_test=sorted(plan.CONTEXT_SUPPORT_CHECKS), receipt_candidate_counts=dict(receipt_counts),
                candidates=candidates)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument('--qa-plan', type=Path, help='audit fixed historical raw data against plan input fingerprints')
    modes.add_argument('--project-inventory', type=Path, help='rank hypothetical receipts using a finished audit only')
    parser.add_argument('--proof', type=Path, required=True)
    parser.add_argument('--report', type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        out = plan.fresh_report(args.report)
        mapping, digest = plan.project_map(required=True)
        verified, metadata = plan.load_proof(plan.evidence_file(args.proof), mapping, digest)
        if args.project_inventory:
            audit, audit_sha = plan.read_json(plan.evidence_file(args.project_inventory))
            result = project_receipts(audit, audit_sha, mapping, verified, metadata)
            plan.publish_report(out, result)
            print(f'{len(result["candidates"]):,} conditional candidates, no runtime authorization; report: {out}')
            return 0
        qa, qa_sha = plan.read_json(plan.evidence_file(args.qa_plan))
        if (qa.get('schema') != plan.PLAN_SCHEMA or qa.get('status') != 'verified' or qa.get('dimension') != plan.DIMENSION or
                any(qa.get(k) != v for k, v in metadata.items())):
            raise ValueError('published QA plan does not match supplied exact release proof and mapping')
        result = inventory(qa, qa_sha, mapping, verified, metadata)
        plan.publish_report(out, result)
        print(f'{result["count"]:,} exact positions; all region hashes match QA: {result["qa_region_scope_matches"]}; report: {out}')
        return 0
    except plan.IO_ERRORS + (KeyError, AttributeError) as error:
        print(f'Hub context inventory stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
