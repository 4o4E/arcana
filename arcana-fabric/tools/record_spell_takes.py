"""Record the exact published Fabric packages in an isolated, hidden Minecraft client."""

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import tempfile
from zipfile import BadZipFile, ZipFile

import record_arcana_preview as preview


def unpack_pair(client, server, version, mods):
    arcana_name = f'arcana-{version}.jar'
    with ZipFile(client) as client_zip, ZipFile(server) as server_zip:
        index = json.loads(client_zip.read('modrinth.index.json'))
        api, = index['files']
        path = PurePosixPath(api['path'])
        if path.parent != PurePosixPath('mods') or not re.fullmatch(r'fabric-api-[a-zA-Z0-9+.-]+\.jar', path.name):
            raise preview.PreviewError(f'Unexpected client API entry: {path}')
        arcana = client_zip.read(f'overrides/mods/{arcana_name}')
        if arcana != server_zip.read(f'mods/{arcana_name}'):
            raise preview.PreviewError('Client and server do not ship identical Arcana JARs')
        binary = server_zip.read(str(path))
        if hashlib.sha512(binary).hexdigest() != api['hashes']['sha512']:
            raise preview.PreviewError('Packaged Fabric API does not match the client dependency')
        for name, jar in ((arcana_name, arcana), (path.name, binary)):
            with (mods / name).open('xb') as stream:
                stream.write(jar)
    return [mods / arcana_name, mods / path.name]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, required=True)
    parser.add_argument('--client-sha256', type=preview.digest_arg, required=True)
    parser.add_argument('--server', type=Path, required=True)
    parser.add_argument('--server-sha256', type=preview.digest_arg, required=True)
    parser.add_argument('--runtime', type=Path, required=True, help='output of prepare_spell_runtime.mjs')
    parser.add_argument('--jdk', type=Path, required=True, help='Java 25 home')
    parser.add_argument('--spell-ids', help='comma-separated subset for re-recording')
    parser.add_argument('--timeout', type=int, default=600)
    args = parser.parse_args()
    if os.name != 'nt':
        parser.error('The hidden client requires a Windows graphics session.')
    try:
        for package, expected in ((args.client, args.client_sha256), (args.server, args.server_sha256)):
            if preview.sha256(package) != expected:
                raise preview.PreviewError(f'Package does not match the declared release checksum: {package}')
        runtime = args.runtime.resolve(strict=True)
        meta = json.loads((runtime / 'classpath.json').read_bytes())
        classpath = [preview.required(runtime / name, 'client library') for name in meta['files']]
        preview.JDK = (args.jdk / 'bin').resolve(strict=True)
        work = Path(tempfile.mkdtemp(prefix='take-', dir=runtime))
        print(f'Recording directory: {work}', flush=True)
        preview.QA = work / 'support'
        dlls = preview.QA / 'natives'
        dlls.mkdir(parents=True)
        for path in classpath:
            if not path.name.endswith('-natives-windows.jar'):
                continue
            with ZipFile(path) as archive:
                for member in archive.namelist():
                    if member.endswith('.dll'):
                        name = PurePosixPath(member).name
                        with (dlls / name).open('xb') as stream:
                            stream.write(archive.read(member))
        game, capture = work / 'game', work / 'capture'
        mods = game / 'mods'
        mods.mkdir(parents=True)
        capture.mkdir()
        releases = unpack_pair(args.client, args.server, preview.ARCANA_VERSION, mods)
        jar = preview.build_preview(work, mods, classpath, releases)
        jvm = ['-Darcana.preview.spells=true', '-XX:-UseSerialGC', '-XX:TieredStopAtLevel=1', '-Xmx3G']
        if args.spell_ids:
            jvm.append(f'-Darcana.preview.spellIds={args.spell_ids}')
        launch = preview.write_launch_args(work, game, capture, classpath, runtime / 'install/assets',
                                          meta['assetIndex'], False, extra_jvm=jvm)
        preview.launch_hidden(work, game, launch, jar, args.timeout)
        print(f'Completed spell capture: {capture}', flush=True)
    except (preview.PreviewError, OSError, ValueError, BadZipFile) as error:
        parser.exit(1, f'Arcana spell capture: {error}\n')


if __name__ == '__main__':
    main()
