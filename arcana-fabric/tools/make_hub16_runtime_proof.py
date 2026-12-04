"""Collect exact current-version terrain proof from native GameTests and a cold restart."""
import argparse
from collections import Counter
from hashlib import file_digest, sha256
import json
from pathlib import Path
import re
from zipfile import ZipFile


CURRENT = 5023
ROW = re.compile(r'ARCANA_HUB16_STATE (\d+) (\S+) (\S+)')
SUPPORT = re.compile(r'ARCANA_HUB16_CONTEXT_SUPPORT (\d+) (\S+)')
BASE = ['native_registry', 'exact_state', 'save_reload']
HOLD = {'minecraft:obsidian', 'minecraft:sponge', 'minecraft:wet_sponge'}
ROLES = {
    'minecraft:acacia_stairs': ('stairs', 80, ['native_stair_block', 'mixed_vanilla_shapes', 'water_tick']),
    'minecraft:sandstone_stairs': ('stairs', 80, ['native_stair_block', 'mixed_vanilla_shapes', 'water_tick']),
    'minecraft:jungle_button': ('button', 24, ['strong_support', 'button_redstone', 'wooden_arrow_release']),
    'minecraft:sea_pickle': ('sea_pickle', 8, ['strong_support', 'pickle_water_tick', 'pickle_cluster_light']),
}
ROLE_MARKERS = {
    'ARCANA_HUB16_STAIRS_OK', 'ARCANA_HUB16_BUTTON_OK', 'ARCANA_HUB16_PICKLE_OK',
    'ARCANA_HUB16_FURNITURE_PALETTE arcana:furniture/chair/up',
}


def digest(path):
    with path.open('rb') as stream:
        return file_digest(stream, 'sha256').hexdigest()


def build_proof(jar, game_log, cold_path):
    release = digest(jar)
    with ZipFile(jar) as archive:
        data = archive.read('arcana/hub-extended-map.json')
        mapping = json.loads(data)['sources']
        manifest = json.loads(archive.read('fabric.mod.json'))
    if (manifest.get('id'), manifest.get('version'), manifest.get('depends', {}).get('minecraft')) != ('arcana', '1.6.0', '26.3'):
        raise ValueError('Expected official Arcana 1.6.0 for Minecraft 26.3.')
    cold = json.loads(cold_path.read_text(encoding='utf-8'))
    if (cold.get('schema') != 'arcana-hub16-cold-save-v1' or cold.get('jar_sha256') != release
            or not {'static', 'stairs', 'button', 'sea_pickle'}.issubset(cold.get('verified_roles', []))):
        raise ValueError('Cold restart did not verify every applicable native role against this exact JAR.')
    log = game_log.read_text(encoding='utf-8', errors='replace')
    summary = re.search(r'All (\d+) required tests passed', log)
    if (not summary or int(summary[1]) < 24 or not set(ROLES).issubset(mapping)
            or 'ARCANA_RESTORED_TEST_JAR_SHA256 ' + release not in log
            or not all(marker in log for marker in ROLE_MARKERS)):
        raise ValueError('Successful exact-release terrain and furniture GameTests were not found.')
    expected = {name: ROLES.get(name, ('static', 1, []))[1] for name in mapping}
    seen, counts, pairs = set(), Counter(), []
    for version, source, target in ROW.findall(log):
        name, separator, properties = source.partition('[')
        if (int(version) != CURRENT or name not in mapping or source in seen
                or target != mapping.get(name, '') + separator + properties):
            raise ValueError(f'Invalid or duplicate exact-state evidence: {source} -> {target}')
        seen.add(source)
        counts[name] += 1
        if name not in HOLD:
            checks = BASE + ROLES.get(name, ('static', 1, ['static_parity']))[2]
            pairs.append({'source': source, 'target': target, 'data_version': CURRENT, 'checks': checks})
    if counts != expected:
        raise ValueError(f'Incomplete exact-state evidence: {dict(counts)}; expected {expected}')
    fixtures, listed = [], set()
    for version, state in SUPPORT.findall(log):
        if int(version) != CURRENT or state in listed:
            raise ValueError(f'Invalid or duplicate exact support evidence: {state}')
        listed.add(state)
        fixtures.append({'state': state, 'data_version': CURRENT, 'checks': BASE + [
            'full_face_support', 'static_dry_non_signal', 'button_survival', 'pickle_survival']})
    result = {'schema': 'arcana-hub-extended-runtime-proof-v1', 'minecraft': '26.3',
              'jar_sha256': release, 'map_sha256': sha256(data).hexdigest(),
              'game_log_sha256': digest(game_log), 'cold_proof_sha256': digest(cold_path),
              'pairs': sorted(pairs, key=lambda p: p['source'])}
    if fixtures:
        result['context_support'] = sorted(fixtures, key=lambda p: p['state'])
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('jar', 'game-log', 'cold-proof', 'proof'):
        parser.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    try:
        result = build_proof(args.jar, args.game_log, args.cold_proof)
        with args.proof.open('x', encoding='utf-8', newline='\n') as stream:
            json.dump(result, stream, indent=2)
            stream.write('\n')
    except (OSError, ValueError, KeyError, TypeError) as exc:
        parser.exit(1, f'Hub runtime proof: {exc}\n')
    print(f'ARCANA_HUB16_PROOF {len(result["pairs"])} full current-version states; unknown historical versions not approved.')


if __name__ == '__main__':
    main()
