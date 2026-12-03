"""Install an already verified Minecraft 26.3 Fabric build. Requires Python 3.11+."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import sys
import tempfile
import tomllib
from contextlib import contextmanager
from datetime import datetime, timezone
from zipfile import BadZipFile, ZipFile
import zlib


FABRIC = "fabric.mod.json"
NEOFORGE = "META-INF/neoforge.mods.toml"
FORGE = "META-INF/mods.toml"
MOD_ID = re.compile(r"[a-z][a-z0-9_-]{1,63}\Z")
MAX_METADATA_BYTES = 1024 * 1024


class InstallError(Exception):
    pass


def unique_json_dict(pairs):
    result = dict(pairs)
    if len(pairs) != len(result):
        raise ValueError("duplicate JSON key")
    return result


def metadata(jar):
    """Read top-level descriptors; ambiguous JARs may claim Fabric IDs but are never owned."""
    kind = descriptor = None
    claims = set()
    try:
        with ZipFile(jar) as archive:
            entries = [entry for entry in archive.infolist() if entry.filename in (FABRIC, NEOFORGE, FORGE)]
            for entry in entries:
                if entry.file_size > MAX_METADATA_BYTES:
                    continue
                try:
                    if entry.filename == FABRIC:
                        data = json.loads(archive.read(entry).decode("utf-8"), object_pairs_hook=unique_json_dict)
                        if not isinstance(data, dict):
                            continue
                        if isinstance(data.get("id"), str):
                            claims.add(data["id"])
                        if isinstance(data.get("provides"), list):
                            claims.update(value for value in data["provides"] if isinstance(value, str))
                        if len(entries) == 1:
                            kind, descriptor = FABRIC, data
                    elif entry.filename == NEOFORGE and len(entries) == 1:
                        descriptor = tomllib.loads(archive.read(entry).decode("utf-8"))
                        kind = NEOFORGE
                except (BadZipFile, ValueError, RuntimeError, EOFError, RecursionError, zlib.error):
                    continue
    except BadZipFile:
        pass
    return kind, descriptor, claims


def owns_archive(kind, descriptor, mod_id):
    if not descriptor:
        return False
    if kind == FABRIC:
        version = descriptor.get("version")
        return (descriptor.get("id") == mod_id
                and type(descriptor.get("schemaVersion")) is int and descriptor["schemaVersion"] == 1
                and isinstance(version, str) and bool(version.strip())
                and descriptor.get("provides", []) == []
                and descriptor.get("jars", []) == [])
    if kind == NEOFORGE and mod_id == "arcana":
        mods = descriptor.get("mods")
        return (isinstance(mods, list) and len(mods) == 1 and isinstance(mods[0], dict)
                and mods[0].get("modId") == "arcana")
    return False


def plain_path_mode(path):
    """Do not manage links, Windows junctions, or other filesystem reparse points."""
    info = path.lstat()
    if getattr(info, "st_file_attributes", 0) & getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0):
        return 0
    return info.st_mode


def installed_metadata(mods):
    for path in sorted(mods.iterdir()):
        if path.suffix.lower() != ".jar":
            continue
        # Fabric only loads visible files with a lowercase .jar suffix. Still
        # surface disabled entries so an exact (or case-only) collision fails.
        attributes = getattr(path.lstat(), "st_file_attributes", 0)
        enabled = (path.name.endswith(".jar") and not path.name.startswith(".")
                   and not attributes & getattr(stat, "FILE_ATTRIBUTE_HIDDEN", 0))
        info = (None, None, set())
        if enabled and stat.S_ISREG(plain_path_mode(path)):
            info = metadata(path)
        elif enabled and path.is_file():
            # The loader follows links. Consider their claims without taking
            # ownership of a link or its external target.
            _, _, claims = metadata(path)
            info = (None, None, claims)
        yield path, info


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check_sha(path, expected):
    if sha256(path) != expected:
        raise InstallError(f"SHA-256 mismatch: {path}")


def copy_verified(source, target, expected):
    with source.open("rb") as before, target.open("xb") as after:
        shutil.copyfileobj(before, after)
        after.flush()
        os.fsync(after.fileno())
    check_sha(target, expected)


@contextmanager
def installation_lock(mods):
    # Keep this lock outside the instance and never delete it while another process
    # may already have opened it. The OS releases it even if the process exits.
    key = hashlib.sha256(os.fsencode(os.path.normcase(str(mods)))).hexdigest()
    with (Path(tempfile.gettempdir()) / f"mcharry-install-{key}.lock").open("ab") as lock:
        try:
            if os.name == "nt":
                import msvcrt
                lock.seek(0)
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as error:
            raise InstallError(f"Could not lock {mods} for installation; retry after other installs finish") from error
        yield


def publish_new(source, target):
    # Atomically publish without replacing an unexpected file at a previously empty path.
    if os.name == "nt":
        os.rename(source, target)
    else:
        os.link(source, target)


def backup_old(mods, old, mod_id):
    if not old:
        return None
    root = mods.parent / "mod-backups"
    by_id = root / mod_id
    for directory in (root, by_id):
        directory.mkdir(exist_ok=True)
        if not stat.S_ISDIR(plain_path_mode(directory)):
            raise InstallError(f"Backup path is not a plain directory: {directory}")
    timestamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    backup = Path(tempfile.mkdtemp(prefix=f"{timestamp}-", dir=by_id))
    try:
        for path, digest in old.items():
            copy_verified(path, backup / path.name, digest)
    except BaseException:
        shutil.rmtree(backup, ignore_errors=True)
        raise
    return backup


def install(jar, mods, mod_id):
    if not MOD_ID.fullmatch(mod_id):
        raise InstallError(f"Invalid mod ID: {mod_id!r}")
    if not mods.exists() and not mods.is_symlink():
        return f"Skipped {mod_id}: mods directory does not exist: {mods}"
    if not stat.S_ISDIR(plain_path_mode(mods)):
        raise InstallError(f"Target is not a plain mods directory: {mods}")
    mods = mods.resolve(strict=True)
    if mods.stat().st_dev != mods.parent.stat().st_dev:
        raise InstallError(f"Cannot stage on the same filesystem outside {mods}")
    if (not jar.name.endswith(".jar") or jar.name.startswith(".")
            or not stat.S_ISREG(plain_path_mode(jar))):
        raise InstallError(f"Expected a regular production JAR with an enabled filename: {jar}")

    # Compare the staged copy with the build output; verify metadata on the bytes
    # actually being installed, not on a separate read of a mutable build file.
    digest = sha256(jar)
    with installation_lock(mods), tempfile.TemporaryDirectory(
            prefix=".mcharry-install-", dir=mods.parent, ignore_cleanup_errors=True) as work:
        stage = Path(work)
        staged_jar = stage / "new.jar"
        copy_verified(jar, staged_jar, digest)
        kind, descriptor, _ = metadata(staged_jar)
        deps = descriptor.get("depends") if descriptor else None
        if (kind != FABRIC or not owns_archive(kind, descriptor, mod_id)
                or not isinstance(deps, dict) or deps.get("minecraft") != "26.3"):
            raise InstallError(f"Expected a single-ID Fabric JAR for {mod_id} with depends.minecraft = 26.3: {jar}")

        old = {}
        target = mods / jar.name
        collision = False
        for path, (kind, descriptor, claims) in installed_metadata(mods):
            same_name = path.name.casefold() == jar.name.casefold()
            is_owned = owns_archive(kind, descriptor, mod_id)
            if same_name:
                if collision or not is_owned:
                    raise InstallError(f"Destination name conflicts with an unowned or ambiguous entry: {path}")
                collision = True
                target = path
            if mod_id in claims and not is_owned:
                raise InstallError(f"Fabric ID {mod_id} is claimed by an ambiguous or unowned JAR: {path}")
            if is_owned:
                if os.path.samefile(jar, path):
                    raise InstallError(f"Build artifact must be outside the mods directory: {jar}")
                old[path] = sha256(path)

        if old == {target: digest}:
            return f"Unchanged {target} (SHA-256 {digest})"

        backup = backup_old(mods, old, mod_id)
        if backup:
            for path, old_digest in old.items():
                print(f"Backed up {path.name} (SHA-256 {old_digest}) to {backup}", flush=True)

        parked = []
        published = False
        new_stat = staged_jar.stat()
        try:
            # Park earlier versions on the same filesystem. The common same-name
            # update is a single atomic replace instead of a remove followed by add.
            for source, old_digest in old.items():
                if source == target:
                    continue
                if not stat.S_ISREG(plain_path_mode(source)):
                    raise InstallError(f"Installed JAR changed externally: {source}")
                check_sha(source, old_digest)
                parked_path = stage / f"old-{len(parked)}.jar"
                os.replace(source, parked_path)
                parked.append((source, parked_path))
            if target in old:
                if not stat.S_ISREG(plain_path_mode(target)):
                    raise InstallError(f"Installed JAR changed externally: {target}")
                check_sha(target, old[target])
                os.replace(staged_jar, target)
            else:
                publish_new(staged_jar, target)
            published = True
            check_sha(target, digest)
            claimants = [path for path, (_, _, claims) in installed_metadata(mods) if mod_id in claims]
            if claimants != [target]:
                raise InstallError(f"Expected exactly one enabled JAR claiming Fabric ID {mod_id}: {claimants}")
        except BaseException as error:
            failures = []
            if published:
                try:
                    if not os.path.samestat(new_stat, target.lstat()):
                        raise InstallError(f"Destination changed externally; refusing to overwrite it: {target}")
                    if target in old:
                        restored = stage / "restored.jar"
                        copy_verified(backup / target.name, restored, old[target])
                        os.replace(restored, target)
                    else:
                        target.unlink()
                except (InstallError, OSError) as rollback_error:
                    failures.append(str(rollback_error))
            for original, parked_path in reversed(parked):
                try:
                    publish_new(parked_path, original)
                    check_sha(original, old[original])
                except (InstallError, OSError) as rollback_error:
                    failures.append(str(rollback_error))
            if failures:
                raise InstallError(f"Install failed: {error}; rollback incomplete: {'; '.join(failures)}; "
                                   f"verified backups: {backup}") from error
            raise InstallError(f"Install failed; previous mods preserved or restored: {error}") from error
        return f"Installed {target} (SHA-256 {digest})"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", required=True, type=Path)
    parser.add_argument("--mod-id", required=True)
    parser.add_argument("--mods-dir", required=True, type=Path)
    args = parser.parse_args()
    try:
        print(install(args.jar, args.mods_dir, args.mod_id))
    except (InstallError, OSError) as error:
        parser.exit(1, f"Client mod install: {error}\n")


if __name__ == "__main__":
    main()
