"""Install private 26.3 material recipe derivatives without editing vanilla datapack rules.

Each derivative requires a material ingredient (not merely a material output). Copying
vanilla ingredients alone would cause vanilla-only crafting to select a restoration.
"""

import argparse
import json
from functools import cache
from pathlib import Path, PurePosixPath
from zipfile import ZipFile

PROJECT = Path(__file__).resolve().parents[1]
RESOURCES = PROJECT / 'src/main/resources'
CLIENT = PROJECT.parent / 'arcana/build/client-26.3.jar'
ROOT = 'data/minecraft/recipe/'
OUTPUT = 'data/arcana/recipe/hub_material'
MAPS = ('hub-material-blocks-map.json', 'hub-extended-map.json', 'hub-restored-map.json')
COOKING = {'minecraft:smelting', 'minecraft:blasting', 'minecraft:smoking',
           'minecraft:campfire_cooking', 'minecraft:stonecutting'}


def derive(recipe, replacements, material, tag_members):
    """Copy an ordinary recipe shape, with at least one mandatory exact Arcana input."""
    if not isinstance(recipe.get('result'), dict) or not isinstance(recipe['result'].get('id'), str):
        return None
    kind = recipe['type']
    result = recipe['result']['id']
    restored_result = replacements.get(result, result)
    used = set()

    def ingredient(original):
        if isinstance(original, str):
            if original.startswith('#'):
                # The vanilla tag already accepts added members. Only split it when there
                # is a corresponding historical output, e.g. oak logs -> old oak planks.
                if restored_result == result:
                    return original
                names = tag_members(original[1:])
            else:
                names = (original,)
        elif isinstance(original, list) and all(isinstance(value, str) and not value.startswith('#') for value in original):
            names = original
        else:
            return original
        sources = sorted(set(names) & replacements.keys())
        if not sources:
            return original
        used.update(sources)
        targets = [replacements[name] for name in sources]
        return targets[0] if len(targets) == 1 else targets

    if kind == 'minecraft:crafting_shaped':
        slots = {'key': {key: ingredient(value) for key, value in recipe['key'].items()}}
    elif kind == 'minecraft:crafting_shapeless':
        slots = {'ingredients': [ingredient(value) for value in recipe['ingredients']]}
    elif kind in COOKING:
        slots = {'ingredient': ingredient(recipe['ingredient'])}
    else:
        return None

    if not used or (not (used & material.keys()) and result not in material):
        return None
    return recipe | slots | {'result': recipe['result'] | {'id': restored_result}}


def sources(resources):
    all_sources = {}
    material = None
    for filename in MAPS:
        data = json.loads((resources / 'arcana' / filename).read_text(encoding='utf-8'))['sources']
        if all_sources.keys() & data.keys() or not all(source.startswith('minecraft:') and target.startswith('arcana:')
                                                       for source, target in data.items()):
            raise ValueError(f'Invalid or overlapping item scope: {filename}')
        all_sources.update(data)
        if material is None:
            material = data
    return all_sources, material


def compile_recipes(archive, replacements, material):
    if json.loads(archive.read('version.json')).get('id') != '26.3':
        raise ValueError('Expected Minecraft 26.3 client JAR')
    paths = set(archive.namelist())

    @cache
    def tag_members(ident):
        namespace, name = ident.split(':', 1)
        path = f'data/{namespace}/tags/item/{name}.json'
        if path not in paths:
            return frozenset()
        members = set()
        for item in json.loads(archive.read(path))['values']:
            value = item if isinstance(item, str) else item['id']
            if value.startswith('#'):
                members.update(tag_members(value[1:]))
            else:
                members.add(value)
        return frozenset(members)

    files = {}
    for path in sorted(paths):
        if path.startswith(ROOT) and path.endswith('.json'):
            name = path.removeprefix(ROOT)
            if PurePosixPath(name).is_absolute() or '..' in PurePosixPath(name).parts or '\\' in name:
                raise ValueError(f'Invalid recipe path: {name!r}')
            recipe = derive(json.loads(archive.read(path)), replacements, material, tag_members)
            if recipe is not None:
                files[name] = (json.dumps(recipe, ensure_ascii=False, sort_keys=True, indent=2) + '\n').encode()
    return files


def sync(root, files, check):
    actual = {p.relative_to(root).as_posix() for p in root.rglob('*.json')}
    if check:
        stale = sorted(actual ^ files.keys())
        stale += [name for name in sorted(actual & files.keys()) if (root / name).read_bytes() != files[name]]
        if stale:
            raise ValueError(f'Material recipes are out of date: {stale[:12]}')
        return
    for name in actual - files.keys():
        (root / name).unlink()
    for name, contents in files.items():
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(contents)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--resources', type=Path, default=RESOURCES)
    parser.add_argument('--client', type=Path, default=CLIENT)
    parser.add_argument('--check', action='store_true', help='Check recipe bytes without writing files.')
    args = parser.parse_args()
    replacements, material = sources(args.resources)
    with ZipFile(args.client) as archive:
        files = compile_recipes(archive, replacements, material)
    sync(args.resources / OUTPUT, files, args.check)
    print(f'{len(files)} Hub material recipes verified' if args.check else f'{len(files)} Hub material recipes generated')


if __name__ == '__main__':
    main()
