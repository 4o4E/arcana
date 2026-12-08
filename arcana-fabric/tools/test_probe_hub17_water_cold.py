"""Offline cold-probe tests. No Java, gameplay server, or acceptance receipt is produced."""

from collections import Counter, defaultdict
from contextlib import redirect_stderr
import io
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import threading
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from migration_codec import compound, encode_nbt, number, string
import probe_hub17_water_cold as cold
from scan_hub_physical import parse_state
from test_scan_hub_physical import list_section, longs, object_state, position, tags


def native_fixture(block, *, resaved=False):
    sections = defaultdict(dict)
    ticks = []
    for pos, (level, _) in cold.FIXTURES.items():
        sections[pos[1] // 16][pos] = cold.state(block, level) if level else block
        tick = position(*pos, i='minecraft:flowing_water' if level else 'minecraft:water')
        tick.data.update({b't': number(5), b'p': number(0)})
        ticks.append(tick)
    for pos, block_state in cold.NEIGHBORS.items():
        sections[pos[1] // 16][pos] = block_state
    if resaved:
        sections[cold.SENTINEL[1] // 16][cold.SENTINEL] = cold.REWRITTEN
    raw_sections = []
    for y, cells in sections.items():
        slots = [0] * 4096
        entries = ['minecraft:air', *dict.fromkeys(cells.values())]
        mixed = any('[' in raw for raw in entries)
        palette = []
        for raw in entries:
            _, ident, props = parse_state(raw)
            tag = object_state(ident, props) if props else string(ident)
            palette.append(compound({b'': tag}) if mixed and tag.kind == 8 else tag)
        for (x, pos_y, z), state in cells.items():
            slots[(pos_y % 16) * 256 + (z % 16) * 16 + x % 16] = entries.index(state)
        raw_sections.append(list_section(palette, longs(slots, cold.plan.packed_width(len(entries)), True), sy=y))
    return encode_nbt((b'', compound({b'xPos': number(cold.CHUNK[0]), b'zPos': number(cold.CHUNK[1]),
                                     b'DataVersion': number(5023), b'Status': string('minecraft:full'),
                                     b'sections': tags(10, *raw_sections), b'fluid_ticks': tags(10, *ticks)})))


class WaterColdFixtureTest(unittest.TestCase):
    def test_converts_every_approved_wire_through_the_water_planner(self):
        original = native_fixture(cold.plan.SOURCE)
        converted, source, wire, controls, ticks = cold.prepare_conversion(original)
        after, after_wires, after_controls, after_ticks = cold.observe(converted, cold.plan.TARGET, check_wires=True)
        self.assertEqual({state: after[pos] for pos, state in source.items()},
                         dict(zip(cold.plan.exact_states(cold.plan.SOURCE), cold.plan.exact_states(cold.plan.TARGET))))
        self.assertEqual(Counter(wire.values()), {cold.EXPLICIT: 16, cold.SCALAR: 1, cold.WRAPPED: 1})
        self.assertEqual((wire, controls, ticks), (after_wires, after_controls, after_ticks))
        self.assertEqual(cold.fixture_chunk(original).fields[b'fluid_ticks'], cold.fixture_chunk(converted).fields[b'fluid_ticks'])
        _, _, saved_controls, saved_ticks = cold.observe(native_fixture(cold.plan.TARGET, resaved=True),
                                                        cold.plan.TARGET, sentinel=cold.REWRITTEN)
        self.assertEqual((saved_controls, saved_ticks), (controls, ticks))
        with self.assertRaisesRegex(ValueError, 'wrong persisted save sentinel'):
            cold.observe(converted, cold.plan.TARGET, sentinel=cold.REWRITTEN)

    def test_fails_closed_for_wrong_saved_id_level_wire_or_neighbor(self):
        source = native_fixture(cold.plan.SOURCE)
        with self.assertRaisesRegex(ValueError, 'wrong persisted water ID/level'):
            cold.observe(source, cold.plan.TARGET)
        with self.assertRaisesRegex(ValueError, 'wrong persisted explicit_5023_all_levels'):
            cold.observe(source, cold.plan.SOURCE, check_wires=True)
        for pos, bad, error in ((next(p for p, fixture in cold.FIXTURES.items() if fixture[0] == 15),
                                 object_state(cold.plan.SOURCE, {'level': '3'}), 'wrong persisted water ID/level'),
                                (next(iter(cold.NEIGHBORS)), compound({b'': string('minecraft:stone')}),
                                 'wrong persisted vanilla neighbor')):
            chunk = cold.fixture_chunk(source)
            section, slot, _ = cold.cell(chunk, pos)
            cold.plan.palette_items(section.tag)[slot] = bad
            with self.subTest(pos=pos), self.assertRaisesRegex(ValueError, error):
                cold.prepare_conversion(encode_nbt(chunk.root))

    def test_fails_closed_for_missing_scheduled_native_tick_or_protection(self):
        source = native_fixture(cold.plan.SOURCE)
        chunk = cold.fixture_chunk(source)
        chunk.fields[b'fluid_ticks'].data[1].pop()
        with self.assertRaisesRegex(ValueError, 'expected exactly one native'):
            cold.prepare_conversion(encode_nbt(chunk.root))
        chunk = cold.fixture_chunk(source)
        chunk.fields[b'block_ticks'] = tags(10, position(*next(iter(cold.FIXTURES)), i=cold.plan.SOURCE))
        with self.assertRaisesRegex(ValueError, 'did not convert precisely'):
            cold.prepare_conversion(encode_nbt(chunk.root))

    def test_child_output_cannot_become_the_acceptance_marker(self):
        console = cold.WaterConsole.__new__(cold.WaterConsole)
        console.lock, console.log = threading.Lock(), io.StringIO()
        console.record(cold.MARKER + '{}\u2028' + cold.MARKER + '{}')
        self.assertFalse(any(line.startswith(cold.MARKER) for line in console.log.getvalue().splitlines()))

    def test_release_checks_exact_patch_name_manifest_map_and_hash(self):
        def release(path, version, *, minecraft='26.3', mapping=None):
            mapping = mapping if mapping is not None else {'sources': {cold.plan.SOURCE: cold.plan.TARGET}}
            with ZipFile(path, 'w') as jar:
                jar.writestr('fabric.mod.json', cold.stable_json({'id': 'arcana', 'version': version,
                                                                  'depends': {'minecraft': minecraft}}))
                jar.writestr(cold.plan.MAP_ENTRY, cold.stable_json(mapping))
            return cold.sha256(path), cold.plan.digest(cold.stable_json(mapping).encode('utf-8'))

        with TemporaryDirectory() as temp:
            base = Path(temp).resolve()
            old, current = (base / f'arcana-{v}.jar' for v in ('1.7.0', '1.7.2'))
            old_sha, old_map = release(old, '1.7.0')
            sha, map_sha = release(current, '1.7.2')
            self.assertEqual(cold.inspect_release(old, old_sha), old_map)
            self.assertEqual(cold.inspect_release(current, sha, '1.7.2'), map_sha)
            for version in ('1.8.0', '1.7.02', '1.7.2-rc.1', '1.7.2+dev', '1.7.2٢'):
                with self.subTest(version=version), self.assertRaisesRegex(ValueError, 'exact arcana-<version>'):
                    cold.inspect_release(current, sha, version)
            with self.assertRaisesRegex(ValueError, 'exact arcana-<version>'):
                cold.inspect_release(current, sha)  # no implicit guessing of nondefault version
            sources = base / 'arcana-1.7.2-sources.jar'
            sources.write_bytes(current.read_bytes())
            with self.assertRaisesRegex(ValueError, 'exact arcana-<version>'):
                cold.inspect_release(sources, sha, '1.7.2')
            with self.assertRaisesRegex(ValueError, 'SHA-256 pin'):
                cold.inspect_release(current, old_sha, '1.7.2')
            for version, minecraft, mapping in (('1.7.0', '26.3', None), ('1.7.2', '26.2', None),
                                                 ('1.7.2', '26.3', {'sources': {}})):
                sha, _ = release(current, version, minecraft=minecraft, mapping=mapping)
                with self.subTest(version=version, minecraft=minecraft, mapping=mapping), \
                        self.assertRaisesRegex(ValueError, 'exact Arcana 1.7.2 water-only mapping'):
                    cold.inspect_release(current, sha, '1.7.2')

    def test_cli_passes_requested_release_to_verification_staging_and_exercise(self):
        with TemporaryDirectory() as temp, redirect_stderr(io.StringIO()):
            base = Path(temp).resolve()
            jar, log = base / 'arcana-1.7.2.jar', base / 'failure.log'
            jar.touch()
            with (patch.multiple(cold, JAVA=jar), patch.object(cold, 'artifact', return_value=log),
                  patch.object(cold, 'free_port'), patch.object(cold, 'inspect_release') as verify,
                  patch.object(cold, 'stage', return_value=jar) as stage,
                  patch.object(cold, 'exercise', side_effect=RuntimeError('stop before boot')) as exercise):
                self.assertEqual(cold.main(['--jar', str(jar), '--jar-sha256', '0' * 64, '--log', str(log),
                                            '--arcana-version', '1.7.2']), 1)
            verify.assert_called_once_with(jar, '0' * 64, '1.7.2')
            self.assertEqual(stage.call_args.kwargs['arcana'], '1.7.2')
            self.assertEqual(exercise.call_args.kwargs['arcana_version'], '1.7.2')
            self.assertNotIn(cold.MARKER, log.read_text(encoding='utf-8'))

    def test_failed_exercise_leaves_no_acceptance_marker(self):
        with TemporaryDirectory() as temp, redirect_stderr(io.StringIO()):
            base = Path(temp).resolve()
            jar, log = base / 'test.jar', base / 'failure.log'
            jar.touch()
            with (patch.multiple(cold, JAVA=jar), patch.object(cold, 'artifact', return_value=log),
                  patch.object(cold, 'free_port'), patch.object(cold, 'inspect_release'),
                  patch.object(cold, 'stage', return_value=jar),
                  patch.object(cold, 'exercise', side_effect=RuntimeError('cold reopen failed'))):
                self.assertEqual(cold.main(['--jar', str(jar), '--jar-sha256', '0' * 64, '--log', str(log)]), 1)
            self.assertNotIn(cold.MARKER, log.read_text(encoding='utf-8'))


if __name__ == '__main__':
    unittest.main()
