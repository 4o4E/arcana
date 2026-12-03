"""Run with python -I tools/tests/test_install_client_mod.py [--gradle /path/to/gradle]."""

import argparse
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[2]
sys.dont_write_bytecode = True
SPEC = importlib.util.spec_from_file_location("installer", ROOT / "tools/install_client_mod.py")
installer = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(installer)
GRADLE = None


def fabric(mod_id="arcana", minecraft="26.3", **extra):
    return json.dumps(dict(id=mod_id, schemaVersion=1, version="1.0.0", depends={"minecraft": minecraft}, **extra))


def jar(path, *entries, contents="build"):
    with ZipFile(path, "w") as archive:
        for kind, descriptor in entries:
            archive.writestr(kind, descriptor)
        archive.writestr("fixture.class", contents)
    return path


class InstallerTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.home = Path(self.temp.name)
        self.mods = self.home / "mods"
        self.mods.mkdir()
        self.backups = self.home / "mod-backups"
        self.production = jar(self.home / "arcana-1.0.0.jar", (installer.FABRIC, fabric()))
        self.target = self.mods / self.production.name

    def install(self):
        return installer.install(self.production, self.mods, "arcana")

    def test_moves_only_owned_jars_and_preserves_backups_and_no_op(self):
        old = jar(self.mods / "custom filename.jar", (installer.FABRIC, fabric()))
        neo = jar(self.mods / "old-neoforge.jar", (installer.NEOFORGE,
                  '[[mods]]\nmodId="arcana"\n[[dependencies.arcana]]\nmodId="minecraft"\n'))
        unrelated = [
            jar(self.mods / "arcana-looking.jar", (installer.FABRIC, fabric("renwu"))),
            jar(self.mods / "neoforge-dependency.jar", (installer.NEOFORGE,
                '[[mods]]\nmodId="other"\n[[dependencies.other]]\nmodId="arcana"\n')),
            jar(self.mods / "multi-neoforge.jar", (installer.NEOFORGE,
                '[[mods]]\nmodId="arcana"\n[[mods]]\nmodId="other"\n')),
            jar(self.mods / "dual-loader.jar", (installer.FABRIC, fabric("other")),
                (installer.NEOFORGE, '[[mods]]\nmodId="other"\n')),
            jar(self.mods / "multi-fabric.jar", (installer.FABRIC, fabric("other", provides=["third"]))),
            jar(self.mods / ".inactive.jar", (installer.FABRIC, fabric())),
            jar(self.mods / "uppercase.JAR", (installer.FABRIC, fabric())),
            jar(self.mods / "unknown.jar"),
        ]
        disabled = self.mods / "arcana.jar.disabled"
        disabled.write_bytes(old.read_bytes())
        all_digests = {path: installer.sha256(path) for path in [old, neo, disabled, *unrelated]}

        self.assertIn("Installed", self.install())
        self.assertEqual(set(self.mods.iterdir()), {self.target, disabled, *unrelated})
        self.assertEqual(installer.sha256(self.target), installer.sha256(self.production))
        for path in [disabled, *unrelated]:
            self.assertEqual(all_digests[path], installer.sha256(path))
        [backup] = list((self.backups / "arcana").iterdir())
        self.assertEqual({p.name for p in backup.iterdir()}, {old.name, neo.name})
        for path in (old, neo):
            self.assertEqual(all_digests[path], installer.sha256(backup / path.name))

        before = self.target.stat()
        self.assertIn("Unchanged", self.install())
        self.assertEqual(before.st_mtime_ns, self.target.stat().st_mtime_ns)
        self.assertTrue(os.path.samestat(before, self.target.stat()))
        self.assertEqual(list((self.backups / "arcana").iterdir()), [backup])

    def test_conflicting_same_name_never_mutates_mods(self):
        blocker = self.mods / self.production.name.upper()
        legacy = jar(self.mods / "old.jar", (installer.FABRIC, fabric()))
        for declaration in ((installer.FABRIC, fabric("renwu")), (installer.FABRIC, "bad JSON"),
                            (installer.NEOFORGE, '[[mods]]\nmodId="arcana"\n[[mods]]\nmodId="other"\n')):
            with self.subTest(declaration=declaration):
                jar(blocker, declaration)
                snapshot = {p.name: p.read_bytes() for p in (blocker, legacy)}
                with self.assertRaisesRegex(installer.InstallError, "name conflicts"):
                    self.install()
                self.assertEqual(snapshot, {p.name: p.read_bytes() for p in self.mods.iterdir()})
                self.assertFalse(self.backups.exists())

    def test_ambiguous_fabric_claims_refuse_install_without_moving_any_jar(self):
        blocker = self.mods / "different-name.jar"
        old = jar(self.mods / "old.jar", (installer.FABRIC, fabric()))
        for declarations in (
            ((installer.FABRIC, fabric(jars=[{"file": "other.jar"}])),),
            ((installer.FABRIC, fabric("other", provides=["arcana"])),),
            ((installer.FABRIC, fabric()), (installer.NEOFORGE, '[[mods]]\nmodId="other"\n')),
        ):
            with self.subTest(declarations=declarations):
                jar(blocker, *declarations)
                snapshot = {p: p.read_bytes() for p in (blocker, old)}
                with self.assertRaisesRegex(installer.InstallError, "Fabric ID arcana is claimed"):
                    self.install()
                self.assertEqual(snapshot, {p: p.read_bytes() for p in self.mods.iterdir()})
                self.assertFalse(self.backups.exists())

    def test_wrong_build_metadata_never_changes_mods(self):
        for descriptor in (fabric("renwu"), fabric(minecraft="26.2"), fabric(minecraft=">=26.3"),
                           fabric(minecraft=["26.3", "27.0"]), fabric(provides=["other"])):
            with self.subTest(descriptor=descriptor):
                jar(self.production, (installer.FABRIC, descriptor))
                with self.assertRaisesRegex(installer.InstallError, "single-ID Fabric JAR"):
                    self.install()
                self.assertEqual(list(self.mods.iterdir()), [])
                self.assertFalse(self.backups.exists())

    def test_publish_failure_rolls_back_old_jars(self):
        old = jar(self.mods / "old.jar", (installer.FABRIC, fabric()))
        original = old.read_bytes()
        real_publish = installer.publish_new

        def fail_publish(source, target):
            if target == self.target:
                raise PermissionError("simulated sharing violation")
            real_publish(source, target)

        with patch.object(installer, "publish_new", side_effect=fail_publish):
            with self.assertRaisesRegex(installer.InstallError, "previous mods preserved or restored"):
                self.install()
        self.assertEqual(list(self.mods.iterdir()), [old])
        self.assertEqual(old.read_bytes(), original)
        [backup_jar] = list(self.backups.glob("arcana/*/old.jar"))
        self.assertEqual(backup_jar.read_bytes(), original)
        self.assertFalse(list(self.home.glob(".mcharry-install-*")))

    def test_post_swap_verification_failure_restores_same_name_and_parked_jars(self):
        older = jar(self.mods / "older.jar", (installer.FABRIC, fabric()), contents="older")
        jar(self.target, (installer.FABRIC, fabric()), contents="old")
        original = {p: p.read_bytes() for p in (self.target, older)}
        real_check = installer.check_sha
        new_sha = installer.sha256(self.production)

        def fail_after_swap(path, expected):
            if path == self.target and expected == new_sha:
                real_check(path, expected)  # Prove the new build was actually swapped in.
                raise installer.InstallError("simulated post-swap failure")
            real_check(path, expected)

        with patch.object(installer, "check_sha", side_effect=fail_after_swap):
            with self.assertRaisesRegex(installer.InstallError, "previous mods preserved or restored"):
                self.install()
        self.assertEqual(original, {p: p.read_bytes() for p in self.mods.iterdir()})
        [backup] = list((self.backups / "arcana").iterdir())
        self.assertEqual(original, {p: (backup / p.name).read_bytes() for p in original})

    def test_post_swap_duplicate_fabric_claim_rolls_back_but_leaves_other_jar(self):
        old = jar(self.mods / "old.jar", (installer.FABRIC, fabric()))
        original = old.read_bytes()
        blocker = self.mods / "externally-added.jar"
        real_publish = installer.publish_new

        def add_after_publish(source, target):
            real_publish(source, target)
            if target == self.target:
                jar(blocker, (installer.FABRIC, fabric("unrelated", provides=["arcana"])))

        with patch.object(installer, "publish_new", side_effect=add_after_publish):
            with self.assertRaisesRegex(installer.InstallError, "Expected exactly one enabled JAR"):
                self.install()
        self.assertEqual(set(self.mods.iterdir()), {old, blocker})
        self.assertEqual(old.read_bytes(), original)

    def test_absent_directory_is_not_created(self):
        self.mods.rmdir()
        self.assertIn("Skipped", self.install())
        self.assertFalse(self.mods.exists())
        self.assertFalse(self.backups.exists())


class GradleFixtureTest(unittest.TestCase):
    def test_gradle_task_graph_and_configuration_cache(self):
        if not GRADLE:
            self.skipTest("pass --gradle to exercise the offline, temporary Gradle project")
        with tempfile.TemporaryDirectory(prefix="mcharry-gradle-fixture-") as folder:
            fixture = Path(folder)
            mods = fixture / "instance/mods"
            mods.parent.mkdir()
            resources = fixture / "src/main/resources"
            resources.mkdir(parents=True)
            (resources / installer.FABRIC).write_text(fabric(), encoding="utf-8")
            (fixture / "settings.gradle").write_text("rootProject.name = 'fixture'\n", encoding="utf-8")
            shared_script = (ROOT / "gradle/install-client-mod.gradle").as_posix()
            (fixture / "build.gradle").write_text(f"""
plugins {{ id 'java' }}
version = '1.0.0'
base.archivesName = 'arcana'
java {{ withSourcesJar() }}
ext.clientInstallModId = 'arcana'
apply from: '{shared_script}'
tasks.named('check') {{
    if (providers.gradleProperty('skipCheck').isPresent()) enabled = false
    if (providers.gradleProperty('failCheck').isPresent()) doLast {{ throw new GradleException('fixture check failed') }}
}}
tasks.named('assemble') {{
    if (providers.gradleProperty('failAssemble').isPresent()) doLast {{ throw new GradleException('fixture assemble failed') }}
}}
""", encoding="utf-8")

            def run(*args, fail=None, ci=False):
                env = dict(os.environ)
                env.pop("CI", None)
                if ci:
                    env["CI"] = "true"
                output = subprocess.run([
                    GRADLE, "--offline", "--no-daemon", "--console=plain", "--configuration-cache",
                    "--configuration-cache-problems=fail", "-g", str(fixture / "gradle-home"),
                    "-p", str(fixture), "build", f"-PclientModsDir={mods.as_posix()}",
                    f"-PclientInstallPython={Path(sys.executable).as_posix()}", *args,
                ], capture_output=True, text=True, encoding="utf-8", errors="replace", env=env, timeout=180)
                log = output.stdout + output.stderr
                if fail:
                    self.assertNotEqual(output.returncode, 0, log)
                    self.assertIn(fail, log)
                else:
                    self.assertEqual(output.returncode, 0, log)
                return log

            mods.mkdir()
            run("--continue", "-PfailCheck", fail="fixture check failed")
            run("--continue", "-PfailAssemble", fail="fixture assemble failed")
            run("-PskipCheck")
            run("-x", "check")
            run("-PskipClientInstall")
            run(ci=True)
            self.assertEqual(list(mods.iterdir()), [])
            self.assertFalse((mods.parent / "mod-backups").exists())
            mods.rmdir()
            run()
            self.assertFalse(mods.exists())
            mods.mkdir()
            log = run()
            self.assertIn("Reusing configuration cache", log)
            self.assertIn("Installed", log)
            [installed] = list(mods.iterdir())
            self.assertEqual(installed.name, "arcana-1.0.0.jar")
            self.assertEqual(installed.read_bytes(), (fixture / "build/libs/arcana-1.0.0.jar").read_bytes())
            log = run()
            self.assertIn("Reusing configuration cache", log)
            self.assertIn("Unchanged", log)
            self.assertFalse((mods.parent / "mod-backups").exists())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(add_help=False)
    parser.add_argument("--gradle")
    options, unittest_args = parser.parse_known_args()
    GRADLE = str(Path(options.gradle).resolve()) if options.gradle else None
    unittest.main(argv=[sys.argv[0], *unittest_args])
