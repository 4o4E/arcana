"""Build the private preview client, capture a hidden local world, and encode its frames."""

import argparse
import ctypes
from ctypes import wintypes
import gzip
import hashlib
import json
import math
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import zipfile


ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / 'build'
QA = BUILD / 'client-gallery-130-25570-ev9e_6oz'
FLAT = BUILD / 'server-smoke-tidoa5_8' / 'smoke-world'
OLD_FLATS = tuple(BUILD / name / 'smoke-world' for name in ('server-smoke-2bf6o0t5', 'server-smoke-v17zjidt'))
INSTALL = Path('D:/game/MC/26.3')
JDK = ROOT.parent / 'runtime/java25/bin'
FFMPEG = ROOT.parent / 'paper/.setup-floo/pylibs/imageio_ffmpeg/binaries/ffmpeg-win-x86_64-v9.0.2.exe'
ARCANA_VERSION = next(line.removeprefix('version=') for line in
                      (ROOT / 'gradle.properties').read_text().splitlines() if line.startswith('version='))
ARCANA_JAR = BUILD / 'libs' / f'arcana-{ARCANA_VERSION}.jar'
DEFAULT_OUTPUT = ROOT / 'previews' / f'arcana-{ARCANA_VERSION}-preview.mp4'
DEFAULT_RIDING_OUTPUT = ROOT / 'previews' / f'arcana-{ARCANA_VERSION}-riding-preview.mp4'
LEGACY_OUTPUTS = tuple(ROOT / 'previews' / f'arcana-{version}-preview.mp4' for version in ('1.3.0', '1.4.0', '1.5.0'))
VERSION = 'fabric-loader-0.20.1-26.3'
KNOT = 'net.fabricmc.loader.impl.launch.knot.KnotClient'
MOD_ID = 'arcana_preview_test'
CAPTURE = 'dev.mcharry.arcana.preview.capture.PreviewCapture'
DIRECTOR = 'dev.mcharry.arcana.preview.director.PreviewDirector'
MIXIN_CONFIG = 'arcana-preview.mixins.json'
MIXIN_PACKAGE = 'dev.mcharry.arcana.preview.capture.mixin'
DIRECTOR_CONFIG = 'arcana-preview-director.mixins.json'
DIRECTOR_PACKAGE = 'dev.mcharry.arcana.preview.director.mixin'
CAPTURE_GUARDS = {
    'PreviewGlBackendMixin', 'PreviewWindowMixin', 'PreviewMinecraftMixin', 'PreviewGraphicsApiMixin',
    'PreviewInputConstantsMixin', 'PreviewMessageBoxMixin', 'PreviewGlStabilityMixin',
}
DIRECTOR_OBSERVERS = {
    'PreviewArcanaStateMixin', 'PreviewBasicCancelTapMixin', 'PreviewMotionTapMixin', 'PreviewClashTapMixin',
    'PreviewCameraMixin', 'PreviewFinisherTapMixin', 'PreviewFinisherDecisionTapMixin', 'PreviewBookEquipTapMixin',
    'PreviewIllustrationTapMixin', 'PreviewClashHudTapMixin', 'PreviewClashWindowTapMixin',
    'PreviewRiderRenderTapMixin', 'PreviewBroomRenderTapMixin', 'PreviewBroomInterpolationTapMixin',
    'PreviewSpellTapMixin',
}
HIDDEN = 'ARCANA_PREVIEW_WINDOW_HIDDEN'
OPENGL_DIRECT = 'ARCANA_PREVIEW_OPENGL_DIRECT_DRAW'
COMPLETE = 'ARCANA_PREVIEW_COMPLETE'
DEPENDENCIES = (
    ('renwu-0.4.0.jar', 'renwu', '2d2e3d8d51e419600c355d8bf911b6d4d11c485e59c7fd51f0c8327f85f133b6'),
    ('fabric-api-0.167.0+26.3.jar', 'fabric-api', 'ec6c9dbd884d68ae071fdc96cbdd91f2a5256bf3085a3b457e475827b31cad19'),
)
CHAPTERS = (
    ('first-person', '第一人称 · 持杖待机与实战四连', 'FIRST-PERSON WAND & FOUR CASTS'),
    ('basic', '第三人称四连 · 两种真实终招', 'FOUR-HIT COMBO: BOTH FINISHERS'),
    ('clash', '真实对波 · 三秒环与按键反馈', 'CLASH QTE: 3-SECOND ROUNDS'),
    ('book', '法术书 · 短点、拖放与绑定', 'SPELLBOOK: CLICK, DRAG & BIND'),
    ('wheel', '当前页法术轮盘 · 同一图标', 'SHARED ICONS ON THE WHEEL'),
    ('cancel', '两发普攻互消', 'HEAD-ON BASIC CANCELLATION'),
)
RIDING_CHAPTERS = (
    ('riding-chair', '单椅 · 入座、静坐与离座', 'CHAIR: MOUNT, SIT & DISMOUNT'),
    ('riding-broom', '扫帚 · 前进、转向与松键', 'BROOM: FORWARD, TURN & RELEASE'),
)
WIDTH, HEIGHT, FPS = 960, 540, 24
FRAME = re.compile(r'frame-(\d{6})\.png\Z')
SKIP_WORLD = {
    'session.lock', 'level.dat_old', 'playerdata', 'players', 'advancements', 'stats',
    'usercache.json', 'whitelist.json', 'ops.json', 'banned-ips.json', 'banned-players.json',
}


class PreviewError(Exception):
    pass


def required(path, what):
    if not path.is_file():
        raise PreviewError(f'Missing {what}: {path}')
    return path


def sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def flat_fixture():
    if not (FLAT / 'level.dat').is_file():
        alternatives = [str(path) for path in OLD_FLATS if (path / 'level.dat').is_file()]
        raise PreviewError(f'Preferred isolated flat fixture is missing: {FLAT}. '
                           f'Known old flat templates (not used automatically): {", ".join(alternatives) or "none found"}')
    generator = required(FLAT / 'data/minecraft/world_gen_settings.dat', 'flat generator data')
    with gzip.open(generator, 'rb') as stream:
        if b'\x00\x0eminecraft:flat' not in stream.read(1024 * 1024):
            raise PreviewError(f'Fixture has no verified flat generator: {FLAT}')
    return FLAT


def copy_isolated_tree(source, destination, skip=()):
    def ignore(directory, names):
        for name in names:
            path = Path(directory) / name
            if path.is_symlink() or path.is_junction():
                raise PreviewError(f'Refusing a linked fixture path: {path}')
        return {name for name in names if name.lower() in skip}

    if source.is_symlink() or source.is_junction():
        raise PreviewError(f'Refusing a linked fixture root: {source}')
    shutil.copytree(source, destination, ignore=ignore)


def argfile(path, args):
    def quote(value):
        text = value.as_posix() if isinstance(value, Path) else str(value)
        if '\n' in text or '\r' in text:
            raise PreviewError('Java argument paths must not contain newlines.')
        return '"' + text.replace('\\', '\\\\').replace('"', '\\"') + '"'

    path.write_text(''.join(quote(arg) + '\n' for arg in args), encoding='utf-8')


def client_template():
    # This known argfile has one quoted argument per line. Import only read-only
    # paths and version data, never its launch flags or login/server parameters.
    path = required(QA / 'client.args', 'verified client argfile')
    lines = path.read_text(encoding='utf-8-sig').splitlines()
    if any(not re.fullmatch(r'"[^"\r\n]*"', line) for line in lines):
        raise PreviewError(f'Unexpected syntax in verified client argfile: {path}')
    args = [line[1:-1] for line in lines]

    def value(key):
        if args.count(key) != 1 or args.index(key) == len(args) - 1:
            raise PreviewError(f'Missing or ambiguous fixture argument: {key}')
        return args[args.index(key) + 1]

    version, assets, index = value('--version'), Path(value('--assetsDir')).resolve(), value('--assetIndex')
    if version != VERSION or assets != (INSTALL / 'assets').resolve() or index != '34' or args.count(KNOT) != 1:
        raise PreviewError('Fixture must match official Minecraft 26.3 assets and Fabric Loader 0.20.1.')
    asset_index = required(assets / f'indexes/{index}.json', 'official asset index')
    lang = json.loads(asset_index.read_text(encoding='utf-8'))['objects']['minecraft/lang/zh_cn.json']['hash']
    if not re.fullmatch(r'[0-9a-f]{40}', lang):
        raise PreviewError('Invalid Chinese language asset hash in official asset index.')
    required(assets / 'objects' / lang[:2] / lang, 'Chinese language asset')
    classpath = [Path(entry).resolve() for entry in value('-cp').split(';')]
    game = (INSTALL / 'versions/26.3/26.3.jar').resolve()
    libs = (INSTALL / 'libraries').resolve()
    loader = libs / 'net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar'
    if game not in classpath or loader not in classpath:
        raise PreviewError('Fixture classpath is missing the official game or Fabric Loader 0.20.1.')
    for entry in classpath:
        if (entry != game and not entry.is_relative_to(libs)) or entry.suffix != '.jar':
            raise PreviewError(f'Unexpected classpath entry in the verified fixture: {entry}')
        required(entry, 'official client library')
    return classpath, assets, index


def subprocess_env():
    # Prevent a machine-local launcher agent, classpath, or JVM option from
    # changing the explicitly isolated invocation.
    exclude = {'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH'}
    return {key: value for key, value in os.environ.items() if key.upper() not in exclude}


def run_logged(cmd, cwd, log, timeout):
    with log.open('wb') as stream:
        result = subprocess.run(cmd, cwd=cwd, env=subprocess_env(), stdin=subprocess.DEVNULL,
                                stdout=stream, stderr=subprocess.STDOUT, timeout=timeout,
                                creationflags=subprocess.CREATE_NO_WINDOW)
    if result.returncode:
        raise PreviewError(f'{Path(cmd[0]).name} failed ({result.returncode}); see {log}')


def digest_arg(value):
    if not re.fullmatch(r'[0-9a-fA-F]{64}', value):
        raise argparse.ArgumentTypeError('expected an exact 64-digit SHA-256 digest')
    return value.lower()


def stage_releases(mods, arcana_sha256, riding=False):
    frozen = (ARCANA_JAR, 'arcana', arcana_sha256)
    dependencies = ((QA / 'mods' / name, mod_id, expected) for name, mod_id, expected in DEPENDENCIES)
    releases = []
    for path, mod_id, expected in (frozen, *dependencies):
        source = required(path, 'centrally verified frozen Arcana JAR' if mod_id == 'arcana' else 'released QA mod')
        if source.is_symlink() or source.is_junction() or sha256(source) != expected:
            raise PreviewError(f'Release is linked or does not match its pinned SHA-256: {source}')
        copy = Path(shutil.copyfile(source, mods / source.name))
        if sha256(copy) != expected:
            raise PreviewError(f'Installed preview copy has the wrong SHA-256: {copy}')
        with zipfile.ZipFile(copy) as jar:
            metadata = json.loads(jar.read('fabric.mod.json'))
            if metadata.get('id') != mod_id or (mod_id == 'arcana' and metadata.get('version') != ARCANA_VERSION):
                raise PreviewError(f'Unexpected Fabric mod ID or Arcana version for {source}')
            if riding and mod_id == 'arcana':
                motion = 'dev/mcharry/arcana/client/AvatarMotionState.class'
                interpolation = 'dev/mcharry/arcana/entity/ArcanaBroom$RideInterpolation.class'
                if not {motion, interpolation}.issubset(jar.namelist()) or b'arcana$broomRenderY' not in jar.read(motion):
                    raise PreviewError(f'Riding requires the final 1.6 JAR with network interpolation and its avatar model offset: {source}')
        releases.append(copy)
    print(f'Verified frozen {ARCANA_JAR.name}: SHA-256 {arcana_sha256}', flush=True)
    return releases


def compile_libraries(work, releases):
    # Fabric loads its API's nested modules at runtime; javac needs those JARs
    # separately on its classpath. They never go into either mods folder.
    dependencies = work / 'compile-dependencies'
    dependencies.mkdir()
    for release in releases:
        with zipfile.ZipFile(release) as jar:
            metadata = json.loads(jar.read('fabric.mod.json'))
            for entry in metadata.get('jars', []):
                member = entry['file']
                if not re.fullmatch(r'META-INF/jars/[A-Za-z0-9_.+\-]+\.jar', member):
                    raise PreviewError(f'Unexpected nested JAR path in {release.name}: {member}')
                destination = dependencies / f'{metadata["id"]}-{PurePosixPath(member).name}'
                with jar.open(member) as source, destination.open('xb') as target:
                    shutil.copyfileobj(source, target)
                yield destination


def class_entry(qualified_name):
    if not re.fullmatch(r'[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+', qualified_name, re.ASCII):
        raise PreviewError(f'Unexpected Java class name in preview metadata: {qualified_name!r}')
    return qualified_name.replace('.', '/') + '.class'


def check_preview_jar(path):
    with zipfile.ZipFile(path) as jar:
        contents = set(jar.namelist())
        manifest = json.loads(jar.read('fabric.mod.json'))
        if (manifest.get('id') != MOD_ID or manifest.get('environment') != 'client'
                or manifest.get('entrypoints', {}).get('client') != [DIRECTOR]
                or manifest.get('depends', {}).get('arcana') != ARCANA_VERSION
                or not {MIXIN_CONFIG, DIRECTOR_CONFIG}.issubset(manifest.get('mixins', []))):
            raise PreviewError('Wrong preview-only Fabric manifest or missing required mixin configuration.')
        config = json.loads(jar.read(MIXIN_CONFIG))
        mixins = config.get('client', [])
        if (config.get('required') is not True or config.get('package') != MIXIN_PACKAGE
                or config.get('compatibilityLevel') != 'JAVA_25'
                or config.get('injectors', {}).get('defaultRequire') != 1
                or not CAPTURE_GUARDS.issubset(mixins)):
            raise PreviewError('The required capture mixins must include the hidden-window guards and direct OpenGL draw.')
        director_config = json.loads(jar.read(DIRECTOR_CONFIG))
        observers = director_config.get('client', [])
        if (director_config.get('required') is not True or director_config.get('package') != DIRECTOR_PACKAGE
                or director_config.get('compatibilityLevel') != 'JAVA_25'
                or director_config.get('injectors', {}).get('defaultRequire') != 1
                or not DIRECTOR_OBSERVERS.issubset(observers)):
            raise PreviewError('The required director configuration must enable all regression observation mixins.')
        configured = [class_entry(f'{MIXIN_PACKAGE}.{mixin}') for mixin in mixins]
        configured += [class_entry(f'{DIRECTOR_PACKAGE}.{mixin}') for mixin in observers]
        expected = [class_entry(DIRECTOR), class_entry(CAPTURE), *configured]
        if any(entry not in contents or not jar.read(entry).startswith(b'\xca\xfe\xba\xbe') for entry in expected):
            raise PreviewError('The preview director, capture, or a configured mixin is not compiled into the JAR.')
        for entry in configured:
            if b'Lorg/spongepowered/asm/mixin/Mixin;' not in jar.read(entry):
                raise PreviewError(f'{entry} is not compiled as a mixin; not launching.')
        window = jar.read(class_entry(f'{MIXIN_PACKAGE}.PreviewWindowMixin'))
        if HIDDEN.encode('ascii') not in window or b'requireHidden' not in window:
            raise PreviewError('The hidden-window marker or safety check is absent from PreviewWindowMixin; not launching.')
        if OPENGL_DIRECT.encode('ascii') not in jar.read(class_entry(f'{MIXIN_PACKAGE}.PreviewGlStabilityMixin')):
            raise PreviewError('The proven direct-OpenGL marker is absent; not launching.')
        if COMPLETE.encode('ascii') not in jar.read(class_entry(DIRECTOR)):
            raise PreviewError('The preview director completion marker is absent; not launching.')


def build_preview(work, mods, classpath, releases):
    preview = ROOT / 'src/preview'
    resources = preview / 'resources'
    required(resources / 'fabric.mod.json', 'preview manifest')
    required(resources / MIXIN_CONFIG, 'preview hide/capture mixin configuration')
    sources = sorted((preview / 'java').rglob('*.java'))
    if not sources:
        raise PreviewError(f'No Java sources under {preview / "java"}')
    classes = work / 'preview-classes'
    classes.mkdir()
    compile_args = work / 'javac.args'
    cp = [*classpath, *releases, *compile_libraries(work, releases)]
    argfile(compile_args, ['-encoding', 'UTF-8', '-proc:none', '-classpath',
                          ';'.join(p.as_posix() for p in cp), '-d', classes, *sources])
    javac = required(JDK / 'javac.exe', 'Java 25 compiler')
    run_logged([str(javac), '@' + compile_args.as_posix()], work, work / 'javac.log', 125)
    path = mods / 'arcana-preview-test.jar'
    with zipfile.ZipFile(path, 'x', compression=zipfile.ZIP_DEFLATED) as jar:
        for folder in (classes, resources):
            for file in sorted(folder.rglob('*')):
                if file.is_file():
                    entry = file.relative_to(folder).as_posix()
                    if entry in jar.namelist():
                        raise PreviewError(f'Conflicting preview JAR entry: {entry}')
                    if entry == 'fabric.mod.json':
                        manifest = json.loads(file.read_bytes())
                        manifest['depends']['arcana'] = ARCANA_VERSION
                        jar.writestr(entry, json.dumps(manifest))
                    else:
                        jar.write(file, entry)
    check_preview_jar(path)
    return path


def write_launch_args(work, game, capture_dir, classpath, assets, index, smoke, riding=False, *, extra_jvm=()):
    natives = game / 'natives'
    native_source = QA / 'natives'
    if not native_source.is_dir() or not any(native_source.rglob('SDL3.dll')):
        raise PreviewError(f'Missing verified SDL/LWJGL natives: {native_source}')
    copy_isolated_tree(native_source, natives)
    native_flags = []
    for key, subdir in (('java.library.path', 'java'), ('jna.tmpdir', 'jna'),
                        ('org.lwjgl.system.SharedLibraryExtractPath', 'lwjgl'), ('io.netty.native.workdir', 'netty')):
        directory = natives / subdir
        directory.mkdir(exist_ok=True)
        native_flags.append(f'-D{key}={directory.as_posix()}')
    options = {
        'version': '5023', 'lang': 'zh_cn', 'fullscreen': 'false', 'exclusiveFullscreen': 'false',
        'preferredGraphicsBackend': '"opengl"', 'enableVsync': 'false', 'maxFps': '60',
        'inactivityFpsLimit': '"minimized"', 'pauseOnLostFocus': 'false', 'renderDistance': '4', 'simulationDistance': '5',
        'soundCategory_master': '0.0', 'soundCategory_music': '0.0',
        'onboardAccessibility': 'false', 'tutorialStep': 'none',
    }
    (game / 'options.txt').write_text(''.join(f'{key}:{value}\n' for key, value in options.items()), encoding='ascii')
    launch = work / 'client.args'
    # The director invokes local QuickPlay only after the startup overlays are
    # gone (and never in smoke mode); no launcher QuickPlay flags are inherited.
    argfile(launch, [
        '-Doshi.util.wmi.timeout=3500', '-XX:ActiveProcessorCount=4', '-XX:+UseSerialGC', '-Xms192M', '-Xmx1400M',
        f'-XX:ErrorFile={(work / "jvm-error-%p.log").as_posix()}',
        '--enable-native-access=ALL-UNNAMED', '--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED',
        '-Dfile.encoding=UTF-8', '-Duser.language=zh', '-Duser.country=CN',
        '-Dminecraft.launcher.brand=ArcanaHiddenPreview', '-Dminecraft.launcher.version=1',
        f'-Darcana.preview.output={capture_dir.as_posix()}',
        f'-Darcana.preview.world={"arcana-preview-riding" if riding else "arcana-preview"}',
        '-Darcana.preview.smoke=true' if smoke else ('-Darcana.preview.riding=true' if riding else '-Darcana.firstperson.gripTrace=true'),
        *extra_jvm,
        *native_flags, '-cp', ';'.join(path.as_posix() for path in classpath), KNOT,
        '--username', 'ArcanaPreview', '--uuid', '00000000000000000000000000000001', '--accessToken', '0',
        '--clientId', '00000000-0000-0000-0000-000000000000', '--xuid', '0',
        '--version', VERSION, '--versionType', 'preview', '--gameDir', game,
        '--assetsDir', assets, '--assetIndex', index, '--width', WIDTH, '--height', HEIGHT,
        '--disableMultiplayer', '--disableChat',
    ])
    return launch


class ForegroundWatch:
    """Sample the foreground and receive queued foreground changes without moving any window."""

    def __init__(self):
        self.pid = None
        self.violation = False
        self.user32 = ctypes.WinDLL('user32', use_last_error=True)
        callback = ctypes.WINFUNCTYPE(None, wintypes.HANDLE, wintypes.DWORD, wintypes.HWND,
                                     wintypes.LONG, wintypes.LONG, wintypes.DWORD, wintypes.DWORD)
        api = {
            'GetForegroundWindow': ([], wintypes.HWND),
            'GetWindowThreadProcessId': ([wintypes.HWND, ctypes.POINTER(wintypes.DWORD)], wintypes.DWORD),
            'SetWinEventHook': ([wintypes.DWORD, wintypes.DWORD, wintypes.HMODULE, callback, wintypes.DWORD,
                                 wintypes.DWORD, wintypes.DWORD], wintypes.HANDLE),
            'UnhookWinEvent': ([wintypes.HANDLE], wintypes.BOOL),
            'PeekMessageW': ([ctypes.POINTER(wintypes.MSG), wintypes.HWND, wintypes.UINT, wintypes.UINT,
                              wintypes.UINT], wintypes.BOOL),
            'TranslateMessage': ([ctypes.POINTER(wintypes.MSG)], wintypes.BOOL),
            'DispatchMessageW': ([ctypes.POINTER(wintypes.MSG)], wintypes.LPARAM),
        }
        for name, (args, result) in api.items():
            function = getattr(self.user32, name)
            function.argtypes, function.restype = args, result
        self.callback = callback(self.on_foreground)

    def on_foreground(self, _hook, _event, window, *_rest):
        self.check_window(window)

    def check_window(self, window):
        if window and self.pid is not None:
            pid = wintypes.DWORD()
            self.user32.GetWindowThreadProcessId(window, ctypes.byref(pid))
            if pid.value == self.pid:
                self.violation = True

    def __enter__(self):
        event = 0x0003  # EVENT_SYSTEM_FOREGROUND, WINEVENT_OUTOFCONTEXT = 0
        self.hook = self.user32.SetWinEventHook(event, event, None, self.callback, 0, 0, 0)
        if not self.hook:
            raise PreviewError(f'Unable to install the Win32 foreground watcher (error {ctypes.get_last_error()}).')
        return self

    def check(self):
        message = wintypes.MSG()
        while self.user32.PeekMessageW(ctypes.byref(message), None, 0, 0, 1):  # PM_REMOVE
            self.user32.TranslateMessage(ctypes.byref(message))
            self.user32.DispatchMessageW(ctypes.byref(message))
        self.check_window(self.user32.GetForegroundWindow())
        if self.violation:
            raise PreviewError(f'Minecraft PID {self.pid} became foreground. Aborted the isolated capture.')

    def __exit__(self, _type, _value, _traceback):
        self.user32.UnhookWinEvent(self.hook)


def launch_hidden(work, game, launch, preview_jar, timeout):
    # Check the artifact again before starting Java; CREATE_NO_WINDOW only hides
    # the Java console. Preventing the game's window opening is the mixin's job.
    java = required(JDK / 'java.exe', 'Java 25 runtime')
    check_preview_jar(preview_jar)
    log = work / 'client.log'
    hidden = direct_draw = complete = False
    pending = b''
    started = time.monotonic()
    deadline = started + timeout
    with ForegroundWatch() as watch, log.open('xb') as output, log.open('rb') as reader:
        process = subprocess.Popen([str(java), '@' + launch.as_posix()], cwd=game, env=subprocess_env(),
                                   stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT,
                                   creationflags=subprocess.CREATE_NO_WINDOW)
        watch.pid = process.pid
        try:
            while True:
                watch.check()
                status = process.poll()
                pending += reader.read(262144) if status is None else reader.read()
                *lines, pending = pending.split(b'\n')
                if status is not None and pending:
                    lines.append(pending)
                    pending = b''
                for line in lines:
                    if HIDDEN.encode('ascii') in line:
                        hidden = True
                    if OPENGL_DIRECT.encode('ascii') in line:
                        direct_draw = True
                    if COMPLETE.encode('ascii') in line:
                        if not hidden or not direct_draw:
                            raise PreviewError(f'Director completed without the hidden-window and direct-GL markers; see {log}')
                        if not complete:
                            deadline = min(deadline, time.monotonic() + 45)
                        complete = True
                if status is not None:
                    watch.check()
                    if status or not hidden or not complete:
                        raise PreviewError(f'Client did not complete the hidden capture (exit {status}); see {log}')
                    return
                if len(pending) > 1024 * 1024:
                    raise PreviewError(f'An unterminated client log line exceeded 1 MiB; see {log}')
                if time.monotonic() >= deadline:
                    phase = 'exit after completion' if complete else ('recording completion' if hidden else 'hidden-window guard')
                    raise PreviewError(f'Timed out waiting for {phase}; see {log}')
                time.sleep(0.02)
        finally:
            if process.poll() is None:
                process.terminate()
                process.wait(timeout=15)


def verify_first_person_trace(log):
    idle = re.compile(r'\bARCANA_PREVIEW_FP_IDLE model=(arcana:wand(?:_[a-z0-9_.-]+)?) hand=(left|right)$')
    cast = re.compile(r'\bARCANA_PREVIEW_FP_CAST combo=([0-3])$')
    marker = 'ARCANA_FP_GRIP '
    model = hand = None
    combo = -1
    idle_samples = 0
    recovered = finished = complete = False
    max_error = 0.0
    moving_cast = [False] * 4
    cast_samples = [0] * 4
    with required(log, 'client log with real first-person grip evidence').open(encoding='utf-8', errors='replace') as lines:
        for line_no, line in enumerate(lines, 1):
            line = line.rstrip()
            if COMPLETE in line:
                complete = True
            if match := idle.search(line):
                if model is not None:
                    raise PreviewError(f'{log}:{line_no}: duplicate first-person idle marker')
                model, hand = match.groups()
            elif model is not None and not finished:
                if match := cast.search(line):
                    if int(match[1]) != combo + 1:
                        raise PreviewError(f'{log}:{line_no}: first-person server Motion arrived out of order')
                    combo += 1
                elif line.endswith('ARCANA_PREVIEW_FP_DONE casts=4 hits=4'):
                    finished = True
                elif marker in line:
                    try:
                        fields = dict(field.split('=', 1) for field in line.split(marker, 1)[1].split())
                        equip, swing, pitch, yaw, roll, error = (float(fields[k]) for k in
                                                                 ('equip', 'swing', 'pitch', 'yaw', 'roll', 'anchorError'))
                        socket, axis = (tuple(map(float, fields[k].removeprefix('(').removesuffix(')').split(',')))
                                        for k in ('socket', 'axis'))
                        good = (fields['model'] == model and fields['hand'] == hand
                                and fields['armSubmitted'] == fields['itemSubmitted'] == 'true'
                                and len(socket) == len(axis) == 3
                                and all(map(math.isfinite, (equip, swing, pitch, yaw, roll, error, *socket, *axis)))
                                and -.001 <= equip <= 1.001 and -.001 <= swing <= 1.001 and 0 <= error <= .001
                                and math.isclose(sum(v * v for v in axis), 1, abs_tol=.005))
                        phase = fields['phase']
                    except (KeyError, ValueError) as exc:
                        raise PreviewError(f'{log}:{line_no}: malformed ARCANA_FP_GRIP trace') from exc
                    if not good or phase not in {'idle', 'cast'} or phase == 'cast' and combo < 0:
                        raise PreviewError(f'{log}:{line_no}: wrong arm/item submission or unstable grip: {line}')
                    max_error = max(max_error, error)
                    if phase == 'idle':
                        if combo < 0 and equip <= .15:
                            idle_samples += 1
                        if combo == 3 and cast_samples[3] > 0:
                            recovered = True
                    else:
                        cast_samples[combo] += 1
                        moving_cast[combo] |= max(abs(pitch), abs(yaw), abs(roll)) > .25
    if not (model and complete and finished and combo == 3 and recovered and idle_samples >= 2
            and all(cast_samples) and all(moving_cast)):
        raise PreviewError(f'Missing rendered first-person idle or moving grip on all four live casts in {log}: '
                           f'idle={idle_samples}, cast_samples={cast_samples}, motion={moving_cast}, recovered={recovered}')
    print(f'Verified production ARCANA_FP_GRIP: {model} {hand}, idle={idle_samples}, cast_samples={cast_samples}, '
          f'max_anchor_error={max_error:.6g}', flush=True)


def verify_riding_trace(log):
    markers = ('ARCANA_PREVIEW_RIDE_CHAIR ', 'ARCANA_PREVIEW_RIDE_BROOM ', 'ARCANA_PREVIEW_RIDE_RENDER ', COMPLETE)
    found = []
    with required(log, 'client log with real riding evidence').open(encoding='utf-8', errors='replace') as stream:
        for line in stream:
            for marker in markers:
                if marker in line:
                    if marker == markers[2] and 'remote_client=false' not in line:
                        raise PreviewError(f'Unexpected riding observer scope in {log}')
                    found.append(marker)
    if tuple(found) != markers:
        raise PreviewError(f'Missing or out-of-order chair, broom, and paired local render evidence: {log}')


def capture(smoke, timeout, arcana_sha256, riding=False):
    source = flat_fixture()
    classpath, assets, index = client_template()
    work = Path(tempfile.mkdtemp(prefix='arcana-preview-', dir=BUILD))
    print(f'Preview work directory: {work}', flush=True)
    game = work / 'game'
    capture_dir = work / 'capture'
    capture_dir.mkdir()
    mods = game / 'mods'
    mods.mkdir(parents=True)
    releases = stage_releases(mods, arcana_sha256, riding=riding)
    preview_jar = build_preview(work, mods, classpath, releases)
    copy_isolated_tree(source, game / 'saves' / ('arcana-preview-riding' if riding else 'arcana-preview'), SKIP_WORLD)
    launch = write_launch_args(work, game, capture_dir, classpath, assets, index, smoke, riding=riding)
    launch_hidden(work, game, launch, preview_jar, timeout)
    if not smoke:
        (verify_riding_trace if riding else verify_first_person_trace)(work / 'client.log')
    chapters = read_capture(capture_dir, smoke=smoke, riding=riding)
    print(f'Captured frames in {capture_dir}: '
          + ', '.join(f'{name}={len(frames)}' for name, (frames, _) in chapters.items()), flush=True)
    return capture_dir, chapters


def png_dimensions(path):
    with path.open('rb') as stream:
        header = stream.read(24)
    if len(header) != 24 or header[:16] != b'\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR':
        raise PreviewError(f'Missing PNG header: {path}')
    width, height = struct.unpack('>II', header[16:])
    if not (0 < width <= 8192 and 0 < height <= 8192):
        raise PreviewError(f'Invalid capture dimensions: {path}')
    return width, height


def timing(directory, frames):
    table = directory / 'timestamps.tsv'
    if not table.exists():
        return [1 / FPS] * len(frames)
    rows = table.read_text(encoding='utf-8-sig').splitlines()
    if not rows or not rows[0].lower().startswith('filename\t') or len(rows) != len(frames) + 1:
        raise PreviewError(f'Timestamp table does not match the captured frames: {table}')
    times = []
    for row, frame in zip(rows[1:], frames):
        name, sep, raw = row.partition('\t')
        try:
            seconds = float(raw)
        except ValueError:
            seconds = math.nan
        if not sep or name != frame.name or not math.isfinite(seconds) or seconds < 0 or (times and seconds < times[-1]):
            raise PreviewError(f'Invalid timestamp row for {frame.name}: {table}')
        times.append(seconds)
    if times[-1] - times[0] > 600:
        raise PreviewError(f'Captured duration exceeds 10 minutes for one chapter: {table}')
    # Round to milliseconds for the ffconcat image demuxers' time base.
    diffs = [max(0.001, after - before) for before, after in zip(times, times[1:])]
    return diffs + [1 / FPS]


def read_section(work, name):
    directory = work / 'frames' / name
    frames = sorted(directory.glob('frame-*.png'))
    if not frames:
        raise PreviewError(f'Missing chapter starts: {directory / "frame-000001.png"}')
    dimensions = png_dimensions(frames[0])
    for index, path in enumerate(frames, 1):
        match = FRAME.fullmatch(path.name)
        if not match or int(match[1]) != index:
            raise PreviewError(f'Noncontiguous capture in {directory} at frame {index}: {path.name}')
        if png_dimensions(path) != dimensions:
            raise PreviewError(f'Capture frame size changed within {directory}: {path.name}')
    return frames, timing(directory, frames)


def finisher_sections(work):
    report = required(work / 'finishers.tsv', 'Arcana observed finisher report')
    rows = report.read_text(encoding='ascii').splitlines()
    if len(rows) != 3 or rows[0] != 'variant\tsection\temission_delay_ticks':
        raise PreviewError(f'Invalid finisher report: {report}')
    observations = [re.fullmatch(r'([01])\t(basic-(?:0[1-9]|1[0-6]))\t6', row) for row in rows[1:]]
    if not all(observations) or {match[1] for match in observations} != {'0', '1'} or observations[0][2] >= observations[1][2]:
        raise PreviewError(f'Expected two different server-observed finishers with t+6 emission in capture order: {report}')
    return tuple(match[2] for match in observations)


def read_capture(work, smoke=False, riding=False):
    if smoke:
        return {'smoke': read_section(work, 'smoke')}
    if riding:
        return {name: read_section(work, name) for name, _, _ in RIDING_CHAPTERS}
    # For the third-person chapter, replay the first witnessed four-hit combo per variant.
    clips = [read_section(work, name) for name in finisher_sections(work)]
    if png_dimensions(clips[0][0][0]) != png_dimensions(clips[1][0][0]):
        raise PreviewError('The two finisher takes have mismatched dimensions.')
    return {
        name: (clips[0][0] + clips[1][0], clips[0][1] + clips[1][1]) if name == 'basic' else read_section(work, name)
        for name, _, _ in CHAPTERS
    }


def ffmpeg(*args, cwd, timeout=180):
    executable = required(FFMPEG, 'bundled FFmpeg executable')
    result = subprocess.run([str(executable), '-hide_banner', '-nostdin', *map(str, args)], cwd=cwd,
                            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            encoding='utf-8', errors='replace', timeout=timeout, creationflags=subprocess.CREATE_NO_WINDOW)
    if result.returncode:
        details = '\n'.join(result.stderr.strip().splitlines()[-12:])
        raise PreviewError(f'FFmpeg failed ({result.returncode}):\n{details}')
    return result


def ffmpeg_ready(cwd):
    if not re.search(r'^\s*V\S*\s+libx264\s', ffmpeg('-encoders', cwd=cwd, timeout=15).stdout, re.MULTILINE):
        raise PreviewError(f'FFmpeg has no H.264 libx264 encoder: {FFMPEG}')


def title_font(cwd):
    if not re.search(r'^\s*\S+\s+drawtext\s', ffmpeg('-filters', cwd=cwd, timeout=15).stdout, re.MULTILINE):
        raise PreviewError(f'FFmpeg lacks the drawtext filter needed for chapter cards: {FFMPEG}')
    fonts = Path(os.environ.get('WINDIR', 'C:/Windows')) / 'Fonts'
    for name, chinese in (('msyh.ttc', True), ('simhei.ttf', True), ('arial.ttf', False), ('segoeui.ttf', False)):
        path = fonts / name
        if path.is_file():
            filename = 'title-font' + path.suffix
            shutil.copyfile(path, cwd / filename)
            return filename, chinese
    raise PreviewError('No local Chinese or neutral title font found.')


def concat_file(path):
    # ffconcat quoting uses a literal backslash escape outside its quotes.
    escaped = path.replace("'", "'\\''")
    return f"file '{escaped}'\n"


def encode(work, chapters, output):
    titles = RIDING_CHAPTERS if 'riding-chair' in chapters else CHAPTERS
    output.parent.mkdir(parents=True, exist_ok=True)
    encoding = ['-map', '0:v:0', '-an', '-sn', '-dn', '-c:v', 'libx264', '-preset', 'fast', '-crf', '19',
                '-pix_fmt', 'yuv420p', '-r', FPS, '-video_track_timescale', 24000]
    with tempfile.TemporaryDirectory(prefix='arcana-encode-', dir=output.parent) as scratch:
        stage = Path(scratch)
        font, chinese = title_font(stage)
        parts = []
        total = 0
        for idx, (name, zh, en) in enumerate(titles, 1):
            frames, durations = chapters[name]
            card = f'{idx:02d}-card.mp4'
            segment = f'{idx:02d}-chapter.mp4'
            (stage / 'chapter.txt').write_text(zh if chinese else en, encoding='utf-8')
            (stage / 'number.txt').write_text(f'ARCANA {ARCANA_VERSION}  /  {idx:02d}', encoding='ascii')
            card_frames = round(1.25 * FPS)
            title_filter = (
                f'drawtext=fontfile={font}:textfile=number.txt:fontcolor=0xD1B883:fontsize=26:x=(w-tw)/2:y=h/2-78,'
                f'drawtext=fontfile={font}:textfile=chapter.txt:fontcolor=0xFFF4DE:fontsize=54:x=(w-tw)/2:y=h/2-15'
            )
            ffmpeg('-v', 'error', '-xerror', '-f', 'lavfi', '-i', f'color=0x171524:s={WIDTH}x{HEIGHT}:r={FPS}',
                   '-vf', title_filter, '-frames:v', card_frames, *encoding, card, cwd=stage)
            sources = [frame.as_posix() for frame in frames]
            if any('\r' in path or '\n' in path for path in sources):
                raise PreviewError('Capture paths cannot contain line breaks.')
            # The trailing duplicate supplies the last real frame's duration to
            # concat. Trim the encoded CFR output to the intended chapter length.
            millis = [round(duration * 1000) for duration in durations]
            with (stage / 'frames.ffconcat').open('w', encoding='utf-8', newline='\n') as timeline:
                timeline.write('ffconcat version 1.0\n')
                for path, ms in zip(sources, millis):
                    timeline.write(concat_file(path) + f'option framerate 1000\nduration {ms / 1000:.3f}\n')
                timeline.write(concat_file(sources[-1]) + 'option framerate 1000\n')
            count = max(1, round(sum(millis) * FPS / 1000))
            vf = (f'fps={FPS},scale={WIDTH}:{HEIGHT}:force_original_aspect_ratio=decrease:force_divisible_by=2,'
                  f'format=yuv420p,blackframe=amount=99:threshold=32,pad={WIDTH}:{HEIGHT}:(ow-iw)/2:(oh-ih)/2,setsar=1')
            result = ffmpeg('-v', 'info', '-nostats', '-xerror', '-err_detect', 'explode', '-f', 'concat', '-safe', '0',
                            '-i', 'frames.ffconcat', '-vf', vf, '-frames:v', count, *encoding, segment,
                            cwd=stage, timeout=600)
            black = re.findall(r'blackframe[^\n]*\bframe:\s*(\d+)\s+pblack:', result.stderr)
            if len(set(black)) >= count:
                raise PreviewError(f'Every decoded frame in the {name} chapter is black.')
            parts.extend((card, segment))
            print(f'{idx:02d} {en} | {total / FPS:.2f} s start, '
                  f'{(card_frames + count) / FPS:.2f} s incl. title card', flush=True)
            total += card_frames + count
        manifest = 'ffconcat version 1.0\n' + ''.join(map(concat_file, parts))
        (stage / 'chapters.ffconcat').write_text(manifest, encoding='utf-8', newline='\n')
        candidate = stage / 'validated.mp4'
        ffmpeg('-v', 'error', '-xerror', '-f', 'concat', '-safe', '1', '-i', 'chapters.ffconcat',
               '-map', '0:v:0', '-an', '-c:v', 'copy', '-movflags', '+faststart', candidate, cwd=stage)
        result = ffmpeg('-v', 'info', '-nostats', '-xerror', '-err_detect', 'explode', '-progress', 'pipe:1',
                        '-i', candidate, '-map', '0:v:0', '-f', 'null', '-', cwd=stage, timeout=600)
        decoded = re.findall(r'^frame=(\d+)$', result.stdout, re.MULTILINE)
        if ('progress=end' not in result.stdout or not decoded or int(decoded[-1]) != total
                or re.search(r'^\s+Stream #0:[^\n]*Audio:', result.stderr, re.MULTILINE)):
            raise PreviewError('Output validation failed: expected a fully decodable, silent MP4 with all chapter frames.')
        # On Windows rename never replaces a file, even if another process creates
        # the output between our preflight and publication. Staging is same-volume.
        candidate.rename(output)
    print(f'Encoded {total / FPS:.1f} s at {FPS} fps from {work}: {output}', flush=True)


def output_path(path, riding=False):
    if path.suffix.lower() != '.mp4':
        raise PreviewError('Output must have an .mp4 extension.')
    if os.path.lexists(path):
        raise PreviewError(f'Output already exists; choose a new --output path: {path}')
    path = path.resolve()
    reserved = (*LEGACY_OUTPUTS, DEFAULT_OUTPUT) if riding else LEGACY_OUTPUTS
    if path in {legacy.resolve() for legacy in reserved}:
        raise PreviewError('This existing Arcana preview output path is reserved.')
    protected = (INSTALL, ROOT.parent / 'paper', ROOT.parent / 'fabric-server', QA,
                 FLAT.parent, *(path.parent for path in OLD_FLATS))
    if any(path.is_relative_to(directory.resolve()) for directory in protected):
        raise PreviewError(f'Refusing to write the preview into an existing game/server or fixture directory: {path}')
    return path


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--smoke', action='store_true', help='Capture the title screen in a short hidden run; do not encode.')
    mode.add_argument('--record', action='store_true', help='Record all chapters and encode the silent preview MP4.')
    mode.add_argument('--riding', action='store_true', help='Run the isolated chair and broom QA only; no second observer client.')
    mode.add_argument('--encode', metavar='WORK_DIR', type=Path, help='Encode a completed 1.6 capture and its client.log without launching.')
    parser.add_argument('--arcana-sha256', metavar='SHA', type=digest_arg,
                        help=f'Centrally verified SHA-256 of {ARCANA_JAR.relative_to(ROOT)}; required to launch.')
    parser.add_argument('--frames-only', action='store_true', help='With --record or --riding, keep frames but skip MP4 encoding.')
    parser.add_argument('--output', type=Path, help=f'New MP4 path (full: {DEFAULT_OUTPUT.name}, riding: {DEFAULT_RIDING_OUTPUT.name}).')
    parser.add_argument('--timeout', type=int, metavar='SECONDS', help='Client time limit (smoke 240 s, full 600 s).')
    args = parser.parse_args(argv)
    if not args.encode and not args.arcana_sha256:
        parser.error('--smoke, --record and --riding require the centrally verified --arcana-sha256.')
    if args.encode and args.arcana_sha256:
        parser.error('--arcana-sha256 is used only when launching the isolated client.')
    if args.frames_only and not (args.record or args.riding):
        parser.error('--frames-only requires --record or --riding.')
    if args.output and (args.smoke or args.frames_only):
        parser.error('--output requires encoding.')
    if args.timeout is not None and (args.encode or not 20 <= args.timeout <= 1800):
        parser.error('--timeout requires a launch mode and must be between 20 and 1800 seconds.')
    if os.name != 'nt':
        parser.error('Arcana preview requires Windows and the verified Windows client installation.')
    try:
        riding = args.riding
        if args.encode:
            work = args.encode.resolve(strict=True)
            if not (work / 'frames').is_dir() and (work / 'capture').is_dir():
                work = work / 'capture'
            riding = any((work / 'frames' / name).is_dir() for name, _, _ in RIDING_CHAPTERS)
        target = None
        if args.encode or not (args.smoke or args.frames_only):
            target = output_path(args.output or (DEFAULT_RIDING_OUTPUT if riding else DEFAULT_OUTPUT), riding=riding)
            ffmpeg_ready(ROOT)
        if args.encode:
            log = work / 'client.log'
            (verify_riding_trace if riding else verify_first_person_trace)(log if log.is_file() else work.parent / 'client.log')
            chapters = read_capture(work, riding=riding)
        else:
            work, chapters = capture(args.smoke, args.timeout or (240 if args.smoke else 600), args.arcana_sha256, riding=riding)
        if target:
            encode(work, chapters, target)
    except (PreviewError, OSError, ValueError, KeyError, zipfile.BadZipFile, subprocess.SubprocessError) as exc:
        parser.exit(1, f'Arcana preview: {exc}\n')
    except KeyboardInterrupt:
        parser.exit(130, 'Arcana preview interrupted.\n')


if __name__ == '__main__':
    main()
