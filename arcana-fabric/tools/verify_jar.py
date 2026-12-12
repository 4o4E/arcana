"""Check the Arcana release archive and the models used by its registries."""
import argparse
import json
from hashlib import sha256
from pathlib import Path
from zipfile import ZipFile


def verify_hub(jar, names, applied_map):
    installed = json.loads(jar.read('arcana/hub-decoration-map.json'))
    for entry in ('decor/HubDecorations', 'client/decor/HubDecorClient', 'entity/DecorationInteraction'):
        assert f'dev/mcharry/arcana/{entry}.class' in names, entry
    for source, row in applied_map['items'].items():
        current = installed['items'][source]
        assert (current['id'], current['model']) == (row['id'], row['model']), source
        for identifier in (current['id'], current['model']):
            namespace, path = identifier.split(':', 1)
            assert f'assets/{namespace}/items/{path}.json' in names, identifier
    blocks = set()
    for source, row in applied_map['blocks'].items():
        current = installed['blocks'][source]
        assert current['name'] == row['name'] and current.get('properties', {}) == row.get('properties', {}), source
        blocks.add(current['name'])
    for identifier in blocks:
        namespace, path = identifier.split(':', 1)
        assert f'assets/{namespace}/blockstates/{path}.json' in names, identifier
    print(f'ARCANA_HUB_JAR_OK: {len(applied_map["items"])} item mappings and {len(blocks)} distinct proxy blocks agree with the applied mapping')


def verify_physical(jar, names, expected_map):
    actual = json.loads(jar.read('arcana/hub-physical-map.json'))
    assert actual == expected_map, 'physical block mapping differs from the verified plan'
    assert 'dev/mcharry/arcana/decor/physical/HubPhysicalDecorations.class' in names
    blocks = set(row['name'] for row in actual['blocks'].values())
    for block in blocks:
        assert block.startswith('arcana:'), block
        path = block.split(':', 1)[1]
        assert f'assets/arcana/blockstates/{path}.json' in names, block
        assert f'assets/arcana/items/{path}.json' in names, block
        if path.startswith('hub_block/'):
            assert f'data/arcana/loot_table/blocks/{path}.json' in names, block
    print(f'ARCANA_PHYSICAL_JAR_OK: {len(actual["blocks"])} old states, {len(blocks)} placeable block IDs')


def verify_restored(jar, names, restored_map):
    packaged = json.loads(jar.read('arcana/hub-restored-map.json'))
    assert packaged == restored_map, 'restored block mapping differs from the verified plan'
    assert 'dev/mcharry/arcana/decor/restored/HubRestoredBlocks.class' in names
    sources = restored_map['sources']
    assert len(sources) == 20 and sum(name.endswith('_trapdoor') for name in sources) == 7, sources.keys()
    for source, block in sources.items():
        assert source.startswith('minecraft:') and block == 'arcana:hub_restored/' + source.split(':', 1)[1], block
        resource = block.split(':', 1)[1]
        assert f'assets/arcana/blockstates/{resource}.json' in names, block
        assert f'assets/arcana/items/{resource}.json' in names, block
        assert f'data/arcana/loot_table/blocks/{resource}.json' in names, block
    print(f'ARCANA_RESTORED_JAR_OK: {len(sources)} native blocks, including seven stateful trapdoors')


def verify_extensions(jar, names, expected):
    assert json.loads(jar.read('arcana/hub-extended-map.json')) == expected, 'extended block mapping differs'
    sources = expected['sources']
    required = {'lime_concrete', 'polished_diorite', 'jungle_button', 'sea_pickle', 'acacia_stairs', 'acacia_planks',
                'cut_red_sandstone', 'obsidian', 'sponge', 'wet_sponge', 'sandstone_stairs'}
    assert {'minecraft:' + key for key in required}.issubset(sources), 'missing requested Arcana materials'
    assert 'dev/mcharry/arcana/decor/extension/HubExtendedBlocks.class' in names
    for source, block in sources.items():
        namespace, path = source.split(':', 1)
        assert namespace == 'minecraft' and block == 'arcana:hub_extended/' + path, source
        for asset in ('blockstates', 'items'):
            assert f'assets/arcana/{asset}/hub_extended/{path}.json' in names, source
        assert f'data/arcana/loot_table/blocks/hub_extended/{path}.json' in names, source
    furniture = json.loads(jar.read('data/arcana/tags/block/furniture.json'))
    ids = furniture['values']
    assert furniture.get('replace') is False and len(ids) == len(set(ids)) == 26
    assert all(block.startswith(('arcana:decor/', 'arcana:furniture/')) and
               'assets/arcana/blockstates/' + block.split(':', 1)[1] + '.json' in names for block in ids)
    print(f'ARCANA_HUB16_JAR_OK: {len(sources)} native terrain blocks and {len(ids)} real furniture states in the heightmap tag')


def verify_hub_archive(jar, names, archive):
    prefix = 'resourcepacks/hub_archive/'
    with ZipFile(archive) as pack:
        expected = {name for name in pack.namelist() if not name.endswith('/')}
        present = {name.removeprefix(prefix) for name in names if name.startswith(prefix) and not name.endswith('/')}
        assert expected and present == expected, 'bundled Hub resource inventory differs'
        for name in sorted(expected):
            assert jar.read(prefix + name) == pack.read(name), name
    print(f'ARCANA_HUB_ARCHIVE_JAR_OK: {len(expected)} bundled resources')


def verify(path, migration_map=None, physical_map=None, restored_map=None, extended_map=None, hub_archive=None):
    verified_restored = json.loads(restored_map.read_text(encoding='utf-8')) if restored_map else None
    verified_extended = json.loads(extended_map.read_text(encoding='utf-8')) if extended_map else None
    terrain_ids = {block for mapping in (verified_restored, verified_extended) if mapping
                   for block in mapping['sources'].values()}
    with ZipFile(path) as jar:
        members = jar.namelist()
        names = set(members)
        assert len(members) == len(names), 'duplicate archive entries'
        assert jar.testzip() is None, 'archive CRC mismatch'
        if hub_archive:
            verify_hub_archive(jar, names, hub_archive)
        assert not any(name.startswith('assets/minecraft/') for name in names), 'vanilla asset override'
        for name in names:
            if name.startswith('arcana/hub-material-') and name.endswith('-map.json'):
                mapping = json.loads(jar.read(name))
                for block in mapping.get('sources', mapping).values():
                    assert block.startswith('arcana:hub_material/'), (name, block)
                    terrain_ids.add(block)

        for name in sorted(names):
            if not name.startswith('data/minecraft/') or name.endswith('/'):
                continue
            block_tag = name.startswith('data/minecraft/tags/block/')
            item_tag = name.startswith('data/minecraft/tags/item/')
            furniture_tag = bool(verified_extended) and name == 'data/minecraft/tags/block/blocks_motion_no_leaves.json'
            if name in {'data/minecraft/tags/entity_type/aquatic.json',
                        'data/minecraft/tags/entity_type/can_breathe_under_water.json'}:
                tag = json.loads(jar.read(name))
                assert tag.get('replace') is False and len(tag['values']) == 3, name
                assert set(tag['values']) == {'arcana:grindylow', 'arcana:plimpy', 'arcana:dugbog'}, name
                continue
            assert (block_tag or item_tag) and name.endswith('.json'), name
            tag = json.loads(jar.read(name))
            assert tag.get('replace') is False and isinstance(tag['values'], list), name
            farmland = name == 'data/minecraft/tags/block/maintains_farmland.json'
            if farmland:
                assert tag['values'].count('#arcana:herb_crops') == 1, name
                herbs = json.loads(jar.read('data/arcana/tags/block/herb_crops.json'))
                seeds = {p.removeprefix('assets/arcana/items/').removesuffix('_seedling.json')
                         for p in names if p.startswith('assets/arcana/items/') and p.endswith('_seedling.json')}
                assert herbs.get('replace') is False and len(herbs['values']) == len(seeds) == 12
                assert set(herbs['values']) == {f'arcana:{seed}_crop' for seed in seeds}
                assert all(f'assets/arcana/blockstates/{seed}_crop.json' in names for seed in seeds)
            asset = 'blockstates' if block_tag else 'items'
            for value in tag['values']:
                assert isinstance(value, str), (name, value)
                if farmland and value == '#arcana:herb_crops':
                    continue
                if furniture_tag and value == '#arcana:furniture':
                    continue
                assert value in terrain_ids or (block_tag and value.startswith('arcana:hub_block/')), (name, value)
                namespace, resource = value.split(':', 1)
                assert f'assets/{namespace}/{asset}/{resource}.json' in names, (name, value)
            if furniture_tag:
                assert '#arcana:furniture' in tag['values'], 'missing furniture motion tag link'
        metadata = json.loads(jar.read('fabric.mod.json'))
        assert metadata['id'] == 'arcana' and metadata['depends']['minecraft'] == '26.3'
        for entrypoints in metadata['entrypoints'].values():
            for entrypoint in entrypoints:
                assert entrypoint.replace('.', '/') + '.class' in names, entrypoint
        for entry in metadata['mixins']:
            name = entry if isinstance(entry, str) else entry['config']
            mixin = json.loads(jar.read(name))
            for side in ('mixins', 'client', 'server'):
                for target in mixin.get(side, []):
                    assert (mixin['package'] + '.' + target).replace('.', '/') + '.class' in names, target
        spells = json.loads(jar.read('arcana/spells.json'))
        assert len(spells['spells']) == 44 and 'basic' not in spells['spells'] and 'basic' in spells
        for spell in spells['spells']:
            assert f'assets/arcana/items/scroll_{spell}.json' in names, spell

        def catalog(which):
            rows = jar.read(f'data/arcana/native_catalog/{which}.tsv').decode().splitlines()
            return [row.split('\t') for row in rows if row and not row.startswith('#')]

        gear, decorations = catalog('items'), catalog('decorations')
        for entry in ('wand', 'training_dummy_spawn_egg', 'spell_beam'):
            assert f'assets/arcana/items/{entry}.json' in names, entry
        for row in gear:
            assert f'assets/arcana/items/{row[1]}.json' in names, row[1]
        for row in decorations:
            decor = row[0]
            for entry in ('items', 'blockstates'):
                assert f'assets/arcana/{entry}/{decor}.json' in names, (entry, decor)
            assert f'data/arcana/loot_table/blocks/{decor}.json' in names, decor
        audio = sum(name.endswith('.ogg') for name in names if name.startswith('assets/arcana/sounds/'))
        assert audio >= 9, audio
        if migration_map:
            verify_hub(jar, names, json.loads(migration_map.read_text(encoding='utf-8')))
        if physical_map:
            verify_physical(jar, names, json.loads(physical_map.read_text(encoding='utf-8')))
        if verified_restored:
            verify_restored(jar, names, verified_restored)
        if verified_extended:
            verify_extensions(jar, names, verified_extended)
        print(f'ARCANA_JAR_OK: 44 spells, {len(gear)} catalog rows, {len(decorations)} decoration blocks, {audio} sound files')
        print('SHA-256:', sha256(path.read_bytes()).hexdigest())


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('jar', type=Path)
    p.add_argument('--migration-map', type=Path, help='Registry/model mapping used to write a converted Paper copy')
    p.add_argument('--physical-map', type=Path, help='Mapping used for the native terrain block conversion')
    p.add_argument('--restored-map', type=Path, help='Mapping for stateful restored Hub blocks')
    p.add_argument('--extended-map', type=Path, help='Mapping for the additional native Hub terrain blocks')
    p.add_argument('--hub-archive', type=Path, help='Hub resource pack embedded in the release')
    args = p.parse_args()
    verify(args.jar, args.migration_map, args.physical_map, args.restored_map, args.extended_map, args.hub_archive)
