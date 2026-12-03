"""Exercise Arcana's dedicated-server install in a disposable 26.3 Fabric world."""
import argparse
import os
import queue
import shutil
import socket
import subprocess
import tempfile
import threading
import time
from pathlib import Path


class Console:
    def __init__(self, cwd, java):
        self.proc = subprocess.Popen([str(java), '-Xms512M', '-Xmx2G', '-Dlog4j.configurationFile=smoke-log4j.xml',
                                      '-jar', 'fabric-server-launch.jar', 'nogui'],
                                     cwd=cwd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                     text=True, encoding='utf-8', errors='replace', bufsize=1,
                                     env=dict(os.environ, JAVA_TOOL_OPTIONS='-Dfile.encoding=UTF-8'))
        self.lines = queue.Queue()
        self.tail = []

        def read():
            for line in self.proc.stdout:
                self.tail.append(line.rstrip())
                print(line.rstrip(), flush=True)
                self.lines.put(line)
            self.lines.put(None)

        threading.Thread(target=read, daemon=True).start()

    def expect(self, fragment, timeout=60):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            try:
                line = self.lines.get(timeout=max(.01, end - time.monotonic()))
            except queue.Empty:
                break
            if line is None:
                raise RuntimeError(f'Fabric exited before {fragment!r} (exit={self.proc.poll()})')
            if fragment in line:
                return
        raise RuntimeError(f'Timed out waiting for {fragment!r}')

    def send(self, line):
        self.proc.stdin.write(line + '\n')
        self.proc.stdin.flush()

    def stop(self):
        if self.proc.poll() is None:
            self.send('stop')
            try:
                self.proc.wait(timeout=40)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait()
        if self.proc.returncode != 0:
            raise RuntimeError(f'Fabric did not stop cleanly ({self.proc.returncode})')
        for line in self.tail:
            if '[ERROR]' in line or 'Mixin apply failed' in line:
                raise RuntimeError(line)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--template', type=Path, required=True, help='existing Fabric 26.3 directory with accepted EULA')
    p.add_argument('--java', type=Path, required=True)
    p.add_argument('--arcana', type=Path, required=True)
    p.add_argument('--renwu', type=Path, required=True)
    p.add_argument('--port', type=int, default=25566)
    p.add_argument('--decor', action='append', default=[], help='Registered decorative block state to verify after restart (repeatable)')
    args = p.parse_args()
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', args.port))
    template = args.template.resolve(strict=True)
    eula = template / 'eula.txt'
    if 'eula=true' not in eula.read_text(encoding='utf-8').splitlines():
        p.error('The template must already have an accepted Minecraft EULA.')
    root = Path(__file__).resolve().parents[1] / 'build'
    root.mkdir(parents=True, exist_ok=True)
    cwd = Path(tempfile.mkdtemp(prefix='server-smoke-', dir=root))
    print(f'Isolated directory: {cwd}', flush=True)
    for name in ('fabric-server-launch.jar', 'eula.txt'):
        shutil.copy2(template / name, cwd / name)
    for name in ('libraries', 'versions', '.fabric/server'):
        shutil.copytree(template / name, cwd / name)
    mods = cwd / 'mods'
    mods.mkdir()
    for source in (*template.glob('mods/fabric-api-*+26.3.jar'), args.arcana, args.renwu):
        shutil.copy2(source, mods / source.name)
    (cwd / 'smoke-log4j.xml').write_text('''<Configuration name="ArcanaSmoke" status="WARN">
      <Appenders><Console name="console" target="SYSTEM_OUT">
      <PatternLayout pattern="[%d{HH:mm:ss}] [%t/%level]: %msg%n%throwable"/>
      </Console></Appenders>
      <Loggers><Logger name="net.minecraft.commands.Commands" level="debug"/>
      <Root level="info"><AppenderRef ref="console"/></Root></Loggers>
    </Configuration>''', encoding='ascii')
    (cwd / 'server.properties').write_text(f'server-ip=127.0.0.1\nserver-port={args.port}\n'
                                           'level-name=smoke-world\nlevel-type=minecraft:flat\n'
                                           'generator-settings={"layers":[{"height":1,"block":"minecraft:bedrock"},'
                                           '{"height":2,"block":"minecraft:dirt"},{"height":1,"block":"minecraft:grass_block"}],'
                                           '"biome":"minecraft:plains","structures":[]}\n'
                                           'view-distance=4\nsimulation-distance=4\n'
                                           'online-mode=false\nenforce-secure-profile=false\n'
                                           'pause-when-empty-seconds=-1\n'
                                           'enable-rcon=false\nenable-query=false\n', encoding='ascii')

    def start():
        c = Console(cwd, args.java.resolve(strict=True))
        try:
            c.expect(' arcana ')
            c.expect(' renwu ')
            c.expect(f'127.0.0.1:{args.port}')
            c.expect('For help, type "help"', timeout=120)
            with socket.create_connection(('127.0.0.1', args.port), timeout=4):
                pass
            return c
        except Exception:
            c.stop()
            raise

    console = start()
    try:
        console.send('forceload add 0 0')
        console.expect('force loaded')
        time.sleep(2)
        console.send('summon minecraft:iron_golem 2 -50 10 {NoAI:1b,NoGravity:1b,Tags:["arcana_smoke_target"]}')
        console.expect('Summoned new Iron Golem')
        console.send('execute positioned 2 -50 2 rotated 0 0 run arcana testnpc spawn')
        console.expect('已生成测试木桩')
        time.sleep(.25)
        console.send('data get entity @e[type=arcana:training_dummy,limit=1] equipment')
        console.expect('arcana:wand')
        time.sleep(8)
        console.send('execute unless entity @e[tag=arcana_smoke_target] run say ARCANA_WOOD_DUMMY_CAST_OK')
        console.expect('ARCANA_WOOD_DUMMY_CAST_OK', timeout=8)
        console.send('execute positioned 2 -50 2 run arcana testnpc pause')
        console.expect('已暂停测试木桩')
        for index, decor in enumerate(args.decor):
            console.send(f'setblock {3 + 3 * index} -50 2 {decor}')
            console.expect('Changed the block')
    finally:
        console.stop()

    console = start()
    try:
        time.sleep(2)
        console.send('data get entity @e[type=arcana:training_dummy,limit=1] ArcanaPaused')
        console.expect('has the following entity data: 1b')
        for index, decor in enumerate(args.decor):
            token = f'ARCANA_DECOR_RELOAD_OK_{index}'
            console.send(f'execute if block {3 + 3 * index} -50 2 {decor} run say {token}')
            console.expect(token)
        console.send('execute positioned 2 -50 2 run arcana testnpc remove')
        console.expect('已移除测试木桩')
    finally:
        console.stop()
    print('ARCANA_FABRIC_SMOKE_OK', flush=True)


if __name__ == '__main__':
    main()
