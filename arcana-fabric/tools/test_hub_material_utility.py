"""Read-only ownership, occupied visual evidence, and exact 26.3 asset checks for Hub utilities."""

from collections import Counter
import json
from pathlib import Path
import sys
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_hub_material_assets as assets


SCOPE = 'arcana/hub-material-utility-map.json'
RESOURCES = assets.PROJECT / 'src/main/resources'
AUDIT = assets.PROJECT / 'build/hub-material-audit-with-legacy.json'
STATES = {
    'minecraft:chipped_anvil': ('AnvilBlock', 4),
    'minecraft:ladder': ('LadderBlock', 8),
    'minecraft:rail': ('RailBlock', 20),
}
SOURCES = {source: assets.PREFIX + source.split(':')[1] for source in STATES}


class UtilityScopeTests(unittest.TestCase):
    def test_exact_scope_and_no_conflict_with_existing_map(self):
        self.assertEqual(assets.strict_json((RESOURCES / SCOPE).read_bytes()), {'sources': SOURCES})
        combined = assets.read_scopes(RESOURCES)
        self.assertEqual({key: combined[key] for key in SOURCES}, SOURCES)
        for path in sorted((RESOURCES / 'arcana').glob('hub-*-map.json')):
            if path == RESOURCES / SCOPE:
                continue
            root = json.loads(path.read_bytes())
            declarations = root.get('sources', root.get('blocks', root))
            with self.subTest(path=path.name):
                self.assertFalse(SOURCES.keys() & {key.split('[', 1)[0] for key in declarations})

    @unittest.skipUnless(AUDIT.is_file() and assets.STATES.is_file(), 'local visual audit and native state export required')
    def test_occupied_static_block_art_and_native_state_products(self):
        audit = json.loads(AUDIT.read_bytes())
        exported = json.loads(assets.STATES.read_bytes())
        self.assertEqual(exported['minecraft'], '26.3')
        self.assertEqual(exported['data_version'], 5023)
        self.assertEqual(audit['basis']['native_data_version'], exported['data_version'])
        self.assertEqual(audit['basis']['native_registry']['sha256'], assets.sha256(assets.STATES.read_bytes()))
        self.assertFalse(audit['scope']['migration_authorized'])
        self.assertFalse(audit['basis']['legacy_dfu']['candidate_write_authority'])
        self.assertFalse(audit['basis']['legacy_dfu']['full_chunk_upgrade_proven'])
        counts, current, wet = Counter(), Counter(), Counter()
        candidates = SOURCES.keys() | {'minecraft:powered_rail'}
        for state, entry in audit['states'].items():
            source, properties = assets.parse_state(state)
            if source not in candidates or not entry['cells']:
                continue
            proof = audit['proofs'][entry['proof']]
            self.assertEqual(proof['static_status'], 'changed', state)
            counts[source] += entry['cells']
            current[source] += entry['by_version'].get('5023', {}).get('cells', 0)
            if properties.get('waterlogged') == 'true':
                self.assertEqual(entry['status'], 'native-render', state)
                self.assertTrue(proof['native'], state)
                wet[source] += entry['cells']
        self.assertEqual(counts, {'minecraft:chipped_anvil': 10095, 'minecraft:ladder': 1531, 'minecraft:rail': 7570})
        self.assertEqual(current, {'minecraft:chipped_anvil': 9874, 'minecraft:ladder': 1511, 'minecraft:rail': 7544})
        self.assertEqual(wet, {'minecraft:ladder': 4})
        self.assertFalse(any(entry['cells'] for state, entry in audit['raw_states'].items()
                             if state.split('[', 1)[0] in ('minecraft:powered_rail', 'minecraft:golden_rail')))
        for source, (block_class, count) in STATES.items():
            with self.subTest(source=source):
                self.assertEqual(exported['blocks'][source]['class'], 'net.minecraft.world.level.block.' + block_class)
                self.assertEqual(len(assets.full_states(exported['blocks'], source)), count)

    @unittest.skipUnless(all(path.is_file() for path in (assets.PACK, assets.CLIENT, assets.STATES)),
                         'local hashed legacy pack, 26.3 client and native state export required')
    def test_exact_assets_loot_and_tags_compile_in_memory(self):
        assets.verified_input(assets.PACK, assets.PACK_SHA)
        assets.verified_input(assets.CLIENT, assets.CLIENT_SHA)
        exported = json.loads(assets.STATES.read_bytes())['blocks']
        with ZipFile(assets.PACK) as pack, ZipFile(assets.CLIENT) as client:
            files, tags, proof = assets.compile_assets(pack, client, SOURCES, exported)
        self.assertEqual(proof['blocks'].keys(), SOURCES.keys())
        for source, target in SOURCES.items():
            with self.subTest(source=source):
                self.assertEqual(proof['blocks'][source]['states'], STATES[source][1])
                self.assertTrue(proof['blocks'][source]['item'])
                self.assertEqual(proof['blocks'][source]['vanilla_fallback_states'], ())
                self.assertIn(assets.asset(target, 'blockstates', 'json'), files)
                self.assertIn(assets.asset(target, 'items', 'json'), files)
                name = source.split(':')[1]
                loot = json.loads(files[f'{assets.LOOT}/{name}.json'])
                self.assertEqual(loot['pools'][0]['entries'], [{'name': target, 'type': 'minecraft:item'}])
                self.assertEqual(loot['random_sequence'], f'minecraft:blocks/{name}')
        self.assertEqual(tags[assets.TAG + 'block/anvil.json'], {SOURCES['minecraft:chipped_anvil']})
        self.assertEqual(tags[assets.TAG + 'item/anvil.json'], {SOURCES['minecraft:chipped_anvil']})
        self.assertEqual(tags[assets.TAG + 'block/climbable.json'], {SOURCES['minecraft:ladder']})
        self.assertEqual(tags[assets.TAG + 'block/rails.json'], {SOURCES['minecraft:rail']})
        self.assertEqual(tags[assets.TAG + 'item/rails.json'], {SOURCES['minecraft:rail']})


if __name__ == '__main__':
    unittest.main()
