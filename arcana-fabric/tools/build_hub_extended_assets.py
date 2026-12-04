"""Compile and audit the selected Hub extension against the unmodified 1.13.3 ZIP and 26.3 JAR.

Run with python -IB; archives are read in place, never extracted. --check is read-only.
Historical blockstates override 26.3 selectors only when present in the pack. Model,
texture, animation and inventory dependencies are isolated under Arcana identifiers.
"""

import argparse
import hashlib
from itertools import product
import json
from pathlib import Path
import sys
from zipfile import BadZipFile, ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_hub_decoration_assets import BUILTIN_MODELS, PROJECT, asset, dump, parse_props, state_key
from build_hub_physical_assets import EXTENDED_PREFIX as PREFIX, PhysicalArchive, merge_hub_tag
from build_hub_restored_assets import options, select, tag_members, vanilla_object

MAP = 'arcana/hub-extended-map.json'
LANG = 'assets/arcana_hub_extended/lang'
LOOT = 'data/arcana/loot_table/blocks/hub_extended'
RECIPE = 'data/arcana/recipe/hub_extended'
TAG = 'data/minecraft/tags/'
OWNED = ('assets/arcana/blockstates/hub_extended', 'assets/arcana/models/hub_extended',
         'assets/arcana/items/hub_extended', 'assets/arcana/textures/block/hub_extended',
         'assets/arcana/textures/item/hub_extended', LANG, LOOT, RECIPE)
RELOCATE = {'arcana:hub/model/': PREFIX + 'model/', 'arcana:block/hub/': 'arcana:block/hub_extended/',
            'arcana:item/hub/': 'arcana:item/hub_extended/'}

NAMES = {
    'lime_concrete': '黄绿色混凝土', 'polished_diorite': '磨制闪长岩', 'acacia_planks': '金合欢木板',
    'cut_red_sandstone': '切制红砂岩', 'jungle_button': '丛林木按钮', 'sea_pickle': '海泡菜',
    'acacia_stairs': '金合欢木楼梯', 'sandstone_stairs': '砂岩楼梯', 'obsidian': '黑曜石',
    'sponge': '海绵', 'wet_sponge': '湿海绵', 'spruce_planks': '云杉木板',
    'cracked_stone_bricks': '裂纹石砖', 'red_concrete': '红色混凝土', 'white_terracotta': '白色陶瓦',
    'oak_planks': '橡木板', 'jungle_planks': '丛林木板', 'diorite': '闪长岩', 'chiseled_sandstone': '錾制砂岩',
}
FULL = set(NAMES) - {'jungle_button', 'sea_pickle', 'acacia_stairs', 'sandstone_stairs'}
BOOL = ('false', 'true')
FACING = ('north', 'east', 'south', 'west')
STAIR = {'facing': FACING, 'half': ('bottom', 'top'),
         'shape': ('straight', 'inner_left', 'inner_right', 'outer_left', 'outer_right'), 'waterlogged': BOOL}
DOMAINS = {'jungle_button': {'face': ('floor', 'wall', 'ceiling'), 'facing': FACING, 'powered': BOOL},
           'sea_pickle': {'pickles': ('1', '2', '3', '4'), 'waterlogged': BOOL},
           'acacia_stairs': STAIR, 'sandstone_stairs': STAIR}
ARCHIVE_STATES = {'jungle_button', 'sea_pickle', 'acacia_stairs'}


def relocate(value):
    if isinstance(value, str):
        for before, after in RELOCATE.items():
            if value.startswith(before):
                return after + value[len(before):]
    elif isinstance(value, list):
        return [relocate(child) for child in value]
    elif isinstance(value, dict):
        return {key: relocate(child) for key, child in value.items()}
    return value


class ExtendedArchive(PhysicalArchive):
    def texture(self, raw, block):
        ref = super().texture(raw, block)
        if not ref.startswith('minecraft:') or ref == 'minecraft:missingno':
            return ref
        path = asset(ref, 'textures', 'png')
        image = self.read((self.client, path))
        meta = self.read((self.client, path + '.mcmeta'), limit=100_000) if path + '.mcmeta' in self.client_index else b''
        if meta:
            json.loads(meta)
        atlas = 'item' if not block and ref.startswith('minecraft:item/') else 'block'
        target = f'arcana:{atlas}/hub/{hashlib.sha256(image + bytes(1) + meta).hexdigest()[:24]}'
        output = asset(target, 'textures', 'png')
        self.files[output] = image
        if meta:
            self.files[output + '.mcmeta'] = meta
        return target


class EmittedArchive(PhysicalArchive):
    def geometry(self, raw, block, parents=()):
        if not raw.startswith(PREFIX + 'model/') or asset(raw, 'models', 'json') not in self.files:
            raise ValueError(f'Model escaped extension closure: {raw}')
        return raw

    def sprite(self, ref):
        if ref not in ('missingno', 'minecraft:missingno') and (
                not ref.startswith(('arcana:block/hub_extended/', 'arcana:item/hub_extended/')) or
                asset(ref, 'textures', 'png') not in self.files):
            raise ValueError(f'Texture escaped extension closure: {ref}')
        return super().sprite(ref)

    def verify_models(self):
        for name, data in self.files.items():
            if not name.startswith('assets/arcana/models/'):
                continue
            model = json.loads(data)
            if (parent := model.get('parent')) and parent not in BUILTIN_MODELS:
                self.geometry(parent, True)
            for ref in model.get('textures', {}).values():
                if isinstance(ref, dict):
                    ref = ref['sprite']
                if not ref.startswith('#'):
                    self.sprite(ref)


def variant_groups(archive, source, schema):
    root = archive.root(source)
    if set(root) - {'variants', 'comment', '__comment', 'credit'} or not isinstance(root.get('variants'), dict):
        raise ValueError(f'Expected selector-only blockstate for {source}')
    variants = root['variants']
    visible = set(schema) - ({'waterlogged'} if schema is STAIR else set())
    for key in variants:
        props = parse_props(key)
        if set(props) != visible or any(value not in schema[k] for k, value in props.items()):
            raise ValueError(f'Unexpected selector {key!r} for {source}')
    states = [dict(zip(schema, values)) for values in product(*schema.values())]
    if len(states) != len(variants) * (2 if schema is STAIR else 1):
        raise ValueError(f'Unexpected selector count for {source}')
    return variants, states


def check_states(archived, vanilla, emitted, source, target, block):
    schema = DOMAINS.get(block, {})
    historical, states = variant_groups(archived, source, schema)
    current, _ = variant_groups(vanilla, source, schema)
    baked = json.loads(emitted.files[asset(target, 'blockstates', 'json')])['variants']
    if historical.keys() != baked.keys():
        raise ValueError(f'Selector keys changed for {source}')
    changed = 0
    for props in states:
        original, restored = select(historical, source, props), select(baked, target, props)
        if type(original) is not type(restored) or len(options(original)) != len(options(restored)):
            raise ValueError(f'Variant weighting shape changed for {state_key(source, props)}')
        for before, after in zip(options(original), options(restored)):
            if (before | {'model': after['model']}) != after or (
                    archived.geometry_signature(before['model']) != emitted.geometry_signature(after['model'])):
                raise ValueError(f'Variant transforms or visual closure changed for {state_key(source, props)}')
        if block in FULL and not (archived.opaque_full_cube([original]) and vanilla.opaque_full_cube([select(current, source, props)])):
            raise ValueError(f'Unproven opaque cube: {source}')
        changed += archived.signature([original]) != vanilla.signature([select(current, source, props)])
    if not changed:
        raise ValueError(f'No proven historical appearance difference for {source}')
    print(f'  {block}: {len(historical):2} selectors, {len(states):2} full states; {changed:2} differ from vanilla')
    return len(states)


def loot(archive, block, source, target):
    table = vanilla_object(archive, f'data/minecraft/loot_table/blocks/{block}.json')
    if table.get('random_sequence') != f'minecraft:blocks/{block}':
        raise ValueError(f'Unexpected vanilla loot random sequence for {source}')
    table['random_sequence'] = target.replace(PREFIX, 'arcana:blocks/hub_extended/', 1)
    count = 0

    def rewrite(node):
        nonlocal count
        if isinstance(node, list):
            return [rewrite(child) for child in node]
        if isinstance(node, dict):
            result = {key: rewrite(child) for key, child in node.items()}
            if (node.get('type'), node.get('name')) == ('minecraft:item', source):
                result['name'] = target
                count += 1
            if node.get('type') == 'minecraft:match_block' and node.get('blocks') == source:
                result['blocks'] = target
                count += 1
            return result
        return node

    result = rewrite(table)
    if count != (4 if block == 'sea_pickle' else 1):
        raise ValueError(f'Unexpected self-references in vanilla loot table for {source}: {count}')
    return dump(result)


def compile_assets(pack, client):
    archived, vanilla = ExtendedArchive(pack, client), PhysicalArchive(client, client)
    vanilla.pack_index = {}
    if vanilla_object(vanilla, 'version.json').get('id') != '26.3':
        raise ValueError('Expected the Minecraft 26.3 client JAR')
    sources = {'minecraft:' + name: PREFIX + name for name in NAMES}
    en = vanilla_object(vanilla, 'assets/minecraft/lang/en_us.json')
    files, lang_en, lang_zh = {}, {}, {}
    for block, zh in NAMES.items():
        source = 'minecraft:' + block
        target = sources[source]
        has_selector_patch = asset(source, 'blockstates', 'json') in archived.pack_index
        if has_selector_patch != (block in ARCHIVE_STATES):
            raise ValueError(f'Unexpected archive provenance for {source}')
        root, _ = variant_groups(archived, source, DOMAINS.get(block, {}))
        files[asset(target, 'blockstates', 'json')] = dump({'variants': relocate(archived.replace_models(root, True))})
        # Old packs can supply an item definition, or override an inventory model/texture
        # pulled from the vanilla definition. Do not substitute a random placed variant.
        item = archived.object(archived.find(asset(source, 'items', 'json')))
        files[asset(target, 'items', 'json')] = dump(relocate(archived.replace_models(item, False)))
        files[f'{LOOT}/{block}.json'] = loot(vanilla, block, source, target)
        key = 'block.arcana.hub_extended.' + block
        lang_en[key], lang_zh[key] = 'Restored ' + en['block.minecraft.' + block], '复原' + zh
    for path, data in archived.files.items():
        if path.startswith('assets/arcana/models/hub/model/'):
            path = path.replace('/models/hub/', '/models/hub_extended/', 1)
            data = dump(relocate(json.loads(data)))
        elif path.startswith(('assets/arcana/textures/block/hub/', 'assets/arcana/textures/item/hub/')):
            path = path.replace('/hub/', '/hub_extended/', 1)
        else:
            raise ValueError(f'Unexpected dependency outside private closure: {path}')
        files[path] = data
    for recipe, ingredient, result in (('sponge', 'wet_sponge', 'sponge'),
                                       ('lime_dye_from_smelting', 'sea_pickle', 'lime_dye')):
        source = vanilla_object(vanilla, f'data/minecraft/recipe/{recipe}.json')
        result_id = 'minecraft:' + result
        if (source['type'], source['ingredient'], source['result']) != ('minecraft:smelting', 'minecraft:' + ingredient,
                                                                      {'id': result_id}):
            raise ValueError(f'Unexpected vanilla cooking recipe {recipe}')
        files[f'{RECIPE}/{recipe}.json'] = dump(source | {'ingredient': sources['minecraft:' + ingredient],
                                                         'result': {'id': sources.get(result_id, result_id)}})
    files[MAP] = dump({'sources': sources})
    files[f'{LANG}/en_us.json'], files[f'{LANG}/zh_cn.json'] = dump(lang_en), dump(lang_zh)
    tags = tag_members(vanilla, sources)
    if tags.get(TAG + 'block/nether_portal_frame.json') != {PREFIX + 'obsidian'}:
        raise ValueError('Obsidian no longer uses the expected vanilla portal frame tag')
    emitted = EmittedArchive(client, client)
    emitted.files = files
    emitted.verify_models()
    states = sum(check_states(archived, vanilla, emitted, 'minecraft:' + block,
                              sources['minecraft:' + block], block) for block in NAMES)
    if states != 207:
        raise ValueError(f'Expected 207 extension states, verified {states}')
    print(f'{len(sources)} IDs; {states} full states; {len(files)} owned resources, {len(tags)} additive tags')
    return files, tags


def sync(resources, files, tags, check):
    files = dict(files)
    if any(name != MAP and not name.startswith(tuple(root + '/' for root in OWNED)) for name in files):
        raise ValueError('Refusing to write outside extension resource ownership')
    existing = {p.relative_to(resources).as_posix() for owned in OWNED for p in (resources / owned).rglob('*') if p.is_file()}
    if (resources / MAP).is_file():
        existing.add(MAP)
    shared = set(tags)
    for kind in ('block', 'item'):
        for path in (resources / TAG / kind).rglob('*.json'):
            if path.is_file() and PREFIX.encode() in path.read_bytes():
                shared.add(path.relative_to(resources).as_posix())
    for name in shared:
        path = resources / name
        if path.is_file():
            existing.add(name)
        if (merged := merge_hub_tag(path, tags.get(name, ()), PREFIX)) is not None:
            files[name] = merged
    stale = sorted(existing - files.keys())
    changed = sorted(name for name, data in files.items() if not (path := resources / name).is_file() or path.read_bytes() != data)
    if check:
        if stale or changed:
            raise ValueError(f'Extended resources differ ({len(changed)} changed/missing, {len(stale)} stale): '
                             + ', '.join((changed + stale)[:8]))
        return
    for name in changed:
        path = resources / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(files[name])
    for name in stale:
        (resources / name).unlink()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pack', type=Path, default=PROJECT.parent / 'arcana/build/Arcana-Resources-1.13.3.zip')
    parser.add_argument('--client', type=Path, default=PROJECT.parent / 'arcana/build/client-26.3.jar')
    parser.add_argument('--resources', type=Path, default=PROJECT / 'src/main/resources')
    parser.add_argument('--check', action='store_true', help='validate without changing generated resources')
    args = parser.parse_args()
    try:
        with ZipFile(args.pack) as pack, ZipFile(args.client) as client:
            files, tags = compile_assets(pack, client)
        sync(args.resources, files, tags, args.check)
    except (ValueError, KeyError, OSError, BadZipFile) as error:
        parser.exit(1, str(error) + '\n')


if __name__ == '__main__':
    main()
