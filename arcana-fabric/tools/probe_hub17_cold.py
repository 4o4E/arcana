"""Cold-save native static materials and cage replacements in a fresh loopback test world."""
import argparse
from contextlib import redirect_stdout
from hashlib import file_digest
import json
from pathlib import Path
import re
import runpy
import shutil
import socket
from tempfile import TemporaryDirectory
from zipfile import ZipFile


PROJECT = Path(__file__).resolve().parents[1]
ROOT = PROJECT.parent
HOST, PORT = '127.0.0.1', 25572
DECLARE = 'ARCANA_RESTORED_TEST_JAR_SHA256 '
STATIC = re.compile(r'ARCANA_HUB17_STATIC_NATIVE_PAIR (minecraft:[a-z0-9_/]+) (arcana:hub_material/[a-z0-9_/]+)')
ID = re.compile(r'arcana:[a-z0-9_/.-]+\Z')
DECOR = 'arcana:hub_material/spawner_decoration'


def sha(path):
    with path.open('rb') as stream:
        return file_digest(stream, 'sha256').hexdigest()


def copy_runtime(work, jar, expected, version='1.7.0'):
    template = ROOT / 'fabric-server'
    if not re.fullmatch(r'1\.7\.(?:0|[1-9]\d*)', version) or jar.name != f'arcana-{version}.jar':
        raise ValueError('Expected the exact candidate version and archive name.')
    if not re.fullmatch(r'[0-9a-f]{64}', expected) or sha(jar) != expected:
        raise ValueError('The exact native-tested JAR SHA-256 is required.')
    with ZipFile(jar) as archive:
        manifest = json.loads(archive.read('fabric.mod.json'))
    if (manifest.get('id'), manifest.get('version'), manifest['depends'].get('minecraft')) != ('arcana', version, '26.3'):
        raise ValueError('Wrong or unofficial Arcana archive.')
    for name in ('fabric-server-launch.jar', 'eula.txt'):
        shutil.copyfile(template / name, work / name)
    if 'eula=true' not in (work / 'eula.txt').read_text(encoding='utf-8-sig').splitlines():
        raise ValueError('The existing template must already have accepted the Minecraft EULA.')
    for name in ('libraries', 'versions', '.fabric/server'):
        folder = template / name
        if any(p.is_symlink() or p.is_junction() for p in folder.rglob('*')):
            raise ValueError('Unexpected linked template library.')
        shutil.copytree(folder, work / name)
    mods = work / 'mods'
    mods.mkdir()
    [api] = (template / 'mods').glob('fabric-api-*+26.3.jar')
    shutil.copyfile(api, mods / api.name)
    shutil.copyfile(jar, mods / jar.name)
    if sha(mods / jar.name) != expected:
        raise ValueError('Staged release copies do not match.')
    (work / 'server.properties').write_text(
        f'server-ip={HOST}\nserver-port={PORT}\nlevel-name=arcana_hub17_cold\nlevel-type=minecraft:flat\n'
        'online-mode=false\nwhite-list=true\nenforce-whitelist=true\nenforce-secure-profile=false\n'
        'view-distance=4\nsimulation-distance=5\npause-when-empty-seconds=-1\n'
        'generate-structures=false\nenable-rcon=false\nenable-query=false\nmanagement-server-enabled=false\n', encoding='ascii')


def read_evidence(go, proposal, expected):
    game = go.read_text(encoding='utf-8', errors='replace')
    if DECLARE + expected not in game or not re.search(r'All \d+ required tests passed', game):
        raise ValueError('Native gameplay tests did not pass on this exact release.')
    if 'ARCANA_HUB_SPAWNER_DECOR_NATIVE_BLOCK_OK profiles=36' not in game:
        raise ValueError('Missing native spawner decoration registration and typed payload test.')
    pairs = sorted(set(STATIC.findall(game)))
    if not pairs:
        raise ValueError('No native static construction witness was emitted.')
    plan = json.loads(proposal.read_text(encoding='utf-8'))
    profiles = {}
    for action in plan['coordinate_proposals']:
        target = action['target']
        preview = target['typed_block_entity']['value']['preview']
        values = preview['value']
        if target['block'] != DECOR or target['properties'] != {} or preview['type'] != 'Compound':
            raise ValueError('Wrong spawner decoration proposal.')
        if set(values) != {'item', 'model', 'damage'} or any(values[name]['type'] != 'String' or
                not ID.fullmatch(values[name]['value']) for name in ('item', 'model')) or values['damage']['type'] != 'Int':
            raise ValueError('Malformed native display profile.')
        current = {name: item['value'] for name, item in values.items()}
        key = action['profile']
        if profiles.setdefault(key, current) != current:
            raise ValueError('A preview profile has non-identical coordinate payloads.')
    if len(profiles) != 36 or len(plan['coordinate_proposals']) != 501:
        raise ValueError('Cold fixture must cover the complete archived preview catalog.')
    return pairs, sorted(profiles.items())


def exercise(work, java, pairs, profiles):
    helpers = runpy.run_path(str(PROJECT / 'tools/probe_fabric_hub.py'), run_name='arcana_hub17_cold_helpers')
    Console, attempt = helpers['Console'], helpers['attempt']
    fixtures = [(target, '', None) for _, target in pairs]
    for key, payload in profiles:
        snbt = json.dumps({'preview': payload}, separators=(',', ':'))
        fixtures.append((DECOR, snbt, key))
    for boot in (0, 1):
        console = Console(work, java, heap='1400M', java_args=('-Doshi.util.wmi.timeout=3500',))
        try:
            console.wait_for(f'Starting Minecraft server on {HOST}:{PORT}', timeout=150)
            console.wait_for('For help, type "help"', timeout=150)
            console.run('forceload add 0 0 63 63')
            for i, (block, snbt, profile) in enumerate(fixtures):
                pos = f'{4 + 5 * (i % 12)} 80 {4 + 5 * (i // 12)}'
                if boot == 0:
                    loaded = f'ARCANA_HUB17_FIXTURE_LOADED_{i}'
                    attempt(console, [f'execute if loaded {pos} run say {loaded}'], loaded)
                    console.run(f'setblock {pos} {block}{snbt}')
                marker = f'ARCANA_HUB17_FIXTURE_{boot}_{i}'
                check = f'execute if block {pos} {block}'
                if profile:
                    check += f' if data block {pos} {snbt} unless data block {pos} SpawnData unless data block {pos} SpawnPotentials'
                attempt(console, [f'{check} run say {marker}'], marker)
            if boot == 0:
                console.run('save-all flush')
                console.wait_for('Saved the game', timeout=40)
        finally:
            console.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('jar', 'gametest-log', 'proposal', 'log', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--jar-sha256', required=True)
    parser.add_argument('--arcana-version', default='1.7.0', help='exact candidate manifest version')
    args = parser.parse_args()
    if args.output.exists() or args.log.exists():
        parser.error('The log and receipt paths must be new.')
    pairs, profiles = read_evidence(args.gametest_log, args.proposal, args.jar_sha256)
    with socket.socket() as free:
        free.bind((HOST, PORT))
    java = ROOT / 'runtime/java25/bin/java.exe'
    with TemporaryDirectory(prefix='arcana-hub17-cold-') as path, args.log.open('x', encoding='utf-8') as log:
        work = Path(path)
        copy_runtime(work, args.jar, args.jar_sha256, args.arcana_version)
        with redirect_stdout(log):
            print('ARCANA_HUB17_COLD_JAR_SHA256 ' + args.jar_sha256, flush=True)
            exercise(work, java, pairs, profiles)
        print('ARCANA_HUB17_COLD_REOPEN_OK', file=log, flush=True)
    with args.output.open('x', encoding='utf-8', newline='\n') as out:
        json.dump({'schema': 'arcana-hub17-cold-fixture-v1', 'jar_sha256': args.jar_sha256,
                   'gametest_log_sha256': sha(args.gametest_log), 'cold_log_sha256': sha(args.log),
                   'verified_roles': ['static', 'spawner-decoration'],
                   'native_static_pairs': pairs, 'verified_preview_profiles': [key for key, _ in profiles],
                   'spawner_plan_sha256': sha(args.proposal)}, out, sort_keys=True, indent=2)
        out.write('\n')
    print(f'ARCANA_HUB17_COLD_REOPEN_OK {len(pairs)} static pairs, {len(profiles)} preview profiles: {args.output}')


if __name__ == '__main__':
    main()
