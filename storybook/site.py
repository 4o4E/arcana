"""Publish scene contracts and render an optional approved pair of recording bundles."""

import argparse
from html import escape
import json
from pathlib import Path
import re
import shutil
import subprocess

SCENES = Path(__file__).with_name('scenes.json')
VIEWS = (('first-person', '第一人称'), ('third-person', '第三人称'))
MAX_CLIP = 24 * 1024 * 1024


def manifest(root, sha):
    if root is None:
        return None
    entries = json.loads((root / 'run.json').read_bytes())
    if entries['commit'] != sha or not re.fullmatch('[0-9a-f]{40}', sha):
        raise ValueError(f'Recording commit does not match its Actions run: {root}')
    return entries['scenes']


def render(scene, role, bundle, out):
    label, root, sha, entries = bundle
    name = scene['id']
    result = entries.get(name) if entries else None
    if result is None:
        return f'<section><h3>{label}</h3><p>未发布录像</p></section>'
    if result['revision'] != scene['revision']:
        raise ValueError(f'{role}/{name}: scene revision does not match')
    if result['passed'] is not True or result['thirdPerson'] not in {'replay', 'observer'}:
        raise ValueError(f'{role}/{name}: expected an accepted run and the actual third-person capture method')
    if not result['result'].strip():
        raise ValueError(f'{role}/{name}: missing observed result')
    dest = out / role / name
    dest.mkdir(parents=True)
    pieces = [f'<section><h3>{label}</h3><p><code>{sha[:12]}</code> · {escape(result["result"])}</p>']
    for view, title in VIEWS:
        raw = root / name / f'{view}.mp4'
        if not raw.is_file() or raw.is_symlink() or not 0 < raw.stat().st_size <= MAX_CLIP:
            raise ValueError(f'{role}/{name}: missing or oversized {view}.mp4 (max 24 MiB)')
        mp4 = dest / raw.name
        gif = mp4.with_suffix('.gif')
        shutil.copyfile(raw, mp4)
        subprocess.run(['ffmpeg', '-nostdin', '-loglevel', 'error', '-t', '6', '-i', str(mp4), '-vf',
                        'fps=12,scale=480:-2:flags=lanczos,split[a][b];[a]palettegen[p];[b][p]paletteuse',
                        '-loop', '0', str(gif)], check=True)
        title += {'observer': ' · 旁观实录', 'replay': ' · Replay 导出'}[result['thirdPerson']] if view == 'third-person' else ''
        url = mp4.relative_to(out).as_posix()
        pieces.append(f'<figure><figcaption>{title}</figcaption><img src="{gif.relative_to(out).as_posix()}" alt="{title}动图" loading="lazy"><details><summary>完整视频</summary><video controls preload="none" src="{url}"></video></details></figure>')
    return ''.join(pieces) + '</section>'


def build(out, baseline, baseline_sha, candidate, candidate_sha):
    scenes = json.loads(SCENES.read_bytes())
    ids = {s['id'] for s in scenes}
    if len(ids) != len(scenes) or not all(re.fullmatch('[a-z0-9]+(?:-[a-z0-9]+)*', s) for s in ids):
        raise ValueError('Invalid or duplicate scene ID')
    bundles = {
        'baseline': ('已批准基线', baseline, baseline_sha, manifest(baseline, baseline_sha)),
        'candidate': ('本次对照', candidate, candidate_sha, manifest(candidate, candidate_sha)),
    }
    for _, _, _, entries in bundles.values():
        if entries is not None and (not entries or not entries.keys() <= ids):
            raise ValueError('Recording bundle has no scenes or an unknown scene ID')
    out.mkdir(parents=True, exist_ok=True)
    pages = [
        '<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">',
        '<title>Arcana 场景故事书</title><style>body{font:16px/1.6 system-ui,sans-serif;max-width:72rem;margin:auto;padding:1rem;background:#121319;color:#eee}a{color:#b7cfff}article{padding:1rem;margin:1rem 0;background:#20222c;border-radius:.65rem}h2,h3{margin:.25rem 0}.pair{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,18rem),1fr));gap:1rem}figure{margin:0 0 1rem}img,video{max-width:100%;display:block}summary{cursor:pointer}</style>',
        '<main><h1>Arcana 场景故事书</h1><p>每张卡的动作与预期来自玩法契约。未发布录像不代表已通过实机验收。</p><nav><ul>',
    ]
    pages.extend(f'<li><a href="#{s["id"]}">{escape(s["title"])}</a></li>' for s in scenes)
    pages.append('</ul></nav>')
    for scene in scenes:
        pages.append(f'<article id="{scene["id"]}"><h2>{escape(scene["title"])}</h2>')
        for key, title in (('setup', '准备'), ('actions', '玩家动作'), ('expected', '预期')):
            pages.append(f'<p><strong>{title}：</strong>{escape(scene[key])}</p>')
        pages.append('<div class="pair">')
        pages.extend(render(scene, role, data, out) for role, data in bundles.items())
        pages.append('</div></article>')
    pages.append('</main></html>')
    (out / 'index.html').write_text('\n'.join(pages), encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', dest='out', required=True, type=Path, help='use a fresh directory for each export')
    for role in ('baseline', 'candidate'):
        parser.add_argument(f'--{role}', type=Path)
        parser.add_argument(f'--{role}-sha', default='')
    build(**vars(parser.parse_args()))
