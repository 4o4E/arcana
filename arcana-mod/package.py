"""Build the client and dedicated-server distributions from the same Arcana Jar and pack manifest."""

import argparse
from hashlib import sha1, sha512
import json
from pathlib import Path, PurePosixPath
from urllib.request import urlopen
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parent
MODPACK = ROOT.parent / 'modpack'
NATIVE = MODPACK / 'native'


def fetch(url, name, expected, digest):
    cache = MODPACK / 'build' / 'cache'
    target = cache / name
    if target.is_file() and digest(target.read_bytes()).hexdigest() == expected:
        return target
    if not url.startswith('https://'):
        raise ValueError(f'Expected HTTPS download for {name}')
    with urlopen(url, timeout=45) as response:
        data = response.read()
    if digest(data).hexdigest() != expected:
        raise ValueError(f'Download does not match the manifest: {name}')
    cache.mkdir(parents=True, exist_ok=True)
    target.write_bytes(data)
    return target


def build(out):
    pack = json.loads((NATIVE / 'pack.json').read_bytes())
    version, neo = pack['version'], pack['neoforge']
    jar = ROOT / 'build' / 'libs' / f'arcana-{version}.jar'
    if not jar.is_file():
        raise FileNotFoundError(f'Build {jar.name} before packaging')
    installer = f'neoforge-{neo}-installer.jar'
    installer_jar = fetch(f'https://maven.neoforged.net/releases/net/neoforged/neoforge/{neo}/{installer}',
                          installer, pack['installerSha1'], sha1)
    client_mods = []
    server_mods = []
    seen = {f'mods/{jar.name}'}
    for entry in pack['files']:
        path, env = entry['path'], entry['env']
        name = PurePosixPath(path).name
        if not name.endswith('.jar') or path != f'mods/{name}' or '\\' in name or path in seen:
            raise ValueError(f'Invalid or duplicate mod path: {path}')
        if set(env) != {'client', 'server'} or any(v not in {'required', 'unsupported'} for v in env.values()) or 'required' not in env.values():
            raise ValueError(f'Specify at least one required side for {name}')
        seen.add(path)
        if env['client'] == 'required':
            client_mods.append({key: entry[key] for key in ('path', 'hashes', 'env', 'downloads', 'fileSize')})
        if env['server'] == 'required':
            server_mods.append((path, fetch(entry['downloads'][0], name, entry['hashes']['sha512'], sha512)))
    index = dict(formatVersion=1, game='minecraft', versionId=version, name=pack['name'], files=client_mods,
                 dependencies=dict(minecraft=pack['minecraft'], neoforge=neo))
    base = f'Arcana-Native-{version}'
    out.mkdir(parents=True, exist_ok=True)
    client = out / f'{base}.mrpack'
    server = out / f'{base}-server.zip'
    with ZipFile(client, 'w', ZIP_DEFLATED) as archive:
        archive.writestr('modrinth.index.json', json.dumps(index))
        archive.write(jar, f'overrides/mods/{jar.name}')
    with ZipFile(server, 'w', ZIP_DEFLATED) as archive:
        archive.write(jar, f'mods/{jar.name}')
        archive.write(installer_jar, installer)
        for path, source in server_mods:
            archive.write(source, path)
        archive.writestr('install.cmd', f'@echo off\r\ncd /d "%~dp0"\r\njava -jar "{installer}" --installServer\r\n')
        archive.writestr('install.sh', f'#!/bin/sh\nset -eu\ncd "$(dirname "$0")"\nexec java -jar {installer} --installServer\n')
        archive.write(NATIVE / 'server.properties', 'server.properties')
        archive.writestr('开服说明.txt', f'需要 Java {pack["java"]}。先用 install.cmd 或 sh install.sh 安装，再用生成的 run.bat 或 sh run.sh 启动。阅读并确认 Minecraft EULA 后重启。默认只监听本机；公网开放前自行配置白名单与监听地址。客户端用 HMCL 导入同版本 mrpack。\n')
    print(client, server, sep='\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=MODPACK / 'dist')
    build(parser.parse_args().output)
