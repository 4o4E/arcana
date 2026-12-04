"""Encode verified spell takes to release-ready, same-session dual-view MP4 and WebP."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import csv
import json
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parent
VIEWS = ('first-person', 'third-person')
CATALOG = ROOT.parent / 'arcana-fabric/src/main/resources/arcana/spells.json'


def witnessed(runs):
    takes = {}
    for run in runs:
        log = (run / 'client.log').read_text(encoding='utf-8', errors='replace')
        for key in re.findall(r'ARCANA_SPELL_PROOF ([a-z][a-z_]*)\t', log):
            takes[key] = run / 'capture/frames'
    return takes


def quote(path):
    return "'" + path.as_posix().replace("'", "'\\''") + "'"


def timeline(source):
    with (source / 'timestamps.tsv').open(encoding='utf-8', newline='') as stream:
        rows = [(row['filename'], float(row['seconds'])) for row in csv.DictReader(stream, delimiter='\t')]
    if len(rows) < 20 or rows[0][1] != 0 or not 1.5 < rows[-1][1] < 20:
        raise ValueError(f'Missing or incomplete capture: {source}')
    lines = ['ffconcat version 1.0']
    for i, (name, time) in enumerate(rows):
        frame = source / name
        if not frame.is_file() or name != f'frame-{i+1:06}.png':
            raise ValueError(f'Missing captured frame: {frame}')
        duration = rows[i+1][1] - time if i+1 < len(rows) else 1/24
        lines.extend((f'file {quote(frame)}', f'duration {max(duration, .001):.4f}'))
    lines.append(f'file {quote(source / rows[-1][0])}')
    return '\n'.join(lines) + '\n', rows[-1][1]


def ff(*args):
    subprocess.run(['ffmpeg', '-v', 'error', '-nostdin', *map(str, args)], timeout=50, check=True)


def encode_pair(key, source, out, temp):
    lengths = []
    for view in VIEWS:
        stem = f'spell-{key}-{view}'
        commands, duration = timeline(source / f'{key}-{view}')
        concat = temp / f'{stem}.ffconcat'
        concat.write_text(commands, encoding='utf-8')
        mp4, webp = out / f'{stem}.mp4', out / f'{stem}.webp'
        ff('-f', 'concat', '-safe', '0', '-i', concat, '-vf', 'fps=24,format=yuv420p', '-c:v', 'libx264',
           '-threads', 2, '-preset', 'veryfast', '-crf', 22, '-movflags', '+faststart', mp4)
        ff('-i', mp4, '-vf', 'fps=10,scale=480:270', '-c:v', 'libwebp_anim', '-threads', 2,
           '-quality', 72, '-loop', 0, webp)
        result = json.loads(subprocess.check_output([
            'ffprobe', '-v', 'error', '-select_streams', 'v:0', '-show_entries',
            'stream=codec_name,width,height:format=duration', '-of', 'json', str(mp4)], timeout=10))
        stream = result['streams'][0]
        actual = float(result['format']['duration'])
        if stream != {'codec_name': 'h264', 'width': 960, 'height': 540} or abs(actual - duration) > .2:
            raise ValueError(f'Incorrect capture dimensions or duration: {mp4}')
        animation = webp.read_bytes()
        if animation[:4] != b'RIFF' or animation[8:12] != b'WEBP' or animation.count(b'ANMF') < 10:
            raise ValueError(f'Not an animated WebP: {webp}')
        lengths.append(actual)
    if abs(lengths[0] - lengths[1]) > .35:
        raise ValueError(f'Unsynchronized duration for {key}: {lengths}')
    print(f'{key}: {lengths[0]:.2f}s / {lengths[1]:.2f}s', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('runs', metavar='RECORDING_DIR', type=Path, nargs='+')
    parser.add_argument('--out', type=Path, required=True, help='new output directory')
    args = parser.parse_args()
    catalog = json.loads(CATALOG.read_bytes())
    takes = witnessed([run.resolve(strict=True) for run in args.runs])
    expected = {'basic', *catalog['spells']}
    if takes.keys() != expected:
        raise ValueError(f'Missing or unknown verified spell takes: {sorted(takes.keys() ^ expected)}')
    out = args.out.resolve()
    out.mkdir(parents=True)
    with TemporaryDirectory(prefix='arcana-spell-video-') as work, ThreadPoolExecutor(max_workers=5) as pool:
        jobs = [pool.submit(encode_pair, key, frames, out, Path(work)) for key, frames in takes.items()]
        for job in jobs:
            job.result()
    print(f'Encoded {len(takes)} spells with two views each.', flush=True)


if __name__ == '__main__':
    main()
