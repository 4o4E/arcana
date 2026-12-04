"""Assemble water planner evidence from independently SHA-pinned, completed isolated runs.

No Minecraft or Gradle process is started. Supply one positive full-suite log
from run-restored-gametests.py and one cold-water log from the exact same JAR.
"""

import argparse
from collections import Counter
from io import BytesIO
import os
from pathlib import Path
import re
import runpy
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import plan_hub_material_water as plan
from plan_hub_material_static import stable_json
from prove_hub16_save import absolute, check_path
from scan_hub_physical import artifact


TOOLS = Path(__file__).resolve().parent
MANIFEST = TOOLS.parent / 'src/test/resources/fabric.mod.json'
RUNNER = runpy.run_path(str(TOOLS / 'run-restored-gametests.py'), run_name='arcana_water_runner_contract')
HEADER = 'ARCANA_RESTORED_TEST_JAR_SHA256 '
SUITE = RUNNER['SUITE_MARKER']
STDO = re.compile(RUNNER['NATIVE_INFO'] + r'\[STDOUT\]: (.*)')
REGISTRY = 'ARCANA_HUB17_WATER_NATIVE_REGISTRY '
WIRES = 'ARCANA_HUB17_WATER_NATIVE_WIRES '
CHECK = 'ARCANA_HUB17_WATER_CHECK_OK '
GAME = plan.LOGS['game_test'][0]
COLD = plan.LOGS['cold_reopen'][0]
SHA = '[0-9a-f]{64}'
VANILLA_TESTS = {'data/minecraft/test_instance/always_pass.json':
                 '3935558aab8b6f68f3fa1557e0ca3a769548daedcf6228e4baef1c9dc57b3732'}


def raw_log(path, expected, label):
    path = plan.evidence_file(path)
    before = plan.stamp(path)
    with path.open('rb') as stream:
        raw = stream.read(32 * 1024 * 1024 + 1)
    if not 0 < len(raw) <= 32 * 1024 * 1024 or not raw.endswith(b'\n'):
        raise ValueError(f'{label} must be a complete UTF-8 log of at most 32 MiB')
    if not plan.is_sha(expected) or plan.digest(raw) != expected or plan.stamp(path) != before:
        raise ValueError(f'{label} does not match its independent SHA-256 pin')
    return raw


def exactly_one(values, label):
    if len(values) != 1:
        raise ValueError(f'expected exactly one {label}')
    return values[0]


def observed_json(lines, prefix):
    return plan.decode_json(exactly_one([line[len(prefix):] for line in lines if line.startswith(prefix)],
                                        prefix.strip()).encode('utf-8'))


def stock_suite_size(path):
    with ZipFile(check_path(path)) as archive:
        version = plan.decode_json(archive.read('version.json'))
        entries = [name for name in archive.namelist() if re.fullmatch(r'data/[^/]+/test_instance/.+\.json', name)]
        if ((version['id'], version['world_version']) != ('26.3', plan.CURRENT)
                or sorted(entries) != sorted(VANILLA_TESTS)
                or any(plan.digest(archive.read(name)) != VANILLA_TESTS[name] for name in entries)):
            raise ValueError('The native GameTest runtime does not have the pinned stock test instances')
    # The native all-pass line counts the stock optional always_pass test too.
    return len(entries)


def declared_suite_size(manifest_raw):
    entries = plan.decode_json(manifest_raw)['entrypoints']['fabric-gametest']
    if not isinstance(entries, list) or not entries or len(set(entries)) != len(entries):
        raise ValueError('invalid full GameTest entrypoint manifest')
    total = 0
    for name in entries:
        if not re.fullmatch(r'(?:[A-Za-z_$][\w$]*\.)+[A-Za-z_$][\w$]*', name, re.ASCII):
            raise ValueError('invalid GameTest entrypoint class name')
        source = MANIFEST.parents[1] / 'java' / Path(*name.split('.')).with_suffix('.java')
        count = len(re.findall(r'^\s*@GameTest\b', check_path(source).read_text(encoding='utf-8'), re.M))
        if count == 0:
            raise ValueError(f'missing GameTest declarations in {name}')
        total += count
    return total + stock_suite_size(RUNNER['COMMON'])


def suite_observations(raw, jar_sha):
    text = raw.decode('utf-8')
    lines = text.splitlines()
    if not lines or lines[0] != HEADER + jar_sha or sum(line.startswith(HEADER) for line in lines) != 1:
        raise ValueError('full GameTest suite header does not match the exact release JAR')
    if any(GAME in line or COLD in line for line in lines):
        raise ValueError('expected the raw full GameTest log, not a preassembled or cold witness')
    if not lines[-1].startswith(SUITE) or any(SUITE in line for line in lines[:-1]):
        raise ValueError('missing unique final successful process-exit footer from the isolated suite runner')
    # Hash the exact raw bytes before the footer, preserving the Windows Java log line endings.
    body, delimiter, footer_line = raw.removesuffix(b'\n').rpartition(b'\n')
    if not delimiter or not footer_line.startswith(SUITE.encode('ascii')):
        raise ValueError('suite result footer is not on its own physical line')
    body += delimiter
    footer = observed_json(lines, SUITE)
    manifest_raw = check_path(MANIFEST).read_bytes()
    expected_count = RUNNER['suite_count'](body)
    if (not isinstance(footer, dict) or type(footer.get('exit_code')) is not int or
            type(footer.get('required_tests')) is not int or expected_count != declared_suite_size(manifest_raw) or
            footer != dict(exit_code=0, jar_sha256=jar_sha, required_tests=expected_count,
                           suite_manifest_sha256=plan.digest(manifest_raw), log_body_sha256=plan.digest(body))):
        raise ValueError('full suite footer does not bind positive exit, all registered tests, exact JAR and raw log bytes')

    start = next(i for i, line in enumerate(lines) if RUNNER['SUITE_STARTED'].fullmatch(line))
    finish = next(i for i, line in enumerate(lines) if RUNNER['SUITE_PASSED'].fullmatch(line))
    observed = []
    for i, line in enumerate(lines):
        prefixes = (CHECK, REGISTRY, WIRES)
        if any(prefix in line for prefix in prefixes):
            match = STDO.fullmatch(line)
            if not start < i < finish or not match or not match[1].startswith(prefixes):
                raise ValueError('water observations must originate in the executing native GameTests')
            observed.append(match[1])
    names = [line[len(CHECK):] for line in observed if line.startswith(CHECK)]
    if Counter(names) != Counter(plan.GAME_CHECKS):
        raise ValueError('missing, duplicate or unexpected positive water behavior markers')

    native = observed_json(observed, REGISTRY)
    plan.require_object(native, ('minecraft', 'data_version', 'blocks', 'fluids'), 'observed native registry')
    target_registry = dict(native, schema=plan.REGISTRY_SCHEMA, jar_sha256=jar_sha)
    plan.new_registry(target_registry, jar_sha)

    wire = observed_json(observed, WIRES)
    plan.require_object(wire, ('data_version', 'pairs', 'wires'), 'observed native water wires')
    if (type(wire['data_version']) is not int or type(native['data_version']) is not int or
            wire['data_version'] != native['data_version'] or wire['wires'] != list(plan.WIRES) or
            wire['pairs'] != dict(zip(native['blocks'][plan.SOURCE]['states'], native['blocks'][plan.TARGET]['states']))):
        raise ValueError('native palette reads did not prove every exact state pair and wire')
    witness = dict(wire, jar_sha256=jar_sha, checks=dict.fromkeys(names, True))
    return target_registry, witness


def validate_cold(path, raw, log_sha, jar_sha):
    plan.verify_log(path, 'cold_reopen', log_sha, jar_sha)
    lines = raw.decode('utf-8').splitlines()
    if not lines or lines[0] != 'Staged Arcana JAR SHA-256: ' + jar_sha or not lines[-1].startswith(COLD):
        raise ValueError('cold transcript does not start with the exact staged JAR and end in the observed witness')
    first = exactly_one([i for i, line in enumerate(lines) if line == '=== native placement and save / 127.0.0.1:25573 ==='],
                        'cold placement/save phase')
    second = exactly_one([i for i, line in enumerate(lines) if line == '=== independent cold reopen and resave / 127.0.0.1:25573 ==='],
                         'independent cold resave phase')
    staged = exactly_one([(i, match.groups()) for i, line in enumerate(lines) if (match := re.fullmatch(
        rf'Fixture chunk SHA-256: first save ({SHA}), converted input ({SHA})', line))], 'first save and conversion fingerprint')
    resaved = exactly_one([(i, match[1]) for i, line in enumerate(lines) if (match := re.fullmatch(
        rf'Fixture chunk SHA-256: cold resave ({SHA})', line))], 'cold resave fingerprint')
    if not first < staged[0] < second < resaved[0] < len(lines) - 1 or len({*staged[1], resaved[1]}) != 3:
        raise ValueError('cold transcript does not show separate save, converted input, and resave bytes in sequence')
    wire_counts = observed_json(lines, 'Verified occupied input wires: ')
    tick_counts = observed_json(lines, 'Resaved native tick IDs: ')
    plan.require_object(tick_counts, plan.NATIVE_WATER_TICKS, 'cold tick IDs')
    if (type(observed_json(lines, COLD)['data_version']) is not int or
            wire_counts != dict(zip(plan.WIRES, (16, 1, 1))) or
            any(type(value) is not int for value in (*wire_counts.values(), *tick_counts.values())) or
            tick_counts['minecraft:flowing_water'] < 15 or tick_counts['minecraft:water'] < 3):
        raise ValueError('cold transcript fixture counts do not cover all inputs and native tick IDs')


def release_map(path, expected):
    path = check_path(absolute(path))
    before = plan.stamp(path)
    with path.open('rb') as stream:
        raw = stream.read(256 * 1024 * 1024 + 1)
    if len(raw) > 256 * 1024 * 1024 or not plan.is_sha(expected) or plan.digest(raw) != expected:
        raise ValueError('release JAR does not match its independent SHA-256 pin')
    with ZipFile(BytesIO(raw)) as archive:
        names = archive.namelist()
        for member in ('fabric.mod.json', plan.MAP_ENTRY):
            if names.count(member) != 1 or archive.getinfo(member).file_size > 65536:
                raise ValueError('release JAR lacks unambiguous water manifest and map entries')
        manifest = plan.decode_json(archive.read('fabric.mod.json'))
        mapping = archive.read(plan.MAP_ENTRY)
    if (plan.stamp(path) != before or (manifest['id'], manifest['version'], manifest['depends']['minecraft']) !=
            ('arcana', '1.7.0', '26.3') or plan.decode_json(mapping) != {'sources': {plan.SOURCE: plan.TARGET}}):
        raise ValueError('release JAR is not the exact water-only Arcana mapping for Minecraft 26.3')
    return plan.digest(mapping)


def output(path, extension):
    path = artifact(path)
    check_path(path.parent, directory=True)
    if path.suffix != extension or os.path.lexists(path):
        raise ValueError(f'output must be a fresh {extension} path: {path}')
    return path


def publish(work, path, data):
    pending = work / path.name
    with pending.open('xb') as stream:
        stream.write(data)
        stream.flush()
        os.fsync(stream.fileno())
    if os.name == 'nt':
        os.rename(pending, path)  # Windows rename does not replace an existing file.
    else:
        os.link(pending, path)
        pending.unlink()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'suite-log', 'cold-reopen-log', 'game-test-log', 'target-registry', 'proof'):
        parser.add_argument('--' + arg, type=Path, required=True)
    for arg in ('jar', 'suite-log', 'cold-reopen-log'):
        parser.add_argument('--' + arg + '-sha256', required=True)
    args = parser.parse_args(argv)
    try:
        game = output(args.game_test_log, '.log')
        registry = output(args.target_registry, '.json')
        proof = output(args.proof, '.json')
        if registry == proof or args.suite_log_sha256 == args.cold_reopen_log_sha256:
            raise ValueError('GameTest and cold runs and all evidence outputs must be distinct')
        jar_sha = args.jar_sha256
        map_sha = release_map(args.jar, jar_sha)
        cold_raw = raw_log(args.cold_reopen_log, args.cold_reopen_log_sha256, 'cold reopen')
        validate_cold(args.cold_reopen_log, cold_raw, args.cold_reopen_log_sha256, jar_sha)
        suite_raw = raw_log(args.suite_log, args.suite_log_sha256, 'full GameTest suite')
        registry_doc, game_witness = suite_observations(suite_raw, jar_sha)
        game_raw = suite_raw + (GAME + stable_json(game_witness) + '\n').encode('utf-8')
        if len(game_raw) > 32 * 1024 * 1024:
            raise ValueError('assembled GameTest log exceeds the planner size limit')
        registry_raw = (stable_json(registry_doc) + '\n').encode('utf-8')
        document = dict(schema=plan.PROOF_SCHEMA, minecraft=registry_doc['minecraft'], data_version=registry_doc['data_version'],
                        audit_sha256=plan.AUDIT_SHA, inventory_sha256=plan.INVENTORY_SHA,
                        source_registry_sha256=plan.SOURCE_REGISTRY_SHA, jar_sha256=jar_sha, map_sha256=map_sha,
                        target_registry_sha256=plan.digest(registry_raw), game_test_log_sha256=plan.digest(game_raw),
                        cold_reopen_log_sha256=args.cold_reopen_log_sha256)
        proof_raw = (stable_json(document) + '\n').encode('utf-8')
        with TemporaryDirectory(dir=proof.parent, prefix='.hub-water-runtime-') as temp:
            work = Path(temp)
            publish(work, game, game_raw)
            publish(work, registry, registry_raw)
            plan.verify_log(game, 'game_test', document['game_test_log_sha256'], jar_sha)
            published_registry, registry_sha = plan.read_document(registry)
            if registry_sha != document['target_registry_sha256']:
                raise ValueError('published target registry does not match the native observations')
            plan.new_registry(published_registry, jar_sha)
            publish(work, proof, proof_raw)  # Only after validated evidence is in place.
        print(f'Water runtime proof: {proof}\nProof SHA-256: {plan.digest(proof_raw)}')
        return 0
    except plan.ERRORS as error:
        print(f'Hub water evidence assembly stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
