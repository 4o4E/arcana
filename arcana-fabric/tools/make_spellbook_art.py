#!/usr/bin/env python3
"""Draw Arcana's copper intaglios and codex using only the Python standard library.

Each spell has its own hand-authored .art plate (64-unit canvas):
  @ PROFILE SUBJECT       round, arch, kite, reel or seal; independent design note
  P INK M … C … Z        outlined gradient fill (p for a flat fill, F for no outline)
  L INK WIDTH M … Q …    round-nib stroke; M/L/Q/C/Z are absolute path commands
  E INK CX CY RX RY       outlined, bevelled ellipse (e for a flat ellipse)
  R INK WIDTH CX CY RX RY ellipse rim
  S INK X Y RX RY        long four-point spark
Ink letters describe material grades and map to fixed values during monochrome
proofing; the chromatic plate uses that spell's catalog colour as its accent.

Run `python -I tools/make_spellbook_art.py`, then add `--check` to verify without
writing. Check proofs exclude the shared fittings and all chromatic variation.
"""
from __future__ import annotations

import argparse
import hashlib
import itertools
import json
import math
import random
import struct
import sys
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / 'tools/spellbook_sources'
OUT = ROOT / 'src/client/resources/assets/arcana_client/textures/gui'
CATALOG = ROOT / 'src/main/resources/arcana/spells.json'
CONTROLS = ('keycap', 'clear', 'slot', 'slot_selected', 'previous', 'next')
WHITE = (255, 255, 255)
BLACK = (0, 0, 0)


def hx(s):
    s = s.removeprefix('#')
    return tuple(int(s[i:i + 2], 16) for i in (0, 2, 4))


def mix(a, b, t):
    return tuple(round(x + (y - x) * t) for x, y in zip(a, b))


def ramp(stops, t):
    for (x, a), (y, b) in zip(stops, stops[1:]):
        if t <= y:
            return mix(a, b, max(0., (t - x) / (y - x)))
    return stops[-1][1]


def points(path):
    words = path.split()
    cursor = 0
    result = []
    while cursor < len(words):
        op = words[cursor]
        cursor += 1
        if op == 'Z':
            result.append(result[0])
            continue
        n = {'M': 2, 'L': 2, 'Q': 4, 'C': 6}[op]
        coords = tuple(float(s) for s in words[cursor:cursor + n])
        cursor += n
        if op == 'M' and result:
            raise ValueError('use separate lines for separate paths')
        if op in ('M', 'L'):
            result.append(coords)
            continue
        start = result[-1]
        controls = [start] + list(zip(coords[::2], coords[1::2]))
        length = sum(math.dist(a, b) for a, b in zip(controls, controls[1:]))
        steps = max(4, min(128, math.ceil(length / 2.2)))
        for j in range(1, steps + 1):
            t = j / steps
            v = 1 - t
            weights = (v*v, 2*v*t, t*t) if op == 'Q' else (v**3, 3*v*v*t, 3*v*t*t, t**3)
            result.append(tuple(sum(w*p[d] for w, p in zip(weights, controls)) for d in (0, 1)))
    return result


def oval(cx, cy, rx, ry):
    n = max(24, min(240, math.ceil((rx + ry) * 2)))
    return [(cx + rx * math.cos(i * math.tau / n), cy + ry * math.sin(i * math.tau / n)) for i in range(n)]


def flux(ix, iy, seed=0):
    i = (ix * 374761393 + iy * 668265263 + seed * 362437) & 0xffffffff
    i = ((i ^ (i >> 13)) * 1274126177) & 0xffffffff
    return ((i ^ (i >> 16)) & 65535) / 65535


class Canvas:
    def __init__(self, w, h, scale=1):
        self.w, self.h, self.s = w, h, scale
        self.sw, self.sh = w * scale, h * scale
        self.data = bytearray(self.sw * self.sh * 4)

    def fill(self, p, color):
        """Half-open, even-odd scanline polygons; colour may be a row shader."""
        if not p:
            raise ValueError('empty polygon')
        p = [(x * self.s, y * self.s) for x, y in p]
        ymin = max(0, math.ceil(min(y for _, y in p) - .5))
        ymax = min(self.sh, math.ceil(max(y for _, y in p) - .5))
        rows = [[] for _ in range(ymin, ymax)]
        for (x1, y1), (x2, y2) in zip(p, p[1:] + p[:1]):
            if y1 == y2:
                continue
            gradient = (x2 - x1) / (y2 - y1)
            for y in range(max(ymin, math.ceil(min(y1, y2) - .5)), min(ymax, math.ceil(max(y1, y2) - .5))):
                rows[y - ymin].append(x1 + (y + .5 - y1) * gradient)
        if not callable(color):
            pixel = bytes((*color, 255))
        for y, xs in enumerate(rows, ymin):
            xs.sort()
            for left, right in zip(xs[::2], xs[1::2]):
                start = max(0, math.ceil(left - .5))
                end = min(self.sw, math.ceil(right - .5))
                if start < end:
                    base = (y * self.sw + start) * 4
                    self.data[base:base + (end - start) * 4] = (color(start, end, y) if callable(color)
                                                                else pixel * (end - start))

    def gradient(self, p, stops):
        start = min(y for _, y in p) * self.s
        delta = max(.1, max(y for _, y in p) * self.s - start)
        self.fill(p, lambda a, b, y: bytes((*ramp(stops, (y + .5 - start) / delta), 255)) * (b - a))

    def line(self, p, color, width, *, closed=False):
        r = width / 2
        if closed and p[-1] != p[0]:
            p = p + p[:1]
        for (x, y), (a, b) in zip(p, p[1:]):
            distance = math.hypot(a - x, b - y)
            if distance:
                dx, dy = -(b - y) / distance * r, (a - x) / distance * r
                self.fill([(x + dx, y + dy), (a + dx, b + dy), (a - dx, b - dy), (x - dx, y - dy)], color)
        for x, y in p:
            n = 8 if width * self.s < 10 else 16
            self.fill([(x + r * math.cos(j * math.tau / n), y + r * math.sin(j * math.tau / n))
                       for j in range(n)], color)

    def dot(self, x, y, r, color, ry=None):
        self.fill(oval(x, y, r, r if ry is None else ry), color)

    def pixels(self):
        if self.s == 1:
            return bytes(self.data)
        s, sw = self.s, self.sw
        raw = bytearray(self.w * self.h * 4)
        for y in range(self.h):
            for x in range(self.w):
                idx = (y * self.w + x) * 4
                cell = ((yy * sw + xx) * 4 for yy in range(y * s, (y + 1) * s) for xx in range(x * s, (x + 1) * s))
                r = g = b = a = 0
                for pos in cell:
                    opacity = self.data[pos + 3]
                    if opacity:
                        r += self.data[pos] * opacity
                        g += self.data[pos + 1] * opacity
                        b += self.data[pos + 2] * opacity
                        a += opacity
                if a:
                    raw[idx:idx + 4] = bytes(((r + a//2)//a, (g + a//2)//a, (b + a//2)//a, (a + s*s//2)//(s*s)))
        return bytes(raw)


def shine(x, y, rx, ry):
    return [(x, y-ry), (x+rx*.23, y-ry*.21), (x+rx, y), (x+rx*.22, y+ry*.2),
            (x, y+ry), (x-rx*.24, y+ry*.21), (x-rx, y), (x-rx*.22, y-ry*.19)]


# Each ink has a chromatic interpretation and a separate fixed monochrome value.
GRAY = dict(d=62, m=126, a=163, h=209, w=251, k=21, q=85, b=131, g=184, n=217, c=238, v=104, u=152)


def palette(accent):
    return dict(d=mix(hx('15142b'), accent, .32), m=mix(hx('252841'), accent, .65), a=mix(accent, hx('a95923'), .12),
                h=mix(accent, hx('fff3d5'), .53), w=hx('fff8dc'), k=hx('100f21'), q=hx('534ba0'),
                b=hx('ab704a'), g=hx('edb46b'), n=hx('eee0b1'), c=hx('fcf6d0'),
                v=mix(hx('132744'), accent, .44), u=mix(hx('56ada8'), accent, .27))


PROFILE = {
    'round': 'M 31.5 3 C 49 3 61 15 61 32 C 61 48 49 61 31.5 61 C 15 61 3 48 3 32 C 3 15 15 3 31.5 3 Z',
    'arch': 'M 32 3 C 43 4 55 12 58 23 L 58 45 Q 55 58 40 60 L 23 60 Q 8 57 6 45 L 6 23 C 9 12 20 4 32 3 Z',
    'kite': 'M 32 2 Q 40 6 53 12 Q 61 18 61 30 Q 58 47 47 55 L 32 62 L 17 55 Q 6 47 3 30 Q 3 18 11 12 Q 24 6 32 2 Z',
    'reel': 'M 17 5 Q 32 1 47 5 Q 54 6 57 16 Q 64 33 57 48 Q 54 57 47 59 Q 32 63 17 59 Q 10 58 7 48 Q 0 31 7 16 Q 10 7 17 5 Z',
    'seal': 'M 24 5 Q 32 2 40 5 L 47 8 Q 54 9 56 16 L 58 23 Q 64 32 58 41 L 56 48 Q 54 55 47 56 L 40 59 Q 32 62 24 59 L 17 56 Q 10 55 8 48 L 6 41 Q 0 32 6 23 L 8 16 Q 10 9 17 8 Z',
}


class Plate:
    def __init__(self, filename):
        self.filename = filename
        text = filename.read_text(encoding='utf-8')
        lines = [ln.strip() for ln in text.splitlines() if ln.strip() and not ln.lstrip().startswith('#')]
        _, self.profile, self.label = lines[0].split(maxsplit=2)
        if not lines[0].startswith('@ ') or self.profile not in PROFILE or not self.label.strip():
            raise ValueError(f'{filename.name}: expected @ PROFILE SUBJECT')
        self.ops = []
        for line in lines[1:]:
            op, ink, args = line.split(maxsplit=2)
            if ink not in GRAY or op not in 'PpFLEeRS' or len(op) != 1:
                raise ValueError(f'{filename.name}: invalid command {line!r}')
            if op in ('P', 'p', 'F'):
                arg = tuple(points(args))
            elif op == 'L':
                width, path = args.split(maxsplit=1)
                arg = (float(width), tuple(points(path)))
            else:
                arg = tuple(float(s) for s in args.split())
            self.ops.append((op, ink, arg))
        if len(self.ops) < 14 or sum(op in 'PpFLEe' for op, _, _ in self.ops) < 10:
            raise ValueError(f'{filename.name}: missing drawing layers')
        # Drop all ink keys—even their lightness—while retaining the original geometry.
        self.geometry = tuple((op, arg) for op, _, arg in self.ops)

    def draw(self, accent, mode='color'):
        cv = Canvas(64, 64, 3 if mode == 'color' else 1)
        pal = palette(accent) if mode == 'color' else {key: (value,)*3 for key, value in GRAY.items()}
        outline = hx('151324') if mode == 'color' else (28, 28, 28)
        if mode == 'color':
            badge_mount(cv, self.profile, accent, self.filename.stem)
        for op, key, arg in self.ops:
            if mode == 'silhouette' and (op == 'S' or (op == 'L' and arg[0] < 1.3)):
                continue
            ink = (255,)*3 if mode == 'silhouette' else pal[key]
            if op in 'PpFEe':
                p = list(arg) if op in 'PpF' else oval(*arg)
                if op in 'PE' and mode != 'silhouette':
                    cv.line(p, outline, 1.8, closed=True)
                if op in 'pe' or mode == 'silhouette':
                    cv.fill(p, ink)
                else:
                    cv.gradient(p, [(0, mix(ink, WHITE, .25)), (.33, ink), (1, mix(ink, BLACK, .36))])
            elif op == 'L':
                cv.line(list(arg[1]), ink, arg[0])
            elif op == 'R':
                cv.line(oval(*arg[1:]), ink, arg[0], closed=True)
            else:
                cv.fill(shine(*arg), ink)
        return cv.pixels()


def badge_mount(cv, profile, accent, spell_id):
    outer = points(PROFILE[profile])
    metal = hx('d69b65')
    cv.gradient([(x, y + .8) for x, y in outer], [(0, hx('34233c')), (1, hx('1a0e17'))])
    cv.gradient(outer, [(0, hx('ffe3a1')), (.16, metal), (.4, hx('66435b')),
                        (.66, hx('a47050')), (.87, hx('402b36')), (1, hx('d69655'))])
    def inset(n):
        return [(32+(x-32)*n, 32+(y-32)*n) for x, y in outer]
    cv.line(inset(.954), hx('3d2641'), .7, closed=True)
    cv.line(inset(.91), hx('c38b60'), .65, closed=True)
    st = cv.s
    rng = random.Random(spell_id)
    light_x = rng.choice((21, 24, 36, 42))
    light_y = rng.choice((21, 34, 39))
    tint = mix(hx('221e3a'), accent, .31)
    def enamel(a, b, y):
        row = bytearray((b - a) * 4)
        for idx, x in enumerate(range(a, b)):
            xx, yy = x/st, y/st
            light = max(0, 1 - ((xx-light_x)**2 + (yy-light_y)**2) / 970)
            grain = flux(int(xx), int(yy), 101) * .082 + (flux(x, y, 73) - .5) * .026
            col = mix(hx('131427'), tint, min(1., light * .9 + grain))
            p = idx * 4
            row[p:p+4] = bytes((*col, 255))
        return row
    cv.fill(inset(.875), enamel)
    circ = hx('7f6954')
    for sx in (13, 51):
        for sy in (14, 50):
            if (profile == 'kite' and sy == 50) or (profile == 'arch' and sy == 14):
                continue
            cv.fill(shine(sx, sy, 1.3, 1.3), circ)
            cv.dot(sx-.3, sy-.4, .47, hx('eac48b'))
    for sy in (6.2, 57.8):
        cv.fill(shine(32, sy, 2.6, 1.5), metal)
        cv.dot(32, sy-.3, .54, hx('fff0b4'))
    # A few enamel inlays, deliberately kept out of the monochrome subject proofs.
    for _ in range(21):
        x, y = rng.randrange(12, 52), rng.randrange(11, 53)
        if ((x-32)/22)**2 + ((y-32)/22)**2 < 1:
            cv.dot(x, y, rng.choice((.22, .31, .46)), mix(tint, hx('d0ac87'), rng.choice((.14, .23, .32))))


def book():
    cv = Canvas(1024, 600)
    def path(s, col):
        cv.fill(points(s), hx(col))
    def line(s, col, w):
        cv.line(points(s), hx(col), w)

    cover = points('M 38 67 Q 34 42 67 37 C 211 20 362 15 476 48 Q 511 58 548 47 C 662 15 814 20 958 37 Q 990 43 986 67 L 1010 528 Q 1014 560 981 563 C 815 548 683 558 554 578 Q 511 592 470 578 C 345 558 206 548 44 563 Q 11 560 14 528 Z')
    # Layered silhouette softens the outside edge without painting black rectangles into the UI.
    for margin, alpha in ((11, 15), (8, 32), (5, 58), (2, 93)):
        p = [(512+(x-512)*(1+margin/650), min(591, y+margin*.9)) for x, y in cover]
        cv.fill(p, lambda a, b, y, alpha=alpha: bytes((16, 7, 13, alpha)) * (b-a))
    leather = [(0, hx('654136')), (.13, hx('43212a')), (.51, hx('542c29')), (.87, hx('381d27')), (1, hx('985d3b'))]
    leather_rows = [ramp(leather, y/599) for y in range(600)]
    def hide(a, b, y):
        row = bytearray((b-a)*4)
        base = leather_rows[y]
        for i, x in enumerate(range(a, b)):
            v = round((flux(x, y, 19)-.5)*22 + (flux(x//4, y//3, 88)-.5)*14)
            j = 4*i
            row[j:j+4] = bytes((base[0]+v, base[1]+v, base[2]+v, 255))
        return row
    cv.fill(cover, hide)
    cv.line(cover, hx('30151e'), 3, closed=True)

    def page_path(top, lip, lower):
        return points(f'M 55 {top+19} C 184 {top-9} 375 {top-24} 494 {top+28} Q 510 {top+35} 512 {top+46} '
                      f'L 512 {lower+19} Q 500 {lower+9} 478 {lower+7} C 327 {lower-12} 160 {lower-18} 31 {lower+lip} '
                      f'Q 27 {lower+lip-7} 30 {lower+lip-19} Z')

    rng = random.Random(721506)
    for side in (0, 1):
        mirror = lambda p: [(1024-x, y) if side else (x, y) for x, y in p]
        def ornament(s, color, width):
            cv.line(mirror(points(s)), hx(color), width)
        def stud(x, y, r, col):
            cv.dot(1024-x if side else x, y, r, hx(col))

        ornament('M 42 81 L 22 523 Q 17 551 45 551 C 197 536 340 551 472 570 Q 491 573 509 577', '2c131a', 6.4)
        ornament('M 43 81 L 23 523 Q 18 551 46 551 C 198 536 341 551 473 570 Q 492 573 509 577', 'a45f43', 2.4)
        ornament('M 46 86 L 30 520 Q 27 544 48 544 C 198 530 334 542 473 562', '81503c', 1.15)
        for i in range(31):
            x = 42 - i*.59 + rng.uniform(-.5, .5)
            y = 93 + i*13.5
            ornament(f'M {x-1.1} {y+1.4} L {x+1.3} {y-2}', '29171d', 2.3)
            ornament(f'M {x-1.1} {y+.9} L {x+1.3} {y-2.5}', 'bb8755', .9)
        for depth in range(14, 1, -1):
            col = ramp([(0, hx('6b3e35')), (.3, hx('9c6a47')), (.7, hx('cc9d61')), (1, hx('efce8d'))], (14-depth)/13)
            cv.fill(mirror(page_path(39+depth*.42, -6, 531+depth*1.3)), col)
            if depth % 2:
                ornament(f'M 31 {525+depth*1.3} C 168 {511+depth*1.3} 350 {523+depth*1.3} 479 {538+depth*1.3} Q 502 {540+depth*1.3} 511 {550+depth*1.3}', '8b5d44', .7)

        # Mottled vellum: the fine ink-equivalent speckle sits well below text contrast.
        # Highlights hug the outer bevel; the only substantial exposure change is the gutter.
        stains = [(58, 84, 59, 90, .10), (101, 484, 105, 49, .13), (388, 506, 77, 47, .055),
                  (424, 63, 94, 48, .073), (250, 44, 119, 26, .07), (90, 226, 46, 158, .042)]
        def fibers(a, b, y):
            row = bytearray((b-a)*4)
            for idx, x in enumerate(range(a, b)):
                xx = 1023-x if side else x
                border = max(0, 1 - (xx-36)/36)
                fold = max(0, 1 - (512-xx)/42)**2
                tone = .06 + .060 * math.cos((y-208)/164) - border*.39 - fold*.51
                for sx, sy, rx, ry, strength in stains:
                    r = ((xx-sx)/rx)**2 + ((y-sy)/ry)**2
                    if r < 1:
                        tone -= (1-r)**2*strength
                tone += (flux(xx, y, 147+side)-.5)*.105 + (flux(xx//3, y//2, 139)-.5)*.036
                tone += .012*math.sin(xx/9+math.sin(y/13)) + .016*math.sin(y/17+math.sin(xx/37))
                grain = flux(xx, y//2, 97+side)
                if grain > .993:
                    tone -= .105
                j = idx*4
                row[j:j+4] = bytes((round(224+tone*85), round(188+tone*104), round(129+tone*109), 255))
            return row
        leaf = mirror(page_path(36, -9, 530))
        cv.fill(leaf, fibers)
        cv.line(leaf, hx('ad784c'), .9, closed=True)
        ornament('M 56 61 C 175 36 356 23 474 60', 'f8daa0', 1.3)
        ornament('M 34 516 C 184 496 346 521 471 534', 'f1ca89', 1.55)
        ornament('M 58 65 C 182 44 344 34 475 66', 'b68750', .9)
        ornament('M 59 78 C 186 59 337 48 476 76', 'd2aa64', .9)
        ornament('M 39 510 C 181 491 343 515 473 529', 'bb8a4e', .9)
        ornament('M 44 498 C 181 483 344 506 473 520', 'd1a365', .9)
        ornament('M 56 85 Q 49 280 42 488', 'bb8e56', .9)
        ornament('M 62 88 Q 55 280 49 483', 'd1aa70', .85)
        # Narrow gilt running border and individually tapering stamped leaves.
        for i in range(24):
            y = 94+i*16.8
            x = 57.5-(y-94)*.035
            ornament(f'M {x-3} {y+3} Q {x+4} {y-3} {x} {y-7} Q {x-5} {y-2} {x-3} {y+3}', 'c59a58', .83)
            stud(x+.8, y+5.4, .77, 'a87544')
            stud(x+.55, y+5.1, .42, 'f5d796')
        for i in range(33):
            x = 79+i*11.6
            y = 61 - 13*math.sin((x-43)/460*math.pi) + 11*((x-155)/340)**4
            v = (x-68)/405
            bottom = 504 + 22*v*v - 3*math.sin(math.pi*v*2)
            for yy, sy in ((y, 1), (bottom, -1)):
                ornament(f'M {x-3} {yy+2*sy} Q {x} {yy-2*sy} {x+3} {yy+sy} Q {x} {yy+4*sy} {x-3} {yy+2*sy}', 'bc9053', .78)
                stud(x+5.6, yy+1.1*sy, .75, 'e8bb73')
        # Compass stamps and vine tails: hand-drawn geometry around the four leaf corners.
        for y, direction in ((69, 1), (508, -1)):
            def branch(s, color, width):
                pp = [(x, y+direction*dy) for x, dy in points(s)]
                cv.line(mirror(pp), hx(color), width)
            branch('M 61 46 C 66 33 62 14 75 5 C 92 -8 110 16 91 24 C 78 30 74 16 83 13 Q 89 11 90 17', 'ad7c45', 1.3)
            branch('M 61 43 C 66 31 64 14 76 6 C 91 -5 106 15 91 22 C 80 27 76 17 83 15', 'eac581', .9)
            branch('M 69 18 C 75 1 94 -3 124 2 C 140 6 156 8 166 2 Q 157 -5 150 1 Q 150 4 154 4', 'b08145', 1.25)
            branch('M 70 20 C 74 13 80 7 87 5 C 101 1 110 12 127 12 Q 137 12 141 8', 'edc67b', 1.1)
            branch('M 65 36 Q 82 37 87 46 Q 75 49 65 36', 'ba8c51', 1.1)
            branch('M 67 31 C 76 26 78 31 85 32 Q 81 38 67 31', 'c69b58', 1.1)
            branch('M 94 8 C 100 17 104 18 110 20 Q 114 11 94 8', 'c69a59', 1.12)
            for i in range(8):
                x, yy = 78 + i*4.2, y+direction*(29+4.6*math.sin(i*.53))
                stud(x, yy+.3, 1.15-i*.072, 'ac8150')
                stud(x-.18, yy, .65-i*.04, 'efc782')
        # Outer clasp: an original engraved brass corner with patina and dark punched rivets.
        for y, sy in ((40, 1), (552, -1)):
            shift = 12 if sy == 1 else 0
            def metal_path(s):
                return mirror([(x+shift, y+sy*dy) for x, dy in points(s)])
            metal = 'M 20 10 Q 22 3 30 1 C 53 -5 79 -5 107 1 L 111 6 C 87 8 68 15 58 28 C 46 38 37 51 31 68 Q 29 73 23 74 L 19 71 C 21 52 20 35 20 10 Z'
            p = metal_path(metal)
            cv.line([(x, yy+2) for x, yy in p], hx('301c26'), 4.1, closed=True)
            cv.gradient(p, [(0, hx('b37d55')), (.12, hx('f4d698')), (.31, hx('a57545')), (.58, hx('704943')),
                            (.83, hx('dcad6a')), (1, hx('8b523c'))])
            cv.line(p, hx('653b34'), .9, closed=True)
            for s, w, col in (
                ('M 22 12 Q 25 5 33 4 Q 65 -3 105 2', 1.65, 'f6d394'),
                ('M 22 68 Q 38 26 60 18 Q 77 9 98 5', 1.12, '5e3834'),
                ('M 26 60 C 40 23 63 12 85 6', .92, 'f3c885'),
                ('M 27 35 C 29 24 30 14 43 12 C 53 9 58 23 48 26 Q 41 28 40 21 Q 41 17 46 19', 1.45, '543238'),
                ('M 29 36 C 31 24 32 15 43 14 C 52 12 55 23 47 24 Q 42 25 42 21', .82, 'f2c883')):
                cv.line(metal_path(s), hx(col), w)
            for x, dy, r in ((29, 11, 3.4), (24, 60, 2.6), (81, 3, 2.35)):
                stud(x+shift, y+sy*dy, r+1.2, '5c3732')
                stud(x+shift, y+sy*dy, r, 'bd8b58')
                stud(x+shift-.61, y+sy*dy-.9, r*.44, 'f9d88e')
                stud(x+shift+.7, y+sy*dy+.6, r*.29, '704743')

    # Inner binding, thread holes, brass center bosses and a claret ribbon tail.
    path('M 494 68 Q 511 78 530 68 C 520 158 523 423 532 548 Q 521 560 512 573 Q 503 559 494 548 C 501 425 502 158 494 68 Z', '7d4b38')
    p = points('M 503 74 Q 512 80 521 74 C 516 250 516 445 523 550 L 512 569 L 501 550 C 507 446 507 250 503 74 Z')
    cv.gradient(p, [(0, hx('b97d48')), (.15, hx('75432c')), (.49, hx('50303a')), (.82, hx('794638')), (1, hx('b7804e'))])
    line('M 511 82 C 512 193 509 392 512 560', '4d282a', 2)
    line('M 513 87 C 514 193 511 392 514 557', 'a37147', .86)
    for y in (105, 154, 208, 263, 319, 374, 430, 485, 533):
        for x in (506.5, 517.5):
            cv.dot(x, y, 2.45, hx('603c31'))
            cv.dot(x-.35, y-.38, 1.37, hx('a57247'))
        line(f'M 506.5 {y} Q 512 {y-4} 517.5 {y}', 'c49560', 1.15)
        line(f'M 508 {y+.8} Q 512 {y-2.6} 516 {y+.8}', '512f2c', 1)
    for y in (74, 551):
        cv.fill(shine(512, y, 12, 7), hx('52362e'))
        cv.fill(shine(512, y-1, 10, 6), hx('c49456'))
        cv.fill(shine(511.7, y-1.8, 7.8, 4.2), hx('f0c988'))
        cv.dot(512, y-1, 2.1, hx('805747'))
        cv.dot(511.5, y-1.6, .94, hx('ffe2a0'))
    ribbon = points('M 554 546 Q 569 546 574 549 L 591 589 L 579 585 L 574 592 L 565 584 Z')
    cv.gradient(ribbon, [(0, hx('4b2832')), (.2, hx('a14f50')), (.64, hx('7c293f')), (1, hx('5b273c'))])
    cv.line(ribbon, hx('3b2031'), .9, closed=True)
    line('M 559 550 Q 564 551 567 552 L 580 583', 'c27960', .94)
    line('M 570 552 L 586 586', 'bd815f', .75)
    return cv.pixels()


def panel():
    return points('M 12 6 L 51 6 L 58 13 L 58 49 L 51 57 L 13 57 L 6 50 L 6 13 Z')


def control(name):
    cv = Canvas(64, 64, 3)
    gold, light = ('d1a063', 'fbe5a9') if name == 'slot_selected' else ('b98557', 'edcb90')
    slot = name in ('slot', 'slot_selected')
    inset = lambda p, f: [(32+(x-32)*f, 32+(y-32)*f) for x, y in p]
    p = panel()
    # A slot is genuinely transparent in its center, not a dark placeholder tile.
    if slot:
        cv.line(p, hx('261724'), 3.7, closed=True)
        cv.line(inset(p, .93), hx(gold), 3.15, closed=True)
        cv.line(inset(p, .87), hx('614044'), .8, closed=True)
        if name == 'slot_selected':
            cv.line(inset(p, .79), hx('efd98f'), 1.15, closed=True)
    else:
        cv.fill([(x, y+2) for x, y in p], hx('321f2e'))
        cv.line(p, hx('543441'), 2.4, closed=True)
        cv.gradient(p, [(0, hx(light)), (.21, hx(gold)), (.51, hx('634451')), (.73, hx('a87353')), (1, hx('e7b87b'))])
        cv.line(inset(p, .87), hx('6b4346'), 1, closed=True)
        face = inset(p, .8)
        cv.gradient(face, [(0, hx('704740')), (.16, hx('583945')), (.4, hx('3a2a3a')), (1, hx('2d2234'))])
        cv.line(inset(p, .767), hx('8e654f'), .65, closed=True)
        cv.line(inset(p, .708), hx('9a6a4f'), .5, closed=True)
    for x in (11, 53):
        for y in (11, 52):
            sx, sy = (1 if x < 32 else -1), (1 if y < 32 else -1)
            cv.fill([(x-1*sx, y-1*sy), (x+8*sx, y-2*sy), (x+4*sx, y+3*sy),
                     (x+2*sx, y+9*sy), (x-2*sx, y+7*sy)], hx(gold))
            cv.line([(x+5*sx, y-1*sy), (x+1*sx, y+1*sy), (x-1*sx, y+6*sy)], hx(light), 1.05)
            cv.dot(x, y, 1.55, hx('653a42'))
            cv.dot(x-.44, y-.4, .68, hx(light))
    for x, y, rx, ry in ((32, 7.2, 4, 2.5), (32, 55.6, 4, 2.5), (7.5, 32, 2.2, 3.5), (56.5, 32, 2.2, 3.5)):
        cv.fill(shine(x, y, rx+.65, ry+.45), hx('654034'))
        cv.fill(shine(x, y-.25, rx, ry), hx(light if name == 'slot_selected' else gold))
        cv.dot(x-.2, y-.5, .65, hx(light))
    if name in ('previous', 'next'):
        left = name == 'previous'
        arrow = points('M 15 32 C 22 27 26 21 28 16 L 31 19 L 27 27 C 33 24 40 25 47 29 L 51 32 L 47 35 C 40 39 33 40 27 37 L 31 45 L 28 48 C 26 43 22 37 15 32 Z')
        flourish = points('M 20 32 Q 34 26 46 32 Q 33 38 23 33')
        if not left:
            arrow, flourish = ([(64-x, y) for x, y in pp] for pp in (arrow, flourish))
        cv.line(arrow, hx('241822'), 3.3, closed=True)
        cv.gradient(arrow, [(0, hx('ffe6a5')), (.25, hx('dea664')), (.55, hx('a56f57')), (1, hx('e6ba75'))])
        cv.line(flourish, hx('ffe7a1'), 1.15)
        cv.fill(shine(42 if left else 22, 20, 3, 3.3), hx('c58b61'))
        cv.fill(shine(42 if left else 22, 44, 3, 3.3), hx('c58b61'))
    elif name == 'clear':
        # A broken wax impression, with the clear-action mark embossed across it.
        disk = [(32+math.cos(i*math.tau/40)*(16+(i%5)*.37), 31+math.sin(i*math.tau/40)*(15.2+(i%4)*.47)) for i in range(40)]
        cv.line(disk, hx('321b2d'), 2.5, closed=True)
        cv.gradient(disk, [(0, hx('c38377')), (.18, hx('9d5261')), (.73, hx('6b344f')), (1, hx('aa5a64'))])
        cv.line(oval(32, 31, 13.2, 12.3), hx('da8b77'), .85, closed=True)
        for p in ('M 22 21 Q 28 22 33 30 L 42 40', 'M 41 21 Q 37 23 31 31 L 22 40'):
            path = points(p)
            cv.line(path, hx('432238'), 4.5)
            cv.line(path, hx('eccc98'), 2.8)
        cv.fill(shine(32, 31, 2.4, 2.4), hx('ffe5b3'))
        for x, y in ((32, 19), (44, 29), (32, 43), (19, 33)):
            cv.dot(x, y, .98, hx('e9a089'))
    return cv.pixels()


SIGNATURE = b'\x89PNG\r\n\x1a\n'


def chunk(kind, data):
    packet = kind + data
    return struct.pack('>I', len(data)) + packet + struct.pack('>I', zlib.crc32(packet))


def png(w, h, pixels):
    stride = w * 4
    rows = bytearray()
    for iy in range(0, len(pixels), stride):
        row = pixels[iy:iy+stride]
        # Sub filter; alpha and each colour channel are independent.
        rows.append(1)
        rows.extend(row[:4])
        rows.extend((row[i] - row[i-4]) & 255 for i in range(4, stride))
    return (SIGNATURE + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 6, 0, 0, 0)) +
            chunk(b'IDAT', zlib.compress(rows, 9)) + chunk(b'IEND', b''))


def read_png(blob, w, h):
    if not blob.startswith(SIGNATURE):
        raise ValueError('not a PNG')
    cursor = len(SIGNATURE)
    idat = bytearray()
    first = True
    complete = False
    while cursor < len(blob):
        n, kind = struct.unpack_from('>I4s', blob, cursor)
        payload = blob[cursor+8:cursor+8+n]
        crc, = struct.unpack_from('>I', blob, cursor+8+n)
        cursor += n+12
        if crc != zlib.crc32(kind+payload):
            raise ValueError('PNG CRC mismatch')
        if first:
            if kind != b'IHDR' or payload != struct.pack('>IIBBBBB', w, h, 8, 6, 0, 0, 0):
                raise ValueError(f'expected {w}×{h}, 8-bit RGBA')
            first = False
        elif kind == b'IDAT':
            idat.extend(payload)
        elif kind == b'IEND' and not n and cursor == len(blob):
            complete = True
        else:
            raise ValueError(f'unexpected PNG chunk {kind!r}')
    if not complete:
        raise ValueError('missing IEND')
    stride = w*4
    raw = zlib.decompress(idat)
    if len(raw) != h*(stride+1):
        raise ValueError('wrong scanline length')
    out = bytearray()
    for iy in range(0, len(raw), stride+1):
        fmt = raw[iy]
        row = bytearray(raw[iy+1:iy+1+stride])
        if fmt == 1:
            for i in range(4, stride):
                row[i] = (row[i] + row[i-4]) & 255
        elif fmt != 0:
            raise ValueError('unsupported PNG filter')
        out.extend(row)
    return bytes(out)


def gray_pixels(rgba):
    return bytes(((54*rgba[i] + 183*rgba[i+1] + 19*rgba[i+2]) // 256) * rgba[i+3] // 255
                 for i in range(0, len(rgba), 4))


def validate_sources(plates, catalog):
    seen, labels, proofs, masks = {}, set(), {}, {}
    for key, plate in plates.items():
        if plate.label in labels:
            raise ValueError(f'{key}: repeated illustration title')
        labels.add(plate.label)
        signature = hashlib.sha256(repr(plate.geometry).encode('ascii')).digest()
        if signature in seen:
            raise ValueError(f'{key}: duplicate source geometry of {seen[signature]}')
        seen[signature] = key
        accent = hx(catalog[key]['color'])
        proof = gray_pixels(plate.draw(accent, 'proof'))
        mask = int.from_bytes(bytes(int(x > 0) for x in plate.draw(accent, 'silhouette')[3::4]), 'big')
        if mask.bit_count() < 145 or max(proof) < 150 or len(set(proof)) < 12:
            raise ValueError(f'{key}: blank or underdrawn subject')
        proofs[key], masks[key] = proof, mask
    closest = (1, '', '')
    for a, b in itertools.combinations(plates, 2):
        # A tiny accent or an outline swap cannot make duplicated subjects unique.
        silhouette = (masks[a] ^ masks[b]).bit_count() / (masks[a] | masks[b]).bit_count()
        visible = sum(abs(x-y) >= 29 for x, y in zip(proofs[a], proofs[b])) / 4096
        if silhouette < .12 or visible < .044:
            raise ValueError(f'{a}/{b}: look alike with their colour and frame removed ({silhouette:.1%}/{visible:.1%})')
        closest = min(closest, (visible, a, b))
    return closest


def run(check):
    catalog = json.loads(CATALOG.read_text(encoding='utf-8'))['spells']
    if len(catalog) != 44:
        raise ValueError(f'expected 44 spells, got {len(catalog)}')
    files = {file.stem: file for file in SOURCES.glob('*.art')}
    if files.keys() != catalog.keys():
        raise ValueError(f'source/catalog mismatch: missing={sorted(catalog.keys()-files.keys())}, '
                         f'extra={sorted(files.keys()-catalog.keys())}')
    plates = {key: Plate(files[key]) for key in catalog}
    visible, a, b = validate_sources(plates, catalog)
    w = h = 64
    seen = {}
    expected = set()

    def asset(name, w, h, pixels):
        file = OUT / (name + '.png')
        expected.add(file)
        if check:
            try:
                actual = read_png(file.read_bytes(), w, h)
            except (ValueError, zlib.error, struct.error, OSError) as exc:
                raise ValueError(f'{file}: {exc}') from exc
            if actual != pixels:
                raise ValueError(f'{file}: pixels differ from canonical generator output')
        else:
            file.parent.mkdir(parents=True, exist_ok=True)
            encoded = png(w, h, pixels)
            if not file.exists() or file.read_bytes() != encoded:
                file.write_bytes(encoded)
            actual = pixels
        alpha = actual[3::4]
        if len(actual) != w*h*4 or alpha.count(255) < (w*h)//19 or not alpha.count(0):
            raise ValueError(f'{name}: wrong size, blank, or missing transparent guards')
        sig = hashlib.sha256(gray_pixels(actual)).digest()
        if sig in seen:
            raise ValueError(f'{name}: duplicate grayscale raster of {seen[sig]}')
        seen[sig] = name

    for key, plate in plates.items():
        asset('spells/'+key, w, h, plate.draw(hx(catalog[key]['color'])))
    for name in CONTROLS:
        asset('spellbook/'+name, w, h, control(name))
    asset('spellbook/book', 1024, 600, book())
    if check:
        extra = ({*OUT.glob('spells/*.png'), *OUT.glob('spellbook/*.png')} - expected)
        if extra:
            raise ValueError(f'unexpected PNG assets: {sorted(str(p) for p in extra)}')
    print(f'{"Checked" if check else "Generated"} {len(expected)} RGBA PNGs; 44 independent subject proofs. '
          f'Closest monochrome pair: {a}/{b} ({visible:.1%} changed pixels).')


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('--check', action='store_true', help='validate sources and installed resource PNGs without writing')
    args = parser.parse_args()
    try:
        run(args.check)
    except (ValueError, KeyError, OSError) as exc:
        print(f'Artwork: {exc}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
