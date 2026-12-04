"""Open the migrated Fabric copy twice and check coordinates through Minecraft itself."""
import argparse
import os
import queue
import re
import socket
import subprocess
import threading
import time
from pathlib import Path


RESOURCE_ID = r'[a-z0-9_.-]+:[a-z0-9_/.-]+'
RESOURCE = re.compile(RESOURCE_ID + r'\Z')
BLOCK_STATE = re.compile(RESOURCE_ID + r'(?:\[[a-z0-9_]+=[a-z0-9_-]+(?:,[a-z0-9_]+=[a-z0-9_-]+)*\])?\Z')


class Console:
    def __init__(self, server, java, heap='2500M', java_args=()):
        options = dict(os.environ, JAVA_TOOL_OPTIONS='-Dfile.encoding=UTF-8')
        self.process = subprocess.Popen([str(java), '-Xms384M', f'-Xmx{heap}', *java_args,
                                        '-jar', 'fabric-server-launch.jar', 'nogui'],
                                        cwd=server, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace',
                                        env=options, bufsize=1)
        self.queue = queue.Queue()

        def stream():
            for line in self.process.stdout:
                print(line.rstrip(), flush=True)
                self.queue.put(line)
            self.queue.put(None)

        threading.Thread(target=stream, daemon=True).start()

    def wait_for(self, *fragments, timeout=25):
        deadline = time.monotonic() + timeout
        while deadline > time.monotonic():
            try:
                line = self.queue.get(timeout=max(.01, deadline - time.monotonic()))
            except queue.Empty:
                break
            if line is None:
                raise RuntimeError(f'Fabric quit before logging {fragments}')
            self.last_line = line.rstrip()
            if '[Server thread/ERROR]' in line or 'Mixin apply failed' in line:
                raise RuntimeError(line.rstrip())
            for fragment in fragments:
                if fragment in line:
                    return fragment
        raise TimeoutError(f'No log entry for {fragments}')

    def run(self, command):
        self.process.stdin.write(command + '\n')
        self.process.stdin.flush()

    def close(self):
        if self.process.poll() is None:
            try:
                self.run('stop')
            except OSError:
                # The process can close stdin between poll and the stop command.
                pass
            self.process.wait(timeout=90)
        if self.process.returncode:
            raise RuntimeError(f'Fabric quit with code {self.process.returncode}')


def resource(value):
    if not RESOURCE.fullmatch(value):
        raise argparse.ArgumentTypeError(f'not a Minecraft resource ID: {value}')
    return value


def sample(raw, block=False):
    dim, entry, x, y, z = raw
    if block:
        if not BLOCK_STATE.fullmatch(entry):
            raise argparse.ArgumentTypeError(f'not a Minecraft block state: {entry}')
    else:
        resource(entry)
    return resource(dim), entry, int(x), int(y), int(z)


def attempt(console, commands, label):
    for tries in range(12):
        for command in commands:
            console.run(command)
        try:
            console.wait_for(label, timeout=1.5)
            return
        except TimeoutError:
            pass
    raise RuntimeError(f'World check never reached {label}')


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--server', type=Path, required=True)
    p.add_argument('--java', type=Path, required=True)
    p.add_argument('--port', type=int, default=25566)
    p.add_argument('--heap', default='2500M', help='Maximum heap for this disposable probe, e.g. 1400M')
    p.add_argument('--boots', type=int, choices=(1, 2), default=2)
    p.add_argument('--dimension', type=resource, action='append', required=True)
    p.add_argument('--entity', nargs=5, action='append', default=[], metavar=('DIMENSION', 'ID', 'X', 'Y', 'Z'))
    p.add_argument('--block', nargs=5, action='append', default=[], metavar=('DIMENSION', 'ID', 'X', 'Y', 'Z'))
    args = p.parse_args()
    server = args.server.resolve(strict=True)
    if not re.fullmatch(r'[1-9]\d{2,3}M', args.heap):
        p.error('Expected a heap in megabytes, e.g. 1400M.')
    if not (server / 'world' / '.arcana-paper-copy.json').is_file():
        p.error('Not the planned Paper world copy.')
    java = args.java.resolve(strict=True)
    entities = [sample(value) for value in args.entity]
    blocks = [sample(value, block=True) for value in args.block]
    with socket.socket() as probe:
        probe.bind(('127.0.0.1', args.port))

    for boot in range(args.boots):
        console = Console(server, java, heap=args.heap, java_args=('-Doshi.util.wmi.timeout=3500',))
        touched = set()
        try:
            console.wait_for(f'Starting Minecraft server on 127.0.0.1:{args.port}', timeout=150)
            console.wait_for('For help, type "help"', timeout=150)
            with socket.create_connection(('127.0.0.1', args.port), timeout=5):
                pass
            for number, dim in enumerate(args.dimension):
                label = f'ARCANA_DIMENSION_{boot}_{number}_OK'
                console.run(f'execute in {dim} run say {label}')
                console.wait_for(label)
            for dim, entry, x, y, z in (*entities, *blocks):
                key = (dim, x // 16, z // 16)
                if key in touched:
                    continue
                console.run(f'execute in {dim} run forceload add {x} {z}')
                if console.wait_for('to be force loaded', 'No chunks were marked', timeout=8) == 'to be force loaded':
                    touched.add(key)
            for number, (dim, entry, x, y, z) in enumerate(entities):
                label = f'ARCANA_DECOR_ENTITY_{boot}_{number}_OK'
                command = f'execute in {dim} positioned {x} {y} {z} if entity @e[type={entry},distance=..9,limit=1] run say {label}'
                attempt(console, [command], label)
            for number, (dim, entry, x, y, z) in enumerate(blocks):
                label = f'ARCANA_DECOR_BLOCK_{boot}_{number}_OK'
                command = f'execute in {dim} if block {x} {y} {z} {entry} run say {label}'
                attempt(console, [command], label)
        finally:
            for dim, cx, cz in touched:
                console.run(f'execute in {dim} run forceload remove {cx * 16} {cz * 16}')
            console.close()
    print('ARCANA_FABRIC_HUB_PROBE_OK', flush=True)


if __name__ == '__main__':
    main()
