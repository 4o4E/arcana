"""Render real Fabric recordings from stable release media URLs."""

import argparse
from html import escape
import json
from pathlib import Path
import re
from shutil import copyfile
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent
SPELL_CATALOG = ROOT.parent / 'arcana-fabric/src/main/resources/arcana/spells.json'
VIEWS = (('first-person', '第一人称'), ('third-person', '第三人称'))
DELIVERY = {'BOLT': '飞弹', 'AIM': '瞄准', 'SELF': '自身'}
THIRD_PERSON = {'observer': '同局机位实录', 'replay': 'Replay 导出'}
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


def render_views(take, third_person):
    views = ['<div class="take-views">']
    for view, title in VIEWS:
        media = take[view]
        caption = title if view == 'first-person' else f'{title} · {third_person}'
        preview, video = media_url(media['preview']), media_url(media['mp4'])
        views.append(f'<figure data-view="{view}"><figcaption>{caption}</figcaption>'
                     f'<img class="take-preview" src="{preview}" alt="{title}施放实录" loading="lazy" width="480" height="270">'
                     f'<details><summary>播放视频</summary><video controls preload="none" src="{video}"></video>'
                     f'<a href="{video}">打开 MP4</a></details></figure>')
    return ''.join(views) + '</div>'


def version_column(release, i):
    version = release['version']
    return f'data-version="{version}"' + (' hidden' if i >= 2 else '')


def table(id, label, row_title, rows, releases):
    columns = [f'<th scope="col">{row_title}</th>']
    for i, release in enumerate(releases):
        label_text = release['version'] + (' · 里程碑' if release['milestone'] else '')
        columns.append(f'<th scope="col" class="version" {version_column(release, i)}>Fabric {label_text}</th>')
    return (f'<div class="table-wrap" tabindex="0" role="region" aria-label="{label}"><table id="{id}">'
            '<thead><tr>' + ''.join(columns) + '</tr></thead><tbody>' + ''.join(rows) + '</tbody></table></div>')


def render_scene_row(scene, releases):
    sid = scene['id']
    steps = ''.join(f'<p><strong>{title}：</strong>{escape(scene[key])}</p>' for key, title in
                    (('setup', '准备'), ('actions', '玩家操作'), ('expected', '预期结算')))
    row = [f'<tr id="{sid}"><th scope="row">{escape(scene["title"])}'
           f'<details><summary>复现步骤</summary>{steps}</details></th>']
    for i, release in enumerate(releases):
        take = release['scenes'].get(sid)
        row.append(f'<td class="version" {version_column(release, i)}>')
        if take is None:
            row.append('<p class="missing">该版本未发布此场景的录像。</p>')
        else:
            revision = take['revision']
            if type(revision) is not int or revision < 1 or take['thirdPerson'] not in THIRD_PERSON:
                raise ValueError(f'{release["version"]}/{sid}: invalid revision or third-person method')
            hint = '' if revision == scene['revision'] else ' · 与当前场景版本不同'
            row.append(f'<p>{escape(take["result"])}</p>'
                       f'<small><code>{release["commit"][:12]}</code> · 场景 r{revision}{hint}</small>')
            row.append(render_views(take, THIRD_PERSON[take['thirdPerson']]))
        row.append('</td>')
    return ''.join(row) + '</tr>'


def spell_views(release, key):
    root = release['spellAssets']
    if not root.endswith('/'):
        raise ValueError('Spell assets must end in a directory slash')
    return {view: {'preview': f'{root}spell-{key}-{view}.webp', 'mp4': f'{root}spell-{key}-{view}.mp4'}
            for view, _ in VIEWS}


def spell_row(sid, spell, releases):
    name, delivery = spell['name'], DELIVERY[spell['delivery']]
    row = [f'<tr id="spell-{sid}"><th scope="row">{escape(name)}<br><code>{sid}</code><br><small>{delivery}</small></th>']
    for i, release in enumerate(releases):
        note = release.get('spells', {}).get(sid)
        row.append(f'<td class="version" {version_column(release, i)}>')
        if note is None:
            row.append('<p class="missing">该版本未发布此法术的录像。</p>')
        else:
            row.append(f'<p>{escape(note)}</p>{render_views(spell_views(release, sid), THIRD_PERSON["observer"])}')
        row.append('</td>')
    return ''.join(row) + '</tr>'


def render_changes(releases):
    entries = []
    for i, release in enumerate(releases):
        changes = release.get('changes', [])
        if not changes:
            continue
        comparison = ''
        if i + 1 < len(releases):
            before, after = releases[i + 1]['commit'], release['commit']
            comparison = (f'<p><a href="https://github.com/4o4E/arcana/compare/{before}...{after}">'
                          '查看源码差异</a></p>')
        items = ''.join(f'<li>{escape(change)}</li>' for change in changes)
        entries.append(f'<h3>Fabric {release["version"]}</h3><ul>{items}</ul>{comparison}')
    return '<section id="changes"><h2>版本变化</h2>' + ''.join(entries) + '</section>' if entries else ''


def build(out, catalog):
    scenes = json.loads((ROOT / 'scenes.json').read_bytes())
    current = json.loads(SPELL_CATALOG.read_bytes())
    spells = {'basic': current['basic'], **current['spells']}
    scene_ids = {s['id'] for s in scenes}
    if len(scene_ids) != len(scenes) or not all(re.fullmatch('[a-z0-9]+(?:-[a-z0-9]+)*', sid) for sid in scene_ids):
        raise ValueError('Invalid or duplicate scene ID')
    releases = list(retained_versions(json.loads(catalog.read_bytes())))
    filmed_spells = set()
    for release in releases:
        takes = release['scenes']
        footage = release.get('spells', {})
        changes = release.get('changes', [])
        if not isinstance(changes, list) or not all(isinstance(note, str) and note.strip() for note in changes):
            raise ValueError(f'{release["version"]}: invalid release changes')
        if not (takes or footage or changes) or not takes.keys() <= scene_ids or not footage.keys() <= spells.keys():
            raise ValueError(f'{release["version"]}: no release content or unknown scene or spell ID')
        filmed_spells.update(footage)

    changes_html = render_changes(releases)
    changes_link = '<a href="#changes">版本变化</a> · ' if changes_html else ''
    controls = ''.join(f'<label><input type="checkbox" value="{r["version"]}"{" checked" if i < 2 else ""}>{r["version"]}</label>'
                       for i, r in enumerate(releases))
    scenes_html = table('scene-table', '关键场景实录', '场景',
                        (render_scene_row(s, releases) for s in scenes), releases)
    spells_html = table('spell-table', '法术施放实录', '法术',
                        (spell_row(sid, s, releases) for sid, s in spells.items()), releases)
    out.mkdir(parents=True, exist_ok=True)
    copyfile(ROOT / 'site.css', out / 'site.css')
    (out / 'index.html').write_text(f'''<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Arcana 玩法实录</title><link rel="stylesheet" href="site.css"></head>
<body><main><h1>Arcana 玩法实录</h1>
<nav>{changes_link}<a href="#spells">法术使用视频</a> · <a href="#scenes">关键场景</a> ·
<a href="https://github.com/4o4E/arcana/releases/latest">下载客户端与服务端</a></nav>
<p>只对比 Fabric 发行版。第一人称和第三人称直接并排预览，展开“播放视频”可看完整动作。</p>
{changes_html}
<fieldset id="versions"><legend>显示 Fabric 版本</legend>{controls or '暂无发行录像。'}</fieldset>
<section id="spells"><h2>法术使用视频</h2>
<p>已发布 {len(filmed_spells)} / {len(spells)} 项（含普通攻击）。每项说明录像实际展示的行为。</p>
<p><label>筛选法术 <input id="spell-filter" type="search" placeholder="名称或技能 ID"></label></p>
{spells_html}</section>
<section id="scenes"><h2>关键场景</h2>{scenes_html}</section>
</main><script>
for (const input of document.querySelectorAll('#versions input')) {{
  input.addEventListener('change', () => {{
    for (const cell of document.querySelectorAll(`[data-version="${{input.value}}"]`)) cell.hidden = !input.checked;
  }});
}}
const filter = document.querySelector('#spell-filter');
const spellRows = document.querySelectorAll('#spell-table tbody tr');
filter.addEventListener('input', () => {{
  const query = filter.value.trim().toLowerCase();
  for (const row of spellRows) row.hidden = !row.cells[0].textContent.toLowerCase().includes(query);
}});
</script></body></html>
''', encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', dest='out', required=True, type=Path, help='use a fresh directory for each export')
    parser.add_argument('--catalog', type=Path, default=ROOT / 'catalog.json')
    build(**vars(parser.parse_args()))
