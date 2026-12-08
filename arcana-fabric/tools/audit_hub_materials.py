"""Read-only Arcana Hub visual dependency × occupied exact state audit (python -IB).

The fixed inputs are the installed 1.13.3 pack ZIP and the exact vanilla 26.3
client JAR; neither is extracted. The only writes are JSON reports under build.
This does not scan worlds, produce replacement assets, or authorize conversions.
"""
import argparse
from collections import Counter, defaultdict
from contextlib import contextmanager
from functools import cache
from hashlib import file_digest, sha256
from io import BytesIO
import json
from pathlib import Path
import re
import struct
import sys
from zipfile import BadZipFile, ZipFile
import zlib

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
from build_hub_physical_assets import (ArchCompiler, BUILTIN_MODELS, asset, default_uv, dump,
                                       identifier, matches_condition, parse_props, parse_state,
                                       rgba_png, semantic, state_key)
from inventory_hub_materials import DIMENSION, SCHEMA as INVENTORY_SCHEMA, WORKFLOW_WORLD_ROLE, validate_workflow_world
from scan_hub_physical import parse_state as parse_palette_state

try:
    from PIL import Image
except ImportError:
    Image = None

BUILD = TOOLS.parent / 'build'
PACK = Path('D:/game/MC/26.3/resourcepacks/Arcana-Resources-1.13.3.zip')
CLIENT = TOOLS.parents[1] / 'arcana/build/client-26.3.jar'
PACK_SHA = '4df6db80b11904784ca1504b8abb6ad3c79257e3d0699f2c8b0178647bb20e43'
CLIENT_SHA = '4508d006323f24fa02876310c192d739af56516eb259000ac50f0909a68c9a2d'
PAINTING_METADATA_DIR = 'assets/minecraft/textures/painting/moving_paintings/'
GALLERY_METADATA = PAINTING_METADATA_DIR + 'gallery302.png.mcmeta'
GALLERY_METADATA_SHA = '428b6d88356d1a4d312cbf7a033b27fc72f414d2e883f53a10e39ca7e496f2f7'
GALLERY_PROBE_SHA = 'f64def3dfb4cc711f2082a7d65a8fee0ac519df9926d680d8f8ebde52dce114c'
# Only the pinned, positively identified dark-oak wall button dependencies.
PAINTING_FRAME_EVIDENCE = {
    'bowing_in_field70.png.mcmeta': 'a2d738b488c8bbfa53e530290cd0c4af957fed84e9d30b25e7327e5f8fc45a7e',
    'gallery302.png.mcmeta': GALLERY_METADATA_SHA,
    'gambling364.png.mcmeta': '9e8531616896ade3b6b8ea985f86156c5f6128e1719f62e7a47a5478c141da11',
    'gambling_large364.png.mcmeta': '9e8531616896ade3b6b8ea985f86156c5f6128e1719f62e7a47a5478c141da11',
    'group_with_hats_small55.png.mcmeta': 'e574a8bf031bf983d4acc3732234ac5cf30bbfde71e0649d51f133003367605a',
    'man_with_beard92.png.mcmeta': '3eaef7a3a0efa3c01dd4db881e3352b86c4f4b650ae221b398a0c5dd2b84ab0d',
    'opera46.png.mcmeta': 'd2057bac43bb81a71dfb9723d5f882cb72afadc35aa5637ed03ab5a3417b5e91',
    'praying_man47.png.mcmeta': '0e72d3c9347ad77d5fd07ade9a16f9c0ec71004effed3615df836555575a6f5e',
    'red_pious_man56.png.mcmeta': '615e26eb3410124afd7748714d0b1da9620bdaf010737b13fbd4965086fc7433',
    'sitting_portrait96.png.mcmeta': '25025731e26da705408e8db449a9b1b99775de036c8c40aa74dfc07de05dbce1',
    'sitting_priest38.png.mcmeta': 'ec4173010cf04ee49400d88e8b17c1000bfd3aecb54302c86e89ef87f03bc30b',
    'sleeping86.png.mcmeta': '6a7c1863a36802d8fa6d743ec3a725bc3aa7db2fd9495d574c802a6b0edc3b4f',
    'threatening37.png.mcmeta': 'cd66a0f6b8b37dfe0c89b395198adf096c3f621d304eb4e9ae881bc5e450f786',
    'three_gold_cloaks31.png.mcmeta': '81c048f48ff48f882c75db1a177c887c0013ed18b0261145fd96f299200e435e',
    'two_pious_men_gold37.png.mcmeta': 'cd66a0f6b8b37dfe0c89b395198adf096c3f621d304eb4e9ae881bc5e450f786',
    'vertical_dining268.png.mcmeta': '13d595258f540c1d53c25c165d4a95903450fec288866fa9c546bb80f774b74f',
    'woman_sitting_portrait52.png.mcmeta': '01ea0cf57cb9a3468f94ede1b87576756b53b9d0fad00e106974dfca63a66cf3',
    'woman_standing62.png.mcmeta': '0ccf9c12ba59be8d14e808bbe52adbb0d31444e294acfa32ed5268a14e0c6d53',
    'woman_with_lamb75.png.mcmeta': '850ec6e2ce80fb975bebed1f90a3a3b5184440a51de38c6b5bbc7017f6d43378',
    'writing71.png.mcmeta': '5bb305379738fb71682b371d3c57bac946b405358e9712b7bd2b0f46f8417437',
}
VERSION = 5023
LEGACY_BASE_AUDIT = BUILD / 'hub-material-audit.json'
LEGACY_BASE_AUDIT_SHA = 'c70fee228c1efd9122ecafda3fc1767da5dbb8f5d8a33e0b93106d6a220ac372'
LEGACY_NATIVE_EVIDENCE_SHA = '87002901b4baa358ea55e7b4a4786e6b8c5c5e5a4a13031d8ad8b2c62b57872d'
LEGACY_DFU_SCOPE = 'individual_block_state_dfu_only'
AIR = {'air', 'cave_air', 'void_air'}
INTRINSIC_WATER = {'bubble_column', 'kelp', 'kelp_plant', 'seagrass', 'tall_seagrass'}
FLUID_SPRITES = {'water': ('water_still', 'water_flow', 'water_overlay'), 'lava': ('lava_still', 'lava_flow')}
DIAGNOSTIC = (ValueError, KeyError, TypeError, AttributeError, OSError, BadZipFile, IndexError, struct.error, zlib.error, RecursionError)
SIDES = {'down', 'up', 'north', 'south', 'west', 'east'}


@cache
def canonical(raw):
    name, props = parse_state(raw)
    if state_key(name, props) != raw:
        raise ValueError(f'Not a canonical state: {raw!r}')
    return name, props


def hash_bytes(payload):
    return sha256(payload).hexdigest()


def digest(value):
    return hash_bytes(dump(semantic(value)))


def fingerprint(path):
    with path.open('rb') as stream:
        h = sha256()
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    return {'path': str(path.resolve()), 'sha256': h.hexdigest()}


@contextmanager
def pinned_snapshot_archive(path, expected):
    # Check the very stream the ZIP reader uses, not a second open of its path.
    with path.open('rb') as stream:
        if file_digest(stream, 'sha256').hexdigest() != expected:
            raise ValueError(f'Canonical archive SHA-256 mismatch: {path}')
        with ZipFile(stream) as archive:
            yield archive
        stream.seek(0)
        if file_digest(stream, 'sha256').hexdigest() != expected:
            raise ValueError(f'Canonical archive SHA-256 changed during snapshot audit: {path}')


def object_pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f'Duplicate JSON key {key!r}')
        result[key] = value
    return result


def read_json(data):
    obj = json.loads(data.decode('utf-8-sig'), object_pairs_hook=object_pairs)
    if not isinstance(obj, dict):
        raise ValueError('Expected JSON object')
    return obj


def int_positive(n):
    return type(n) is int and n > 0


def rgba_animation_strip(data):
    """Extend the trusted noninterlaced decoder to bounded tall animation sheets."""
    if not data.startswith(b'\x89PNG\r\n\x1a\n') or data[12:16] != b'IHDR':
        raise ValueError('Invalid PNG header')
    width, height, depth, kind, compression, filtering, interlace = struct.unpack_from('>IIBBBBB', data, 16)
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}.get(kind)
    if (not channels or not (0 < width <= 4096 < height <= 65536) or width * height > 8_388_608
            or compression or filtering or interlace or depth not in (1, 2, 4, 8)
            or (depth < 8 and kind not in (0, 3))):
        raise ValueError('Unsupported tall PNG encoding or dimensions')
    offset, compressed, palette = 8, [], []
    while offset + 12 <= len(data):
        size, kind_tag = struct.unpack_from('>I4s', data, offset)
        end = offset + 12 + size
        if end > len(data):
            raise ValueError('Truncated PNG chunk')
        if kind_tag == b'IDAT':
            compressed.append(data[offset + 8:end - 4])
        elif kind_tag in (b'PLTE', b'tRNS'):
            palette.append(data[offset:end])
        elif kind_tag == b'IEND':
            break
        offset = end
    pitch = (width * channels * depth + 7) // 8
    step = (channels * depth + 7) // 8
    expected = height * (pitch + 1)
    stream = zlib.decompressobj()
    raw = stream.decompress(b''.join(compressed), expected + 1)
    if len(raw) != expected or not stream.eof or stream.unused_data:
        raise ValueError('Invalid full animation strip scanlines')

    def chunk(tag, body=b''):
        return struct.pack('>I', len(body)) + tag + body + struct.pack('>I', zlib.crc32(tag + body))

    def normalize_strip(buf, rows):
        header = struct.pack('>IIBBBBB', width, rows, depth, kind, 0, 0, 0)
        strip = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', header) + b''.join(palette) + chunk(b'IDAT', zlib.compress(buf, 1))
        return rgba_png(strip + chunk(b'IEND'))[8:]

    out = bytearray(struct.pack('>II', width, height))
    prev, buf = bytes(pitch), bytearray()
    for y, offset in enumerate(range(0, len(raw), pitch + 1), 1):
        filt, line = raw[offset], bytearray(raw[offset + 1:offset + 1 + pitch])
        if filt not in range(5):
            raise ValueError('Invalid PNG row filter')
        if filt:
            for i, sample in enumerate(line):
                a, b, c = (line[i - step] if i >= step else 0), prev[i], (prev[i - step] if i >= step else 0)
                if filt == 4:
                    da, db, dc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                    predicted = a if da <= db and da <= dc else b if db <= dc else c
                else:
                    predicted = a if filt == 1 else b if filt == 2 else (a + b) // 2
                line[i] = (sample + predicted) & 255
        # All rows are explicitly unfiltered before repacking, so a tile's
        # first scanline retains the effect of its predecessor correctly.
        buf.append(0)
        buf.extend(line)
        prev = line
        if y % 4096 == 0 or y == height:
            out.extend(normalize_strip(buf, len(buf) // (pitch + 1)))
            buf.clear()
    return bytes(out)


@cache
def decode_png(data):
    try:
        return rgba_png(data)
    except (ValueError, struct.error, zlib.error) as primary:
        try:
            return rgba_animation_strip(data)
        except (ValueError, struct.error, zlib.error):
            pass
        # Pillow is optional. Never hash raw bytes as a substitute for pixels.
        if Image is None:
            raise ValueError(f'PNG decoding unresolved: {primary}; Pillow unavailable') from primary
        try:
            with Image.open(BytesIO(data), formats=['PNG']) as image:
                if not (0 < max(image.width, image.height) <= 65536 and 0 < image.width * image.height <= 8_388_608):
                    raise ValueError('PNG dimensions outside the audit limit')
                if image.n_frames != 1 or data[24] > 8:
                    raise ValueError('APNG/16-bit channel conversion is not verified against NativeImage')
                return struct.pack('>II', image.width, image.height) + image.convert('RGBA').tobytes()
        except DIAGNOSTIC as fallback:
            raise ValueError(f'PNG decoding unresolved: {fallback}') from fallback


def animation_value(meta, width, height):
    if 'animation' not in meta:
        return None
    anim = meta['animation']
    if not isinstance(anim, dict):
        raise ValueError('animation section must be an object')
    w, h = anim.get('width'), anim.get('height')
    if 'width' not in anim and 'height' not in anim:
        w = h = min(width, height)
    else:
        w, h = anim.get('width', width), anim.get('height', height)
    timing, interpolate = anim.get('frametime', 1), anim.get('interpolate', False)
    if not all(map(int_positive, (w, h, timing))) or type(interpolate) is not bool or width % w or height % h:
        raise ValueError('Invalid animation frame size, timing, or interpolation')
    n = width // w * (height // h)
    frames = anim.get('frames', list(range(n)))
    if not isinstance(frames, list) or not frames:
        raise ValueError('Empty or invalid animation schedule')
    seq = []
    for frame in frames:
        idx, duration = (frame['index'], frame.get('time', timing)) if isinstance(frame, dict) else (frame, timing)
        if type(idx) is not int or not 0 <= idx < n or not int_positive(duration):
            raise ValueError(f'Invalid animation frame: {frame!r}')
        seq.append([idx, duration])
    # A full-image, frame-zero, single frame does not schedule animation.
    return None if n == 1 and len(seq) == 1 else {'frame_size': [w, h], 'schedule': seq, 'interpolate': interpolate}


class Resources:
    """Renderer-source lookup; intentionally not the old relocating compiler."""

    def __init__(self, client, pack=None):
        self.archives = {'vanilla': client} | ({'pack': pack} if pack else {})
        self.indices = {}
        for layer, archive in self.archives.items():
            names = [info.filename for info in archive.infolist() if not info.is_dir()]
            if len(names) != len(set(names)):
                raise ValueError(f'Duplicate ZIP member in {layer}')
            self.indices[layer] = set(names)
        self.paths = set().union(*self.indices.values())
        self.atlases = {name: self.atlas(name) for name in ('blocks', 'items')}

    @cache
    def layers(self, path):
        return tuple(layer for layer, members in self.indices.items() if path in members)

    @cache
    def read(self, layer, path):
        return ArchCompiler.read((self.archives[layer], path))

    @cache
    def object(self, layer, path):
        return read_json(self.read(layer, path))

    def origin(self, path):
        if not (layers := self.layers(path)):
            raise ValueError(f'Missing resource {path}')
        return layers[-1]

    def atlas(self, name):
        path = f'assets/minecraft/atlases/{name}.json'
        entries = {}
        for layer in self.layers(path):  # getResourceStack low to high; later source wins.
            for rule in self.object(layer, path)['sources']:
                kind = identifier(rule['type'])
                if kind == 'minecraft:directory':
                    directory = rule['source'].rstrip('/') + '/'
                    for member in sorted(self.paths):
                        if not member.startswith('assets/') or not member.endswith('.png'):
                            continue
                        _, ns, folder, relative = member.split('/', 3)
                        if folder == 'textures' and relative.startswith(directory):
                            ref = identifier(ns + ':' + rule['prefix'] + relative[len(directory):-4])
                            entries[ref] = (member, layer)
                elif kind == 'minecraft:single':
                    member = asset(identifier(rule['resource']), 'textures', 'png')
                    if member in self.paths:
                        entries[identifier(rule.get('sprite', rule['resource']))] = (member, layer)
                elif kind == 'minecraft:paletted_permutations':
                    for base in rule['textures']:
                        for suffix in rule['permutations']:
                            entries[identifier(base) + '_' + suffix] = (None, layer)
                else:
                    raise ValueError(f'Unsupported atlas rule in {layer}:{path}: {kind}')
        return entries

    @cache
    def png(self, path):
        layer = self.origin(path)
        layers = list(self.archives)
        meta_path = path + '.mcmeta'
        metadata_layers = [source for source in self.layers(meta_path) if layers.index(source) >= layers.index(layer)]
        meta_layer = metadata_layers[-1] if metadata_layers else None
        raw = self.read(layer, path)
        try:
            pixels = decode_png(raw)
            width, height = struct.unpack_from('>II', pixels)
            meta = self.object(meta_layer, meta_path) if meta_layer else {}
            evidence = {}
            # The unmodified 26.3 codec accepted gallery302's exact raw 1.5
            # as 1. Its RecordCodecBuilder decodes frametime independently
            # of frames; reuse that exact scalar observation only for the
            # hash-pinned sidecars in this model closure. Validate each frame
            # schedule and its image dimensions below; no general coercion.
            sidecar_sha = None
            if meta_layer == 'pack':
                raw_sha = hash_bytes(self.read(meta_layer, meta_path))
                recorded_sha = PAINTING_FRAME_EVIDENCE.get(meta_path.removeprefix(PAINTING_METADATA_DIR))
                moved_painting = (meta_path.startswith('assets/arcana/textures/block/hub_material/')
                                  and raw_sha in PAINTING_FRAME_EVIDENCE.values())
                if raw_sha == recorded_sha or moved_painting:
                    sidecar_sha = raw_sha
            if sidecar_sha:
                animation = meta['animation']
                if (meta.keys() != {'animation'} or animation.keys() != {'frametime', 'frames'}
                        or type(animation['frametime']) is not float or animation['frametime'] != 1.5
                        or not isinstance(animation['frames'], list) or any(type(i) is not int for i in animation['frames'])):
                    raise ValueError('Native frame-time evidence does not match the expected sidecar shape')
                meta = meta | {'animation': animation | {'frametime': 1}}
                evidence['native_metadata_evidence'] = {
                    'codec': 'net.minecraft.client.resources.metadata.animation.AnimationMetadataSection.CODEC',
                    'client_sha256': CLIENT_SHA, 'probe_log_sha256': GALLERY_PROBE_SHA,
                    'probe_sidecar': GALLERY_METADATA, 'probe_sidecar_sha256': GALLERY_METADATA_SHA,
                    'match': 'exact-probe' if meta_path == GALLERY_METADATA else 'same-independent-frametime-field',
                    'sidecar': meta_path, 'sidecar_sha256': sidecar_sha,
                    'raw_frametime': 1.5, 'accepted_default_frame_time': 1,
                }
            texture = meta.get('texture', {})
            if not isinstance(texture, dict):
                raise ValueError('texture section must be an object')
            # Preserve texture section values conservatively; remove defaults
            # known from the 26.3 TextureMetadataSection codec.
            properties = {k: v for k, v in texture.items() if not (k in ('blur', 'clamp') and v is False)}
            normalized_meta = {'animation': animation_value(meta, width, height), 'texture': properties}
            return {'path': path, 'source': layer, 'metadata_source': meta_layer, 'size': [width, height],
                    'file_sha256': hash_bytes(raw), 'rgba_sha256': hash_bytes(pixels),
                    'metadata_sha256': digest(normalized_meta), 'metadata': normalized_meta, **evidence}
        except DIAGNOSTIC as error:
            raise ValueError(f'{layer}:{path}: {error}') from error

    @cache
    def sprite(self, ref):
        if ref == 'minecraft:missingno':
            return {'sprite': ref, 'source': 'engine', 'atlas': 'blocks', 'rgba_sha256': 'engine:missingno',
                    'metadata_sha256': None}
        # MaterialBaker.bake searches the item atlas first, then the block atlas.
        for atlas in ('items', 'blocks'):
            if ref in self.atlases[atlas]:
                path, rule_layer = self.atlases[atlas][ref]
                if path is None:
                    raise ValueError(f'Unsupported generated atlas sprite {ref} ({atlas})')
                return self.png(path) | {'sprite': ref, 'atlas': atlas, 'atlas_rule_source': rule_layer}
        raise ValueError(f'Sprite has no 26.3 atlas entry: {ref}')

    @cache
    def root(self, layer, path):
        root = self.object(layer, path)
        if not root.keys() <= {'variants', 'multipart', 'comment', 'credit', '__comment'} or not (
                'variants' in root or 'multipart' in root):
            raise ValueError(f'Unrecognized blockstate definition {layer}:{path}')
        selectors = tuple((parse_props(key), key, val) for key, val in root.get('variants', {}).items())
        return selectors, root.get('multipart')

    def select(self, name, props, domains):
        path = asset(name, 'blockstates', 'json')
        for layer in reversed(self.layers(path)):
            selectors, multipart = self.root(layer, path)
            hits = [(key, val) for pred, key, val in selectors if all(props.get(k) == v for k, v in pred.items())]
            if len(hits) > 1:
                raise ValueError(f'Overlapping selectors at {layer}:{path}: {[k for k, _ in hits]}')
            if hits:  # The engine installs the first variant before filling gaps with multipart.
                key, val = hits[0]
                return layer, key, 'variant', [(None, val)], val
            if multipart is not None:
                if not multipart:
                    raise ValueError(f'Empty multipart definition {layer}:{path}')
                pieces = [(i, part['apply']) for i, part in enumerate(multipart)
                          if condition(part.get('when', {}), props, domains)]
                return layer, None, 'multipart', pieces, multipart[0]['apply']
        return None, None, 'missing-definition', [], None

    @cache
    def model(self, ref, parents=()):
        if ref in parents:
            raise ValueError(f'Model parent cycle: {parents + (ref,)}')
        if ref in BUILTIN_MODELS:
            raise ValueError(f'Non-cuboid builtin model {ref}')
        path = asset(ref, 'models', 'json')
        layer = self.origin(path)
        model = self.object(layer, path)
        ignored = {'display', 'gui_light', 'gui', 'texture_size', 'groups', 'credit', 'comment', '__comment'}
        unknown = model.keys() - ignored - {'parent', 'elements', 'textures', 'ambientocclusion'}
        if unknown:
            raise ValueError(f'Unrecognized cuboid model fields at {path}: {sorted(unknown)}')
        if parent := model.get('parent'):
            elements, slots, ao, lineage = self.model(identifier(parent), (*parents, ref))
        else:
            elements, slots, ao, lineage = (), {}, True, ()
        return (model.get('elements', elements), slots | model.get('textures', {}),
                model.get('ambientocclusion', ao), ((path, layer), *lineage))

    def material(self, slot, slots):
        # The face's entire string is a slot name with an optional '#'. In
        # particular, archived wall_torch's raw "3" is NOT sprite minecraft:3.
        path = []
        key = slot.removeprefix('#')
        while key in slots:
            if key in path:
                raise ValueError('Texture slot cycle: ' + ' -> '.join((*path, key)))
            path.append(key)
            val = slots[key]
            if isinstance(val, str) and val.startswith('#'):
                key = val[1:]
            else:
                force = False
                if isinstance(val, dict):
                    if val.keys() - {'sprite', 'force_translucent'} or type(val.get('force_translucent', False)) is not bool:
                        raise ValueError(f'Unsupported sprite material: {val!r}')
                    force = val.get('force_translucent', False)
                    val = val['sprite']
                sprite = self.sprite(identifier(val))
                return sprite, (sprite['atlas'], sprite['rgba_sha256'], sprite['metadata_sha256'], force)
        raise ValueError(f'Missing texture slot {slot!r} (chain {path!r})')

    @cache
    def cuboid(self, ref):
        elements, slots, ao, lineage = self.model(ref)
        geometry, surfaces, dependencies, bare = [], [], {}, set()
        for i, elem in enumerate(elements):
            ignored = {'name', '__comment', 'comment', 'credit'}
            if unexpected := elem.keys() - ignored - {'from', 'to', 'faces', 'rotation', 'shade', 'light_emission', 'shade_direction_override'}:
                raise ValueError(f'Unknown element fields at {ref}: {sorted(unexpected)}')
            start, end = elem['from'], elem['to']
            if len(start) != 3 or len(end) != 3 or any(type(v) not in (float, int) or not -16 <= v <= 32 for v in (*start, *end)):
                raise ValueError(f'Invalid cuboid coordinates at {ref}:{i}')
            shape = {'from': start, 'to': end, 'shade': elem.get('shade', True), 'light_emission': elem.get('light_emission', 0)}
            if elem.get('shade_direction_override') is not None:
                shape['shade_direction_override'] = elem['shade_direction_override']
            if rot := elem.get('rotation'):
                shape['rotation'] = rotation(rot)
            face_shapes, face_materials = {}, {}
            if not elem['faces'] or not elem['faces'].keys() <= SIDES:
                raise ValueError(f'Invalid cuboid faces at {ref}:{i}')
            for side, face in sorted(elem['faces'].items()):
                if unexpected := face.keys() - {'texture', 'uv', 'rotation', 'tintindex', 'cullface', '__comment'}:
                    raise ValueError(f'Unknown face fields at {ref}:{i}:{side}: {sorted(unexpected)}')
                cull = face.get('cullface') or None
                turn = face.get('rotation', 0)
                if turn not in (0, 90, 180, 270) or (cull is not None and cull not in SIDES):
                    raise ValueError(f'Invalid face rotation/cull at {ref}:{i}:{side}')
                tex = face['texture']
                if not tex.startswith('#'):
                    bare.add(tex)
                sprite, material = self.material(tex, slots)
                dependencies[sprite['sprite']] = sprite
                face_shapes[side] = [face.get('uv', default_uv(side, start, end)), turn, face.get('tintindex', -1), cull]
                face_materials[side] = material
            shape['faces'] = face_shapes
            geometry.append(shape)
            surfaces.append(face_materials)
        if 'particle' in slots:
            sprite, particle = self.material('particle', slots)
            dependencies[sprite['sprite']] = sprite
        else:
            particle = ('blocks', 'engine:missingno', None, False)
        return {'ref': ref, 'lineage': lineage, 'sprites': dependencies, 'bare_face_slots': sorted(bare),
                'geometry': digest([ao, geometry]), 'faces': digest(surfaces), 'particle': digest(particle),
                'face_rgba': digest([{key: val[1] for key, val in face.items()} for face in surfaces]),
                'face_metadata': digest([{key: val[2] for key, val in face.items()} for face in surfaces]),
                'quads': sum(len(e['faces']) for e in elements),
                'tint_indices': sorted({face[2] for elem in geometry for face in elem['faces'].values() if face[2] >= 0})}


def rotation(raw):
    if not isinstance(raw, dict) or not raw.keys() <= {'origin', 'angle', 'axis', 'rescale', 'x', 'y', 'z'}:
        raise ValueError(f'Unknown element rotation: {raw!r}')
    return {'rescale': False} | raw


def condition(when, props, domains):
    # Validate every branch, even a short-circuited one, against the native
    # property domain. Do not treat an unknown property or value as merely false.
    def validate(node):
        for key, val in node.items():
            if key in ('OR', 'AND'):
                if not isinstance(val, list) or not val:
                    raise ValueError(f'Invalid multipart operator {key}')
                for term in val:
                    validate(term)
            else:
                val = str(val).lower() if type(val) is bool else val
                if not set(val.removeprefix('!').split('|')) <= domains.get(key, set()):
                    raise ValueError(f'Multipart property/value is not native: {key}={val}')
    validate(when)
    return matches_condition(when, props)


def selected_signature(resources, name, props, domains, quiet_missing=False):
    layer, selector, dispatch, parts, particle_node = resources.select(name, props, domains)
    if layer is None and not quiet_missing:
        raise ValueError(f'No selected 26.3 blockstate definition for {state_key(name, props)}')
    selected, models = [], {}
    for part_index, part in parts:
        choices = part if isinstance(part, list) else [part]
        if not choices:
            raise ValueError('Empty weighted variant')
        row = []
        for choice in choices:
            if choice.keys() - {'model', 'x', 'y', 'z', 'uvlock', 'weight'}:
                raise ValueError(f'Unsupported blockstate model node: {choice!r}')
            ref = identifier(choice['model'])
            angles = {axis: choice.get(axis, 0) for axis in 'xyz'}
            lock, weight = choice.get('uvlock', False), choice.get('weight', 1)
            if (any(type(turn) is not int or turn % 90 for turn in angles.values())
                    or type(lock) is not bool or not int_positive(weight)):
                raise ValueError(f'Invalid blockstate model node: {choice!r}')
            if ref not in models:
                models[ref] = resources.cuboid(ref)
            row.append({'model': ref, **{axis: turn % 360 for axis, turn in angles.items()}, 'uvlock': lock, 'weight': weight})
        selected.append({'multipart_index': part_index, 'choices': row})
    # Preserve weighted choice order and literal weights: distributions alone
    # do not reproduce position-seeded weighted selection. Multipart indices
    # are evidence only; selected part ordering and multiplicity are semantic.
    def channel(*fields):
        return digest([dispatch, [[[m['x'], m['y'], m['z'], m['uvlock'], m['weight'],
                                    *(models[m['model']][field] for field in fields)]
                                   for m in part['choices']] for part in selected]])
    particle_ref, particle = None, None
    if particle_node is not None:
        first = particle_node[0] if isinstance(particle_node, list) else particle_node
        particle_ref = identifier(first['model'])
        particle = models.setdefault(particle_ref, resources.cuboid(particle_ref))['particle']
    channels = {k: channel(*fields) for k, fields in {
        'geometry-or-dispatch': ('geometry',), 'faces-or-dispatch': ('faces',),
        'pixels-or-dispatch': ('face_rgba',), 'texture-metadata-or-dispatch': ('face_metadata',),
    }.items()}
    channels['particle'] = particle
    channels['full'] = digest(channels)
    return {'definition': asset(name, 'blockstates', 'json') if layer else None, 'definition_source': layer,
            'selector': selector, 'dispatch': dispatch, 'selected': selected, 'models': models,
            'effective_particle_model': particle_ref, 'signatures': channels}


# 26.3 BlockEntityRenderers registrations; direct texture families are distinct
# from context-dependent payload geometry, external skins, or displayed items.
BE_EXACT = {
    'beacon': ('BeaconRenderer', ('entity/beacon/beacon_beam.png',), 'beam level and color segments'),
    'bell': ('BellRenderer', ('entity/bell/bell_body.png',), 'swing direction and timer'),
    'conduit': ('ConduitRenderer', ('entity/conduit/',), 'active state, facing and stage'),
    'enchanting_table': ('EnchantTableRenderer', ('entity/enchantment/enchanting_table_book.png',), 'book animation'),
    'lectern': ('LecternRenderer', ('entity/enchantment/enchanting_table_book.png',), 'book presence and animation'),
    'end_portal': ('TheEndPortalRenderer', ('entity/end_portal/end_portal.png', 'environment/end_sky.png'), 'portal culling and shader'),
    'end_gateway': ('TheEndGatewayRenderer', ('entity/end_portal/', 'environment/end_sky.png'), 'portal shader and beam'),
    'decorated_pot': ('DecoratedPotRenderer', ('entity/decorated_pot/',), 'sherd patterns and wobble'),
    'campfire': ('CampfireRenderer', (), 'displayed cooking item stacks'),
    'soul_campfire': ('CampfireRenderer', (), 'displayed cooking item stacks'),
    'moving_piston': ('PistonHeadRenderer', (), 'carried block / head state and interpolation'),
    'spawner': ('SpawnerRenderer', (), 'displayed mob/appearance from block-entity data'),
    'trial_spawner': ('TrialSpawnerRenderer', (), 'displayed mob/appearance from block-entity data'),
    'vault': ('VaultRenderer', (), 'displayed item stack'),
    'suspicious_sand': ('BrushableBlockRenderer', (), 'displayed excavated item stack'),
    'suspicious_gravel': ('BrushableBlockRenderer', (), 'displayed excavated item stack'),
    'structure_block': ('BlockEntityWithBoundingBoxRenderer', (), 'debug geometry only'),
    'test_instance_block': ('TestInstanceRenderer', (), 'debug geometry only'),
}
PAYLOADS = {'CampfireRenderer', 'PistonHeadRenderer', 'SpawnerRenderer', 'TrialSpawnerRenderer',
            'VaultRenderer', 'BrushableBlockRenderer', 'SkullBlockRenderer', 'ShelfRenderer'}


def be_renderer(path):
    if path in BE_EXACT:
        return BE_EXACT[path]
    if path in {'chest', 'trapped_chest', 'ender_chest'} or path.endswith('copper_chest'):
        return 'ChestRenderer', ('entity/chest/',), 'single/left/right material, seasonal selection, lid interpolation'
    if path == 'shulker_box' or path.endswith('_shulker_box'):
        return 'ShulkerBoxRenderer', ('entity/shulker/',), 'shell opening and dye'
    if path.endswith(('_sign', '_wall_sign', '_hanging_sign', '_wall_hanging_sign')):
        hanging = 'hanging_sign' in path
        return ('HangingSignRenderer' if hanging else 'StandingSignRenderer',
                ('entity/signs/hanging/' if hanging else 'entity/signs/',), 'wood, two sides, glyphs and glow')
    if path.endswith(('_banner', '_wall_banner')):
        return 'BannerRenderer', ('entity/banner/',), 'base color, block-entity patterns and movement'
    if path.endswith(('_head', '_skull')) and not path.startswith('piston_'):
        return ('SkullBlockRenderer', ('entity/skeleton/', 'entity/zombie/', 'entity/creeper/', 'entity/enderdragon/', 'entity/piglin/'),
                'skull family, animation, or supplied player skin')
    if path.endswith('copper_golem_statue'):
        return 'CopperGolemStatueBlockRenderer', ('entity/copper_golem/',), 'variant and pose'
    if path.endswith('_shelf'):
        return 'ShelfRenderer', (), 'displayed item stacks'
    return None


def fluid_of(path, waterlogged, has_fluid_state):
    if path == 'lava':
        return 'lava'
    if waterlogged or path in INTRINSIC_WATER or path == 'water':
        return 'water'
    return 'unverified' if has_fluid_state else None


@cache
def fluid_dependencies(vanilla, overlay, fluid):
    if fluid == 'unverified':
        return {'type': 'fluid-tessellator', 'fluid': fluid, 'direct_effect': 'unresolved',
                'reason': 'Native registry gives a fluid-bearing default but no exact fluid mapping is established'}
    entries = []
    for kind, sprite in zip(('still', 'flowing', 'neighbor-overlay'), FLUID_SPRITES[fluid]):
        ref = 'minecraft:block/' + sprite
        try:
            a, b = vanilla.sprite(ref), overlay.sprite(ref)
            if a['atlas'] != 'blocks' or b['atlas'] != 'blocks':
                raise ValueError('FluidModel requires a block-atlas sprite')
            diff = [key for key in ('rgba_sha256', 'metadata_sha256') if a[key] != b[key]]
            entries.append({'resource': ref, 'role': kind, 'status': 'changed' if diff else 'unchanged',
                            'channels': diff, 'vanilla': a, 'archive_overlay': b})
        except DIAGNOSTIC as error:
            entries.append({'resource': ref, 'role': kind, 'status': 'unresolved', 'reason': str(error)})
    flags = {e['status'] for e in entries}
    return {'type': 'fluid-tessellator', 'engine': 'FluidStateModelSet / FluidRenderer', 'fluid': fluid,
            'direct_effect': 'unresolved' if 'unresolved' in flags else 'changed' if 'changed' in flags else 'unchanged',
            'dependencies': entries, 'extent': 'Fluid heights, neighboring occlusion, and water tint are not statically reconstructed'}


@cache
def renderer_dependencies(vanilla, overlay, renderer, prefixes, inputs):
    def match(path):
        return any(path.startswith('assets/minecraft/textures/' + p) if p.endswith('/') else
                   path in {'assets/minecraft/textures/' + p, 'assets/minecraft/textures/' + p + '.mcmeta'}
                   for p in prefixes)
    base_paths = sorted(p for p in vanilla.paths if p.endswith('.png') and match(p))
    pack_paths = sorted(p for p in overlay.indices.get('pack', ()) if match(p))
    entries = []
    for member in sorted({p.removesuffix('.mcmeta') for p in pack_paths}):
        try:
            a = vanilla.png(member) if member in vanilla.paths else None
            b = overlay.png(member)
            diff = a is None or any(a[k] != b[k] for k in ('rgba_sha256', 'metadata_sha256'))
            entries.append({'path': member, 'status': 'changed' if diff else 'unchanged', 'vanilla': a, 'archive_overlay': b})
        except DIAGNOSTIC as error:
            entries.append({'path': member, 'status': 'unresolved', 'reason': str(error)})
    flags = {x['status'] for x in entries}
    return {'type': 'block-entity-renderer', 'engine': renderer, 'runtime_inputs': inputs,
            'known_vanilla_texture_files': base_paths, 'pack_direct_texture_overlap': pack_paths, 'dependencies': entries,
            'direct_effect': ('unresolved' if 'unresolved' in flags else 'changed' if 'changed' in flags else 'unchanged'),
            'payload_extent': ('payload-dependent exact assets not determined by block state' if renderer in PAYLOADS
                               else 'runtime animation/pose not statically reconstructed')}


def static_compare(a, b):
    av, bv = a['signatures'], b['signatures']
    fields = [ch for ch in av if ch != 'full' and av[ch] != bv[ch]]
    if not fields:
        return 'unchanged', 'static-model-and-particle', []
    if fields == ['particle']:
        return 'changed', 'particle-only', fields
    extent = 'static-geometry-or-dispatch' if 'geometry-or-dispatch' in fields else 'static-surface-material'
    return 'changed', extent, fields


def load_registry(registry):
    if (registry.get('schema'), registry.get('minecraft'), registry.get('data_version')) != (
            'arcana-vanilla-block-states-v1', '26.3', VERSION):
        raise ValueError('Expected the exact native 26.3 registry export')
    blocks = registry['blocks']
    states = set()
    for name, block in blocks.items():
        values = block['states']
        if not name.startswith('minecraft:') or not values or not isinstance(values, list) or block['default_state'] not in values:
            raise ValueError(f'Invalid native registry record: {name}')
        for raw in values:
            if canonical(raw)[0] != name or raw in states:
                raise ValueError(f'Invalid or duplicate native state: {raw}')
            states.add(raw)
    if len(states) != registry['state_count']:
        raise ValueError('Native registry state count does not reconcile')
    return blocks, states


def normalize(raw, version, blocks, states):
    return normalize_parsed(raw, *canonical(raw), version, blocks, states)


def normalize_parsed(raw, name, props, version, blocks, states):
    if not name.startswith('minecraft:'):
        return None, 'outside-vanilla-domain'
    # Checked against pinned client DataFixers registrations. All recognized
    # targets still have to exist exactly in the native registry export.
    for old, new, cut in (('grass_path', 'dirt_path', 2680), ('grass', 'short_grass', 3692)):
        if name == 'minecraft:' + old:
            target = 'minecraft:' + new
            if version is not None and version < cut and not props and target in states:
                return target, f'DataFixers LegacyBlockRenameFix {cut}; exact native target verified'
            return None, f'Legacy name requires matching older DataVersion and native target ({cut})'
    if name == 'minecraft:cauldron' and ('level' in props or (version is not None and version < 2679)):
        levels = {'0': 'minecraft:cauldron', **{str(n): f'minecraft:water_cauldron[level={n}]' for n in (1, 2, 3)}}
        target = levels.get(props.get('level', '0'))
        if version is not None and version < 2679 and props.keys() <= {'level'} and target in states:
            return target, 'DataFixers CauldronRenameFix 2679; exact native target verified'
        return None, 'Cauldron legacy level is invalid, unversioned, or outside the DFU version window'
    if raw in states:
        return raw, 'exact native state membership (not a full historical chunk DFU replay)'
    block = blocks.get(name)
    if block and version == VERSION:
        default = canonical(block['default_state'])[1]
        target = state_key(name, default | props)
        if target in states:
            return target, 'current-version native default supplies omitted properties'
    if block:
        return None, ('historical or unversioned properties cannot distinguish the exact native state'
                      if version != VERSION else 'property values or keys not present in the current registry')
    return None, 'unrecognized native block identifier; no verified legacy mapping'


def coordinate(value):
    return isinstance(value, list) and len(value) == 3 and all(type(c) is int for c in value)


def snapshot_form_kind(raw, form):
    """Verify the typed NBT projection matches its canonical state before using it."""
    encoding = form.get('encoding')
    common = {'encoding', 'cells', 'example'}
    if encoding in ('string', 'wrapped_string') and form.keys() == common | {'text'}:
        if type(form['text']) is str and parse_palette_state(form['text'])[0] == raw:
            return 'current'
    elif encoding == 'compound' and form.keys() == common | {'name', 'name_key', 'properties', 'properties_key'}:
        name, key, props, prop_key = (form[k] for k in ('name', 'name_key', 'properties', 'properties_key'))
        if (type(name) is str and key in ('Name', 'name', 'id', 'Id')
                and isinstance(props, list) and prop_key in (None, 'Properties', 'properties')
                and (prop_key is not None or not props)
                and all(isinstance(p, list) and len(p) == 2 and all(type(v) is str for v in p) for p in props)
                and len(dict(props)) == len(props)):
            # A compound with no Properties key may be carrying an inline state
            # string. The physical scanner can account for it, but neither known
            # compound codec interprets such a string as a block identifier.
            text = name if prop_key is None else state_key(name, dict(props))
            canonical_text, parsed_name, parsed_props = parse_palette_state(text)
            if canonical_text == raw and (prop_key is None or (parsed_name == name and parsed_props == dict(props))):
                if '[' not in name and key == 'id' and prop_key in (None, 'properties'):
                    return 'current'
                if '[' not in name and key == 'Name' and prop_key in (None, 'Properties'):
                    return 'legacy'
                return 'unsupported'
    raise ValueError(f'Typed inventory raw form does not match its canonical state: {raw}')


def normalize_snapshot(raw, version, part, blocks, states):
    kinds = {snapshot_form_kind(raw, form) for form in part['raw_forms']}
    if not raw.startswith('minecraft:'):
        return None, 'outside-vanilla-domain'
    required_kind = 'current' if version == VERSION else 'legacy'
    if kinds != {required_kind}:
        return None, f'Raw palette form is not supported for DataVersion {version}; expected only {required_kind} forms, found {", ".join(sorted(kinds))}'
    _, name, props = parse_palette_state(raw)
    state, reason = normalize_parsed(raw, name, props, version, blocks, states)
    if version < VERSION and state is None:
        reason += '; requires fresh native legacy normalization evidence'
    return state, reason


def inventory_rows(inventory, historical=False, *, snapshot=False):
    if historical:
        # The legacy report only has a DV for a witness, not the whole count.
        reps = inventory.get('representatives', {})
        for key, cells in inventory['states'].items():
            point = reps.get(key, {}).get('pos')
            if not int_positive(cells):
                raise ValueError(f'Invalid historical cells: {key!r}')
            canonical(key)
            yield key, {'cells': cells, 'example': point,
                        'by_version': {'unknown': {'cells': cells, 'example': point,
                                                   'witness_data_version': reps.get(key, {}).get('data_version')}}}
        return
    if inventory.get('schema') != INVENTORY_SCHEMA:
        raise ValueError('Expected arcana-hub-materials-inventory-v1; historical reports must be explicit')
    if (not inventory.get('complete') or (snapshot and inventory['complete'] is not True)
            or inventory.get('read_errors') != [] or inventory.get('sha256_verified_pre_post') is not True):
        raise ValueError('Isolated inventory is incomplete, has read errors, or did not verify its before/after hashes')
    by_dv = Counter()
    for key, row in inventory['states'].items():
        if snapshot:
            canonical_key, name, props = parse_palette_state(key)
            if canonical_key != key:
                raise ValueError(f'Not a canonical state: {key!r}')
        else:
            name, props = canonical(key)
        if not int_positive(row['cells']) or not coordinate(row['example']) or not row['by_version']:
            raise ValueError(f'Invalid inventory row: {key}')
        if row.get('name', name) != name or row.get('properties', props) != props:
            raise ValueError(f'Inventory state/name/property mismatch: {key}')
        subtotal = 0
        for dv, part in row['by_version'].items():
            if not dv.isascii() or not dv.isdecimal() or not 0 < int(dv) <= VERSION or str(int(dv)) != dv:
                raise ValueError(f'Invalid DataVersion {dv!r}: {key}')
            if not int_positive(part['cells']) or not coordinate(part['example']):
                raise ValueError(f'Invalid versioned inventory row: {key}@{dv}')
            if snapshot and 'raw_forms' not in part:
                raise ValueError(f'Snapshot inventory requires typed raw forms: {key}@{dv}')
            if 'raw_forms' in part:
                forms = part['raw_forms']
                if (not isinstance(forms, list) or any(not isinstance(r, dict) or not int_positive(r.get('cells'))
                                                       or not coordinate(r.get('example')) for r in forms)
                        or sum(r['cells'] for r in forms) != part['cells']):
                    raise ValueError(f'Raw form count/coordinate mismatch: {key}@{dv}')
            by_dv[dv] += part['cells']
            subtotal += part['cells']
        if subtotal != row['cells']:
            raise ValueError(f'Per-version cell count does not reconcile: {key}')
        yield key, row
    if (len(inventory['states']) != inventory['occupied_state_count'] or sum(by_dv.values()) != inventory['stored_cells']
            or dict(by_dv) != inventory['cells_by_data_version']):
        raise ValueError('Isolated inventory totals do not reconcile')


def legacy_form_request(raw, dv, index, form):
    """Recreate exact request SNBT from the inventory, preserving property order."""
    name, props = canonical(raw)
    if (form.get('encoding'), form.get('name_key'), form.get('name')) != ('compound', 'Name', name):
        raise ValueError(f'Unsupported raw legacy compound: {raw}@{dv}:{index}')
    if not int_positive(form.get('cells')) or not coordinate(form.get('example')):
        raise ValueError(f'Invalid raw legacy compound occupancy: {raw}@{dv}:{index}')
    prop_key = form.get('properties_key')
    properties = form['properties']
    if (prop_key not in (None, 'Properties') or not isinstance(properties, list) or (prop_key is None and properties)
            or any(not isinstance(pair, list) or len(pair) != 2 or type(pair[0]) is not str or type(pair[1]) is not str
                   for pair in properties) or len(dict(properties)) != len(properties) or dict(properties) != props):
        raise ValueError(f'Raw legacy compound does not match its canonical key: {raw}@{dv}:{index}')
    fields = [f'Name:{json.dumps(name)}']
    if prop_key == 'Properties':
        fields.append('Properties:{' + ','.join(f'{key}:{json.dumps(value)}' for key, value in properties) + '}')
    return {'key': f'{dv}:{index}:{raw}', 'data_version': int(dv), 'snbt': '{' + ','.join(fields) + '}',
            'example': form['example'], 'cells': form['cells']}


def legacy_native_state(case, blocks, states):
    """Check the reported current compound against the actual registry state."""
    snbt = re.fullmatch(r'\{id:"(minecraft:[a-z0-9_./-]+)"(?:,properties:\{([^{}]*)\})?\}', case['normalized_snbt'])
    if not snbt:
        raise ValueError(f'Unsupported native normalized SNBT: {case["key"]}')
    name, fields = snbt.groups()
    props = {}
    if fields:
        for field in fields.split(','):
            entry = re.fullmatch(r'([a-z0-9_]+):"([a-z0-9_+.-]+)"', field)
            if not entry or entry[1] in props:
                raise ValueError(f'Invalid native normalized SNBT property: {case["key"]}')
            props[entry[1]] = entry[2]
    target = case['native_state']
    if type(target) is not str or target not in states:
        raise ValueError(f'Native DFU result is not in the 26.3 registry: {case["key"]}')
    # The probe uses the native current-state reader; properties absent in its
    # post-DFU compound are interpreted using the verified native defaults.
    checked, _ = normalize(state_key(name, props), VERSION, blocks, states)
    if checked != target:
        raise ValueError(f'Normalized SNBT and native state disagree: {case["key"]}')
    return target


def legacy_case_index(rows, required_fields, source):
    if not isinstance(rows, list) or not rows:
        raise ValueError(f'Empty or invalid legacy {source} cases')
    result = {}
    for case in rows:
        if (not isinstance(case, dict) or case.keys() != required_fields or type(case['data_version']) is not int
                or type(case['key']) is not str or type(case['snbt']) is not str or case['key'] in result):
            raise ValueError(f'Invalid or duplicate legacy {source} case')
        result[case['key']] = case
    return result


def validate_legacy_pair(inventory, baseline, requests, evidence, blocks, states, basis, base_sha):
    """Fail closed unless every occupied legacy form and engine result is bound."""
    ih = basis['inventory']['sha256']
    if (requests.get('schema') != 'arcana-legacy-material-state-input-v1'
            or requests.get('inventory_sha256') != ih or requests.get('audit_sha256') != base_sha
            or type(requests.get('unrepresented_legacy_cells')) is not int or requests['unrepresented_legacy_cells'] != 0
            or evidence.get('schema') != 'arcana-legacy-material-state-evidence-v1'
            or evidence.get('minecraft') != '26.3' or type(evidence.get('target_data_version')) is not int
            or evidence['target_data_version'] != VERSION):
        raise ValueError('Legacy pair schema, coverage, or source digest mismatch')
    if any(r.get('scope') != LEGACY_DFU_SCOPE or r.get('candidate_write_authority') is not False for r in (requests, evidence)):
        raise ValueError('Legacy pair must be read-only individual-block-state DFU evidence')
    if (baseline.get('schema') != 'arcana-hub-material-audit-v1'
            or baseline['basis'].get('inventory_kind') != 'isolated-post-1.6'
            or baseline['basis'].get('native_data_version') != VERSION
            or any(baseline['basis'][x]['sha256'] != basis[x]['sha256']
                   for x in ('inventory', 'archive', 'vanilla_client', 'native_registry'))
            or baseline['raw_states'].keys() != inventory['states'].keys()):
        raise ValueError('Legacy base audit does not match the exact inventory and current comparison basis')
    req = legacy_case_index(requests['cases'], {'key', 'data_version', 'snbt', 'cells', 'example'}, 'request')
    ev = legacy_case_index(evidence['cases'], {'key', 'data_version', 'snbt', 'normalized_snbt', 'native_state'}, 'evidence')
    expected, buckets = {}, {}
    for raw, row in inventory_rows(inventory):
        prior = baseline['raw_states'][raw]
        if (prior['cells'] != row['cells'] or prior['example'] != row['example']
                or prior['by_version'].keys() != row['by_version'].keys()):
            raise ValueError(f'Legacy base audit occupancy mismatch: {raw}')
        for dv, part in row['by_version'].items():
            before = prior['by_version'][dv]
            if any(before.get(key) != value for key, value in part.items()):
                raise ValueError(f'Legacy base raw form or occupancy mismatch: {raw}@{dv}')
            if (not raw.startswith('minecraft:') or int(dv) >= VERSION or before['status'] != 'unresolved'
                    or before['canonical_state'] is not None):
                continue
            if normalize(raw, int(dv), blocks, states)[0] is not None:
                raise ValueError(f'Legacy pair must not replace a proven normalization: {raw}@{dv}')
            forms = part['raw_forms']
            if not forms or sum(f['cells'] for f in forms) != part['cells']:
                raise ValueError(f'Legacy case coverage does not reconcile: {raw}@{dv}')
            bucket = buckets.setdefault((raw, dv), [])
            for index, form in enumerate(forms):
                case = legacy_form_request(raw, dv, index, form)
                expected[case['key']] = case
                bucket.append(case['key'])
    if req.keys() != expected.keys() or ev.keys() != expected.keys():
        raise ValueError('Legacy pair has missing or extra raw state, DataVersion, or form-index cases')
    mapped = {}
    for (raw, dv), keys in buckets.items():
        cases, targets = [], set()
        for key in keys:
            expected_case, requested, answered = expected[key], req[key], ev[key]
            if (not int_positive(requested['cells']) or not coordinate(requested['example'])
                    or requested != expected_case or any(answered[field] != requested[field] for field in ('key', 'data_version', 'snbt'))):
                raise ValueError(f'Legacy request/evidence differs from exact inventory form or occupancy: {key}')
            targets.add(legacy_native_state(answered, blocks, states))
            cases.append(requested | answered)
        if len(targets) != 1:
            raise ValueError(f'Legacy forms normalize to different states: {raw}@{dv}')
        mapped[raw, dv] = {'canonical_state': next(iter(targets)), 'cases': cases,
                           'cells': sum(r['cells'] for r in cases), 'candidate_write_authority': False,
                           'requires_full_chunk_upgrade_proof': True}
    return mapped


class Audit:
    def __init__(self, vanilla, overlay, registry):
        self.vanilla, self.overlay = vanilla, overlay
        self.blocks, self.native_states = load_registry(registry)
        self.model_proofs, self.state_proofs, self.native_proofs = {}, {}, {}

    def model_proof(self, proof):
        result = proof.copy()
        result['models'] = {}
        for ref, model in proof['models'].items():
            h = digest(model)
            self.model_proofs.setdefault(h, model)
            result['models'][ref] = h
        return result

    def classify(self, name, props, block, domains):
        path = name.split(':', 1)[1]
        fluid = fluid_of(path, props.get('waterlogged') == 'true',
                         block.get('has_fluid_state', False) and 'waterlogged' not in props)
        renderer = be_renderer(path) if block.get('has_block_entity') else None
        native = []
        if fluid:
            native.append(fluid_dependencies(self.vanilla, self.overlay, fluid))
        if renderer:
            native.append(renderer_dependencies(self.vanilla, self.overlay, *renderer))
        native_ids = []
        for item in native:
            token = digest(item)
            self.native_proofs.setdefault(token, item)
            native_ids.append(token)
        known_non_cuboid = bool(renderer) or path in AIR | {'structure_void', 'light', 'barrier'}
        results = {}
        for layer, resources in (('vanilla', self.vanilla), ('archive_overlay', self.overlay)):
            try:
                results[layer] = self.model_proof(selected_signature(resources, name, props, domains, known_non_cuboid))
            except DIAGNOSTIC as error:
                results[layer] = {'unresolved': str(error)}
        if any('unresolved' in v for v in results.values()):
            static, extent, channels = 'unresolved', 'static-dependency-unresolved', []
        else:
            static, extent, channels = static_compare(results['vanilla'], results['archive_overlay'])
        direct = {entry['direct_effect'] for entry in native}
        if static == 'unresolved':
            status = static
        elif 'unresolved' in direct or 'changed' in direct:
            status, extent = 'native-render', 'native-render-dependency' if static == 'unchanged' else f'native-render-and-{extent}'
        elif static == 'changed':
            status = 'changed'
        elif native:
            status, extent = 'native-render', 'native-render-direct-assets-unchanged'
        else:
            status = 'unchanged'
        proof = {'static_status': static, 'channels': channels, **results, 'native': native_ids,
                 'native_direct_touch': 'changed' in direct, 'native_direct_unresolved': 'unresolved' in direct,
                 'has_block_entity': block.get('has_block_entity', False)}
        token = digest(proof)
        self.state_proofs.setdefault(token, proof)
        return {'status': status, 'extent': extent, 'proof': token, 'cells': 0, 'example': None, 'by_version': {}}

    def scan(self, inventory, historical=False, legacy=None, *, snapshot=False):
        if legacy is not None and historical:
            raise ValueError('Cannot join exact legacy evidence to a historical inventory')
        if snapshot and (historical or legacy is not None):
            raise ValueError('A workflow snapshot cannot reuse historical counts or archived legacy evidence')
        exact, raw_states, summaries = {}, {}, {}
        remaining_legacy = dict(legacy or {})
        for name, block in sorted(self.blocks.items()):
            domains = defaultdict(set)
            for state in block['states']:
                for key, value in canonical(state)[1].items():
                    domains[key].add(value)
            for state in block['states']:
                exact[state] = self.classify(name, canonical(state)[1], block, domains)
        for raw, source in inventory_rows(inventory, historical, snapshot=snapshot):
            info = {'cells': source['cells'], 'example': source['example'], 'by_version': {}}
            raw_states[raw] = info
            for dv, part in source['by_version'].items():
                if snapshot:
                    state, reason = normalize_snapshot(raw, int(dv), part, self.blocks, self.native_states)
                else:
                    state, reason = normalize(raw, int(dv) if dv != 'unknown' else None, self.blocks, self.native_states)
                legacy_proof = remaining_legacy.pop((raw, dv), None)
                if legacy_proof is not None:
                    if state is not None or part['cells'] != legacy_proof['cells']:
                        raise ValueError(f'Unbound legacy normalization at audit join: {raw}@{dv}')
                    state = legacy_proof['canonical_state']
                    reason = 'Native individual BlockState DFU; visual comparison only, full chunk upgrade not proven'
                status = exact[state]['status'] if state else 'unresolved'
                example = part.get('example')
                info['by_version'][dv] = part | {'canonical_state': state, 'status': status, 'reason': reason}
                bucket = summaries.setdefault(dv, Counter())
                bucket['cells'] += part['cells']
                if legacy_proof is not None:
                    info['by_version'][dv]['legacy_dfu'] = legacy_proof
                    bucket['legacy_full_chunk_upgrade_unproved_cells'] += part['cells']
                if not state:
                    key = 'outside_vanilla' if reason == 'outside-vanilla-domain' else 'unresolved'
                    bucket[key + '_cells'] += part['cells']
                    continue
                out = exact[state]
                if out['example'] is None or (example is not None and example < out['example']):
                    out['example'] = example
                out['cells'] += part['cells']
                current = out['by_version'].setdefault(dv, {'cells': 0, 'example': example, 'raw_states': {}})
                current['cells'] += part['cells']
                if current['example'] is None or (example is not None and example < current['example']):
                    current['example'] = example
                current['raw_states'][raw] = part['cells']
                proof = self.state_proofs[out['proof']]
                bucket[status.replace('-', '_') + '_cells'] += part['cells']
                if proof['native_direct_touch']:
                    bucket['native_render_touched_cells'] += part['cells']
                if proof['native_direct_unresolved']:
                    bucket['native_render_unresolved_cells'] += part['cells']
                if status == 'changed' and out['extent'] == 'particle-only':
                    bucket['particle_only_cells'] += part['cells']
        if remaining_legacy:
            raise ValueError('Legacy evidence contains unmatched audit join cases')
        residues = Counter()
        for values in summaries.values():
            residues.update(values)
        for field in ('changed', 'unchanged', 'unresolved', 'native_render', 'native_render_touched',
                      'native_render_unresolved', 'outside_vanilla', 'particle_only'):
            residues.setdefault(field + '_cells', 0)
        if residues['cells'] != sum(residues[key + '_cells'] for key in (
                'changed', 'unchanged', 'unresolved', 'native_render', 'outside_vanilla')):
            raise ValueError('Final state join cell totals do not reconcile')
        return {'states': exact, 'raw_states': raw_states, 'proofs': self.state_proofs,
                'model_proofs': self.model_proofs, 'native_proofs': self.native_proofs,
                'summary': {'native_registry_states': len(exact), 'native_registry_blocks': len(self.blocks),
                            'classified_native_states': dict(Counter(x['status'] for x in exact.values())),
                            'occupied_native_states': dict(Counter(x['status'] for x in exact.values() if x['cells'])),
                            'occupied_raw_states': len(raw_states), 'residue': residues, 'by_version': summaries}}


def within_build(path, *, must_exist, snapshot=False):
    root = BUILD.resolve(strict=snapshot)
    if snapshot and (not root.is_dir() or root.as_posix() != BUILD.as_posix()):
        raise ValueError(f'Expected the existing canonical snapshot report directory: {BUILD}')
    value = path.resolve(strict=must_exist)
    if not value.is_relative_to(root) or value.suffix != '.json':
        raise ValueError(f'Expected a JSON path under audit build directory: {path}')
    return value


def run(inventory_path, registry_path, output=None, historical=False, legacy_requests=None, legacy_evidence=None,
        *, snapshot_world=None, snapshot_inventory_sha256=None):
    """Audit the CLI inputs or a caller-locked workflow copy with a fresh inventory pin."""
    if (legacy_requests is None) != (legacy_evidence is None):
        raise ValueError('--legacy-requests and --legacy-evidence must be supplied together')
    if historical and legacy_requests is not None:
        raise ValueError('Legacy evidence is not available for historical count-only inventories')
    if (snapshot_world is None) != (snapshot_inventory_sha256 is None):
        raise ValueError('snapshot_world and snapshot_inventory_sha256 must be supplied together')
    snapshot = snapshot_world is not None
    if snapshot and (historical or legacy_requests is not None):
        raise ValueError('A workflow snapshot cannot reuse historical counts or archived legacy evidence')
    if snapshot and (type(snapshot_inventory_sha256) is not str or not re.fullmatch(r'[0-9a-f]{64}', snapshot_inventory_sha256)):
        raise ValueError('Expected the workflow snapshot inventory SHA-256 as lowercase hexadecimal')
    if output is None:
        output = BUILD / ('hub-material-audit-workflow.json' if snapshot else 'hub-material-audit-with-legacy.json'
                          if legacy_requests else 'hub-material-audit-native.json')
    receipt = {'schema': 'arcana-hub-material-audit-v1'}
    if not snapshot:
        for path, expected in ((PACK, PACK_SHA), (CLIENT, CLIENT_SHA)):
            if fingerprint(path)['sha256'] != expected:
                raise ValueError(f'Canonical archive SHA-256 mismatch: {path}')
    registry_path = within_build(registry_path, must_exist=True, snapshot=snapshot)
    inventory_path = within_build(inventory_path, must_exist=True, snapshot=snapshot)
    output = within_build(output, must_exist=False, snapshot=snapshot)
    if output in {registry_path, inventory_path} or not output.name.startswith('hub-material'):
        raise ValueError('Output must be a separate hub-material*.json report')
    if snapshot and output.exists():
        raise ValueError(f'Workflow snapshot output must be a fresh report: {output}')
    registry_raw, inventory_raw = registry_path.read_bytes(), inventory_path.read_bytes()
    inventory_sha = hash_bytes(inventory_raw)
    if snapshot and inventory_sha != snapshot_inventory_sha256:
        raise ValueError('Workflow snapshot inventory SHA-256 mismatch')
    registry, inventory = read_json(registry_raw), read_json(inventory_raw)
    if snapshot:
        if inventory.get('world_role') != WORKFLOW_WORLD_ROLE or inventory.get('dimension') != DIMENSION:
            raise ValueError('Inventory world role or dimension is not that of a Hub material workflow candidate')
        world = validate_workflow_world(snapshot_world)
        if inventory.get('world') != world.as_posix():
            raise ValueError('Inventory provenance does not match the exact canonical workflow snapshot world')
    elif inventory.get('world_role') == WORKFLOW_WORLD_ROLE:
        raise ValueError('Workflow candidate inventories require explicit snapshot world and SHA-256 pins')
    elif not historical:
        world = Path(inventory['world'])
        if (world.parent.parent != TOOLS.parents[1] or world.name != 'world' or not re.fullmatch(
                r'fabric-hub(?:16|17)-(?:reopen|stage|candidate)-[a-z0-9_\-]+', world.parent.name)
                or inventory.get('dimension') != DIMENSION):
            raise ValueError('Inventory provenance is not an isolated Hub post-1.6 candidate under this workspace')
    receipt['basis'] = {'archive': {'path': str(PACK.resolve()), 'sha256': PACK_SHA},
                        'vanilla_client': {'path': str(CLIENT.resolve()), 'sha256': CLIENT_SHA},
                        'inventory': {'path': str(inventory_path), 'sha256': inventory_sha},
                        'native_registry': {'path': str(registry_path), 'sha256': hash_bytes(registry_raw)},
                        'inventory_kind': ('hub-material-workflow-candidate' if snapshot else
                                           'historical-report' if historical else 'isolated-post-1.6'),
                        'world': inventory.get('world', inventory.get('region_directory')),
                        'world_role': inventory.get('world_role'), 'dimension': inventory.get('dimension'),
                        'regions': inventory.get('region_files') if historical else len(inventory['regions']),
                        'chunks': inventory.get('chunks'), 'native_data_version': VERSION}
    legacy = None
    if legacy_requests is not None:
        request_path = within_build(legacy_requests, must_exist=True)
        evidence_path = within_build(legacy_evidence, must_exist=True)
        base_path = within_build(LEGACY_BASE_AUDIT, must_exist=True)
        protected = {request_path, evidence_path, base_path, (BUILD / 'hub-material-audit-native.json').resolve()}
        if output in protected:
            raise ValueError('Legacy-enabled audit output must not replace its evidence or an earlier audit')
        request_raw, evidence_raw, base_raw = request_path.read_bytes(), evidence_path.read_bytes(), base_path.read_bytes()
        base_sha, evidence_sha = hash_bytes(base_raw), hash_bytes(evidence_raw)
        if base_sha != LEGACY_BASE_AUDIT_SHA or evidence_sha != LEGACY_NATIVE_EVIDENCE_SHA:
            raise ValueError('Legacy base audit or verified native evidence SHA-256 mismatch')
        blocks, states = load_registry(registry)
        legacy = validate_legacy_pair(inventory, read_json(base_raw), read_json(request_raw), read_json(evidence_raw),
                                      blocks, states, receipt['basis'], base_sha)
        del base_raw
        receipt['basis']['legacy_dfu'] = {
            'scope': LEGACY_DFU_SCOPE,
            'base_audit': {'path': str(base_path), 'sha256': base_sha},
            'requests': {'path': str(request_path), 'sha256': hash_bytes(request_raw)},
            'evidence': {'path': str(evidence_path), 'sha256': evidence_sha},
            'cases': sum(len(row['cases']) for row in legacy.values()),
            'raw_version_buckets': len(legacy), 'occupied_cells': sum(row['cells'] for row in legacy.values()),
            'candidate_write_authority': False, 'promotion_authorized': False, 'full_chunk_upgrade_proven': False,
        }
    receipt['scope'] = {'comparison': 'native 26.3 block models and block-state renderer texture dependencies; exact installed overlay',
                        'outside': ['Arcana/other namespace rendering', 'block entity contents, item stacks, mobs and external skins',
                                    'runtime frame/tint/light/occlusion/context simulation', 'inventory item and UI appearance'],
                        'signatures': 'Cuboid projections, ordered weighted/multipart dispatch, whole normalized RGBA and texture metadata, first-choice particle material; not pixel capture',
                        'residue': 'Only occupied stored cells; native-render touches are counted separately and not proof of static restoration',
                        'legacy': 'Exact native membership for stored complete states; only explicit version-gated aliases and current-version native defaults otherwise',
                        'world_access': False, 'migration_authorized': False}
    if legacy is not None:
        receipt['scope']['legacy'] += '; bound individual BlockState DFU cases affect visual comparison only, not full chunk upgrade or promotion'
    if snapshot:
        receipt['scope']['legacy'] += ('; visual comparison only, requires the matching typed palette form '
                                        'and uses only fresh occupied counts')
        receipt['scope'].update(full_chunk_upgrade_proven=False, promotion_authorized=False)
        with pinned_snapshot_archive(PACK, PACK_SHA) as pack, pinned_snapshot_archive(CLIENT, CLIENT_SHA) as client:
            receipt.update(Audit(Resources(client), Resources(client, pack), registry).scan(inventory, snapshot=True))
        payload = dump(receipt)
        with output.open('xb') as stream:
            stream.write(payload)
    else:
        with ZipFile(PACK) as pack, ZipFile(CLIENT) as client:
            receipt.update(Audit(Resources(client), Resources(client, pack), registry).scan(inventory, historical, legacy))
        output.write_bytes(dump(receipt))
    print(output)
    print(json.dumps(receipt['summary'], sort_keys=True))
    return receipt


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--inventory', type=Path, default=BUILD / 'hub-materials-inventory.json')
    parser.add_argument('--native-registry', type=Path, default=BUILD / 'hub-material-vanilla-states.json')
    parser.add_argument('--output', type=Path, help='Defaults to a separate report when legacy evidence is supplied')
    parser.add_argument('--historical-inventory', action='store_true', help='Use the selected old count map as historical evidence only')
    parser.add_argument('--legacy-requests', type=Path, help='Exact legacy BlockState DFU requests, paired with --legacy-evidence')
    parser.add_argument('--legacy-evidence', type=Path, help='Verified native responses for visual comparison only')
    args = parser.parse_args()
    try:
        run(args.inventory, args.native_registry, args.output, args.historical_inventory, args.legacy_requests, args.legacy_evidence)
    except DIAGNOSTIC as error:
        parser.exit(1, str(error) + '\n')


if __name__ == '__main__':
    main()
