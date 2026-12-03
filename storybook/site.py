"""Render the scene catalog from approved, stable media URLs."""

import argparse
from html import escape
import json
from pathlib import Path
import re
from shutil import copyfile
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parent
SPELL_CATALOG = REPO / 'arcana-fabric/src/main/resources/arcana/spells.json'
FABRIC_ICONS = REPO / 'arcana-fabric/src/client/resources/assets/arcana_client/textures/gui/spells'
PAPER_ICONS = ROOT / 'paper-icons'
DELIVERY = {'BOLT': '飞弹', 'AIM': '瞄准', 'SELF': '自身'}
THIRD_PERSON = {'observer': '同局机位实录', 'replay': 'Replay 导出'}
VIEWS = (('first-person', '第一人称'), ('third-person', '第三人称'))
KEEP_RECENT = 3
FABRIC_DETAILS = {
    'basic': '持杖左键打出四连；第四击在两种收招动作中随机选择。相向普攻可互相抵消，不触发法术对波。',
    'avada_kedavra': '低于 20 级时，通常对普通生物造成致命伤害，对玩家和首领按普通伤害处理；20 级尝试造成致命伤害，仍要通过命中及伤害判定。',
    'rictusempra': '命中后施加反胃和迟缓，不会让目标完全无法移动。',
    'expelliarmus': '击退并暂时封锁施法；14 级起可击落主手物品，主手空时尝试击落副手。',
    'expecto_patronum': '召唤狼形守护神并获得吸收护盾。每 2 秒向前方发出冲击波，命中造成伤害和击退。未移植自选外形。',
    'accio': '拉回可见的己方或无主掉落物，不直接放进背包。12 级起可额外拉最多 2 只符合条件的怪物，18 级起最多 4 只。',
    'wingardium_leviosa': '锁定视线内可操控的掉落物、生物或通过 PvP 判定的玩家；按住右键按准星拖动，滚轮调距，松手下落。',
    'avifors': '目标暂时呈现鹦鹉外形，不获得鹦鹉能力。',
    'draconifors': '目标暂时呈现幻翼外形，不改变原实体能力。',
    'ducklifors': '目标暂时呈现鸡的外形，不改变原实体能力。',
    'cistem_aperio': '瞄准并远程打开通过交互判定的箱子；可打开上锁的箱子，但不会解除箱锁。双箱两侧均须通过判定。',
}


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


def render_views(take, third_person=None):
    views = ['<div class="take-views">']
    for view, title in VIEWS:
        media = take[view] if third_person is not None else take.get(view)
        if media is None:
            views.append(f'<figure data-view="{view}"><figcaption>{title}</figcaption>'
                         '<p class="missing">未发布录像</p></figure>')
            continue
        caption = title if view == 'first-person' or third_person is None else f'{title} · {third_person}'
        preview, video = media_url(media['preview']), media_url(media['mp4'])
        views.append(f'<figure data-view="{view}"><figcaption>{caption}</figcaption>'
                     f'<img class="take-preview" src="{preview}" alt="{title}实录动图" loading="lazy" width="480" height="270">'
                     f'<details><summary>播放视频</summary><video controls preload="none" src="{video}"></video>'
                     f'<a href="{video}">打开 MP4</a></details></figure>')
    return ''.join(views) + '</div>'


def render_scene_row(scene, releases):
    sid = scene['id']
    paper = scene['paper']
    steps = ''.join(f'<p><strong>{title}：</strong>{escape(scene[key])}</p>' for key, title in
                    (('setup', '准备'), ('actions', '玩家操作'), ('expected', '预期结算')))
    row = [f'<tr id="{sid}"><th scope="row">{escape(scene["title"])}'
           f'<details><summary>Fabric 复现步骤</summary>{steps}</details></th>'
           f'<td class="version"><p>{escape(paper["logic"])}</p>{render_views(paper)}</td>']
    for i, release in enumerate(releases):
        version = release['version']
        hidden = ' hidden' if i >= 2 else ''
        take = release['scenes'].get(sid)
        row.append(f'<td class="version" data-version="{version}"{hidden}>')
        if take is None:
            row.append(f'<p><strong>预期：</strong>{escape(scene["expected"])}</p>{render_views({})}')
        else:
            revision = take['revision']
            if type(revision) is not int or revision < 1 or take['thirdPerson'] not in THIRD_PERSON:
                raise ValueError(f'{version}/{sid}: invalid revision or third-person method')
            hint = '' if revision == scene['revision'] else ' · 与当前场景版本不同'
            row.append(f'<p><strong>实录：</strong>{escape(take["result"])}</p>'
                       f'<small><code>{release["commit"][:12]}</code> · 场景 r{revision}{hint}</small>')
            row.append(render_views(take, THIRD_PERSON[take['thirdPerson']]))
        row.append('</td>')
    return ''.join(row) + '</tr>'


def render_comparison(scenes, releases):
    controls = ['<fieldset><legend>显示 Fabric 版本</legend>']
    headers = ['<th scope="col">场景</th><th scope="col" class="version">迁移前 · Paper 0.3.13</th>']
    for i, release in enumerate(releases):
        version = release['version']
        label = version + (' · 里程碑' if release['milestone'] else '')
        checked, hidden = (' checked', '') if i < 2 else ('', ' hidden')
        controls.append(f'<label><input type="checkbox" value="{version}"{checked}>{label}</label>')
        headers.append(f'<th scope="col" class="version" data-version="{version}"{hidden}>迁移后 · Fabric {label}</th>')
    if not releases:
        controls.append('<p>暂无 Fabric 版本实录。</p>')
    rows = ''.join(render_scene_row(scene, releases) for scene in scenes)
    return (''.join(controls) + '</fieldset><div class="table-wrap" tabindex="0" role="region" aria-label="实录版本对照表">'
            '<table id="scene-table"><thead><tr>' + ''.join(headers) + '</tr></thead><tbody>' + rows + '</tbody></table></div>')


def read_paper_spells(path):
    _, heading, content = path.read_text(encoding='utf-8').partition('## 3. 法术逐项清单\n')
    if not heading:
        raise ValueError('Missing Paper spell table in BEHAVIOR.md')
    table = content.split('\n### ', 1)[0]
    pattern = re.compile(r'^\| ([^`|]+) `([a-z0-9_]+)` \| ([^|]+) \| ([^|]+) \|$', re.MULTILINE)
    spells = {}
    for name, sid, delivery, description in pattern.findall(table):
        if sid in spells:
            raise ValueError(f'Duplicate Paper spell: {sid}')
        spells[sid] = (name, delivery, description)
    return spells


def render_spells(out, scenes, releases):
    paper = read_paper_spells(REPO / 'BEHAVIOR.md')
    current = json.loads(SPELL_CATALOG.read_bytes())
    fabric = {'basic': current['basic'], **current['spells']}
    if set(paper) != {'basic', *(icon.stem for icon in PAPER_ICONS.glob('*.png'))}:
        raise ValueError('Paper spell rows must match the original spell icons, plus basic attack')
    if set(current['spells']) != {icon.stem for icon in FABRIC_ICONS.glob('*.png')}:
        raise ValueError('Fabric spell IDs must match the spellbook icons')
    evidence = {}
    recorded = {sid for release in releases for sid in release['scenes']}
    for scene in scenes:
        for sid in scene.get('spells', []):
            if sid not in paper and sid not in fabric:
                raise ValueError(f'{scene["id"]}: unknown spell {sid}')
            if scene['id'] in recorded or any(view in scene['paper'] for view, _ in VIEWS):
                evidence.setdefault(sid, []).append(scene)
    rows = []
    for sid in dict.fromkeys((*paper, *fabric)):
        name = paper[sid][0] if sid in paper else fabric[sid]['name']
        rows.append(f'<tr id="spell-{sid}"><th scope="row">{escape(name)}<br><code>{sid}</code></th>')
        after = fabric.get(sid)
        before = paper.get(sid)
        if before is None:
            rows.append('<td class="missing">旧插件未收录</td>')
        else:
            _, delivery, description = before
            rows.append(spell_cell(out, PAPER_ICONS, 'paper', sid, delivery, description))
        if after is None:
            rows.append('<td class="missing">当前 Fabric 未收录</td>')
        else:
            delivery = DELIVERY[after['delivery']]
            description = FABRIC_DETAILS.get(sid, after['description'])
            rows.append(spell_cell(out, FABRIC_ICONS, 'fabric', sid, delivery, description))
        links = ' · '.join(f'<a href="#{scene["id"]}">{escape(scene["title"])}</a>' for scene in evidence.get(sid, []))
        rows.append(f'<td>{links or "<span class=missing>未发布相关实录</span>"}</td></tr>')
    count = len(paper) - 1
    return (f'<p>旧插件全部 {count} 项法术，另列普攻。图标是两版界面资源，不是施法录像；Fabric 说明来自当前主线。</p>'
            '<p><label>筛选法术 <input id="spell-filter" type="search" placeholder="名称或技能 ID"></label></p>'
            '<div class="table-wrap" tabindex="0" role="region" aria-label="法术逻辑对照表"><table id="spell-table"><thead><tr>'
            '<th scope="col">法术</th><th scope="col">迁移前 · Paper</th><th scope="col">当前 Fabric</th>'
            '<th scope="col">相关实录</th></tr></thead><tbody>' + ''.join(rows) + '</tbody></table></div>')


def spell_cell(out, source, edition, sid, delivery, description):
    icon = ''
    if sid != 'basic':
        target = Path('icons') / edition / f'{sid}.png'
        (out / target).parent.mkdir(parents=True, exist_ok=True)
        copyfile(source / target.name, out / target)
        icon = f'<img class="spell-icon" src="{target.as_posix()}" alt="" width="48" height="48" loading="lazy">'
    return f'<td class="spell-effect">{icon}<div><strong>{escape(delivery)}</strong><p>{escape(description)}</p></div></td>'


def build(out, catalog):
    scenes = json.loads((ROOT / 'scenes.json').read_bytes())
    ids = {s['id'] for s in scenes}
    if len(ids) != len(scenes) or not all(re.fullmatch('[a-z0-9]+(?:-[a-z0-9]+)*', scene) for scene in ids):
        raise ValueError('Invalid or duplicate scene ID')
    releases = list(retained_versions(json.loads(catalog.read_bytes())))
    for release in releases:
        recordings = release['scenes']
        if not recordings or not recordings.keys() <= ids:
            raise ValueError(f'{release["version"]}: empty recording set or unknown scene ID')

    out.mkdir(parents=True, exist_ok=True)
    copyfile(ROOT / 'site.css', out / 'site.css')
    comparison = render_comparison(scenes, releases)
    spells = render_spells(out, scenes, releases)
    (out / 'index.html').write_text(f'''<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Arcana 场景故事书</title><link rel="stylesheet" href="site.css"></head>
<body><main><h1>Arcana 场景故事书</h1>
<nav><a href="#scenes">实录与逻辑对照</a> · <a href="#spells">全部法术</a> ·
<a href="https://github.com/4o4E/arcana/releases/latest">下载最新客户端与服务端</a> ·
<a href="https://github.com/4o4E/arcana/releases">所有发布版本</a></nav>
<section id="scenes"><h2>实录与逻辑对照</h2>
<p>左列是原 Paper 插件，右列是选中的 Fabric 版本。每格直接显示两个视角；“未发布录像”不是验收结论。</p>
{comparison}</section><section id="spells"><h2>全部法术</h2>{spells}</section>
</main><script>
const table = document.querySelector('#scene-table');
for (const input of document.querySelectorAll('#scenes input[type=checkbox]')) {{
  input.addEventListener('change', () => {{
    for (const cell of table.querySelectorAll(`[data-version="${{input.value}}"]`)) cell.hidden = !input.checked;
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
