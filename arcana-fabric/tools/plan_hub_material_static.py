"""Read-only 1.7 static material plan for a marked Hub QA clone (Python -IB).

Only exact raw 5023 states may be approved. The reviewed approval document
binds the visual audit, source inventory and packaged JAR map; it does not
establish native state safety. A separate exact-state GameTest/cold-save proof
is required. No output of this tool authorizes promotion or a release.
"""

import argparse
from collections import Counter
from copy import deepcopy
from dataclasses import dataclass
import hashlib
from io import BytesIO
import json
import os
from pathlib import Path
import re
import sys
from zipfile import BadZipFile, ZipFile

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
from apply_hub_bulk_palette import change_id, independent, palette_items, protected_cells, publish_report, stamp
from inventory_hub_materials import (DIMENSION, EXTERNAL, QA_WORLD, REGION_SUBPATH,
                                     SCHEMA as INVENTORY_SCHEMA, CheckedRegionPath,
                                     anvil_snapshot, location, region_directory)
from migration_codec import REGION, Region, encode_nbt
from plan_hub_extended import decode_chunk, unrelated_nbt  # Typed codec helpers only, no 1.6 policy.
from scan_hub_physical import (AIR, CURRENT, READ_ERRORS, artifact, compound, occupied, parse_state,
                               selected_runs, sha256_file, unique_object, writer_root_header, xyz)

WORKSPACE = TOOLS.parents[1]
STAGE = re.compile(r'fabric-hub17-stage-[a-zA-Z0-9_-]+\Z')
MARKER = '.arcana-hub17-material-static-candidate'
MARKER_CONTENT = b'arcana-hub-material-static-v1\n'
TRANSACTION = '.arcana-hub17-material-static-transaction'
PLAN_SCHEMA = 'arcana-hub-material-static-plan-v1'
APPROVALS_SCHEMA = 'arcana-hub-material-static-approvals-v1'
PROOF_SCHEMA = 'arcana-hub-material-static-native-proof-v1'
AUDIT_SCHEMA = 'arcana-hub-material-audit-v1'
VERSION = '1.7.0'
JAR_NAME = f'arcana-{VERSION}.jar'
MAP_ENTRY = 'arcana/hub-material-blocks-map.json'
PREFIX = 'arcana:hub_material/'
DECISION = 'confirmed_original_residual_static'
CONDITION = 'unconditional_static'
CHECKS = frozenset(('native_registry', 'exact_state', 'static_full_collision', 'static_full_face_support',
                    'static_dry_non_signal', 'static_no_block_entity', 'static_no_random_tick', 'save_reload',
                    'cold_reopen'))
SHA = re.compile(r'[0-9a-f]{64}\Z')
ERRORS = READ_ERRORS + (KeyError, TypeError, AttributeError, BadZipFile)


@dataclass(frozen=True)
class Rule:
    target: str
    cells: int


@dataclass(frozen=True)
class Evidence:
    files: dict
    states: dict
    rules: dict
    metadata: dict


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def is_sha(text):
    return isinstance(text, str) and SHA.fullmatch(text) is not None


def stable_json(document):
    return json.dumps(document, sort_keys=True, separators=(',', ':'), ensure_ascii=True, allow_nan=False)


def decode_json(raw):
    return json.loads(raw.decode('utf-8'), object_pairs_hook=unique_object)


def require_object(value, keys, what):
    if not isinstance(value, dict) or set(value) != set(keys):
        raise ValueError(f'invalid {what} fields')


def evidence_file(path):
    path = artifact(path)
    independent(path)
    return path


def read_document(path):
    raw = evidence_file(path).read_bytes()
    return decode_json(raw), digest(raw)


def fresh_report(path):
    path = artifact(path)
    if path.suffix != '.json' or os.path.lexists(path):
        raise ValueError('choose a fresh .json report directly under project build/')
    return path


def check_marker(world):
    path = world / MARKER
    if independent(path).st_size != len(MARKER_CONTENT) or path.read_bytes() != MARKER_CONTENT:
        raise ValueError('incorrect 1.7 static candidate marker')


def check_candidate(path):
    if not path.is_absolute():
        raise ValueError('candidate must have an absolute path')
    world = Path(os.path.abspath(path))
    if world != path or world.name != 'world' or world.parent.parent != WORKSPACE or not STAGE.fullmatch(world.parent.name):
        raise ValueError('candidate must be an independent direct workspace child fabric-hub17-stage-*/world')
    for directory in (*reversed(world.parents), world):
        independent(directory, directory=True)
    check_marker(world)
    directory = region_directory(world)
    if (os.path.lexists(world / TRANSACTION) or any(directory.glob('.hub17-static-stage-*')) or
            any(directory.glob('.arcana-migration-*'))):
        raise ValueError('incomplete candidate transaction found; discard the stage rather than rerun')
    return world


def jar_evidence(world, expected_jar, expected_map):
    if not is_sha(expected_jar) or not is_sha(expected_map):
        raise ValueError('invalid pinned JAR or packaged map SHA-256')
    mods = world.parent / 'mods'
    independent(mods, directory=True)
    jar = mods / JAR_NAME
    before = stamp(jar)
    jar_bytes = jar.read_bytes()
    if digest(jar_bytes) != expected_jar:
        raise ValueError('staged JAR SHA-256 differs from proof')
    with ZipFile(BytesIO(jar_bytes)) as zipped:
        if any(zipped.namelist().count(entry) != 1 for entry in ('fabric.mod.json', MAP_ENTRY)):
            raise ValueError('missing or duplicate staged Arcana metadata')
        manifest = decode_json(zipped.read('fabric.mod.json'))
        if manifest.get('id') != 'arcana' or manifest.get('version') != VERSION:
            raise ValueError('staged JAR is not Arcana 1.7.0')
        raw = zipped.read(MAP_ENTRY)
    for path in mods.iterdir():
        if path == jar or path.suffix.lower() != '.jar':
            continue
        independent(path)
        with ZipFile(path) as zipped:
            if path.name.lower().startswith('arcana-') or any(
                    decode_json(zipped.read(entry)).get('id') == 'arcana'
                    for entry in zipped.infolist() if entry.filename == 'fabric.mod.json'):
                raise ValueError(f'duplicate staged Arcana implementation: {path.name}')
    if stamp(jar) != before or digest(raw) != expected_map:
        raise ValueError('staged JAR changed or its packaged map differs from proof')
    mapping = decode_json(raw)
    if not isinstance(mapping.get('sources'), dict) or not mapping['sources']:
        raise ValueError('packaged native map has no sources object')
    for source, target in mapping['sources'].items():
        canonical, name, props = parse_state(source)
        if canonical != source or not name.startswith('minecraft:') or props or target != PREFIX + name.split(':', 1)[1]:
            raise ValueError(f'invalid packaged native mapping: {source!r}')
    return mapping['sources']


def exact_state(text):
    if not isinstance(text, str) or parse_state(text)[0] != text:
        raise ValueError(f'not an exact canonical block state: {text!r}')
    return parse_state(text)[1:]


def check_inventory(document):
    if (document.get('schema') != INVENTORY_SCHEMA or document.get('dimension') != DIMENSION or
            document.get('world_role') != 'verified_post_1_6_qa_reopen' or
            Path(document.get('world', '')) != QA_WORLD or document.get('complete') is not True or
            document.get('sha256_verified_pre_post') is not True or document.get('read_errors') != []):
        raise ValueError('expected a complete, hash-verified inventory of the exact 1.6 QA reopen')
    files = {}
    for key, pattern, prefix, suffix in (('regions', REGION, 'r', 'mca'), ('external_files', EXTERNAL, 'c', 'mcc')):
        if not isinstance(document[key], dict) or (key == 'regions' and not document[key]):
            raise ValueError('invalid reviewed Anvil file index')
        for name, row in document[key].items():
            pos = location(name, pattern, prefix, suffix)
            if (row['path'] != (REGION_SUBPATH / name).as_posix() or row['position'] != list(pos) or
                    not is_sha(row['sha256']) or type(row['bytes']) is not int or row['bytes'] < 0):
                raise ValueError(f'invalid reviewed Anvil identity: {name}')
            files[name] = {k: row[k] for k in ('path', 'position', 'sha256', 'bytes')}
    if not isinstance(document['states'], dict) or not document['states']:
        raise ValueError('reviewed inventory has no exact occupied states')
    return files


def verify_audit(audit, inventory_sha, rules):
    basis = audit['basis']
    if (audit.get('schema') != AUDIT_SCHEMA or basis['inventory']['sha256'] != inventory_sha or
            Path(basis['world']) != QA_WORLD or basis['dimension'] != DIMENSION or
            basis['native_data_version'] != CURRENT or basis['inventory_kind'] != 'isolated-post-1.6'):
        raise ValueError('visual audit is not bound to the exact reviewed QA inventory')
    for raw, rule in rules.items():
        item = audit['raw_states'][raw]['by_version'][str(CURRENT)]
        state = audit['states'][raw]
        proof = audit['proofs'][state['proof']]
        if (item.get('canonical_state') != raw or item.get('cells') != rule.cells or
                item.get('status') != 'changed' or state.get('status') != 'changed' or
                proof.get('static_status') != 'changed' or proof.get('native') != [] or
                proof.get('has_block_entity') is not False or proof.get('native_direct_touch') is not False or
                proof.get('native_direct_unresolved') is not False):
            raise ValueError(f'audit does not show exact occupied original static visual residue: {raw}')


def load_rules(document, states, mapping, proof):
    require_object(document, ('schema', 'inventory_sha256', 'audit_sha256', 'map_sha256', 'rules'), 'approvals')
    if document['schema'] != APPROVALS_SCHEMA or not isinstance(document['rules'], dict) or not document['rules']:
        raise ValueError('expected nonempty typed static approvals')
    rules = {}
    for raw, by_version in document['rules'].items():
        name, props = exact_state(raw)
        if not name.startswith('minecraft:') or name in AIR or props.get('waterlogged') == 'true':
            raise ValueError(f'not a dry vanilla static source: {raw}')
        require_object(by_version, ('by_version',), f'approvals for {raw}')
        require_object(by_version['by_version'], (str(CURRENT),), f'current-only DataVersion approval for {raw}')
        row = by_version['by_version'][str(CURRENT)]
        require_object(row, ('source', 'target', 'cells', 'decision', 'condition'), f'approval for {raw}')
        if row['source'] != raw or row['decision'] != DECISION or row['condition'] != CONDITION:
            raise ValueError(f'no reviewed original residual and unconditional exact static route for {raw}')
        target, target_props = exact_state(row['target'])
        if target != mapping.get(name) or not target.startswith(PREFIX) or props != target_props:
            raise ValueError(f'target is not an ID-only exact packaged-map state for {raw}')
        state = states.get(raw, {})
        observed = state.get('by_version', {}).get(str(CURRENT), {})
        cells = row['cells']
        if (type(cells) is not int or cells <= 0 or observed.get('cells') != cells or state.get('scope') != 'minecraft' or
                observed.get('property_status') not in ('name_only', 'observed_properties')):
            raise ValueError(f'approval does not cover a complete exact occupied state and count for {raw}')
        pair = proof['states'].get(row['target'])
        require_object(pair, ('source', 'checks'), f'native proof for {row["target"]}')
        if pair['source'] != raw or not isinstance(pair['checks'], dict) or set(pair['checks']) != CHECKS or any(
                value is not True for value in pair['checks'].values()):
            raise ValueError(f'missing positive exact native static-save proof for {raw}')
        rules[raw] = Rule(row['target'], cells)
    return rules


def load_evidence(world, args):
    reviewed, inventory_sha = read_document(args.inventory)
    files = check_inventory(reviewed)
    approvals, approvals_sha = read_document(args.approvals)
    audit, audit_sha = read_document(args.audit)
    proof, proof_sha = read_document(args.proof)
    if not isinstance(audit, dict) or not audit:
        raise ValueError('visual audit artifact must be a nonempty JSON object')
    if (approvals_sha != args.approvals_sha256 or approvals.get('inventory_sha256') != inventory_sha or
            approvals.get('audit_sha256') != audit_sha or not is_sha(approvals.get('map_sha256'))):
        raise ValueError('reviewed approvals SHA or audit/inventory/map binding differs')
    if (proof_sha != args.proof_sha256 or proof.get('schema') != PROOF_SCHEMA or proof.get('minecraft') != '26.3' or
            type(proof.get('data_version')) is not int or proof['data_version'] != CURRENT or
            proof.get('map_sha256') != approvals['map_sha256'] or
            not isinstance(proof.get('states'), dict) or not proof['states']):
        raise ValueError('wrong independent 1.7 native proof, target DataVersion or map SHA')
    logs = {}
    for key in ('game_test_log', 'cold_reopen_log'):
        path = evidence_file(getattr(args, key))
        sha = sha256_file(path)
        if independent(path).st_size == 0 or proof.get(f'{key}_sha256') != sha:
            raise ValueError(f'missing or mismatched native proof log: {path}')
        logs[f'{key}_sha256'] = sha
    if len(set(logs.values())) != 2:
        raise ValueError('GameTest and cold-reopen proof must be independent logs')
    mapping = jar_evidence(world, proof['jar_sha256'], proof['map_sha256'])
    rules = load_rules(approvals, reviewed['states'], mapping, proof)
    verify_audit(audit, inventory_sha, rules)
    return Evidence(files, reviewed['states'], rules, dict(inventory_sha256=inventory_sha, audit_sha256=audit_sha,
                    approvals_sha256=approvals_sha, proof_sha256=proof_sha, jar_sha256=proof['jar_sha256'],
                    map_sha256=proof['map_sha256'], **logs))


def current_wire(chunk, section, position):
    outer = compound(chunk.root[1])
    raw = compound(section.tag)
    nested = raw.get(b'block_states')
    return (chunk.version == CURRENT and b'sections' in outer and b'Level' not in outer and
            writer_root_header(outer, position) == 'compatible' and b'Y' in raw and raw[b'Y'].kind == 1 and
            nested is not None and b'palette' in compound(nested) and
            compound(nested).keys() <= {b'palette', b'data'})


def transform_chunk(payload, position, external, rules, outcomes, preserved):
    data = decode_chunk(payload, position)
    edits = {}
    guards = None
    for sy, section in data.sections.items():
        states = section.states
        if not states:
            continue
        interesting = {i for i, state in enumerate(states) if state.startswith('arcana:') or state in rules}
        if not interesting:
            continue  # The exact input hashes match the clean full inventory.
        counts = occupied(states, section.packed, section.padded)
        for i in interesting & counts.keys():
            if states[i].startswith('arcana:'):
                preserved[states[i]] += counts[i][0]
        if data.version != CURRENT:
            continue  # Even raw canonical IDs already known to 5023 are never overridden.
        selected = {i for i in interesting & counts.keys() if states[i] in rules}
        proposed = [rules[states[i]].target for i in sorted(selected)]
        collisions = {target for target, count in Counter(proposed).items() if count > 1 or target in states}
        runs = selected_runs(states, section.packed, section.padded, selected) if selected else {}
        for i in sorted(selected):
            state, target = states[i], rules[states[i]].target
            cells, first = counts[i]
            row = outcomes[state]
            row['observed_cells'] += cells
            row.setdefault('example', xyz(*position, sy, first))
            matching = runs.get(i, ())
            if not matching or matching[0][0] != first or sum(n for _, n in matching) != cells:
                raise ValueError('decoded exact runs differ from occupied palette count')
            if external:
                reason = 'external_chunk_is_read_only'
            elif data.status not in ('full', 'minecraft:full') or not current_wire(data, section, position):
                reason = 'unverified_current_full_wire_layout'
            elif target in collisions:
                reason = 'target_palette_collision'
            else:
                if guards is None:
                    guards = protected_cells(*position, data.fields)
                local = guards.get(sy, {})
                reason = ('protected_tick_or_block_entity' if any(
                          start <= at < start + length for at in local for start, length in matching) else None)
            if reason:
                row['retained'][reason] += cells
            else:
                edits.setdefault(sy, {})[i] = target
                row['changed_cells'] += cells
    if not edits:
        return None, 0
    if encode_nbt(data.root) != payload:
        raise ValueError('original chunk cannot be losslessly encoded')
    typed_before = unrelated_nbt(data, edits)
    previous = {}
    changes = 0
    for sy, replacements in edits.items():
        section = data.sections[sy]
        items = palette_items(section.tag)
        previous[sy] = deepcopy(items)
        counts = occupied(section.states, section.packed, section.padded)
        for i, target in replacements.items():
            change_id(items[i], target)  # No repack, alias replacement, or Arcana edit.
            changes += counts[i][0]
    updated = encode_nbt(data.root)
    after = decode_chunk(updated, position)
    if (updated == payload or encode_nbt(after.root) != updated or after.sections.keys() != data.sections.keys() or
            unrelated_nbt(after, edits) != typed_before):
        raise ValueError('typed non-target chunk fields changed')
    for sy, replacements in edits.items():
        old, new = data.sections[sy], after.sections[sy]
        expected = tuple(replacements.get(i, value) for i, value in enumerate(old.states))
        if (new.states != expected or new.packed != old.packed or new.padded != old.padded or
                len(new.states) != len(old.states) or any(item != previous[sy][i] for i, item in
                enumerate(palette_items(new.tag)) if i not in replacements)):
            raise ValueError('in-place readback differs from exact approved index-only expectation')
    return updated, changes


def collect_plan(world, evidence, stage=None):
    check_candidate(world)
    directory = region_directory(world)
    baseline = anvil_snapshot(directory)
    if baseline != evidence.files:
        raise ValueError('candidate is not an exact Anvil clone of the reviewed QA source')
    jar_evidence(world, evidence.metadata['jar_sha256'], evidence.metadata['map_sha256'])
    outcomes = {raw: {'target': rule.target, 'data_version': CURRENT, 'approved_cells': rule.cells,
                      'observed_cells': 0, 'changed_cells': 0, 'retained': Counter()}
                for raw, rule in sorted(evidence.rules.items())}
    preserved, references, records = Counter(), {}, {}
    report = dict(evidence.metadata, schema=PLAN_SCHEMA, world=world.as_posix(), dimension=DIMENSION,
                  status='blocked', promotion_authorized=False, changed_chunks=0, changed_cells=0,
                  changed_states=outcomes, preserved_arcana_states={}, regions=records, external_files={}, errors=[])
    names = sorted((name for name in baseline if REGION.fullmatch(name)), key=lambda name: baseline[name]['position'])
    for ordinal, name in enumerate(names, 1):
        entry = baseline[name]
        path = directory / name
        source = CheckedRegionPath(path, baseline, references)
        record = records[name] = {'path': entry['path'], 'changed_cells': 0, 'changed_chunks': 0,
                                  'before_sha256': entry['sha256'], 'after_sha256': entry['sha256'],
                                  'before_bytes': entry['bytes'], 'after_bytes': entry['bytes']}
        region = Region(source)
        if region.errors:
            raise ValueError(f'{name}: malformed chunk allocations: {region.errors[:10]}')
        replacements = {}
        for slot, chunk in sorted(region.chunks.items()):
            try:
                updated, n = transform_chunk(chunk.payload(source), chunk.position, chunk.external,
                                             evidence.rules, outcomes, preserved)
            except ERRORS as exc:
                raise ValueError(f'{name} chunk {chunk.position}: {exc}') from exc
            if updated is not None:
                replacements[slot] = updated
                record['changed_cells'] += n
        if replacements:
            rebuilt = region.rebuild(replacements)
            region.verify_replacement(Region(source, raw=rebuilt), replacements)
            record.update(after_sha256=digest(rebuilt), after_bytes=len(rebuilt), changed_chunks=len(replacements))
            if stage is not None:
                stage(name, record, path, rebuilt)
        report['changed_cells'] += record['changed_cells']
        report['changed_chunks'] += record['changed_chunks']
        if ordinal == 1 or ordinal % 20 == 0 or ordinal == len(names):
            print(f'{ordinal}/{len(names)} static candidate regions', file=sys.stderr, flush=True)
    for name, entry in baseline.items():
        if EXTERNAL.fullmatch(name):
            if name not in references:
                raise ValueError(f'unresolved external chunk {name}')
            report['external_files'][name] = {'path': entry['path'], 'before_sha256': entry['sha256'],
                                              'after_sha256': entry['sha256'], 'bytes': entry['bytes']}
    check_candidate_for_readback(world, staging=stage is not None)
    if anvil_snapshot(directory) != baseline:
        raise ValueError('candidate Anvil SHA-256 inputs changed during planning')
    expected = {k: v['cells'] for k, v in evidence.states.items() if k.startswith('arcana:')}
    if preserved != expected:
        raise ValueError('preserved Arcana IDs/cell counts differ from reviewed inventory')
    report['preserved_arcana_states'] = {k: {'before_cells': n, 'after_cells': n} for k, n in sorted(preserved.items())}
    if report['changed_cells'] != sum(row['changed_cells'] for row in outcomes.values()):
        raise ValueError('changed-state and changed-region cell totals disagree')
    for raw, row in outcomes.items():
        if row['observed_cells'] != row['approved_cells'] or sum(row['retained'].values()) + row['changed_cells'] != row['observed_cells']:
            raise ValueError(f'changed/retained accounting does not match approved occupied count: {raw}')
        if row['retained']:
            report['errors'].append({'raw': raw, 'retained': dict(row['retained'])})
    if report['changed_cells'] > 0 and not report['errors']:
        report['status'] = 'verified_stage_only'
    jar_evidence(world, evidence.metadata['jar_sha256'], evidence.metadata['map_sha256'])
    return report


def check_candidate_for_readback(world, staging=False):
    if not staging:
        check_candidate(world)
    else:
        check_marker(world)
        region_directory(world)
        if os.path.lexists(world / TRANSACTION):
            raise ValueError('unexpected transaction during static preflight')


def evidence_arguments(parser):
    parser.add_argument('--candidate', required=True, type=Path)
    for name in ('inventory', 'audit', 'approvals', 'proof', 'game-test-log', 'cold-reopen-log'):
        parser.add_argument(f'--{name}', required=True, type=Path)
    for name in ('approvals-sha256', 'proof-sha256'):
        parser.add_argument(f'--{name}', required=True)
    parser.add_argument('--report', required=True, type=Path)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    evidence_arguments(parser)
    args = parser.parse_args(argv)
    try:
        world = check_candidate(args.candidate)
        report = fresh_report(args.report)
        evidence = load_evidence(world, args)
        result = collect_plan(world, evidence)
        publish_report(report, result)
        print(f'{result["status"]}; {result["changed_cells"]:,} planned cells; '
              f'SHA-256 {sha256_file(report)}; report: {report}')
        return int(result['status'] != 'verified_stage_only')
    except ERRORS as error:
        print(f'1.7 static planning stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
