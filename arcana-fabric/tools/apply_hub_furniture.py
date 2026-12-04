"""Apply a fresh, runtime-pinned furniture plan to an isolated Hub 1.6 candidate only.

Anvil cannot atomically rename multiple files. This tool preflights the entire batch,
backs up every original, then uses per-file atomic renames under the candidate lock.
Normal failures roll back the whole batch; an interruption leaves a durable journal
and originals. An interrupted candidate MUST NOT be started/promoted; discard it and
recreate it from a clean offline copy. No production or backup world is writable.
"""

import argparse
from collections import defaultdict
from dataclasses import dataclass
import json
import os
from pathlib import Path
import shutil
import struct
import sys
import zipfile

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
from migrate_paper_world import identity, read_json, world_lock
from migration_codec import Tag, compound, encode_nbt, string
from plan_hub_furniture import (DIMENSION, HUB, JOURNAL, PAPER_ZIP, SCHEMA, WITNESS_SCOPE, TerrainChunk, address,
                                canonical_json, check_output, check_world, checked_region, digest,
                                entity_root, historical_index, historical_witness, independent, make_plan, region_paths,
                                sha256_file, write_output)
from restore_hub_special_blocks import encode_indices, unpack_indices
from scan_hub_physical import AIR, CELLS, palette_entry, parse_state

APPLY_SCHEMA = 'arcana-hub-furniture-apply-v1'
MOD_VERSION = '1.6.0'


def current_palette_item(state):
    # The bare string branch of the 26.3 codec accepts only a block ID. A
    # state with properties must be a native compound even in a mixed list.
    canonical, name, props = parse_state(state)
    if canonical != state:
        raise ValueError(f'noncanonical furniture palette target: {state}')
    return compound({b'id': string(name),
                     b'properties': compound({key.encode('ascii'): string(value) for key, value in props.items()})})


def sync_dir(directory):
    if os.name != 'nt':
        fd = os.open(directory, os.O_RDONLY | getattr(os, 'O_DIRECTORY', 0))
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def write_bytes(path, data):
    with path.open('xb') as stream:
        stream.write(data)
        stream.flush()
        os.fsync(stream.fileno())


def slot_at(cxcz):
    cx, cz = cxcz
    return (cx & 31) + ((cz & 31) * 32)


def group_jobs(plan):
    cells = defaultdict(lambda: defaultdict(dict))
    removals = defaultdict(lambda: defaultdict(dict))
    all_uids = set()
    for group in plan['supported']:
        cell_positions = {tuple(cell['pos']) for cell in group['cells']}
        if len(cell_positions) != len(group['cells']) or tuple(group['anchor']) not in cell_positions:
            raise ValueError('duplicate cells or missing anchor in a supported group')
        for cell in group['cells']:
            p = tuple(cell['pos'])
            chunk, _, _ = address(p)
            cx, cz = chunk
            path = f'{HUB}/region/r.{cx // 32}.{cz // 32}.mca'
            if p in cells[path][slot_at(chunk)]:
                raise ValueError('non-exclusive terrain cell across supported groups')
            cells[path][slot_at(chunk)][p] = (cell['before'], cell['after'])
        for entity in group['entities']:
            key = entity['uuid']
            if not key or key in all_uids:
                raise ValueError('non-exclusive UUID across supported groups')
            all_uids.add(key)
            removals[entity['region']][slot_at(entity['chunk'])][key] = entity['sha256']
    if cells.keys() & removals.keys():
        raise ValueError('terrain and entity storage collided')
    return cells, removals


def updated_heights(terrain, jobs):
    columns = defaultdict(int)
    for (x, y, z), (before, _) in jobs.items():
        get_height = y + 1 - terrain.base
        if not 0 < get_height <= 384:
            raise ValueError('physical placement is outside the verified Hub heightmap')
        if before in AIR:
            index = ((z & 15) << 4) | (x & 15)
            columns[index] = max(columns[index], get_height)
    result = {}
    for key, tag in terrain.heights.items():
        words = [word for word, in struct.iter_unpack('>Q', tag.data)]
        for column, height in columns.items():
            word, slot = divmod(column, 7)  # 9-bit disjoint entries, 7 per packed long.
            bit = slot * 9
            old = (words[word] >> bit) & 0x1ff
            if old > 384:
                raise ValueError('original relevant cached column height is invalid')
            if height > old:
                words[word] = (words[word] & ~(0x1ff << bit)) | (height << bit)
        result[key] = b''.join(struct.pack('>Q', word) for word in words)
    return result


def edit_terrain(chunk, path, edits):
    terrain = TerrainChunk(chunk, path)
    section_edits = defaultdict(dict)
    for pos, (before, after) in edits.items():
        _, sy, i = address(pos)
        if terrain.inspect(pos) != before or not after.startswith('arcana:'):
            raise ValueError(f'terrain changed since inventory at {pos}')
        if before not in AIR and before != 'minecraft:barrier':
            raise ValueError(f'disallowed terrain removal at {pos}')
        section_edits[sy][i] = after
    new_heights = updated_heights(terrain, edits)
    for key, raw in new_heights.items():
        terrain.heights[key].data = raw
    for sy, jobs in section_edits.items():
        section = terrain.sections[sy]
        palette = section.palette.data[1]
        original = terrain.indices[sy]
        states = list(section.states)
        indices = original.copy()
        changed_indices = {}
        for i, target in sorted(jobs.items()):
            matching = [idx for idx, state in enumerate(states) if state == target]
            if len(matching) > 1:
                raise ValueError('target is duplicated in existing palette')
            value = current_palette_item(target)
            if matching:
                idx = matching[0]
                if palette[idx] != value:
                    raise ValueError(f'existing furniture palette entry is not a typed native compound: {target}')
            else:
                idx = len(palette)
                if idx >= CELLS or palette_entry(value) != target:
                    raise ValueError('could not safely extend native 26.3 palette')
                palette.append(value)
                states.append(target)
            indices[i] = idx
            changed_indices[i] = idx
        packed = encode_indices(indices, len(palette), True, len(section.states), section.packed, changed_indices)
        section.storage[section.data_key] = Tag(12, packed)
        if unpack_indices(len(palette), packed, True) != indices:
            raise ValueError('packed furniture indices failed roundtrip')
    return encode_nbt(terrain.root)


def edit_entities(chunk, path, removed):
    root, entities = entity_root(chunk, path)
    kept = []
    seen = set()
    for tag in entities:
        uid = identity(tag.data)
        if uid not in removed:
            kept.append(tag)
            continue
        if uid in seen or digest(encode_nbt((b'', tag))) != removed[uid] or b'Passengers' in tag.data:
            raise ValueError(f'mismatched exact entity UUID or contents: {uid}')
        seen.add(uid)
    if seen != removed.keys():
        raise ValueError('requested exact entity UUIDs did not all appear in the expected storage slots')
    fields = root[1].data
    fields[b'Entities'] = Tag(9, (10, kept))
    return encode_nbt(root)


def assert_unchanged_chunks(before, after, replacements, jobs, kind):
    before.verify_replacement(after, replacements)
    for slot, job in jobs.items():
        left, right = before.chunks[slot], after.chunks[slot]
        if kind == 'entities':
            old_root, old = entity_root(left, before.path)
            new_root, new = entity_root(right, after.path)
            if (old_root[0] != new_root[0] or
                    {k: v for k, v in old_root[1].data.items() if k != b'Entities'} !=
                    {k: v for k, v in new_root[1].data.items() if k != b'Entities'} or
                    [tag for tag in old if identity(tag.data) not in job] != list(new)):
                raise ValueError('reread changed unrelated entity contents or order')
        else:
            old = TerrainChunk(left, before.path)
            new = TerrainChunk(right, after.path)
            mutable = {b'sections', b'Heightmaps'}
            if (old.root[0] != new.root[0] or {k: v for k, v in old.fields.items() if k not in mutable} !=
                    {k: v for k, v in new.fields.items() if k not in mutable} or old.sections.keys() != new.sections.keys()):
                raise ValueError('reread changed unrelated terrain chunk NBT')
            old_sections = old.fields[b'sections'].data[1]
            new_sections = new.fields[b'sections'].data[1]
            checked = defaultdict(dict)
            for position, (expected_before, expected_after) in job.items():
                if old.inspect(position) != expected_before or new.inspect(position) != expected_after:
                    raise ValueError(f'reread did not verify every physical block: {position}')
                _, sy, i = address(position)
                checked[sy][i] = expected_after
            for old_tag, new_tag in zip(old_sections, new_sections, strict=True):
                sy = old_tag.data[b'Y'].value()
                if sy not in checked:
                    if old_tag != new_tag:
                        raise ValueError('reread changed an untouched section')
                    continue
                if ({k: v for k, v in old_tag.data.items() if k != b'block_states'} !=
                        {k: v for k, v in new_tag.data.items() if k != b'block_states'}):
                    raise ValueError('reread modified unrelated section metadata')
                previous, current = old.sections[sy], new.sections[sy]
                mutable = {b'palette', b'data'}
                if ({k: v for k, v in previous.storage.items() if k not in mutable} !=
                        {k: v for k, v in current.storage.items() if k not in mutable} or
                        current.palette.data[1][:len(previous.states)] != previous.palette.data[1]):
                    raise ValueError('reread modified existing palette or state metadata')
                for i, (old_index, new_index) in enumerate(zip(old.indices[sy], new.indices[sy], strict=True)):
                    if i in checked[sy]:
                        if current.palette.data[1][new_index] != current_palette_item(checked[sy][i]):
                            raise ValueError('reread furniture palette entry is not a typed native compound')
                    elif old_index != new_index:
                        raise ValueError('reread changed an unclaimed cell, including a possible barrier')
            heights = updated_heights(old, job)
            if any(new.heights[key].data != value for key, value in heights.items()):
                raise ValueError('reread cached heightmaps did not match edited columns')


@dataclass
class FileChange:
    path: Path
    relative: str
    backup: Path
    staged: Path
    kind: str
    jobs: dict
    before_sha256: str
    after_sha256: str
    changed_chunks: list

    def report(self):
        return {'path': self.relative, 'before_sha256': self.before_sha256,
                'after_sha256': self.after_sha256, 'changed_chunks': self.changed_chunks}


def snapshot_matches(world, plan):
    expected = plan['input_mca_sha256']
    entities = world / HUB / 'entities'
    if {p.relative_to(world).as_posix() for p in region_paths(entities).values()} != {
            name for name in expected if name.startswith(f'{HUB}/entities/')}:
        raise ValueError('candidate entity region set changed after preflight')
    for name, known in expected.items():
        if sha256_file(independent(world / name)) != known:
            raise ValueError(f'candidate Anvil changed after preflight: {name}')


def prepare(world, plan, cells, removals, journal):
    staged = []
    for kind, all_jobs in (('region', cells), ('entities', removals)):
        editor = edit_terrain if kind == 'region' else edit_entities
        for name, jobs in sorted(all_jobs.items()):
            path = independent(world / name)
            before = checked_region(path)
            before_hash = digest(before.data)
            if before_hash != plan['input_mca_sha256'].get(name):
                raise ValueError(f'preflight hash differs for {name}')
            replacements = {slot: editor(before.chunks[slot], path, job) for slot, job in jobs.items()}
            after_bytes = before.rebuild(replacements)
            target = journal / f'{len(staged):04d}.new'
            backup = journal / f'{len(staged):04d}.original'
            write_bytes(target, after_bytes)
            write_bytes(backup, before.data)
            # Read the staging files after flushing, before any candidate MCA is replaced.
            check = checked_region(path, target.read_bytes())
            if digest(check.data) != digest(after_bytes) or sha256_file(backup) != before_hash:
                raise ValueError(f'staged bytes are inconsistent: {name}')
            assert_unchanged_chunks(before, check, replacements, jobs, kind)
            staged.append(FileChange(path, name, backup, target, kind, jobs, before_hash,
                                     digest(after_bytes), sorted(before.chunks[slot].position for slot in jobs)))
    return staged


def verify_file(change):
    post = checked_region(change.path)
    before = checked_region(change.path, change.backup.read_bytes())
    if digest(before.data) != change.before_sha256 or digest(post.data) != change.after_sha256:
        raise ValueError(f'persisted Anvil hashes differ: {change.relative}')
    editor = edit_terrain if change.kind == 'region' else edit_entities
    replacements = {slot: editor(before.chunks[slot], before.path, job) for slot, job in change.jobs.items()}
    assert_unchanged_chunks(before, post, replacements, change.jobs, change.kind)


def run_transaction(world, plan, plan_sha, historical, witness_sha, jar, ledger_path):
    cells, removals = group_jobs(plan)
    ledger = {'schema': APPLY_SCHEMA, 'dimension': DIMENSION, 'plan_sha256': plan_sha,
              'witness_sha256': witness_sha, 'witness_scope': WITNESS_SCOPE,
              'jar_sha256': plan['jar_sha256'], 'world': str(world),
              'changed_files': [], 'remaining_review_reasons': plan['review_reasons'],
              'verified': {'groups': 0, 'blocks': 0, 'entities_removed': 0, 'owned_barriers_replaced': 0,
                           'strict_unchanged_slots': True, 'post_reread': True, 'rerun_groups': 0}}
    if not cells and not removals:
        snapshot_matches(world, plan)
        write_output(ledger_path, ledger)
        return ledger
    journal = world / JOURNAL
    journal.mkdir()
    sync_dir(world)
    keep_journal = False
    installed = []
    try:
        staged = prepare(world, plan, cells, removals, journal)
        metadata = {**ledger, 'status': 'staged-do-not-promote',
                    'changed_files': [{**job.report(), 'original': job.backup.name, 'staged': job.staged.name}
                                      for job in staged]}
        write_bytes(journal / 'transaction.json', canonical_json(metadata))
        sync_dir(journal)
        snapshot_matches(world, plan)
        if sha256_file(jar) != plan['jar_sha256'] or historical_witness(PAPER_ZIP) != witness_sha:
            raise ValueError('pinned runtime JAR or provenance changed before replacement')
        for job in staged:
            if sha256_file(independent(job.path)) != job.before_sha256:
                raise ValueError(f'candidate changed before per-file rename: {job.relative}')
            # Record before atomic rename, so rollback can restore even if an exception
            # is delivered immediately after the rename but before the next statement.
            installed.append(job)
            os.replace(job.staged, job.path)
            sync_dir(job.path.parent)
        for job in staged:
            verify_file(job)
        post = make_plan(world, historical, witness_sha, jar)
        if post['supported']:
            raise ValueError('exact post-reread planner rerun has additional nonzero work')
        post_expected = {**plan['input_mca_sha256'], **{job.relative: job.after_sha256 for job in staged}}
        # A zero rerun may no longer look up terrain for already-migrated anchors.
        # Check their files against the known post images anyway, with the complete entity set.
        snapshot_matches(world, {'input_mca_sha256': post_expected})
        removed = sum(len(job) for regions in removals.values() for job in regions.values())
        placed = sum(len(job) for regions in cells.values() for job in regions.values())
        barriers = sum(before == 'minecraft:barrier' for regions in cells.values() for job in regions.values()
                       for before, _ in job.values())
        counts_before = sum(plan['inventory'].values())
        if sum(post['inventory'].values()) != counts_before - removed:
            raise ValueError('native entity census does not match exact targeted deletions')
        ledger.update(changed_files=[job.report() for job in staged], remaining_review_reasons=post['review_reasons'])
        ledger['verified'].update(groups=len(plan['supported']), blocks=placed, entities_removed=removed,
                                  owned_barriers_replaced=barriers)
        write_output(ledger_path, ledger)
    except BaseException:
        # Journal and immutable originals remain if a file was tampered with or rollback fails.
        # Preserve evidence rather than overwriting an unexpected external write.
        for job in reversed(installed):
            try:
                current = sha256_file(independent(job.path))
                if current == job.before_sha256:
                    continue
                if current != job.after_sha256 or sha256_file(job.backup) != job.before_sha256:
                    raise ValueError(f'rollback source/current hash differs for {job.relative}')
                restore = job.backup.with_suffix('.rollback')
                write_bytes(restore, job.backup.read_bytes())
                os.replace(restore, job.path)
                sync_dir(job.path.parent)
                if sha256_file(job.path) != job.before_sha256:
                    raise ValueError(f'rollback output hash differs for {job.relative}')
            except BaseException as error:
                print(f'ROLLBACK FAILED: {error}; discard candidate {world}; journal: {journal}', file=sys.stderr)
                keep_journal = True
        raise
    finally:
        if not keep_journal:
            shutil.rmtree(journal)
            sync_dir(world)
    return ledger


def runtime_jar(path):
    path = independent(path)
    with zipfile.ZipFile(path) as jar:
        if len(jar.namelist()) != len(set(jar.namelist())):
            raise ValueError('duplicate runtime JAR entries')
        info = json.loads(jar.read('fabric.mod.json'))
        if info.get('id') != 'arcana' or info.get('version') != MOD_VERSION:
            raise ValueError(f'expected the built Arcana {MOD_VERSION} runtime JAR')
    return path


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--world', type=Path, required=True)
    parser.add_argument('--plan', type=Path, required=True)
    parser.add_argument('--jar', type=Path, required=True)
    parser.add_argument('--ledger', type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        world = check_world(args.world, apply=True)
        ledger_path = check_output(args.ledger, world)
        plan_path = independent(args.plan)
        # Configuration artifacts are operator inputs, not arbitrary live MCA paths.
        if plan_path.suffix != '.json' or args.jar.suffix != '.jar':
            raise ValueError('expected a JSON plan and a runtime JAR')
        jar = runtime_jar(args.jar)
        plan_sha = sha256_file(plan_path)
        approved = read_json(plan_path)
        if (approved.get('schema') != SCHEMA or approved.get('dimension') != DIMENSION or
                approved.get('world') != str(world) or approved.get('jar_sha256') != sha256_file(jar)):
            raise ValueError('use a fresh furniture plan pinned to this exact candidate and runtime JAR')
        historical, witness_sha = historical_index(PAPER_ZIP)
        with world_lock(world):
            if check_world(world, apply=True) != world:
                raise ValueError('candidate moved while locking')
            plan = make_plan(world, historical, witness_sha, jar)
            if sha256_file(plan_path) != plan_sha or canonical_json(plan) != canonical_json(approved):
                raise ValueError('approved plan does not match strict fresh candidate/provenance/blockstate preflight')
            ledger = run_transaction(world, plan, plan_sha, historical, witness_sha, jar, ledger_path)
        print(json.dumps(ledger['verified'], sort_keys=True))
        return 0
    except (OSError, ValueError, KeyError, TypeError, struct.error, zipfile.BadZipFile) as error:
        print(f'Hub furniture apply refused: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
