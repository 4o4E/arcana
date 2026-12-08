"""Isolated unit tests for the 1.7.0 asset generator (no game runtime)."""

from io import BytesIO
import json
from pathlib import Path
import struct
import sys
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_hub_material_assets as assets


# Test fixture encoders are deliberately separate from the verification decoder.
def chunk(tag, content):
    return struct.pack('>I', len(content)) + tag + content + struct.pack('>I', zlib.crc32(tag + content))


def png(width, height, depth, kind, scanlines, interlace=0, extra=()):
    return (assets.PNG + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, depth, kind, 0, 0, interlace))
            + b''.join(chunk(*part) for part in extra) + chunk(b'IDAT', zlib.compress(scanlines)) + chunk(b'IEND', b''))


def archive(files):
    data = BytesIO()
    with ZipFile(data, 'w') as output:
        for path, body in files.items():
            output.writestr(path, body if isinstance(body, bytes) else assets.dump(body))
    return ZipFile(data)


class PngTests(unittest.TestCase):
    def test_native_and_16bit_fallback_match_with_transparency(self):
        rgb = bytes((0x2A, 2, 0x60, 0x22, 0x34, 0xDC))
        actual = struct.pack('>II', 2, 1) + rgb[:3] + b'\0' + rgb[3:] + b'\xff'
        standard = png(2, 1, 8, 2, b'\0' + rgb, extra=[(b'tRNS', struct.pack('>HHH', *rgb[:3]))])
        samples = tuple((byte << 8) + i + 1 for i, byte in enumerate(rgb))
        deep = png(2, 1, 16, 2, b'\0' + struct.pack('>6H', *samples),
                   extra=[(b'tRNS', struct.pack('>3H', *samples[:3]))])
        self.assertEqual(assets.native_rgba(standard), actual)
        self.assertEqual(assets.native_rgba(deep), actual)
        self.assertEqual(assets.sprite_signature(standard, None, 'standard'), assets.sprite_signature(deep, None, 'deep'))

    def test_adam7_subbyte_palette_and_pass_placement(self):
        # 3x3: pass 1=(0,0), 4=(2,0), 5=(0,2),(2,2), 6=(1,0),(1,2),
        # 7=(0,1),(1,1),(2,1). Palette indices are 2 bits each.
        lines = bytes((0, 0x00, 0, 0x80, 0, 0xB0, 0, 0x40, 2, 0x40, 0, 0xC4))
        rgb = bytes((0, 0, 0, 9, 0, 1, 3, 4, 5, 8, 9, 10))
        transparency = bytes((0, 64, 128))
        sprites = [rgb[i:i + 3] + bytes((transparency[i // 3] if i < 9 else 255,)) for i in range(0, 12, 3)]
        image = png(3, 3, 2, 3, lines, interlace=1, extra=[(b'PLTE', rgb), (b'tRNS', transparency)])
        expected = struct.pack('>II', 3, 3) + b''.join(sprites[i] for i in (0, 1, 2, 3, 0, 1, 2, 2, 3))
        self.assertEqual(assets.native_rgba(image), expected)

    def test_bounded_tall_palette_animation_keeps_pixels_and_alpha(self):
        palette = [(b'PLTE', b'\x01\x02\x03'), (b'tRNS', b'\x40')]
        image = png(1, 5440, 8, 3, b'\0\0' * 5440, extra=palette)
        self.assertEqual(assets.native_rgba(image), struct.pack('>II', 1, 5440) + b'\x01\x02\x03\x40' * 5440)
        with self.assertRaisesRegex(ValueError, 'Unsupported PNG encoding'):
            assets.native_rgba(png(4096, 5440, 8, 3, b'\0', extra=palette))

    def test_bad_fallback_rejects_truncation_and_bad_filter(self):
        image = png(1, 1, 16, 0, b'\0\xe2\x5f')
        with self.assertRaisesRegex(ValueError, 'end chunk|Truncated'):
            assets.native_rgba(image[:-1])
        with self.assertRaisesRegex(ValueError, 'scanline length'):
            assets.native_rgba(png(1, 1, 16, 0, b'\0\xe2'))
        with self.assertRaisesRegex(ValueError, 'scanline filter'):
            assets.native_rgba(png(1, 1, 16, 0, b'\x05\xe2\x5f'))

    def test_semantic_dedup_keeps_animation_distinctions(self):
        one = png(1, 1, 8, 6, b'\0\x01\x02\x03\xff')
        two = png(1, 1, 16, 6, b'\0\x01\x80\x02\x90\x03\xd0\xff\xff')
        prefix = 'assets/minecraft/textures/block/'
        with archive({prefix + 'one.png': one, prefix + 'animated.png': one,
                      prefix + 'animated.png.mcmeta': {'animation': {'frametime': 2}}}) as pack, archive({
                          prefix + 'two.png': two}) as client:
            worker = assets.MaterialArchive(pack, client)
            left = worker.texture('minecraft:blocks/one', True)
            right = worker.texture('minecraft:block/two', True)
            different = worker.texture('minecraft:block/animated', True)
            self.assertEqual(left, right)
            self.assertNotEqual(left, different)
            self.assertEqual(len(worker.sprite_origins[assets.asset(left, 'textures', 'png')]), 2)
            self.assertEqual(len(worker.files), 3)  # two PNGs, one .mcmeta


class SelectorTests(unittest.TestCase):
    def test_exact_historical_weighted_selector_covers_native_properties(self):
        states = [{'lit': 'false'}, {'lit': 'true'}]
        native = {'variants': {'lit=false': {'model': 'block/off'}, 'lit=true': {'model': 'block/on'}}}
        weights = [{'model': 'block/first', 'y': 90, 'uvlock': True, 'weight': 5}, {'model': 'block/last'}]
        archived = {'variants': {'': weights}}
        chosen, provenance, blocker, fallback = assets.choose_root('minecraft:test', native, archived, states)
        self.assertIs(chosen, archived)
        self.assertEqual((provenance, blocker, fallback), ('archive', None, ()))
        self.assertEqual(assets.selected(chosen, states), [[weights], [weights]])
        with self.assertRaisesRegex(ValueError, 'rotation, weight, uvlock'):
            list(assets.choice_pairs(weights, [weights[0] | {'uvlock': False}, weights[1]]))

    def test_gap_filled_with_disjoint_full_selector_only(self):
        states = [{'waterlogged': water, 'lit': lit} for water in ('false', 'true') for lit in ('false', 'true')]
        native = {'variants': {'lit=false': {'model': 'block/off'}, 'lit=true': {'model': 'block/on', 'x': 180}}}
        archived = {'variants': {'lit=false': {'model': 'block/art_off'},
                                 'lit=true,waterlogged=false': {'model': 'block/art_on'}}}
        root, origin, blocker, gaps = assets.choose_root('minecraft:test', native, archived, states)
        self.assertEqual(origin, 'archive-with-native-gaps')
        self.assertIn('no archived selector', blocker)
        self.assertEqual(gaps, ('minecraft:test[lit=true,waterlogged=true]',))
        self.assertEqual(root['variants'], archived['variants'] | {'lit=true,waterlogged=true': native['variants']['lit=true']})
        self.assertEqual(len(assets.selected(root, states)), 4)

    def test_archived_predicate_collisions_and_unknown_values_are_not_hidden(self):
        native = {'variants': {'': {'model': 'block/native'}}}
        states = [{'facing': 'east', 'lit': 'true'}]
        cases = (({'': {'model': 'block/a'}, 'lit=true': {'model': 'block/b'}}, 'selects 2 variants'),
                 ({'facing=east,lit=true': {'model': 'block/a'}, 'lit=true,facing=east': {'model': 'block/b'}},
                  'selects 2 variants'), ({'lit=wrong': {'model': 'block/a'}}, 'unknown selector value'),
                 ({'not_in_native=true': {'model': 'block/a'}}, 'unknown selector property'))
        for historical, diagnostic in cases:
            with self.subTest(historical=historical):
                selected, origin, blocker, gaps = assets.choose_root('minecraft:test', native, {'variants': historical}, states)
                self.assertIs(selected, native)
                self.assertEqual(origin, 'vanilla-fallback')
                self.assertIn(diagnostic, blocker)
                self.assertEqual(gaps, ('minecraft:test[facing=east,lit=true]',))
        with self.assertRaisesRegex(ValueError, 'duplicate JSON key'):
            assets.strict_json(b'{"variants":{"":1,"":2}}')

    def test_modern_multipart_compound_preserves_order_and_toggles(self):
        states = [{'lit': lit, 'facing': face} for lit in ('false', 'true') for face in ('east', 'north')]
        weighted = [{'model': 'block/light2', 'weight': 2, 'uvlock': True}, {'model': 'block/light'}]
        root = {'multipart': [{'apply': {'model': 'block/base'}}, {'when': {'AND': [
            {'lit': True}, {'OR': [{'facing': '!north'}, {'facing': 'east|north'}]}]}, 'apply': weighted}]}
        picked = assets.selected(root, states)
        self.assertEqual([len(options) for options in picked], [1, 1, 2, 2])
        self.assertEqual(picked[-1][1], weighted)

    def test_complete_registry_states_demand_cartesian_and_canonical_properties(self):
        incomplete = {'minecraft:t': {'default_state': 'minecraft:t[lit=false,waterlogged=false]',
                                      'states': ['minecraft:t[lit=false,waterlogged=false]',
                                                 'minecraft:t[lit=true,waterlogged=true]']}}
        with self.assertRaisesRegex(ValueError, 'Incomplete full-state'):
            assets.full_states(incomplete, 'minecraft:t')


class AssetTests(unittest.TestCase):
    def test_evidence_qualified_wall_torch_fix_is_not_global(self):
        model = {'textures': {'3': 'custom/small_flame_2'}, 'elements': [{'faces': {'up': {'texture': '3'},
                                                                                  'east': {'texture': '#3'}}}]}
        torch = 'assets/minecraft/models/block/wall_torch.json'
        other = 'assets/minecraft/models/block/other.json'
        with archive({torch: model, other: model}) as pack, archive({torch: model}) as client:
            worker = assets.MaterialArchive(pack, client)
            self.assertEqual(worker.object((pack, torch))['elements'][0]['faces']['up']['texture'], '#3')
            self.assertEqual(worker.object((client, torch))['elements'][0]['faces']['up']['texture'], '3')
            self.assertEqual(worker.object((pack, other))['elements'][0]['faces']['up']['texture'], '3')
        with archive({torch: model | {'textures': {'3': 'custom/unrelated'}}}) as pack, archive({}) as client:
            with self.assertRaisesRegex(ValueError, 'Unproven wall_torch'):
                assets.MaterialArchive(pack, client).object((pack, torch))

    def test_loot_preserves_native_structure_and_remaps_paired_block_predicates(self):
        old = 'minecraft:tall_grass'
        lower = 'minecraft:short_grass'
        stock = {'random_sequence': 'minecraft:blocks/tall_grass', 'pools': [{'condition': {
            'type': 'minecraft:all_of', 'terms': [{'type': 'minecraft:match_block', 'blocks': old}, {
                'type': 'minecraft:location_check', 'predicate': {'block': {'blocks': [old, '#minecraft:flowers']}}}]},
            'entries': [{'type': 'minecraft:item', 'name': lower}, {'type': 'minecraft:item', 'name': 'minecraft:wheat_seeds'}]}]}
        with archive({f'data/minecraft/loot_table/blocks/{old.split(":")[1]}.json': stock}) as vanilla:
            out = json.loads(assets.loot_table(assets.PhysicalArchive(vanilla, vanilla), old, {
                lower: assets.PREFIX + 'short_grass'}, {old: assets.PREFIX + 'tall_grass'}))
        terms = out['pools'][0]['condition']['terms']
        self.assertEqual(terms[0]['blocks'], assets.PREFIX + 'tall_grass')
        self.assertEqual(terms[1]['predicate']['block']['blocks'], [assets.PREFIX + 'tall_grass', '#minecraft:flowers'])
        self.assertEqual([e['name'] for e in out['pools'][0]['entries']], [assets.PREFIX + 'short_grass', 'minecraft:wheat_seeds'])
        self.assertEqual(out['random_sequence'], stock['random_sequence'])

    def test_wire_uses_redstone_item_assets_loot_name_and_item_tags(self):
        wire, dust = 'minecraft:redstone_wire', 'minecraft:redstone'
        target = assets.PREFIX + 'redstone_wire'
        client_files = {
            'version.json': {'id': '26.3'},
            'assets/minecraft/lang/en_us.json': {'item.minecraft.redstone': 'Redstone Dust'},
            'assets/minecraft/blockstates/redstone_wire.json': {'variants': {'': {'model': 'block/wire'}}},
            'assets/minecraft/models/block/wire.json': {'elements': []},
            'assets/minecraft/items/redstone.json': {'model': {'type': 'minecraft:model', 'model': 'item/dust'}},
            'assets/minecraft/models/item/dust.json': {'textures': {'layer0': 'item/dust'}},
            'assets/minecraft/textures/item/dust.png': png(1, 1, 8, 6, b'\0\x99\x01\x02\xff'),
            'data/minecraft/loot_table/blocks/redstone_wire.json': {'entries': [{'type': 'minecraft:item', 'name': dust}]},
            'data/minecraft/tags/block/wires.json': {'values': [wire]},
            'data/minecraft/tags/item/dusts.json': {'values': [dust]},
        }
        with archive({}) as pack, archive(client_files) as client:
            files, tags, proof = assets.compile_assets(pack, client, {wire: target}, {
                wire: {'default_state': wire, 'states': [wire]}})
        self.assertTrue(proof['blocks'][wire]['item'])
        self.assertIn(assets.asset(target, 'items', 'json'), files)
        loot = json.loads(files[assets.LOOT + '/redstone_wire.json'])
        self.assertEqual(loot['entries'][0]['name'], target)
        self.assertEqual(json.loads(files[assets.LANG + '/en_us.json'])['item.arcana.hub_material.redstone_wire'], 'Redstone Dust')
        self.assertEqual(tags, {assets.TAG + 'block/wires.json': {target}, assets.TAG + 'item/dusts.json': {target}})

    def test_cocoa_pottery_shares_exact_blockstates_but_never_drops_beans(self):
        cocoa, beans = assets.COCOA, 'minecraft:cocoa_beans'
        crop, pottery = assets.PREFIX + 'cocoa', assets.COCOA_POTTERY
        target_beans = assets.PREFIX + 'cocoa_beans'
        options = [{'model': 'block/pot_a', 'y': 90, 'weight': 2}, {'model': 'block/pot_b', 'weight': 1}]
        client_files = {
            'version.json': {'id': '26.3'},
            'assets/minecraft/lang/en_us.json': {'item.minecraft.cocoa_beans': 'Cocoa Beans'},
            'assets/minecraft/blockstates/cocoa.json': {'variants': {'age=0,facing=north': options}},
            **{f'assets/minecraft/models/block/{name}.json': {'elements': []} for name in ('pot_a', 'pot_b')},
            'assets/minecraft/items/cocoa_beans.json': {'model': {'type': 'minecraft:model', 'model': 'item/bean'}},
            'assets/minecraft/models/item/bean.json': {'textures': {'layer0': 'item/bean'}},
            'assets/minecraft/textures/item/bean.png': png(1, 1, 8, 6, b'\0\x99\x01\x02\xff'),
            'data/minecraft/loot_table/blocks/cocoa.json': {'entries': [{'name': beans, 'type': 'minecraft:item'}]},
        }
        state = cocoa + '[age=0,facing=north]'
        with archive({}) as pack, archive(client_files) as client:
            files, _, _ = assets.compile_assets(pack, client, {cocoa: crop}, {cocoa: {'default_state': state, 'states': [state]}})
        self.assertEqual(files[assets.asset(crop, 'blockstates', 'json')], files[assets.asset(pottery, 'blockstates', 'json')])
        self.assertNotIn(assets.asset(crop, 'items', 'json'), files)
        self.assertIn(assets.asset(target_beans, 'items', 'json'), files)
        self.assertEqual(json.loads(files[assets.LOOT + '/cocoa.json'])['entries'][0]['name'], target_beans)
        self.assertEqual(json.loads(files[assets.LOOT + '/cocoa_pottery.json'])['pools'][0]['entries'][0]['name'], pottery)

    def test_additive_tag_sync_preserves_water_old_owners_and_rejects_replace(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            tag = assets.TAG + 'block/shared.json'
            water_only = root / (assets.TAG + 'item/fluids.json')
            water_only.parent.mkdir(parents=True)
            water_only.write_bytes(b'{ "values": [ "arcana:hub_material/water_bucket" ] }')
            path = root / tag
            path.parent.mkdir(parents=True)
            old = ['arcana:hub_block/stone', {'id': assets.PREFIX + 'water', 'required': False},
                   assets.PREFIX + 'obsolete']
            path.write_bytes(assets.dump({'replace': False, 'values': old}))
            plus = assets.PREFIX + 'stone'
            assets.sync(root, {}, {tag: {plus}}, False)
            self.assertEqual(json.loads(path.read_bytes())['values'], [old[0], plus, old[1]])
            self.assertEqual(water_only.read_bytes(), b'{ "values": [ "arcana:hub_material/water_bucket" ] }')
            assets.sync(root, {}, {tag: {plus}}, True)
            assets.sync(root, {}, {}, False)
            self.assertEqual(json.loads(path.read_bytes())['values'], old[:2])
            path.write_bytes(assets.dump({'replace': True, 'values': []}))
            with self.assertRaisesRegex(ValueError, 'non-additive'):
                assets.sync(root, {}, {tag: {plus}}, False)

    def test_flat_maps_are_read_only_inputs_and_water_is_reserved(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            block, tile = [root / name for name in assets.MAPS]
            block.parent.mkdir()
            data = assets.dump({'sources': {'minecraft:stone': assets.PREFIX + 'stone'}})
            block.write_bytes(data)
            tile.write_bytes(assets.dump({'sources': {}}))
            self.assertEqual(assets.read_scopes(root), {'minecraft:stone': assets.PREFIX + 'stone'})
            assets.sync(root, {}, {}, False)
            self.assertEqual(block.read_bytes(), data)
            tile.write_bytes(assets.dump({'sources': {'minecraft:water': assets.PREFIX + 'water'}}))
            with self.assertRaisesRegex(ValueError, 'separately-rendered'):
                assets.read_scopes(root)


if __name__ == '__main__':
    unittest.main()
