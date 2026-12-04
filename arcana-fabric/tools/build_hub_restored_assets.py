"""Generate 1.3.0 Hub restoration resources from the 1.13.3 pack and 26.3 JAR.

Use python -IB. Both archives are opened read-only; --check compares the
owned resources and just this generator's contribution to additive tags.
"""

import argparse
from functools import cache
import hashlib
from itertools import product
import json
from pathlib import Path
import sys
from zipfile import BadZipFile, ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_hub_decoration_assets import (PROJECT, asset, dump, identifier, parse_props, state_key)
from build_hub_physical_assets import (RESTORED_PREFIX as PREFIX, PhysicalArchive, item_model, merge_hub_tag)

MAP = 'arcana/hub-restored-map.json'
LANG = 'assets/arcana_hub_restored/lang'
LOOT = 'data/arcana/loot_table/blocks/hub_restored'
RECIPE = 'data/arcana/recipe/hub_restored'
TAG = 'data/minecraft/tags/'
OWNED = ('assets/arcana/blockstates/hub_restored', 'assets/arcana/models/hub_restored',
         'assets/arcana/items/hub_restored', 'assets/arcana/textures/block/hub_restored', LANG, LOOT, RECIPE)
RELOCATE = {'arcana:hub/model/': PREFIX + 'model/', 'arcana:block/hub/': 'arcana:block/hub_restored/'}
TRAPDOORS = tuple(f'{wood}_trapdoor' for wood in ('oak', 'jungle', 'acacia', 'dark_oak', 'spruce', 'birch', 'iron'))
UNPACK = {
    'gold_block': ('gold_ingot_from_gold_block', 'gold_ingot'), 'coal_block': ('coal', 'coal'),
    'iron_block': ('iron_ingot_from_iron_block', 'iron_ingot'), 'diamond_block': ('diamond', 'diamond'),
    'emerald_block': ('emerald', 'emerald'), 'redstone_block': ('redstone', 'redstone'),
}
COOK = {
    'coal_ore': 'coal', 'iron_ore': 'iron_ingot', 'gold_ore': 'gold_ingot', 'diamond_ore': 'diamond',
    'emerald_ore': 'emerald', 'lapis_ore': 'lapis_lazuli', 'nether_quartz_ore': 'quartz',
}
NAMES = {
    'oak_trapdoor': '橡木活板门', 'jungle_trapdoor': '丛林木活板门', 'acacia_trapdoor': '金合欢木活板门',
    'dark_oak_trapdoor': '深色橡木活板门', 'spruce_trapdoor': '云杉木活板门', 'birch_trapdoor': '白桦木活板门',
    'iron_trapdoor': '铁活板门', 'gold_block': '金块', 'coal_block': '煤炭块', 'iron_block': '铁块',
    'diamond_block': '钻石块', 'emerald_block': '绿宝石块', 'redstone_block': '红石块', 'coal_ore': '煤矿石',
    'iron_ore': '铁矿石', 'gold_ore': '金矿石', 'diamond_ore': '钻石矿石', 'emerald_ore': '绿宝石矿石',
    'lapis_ore': '青金石矿石', 'nether_quartz_ore': '下界石英矿石',
}
TRAP_PROPS = {
    'facing': ('north', 'east', 'south', 'west'), 'half': ('bottom', 'top'), 'open': ('false', 'true'),
    'powered': ('false', 'true'), 'waterlogged': ('false', 'true'),
}
VISUAL = {'facing', 'half', 'open'}
TRAP_DEFAULT = {'facing': 'north', 'half': 'bottom', 'open': 'false', 'powered': 'false', 'waterlogged': 'false'}


def relocate(node):
    if isinstance(node, str):
        for before, after in RELOCATE.items():
            if node.startswith(before):
                return after + node[len(before):]
    elif isinstance(node, dict):
        return {key: relocate(value) for key, value in node.items()}
    elif isinstance(node, list):
        return [relocate(value) for value in node]
    return node


class RestoredArchive(PhysicalArchive):
    def texture(self, raw, block):
        # Compiler resolves old paths/atlas aliases and copies archived art with
        # its .mcmeta. Also snapshot unchanged client sprites into this closure.
        ref = super().texture(raw, block)
        if not ref.startswith('minecraft:') or ref == 'minecraft:missingno':
            return ref
        png = asset(ref, 'textures', 'png')
        image = self.read((self.client, png))
        meta = self.read((self.client, png + '.mcmeta'), limit=100_000) if png + '.mcmeta' in self.client_index else b''
        if meta:
            json.loads(meta)
        target = f'arcana:block/hub/{hashlib.sha256(image + bytes(1) + meta).hexdigest()[:24]}'
        output = asset(target, 'textures', 'png')
        self.files[output] = image
        if meta:
            self.files[output + '.mcmeta'] = meta
        self.sprites[identifier(raw), block] = target
        return target


class EmittedArchive(PhysicalArchive):
    def geometry(self, raw, block, parents=()):
        if not raw.startswith(PREFIX + 'model/') or asset(raw, 'models', 'json') not in self.files:
            raise ValueError(f'Model escaped restored closure: {raw}')
        return raw

    def sprite(self, ref):
        if ref not in ('missingno', 'minecraft:missingno') and (
                not ref.startswith('arcana:block/hub_restored/') or asset(ref, 'textures', 'png') not in self.files):
            raise ValueError(f'Texture escaped restored closure: {ref}')
        return super().sprite(ref)


def variants(archive, name, trapdoor):
    root = archive.root(name)
    if set(root) - {'variants', 'comment', '__comment', 'credit'} or not isinstance(root.get('variants'), dict):
        raise ValueError(f'Expected a selector-only blockstate for {name}')
    for selector in root['variants']:
        props = parse_props(selector)
        if props.keys() != (VISUAL if trapdoor else set()) or any(value not in TRAP_PROPS[k] for k, value in props.items()):
            raise ValueError(f'Unexpected selector {selector!r} for {name}')
    if len(root['variants']) != (16 if trapdoor else 1):
        raise ValueError(f'Unexpected selector count for {name}')
    return root['variants']


def select(variant_map, name, props):
    hits = [node for key, node in variant_map.items() if all(props.get(k) == v for k, v in parse_props(key).items())]
    if len(hits) != 1:
        raise ValueError(f'Expected one selector for {state_key(name, props)}, got {len(hits)}')
    return hits[0]


def options(node):
    return node if isinstance(node, list) else [node]


def check_variants(old, current, emitted, name, target, trapdoor):
    original, vanilla = (variants(archive, name, trapdoor) for archive in (old, current))
    baked = json.loads(emitted.files[asset(target, 'blockstates', 'json')])['variants']
    if original.keys() != baked.keys():
        raise ValueError(f'Selector keys changed for {name}')
    checked = changed = 0
    for values in (product(*TRAP_PROPS.values()) if trapdoor else [()]):
        props = dict(zip(TRAP_PROPS, values))
        before, after = select(original, name, props), select(baked, target, props)
        if type(before) is not type(after) or len(options(before)) != len(options(after)):
            raise ValueError(f'Variant weighting shape changed for {state_key(name, props)}')
        for archived, restored in zip(options(before), options(after)):
            if (archived | {'model': restored['model']}) != restored or (
                    old.geometry_signature(archived['model']) != emitted.geometry_signature(restored['model'])):
                raise ValueError(f'Variant transforms or visual closure changed for {state_key(name, props)}')
        checked += 1
        changed += old.signature([before]) != current.signature([select(vanilla, name, props)])
    if checked != (64 if trapdoor else 1):
        raise ValueError(f'Incomplete full-state enumeration for {name}')
    origin = 'archive selectors' if asset(name, 'blockstates', 'json') in old.pack_index else 'vanilla selectors + archive overlay'
    print(f'  {name}: {len(original):2} selectors; {checked:2}/{checked:2} states match {origin}; '
          f'{changed:2}/{checked:2} differ from unmodified 26.3')
    return checked


def vanilla_object(archive, path):
    return archive.object((archive.client, path))


def loot_table(archive, block, source, target):
    table = vanilla_object(archive, f'data/minecraft/loot_table/blocks/{block}.json')

    def rewrite(entries):
        count = 0
        for entry in entries:
            if entry.get('type') == 'minecraft:item' and entry.get('name') == source:
                entry['name'] = target
                count += 1
            count += rewrite(entry.get('children', []))
        return count

    if sum(rewrite(pool['entries']) for pool in table['pools']) != 1:
        raise ValueError(f'Expected exactly one self-drop entry in the vanilla loot for {source}')
    return dump(table)


def recipes(archive, files):
    def load(name):
        return vanilla_object(archive, f'data/minecraft/recipe/{name}.json')

    for block, (name, result) in UNPACK.items():
        recipe = load(name)
        if (recipe['type'] != 'minecraft:crafting_shapeless' or recipe['ingredients'] != ['minecraft:' + block] or
                recipe['result'] != {'count': 9, 'id': 'minecraft:' + result}):
            raise ValueError(f'Unexpected vanilla unpacking recipe {name}')
        files[f'{RECIPE}/{name}.json'] = dump(recipe | {'ingredients': [PREFIX + block]})
    for ore, result in COOK.items():
        for method in ('smelting', 'blasting'):
            name = (('quartz' if method == 'smelting' else 'quartz_from_blasting') if ore == 'nether_quartz_ore'
                    else f'{result}_from_{method}_{ore}')
            recipe = load(name)
            if (recipe['type'] != 'minecraft:' + method or recipe['ingredient'] != 'minecraft:' + ore or
                    recipe['result'] != {'id': 'minecraft:' + result}):
                raise ValueError(f'Unexpected vanilla cooking recipe {name}')
            files[f'{RECIPE}/{name}.json'] = dump(recipe | {'ingredient': PREFIX + ore})


def tag_members(archive, sources, items=None):
    tags = {}
    for kind in ('block', 'item'):
        members_by_source = items if kind == 'item' and items is not None else sources
        base = TAG + kind + '/'
        paths = {path[len(base):-5]: path for path in archive.client_index if path.startswith(base) and path.endswith('.json')}
        resolving = set()

        @cache
        def resolve(name):
            if name in resolving:
                raise ValueError(f'Cycle in vanilla {kind} tags at {name}')
            resolving.add(name)
            found = set()
            for raw in vanilla_object(archive, paths[name])['values']:
                token = raw['id'] if isinstance(raw, dict) else raw
                ref = identifier(token.removeprefix('#'))
                if token.startswith('#'):
                    namespace, path = ref.split(':')
                    if namespace == 'minecraft' and path in paths:
                        found.update(resolve(path))
                    elif not isinstance(raw, dict) or raw.get('required', True):
                        raise ValueError(f'Unknown vanilla tag reference {ref} in {kind}/{name}')
                elif ref in members_by_source:
                    found.add(members_by_source[ref])
            resolving.remove(name)
            return found

        for name, path in sorted(paths.items()):
            if members := resolve(name):
                tags[path] = members
    return tags


def compile_assets(pack, client):
    archived, vanilla = RestoredArchive(pack, client), PhysicalArchive(client, client)
    vanilla.pack_index = {}
    if vanilla_object(vanilla, 'version.json').get('id') != '26.3':
        raise ValueError('Expected the Minecraft 26.3 client JAR')
    files, sources, lang_en, lang_zh = {}, {}, {}, {}
    en = vanilla_object(vanilla, 'assets/minecraft/lang/en_us.json')
    blocks = (*TRAPDOORS, *UNPACK, *COOK)
    for block in blocks:
        source, target = 'minecraft:' + block, PREFIX + block
        sources[source] = target
        trapdoor = block in TRAPDOORS
        original = variants(archived, source, trapdoor)
        baked = archived.replace_models(original, True)
        files[asset(target, 'blockstates', 'json')] = dump({'variants': relocate(baked)})
        preview = options(select(baked, source, TRAP_DEFAULT if trapdoor else {}))[0]
        files[asset(target, 'items', 'json')] = dump(relocate(item_model(
            source, preview['model'], sorted(archived.tint_indices(preview)), vanilla)))
        files[f'{LOOT}/{block}.json'] = loot_table(vanilla, block, source, target)
        key = 'block.arcana.hub_restored.' + block
        lang_en[key] = 'Restored ' + en['block.minecraft.' + block]
        lang_zh[key] = '复原' + NAMES[block]
    for path, data in archived.files.items():
        if path.startswith('assets/arcana/models/hub/model/'):
            path = path.replace('/models/hub/', '/models/hub_restored/', 1)
            data = dump(relocate(json.loads(data)))
        elif path.startswith('assets/arcana/textures/block/hub/'):
            path = path.replace('/textures/block/hub/', '/textures/block/hub_restored/', 1)
        else:
            raise ValueError(f'Unexpected dependency outside the private closure: {path}')
        files[path] = data
    files[MAP] = dump({'sources': sources})
    files[f'{LANG}/en_us.json'], files[f'{LANG}/zh_cn.json'] = dump(lang_en), dump(lang_zh)
    recipes(vanilla, files)
    tags = tag_members(vanilla, sources)
    emitted = EmittedArchive(client, client)
    emitted.files = files
    full_states = 0
    for source, target in sources.items():
        is_trapdoor = source.removeprefix('minecraft:') in TRAPDOORS
        count = check_variants(archived, vanilla, emitted, source, target, is_trapdoor)
        if is_trapdoor:
            full_states += count
    if full_states != 448:
        raise ValueError(f'Expected 448 full trapdoor states, verified {full_states}')
    print(f'{len(sources)} block IDs; {full_states} full trapdoor states (powered/waterlogged independently enumerated); '
          f'{len(files)} owned resources and {len(tags)} additive tags; '
          f'{sum(path.endswith(".mcmeta") for path in files)} animation sidecars')
    return files, tags


def sync(resources, owned_files, tags, check):
    files = dict(owned_files)
    if any(name != MAP and not name.startswith(tuple(root + '/' for root in OWNED)) for name in files):
        raise ValueError('Refusing to write outside restored resource ownership')
    existing = {p.relative_to(resources).as_posix() for owned in OWNED
                for p in (resources / owned).rglob('*') if p.is_file()}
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
    changed = sorted(name for name, data in files.items()
                     if not (path := resources / name).is_file() or path.read_bytes() != data)
    if check:
        if changed or stale:
            raise ValueError(f'Restored resources differ ({len(changed)} changed/missing, {len(stale)} stale): '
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
