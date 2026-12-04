"""Legacy-only tests for the read-only proof. No Minecraft runtime or world files."""
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from migration_codec import Tag, compound, encode_nbt, number, string
import verify_hub_legacy_chunk_dfu as proof


def raw_form(name):
    return {'encoding': 'compound', 'name_key': 'Name', 'name': name, 'properties_key': None, 'properties': []}


class BulkProofTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix='legacy-dfu-test-')
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name).resolve()
        self.mca = self.directory / 'r.-1.0.mca'
        self.forms = {str(i): (name, {**({'snbt': '{Name:"' + name + '"}'} if i != 2 else {}),
                                     'raw_form': raw_form(name), 'version': 1631, 'inventory_cells': total})
                      for i, (name, total) in enumerate((('minecraft:stone', 4094), ('minecraft:dirt', 1), ('arcana:fixture', 1)))}
        self.forms['1'][1]['pinned_expected'] = 'minecraft:dirt'
        self.basis = proof.Basis({}, {(1631, proof.form_key(spec['raw_form'])): n for n, (_, spec) in self.forms.items()},
                                 self.forms, {}, {'basis': 'synthetic'})

    def fixture(self, position=(-32, 0)):
        # 17 entries produce a 5-bit contiguous palette. Cell 12 straddles words;
        # unchanged words represent stone. Most palette entries are never used.
        palette = ['minecraft:stone', 'minecraft:sand', 'arcana:fixture'] + ['minecraft:sand'] * 13 + ['minecraft:dirt']
        words = [0] * 320
        words[1] = 1 | (2 << 1)  # slot 16 at cell 12; slot 2 at cell 13
        section = compound({b'Y': number(3, 1), b'Palette': Tag(9, (10, [compound({b'Name': string(s)}) for s in palette])),
                            b'BlockStates': Tag(12, struct.pack('>320Q', *words))})
        tag = compound({b'DataVersion': number(1631), b'Level': compound({b'xPos': number(position[0]),
                        b'zPos': number(position[1]), b'Sections': Tag(9, (10, [section]))})})
        raw = encode_nbt((b'', tag))
        stub = struct.pack('>IB', len(raw) + 1, 3) + raw
        region = bytearray(8192)
        struct.pack_into('>I', region, 0, (2 << 8) | 1)
        region.extend(stub.ljust(4096, b'\x00'))
        self.mca.write_bytes(region)
        record = {'sha256': proof.digest(region), 'bytes': len(region), 'chunks': 1, 'data_versions': {'1631': 1}}
        self.basis.inventory['regions'] = {self.mca.name: record}
        self.basis.samples[proof.digest(raw)] = [{'file': 'chunk-0.nbt', 'data_version': 1631, 'native_state': 'minecraft:grass_block',
                                               'matches_individual_state_evidence': False}]
        return record, raw

    def test_exact_occupancy_mismatch_and_unresolved_partition(self):
        record, raw = self.fixture()
        request, payload, counts, hits, exacts = proof.harvest(self.mca, record, self.basis)
        self.assertEqual(payload, raw)
        self.assertEqual(list(self.directory.iterdir()), [self.mca])
        self.assertEqual(request['chunks'][0]['sections'], {'3': {'0': '0', '16': '1'}})
        self.assertEqual(exacts, {'0': 4094, '1': 1, '2': 1})
        sample = {'cells': 1, 'example': [-500, 48, 0]}
        result = {'requests_sha256': proof.digest(proof.json_bytes(request)),
                  'individual': {'0': {'state': 'minecraft:stone'}, '1': {'state': 'minecraft:dirt'}},
                  'chunks': [{'slot': 0, 'sha256': proof.digest(raw), 'forms': {
                      '0': {'states': {'minecraft:stone': dict(sample, cells=4093)}, 'unresolved': {'bad target': sample}},
                      '1': {'states': {'minecraft:grass_block': sample}}}}]}
        receipt = proof.make_receipt(self.mca.name, record, self.basis, request, counts, hits, exacts, result)
        self.assertTrue(receipt['sample_chunk_overlap'][0]['same_state_and_comparison_seen_in_chunk'])
        output = self.directory / (self.mca.name + '.json')
        proof.atomic_json(output, receipt)
        report = proof.summarize(self.directory, self.basis)
        self.assertTrue(report['complete_snapshot_region_coverage'])
        self.assertEqual(report['counts'], {'mismatched': 1, 'unresolved': 1, 'matched': 4093, 'not_compared': 1})
        self.assertEqual(report['individual_receipt_cohort_counts']['mismatched'], 1)
        self.assertEqual(self.mca.read_bytes()[8197:8197 + len(raw)], raw)
        with self.assertRaises(FileExistsError):
            proof.atomic_json(output, {})
        self.assertEqual(json.loads(output.read_bytes()), receipt)
        result['chunks'][0]['forms']['0']['unresolved'].clear()
        with self.assertRaisesRegex(ValueError, 'source occupancy differ'):
            proof.make_receipt(self.mca.name, record, self.basis, request, counts, hits, exacts, result)
        self.basis.binding['basis'] = 'not the original receipt'
        with self.assertRaisesRegex(ValueError, 'stale receipt'):
            proof.summarize(self.directory, self.basis)

    def test_changed_bytes_and_wrong_chunk_coordinates_fail_closed(self):
        record, _ = self.fixture()
        self.mca.write_bytes(self.mca.read_bytes()[:-1] + b'x')
        with self.assertRaisesRegex(ValueError, 'differ'):
            proof.harvest(self.mca, record, self.basis)
        record, _ = self.fixture(position=(0, 0))
        with self.assertRaisesRegex(ValueError, 'slot address mismatch'):
            proof.harvest(self.mca, record, self.basis)

    def test_exact_key_distinguishes_absent_empty_and_reordered_properties(self):
        base = raw_form('minecraft:oak_leaves')
        empty = dict(base, properties_key='Properties')
        one = dict(empty, properties=[['distance', '1'], ['persistent', 'true']])
        other = dict(one, properties=list(reversed(one['properties'])))
        self.assertEqual(len({proof.form_key(r) for r in (base, empty, one, other)}), 4)
        self.assertEqual(proof.snbt(proof.form_key(empty)), '{Name:"minecraft:oak_leaves",Properties:{}}')

    def test_missing_receipts_are_not_complete(self):
        self.fixture()
        report = proof.summarize(self.directory, self.basis)
        self.assertFalse(report['complete_snapshot_region_coverage'])
        self.assertFalse(report['candidate_write_authority'])
        self.assertEqual(report['counted_exact_forms'], 0)


if __name__ == '__main__':
    unittest.main()
