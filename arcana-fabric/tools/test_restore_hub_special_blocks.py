"""Exclusive synthetic fixtures for the Arcana restored hub writer (no real save)."""

from contextlib import redirect_stderr, redirect_stdout
import gzip
import io
import json
import os
from pathlib import Path
import struct
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import restore_hub_special_blocks as restore
from migration_codec import HEADER, SECTOR, Nbt, Region, Tag, compound, encode_nbt, number, string
from scan_hub_physical import palette_entry, section_data

GOLD = 'minecraft:gold_block'
OAK = 'minecraft:oak_trapdoor'
IRON = 'minecraft:iron_block'
RED = 'minecraft:redstone_block'
AIR = 'minecraft:air'
STONE = 'minecraft:stone'
RULES = {name: restore.PREFIX + name.split(':', 1)[1] for name in (GOLD, OAK, IRON, RED)}
DOOR = OAK + '[facing=east,half=top,open=true,powered=true,waterlogged=true]'
DOOR_TARGET = DOOR.replace(OAK, RULES[OAK])


def tags(values, kind=10):
    return Tag(9, (kind, values))


def item(state, form):
    name, sep, properties = state.partition('[')
    if form == 'nested_string':
        return string(state)
    if form == 'nested_wrapper':
        return compound({b'': string(state)})
    key, props_key = (b'id', b'properties') if form == 'nested_id_compound' else (b'Name', b'Properties')
    fields = {key: string(name)}
    if sep:
        fields[props_key] = compound({key.encode(): string(value) for key, value in (
            prop.split('=') for prop in properties[:-1].split(','))})
    return compound(fields)


def fixture_packing(indices, palette_size, padded, pad_bits=False):
    # Independent whole-bignum/group reference encoder, including straddling indices.
    w = max(4, (palette_size - 1).bit_length())
    if padded:
        size = 64 // w
        return b''.join(
            (sum(v << (w * i) for i, v in enumerate(indices[start:start + size])) |
             (1 << 63 if pad_bits and size * w < 64 else 0)).to_bytes(8, 'big')
            for start in range(0, len(indices), size))
    total = sum(v << (i * w) for i, v in enumerate(indices))
    words = total.to_bytes(w * len(indices) // 8, 'little')
    return b''.join(words[i:i + 8][::-1] for i in range(0, len(words), 8))


def sect(sy, states, form, version, indices=None, pad_bits=False):
    nested = form != 'flat_compound'
    metadata = {b'Y': number(sy, 1), b'BlockLight': Tag(7, b'\x00\xfe'), b'SkyLight': Tag(7, b'\xff\x01')}
    palette = [item(value, form) for value in states]
    stored = {b'palette' if nested else b'Palette': tags(palette, palette[0].kind)}
    if indices is not None:
        stored[b'data' if nested else b'BlockStates'] = Tag(
            12, fixture_packing(indices, len(states), version >= 2529 or nested, pad_bits))
    if nested:
        metadata[b'block_states'] = compound(stored)
    else:
        metadata.update(stored)
    return compound(metadata)


def make_chunk(version, position, sections, extra=None):
    fields = {b'xPos': number(position[0]), b'zPos': number(position[1]), b'Status': string('full'),
              b'sections' if version == restore.CURRENT else b'Sections': tags(sections),
              b'Heightmaps': compound({b'MOTION_BLOCKING': Tag(12, b'\x00' * 8)}),
              b'Entities': tags([compound({b'id': string('minecraft:bat'), b'test': string('蛉')})])}
    fields.update(extra or {})
    outer = {b'DataVersion': number(version)}
    if version == restore.CURRENT:
        outer.update(fields)
    else:
        outer[b'Level'] = compound(fields)
    return encode_nbt((b'Arcana fixture', compound(outer)))


def tick(block, x, y, z):
    fields = {b'x': number(x), b'y': number(y), b'z': number(z), b't': number(21), b'p': number(3)}
    if block is not None:
        fields[b'i'] = string(block)
    return compound(fields)


def finished(payload, version):
    root = Nbt(payload).root()
    return root[1].data if version == restore.CURRENT else root[1].data[b'Level'].data


def checked(version, form, source, target, ok=True):
    return {'data_version': version, 'form': form, 'source': source, 'target': target, 'ok': ok}


def engine(*rows):
    return {(r['data_version'], r['form'], r['source'], r['target']): r['ok'] for r in rows}


def plan(payload, position, scope, proof, **kwargs):
    counts = restore.Accounting()
    result = restore.chunk_plan(payload, position, scope, RULES, proof, counts, **kwargs)
    return result, counts


def state_ids(tag, version):
    _, entries, packed, padded = section_data(tag, version)
    return [entries[i] for i in restore.unpack_indices(len(entries), packed, padded)]


def region_bytes(chunks):
    out = bytearray(HEADER)
    for slot, payload in sorted(chunks.items()):
        start = len(out) // SECTOR
        chunk = struct.pack('>IB', len(payload) + 1, 3) + payload
        chunk += b'\xf9' * (-len(chunk) % SECTOR)
        struct.pack_into('>I', out, slot * 4, (start << 8) | (len(chunk) // SECTOR))
        struct.pack_into('>I', out, SECTOR + 4 * slot, 1734567890 + slot)
        out.extend(chunk)
    return bytes(out)


class ChunkTests(unittest.TestCase):
    def test_all_real_versions_resize_and_change_only_coordinate(self):
        for version in sorted(restore.VERSIONS):
            with self.subTest(version=version):
                form = 'nested_string' if version == restore.CURRENT else 'flat_compound'
                states = [GOLD] + [f'minecraft:fixture_{i}' for i in range(1, 16)]
                indices = [i % 16 for i in range(4096)]
                indices[12] = 0  # 5-bit contiguous cell straddles longs at index 12.
                before_section = sect(2, states, form, version, indices)
                payload = make_chunk(version, (-2, -1), [before_section])
                result, count = plan(payload, (-2, -1), {2: {12: GOLD, 13: GOLD}},
                                     engine(checked(version, form, GOLD, RULES[GOLD])))
                self.assertEqual(count.cells, {'replaced': 1, 'source_id_mismatch': 1})
                old, new = finished(payload, version), finished(result, version)
                key = b'sections' if version == restore.CURRENT else b'Sections'
                actual_section = new.pop(key).data[1][0]
                old.pop(key)
                self.assertEqual(old, new)
                cell_states = [states[i] for i in indices]
                cell_states[12] = RULES[GOLD]
                self.assertEqual(state_ids(actual_section, version), cell_states)
                expected_indices = indices.copy()
                expected_indices[12] = 16
                self.assertEqual(section_data(actual_section, version)[2],
                                 fixture_packing(expected_indices, 17, version >= 2529))
                self.assertEqual(actual_section.data[b'SkyLight'], before_section.data[b'SkyLight'])

    def test_latest_door_props_and_nbt_form_are_retained(self):
        old_props = '[powered=true,open=true,half=top,waterlogged=true,facing=east]'
        for form in ('nested_string', 'nested_wrapper', 'nested_compound', 'nested_id_compound', 'flat_compound'):
            with self.subTest(form=form):
                version = 2578 if form == 'flat_compound' else restore.CURRENT
                section = sect(-2, [OAK + old_props], form, version)
                payload = make_chunk(version, (0, 0), [section])
                result, count = plan(payload, (0, 0), {-2: {7: OAK}}, engine(checked(version, form, DOOR, DOOR_TARGET)))
                self.assertEqual(count.cells, {'replaced': 1})
                tag = finished(result, version)[b'Sections' if version == 2578 else b'sections'].data[1][0]
                storage = tag.data[b'block_states'].data if form.startswith('nested') else tag.data
                entry = storage[b'palette' if form.startswith('nested') else b'Palette'].data[1][1]
                self.assertEqual(entry, item(RULES[OAK] + old_props, form))
                self.assertEqual(palette_entry(entry), DOOR_TARGET)
                self.assertEqual(state_ids(tag, version)[6:9], [DOOR, DOOR_TARGET, DOOR])

    def test_bare_and_explicit_proof_do_not_cross_gate(self):
        v, form = restore.CURRENT, 'nested_wrapper'
        chunk = make_chunk(v, (0, 0), [sect(0, [OAK], form, v)])
        cases = [(engine(checked(v, form, DOOR, DOOR_TARGET)), 'missing_engine_proof'),
                 (engine(checked(v, 'nested_string', OAK, RULES[OAK])), 'missing_engine_proof'),
                 (engine(checked(v, form, OAK, RULES[OAK], False)), 'engine_rejected_state')]
        for proof, reason in cases:
            result, count = plan(chunk, (0, 0), {0: {0: OAK}}, proof)
            self.assertIsNone(result)
            self.assertEqual(count.cells, {reason: 1})
        result, count = plan(chunk, (0, 0), {0: dict.fromkeys(range(4096), OAK)},
                             engine(checked(v, form, OAK, RULES[OAK])))
        out = finished(result, v)[b'sections'].data[1][0]
        self.assertEqual(section_data(out, v)[1:3], ((RULES[OAK],), None))

    def test_same_width_preserves_padding_and_existing_target_remains_distinct(self):
        v, form = restore.CURRENT, 'nested_string'
        states = [DOOR, RULES[OAK]] + [f'minecraft:fixture_{i}' for i in range(2, 17)]
        indices = [i % 17 for i in range(4096)]
        payload = make_chunk(v, (0, 0), [sect(0, states, form, v, indices, pad_bits=True)])
        result, count = plan(payload, (0, 0), {0: {0: OAK, 1: OAK}}, engine(checked(v, form, DOOR, DOOR_TARGET)))
        self.assertEqual(count.cells, {'replaced': 1, 'already_target': 1})
        indices[0] = 17
        section = finished(result, v)[b'sections'].data[1][0]
        self.assertEqual(section_data(section, v)[2], fixture_packing(indices, 18, True, pad_bits=True))

    def test_duplicate_target_semantics_and_ambiguous_coordinate_skip(self):
        v, form = restore.CURRENT, 'nested_string'
        explicit_default = OAK + '[facing=north,half=bottom,open=false,powered=false,waterlogged=false]'
        with_duplicates = sect(0, [explicit_default, RULES[OAK], GOLD], form, v, [0, 1, 2] + [0] * 4093)
        payload = make_chunk(v, (0, 0), [with_duplicates])
        result, count = plan(payload, (0, 0), {0: {0: OAK, 1: OAK, 2: None}},
                             engine(checked(v, form, explicit_default, explicit_default.replace(OAK, RULES[OAK]))))
        self.assertIsNone(result)
        self.assertEqual(count.cells, {'existing_target_palette_duplicate': 1, 'already_target': 1,
                                       'ambiguous_residual_coordinate': 1})
        multiple_source = sect(0, [GOLD, GOLD], form, v, [0, 1] + [0] * 4094)
        payload = make_chunk(v, (0, 0), [multiple_source])
        result, count = plan(payload, (0, 0), {0: {0: GOLD, 1: GOLD}}, engine(checked(v, form, GOLD, RULES[GOLD])))
        self.assertIsNone(result)
        self.assertEqual(count.cells, {'would_create_target_palette_duplicate': 2})

    def test_ticks_only_touch_exact_unique_matches_and_never_fluids_or_tiles(self):
        for v in (1628, restore.CURRENT):
            with self.subTest(version=v):
                legacy = v != restore.CURRENT
                form = 'flat_compound' if legacy else 'nested_wrapper'
                block_key = b'TileTicks' if legacy else b'block_ticks'
                fluid_key = b'LiquidTicks' if legacy else b'fluid_ticks'
                entity_key = b'TileEntities' if legacy else b'block_entities'
                bad_coord = tick(GOLD, -25, 0, -47)
                del bad_coord.data[b'y']
                ticklist = [tick(GOLD, -32, 0, -48), tick(GOLD, -31, 0, -48),
                            tick(RULES[GOLD], -31, 0, -48), tick(GOLD, -30, 0, -48),
                            tick(GOLD, -30, 0, -48), tick(OAK, -29, 0, -48),
                            tick(GOLD, -28, 0, -48), tick(GOLD, -27, 0, -48),
                            tick(None, -26, 0, -48), bad_coord, tick(GOLD, -16, 0, -48),
                            tick(STONE, -24, 0, -48)]
                entities = tags([tick('minecraft:dummy', -28, 0, -48)])
                fluids = tags([tick(GOLD, -32, 0, -48), tick('minecraft:water', -31, 0, -48)])
                extra = {block_key: tags(ticklist), fluid_key: fluids, entity_key: entities}
                if legacy:
                    extra[b'ToBeTicked'] = tags([tags([number(0, 2)], 2)], 9)
                    extra[b'LiquidsToBeTicked'] = tags([tags([number(0, 2)], 2)], 9)
                payload = make_chunk(v, (-2, -3), [sect(0, [GOLD], form, v)], extra)
                result, count = plan(payload, (-2, -3), {0: dict.fromkeys(range(5), GOLD)},
                                     engine(checked(v, form, GOLD, RULES[GOLD])))
                fields = finished(result, v)
                expected = list(ticklist)
                expected[0] = tick(RULES[GOLD], -32, 0, -48)
                self.assertEqual(fields[block_key], tags(expected))
                self.assertEqual(fields[fluid_key], fluids)
                self.assertEqual(fields[entity_key], entities)
                if legacy:
                    self.assertEqual(fields[b'ToBeTicked'], extra[b'ToBeTicked'])
                    self.assertEqual(fields[b'LiquidsToBeTicked'], extra[b'LiquidsToBeTicked'])
                    self.assertEqual(count.ticks.pop('position_only_legacy_queue'), 1)
                self.assertEqual(count.cells, {'replaced': 4, 'protected_block_entity': 1})
                self.assertEqual(count.ticks, {'rewritten': 1, 'existing_target_duplicate': 1, 'already_target': 1,
                                               'would_create_target_duplicate': 2, 'id_mismatch': 1,
                                               'not_replaced_coordinate': 2, 'unknown_id': 1,
                                               'unverifiable_coordinate': 1, 'cross_chunk': 1, 'unmapped_id': 1})

    def test_exact_vanilla_golem_protection_and_ordinary_iron(self):
        v, form = restore.CURRENT, 'nested_string'
        states = [AIR, IRON, 'minecraft:carved_pumpkin']
        below, above = [0] * 4096, [0] * 4096
        local = lambda x, y, z: ((y & 15) << 8) | (z << 4) | x
        body = [local(x, 16, 8) for x in (6, 7, 8)]
        stem = local(7, 15, 8)
        plain = local(12, 20, 8)
        for p in body + [plain]:
            above[p] = 1
        below[stem] = 1
        above[local(7, 17, 8)] = 2
        # Edge stem and center+arm+head are locally plausible; far arm is outside the chunk.
        edge = [local(0, 19, 3), local(0, 20, 3), local(1, 20, 3)]
        for p in edge:
            above[p] = 1
        above[local(0, 21, 3)] = 2
        payload = make_chunk(v, (0, 0), [sect(0, states, form, v, below), sect(1, states, form, v, above)])
        result, count = plan(payload, (0, 0), {0: {stem: IRON}, 1: dict.fromkeys(body + edge + [plain], IRON)},
                             engine(checked(v, form, IRON, RULES[IRON])))
        self.assertEqual(count.cells, {'replaced': 1, 'protected_iron_golem_pattern': 4,
                                       'unverifiable_iron_golem_pattern': 3})
        out = finished(result, v)[b'sections'].data[1]
        self.assertEqual(state_ids(out[0], v)[stem], IRON)
        self.assertEqual(state_ids(out[1], v)[plain], RULES[IRON])

    def test_chunk_coords_external_version_and_unpacked_corruption(self):
        sections = {0: {0: GOLD}}
        payload = make_chunk(1628, (0, 0), [sect(0, [GOLD], 'flat_compound', 1628)])
        for position, kwargs, reason in [((1, 0), {}, 'unverifiable_chunk_coordinates'),
                                          ((0, 0), {'external': True}, 'external_chunk'),
                                          ((0, 0), {'current_only': True}, 'legacy_excluded')]:
            result, count = plan(payload, position, sections, {}, **kwargs)
            self.assertIsNone(result)
            self.assertEqual(count.cells, {reason: 1})
        bad = sect(0, [AIR, GOLD], 'flat_compound', 1628, [0] * 4095 + [3])
        with self.assertRaisesRegex(ValueError, 'outside palette'):
            plan(make_chunk(1628, (0, 0), [bad]), (0, 0), sections, {})


class CliTests(unittest.TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        self.world = self.root / 'world'
        self.directory = self.world / restore.HUB_REGION
        self.directory.mkdir(parents=True)
        self.marker = self.world / restore.MARKER
        self.marker.write_bytes(restore.MARKER_CONTENT + b'\r\n')
        self.lock = self.world / 'session.lock'
        self.lock.write_bytes(b'\xe2\x98\x83')
        (self.world / 'level.dat').write_bytes(b'fixture level.dat')
        self.region = self.directory / 'r.0.0.mca'
        self.side = self.directory / 'r.9.9.mca'
        self.side.write_bytes(b'deliberately invalid unrelated region')
        self.surface = self.world / 'region' / 'r.0.0.mca'
        self.surface.parent.mkdir()
        self.surface.write_bytes(b'overworld')
        self.map = self.root / 'map.json'
        self.map.write_text(json.dumps({'sources': RULES}), encoding='utf-8')
        self.residual = self.root / 'residual.tsv.gz'
        self.proof = self.root / 'proof.json'
        self.payload = make_chunk(restore.CURRENT, (0, 0), [sect(0, [GOLD], 'nested_string', restore.CURRENT)])
        self.region.write_bytes(region_bytes({0: self.payload, 1: b'untouched chunk bytes'}))
        self.put_scope(f'0\t0\t0\t{GOLD}\told\t0:1,7:2\n')
        self.put_proof(checked(5023, 'nested_string', GOLD, RULES[GOLD]))

    def put_scope(self, body):
        with gzip.open(self.residual, 'wt', encoding='utf-8') as stream:
            stream.write(restore.HEADER + '\n' + body)

    def put_proof(self, *rows, **extra):
        proof = {'schema': restore.PROOF_SCHEMA, 'current_data_version': restore.CURRENT, 'checks': rows, **extra}
        self.proof.write_text(json.dumps(proof), encoding='utf-8')

    def cli(self, mode, *args, proof=True, world=None):
        command = [mode, '--world', str(world or self.world), '--map', str(self.map), '--residual', str(self.residual)]
        if proof and mode != '--audit':
            command += ['--proof', str(self.proof)]
        stdout, stderr = io.StringIO(), io.StringIO()
        with patch.object(restore, 'WORLD', self.world), redirect_stdout(stdout), redirect_stderr(stderr):
            status = restore.main(command + list(args))
        return status, json.loads(stdout.getvalue()) if stdout.getvalue() else None, stderr.getvalue()

    def test_dry_apply_audit_idempotence_and_reuse_new_snapshot(self):
        old = self.region.read_bytes()
        first = Region(self.region)
        no_proof = self.cli('--dry-run', proof=False)[1]
        self.assertEqual(no_proof['cell_outcomes'], {'missing_engine_proof': 3})
        self.assertFalse(no_proof['ready_to_apply'])
        self.assertIsNone(no_proof['engine_checks'][0]['ok'])
        rc, dry, err = self.cli('--dry-run')
        self.assertEqual((rc, err), (0, ''))
        self.assertTrue(dry['ready_to_apply'])
        self.assertEqual(self.region.read_bytes(), old)
        self.assertEqual(self.lock.read_bytes(), b'\xe2\x98\x83')
        ledger = self.root / 'ledger.json'
        ledger.write_text(json.dumps(dry), encoding='utf-8')
        self.assertEqual(self.cli('--audit', '--ledger', str(ledger))[0], 1)
        rc, result, err = self.cli('--apply')
        self.assertEqual((rc, err), (0, ''))
        self.assertEqual(result['cell_outcomes'], {'replaced': 3})
        self.assertEqual(result['regions'], dry['regions'])
        self.assertEqual(set(result['regions']), {self.region.name})
        self.assertEqual(self.cli('--audit', '--ledger', str(ledger))[0], 0)
        current = Region(self.region)
        self.assertEqual(current.chunks[1].sectors, first.chunks[1].sectors)
        self.assertEqual(self.side.read_bytes(), b'deliberately invalid unrelated region')
        self.assertEqual(self.surface.read_bytes(), b'overworld')
        self.assertEqual(self.cli('--apply')[1]['cell_outcomes'], {'already_target': 3})
        self.assertFalse((self.directory / restore.JOURNAL).exists())
        self.region.write_bytes(old)  # A new complete snapshot at the same candidate path.
        self.assertEqual(self.cli('--apply')[1]['cell_outcomes'], {'replaced': 3})

    def test_bad_scoped_region_and_missing_proof_abort_without_any_region_write(self):
        self.side.rename(self.directory / 'r.1.0.mca')
        self.put_scope(f'0\t0\t0\t{GOLD}\told\t0:2\n32\t0\t0\t{GOLD}\told\t0:1\n')
        before = self.region.read_bytes()
        rc, result, err = self.cli('--apply')
        self.assertEqual((rc, result), (1, None))
        self.assertIn('truncated Anvil header', err)
        self.assertEqual(self.region.read_bytes(), before)
        self.assertFalse(list(self.directory.glob('.arcana-*')))
        self.put_scope(f'0\t0\t0\t{GOLD}\told\t0:2\n')
        self.put_proof()
        rc, result, err = self.cli('--apply')
        self.assertEqual((rc, result), (1, None))
        self.assertIn('unproven prospective writes', err)
        self.assertEqual(self.region.read_bytes(), before)

    def test_redstone_requires_opt_in_and_live_proof(self):
        payload = make_chunk(5023, (0, 0), [sect(0, [GOLD, RED], 'nested_string', 5023, [0, 1] + [0] * 4094)])
        self.region.write_bytes(region_bytes({0: payload}))
        self.put_scope(f'0\t0\t0\t{GOLD}\told\t0:1\n0\t0\t0\t{RED}\told\t1:1\n')
        entries = [checked(5023, 'nested_string', b, RULES[b]) for b in (GOLD, RED)]
        self.put_proof(*entries)
        self.assertEqual(self.cli('--dry-run')[1]['scope_cells'], 1)
        self.assertFalse(self.cli('--dry-run', '--include-redstone')[1]['ready_to_apply'])
        self.assertIn('explicit live signal', self.cli('--apply', '--include-redstone')[2])
        self.put_proof(*entries, redstone_signal_verified=True, jar_sha256='a' * 64)
        result = self.cli('--apply', '--include-redstone')[1]
        self.assertEqual(result['cell_outcomes'], {'replaced': 2})
        self.assertEqual(result['proof_provenance']['jar_sha256'], 'a' * 64)

    def test_current_only_preserves_unproven_legacy_chunk(self):
        legacy = make_chunk(2578, (1, 0), [sect(0, [GOLD], 'flat_compound', 2578)])
        self.region.write_bytes(region_bytes({0: self.payload, 1: legacy}))
        self.put_scope(f'0\t0\t0\t{GOLD}\told\t0:1\n1\t0\t0\t{GOLD}\told\t0:1\n')
        self.assertIn('unproven prospective writes', self.cli('--apply')[2])
        result = self.cli('--apply', '--current-only')[1]
        self.assertEqual(result['cell_outcomes'], {'replaced': 1, 'legacy_excluded': 1})
        self.assertEqual(Region(self.region).chunks[1].payload(self.region), legacy)

    def test_wrong_path_marker_lock_and_abandoned_transaction(self):
        self.assertIn('exact canonical candidate', self.cli('--dry-run', world=self.root)[2])
        self.marker.write_bytes(b'arcana-hub-native-blocks-v1')
        self.assertIn('incorrect restored candidate marker', self.cli('--dry-run')[2])
        self.marker.write_bytes(restore.MARKER_CONTENT)
        self.lock.unlink()
        self.assertIn('existing independent session.lock', self.cli('--dry-run')[2])
        self.assertFalse(self.lock.exists())
        self.lock.write_bytes(b'')
        (self.directory / restore.JOURNAL).write_text('partial apply', encoding='ascii')
        self.assertIn('unfinished restored migration', self.cli('--dry-run')[2])

    def test_hardlinked_candidate_region_is_never_read_or_replaced(self):
        link = self.root / 'other-file.mca'
        try:
            os.link(self.region, link)
        except OSError as error:
            self.skipTest(f'hardlinks unavailable: {error}')
        self.assertIn('not an independent canonical file', self.cli('--apply')[2])
        self.assertTrue(os.path.samefile(self.region, link))

    def test_scope_filters_rows_reports_duplicate_missing_and_keeps_expected_latest(self):
        self.put_scope(f'0\t0\t0\t{GOLD}\told\t0:3\n0\t0\t0\t{GOLD}\tother\t1:1\n'
                       f'0\t0\t0\t{RED}\tdefault-off\t9:1\n0\t0\t1\t{GOLD}\told\t0:1\n'
                       f'2\t0\t0\t{GOLD}\told\t0:1\n32\t0\t0\t{GOLD}\told\t0:1\n')
        result = self.cli('--dry-run')[1]
        self.assertEqual(result['scope_cells'], 6)
        self.assertEqual(result['duplicate_residual_claims'], 1)
        self.assertEqual(result['cell_outcomes'], {'replaced': 2, 'ambiguous_residual_coordinate': 1,
                                                   'missing_section': 1, 'missing_chunk': 1, 'missing_region': 1})
        self.put_scope(f'0\t0\t0\t{GOLD}\told\t4095:2\n')
        self.assertIn('invalid plan run', self.cli('--dry-run')[2])


if __name__ == '__main__':
    unittest.main()
