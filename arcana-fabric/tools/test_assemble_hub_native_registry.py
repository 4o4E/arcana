"""Exercise receipt assembly without running a game or synthesizing production evidence."""
from copy import deepcopy
from io import BytesIO
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from warnings import catch_warnings, simplefilter
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import assemble_hub_native_registry as registry


MANIFEST = b'{"entrypoints":{"fabric-gametest":["dev.mcharry.arcana.decor.material.HubNativeRegistryGameTests"]}}'
PROXY = 'arcana:hub_state/example'
FIXED = 'arcana:hub_block/example'
FLUID = 'arcana:hub_material/probe_material_fluids'
UNRELATED = 'arcana:pew'
INFO = '[12:44:13] [Server thread/INFO]: '
STDO = INFO + '[STDOUT]: '
COUNT = 7


def payload(value):
    return registry.stable_json(value).encode('ascii')


def archive(duplicate=None, physical_conflict=False):
    data = BytesIO()
    with ZipFile(data, 'w') as packaged:
        packaged.writestr('fabric.mod.json', payload({'id': 'arcana', 'version': '1.7.2', 'depends': {'minecraft': '26.3'}}))
        packaged.writestr('dev/mcharry/arcana/Arcana.class', b'test entry')
        for name, (owner, _) in registry.OWNERS.items():
            slug = 'probe_' + name.replace('-', '_')
            family = name if name in ('restored', 'extended') else 'material'
            sources = {f'minecraft:{slug}': f'arcana:hub_{family}/{slug}'}
            if name == 'decoration':
                target = {'name': PROXY, 'properties': {}}
                mapping = {'blocks': {'minecraft:anvil[facing=east]': target, 'minecraft:anvil[facing=west]': target}, 'items': {}}
            elif name == 'physical':
                target = {'name': FIXED, 'properties': {}, 'source': 'minecraft:oak_log[axis=y]'}
                alias = dict(target, source='minecraft:oak_log[axis=x]') if physical_conflict else target
                mapping = {'blocks': {'minecraft:oak_log[axis=y]': target, 'minecraft:oak_log': alias}, 'kept': {}}
            elif name == 'material-circuits':
                mapping = sources
            elif name == 'material-samples':
                mapping = {'sources': {'minecraft:cocoa': registry.COCOA}, 'decorations': {registry.POTTERY: registry.COCOA}}
            else:
                mapping = {'sources': sources}
            location = f'arcana/hub-{name}-map.json'
            packaged.writestr(location, payload(mapping))
            packaged.writestr('dev/mcharry/arcana/decor/' + owner.replace('.', '/') + '.class', b'test owner')
            if duplicate == name:
                with catch_warnings():
                    simplefilter('ignore', UserWarning)
                    packaged.writestr(location, payload(mapping))
    return data.getvalue()


class NativeRegistryReceiptTest(unittest.TestCase):
    def setUp(self):
        self.jar = archive()
        self.version, self.maps, self.construction = registry.release_contract(self.jar)
        self.sha = registry.digest(self.jar)
        self.rows = {}
        for block in sorted({*self.construction, registry.CODE_ONLY, UNRELATED}):
            cls = {
                FIXED: 'dev.mcharry.arcana.decor.physical.HubFixedBlock',
                registry.POTTERY: 'dev.mcharry.arcana.decor.material.sample.HubCocoaPotteryBlock',
                FLUID: 'dev.mcharry.arcana.decor.material.fluid.HubMaterialFluids$WaterBlock',
            }.get(block, 'net.minecraft.world.level.block.Block')
            states = [block] if block != FLUID else [block + '[level=1]', block + '[level=0]']
            self.rows[block] = {'id': block, 'native_class': cls, 'codec': registry.CODEC, 'codec_roundtrip': True,
                                'properties': {'level': ['0', '1']} if block == FLUID else {},
                                'states': states, 'default_state': states[0]}
            if block in self.construction:
                self.rows[block]['construction'] = deepcopy(self.construction[block])
        self.header = {'minecraft': '26.3', 'data_version': 5023, 'arcana_version': self.version,
                       'jar_sha256': self.sha, 'maps': deepcopy(self.maps)}

    def transcript(self, *, footer=None, move_before=False, omit=False, repeat=False, end_count=None):
        def marker(kind, value):
            return STDO + registry.PREFIX + kind + ' ' + payload(value).decode('ascii')
        rows = list(self.rows.values())
        if repeat:
            rows.insert(1, rows[0])
        native = [marker('HEADER', dict(self.header, block_count=len(rows))),
                  *[marker('BLOCK', row) for row in rows], marker('END', {'block_count': len(rows) if end_count is None else end_count})]
        started = INFO + f'{COUNT} tests are now running at position 0, 64, -4!'
        passed = INFO + f'All {COUNT} required tests passed :)'
        transcript = [registry.HEADER + self.sha]
        transcript.extend([*native, started] if move_before else [started, *([] if omit else native)])
        transcript.append(passed)
        # The runner header is LF, Java body is CRLF on Windows.
        body = ('\n'.join(transcript[:1]) + '\n' + '\r\n'.join(transcript[1:]) + '\r\n').encode('ascii')
        witness = dict(exit_code=0, jar_sha256=self.sha, required_tests=COUNT,
                       suite_manifest_sha256=registry.digest(MANIFEST), log_body_sha256=registry.digest(body))
        witness.update(footer or {})
        return body + registry.SUITE.encode('ascii') + payload(witness) + b'\n'

    def assemble(self, **kwargs):
        return registry.assemble(self.jar, self.transcript(**kwargs), MANIFEST, COUNT)

    def test_complete_receipt_binds_archive_suite_map_and_distinct_proxy(self):
        receipt = self.assemble()
        self.assertEqual(receipt['schema'], registry.SCHEMA)
        self.assertEqual(receipt['jar_sha256'], self.sha)
        self.assertEqual(receipt['suite_log_sha256'], registry.digest(self.transcript()))
        self.assertEqual(receipt['suite_manifest_sha256'], registry.digest(MANIFEST))
        self.assertEqual(receipt['maps'], self.maps)
        self.assertEqual(receipt['blocks'][FLUID]['states'], [FLUID + '[level=1]', FLUID + '[level=0]'])
        self.assertTrue(receipt['blocks'][FLUID]['codec_roundtrip'])
        self.assertIsNone(receipt['blocks'][PROXY]['construction']['source'])
        self.assertEqual(receipt['blocks'][FIXED]['construction']['source'], 'minecraft:oak_log[axis=y]')
        self.assertNotIn('construction', receipt['blocks'][UNRELATED])
        self.assertNotIn('appearance', receipt)

    def test_rejects_registry_not_observed_in_successful_native_suite(self):
        for args in ({'omit': True}, {'move_before': True}, {'repeat': True}, {'end_count': 1},
                     {'footer': {'exit_code': False}}, {'footer': {'exit_code': 1}},
                     {'footer': {'log_body_sha256': '0' * 64}}, {'footer': {'suite_manifest_sha256': '0' * 64}}):
            with self.subTest(args=args), self.assertRaises(ValueError):
                self.assemble(**args)

    def test_rejects_other_candidate_origin_or_stale_map_bytes(self):
        self.header['jar_sha256'] = '0' * 64
        with self.assertRaisesRegex(ValueError, 'headers'):
            self.assemble()
        self.header['jar_sha256'] = self.sha
        self.header['maps']['arcana/hub-physical-map.json']['sha256'] = '0' * 64
        with self.assertRaisesRegex(ValueError, 'headers'):
            self.assemble()

    def test_rejects_partial_states_mismatched_default_wrong_ids_or_nonboolean_codec(self):
        original = self.rows[FLUID]
        for overrides in ({'states': [FLUID + '[level=1]']}, {'default_state': FLUID + '[level=0]'},
                          {'codec_roundtrip': 1}, {'codec_roundtrip': False}, {'codec': 'metadata'},
                          {'states': [FLUID + '[level=1]', 'minecraft:water[level=0]']},
                          {'states': [FLUID + '[level=1]', FLUID]}):
            with self.subTest(overrides=overrides), self.assertRaises(ValueError):
                self.rows[FLUID] = dict(original, **overrides)
                self.assemble()

    def test_rejects_missing_registry_id_even_if_count_is_internally_consistent(self):
        del self.rows[FIXED]
        with self.assertRaisesRegex(ValueError, 'registered|cover exactly'):
            self.assemble()

    def test_rejects_false_construction_join_and_proxy_promotion(self):
        self.rows[PROXY]['native_class'] = self.rows[FIXED]['native_class']
        with self.assertRaisesRegex(ValueError, 'wrong class or state shape'):
            self.assemble()
        self.rows[PROXY]['native_class'] = 'net.minecraft.world.level.block.Block'
        self.rows[FIXED]['construction']['source'] = 'minecraft:oak_log[axis=z]'
        with self.assertRaisesRegex(ValueError, 'packaged construction join'):
            self.assemble()

    def test_rejects_ambiguous_package_maps(self):
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            registry.release_contract(archive(duplicate='physical'))
        with self.assertRaisesRegex(ValueError, 'Conflicting construction owners'):
            registry.release_contract(archive(physical_conflict=True))

    def test_cli_uses_independent_pins_and_publishes_only_a_fresh_output(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            jar, suite, manifest, output = (root / name for name in ('candidate.jar', 'native.log', 'manifest.json', 'receipt.json'))
            suite_raw = self.transcript()
            jar.write_bytes(self.jar)
            suite.write_bytes(suite_raw)
            manifest.write_bytes(MANIFEST)
            args = ['--jar', str(jar), '--suite-log', str(suite), '--output', str(output), '--jar-sha256', self.sha, '--suite-log-sha256']
            with patch.object(registry, 'MANIFEST', manifest), patch.object(registry, 'declared_suite_size', return_value=COUNT), \
                    patch.object(sys, 'stdout'), patch.object(sys, 'stderr'):
                self.assertEqual(registry.main([*args, '0' * 64]), 1)
                self.assertFalse(output.exists())
                self.assertEqual(registry.main([*args, registry.digest(suite_raw)]), 0)
                original = output.read_bytes()
                self.assertEqual(registry.main([*args, registry.digest(suite_raw)]), 1)
                self.assertEqual(output.read_bytes(), original)


if __name__ == '__main__':
    unittest.main()
