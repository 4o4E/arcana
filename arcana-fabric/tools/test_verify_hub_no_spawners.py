"""Offline coverage for the occupied-cage and typed-decoration checks."""

from collections import Counter
from pathlib import Path
import sys
from types import SimpleNamespace
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from migration_codec import Tag, compound, number, string
from plan_hub_extended import pack_indices
import verify_hub_no_spawners as verify


class CageCheckTest(unittest.TestCase):
    POSITION = (1, 0, 2)
    INDEX = (2 << 4) | 1
    PROFILE = ('arcana:decor/statues/gold_owl', 'arcana:hub/item/custom/statues/gold_owl', 1548)

    def assess(self, state, entities=(), used=True):
        ids = [0] * 4096
        ids[self.INDEX] = int(used)
        section = SimpleNamespace(states=('minecraft:air', state), packed=pack_indices(ids, 2, True), padded=True)
        data = SimpleNamespace(version=verify.CURRENT, sections={0: section}, fields={b'block_entities': Tag(9, (10, list(entities)))})
        errors, counts, decorations = [], Counter(), {}
        verify.assess_chunk(data, (0, 0), {self.PROFILE}, errors, counts, decorations)
        return errors, counts, decorations

    def entity(self, block_id, **extras):
        return compound(dict(zip((b'x', b'y', b'z'), map(number, self.POSITION))) | {b'id': string(block_id)}
                        | {key.encode(): value for key, value in extras.items()})

    def decoration(self, **extras):
        item, model, damage = self.PROFILE
        return self.entity(verify.TARGET, preview=compound({b'item': string(item), b'model': string(model), b'damage': number(damage)}), **extras)

    def test_unoccupied_cage_palette_entry_does_not_count(self):
        for kind in verify.CAGES:
            with self.subTest(kind=kind):
                self.assertEqual(self.assess(kind, used=False), ([], Counter(), {}))

    def test_occupied_cages_and_orphan_block_entities_are_detected_independently(self):
        for kind in verify.CAGES:
            with self.subTest(kind=kind):
                errors, counts, _ = self.assess(kind, [self.entity(kind)], used=False)
                self.assertEqual(counts['cage_blocks'], 0)
                self.assertEqual(counts['cage_block_entities'], 1)
                self.assertTrue(errors)
                errors, counts, _ = self.assess(kind)
                self.assertEqual(counts['cage_blocks'], 1)
                self.assertTrue(errors)

    def test_exact_decoration_without_spawn_data_passes(self):
        errors, counts, seen = self.assess(verify.TARGET, [self.decoration(components=compound())])
        self.assertEqual(errors, [])
        self.assertEqual(counts['valid_decorations'], 1)
        self.assertEqual(seen, {self.POSITION: self.PROFILE})
        with self.assertRaisesRegex(ValueError, 'spawn data'):
            self.assess(verify.TARGET, [self.decoration(SpawnData=compound())])

    def test_native_cold_unpacked_byte_is_not_spawner_data(self):
        saved = self.decoration(components=compound(), keepPacked=number(0, 1))
        self.assertEqual(self.assess(verify.TARGET, [saved])[2], {self.POSITION: self.PROFILE})
        for wrong in (number(0), number(1, 1)):
            with self.assertRaisesRegex(ValueError, 'unexpected fields'):
                self.assess(verify.TARGET, [self.decoration(keepPacked=wrong)])

    def test_duplicate_missing_and_orphan_decoration_entities_fail(self):
        valid = self.decoration()
        for entities, used in (([], True), ([valid, valid], True), ([valid], False)):
            with self.subTest(entities=len(entities), used=used):
                errors, counts, _ = self.assess(verify.TARGET, entities, used=used)
                self.assertEqual(counts['valid_decorations'], 0)
                self.assertTrue(errors)
        errors, _, _ = self.assess(verify.TARGET + '[facing=north]')
        self.assertTrue(errors)


if __name__ == '__main__':
    unittest.main()
