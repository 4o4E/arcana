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
    return (f'<div class="table-wrap" tabindex="0" role="region" aria-label="{label}" hidden><table id="{id}">'
            '<thead><tr>' + ''.join(columns) + '</tr></thead><tbody>' + ''.join(rows) + '</tbody></table></div>')


def render_scene_row(scene, releases):
    sid = scene['id']
    steps = ''.join(f'<p><strong>{title}：</strong>{escape(scene[key])}</p>' for key, title in
                    (('setup', '准备'), ('actions', '玩家操作'), ('expected', '预期结算')))
    row = [f'<tr id="{sid}" data-title="{escape(scene["title"], quote=True)}" hidden><th scope="row">{escape(scene["title"])}'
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
    row = [f'<tr id="spell-{sid}" data-title="{escape(name, quote=True)}" hidden><th scope="row">'
           f'{escape(name)}<br><code>{sid}</code><br><small>{delivery}</small></th>']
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
    return (('<section id="changes" data-route-section="版本变化" hidden><h2>版本变化</h2>'
             + ''.join(entries) + '</section>') if entries else '')


def entry_list(entries):
    links = []
    for route, title in entries:
        search_text = escape(f'{title} {route}'.lower(), quote=True)
        links.append(f'<li data-index><a href="#{route}" data-search="{search_text}">{escape(title)}</a></li>')
    return '<ul class="entry-list">' + ''.join(links) + '</ul>'


def group(name, entries):
    return f'<details><summary>{name} <small>{len(entries)}</small></summary>{entry_list(entries)}</details>'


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
    changes_link = entry_list([('changes', '版本变化')]) if changes_html else ''
    controls = ''.join(f'<label><input type="checkbox" value="{r["version"]}"{" checked" if i < 2 else ""}>{r["version"]}</label>'
                       for i, r in enumerate(releases))
    scenes_html = table('scene-table', '关键场景实录', '场景',
                        (render_scene_row(s, releases) for s in scenes), releases)
    spells_html = table('spell-table', '法术施放实录', '法术',
                        (spell_row(sid, s, releases) for sid, s in spells.items()), releases)
    spell_groups = [(name, [(f'spell-{sid}', info['name']) for sid, info in spells.items()
                            if info['delivery'] == delivery]) for delivery, name in DELIVERY.items()]
    scene_entries = [(scene['id'], scene['title']) for scene in scenes]
    spell_navigation = ''.join(group(name, entries) for name, entries in spell_groups)
    scene_navigation = entry_list(scene_entries)
    published_count = f'已发布 {len(filmed_spells)} / {len(spells)} 项（含普通攻击）'
    out.mkdir(parents=True, exist_ok=True)
    copyfile(ROOT / 'site.css', out / 'site.css')
    copyfile(ROOT / 'site.js', out / 'site.js')
    (out / 'index.html').write_text(f'''<!doctype html>
<html lang="zh-CN" data-bs-theme="dark"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Arcana 玩法实录</title>
<link rel="stylesheet" href="https://cdn.jsdelivr.net/npm/bootstrap@5.3.8/dist/css/bootstrap.min.css"
 integrity="sha384-sRIl4kxILFvY47J16cr9ZwB07vP4J8+LH7qKQnuqkuIAvNWLzeN8tE5YBujZqJLB" crossorigin="anonymous">
<link rel="stylesheet" href="site.css"><script src="site.js" defer></script></head>
<body><div class="workspace">
<aside class="sidebar">
  <div class="brand"><a href="#spells">Arcana <small>玩法实录</small></a>
    <button type="button" id="menu-toggle" class="btn btn-sm btn-outline-light" aria-controls="catalog-nav" aria-expanded="false">目录</button>
  </div>
  <nav id="catalog-nav" aria-label="实录目录">
    <label for="catalog-filter" class="visually-hidden">搜索法术或场景</label>
    <input id="catalog-filter" class="form-control form-control-sm" type="search" placeholder="搜索名称或 ID">
    <p id="no-matches" role="status" hidden>没有找到匹配的录像。</p>
    <details open><summary>法术 <small>{len(spells)}</small></summary>
      <a class="overview-link" href="#spells">法术总览</a>{spell_navigation}
    </details>
    <details><summary>关键场景 <small>{len(scenes)}</small></summary>
      <a class="overview-link" href="#scenes">场景总览</a>{scene_navigation}
    </details>
    {changes_link}
    <a class="download btn btn-sm btn-outline-light" href="https://github.com/4o4E/arcana/releases/latest">下载客户端与服务端</a>
  </nav>
</aside>
<main id="content">
  <details class="versions-panel" hidden><summary>对比 Fabric 版本</summary>
    <fieldset id="versions"><legend>显示版本</legend>{controls or '暂无发行录像。'}</fieldset>
  </details>
  <section id="spells" data-route-section="法术使用视频" hidden>
    <h2>法术使用视频</h2><div data-overview>
      <p>{published_count}。选定法术后，直接并排查看第一、第三人称。</p>
      <div class="index-groups">{spell_navigation}</div>
    </div>{spells_html}
  </section>
  <section id="scenes" data-route-section="关键场景" hidden>
    <h2>关键场景</h2><div data-overview>{scene_navigation}</div>{scenes_html}
  </section>
  {changes_html}
</main></div></body></html>
''', encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', dest='out', required=True, type=Path, help='use a fresh directory for each export')
    parser.add_argument('--catalog', type=Path, default=ROOT / 'catalog.json')
    build(**vars(parser.parse_args()))
