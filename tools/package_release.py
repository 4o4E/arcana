"""Export a Modrinth client pack and a dedicated Fabric server ZIP."""

import argparse
import hashlib
import json
from pathlib import Path
from string import Template
from urllib.request import urlopen
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile, ZipInfo

TOOLS = Path(__file__).resolve().parent
PROJECT = TOOLS.parent / 'arcana-fabric'
SERVER = TOOLS / 'server-dist'


def download(url, hashes):
    with urlopen(url, timeout=60) as response:
        data = response.read()
    for algorithm, expected in hashes.items():
        if hashlib.new(algorithm, data).hexdigest() != expected:
            raise ValueError(f'{algorithm} mismatch for {url}')
    return data


def package(out):
    properties = dict(line.split('=', 1) for line in (PROJECT / 'gradle.properties').read_text().splitlines() if '=' in line)
    version = properties['version']
    config = json.loads((TOOLS / 'release-dependencies.json').read_bytes())
    minecraft, loader = config['minecraft'], config['fabric-loader']
    api = config['fabric-api'].copy()
    api_version = api.pop('version')
    if (minecraft, loader, api_version) != tuple(properties[key] for key in ('minecraft_version', 'loader_version', 'fabric_api_version')):
        raise ValueError('Release dependency pins do not match gradle.properties')
    arcana = PROJECT / 'build' / 'libs' / f'arcana-{version}.jar'
    with ZipFile(arcana) as mod:
        metadata = json.loads(mod.read('fabric.mod.json'))
        if (metadata['id'], metadata['version'], metadata['depends']['minecraft']) != ('arcana', version, minecraft):
            raise ValueError('Built Arcana Jar metadata does not match the release')

    api_data = download(api['downloads'][0], api['hashes'])
    if len(api_data) != api['fileSize']:
        raise ValueError('Fabric API download size does not match the client manifest')
    launcher = config['server-launcher']
    launcher_data = download(f'https://meta.fabricmc.net/v2/versions/loader/{minecraft}/{loader}/{launcher["installer"]}/server/jar',
                             {'sha256': launcher['sha256']})
    index = dict(formatVersion=1, game='minecraft', versionId=version, name='Arcana', files=[api],
                 dependencies={'minecraft': minecraft, 'fabric-loader': loader})
    readme = Template((SERVER / 'README.md').read_text(encoding='utf-8')).substitute(
        version=version, minecraft=minecraft, loader=loader, api=api_version)

    out.mkdir(parents=True, exist_ok=True)
    client, server = out / f'arcana-client-{version}.mrpack', out / f'arcana-server-{version}.zip'
    with ZipFile(client, 'w', ZIP_DEFLATED) as archive:
        archive.writestr('modrinth.index.json', json.dumps(index))
        archive.write(arcana, f'overrides/mods/{arcana.name}', ZIP_STORED)
    with ZipFile(server, 'w', ZIP_DEFLATED) as archive:
        archive.writestr('fabric-server-launch.jar', launcher_data, ZIP_STORED)
        archive.writestr(api['path'], api_data, ZIP_STORED)
        archive.write(arcana, f'mods/{arcana.name}', ZIP_STORED)
        archive.writestr('README.md', readme)
        archive.writestr('server.properties', (SERVER / 'server.properties').read_text(encoding='utf-8'))
        archive.writestr('start.bat', (SERVER / 'start.bat').read_text(encoding='utf-8').replace('\n', '\r\n'))
        start = ZipInfo('start.sh')
        start.create_system = 3
        start.external_attr = 0o100755 << 16
        archive.writestr(start, (SERVER / 'start.sh').read_text(encoding='utf-8'))
    print(client, server, sep='\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=PROJECT / 'build' / 'release')
    package(parser.parse_args().output)
