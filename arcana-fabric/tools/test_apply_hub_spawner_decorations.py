"""Synthetic-only tests: no approved world/JAR, Minecraft, Gradle or shutdown paths."""

import argparse
import base64
from copy import deepcopy
import gzip
import json
import os
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
import apply_hub_spawner_decorations as app
from audit_hub_unused_spawners import typed, unchanged_prestate, root_bytes
from migration_codec import Nbt, Region, SECTOR, Tag, compound, encode_nbt, number, string
from test_audit_hub_unused_spawners import ITEMS, POS, block_entity, evidence_rows, expected_rows, listing

POS2 = (513, 47, 1)
PROFILE = 'a'*64
ART_DEFINITION = 'assets/arcana/items/fixture.json'
ART_MESH = 'assets/arcana/models/fixture.json'
ART_BYTES = b'{"fixture":true}\n'
TARGET = app.TARGET


def synth_root(pos, size, compound_palette, duplicate=False, tick=False):
    cx, cz = pos[0]//16, pos[2]//16
    base_palette = ['minecraft:air'] + [f'minecraft:fixture_{i}' for i in range(1, size-1)] + ['minecraft:spawner']
    tag_type = 10 if compound_palette else 8
    tags = [compound({b'': string(v)}) if compound_palette else string(v) for v in base_palette]
    width = max(4, (size-1).bit_length())
    per = 64//width
    # All high pad bits set: a same-width edit must preserve these too.
    pad_word = (0xF << 60) if width == 5 else 0
    words = [pad_word] * ((4096+per-1)//per)
    cell = app.local_index(pos)
    # Another cell shares the same source palette entry; only the selected index can change.
    neighbor = cell-1 if cell > 0 else cell+1
    packed = app.pack_indices(width, words, ((cell, size-1), (neighbor, size-1), (4, 1)))
    storage = compound({b'palette': listing(tag_type, *tags), b'data': packed, b'fixture_opaque': number(17, 2)})
    section = compound({b'Y': number(pos[1]//16, 1), b'block_states': storage, b'biomes': compound({b'x': number(13, 1)})})
    be = block_entity(pos)
    independent = compound({b'id': string('minecraft:sign'), b'x': number(cx*16+8), b'y': number(40),
                            b'z': number(cz*16+8), b'opaque': Tag(7, b'unchanged')})
    extras = [deepcopy(be)] if duplicate else []
    if duplicate:
        extras[0].data[b'id'] = string('minecraft:chest')
        extras[0].data[b'x'] = number(pos[0], 2)
    ticks = [compound({b'x': number(pos[0]), b'y': number(pos[1]), b'z': number(pos[2]), b'i': string('minecraft:spawner')})] if tick else []
    root = compound({b'xPos': number(cx), b'zPos': number(cz), b'DataVersion': number(5023), b'block_ticks': listing(10, *ticks),
                     b'block_entities': listing(10, independent, be, *extras), b'sections': listing(10, section),
                     b'Heightmaps': compound({b'typed': Tag(12, b'\x00'*8)}), b'Unknown': number(12345, 4)})
    return root, tags[-1], be, cell, neighbor


def region_file(world, pos, root):
    cx, cz = pos[0]//16, pos[2]//16
    rel = f'{app.HUB_PATH}/region/r.{cx//32}.{cz//32}.mca'
    file = world / rel
    file.parent.mkdir(parents=True, exist_ok=True)
    slot = cx%32 + cz%32*32
    extra_slot = (slot+1) % 1024
    raw = encode_nbt((b'', root))
    compressed = zlib.compress(raw)
    header = bytearray(8192)
    struct.pack_into('>I', header, 4*slot, (3<<8) | 1)
    struct.pack_into('>I', header, 4*extra_slot, (2<<8) | 1)
    struct.pack_into('>I', header, 4096+slot*4, 12345)
    record = struct.pack('>IB', len(compressed)+1, 2) + compressed
    assert len(record)<SECTOR
    untouched = struct.pack('>IB', 3, 3) + b'ab' + b'\x12'*(SECTOR-7)
    file.write_bytes(header + untouched + record + b'\x98'*(SECTOR-len(record)))
    return rel, slot, raw


def raw64(tag):
    return base64.b64encode(encode_nbt((b'', tag))).decode('ascii')


def pass_checks(keys):
    return dict.fromkeys(keys, True)


class Stage:
    def __init__(self, root, duplicate=False, tick=False):
        self.root = root
        self.stage = root/'fabric-hub17-stage-fixture'
        self.world = self.stage/'world'
        self.world.mkdir(parents=True)
        (self.world/app.MARKER).write_bytes(app.MARKER_BYTES)
        (self.world/'session.lock').write_bytes(b'\x00\x00\x00')
        lvl = compound({b'Data': compound({b'DataPacks': compound({b'Enabled': listing(8, string('vanilla'), string('arcana'))})})})
        (self.world/'level.dat').write_bytes(gzip.compress(encode_nbt((b'', lvl))))
        meta = self.world/'datapacks/disabled_pack/pack.mcmeta'
        meta.parent.mkdir(parents=True)
        meta.write_bytes(ART_BYTES)
        self.entfile = self.world/f'{app.HUB_PATH}/entities/r.0.0.mca'
        self.entfile.parent.mkdir(parents=True)
        self.entfile.write_bytes(b'')
        self.poi = self.world/f'{app.HUB_PATH}/poi/r.0.0.mca'
        self.poi.parent.mkdir(parents=True)
        self.poi.write_bytes(b'opaque preserved POI')
        self.build = root/'arcana-fabric/build'
        self.build.mkdir(parents=True)
        self.proofs = self.build/'fixture-proof'
        self.proofs.mkdir()
        self.report = self.build/'spawner-applied.json'
        self.jar = self.stage/'mods/arcana-1.7.0.jar'
        self.jar.parent.mkdir()
        mapping = app.stable({'items': ITEMS})
        with ZipFile(self.jar, 'x') as package:
            package.writestr('fabric.mod.json', app.stable({'id': 'arcana', 'version': '1.7.0', 'depends': {'minecraft': '26.3'}}))
            package.writestr(app.ITEM_MAP, mapping)
            package.writestr(app.BLOCKSTATE, app.stable({'variants': {'': {'model': TARGET}}}))
            package.writestr(app.MODEL, app.stable({'elements': []}))
            package.writestr(ART_DEFINITION, ART_BYTES)
            package.writestr(ART_MESH, ART_BYTES)
            for name in app.RUNTIME_CLASSES:
                package.writestr(name, b'\xca\xfe\xba\xbe' + b'\x00'*20)  # fixture magic, never Java executed
        self.audit = {'schema': 'arcana-hub-unused-spawners-audit-v1', 'hub_inventory_complete': True, 'scan_errors': [],
            'counts': {'occupied_spawner_cells': 2, 'spawner_block_entities': 2, 'verified_slots': 4, 'proven_redundant': 0},
            'inputs': {'native_item_map_sha256': app.sha(mapping)}, 'inventory': [], 'replacement_profiles': {},
            'region_input_manifest': [{'path': self.entfile.relative_to(self.world).as_posix(), 'sha256': app.sha(b'')}],
            'known_uses_and_commands': {'commands': [{'id': 1, 'command': 'function hp:fixture', 'flags': ['fixture']}],
                'unresolved_function_references': {'hp:fixture': 1}, 'enabled_datapacks': ['vanilla','arcana'],
                'files': {'datapacks': [meta.relative_to(self.world).as_posix()]},
                'inspected_script_files': [{'path': meta.relative_to(self.world).as_posix(), 'sha256': app.sha(ART_BYTES)}],
                'typed_saved_data_and_world_metadata': {}}}
        self.plan = {'schema': 'arcana-hub-spawner-read-only-replacement-proposal-v1', 'apply_supported': False,
                     'world_writes': 0, 'replacement_authorized': 0, 'deletions_authorized': 0,
                     'coordinate_proposals': [], 'profiles': {PROFILE: {}}}
        self.layout = {}
        for pos, size, wrapper in ((POS, 16, True), (POS2, 17, False)):
            root_tag, state, be, cell, neighbor = synth_root(pos, size, wrapper, duplicate=duplicate and pos == POS, tick=tick and pos == POS)
            rel, slot, raw = region_file(self.world, pos, root_tag)
            path = self.world / rel
            self.layout[pos] = (path, slot, raw, cell, neighbor)
            old_sha = app.sha(path.read_bytes())
            self.audit['region_input_manifest'].append({'path': rel, 'sha256': old_sha})
            expected = evidence_rows(expected_rows(pos))[pos]
            chunk = [pos[0]//16, pos[2]//16]
            prestate = unchanged_prestate(pos, state, [be])
            self.audit['inventory'].append({'xyz': list(pos), 'classification': 'verified_visual_keep', 'block_entity_ids': ['minecraft:mob_spawner'],
                'chunk': chunk, 'region': rel, 'profile': PROFILE, 'prestate_sha256': prestate, 'command_signals': [], 'expected_slots': expected})
            stack = be.data[b'SpawnData'].data[b'entity'].data[b'equipment'].data[b'mainhand']
            converted = app.target_block_entity(be, stack)
            nbt = encode_nbt((b'', converted))
            self.plan['coordinate_proposals'].append({'xyz': list(pos), 'dimension': app.HUB,
                'planned_action': 'replace_source_cell_in_place_no_adjacent_writes', 'source_block_state': 'minecraft:spawner',
                'source_block_entity_count': 1, 'region': rel, 'region_sha256': old_sha, 'chunk': chunk, 'chunk_slot': slot,
                'chunk_raw_nbt_sha256': app.sha(raw), 'profile': PROFILE, 'source_prestate_sha256': prestate,
                'known_command_signals': [], 'source_preview_stack_nbt_sha256': app.sha(root_bytes(stack)),
                'exact_source_state_and_be_nbt_base64': raw64(compound({b'palette_entry': state, b'block_entity': be})),
                'target': {'block': TARGET, 'properties': {}, 'block_entity_nbt_base64': raw64(converted),
                           'block_entity_nbt_sha256': app.sha(nbt), 'typed_block_entity': typed(converted)}})
            self.audit['replacement_profiles'][PROFILE] = {'slots': [{'typed_spawn_payload_sha256': app.sha(root_bytes(be.data[b'SpawnData']))}],
                'next_real_block_profile': {'item_definition': {'source': ART_DEFINITION, 'sha256': app.sha(ART_BYTES)},
                                            'item_geometry': {'source': ART_MESH, 'sha256': app.sha(ART_BYTES)}}}
        self.pin()
        self.emit_proofs()

    @property
    def transaction(self):
        return self.world.parent/app.JOURNAL

    def pin(self):
        audit_raw = app.stable(self.audit)
        (self.build/app.AUDIT_FILE).write_bytes(audit_raw)
        self.audit_sha = app.sha(audit_raw)
        self.plan['source_audit'] = {'sha256': self.audit_sha}
        plan_raw = app.stable(self.plan)
        (self.build/app.PLAN_FILE).write_bytes(plan_raw)
        self.plan_sha = app.sha(plan_raw)
        self.policy = app.Policy(self.root, self.build, self.plan_sha, 2, 1)
        self.jar_sha = app.sha(self.jar.read_bytes())
        self.args = argparse.Namespace(world=self.world, proof_dir=self.proofs, report=self.report,
                                      role='rehearsal', plan_sha256=self.plan_sha, jar_sha256=self.jar_sha)

    def proof(self, kind, trace, **data):
        log = f'ARCANA_HUB_SPAWNER_PROOF_JAR_SHA256={self.jar_sha}\n{trace}\n'.encode('ascii')
        (self.proofs/(kind+'.log')).write_bytes(log)
        (self.proofs/(kind+'.json')).write_bytes(app.stable(dict(data, schema=app.SCHEMA, status='passed', kind=kind,
            jar_sha256=self.jar_sha, plan_sha256=self.plan_sha, audit_sha256=self.audit_sha, log_sha256=app.sha(log))))

    def emit_proofs(self):
        self.proof('server_gametest', 'ARCANA_HUB_SPAWNER_DECOR_GAMETEST_OK\nAll 2 required tests passed', checks=pass_checks(app.GAME_CHECKS))
        self.proof('renderer', 'ARCANA_HUB_SPAWNER_DECOR_NATIVE_PREVIEW_OK profiles=1 cells=2', cells=2, profile_ids=[PROFILE])
        review = {'disposition': 'no_dependency', 'basis': 'Synthetic fixture function contains no block modification.'}
        self.proof('command_clearance', 'ARCANA_HUB_SPAWNER_DECOR_COMMAND_REVIEW_OK',
            commands_sha256=app.sha(app.stable(self.audit['known_uses_and_commands']['commands'])),
            command_review={'1': review}, function_review={'hp:fixture': review})

    def emit_cold(self):
        ref = self.plan['coordinate_proposals'][0]
        self.proof('cold_representative', 'ARCANA_HUB_SPAWNER_DECOR_COLD_OK profiles=1',
                   checks=pass_checks(app.COLD_CHECKS), cold_world_manifest_sha256='b'*64,
                   representatives=[{'profile_id': PROFILE, 'xyz': ref['xyz'], 'block': TARGET,
                   'typed_block_entity': ref['target']['typed_block_entity']}])

    def all_world_bytes(self):
        return {p.relative_to(self.world).as_posix(): p.read_bytes() for p in self.world.rglob('*') if p.is_file()}

    def run(self):
        return app.run(self.args, self.policy)


class ApplyFixtureTest(unittest.TestCase):
    def setup_stage(self, **kwargs):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        return Stage(Path(temp.name).resolve(), **kwargs)

    def test_selected_cells_typed_payload_readback_and_no_rerun(self):
        stage = self.setup_stage()
        before = stage.all_world_bytes()
        result = stage.run()
        self.assertEqual(result['changed_cells'], 2)
        self.assertEqual(result['changed_regions'], 2)
        self.assertFalse(result['promotion_authorized'])
        self.assertEqual(json.loads((stage.transaction/'state.json').read_bytes())['state'], 'committed')
        changed = set(result['changed_region_sha256'])
        after = stage.all_world_bytes()
        self.assertEqual(set(before), set(after))
        self.assertEqual({p for p in before if before[p] != after[p]}, changed)
        for pos, (path, slot, raw, selected, neighbor) in stage.layout.items():
            relative = path.relative_to(stage.world).as_posix()
            original = Region(path, raw=before[relative]); updated = Region(path)
            untouched = (slot+1)%1024
            self.assertEqual(original.chunks[untouched].sectors, updated.chunks[untouched].sectors)
            self.assertEqual(original.data[untouched*4:untouched*4+4], updated.data[untouched*4:untouched*4+4])
            self.assertEqual(original.data[4096:8192], updated.data[4096:8192])
            payload = updated.chunks[slot].payload(path)
            root = Nbt(payload).root()[1].data
            tags = root[b'block_entities'].data[1]
            self.assertEqual(tags[0].data[b'id'].value(), 'minecraft:sign')
            self.assertEqual(tags[1].data[b'id'].value(), TARGET)
            self.assertEqual(set(tags[1].data), {b'id', b'x', b'y', b'z', b'preview'})
            self.assertEqual(tags[1].data[b'preview'].data[b'damage'].kind, 3)
            states = root[b'sections'].data[1][0].data[b'block_states'].data
            palette = states[b'palette'].data[1]
            indices, width, words = app.packed_indices(states, palette)
            self.assertEqual(width, 5)
            self.assertEqual(app.palette_name(palette[indices[selected]]), TARGET)
            self.assertEqual(app.palette_name(palette[indices[neighbor]]), 'minecraft:spawner')
            if pos == POS2:
                self.assertTrue(all(word >> 60 == 0xF for word in words))
        with self.assertRaisesRegex(ValueError, 'already attempted'):
            stage.run()

    def test_injected_second_swap_failure_restores_every_world_byte(self):
        stage = self.setup_stage()
        before = stage.all_world_bytes()
        real = app.execute
        count = 0
        def fault(rel):
            nonlocal count
            count += 1
            if count == 2:
                raise OSError('fixture second replacement failure')
        with patch.object(app, 'execute', side_effect=lambda *a, **kw: real(*a, **kw, hook=fault)):
            with self.assertRaisesRegex(OSError, 'second replacement'):
                stage.run()
        self.assertEqual(count, 2)
        self.assertEqual(stage.all_world_bytes(), before)
        self.assertEqual(json.loads((stage.transaction/'state.json').read_bytes())['state'], 'rolled_back')
        self.assertFalse(stage.report.exists())
        with self.assertRaisesRegex(ValueError, 'already attempted'):
            stage.run()

    def test_exact_marker_and_digest_required(self):
        stage = self.setup_stage()
        (stage.world/app.MARKER).write_bytes(app.MARKER_BYTES.replace(b'\n', b'\r\n'))
        with self.assertRaisesRegex(ValueError, 'exact .* marker'):
            stage.run()
        (stage.world/app.MARKER).write_bytes(app.MARKER_BYTES)
        stage.args.plan_sha256 = '0'*64
        with self.assertRaisesRegex(ValueError, 'pinned accepted SHA'):
            stage.run()
        stage.args.plan_sha256 = stage.plan_sha
        stage.args.jar_sha256 = '0'*64
        with self.assertRaisesRegex(ValueError, 'explicit SHA'):
            stage.run()
        self.assertFalse(stage.transaction.exists())

    def test_ambiguous_command_clearance_blocks_before_journal(self):
        stage = self.setup_stage()
        original = stage.all_world_bytes()
        req = stage.proofs/'command_clearance.json'
        proof = json.loads(req.read_bytes())
        proof['function_review'] = {}
        req.write_bytes(app.stable(proof))
        with self.assertRaisesRegex(ValueError, 'ambiguous command or function review coverage'):
            stage.run()
        self.assertFalse(stage.transaction.exists())
        self.assertEqual(stage.all_world_bytes(), original)

    def test_missing_or_bad_cold_formal_receipt_blocks(self):
        stage = self.setup_stage()
        stage.args.role = 'formal'
        with self.assertRaises(FileNotFoundError):
            stage.run()
        stage.emit_cold()
        req = stage.proofs/'cold_representative.json'
        proof = json.loads(req.read_bytes())
        proof['representatives'][0]['typed_block_entity']['value']['preview']['value']['damage']['type'] = 'Short'
        req.write_bytes(app.stable(proof))
        with self.assertRaisesRegex(ValueError, 'not the exact planned target ABI'):
            stage.run()
        self.assertFalse(stage.transaction.exists())
        stage.emit_cold()
        self.assertEqual(stage.run()['role'], 'formal')

    def test_duplicate_and_pending_tick_fail_before_any_world_write(self):
        for params, failure in (({'duplicate': True}, 'duplicate block entity'), ({'tick': True}, 'pending tick')):
            with self.subTest(params=params):
                stage = self.setup_stage(**params)
                before = stage.all_world_bytes()
                with self.assertRaisesRegex(ValueError, failure):
                    stage.run()
                self.assertEqual(stage.all_world_bytes(), before)
                self.assertFalse(stage.report.exists())

    def test_stale_anvil_or_script_blocks_preflight(self):
        stage = self.setup_stage()
        stage.entfile.write_bytes(b'changed entities')
        with self.assertRaisesRegex(ValueError, 'frozen audit footprint'):
            stage.run()
        stage.entfile.write_bytes(b'')
        (stage.world/'datapacks/disabled_pack/pack.mcmeta').write_bytes(b'changed pack')
        with self.assertRaisesRegex(ValueError, 'script differs'):
            stage.run()
        self.assertFalse(stage.transaction.exists())

    def test_larger_chunk_is_appended_without_relocating_untouched_slot(self):
        stage = self.setup_stage()
        path, slot, _, _, _ = stage.layout[POS]
        original = Region(path)
        # More than one sector even after compression, deterministically synthetic.
        payload = b''.join(bytes.fromhex(app.sha(str(i).encode('ascii'))) for i in range(300))
        result = app.region_bytes(original, {slot: payload})
        readback = Region(path, raw=result)
        original.verify_replacement(readback, {slot: payload})
        self.assertEqual(result[8192:len(original.data)], original.data[8192:])
        other = (slot+1) % 1024
        self.assertEqual(result[4*other:4*other+4], original.data[4*other:4*other+4])
        self.assertGreater(len(result), len(original.data))

    def test_hardlinked_region_is_refused(self):
        stage = self.setup_stage()
        path, _, _, _, _ = stage.layout[POS]
        try:
            os.link(path, stage.root/'fixture-hardlink')
        except OSError as exc:
            self.skipTest(f'test filesystem does not provide hardlinks: {exc}')
        with self.assertRaisesRegex(ValueError, 'not an independent canonical path'):
            stage.run()
        self.assertFalse(stage.transaction.exists())

    def test_existing_native_block_marker_requires_exact_profile_count(self):
        stage = self.setup_stage()
        for n in (2, 1):
            stage.proof('server_gametest', f'ARCANA_HUB_SPAWNER_DECOR_NATIVE_BLOCK_OK profiles={n}\nAll 47 required tests passed',
                        checks=pass_checks(app.GAME_CHECKS))
            if n != 1:
                with self.assertRaisesRegex(ValueError, 'spawner marker required'):
                    stage.run()
            else:
                self.assertEqual(stage.run()['changed_cells'], 2)

    def test_stale_success_attestation_with_same_logs_but_wrong_tested_jar_rejected(self):
        stage = self.setup_stage()
        log = stage.proofs/'renderer.log'
        log.write_bytes(log.read_bytes().replace(stage.jar_sha.encode('ascii'), b'f'*64))
        receipt = stage.proofs/'renderer.json'
        obj = json.loads(receipt.read_bytes())
        obj['log_sha256'] = app.sha(log.read_bytes())
        receipt.write_bytes(app.stable(obj))
        with self.assertRaisesRegex(ValueError, 'record the tested JAR SHA'):
            stage.run()
        self.assertFalse(stage.transaction.exists())

    def test_raw_receipt_log_and_real_stage_path_are_mandatory(self):
        stage = self.setup_stage()
        trace = stage.proofs/'renderer.log'
        trace.write_bytes(trace.read_bytes() + b'changed\n')
        with self.assertRaisesRegex(ValueError, 'log hash differs'):
            stage.run()
        stage.args.world = stage.root/'fabric-server/world'
        with self.assertRaisesRegex(ValueError, 'isolated'):
            stage.run()
        self.assertFalse(stage.transaction.exists())


if __name__ == '__main__':
    unittest.main()
