"""Collect same-version saved state checks from the successful 26.3 runtime tests."""
import argparse
from hashlib import file_digest
import json
from pathlib import Path
import re
from zipfile import ZipFile


PAIR = re.compile(r'ARCANA_RESTORED_STATE_PROOF (\S+) (\S+)')
DEFAULT = re.compile(r'ARCANA_RESTORED_DEFAULT_PROOF (\S+) (\S+)')
PALETTE = re.compile(r'ARCANA_RESTORED_PALETTE_PROOF (\S+) (\S+)')
DATA_VERSION = 5023


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, required=True)
    parser.add_argument('--log', type=Path, required=True)
    parser.add_argument('--proof', type=Path, required=True)
    args = parser.parse_args()
    with args.jar.open('rb') as stream:
        sha = file_digest(stream, 'sha256').hexdigest()
    with ZipFile(args.jar) as jar:
        mapping = json.loads(jar.read('arcana/hub-restored-map.json'))['sources']
    log = args.log.read_text(encoding='utf-8', errors='replace')
    summary = re.search(r'All (\d+) required tests passed', log)
    if not summary or int(summary[1]) < 17 or 'ARCANA_RESTORED_TEST_JAR_SHA256 ' + sha not in log:
        parser.error('Expected all restored and existing GameTests from this exact release archive.')
    pairs = set(PAIR.findall(log))
    expected = {name: 64 if name.endswith('_trapdoor') else 1 for name in mapping}
    if len(pairs) != sum(expected.values()):
        parser.error(f'State proof count is {len(pairs)}, expected {sum(expected.values())}.')
    actual = {name: 0 for name in mapping}
    checks = set()
    defaults = set(DEFAULT.findall(log))
    for source, target in pairs:
        name, _, properties = source.partition('[')
        if name not in mapping or target != mapping[name] + ('[' + properties if properties else ''):
            parser.error(f'Unexpected proof pair: {source} -> {target}')
        actual[name] += 1
        checks.add((source, target, 'nested_id_compound'))
    if actual != expected or defaults != set(mapping.items()) or set(PALETTE.findall(log)) != defaults:
        parser.error('The proof did not cover each material, its default state, and native chunk palette formats.')
    # The 26.3 chunk palette uses a scalar identifier (or its NBT list wrapper)
    # for a default state. Its compound form can also omit default properties.
    for source, target in defaults:
        for form in ('nested_string', 'nested_wrapper', 'nested_id_compound'):
            checks.add((source, target, form))
    res = {'schema': 'arcana-hub-restored-datafixer-v1', 'current_data_version': DATA_VERSION,
           'jar_sha256': sha, 'redstone_signal_verified': 'ARCANA_RESTORED_REDSTONE_PROOF_OK' in log,
           'checks': [{'data_version': DATA_VERSION, 'source': a, 'target': b, 'form': form, 'ok': True}
                      for a, b, form in sorted(checks)]}
    with args.proof.open('x', encoding='utf-8') as out:
        json.dump(res, out, indent=2)
        out.write('\n')
    print(f'ARCANA_RESTORED_PROOF_OK {len(pairs)} states, {len(checks)} saved forms, redstone={res["redstone_signal_verified"]}')


if __name__ == '__main__':
    main()
