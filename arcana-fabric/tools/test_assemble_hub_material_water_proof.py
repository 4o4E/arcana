"""Offline negative tests; never emit an acceptance receipt or launch Minecraft."""

from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import assemble_hub_material_water_proof as assembly


class WaterAssemblyTest(unittest.TestCase):
    JAR = 'a' * 64
    MANIFEST = assembly.MANIFEST.read_bytes()

    def body(self, lines=(), count=None):
        count = assembly.declared_suite_size(self.MANIFEST) if count is None else count
        fields = [assembly.HEADER + self.JAR,
                  f'[12:00:01] [Server thread/INFO]: {count} tests are now running at position 1, 4, -1!',
                  *lines,
                  f'[12:00:03] [Server thread/INFO]: All {count} required tests passed :)']
        return ('\r\n'.join(fields) + '\r\n').encode('utf-8')

    def footer(self, raw, **overrides):
        # Only a synthetic runner footer, never the planner's acceptance witness.
        info = dict(exit_code=0, jar_sha256=self.JAR, required_tests=assembly.RUNNER['suite_count'](raw),
                    suite_manifest_sha256=assembly.plan.digest(self.MANIFEST), log_body_sha256=assembly.plan.digest(raw))
        return (assembly.SUITE + assembly.stable_json(info | overrides) + '\n').encode('utf-8')

    def test_positive_native_summary_without_verified_runner_exit_is_not_enough(self):
        with self.assertRaisesRegex(ValueError, 'process-exit footer'):
            assembly.suite_observations(self.body(), self.JAR)

    def test_process_failure_tampering_or_wrong_jar_stops_before_publication(self):
        raw = self.body()
        for altered, pin, message in ((raw + self.footer(raw, exit_code=1), self.JAR, 'full suite footer'),
                                      (raw + self.footer(raw, log_body_sha256='0' * 64), self.JAR, 'full suite footer'),
                                      (raw + self.footer(raw), 'c' * 64, 'header')):
            with self.subTest(message=message), self.assertRaisesRegex(ValueError, message):
                assembly.suite_observations(altered, pin)

    def test_contradictory_or_cherry_picked_native_summary_is_rejected(self):
        for raw in (self.body(['[12:00:02] [Server thread/INFO]: 1 required tests failed :(']),
                    self.body().replace(b'All ', b'All 1', 1)):
            with self.assertRaisesRegex(ValueError, 'entirely positive'):
                assembly.RUNNER['suite_count'](raw)
        raw = self.body(count=12)
        with self.assertRaisesRegex(ValueError, 'all registered tests'):
            assembly.suite_observations(raw + self.footer(raw), self.JAR)

    def test_missing_repeated_or_external_positive_water_markers_are_rejected(self):
        native = '[12:00:02] [Server thread/INFO]: [STDOUT]: '
        for transcript in ([], [native + assembly.CHECK + 'side_flow'] * 2,
                           [native + assembly.CHECK + 'not_a_behavior']):
            raw = self.body(transcript)
            with self.subTest(transcript=transcript), self.assertRaisesRegex(ValueError, 'water behavior markers'):
                assembly.suite_observations(raw + self.footer(raw), self.JAR)
        raw = self.body([assembly.CHECK + 'side_flow'])
        with self.assertRaisesRegex(ValueError, 'executing native GameTests'):
            assembly.suite_observations(raw + self.footer(raw), self.JAR)

    def test_only_the_pinned_vanilla_test_is_counted(self):
        [name] = assembly.VANILLA_TESTS
        with ZipFile(assembly.RUNNER['COMMON']) as original:
            version = original.read('version.json')
            fixture = original.read(name)
        with TemporaryDirectory() as temp:
            for index, entries in enumerate(({name: fixture}, {}, {name: fixture + b' '},
                                             {name: fixture, 'data/example/test_instance/extra.json': fixture})):
                path = Path(temp) / f'fixture-{index}.jar'
                with ZipFile(path, 'w') as archive:
                    archive.writestr('version.json', version)
                    for key, value in entries.items():
                        archive.writestr(key, value)
                if index == 0:
                    self.assertEqual(assembly.stock_suite_size(path), 1)
                else:
                    with self.assertRaisesRegex(ValueError, 'pinned stock test'):
                        assembly.stock_suite_size(path)

    def test_no_overwrite_on_publication_race(self):
        with TemporaryDirectory() as temp:
            directory = Path(temp)
            staging = directory / 'staging'
            staging.mkdir()
            target = directory / 'existing.json'
            target.write_bytes(b'untouched')
            with self.assertRaises(FileExistsError):
                assembly.publish(staging, target, b'not a receipt')
            self.assertEqual(target.read_bytes(), b'untouched')


if __name__ == '__main__':
    unittest.main()
