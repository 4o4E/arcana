"""Synthetic-only tests: scoped javac and raw fixture NBT, never an Anvil world."""
from dataclasses import replace
from pathlib import Path
import struct
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from migration_codec import Nbt, Tag, compound, encode_nbt, number, string
import normalize_hub_legacy_chunks as native
from scan_hub_physical import section_data

CONTEXT = 'a' * 64  # synthetically bound digest; not verified context or write authority
ARCANA = 'arcana:fixture[facing=north]'


def fixture(x=-32, z=0, *, version=1631, coordinate_type=3, palette_type=10, extra=b''):
    states = [compound({b'Name': string('minecraft:grass')})]
    states.extend(compound({b'Name': string('minecraft:stone')}) for _ in range(15))
    states.append(compound({b'Name': string('arcana:fixture'), b'Properties': compound({b'facing': string('north')})}))
    if palette_type == 8:
        states = [string('minecraft:grass')]
        words = [0] * 256
    elif version >= 2529:
        # 5-bit padded packing moves cell 12 to the beginning of the second word.
        words = [0] * 342
        words[1] = 16 | (1 << 5)
    else:
        # In the contiguous format the 5-bit index 16 at cell 12 straddles two longs.
        words = [0] * 320
        words[1] = 1 | (1 << 1)
    section = compound({b'Y': number(3, 1), b'Palette': Tag(9, (palette_type, states)),
                        b'BlockStates': Tag(12, struct.pack('>' + 'Q' * len(words), *words))})
    tag = compound({b'DataVersion': number(version), b'Level': compound({b'xPos': number(x, coordinate_type),
                    b'zPos': number(z), b'Status': string('full'), b'Sections': Tag(9, (10, [section]))})})
    raw = encode_nbt((b'', tag)) + extra
    return native.RawChunk(((z & 31) << 5) | (x & 31), x, z, version, raw, native.digest(raw))


def sectionless_fixture(status):
    chunk = fixture()
    fields = Nbt(chunk.raw).root()[1].data[b'Level'].data
    del fields[b'Sections']
    fields[b'Status'] = string(status)
    raw = encode_nbt((b'', compound({b'DataVersion': number(chunk.version), b'Level': compound(fields)})))
    return replace(chunk, raw=raw, sha256=native.digest(raw))


class NormalizerRequestTest(unittest.TestCase):
    def test_request_is_sorted_and_bound_to_exact_negative_region_slots(self):
        first, second = fixture(), fixture(-31, 0)
        request = native._request([second, first], CONTEXT)
        self.assertEqual((request['region_x'], request['region_z']), (-1, 0))
        self.assertEqual(request['context_proof_sha256'], CONTEXT)
        self.assertEqual([r['slot'] for r in request['chunks']], [0, 1])
        self.assertEqual([r['sha256'] for r in request['chunks']], [first.sha256, second.sha256])

    def test_rejects_mismatches_and_unsupported_versions_before_launch(self):
        chunk = fixture()
        for rows, context, reason in (
            ([chunk], 'flat', 'proof SHA-256'),
            ([], CONTEXT, 'nonempty region'),
            ([chunk, chunk], CONTEXT, 'duplicate slot'),
            ([chunk, fixture(0, 0)], CONTEXT, 'mixed regions'),
            ([replace(chunk, slot=1)], CONTEXT, 'wrong occupied-slot'),
            ([replace(chunk, version=5023)], CONTEXT, 'unsupported legacy DataVersion'),
            ([replace(chunk, version=9999)], CONTEXT, 'unsupported legacy DataVersion'),
            ([replace(chunk, version=1343)], CONTEXT, 'unsupported legacy DataVersion'),
            ([replace(chunk, raw=chunk.raw + b'corrupt')], CONTEXT, 'SHA-256 mismatch'),
            ([replace(chunk, slot=True)], CONTEXT, 'expected integer slot'),
        ):
            with self.subTest(reason=reason), self.assertRaisesRegex(ValueError, reason):
                native._request(rows, context)

    def test_wire_coverage_distinguishes_modern_string_compound_and_wrapped_string(self):
        mixed = [compound({b'': string('minecraft:air')}), compound({b'id': string('arcana:fixture'),
                 b'properties': compound({b'facing': string('north')})})]
        def row(y, palette):
            return compound({b'Y': number(y, 1), b'block_states': compound({b'palette': palette})})
        sections = [row(0, Tag(9, (10, mixed))), row(1, Tag(9, (8, [string('minecraft:stone')])))]
        tag = compound({b'DataVersion': number(native.CURRENT), b'xPos': number(0), b'zPos': number(0),
                        b'Status': string('minecraft:full'), b'sections': Tag(9, (10, sections))})
        output = encode_nbt((b'', tag))
        self.assertEqual(native._wire_coverage(output, (0, 0)), (native.CURRENT, 2, 0,
                         {'compound': 1, 'string': 1, 'wrapped_string': 1}))
        mixed.append(compound({b'Name': string('minecraft:dirt')}))
        with self.assertRaisesRegex(ValueError, 'unprovable serialized string/compound'):
            native._wire_coverage(encode_nbt((b'', tag)), (0, 0))


@unittest.skipUnless((native.JDK / 'javac.exe').is_file() and native.BUNDLE.is_file(), 'requires the pinned offline 26.3 bundle and JDK')
class NativeNormalizerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.worker = cls.enterClassContext(native.NativeChunkNormalizer())

    def test_native_conversion_preserves_modded_cells_in_contiguous_and_padded_sections(self):
        chunks = [fixture(-31, 0, version=2578), fixture()]
        output, proof = self.worker.normalize(chunks, context_proof_sha256=CONTEXT)
        self.assertEqual(set(output), {0, 1})
        self.assertIs(proof['candidate_write_authority'], False)
        self.assertIs(proof['context_proof_verified_by_worker'], False)
        self.assertEqual(proof['context_proof_sha256'], CONTEXT)
        self.assertEqual(proof['worker_binding']['minecraft_bundle_sha256'], native.BUNDLE_SHA)
        for source, receipt in zip(reversed(chunks), proof['chunks'], strict=True):
            fixed = output[source.slot]
            self.assertEqual(receipt['sha256'], native.digest(source.raw))
            self.assertEqual(receipt['normalized_sha256'], native.digest(fixed))
            self.assertEqual(receipt['normalized_bytes'], len(fixed))
            self.assertEqual(receipt['non_vanilla_cells_verified_in_place'], 1)
            self.assertEqual(receipt['source_state_coverage']['non_vanilla_cells'], 1)
            fields = Nbt(fixed).root()[1].data
            self.assertEqual(fields[b'xPos'].value(), source.x)
            self.assertEqual(fields[b'zPos'].value(), source.z)
            self.assertEqual(fields[b'DataVersion'].value(), native.CURRENT)
            sections = fields[b'sections'].data[1]
            sy, palette, packed, padded = next(section_data(section, native.CURRENT) for section in sections
                                               if section.data[b'Y'].value() == 3)
            self.assertEqual(sy, 3)
            self.assertTrue(padded)
            width = max(4, (len(palette) - 1).bit_length())
            def state_at(cell):
                per_long = 64 // width
                word = struct.unpack_from('>Q', packed, (cell // per_long) * 8)[0]
                return palette[(word >> (cell % per_long * width)) & ((1 << width) - 1)]
            self.assertEqual((state_at(0), state_at(12), state_at(13)), ('minecraft:short_grass', ARCANA, 'minecraft:stone'))
        self.assertEqual(list(self.worker._work.glob('legacy-chunk-normalizer-*')), [])

    def test_worker_rejects_a_bound_but_non_int_coordinate(self):
        with self.assertRaisesRegex(ValueError, 'expected exact IntTag at xPos'):
            self.worker.normalize([fixture(coordinate_type=2)], context_proof_sha256=CONTEXT)
        self.assertEqual(list(self.worker._work.glob('legacy-chunk-normalizer-*')), [])

    def test_sectionless_empty_protochunk_requires_empty_status(self):
        chunk = sectionless_fixture('empty')
        output, proof = self.worker.normalize([chunk], context_proof_sha256=CONTEXT)
        row = proof['chunks'][0]
        self.assertEqual(row['source_section_layout'], native.ABSENT_EMPTY_SECTIONS)
        self.assertEqual(row['source_state_coverage'], dict.fromkeys(native.COVERAGE_FIELDS, 0))
        self.assertEqual(row['normalized_sha256'], native.digest(output[chunk.slot]))
        with self.assertRaisesRegex(ValueError, 'expected exact ListTag at Sections'):
            self.worker.normalize([sectionless_fixture('full')], context_proof_sha256=CONTEXT)

    def test_worker_rejects_legacy_text_instead_of_guessing(self):
        with self.assertRaisesRegex(ValueError, 'legacy string/wrapped-string palette cannot be proven'):
            self.worker.normalize([fixture(palette_type=8)], context_proof_sha256=CONTEXT)

    def test_worker_rejects_trailing_bytes_even_when_sha256_matches(self):
        with self.assertRaisesRegex(ValueError, 'trailing bytes after raw NBT root'):
            self.worker.normalize([fixture(extra=b'corrupt')], context_proof_sha256=CONTEXT)


if __name__ == '__main__':
    unittest.main()
