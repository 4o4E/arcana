"""Offline synthetic fixture tests for the Hub 1.6 planner and apply protocol."""

import gzip
import hashlib
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from collections import Counter
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import apply_hub_extended as writer
import plan_hub_extended as plan
from migration_codec import Nbt, Region, Tag, compound, number, string
from scan_hub_physical import BUILD, CELLS
from test_apply_hub_bulk_palette import list_tag, long_indices, payload, region_file, section

AIR = 'minecraft:air'
STONE = 'minecraft:stone'
LIME = 'minecraft:lime_concrete'
RED = 'minecraft:red_concrete'
CUT = 'minecraft:cut_red_sandstone'
STAIR = 'minecraft:acacia_stairs[facing=west,half=top,shape=inner_left,waterlogged=true]'
BUTTON = 'minecraft:jungle_button[face=floor,facing=north,powered=false]'
PICKLE = 'minecraft:sea_pickle[pickles=3,waterlogged=true]'
OBSIDIAN, SPONGE, WET = ('minecraft:' + s for s in ('obsidian', 'sponge', 'wet_sponge'))
STATES = (LIME, RED, CUT, STAIR, BUTTON, PICKLE, OBSIDIAN, SPONGE, WET)
MAPPING = {plan.state_name(s): plan.PREFIX + plan.state_name(s).split(':')[1] for s in STATES}


def target(state):
    return plan.target_state(state, MAPPING[plan.state_name(state)])


def checks(role):
    return sorted(plan.BASE_CHECKS | plan.ROLE_CHECKS[role])


def receipt(state, version=5023, explicit_checks=None):
    role, _ = plan.classify(state)
    return dict(source=state, target=target(state), data_version=version,
                checks=(checks(role) if role else []) if explicit_checks is None else explicit_checks)


def support_receipt(state, **overrides):
    return {'state': state, 'data_version': 5023, 'checks': sorted(plan.CONTEXT_SUPPORT_CHECKS), **overrides}


def spot(x, y, z):
    return ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)


def layer(states, cells, version=5023, y=0, encoded=None):
    indices = [0] * CELLS
    for coord, state in cells.items():
        indices[spot(*coord)] = states.index(state)
    if encoded is None:
        encoded = [string(s) if version == 5023 else compound({b'Name': string(s)}) for s in states]
    return section(encoded, None if len(states) == 1 else long_indices(len(states), indices, version >= 2529),
                   modern=(version == 5023), y=y)


def saved(sections, version=5023, pos=(0, 0), extra=None):
    return payload(sections, version=version, pos=pos, extra={b'Status': string('full'), **(extra or {})})


def tick(ident, coord, entity=False):
    return compound({b'x': number(coord[0]), b'y': number(coord[1]), b'z': number(coord[2]),
                     (b'id' if entity else b'i'): string(ident), b't': number(3)})


def state_at(raw, pos, coord):
    _, y, _ = coord
    layer = plan.decode_chunk(raw, pos).sections[y // 16]
    return layer.states[plan.index_at(layer.packed, len(layer.states), layer.padded, spot(*coord))]


class PalettePolicyTests(unittest.TestCase):
    def transform(self, raw, version=5023, verified=None, external=False, neighbours=None):
        summary = {'data_versions': Counter(), 'tracked': {}}
        if verified is None:
            verified = {(s, version): target(s) for s in (LIME, RED, CUT, STAIR, BUTTON, PICKLE)}
        after, count = plan.transform_chunk(raw, (0, 0), external, MAPPING, verified,
                                            neighbours or plan.Neighbourhood(Path(), {}, MAPPING), summary)
        return after, count, summary['tracked']

    def test_exact_id_only_keeps_unrelated_typed_nbt_packing_and_unused_entries(self):
        coords = {(3, 6, 5): LIME, (9, 3, 5): STAIR}
        original = saved([layer((AIR, LIME, STAIR, RED), coords)], extra={b'custom': Tag(12, bytes(17 * 8))})
        after, count, counts = self.transform(original)
        self.assertEqual(2, count)
        expected = original
        for old in (LIME, STAIR):
            new = target(old)
            expected = expected.replace(struct.pack('>H', len(old)) + old.encode(),
                                        struct.pack('>H', len(new)) + new.encode())
        self.assertEqual(expected, after)
        self.assertEqual(0, counts[RED]['5023']['occupied_cells'])
        self.assertEqual(1, counts[RED]['5023']['unused_palette_entries'])

    def test_legacy_not_inferred_and_version_specific_contiguous_repack(self):
        # A blocked cell in an existing 16-entry flat palette forces a switch
        # to 5-bit contiguous packing (indices straddle long boundaries).
        states = [AIR, LIME] + [f'minecraft:unrelated_{n}' for n in range(14)]
        loc, protected = (12, 0, 0), (13, 0, 0)
        original = saved([layer(states, {loc: LIME, protected: LIME}, version=1628)], version=1628,
                         extra={b'TileEntities': list_tag([tick('DUMMY', protected, entity=True)])})
        after, count, counts = self.transform(original)
        self.assertIsNone(after)
        self.assertEqual(0, count)
        self.assertEqual(2, counts[LIME]['1628']['retained']['unverified_historical_data_version'])
        after, count, counts = self.transform(original, verified={(LIME, 1628): target(LIME)})
        self.assertEqual(1, count)
        decoded = plan.decode_chunk(after, (0, 0)).sections[0]
        self.assertEqual(17, len(decoded.states))
        self.assertFalse(decoded.padded)
        self.assertEqual(target(LIME), state_at(after, (0, 0), loc))
        self.assertEqual(LIME, state_at(after, (0, 0), protected))
        self.assertEqual(Nbt(original).root()[1].data[b'Level'].data[b'TileEntities'],
                         Nbt(after).root()[1].data[b'Level'].data[b'TileEntities'])

    def test_only_explicit_vanilla_water_tick_can_remain_on_migrated_stair(self):
        a, b, c = (4, 1, 2), (6, 1, 2), (8, 1, 2)
        original = saved([layer((AIR, STAIR), {a: STAIR, b: STAIR, c: STAIR})], extra={
            b'fluid_ticks': list_tag([tick('minecraft:water', a), tick('minecraft:flowing_water', b)]),
            b'block_ticks': list_tag([tick('minecraft:acacia_stairs', c)])})
        after, count, counts = self.transform(original)
        self.assertEqual(1, count)
        self.assertEqual(target(STAIR), state_at(after, (0, 0), a))
        self.assertEqual([STAIR, STAIR], [state_at(after, (0, 0), p) for p in (b, c)])
        self.assertEqual(2, counts[STAIR]['5023']['retained']['pending_tick_or_block_entity'])
        self.assertEqual(Nbt(original).root()[1].data[b'fluid_ticks'], Nbt(after).root()[1].data[b'fluid_ticks'])

    def test_button_pickle_require_strong_support_known_neighbourhood_and_keep_bad_cells(self):
        good = (4, 5, 4)
        unknown = (12, 5, 4)
        no_support = (4, 5, 10)
        poison = 'minecraft:redstone_wire[east=none,north=side,power=0,south=none,west=none]'
        for state in (BUTTON, PICKLE):
            with self.subTest(state=state):
                below = lambda p: (p[0], p[1] - 1, p[2])
                water = 'minecraft:water[level=0]'
                states = (AIR, STONE, state, poison, water)
                cells = {good: state, unknown: state, no_support: state, below(good): STONE,
                         below(unknown): STONE, (12, 5, 5): poison}
                if state == PICKLE:
                    cells.update((plan.add_pos(good, d), water) for d in plan.ADJACENT if d != (0, -1, 0))
                original = saved([layer(states, cells)])
                after, count, counts = self.transform(original)
                self.assertEqual(1, count)
                self.assertEqual(target(state), state_at(after, (0, 0), good))
                self.assertEqual([state, state], [state_at(after, (0, 0), p) for p in (unknown, no_support)])
                self.assertEqual({'unverified_dynamic_neighbourhood': 1, 'support_is_not_proven_strong_vanilla_block': 1},
                                 counts[state]['5023']['retained'])

    def test_missing_edge_chunk_or_support_planned_for_change_is_not_safe(self):
        edge = (15, 5, 4)
        inner = (4, 5, 4)
        original = saved([layer((AIR, STONE, BUTTON, LIME), {edge: BUTTON, (15, 4, 4): STONE,
                                                            inner: BUTTON, (4, 4, 4): LIME})])
        after, count, counts = self.transform(original)
        self.assertEqual(1, count)  # The static material changes, not either button.
        self.assertEqual(target(LIME), state_at(after, (0, 0), (4, 4, 4)))
        self.assertEqual(BUTTON, state_at(after, (0, 0), edge))
        self.assertEqual(BUTTON, state_at(after, (0, 0), inner))
        self.assertEqual({'unverified_dynamic_neighbourhood': 1, 'support_is_not_proven_strong_vanilla_block': 1},
                         counts[BUTTON]['5023']['retained'])

    def test_keep_wet_pickle_in_dry_air_or_a_fully_solid_box(self):
        at = (7, 5, 7)
        before = saved([layer((STONE, PICKLE), {at: PICKLE})])
        after, count, counts = self.transform(before)
        self.assertIsNone(after)
        self.assertEqual(0, count)
        self.assertEqual({'unverified_wet_pickle_water_context': 1}, counts[PICKLE]['5023']['retained'])
        before = saved([layer((AIR, STONE, PICKLE), {at: PICKLE, (7, 4, 7): STONE})])
        after, count, counts = self.transform(before)
        self.assertIsNone(after)
        self.assertEqual({'unverified_dynamic_neighbourhood': 1}, counts[PICKLE]['5023']['retained'])

    def test_opt_in_static_receipt_still_rejects_redstone_fluid_and_pending_ticks(self):
        support = 'arcana:hub_block/stripped_spruce_log/0c5ca8d009393e38'
        redstone = 'minecraft:redstone_block'
        water = 'minecraft:water[level=0]'
        good, power, fluid = (4, 4, 4), (10, 4, 4), (4, 4, 10)
        cells = {at: BUTTON for at in (good, power, fluid)}
        cells.update({(x, y - 1, z): support for x, y, z in cells.copy()})
        cells.update({(10, 3, 5): redstone, (4, 4, 11): water})
        layer_data = layer((AIR, BUTTON, support, redstone, water), cells)
        before = saved([layer_data])
        after, count, counts = self.transform(before)
        self.assertIsNone(after)
        self.assertEqual({'support_is_not_proven_strong_vanilla_block': 3}, counts[BUTTON]['5023']['retained'])
        neighbours = plan.Neighbourhood(Path(), {}, MAPPING, [support])
        after, count, counts = self.transform(before, neighbours=neighbours)
        self.assertEqual(1, count)
        self.assertEqual(target(BUTTON), state_at(after, (0, 0), good))
        self.assertEqual({'unverified_dynamic_neighbourhood': 2}, counts[BUTTON]['5023']['retained'])
        before = saved([layer_data], extra={b'block_ticks': list_tag([tick(support, (4, 3, 4))])})
        after, count, counts = self.transform(before, neighbours=neighbours)
        self.assertIsNone(after)
        self.assertEqual(0, count)

    def test_static_support_swapped_in_same_plan_needs_both_exact_states_and_static_pair(self):
        loc, below = (4, 6, 4), (4, 5, 4)
        before = saved([layer((AIR, BUTTON, LIME), {loc: BUTTON, below: LIME})])
        for supports, static_proof, expected_button, expected_support in (
            ([LIME], True, BUTTON, target(LIME)),
            ([target(LIME)], True, BUTTON, target(LIME)),
            ([LIME, target(LIME)], False, BUTTON, LIME),
            ([LIME, target(LIME)], True, target(BUTTON), target(LIME)),
        ):
            with self.subTest(supports=supports, static_proof=static_proof):
                verified = {(BUTTON, 5023): target(BUTTON)}
                if static_proof:
                    verified[LIME, 5023] = target(LIME)
                n = plan.Neighbourhood(Path(), {}, MAPPING, supports, verified)
                after, _, _ = self.transform(before, verified=verified, neighbours=n)
                after = after or before
                self.assertEqual(expected_button, state_at(after, (0, 0), loc))
                self.assertEqual(expected_support, state_at(after, (0, 0), below))

    def test_current_data_version_does_not_authorize_legacy_wire_layout(self):
        before = saved([section([compound({b'Name': string(LIME)})], modern=False)])
        after, count, counts = self.transform(before)
        self.assertIsNone(after)
        self.assertEqual(0, count)
        self.assertEqual({'unverified_current_chunk_wire_layout': CELLS}, counts[LIME]['5023']['retained'])

    def test_keep_obsidian_sponge_external_incomplete_and_invalid_local_ticks(self):
        defaults = 'minecraft:acacia_stairs'
        loc = (2, 3, 4)
        for state, reason in [(s, plan.RETAIN[s]) for s in (OBSIDIAN, SPONGE, WET)] + [
            (defaults, 'incomplete_or_unrecognized_stair_properties'), (LIME, 'external_chunk_read_only')
        ]:
            with self.subTest(state=state):
                after, count, counts = self.transform(saved([layer((AIR, state), {loc: state})]),
                                                       external=(state == LIME))
                self.assertIsNone(after)
                self.assertEqual(0, count)
                self.assertEqual({reason: 1}, counts[state]['5023']['retained'])
        before = saved([layer((LIME,), {})], extra={b'fluid_ticks': list_tag([tick('minecraft:water', (16, 5, 5))])})
        after, count, counts = self.transform(before)
        self.assertIsNone(after)
        self.assertEqual({ 'untrusted_local_chunk_guards': CELLS }, counts[LIME]['5023']['retained'])


class ApplyFixtureTests(unittest.TestCase):
    def setUp(self):
        fixture = tempfile.TemporaryDirectory(prefix='fabric-hub16-stage-test-', dir=BUILD)
        self.addCleanup(fixture.cleanup)
        self.stage = Path(fixture.name)
        self.world = self.stage / 'world'
        self.hub = self.world / plan.HUB_REGION
        self.hub.mkdir(parents=True)
        self.mark = self.world / plan.MARKER
        self.mark.write_bytes(plan.MARKER_CONTENT)
        self.lock = self.world / 'session.lock'
        self.lock.touch()
        self.proof_path = self.build_file('proof')
        self.plan_path = self.build_file('plan')
        self.report = self.build_file('apply')
        self.map = self.stage / 'map.json'
        self.map.write_text(json.dumps({'sources': MAPPING}), encoding='utf-8')
        self.map_sha = plan.file_sha256(self.map)
        self.mods = self.stage / 'mods'
        self.mods.mkdir()
        self.jar = self.mods / plan.JAR_NAME
        with ZipFile(self.jar, 'w') as jar:
            jar.writestr('fabric.mod.json', json.dumps({'id': 'arcana', 'version': '1.6.0'}))
            jar.write(self.map, plan.MOD_MAP_ENTRY)
        self.jar_sha = plan.file_sha256(self.jar)
        config = patch.object(plan, 'MAP', self.map)
        config.start()
        self.addCleanup(config.stop)
        self.region = self.hub / 'r.0.0.mca'
        self.before = saved([layer((AIR, LIME), {(3, 4, 5): LIME})])
        self.unrelated = saved([layer((STONE,), {})], pos=(1, 0))
        region_file(self.region, [(0, self.before, 2), (1, self.unrelated, 1)])
        self.dimension_other = self.world / 'dimensions/minecraft/overworld/region/r.0.0.mca'
        self.dimension_other.parent.mkdir(parents=True)
        self.dimension_other.write_bytes(b'fixture-not-read-by-hub-tool')
        self.fixture_baseline = self.world_files()
        self.write_proof([receipt(LIME)])

    def build_file(self, purpose):
        path = BUILD / f'{self.stage.name}-{purpose}.json'
        self.addCleanup(path.unlink, missing_ok=True)
        return path

    def write_proof(self, pairs, context_support=None):
        document = {'schema': plan.PROOF_SCHEMA, 'minecraft': '26.3', 'map_sha256': self.map_sha,
                    'jar_sha256': self.jar_sha, 'pairs': pairs}
        if context_support is not None:
            document[plan.CONTEXT_SUPPORT_FIELD] = context_support
        self.proof_path.write_text(json.dumps(document), encoding='utf-8')

    def plan_cli(self):
        return plan.main(['--candidate', str(self.world), '--proof', str(self.proof_path), '--report', str(self.plan_path)])

    def apply_cli(self, sha=None):
        return writer.main(['--candidate', str(self.world), '--proof', str(self.proof_path),
                            '--plan', str(self.plan_path), '--plan-sha256', sha or plan.file_sha256(self.plan_path),
                            '--report', str(self.report)])

    def world_files(self):
        return {p.relative_to(self.world).as_posix(): plan.file_sha256(p) for p in self.world.rglob('*') if p.is_file()}

    def test_formal_apply_changes_only_listed_region_and_preserves_unrelated_chunk(self):
        self.assertEqual(0, self.plan_cli())
        self.assertEqual(self.fixture_baseline, self.world_files())
        self.assertEqual(0, self.apply_cli())
        result = json.loads(self.report.read_bytes())
        self.assertEqual(('committed', plan.DIMENSION, 1, 1),
                         (result['status'], result['dimension'], result['changed_cells'], result['changed_chunks']))
        [entry] = result['changed_regions']
        self.assertTrue(entry['verified'])
        self.assertEqual(plan.relative_region(self.region.name), entry['path'])
        self.assertEqual(self.fixture_baseline[entry['path']], entry['before_sha256'])
        self.assertEqual(plan.file_sha256(self.region), entry['after_sha256'])
        expected = {**self.fixture_baseline, entry['path']: entry['after_sha256']}
        self.assertEqual(expected, self.world_files())
        region = Region(self.region)
        self.assertEqual(self.unrelated, region.chunks[1].payload(self.region))
        self.assertEqual(target(LIME), state_at(region.chunks[0].payload(self.region), (0, 0), (3, 4, 5)))

    def test_mismatch_after_plan_never_commits(self):
        self.assertEqual(0, self.plan_cli())
        with self.region.open('ab') as stream:
            stream.write(bytes(12))
        mismatched_candidate = self.world_files()
        self.assertEqual(1, self.apply_cli())
        self.assertEqual(mismatched_candidate, self.world_files())
        self.assertEqual('blocked', json.loads(self.report.read_bytes())['status'])

    def test_explicit_plan_digest_refuses_altered_plan_before_opening_lock(self):
        self.assertEqual(0, self.plan_cli())
        with patch.object(writer, 'session_lock', side_effect=AssertionError('must not open lock')):
            self.assertEqual(1, self.apply_cli('0' * 64))
        self.assertEqual(self.fixture_baseline, self.world_files())

    def test_exact_marker_historical_and_missing_lock_are_rejected(self):
        self.mark.write_bytes(plan.MARKER_CONTENT.rstrip())
        self.assertEqual(1, self.plan_cli())
        with self.assertRaisesRegex(ValueError, 'explicit offline'):
            plan.check_candidate(plan.HISTORY)
        self.mark.write_bytes(plan.MARKER_CONTENT)
        self.lock.unlink()
        self.assertEqual(0, self.plan_cli())  # Planner never opens or creates it.
        self.assertEqual(1, self.apply_cli())
        self.assertFalse(self.lock.exists())

    def test_transaction_survives_commit_failure_and_candidate_is_non_rerunnable(self):
        self.assertEqual(0, self.plan_cli())
        replace = writer.os.replace

        def fail_one(src, dest):
            if dest == self.region:
                raise OSError('synthetic region replacement failure')
            return replace(src, dest)

        with patch.object(writer.os, 'replace', side_effect=fail_one):
            self.assertEqual(1, self.apply_cli())
        self.assertEqual('failed', json.loads(self.report.read_bytes())['status'])
        self.assertTrue((self.world / plan.TRANSACTION).exists())
        self.assertEqual(self.fixture_baseline[plan.relative_region(self.region.name)], plan.file_sha256(self.region))
        with self.assertRaisesRegex(ValueError, 'unfinished'):
            plan.check_candidate(self.world)

    def test_proof_requires_stair_semantics_and_raw_legacy_receipt(self):
        before = receipt(LIME, 1628)
        after = receipt(LIME, 2578, checks('static') + ['raw_legacy_chunk_roundtrip'])
        stairs = receipt(STAIR, explicit_checks=checks('stairs')[:-1])
        self.write_proof([before, after, stairs, receipt(LIME)])
        gate, metadata = plan.load_proof(self.proof_path, MAPPING, self.map_sha)
        self.assertEqual({(LIME, 2578), (LIME, 5023)}, set(gate))
        self.assertEqual(self.jar_sha, metadata['jar_sha256'])
        self.write_proof([{**receipt(STAIR), 'target': target(STAIR).replace('waterlogged=true', 'waterlogged=false')}])
        with self.assertRaisesRegex(ValueError, 'ID-only'):
            plan.load_proof(self.proof_path, MAPPING, self.map_sha)

    def test_optional_exact_support_is_bound_to_plan_and_is_used_by_apply(self):
        support = 'arcana:hub_restored/gold_block'
        at = (4, 5, 4)
        before = saved([layer((AIR, support, BUTTON), {at: BUTTON, (4, 4, 4): support})])
        region_file(self.region, [(0, before, 2), (1, self.unrelated, 1)])
        self.write_proof([receipt(BUTTON)], [support_receipt(support)])
        self.assertEqual(0, self.plan_cli())
        planned = json.loads(self.plan_path.read_bytes())
        self.assertEqual([support], planned[plan.CONTEXT_SUPPORT_FIELD])
        self.write_proof([receipt(BUTTON)])
        with patch.object(writer, 'session_lock', side_effect=AssertionError('must not open lock')):
            self.assertEqual(1, self.apply_cli())
        self.write_proof([receipt(BUTTON)], [support_receipt(support)])
        self.assertEqual(0, self.apply_cli())
        after = Region(self.region).chunks[0].payload(self.region)
        self.assertEqual(target(BUTTON), state_at(after, (0, 0), at))

    def test_optional_support_rejects_dynamic_unscoped_legacy_or_incomplete_receipts(self):
        state = 'arcana:hub_block/cut_sandstone'
        candidate = support_receipt(state)
        forbidden_states = (AIR, 'minecraft:barrier', 'minecraft:redstone_block',
                            'arcana:hub_restored/redstone_block', 'minecraft:water[level=0]',
                            'arcana:hub_block/damaged_anvil/15793aedbef4fabd',
                            'arcana:hub_furniture/table', 'arcana:hub_block/stone/0000000000000000')
        bad = [[support_receipt(s)] for s in forbidden_states] + [
            [support_receipt(state, data_version=2578)], [candidate, candidate],
            [support_receipt(state, checks=sorted(plan.BASE_CHECKS))],
            [support_receipt(state, checks=candidate['checks'] + ['full_face_support'])],
            {'state': state},
        ]
        for context_support in bad:
            with self.subTest(context_support=context_support):
                self.write_proof([receipt(LIME)], context_support)
                with self.assertRaisesRegex(ValueError, 'context.support'):
                    plan.load_proof(self.proof_path, MAPPING, self.map_sha)

    def test_jar_mismatch_refuses_even_valid_saved_plan(self):
        self.assertEqual(0, self.plan_cli())
        with self.jar.open('ab') as stream:
            stream.write(b'invalidated')
        self.assertEqual(1, self.apply_cli())
        self.assertEqual(self.fixture_baseline, self.world_files())

    def test_existing_target_index_used_without_duplicate_palette_entries(self):
        old = self.before
        before = saved([layer((AIR, LIME, target(LIME)), {(3, 4, 5): LIME, (3, 4, 6): target(LIME)})])
        region_file(self.region, [(0, before, 2), (1, self.unrelated, 1)])
        self.assertNotEqual(old, before)
        self.assertEqual(0, self.plan_cli())
        self.assertEqual(0, self.apply_cli())
        after = Region(self.region).chunks[0].payload(self.region)
        self.assertEqual((AIR, LIME, target(LIME)), plan.decode_chunk(after, (0, 0)).sections[0].states)
        self.assertEqual(target(LIME), state_at(after, (0, 0), (3, 4, 5)))
        self.assertEqual(target(LIME), state_at(after, (0, 0), (3, 4, 6)))

    def test_button_support_and_context_can_cross_region_boundary(self):
        west = self.hub / 'r.-1.0.mca'
        at = (0, 5, 4)
        wall = 'minecraft:jungle_button[face=wall,facing=east,powered=false]'
        east_chunk = saved([layer((AIR, wall), {at: wall})])
        west_chunk = saved([layer((AIR, STONE), {(-1, 5, 4): STONE})], pos=(-1, 0))
        region_file(self.region, [(0, east_chunk, 2), (1, self.unrelated, 1)])
        region_file(west, [(31, west_chunk, 2)])
        before = self.world_files()
        self.write_proof([receipt(wall)])
        self.assertEqual(0, self.plan_cli())
        self.assertEqual(0, self.apply_cli())
        after = Region(self.region).chunks[0].payload(self.region)
        self.assertEqual(target(wall), state_at(after, (0, 0), at))
        self.assertEqual(before[plan.relative_region(west.name)], plan.file_sha256(west))

    def test_gzip_external_chunk_is_readable_but_unaffected(self):
        external = self.hub / 'r.1.0.mca'
        region_file(external, [(0, b'', 129)])
        sidecar = self.hub / 'c.32.0.mcc'
        sidecar.write_bytes(gzip.compress(saved([layer((LIME,), {})], pos=(32, 0)), mtime=0))
        baseline = self.world_files()
        self.assertEqual(0, self.plan_cli())
        result = json.loads(self.plan_path.read_bytes())
        self.assertEqual(CELLS, result['tracked'][LIME]['5023']['retained']['external_chunk_read_only'])
        self.assertEqual(0, self.apply_cli())
        for path in (external, sidecar):
            self.assertEqual(baseline[plan.relative_region(path.name)], plan.file_sha256(path))


if __name__ == '__main__':
    unittest.main()
