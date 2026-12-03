"""Run Fabric GameTests against the exact Arcana archive in an isolated game directory."""
import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory


ROOT = Path(__file__).resolve().parents[1]
GRADLE = Path.home() / '.gradle/caches'
MODULES = GRADLE / 'modules-2/files-2.1'
JDK = ROOT.parent / 'runtime/java25/bin'
COMMON = GRADLE / 'fabric-loom/26.3/minecraft-extracted_server.jar'
API = MODULES / 'net.fabricmc.fabric-api'


def jars(directory):
    return sorted(p for p in directory.rglob('*.jar') if not p.name.endswith(('-sources.jar', '-javadoc.jar')))


def write_args(path, arguments):
    path.write_text('\n'.join('"' + str(arg).replace('\\', '/').replace('"', '\\"') + '"'
                              for arg in arguments) + '\n', encoding='utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--log', required=True, type=Path)
    args = parser.parse_args()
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
    with TemporaryDirectory(prefix='arcana-restored-tests-') as work, TemporaryDirectory(prefix='arcana-restored-compile-') as compile_dir:
        wd, work_dir = Path(work), Path(compile_dir)
        mods, test = wd / 'mods', work_dir / 'test'
        mods.mkdir()
        test.mkdir()
        folders = [ROOT / 'src/test/java/dev/mcharry/arcana/effect', ROOT / 'src/test/java/dev/mcharry/arcana/decor/restored']
        sources = [p for folder in folders for p in sorted(folder.rglob('*.java'))]
        if not any(str(folders[1]) in str(p) for p in sources):
            parser.error('No restored GameTest sources are present.')
        argfile = work_dir / 'compile.args'
        write_args(argfile, ['-encoding', 'UTF-8', '-proc:none', '-classpath', ';'.join(p.as_posix() for p in compile_cp),
                             '-d', test.as_posix(), *[p.as_posix() for p in sources]])
        subprocess.run([str(JDK / 'javac.exe'), '@' + str(argfile)], cwd=wd, check=True, timeout=125)
        shutil.copytree(ROOT / 'src/test/resources', test, dirs_exist_ok=True)
        subprocess.run([str(JDK / 'jar.exe'), 'cf', str(mods / 'arcana-tests.jar'), '-C', str(test), '.'],
                       cwd=wd, check=True, timeout=40)
        installed = mods / release.name
        shutil.copy2(release, installed)
        with installed.open('rb') as stream:
            assert hashlib.file_digest(stream, 'sha256').hexdigest() == digest
        for mod in ('fabric-api', 'fabric-gametest-api-v1'):
            shutil.copy2(next(iter(jars(API / mod))), mods)
        shutil.copy2(ROOT.parent / 'vanilla/eula.txt', wd)
        (wd / 'server.properties').write_text('server-ip=127.0.0.1\nserver-port=25569\nonline-mode=false\n'
                                              'white-list=false\nview-distance=4\nsimulation-distance=4\n', encoding='ascii')
        argfile = work_dir / 'server.args'
        write_args(argfile, ['-Xms256M', '-Xmx1800M', '--enable-native-access=ALL-UNNAMED', '-Duser.language=en',
                             '-Dfile.encoding=UTF-8', '-Dfabric-api.gametest', '-Dfabric.gameJarPath=' + COMMON.as_posix(),
                             '-classpath', ';'.join(p.as_posix() for p in (COMMON, *base)),
                             'net.fabricmc.loader.impl.launch.knot.KnotServer', 'nogui'])
        with log.open('x', encoding='utf-8', newline='\n') as output:
            output.write('ARCANA_RESTORED_TEST_JAR_SHA256 ' + digest + '\n')
            output.flush()
            result = subprocess.run([str(JDK / 'java.exe'), '@' + str(argfile)], cwd=wd, stdout=output,
                                    stderr=subprocess.STDOUT, timeout=275)
    data = log.read_text(encoding='utf-8', errors='replace')
    milestones = [line for line in data.splitlines() if 'required tests passed' in line or 'test(s) failed' in line]
    print('GameTest log:', log)
    for line in milestones:
        print(line)
    if result.returncode or not any('required tests passed' in line for line in milestones):
        print('\n'.join(data.splitlines()[-40:]))
        raise SystemExit(result.returncode or 1)


if __name__ == '__main__':
    main()
