"""Generate only the Fabric Starlight Wand model and its block-atlas texture (python -IB)."""

import argparse
import json
from pathlib import Path
import struct
import zlib


MODEL_ID = "arcana:item/native_wands/starlight"
SPRITE_ID = "arcana:block/native_wands/starlight"
MODEL_PATH = "assets/arcana/models/item/native_wands/starlight.json"
TEXTURE_PATH = "assets/arcana/textures/block/native_wands/starlight.png"
ROOT = Path(__file__).resolve().parents[1] / "src/main/resources"
SIZE = 64
TIP = 23.716

# Exact legacy transforms: preserve both hand grips and the first-person framing.
DISPLAY = {
    "firstperson_lefthand": {"rotation": [4, 90, -33], "scale": [.98, 1.1, .98], "translation": [1.8, 4.3, .4]},
    "firstperson_righthand": {"rotation": [4, -90, 33], "scale": [.98, 1.1, .98], "translation": [1.8, 4.3, .4]},
    "thirdperson_lefthand": {"rotation": [12, 90, -23], "scale": [.72] * 3, "translation": [0.0, 1.7507, -.4421]},
    "thirdperson_righthand": {"rotation": [12, -90, 23], "scale": [.72] * 3, "translation": [-0.0, 1.7507, -.4421]},
    "fixed": {"rotation": [0, 180, 42], "scale": [.8232] * 3, "translation": [-2.2167, -2.6237, 1.1668]},
    "ground": {"rotation": [0, 0, 76], "scale": [.54] * 3, "translation": [-1.5, 3.2, 0]},
    "gui": {"rotation": [9, -20, -42], "scale": [.91] * 3, "translation": [-3.0, -2.8, 0]},
}

# Axial profile in model pixels: connected boxes approximate the taper as vanilla JSON has no wedges.
# Element widths are full widths. At the old grip the shaft is still centered on x=z=8.
PROFILE = (
    (1.50, 1.86, 1.84, "brass"),
    (1.86, 7.24, 2.08, "leather"),
    (7.24, 7.59, 2.16, "brass"),
    (7.59, 7.94, 1.46, "brass"),
    (7.94, 10.51, 1.24, "wood"),
    (10.51, 13.39, 1.08, "wood"),
    (13.39, 16.09, .92, "wood"),
    (16.09, 18.71, .76, "wood"),
    (18.71, 21.15, .61, "wood"),
    (21.15, 22.70, .47, "wood"),
    (22.70, TIP, .34, "wood"),
)
MATERIAL_U = {"wood": (0, 6), "leather": (24, 6), "brass": (48, 4)}


def part(lo, hi, width, material, cap_down, cap_up):
    start, stride = MATERIAL_U[material]
    if material == "wood":
        # V is tied to absolute height so the lengthwise grain crosses every taper step.
        v0, v1 = (4 + (TIP - y) * 3.45 for y in (hi, lo))
    elif material == "leather":
        v0, v1 = 6, 58
    else:
        v0, v1 = 18, 30

    def face(u0, top, u1, bottom):
        return {"texture": "#surface", "uv": [round(p * 16 / SIZE, 4) for p in (u0, top, u1, bottom)]}

    faces = {}
    for i, direction in enumerate(("north", "east", "south", "west")):
        u = start + i * stride
        faces[direction] = face(u + .5, v0, u + stride - .5, v1)
    # Only render visible caps/steps; adjoining hidden faces would overlap at the seams.
    cap = face(start + .5, 3, start + stride - .5, 3 + stride)
    if cap_down:
        faces["down"] = cap
    if cap_up:
        faces["up"] = cap
    return {"from": [round(8 - width / 2, 3), lo, round(8 - width / 2, 3)],
            "to": [round(8 + width / 2, 3), hi, round(8 + width / 2, 3)], "faces": faces}


def model():
    elements = []
    for i, profile in enumerate(PROFILE):
        width = profile[2]
        elements.append(part(*profile, cap_down=i == 0 or width > PROFILE[i - 1][2],
                             cap_up=i == len(PROFILE) - 1 or width > PROFILE[i + 1][2]))
    return {"ambientocclusion": False, "gui_light": "side", "display": DISPLAY,
            "textures": {"particle": "#surface", "surface": SPRITE_ID}, "elements": elements}


def pigment(x, y):
    # Repeatable, sparse tone shifts. No random seed, imported pack texture, or image-library dependency.
    noise = ((x * 97 ^ y * 59 ^ (x + 11) * (y + 7) * 13) % 11) - 5
    if x < 24:
        side, u = divmod(x, 6)
        grain = (1, 3, 4, 2)[side] + ((y + 9 * side) // 19 % 3 - 1)
        shade = (-6, 7, -3, 9)[side] + (15 if u == grain else -12 if (u + 2) % 6 == grain else 0)
        color = (112, 66, 37)
    elif x < 48:
        side, u = divmod(x - 24, 6)
        stitch = (y + side * 3 + u // 2) % 10
        shade = (-3, 5, 0, -6)[side] + (-12 if stitch == 0 else 9 if stitch == 1 else 0)
        color = (64, 40, 33)
    else:
        side, u = divmod(x - 48, 4)
        shade = (-11, 12, 6, -4)[side] + (-18, 15, 8, -7)[u]
        shade += 11 if y in (19, 20, 26) else -13 if y in (18, 29, 30) else 0
        color = (143, 104, 58)
    return bytes(c + shade + noise for c in color)


def png_chunk(name, payload):
    return struct.pack(">I", len(payload)) + name + payload + struct.pack(">I", zlib.crc32(name + payload))


def texture():
    pixels = b"".join(b"\0" + b"".join(pigment(x, y) for x in range(SIZE)) for y in range(SIZE))
    header = struct.pack(">IIBBBBB", SIZE, SIZE, 8, 2, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", header)
            + png_chunk(b"IDAT", zlib.compress(pixels, 9)) + png_chunk(b"IEND", b""))


def resources():
    return {MODEL_PATH: (json.dumps(model(), sort_keys=True, indent=2) + "\n").encode("utf-8"),
            TEXTURE_PATH: texture()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ROOT)
    parser.add_argument("--check", action="store_true", help="compare the two assets without changing files")
    args = parser.parse_args()
    out = args.out.resolve()
    stale = []
    for path, content in resources().items():
        target = out / path
        if not target.resolve().is_relative_to(out):
            raise ValueError(f"refusing output outside {out}: {path}")
        if target.is_file() and target.read_bytes() == content:
            continue
        if args.check:
            stale.append(path)
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(content)
    if stale:
        parser.exit(1, "Out of date: " + ", ".join(stale) + "\n")
    print("Fabric Starlight Wand model and texture verified" if args.check else "Fabric Starlight Wand model and texture generated")


if __name__ == "__main__":
    main()
