"""Isolated Hub furniture fixtures; never reads live or edits either archive/backup."""
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
import uuid
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import apply_hub_furniture as apply
import plan_hub_furniture as plan
from migration_codec import HEADER, SECTOR, Nbt, Tag, compound, encode_nbt, number, string
from scan_hub_physical import AIR


def nums(kind, values):
    return Tag(9, (kind, [number(v, kind) for v in values]))


def texts(values):
    return Tag(9, (8, [string(v) for v in values]))


def uid(n):
    return Tag(11, uuid.UUID(int=n).bytes)


def data(fields):
    return encode_nbt((b'', compound(fields)))


def pos_chunk(p):
    return (int(p[0] // 16), int(p[2] // 16))


def entity(ident, n, p, tags, extras):
    return compound({b'id': string(ident), b'UUID': uid(n), b'Pos': nums(6, p), b'Tags': texts(tags),
                     b'Rotation': nums(5, (0, 0)), b'Motion': nums(6, (0, 0, 0)), **extras})


def display(n, p, oldstate, integrated=False):
    target = plan.Models(None).mapping[oldstate]['name']
    attrs = {b'height': number(2, 5), b'width': number(2, 5), b'billboard': string('fixed'),
             b'transformation': compound({k: nums(5, v) for k, v in plan.POSE.items()})}
    old = {plan.PDC_ORIGINAL: string(oldstate)}
    if integrated:
        old[plan.PDC_BENCH] = number(1, 1)
    return (entity(plan.BLOCK_DISPLAY, n, p, ['arcana_hub_display'], {**attrs, b'block_state': string(target)}),
            entity('minecraft:block_display', n, p, ['arcana_hub_display'],
                   {**attrs, b'block_state': string(oldstate), b'BukkitValues': compound(old)}))


def interaction(n, p, kind, direction, bench_yaw=None):
    bench = bench_yaw is not None
    tags = ['arcana_hub_furniture'] + (['arcana_hub_bench'] if bench else [])
    yaw = bench_yaw if bench else plan.SEAT_YAW[direction] if kind == 'seat' else 0
    width, height = (0.64, 0.65) if bench else (0.82, 1.24) if kind == 'seat' else (1.1, 0.4)
    attrs = {b'width': number(width, 5), b'height': number(height, 5), b'response': number(1, 1)}
    old = {plan.PDC_KIND: string(kind.upper())}
    if bench:
        old[plan.PDC_YAW] = number(bench_yaw, 5)
    else:
        old[plan.PDC_FACING] = string(direction.upper())
    return (entity(plan.INTERACTION, n, p, tags, {**attrs, b'arcana_furniture_kind': string(kind),
                                                  b'arcana_seat_yaw': number(yaw, 5),
                                                  b'arcana_seat_offset': number(0.43 if bench else 0.52, 6)}),
            entity('minecraft:interaction', n, p, tags, {**attrs, b'BukkitValues': compound(old)}))


def anvil(records):
    raw = bytearray(HEADER)
    for slot, payload in sorted(records.items()):
        compressed = struct.pack('>IB', len(payload) + 1, 3) + payload
        compressed += bytes(-len(compressed) % SECTOR)
        struct.pack_into('>I', raw, 4 * slot, ((len(raw) // SECTOR) << 8) | (len(compressed) // SECTOR))
        struct.pack_into('>I', raw, SECTOR + 4 * slot, 8675309)
        raw.extend(compressed)
    return bytes(raw)


def write_regions(chunks, write):
    regions = {}
    for (cx, cz), raw in chunks.items():
        name = f'r.{cx // 32}.{cz // 32}.mca'
        regions.setdefault(name, {})[apply.slot_at((cx, cz))] = raw
    for name, records in regions.items():
        write(name, anvil(records))


class Fixture:
    def __init__(self, directory):
        self.directory = directory
        self.world = directory / 'fabric-hub16-stage-fixtures' / 'world'
        self.hub = self.world / plan.HUB
        for folder in ('entities', 'region'):
            (self.hub / folder).mkdir(parents=True)
        (self.world / plan.MARKER).write_bytes(plan.MARKER_CONTENT)
        (self.world / 'session.lock').write_bytes(b'\0')
        self.witness = directory / 'witness.zip'
        self.jar = directory / 'arcana.jar'
        self.output = directory / 'ledger.json'
        assets = plan.Models(None)
        with zipfile.ZipFile(self.jar, 'w') as jar:
            jar.writestr('fabric.mod.json', json.dumps({'id': 'arcana', 'version': '1.6.0'}))
            checked = set()
            for profile in plan.TABLES | plan.TABLE_PROFILES | {'chair'}:
                model = f'assets/arcana/models/legacy/minecraft/custom/{profile}.json'
                jar.writestr(model, (plan.SOURCE_ASSETS / model).read_bytes())
                for facing in plan.CARDINAL.values():
                    for _, state in assets.cells(profile, facing, (0, 0, 0)):
                        name = state.removeprefix('arcana:').split('[')[0]
                        if name in checked:
                            continue
                        checked.add(name)
                        path = f'assets/arcana/blockstates/{name}.json'
                        jar.writestr(path, (plan.SOURCE_ASSETS / path).read_bytes())
        self.current = {}
        self.old = {}
        self.terrain = {}
        self.guards = {}
        self.n = 0

    def add(self, constructor, pos, *args, **kw):
        self.n += 1
        current, previous = constructor(self.n, pos, *args, **kw)
        key = pos_chunk(pos)
        self.current.setdefault(key, []).append(current)
        self.old.setdefault(key, []).append(previous)
        return current, previous

    def chair(self, pos):
        x, y, z = pos
        disp = self.add(display, pos, 'minecraft:anvil[facing=north]')
        hit = self.add(interaction, (x + 0.5, y, z + 0.5), 'seat', 'north')
        self.set(pos, 'minecraft:air')
        self.set((x, y + 1, z), 'minecraft:air')
        return disp, hit

    def diagonal(self, pos):
        x, y, z = pos
        self.add(display, pos, 'minecraft:lime_glazed_terracotta[facing=south]', integrated=True)
        self.add(interaction, (x + 0.5, y + 0.8, z + 0.5), 'table', 'south')
        self.add(interaction, (x + (0.5 - 0.67), y, z + (0.5 + 0.67)), 'seat', 'south', bench_yaw=-135)
        for cell, _ in plan.Models(None).cells('table/45_bench', 'north', pos):
            self.set(cell, 'minecraft:barrier' if cell == pos else 'minecraft:air')

    def set(self, p, st):
        self.terrain.setdefault(pos_chunk(p), {})[p] = st

    def save(self):
        def entities(entries):
            return {p: data({b'Position': Tag(11, struct.pack('>ii', *p)), b'DataVersion': number(plan.CURRENT),
                             b'metadata': string('do-not-touch'), b'Entities': Tag(9, (10, group))})
                    for p, group in entries.items()}

        write_regions(entities(self.current), lambda n, raw: (self.hub / 'entities' / n).write_bytes(raw))
        with zipfile.ZipFile(self.witness, 'w') as archive:
            write_regions(entities(self.old), lambda n, raw: archive.writestr(f'world/{plan.HUB}/entities/{n}', raw))
        chunks = {}
        for (cx, cz), cells in self.terrain.items():
            sections = []
            for sy in sorted({p[1] // 16 for p in cells}):
                vals = ['minecraft:air']
                indices = [0] * 4096
                for p, state in cells.items():
                    _, y, i = plan.address(p)
                    if y != sy:
                        continue
                    if state not in vals:
                        vals.append(state)
                    indices[i] = vals.index(state)
                blocks = {b'palette': Tag(9, (10, [compound({b'': string(v)}) for v in vals]))}
                if len(vals) > 1:
                    blocks[b'data'] = Tag(12, apply.encode_indices(indices, len(vals), True))
                sections.append(compound({b'Y': number(sy, 1), b'block_states': compound(blocks),
                                          b'SkyLight': Tag(7, bytes(2048))}))
            hmap = {key: Tag(12, bytes(37 * 8)) for key in (b'WORLD_SURFACE', b'OCEAN_FLOOR', b'MOTION_BLOCKING',
                                                            b'MOTION_BLOCKING_NO_LEAVES')}
            chunks[cx, cz] = data({b'xPos': number(cx), b'zPos': number(cz), b'yPos': number(-4),
                                   b'DataVersion': number(plan.CURRENT), b'Status': string('minecraft:full'),
                                   b'Heightmaps': compound(hmap), b'sections': Tag(9, (10, sections)),
                                   b'block_entities': Tag(9, (10, self.guards.get((cx, cz), []))),
                                   b'unchanged': string('do-not-touch')})
        write_regions(chunks, lambda n, raw: (self.hub / 'region' / n).write_bytes(raw))

    def snapshot(self):
        return {p.relative_to(self.world).as_posix(): plan.sha256_file(p) for p in self.hub.glob('*/*.mca')}

    def inspect(self):
        self.hist, self.sha = plan.historical_index(self.witness)
        return plan.make_plan(self.world, self.hist, self.sha, self.jar)

    def run(self, approved):
        return apply.run_transaction(self.world, approved, plan.digest(plan.canonical_json(approved)),
                                     self.hist, self.sha, self.jar, self.output)


class HubFurnitureTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='arcana-hub-furniture-test-')
        self.addCleanup(self.temp.cleanup)
        self.f = Fixture(Path(self.temp.name).resolve())
        for target in ('plan_hub_furniture.PAPER_ZIP', 'apply_hub_furniture.PAPER_ZIP'):
            p = patch(target, self.f.witness)
            p.start()
            self.addCleanup(p.stop)

    def test_chair_mapping_heightmap_and_exact_uuid_rerun(self):
        self.f.chair((11, 15, -2))  # Part crosses section; the saved carrier says north, the visual says south.
        self.f.set((12, 15, -2), 'minecraft:barrier')
        self.f.set((10, 15, -2), 'minecraft:stone')
        untouched = entity('minecraft:armor_stand', 1000, (11.1, 16, -2), [], {b'Custom': string('keep')})
        self.f.current[(0, -1)].append(untouched)
        self.f.save()
        before = self.f.snapshot()
        old_chunk = plan.Terrain(self.f.world).chunk((0, -1))
        original_palette_bytes = {sy: [encode_nbt((b'', item)) for item in section.palette.data[1]]
                                  for sy, section in old_chunk.sections.items()}
        result = self.f.inspect()
        group, = result['supported']
        self.assertEqual(group['facing'], 'south')
        self.assertEqual(group['model_y'], 180)
        self.assertEqual(group['cells'][1]['after'], 'arcana:furniture/chair/up[facing=south]')
        self.assertEqual(before, self.f.snapshot())
        ledger = self.f.run(result)
        self.assertEqual((ledger['verified']['blocks'], ledger['verified']['entities_removed']), (2, 2))
        self.assertEqual(ledger['verified']['owned_barriers_replaced'], 0)
        self.assertEqual(ledger['verified']['rerun_groups'], 0)
        self.assertEqual({row['path'] for row in ledger['changed_files']}, set(before))
        actual = plan.Terrain(self.f.world)
        self.assertEqual(actual.inspect((12, 15, -2)), 'minecraft:barrier')
        self.assertEqual(actual.inspect((10, 15, -2)), 'minecraft:stone')
        chunk = actual.chunk((0, -1))
        for pos, block_id in (((11, 15, -2), 'arcana:decor/chair'),
                              ((11, 16, -2), 'arcana:furniture/chair/up')):
            self.assertEqual(actual.inspect(pos), f'{block_id}[facing=south]')
            _, sy, i = plan.address(pos)
            entries = chunk.sections[sy].palette.data[1]
            expected = compound({b'id': string(block_id), b'properties': compound({b'facing': string('south')})})
            self.assertEqual(entries[chunk.indices[sy][i]], expected)
            original_bytes = original_palette_bytes[sy]
            self.assertEqual([encode_nbt((b'', entry)) for entry in entries[:len(original_bytes)]], original_bytes)
            self.assertEqual(len(entries), len(original_bytes) + 1)
        self.assertIn(compound({b'': string('minecraft:stone')}), chunk.sections[0].palette.data[1])
        col = (14 << 4) | 11
        word, n = divmod(col, 7)
        for tag in chunk.heights.values():
            self.assertEqual((struct.unpack_from('>Q', tag.data, word * 8)[0] >> (n * 9)) & 511, 81)
        self.assertEqual(plan.world_entities(self.f.world)[1][str(uuid.UUID(int=1000))][0].data, untouched.data)
        first_pass = self.f.snapshot()
        second_plan = self.f.inspect()
        self.assertFalse(second_plan['supported'])
        self.f.output = self.f.directory / 'rerun.json'
        self.assertEqual(self.f.run(second_plan)['changed_files'], [])
        self.assertEqual(self.f.snapshot(), first_pass)

    def test_does_not_reuse_a_wrapped_property_state(self):
        self.f.chair((5, 64, 5))
        bad_state = 'arcana:decor/chair[facing=south]'
        self.f.set((6, 64, 5), bad_state)  # The fixture's default tag is the rejected string wrapper.
        self.f.save()
        before = self.f.snapshot()
        approved = self.f.inspect()
        self.assertEqual(len(approved['supported']), 1)
        with self.assertRaisesRegex(ValueError, 'not a typed native compound'):
            self.f.run(approved)
        self.assertEqual(self.f.snapshot(), before)
        self.assertFalse(self.f.output.exists())

    def test_cross_region_integrated_table_and_strict_ancestry(self):
        self.f.diagonal((511, 64, 511))
        self.f.set((508, 64, 511), 'minecraft:barrier')
        self.f.save()
        approved = self.f.inspect()
        group, = approved['supported']
        self.assertEqual(group['profile'], 'table/45_bench')
        self.assertEqual(group['entities'][2]['seat_yaw'], -135)
        self.assertIn('r.0.1.mca', group['entities'][2]['region'])
        ledger = self.f.run(approved)
        self.assertEqual(ledger['verified']['entities_removed'], 3)
        self.assertEqual(ledger['verified']['blocks'], 7)
        self.assertEqual(ledger['verified']['owned_barriers_replaced'], 1)
        self.assertGreaterEqual(len(ledger['changed_files']), 5)
        self.assertEqual(plan.Terrain(self.f.world).inspect((508, 64, 511)), 'minecraft:barrier')
        self.assertFalse((self.f.world / plan.JOURNAL).exists())

    def test_no_change_for_occupied_part_duplicate_uuid_and_missing_pdc(self):
        self.f.chair((3, 64, 3))
        self.f.set((3, 65, 3), 'minecraft:stone')
        _, hit = self.f.chair((6, 64, 6))
        hit[1].data.pop(b'BukkitValues')
        _, duplicate = self.f.chair((9, 64, 9))
        self.f.current[(0, 0)].append(entity('minecraft:armor_stand', self.f.n, (1, 64, 1), [], {}))
        self.f.chair((11, 64, 11))
        self.f.guards[(0, 0)] = [compound({b'x': number(11), b'y': number(65), b'z': number(11), b'id': string('DUMMY')})]
        self.f.save()
        before = self.f.snapshot()
        approved = self.f.inspect()
        reasons = {row['reason'] for row in approved['review']}
        self.assertFalse(approved['supported'])
        self.assertTrue(any('found minecraft:stone' in r for r in reasons))
        self.assertTrue(any('mis-typed' in r for r in reasons))
        self.assertTrue(any('duplicate current UUID' in r for r in reasons))
        self.assertTrue(any('protected block entity' in r for r in reasons))
        self.assertEqual(self.f.run(approved)['changed_files'], [])
        self.assertEqual(self.f.snapshot(), before)

    def test_multi_file_rename_error_rolls_back_everything(self):
        self.f.diagonal((511, 64, 511))
        self.f.save()
        before = self.f.snapshot()
        approved = self.f.inspect()
        real = apply.os.replace
        counter = 0

        def inject(src, dst):
            nonlocal counter
            if str(src).endswith('.new'):
                counter += 1
                if counter == 3:
                    raise OSError('injected file-rename failure')
            return real(src, dst)

        with patch('apply_hub_furniture.os.replace', side_effect=inject), self.assertRaisesRegex(OSError, 'injected'):
            self.f.run(approved)
        self.assertEqual(counter, 3)
        self.assertEqual(self.f.snapshot(), before)
        self.assertFalse(self.f.output.exists())
        self.assertFalse((self.f.world / plan.JOURNAL).exists())

    def test_cross_group_overlap_retains_both_before_writes(self):
        self.f.diagonal((511, 64, 511))
        self.f.chair((512, 64, 511))
        self.f.save()
        approved = self.f.inspect()
        self.assertFalse(approved['supported'])
        self.assertEqual(approved['review_reasons']['overlapping exclusive cell or entity ownership among candidate groups'], 2)
        self.assertFalse(self.f.run(approved)['changed_files'])

    def test_rejects_stale_region_hash_and_live_path(self):
        self.f.chair((4, 64, 4))
        self.f.save()
        approved = self.f.inspect()
        path = self.f.hub / 'region/r.0.0.mca'
        changed = bytearray(path.read_bytes())
        changed[SECTOR + 3] ^= 1
        path.write_bytes(changed)
        before = self.f.snapshot()
        with self.assertRaisesRegex(ValueError, 'preflight hash differs'):
            self.f.run(approved)
        self.assertEqual(self.f.snapshot(), before)
        self.assertFalse(self.f.output.exists())
        with self.assertRaisesRegex(ValueError, 'only the approved'):
            plan.check_world(plan.BASE / 'fabric-server/world', apply=True)
        with self.assertRaisesRegex(ValueError, 'only the approved'):
            plan.check_world(plan.BACKUP, apply=True)
        self.assertEqual(plan.check_world(self.f.world, apply=True), self.f.world)
        (self.f.world / plan.JOURNAL).mkdir()
        with self.assertRaisesRegex(ValueError, 'unfinished furniture transaction'):
            plan.check_world(self.f.world, apply=True)

    def test_cli_accepts_only_fresh_exact_candidate_plan(self):
        self.f.chair((5, 64, 5))
        self.f.save()
        plan_path = self.f.directory / 'plan.json'
        plan_args = ['--world', str(self.f.world), '--jar', str(self.f.jar), '--output', str(plan_path)]
        apply_args = ['--world', str(self.f.world), '--jar', str(self.f.jar), '--plan', str(plan_path),
                      '--ledger', str(self.f.output)]
        before = self.f.snapshot()
        with patch('builtins.print'):
            self.assertEqual(plan.main(plan_args), 0)
            orig = plan_path.read_bytes()
            plan_path.write_bytes(orig.replace(b'"model_y":180', b'"model_y":90', 1))
            self.assertEqual(apply.main(apply_args), 1)
            self.assertEqual(self.f.snapshot(), before)
            self.assertFalse(self.f.output.exists())
            plan_path.write_bytes(orig)
            self.assertEqual(apply.main(apply_args), 0)
        proof = plan.read_json(self.f.output)
        self.assertEqual(proof['verified']['groups'], 1)
        self.assertEqual(proof['jar_sha256'], plan.sha256_file(self.f.jar))
        self.assertEqual(proof['witness_scope'], plan.WITNESS_SCOPE)
        self.assertEqual(proof['plan_sha256'], plan.sha256_file(plan_path))
        self.assertEqual((self.f.world / 'session.lock').read_bytes(), b'\0')

    def test_diagonal_world_rotation_and_long_table_variant(self):
        models = plan.Models(None)
        positions = {'north': (9, 8, 10), 'east': (10, 8, 9), 'south': (11, 8, 10), 'west': (10, 8, 11)}
        for facing, first in positions.items():
            with self.subTest(facing=facing):
                cells = models.cells('table/45_bench', facing, (10, 8, 10))
                self.assertEqual(cells[1], (first, f'arcana:furniture/table/45_bench/west[facing={facing}]'))
        old = 'minecraft:prismarine_brick_stairs[facing=north,half=top,shape=outer_left,waterlogged=false]'
        saved = models.mapping[old]['name']
        self.assertEqual(models.target(saved, old), ('large_table_middle_leg', 'west', 270))


if __name__ == '__main__':
    unittest.main()
