"""Generate the approved 1.7.0 Hub material closure; run with python -IB.

The runtime registration maps are inputs, not generated files. Use the
full 26.3 registry-state export to check selectors, including native properties
that affect behavior without affecting a model. No archives are extracted.
"""

import argparse
from collections import Counter, defaultdict
from functools import cache
import hashlib
import json
from math import prod
from pathlib import Path
import struct
import sys
from zipfile import BadZipFile, ZipFile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_hub_decoration_assets import (BUILTIN_MODELS, PROJECT, asset, dump, identifier, matches_condition,
                                         parse_props, parse_state, state_key)
from build_hub_extended_assets import TAG
from build_hub_physical_assets import PhysicalArchive, rgba_png, semantic
from build_hub_restored_assets import options, tag_members, vanilla_object

PREFIX = 'arcana:hub_material/'
MODEL = PREFIX + 'model/'
TEMP_MODEL = 'arcana:hub/model/'
SPRITES = ('arcana:block/hub_material/', 'arcana:item/hub_material/')
MAPS = ('arcana/hub-material-blocks-map.json', 'arcana/hub-material-tiles-map.json')
CIRCUITS_MAP = 'arcana/hub-material-circuits-map.json'
SAMPLES_MAP = 'arcana/hub-material-samples-map.json'
COCOA = 'minecraft:cocoa'
COCOA_POTTERY = PREFIX + 'cocoa_pottery'
OPTIONAL_MAPS = ('arcana/hub-material-surfaces-map.json', CIRCUITS_MAP, 'arcana/hub-material-fixtures-map.json',
                 'arcana/hub-material-plants-map.json', 'arcana/hub-material-pots-map.json', 'arcana/hub-material-utility-map.json',
                 'arcana/hub-material-barrier-map.json', 'arcana/hub-material-saplings-map.json', SAMPLES_MAP)
ITEM_SOURCE_OVERRIDES = {'minecraft:redstone_wire': ('minecraft:redstone', PREFIX + 'redstone_wire'),
                         COCOA: ('minecraft:cocoa_beans', PREFIX + 'cocoa_beans')}
LANG = 'assets/arcana_hub_material/lang'
LOOT = 'data/arcana/loot_table/blocks/hub_material'
OWNED = ('assets/arcana/blockstates/hub_material', 'assets/arcana/models/hub_material/model',
         'assets/arcana/items/hub_material', 'assets/arcana/textures/block/hub_material',
         'assets/arcana/textures/item/hub_material', LANG, LOOT)
PACK = Path('D:/game/MC/26.3/resourcepacks/Arcana-Resources-1.13.3.zip')
CLIENT = PROJECT.parent / 'arcana/build/client-26.3.jar'
PACK_SHA = '4df6db80b11904784ca1504b8abb6ad3c79257e3d0699f2c8b0178647bb20e43'
CLIENT_SHA = '4508d006323f24fa02876310c192d739af56516eb259000ac50f0909a68c9a2d'
STATES = PROJECT / 'build/hub-material-vanilla-states.json'
MISSING = ('missingno', 'minecraft:missingno')
FLUID_MEMBERS = {PREFIX + 'water', PREFIX + 'water_bucket'}
SEPARATE_FILES = {'assets/arcana/blockstates/hub_material/water.json',
                  'assets/arcana/items/hub_material/water_bucket.json',
                  'assets/arcana/blockstates/hub_material/spawner_decoration.json'}
PNG = b'\x89PNG\r\n\x1a\n'


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def strict_json(data):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f'duplicate JSON key {key!r}')
            result[key] = value
        return result

    return json.loads(data, object_pairs_hook=unique)


def verified_input(path, expected):
    with path.open('rb') as stream:
        actual = hashlib.file_digest(stream, 'sha256').hexdigest()
    if actual != expected:
        raise ValueError(f'Expected SHA-256 {expected} for {path}; got {actual}')
    return actual


def relocate(value):
    if isinstance(value, str) and value.startswith(TEMP_MODEL):
        return MODEL + value.removeprefix(TEMP_MODEL)
    if isinstance(value, list):
        return [relocate(child) for child in value]
    if isinstance(value, dict):
        return {key: relocate(child) for key, child in value.items()}
    return value


def native_rgba(data):
    """Reuse the existing fast PNG decoder, falling back for Adam7 and 16-bit PNGs."""
    if not data.startswith(PNG) or len(data) < 33 or data[8:16] != b'\0\0\0\rIHDR':
        raise ValueError('Invalid PNG header')
    width, height, depth, kind, compression, filtering, interlace = struct.unpack_from('>IIBBBBB', data, 16)
    # Animated strips can exceed 4096 pixels in one direction without a large atlas frame.
    max_side, max_pixels = 65536, 4096 * 4096
    if depth != 16 and interlace != 1:
        return rgba_png(data, max_side=max_side, max_pixels=max_pixels)
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}.get(kind)
    if (not channels or not (0 < width <= max_side and 0 < height <= max_side and width * height <= max_pixels)
            or compression or filtering or interlace not in (0, 1) or depth not in (1, 2, 4, 8, 16)
            or (depth < 8 and kind not in (0, 3)) or (depth == 16 and kind == 3)):
        raise ValueError('Unsupported PNG encoding')
    palette, transparency, packed = b'', b'', []
    offset = 8
    while offset + 12 <= len(data):
        size, tag = struct.unpack_from('>I4s', data, offset)
        end = offset + 8 + size
        if end + 4 > len(data):
            raise ValueError('Truncated PNG chunk')
        if tag == b'IDAT':
            packed.append(data[offset + 8:end])
        elif tag == b'PLTE':
            palette = data[offset + 8:end]
        elif tag == b'tRNS':
            transparency = data[offset + 8:end]
        elif tag == b'IEND':
            break
        offset = end + 4
    else:
        raise ValueError('Missing PNG end chunk')
    passes = ((0, 0, 8, 8), (4, 0, 8, 8), (0, 4, 4, 8), (2, 0, 4, 4),
              (0, 2, 2, 4), (1, 0, 2, 2), (0, 1, 1, 2)) if interlace else ((0, 0, 1, 1),)
    passes = [(xs, ys, (len(xs) * channels * depth + 7) // 8)
              for x, y, dx, dy in passes if (xs := range(x, width, dx)) and (ys := range(y, height, dy))]
    expected = sum(len(ys) * (1 + pitch) for _, ys, pitch in passes)
    decoder = zlib.decompressobj()
    raw = decoder.decompress(b''.join(packed), expected + 1)
    if len(raw) != expected or not decoder.eof or decoder.unused_data:
        raise ValueError('Invalid PNG scanline length')
    key = struct.unpack('>' + 'H' * channels, transparency) if kind in (0, 2) and transparency else None
    step, mask = (channels * depth + 7) // 8, (1 << depth) - 1
    output = bytearray(width * height * 4)
    offset = 0
    for xs, ys, pitch in passes:
        prev = bytes(pitch)
        for y in ys:
            filt = raw[offset]
            line = bytearray(raw[offset + 1:offset + 1 + pitch])
            offset += 1 + pitch
            if filt not in range(5):
                raise ValueError('Invalid PNG scanline filter')
            if filt:
                for i in range(pitch):
                    a, b = line[i - step] if i >= step else 0, prev[i]
                    c = prev[i - step] if i >= step else 0
                    if filt == 4:
                        pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                        add = a if pa <= pb and pa <= pc else b if pb <= pc else c
                    else:
                        add = a if filt == 1 else b if filt == 2 else (a + b) // 2
                    line[i] = (line[i] + add) & 255
            prev = line
            for i, x in enumerate(xs):
                if depth < 8:
                    byte, bit = divmod(i * depth, 8)
                    samples = ((line[byte] >> (8 - bit - depth)) & mask,)
                elif depth == 16:
                    samples = struct.unpack_from('>' + 'H' * channels, line, i * step)
                else:
                    samples = tuple(line[i * step:(i + 1) * step])
                values = tuple(s >> 8 if depth == 16 else s * 255 // mask for s in samples)
                if kind == 0:
                    pixel = values * 3 + (0 if samples == key else 255,)
                elif kind == 2:
                    pixel = values + (0 if samples == key else 255,)
                elif kind == 3:
                    index = samples[0]
                    if index * 3 + 3 > len(palette):
                        raise ValueError('Invalid PNG palette index')
                    pixel = (*palette[index * 3:index * 3 + 3], transparency[index] if index < len(transparency) else 255)
                elif kind == 4:
                    pixel = (values[0],) * 3 + (values[1],)
                else:
                    pixel = values
                at = (y * width + x) * 4
                output[at:at + 4] = bytes(pixel)
    return struct.pack('>II', width, height) + output


def sprite_signature(data, meta, path):
    try:
        pixels = native_rgba(data)
        return sha256(pixels + b'\0' + (dump(semantic(json.loads(meta))) if meta else b'')), all(
            alpha == 255 for alpha in pixels[11::4])
    except (ValueError, struct.error, zlib.error) as error:
        raise ValueError(f'{error} at {path}') from error


class MaterialArchive(PhysicalArchive):
    def __init__(self, pack, client):
        super().__init__(pack, client)
        self.sprite_origins = defaultdict(set)

    def object(self, source):
        model = super().object(source)
        if (source[0] is self.pack and source[0] is not self.client and
                source[1].lower() == 'assets/minecraft/models/block/wall_torch.json'):
            slots = model.get('textures', {})
            faces = [face for element in model.get('elements', []) for face in element.get('faces', {}).values()]
            bare = [face for face in faces if face.get('texture') == '3']
            if bare:
                # This exact archived model uses #3 elsewhere, bound to small_flame_2.
                if (len(bare) != 1 or slots.get('3') != 'custom/small_flame_2' or
                        not any(face.get('texture') == '#3' for face in faces)):
                    raise ValueError('Unproven wall_torch texture-slot correction')
                bare[0]['texture'] = '#3'
        return model

    def texture(self, raw, block):
        if raw.startswith('#') or raw in MISSING:
            return raw
        ref = identifier(raw)
        if (ref, block) in self.sprites:
            return self.sprites[ref, block]
        ns, path = ref.split(':')
        first, slash, rest = path.partition('/')
        refs = [ref]
        if slash and first in ('block', 'blocks', 'item', 'items'):
            alias = first[:-1] if first.endswith('s') else first + 's'
            refs.append(f'{ns}:{alias}/{rest}')
        for archive, index in ((self.pack, self.pack_index), (self.client, self.client_index)):
            for candidate in refs:
                path = asset(candidate, 'textures', 'png')
                if path in index:
                    break
            else:
                continue
            break
        else:
            raise ValueError(f'Missing texture {ref}')
        data = self.read(self.find(path))
        sidecar = path + '.mcmeta'
        meta = self.read(self.find(sidecar), limit=100_000) if sidecar in index else None
        image_sig, _ = sprite_signature(data, meta, path)
        atlas = 1 if not block and first in ('item', 'items') else 0
        target = SPRITES[atlas] + image_sig
        output = asset(target, 'textures', 'png')
        if output not in self.files:
            self.files[output] = data
            if meta is not None:
                self.files[output + '.mcmeta'] = meta
        self.sprites[ref, block] = target
        scope = 'client' if archive is self.client else 'pack'
        self.sprite_origins[output].add((scope, path, sha256(data), sha256(meta) if meta is not None else None))
        return target

    @cache
    def sprite(self, ref):
        if ref in MISSING:
            return 'missingno', False
        path = asset(ref, 'textures', 'png')
        if not ref.startswith(SPRITES) or path not in self.files:
            raise ValueError(f'Texture escaped material closure: {ref}')
        return sprite_signature(self.files[path], self.files.get(path + '.mcmeta'), path)

    def material_pixels(self, raw, slots, seen=()):
        if isinstance(raw, str) and raw.startswith('#') and raw[1:] not in slots:
            raise ValueError(f'Unbound rendered texture slot {raw}')
        return super().material_pixels(raw, slots, seen)

    def replace_item(self, value):
        if isinstance(value, list):
            return [self.replace_item(child) for child in value]
        if isinstance(value, dict):
            return {key: self.geometry(child, False) if isinstance(child, str) and
                    (key == 'model' or (key == 'base' and value.get('type') in ('special', 'minecraft:special')))
                    else self.replace_item(child) for key, child in value.items()}
        return value

    @cache
    def model_tree(self, ref):
        if ref in BUILTIN_MODELS:
            return ref
        node = dict(self.model(ref))
        if parent := node.get('parent'):
            node['parent'] = self.model_tree(parent)
        if 'textures' in node:
            node['textures'] = {key: value if isinstance(value, str) and value.startswith('#')
                                else self.material_pixels(value, {}) for key, value in node['textures'].items()}
        return sha256(dump(node))


class EmittedArchive(MaterialArchive):
    def geometry(self, raw, block, parents=()):
        if not raw.startswith(MODEL) or asset(raw, 'models', 'json') not in self.files:
            raise ValueError(f'Model escaped material closure: {raw}')
        return raw


def selected(root, states, allow_gaps=False):
    """Return the selected option groups for every legal state; reject unsafe old predicates."""
    keys = set(root) - {'comment', '__comment', 'credit'}
    if not keys or not keys <= {'variants', 'multipart'}:
        raise ValueError('unsupported blockstate definition')
    schema = defaultdict(set)
    for props in states:
        for name, value in props.items():
            schema[name].add(value)

    def test_property(key, values):
        if key not in schema:
            raise ValueError(f'unknown selector property {key}')
        if not values or not values <= schema[key]:
            raise ValueError(f'unknown selector value {key}={"|".join(sorted(values - schema[key]))}')

    def condition(node):
        if not isinstance(node, dict) or not node:
            raise ValueError('invalid multipart predicate')
        for key, value in node.items():
            if key in ('AND', 'OR'):
                if len(node) != 1 or not isinstance(value, list) or not value:
                    raise ValueError(f'invalid multipart {key} predicate')
                for child in value:
                    condition(child)
            else:
                if isinstance(value, bool):
                    value = str(value).lower()
                if not isinstance(value, str):
                    raise ValueError(f'invalid multipart property {key}')
                test_property(key, set(value.removeprefix('!').split('|')))

    def validate_options(node):
        if not options(node):
            raise ValueError('empty model option list')
        for choice in options(node):
            if not isinstance(choice, dict) or not isinstance(choice.get('model'), str):
                raise ValueError('invalid model option')
            if type(choice.get('weight', 1)) is not int or choice.get('weight', 1) < 1:
                raise ValueError('invalid model option weight')

    variants, parts = [], []
    if 'variants' in root:
        if not isinstance(root['variants'], dict) or not root['variants']:
            raise ValueError('invalid variants')
        for when, node in root['variants'].items():
            validate_options(node)
            props = parse_props(when)
            for key, value in props.items():
                test_property(key, {value})
            variants.append((when, props, node))
    if 'multipart' in root:
        if not isinstance(root['multipart'], list) or not root['multipart']:
            raise ValueError('invalid multipart list')
        for piece in root['multipart']:
            if not isinstance(piece, dict) or set(piece) - {'when', 'apply'} or 'apply' not in piece:
                raise ValueError('invalid multipart piece')
            if 'when' in piece:
                condition(piece['when'])
            validate_options(piece['apply'])
            parts.append((piece.get('when', {}), piece['apply']))
    seen_v, seen_m, result = set(), set(), []
    for props in states:
        applies = []
        if variants:
            hits = [(when, node) for when, needed, node in variants if all(props[k] == v for k, v in needed.items())]
            if len(hits) != 1 and (hits or not allow_gaps):
                formatted = state_key('state', props)
                raise ValueError(f'{formatted} selects {len(hits)} variants, expected exactly one')
            if hits:
                when, node = hits[0]
                seen_v.add(when)
                applies.append(node)
        for index, (when, node) in enumerate(parts):
            if matches_condition(when, props):
                seen_m.add(index)
                applies.append(node)
        result.append(applies)
    if unreachable := sorted({item[0] for item in variants} - seen_v):
        raise ValueError(f'unreachable variant {unreachable[0]!r}')
    if len(parts) != len(seen_m):
        raise ValueError(f'unreachable multipart index {min(set(range(len(parts))) - seen_m)}')
    return result


def choose_root(source, native, archived, states):
    baseline = selected(native, states)
    if archived is None:
        return native, 'vanilla', None, ()
    try:
        variants_only = ('variants' in native and 'variants' in archived and
                         'multipart' not in native and 'multipart' not in archived)
        historical = selected(archived, states, allow_gaps=variants_only)
        holes = [i for i, (old, current) in enumerate(zip(historical, baseline)) if not old and current]
        if not holes:
            return archived, 'archive', None, ()
        if not variants_only:
            raise ValueError('a native rendered state has no historical model')
        # Exact full keys are disjoint from all historical keys: those states
        # had no historical match. Preserve all genuine archive assignments;
        # use the native options only for the missing runtime selectors.
        additions = {}
        for i in holes:
            key = state_key(source, states[i]).partition('[')[2].removesuffix(']')
            additions[key] = baseline[i][0]
        root = archived | {'variants': archived['variants'] | additions}
        selected(root, states)
        return (root, 'archive-with-native-gaps', 'no archived selector for the listed states',
                tuple(state_key(source, states[i]) for i in holes))
    except ValueError as error:
        return native, 'vanilla-fallback', str(error), tuple(state_key(source, props) for props in states)


def choice_pairs(before, after):
    if type(before) is not type(after) or len(options(before)) != len(options(after)):
        raise ValueError('Model option list shape changed')
    for source, target in zip(options(before), options(after)):
        if (source | {'model': target['model']}) != target:
            raise ValueError('Model rotation, weight, uvlock, or another model option changed')
        yield source['model'], target['model']


def verify_item(archive, emitted, before, after):
    if type(before) is not type(after):
        raise ValueError('Item model shape changed')
    if isinstance(before, dict):
        if before.keys() != after.keys():
            raise ValueError('Item model keys changed')
        for key, node in before.items():
            if isinstance(node, str) and (key == 'model' or (key == 'base' and
                                                           before.get('type') in ('special', 'minecraft:special'))):
                if archive.model_tree(archive.geometry(node, False)) != emitted.model_tree(after[key]):
                    raise ValueError(f'Item model/texture closure changed for {node}')
            else:
                verify_item(archive, emitted, node, after[key])
    elif isinstance(before, list):
        if len(before) != len(after):
            raise ValueError('Item model list shape changed')
        for left, right in zip(before, after):
            verify_item(archive, emitted, left, right)
    elif before != after:
        raise ValueError('Item model option changed')


def read_scopes(maps):
    result = {}
    scopes = MAPS + tuple(name for name in OPTIONAL_MAPS if (maps / name).is_file())
    for name in scopes:
        obj = strict_json((maps / name).read_bytes())
        if name != CIRCUITS_MAP:
            keys = {'sources', 'decorations'} if name == SAMPLES_MAP else {'sources'}
            if not isinstance(obj, dict) or set(obj) != keys:
                raise ValueError(f'Invalid material registration map {name}')
            if name == SAMPLES_MAP and (obj['decorations'] != {COCOA_POTTERY: PREFIX + 'cocoa'}
                    or not isinstance(obj['sources'], dict) or COCOA not in obj['sources']):
                raise ValueError('Expected the scoped cocoa pottery visual alias')
            obj = obj['sources']
        if not isinstance(obj, dict):
            raise ValueError(f'Invalid flat registration map {name}')
        for source, target in obj.items():
            if (not source.startswith('minecraft:') or identifier(source) != source or
                    target != PREFIX + source.split(':')[1] or source in result or target in FLUID_MEMBERS):
                raise ValueError(f'Invalid, duplicate, or separately-rendered registration: {source} in {name}')
            result[source] = target
    if not result:
        raise ValueError('Material scope is empty')
    return dict(sorted(result.items()))


def full_states(data, source):
    raw = data[source]
    if not isinstance(raw.get('states'), list) or raw.get('default_state') not in raw['states']:
        raise ValueError(f'No complete full-state export for {source}')
    result, keys = [], None
    for state in raw['states']:
        base, props = parse_state(state)
        if (base != source or state != state_key(base, props) or (keys is not None and keys != set(props))):
            raise ValueError(f'Invalid or noncanonical full-state export: {state}')
        keys = set(props)
        result.append(props)
    if len({tuple(sorted(props.items())) for props in result}) != len(result):
        raise ValueError(f'Duplicate full states for {source}')
    if prod(len({state[key] for state in result}) for key in keys) != len(result):
        raise ValueError(f'Incomplete full-state property product for {source}')
    return result


def loot_table(vanilla, source, items, sources):
    name = source.split(':')[1]
    path = f'data/minecraft/loot_table/blocks/{name}.json'
    if path not in vanilla.client_index:
        return None

    def block_refs(blocks):
        if isinstance(blocks, str):
            return sources.get(blocks, blocks)
        if isinstance(blocks, list):
            return [sources.get(block, block) if isinstance(block, str) else block for block in blocks]
        return blocks

    def rewrite(node, block_predicate=False):
        if isinstance(node, list):
            return [rewrite(child) for child in node]
        if not isinstance(node, dict):
            return node
        # Explicit nested BlockPredicate (e.g. the other half of tall grass or
        # large fern) is distinct from the top-level match_block condition.
        result = {key: rewrite(value, key == 'block' and isinstance(value, dict)) for key, value in node.items()}
        if node.get('type') == 'minecraft:item' and node.get('name') in items:
            result['name'] = items[node['name']]
        if (node.get('type') == 'minecraft:block_state_property' or
                node.get('condition') == 'minecraft:block_state_property') and node.get('block') in sources:
            result['block'] = sources[node['block']]
        if 'blocks' in node and (block_predicate or node.get('type') == 'minecraft:match_block'):
            result['blocks'] = block_refs(node['blocks'])
        return result

    table = rewrite(vanilla_object(vanilla, path))
    # Preserve Vanilla's random stream and non-migrated drop references.
    return dump(table)


def compile_assets(pack, client, sources, state_registry):
    archived, vanilla = MaterialArchive(pack, client), PhysicalArchive(client, client)
    vanilla.pack_index = {}
    if vanilla_object(vanilla, 'version.json').get('id') != '26.3':
        raise ValueError('Expected the Minecraft 26.3 client JAR')
    files, original_roots, original_items, report = {}, {}, {}, {}
    block_items = {source: pair for source, target in sources.items()
                   if asset((pair := ITEM_SOURCE_OVERRIDES.get(source, (source, target)))[0], 'items', 'json')
                   in vanilla.client_index}
    item_sources = dict(block_items.values())
    if len(item_sources) != len(block_items):
        raise ValueError('Multiple Hub material items use the same native item')
    en = vanilla_object(vanilla, 'assets/minecraft/lang/en_us.json')
    zh_path = 'assets/minecraft/lang/zh_cn.json'
    zh = vanilla_object(vanilla, zh_path) if zh_path in vanilla.client_index else {}
    languages = ({}, {})
    for source, target in sources.items():
        try:
            states = full_states(state_registry, source)
            native = vanilla.root(source)
            state_path = asset(source, 'blockstates', 'json')
            historical = None
            try:
                if state_path in archived.pack_index:
                    historical = strict_json(archived.read(archived.find(state_path), limit=4_000_000))
                    if not isinstance(historical, dict):
                        raise ValueError('historical blockstate is not a JSON object')
            except ValueError as error:
                selected(native, states)
                root, origin, blocker = native, 'vanilla-fallback', str(error)
                fallback_states = tuple(state_key(source, props) for props in states)
            else:
                root, origin, blocker, fallback_states = choose_root(source, native, historical, states)
            original_roots[source] = (root, states)
            files[asset(target, 'blockstates', 'json')] = dump(relocate(archived.replace_models(root, True)))
            item_pair = block_items.get(source)
            if item_pair is not None:
                item_source, item_target = item_pair
                item = archived.object(archived.find(asset(item_source, 'items', 'json')))
                files[asset(item_target, 'items', 'json')] = dump(relocate(archived.replace_item(item)))
                original_items[source] = item
            name = source.split(':')[1]
            if (loot := loot_table(vanilla, source, item_sources, sources)) is not None:
                files[f'{LOOT}/{name}.json'] = loot
            old_key = 'block.minecraft.' + name.replace('/', '.')
            new_key = 'block.arcana.hub_material.' + name.replace('/', '.')
            english = en.get(old_key, name.replace('_', ' ').title())
            languages[0][new_key] = english
            languages[1][new_key] = zh.get(old_key, english)
            if source in ITEM_SOURCE_OVERRIDES and item_pair is not None:
                old_item_key = 'item.minecraft.' + item_source.split(':')[1].replace('/', '.')
                new_item_key = 'item.arcana.' + item_target.split(':')[1].replace('/', '.')
                languages[0][new_item_key] = en.get(old_item_key, english)
                languages[1][new_item_key] = zh.get(old_item_key, languages[0][new_item_key])
            report[source] = {'target': target, 'states': len(states), 'item': item_pair is not None,
                              'selectors': origin, 'archive_selector_blocker': blocker,
                              'vanilla_fallback_states': fallback_states}
        except (ValueError, KeyError, TypeError) as error:
            raise ValueError(f'{source}: {error}') from error
    for path, contents in archived.files.items():
        if path.startswith('assets/arcana/models/hub/model/'):
            path = path.replace('/models/hub/', '/models/hub_material/', 1)
            contents = dump(relocate(json.loads(contents)))
        elif not path.startswith(tuple(asset(ref + 'x', 'textures', 'png').removesuffix('x.png') for ref in SPRITES)):
            raise ValueError(f'Dependency outside private material closure: {path}')
        files[path] = contents
    if COCOA in sources:
        source_state = asset(sources[COCOA], 'blockstates', 'json')
        files[asset(COCOA_POTTERY, 'blockstates', 'json')] = files[source_state]
        states = original_roots[COCOA][1]
        default = selected(json.loads(files[source_state]), states)[states.index({'age': '0', 'facing': 'north'})]
        if len(default) != 1:
            raise ValueError('Expected one cocoa pottery model group for an inventory thumbnail')
        files[asset(COCOA_POTTERY, 'items', 'json')] = dump({'model': {
            'type': 'minecraft:model', 'model': options(default[0])[0]['model']}})
        files[f'{LOOT}/cocoa_pottery.json'] = dump({'type': 'minecraft:block', 'pools': [{
            'condition': {'type': 'minecraft:survives_explosion'}, 'rolls': 1,
            'entries': [{'type': 'minecraft:item', 'name': COCOA_POTTERY}]}]})
        languages[0]['block.arcana.hub_material.cocoa_pottery'] = 'Cocoa Pottery Decoration'
        languages[1]['block.arcana.hub_material.cocoa_pottery'] = '可可陶艺装饰'
    files[f'{LANG}/en_us.json'], files[f'{LANG}/zh_cn.json'] = map(dump, languages)
    emitted = EmittedArchive(client, client)
    emitted.files = files
    for source, target in sources.items():
        try:
            root, states = original_roots[source]
            output = json.loads(files[asset(target, 'blockstates', 'json')])
            for props, before, after in zip(states, selected(root, states), selected(output, states)):
                if len(before) != len(after):
                    raise ValueError(f'Multipart model count changed for {state_key(source, props)}')
                for left, right in zip(before, after):
                    for old, new in choice_pairs(left, right):
                        if (archived.geometry_signature(old) != emitted.geometry_signature(new) or
                                archived.model_tree(archived.geometry(old, True)) != emitted.model_tree(new)):
                            raise ValueError(f'Geometry, tint or pixels changed for {state_key(source, props)}')
            if source in original_items:
                verify_item(archived, emitted, original_items[source],
                            json.loads(files[asset(block_items[source][1], 'items', 'json')]))
        except (ValueError, KeyError, TypeError) as error:
            raise ValueError(f'{source}: {error}') from error
    tags = tag_members(vanilla, sources, items=item_sources)
    proof = {'blocks': report, 'sprites': {name: sorted(origins) for name, origins in archived.sprite_origins.items()},
             'models': sum(name.startswith('assets/arcana/models/') for name in files), 'resource_files': len(files),
             'tags': len(tags)}
    return files, tags, proof


def tag_member_id(value):
    if isinstance(value, str):
        return value
    if (isinstance(value, dict) and set(value) <= {'id', 'required'} and isinstance(value.get('id'), str)
            and type(value.get('required', True)) is bool):
        return value['id']
    raise ValueError(f'Invalid shared tag member: {value!r}')


def owns_tag_member(token):
    return token.startswith(PREFIX) and token not in FLUID_MEMBERS


def merge_material_tag(path, values):
    if not all(owns_tag_member(v) for v in values):
        raise ValueError(f'Unexpected material tag ownership: {path}')
    old = strict_json(path.read_bytes()) if path.is_file() else {'replace': False, 'values': []}
    if (not isinstance(old, dict) or set(old) - {'replace', 'values'} or old.get('replace', False) is not False or
            not isinstance(old.get('values'), list)):
        raise ValueError(f'Refusing to overwrite a non-additive shared Minecraft tag: {path}')
    retained = [v for v in old['values'] if not owns_tag_member(tag_member_id(v))]
    # String-only shared tags remain byte-compatible with older generators.
    # Retain the meaning of every foreign/optional entry, including exact fluid IDs.
    merged = sorted(retained + sorted(values), key=lambda v: (tag_member_id(v), dump(v)))
    return dump({'replace': False, 'values': merged}) if merged else None


def sync(resources, files, tags, check):
    files = dict(files)
    if any(name in SEPARATE_FILES or not name.startswith(tuple(root + '/' for root in OWNED)) for name in files):
        raise ValueError('Refusing to write outside material resource ownership')
    existing = {path.relative_to(resources).as_posix() for root in OWNED
                for path in (resources / root).rglob('*') if path.is_file()} - SEPARATE_FILES
    shared = set(tags)
    for kind in ('block', 'item'):
        for path in (resources / TAG / kind).rglob('*.json'):
            contents = path.read_bytes()
            if PREFIX.encode() in contents and any(owns_tag_member(tag_member_id(entry))
                    for entry in strict_json(contents).get('values', [])):
                shared.add(path.relative_to(resources).as_posix())
    for name in sorted(shared):
        path = resources / name
        if path.is_file():
            existing.add(name)
        if (merged := merge_material_tag(path, tags.get(name, ()))) is not None:
            files[name] = merged
    stale = sorted(existing - files.keys())
    changed = sorted(name for name, data in files.items() if not (path := resources / name).is_file() or path.read_bytes() != data)
    if check and (changed or stale):
        raise ValueError(f'Material resources differ ({len(changed)} changed/missing, {len(stale)} stale): '
                         + ', '.join((changed + stale)[:8]))
    if not check:
        for name in changed:
            path = resources / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(files[name])
        for name in stale:
            (resources / name).unlink()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pack', type=Path, default=PACK)
    parser.add_argument('--client', type=Path, default=CLIENT)
    parser.add_argument('--states', type=Path, default=STATES)
    parser.add_argument('--resources', type=Path, default=PROJECT / 'src/main/resources')
    parser.add_argument('--maps', type=Path, help='resource root containing both maps; defaults to --resources')
    parser.add_argument('--check', action='store_true', help='validate without writing any generated resources')
    parser.add_argument('--proof', type=Path, help='write the provenance JSON, or verify it under --check')
    args = parser.parse_args(argv)
    try:
        pack_sha, client_sha = verified_input(args.pack, PACK_SHA), verified_input(args.client, CLIENT_SHA)
        states = args.states.read_bytes()
        sources = read_scopes(args.maps if args.maps else args.resources)
        with ZipFile(args.pack) as pack, ZipFile(args.client) as client:
            files, tags, proof = compile_assets(pack, client, sources, json.loads(states)['blocks'])
        proof.update({'pack_sha256': pack_sha, 'client_sha256': client_sha, 'states_sha256': sha256(states)})
        encoded = dump(proof)
        if args.check and args.proof and args.proof.read_bytes() != encoded:
            raise ValueError(f'Material provenance differs: {args.proof}')
        sync(args.resources, files, tags, args.check)
        if args.proof and not args.check:
            args.proof.write_bytes(encoded)
        rows = proof['blocks']
        counts = Counter(row['selectors'] for row in rows.values())
        print(f'Arcana 1.13.3 ZIP SHA-256: {pack_sha}')
        print(f'{len(rows)} approved IDs, {sum(row["states"] for row in rows.values())} verified full native states, '
              f'{proof["models"]} models, {len(proof["sprites"])} deduplicated sprites, {len(files)} files, {len(tags)} additive tags')
        print('Selector sources:', ', '.join(f'{kind}={count}' for kind, count in sorted(counts.items())))
        for source, row in rows.items():
            if blocker := row['archive_selector_blocker']:
                print(f'  {source}: {blocker}; {len(row["vanilla_fallback_states"])} state(s) use 26.3 selectors '
                      'with archive model/texture overlay (not old-exact)')
                if row['selectors'] == 'archive-with-native-gaps':
                    print('    ' + ', '.join(row['vanilla_fallback_states']))
    except (ValueError, TypeError, KeyError, OSError, BadZipFile) as error:
        parser.exit(1, str(error) + '\n')


if __name__ == '__main__':
    main()
