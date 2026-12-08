"""Run Fabric GameTests against the exact Arcana archive in an isolated game directory."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory


ROOT = Path(__file__).resolve().parents[1]
GRADLE = Path.home() / '.gradle/caches'
MODULES = GRADLE / 'modules-2/files-2.1'
JDK = ROOT.parent / 'runtime/java25/bin'
COMMON = GRADLE / 'fabric-loom/26.3/minecraft-extracted_server.jar'
API = MODULES / 'net.fabricmc.fabric-api'
SUITE_MARKER = 'ARCANA_RESTORED_TEST_SUITE_OK '
NATIVE_INFO = r'^\[\d{2}:\d{2}:\d{2}\] \[Server thread/INFO\]: '
SUITE_STARTED = re.compile(NATIVE_INFO + r'([1-9]\d*) tests are now running at position -?\d+, -?\d+, -?\d+!$', re.M)
SUITE_PASSED = re.compile(NATIVE_INFO + r'All ([1-9]\d*) required tests passed :\)$', re.M)
SUITE_FAILED = re.compile(r'\b(?:required|optional) tests? failed\b|\btest\(s\) failed\b', re.I)


def suite_count(raw):
    text = raw.decode('utf-8').replace('\r\n', '\n')
    started, passed = list(SUITE_STARTED.finditer(text)), list(SUITE_PASSED.finditer(text))
    if (len(started) != 1 or len(passed) != 1 or started[0].group(1) != passed[0].group(1)
            or started[0].end() >= passed[0].start() or SUITE_FAILED.search(text)):
        raise ValueError('The native log does not show one complete, entirely positive GameTest suite.')
    return int(passed[0].group(1))


def jars(directory):
    return sorted(p for p in directory.rglob('*.jar') if not p.name.endswith(('-sources.jar', '-javadoc.jar')))


def write_args(path, arguments):
    path.write_text('\n'.join('"' + str(arg).replace('\\', '/').replace('"', '\\"') + '"'
                              for arg in arguments) + '\n', encoding='utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--jar-sha256', help='Optional independent SHA-256 pin for the release JAR')
    parser.add_argument('--log', required=True, type=Path)
    parser.add_argument('--native-hub-registry', action='store_true', help='Record the verified packaged Arcana native state registry')
    args = parser.parse_args()
    if args.native_hub_registry and args.jar_sha256 is None:
        parser.error('The registry observer requires an independent --jar-sha256 pin.')
    release, log = args.jar.resolve(strict=True), args.log.resolve()
    if log.exists():
        parser.error('The log path already exists.')
    base_paths = (ROOT.parent / 'vanilla/libraries', ROOT / 'build/local-native', MODULES / 'net.fabricmc/fabric-loader',
                  MODULES / 'org.jetbrains/annotations', MODULES / 'net.fabricmc/class-tweaker')
    base = [jar for directory in base_paths for jar in jars(directory)]
    for component in sorted((MODULES / 'org.ow2.asm').iterdir()):
        base.extend(jars(max(component.iterdir(), key=lambda p: tuple(int(s) for s in p.name.split('.') if s.isdigit()))))
    compile_cp = [release, *jars(ROOT / '.gradle/loom-cache/minecraftMaven'), *base, *jars(API)]
    with release.open('rb') as stream:
        digest = hashlib.file_digest(stream, 'sha256').hexdigest()
    if args.jar_sha256 is not None and digest != args.jar_sha256:
        parser.error('The release JAR does not match the independent SHA-256 pin.')
    env = {key: value for key, value in os.environ.items()
           if key.upper() not in {'JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'CLASSPATH'}}
    with TemporaryDirectory(prefix='arcana-restored-tests-') as work, TemporaryDirectory(prefix='arcana-restored-compile-') as compile_dir:
        wd, work_dir = Path(work), Path(compile_dir)
        mods, test = wd / 'mods', work_dir / 'test'
        mods.mkdir()
        test.mkdir()
        test_src = ROOT / 'src/test/java'
        manifest_raw = (ROOT / 'src/test/resources/fabric.mod.json').read_bytes()
        manifest = json.loads(manifest_raw)
        entries = manifest['entrypoints']['fabric-gametest']
        sources = [test_src / (name.replace('.', '/') + '.java') for name in entries]
        sources.append(test_src / 'dev/mcharry/arcana/decor/restored/RestoredBlockAssertions.java')
        missing = [path for path in sources if not path.is_file()]
        if not entries or missing:
            parser.error(f'Missing registered GameTest sources: {missing}')
        argfile = work_dir / 'compile.args'
        write_args(argfile, ['-encoding', 'UTF-8', '-proc:none', '-classpath', ';'.join(p.as_posix() for p in compile_cp),
                             '-d', test.as_posix(), *[p.as_posix() for p in sources]])
        subprocess.run([str(JDK / 'javac.exe'), '@' + str(argfile)], cwd=wd, check=True, timeout=125)
        shutil.copytree(ROOT / 'src/test/resources', test, dirs_exist_ok=True)
        if (test / 'fabric.mod.json').read_bytes() != manifest_raw:
            parser.error('GameTest suite manifest changed while staging the fixture.')
        subprocess.run([str(JDK / 'jar.exe'), 'cf', str(mods / 'arcana-tests.jar'), '-C', str(test), '.'],
                       cwd=wd, check=True, timeout=40)
        installed = mods / release.name
        shutil.copy2(release, installed)
        with installed.open('rb') as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() != digest:
                parser.error('The isolated GameTest JAR copy does not match the release SHA-256.')
        for mod in ('fabric-api', 'fabric-gametest-api-v1'):
            shutil.copy2(next(iter(jars(API / mod))), mods)
        shutil.copy2(ROOT.parent / 'vanilla/eula.txt', wd)
        (wd / 'server.properties').write_text('server-ip=127.0.0.1\nserver-port=25569\nonline-mode=false\n'
                                              'white-list=false\nview-distance=4\nsimulation-distance=4\n', encoding='ascii')
        argfile = work_dir / 'server.args'
        write_args(argfile, ['-Xms256M', '-Xmx1800M', '--enable-native-access=ALL-UNNAMED', '-Duser.language=en',
                             '-Dfile.encoding=UTF-8', '-Dfabric-api.gametest', '-Dfabric.gameJarPath=' + COMMON.as_posix(),
                             *(['-Darcana.hub.native.registry=true'] if args.native_hub_registry else []),
                             '-Djava.net.useSystemProxies=false', '-Dminecraft.api.discovery.host=http://127.0.0.1:1',
                             '-classpath', ';'.join(p.as_posix() for p in (COMMON, *base)),
                             'net.fabricmc.loader.impl.launch.knot.KnotServer', 'nogui'])
        with log.open('x', encoding='utf-8', newline='\n') as output:
            output.write('ARCANA_RESTORED_TEST_JAR_SHA256 ' + digest + '\n')
            output.flush()
            result = subprocess.run([str(JDK / 'java.exe'), '@' + str(argfile)], cwd=wd, stdout=output,
                                    stderr=subprocess.STDOUT, timeout=275, env=env)
        with installed.open('rb') as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() != digest:
                parser.error('The isolated GameTest JAR changed while the process was running.')
    raw = log.read_bytes()
    print('GameTest log:', log)
    try:
        if result.returncode != 0 or not raw.endswith(b'\n') or SUITE_MARKER.encode() in raw:
            raise ValueError(f'Unsuccessful or malformed GameTest process log (exit={result.returncode}).')
        count = suite_count(raw)
    except ValueError as error:
        print('\n'.join(raw.decode('utf-8', errors='replace').splitlines()[-40:]))
        print(error)
        raise SystemExit(result.returncode or 1)
    witness = {'exit_code': result.returncode, 'jar_sha256': digest, 'required_tests': count,
               'suite_manifest_sha256': hashlib.sha256(manifest_raw).hexdigest(),
               'log_body_sha256': hashlib.sha256(raw).hexdigest()}
    with log.open('ab') as output:
        output.write((SUITE_MARKER + json.dumps(witness, sort_keys=True, separators=(',', ':')) + '\n').encode('ascii'))
    print(f'All {count} required tests passed.')


if __name__ == '__main__':
    main()
