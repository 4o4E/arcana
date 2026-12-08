"""Prove Arcana 1.6.0 block states survive a cold save/restart on Fabric 26.3.

The supplied template is read-only: only its allowlisted launcher, JAR libraries,
Fabric API and accepted EULA are copied. The generated flat world is disposable.
This receipt proves exact saved states, not native behavior or legacy migration.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import queue
import re
import shutil
import socket
import stat
import subprocess
import sys
import tempfile
import threading
import time
from collections import Counter
from contextlib import contextmanager
from dataclasses import dataclass
from zipfile import BadZipFile, ZipFile


WORKSPACE = Path(__file__).resolve().parents[2]
TEMPLATE = WORKSPACE / 'fabric-server'
JAVA = WORKSPACE / 'runtime/java25/bin/java.exe'
MINECRAFT = '26.3'
DATA_VERSION = 5023
ARCANA = '1.6.0'
SCHEMA = 'arcana-hub16-cold-save-v1'
MAP_ENTRY = 'arcana/hub-extended-map.json'
ROLES = ('static', 'stairs', 'button', 'sea_pickle')
HOST = '127.0.0.1'
PORTS = (25571, 25572)
WORLD = 'hub16-test-world'
OVERWORLD = 'execute in minecraft:overworld run '
STATIC = (
    'acacia_planks', 'chiseled_sandstone', 'cracked_stone_bricks', 'cut_red_sandstone',
    'diorite', 'jungle_planks', 'lime_concrete', 'oak_planks', 'polished_diorite',
    'red_concrete', 'spruce_planks', 'white_terracotta',
)
CARDINAL = {'north': (0, -1), 'east': (1, 0), 'south': (0, 1), 'west': (-1, 0)}
DIRECTIONS = tuple(CARDINAL)
SHAPES = ('straight', 'inner_left', 'inner_right', 'outer_left', 'outer_right')
STONE = 'minecraft:stone'


@dataclass(frozen=True)
class Fixture:
    role: str
    pos: tuple[int, int, int]
    state: str
    source: str | None


def absolute(path):
    return Path(os.path.abspath(path))


def check_path(path, *, directory=False):
    """Disallow symlinks and Windows reparse points before copying or writing."""
    for node in (*reversed(path.parents), path):
        info = node.lstat()
        want = stat.S_ISDIR if node != path or directory else stat.S_ISREG
        if (not want(info.st_mode) or
                getattr(info, 'st_file_attributes', 0) & getattr(stat, 'FILE_ATTRIBUTE_REPARSE_POINT', 0)):
            raise ValueError(f'Not a regular independent path: {node}')
    return path


def new_output(path):
    path = absolute(path)
    if ':' in path.name or not path.name or os.path.lexists(path):
        raise ValueError(f'Output must be a new, ordinary file: {path}')
    if any(part.casefold() in {'world', 'world_nether', 'world_the_end', 'world-backups', 'saves', 'dimensions',
                               'playerdata'} for part in path.parent.parts):
        raise ValueError(f'Keep proof and logs outside all game worlds and backups: {path}')
    check_path(path.parent, directory=True)
    return path


def sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def unique_json(raw):
    def pairs(entries):
        result = {}
        for key, value in entries:
            if key in result:
                raise ValueError(f'Duplicate JSON key: {key}')
            result[key] = value
        return result

    return json.loads(raw, object_pairs_hook=pairs)


def zip_entry(jar, entry):
    with ZipFile(jar) as zipped:
        if zipped.namelist().count(entry) != 1:
            raise ValueError(f'{jar.name} must contain exactly one {entry}')
        return zipped.read(entry)


def inspect_release(jar, expected_sha):
    if sha256(jar) != expected_sha:
        raise ValueError(f'Arcana JAR SHA-256 mismatch: {jar}')
    mod = unique_json(zip_entry(jar, 'fabric.mod.json'))
    if (mod.get('id'), mod.get('version'), mod.get('depends', {}).get('minecraft')) != ('arcana', ARCANA, MINECRAFT):
        raise ValueError(f'Expected an Arcana {ARCANA} release JAR for Minecraft {MINECRAFT}')
    map_data = zip_entry(jar, MAP_ENTRY)
    return unique_json(map_data)['sources'], hashlib.sha256(map_data).hexdigest()


def stage(template, api, jar, work, expected_sha, port, *, arcana=ARCANA, world=WORLD):
    # Jar-only trees: never copy a world, server.properties, user data, configs or other mods.
    for relative in ('libraries', f'versions/{MINECRAFT}', '.fabric/server'):
        source = check_path(template / relative, directory=True)
        if not any(source.iterdir()):
            raise ValueError(f'Empty template directory: {source}')
        for directory, folders, files in os.walk(source, followlinks=False):
            current = Path(directory)
            for folder in folders:
                check_path(current / folder, directory=True)
            dest = work / current.relative_to(template)
            dest.mkdir(parents=True, exist_ok=False)
            for filename in files:
                member = check_path(current / filename)
                if member.suffix.lower() != '.jar':
                    raise ValueError(f'Unexpected non-JAR template library: {member}')
                shutil.copyfile(member, dest / filename)
    launcher = check_path(template / 'fabric-server-launch.jar')
    eula = check_path(template / 'eula.txt')
    acceptance = re.findall(r'^\s*eula\s*=\s*(\w+)\s*$', eula.read_text(encoding='utf-8-sig'), re.M)
    if acceptance != ['true']:
        raise ValueError('Use a template with an already accepted Minecraft EULA.')
    if f'game-version={MINECRAFT}' not in zip_entry(launcher, 'install.properties').decode('utf-8').splitlines():
        raise ValueError(f'Template Fabric launcher is not pinned to Minecraft {MINECRAFT}')
    version = unique_json(zip_entry(work / f'versions/{MINECRAFT}/server-{MINECRAFT}.jar', 'version.json'))
    if (version.get('id'), version.get('world_version')) != (MINECRAFT, DATA_VERSION):
        raise ValueError('Template contains the wrong Minecraft server version.')
    if not list((work / '.fabric/server').glob(f'fabric-loader-server-*-minecraft-{MINECRAFT}.jar')):
        raise ValueError('Template has no cached 26.3 Fabric launcher.')
    check_path(work / f'.fabric/server/{MINECRAFT}-server.jar')
    shutil.copyfile(launcher, work / launcher.name)
    shutil.copyfile(eula, work / eula.name)
    mods = work / 'mods'
    mods.mkdir()
    if api is None:
        choices = sorted(check_path(template / 'mods', directory=True).glob(f'fabric-api-*+{MINECRAFT}.jar'))
        if len(choices) != 1:
            raise ValueError('Expected exactly one Fabric API 26.3 JAR in the template; otherwise pass --fabric-api.')
        api = choices[0]
    api = check_path(api)
    if unique_json(zip_entry(api, 'fabric.mod.json')).get('id') != 'fabric-api':
        raise ValueError(f'Not a Fabric API archive: {api}')
    shutil.copyfile(api, mods / 'fabric-api.jar')
    staged = mods / f'arcana-{arcana}.jar'
    shutil.copyfile(jar, staged)
    if sha256(staged) != expected_sha:
        raise ValueError('Staged Arcana JAR does not match supplied SHA-256.')
    settings = json.dumps({'layers': [{'height': 1, 'block': 'minecraft:bedrock'},
                                      {'height': 2, 'block': 'minecraft:dirt'},
                                      {'height': 1, 'block': 'minecraft:grass_block'}],
                           'structure_overrides': [], 'biome': 'minecraft:plains'}, separators=(',', ':'))
    (work / 'server.properties').write_text(
        f'server-ip={HOST}\nserver-port={port}\nlevel-name={world}\n'
        f'level-type=minecraft:flat\ngenerator-settings={settings}\ngenerate-structures=false\n'
        'difficulty=peaceful\nlevel-seed=160\nview-distance=4\nsimulation-distance=4\n'
        'pause-when-empty-seconds=-1\nonline-mode=false\nenforce-secure-profile=false\n'
        'white-list=true\nenforce-whitelist=true\nmax-players=1\nenable-rcon=false\n'
        'enable-query=false\nenable-jmx-monitoring=false\nmanagement-server-enabled=false\n', encoding='ascii')
    (work / 'proof-log4j.xml').write_text('''<Configuration name="ArcanaHub16Proof" status="WARN">
  <Appenders><Console name="console" target="SYSTEM_OUT">
  <PatternLayout pattern="[%d{HH:mm:ss}] [%t/%level]: %msg%n%throwable"/>
  </Console></Appenders><Loggers><Root level="info"><AppenderRef ref="console"/></Root></Loggers>
</Configuration>
''', encoding='ascii')
    return staged


def state(name, **properties):
    return name + ('[' + ','.join(f'{key}={value}' for key, value in sorted(properties.items())) + ']'
                   if properties else '')


def offset(pos, dx=0, dy=0, dz=0):
    return pos[0] + dx, pos[1] + dy, pos[2] + dz


def make_fixtures(mapping, furniture):
    fixtures, supports = [], {}

    def slot():
        n = len(fixtures)
        return 4 + 6 * (n % 8), 80, 4 + 6 * (n // 8)

    def add(role, name, **props):
        vanilla, arcana = 'minecraft:' + name, 'arcana:hub_extended/' + name
        if mapping.get(vanilla) != arcana:
            raise ValueError(f'JAR registry map lacks the required mapping for {vanilla}')
        pos = slot()
        fixtures.append(Fixture(role, pos, state(arcana, **props), state(vanilla, **props)))
        return pos

    def enclose(cells):
        # Hold water in each isolated fixture. The floor of every slot is stone.
        for cell in cells:
            for dx, dz in CARDINAL.values():
                beside = offset(cell, dx, dz=dz)
                if beside not in cells:
                    supports[beside] = STONE

    for name in STATIC:
        add('static', name)
    for family, name in enumerate(('acacia_stairs', 'sandstone_stairs')):
        for i, shape in enumerate(SHAPES):
            for wet, water in enumerate(('false', 'true')):
                facing_index = (i + family + wet) % len(DIRECTIONS)
                facing = DIRECTIONS[facing_index]
                half = ('bottom', 'top')[(i + family + wet) % 2]
                pos = add('stairs', name, facing=facing, half=half, shape=shape, waterlogged=water)
                cells = {pos}
                if shape != 'straight':
                    dx, dz = CARDINAL[facing]
                    sign = 1 if shape.startswith('outer') else -1
                    turn = offset(pos, sign * dx, dz=sign * dz)
                    side = -1 if shape.endswith('left') else 1
                    supports[turn] = state('minecraft:' + name, facing=DIRECTIONS[(facing_index + side) % 4],
                                           half=half, shape='straight', waterlogged=water)
                    cells.add(turn)
                if wet:
                    enclose(cells)
    for face in ('floor', 'wall', 'ceiling'):
        for facing, (dx, dz) in CARDINAL.items():
            pos = add('button', 'jungle_button', face=face, facing=facing, powered='false')
            if face == 'wall':
                supports[offset(pos, -dx, dz=-dz)] = STONE
            elif face == 'ceiling':
                supports[offset(pos, dy=1)] = STONE
    for pickles in range(1, 5):
        for water in ('false', 'true'):
            pos = add('sea_pickle', 'sea_pickle', pickles=pickles, waterlogged=water)
            # Dead coral is solid and won't convert between the dry/wet fixtures.
            supports[offset(pos, dy=-1)] = 'minecraft:dead_tube_coral_block'
            if water == 'true':
                enclose({pos})
    if furniture:
        pos = slot()
        fixtures.extend((Fixture('furniture', pos, 'arcana:decor/chair[facing=east]', None),
                         Fixture('furniture', offset(pos, dy=1), 'arcana:furniture/chair/up[facing=east]', None)))
        fixtures.append(Fixture('furniture', slot(), 'arcana:decor/small_table[facing=south]', None))
    positions = {fixture.pos for fixture in fixtures}
    if len(positions) != len(fixtures) or positions & supports.keys():
        raise ValueError('Fixture positions overlap.')
    return fixtures, supports


def coords(pos):
    return ' '.join(map(str, pos))


class Console:
    """Read only this child process's console; commands are sent only to its stdin."""

    def __init__(self, work, java, log, *, java_args=(), launcher='fabric-server-launch.jar'):
        self.log = log
        self.lock = threading.Lock()
        self.lines = queue.Queue()
        self.errors = []
        self.read_error = None
        env = {key: value for key, value in os.environ.items()
               if key.upper() not in {'JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH'}}
        self.proc = subprocess.Popen(
            [str(java), '-Xms256M', '-Xmx2G', '-Dfile.encoding=UTF-8', '-Duser.language=en',
             '-Duser.country=US', f'-Duser.home={work}', f'-Djava.io.tmpdir={work}',
             '-Dlog4j.configurationFile=proof-log4j.xml', *java_args, '-jar', str(launcher), 'nogui'],
            cwd=work, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            text=True, encoding='utf-8', errors='replace', bufsize=1, env=env)
        self.reader = threading.Thread(target=self.read, daemon=True)
        self.reader.start()

    def record(self, line):
        with self.lock:
            self.log.write(line + '\n')

    def is_fatal(self, line):
        return '/ERROR]' in line or '/FATAL]' in line or 'Mixin apply failed' in line

    def read(self):
        try:
            for raw in self.proc.stdout:
                line = raw.rstrip()
                self.record(line)
                if self.is_fatal(line):
                    self.errors.append(line)
                self.lines.put(line)
        except OSError as error:
            self.read_error = error
        finally:
            self.lines.put(None)

    def expect(self, match, label, timeout=15):
        deadline = time.monotonic() + timeout
        while (remaining := deadline - time.monotonic()) > 0:
            try:
                line = self.lines.get(timeout=remaining)
            except queue.Empty:
                break
            if line is None:
                raise RuntimeError(f'Server console ended waiting for {label} (exit={self.proc.poll()})')
            if match(line):
                return line
        raise RuntimeError(f'Timed out waiting for {label}')

    def send(self, command):
        self.record('>>> ' + command)
        self.proc.stdin.write(command + '\n')
        self.proc.stdin.flush()

    def feedback(self, command, success, failures=(), timeout=15):
        self.send(command)
        line = self.expect(lambda line: line.endswith(success) or any(text in line for text in failures),
                           repr(command) + ' -> ' + repr(success), timeout)
        return line.endswith(success)

    def stop(self):
        self.send('stop')
        self.expect(lambda line: line.endswith('Stopping the server'), 'graceful stop', 30)
        if self.proc.wait(timeout=45) != 0:
            raise RuntimeError(f'Server failed to stop cleanly (exit={self.proc.returncode})')
        self.reader.join(timeout=10)
        if self.reader.is_alive() or self.read_error or self.errors:
            detail = self.read_error or (self.errors[0] if self.errors else 'console output did not finish')
            raise RuntimeError(f'Server log was not clean: {detail}')

    def close(self):
        if self.proc.poll() is None:
            try:
                # Failed runs may clean up their own child, but can never publish a proof.
                self.proc.stdin.write('stop\n')
                self.proc.stdin.flush()
                self.proc.wait(timeout=12)
            except (OSError, subprocess.TimeoutExpired):
                self.proc.kill()
                self.proc.wait(timeout=15)
        self.reader.join(timeout=10)
        self.proc.stdin.close()
        self.proc.stdout.close()


def free_port(port):
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        if hasattr(socket, 'SO_EXCLUSIVEADDRUSE'):
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        sock.bind((HOST, port))


@contextmanager
def server(work, java, port, log, phase):
    free_port(port)
    log.write(f'=== {phase} / {HOST}:{port} ===\n')
    console = Console(work, java, log)
    try:
        console.expect(lambda line: f'Loading Minecraft {MINECRAFT} with Fabric Loader ' in line, 'Fabric 26.3', 90)
        console.expect(lambda line: line.strip() == f'- arcana {ARCANA}', 'Arcana 1.6.0 listed by Fabric', 90)
        console.expect(lambda line: line.endswith(f'Starting Minecraft server on {HOST}:{port}'), 'loopback binding', 150)
        console.expect(lambda line: line.endswith(f'Preparing level "{WORLD}"'), 'private test world', 45)
        console.expect(lambda line: line.endswith('For help, type "help"'), 'server ready', 150)
        yield console
        console.stop()
    finally:
        console.close()


COMMAND_ERRORS = ('Test failed', 'not loaded', 'Could not set the block', 'No blocks were filled',
                  'Incorrect argument', 'Unknown or incomplete command', '<--[HERE]')


def wait_for_chunks(console):
    # Include the full platform footprint, not only the chunks with individual test cells.
    deadline = time.monotonic() + 75
    for x in range(0, 64, 16):
        for z in range(0, 64, 16):
            command = f'{OVERWORLD}execute if loaded {x} 80 {z}'
            while not console.feedback(command, 'Test passed', ('Test failed', 'not loaded')):
                if time.monotonic() >= deadline:
                    raise RuntimeError(f'Fixture chunk {x // 16}, {z // 16} did not load')
                time.sleep(.2)


def place(console, pos, block):
    command = f'{OVERWORLD}setblock {coords(pos)} {block} strict'
    changed = 'Changed the block at ' + ', '.join(map(str, pos))
    if not console.feedback(command, changed, COMMAND_ERRORS):
        raise RuntimeError(f'Fixture placement failed: {command}')


def verify(console, fixtures, phase):
    for fixture in fixtures:
        command = f'{OVERWORLD}execute if block {coords(fixture.pos)} {fixture.state}'
        if not console.feedback(command, 'Test passed', COMMAND_ERRORS):
            raise RuntimeError(f'{phase}: expected {fixture.state} at {coords(fixture.pos)}')
    console.record(f'ARCANA_HUB16_{phase}_OK {len(fixtures)} exact states')


def prove(work, java, port, log, fixtures, supports, staged, expected_sha):
    world = work / WORLD
    if os.path.lexists(world):
        raise ValueError('Refusing to start: the private test world already exists.')
    with server(work, java, port, log, 'initial startup') as console:
        console.send(OVERWORLD + 'forceload add 0 0 63 63')
        console.expect(lambda line: line.endswith('to be force loaded'), 'fixture chunk tickets')
        wait_for_chunks(console)
        command = OVERWORLD + 'fill 2 79 2 49 79 49 minecraft:stone'
        if not console.feedback(command, 'Successfully filled 2304 block(s)', COMMAND_ERRORS):
            raise RuntimeError('Could not create the stone fixture platform.')
        # Prepare supports/basins first. The strict command preserves the specified properties.
        for pos, block in sorted(supports.items()):
            place(console, pos, block)
        for fixture in fixtures:
            place(console, fixture.pos, fixture.state)
        verify(console, fixtures, 'BEFORE_SAVE')
        if not console.feedback('save-all flush', 'Saved the game', ('Unable to save the game',), timeout=90):
            raise RuntimeError('save-all flush failed')
    region = world / 'dimensions/minecraft/overworld/region/r.0.0.mca'
    for file in (world / 'level.dat', region):
        if check_path(file).stat().st_size == 0:
            raise RuntimeError(f'Empty persisted test-world file: {file.name}')
    if sha256(staged) != expected_sha:
        raise RuntimeError('Staged Arcana JAR changed before the cold restart.')
    with server(work, java, port, log, 'cold restart') as console:
        # No writes to fixtures/chunk tickets on the second process: load the saved world as-is.
        wait_for_chunks(console)
        verify(console, fixtures, 'AFTER_COLD_RESTART')
    if sha256(staged) != expected_sha:
        raise RuntimeError('Staged Arcana JAR changed during the cold restart.')


def publish(path, document):
    # Publish atomically and never replace an existing receipt, even if created during the run.
    with tempfile.TemporaryDirectory(prefix='.arcana-hub16-proof-', dir=path.parent) as temporary:
        pending = Path(temporary) / 'receipt.json'
        pending.write_text(json.dumps(document, indent=2, ensure_ascii=True) + '\n', encoding='utf-8')
        if os.name == 'nt':
            os.rename(pending, path)
        else:
            os.link(pending, path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', '--arcana', type=Path, required=True, help='exact built Arcana 1.6.0 release JAR')
    parser.add_argument('--jar-sha256', '--sha256', '--arcana-sha256', required=True, help='independently verified JAR SHA-256')
    parser.add_argument('--template', type=Path, default=TEMPLATE, help=f'read-only Fabric 26.3 template (default: {TEMPLATE})')
    parser.add_argument('--java', type=Path, default=JAVA, help=f'Java 25 executable (default: {JAVA})')
    parser.add_argument('--fabric-api', type=Path, help='optional explicit Fabric API JAR instead of the template API')
    parser.add_argument('--port', type=int, choices=PORTS, default=PORTS[0], help='bind only to 127.0.0.1 (default: 25571)')
    parser.add_argument('--output', '--out', '--proof', type=Path, required=True, help='new JSON proof path')
    parser.add_argument('--log', type=Path, help='new console log path (default: proof path with .log suffix)')
    parser.add_argument('--furniture', action='store_true', help='also verify representative 1.6 table and complete chair states')
    args = parser.parse_args()
    expected = args.jar_sha256.lower()
    if not re.fullmatch(r'[0-9a-f]{64}', expected):
        parser.error('--jar-sha256 must be a 64 digit SHA-256')
    try:
        proof_path = new_output(args.output)
        log_path = new_output(args.log or proof_path.with_suffix('.log'))
        if log_path == proof_path:
            raise ValueError('The proof and console log paths must differ.')
        jar = check_path(absolute(args.jar))
        template = check_path(absolute(args.template), directory=True)
        java = check_path(absolute(args.java))
        api = absolute(args.fabric_api) if args.fabric_api else None
        mapping, map_hash = inspect_release(jar, expected)
        fixtures, supports = make_fixtures(mapping, args.furniture)
        free_port(args.port)
        with log_path.open('x', encoding='utf-8', newline='\n', buffering=1) as log:
            log.write(f'ARCANA_HUB16_JAR_SHA256 {expected}\n')
            print(f'Console log: {log_path}', flush=True)
            with tempfile.TemporaryDirectory(prefix='arcana-hub16-save-') as temporary:
                work = check_path(absolute(temporary), directory=True)
                staged = stage(template, api, jar, work, expected, args.port)
                prove(work, java, args.port, log, fixtures, supports, staged, expected)
            log.write('ARCANA_HUB16_COLD_SAVE_OK\n')
        report = {'schema': SCHEMA, 'minecraft': MINECRAFT, 'data_version': DATA_VERSION,
                  'jar_sha256': expected, 'map_sha256': map_hash, 'verified_roles': list(ROLES),
                  'save_flush': True, 'cold_restart': True, 'bind': f'{HOST}:{args.port}',
                  'log': str(log_path), 'log_sha256': sha256(log_path),
                  'fixture_counts': dict(Counter(row.role for row in fixtures)),
                  'fixtures': [{'role': row.role, 'position': row.pos, 'state': row.state,
                                **({'source': row.source} if row.source else {})} for row in fixtures]}
        publish(proof_path, report)
        print(f'ARCANA_HUB16_COLD_SAVE_OK {proof_path}', flush=True)
        return 0
    except (OSError, ValueError, RuntimeError, KeyError, TypeError, BadZipFile, subprocess.SubprocessError) as error:
        print(f'Hub 1.6 cold-save proof failed: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
