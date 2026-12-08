"""Synthetic-only tests of the water planner; creates nothing outside a temporary workspace."""

from collections import Counter
from contextlib import redirect_stderr, redirect_stdout
from datetime import datetime, timedelta, timezone
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import inventory_hub_materials as inv
import plan_hub_material_water as plan
import scan_hub_physical as scan
from migration_codec import Region, compound, encode_nbt, number, string
from test_inventory_hub_materials import make_external
from test_scan_hub_physical import list_section, longs, object_state, position, tags, write_region


def raw(block, level):
    return f'{block}[level={level}]'


def wrapped(identifier):
    return compound({b'': string(identifier)})


def document(path, doc):
    path.write_text(json.dumps(doc, separators=(',', ':')), encoding='utf-8')
    return plan.digest(path.read_bytes())


class WaterPlanTest(unittest.TestCase):
    def setUp(self):
        self.temp = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.stage = self.temp / 'fabric-hub17-stage-test'
        self.world = self.stage / 'world'
        self.directory = self.world / inv.REGION_SUBPATH
        self.directory.mkdir(parents=True)
        self.mods = self.stage / 'mods'
        self.mods.mkdir()
        self.lock = self.world / 'session.lock'
        self.lock.write_bytes(b'test lock (must not change)')
        self.marker = self.world / plan.MARKER
        self.region = self.directory / 'r.0.0.mca'
        self.build = self.temp / 'arcana-fabric' / 'build'
        self.build.mkdir(parents=True)
        self.files = {k: self.build / (k + ('.log' if k.endswith('log') else '.json')) for k in
                      ('inventory', 'audit', 'source_registry', 'target_registry', 'game_test_log', 'cold_reopen_log', 'proof', 'report')}
        self.enterContext(patch.object(plan, 'WORKSPACE', self.temp))
        self.enterContext(patch.multiple(scan, PROJECT=self.build.parent, BUILD=self.build))
        self.stderr = self.enterContext(redirect_stderr(io.StringIO()))
        self.enterContext(redirect_stdout(io.StringIO()))
        self.jar = self.mods / plan.JAR_NAME
        self.map = json.dumps({'sources': {plan.SOURCE: plan.TARGET}}).encode()
        with ZipFile(self.jar, 'w') as zipfile:
            zipfile.writestr('fabric.mod.json', '{"id":"arcana","version":"1.7.0"}')
            zipfile.writestr(plan.MAP_ENTRY, self.map)
        self.jar_sha = plan.digest(self.jar.read_bytes())

    def install_fixture(self, *, external=False, collision=False, bad_wire=False, palette_size=None):
        water = object_state(plan.SOURCE, {'level': '5'}, old=bad_wire)
        palette = [wrapped('minecraft:air'), water, wrapped('minecraft:lava'),
                   object_state('minecraft:oak_slab', {'waterlogged': 'true'}),
                   wrapped('minecraft:kelp'), wrapped('minecraft:bubble_column'), wrapped('arcana:existing')]
        if collision:
            palette += [object_state(plan.TARGET, {'level': '5'})]
        if palette_size is not None:
            palette += [wrapped(f'test:unused_{n}') for n in range(palette_size - len(palette))]
        slots = [0] * 4096
        slots[:10] = [1, 1, 1, 1, 2, 3, 4, 5, 6, 1]
        section = list_section(palette, longs(slots, plan.packed_width(len(palette)), True), sy=0)
        scalar = list_section([string(plan.SOURCE)], sy=1)
        compact = list_section([wrapped(plan.SOURCE), wrapped('minecraft:stone')], longs([0] * 4096, 4, True), sy=2)
        high_room = list_section([object_state(plan.SOURCE, {'level': '15'})], sy=3)
        fluid_ticks = tags(10, position(2, 0, 0, i='minecraft:flowing_water', arbitrary='preserve'),
                           position(3, 0, 0, i='minecraft:lava'), position(5, 0, 0, i='minecraft:water'),
                           position(9, 0, 0, i='minecraft:water'))
        fields = {b'sections': tags(10, section, scalar, compact, high_room), b'fluid_ticks': fluid_ticks,
                  b'block_ticks': tags(10, position(1, 0, 0, i='test:unknown_block_id'),
                                       position(8, 0, 0, i='minecraft:stone')),
                  b'block_entities': tags(10, position(0, 0, 0, id='DUMMY')),
                  b'opaque_marker': string('original')}
        legacy = {b'DataVersion': number(1631), b'Level': compound({b'xPos': number(1), b'zPos': number(0),
                  b'Status': string('full'), b'Sections': tags(10, list_section([
                      object_state(plan.SOURCE, {'level': '9'}, old=True)], sy=0))})}
        write_region(self.region, {(0, 0): fields, (1, 0): legacy})
        if external:
            make_external(self.region, 0, self.directory / 'c.0.0.mcc')
        self.inv = inv.scan_materials(self.world)
        self.assertTrue(self.inv['complete'], self.inv['read_errors'])
        self.inv['world'] = inv.QA_WORLD.as_posix()
        self.i_sha = document(self.files['inventory'], self.inv)
        self.old_sha = document(self.files['source_registry'], dict(schema='arcana-vanilla-block-states-v1',
                                minecraft='26.3', data_version=5023, state_count=16, blocks={plan.SOURCE: dict(
                                    states=plan.exact_states(plan.SOURCE), default_state=raw(plan.SOURCE, 0),
                                    has_fluid_state=True, has_block_entity=False, **{'class': 'net.minecraft.world.level.block.LiquidBlock'})}))
        key = 'water-renderer'
        deps = [dict(resource='minecraft:block/water_' + name, role=role, status='changed') for name, role in
                (('still', 'still'), ('flow', 'flowing'), ('overlay', 'neighbor-overlay'))]
        self.audit = dict(schema=plan.AUDIT_SCHEMA, basis=dict(inventory=dict(sha256=self.i_sha),
                          native_registry=dict(sha256=self.old_sha), archive=dict(sha256=plan.PACK_SHA),
                          vanilla_client=dict(sha256=plan.CLIENT_SHA), world=self.inv['world'], dimension=inv.DIMENSION,
                          native_data_version=5023, inventory_kind='isolated-post-1.6', world_role=self.inv['world_role']),
                          raw_states={}, states={}, proofs={key: dict(has_block_entity=False, native_direct_touch=True,
                          native_direct_unresolved=False, native=[key])}, native_proofs={key: dict(type='fluid-tessellator',
                          fluid='water', direct_effect='changed', dependencies=deps)})
        for source, record in self.inv['states'].items():
            if plan.water_name(source):
                canonical = raw(plan.SOURCE, plan.RAW_LEVELS[source])
                self.audit['states'][canonical] = dict(status='native-render', proof=key)
                self.audit['raw_states'][source] = dict(by_version={version: dict(canonical_state=canonical,
                                                      cells=row['cells'], status='native-render') for version, row in record['by_version'].items()})
        self.a_sha = document(self.files['audit'], self.audit)
        self.enterContext(patch.multiple(plan, INVENTORY_SHA=self.i_sha, AUDIT_SHA=self.a_sha, SOURCE_REGISTRY_SHA=self.old_sha))
        self.runtime = dict(schema=plan.REGISTRY_SCHEMA, minecraft='26.3', data_version=5023, jar_sha256=self.jar_sha,
                            blocks={block: dict(default_state=raw(block, 0), states=plan.exact_states(block),
                            native_liquid_block=True, has_block_entity=False) for block in (plan.SOURCE, plan.TARGET)},
                            fluids=sorted(plan.NATIVE_WATER_TICKS))
        self.proof = dict(schema=plan.PROOF_SCHEMA, minecraft='26.3', data_version=5023, audit_sha256=self.a_sha,
                          inventory_sha256=self.i_sha, jar_sha256=self.jar_sha, map_sha256=plan.digest(self.map),
                          source_registry_sha256=self.old_sha)
        self.witness = {kind: dict(jar_sha256=self.jar_sha, data_version=5023, wires=list(plan.WIRES),
                                  pairs=dict(zip(plan.exact_states(plan.SOURCE), plan.exact_states(plan.TARGET))),
                                  checks=dict.fromkeys(checks, True)) for kind, (_, checks) in plan.LOGS.items()}
        self.seal()
        self.write_marker()

    def seal(self):
        self.proof['target_registry_sha256'] = document(self.files['target_registry'], self.runtime)
        for kind, (prefix, _) in plan.LOGS.items():
            path = self.files[kind + '_log']
            path.write_text(prefix + json.dumps(self.witness[kind]) + '\n', encoding='utf-8')
            self.proof[kind + '_log_sha256'] = plan.digest(path.read_bytes())
        self.proof_sha = document(self.files['proof'], self.proof)

    def write_marker(self, age=1):
        created = (datetime.now(timezone.utc) - timedelta(seconds=age)).strftime('%Y-%m-%dT%H:%M:%SZ')
        document(self.marker, dict(schema=plan.MARKER_SCHEMA, created_utc=created, world=self.world.as_posix(),
                                    role='offline_qa_clone', nonce='a1' * 16, inventory_sha256=self.i_sha,
                                    audit_sha256=self.a_sha, jar_sha256=self.jar_sha))

    def args(self, **overrides):
        paths = dict(self.files, candidate=self.world)
        args = []
        for key, val in (paths | overrides).items():
            args.extend(('--' + key.replace('_', '-'), str(val)))
        return args + ['--proof-sha256', self.proof_sha]

    def snapshot(self):
        return {p.relative_to(self.stage).as_posix(): p.read_bytes() for p in self.stage.rglob('*') if p.is_file()}

    def test_cli_only_reports_changed_region_pair_and_leaves_all_inputs_byte_identical(self):
        self.install_fixture()
        saved = self.snapshot()
        self.assertEqual(plan.main(self.args()), 0, self.stderr.getvalue())
        self.assertEqual(self.snapshot(), saved)
        report = json.loads(self.files['report'].read_bytes())
        self.assertEqual(report['status'], 'preview_only')
        self.assertFalse(report['world_writes'] or report['apply_supported'] or report['promotion_authorized'])
        self.assertEqual(report['literal_water_cells_by_version'], {'1631': 4096, '5023': 12293})
        self.assertEqual(report['planned_cells'], 12290)
        self.assertEqual(report['regions'][self.region.name]['before'][0], plan.digest(self.region.read_bytes()))
        self.assertNotEqual(report['regions'][self.region.name]['after'], report['regions'][self.region.name]['before'])
        self.assertEqual(report['regions'][self.region.name]['native_fluid_ticks_preserved'], 2)
        self.assertEqual(report['current_states'][raw(plan.SOURCE, 5)]['retained'], {
                         'block_entity': 1, 'block_tick': 1, 'unknown_or_non_water_fluid_tick': 1})
        self.assertEqual({p.name for p in self.build.iterdir()}, {p.name for p in self.files.values()})

    def test_coordinate_readback_preserves_guarded_cells_and_entire_tick_lists(self):
        self.install_fixture()
        region = Region(self.region)
        payload = region.chunks[0].payload(self.region)
        outcomes = {s: dict(observed=0, planned=0, retained=Counter()) for s in plan.RAW_LEVELS}
        processed, counts, ticks = plan.transform(payload, (0, 0), False, Counter(), outcomes)
        old = plan.decode_chunk(payload, (0, 0))
        new = plan.decode_chunk(processed, (0, 0))
        for key in (b'fluid_ticks', b'block_ticks', b'block_entities', b'opaque_marker'):
            self.assertEqual(new.fields[key], old.fields[key])
        self.assertEqual(ticks, 2)
        self.assertEqual(counts[raw(plan.SOURCE, 5)], 2)
        section = new.sections[0]
        ids = [section.states[plan.index_at(section.packed, len(section.states), section.padded, i)] for i in range(10)]
        self.assertEqual(ids, [raw(plan.SOURCE, 5), raw(plan.SOURCE, 5), raw(plan.TARGET, 5), raw(plan.SOURCE, 5),
                               'minecraft:lava', 'minecraft:oak_slab[waterlogged=true]', 'minecraft:kelp',
                               'minecraft:bubble_column', 'arcana:existing', raw(plan.TARGET, 5)])
        self.assertEqual(plan.palette_items(new.sections[1].tag), [string(plan.TARGET)])
        self.assertEqual(plan.palette_items(new.sections[2].tag), [wrapped(plan.TARGET), wrapped('minecraft:stone')])
        self.assertEqual(new.sections[3].states, (raw(plan.TARGET, 15),))
        self.assertIsNone(plan.transform(region.chunks[1].payload(self.region), (1, 0), False, Counter(), outcomes)[0])

    def test_foreign_native_tick_stays_in_nbt_and_never_guards_a_local_cell(self):
        self.install_fixture()
        region = Region(self.region)
        chunk = plan.decode_chunk(region.chunks[0].payload(self.region), (0, 0))
        # The wrapped local coordinate would block the otherwise editable water at x=2.
        foreign = position(18, 0, 0, i='minecraft:stone')
        chunk.fields[b'block_ticks'].data[1].append(foreign)
        outcomes = {s: dict(observed=0, planned=0, retained=Counter()) for s in plan.RAW_LEVELS}
        updated, counts, _ = plan.transform(encode_nbt(chunk.root), (0, 0), False, Counter(), outcomes)
        self.assertEqual(counts[raw(plan.SOURCE, 5)], 2)
        self.assertEqual(plan.decode_chunk(updated, (0, 0)).fields[b'block_ticks'], chunk.fields[b'block_ticks'])

    def test_scoped_split_retains_unused_bits_when_width_does_not_change(self):
        self.install_fixture(palette_size=17)
        payload = Region(self.region).chunks[0].payload(self.region)
        outcomes = {s: dict(observed=0, planned=0, retained=Counter()) for s in plan.RAW_LEVELS}
        updated, counts, _ = plan.transform(payload, (0, 0), False, Counter(), outcomes)
        old = plan.decode_chunk(payload, (0, 0)).sections[0]
        new = plan.decode_chunk(updated, (0, 0)).sections[0]
        self.assertEqual(counts[raw(plan.SOURCE, 5)], 2)
        self.assertEqual(new.packed[8:], old.packed[8:])
        self.assertEqual(new.packed[0] & 0xf0, old.packed[0] & 0xf0)  # Original highest four padding bits.

    def test_unmarked_candidate_stops_before_inventory_access(self):
        self.install_fixture()
        self.marker.unlink()
        with patch.object(plan, 'load_evidence', side_effect=AssertionError('inventory should not be read')):
            self.assertEqual(plan.main(self.args()), 1)
        self.assertFalse(self.files['report'].exists())

    def test_external_cells_stay_read_only_and_hashes_unchanged(self):
        self.install_fixture(external=True)
        saved = self.snapshot()
        self.assertEqual(plan.main(self.args()), 0, self.stderr.getvalue())
        self.assertEqual(self.snapshot(), saved)
        report = json.loads(self.files['report'].read_bytes())
        self.assertEqual(report['planned_cells'], 0)
        self.assertEqual(report['current_states'][plan.SOURCE]['retained'], {'external_chunk_read_only': 8192})
        for row in [*report['regions'].values(), *report['external_files'].values()]:
            self.assertEqual(row['before'], row['after'])

    def test_existing_target_blocks_only_its_palette_candidate(self):
        self.install_fixture(collision=True)
        self.assertEqual(plan.main(self.args()), 0, self.stderr.getvalue())
        report = json.loads(self.files['report'].read_bytes())
        self.assertEqual(report['current_states'][raw(plan.SOURCE, 5)]['retained'], {'palette_collision': 5})
        self.assertEqual(report['planned_cells'], 12288)

    def test_wrong_wire_is_retained_even_at_current_version(self):
        self.install_fixture(bad_wire=True)
        self.assertEqual(plan.main(self.args()), 0, self.stderr.getvalue())
        report = json.loads(self.files['report'].read_bytes())
        self.assertEqual(report['current_states'][raw(plan.SOURCE, 5)]['retained'], {'unproved_modern_wire': 5})
        self.assertEqual(report['planned_cells'], 12288)

    def test_unproved_scope_freshness_and_candidate_bytes_fail_closed(self):
        self.install_fixture()
        self.witness['cold_reopen']['wires'].remove('wrapped_scalar_5023_level_zero')
        self.seal()
        self.assertEqual(plan.main(self.args()), 1)
        self.assertIn('every exact water state, modern wire form', self.stderr.getvalue())
        self.witness['cold_reopen']['wires'] = list(plan.WIRES)
        self.runtime['blocks'][plan.TARGET]['states'].pop()
        self.seal()
        self.assertEqual(plan.main(self.args()), 1)
        self.assertIn('incomplete runtime exact state domain', self.stderr.getvalue())
        self.runtime['blocks'][plan.TARGET]['states'] = plan.exact_states(plan.TARGET)
        self.seal()
        self.write_marker(age=plan.MARKER_MAX_SECONDS + 60)
        self.assertEqual(plan.main(self.args()), 1)
        self.assertIn('marker is not fresh', self.stderr.getvalue())
        self.write_marker()
        self.assertEqual(plan.main(self.args(candidate=inv.QA_WORLD)), 1)
        self.assertIn('requires an independent direct workspace child', self.stderr.getvalue())
        self.region.write_bytes(self.region.read_bytes() + b'added bytes')
        self.assertEqual(plan.main(self.args()), 1)
        self.assertIn('not an exact MCA/MCC clone', self.stderr.getvalue())
        self.assertFalse(self.files['report'].exists())

    def test_independent_audit_and_log_pins_fail_closed(self):
        self.install_fixture()
        self.files['game_test_log'].write_bytes(b'not proof')
        self.assertEqual(plan.main(self.args()), 1)
        self.assertIn('game_test log SHA mismatch', self.stderr.getvalue())
        self.files['audit'].write_bytes(b'{}')
        self.assertEqual(plan.main(self.args()), 1)
        self.assertIn('independently reviewed SHA-256 pins', self.stderr.getvalue())
        self.assertFalse(self.files['report'].exists())


if __name__ == '__main__':
    unittest.main()
