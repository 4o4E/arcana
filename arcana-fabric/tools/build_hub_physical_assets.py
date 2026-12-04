"""Compile only changed, occupied Hub physical states into private Arcana assets.

Run with python -IB. Both ZIPs are read in place. --check is read-only and
verifies generated resources against a mandatory physical scanner inventory.
"""

import argparse
from collections import Counter, defaultdict
from functools import cache
import hashlib
import json
from math import gcd
from pathlib import Path
import struct
import sys
from zipfile import ZipFile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_hub_decoration_assets import (Compiler as ArchCompiler, PROJECT, BUILTIN_MODELS, asset, dump,
                                        identifier, matches_condition, parse_props, parse_state, state_key)

MAP = 'arcana/hub-physical-map.json'
TINTS = 'assets/arcana/hub_block/tints.json'
PREFIX = 'arcana:hub_block/'
RESTORED_PREFIX = 'arcana:hub_restored/'
EXTENDED_PREFIX = 'arcana:hub_extended/'
OWNED = ('assets/arcana/blockstates/hub_block', 'assets/arcana/models/hub_block',
         'assets/arcana/items/hub_block', 'assets/arcana/textures/block/hub_block', 'assets/arcana/hub_block',
         'data/arcana/loot_table/blocks/hub_block')
VANILLA_TAGS = (*('mineable/' + tool for tool in ('pickaxe', 'axe', 'shovel', 'hoe')),
                *('needs_' + tier + '_tool' for tier in ('stone', 'iron', 'diamond')),
                *('incorrect_for_' + tier + '_tool' for tier in ('wooden', 'stone', 'iron', 'gold', 'diamond', 'netherite', 'copper')),
                'blocks_motion_in_heightmap', 'blocks_motion_in_heightmap_no_leaves', 'fences', 'wooden_fences')
TAG_DIR = 'data/minecraft/tags/block/'

# Sources checked against the 26.3 Blocks.register(key, properties) overload
# (Block::new); bulk also requires the geometry test below and server verification.
BULK_FULL = set('''andesite bedrock black_terracotta bricks cobblestone coarse_dirt cut_sandstone
 dark_oak_planks dark_prismarine lapis_block mossy_cobblestone mossy_stone_bricks nether_bricks
 polished_andesite quartz_block red_nether_bricks sandstone smooth_sandstone smooth_stone
 stone stone_bricks terracotta'''.split())
WOOD = set('acacia birch dark_oak jungle oak spruce'.split())
STONE_SHAPES = set('''andesite brick cobblestone dark_prismarine mossy_cobblestone mossy_stone_brick
 nether_brick petrified_oak polished_andesite prismarine prismarine_brick purpur quartz red_nether_brick
 red_sandstone sandstone smooth_stone smooth_sandstone stone stone_brick'''.split())
CONSTRUCTION = BULK_FULL | set('''black_concrete cyan_concrete gray_concrete pumpkin purpur_pillar'''.split())
PILLARS = {f'{prefix}{wood}_{kind}' for wood in WOOD for prefix in ('', 'stripped_') for kind in ('wood', 'log')} | {'purpur_pillar'}
CARRIERS = set('''allium anvil azure_bluet blue_orchid brown_mushroom damaged_anvil dandelion dead_bush
 end_rod pink_tulip poppy red_mushroom red_tulip short_grass turtle_egg white_tulip'''.split())
CROPS = set('beetroots carrots melon_stem nether_wart potatoes pumpkin_stem wheat'.split())
BLOCK_ENTITY = set('''beacon brewing_stand campfire chiseled_bookshelf comparator conduit crafter decorated_pot
 dispenser dropper ender_chest enchantment_table flower_pot hopper jigsaw lectern soul_campfire spawner
 structure_block trial_spawner vault'''.split())
MULTI_BLOCK = set('piston_head moving_piston peony rose_bush tall_grass tall_seagrass lilac large_fern sunflower pitcher_plant'.split())
SIGNAL = set('lever redstone_torch redstone_wall_torch repeater tripwire tripwire_hook redstone_wire redstone_block'.split())
DIRECTIONS = {k: 'false' for k in ('east', 'north', 'south', 'west', 'waterlogged')}


def is_shape(path, suffix, bases):
    return path.endswith(suffix) and path.removesuffix(suffix) in bases


def verified_defaults(path):
    # Constructor default values from the local 26.3 bytecode. In particular,
    # never infer a default from the first JSON selector or observed frequency.
    if path in PILLARS:
        return {'axis': 'y'}
    if path.endswith('_glazed_terracotta') or path in ('anvil', 'damaged_anvil'):
        return {'facing': 'north'}
    if path == 'end_rod':
        return {'facing': 'up'}
    if is_shape(path, '_slab', STONE_SHAPES | WOOD):
        return {'type': 'bottom', 'waterlogged': 'false'}
    if is_shape(path, '_stairs', STONE_SHAPES | WOOD):
        return {'facing': 'north', 'half': 'bottom', 'shape': 'straight', 'waterlogged': 'false'}
    if (is_shape(path, '_fence', WOOD | {'nether_brick'}) or path in ('glass_pane', 'iron_bars')
            or path.endswith('_stained_glass_pane')):
        return DIRECTIONS
    if path in CROPS or path == 'sugar_cane':
        return {'age': '0'}
    if path == 'cocoa':
        return {'age': '0', 'facing': 'north'}
    return {}

REPRESENTATIVE = {name: 1 for name in ('minecraft:stone', 'minecraft:bricks', 'minecraft:stone_bricks',
    'minecraft:cobblestone', 'minecraft:cut_sandstone', 'minecraft:short_grass', 'minecraft:wheat[age=0]',
    'minecraft:gray_glazed_terracotta[facing=north]', 'minecraft:oak_wood[axis=y]',
    'minecraft:light_blue_stained_glass', 'minecraft:stone_button[face=wall,facing=north,powered=true]',
    'minecraft:glass_pane[east=false,north=true,south=false,waterlogged=true,west=false]',
    'minecraft:campfire[facing=east,lit=false,signal_fire=false,waterlogged=false]')}


def fixed_policy(path, props):
    if (path in BLOCK_ENTITY or path in ('chest', 'barrel', 'furnace', 'smoker', 'blast_furnace', 'shulker_box') or
            path.endswith(('_chest', '_shulker_box', '_bed', '_banner', '_wall_banner', '_sign', '_hanging_sign'))):
        return 'block_entity: vanilla block entity, ticker or inventory cannot be transferred'
    if props.get('waterlogged') == 'true' or path in ('water', 'lava', 'water_cauldron'):
        return 'fluid: fluid/waterlogged state cannot be represented by the fixed block'
    if path in MULTI_BLOCK or ('half' in props and props['half'] in ('lower', 'upper')):
        return 'multi_block: multiple cells or a moving piston relationship cannot be transferred'
    if (path in SIGNAL or path.endswith(('_button', '_pressure_plate', '_fence_gate', '_trapdoor', '_door'))
            or 'powered' in props or 'power' in props):
        return 'redstone: power, comparator output, switching or interaction cannot be retained'
    if path == 'bookshelf' or path.endswith('_leaves') or path in ('chorus_flower', 'chorus_plant', 'cactus', 'cake',
            'dirt_path', 'grass_block', 'frosted_ice', 'sea_pickle', 'turtle_egg', 'attached_melon_stem', 'attached_pumpkin_stem'):
        return 'live_behavior: original environmental, multi-cell, growth, consumption or enchanting behavior not retained'
    if path.startswith('potted_') or path == 'cauldron' or path.endswith('_sapling'):
        return 'interaction_or_growth: pot/cauldron interaction or tree growth not retained'
    if path.endswith(('_coral', '_coral_fan', '_coral_wall_fan')):
        if path.startswith('dead_') and props.get('waterlogged') == 'false':
            return None
        return 'fluid: coral is alive, waterlogged or not proven dry'
    if (path in CONSTRUCTION | PILLARS | CARRIERS | CROPS | {'sugar_cane', 'cocoa', 'glass_pane', 'iron_bars'}
            or path.endswith(('_glazed_terracotta', '_stained_glass', '_stained_glass_pane'))
            or any(is_shape(path, suffix, STONE_SHAPES | WOOD) for suffix in ('_stairs', '_slab'))
            or is_shape(path, '_fence', WOOD | {'nether_brick'})):
        return None
    return 'unreviewed_source: no approved fixed physical behavior for this source'


def guard_for_path(path):
    if path in CROPS:
        return 'crop'
    if path in ('sugar_cane', 'cocoa'):
        return path
    if path.startswith('dead_') and path.endswith(('_coral', '_coral_fan', '_coral_wall_fan')):
        return 'dry_coral'
    return None


def models_in(parts):
    for part in parts:
        yield from part if isinstance(part, list) else [part]


def explicit_carrier(parts):
    return any(identifier(part['model']).split(':')[1].startswith(('custom/', 'block/firewood/')) for part in models_in(parts))


def rgba_png(data, *, max_side=4096, max_pixels=4096 * 4096):
    """Normalize noninterlaced Minecraft PNGs to the pixels seen by the game."""
    if not data.startswith(b'\x89PNG\r\n\x1a\n'):
        raise ValueError('Invalid PNG signature')
    png = memoryview(data)
    width, height, depth, kind, compression, filtering, walk = struct.unpack_from('>IIBBBBB', png, 16)
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}.get(kind)
    if (not channels or not (0 < width <= max_side and 0 < height <= max_side and width * height <= max_pixels)
            or compression or filtering or walk
            or depth not in (1, 2, 4, 8) or (depth < 8 and kind not in (0, 3))):
        raise ValueError('Unsupported PNG encoding')
    palette, transparency = b'', b''
    packed = []
    off = 8
    while off + 12 <= len(png):
        length, tag = struct.unpack_from('>I4s', png, off)
        if off + 12 + length > len(png):
            raise ValueError('Truncated PNG chunk')
        content = png[off + 8:off + 8 + length]
        if tag == b'IDAT':
            packed.append(content)
        elif tag == b'PLTE':
            palette = content
        elif tag == b'tRNS':
            transparency = content
        elif tag == b'IEND':
            break
        off += 12 + length
    pitch = (width * channels * depth + 7) // 8
    step = (channels * depth + 7) // 8
    expected = height * (pitch + 1)
    inflate = zlib.decompressobj()
    raw = inflate.decompress(b''.join(packed), expected + 1)
    if len(raw) != expected or not inflate.eof:
        raise ValueError('Invalid PNG scanline length')
    if kind in (0, 2) and transparency:
        key = struct.unpack('>' + 'H' * channels, transparency)
    else:
        key = None
    mask = (1 << depth) - 1
    pixels = bytearray()
    prev = bytes(pitch)
    for off in range(0, len(raw), pitch + 1):
        filt = raw[off]
        line = bytearray(raw[off + 1:off + pitch + 1])
        for i, value in enumerate(line):
            a = line[i - step] if i >= step else 0
            b = prev[i]
            c = prev[i - step] if i >= step else 0
            if filt == 0:
                break
            if filt == 1:
                add = a
            elif filt == 2:
                add = b
            elif filt == 3:
                add = (a + b) // 2
            elif filt == 4:
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                add = a if pa <= pb and pa <= pc else b if pb <= pc else c
            else:
                raise ValueError('Invalid PNG scanline filter')
            line[i] = (value + add) & 255
        prev = line
        if kind == 6:
            pixels.extend(line)
            continue
        for x in range(width):
            if depth < 8:
                shift, remainder = divmod(x * depth, 8)
                samples = ((line[shift] >> (8 - depth - remainder)) & mask,)
            else:
                samples = tuple(line[x * channels:(x + 1) * channels])
            if kind == 0:
                pixels.extend((samples[0] * 255 // mask,) * 3 + (0 if samples == key else 255,))
            elif kind == 2:
                pixels.extend((*samples, 0 if samples == key else 255))
            elif kind == 3:
                i = samples[0]
                if i * 3 + 3 > len(palette):
                    raise ValueError('Invalid PNG palette index')
                pixels.extend(palette[i * 3:i * 3 + 3])
                pixels.append(transparency[i] if i < len(transparency) else 255)
            else:
                pixels.extend((samples[0], samples[0], samples[0], samples[1]))
    return struct.pack('>II', width, height) + pixels


def semantic(value):
    if isinstance(value, dict):
        return {k: semantic(v) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [semantic(v) for v in value]
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return value


def default_uv(side, start, end):
    x, y, z = start
    X, Y, Z = end
    return {'down': [x, 16 - Z, X, 16 - z], 'up': [x, z, X, Z],
            'north': [16 - X, 16 - Y, 16 - x, 16 - y], 'south': [x, 16 - Y, X, 16 - y],
            'west': [z, 16 - Y, Z, 16 - y], 'east': [16 - Z, 16 - Y, 16 - z, 16 - y]}[side]


class PhysicalArchive(ArchCompiler):
    @cache
    def root(self, name):
        return self.object(self.find(asset(name, 'blockstates', 'json')))

    def selected(self, name, props):
        root = self.root(name)
        if not root.keys() <= {'variants', 'multipart', 'comment', 'credit', '__comment'}:
            raise ValueError(f'Unsupported block definition for {name}')
        parts = []
        if 'variants' in root:
            hits = [node for when, node in root['variants'].items() if
                    all(props.get(k) == v for k, v in parse_props(when).items())]
            if len(hits) != 1:
                raise ValueError(f'Expected one selected variant, found {len(hits)}')
            parts.append(hits[0])
        if 'multipart' in root:
            parts.extend(part['apply'] for part in root['multipart'] if matches_condition(part.get('when', {}), props))
        return parts

    @cache
    def model(self, baked_ref):
        return json.loads(self.files[asset(baked_ref, 'models', 'json')])

    @cache
    def inherited(self, ref):
        if ref in BUILTIN_MODELS:
            raise ValueError(f'Unsupported builtin block model {ref}')
        model = self.model(ref)
        if parent := model.get('parent'):
            elements, slots, ao = self.inherited(parent)
        else:
            elements, slots, ao = [], {}, True
        return model.get('elements', elements), slots | model.get('textures', {}), model.get('ambientocclusion', ao)

    @cache
    def sprite(self, ref):
        if ref in ('missingno', 'minecraft:missingno'):
            return 'missingno', False
        path = asset(ref, 'textures', 'png')
        if path in self.files:
            data = self.files[path]
            meta = self.files.get(path + '.mcmeta')
        else:
            data = self.read((self.client, path))
            meta = self.read((self.client, path + '.mcmeta'), limit=100_000) if path + '.mcmeta' in self.client_index else None
        try:
            pixels = rgba_png(data)
        except (ValueError, struct.error, zlib.error) as error:
            raise ValueError(f'{error} at {path}') from error
        digest = hashlib.sha256(pixels + b'\0' + (dump(semantic(json.loads(meta))) if meta else b'')).hexdigest()
        return digest, all(alpha == 255 for alpha in pixels[11::4])

    def material_pixels(self, raw, slots, seen=()):
        if isinstance(raw, str) and raw.startswith('#'):
            key = raw[1:]
            if key in seen:
                raise ValueError('Texture slot cycle: ' + ' -> '.join((*seen, key)))
            return self.material_pixels(slots.get(key, 'missingno'), slots, (*seen, key))
        if isinstance(raw, dict):
            modifiers = {k: v for k, v in raw.items() if k != 'sprite' and v not in (False, None, 0)}
            return modifiers | {'sprite': self.sprite(raw['sprite'])}
        return {'sprite': self.sprite(raw)}

    @cache
    def geometry_signature(self, raw):
        elements, slots, ao = self.inherited(self.geometry(raw, True))
        normalized = []
        for element in elements:
            item = {'shade': True, 'light_emission': 0} | element
            faces = {}
            for side, face in element.get('faces', {}).items():
                faces[side] = ({'uv': default_uv(side, element['from'], element['to']), 'rotation': 0, 'tintindex': -1}
                               | face | {'texture': self.material_pixels(face['texture'], slots)})
                if faces[side].get('cullface') in ('', None):
                    faces[side].pop('cullface', None)
            item['faces'] = faces
            normalized.append(item)
        particle = self.material_pixels(slots['particle'], slots) if 'particle' in slots else {'sprite': 'missingno'}
        return hashlib.sha256(dump(semantic([ao, particle, normalized]))).hexdigest()

    def opaque_full_cube(self, parts):
        if len(parts) != 1:
            return False
        for model in models_in(parts):
            if model.get('x', 0) % 90 or model.get('y', 0) % 90:
                return False
            elements, slots, _ = self.inherited(self.geometry(model['model'], True))
            if len(elements) != 1:
                return False
            elem = elements[0]
            faces = elem.get('faces', {})
            if (elem['from'] != [0, 0, 0] or elem['to'] != [16, 16, 16] or 'rotation' in elem or
                    set(faces) != {'north', 'east', 'south', 'west', 'up', 'down'}):
                return False
            for side, face in faces.items():
                material = self.material_pixels(face['texture'], slots)
                if face.get('cullface') != side or not material['sprite'][1] or material.get('force_translucent'):
                    return False
        return True

    def signature(self, parts):
        normalized = []
        for part in parts:
            weights = Counter()
            for model in part if isinstance(part, list) else [part]:
                key = (self.geometry_signature(model['model']), model.get('x', 0) % 360, model.get('y', 0) % 360,
                       model.get('uvlock', False))
                weights[key] += model.get('weight', 1)
            scale = gcd(*weights.values()) or 1
            normalized.append(tuple(sorted((k, v // scale) for k, v in weights.items())))
        return tuple(sorted(normalized))


def rewrite(ref):
    if ref.startswith('arcana:hub/model/'):
        return ref.replace('arcana:hub/model/', PREFIX + 'model/', 1)
    if ref.startswith('arcana:block/hub/'):
        return ref.replace('arcana:block/hub/', 'arcana:block/hub_block/', 1)
    return ref


def copy_closure(compiler, node, files):
    if isinstance(node, str):
        if node.startswith('arcana:hub/model/'):
            path = asset(rewrite(node), 'models', 'json')
            if path not in files:
                files[path] = dump(copy_closure(compiler, compiler.model(node), files))
        elif node.startswith('arcana:block/hub/'):
            old, new = asset(node, 'textures', 'png'), asset(rewrite(node), 'textures', 'png')
            files[new] = compiler.files[old]
            if old + '.mcmeta' in compiler.files:
                files[new + '.mcmeta'] = compiler.files[old + '.mcmeta']
        return rewrite(node)
    if isinstance(node, dict):
        return {k: copy_closure(compiler, v, files) for k, v in node.items()}
    if isinstance(node, list):
        return [copy_closure(compiler, part, files) for part in node]
    return node


def vanilla_tag(compiler, path, parents=()):
    if path in parents:
        raise ValueError(f'Tag cycle at {path}')
    member = TAG_DIR + path + '.json'
    if member not in compiler.client_index:
        return set()
    result = set()
    root = compiler.object((compiler.client, member))
    for raw in root.get('values', []):
        token = raw['id'] if isinstance(raw, dict) else raw
        if token.startswith('#minecraft:'):
            result.update(vanilla_tag(compiler, token.removeprefix('#minecraft:'), (*parents, path)))
        elif not token.startswith('#'):
            result.add(identifier(token))
    return result


def item_model(source, model, layers, vanilla):
    definition = {'type': 'minecraft:model', 'model': model}
    if layers:
        path = asset(source, 'items', 'json')
        vanilla_tints = []
        if path in vanilla.client_index:
            vanilla_tints = vanilla.object((vanilla.client, path))['model'].get('tints', [])
        definition['tints'] = [(vanilla_tints[i] if i < len(vanilla_tints) else
                                {'type': 'minecraft:constant', 'value': 0xFFFFFF}) for i in range(max(layers) + 1)]
    return {'model': definition}


def compile_assets(arch, vanilla, states):
    files, blocks, kept, tints = {}, {}, {}, {}
    vanilla_tags = {tag: vanilla_tag(vanilla, tag) for tag in VANILLA_TAGS}
    tags = defaultdict(set)
    for canonical in sorted(states):
        name, observed = parse_state(canonical)
        if not name.startswith('minecraft:'):
            kept[canonical] = 'non_vanilla: outside the archived vanilla state comparison'
            continue
        if name == 'minecraft:grass' and not observed:
            # Vanilla's historical grass (the small plant) was renamed short_grass.
            name = 'minecraft:short_grass'
        path = name.removeprefix('minecraft:')
        props = verified_defaults(path) | observed
        source = state_key(name, props)
        reason = fixed_policy(path, props)
        if reason and not reason.startswith('unreviewed_source:'):
            kept[canonical] = reason
            continue
        if asset(name, 'blockstates', 'json') not in vanilla.client_index:
            kept[canonical] = 'no_vanilla_asset: no comparable native blockstate definition'
            continue
        try:
            archived = arch.selected(name, props)
            current = vanilla.selected(name, props)
            if arch.signature(archived) == vanilla.signature(current):
                kept[canonical] = 'unchanged: selected archive and vanilla visual closures agree'
                continue
        except (ValueError, KeyError, TypeError, struct.error, zlib.error) as error:
            kept[canonical] = f'asset_unresolved: {error}'
            continue
        if reason:
            kept[canonical] = reason
            continue
        guard = guard_for_path(path)
        if guard and not explicit_carrier(archived):
            kept[canonical] = 'ordinary_carrier: no explicitly decorative model for this live vanilla source'
            continue
        # Never choose a purely invisible/missing representative for a stand-alone block.
        first = next((model['model'] for model in models_in(archived)
                      if arch.inherited(arch.geometry(model['model'], True))[0]), None)
        if first is None:
            kept[canonical] = 'no_visible_geometry: archived model has no geometry'
            continue
        digest = hashlib.sha256(source.encode('utf-8')).hexdigest()[:16]
        target = PREFIX + path + ('/' + digest if props else '')
        # The original weighted arrays, their order, rotations and multipart
        # groups remain intact; normalization above is only for comparison.
        baked = ({'variants': {'': arch.replace_models(archived[0], True)}} if len(archived) == 1 else
                 {'multipart': [{'apply': arch.replace_models(part, True)} for part in archived]})
        layers = sorted(arch.tint_indices(baked))
        files[asset(target, 'blockstates', 'json')] = dump(copy_closure(arch, baked, files))
        preview = copy_closure(arch, arch.geometry(first, True), files)
        files[asset(target, 'items', 'json')] = dump(item_model(name, preview, layers, vanilla))
        files[f"data/arcana/loot_table/blocks/{target.split(':')[1]}.json"] = dump({
            'type': 'minecraft:block', 'pools': [{'rolls': 1, 'entries': [{'type': 'minecraft:item', 'name': target}],
                                                 'conditions': [{'condition': 'minecraft:survives_explosion'}]}]})
        row = blocks[canonical] = {'name': target, 'properties': {}}
        if source != canonical:
            row['source'] = source
        if guard:
            row['guard'] = guard
        if path in BULK_FULL and not props and not guard and arch.opaque_full_cube(archived) and vanilla.opaque_full_cube(current):
            row['bulk'] = True
        if layers:
            tints[target] = layers
        for tag, members in vanilla_tags.items():
            if name in members:
                tags[tag].add(target)
    for tag, members in tags.items():
        files[TAG_DIR + tag + '.json'] = dump({'replace': False, 'values': sorted(members)})
    files[MAP] = dump({'blocks': blocks, 'kept': kept})
    files[TINTS] = dump(tints)
    counts = Counter(reason.partition(':')[0] for reason in kept.values())
    cells = Counter()
    for key, reason in kept.items():
        cells[reason.partition(':')[0]] += states[key]
    bulk = {key for key, row in blocks.items() if row.get('bulk')}
    guarded = {key for key, row in blocks.items() if row.get('guard')}
    print(f'{len(blocks)} mapped inventory states ({sum(states[k] for k in blocks):,} candidate cells, '
          f'{len({row["name"] for row in blocks.values()})} native blocks), '
          f'{len(kept)} kept, {len(tints)} tint definitions, {len(files)} generated files')
    print(f'  bulk: {len(bulk)} states, {sum(states[k] for k in bulk):,} cells')
    print(f'  guard: {len(guarded)} states, {sum(states[k] for k in guarded):,} candidates requiring context')
    for category, count in sorted(counts.items()):
        print(f'  {category}: {count} states, {cells[category]:,} cells')
    return files


def merge_hub_tag(path, values, owned_prefix):
    """Replace one generator's additive contributions, preserving all sibling contributions."""
    prefixes = (PREFIX, RESTORED_PREFIX, EXTENDED_PREFIX, 'arcana:hub_material/')
    members = set(values)
    if owned_prefix not in prefixes or not all(v.startswith(owned_prefix) for v in members):
        raise ValueError(f'Unexpected Hub tag ownership: {path}')
    if path.exists():
        old = json.loads(path.read_bytes())
        furniture = path.name == 'blocks_motion_no_leaves.json' and path.parent.name == 'block'
        if (not isinstance(old, dict) or old.keys() != {'replace', 'values'} or old['replace'] is not False or
                not isinstance(old['values'], list) or not all(isinstance(v, str) and (v.startswith(prefixes) or
                        furniture and v == '#arcana:furniture') for v in old['values'])):
            raise ValueError(f'Refusing to overwrite a shared Minecraft tag: {path}')
        members.update(v for v in old['values'] if not v.startswith(owned_prefix))
    return dump({'replace': False, 'values': sorted(members)}) if members else None


def sync(resources, files, check):
    existing = {p.relative_to(resources).as_posix() for owned in OWNED for p in (resources / owned).rglob('*') if p.is_file()}
    for tag in VANILLA_TAGS:
        name = TAG_DIR + tag + '.json'
        path = resources / name
        if path.exists():
            existing.add(name)
        values = json.loads(files[name])['values'] if name in files else ()
        if (merged := merge_hub_tag(path, values, PREFIX)) is not None:
            files[name] = merged
    stale = existing - files.keys()
    changed = [name for name, data in files.items() if not (path := resources / name).is_file() or path.read_bytes() != data]
    if check:
        if stale or changed:
            raise ValueError(f'Generated physical assets differ ({len(changed)} changed/missing, {len(stale)} stale)')
        return
    for name in changed:
        path = resources / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(files[name])
    for name in sorted(stale):
        (resources / name).unlink()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pack', type=Path, default=PROJECT.parent / 'arcana/build/Arcana-Resources-1.13.3.zip')
    parser.add_argument('--client', type=Path, default=PROJECT.parent / 'arcana/build/client-26.3.jar')
    parser.add_argument('--resources', type=Path, default=PROJECT / 'src/main/resources')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--inventory', type=Path, default=PROJECT / 'build/hub-physical-inventory.json')
    mode.add_argument('--representative', action='store_true', help='fixture only; requires a separate --resources directory')
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    try:
        if args.representative and args.resources.resolve() == (PROJECT / 'src/main/resources').resolve():
            raise ValueError('--representative cannot write production resources')
        states = REPRESENTATIVE if args.representative else json.loads(args.inventory.read_text(encoding='utf-8-sig'))['states']
        if not isinstance(states, dict) or not states:
            raise ValueError('Expected a non-empty canonical state count map')
        for key, count in states.items():
            if state_key(*parse_state(key)) != key or type(count) is not int or count <= 0:
                raise ValueError(f'Invalid inventory entry: {key!r} / {count!r}')
        with ZipFile(args.pack) as pack, ZipFile(args.client) as client:
            arch, vanilla = PhysicalArchive(pack, client), PhysicalArchive(client, client)
            vanilla.pack_index = {}
            files = compile_assets(arch, vanilla, states)
        sync(args.resources, files, args.check)
    except (ValueError, KeyError, OSError) as error:
        parser.exit(1, str(error) + '\n')


if __name__ == '__main__':
    main()
