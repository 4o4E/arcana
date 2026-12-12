"""Check the static Pages artifact offline, including project-relative URLs and copied bytes."""

import argparse
import hashlib
from html.parser import HTMLParser
import json
from pathlib import Path
import re
from urllib.parse import unquote, urlsplit
import zlib

ROOT = Path(__file__).resolve().parents[1]
STORY = ROOT / 'storybook'
SRC = ROOT / 'arcana-fabric/src'
ICONS = SRC / 'client/resources/assets/arcana_client/textures/gui/spells'
MEDIA = {'nature-1.11.0.mp4', 'imperio-gameplay-1.9.2.mp4', 'field-guide.png', 'hippogriff.png', 'niffler.png', 'dittany.png'}
SCENES = {'field-course', 'petrification-shatter', 'wheel-cast', 'duel-qte', 'duel-practice-qte', 'wall-block', 'levitation-depth'}


def require(ok, message):
    if not ok:
        raise ValueError(message)


class Catalog(HTMLParser):
    def __init__(self):
        super().__init__()
        self.ids = set()
        self.routes = {}
        self.links = set()
        self.assets = set()
        self.current = None

    def reference(self, value, embedded=True):
        url = urlsplit(value)
        if url.scheme or url.netloc:
            # Historical recordings are release links. Do not fetch arbitrary URLs from a PR.
            require(url.scheme == 'https' and url.netloc == 'github.com' and not url.query
                    and url.path.lower().startswith('/4o4e/arcana/'), f'Unexpected external URL: {value}')
            if embedded:
                require('/releases/download/' in url.path and url.path.endswith('.mp4'), value)
            return
        path = unquote(url.path)
        if path:
            require(not path.startswith('/') and '\\' not in path and '..' not in path.split('/'),
                    f'Not a Pages project-relative URL: {value}')
            self.assets.add(path.removeprefix('./'))
        else:
            require(url.fragment, f'Empty reference: {value}')
            self.links.add(unquote(url.fragment))

    def handle_starttag(self, tag, attrs):
        attr = dict(attrs)
        if 'id' in attr:
            key = attr['id']
            require(key and key not in self.ids, f'Empty or duplicate HTML id: {key}')
            self.ids.add(key)
        if 'data-route-section' in attr:
            self.current = attr['id']
            self.routes[self.current] = []
        if tag == 'img':
            require('alt' in attr and attr.get('src'), f'Missing image source or alt: {attr}')
        if tag == 'video':
            require('controls' in attr and attr.get('aria-label') and (attr.get('src') or attr.get('data-src')),
                    f'Unlabelled or inaccessible video: {attr}')
        for key in ('href', 'src', 'data-src', 'poster'):
            if key in attr:
                self.reference(attr[key], tag != 'a')

    def handle_data(self, data):
        if self.current:
            self.routes[self.current].append(data)

    def handle_endtag(self, tag):
        if tag in ('article', 'section'):
            self.current = None


def check_media(path):
    # Reject placeholders, Git LFS pointers, corrupt PNG chunks and truncated MP4 boxes.
    data = path.read_bytes()
    png = path.suffix == '.png'
    pos = 0
    if png:
        require(data.startswith(b'\x89PNG\r\n\x1a\n'), f'Not PNG: {path}')
        pos = 8
    kinds = []
    while pos < len(data):
        size = int.from_bytes(data[pos:pos + 4])
        kind = data[pos + 4:pos + 8]
        if png:
            size += 12
            crc = zlib.crc32(data[pos + 4:pos + size - 4])
            require(data[pos + size - 4:pos + size] == crc.to_bytes(4), f'Bad PNG checksum: {path}')
        elif size == 1:
            size = int.from_bytes(data[pos + 8:pos + 16])
        require(8 <= size <= len(data) - pos, f'Corrupt {kind!r} length in {path}')
        kinds.append(kind)
        pos += size
    if png:
        require(kinds and kinds[0] == b'IHDR' and b'IDAT' in kinds and kinds[-1] == b'IEND', path)
    else:
        require(kinds and kinds[0] == b'ftyp' and {b'moov', b'mdat'} <= set(kinds) and b'vide' in data, path)


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').digest()


def verify(out):
    spells = json.loads((SRC / 'main/resources/arcana/spells.json').read_bytes())['spells']
    entries = json.loads((STORY / 'nature.json').read_bytes())
    require(len(spells) == 44 and len(entries) == 60, 'Expected 44 spells and 60 species')
    files = {name: STORY / name for name in ('site.css', 'site.js')}
    files.update({f'icons/{sid}.png': ICONS / f'{sid}.png' for sid in spells})
    files.update({f'media/{name}': STORY / 'media' / name for name in MEDIA})

    actual = set()
    for path in out.rglob('*'):
        require(not path.is_symlink(), f'Pages must not contain symlinks: {path}')
        if not path.is_dir():
            require(path.is_file() and path.stat().st_size, f'Empty or invalid file: {path}')
            actual.add(path.relative_to(out).as_posix())
    expected = set(files) | {'index.html'}
    require(actual == expected, f'Missing or unexpected Pages files: {sorted(expected ^ actual)}')
    for name, source in files.items():
        require(digest(out / name) == digest(source), f'Copy differs from source: {name}')
        if source.suffix in ('.png', '.mp4'):
            check_media(source)

    page = Catalog()
    page.feed((out / 'index.html').read_text(encoding='utf-8'))
    page.close()
    css = (out / 'site.css').read_text(encoding='utf-8')
    for url in re.findall(r'''url\(\s*['"]?([^'"\s)]+)''', css):
        page.reference(url)
    require(page.assets == set(files), f'Broken or unreferenced assets: {sorted(page.assets ^ set(files))}')
    require(page.links <= page.ids, f'Broken fragment links: {sorted(page.links - page.ids)}')
    routes = SCENES | {'home', 'spells', 'spell-basic', 'scenes', 'changes', 'nature', 'animals', 'plants',
                       'lessons', 'imperio'} | {f'spell-{sid}' for sid in spells}
    routes.update('nature-' + entry['id'] for entry in entries)
    missing = routes - (page.routes.keys() & page.links)
    require(not missing, f'Missing or unreachable catalog pages: {sorted(missing)}')
    for entry in entries:
        route = 'nature-' + entry['id']
        if 'ability' in entry:
            require(entry['ability'] in page.routes[route], f'{route} is missing possession controls')
        for field in ('name', 'obtain', 'action', 'observe'):
            require(entry[field] in page.routes[route], f'{route} is missing {field}')
    for route in ('imperio', 'spell-imperio'):
        require(any('魂魄出窍' in label for label in page.routes[route]), f'Incorrect title for {route}')
    print(f'Pages OK: {len(routes)} linked routes, {len(files)} verified assets.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, help='Directory produced by storybook/site.py')
    verify(parser.parse_args().output)
