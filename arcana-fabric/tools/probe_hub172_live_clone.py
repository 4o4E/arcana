"""Cold-prove the fresh Arcana 1.7.2 QA clone on its own disposable runtime (Python -IB)."""

import argparse
from collections import Counter, defaultdict
from contextlib import redirect_stdout
from hashlib import file_digest, sha256
import json
import os
from pathlib import Path
import queue
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub172_potted_clone import EXPECTED, JAR_SHA, MARKER, TARGETS, manifest_sha, store
from apply_hub_bulk_palette import assert_lock, independent, session_lock
from apply_hub_spawner_decorations import PLAN_SHA, document
from inventory_hub_materials import DIMENSION, file_signature
from plan_hub_extended import selected_cells
from plan_hub_material_static import ERRORS, WORKSPACE, fresh_report, is_sha, stable_json
from scan_hub_physical import selected_runs, xyz
from verify_hub_no_spawners import TARGET, inputs, scan

BUILD = WORKSPACE / 'arcana-fabric/build'
FORMAL = WORKSPACE / 'fabric-server'
CANDIDATE = WORKSPACE / 'fabric-hub172-live-qa-cfhcdljf/world'
PLAN = BUILD / 'hub16-spawner-static-replacement-proposal.json'
JAVA = WORKSPACE / 'runtime/java25/bin/java.exe'
RELEASE = 'arcana-1.7.2.jar'
SUPPORT = {'fabric-api-0.167.0+26.3.jar': ('fabric-api', '0.167.0+26.3'),
           'renwu-0.4.0.jar': ('renwu', '0.4.0')}
HOST, PORT = '127.0.0.1', 25574
PROPERTIES = {'server-ip': HOST, 'server-port': str(PORT), 'level-name': 'world',
              'online-mode': 'false', 'white-list': 'true', 'enforce-whitelist': 'true',
              'enforce-secure-profile': 'false', 'enable-rcon': 'false', 'enable-query': 'false',
              'management-server-enabled': 'false', 'view-distance': '4', 'simulation-distance': '5',
              'pause-when-empty-seconds': '-1'}
HUB_PACK = Path('datapacks/arcana_map_registration/pack.mcmeta')
HUB_REGION = Path('dimensions/minecraft/witchcraft_and_wizardry/region')
ID = re.compile(r'arcana:[a-z0-9_/.-]+\Z')


def file_hash(path):
    before = file_signature(independent(path))
    with path.open('rb') as source:
        if file_signature(os.fstat(source.fileno())) != before:
            raise ValueError(f'File changed while opening: {path}')
        checksum = file_digest(source, 'sha256').hexdigest()
        if file_signature(os.fstat(source.fileno())) != before:
            raise ValueError(f'File changed while hashing: {path}')
    if file_signature(independent(path)) != before:
        raise ValueError(f'File changed while hashing: {path}')
    return {'bytes': before[2], 'sha256': checksum}


def fail_walk(error):
    raise error


def world_tree(world):
    result = {}
    for name, dirs, files in os.walk(world, followlinks=False, onerror=fail_walk):
        parent = Path(name)
        independent(parent, directory=True)
        for subdir in dirs:
            independent(parent / subdir, directory=True)
        for file in files:
            path = parent / file
            if path != world / 'session.lock':
                result[path.relative_to(world).as_posix()] = file_hash(path)
    if not result.get('level.dat', {}).get('bytes') or HUB_PACK.as_posix() not in result or not any(
            name.startswith(HUB_REGION.as_posix() + '/') and name.endswith('.mca') for name in result):
        raise ValueError(f'Missing the saved world or registered Hub: {world}')
    return result


def read_record(path):
    info = file_hash(path)
    raw = path.read_bytes()
    if sha256(raw).hexdigest() != info['sha256'] or file_hash(path) != info:
        raise ValueError(f'Receipt changed while reading: {path}')
    return document(raw), info['sha256']


def archive_identity(path):
    independent(path)
    with ZipFile(path) as archive:
        manifest = document(archive.read('fabric.mod.json'))
    return manifest.get('id'), manifest.get('version'), manifest.get('depends', {}).get('minecraft')


def require_release(path):
    if (file_hash(path)['sha256'] != JAR_SHA
            or archive_identity(path) != ('arcana', '1.7.2', '26.3')):
        raise ValueError(f'Not the pinned Arcana 1.7.2 release: {path}')


def candidate_receipts(world):
    stage = world.parent
    for path in (*reversed(world.parents), world, stage / 'mods'):
        independent(path, directory=True)
    marker = stage / '.arcana-hub172-formal-clone'
    independent(marker)
    if marker.read_bytes() != MARKER or sorted(p.name for p in (stage / 'mods').iterdir()
                                               if p.suffix.lower() == '.jar') != [RELEASE]:
        raise ValueError('Wrong formal-clone marker or ambiguous stage JARs')
    jar = stage / 'mods' / RELEASE
    require_release(jar)
    cage_dir = stage / '.arcana-hub172-cage-transaction'
    pots_dir = stage / '.arcana-hub172-potted-transaction'
    for path in (cage_dir, pots_dir):
        independent(path, directory=True)
    if (any(os.path.lexists(p) for p in (stage / '.migration-pending', cage_dir / 'pending', pots_dir / 'pending'))
            or any(p.name.startswith('.arcana-') and ('pending' in p.name or 'transaction' in p.name)
                   for p in world.iterdir())):
        raise ValueError('A pending or unrecognized stage transaction remains')
    source, source_file_sha = read_record(stage / 'formal-source-sha256.json')
    cage, cage_sha = read_record(cage_dir / 'receipt.json')
    state, cage_state_sha = read_record(cage_dir / 'state.json')
    pots, pots_sha = read_record(pots_dir / 'receipt.json')
    if (source['world'], source['role'], source['jar_sha256'], source['source']) != (
            world.as_posix(), 'offline_verified_formal_clone', JAR_SHA, (FORMAL / 'world').as_posix()):
        raise ValueError('The authoritative candidate is not bound to the central snapshot')
    origin = manifest_sha(source['files'])
    if (state.get('state') != 'committed' or cage.get('status') != 'verified_qa_only'
            or cage.get('verified_zero_cages') is not True or not is_sha(cage.get('after_world_manifest_sha256'))):
        raise ValueError('The independently verified cage transaction is not committed')
    for key, wanted in {'world': world, 'jar_sha256': JAR_SHA, 'plan_sha256': PLAN_SHA,
                        'before_world_manifest_sha256': origin}.items():
        if key in cage and (Path(cage[key]) if key == 'world' else cage[key]) != wanted:
            raise ValueError(f'Cage receipt has a different {key}')
    if (pots.get('schema') != 'arcana-hub172-potted-transaction-v1' or pots.get('status') != 'verified_qa_only'
            or pots.get('world') != world.as_posix() or pots.get('jar_sha256') != JAR_SHA
            or pots.get('promotion_authorized') is not False or pots.get('placements') != EXPECTED
            or pots.get('before_world_manifest_sha256') != cage['after_world_manifest_sha256']
            or not is_sha(pots.get('after_world_manifest_sha256'))):
        raise ValueError('Potted receipt does not match the verified cage outcome and exact stage release')
    return jar, {'source_snapshot_sha256': origin, 'source_snapshot_file_sha256': source_file_sha,
                 'cage_receipt_sha256': cage_sha, 'cage_state_sha256': cage_state_sha,
                 'potted_receipt_sha256': pots_sha,
                 'candidate_world_manifest_sha256': pots['after_world_manifest_sha256']}


def copy_file(source, target):
    signature = file_signature(independent(source))
    with source.open('rb') as before, target.open('xb') as after:
        if file_signature(os.fstat(before.fileno())) != signature:
            raise ValueError(f'Copy input changed while opening: {source}')
        shutil.copyfileobj(before, after)
        if file_signature(os.fstat(before.fileno())) != signature:
            raise ValueError(f'Copy input changed while reading: {source}')
    if file_signature(independent(source)) != signature or independent(target).st_size != signature[2]:
        raise ValueError(f'Copied file or its input changed: {target}')
    return target


def copy_directory(source, target, ignore=None):
    independent(source, directory=True)

    def safe_names(path, names):
        path = Path(path)
        independent(path, directory=True)
        return {name for name in names if ignore is not None and path / name == ignore}

    shutil.copytree(source, target, ignore=safe_names, copy_function=lambda a, b: copy_file(Path(a), Path(b)))


def hydrate(work, jar):
    independent(FORMAL, directory=True)
    independent(FORMAL / '.fabric', directory=True)
    independent(FORMAL / 'mods', directory=True)
    for name in ('eula.txt', 'fabric-server-launch.jar'):
        source = FORMAL / name
        if file_hash(copy_file(source, work / name)) != file_hash(source):
            raise ValueError(f'Runtime copy hash differs: {name}')
    if 'eula=true' not in (work / 'eula.txt').read_text(encoding='utf-8-sig').splitlines():
        raise ValueError('The existing runtime template must already have accepted its EULA')
    (work / '.fabric').mkdir()
    for name in ('libraries', 'versions', '.fabric/server'):
        copy_directory(FORMAL / name, work / name)
    mods = work / 'mods'
    mods.mkdir()
    require_release(copy_file(jar, mods / RELEASE))
    for name, identity in SUPPORT.items():
        source = FORMAL / 'mods' / name
        dest = copy_file(source, mods / name)
        if file_hash(source) != file_hash(dest) or archive_identity(dest)[:2] != identity:
            raise ValueError(f'Support mod copy does not match formal runtime: {name}')
    store(work / 'server.properties', ''.join(f'{k}={v}\n' for k, v in PROPERTIES.items()).encode('ascii'))
    store(work / 'whitelist.json', b'[]\n')
    for name in ('home', 'tmp'):
        (work / name).mkdir()


def pot_observer(cells):
    watched = set(TARGETS) | set(TARGETS.values())

    def observe(data, position):
        for sy, section in data.sections.items():
            selected = {i for i, name in enumerate(section.states) if name.partition('[')[0] in watched}
            if not selected:
                continue
            for i, runs in selected_runs(section.states, section.packed, section.padded, selected).items():
                state = section.states[i]
                for cell in selected_cells(runs):
                    pos = tuple(xyz(*position, sy, cell))
                    if pos in cells:
                        raise ValueError(f'Duplicate occupied potted coordinate: {pos}')
                    cells[pos] = state

    return observe


def audit(world, expected_previews):
    pots = {}
    with session_lock(world, False) as lock:
        result = scan(world, expected_previews, lock, observer=pot_observer(pots))
    counts = Counter(pots.values())
    required = {TARGETS[source]: count for source, count in EXPECTED.items()}
    if (not result['verified_zero_cages'] or result['counts']['cage_blocks']
            or result['counts']['cage_block_entities'] or result['counts']['valid_decorations'] != len(expected_previews)
            or result['authored_decorations_missing_or_changed'] or result['errors']):
        raise ValueError(f'Cage/preview check failed: {result["counts"]}, {result["errors"][:3]}')
    if counts != required:
        raise ValueError(f'Occupied potted states differ, including any residual vanilla states: {counts}')
    return {'cages': result['counts'], 'potted': dict(counts),
            'potted_coordinates_sha256': manifest_sha(sorted((pos, state) for pos, state in pots.items()))}, pots


def prove_isolated(work):
    if (work.parent != WORKSPACE or not work.name.startswith('fabric-hub172-cold-copy-')
            or work == CANDIDATE.parent or work == FORMAL):
        raise ValueError('Refusing to run anything other than the dedicated disposable copy')
    for path in (work, work / 'world', work / 'mods', work / 'home', work / 'tmp'):
        independent(path, directory=True)
    for path in (work / 'world/level.dat', work / 'world' / HUB_PACK, work / 'world/session.lock',
                 work / 'server.properties', work / 'whitelist.json', work / 'fabric-server-launch.jar', JAVA):
        independent(path)
    properties = {}
    for line in (work / 'server.properties').read_text(encoding='utf-8').splitlines():
        if not line.strip() or line.startswith(('#', '!')):
            continue
        key, sep, value = line.partition('=')
        if not sep or key in properties or not re.fullmatch(r'[a-z][a-z0-9.-]*', key):
            raise ValueError(f'Malformed disposable server property: {key}')
        properties[key] = value
    if any(properties.get(key) != value for key, value in PROPERTIES.items()) or document(
            (work / 'whitelist.json').read_bytes()) != []:
        raise ValueError('The disposable server is not restricted to its world and empty-whitelist loopback port')
    if set(p.name for p in (work / 'mods').iterdir()) != ({RELEASE} | SUPPORT.keys()):
        raise ValueError('Unexpected files in disposable mods')
    require_release(work / 'mods' / RELEASE)
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as port:
        if hasattr(socket, 'SO_EXCLUSIVEADDRUSE'):
            port.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        port.bind((HOST, PORT))


class Console:
    def __init__(self, work):
        env = {k: os.environ[k] for k in ('SYSTEMROOT', 'WINDIR', 'COMSPEC') if k in os.environ}
        env.update(HOME=str(work / 'home'), USERPROFILE=str(work / 'home'),
                   TEMP=str(work / 'tmp'), TMP=str(work / 'tmp'))
        self.process = subprocess.Popen([str(JAVA), '-Xms512M', '-Xmx2200M', '-Dfile.encoding=UTF-8',
                                         '-Doshi.util.wmi.timeout=3500', f'-Duser.home={work / "home"}',
                                         f'-Djava.io.tmpdir={work / "tmp"}', '-jar', 'fabric-server-launch.jar', 'nogui'],
                                        cwd=work, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace',
                                        env=env, bufsize=1)
        self.lines = queue.Queue()
        self.stop_sent = False
        self.errors = []

        def read():
            try:
                for line in self.process.stdout:
                    print(line.rstrip(), flush=True)
                    if '/ERROR]' in line or 'Mixin apply failed' in line:
                        self.errors.append(line.rstrip())
                    self.lines.put(line.rstrip())
            finally:
                self.lines.put(None)

        self.reader = threading.Thread(target=read, daemon=True)
        self.reader.start()

    def wait_for(self, *markers, timeout=30, exact_suffix=False):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            try:
                line = self.lines.get(timeout=max(.01, deadline - time.monotonic()))
            except queue.Empty:
                break
            if line is None:
                raise RuntimeError(f'Stage exited before acknowledging {markers}')
            for marker in markers:
                if (line.endswith(marker) if exact_suffix else marker in line):
                    return marker
        raise TimeoutError(f'No disposable console acknowledgment: {markers}')

    def run(self, text):
        self.process.stdin.write(text + '\n')
        self.process.stdin.flush()

    def stop(self):
        if self.process.poll() is None and not self.stop_sent:
            try:
                self.run('stop')
                self.stop_sent = True
            except OSError:
                if self.process.poll() is None:
                    raise
        try:
            if self.stop_sent:
                self.wait_for('Stopping server', timeout=35)
                self.wait_for('Saving worlds', timeout=90)
                self.wait_for(f"Saving chunks for level 'ServerLevel[world]'/{DIMENSION}", timeout=120)
        finally:
            # Even without the expected log acknowledgments, wait for Java to
            # finish. Never kill it or remove a possibly still-open copy.
            code = self.process.wait(timeout=120)
            self.reader.join(timeout=15)
        if code != 0 or self.reader.is_alive() or not self.stop_sent:
            raise RuntimeError(f'Stage did not finish a verified graceful stop (exit={code})')
        if self.errors:
            raise RuntimeError(f'Stage had engine errors: {self.errors[:3]}')


def check_runtime(console, boot, preview_map, pots):
    # One exact representative per preview profile and one sample of each pot type;
    # both offline scans independently inspect *all* occupied coordinates.
    representatives, samples = {}, {}
    for pos, value in sorted(preview_map.items()):
        representatives.setdefault(value, pos)
    for pos, state in sorted(pots.items()):
        samples.setdefault(state, pos)
    grouped = defaultdict(list)
    for values, pos in representatives.items():
        item, model, damage = values
        if not ID.fullmatch(item) or not ID.fullmatch(model) or type(damage) is not int:
            raise ValueError('Invalid runtime preview sample')
        snbt = '{preview:{item:' + json.dumps(item) + ',model:' + json.dumps(model) + ',damage:' + str(damage) + '}}'
        at = ' '.join(map(str, pos))
        predicate = (f'if block {at} {TARGET} if data block {at} {snbt} '
                     f'unless data block {at} SpawnData unless data block {at} SpawnPotentials')
        grouped[pos[0] // 16, pos[2] // 16].append(predicate)
    for state, pos in samples.items():
        at = ' '.join(map(str, pos))
        grouped[pos[0] // 16, pos[2] // 16].append(f'if block {at} {state}')
    index = 0
    for cx, cz in sorted(grouped):
        at_chunk = f'{cx * 16} {cz * 16}'
        console.run(f'execute in {DIMENSION} run forceload add {at_chunk}')
        marked = f'Marked chunk [{cx}, {cz}] in {DIMENSION} to be force loaded'
        owned = console.wait_for(marked, 'No chunks were marked', timeout=15) == marked
        try:
            for predicate in grouped[cx, cz]:
                marker = f'ARCANA_HUB172_BOOT_{boot}_SAMPLE_{index}_OK'
                command = f'execute in {DIMENSION} {predicate} run say {marker}'
                print(f'ARCANA_HUB172_RUNTIME_EXPECT {command}', flush=True)
                for attempt in range(15):
                    console.run(command)
                    try:
                        console.wait_for(f'[Server] {marker}', timeout=2, exact_suffix=True)
                        break
                    except TimeoutError:
                        if attempt == 14:
                            raise ValueError(f'Runtime sample failed on boot {boot}: {predicate}') from None
                index += 1
        finally:
            if owned:
                console.run(f'execute in {DIMENSION} run forceload remove {at_chunk}')
                console.wait_for(f'Unmarked chunk [{cx}, {cz}] in {DIMENSION} for force loading', timeout=15)
    return {'preview_profiles': len(representatives), 'potted_types': len(samples)}


def boot_probe(work, boot, preview_map, pots):
    prove_isolated(work)
    print(f'ARCANA_HUB172_BOOT_{boot}_START {HOST}:{PORT}', flush=True)
    console = Console(work)
    try:
        console.wait_for('Loading Minecraft 26.3 with Fabric Loader 0.20.1', timeout=150, exact_suffix=True)
        console.wait_for('- arcana 1.7.2', timeout=90, exact_suffix=True)
        console.wait_for(f'Starting Minecraft server on {HOST}:{PORT}', timeout=150)
        console.wait_for('For help, type "help"', timeout=200)
        result = check_runtime(console, boot, preview_map, pots)
        console.run('save-all flush')
        console.wait_for('Saved the game', timeout=160)
    finally:
        console.stop()
    print(f'ARCANA_HUB172_BOOT_{boot}_GRACEFUL_STOP', flush=True)
    return result


def cold_probe(world, report, log):
    if world != CANDIDATE or not world.is_absolute():
        raise ValueError(f'Only the exact fresh clone is allowed: {CANDIDATE}')
    preview_map = inputs(PLAN)
    with session_lock(world, False) as lock:
        jar, proof = candidate_receipts(world)
        authoritative = world_tree(world)
        if manifest_sha(authoritative) != proof['candidate_world_manifest_sha256']:
            raise ValueError('Authoritative world differs from its committed potted receipt')
        if shutil.disk_usage(WORKSPACE).free < sum(row['bytes'] for row in authoritative.values()) + 1024**3:
            raise ValueError('Insufficient free space to create a separate disposable runtime and world')
        work = Path(tempfile.mkdtemp(prefix='fabric-hub172-cold-copy-', dir=WORKSPACE))
        disposable = work / 'world'
        print(f'Disposable cold probe directory: {work}', flush=True)
        with log.open('x', encoding='utf-8', newline='\n') as stream, redirect_stdout(stream):
            print(f'ARCANA_HUB172_CANDIDATE {world} {proof["candidate_world_manifest_sha256"]}', flush=True)
            print(f'ARCANA_HUB172_DISPOSABLE {disposable}', flush=True)
            print(f'ARCANA_HUB172_JAR_SHA256 {JAR_SHA}', flush=True)
            copy_directory(world, disposable, ignore=world / 'session.lock')
            store(disposable / 'session.lock', b'')
            preimage = world_tree(disposable)
            if preimage != authoritative:
                raise ValueError('Disposable world does not byte-for-byte match the authoritative preimage')
            assert_lock(world, lock)
            hydrate(work, jar)
            before, pots = audit(disposable, preview_map)
            runtime = [boot_probe(work, number, preview_map, pots) for number in (1, 2)]
            after, reopened_pots = audit(disposable, preview_map)
            if after['potted_coordinates_sha256'] != before['potted_coordinates_sha256'] or reopened_pots != pots:
                raise ValueError('Potted states moved or changed across save and reopen')
            assert_lock(world, lock)
            if candidate_receipts(world) != (jar, proof) or world_tree(world) != authoritative:
                raise ValueError('The authoritative stage changed during the disposable probe')
            assert_lock(world, lock)
            print('ARCANA_HUB172_COLD_PASS', flush=True)
            os.fsync(stream.fileno())
        result = dict(proof, schema='arcana-hub172-live-clone-cold-v1', status='cold_pass',
                      world=world.as_posix(), dimension=DIMENSION, jar_sha256=JAR_SHA,
                      log=log.as_posix(), log_sha256=file_hash(log)['sha256'],
                      disposable_world=disposable.as_posix(), disposable_promotable=False,
                      disposable_preimage_manifest_sha256=manifest_sha(preimage),
                      authoritative_preimage_unchanged=True, verified_zero_cages=True,
                      verified_potted_saplings=True, plan_sha256=PLAN_SHA,
                      pre_boot_scan=before, post_reopen_scan=after, runtime_checks=runtime,
                      promotion_authorized=False)
        store(report, (stable_json(result) + '\n').encode('ascii'))
    print(f'cold_pass: {report} (disposable runtime retained at {work}; never promote it)', flush=True)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--world', required=True, type=Path)
    parser.add_argument('--report', required=True, type=Path, help='fresh .json directly under build')
    parser.add_argument('--log', required=True, type=Path, help='fresh .log directly under build')
    args = parser.parse_args(argv)
    try:
        report, log = fresh_report(args.report), args.log
        if not log.is_absolute() or log.parent != BUILD or log.suffix != '.log' or os.path.lexists(log):
            raise ValueError('Choose a new absolute .log path directly under Arcana Fabric build/')
        independent(BUILD, directory=True)
        cold_probe(args.world, report, log)
    except ERRORS + (RuntimeError, subprocess.TimeoutExpired) as error:
        parser.exit(1, f'Hub 1.7.2 cold probe stopped; no candidate may be promoted from this run: {error}\n')


if __name__ == '__main__':
    main()
