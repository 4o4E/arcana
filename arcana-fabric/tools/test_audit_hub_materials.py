"""Tests for audit_hub_materials. Run directly with python -IB."""
from contextlib import contextmanager, redirect_stdout
from copy import deepcopy
from io import BytesIO, StringIO
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
import audit_hub_materials as audit
import inventory_hub_materials as materials


def png(rgba=(20, 40, 60, 255), indexed=False, interlaced=False):
    def chunk(kind, data):
        return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data))
    header = struct.pack('>IIBBBBB', 1, 1, 8, 3 if indexed else 6, 0, 0, int(interlaced))
    palette = chunk(b'PLTE', bytes(rgba[:3])) + chunk(b'tRNS', bytes(rgba[3:])) if indexed else b''
    scanline = bytes((0, 0)) if indexed else bytes((0, *rgba))
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', header) + palette + chunk(b'IDAT', zlib.compress(scanline)) + chunk(b'IEND', b'')


def doc(value):
    return json.dumps(value).encode()


def rule(source, prefix=None):
    return {'type': 'minecraft:directory', 'source': source, 'prefix': prefix or source + '/'}


def atlases(blocks=None, items=None):
    return {f'assets/minecraft/atlases/{key}.json': doc({'sources': value}) for key, value in (
        ('blocks', blocks if blocks is not None else [rule('block')]),
        ('items', items if items is not None else [rule('item')]))}


def member(kind, name):
    return f'assets/minecraft/{kind}/{name}.json'


def sprite(name):
    return f'assets/minecraft/textures/{name}.png'


def variant(name, **props):
    return {'model': 'minecraft:block/' + name, **props}


def model(ref, face='#base', particle='#base'):
    return {'textures': {'base': ref, 'particle': particle}, 'elements': [
        {'from': [0, 0, 0], 'to': [16, 16, 16], 'faces': {'north': {'texture': face}}}]}


@contextmanager
def resources(base, pack):
    with ZipFile(BytesIO(), 'w') as vanilla, ZipFile(BytesIO(), 'w') as overlay:
        for archive, files in ((vanilla, atlases() | base), (overlay, pack)):
            for key, val in files.items():
                archive.writestr(key, val)
        yield audit.Resources(vanilla), audit.Resources(vanilla, overlay)


def sig(resource, name='test', props=None, domains=None):
    return audit.selected_signature(resource, 'minecraft:' + name, props or {}, domains or {})


class Textures(unittest.TestCase):
    def test_pixel_normalization_and_metadata_defaults(self):
        path = sprite('block/test')
        with resources({path: png()}, {path: png(indexed=True), path + '.mcmeta': doc({'animation': {'frametime': 1}})}) as (a, b):
            va, vb = a.sprite('minecraft:block/test'), b.sprite('minecraft:block/test')
            self.assertNotEqual(va['file_sha256'], vb['file_sha256'])
            self.assertEqual(va['rgba_sha256'], vb['rgba_sha256'])
            self.assertEqual(va['metadata_sha256'], vb['metadata_sha256'])
        self.assertEqual(audit.animation_value({'animation': {'frametime': 2}}, 16, 32),
                         audit.animation_value({'animation': {'frames': [0, {'index': 1, 'time': 2}], 'frametime': 2}}, 16, 32))
        self.assertNotEqual(audit.animation_value({'animation': {'frames': [0, 1]}}, 16, 32),
                            audit.animation_value({'animation': {'frames': [1, 0]}}, 16, 32))

    @unittest.skipUnless(audit.PACK.is_file(), 'pinned archive fixture is not present')
    def test_native_gallery_timing_is_bound_to_exact_pack_metadata(self):
        meta = audit.GALLERY_METADATA
        texture = meta.removesuffix('.mcmeta')
        with ZipFile(audit.PACK) as historical:
            raw = historical.read(meta)
            image = historical.read(texture)
        self.assertEqual(audit.hash_bytes(raw), audit.GALLERY_METADATA_SHA)
        with resources({}, {texture: image, meta: raw}) as (_, overlay):
            sprite = overlay.png(texture)
            self.assertEqual(sprite['metadata']['animation']['schedule'][:2], [[0, 1], [1, 1]])
            self.assertEqual(sprite['native_metadata_evidence']['accepted_default_frame_time'], 1)
            self.assertEqual(sprite['native_metadata_evidence']['raw_frametime'], 1.5)
            self.assertEqual(sprite['native_metadata_evidence']['match'], 'exact-probe')
        same_field = audit.PAINTING_METADATA_DIR + 'woman_standing62.png.mcmeta'
        same_texture = same_field.removesuffix('.mcmeta')
        with ZipFile(audit.PACK) as historical:
            files = {member: historical.read(member) for member in (same_field, same_texture)}
        with resources({}, files) as (_, overlay):
            sprite = overlay.png(same_texture)
            self.assertEqual(sprite['metadata']['animation']['schedule'][:2], [[0, 1], [1, 1]])
            self.assertEqual(sprite['native_metadata_evidence']['match'], 'same-independent-frametime-field')
        off_path = texture.replace('gallery302', 'unprobed')
        with resources({}, {off_path: image, off_path + '.mcmeta': raw}) as (_, overlay):
            with self.assertRaisesRegex(ValueError, 'Invalid animation frame size, timing, or interpolation'):
                overlay.png(off_path)
        with resources({}, {texture: image, meta: raw + b'\n'}) as (_, overlay):
            with self.assertRaisesRegex(ValueError, 'Invalid animation frame size, timing, or interpolation'):
                overlay.png(texture)
        with resources({texture: image, meta: raw}, {}) as (vanilla, _):
            with self.assertRaisesRegex(ValueError, 'Invalid animation frame size, timing, or interpolation'):
                vanilla.png(texture)

    def test_other_fractional_timing_remains_unresolved(self):
        with self.assertRaisesRegex(ValueError, 'Invalid animation frame size, timing, or interpolation'):
            audit.animation_value({'animation': {'frametime': 1.5}}, 16, 32)

    def test_priority_item_first_and_overlay_rules_low_to_high(self):
        a = sprite('block/direct')
        b = sprite('custom/replace/direct')
        c = sprite('item/relabel/direct')
        atlas = member('atlases', 'blocks')
        with resources({a: png(), c: png((110, 0, 0, 255))}, {b: png((0, 110, 0, 255)), atlas: doc(
                {'sources': [rule('custom/replace', 'block/')]})}) as (low, high):
            self.assertEqual(low.sprite('minecraft:block/direct')['path'], a)
            self.assertEqual(high.sprite('minecraft:block/direct')['path'], b)
        item_rules = atlases(items=[rule('item/relabel', 'block/')])
        with resources({a: png(), c: png((110, 0, 0, 255)), **item_rules}, {b: png(), atlas: doc(
                {'sources': [rule('custom/replace', 'block/')]})}) as (_, high):
            self.assertEqual(high.sprite('minecraft:block/direct')['path'], c)
            self.assertEqual(high.sprite('minecraft:block/direct')['atlas'], 'items')

    def test_sidecar_follows_image_layer_or_higher_only(self):
        p = sprite('block/direct')
        meta = p + '.mcmeta'
        with resources({p: png(), meta: doc({'texture': {'clamp': True}})}, {p: png(indexed=True)}) as (a, b):
            self.assertEqual(a.png(p)['metadata_source'], 'vanilla')
            self.assertIsNone(b.png(p)['metadata_source'])
            self.assertNotEqual(a.png(p)['metadata_sha256'], b.png(p)['metadata_sha256'])
        with resources({p: png()}, {meta: doc({'texture': {'clamp': True}})}) as (_, b):
            self.assertEqual(b.png(p)['source'], 'vanilla')
            self.assertEqual(b.png(p)['metadata_source'], 'pack')

    def test_decoder_without_pillow_is_unresolved(self):
        with patch.object(audit, 'Image', None), self.assertRaisesRegex(ValueError, 'PNG decoding unresolved'):
            audit.decode_png(png(interlaced=True))

    def test_tall_strip_preserves_png_prev_row_filter_across_boundary(self):
        def chunk(kind, data):
            return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data))
        height = 4097
        ihdr = struct.pack('>IIBBBBB', 1, height, 8, 6, 0, 0, 0)
        color = bytes([20, 40, 60, 255])
        previous_row_filter = bytes([2, 0, 0, 0, 0])
        idat = zlib.compress(b'\x00' + color + previous_row_filter * (height - 1))
        image = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', ihdr) + chunk(b'IDAT', idat) + chunk(b'IEND', b'')
        with patch.object(audit, 'Image', None):
            self.assertEqual(audit.decode_png(image), struct.pack('>II', 1, height) + color * height)


class Models(unittest.TestCase):
    def test_indirect_parent_and_bare_torch_slot(self):
        bs = member('blockstates', 'test')
        parent = member('models', 'block/parent')
        child = member('models', 'block/child')
        p = sprite('block/base')
        old = model('block/base', '3')
        old['textures']['3'] = '#base'
        with resources({bs: doc({'variants': {'': variant('child')}}), parent: doc(old),
                        child: doc({'parent': 'block/parent'}), p: png()}, {p: png((1, 2, 3, 255))}) as (a, b):
            first, second = sig(a), sig(b)
            self.assertEqual(audit.static_compare(first, second)[:2], ('changed', 'static-surface-material'))
            m = second['models']['minecraft:block/child']
            self.assertIn((parent, 'vanilla'), m['lineage'])
            self.assertEqual(m['bare_face_slots'], ['3'])
            self.assertEqual(m['sprites']['minecraft:block/base']['source'], 'pack')

    def test_partial_pack_variants_fall_back_per_state(self):
        bs = member('blockstates', 'test')
        m = member('models', 'block/test')
        p = sprite('block/base')
        with resources({bs: doc({'variants': {'open=false': variant('test'), 'open=true': variant('test')}}),
                        m: doc(model('block/base')), p: png()},
                       {bs: doc({'variants': {'open=false': variant('test', y=90)}})}) as (a, b):
            self.assertEqual(sig(b, props={'open': 'false'})['definition_source'], 'pack')
            self.assertEqual(sig(b, props={'open': 'true'})['definition_source'], 'vanilla')
            self.assertEqual(audit.static_compare(sig(a, props={'open': 'true'}), sig(b, props={'open': 'true'}))[0], 'unchanged')

    def test_multipart_order_and_weights_not_merged(self):
        bs = member('blockstates', 'test')
        m = member('models', 'block/test')
        p = sprite('block/base')
        pieces = [{'when': {'OR': [{'east': 'true'}, {'west': 'true'}]},
                   'apply': [variant('test', x=90, weight=2), variant('test', y=90, z=90, uvlock=True)]},
                  {'when': {'east': '!true'}, 'apply': variant('test')}]
        changed = [{**pieces[0], 'apply': list(reversed(pieces[0]['apply']))}, pieces[1]]
        domains = {k: {'true', 'false'} for k in ('east', 'west')}
        with resources({bs: doc({'multipart': pieces}), m: doc(model('block/base')), p: png()},
                       {bs: doc({'multipart': changed})}) as (a, b):
            result = sig(a, props={'east': 'false', 'west': 'true'}, domains=domains)
            self.assertEqual([r['multipart_index'] for r in result['selected']], [0, 1])
            compare = sig(b, props={'east': 'false', 'west': 'true'}, domains=domains)
            self.assertEqual(audit.static_compare(result, compare)[:2], ('changed', 'static-geometry-or-dispatch'))
            self.assertEqual(result['selected'][0]['choices'][0]['weight'], 2)
            self.assertTrue(result['selected'][0]['choices'][1]['uvlock'])
            self.assertEqual(result['selected'][0]['choices'][1]['z'], 90)

    def test_particle_only_uses_first_choice_even_if_nonmatching_multipart(self):
        bs = member('blockstates', 'test')
        m1 = member('models', 'block/first')
        m2 = member('models', 'block/test')
        p = sprite('block/base')
        dust = sprite('block/dust')
        pieces = [{'when': {'wet': 'true'}, 'apply': variant('first')}, {'apply': variant('test')}]
        f1 = model('block/base', particle='block/dust')
        f2 = model('block/base')
        with resources({bs: doc({'multipart': pieces}), m1: doc(f1), m2: doc(f2), p: png(), dust: png()},
                       {dust: png((1, 2, 3, 255))}) as (a, b):
            props, domains = {'wet': 'false'}, {'wet': {'true', 'false'}}
            self.assertEqual(sig(a, props=props, domains=domains)['effective_particle_model'], 'minecraft:block/first')
            self.assertEqual(audit.static_compare(sig(a, props=props, domains=domains), sig(b, props=props, domains=domains))[:2],
                             ('changed', 'particle-only'))


class Occupancy(unittest.TestCase):
    def test_native_cross_checked_version_aliases_and_historical_unknowns(self):
        states = {'minecraft:dirt_path', 'minecraft:cauldron', 'minecraft:water_cauldron[level=3]',
                  'minecraft:wall_torch[facing=north]'}
        blocks = {'minecraft:wall_torch': {'default_state': 'minecraft:wall_torch[facing=north]'}}
        for raw, dv, want in [('minecraft:grass_path', 2578, 'minecraft:dirt_path'),
                              ('minecraft:grass_path', 5023, None), ('minecraft:grass_path', None, None),
                              ('minecraft:cauldron[level=0]', 2578, 'minecraft:cauldron'),
                              ('minecraft:cauldron[level=3]', 2578, 'minecraft:water_cauldron[level=3]'),
                              ('minecraft:cauldron[level=2]', 2578, None), ('minecraft:cauldron[level=3]', 2679, None),
                              ('minecraft:wall_torch', 5023, 'minecraft:wall_torch[facing=north]'),
                              ('minecraft:wall_torch', 2578, None), ('minecraft:wall_torch', None, None),
                              ('minecraft:wall_torch[facing=north]', 2578, 'minecraft:wall_torch[facing=north]')]:
            with self.subTest(raw=raw, dv=dv):
                self.assertEqual(audit.normalize(raw, dv, blocks, states)[0], want)

    def test_historical_witness_dv_is_never_imputed_to_counts(self):
        old = {'states': {'minecraft:grass_path': 15}, 'representatives': {
            'minecraft:grass_path': {'pos': [1, 6, -2], 'data_version': 2578}}}
        row = list(audit.inventory_rows(old, historical=True))[0][1]
        self.assertEqual(row['by_version']['unknown'], {'example': [1, 6, -2], 'cells': 15, 'witness_data_version': 2578})

    def test_classifies_occupied_fluid_and_unchanged_direct_be_texture(self):
        state = 'minecraft:water[level=0]'
        base = {member('blockstates', 'water'): doc({'variants': {'': variant('water')}}),
                member('models', 'block/water'): doc({'textures': {'particle': 'block/water_still'}}),
                **{sprite('block/' + n): png() for n in audit.FLUID_SPRITES['water']}}
        reg = {'schema': 'arcana-vanilla-block-states-v1', 'minecraft': '26.3', 'data_version': 5023, 'state_count': 1,
               'blocks': {'minecraft:water': {'states': [state], 'default_state': state, 'has_fluid_state': True}}}
        inv = {'states': {state: 14, 'arcana:custom': 9}, 'representatives': {state: {'pos': [3, 4, 5]}}}
        with resources(base, {sprite('block/water_flow'): png((3, 2, 1, 255))}) as (a, b):
            self.assertEqual(audit.renderer_dependencies(a, b, *audit.be_renderer('chest'))['direct_effect'], 'unchanged')
            receipt = audit.Audit(a, b, reg).scan(inv, historical=True)
        self.assertEqual(receipt['states'][state]['status'], 'native-render')
        self.assertEqual(receipt['states'][state]['example'], [3, 4, 5])
        self.assertEqual(receipt['summary']['residue']['native_render_touched_cells'], 14)
        self.assertEqual(receipt['summary']['residue']['outside_vanilla_cells'], 9)
        self.assertEqual(receipt['summary']['residue']['unresolved_cells'], 0)


class LegacyBinding(unittest.TestCase):
    def setUp(self):
        self.name = 'minecraft:oak_leaves'
        self.raw = self.name + '[distance=7,persistent=false]'
        self.target = self.raw[:-1] + ',waterlogged=false]'
        self.other = self.raw[:-1] + ',waterlogged=true]'
        self.dv = '1631'
        self.blocks = {self.name: {'states': [self.target, self.other], 'default_state': self.target}}
        self.registry = {'schema': 'arcana-vanilla-block-states-v1', 'minecraft': '26.3', 'data_version': 5023,
                         'blocks': self.blocks, 'state_count': 2}
        self.basis = {key: {'sha256': key} for key in ('inventory', 'archive', 'vanilla_client', 'native_registry')}
        common = {'encoding': 'compound', 'name_key': 'Name', 'name': self.name, 'properties_key': 'Properties'}
        values = [['distance', '7'], ['persistent', 'false']]
        forms = [common | {'properties': values, 'cells': 5, 'example': [1, 2, 3]},
                 common | {'properties': list(reversed(values)), 'cells': 7, 'example': [4, 5, 6]}]
        part = {'cells': 12, 'example': [1, 2, 3], 'raw_forms': forms}
        row = {'cells': 12, 'example': [1, 2, 3], 'by_version': {self.dv: part}}
        self.inventory = {'schema': 'arcana-hub-materials-inventory-v1', 'complete': True, 'read_errors': [],
                          'sha256_verified_pre_post': True, 'states': {self.raw: row}, 'occupied_state_count': 1,
                          'stored_cells': 12, 'cells_by_data_version': {self.dv: 12}}
        prior = deepcopy(row)
        prior['by_version'][self.dv].update({'status': 'unresolved', 'canonical_state': None})
        self.baseline = {'schema': 'arcana-hub-material-audit-v1', 'raw_states': {self.raw: prior},
                         'basis': deepcopy(self.basis) | {'inventory_kind': 'isolated-post-1.6', 'native_data_version': 5023}}
        req_rows = [{'key': self.dv + ':' + str(i) + ':' + self.raw, 'data_version': int(self.dv),
                     'snbt': snbt, 'example': form['example'], 'cells': form['cells']} for i, (form, snbt) in enumerate(zip(forms, [
                         '{Name:"minecraft:oak_leaves",Properties:{distance:"7",persistent:"false"}}',
                         '{Name:"minecraft:oak_leaves",Properties:{persistent:"false",distance:"7"}}']))]
        restrictive = {'scope': 'individual_block_state_dfu_only', 'candidate_write_authority': False}
        self.requests = restrictive | {'schema': 'arcana-legacy-material-state-input-v1', 'inventory_sha256': 'inventory',
                                       'audit_sha256': 'base', 'unrepresented_legacy_cells': 0, 'cases': req_rows}
        self.evidence = restrictive | {'schema': 'arcana-legacy-material-state-evidence-v1', 'minecraft': '26.3',
                                       'target_data_version': 5023, 'cases': [
            {k: case[k] for k in ('key', 'data_version', 'snbt')} | {'native_state': self.target,
                'normalized_snbt': '{id:"minecraft:oak_leaves",properties:{distance:"7",persistent:"false"}}'} for case in req_rows]}

    def bind(self):
        return audit.validate_legacy_pair(self.inventory, self.baseline, self.requests, self.evidence,
                                          self.blocks, {self.target, self.other}, self.basis, 'base')

    def test_unanimous_normalization_proves_visual_comparison_only(self):
        proof = self.bind()[self.raw, self.dv]
        self.assertEqual(proof['canonical_state'], self.target)
        self.assertEqual(proof['cells'], 12)
        self.assertFalse(proof['candidate_write_authority'])
        self.assertTrue(proof['requires_full_chunk_upgrade_proof'])
        bs = member('blockstates', 'oak_leaves')
        m = member('models', 'block/oak_leaves')
        texture = sprite('block/oak_leaves')
        with resources({bs: doc({'variants': {'': variant('oak_leaves')}}), m: doc(model('block/oak_leaves')), texture: png()},
                       {texture: png((1, 2, 3, 255))}) as (a, b):
            without = audit.Audit(a, b, self.registry).scan(self.inventory)
            with_legacy = audit.Audit(a, b, self.registry).scan(self.inventory, legacy=self.bind())
        self.assertEqual(without['summary']['residue']['unresolved_cells'], 12)
        self.assertEqual(with_legacy['summary']['residue']['unresolved_cells'], 0)
        self.assertEqual(with_legacy['summary']['residue']['changed_cells'], 12)
        self.assertEqual(with_legacy['summary']['residue']['legacy_full_chunk_upgrade_unproved_cells'], 12)
        raw = with_legacy['raw_states'][self.raw]['by_version'][self.dv]
        self.assertEqual(raw['canonical_state'], self.target)
        self.assertEqual(len(raw['legacy_dfu']['cases']), 2)
        self.assertEqual(with_legacy['states'][self.target]['by_version'][self.dv]['raw_states'], {self.raw: 12})

    def test_requires_both_cli_inputs_and_nonhistorical_inventory(self):
        path = Path('unused')
        with self.assertRaisesRegex(ValueError, 'must be supplied together'):
            audit.run(path, path, legacy_requests=path)
        with self.assertRaisesRegex(ValueError, 'historical count-only'):
            audit.run(path, path, historical=True, legacy_requests=path, legacy_evidence=path)

    def test_rejects_mismatched_source_digests_scope_and_authority(self):
        for key, bad in [('inventory_sha256', 'other'), ('audit_sha256', 'other'), ('unrepresented_legacy_cells', 1),
                         ('scope', 'chunk-upgrade'), ('candidate_write_authority', True), ('candidate_write_authority', 0)]:
            with self.subTest(key=key, value=bad), patch.dict(self.requests, {key: bad}):
                with self.assertRaises(ValueError):
                    self.bind()
        with patch.dict(self.evidence, {'target_data_version': 5023.0}):
            with self.assertRaises(ValueError):
                self.bind()
        with patch.dict(self.baseline['basis']['inventory'], {'sha256': 'other'}):
            with self.assertRaisesRegex(ValueError, 'exact inventory'):
                self.bind()

    def test_binds_every_index_raw_snbt_version_witness_and_count(self):
        for key, bad in [('key', self.dv + ':7:' + self.raw), ('data_version', 1632),
                         ('snbt', self.requests['cases'][1]['snbt']), ('cells', 12), ('example', [9, 9, 9])]:
            with self.subTest(key=key), patch.dict(self.requests['cases'][0], {key: bad}):
                with self.assertRaises(ValueError):
                    self.bind()
        for key, bad in [('data_version', 1632), ('snbt', self.requests['cases'][1]['snbt'])]:
            with self.subTest(evidence=key), patch.dict(self.evidence['cases'][0], {key: bad}):
                with self.assertRaisesRegex(ValueError, 'exact inventory form'):
                    self.bind()

    def test_rejects_duplicate_missing_and_unexpected_cases(self):
        for receipt in (self.requests, self.evidence):
            good = receipt['cases']
            for records in [good[:1], good + good[:1], good + [good[0] | {'key': '1631:8:' + self.raw}]]:
                with self.subTest(records=len(records)), patch.dict(receipt, {'cases': records}):
                    with self.assertRaises(ValueError):
                        self.bind()

    def test_rejects_disagreement_and_invalid_native_result(self):
        case = self.evidence['cases'][1]
        with patch.dict(case, {'native_state': self.other}):
            with self.assertRaisesRegex(ValueError, 'Normalized SNBT and native state disagree'):
                self.bind()
        conflicting = case['normalized_snbt'][:-2] + ',waterlogged:"true"}}'
        with patch.dict(case, {'native_state': self.other, 'normalized_snbt': conflicting}):
            with self.assertRaisesRegex(ValueError, 'normalize to different states'):
                self.bind()
        with patch.dict(case, {'native_state': 'minecraft:not_registered'}):
            with self.assertRaisesRegex(ValueError, 'not in the 26.3 registry'):
                self.bind()
        with patch.dict(case, {'normalized_snbt': case['normalized_snbt'][:-2] + ',distance:"7"}}'}):
            with self.assertRaisesRegex(ValueError, 'Invalid native normalized SNBT property'):
                self.bind()


class WorkflowSnapshot(unittest.TestCase):
    def setUp(self):
        workspace = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        build = workspace / 'arcana-fabric' / 'build'
        build.mkdir(parents=True)
        self.world = workspace / 'fabric-hub-material-run-test_01' / 'world'
        self.world.mkdir(parents=True)
        (self.world.parent / materials.WORKFLOW_MARKER).write_bytes(materials.WORKFLOW_MARKER_BYTES)
        self.inventory_path = build / 'hub-material-inventory-test.json'
        self.registry_path = build / 'hub-material-registry-test.json'
        self.output = build / 'hub-material-audit-test.json'
        self.pack, self.client = workspace / 'overlay.zip', workspace / 'client.jar'
        with ZipFile(self.pack, 'w') as pack:
            pack.writestr(sprite('block/fixture'), png((120, 0, 0, 255)))
        torch = 'minecraft:wall_torch'
        self.torch_state = torch + '[facing=north]'
        registry = {'schema': 'arcana-vanilla-block-states-v1', 'minecraft': '26.3', 'data_version': 5023,
                    'state_count': 2, 'blocks': {name: {'states': [state], 'default_state': state}
                    for name, state in [('minecraft:short_grass', 'minecraft:short_grass'), (torch, self.torch_state)]}}
        self.registry_path.write_bytes(doc(registry))
        with ZipFile(self.client, 'w') as client:
            for key, payload in (atlases() | {member('blockstates', name): doc({'variants': {'': variant('fixture')}})
                    for name in ('short_grass', 'wall_torch')} | {
                    member('models', 'block/fixture'): doc(model('block/fixture')),
                    sprite('block/fixture'): png()}).items():
                client.writestr(key, payload)
        self.enterContext(patch.object(materials, 'WORKSPACE', workspace))
        self.enterContext(patch.multiple(audit, BUILD=build, PACK=self.pack, CLIENT=self.client,
                                         PACK_SHA=audit.hash_bytes(self.pack.read_bytes()),
                                         CLIENT_SHA=audit.hash_bytes(self.client.read_bytes())))
        self.enterContext(redirect_stdout(StringIO()))
        self.inventory = {'schema': materials.SCHEMA, 'complete': True, 'read_errors': [], 'sha256_verified_pre_post': True,
                          'world': self.world.as_posix(), 'world_role': materials.WORKFLOW_WORLD_ROLE,
                          'dimension': materials.DIMENSION, 'regions': {}, 'states': {}, 'occupied_state_count': 0,
                          'stored_cells': 0, 'cells_by_data_version': {}}
        self.add('minecraft:grass', '2578', self.compound('Name', 'minecraft:grass', None, [], 2))
        self.add('minecraft:grass', '5023', {'encoding': 'string', 'text': 'minecraft:grass', 'cells': 3})
        self.add(torch, '5023', {'encoding': 'string', 'text': torch, 'cells': 4})
        self.add(torch, '2578', self.compound('Name', torch, None, [], 5))
        self.add(self.torch_state, '5023', {'encoding': 'wrapped_string', 'text': self.torch_state, 'cells': 6},
                 self.compound('id', torch, 'properties', [['facing', 'north']], 7))
        self.add(self.torch_state, '2578', self.compound('Name', torch, 'Properties', [['facing', 'north']], 8))
        self.add(self.torch_state, '2580', self.compound('id', torch, 'properties', [['facing', 'north']], 9))
        self.add('minecraft:short_grass', '5023', self.compound('Name', 'minecraft:short_grass', None, [], 10),
                 {'encoding': 'string', 'text': 'minecraft:short_grass', 'cells': 11})

    def compound(self, key, name, props_key, props, cells):
        return {'encoding': 'compound', 'name_key': key, 'name': name, 'properties_key': props_key,
                'properties': props, 'cells': cells}

    def add(self, key, dv, *forms):
        pos = [1, 2, 3]
        cells = sum(f['cells'] for f in forms)
        states = self.inventory['states']
        row = states.setdefault(key, {'cells': 0, 'example': pos, 'by_version': {}})
        row['cells'] += cells
        row['by_version'][dv] = {'cells': cells, 'example': pos, 'raw_forms': [f | {'example': pos} for f in forms]}
        self.inventory['occupied_state_count'] = len(states)
        self.inventory['stored_cells'] += cells
        totals = self.inventory['cells_by_data_version']
        totals[dv] = totals.get(dv, 0) + cells

    def run_snapshot(self, **overrides):
        raw = doc(self.inventory)
        self.inventory_path.write_bytes(raw)
        kwargs = {'snapshot_world': self.world, 'snapshot_inventory_sha256': audit.hash_bytes(raw)}
        return audit.run(self.inventory_path, self.registry_path, self.output, **(kwargs | overrides))

    def test_audits_fresh_current_and_old_typed_forms_without_guessing(self):
        report = self.run_snapshot()
        self.assertEqual(self.output.read_bytes(), audit.dump(report))
        self.assertEqual(report['basis']['world'], self.world.as_posix())
        self.assertEqual(report['basis']['world_role'], materials.WORKFLOW_WORLD_ROLE)
        self.assertEqual(report['basis']['inventory_kind'], 'hub-material-workflow-candidate')
        self.assertFalse(report['scope']['migration_authorized'])
        self.assertFalse(report['scope']['full_chunk_upgrade_proven'])
        self.assertFalse(report['scope']['promotion_authorized'])
        self.assertEqual(report['summary']['residue']['cells'], 65)
        self.assertEqual(report['summary']['residue']['changed_cells'], 27)
        self.assertEqual(report['summary']['residue']['unresolved_cells'], 38)
        states = report['raw_states']
        self.assertIn('LegacyBlockRenameFix 3692', states['minecraft:grass']['by_version']['2578']['reason'])
        self.assertIn('requires fresh native legacy normalization evidence', states['minecraft:wall_torch']['by_version']['2578']['reason'])
        self.assertIn('expected only legacy forms', states[self.torch_state]['by_version']['2580']['reason'])
        self.assertIn('expected only current forms', states['minecraft:short_grass']['by_version']['5023']['reason'])
        self.assertEqual(report['states'][self.torch_state]['cells'], 25)
        before = self.output.read_bytes()
        with self.assertRaisesRegex(ValueError, 'fresh report'):
            self.run_snapshot()
        self.assertEqual(self.output.read_bytes(), before)

    def test_requires_role_canonical_world_exact_inventory_and_pinned_archives(self):
        with self.assertRaisesRegex(ValueError, 'supplied together'):
            self.run_snapshot(snapshot_inventory_sha256=None)
        with self.assertRaisesRegex(ValueError, 'SHA-256 mismatch'):
            self.run_snapshot(snapshot_inventory_sha256='0' * 64)
        with self.assertRaisesRegex(ValueError, 'reuse historical counts'):
            self.run_snapshot(historical=True)
        with self.assertRaisesRegex(ValueError, 'archived legacy evidence'):
            self.run_snapshot(legacy_requests=self.inventory_path, legacy_evidence=self.inventory_path)
        with self.assertRaisesRegex(ValueError, 'explicit snapshot world'):
            audit.run(self.inventory_path, self.registry_path, self.output)
        with self.assertRaisesRegex(ValueError, 'canonical isolated'):
            self.run_snapshot(snapshot_world=self.world.parent / '..' / self.world.parent.name / 'world')
        with patch.dict(self.inventory, {'world': self.world.parent.as_posix() + '/./world'}):
            with self.assertRaisesRegex(ValueError, 'exact canonical workflow snapshot world'):
                self.run_snapshot()
        with patch.dict(self.inventory, {'world_role': materials.QA_WORLD_ROLE}):
            with self.assertRaisesRegex(ValueError, 'world role'):
                self.run_snapshot()
        outside = self.world / self.output.name
        with patch.object(self, 'output', outside):
            with self.assertRaisesRegex(ValueError, 'under audit build directory'):
                self.run_snapshot()
        self.assertFalse(outside.exists())
        for field in ('PACK_SHA', 'CLIENT_SHA'):
            with self.subTest(field=field), patch.object(audit, field, '0' * 64):
                with self.assertRaisesRegex(ValueError, 'Canonical archive SHA-256 mismatch'):
                    self.run_snapshot()
        self.assertFalse(self.output.exists())

    def test_missing_or_inconsistent_typed_evidence_never_publishes(self):
        part = self.inventory['states'][self.torch_state]['by_version']['5023']
        with patch.dict(part):
            del part['raw_forms']
            with self.assertRaisesRegex(ValueError, 'requires typed raw forms'):
                self.run_snapshot()
        with patch.dict(part['raw_forms'][0], {'text': 'minecraft:short_grass'}):
            with self.assertRaisesRegex(ValueError, 'does not match its canonical state'):
                self.run_snapshot()
        self.assertFalse(self.output.exists())


if __name__ == '__main__':
    unittest.main()
