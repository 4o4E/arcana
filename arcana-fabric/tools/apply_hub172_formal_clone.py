"""Offline Hub 1.7.2 QA-clone-only cage transaction. Default: read-only preflight (python -IB)."""

import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
import gzip
import hashlib
import io
import os
from pathlib import Path
import re
import struct
import sys
from zipfile import ZipFile, BadZipFile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
import apply_hub_spawner_decorations as raw_edit
from audit_hub_unused_spawners import COMMAND_BYTES, HUB, PREVIEW, fields, members, value, walk_commands
from migration_codec import Nbt, Region, REGION, encode_nbt
from plan_hub_extended import decode_chunk, selected_cells
from scan_hub_physical import CURRENT, selected_runs, xyz
from verify_hub_no_spawners import CAGES, TARGET

ROOT = raw_edit.ROOT
BUILD = raw_edit.BUILD
JAR = 'arcana-1.7.2.jar'
JAR_SHA = '576585e3af68271b2513fbb5e9c5663e9fd02c4b237b1ef2407fb4e7a0573760'
STAGE = re.compile(r'fabric-hub172-live-qa-[a-z0-9][a-z0-9_-]*\Z')
MARKER = '.arcana-hub172-formal-clone'
MARKER_BYTES = b'arcana-hub172-formal-clone-v1\n'
SOURCE_MANIFEST = 'formal-source-sha256.json'
JOURNAL = '.arcana-hub172-cage-transaction'
SCHEMA = 'arcana-hub172-formal-clone-cages-v1'
ROLE = 'offline_verified_formal_clone'
PACKS = ['vanilla', 'arcana', 'fabric-convention-tags-v2', 'file/arcana_map_registration']
PROJECTION = 'hub172-cage-replacement-projection.json'
PROJECTION_SHA = '6edfe8d74986590d4215dc1d0db0b45d871a1cc2906f8b4014e13f8d65e0c878'
COLD = 'hub172-cold-b.json'
COLD_SHA = 'bff36c73484fc78c48a32f2d79225650ee9aa7d74af94c8d780d9fc12733e169'
GAME_LOG = 'arcana-1.7.2-samples-and-cages-b.log'
REPLAY_SHA = 'ecdb5d8f9cac177bbb5f39c4aed0200a5dc42c7b45bd192b839cb4688e11dede'
ARCHIVE = ('paper/.setup-floo/unpacked/' + 'Witchcraft and Wizardry Russian1_16_3/' * 2 +
           'datapacks/hp/data/hp/functions/cutscenes/cutscenes/sorting.mcfunction')
GUARD = 'arcana.hub-spawner-guard.mixins.json'
GUARD_CLASS = 'dev/mcharry/arcana/decor/material/spawnerdecor/guard/HubCageGuard.class'
GUARD_MIXINS = (
    'HubCageChunkMixins$LiveChunk', 'HubCageChunkMixins$GenerationWrites', 'HubCageChunkMixins$FullChunkDiskPayload',
    'HubCageCommandMixins$InputTag', 'HubCageCommandMixins$BlockPlacement', 'HubCageCommandMixins$SetBlockPreflight',
    'HubCageCommandMixins$FillPreflight', 'HubCageCommandMixins$ClonePreflight', 'HubCageCommandMixins$TemplatePreflight',
)
OLD_IDS = CAGES | {'spawner', 'mob_spawner', 'trial_spawner', 'MobSpawner'}
WATCHED = OLD_IDS | {TARGET}
ANVIL = re.compile(r'dimensions/([a-z0-9_.-]+)/([a-z0-9_.-]+)/(region|entities|poi)/([^/]+)\Z')
EXTERNAL = re.compile(r'c\.(-?\d+)\.(-?\d+)\.mcc\Z')
ERRORS = (OSError, ValueError, RuntimeError, KeyError, IndexError, TypeError, struct.error, zlib.error, BadZipFile)
independent, read, sha, stable, document = (raw_edit.independent, raw_edit.read, raw_edit.sha, raw_edit.stable, raw_edit.document)


def canonical_tree(path):
    for node in (*reversed(path.parents), path):
        independent(node, True)


def validate_world(arg, root=ROOT):
    world = Path(os.path.abspath(arg))
    if world.name != 'world' or world.parent.parent != root or not STAGE.fullmatch(world.parent.name):
        raise ValueError('only a fresh direct fabric-hub172-live-qa-*/world under the workspace is accepted')
    canonical_tree(world)
    if read(world.parent / MARKER) != MARKER_BYTES:
        raise ValueError('invalid exact formal-clone sibling marker')
    if os.path.lexists(world.parent / JOURNAL):
        raise ValueError('clone already attempted or quarantined; retain it and make a new copy rather than retry')
    return world


def hash_tree(world):
    """Same digest shape as setup-tools hash_tree; the open session lock is excluded."""
    def fail(error):
        raise error

    result = {}
    for directory, dirs, names in os.walk(world, followlinks=False, onerror=fail):
        folder = Path(directory)
        independent(folder, True)
        for name in dirs:
            independent(folder / name, True)
        for name in names:
            path = folder / name
            info = independent(path)
            if name == 'session.lock':
                if folder != world:
                    raise ValueError('unexpected nested session.lock')
                continue
            if name.startswith('.arcana-migration-') or name.startswith('.arcana-') and 'transaction' in name:
                raise ValueError(f'existing mutation/quarantine marker in the world: {path}')
            with path.open('rb') as stream:
                if not os.path.samestat(info, os.fstat(stream.fileno())):
                    raise ValueError(f'file changed while opening: {path}')
                digest = hashlib.file_digest(stream, 'sha256').hexdigest()
            final = independent(path)
            if not os.path.samestat(info, final) or (info.st_size, info.st_mtime_ns) != (final.st_size, final.st_mtime_ns):
                raise ValueError(f'file changed while hashing: {path}')
            result[path.relative_to(world).as_posix()] = {'bytes': info.st_size, 'sha256': digest}
    return result


def checked_content(path, record):
    raw = read(path)
    if record != {'bytes': len(raw), 'sha256': sha(raw)}:
        raise ValueError(f'file differs from the current bound snapshot: {path}')
    return raw


def provenance(world, root, snapshot):
    raw = read(world.parent / SOURCE_MANIFEST)
    expected = {'source': (root / 'fabric-server/world').as_posix(), 'world': world.as_posix(),
                'role': ROLE, 'jar_sha256': JAR_SHA, 'files': snapshot}
    # Compare the strict JSON form (so True is not an integer byte size).
    if stable(document(raw)) != stable(expected):
        raise ValueError('world is not byte-identical to its exact formal-copy manifest; retain it without converting')
    return sha(raw)


def artifact(world, audit):
    mods = world.parent / 'mods'
    independent(mods, True)
    if {p.name for p in mods.iterdir()} != {JAR}:
        raise ValueError('QA mods must contain only the pinned release JAR')
    raw = read(mods / JAR)
    if sha(raw) != JAR_SHA:
        raise ValueError('actual QA JAR is not the pinned Arcana 1.7.2 release')
    with ZipFile(io.BytesIO(raw)) as jar:
        names = jar.namelist()
        if len(names) != len(set(names)):
            raise ValueError('ambiguous duplicate JAR entries')
        manifest = document(jar.read('fabric.mod.json'))
        guard = document(jar.read(GUARD))
        if ((manifest['id'], manifest['version'], manifest['depends']['minecraft']) != ('arcana', '1.7.2', '26.3')
                or GUARD not in manifest['mixins'] or guard['required'] is not True
                or guard['injectors']['defaultRequire'] != 1 or guard['mixins'] != list(GUARD_MIXINS)
                or guard['package'] != 'dev.mcharry.arcana.decor.material.spawnerdecor.guard.mixin'
                or any(n.lower().startswith(('datapacks/', 'resourcepacks/', 'meta-inf/jars/')) for n in names)
                or any(n.lower().startswith('data/') and ('/hp/' in n.lower() or n.endswith('.mcfunction')) for n in names)):
            raise ValueError('the required runtime guard or expected bundled command scope is absent')
        for name in (*raw_edit.RUNTIME_CLASSES, GUARD_CLASS,
                     *(guard['package'].replace('.', '/') + '/' + m + '.class' for m in GUARD_MIXINS)):
            if not jar.read(name).startswith(b'\xca\xfe\xba\xbe'):
                raise ValueError(f'bad required release class: {name}')
        if (document(jar.read(raw_edit.BLOCKSTATE)) != {'variants': {'': {'model': TARGET}}}
                or (geometry := document(jar.read(raw_edit.MODEL))).get('elements') != [] or 'parent' in geometry):
            raise ValueError('the pinned target state must be propertyless and have no cage geometry')
        mapping = jar.read(raw_edit.ITEM_MAP)
        if sha(mapping) != audit['inputs']['native_item_map_sha256']:
            raise ValueError('packaged preview item map differs from the authored audit')
        for profile in audit['replacement_profiles'].values():
            for kind in ('item_definition', 'item_geometry'):
                asset = profile['next_real_block_profile'][kind]
                if sha(jar.read(asset['source'])) != asset['sha256']:
                    raise ValueError('packaged preview asset differs from the authored audit')
        return document(mapping)['items']


def projection_evidence(projection, groups, audit_sha):
    if (projection['schema'] != 'arcana-hub-cage-memory-projection-v1'
            or projection['plan_sha256'] != raw_edit.PLAN_SHA or projection['audit_sha256'] != audit_sha
            or projection['world_writes'] != 0 or projection['promotion_authorized'] is not False
            or projection['changed_chunks_in_memory'] != sum(map(len, groups.values()))
            or projection['verified_decorations'] != sum(len(rows) for g in groups.values() for rows in g.values())
            or set(projection['regions']) != {Path(rel).name for rel in groups}):
        raise ValueError('incomplete historical zero-cage projection')
    for rel, slots in groups.items():
        entry = projection['regions'][Path(rel).name]
        if set(entry['projected_slots']) != {str(slot) for slot in slots}:
            raise ValueError(f'historical projection slot coverage differs: {rel}')
        for slot, rows in slots.items():
            projected = entry['projected_slots'][str(slot)]
            if (projected['cells'] != len(rows) or not raw_edit.is_sha(projected['projected_sha256'])
                    or any((entry['source_sha256'], projected['before_sha256']) !=
                           (row['region_sha256'], row['chunk_raw_nbt_sha256']) for row, *_ in rows.values())):
                raise ValueError(f'historical projection does not bind the authored source slot: {rel}#{slot}')


def evidence(root, build):
    _, audit, plan_sha, audit_sha, groups, _ = raw_edit.contract(raw_edit.Policy(root, build), raw_edit.PLAN_SHA)
    cold_raw, projected_raw = (read(build / name) for name in (COLD, PROJECTION))
    if sha(cold_raw) != COLD_SHA or sha(projected_raw) != PROJECTION_SHA:
        raise ValueError('runtime receipt or archived projection digest changed')
    cold, projection = document(cold_raw), document(projected_raw)
    projection_evidence(projection, groups, audit_sha)
    game, cold_log = (read(build / name) for name in (GAME_LOG, 'hub172-cold-b.log'))
    if (cold['schema'] != 'arcana-hub17-cold-fixture-v1' or cold['jar_sha256'] != JAR_SHA
            or cold['spawner_plan_sha256'] != plan_sha or sorted(cold['verified_preview_profiles']) != sorted(audit['replacement_profiles'])
            or cold['verified_roles'] != ['static', 'spawner-decoration']
            or cold['gametest_log_sha256'] != sha(game) or cold['cold_log_sha256'] != sha(cold_log)):
        raise ValueError('cold 36-profile fixture or exact release test logs are not bound')
    test, reopened = game.decode('utf-8'), cold_log.decode('utf-8')
    if (test.splitlines()[0] != f'ARCANA_RESTORED_TEST_JAR_SHA256 {JAR_SHA}'
            or reopened.splitlines()[0] != f'ARCANA_HUB17_COLD_JAR_SHA256 {JAR_SHA}'
            or len(re.findall(r'(?m)^.*\bAll 92 required tests passed :\)[\r ]*$', test)) != 1
            or re.search(r'\b[1-9]\d* required tests failed', test)
            or not re.search(r'(?m)^.*\bARCANA_HUB_SPAWNER_DECOR_NATIVE_BLOCK_OK profiles=36[\r ]*$', test)
            or not re.search(rf'(?m)^.*\bARCANA_HUB_ARCHIVED_OWL_REPEAT_OK pair_sha256={REPLAY_SHA}[\r ]*$', test)
            or not re.search(r'(?m)^.*\bARCANA_HUB17_COLD_REOPEN_OK[\r ]*$', reopened)):
        raise ValueError('mandatory guard, archive replay, cold reopen, or 92-test success evidence is missing')
    suite = document(test.splitlines()[-1].removeprefix('ARCANA_RESTORED_TEST_SUITE_OK '))
    if (suite['exit_code'], suite['jar_sha256'], suite['required_tests']) != (0, JAR_SHA, 92):
        raise ValueError('wrong exact GameTest suite receipt')
    # Read only these two historical lines; the rest of the legacy pack is not activated or cleared.
    archive = root / ARCHIVE
    canonical_tree(archive.parent)
    lines = read(archive).decode('utf-8').splitlines()
    if sha((lines[1302] + '\n' + lines[1459]).encode('utf-8')) != REPLAY_SHA:
        raise ValueError('the archived sorting lines are not the ones the exact JAR replayed')
    return audit, groups, projection, {'plan_sha256': plan_sha, 'audit_sha256': audit_sha,
        'archived_projection_sha256': PROJECTION_SHA, 'cold_receipt_sha256': COLD_SHA,
        'gametest_log_sha256': sha(game), 'cold_log_sha256': sha(cold_log), 'sorting_replay_pair_sha256': REPLAY_SHA}


def saved_nbt(raw):
    return Nbt(gzip.decompress(raw) if raw.startswith(b'\x1f\x8b') else raw).root()[1]


def datapacks(world, snapshot, context):
    level = fields(fields(saved_nbt(checked_content(world / 'level.dat', snapshot['level.dat'])))[b'Data'])
    config = fields(level[b'DataPacks'])
    enabled = [tag.value() for tag in members(config[b'Enabled'], 8)]
    disabled = [tag.value() for tag in members(config[b'Disabled'], 8)]
    if enabled != PACKS or enabled != context['enabled_datapacks'] or set(enabled) & set(disabled):
        raise ValueError('active packs differ from the audited registration-only setup')
    if {p.name for p in (world / 'datapacks').iterdir()} != {'arcana_map_registration'}:
        raise ValueError('unexpected filesystem pack (including potentially activatable legacy hp)')
    expected = {row['path']: row['sha256'] for row in context['inspected_script_files'] if row['path'].startswith('datapacks/')}
    actual = {rel: r['sha256'] for rel, r in snapshot.items() if rel.startswith('datapacks/')}
    if actual != expected or set(actual) != set(context['files']['datapacks']):
        raise ValueError('the actual registration datapack content differs from the audited scripts and dimensions')
    if any(not name.startswith('hp:') for name in context['unresolved_function_references']):
        raise ValueError('unaccounted unresolved function namespace; this workflow does not clear functions')
    # Other same-save command sources are not covered by the archived Anvil command inventory.
    for rel, record in snapshot.items():
        if rel == 'level.dat' or rel.endswith('.dat') and (rel.startswith(('data/', 'playerdata/')) or '/data/' in rel):
            tag = saved_nbt(checked_content(world / rel, record))
            if next(walk_commands(tag), None) is not None:
                raise ValueError(f'uncovered stored command outside the audited Anvil files: {rel}')
            if rel.endswith('/scheduled_events.dat') and members(fields(fields(tag)[b'data'])[b'events'], 10):
                raise ValueError(f'pending function schedule is not part of the audited runtime scope: {rel}')
    return {'enabled_datapacks': enabled, 'legacy_hp_pack_present': False, 'registration_pack_files': actual,
            'historical_unresolved_function_references': context['unresolved_function_references'],
            'historical_unresolved_functions_cleared': False}


def stored_rows(rows):
    keys = ('path', 'dimension', 'chunk', 'xyz', 'nbt_path', 'command')
    return Counter(stable([row[k] for k in keys]).decode('ascii') for row in rows if 'chunk' in row)


def pending_slots(raw, position, rows):
    root = fields(Nbt(raw).root()[1])
    if b'PostProcessing' not in root:
        return
    base_y = value(root.get(b'yPos'), 3)
    if base_y is None:
        raise ValueError('cannot resolve pending PostProcessing slots without exact yPos')
    for section, tags in enumerate(members(root[b'PostProcessing'], 9)):
        for packed in members(tags, 2):
            code = packed.value()
            pos = (position[0] * 16 + (code & 15), (base_y + section) * 16 + (code >> 4 & 15),
                   position[1] * 16 + (code >> 8 & 15))
            if not 0 <= code < 4096 or pos in rows:
                raise ValueError(f'pending or malformed packed PostProcessing slot at {pos}')


def inspect_hub(payload, position, wanted, after):
    data = decode_chunk(payload, position)
    if data.version > CURRENT:
        raise ValueError('unsupported future Hub chunk format')
    blocks, by_pos = {}, defaultdict(list)
    for sy, section in data.sections.items():
        watched = {i for i, state in enumerate(section.states) if state.partition('[')[0] in WATCHED}
        for idx, runs in selected_runs(section.states, section.packed, section.padded, watched).items() if watched else ():
            for cell in selected_cells(runs):
                blocks[tuple(xyz(*position, sy, cell))] = section.states[idx]
    be_list = [data.fields[k] for k in (b'block_entities', b'TileEntities') if k in data.fields]
    if len(be_list) > 1:
        raise ValueError('ambiguous Hub block entity lists')
    for be in members(be_list[0], 10) if be_list else ():
        entry = fields(be)
        pos, kind = raw_edit.read_coord(entry), value(entry.get(b'id'), 8)
        if kind in WATCHED or pos in wanted or pos in blocks:
            if any(value(entry.get(k), 3) is None for k in (b'x', b'y', b'z')) or (pos[0] // 16, pos[2] // 16) != position:
                raise ValueError(f'invalid relevant BE coordinate or type: {pos} {kind}')
            by_pos[pos].append((kind, be))
    issues = []
    for pos in sorted(set(blocks) | set(by_pos) | wanted.keys()):
        state, entities = blocks.get(pos), by_pos.get(pos, [])
        if pos not in wanted:
            issues.append(f'{pos}: unknown cage/decoration or orphan entity ({state!r}, {[k for k, _ in entities]!r})')
        elif after:
            if (state != TARGET or len(entities) != 1 or entities[0][0] != TARGET
                    or encode_nbt((b'', entities[0][1])) != encode_nbt((b'', wanted[pos][2]))):
                issues.append(f'{pos}: expected exact propertyless decoration and typed preview, found {state!r}')
        elif state != PREVIEW or len(entities) != 1 or entities[0][0] != 'minecraft:mob_spawner':
            issues.append(f'{pos}: missing/conflicting old cage state or BE ({state!r}, {[k for k, _ in entities]!r})')
        elif raw_edit.unchanged_prestate(pos, wanted[pos][1][b'palette_entry'], [entities[0][1]]) != wanted[pos][0]['source_prestate_sha256']:
            issues.append(f'{pos}: changed exact old block-entity payload')
    return issues


def scan(world, snapshot, groups, context, after=False, overlays=None):
    """Rescan the bound save. Examine all terrain/entity Anvil payloads for relevant commands."""
    overlays = overlays or {}
    commands, issues, found, references = [], [], set(), set()
    counts = Counter()
    anvil = {}
    for rel, rec in snapshot.items():
        if Path(rel).suffix.lower() not in ('.mca', '.mcc'):
            continue
        match = ANVIL.fullmatch(rel)
        if match is None or not ((REGION if rel.endswith('.mca') else EXTERNAL).fullmatch(match[4])):
            raise ValueError(f'unrecognized Anvil path (scope cannot be established): {rel}')
        if match[3] != 'poi':  # Has no terrain/command store; covered byte-for-byte by the full manifest.
            anvil[rel] = match
    for rel, match in sorted(anvil.items()):
        if rel.endswith('.mcc'):
            continue
        ns, dim, storage, _ = match.groups()
        dimension = f'{ns}:{dim}'
        path = world / rel
        region = Region(path, raw=overlays[rel] if rel in overlays else checked_content(path, snapshot[rel]))
        if region.errors:
            raise ValueError(f'{rel}: conflicting or unreadable Anvil slots: {region.errors[:5]}')
        selected = groups.get(rel, {})
        if selected.keys() - region.chunks.keys():
            raise ValueError(f'{rel}: missing expected cage chunk slots {sorted(selected.keys() - region.chunks.keys())}')
        hub_terrain = dimension == HUB and storage == 'region'
        for slot, chunk in region.chunks.items():
            if chunk.external:
                name = f'c.{chunk.position[0]}.{chunk.position[1]}.mcc'
                external = (Path(rel).parent / name).as_posix()
                if external not in anvil or external in references:
                    raise ValueError(f'{rel}: missing or ambiguous external Anvil payload {name}')
                checked_content(world / external, snapshot[external])
                references.add(external)
            payload = chunk.payload(path)
            if hub_terrain:
                counts['hub_chunks'] += 1
                # ASCII IDs are contiguous in raw MUTF-8. Include the legacy numeric Blocks key
                # rather than claiming absence just because that format has no textual cage ID.
                if slot in selected or b'spawner' in payload or b'MobSpawner' in payload or b'\x07\x00\x06Blocks' in payload:
                    wanted = selected.get(slot, {})
                    issues.extend(inspect_hub(payload, chunk.position, wanted, after))
                    found.update(wanted)
            if any(key in payload for key in COMMAND_BYTES):
                root = Nbt(payload).root()[1]
                chunk_fields = fields(root)
                for nbt_path, text in walk_commands(root):
                    origin = None
                    if len(nbt_path) == 3 and nbt_path[0] == 'block_entities':
                        be = members(chunk_fields[b'block_entities'], 10)[nbt_path[1]]
                        p = tuple(value(fields(be).get(k), 3) for k in (b'x', b'y', b'z'))
                        if None not in p:
                            origin = p
                    commands.append(dict(path=rel, dimension=dimension, chunk=chunk.position, xyz=origin,
                                         nbt_path=nbt_path, command=text))
    if references != {rel for rel in anvil if rel.endswith('.mcc')}:
        raise ValueError('unreferenced external Anvil files make the scan ambiguous')
    expected = {p for slots in groups.values() for rows in slots.values() for p in rows}
    issues += [f'{p}: expected cage slot not scanned' for p in sorted(expected - found)]
    if not counts['hub_chunks'] or issues:
        raise ValueError(f'retained without accepting migration: {len(issues)} Hub issues; ' + '; '.join(issues[:20]))
    actual = stored_rows(commands)
    audited = stored_rows(context['commands'])
    if actual != audited:
        raise ValueError(f'active saved command content differs from audit: {sum((audited - actual).values())} missing/changed, '
                         f'{sum((actual - audited).values())} new/changed; no function clearance inferred')
    return {'hub_chunks': counts['hub_chunks'], 'confirmed_cells': len(found), 'stored_commands': sum(actual.values()),
            'stored_commands_sha256': sha(stable(actual)), 'verified_zero_cages': after}


@dataclass
class Mutation:
    source: Region
    cooked: bytes
    changed: dict
    bound: dict
    ledger: dict


def compile_regions(world, snapshot, groups, projection, item_map):
    results = {}
    for rel, slots in sorted(groups.items()):
        historical = projection['regions'][Path(rel).name]
        path = world / rel
        current = Region(path, raw=checked_content(path, snapshot[rel]))
        if current.errors:
            raise ValueError(f'{rel}: invalid current Anvil slots')
        bound, changed, ledger = {}, {}, {}
        for slot, rows in slots.items():
            chunk = current.chunks[slot]
            if chunk.external:
                raise ValueError(f'{rel}#{slot}: selected external chunk is not supported')
            original = chunk.payload(path)
            chunk_sha, region_sha = sha(original), snapshot[rel]['sha256']
            pending_slots(original, chunk.position, rows)
            rebound = {pos: (dict(row, region_sha256=region_sha, chunk_raw_nbt_sha256=chunk_sha), *rest)
                       for pos, (row, *rest) in rows.items()}
            try:
                edited = raw_edit.change_chunk(original, chunk.position, rebound, item_map)
            except (ValueError, KeyError) as exc:
                raise ValueError(f'{rel}#{slot} retained: {exc}') from exc
            raw_edit.verify_chunk(original, edited, rebound)
            prior = historical['projected_slots'][str(slot)]
            result_sha = sha(edited)
            if chunk_sha == prior['before_sha256'] and result_sha != prior['projected_sha256']:
                raise ValueError(f'{rel}#{slot}: matching historical input gave a different projection')
            bound[slot], changed[slot] = rebound, edited
            ledger[str(slot)] = {'before_sha256': chunk_sha, 'after_sha256': result_sha,
                                 'historical_chunk_sha256': prior['before_sha256'], 'cells': len(rows)}
        cooked = raw_edit.region_bytes(current, changed)
        raw_edit.assert_region(current, cooked, changed, bound)
        results[rel] = Mutation(current, cooked, changed, bound, ledger)
    if not results:
        raise ValueError('empty migration is not a valid cage transaction')
    return results


def check_clone(world, lock, source_sha):
    canonical_tree(world)
    raw_edit.guard_lock(world, lock)
    if read(world.parent / MARKER) != MARKER_BYTES or sha(read(world.parent / SOURCE_MANIFEST)) != source_sha:
        raise ValueError('clone identity changed after preflight')
    mods = world.parent / 'mods'
    independent(mods, True)
    if {p.name for p in mods.iterdir()} != {JAR} or sha(read(mods / JAR)) != JAR_SHA:
        raise ValueError('QA mods changed after preflight')


def restore(world, before, installed):
    errors = []
    for path, backup, old, new in reversed(installed):
        try:
            canonical_tree(path.parent)
            current = sha(read(path))
            if current == old['sha256']:
                continue
            if current != new['sha256']:
                raise ValueError('unexpected third-party bytes, left untouched')
            raw = checked_content(backup, old)
            temp = backup.with_suffix('.restore')
            raw_edit.write_new(temp, raw)
            os.replace(temp, path)
            raw_edit.flush_dir(path.parent)
        except ERRORS as exc:
            errors.append(f'{path}: {exc}')
    try:
        if hash_tree(world) != before:
            errors.append('rollback world differs from the before manifest')
    except ERRORS as exc:
        errors.append(f'rollback inventory unavailable: {exc}')
    return errors


def commit(world, tx, lock, source_sha, snapshot, mutations, groups, context, receipt, hook=None):
    expected = dict(snapshot)
    staged, installed = [], []
    ledger = {}
    published = False
    try:
        for idx, (rel, mutation) in enumerate(mutations.items()):
            dest = world / rel
            front, back = tx / f'{idx}.before', tx / f'{idx}.after'
            expected[rel] = {'bytes': len(mutation.cooked), 'sha256': sha(mutation.cooked)}
            raw_edit.write_new(front, mutation.source.data)
            raw_edit.write_new(back, mutation.cooked)
            staged.append((rel, dest, front, back))
            ledger[rel] = {'before': front.name, 'after': back.name, 'before_sha256': snapshot[rel]['sha256'],
                           'after_sha256': expected[rel]['sha256'], 'slots': mutation.ledger}
        raw_edit.write_new(tx / 'regions.json', stable(ledger) + b'\n')
        if hash_tree(world) != snapshot:
            raise ValueError('clone drifted while preparing region backups')
        raw_edit.state_file(tx, 'prepared')
        check_clone(world, lock, source_sha)
        for rel, path, backup, candidate in staged:
            raw_edit.guard_lock(world, lock)
            canonical_tree(path.parent)
            independent(tx, True)
            checked_content(path, snapshot[rel])
            checked_content(backup, snapshot[rel])
            checked_content(candidate, expected[rel])
            installed.append((path, backup, snapshot[rel], expected[rel]))
            os.replace(candidate, path)
            raw_edit.flush_dir(path.parent)
            if hook is not None:
                hook(rel)
        for rel, path, backup, _ in staged:
            mutation = mutations[rel]
            opened = checked_content(path, expected[rel])
            original = Region(path, raw=checked_content(backup, snapshot[rel]))
            raw_edit.assert_region(original, opened, mutation.changed, mutation.bound)
        rescanned = scan(world, expected, groups, context, after=True)
        if hash_tree(world) != expected:
            raise ValueError('on-disk world after rescan differs outside the authorized region mutations')
        check_clone(world, lock, source_sha)
        result = dict(receipt, status='verified_qa_only', **rescanned, journal=tx.as_posix(),
                      after_world_manifest_sha256=sha(stable(expected)), regions_ledger_sha256=sha(stable(ledger) + b'\n'))
        raw_edit.write_new(tx / 'receipt.json', stable(result) + b'\n')
        published = True
        raw_edit.state_file(tx, 'committed', receipt_sha256=sha(stable(result) + b'\n'))
        return result
    except BaseException as exc:
        errors = restore(world, snapshot, installed)
        if published:
            try:
                (tx / 'receipt.json').unlink()
            except OSError as err:
                errors.append(f'could not remove uncommitted receipt: {err}')
        raw_edit.state_file(tx, 'rollback_failed' if errors else 'rolled_back', error=str(exc), rollback_failures=errors)
        if errors:
            raise RuntimeError('QA clone quarantined after rollback failure: ' + '; '.join(errors)) from exc
        raise


def run(arg, apply=False, root=ROOT, build=BUILD):
    world = validate_world(arg, root)
    with raw_edit.session(world) as lock:
        validate_world(world, root)
        tx = world.parent / JOURNAL
        if apply:
            tx.mkdir()  # Permanent one-use quarantine, even if preflight fails or is interrupted.
            raw_edit.flush_dir(world.parent)
        try:
            if apply:
                raw_edit.state_file(tx, 'preparing')
            snapshot = hash_tree(world)
            source_sha = provenance(world, root, snapshot)
            audit, groups, projection, proofs = evidence(root, build)
            item_map = artifact(world, audit)
            context = audit['known_uses_and_commands']
            command_policy = datapacks(world, snapshot, context)
            before = scan(world, snapshot, groups, context)
            mutations = compile_regions(world, snapshot, groups, projection, item_map)
            if hash_tree(world) != snapshot:
                raise ValueError('the QA clone changed during preflight')
            check_clone(world, lock, source_sha)
            receipt = dict(proofs, schema=SCHEMA, world=world.as_posix(), jar_sha256=JAR_SHA,
                source_manifest_sha256=source_sha, before_world_manifest_sha256=sha(stable(snapshot)),
                promotion_authorized=False, changed_cells=before['confirmed_cells'], changed_regions=len(mutations),
                changed_chunks=sum(len(m.changed) for m in mutations.values()),
                changed_region_sha256={rel: sha(m.cooked) for rel, m in mutations.items()},
                rebound_chunks=sum(row['before_sha256'] != row['historical_chunk_sha256'] for m in mutations.values() for row in m.ledger.values()),
                runtime_scope='exact guarded JAR with unchanged active command content; not legacy command/function clearance',
                command_policy=command_policy)
            if apply:
                return commit(world, tx, lock, source_sha, snapshot, mutations, groups, context, receipt)
            overlay = {rel: m.cooked for rel, m in mutations.items()}
            projected = scan(world, snapshot, groups, context, after=True, overlays=overlay)
            if hash_tree(world) != snapshot:
                raise ValueError('the QA clone changed during projected rescan')
            check_clone(world, lock, source_sha)
            return dict(receipt, **(projected | {'verified_zero_cages': False}), status='read_only_preflight',
                        projected_zero_cages=projected['verified_zero_cages'], world_writes=0)
        except BaseException as exc:
            if apply:
                state = tx / 'state.json'
                if not state.exists() or document(read(state))['state'] in ('preparing', 'prepared'):
                    raw_edit.state_file(tx, 'retained_quarantined', error=str(exc))
            raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--world', required=True, type=Path)
    parser.add_argument('--apply', action='store_true', help='require one-use transaction and write QA clone terrain only')
    args = parser.parse_args()
    try:
        print(stable(run(args.world, args.apply)).decode('ascii'))
    except ERRORS as exc:
        parser.exit(2, f'Hub 1.7.2 QA cage transaction refused: {exc}\n')


if __name__ == '__main__':
    main()
