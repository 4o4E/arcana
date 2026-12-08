"""Provenance and region transactions shared by the offline material workflow."""

from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tempfile

from apply_hub172_formal_clone import canonical_tree, hash_tree
from apply_hub_bulk_palette import assert_lock, independent, session_lock
from apply_hub_extended import fsync_directory
from plan_hub_material_static import stable_json

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / 'arcana-fabric/build'
FORMAL = ROOT / 'fabric-server/world'
HUB_REGION = 'dimensions/minecraft/witchcraft_and_wizardry/region/'
RUN = re.compile(r'fabric-hub-material-run-[a-z0-9_]+\Z')
REHEARSAL = re.compile(r'fabric-hub172-cold-copy-[a-z0-9_]+\Z')
REGION = re.compile(r'r\.-?\d+\.-?\d+\.mca\Z')
MARKER = '.arcana-hub-material-workflow'
MARKER_BYTES = b'arcana-hub-material-workflow-v1\n'
MANIFEST = 'source-world.sha256.json'
ROLE = 'hub_material_workflow_candidate'
HEX = re.compile(r'[a-f0-9]{64}\Z')
TRANSACTION = '.hub-material-transaction'
NORMALIZATION = '.hub-material-native-normalization'
PHASES = (('legacy_native_normalized', NORMALIZATION), ('rehearsal_applied', TRANSACTION))


def sha(data):
    return hashlib.sha256(data).hexdigest()


def json_bytes(value):
    return (stable_json(value) + '\n').encode('ascii')


def tree_sha(files):
    return sha(stable_json(files).encode('ascii'))


def new_file(path, data):
    with path.open('xb') as stream:
        stream.write(data)
        stream.flush()
        os.fsync(stream.fileno())


def strict_json(raw):
    def unique(pairs):
        values = dict(pairs)
        if len(values) != len(pairs):
            raise ValueError('Duplicate JSON keys in workflow data')
        return values

    return json.loads(raw, object_pairs_hook=unique)


def read_document(path):
    independent(path)
    raw = path.read_bytes()
    return strict_json(raw), sha(raw)


def artifact(path, *, fresh=False):
    path = path.absolute()
    canonical_tree(BUILD)
    if path.parent != BUILD or not re.fullmatch(r'hub-material[-a-zA-Z0-9_.]+\.json', path.name):
        raise ValueError('Reports must be named hub-material*.json directly under arcana-fabric/build')
    if fresh:
        if os.path.lexists(path):
            raise ValueError(f'Choose a fresh report filename: {path.name}')
    else:
        independent(path)
    return path


def init_rehearsal(source, proof_path):
    source = source.absolute()
    if source.name != 'world' or source.parent.parent != ROOT or not REHEARSAL.fullmatch(source.parent.name):
        raise ValueError('Rehearsal source must be a disposable cold Hub copy; live paths are never accepted')
    canonical_tree(source)
    proof_path = proof_path.absolute()
    if proof_path.parent != BUILD:
        raise ValueError('Cold proof must be directly under arcana-fabric/build')
    proof, proof_sha = read_document(proof_path)
    if ((proof.get('schema'), proof.get('status'), proof.get('disposable_world')) !=
            ('arcana-hub172-live-clone-cold-v1', 'cold_pass', source.as_posix())
            or proof.get('disposable_promotable') is not False):
        raise ValueError('Cold proof does not identify the disposable source')
    with session_lock(source, False) as lock:
        before = hash_tree(source)
        world, _ = copy_rehearsal(source, before, lock, {'cold_source_proof_sha256': proof_sha})
    return world


def copy_rehearsal(source, before, lock, evidence):
    if source.parent.parent != ROOT or not (RUN.fullmatch(source.parent.name) or REHEARSAL.fullmatch(source.parent.name)):
        raise ValueError('Not a supported independent rehearsal source')
    return copy_snapshot(source, before, lock, 'rehearsal', evidence)


def snapshot_formal():
    canonical_tree(FORMAL)
    with session_lock(FORMAL, False) as lock:
        world, _ = copy_snapshot(FORMAL, hash_tree(FORMAL), lock, 'stopped_formal', {})
    return world


def copy_snapshot(source, before, lock, purpose, evidence):
    if ('level.dat' not in before or not any(name.startswith(HUB_REGION) for name in before)):
        raise ValueError('Missing level.dat or Hub terrain in the snapshot source')
    assert_lock(source, lock)
    stage = Path(tempfile.mkdtemp(prefix='fabric-hub-material-run-', dir=ROOT))
    world = stage / 'world'
    shutil.copytree(source, world, ignore=shutil.ignore_patterns('session.lock'))
    if before != hash_tree(world) or before != hash_tree(source):
        raise ValueError('Source or copy changed during the snapshot')
    assert_lock(source, lock)
    new_file(world / 'session.lock', b'')
    manifest = json_bytes({'schema': 'arcana-hub-material-workflow-source-v1',
            'world': world.as_posix(), 'source': source.as_posix(), 'role': ROLE, 'purpose': purpose,
            'provenance': evidence, 'files': before})
    new_file(stage / MANIFEST, manifest)
    new_file(stage / MARKER, MARKER_BYTES)
    return world, sha(manifest)


def open_candidate(world):
    world = world.absolute()
    if world.name != 'world' or world.parent.parent != ROOT or not RUN.fullmatch(world.parent.name):
        raise ValueError('Expected an independent fabric-hub-material-run-*/world; no other world may be opened')
    canonical_tree(world)
    marker = world.parent / MARKER
    independent(marker)
    if marker.read_bytes() != MARKER_BYTES:
        raise ValueError('Invalid workflow marker')
    source, source_sha = read_document(world.parent / MANIFEST)
    if ((source.get('schema'), source.get('world'), source.get('role')) !=
            ('arcana-hub-material-workflow-source-v1', world.as_posix(), ROLE)
            or source.get('purpose') not in ('rehearsal', 'stopped_formal') or not isinstance(source.get('files'), dict)):
        raise ValueError('Invalid workflow source manifest')
    return world, source, source_sha


def phase_tree(world, source, source_sha):
    expected = dict(source['files'])
    for phase, directory in PHASES:
        journal = world.parent / directory
        if not os.path.lexists(journal):
            continue
        canonical_tree(journal)
        current, receipt_sha = read_document(journal / 'receipt.json')
        committed, _ = read_document(journal / 'committed.json')
        before_sha = current.get('before_world_sha256', tree_sha(source['files']))
        if (committed != {'receipt_sha256': receipt_sha} or current.get('source_manifest_sha256') != source_sha
                or current.get('world') != world.as_posix() or current.get('phase') != phase
                or current.get('schema') != 'arcana-hub-material-region-transaction-v1'
                or before_sha != tree_sha(expected)):
            raise ValueError('Uncommitted or mismatched transaction; the isolated copy is quarantined')
        for rel, pair in current['changed_regions'].items():
            if (not rel.startswith(HUB_REGION) or not REGION.fullmatch(rel.removeprefix(HUB_REGION))
                    or expected.get(rel) != pair['before']):
                raise ValueError(f'Transaction was not confined to its correct source terrain: {rel}')
            expected[rel] = pair['after']
        if tree_sha(expected) != current['after_world_sha256']:
            raise ValueError('Transaction final tree proof does not match its region records')
    return expected


@dataclass(frozen=True)
class Edit:
    path: str
    before: bytes
    after: bytes
    slots: dict


def write_regions(world, source_sha, start, edits, lock, *, phase='rehearsal_applied'):
    """Write verified region deltas; never replace a third party's changed bytes during rollback."""
    root = world.parent
    journal = root / dict(PHASES)[phase]
    if hash_tree(world) != start:
        raise ValueError('Candidate changed before transaction staging')
    assert_lock(world, lock)
    journal.mkdir(exist_ok=False)
    before_dir, after_dir = journal / 'before', journal / 'after'
    before_dir.mkdir()
    after_dir.mkdir()
    replacements, expected, regions = [], dict(start), {}
    installed = []
    try:
        for edit in edits:
            rel = edit.path
            base = rel.removeprefix(HUB_REGION)
            if (not rel.startswith(HUB_REGION) or not REGION.fullmatch(base) or rel in regions
                    or edit.before == edit.after or not edit.slots):
                raise ValueError('Invalid or duplicate isolated Hub region edit')
            original = {'bytes': len(edit.before), 'sha256': sha(edit.before)}
            current = {'bytes': len(edit.after), 'sha256': sha(edit.after)}
            if start.get(rel) != original:
                raise ValueError(f'Exact preimage differs for {rel}')
            old, new = before_dir / base, after_dir / base
            new_file(old, edit.before)
            new_file(new, edit.after)
            regions[rel] = {'before': original, 'after': current, 'slots': edit.slots}
            expected[rel] = current
            replacements.append((world / rel, old, new, regions[rel]))
        if not regions:
            raise ValueError('Nothing proved safe to apply')
        new_file(journal / 'prepared.json', json_bytes({'source_manifest_sha256': source_sha, 'regions': regions}))
        if hash_tree(world) != start:
            raise ValueError('Candidate changed while staging replacements')
        for path, old, new, entry in replacements:
            assert_lock(world, lock)
            independent(path)
            if sha(path.read_bytes()) != entry['before']['sha256'] or sha(new.read_bytes()) != entry['after']['sha256']:
                raise ValueError(f'Staged before/after hash mismatch: {path.name}')
            os.replace(new, path)
            installed.append((path, old, entry))
            fsync_directory(path.parent)
        if hash_tree(world) != expected:
            raise ValueError('Written world differs outside the authorized region list or its planned hashes')
        assert_lock(world, lock)
        receipt = {'schema': 'arcana-hub-material-region-transaction-v1', 'world': world.as_posix(),
                   'source_manifest_sha256': source_sha, 'phase': phase, 'before_world_sha256': tree_sha(start),
                   'after_world_sha256': tree_sha(expected), 'changed_regions': regions, 'promotion_authorized': False}
        raw = json_bytes(receipt)
        new_file(journal / 'receipt.json', raw)
        new_file(journal / 'committed.json', json_bytes({'receipt_sha256': sha(raw)}))
        return receipt
    except BaseException as failure:
        errors = []
        for path, old, entry in reversed(installed):
            try:
                assert_lock(world, lock)
                independent(path)
                if sha(path.read_bytes()) != entry['after']['sha256'] or sha(old.read_bytes()) != entry['before']['sha256']:
                    raise ValueError('Unexpected bytes; preserving both files')
                os.replace(old, path)
                fsync_directory(path.parent)
            except (ValueError, OSError) as problem:
                errors.append(f'{path.name}: {problem}')
        new_file(journal / 'failed.json', json_bytes({'error': str(failure), 'rollback_errors': errors}))
        raise
