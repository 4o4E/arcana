"""Build the Chinese Arcana field guide and its historical Fabric comparisons."""

import argparse
from html import escape
import json
from pathlib import Path
import re
from shutil import copyfile
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent
SRC = ROOT.parent / 'arcana-fabric/src'
SPELL_CATALOG = SRC / 'main/resources/arcana/spells.json'
ENGLISH = SRC / 'main/resources/assets/arcana/lang/en_us.json'
ICONS = SRC / 'client/resources/assets/arcana_client/textures/gui/spells'
VIEWS = (('first-person', '第一人称'), ('third-person', '第三人称'))
DELIVERY = {'BOLT': '飞弹', 'AIM': '瞄准', 'SELF': '自身'}
IMPERIO = 'imperio-gameplay-1.9.2.mp4'
IMPERIO_DEMO = 'imperio-niffler-1.11.0.mp4'
NATURE_VIDEO = 'nature-1.11.0.mp4'
PHOTOS = {'field-guide': '实地图鉴', 'hippogriff': '鹰头马身有翼兽', 'niffler': '嗅嗅', 'dittany': '白鲜'}
SCENE_ALIASES = {
    'petrification-shatter': 'Petrificus Totalus Reducto', 'wheel-cast': 'Spell Wheel',
    'duel-qte': 'Duelling QTE', 'duel-practice-qte': 'Training Dummy QTE',
    'wall-block': 'Stone Wall', 'levitation-depth': 'Wingardium Leviosa',
}


def retained_versions(versions):
    by_version = {}
    for release in versions:
        version = release['version']
        if not re.fullmatch(r'(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}', version) or version in by_version:
            raise ValueError(f'Invalid or duplicate version: {version}')
        if not re.fullmatch('[0-9a-f]{40}', release['commit']) or type(release['milestone']) is not bool:
            raise ValueError(f'Missing commit or milestone flag for {version}')
        by_version[version] = release
    # A release without dual views must never evict a recorded one. Only the
    # selected entry's checked rows will load videos, regardless of history size.
    for version in sorted(by_version, key=lambda v: tuple(map(int, v.split('.'))), reverse=True):
        yield by_version[version]


def media_url(value):
    url = urlsplit(value)
    host = url.hostname or ''
    if (url.scheme != 'https' or not host or url.username or url.query or url.fragment
            or host in {'api.github.com', 'actions.githubusercontent.com'}
            or host.endswith('.actions.githubusercontent.com')
            or host in {'github.com', 'www.github.com'} and any(part in url.path for part in ('/actions/', '/suites/'))):
        raise ValueError('Use a stable public HTTPS media URL, not a signed or Actions URL')
    return escape(value, quote=True)


def read_releases(catalog, scene_ids, spells):
    releases = list(retained_versions(json.loads(catalog.read_bytes())))
    entry_ids = scene_ids | {f'spell-{sid}' for sid in spells}
    for release in releases:
        takes = release['scenes']
        footage = release.get('spells', [])
        changes = release.get('changes', [])
        if not isinstance(changes, list) or not all(isinstance(note, str) and note.strip() for note in changes):
            raise ValueError(f'{release["version"]}: invalid release changes')
        entry_changes = release.get('entryChanges', {})
        if (not isinstance(entry_changes, dict) or not entry_changes.keys() <= entry_ids
                or not all(isinstance(note, str) and note.strip() for note in entry_changes.values())):
            raise ValueError(f'{release["version"]}: invalid item changes')
        if not (takes or footage or changes or entry_changes) or not takes.keys() <= scene_ids or not set(footage) <= spells.keys():
            raise ValueError(f'{release["version"]}: no release content or unknown scene or spell ID')
    return releases


def read_nature():
    entries = json.loads((ROOT / 'nature.json').read_bytes())
    keys = ('id', 'name', 'group', 'intro', 'obtain', 'action', 'observe')
    if not isinstance(entries, list) or len(entries) != 60:
        raise ValueError('nature.json must contain 40 animals followed by 20 plants')
    seen = set()
    for entry in entries:
        if not all(isinstance(entry.get(k), str) and entry[k].strip() for k in keys):
            raise ValueError(f'Incomplete nature entry: {entry.get("id")}')
        sid = entry['id']
        if not re.fullmatch(r'[a-z0-9]+(?:[_-][a-z0-9]+)*', sid) or sid in seen:
            raise ValueError(f'Invalid or duplicate nature ID: {sid}')
        seen.add(sid)
    return entries


def page(route, title, body, parent=None, label='', take=False):
    up = f'<a class="back" href="#{parent[0]}">← {parent[1]}</a>' if parent else ''
    heading = f'<p class="eyebrow">{escape(label)}</p>' if label else ''
    return (f'<article id="{route}" data-route-section="{escape(title)}"{" data-take" if take else ""} hidden>'
            f'{up}{heading}<h2 tabindex="-1">{escape(title)}</h2>{body}</article>\n')


def index_link(route, title, terms='', count=''):
    badge = f'<small>{count}</small>' if count else ''
    return (f'<a href="#{route}" data-search="{escape(f"{title} {route} {terms}")}">'
            f'{escape(title)}{badge}</a>')


def nav_group(route, title, links):
    return (f'<details><summary>{title}<small>{len(links)}</small></summary>'
            f'{index_link(route, title + "总览")}{"".join(links)}</details>')


def card(route, title, subtitle, icon=''):
    return (f'<a class="card" href="#{route}">{icon}<span>{escape(title)}'
            f'<small>{escape(subtitle)}</small></span></a>')


def cards(items):
    return f'<div class="cards">{"".join(items)}</div>'


def steps(items):
    return '<dl class="steps">' + ''.join(f'<dt>{title}</dt><dd>{escape(text)}</dd>' for title, text in items) + '</dl>'


def photo(key):
    title = PHOTOS[key]
    return (f'<figure><a href="media/{key}.png"><img src="media/{key}.png" loading="lazy" width="960" height="540"'
            f' alt="{title}实机截图，查看原图"></a><figcaption>{title} · Fabric 1.10.0</figcaption></figure>')


def local_video(filename, caption):
    poster = ' poster="media/imperio-cast.png"' if filename == IMPERIO_DEMO else ''
    return (f'<figure class="film"><video controls playsinline preload="none"{poster} aria-label="{caption}"'
            f' src="media/{filename}"></video><figcaption>{caption} · '
            f'<a href="media/{filename}">打开视频</a></figcaption></figure>')


def comparison(route, title, releases, recordings, kind, views=VIEWS):
    columns = len(views)
    bodies = []
    for release, take in zip(releases, recordings, strict=True):
        version = release['version']
        note = release.get('entryChanges', {}).get(route)
        change = f'<p>{escape(note)}</p>' if note else ''
        milestone = ' · 里程碑' if release['milestone'] else ''
        bodies.append(f'<tbody data-version="{version}" hidden><tr><th colspan="{columns}" scope="rowgroup">'
                      f'<strong>Fabric {version}{milestone}</strong>{change}</th></tr><tr>')
        if take is None:
            bodies.append(f'<td class="missing" colspan="{columns}">该版本未发布此{kind}的实录。</td>')
        else:
            for view, name in views:
                url = media_url(take[view])
                bodies.append(f'<td data-view="{view}"><span class="view-name">{name}</span>'
                              f'<video controls muted playsinline loop preload="none" data-src="{url}"'
                              f' aria-label="{escape(title)} · Fabric {version} · {name}"></video>'
                              f'<a class="source" href="{url}">打开{name}录像</a></td>')
        bodies.append('</tr></tbody>')
    headings = ''.join(f'<th scope="col">{name}</th>' for _, name in views)
    return (f'<div class="comparison"><h3>历史版本对比</h3><div class="table-wrap">'
            f'<table aria-label="{escape(title)}版本对比"><thead><tr>{headings}</tr></thead>'
            f'{"".join(bodies)}</table></div><p class="missing" data-no-versions hidden>请选择要对比的版本。</p></div>')


IMPERIO_HELP = '''
<h3>1.11.0 操作补充</h3>
<p>附身玩家时，右键可使用目标主手物品。聊天显示「目标名 · 附身」，命令仍按施咒者权限执行。被接管者暂停操作，生物停止自主索敌。</p>
<p>骑乘、载客、收容和训练期间无法强行接管。附身神奇动物后查看右键提示，例如让嗅嗅寻找可见的金属掉落物，或让猫狸子追踪村民。</p>
<a href="#field-course">看 1.11.0 实录末段的嗅嗅附身操作 →</a><br>
<a href="#spell-imperio">查看法术参数与早期双视角录像 →</a>'''


def imperio_demo():
    return ('<h3>附身嗅嗅，寻找金属</h3>'
            + local_video(IMPERIO_DEMO, '魂魄出窍 · Fabric 1.11.0 · 7 秒实机')
            + '<p>命中后观察虚影升起和视角切换。右键嗅探，金属上方会闪光，物品仍留在原地。按 <kbd>G</kbd> 返回本体。</p>')


def render_scenes(scenes, releases):
    pages = []
    links, items = [], []
    local = {'imperio': (IMPERIO, '1.9.2', 'Imperio 附身 32 秒'),
             'field-course': (NATURE_VIDEO, '1.11.0', '自然学 夜骐 嗅嗅 白鲜 凤凰')}
    for scene in scenes:
        sid, title = scene['id'], scene['title']
        if scene.get('view') == 'local':
            filename, version, tags = local[sid]
            if scene['version'] != version:
                raise ValueError(f'Incorrect recording version: {sid}')
            caption = f'Fabric {version} · ' + ('32 秒实机' if sid == 'imperio' else '自然学实机 · 57 秒')
            links.append(index_link(sid, title, tags + ' ' + version))
            items.append(card(sid, title, caption))
            text = local_video(filename, title + ' · ' + caption)
            text += steps([('准备', scene['setup']), ('玩家操作', scene['actions']), ('观察结果', scene['expected'])])
            if sid == 'imperio':
                text += imperio_demo() + IMPERIO_HELP
            else:
                text += '<p>00:00 白鲜采收　00:07 嗅嗅护理　00:22 凤凰救援　00:25 夜骐骑乘　00:40 马车到站　00:49 附身嗅探与退出</p>'
                text += '<p><a href="#nature-niffler">嗅嗅</a> · <a href="#nature-phoenix">凤凰</a> · <a href="#nature-thestral">夜骐站点</a></p>'
            pages.append(page(sid, title, text, ('scenes', '关键场景'), caption))
            continue
        links.append(index_link(sid, title, SCENE_ALIASES.get(sid, '')))
        items.append(card(sid, title, scene['actions']))
        recordings = [r['scenes'].get(sid) for r in releases]
        views = (('overview', '场景实录'),) if scene.get('view') == 'overview' else VIEWS
        text = steps([('准备', scene['setup']), ('玩家操作', scene['actions']), ('观察结果', scene['expected'])])
        text += comparison(sid, title, releases, recordings, '场景', views)
        pages.append(page(sid, title, text, ('scenes', '关键场景'), take=True))
    pages.append(page('scenes', '关键场景', cards(items), label='实机档案 / SCENES'))
    return nav_group('scenes', '关键场景', links), ''.join(pages)


def render_spells(spells, releases, english):
    pages, links = [], []
    groups = {key: [] for key in DELIVERY}
    for sid, spell in spells.items():
        route, title = 'spell-' + sid, spell['name']
        english_name = ('Basic Attack' if sid == 'basic' else english[f'item.arcana.scroll_{sid}'].removesuffix(' Scroll'))
        icon = (f'<img width="44" height="44" loading="lazy" alt="" src="icons/{sid}.png">' if sid != 'basic' else '')
        groups[spell['delivery']].append(card(route, title, english_name, icon))
        links.append(index_link(route, title, f'{english_name} {DELIVERY[spell["delivery"]]}'))
        recordings = []
        for release in releases:
            take = None
            if sid in release.get('spells', []):
                base = release['spellAssets']
                if not base.endswith('/'):
                    raise ValueError('Spell assets must end in a directory slash')
                take = {view: f'{base}spell-{sid}-{view}.mp4' for view, _ in VIEWS}
            recordings.append(take)
        description = spell['description'] or '主手持杖，连续按左键打出四连。普通攻击不触发法术对波。'
        text = (f'<p class="identity">{icon}<code>{sid}</code> · {DELIVERY[spell["delivery"]]} · '
                f'魔力 {spell["mana"]} · 冷却 {spell["cooldown"]/20:g} 秒</p><p>{escape(description)}</p>')
        if sid == 'imperio':
            text += imperio_demo() + '<a class="callout" href="#imperio">玩家和铁傀儡附身演示 · Fabric 1.9.2 实机 32 秒 →</a>'
        text += comparison(route, title, releases, recordings, '法术')
        pages.append(page(route, title, text, ('spells', '法术图鉴'), english_name, take=True))
    filmed = {sid for r in releases for sid in r.get('spells', [])}
    overview = (f'<p>已发布 {len(filmed)} / {len(spells)} 项实录（含普通攻击）。参数来自法术表，历史影像以标注版本为准。'
                '<a href="#lessons">学习与装配方法 →</a></p>')
    for key, items in groups.items():
        overview += f'<h3>{DELIVERY[key]} <small>{len(items)}</small></h3>{cards(items)}'
    pages.append(page('spells', '法术图鉴', overview, label='魔咒课 / SPELLS'))
    return nav_group('spells', '法术', links), ''.join(pages)


def render_nature(entries, english, has_video):
    pages, nav = [], []
    for section, title, rows in [('animals', '神奇动物', entries[:40]), ('plants', '魔法植物', entries[40:])]:
        groups, links = {}, []
        for index, item in enumerate(rows):
            sid, name, group = item['id'], item['name'], item['group']
            route = 'nature-' + sid
            en = next((english[k] for prefix in ('entity', 'block', 'item')
                       if (k := f'{prefix}.arcana.{sid}') in english), sid.replace('_', ' ').title())
            links.append(index_link(route, name, f'{en} {title} {group} arcana:{sid}'))
            image = f'media/field/{sid}.png'
            thumbnail = (f'<img loading="lazy" decoding="async" src="media/thumb/{sid}.webp" width="480" height="270" alt="">')
            groups.setdefault(group, []).append(card(route, name, item['intro'], thumbnail))
            portrait = (f'<figure class="portrait"><a href="{image}"><img loading="lazy" src="{image}"'
                        f' width="1280" height="720" alt="{escape(name)}实机截图，查看原图"></a>'
                        f'<figcaption>Fabric 1.11.0 · 点击查看原图</figcaption></figure>')
            text = (f'<p class="identity"><span lang="en">{escape(en)}</span><code>arcana:{sid}</code></p>'
                    + f'<p class="intro">{escape(item["intro"])}</p>' + portrait
                    + steps([('如何获得', item['obtain']), ('实际操作', item['action']), ('观察要点', item['observe'])]))
            if section == 'animals':
                text += steps([('魂魄出窍', item['ability'])])
            if sid == 'puffapod_seed':
                text += '<p>图中是投掷前的种子。落地开花后只会短暂停留。</p>'
            if sid == 'niffler':
                text += '<a class="callout" href="#spell-imperio">观看嗅嗅附身实录 →</a>'
            text += '<p><a href="#lessons">查看实地记录与课程操作 →</a></p>'
            siblings = [(index - 1, '← '), (index + 1, '→ ')]
            nearby = ''.join(f'<a href="#nature-{rows[i]["id"]}">{arrow}{escape(rows[i]["name"])}</a>'
                             for i, arrow in siblings if 0 <= i < len(rows))
            text += f'<nav class="nearby" aria-label="相邻条目">{nearby}</nav>'
            pages.append(page(route, name, text, (section, title), group))
        nav.append(nav_group(section, title, links))
        overview = ''.join(f'<h3>{escape(group)} <small>{len(items)}</small></h3>{cards(items)}' for group, items in groups.items())
        pages.append(page(section, title, overview, ('nature', '自然学图鉴'), f'实地观察 / {len(rows)} 项'))
    overview = '''<p>先选一个观察对象，再按条目准备材料、尝试互动、核对结果。<a href="#lessons">第一次使用实地图鉴？</a></p>''' + cards([
        card('animals', '神奇动物', '40 项 · 领养与互动'), card('plants', '魔法植物', '20 项 · 栽培与采集')])
    if has_video:
        overview += '<a class="callout" href="#field-course">从白鲜到夜骐马车 · Fabric 1.11.0 实机 →</a>'
    overview += '<h3>实地影像</h3><div class="gallery">' + ''.join(map(photo, PHOTOS)) + '</div>'
    pages.append(page('nature', '自然学图鉴', overview, label='野外与温室 / NATURAL HISTORY'))
    return ''.join(nav), ''.join(pages)


def render_changes(releases, scenes):
    entries = []
    for i, release in enumerate(releases):
        changes = release.get('changes', [])
        if not changes:
            continue
        comparison = ''
        if i + 1 < len(releases):
            before, after = releases[i + 1]['commit'], release['commit']
            comparison = f'<p><a href="https://github.com/4o4E/arcana/compare/{before}...{after}">查看源码差异</a></p>'
        items = ''.join(f'<li>{escape(change)}</li>' for change in changes)
        footage = ''.join(f'<a href="#{s["id"]}">{escape(s["title"])}</a>' for s in scenes if s['id'] in release['scenes'])
        footage += ''.join(f'<a href="#{s["id"]}">{escape(s["title"])}</a>' for s in scenes
                           if s.get('version') == release['version'])
        entries.append(f'<h3>Fabric {release["version"]}</h3><ul>{items}</ul>{footage}{comparison}')
    return page('changes', '版本变化', ''.join(entries) or '<p>暂无版本记录。</p>', label='历史实录 / CHANGELOG')


LESSONS = '''
<h3>实地图鉴 · 记录跟着书走</h3>
<ol><li>用书、小麦种子和羽毛无序合成实地图鉴。主手拿书，对准真实动物或植株，<strong>潜行并右键</strong>。装饰模型和守护神不计入。</li>
<li>开花豆荚是例外：主手拿图鉴，副手拿种子，潜行对空右键。松开潜行，对空右键翻阅，核对记录。</li></ol>
<h3>动物课 · 进度跟着人走</h3>
<ol><li>用书、望远镜和花盆无序合成野外考察牌。主手持牌，对空右键依次浏览动物和所需凭证。</li>
<li>背包留一个空位，副手拿足保护区领养凭证，潜行右键兑换生成蛋。选好场地后再放出动物。</li>
<li>按<a href="#animals">动物条目</a>的实际操作完成互动，查看课程完成提示。只记录、转交图鉴或领取生成蛋都不能代替亲自实践。</li></ol>
<p>用纸、钻石、绿宝石块和金锭合成一张领养凭证。保护区部分动物需要四张。拿到小麦种子和圆石后，打开配方书查找课程用具。</p>
<h3>护理与挑战</h3>
<p>白鲜叶和护理包分别最多恢复两颗心和四颗心。糖浆可解除反胃和中毒，喝完留下空瓶。彩羽加木棍和线可合成线轴。</p>
<p>蛇怪、火龙、囊毒豹的空手练习和持书挑战有不同目标。仅确认参加的玩家计分，场地标记不会破坏方块。离开 8 格范围可中止挑战。</p>
<h3>温室课 · 从一株白鲜开始</h3>
<p>取得小麦种子解锁配方。加虞美人合成白鲜苗，种在耕地上，长成后用剪刀采叶；给受伤的动物使用白鲜叶。换成海带可做鳃囊草苗，种在底部坚实的静水里。<a href="#plants">查阅植物 →</a></p>
<h3>魔咒课 · 从卷轴到轮盘</h3>
<p>用卷轴学习法术。将书和紫水晶碎片合成法术书，主手右键打开，长按已学图标拖进装配槽。持杖按 <kbd>J</kbd> 翻页，按住 <kbd>R</kbd> 选择，松开施放；指向中心或按 <kbd>Esc</kbd> 取消。按键均为默认设置。<a href="#wheel-cast">看轮盘实录 →</a></p>'''


def build(out, catalog):
    scenes = json.loads((ROOT / 'scenes.json').read_bytes())
    current = json.loads(SPELL_CATALOG.read_bytes())
    spells = {'basic': current['basic'], **current['spells']}
    scene_ids = {s['id'] for s in scenes}
    if len(scene_ids) != len(scenes) or not all(re.fullmatch('[a-z0-9]+(?:-[a-z0-9]+)*', sid) for sid in scene_ids):
        raise ValueError('Invalid or duplicate scene ID')
    if not all(re.fullmatch('[a-z0-9_]+', sid) for sid in spells):
        raise ValueError('Invalid spell ID')
    releases = read_releases(catalog, scene_ids, spells)
    english = json.loads(ENGLISH.read_bytes())
    has_video = (ROOT / 'media' / NATURE_VIDEO).is_file()
    entries = read_nature()
    nature_nav, nature_html = render_nature(entries, english, has_video)
    scenes_nav, scenes_html = render_scenes(scenes, releases)
    spells_nav, spells_html = render_spells(spells, releases, english)
    controls = ''.join(f'<label><input type="checkbox" value="{r["version"]}">{r["version"]}</label>' for r in releases)
    home_links = cards([card('animals', '神奇动物', '40 张实机截图 · 查看互动'), card('plants', '魔法植物', '20 张实机截图 · 查找种苗'),
                        card('spells', '法术图鉴', f'{len(spells)} 项 · 双视角对比'), card('scenes', '关键场景', '操作步骤与实录')])
    out.mkdir(parents=True, exist_ok=True)
    for filename in ('site.css', 'site.js'):
        copyfile(ROOT / filename, out / filename)
    (out / 'media').mkdir(exist_ok=True)
    (out / 'media/field').mkdir(exist_ok=True)
    (out / 'media/thumb').mkdir(exist_ok=True)
    for entry in entries:
        for folder, suffix in [('field', '.png'), ('thumb', '.webp')]:
            path = f"media/{folder}/{entry['id']}{suffix}"
            copyfile(ROOT / path, out / path)
    for filename in [IMPERIO, IMPERIO_DEMO, 'imperio-cast.png', *(f'{key}.png' for key in PHOTOS), *([NATURE_VIDEO] if has_video else [])]:
        copyfile(ROOT / 'media' / filename, out / 'media' / filename)
    (out / 'icons').mkdir(exist_ok=True)
    for sid in current['spells']:
        copyfile(ICONS / f'{sid}.png', out / 'icons' / f'{sid}.png')
    (out / 'index.html').write_text(f'''<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Arcana 玩法图鉴 · 自然学、法术与实机演示</title>
<meta name="description" content="Minecraft Java 26.3 的 Arcana Fabric 中文玩法图鉴：40 种神奇动物、20 种魔法植物、45 项法术与普攻、实地课程、魂魄出窍实机及历史双视角录像。">
<meta name="theme-color" content="#101c20">
<link rel="stylesheet" href="site.css"><script src="site.js" defer></script>
<noscript><style>article[hidden],tbody[hidden]{{display:revert!important}} .search,#menu-toggle,td video{{display:none!important}} #catalog-nav{{display:block!important}}</style></noscript></head>
<body><a class="skip" href="#content">跳至正文</a><div class="workspace">
<aside class="sidebar">
  <div class="brand"><a href="#home">Arcana <small>玩法图鉴</small></a>
    <button type="button" id="menu-toggle" aria-controls="catalog-nav" aria-expanded="false">搜索与目录</button>
  </div>
  <nav id="catalog-nav" aria-label="图鉴目录">
    <div class="search"><label for="catalog-filter">搜索图鉴</label>
    <input id="catalog-filter" type="search" placeholder="中文、英文或 ID" autocomplete="off">
    <p id="no-matches" role="status"></p></div>
    {index_link('home', '首页')}{index_link('lessons', '课程操作', '实地图鉴 考察牌 领养 装配 field guide lessons')}
    {index_link('nature', '自然学图鉴', 'natural history 实机')}{nature_nav}{spells_nav}{scenes_nav}
    {index_link('changes', '版本变化', 'changelog')}
    <a class="download" href="https://github.com/4o4E/arcana/releases/latest">下载客户端与服务端 ↗</a>
  </nav>
</aside>
<main id="content" tabindex="-1">
  <details class="versions-panel" hidden><summary>对比 Fabric 版本</summary>
    <fieldset id="versions"><legend>显示版本</legend>{controls}</fieldset>
  </details>
  <section id="home" data-route-section="首页">
    <div class="cover"><header><p class="eyebrow">MINECRAFT JAVA 26.3 / FABRIC</p>
    <h1 tabindex="-1">Arcana 玩法图鉴</h1><p>从第一条实地记录，到第一次施法。</p>
    <a class="primary" href="#lessons">开始第一课 →</a></header>{photo('hippogriff')}</div>
    <h2>查阅图鉴</h2>{home_links}
    <h2>实机档案</h2>
    <a class="callout" href="#spell-imperio">魂魄出窍 · 附身嗅嗅与金属嗅探 <small>Fabric 1.11.0 · 7 秒 →</small></a>
    <a class="callout" href="#imperio">魂魄出窍 · 玩家与铁傀儡 <small>Fabric 1.9.2 · 32 秒 →</small></a>
    <a class="callout" href="#nature">自然学 · 野外与温室 <small>{'Fabric 1.11.0 实机与 ' if has_video else ''}1.10.0 截图 →</small></a>
  </section>
  {page('lessons', '课程操作', LESSONS, label='入门手册 / LESSONS')}
  {nature_html}{spells_html}{scenes_html}{render_changes(releases, scenes)}
</main></div></body></html>
''', encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', dest='out', required=True, type=Path, help='use a fresh directory for each export')
    parser.add_argument('--catalog', type=Path, default=ROOT / 'catalog.json')
    build(**vars(parser.parse_args()))
