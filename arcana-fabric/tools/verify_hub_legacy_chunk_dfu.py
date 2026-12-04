"""Bounded, read-only CHUNK DFU evidence for the pinned post-1.6 Hub reopen.

Run: python -IB tools/verify_hub_legacy_chunk_dfu.py --run proof --region r.-1.-1.mca
Repeat with another --region on the same run, or omit --region to process the
next unfinished region(s) in manifest order (--limit 1..8, default 1). Receipts
and a cumulative summary stay under build/hub-legacy-chunk-bulk-<run>. Only the
read-only region subdirectory of the known QA reopen is accessed. Java is an
offline test main compiled with javac, not a server, game, or Gradle task.
"""

import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
from inventory_hub_materials import (SCHEMA as INVENTORY_SCHEMA, QA_WORLD, NO_STATE_FIELDS, checked_bytes, raw_form,
                                     region_directory, section_palette, validate_qa_world)
from migration_codec import Nbt, Region
from scan_hub_physical import CURRENT, READ_ERRORS, compound, field, integer, members, occupied, section_data
from apply_hub_bulk_palette import independent
from prepare_hub_legacy_state_evidence import NAME, PROPERTY

PROJECT = TOOLS.parent
BUILD = PROJECT / 'build'
DIMENSION = 'minecraft:witchcraft_and_wizardry'
GENERATOR = 'minecraft:flat'
SOURCE = PROJECT / 'src/test/java/dev/mcharry/arcana/decor/material'
JAVA_FILES = tuple(SOURCE / (name + '.java') for name in ('LegacyHubChunkBulkEvidence', 'LegacyHubChunkEvidence', 'LegacyMaterialStates'))
MAIN = 'dev.mcharry.arcana.decor.material.LegacyHubChunkBulkEvidence'
JDK = PROJECT.parent / 'runtime/jdk-25.0.5.1/bin'
BUNDLE = Path.home() / '.gradle/caches/fabric-loom/26.3/minecraft-server.jar'
BUNDLE_SHA = 'd052f14d7a173734fba553711e5b570162e2f2a313267ee31a21b975a679be64'
PINS = {
    'hub-materials-inventory.json': 'b0e7507c301c0ccc4a6aa1df69aa85444aef0cbb14deddf8308683dfa141ab4b',
    'hub-material-legacy-state-requests.json': '321a446906c097614d7f1e8b14c551d79b33a3347c95c19cc263d36fa21d4f88',
    'hub-material-legacy-state-evidence.json': '87002901b4baa358ea55e7b4a4786e6b8c5c5e5a4a13031d8ad8b2c62b57872d',
    'hub-material-legacy-native-chunk-samples.json': '801484affcca1a7f2820ddad46ec2888509547c748a58ecf30021573d84c9b88',
}
MAX_REGIONS = 8
MAX_REGION = 16 * 1024 * 1024
MAX_PAYLOAD = 512 * 1024 * 1024
BUCKETS = ('matched', 'mismatched', 'unresolved', 'not_compared')
RECEIPT_SCHEMA = 'arcana-hub-legacy-chunk-region-evidence-v1'


def digest(data):
    return hashlib.sha256(data).hexdigest()


def json_bytes(data):
    return (json.dumps(data, sort_keys=True, separators=(',', ':')) + '\n').encode('ascii')


def pinned(path, sha, size_limit):
    independent(path)
    with path.open('rb') as stream:
        raw = stream.read(size_limit + 1)
    if len(raw) > size_limit or digest(raw) != sha:
        raise ValueError(f'input differs from pinned SHA-256 or exceeds size limit: {path}')
    return raw


def form_key(raw):
    if raw['encoding'] != 'compound':
        return raw['encoding'], raw['text']
    return ('compound', raw['name_key'], raw['name'], raw['properties_key'], tuple(map(tuple, raw['properties'])))


def snbt(form):
    if form[0] != 'compound':
        return None
    _, nk, name, pk, properties = form
    if (nk != 'Name' or not NAME.fullmatch(name) or pk not in (None, 'Properties')
            or (properties and pk is None) or len(dict(properties)) != len(properties)
            or any(not PROPERTY.fullmatch(k) or not isinstance(v, str) for k, v in properties)):
        return None
    fields = [f'Name:{json.dumps(name)}']
    if pk == 'Properties':
        fields.append('Properties:{' + ','.join(f'{k}:{json.dumps(v)}' for k, v in properties) + '}')
    return '{' + ','.join(fields) + '}'


@dataclass
class Basis:
    inventory: dict
    lookup: dict
    forms: dict
    samples: dict
    binding: dict


def load_basis():
    inventory, requests, individual, samples = (json.loads(pinned(BUILD / name, sha, 16 * 1024 * 1024))
                                                 for name, sha in PINS.items())
    if (inventory['schema'] != INVENTORY_SCHEMA or inventory['world'] != QA_WORLD.as_posix()
            or inventory['world_role'] != 'verified_post_1_6_qa_reopen' or inventory['dimension'] != DIMENSION
            or not inventory['complete'] or not inventory['sha256_verified_pre_post'] or inventory['read_errors']
            or inventory['external_files'] or any(r['external_chunks'] for r in inventory['regions'].values())):
        raise ValueError('expected the complete pinned QA inventory with no external chunk files')
    if (requests['inventory_sha256'] != next(iter(PINS.values()))
            or individual['schema'] != 'arcana-legacy-material-state-evidence-v1'
            or samples['schema'] != 'arcana-hub17-native-chunk-sample-evidence-v1' or samples['dimension'] != DIMENSION
            or any(r['target_data_version'] != CURRENT for r in (individual, samples))
            or any(r['candidate_write_authority'] is not False for r in (requests, individual, samples))):
        raise ValueError('incompatible individual or historical sample evidence')
    checks = {row['key']: row for row in requests['cases']}
    states = {row['key']: row for row in individual['cases']}
    if checks.keys() != states.keys() or len(checks) != len(requests['cases']) or len(states) != len(individual['cases']):
        raise ValueError('individual receipt did not cover the exact pinned request keys')
    forms, lookup = {}, {}
    for state, entry in sorted(inventory['states'].items()):
        for version, group in sorted(entry['by_version'].items()):
            if int(version) >= CURRENT:
                continue
            for index, raw in enumerate(group['raw_forms']):
                key = f'{version}:{index}:{state}'
                exact = form_key(raw)
                address = (int(version), exact)
                form = {'version': int(version), 'state': state, 'raw_form': {k: v for k, v in raw.items()
                        if k not in ('cells', 'example')}, 'inventory_cells': raw['cells']}
                if (native_snbt := snbt(exact)) is not None:
                    form['snbt'] = native_snbt
                if key in checks:
                    request, receipt = checks.pop(key), states[key]
                    if (request['data_version'] != int(version) or receipt['data_version'] != int(version)
                            or request['snbt'] != native_snbt or receipt['snbt'] != native_snbt
                            or request['cells'] != raw['cells'] or 'native_state' not in receipt):
                        raise ValueError(f'wrong pinned individual case: {key}')
                    form['pinned_expected'] = receipt['native_state']
                if address in lookup:
                    raise ValueError(f'duplicate exact form: {key}')
                # Stable numeric worker ID; the exact typed evidence is published by key.
                lookup[address] = str(len(forms))
                forms[lookup[address]] = (key, form)
    if checks:
        raise ValueError('pinned requests missing from inventory')
    by_sha = defaultdict(list)
    for row in samples['samples']:
        by_sha[row['raw_sha256']].append(row)
    code = (*JAVA_FILES, *(TOOLS / name for name in (Path(__file__).name, 'migration_codec.py', 'legacy_world.py',
            'scan_hub_physical.py', 'inventory_hub_materials.py', 'apply_hub_bulk_palette.py', 'prepare_hub_legacy_state_evidence.py')))
    binding = {'input_sha256': PINS, 'minecraft_bundle_sha256': BUNDLE_SHA,
               'source_sha256': {p.name: digest(p.read_bytes()) for p in code},
               'world': inventory['world'], 'dimension': DIMENSION, 'generator': GENERATOR, 'target_data_version': CURRENT}
    return Basis(inventory, lookup, forms, by_sha, binding)


def check_directory(directory, inventory):
    # Do not follow or hash unexpected paths; no entities, player data, or level.dat is opened.
    names = {p.name for p in directory.iterdir() if p.suffix.lower() in ('.mca', '.mcc', '.mcr')}
    if names != inventory['regions'].keys():
        raise ValueError('the QA terrain region set differs from the pinned manifest')


def harvest(path, record, basis):
    region = Region(path, raw=checked_bytes(path, record, MAX_REGION))
    if region.errors or len(region.chunks) != record['chunks'] or any(c.external for c in region.chunks.values()):
        raise ValueError(f'{path.name}: invalid allocations, chunk totals, or unexpected external chunk')
    versions, exacts = Counter(), Counter()
    items, chunk_counts, sample_hits, used_ids = [], {}, {}, set()
    payload = bytearray()
    for slot, chunk in sorted(region.chunks.items()):
        raw = chunk.payload(path)
        _, root = Nbt(raw).root()
        outer = compound(root)
        level = compound(outer.get(b'Level', root))
        version = integer(outer.get(b'DataVersion'))
        cx, cz = chunk.position
        if (cx, cz) != (integer(level.get(b'xPos')), integer(level.get(b'zPos'))) or not 1451 <= version <= CURRENT:
            raise ValueError(f'{path.name}/{slot}: slot address mismatch or unsupported DataVersion')
        versions[str(version)] += 1
        if version == CURRENT:
            continue
        counts, specs, seen = Counter(), {}, set()
        for tag in members(field(level, b'Sections', b'sections'), 10):
            y, palette, packed, padded = section_data(tag, version)
            if y in seen:
                raise ValueError(f'{path.name}/{slot}: duplicate section {y}')
            seen.add(y)
            section = compound(tag)
            raw_palette = section_palette(section)
            if not palette:
                if raw_palette is not None or section.keys() - NO_STATE_FIELDS:
                    raise ValueError(f'{path.name}/{slot}: unknown section without a block-state palette')
                continue
            entries = members(raw_palette, 8, 10)
            if len(entries) != len(palette):
                raise ValueError('raw and logical palette size mismatch')
            selected = {}
            for index, (count, _) in occupied(palette, packed, padded).items():
                raw_id = basis.lookup[version, raw_form(entries[index], palette[index])]
                exacts[raw_id] += count
                if 'snbt' in basis.forms[raw_id][1]:
                    selected[str(index)] = raw_id
                    counts[raw_id] += count
            if selected:
                specs[str(y)] = selected
        if not specs:
            continue
        sha = digest(raw)
        if sha in basis.samples:
            sample_hits[slot] = basis.samples[sha]
        if len(payload) + len(raw) > MAX_PAYLOAD:
            raise ValueError(f'{path.name}: one-region in-memory NBT payload exceeds {MAX_PAYLOAD} bytes')
        payload.extend(raw)
        used_ids.update(counts)
        chunk_counts[slot] = counts
        items.append({'slot': slot, 'version': version, 'x': cx, 'z': cz, 'sha256': sha, 'bytes': len(raw), 'sections': specs})
    if versions != record['data_versions']:
        raise ValueError(f'{path.name}: observed chunk versions differ from the pinned inventory')
    forms = {n: {k: v for k, v in basis.forms[n][1].items() if k in ('version', 'snbt', 'pinned_expected')} for n in used_ids}
    request = {'schema': 'arcana-legacy-chunk-bulk-worker-v1', 'target': CURRENT, 'chunks': items, 'forms': forms}
    return request, payload, chunk_counts, sample_hits, exacts


def java_env():
    return {k: v for k, v in os.environ.items() if k.upper() not in ('JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS',
                                                                      '_JAVA_OPTIONS', 'JDK_JAVAC_OPTIONS', 'CLASSPATH')}


def compile_worker(work):
    # Extract only hash-verified runtime JARs from the pinned bundle, not arbitrary archive paths.
    bundle = pinned(BUNDLE, BUNDLE_SHA, 96 * 1024 * 1024)
    import io
    jars_dir = work / 'pinned-runtime'
    jars_dir.mkdir()
    jars = []
    with zipfile.ZipFile(io.BytesIO(bundle)) as archive:
        for folder in ('versions', 'libraries'):
            listing = archive.read(f'META-INF/{folder}.list').decode('ascii')
            for line in listing.splitlines():
                sha, _, rel = line.split('\t')
                raw = archive.read(f'META-INF/{folder}/{rel}')
                if digest(raw) != sha:
                    raise ValueError(f'pinned bundle entry digest mismatch: {rel}')
                path = jars_dir / f'{len(jars)}.jar'
                path.write_bytes(raw)
                jars.append(path)
    classes = work / 'classes'
    classes.mkdir()
    classpath = os.pathsep.join(map(str, jars))
    subprocess.run([str(JDK / 'javac.exe'), '--release', '25', '-encoding', 'UTF-8', '-proc:none', '-cp', classpath,
                    '-d', str(classes), *map(str, JAVA_FILES)], check=True, timeout=120, cwd=work, env=java_env())
    if not all((classes / MAIN.rsplit('.', 1)[0].replace('.', '/') / (path.stem + '.class')).is_file() for path in JAVA_FILES):
        raise ValueError('javac did not produce the expected test classes')
    return os.pathsep.join((str(classes), classpath))


def worker_result(work, classpath, scratch, request, payload):
    data = json_bytes(request)
    if not request['chunks']:
        return {'requests_sha256': digest(data), 'target': CURRENT, 'chunks': [], 'individual': {}}
    (scratch / 'requests.json').write_bytes(data)
    subprocess.run([str(JDK / 'java.exe'), '-Xmx2G', '-XX:ActiveProcessorCount=4', '-cp', classpath, MAIN, str(scratch)],
                   input=payload, check=True, timeout=600, cwd=work, env=java_env())
    result = json.loads((scratch / 'result.json').read_bytes())
    if (result['requests_sha256'] != digest(data) or result['target'] != CURRENT
            or result['individual'].keys() != request['forms'].keys()):
        raise ValueError('native worker disagrees with the pinned request')
    return result


def empty_counts():
    return dict.fromkeys(BUCKETS, 0)


def merge_group(target, source):
    for label, row in source.items():
        total = target.setdefault(label, {'cells': 0, 'example': row['example']})
        total['cells'] += row['cells']


def make_receipt(name, record, basis, request, chunk_counts, sample_hits, exacts, result):
    receipt_forms = {}
    for form_id, count in exacts.items():
        key, form = basis.forms[form_id]
        row = receipt_forms[key] = {'raw_cells': count, 'counts': empty_counts()}
        if 'snbt' in form:
            row['individual'] = result['individual'][form_id]
            row['native_states'], row['chunk_unresolved'] = {}, {}
        else:
            row['counts']['not_compared'] = count
    chunks = {r['slot']: r for r in result['chunks']}
    if len(chunks) != len(result['chunks']) or chunks.keys() != chunk_counts.keys():
        raise ValueError('native worker did not return every requested chunk exactly once')
    overlap, raw_chunks = [], []
    for req in request['chunks']:
        slot = req['slot']
        row = chunks[slot]
        if row['sha256'] != req['sha256'] or row['forms'].keys() != chunk_counts[slot].keys():
            raise ValueError(f'{name}/{slot}: native worker returned changed chunk bytes or exact forms')
        raw_chunks.append({k: v for k, v in req.items() if k != 'sections'})
        observed = set()
        for form_id, buckets in row['forms'].items():
            key, form = basis.forms[form_id]
            counts = receipt_forms[key]['counts']
            target = receipt_forms[key]
            if buckets.keys() - {'states', 'unresolved'}:
                raise ValueError(f'{name}/{slot}: unexpected native outcome')
            total = 0
            expected = target['individual'].get('state')
            if 'pinned_expected' in form and expected != form['pinned_expected']:
                raise ValueError(f'{name}/{slot}: pinned individual result differs')
            for bucket, groups in buckets.items():
                for label, cell in groups.items():
                    x, _, z = cell['example']
                    n = cell['cells']
                    if type(n) is not int or n <= 0 or (x // 16, z // 16) != (req['x'], req['z']):
                        raise ValueError(f'{name}/{slot}: invalid count or outcome coordinate')
                    total += n
                    if bucket == 'unresolved' or expected is None:
                        counts['unresolved'] += n
                    else:
                        match = label == expected
                        counts['matched' if match else 'mismatched'] += n
                        if 'pinned_expected' in form:
                            observed.add((label, match))
                merge_group(target['native_states' if bucket == 'states' else 'chunk_unresolved'], groups)
            if total != chunk_counts[slot][form_id]:
                raise ValueError(f'{name}/{slot}: Python and Java source occupancy differ for {key}')
        for sample in sample_hits.get(slot, ()):
            overlap.append({'file': sample['file'], 'slot': slot, 'raw_sha256': row['sha256'],
                            'same_state_and_comparison_seen_in_chunk': sample['data_version'] == req['version']
                            and (sample.get('native_state'), sample.get('matches_individual_state_evidence')) in observed})
    if any(row['raw_cells'] != sum(row['counts'].values()) for row in receipt_forms.values()):
        raise ValueError('native outcomes do not partition all stored legacy cells')
    return {'schema': RECEIPT_SCHEMA, 'binding_sha256': digest(json_bytes(basis.binding)), 'region': name,
            'region_sha256_pre_post': record['sha256'], 'region_bytes': record['bytes'], 'candidate_write_authority': False,
            'requests_sha256': result['requests_sha256'], 'chunks_by_version': record['data_versions'],
            'native_chunks': raw_chunks, 'sample_chunk_overlap': overlap, 'forms': receipt_forms}


def atomic_json(path, value, *, replace=False):
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix='receipt-', suffix='.tmp', delete=False) as stream:
        temp = Path(stream.name)
        try:
            stream.write(json_bytes(value))
            stream.flush()
            os.fsync(stream.fileno())
        except BaseException:
            stream.close()
            temp.unlink()
            raise
    try:
        if replace:
            if os.path.lexists(path):
                independent(path)
            os.replace(temp, path)
        else:
            os.link(temp, path)  # atomic no-clobber publication, including concurrent invocations
    finally:
        temp.unlink(missing_ok=True)


def summarize(run, basis):
    reports, forms, comparisons, sample_hits = {}, {}, {}, {}
    versions, total, cohort = Counter(), Counter(empty_counts()), Counter(empty_counts())
    native_chunk_count = 0
    by_key = dict(basis.forms.values())
    for path in sorted(run.glob('r.*.mca.json')):
        independent(path)
        raw = path.read_bytes()
        row = json.loads(raw)
        name = path.stem
        record = basis.inventory['regions'][name]
        if (row['schema'] != RECEIPT_SCHEMA or row['binding_sha256'] != digest(json_bytes(basis.binding))
                or row['candidate_write_authority'] is not False or row['region'] != name
                or row['region_sha256_pre_post'] != record['sha256'] or row['region_bytes'] != record['bytes']
                or row['chunks_by_version'] != record['data_versions']):
            raise ValueError(f'foreign or stale receipt: {path}')
        reports[name] = digest(raw)
        versions.update(row['chunks_by_version'])
        native_chunk_count += len(row['native_chunks'])
        for sample in row['sample_chunk_overlap']:
            sample_hits[sample['file']] = {'region': name, **sample}
        for key, entry in row['forms'].items():
            spec = by_key[key]
            counts = entry['counts']
            if (set(counts) != set(BUCKETS) or any(type(n) is not int or n < 0 for n in counts.values())
                    or entry['raw_cells'] <= 0 or sum(counts.values()) != entry['raw_cells']
                    or ('snbt' in spec) != ('individual' in entry) or bool(counts['not_compared']) != ('snbt' not in spec)):
                raise ValueError(f'{path}: invalid exact form count: {key}')
            form = forms.setdefault(key, dict(spec, counts=empty_counts(), raw_cells=0))
            form['raw_cells'] += entry['raw_cells']
            if 'individual' in entry and comparisons.setdefault(key, entry['individual']) != entry['individual']:
                raise ValueError(f'{path}: individual DFU changed between regions: {key}')
            for kind in ('native_states', 'chunk_unresolved'):
                if kind in entry:
                    merge_group(form.setdefault(kind, {}), entry[kind])
            for bucket, n in counts.items():
                form['counts'][bucket] += n
            total.update(counts)
            if 'pinned_expected' in spec:
                cohort.update(counts)
    complete = reports.keys() == basis.inventory['regions'].keys()
    for key, spec in by_key.items():
        observed = forms.get(key, {}).get('raw_cells', 0)
        if observed > spec['inventory_cells'] or (complete and observed != spec['inventory_cells']):
            raise ValueError(f'proof raw counts disagree with pinned inventory for {key}')
    for key, expected in comparisons.items():
        forms[key]['individual'] = expected
    return {'schema': 'arcana-hub-legacy-chunk-bulk-summary-v1', 'binding': basis.binding,
            'candidate_write_authority': False, 'complete_snapshot_region_coverage': complete,
            'region_receipts_sha256': reports, 'snapshot_regions': len(basis.inventory['regions']), 'chunks_by_version': dict(versions),
            'native_chunk_runs': native_chunk_count,
            'stored_legacy_cells_in_snapshot': sum(spec['inventory_cells'] for spec in by_key.values()),
            'stored_legacy_exact_forms_in_snapshot': len(by_key), 'counted_exact_forms': len(forms), 'counts': dict(total),
            'forms_with_at_least_one_cell_in_outcome': {b: sum(row['counts'][b] > 0 for row in forms.values()) for b in BUCKETS},
            'individual_receipt_cohort_counts': dict(cohort),
            'individual_receipt_cohort_snapshot_cells': sum(s['inventory_cells'] for s in by_key.values() if 'pinned_expected' in s),
            'individual_receipt_cohort_forms_seen': sum('pinned_expected' in row for row in forms.values()),
            'historical_sample_chunk_overlap': sample_hits,
            'sample_overlap_meaning': 'Same raw decompressed SHA-256 and a matching state/comparison in the chunk; historical receipt lacks exact coordinates.',
            'not_compared_meaning': 'No supported exact vanilla Name/Properties comparator (including Arcana registry IDs).',
            'source_hash_verification': 'Each receipt proves the pinned bytes before and after that region run; no all-world post-scan.',
            'forms': forms}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--run', required=True, help='short run name, not a path')
    parser.add_argument('--region', action='append', help='pinned region filename; repeat for up to eight')
    parser.add_argument('--limit', type=int, default=1, help='number of unfinished regions without an explicit --region')
    args = parser.parse_args(argv)
    if (not re.fullmatch(r'[a-z0-9][a-z0-9-]{0,31}', args.run) or not 1 <= args.limit <= MAX_REGIONS
            or (args.region and (len(set(args.region)) != len(args.region) or len(args.region) > MAX_REGIONS))):
        parser.error('invalid run name, duplicate/excessive regions, or limit outside 1..8')
    try:
        basis = load_basis()
        manifest = basis.inventory['regions']
        if args.region and any(name not in manifest for name in args.region):
            raise ValueError('requested region is not in the pinned reopen manifest')
        directory = region_directory(validate_qa_world())
        check_directory(directory, basis.inventory)
        independent(BUILD, directory=True)
        run = BUILD / f'hub-legacy-chunk-bulk-{args.run}'
        run.mkdir(exist_ok=True)
        independent(run, directory=True)
        summary = summarize(run, basis)
        done = summary['region_receipts_sha256']
        for name in args.region or ():
            if name in done:
                checked_bytes(directory / name, manifest[name], MAX_REGION)
                print(f'{name}: existing receipt and current region SHA-256 verified', flush=True)
        order = sorted(manifest, key=lambda name: manifest[name]['position'])
        selected = [name for name in args.region if name not in done] if args.region else [n for n in order if n not in done][:args.limit]
        if selected:
            with tempfile.TemporaryDirectory(prefix='legacy-chunk-work-', dir=BUILD) as work_name:
                work = Path(work_name)
                classpath = compile_worker(work)
                print('Compiled three legacy test classes with javac 25 against the pinned Minecraft 26.3 bundle.', flush=True)
                for name in selected:
                    record = manifest[name]
                    with tempfile.TemporaryDirectory(prefix='legacy-chunk-worker-', dir=work) as scratch_name:
                        scratch = Path(scratch_name)
                        request, payload, counts, hits, exacts = harvest(directory / name, record, basis)
                        result = worker_result(work, classpath, scratch, request, payload)
                        del payload
                        receipt = make_receipt(name, record, basis, request, counts, hits, exacts, result)
                    directory = region_directory(validate_qa_world())
                    check_directory(directory, basis.inventory)
                    checked_bytes(directory / name, record, MAX_REGION)
                    atomic_json(run / f'{name}.json', receipt)
                    print(f'{name}: {len(request["chunks"]):,} native CHUNK runs; {sum(exacts.values()):,} legacy cells; '
                          'pre/post SHA-256 verified', flush=True)
        summary = summarize(run, basis)
        atomic_json(run / 'summary.json', summary, replace=True)
        print(f'{run / "summary.json"}: {len(summary["region_receipts_sha256"])}/{summary["snapshot_regions"]} regions; '
              + ', '.join(f'{n:,} {key}' for key, n in summary['counts'].items()) + '; no writes authorized.', flush=True)
        return 0
    except (*READ_ERRORS, KeyError, TypeError, zipfile.BadZipFile, subprocess.SubprocessError) as failure:
        parser.exit(1, f'Legacy CHUNK proof stopped; previous committed region receipts are resumable: {failure}\n')


if __name__ == '__main__':
    sys.exit(main())
