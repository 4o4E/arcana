"""Regression for typed sample migration with mixed state palettes and saved ticks."""

from collections import Counter
import unittest

from migration_codec import number, string
from migrate_hub_sample_blocks import transform
from plan_hub_extended import decode_chunk
from test_hub_material_batch_writer import AIR, CHUNK, chunk, record, section, tags, wrapped


class SampleMigrationTest(unittest.TestCase):
    def test_updates_local_tick_preserving_foreign_tick_and_block_entity(self):
        fire = 'minecraft:fire'
        themed = 'arcana:hub_material/fire'
        beacon = 'minecraft:beacon'
        rules = {fire: (themed, {'age': '0'}, {fire + '[age=0]'}),
                 beacon: ('arcana:hub_material/beacon', {}, {beacon})}
        beacon_at, fire_at, themed_at = (2, 2, 2), (1, 1, 1), (3, 3, 3)
        palette = [wrapped(AIR), wrapped(fire), wrapped(beacon), wrapped(themed)]
        fire_tick = record(fire_at, i=fire)
        fire_tick.data[b't'] = number(25)
        foreign_tick = record((17, 1, 1), i=fire)
        foreign_tick.data[b't'] = number(81)
        entity = record(beacon_at, id=beacon)
        entity.data[b'Levels'] = number(3)
        raw = chunk(section(palette, {fire_at: 1, beacon_at: 2, themed_at: 3}), fields={
            b'block_ticks': tags(10, fire_tick, foreign_tick), b'block_entities': tags(10, entity)})
        output, counts, ticks = transform(raw, CHUNK, False, rules)
        self.assertEqual(counts, Counter({fire: 1, beacon: 1}))
        self.assertEqual(ticks, 1)
        before, after = decode_chunk(raw, CHUNK), decode_chunk(output, CHUNK)
        self.assertEqual(after.fields[b'block_entities'], before.fields[b'block_entities'])
        entries = after.fields[b'block_ticks'].data[1]
        self.assertEqual(entries[0].data[b'i'], string(themed))
        self.assertEqual(entries[0].data[b't'], before.fields[b'block_ticks'].data[1][0].data[b't'])
        self.assertEqual(entries[1], foreign_tick)
        self.assertEqual(transform(output, CHUNK, False, rules), (None, Counter(), 0))


if __name__ == '__main__':
    unittest.main()
