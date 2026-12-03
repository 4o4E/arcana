"""Render the scene catalog from approved, stable media URLs."""

import argparse
from html import escape
import json
from pathlib import Path
import re
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent
VIEWS = (('first-person', '第一人称'), ('third-person', '第三人称'))
KEEP_RECENT = 3


def retained_versions(versions):
    by_version = {}
    for release in versions:
        version = release['version']
        if not re.fullmatch(r'(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}', version) or version in by_version:
            raise ValueError(f'Invalid or duplicate version: {version}')
        by_version[version] = release
        if not re.fullmatch('[0-9a-f]{40}', release['commit']) or type(release['milestone']) is not bool:
            raise ValueError(f'Missing commit or milestone flag for {version}')
    ordinary = 0
    for version in sorted(by_version, key=lambda v: tuple(map(int, v.split('.'))), reverse=True):
        release = by_version[version]
        if release['milestone']:
            yield release
        elif ordinary < KEEP_RECENT:
            ordinary += 1
            yield release


def media_url(value):
    url = urlsplit(value)
    host = url.hostname or ''
    if (url.scheme != 'https' or not host or url.username or url.query or url.fragment
            or host in {'api.github.com', 'actions.githubusercontent.com'}
            or host.endswith('.actions.githubusercontent.com')
            or host in {'github.com', 'www.github.com'} and any(part in url.path for part in ('/actions/', '/suites/'))):
        raise ValueError('Use a stable public HTTPS media URL, not a signed or Actions URL')
    return escape(value, quote=True)


def render_scene(scene, takes):
    if not takes:
        return '<p>未发布录像</p>'
    controls = ['<div><strong>对比版本：</strong>']
    cards = ['<div class="pair">']
    for index, (release, take) in enumerate(takes):
        version = release['version']
        label = version + (' · 里程碑' if release['milestone'] else '')
        checked = ' checked' if index < 2 else ''
        hidden = '' if checked else ' hidden'
        controls.append(f'<label><input type="checkbox" value="{version}"{checked}>{label}</label>')
        cards.append(f'<section data-version="{version}"{hidden}><h3>{label}</h3>')
        comparable = take['revision'] == scene['revision']
        revision = take['revision']
        if type(revision) is not int or revision < 1 or take['thirdPerson'] not in {'observer', 'replay'}:
            raise ValueError(f'{version}/{scene["id"]}: invalid revision or third-person method')
        hint = '' if comparable else ' · 与当前场景版本不同'
        cards.append(f'<p><code>{release["commit"][:12]}</code> · 场景 r{revision}{hint}</p><p>{escape(take["result"])}</p>')
        for view, title in VIEWS:
            media = take[view]
            if view == 'third-person':
                title += ' · ' + {'observer': '同局机位实录', 'replay': 'Replay 导出'}[take['thirdPerson']]
            preview, video = media_url(media['preview']), media_url(media['mp4'])
            cards.append(f'<figure data-view="{view}"><figcaption>{title}</figcaption><img src="{preview}" alt="{title}动图" loading="lazy"><details><summary>完整视频</summary><video controls preload="none" src="{video}"></video></details></figure>')
        cards.append('</section>')
    return ''.join(controls) + '</div>' + ''.join(cards) + '</div>'


def build(out, catalog):
    scenes = json.loads((ROOT / 'scenes.json').read_bytes())
    ids = {s['id'] for s in scenes}
    if len(ids) != len(scenes) or not all(re.fullmatch('[a-z0-9]+(?:-[a-z0-9]+)*', scene) for scene in ids):
        raise ValueError('Invalid or duplicate scene ID')
    takes = {scene: [] for scene in ids}
    for release in retained_versions(json.loads(catalog.read_bytes())):
        recordings = release['scenes']
        if not recordings or not recordings.keys() <= ids:
            raise ValueError(f'{release["version"]}: empty recording set or unknown scene ID')
        for scene, take in recordings.items():
            takes[scene].append((release, take))
    out.mkdir(parents=True, exist_ok=True)
    pages = [
        '<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">',
        '<title>Arcana 场景故事书</title><style>body{font:16px/1.6 system-ui,sans-serif;max-width:72rem;margin:auto;padding:1rem;background:#121319;color:#eee}a{color:#b7cfff}article{padding:1rem;margin:1rem 0;background:#20222c;border-radius:.65rem}h2,h3{margin:.25rem 0}.pair{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,18rem),1fr));gap:1rem}figure{margin:0 0 1rem}label{margin-right:1rem}img,video{max-width:100%;display:block}summary{cursor:pointer}main[data-perspective="first-person"] figure[data-view="third-person"],main[data-perspective="third-person"] figure[data-view="first-person"]{display:none}</style>',
        '<main data-perspective="first-person"><h1>Arcana 场景故事书</h1><p><a href="https://github.com/4o4E/arcana/releases/latest">下载最新客户端与服务端</a> · <a href="https://github.com/4o4E/arcana/releases">所有发布版本</a></p><p>每张卡可对比任意已保留版本。未发布录像不代表通过实机验收。</p><label>查看视角 <select id="perspective"><option value="first-person">第一人称</option><option value="third-person">第三人称</option></select></label><nav><ul>',
    ]
    pages.extend(f'<li><a href="#{s["id"]}">{escape(s["title"])}</a></li>' for s in scenes)
    pages.append('</ul></nav>')
    for scene in scenes:
        pages.append(f'<article id="{scene["id"]}"><h2>{escape(scene["title"])}</h2>')
        for key, title in (('setup', '准备'), ('actions', '玩家动作'), ('expected', '预期')):
            pages.append(f'<p><strong>{title}：</strong>{escape(scene[key])}</p>')
        pages.append(render_scene(scene, takes[scene['id']]))
        pages.append('</article>')
    pages.append('''</main><script>
document.querySelector('#perspective').addEventListener('change', (event) => {
  document.querySelector('main').dataset.perspective = event.target.value;
});
for (const article of document.querySelectorAll('article')) {
  const cards = new Map(Array.from(article.querySelectorAll('[data-version]'), card => [card.dataset.version, card]));
  for (const checkbox of article.querySelectorAll('input[type=checkbox]')) {
    checkbox.addEventListener('change', () => { cards.get(checkbox.value).hidden = !checkbox.checked; });
  }
}
</script></html>''')
    (out / 'index.html').write_text('\n'.join(pages), encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', dest='out', required=True, type=Path, help='use a fresh directory for each export')
    parser.add_argument('--catalog', type=Path, default=ROOT / 'catalog.json')
    build(**vars(parser.parse_args()))
