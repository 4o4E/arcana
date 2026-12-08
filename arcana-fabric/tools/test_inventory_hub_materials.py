"""Read-only scope, exact occupancy, raw forms and fail-closed Anvil coverage."""

import contextlib
import hashlib
import io
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))  # Run with Python -IB.
import inventory_hub_materials as materials
from migration_codec import Tag, compound, number, string
from scan_hub_physical import CELLS, selected_runs
from test_scan_hub_physical import list_section, longs, object_state, tags, write_region


def legacy_section(palette, data, sy):
    return compound({b'Y': number(sy, 1), b'Palette': tags(10, *palette), b'BlockStates': data})


def empty_section(y):
    return compound({b'Y': number(y, 1), b'BlockLight': Tag(7, bytes(2048))})


def make_external(region, slot, sidecar, write_sidecar=True):
    raw = bytearray(region.read_bytes())
    offset = (struct.unpack_from('>I', raw, 4 * slot)[0] >> 8) * 4096
    size, method = struct.unpack_from('>IB', raw, offset)
    if write_sidecar:
        sidecar.write_bytes(raw[offset + 5:offset + 4 + size])
    raw[offset:offset + 5] = struct.pack('>IB', 1, method | 128)
    raw[offset + 5:offset + 4096] = bytes(4096 - 5)
    region.write_bytes(raw)


class MaterialsInventoryTests(unittest.TestCase):
    def setUp(self):
        self.temp = self.enterContext(tempfile.TemporaryDirectory())
        self.world = Path(self.temp).resolve() / 'fixture' / 'world'
        self.directory = self.world / materials.REGION_SUBPATH
        self.directory.mkdir(parents=True)
        self.region = self.directory / 'r.-1.0.mca'
        self.sidecar = self.directory / 'c.-1.0.mcc'
        self.enterContext(contextlib.redirect_stderr(io.StringIO()))

    def test_flat_contiguous_and_modern_padded_include_only_occupied_cells(self):
        coords = (-1, 0)
        historic = [object_state('minecraft:air', old=True),
                    object_state('minecraft:oak_slab', old=True),
                    object_state('minecraft:oak_slab', {'waterlogged': 'false', 'type': 'bottom'}, old=True)]
        historic += [object_state(f'minecraft:unused_{i}', old=True) for i in range(14)]
        old_values = [0] * CELLS
        old_values[12] = 1
        old_values[4095] = 2
        old_chunk = {b'DataVersion': number(1631), b'Level': compound({
            b'xPos': number(-2), b'zPos': number(0), b'Status': string('full'),
            b'Sections': tags(10, legacy_section(historic, longs(old_values, 5, False), 2), empty_section(3))})}
        modern = [compound({b'': string('minecraft:air')}),
                  compound({b'': string('minecraft:oak_slab[waterlogged=false,type=bottom]')}),
                  object_state('minecraft:oak_slab', {'type': 'bottom', 'waterlogged': 'false'}),
                  object_state('arcana:hub_block/stone', {}), object_state('other:opaque'),
                  object_state('minecraft:stone')]
        modern += [object_state(f'minecraft:unused_new_{i}') for i in range(11)]
        new_values = [0] * CELLS
        new_values[11:17] = [1, 2, 2, 3, 4, 5]
        new_data = longs(new_values, 5, True)
        new_chunk = {b'sections': tags(10, list_section(modern, new_data, -1),
                                       list_section([string('minecraft:stone')], sy=2))}
        write_region(self.region, {(-2, 0): old_chunk, coords: new_chunk})
        make_external(self.region, 31, self.sidecar)
        zero_region = self.directory / 'r.3.3.mca'
        zero_region.write_bytes(b'')
        # A different region folder must not be read even if the MCA is invalid.
        other = self.world / 'region'
        other.mkdir()
        (other / 'r.0.0.mca').write_bytes(b'invalid')
        before = {p.name: p.read_bytes() for p in self.directory.iterdir()}
        result = materials.scan_materials(self.world)
        self.assertTrue(result['complete'], result['read_errors'])
        self.assertEqual(result['schema'], materials.SCHEMA)
        self.assertEqual(result['dimension'], materials.DIMENSION)
        self.assertTrue(result['sha256_verified_pre_post'])
        self.assertEqual(before, {p.name: p.read_bytes() for p in self.directory.iterdir()})
        self.assertEqual(result['data_versions'], {1631: 1, 5023: 1})
        self.assertEqual(result['section_encodings'], {'contiguous': 1, 'padded': 1, 'single_no_data': 1})
        self.assertEqual(result['sections_without_stored_cells'], 1)
        self.assertEqual(result['stored_cells'], CELLS * 3)
        self.assertEqual(result['unused_palette_entries'], 25)
        self.assertEqual(result['regions'][zero_region.name]['chunks'], 0)
        self.assertEqual(result['regions'][self.region.name]['external_chunks'], [self.sidecar.name])
        sha = hashlib.sha256(before[self.sidecar.name]).hexdigest()
        self.assertEqual(result['external_files'][self.sidecar.name]['sha256'], sha)
        self.assertEqual(result['external_files'][self.sidecar.name]['referenced_by'], self.region.name)

        states = result['states']
        self.assertEqual(len(states), 6)
        self.assertEqual(states['minecraft:air']['scope'], 'explicit_air')
        self.assertEqual(states['arcana:hub_block/stone']['scope'], 'arcana')
        self.assertEqual(states['other:opaque']['scope'], 'outside')
        incomplete = states['minecraft:oak_slab']['by_version'][1631]
        self.assertEqual(incomplete['missing_observed_properties'], ['type', 'waterlogged'])
        self.assertEqual(incomplete['property_status'], 'incomplete_properties')
        self.assertIsNone(incomplete['raw_forms'][0]['properties_key'])
        stone = states['minecraft:stone']['by_version'][5023]
        self.assertEqual(stone['property_status'], 'name_only')
        self.assertEqual(stone['cells'], 4097)
        self.assertEqual(states['arcana:hub_block/stone']['by_version'][5023]['raw_forms'][0]['properties_key'],
                         'properties')
        slab = states['minecraft:oak_slab[type=bottom,waterlogged=false]']
        self.assertEqual(slab['cells'], 4)
        self.assertEqual(slab['by_version'][1631]['example'], [-17, 47, 15])
        self.assertEqual(slab['by_version'][1631]['raw_forms'][0]['properties'],
                         [['waterlogged', 'false'], ['type', 'bottom']])
        new = slab['by_version'][5023]
        self.assertEqual(new['example'], [-5, -16, 0])
        self.assertEqual(new['raw_forms'], [
            {'encoding': 'wrapped_string', 'text': 'minecraft:oak_slab[waterlogged=false,type=bottom]',
             'example': [-5, -16, 0], 'cells': 1},
            {'encoding': 'compound', 'name_key': 'id', 'name': 'minecraft:oak_slab',
             'properties_key': 'properties', 'properties': [['type', 'bottom'], ['waterlogged', 'false']],
             'example': [-4, -16, 0], 'cells': 2}])
        self.assertEqual(selected_runs(modern, new_data.data, True, {1, 2}), {1: [(11, 1)], 2: [(12, 2)]})

    def test_only_the_programmatic_workflow_scan_accepts_marked_candidate(self):
        workspace = Path(self.temp).resolve()
        wrong = workspace / 'fabric-hub-material-run_a' / 'world'
        candidate = workspace / 'fabric-hub-material-run-a_b'
        world = candidate / 'world'
        fixture = world / materials.REGION_SUBPATH
        fixture.mkdir(parents=True)
        (fixture / 'r.0.0.mca').write_bytes(bytes(8192))
        marker = candidate / materials.WORKFLOW_MARKER
        role = materials.WORKFLOW_WORLD_ROLE
        with patch.object(materials, 'WORKSPACE', Path(self.temp).resolve()):
            with self.assertRaisesRegex(ValueError, 'canonical isolated'):
                materials.scan_materials(wrong, world_role=role)
            with self.assertRaises(FileNotFoundError):
                materials.scan_materials(world, world_role=role)
            marker.write_bytes(materials.WORKFLOW_MARKER_BYTES + b'\n')
            with self.assertRaisesRegex(ValueError, 'workflow marker'):
                materials.scan_materials(world, world_role=role)
            marker.write_bytes(materials.WORKFLOW_MARKER_BYTES)
            result = materials.scan_materials(world, world_role=role)
            with self.assertRaisesRegex(ValueError, 'unsupported.*role'):
                materials.scan_materials(world, world_role='unrecognized')
            with self.assertRaises(SystemExit) as cli:
                materials.main(['--world', str(world)])
            self.assertEqual(cli.exception.code, 2)
        self.assertTrue(result['complete'], result['read_errors'])
        self.assertEqual(result['world'], world.as_posix())
        self.assertEqual(result['world_role'], role)
        self.assertEqual(materials.scan_materials(world)['world_role'], materials.QA_WORLD_ROLE)

    def test_corrupt_packed_index_is_an_error_and_does_not_become_air(self):
        values = [0] * CELLS
        values[3] = 2
        write_region(self.region, {(-1, 0): {b'sections': tags(10, list_section(
            [string('minecraft:air'), string('minecraft:stone')], longs(values, 4, True)))}})
        result = materials.scan_materials(self.world)
        self.assertFalse(result['complete'])
        self.assertEqual(result['stored_cells'], 0)
        self.assertEqual(result['states'], {})
        self.assertIn('out of palette range', result['read_errors'][0]['error'])

    def test_missing_and_unreferenced_external_payloads_are_errors(self):
        write_region(self.region, {(-1, 0): {}})
        make_external(self.region, 31, self.sidecar, False)
        orphan = self.directory / 'c.-2.0.mcc'
        orphan.write_bytes(b'unresolved')
        result = materials.scan_materials(self.world)
        self.assertFalse(result['complete'])
        self.assertIn('missing indexed external Anvil chunk', result['read_errors'][0]['error'])
        self.assertEqual(result['read_errors'][1]['files'], [orphan.name])
        self.assertIsNone(result['external_files'][orphan.name]['referenced_by'])

    def test_unknown_unpaletted_storage_is_not_an_implicit_empty_section(self):
        section = compound({b'Y': number(0, 1), b'UnknownStorage': Tag(7, b'\x01')})
        write_region(self.region, {(-1, 0): {b'sections': tags(10, section)}})
        result = materials.scan_materials(self.world)
        self.assertFalse(result['complete'])
        self.assertIn('cannot classify section', result['read_errors'][0]['error'])

    def test_hash_change_fails_even_when_only_an_unallocated_header_changes(self):
        self.region.write_bytes(bytes(8192))
        scan = materials.inventory

        def changed(paths, observer):
            result = scan(paths, observer)
            self.region.write_bytes(bytes(8191) + b'\x01')
            return result

        with patch.object(materials, 'inventory', changed):
            result = materials.scan_materials(self.world)
        self.assertFalse(result['complete'])
        self.assertFalse(result['sha256_verified_pre_post'])
        self.assertEqual(result['read_errors'][0]['files'], [self.region.name])

    def test_cli_never_publishes_an_incomplete_inventory(self):
        target = self.world.parent / 'inventory.json'
        self.region.write_bytes(b'invalid')
        with patch.object(materials, 'artifact', lambda path: path), patch.object(materials, 'QA_WORLD', self.world):
            with self.assertRaises(SystemExit) as raised:
                materials.main(['--output', str(target)])
        self.assertEqual(raised.exception.code, 1)
        self.assertFalse(target.exists())


if __name__ == '__main__':
    unittest.main()
