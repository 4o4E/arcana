"""One-use, receipt-gated conversion of the 1.6 spawner previews on an offline 1.7 stage only."""

import argparse
import base64
from collections import defaultdict
from contextlib import contextmanager
from copy import deepcopy
from dataclasses import dataclass
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import re
import stat
import struct
import sys
import zlib
from zipfile import ZipFile, BadZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from audit_hub_unused_spawners import (HUB, PREVIEW, FN_REF, checked, classify, fields, members,
                                       palette_name, root_bytes, typed, unchanged_prestate, value)
from migration_codec import Nbt, Region, SECTOR, Tag, decode_mutf, encode_nbt, string
from probe_hub_spawner_preview_geometry import TARGET, target_block_entity

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / 'arcana-fabric/build'
PLAN_FILE = 'hub16-spawner-static-replacement-proposal.json'
AUDIT_FILE = 'hub16-unused-spawners-audit.json'
PLAN_SHA = 'c91854754f4d19a63beeb0d23eb98325ae336bbfc1e89016e033aa9ee43d4536'
SCHEMA = 'arcana-hub17-spawner-proof-v1'
MARKER = '.arcana-hub17-spawner-candidate'
MARKER_BYTES = b'arcana-hub17-spawner-decoration-v1\n'
JOURNAL = '.arcana-hub17-spawner-transaction'
STAGE = re.compile(r'fabric-hub17-stage-[a-z0-9][a-z0-9_-]*\Z')
SHA = re.compile(r'[a-f0-9]{64}\Z')
ROLES = ('rehearsal', 'formal')
HUB_PATH = 'dimensions/minecraft/witchcraft_and_wizardry'
ITEM_MAP = 'arcana/hub-decoration-map.json'
BLOCKSTATE = 'assets/arcana/blockstates/hub_material/spawner_decoration.json'
MODEL = 'assets/arcana/models/hub_material/spawner_decoration.json'
RUNTIME = 'dev/mcharry/arcana/decor/material/spawnerdecor/'
CLIENT = 'dev/mcharry/arcana/client/decor/material/spawnerdecor/'
RUNTIME_CLASSES = tuple(RUNTIME + s + '.class' for s in ('HubSpawnerDecorations', 'HubSpawnerDecorationBlockEntity', 'HubSpawnerPreview')) + (
    CLIENT + 'HubSpawnerDecorationsClient.class', CLIENT + 'HubSpawnerDecorationRenderer.class')
GAME_CHECKS = {'block_and_be_registered', 'full_original_collision', 'typed_preview_nbt_roundtrip',
               'no_ticker_or_world_entity_spawn', 'non_command_be'}
COLD_CHECKS = {'distinct_offline_world', 'cold_reopened', 'unchanged_neighbors_and_entity_stores',
               'preview_visible_cage_invisible', 'full_original_collision'}


@dataclass(frozen=True)
class Policy:
    root: Path = ROOT
    build: Path = BUILD
    plan_sha: str = PLAN_SHA
    cells: int = 501
    profiles: int = 36


def sha(data):
    return hashlib.sha256(data).hexdigest()


def is_sha(text):
    return isinstance(text, str) and SHA.fullmatch(text) is not None


def stable(obj):
    return json.dumps(obj, sort_keys=True, separators=(',', ':'), ensure_ascii=True, allow_nan=False).encode('ascii')


def unique(pairs):
    result = {}
    for key, val in pairs:
        if key in result:
            raise ValueError(f'duplicate JSON field {key}')
        result[key] = val
    return result


def document(raw):
    def reject(value):
        raise ValueError(f'invalid JSON number {value}')
    return json.loads(raw, object_pairs_hook=unique, parse_constant=reject)


def independent(path, directory=False):
    info = path.lstat()
    if ((not stat.S_ISDIR(info.st_mode) if directory else not stat.S_ISREG(info.st_mode) or info.st_nlink != 1)
        or getattr(info, 'st_file_attributes', 0) & getattr(stat, 'FILE_ATTRIBUTE_REPARSE_POINT', 0)
        or path.resolve(strict=True) != path):
        raise ValueError(f'not an independent canonical path: {path}')
    return info


def read(path):
    before = independent(path)
    with path.open('rb') as stream:
        if not os.path.samestat(before, os.fstat(stream.fileno())):
            raise ValueError(f'input changed while opening: {path}')
        raw = stream.read()
    after = independent(path)
    if not os.path.samestat(before, after) or (before.st_size, before.st_mtime_ns) != (after.st_size, after.st_mtime_ns):
        raise ValueError(f'input changed while reading: {path}')
    return raw


def stage_path(arg, policy):
    world = Path(os.path.abspath(arg))
    if world.name != 'world' or world.parent.parent != policy.root or not STAGE.fullmatch(world.parent.name):
        raise ValueError('require a direct, isolated fabric-hub17-stage-*/world under the workspace')
    for path in (*reversed(world.parents), world):
        independent(path, True)
    guard_stage(world)
    return world


def guard_stage(world, started=False):
    if read(world / MARKER) != MARKER_BYTES:
        raise ValueError('wrong exact 1.7 spawner candidate marker bytes')
    tx = world.parent / JOURNAL
    if not started and os.path.lexists(tx):
        raise ValueError('stage already attempted; never rerun this stage')
    if started:
        independent(tx, True)


@contextmanager
def session(world):
    path = world / 'session.lock'
    before = independent(path)
    fd = os.open(path, os.O_RDWR | getattr(os, 'O_BINARY', 0) | getattr(os, 'O_NOFOLLOW', 0))
    try:
        if not os.path.samestat(before, os.fstat(fd)):
            raise ValueError('session lock identity changed')
        try:
            if os.name == 'nt':
                import msvcrt
                msvcrt.locking(fd, msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.lockf(fd, fcntl.LOCK_EX | fcntl.LOCK_NB, 1)
        except OSError as exc:
            raise ValueError('stage appears in use') from exc
        yield fd
    finally:
        os.close(fd)


def guard_lock(world, fd):
    if not os.path.samestat(os.fstat(fd), independent(world / 'session.lock')):
        raise ValueError('session lock was replaced')


def registry_match(raw, audit):
    with ZipFile(raw) as z:
        names = z.namelist()
        if len(names) != len(set(names)):
            raise ValueError('duplicate members in candidate JAR')
        manifest = document(z.read('fabric.mod.json'))
        if (manifest.get('id'), manifest.get('version'), manifest.get('depends', {}).get('minecraft')) != ('arcana', '1.7.0', '26.3'):
            raise ValueError('expected the actual Arcana 1.7.0 / Minecraft 26.3 artifact')
        for name in RUNTIME_CLASSES:
            data = z.read(name)
            if len(data) < 24 or data[:4] != b'\xca\xfe\xba\xbe':
                raise ValueError(f'invalid packaged class: {name}')
        models = document(z.read(BLOCKSTATE))
        geometry = document(z.read(MODEL))
        if models != {'variants': {'': {'model': TARGET}}} or geometry.get('elements') != [] or 'parent' in geometry:
            raise ValueError('packaged target must be propertyless with no cage geometry')
        mapping = z.read(ITEM_MAP)
        if sha(mapping) != audit['inputs']['native_item_map_sha256']:
            raise ValueError('packaged item map differs from the audited native item map')
        for profile in audit['replacement_profiles'].values():
            for name in ('item_definition', 'item_geometry'):
                asset = profile['next_real_block_profile'][name]
                if sha(z.read(asset['source'])) != asset['sha256']:
                    raise ValueError(f'packaged preview asset changed: {asset["source"]}')
        return document(mapping)['items']


def expected_xyz(seq):
    if not isinstance(seq, list) or len(seq) != 3 or any(type(v) is not int or not -(1 << 31) <= v < (1 << 31) for v in seq):
        raise ValueError('invalid exact Int xyz')
    return tuple(seq)


def decode_raw(text):
    data = base64.b64decode(text, validate=True)
    root = Nbt(data).root()
    if root[0] != b'' or encode_nbt(root) != data:
        raise ValueError('invalid lossless raw NBT envelope')
    return root[1], data


def require_plan(plan, audit, policy):
    if (plan.get('schema') != 'arcana-hub-spawner-read-only-replacement-proposal-v1' or plan.get('apply_supported') is not False
        or plan.get('world_writes') != 0 or plan.get('deletions_authorized') != 0 or plan.get('replacement_authorized') != 0 or
        audit.get('schema') != 'arcana-hub-unused-spawners-audit-v1' or not audit.get('hub_inventory_complete') or audit.get('scan_errors') or
        audit['counts']['occupied_spawner_cells'] != policy.cells or audit['counts']['spawner_block_entities'] != policy.cells or
        audit['counts']['verified_slots'] != policy.cells * 2 or audit['counts']['proven_redundant'] != 0):
        raise ValueError('expected the completed exact source-only spawner proposal and audit')
    original = {expected_xyz(i['xyz']): i for i in audit['inventory']}
    profiles = audit['replacement_profiles']
    rows = plan['coordinate_proposals']
    if (len(original) != policy.cells or len(rows) != policy.cells or len(profiles) != policy.profiles or
        set(plan['profiles']) != set(profiles) or {expected_xyz(r['xyz']) for r in rows} != set(original)):
        raise ValueError('plan does not cover every distinct audited coordinate/profile')
    source_regions = {rec['path']: rec['sha256'] for rec in audit['region_input_manifest']}
    if len(source_regions) != len(audit['region_input_manifest']) or not all(map(is_sha, source_regions.values())):
        raise ValueError('ambiguous source Anvil manifest')
    groups = defaultdict(lambda: defaultdict(dict))
    for row in rows:
        pos = expected_xyz(row['xyz'])
        x, y, z = pos
        old = original[pos]
        cx, cz = x//16, z//16
        rel = f'{HUB_PATH}/region/r.{cx//32}.{cz//32}.mca'
        slot = (cx & 31) + (cz & 31)*32
        if (row['dimension'] != HUB or row['planned_action'] != 'replace_source_cell_in_place_no_adjacent_writes' or
            old['classification'] != 'verified_visual_keep' or row['source_block_state'] != PREVIEW or
            old['block_entity_ids'] != ['minecraft:mob_spawner'] or row['source_block_entity_count'] != 1 or
            row['chunk'] != [cx, cz] or old['chunk'] != [cx, cz] or row['region'] != rel or old['region'] != rel or
            row['chunk_slot'] != slot or row['region_sha256'] != source_regions.get(rel) or not is_sha(row['chunk_raw_nbt_sha256']) or
            row['profile'] != old['profile'] or old['profile'] not in profiles or
            row['source_prestate_sha256'] != old['prestate_sha256'] or row['known_command_signals'] != old['command_signals']):
            raise ValueError(f'proposal/source coordinate mismatch: {pos}')
        source, _ = decode_raw(row['exact_source_state_and_be_nbt_base64'])
        s = fields(source)
        if set(s) != {b'palette_entry', b'block_entity'} or unchanged_prestate(pos, s[b'palette_entry'], [s[b'block_entity']]) != old['prestate_sha256']:
            raise ValueError(f'raw source prestate binding mismatch: {pos}')
        target = row['target']
        target_be, target_bytes = decode_raw(target['block_entity_nbt_base64'])
        if (target['block'] != TARGET or target['properties'] != {} or sha(target_bytes) != target['block_entity_nbt_sha256'] or
            target['typed_block_entity'] != typed(target_be)):
            raise ValueError(f'invalid exact target NBT: {pos}')
        groups[rel][slot][pos] = (row, s, target_be, old['expected_slots'], profiles[old['profile']])
    return groups, source_regions


def read_proof(directory, kind, common):
    raw = read(directory / (kind + '.json'))
    proof = document(raw)
    if any(proof.get(k) != v for k, v in dict(common, kind=kind).items()) or not is_sha(proof.get('log_sha256')):
        raise ValueError(f'wrong or unbound {kind} proof')
    trace = read(directory / (kind + '.log'))
    if sha(trace) != proof['log_sha256'] or not trace.strip():
        raise ValueError(f'{kind} original log hash differs')
    text = trace.decode('utf-8')
    if not re.search(r'(?m)^ARCANA_HUB_SPAWNER_PROOF_JAR_SHA256=' + common['jar_sha256'] + r'\r?$', text):
        raise ValueError(f'{kind} log must record the tested JAR SHA-256')
    return proof, text, sha(raw)


def required_checks(proof, required):
    if proof.get('checks') != dict.fromkeys(required, True) or any(v is not True for v in proof['checks'].values()):
        raise ValueError(f'incomplete {proof["kind"]} runtime checks')


def needs_review(context):
    unresolved = set(context['unresolved_function_references'])
    return {str(row['id']) for row in context['commands'] if row.get('flags') or row.get('coordinate_signals') or
            any(fn in unresolved for fn in FN_REF.findall(row['command']))}


def validate_review(review, expected):
    if not isinstance(review, dict) or set(review) != expected:
        raise ValueError('ambiguous command or function review coverage')
    for item in review.values():
        if not isinstance(item, dict) or item.get('disposition') not in ('no_dependency', 'compatible_without_spawner') or not isinstance(item.get('basis'), str) or len(item['basis'].strip()) < 12:
            raise ValueError('ambiguous command or function review finding')


def proofs(directory, kind, plan, audit, plan_sha, audit_sha, jar_sha, policy):
    common = {'schema': SCHEMA, 'status': 'passed', 'plan_sha256': plan_sha, 'audit_sha256': audit_sha, 'jar_sha256': jar_sha}
    out = {}
    receipt, trace, out['server_gametest'] = read_proof(directory, 'server_gametest', common)
    required_checks(receipt, GAME_CHECKS)
    server_marker = (r'(?m)^[^\r\n]*\bARCANA_HUB_SPAWNER_DECOR_(?:GAMETEST_OK|NATIVE_BLOCK_OK profiles='
                     + str(policy.profiles) + r')[ \t\r]*$')
    if (not re.search(server_marker, trace) or not re.search(r'All [1-9]\d* required tests passed', trace) or
        re.search(r'[1-9]\d* required tests failed', trace)):
        raise ValueError('actual server GameTest success and spawner marker required')
    receipt, trace, out['renderer'] = read_proof(directory, 'renderer', common)
    profile_ids = sorted(audit['replacement_profiles'])
    if (receipt.get('profile_ids') != profile_ids or type(receipt.get('cells')) is not int or receipt['cells'] != policy.cells or
        not re.search(rf'(?m)^[^\r\n]*\bARCANA_HUB_SPAWNER_DECOR_NATIVE_PREVIEW_OK profiles={policy.profiles} cells={policy.cells}\s*$', trace)):
        raise ValueError('offline renderer log/profiles do not cover the exact source')
    context = audit['known_uses_and_commands']
    review_ids = needs_review(context)
    unresolved = set(context['unresolved_function_references'])
    if review_ids or unresolved:
        receipt, trace, out['command_clearance'] = read_proof(directory, 'command_clearance', common)
        if receipt.get('commands_sha256') != sha(stable(context['commands'])):
            raise ValueError('command clearance is not bound to the exact saved commands')
        validate_review(receipt.get('command_review'), review_ids)
        validate_review(receipt.get('function_review'), unresolved)
        if 'ARCANA_HUB_SPAWNER_DECOR_COMMAND_REVIEW_OK' not in trace:
            raise ValueError('missing command clearance evidence marker')
    if kind == 'formal':
        receipt, trace, out['cold_representative'] = read_proof(directory, 'cold_representative', common)
        required_checks(receipt, COLD_CHECKS)
        rows = {tuple(r['xyz']): r for r in plan['coordinate_proposals']}
        reps = receipt.get('representatives')
        if (not is_sha(receipt.get('cold_world_manifest_sha256')) or not isinstance(reps, list) or
            len(reps) != len(profile_ids) or sorted(r['profile_id'] for r in reps) != profile_ids or
            f'ARCANA_HUB_SPAWNER_DECOR_COLD_OK profiles={policy.profiles}' not in trace):
            raise ValueError('cold proof must cover one representative of each profile')
        for rep in reps:
            row = rows.get(expected_xyz(rep['xyz']))
            if (row is None or rep['profile_id'] != row['profile'] or rep.get('block') != TARGET or
                rep.get('typed_block_entity') != row['target']['typed_block_entity']):
                raise ValueError('cold representative is not the exact planned target ABI')
    return out


def manifest(world, lock):
    def walk_error(error):
        raise error

    result = {}
    for path, dirs, files in os.walk(world, followlinks=False, onerror=walk_error):
        path = Path(path)
        independent(path, True)
        for name in dirs:
            independent(path / name, True)
        for name in sorted(files):
            sub = path / name
            rel = sub.relative_to(world).as_posix()
            if rel == 'session.lock':
                guard_lock(world, lock)
                os.lseek(lock, 0, os.SEEK_SET)
                raw = os.read(lock, 1024)
                if len(raw) != os.fstat(lock).st_size:
                    raise ValueError('unexpected session lock size')
                result[rel] = sha(raw)
            else:
                result[rel] = sha(read(sub))
    guard_lock(world, lock)
    return result


def check_inventory(before, audit_manifest):
    actual = {}
    for rel, checksum in before.items():
        p = Path(rel)
        if p.suffix.lower() in ('.mca', '.mcc') and p.parent.name.lower() in ('region', 'entities'):
            actual[rel] = checksum
    if actual != audit_manifest:
        raise ValueError('stage terrain/entity Anvil scope is not the complete frozen audit footprint')


def metadata_binding(world, context, before):
    for prefix, names in context['files'].items():
        if sorted(n for n in before if n.startswith(prefix + '/')) != sorted(names):
            raise ValueError(f'stage command/data metadata file inventory changed: {prefix}')
    for entry in context['inspected_script_files']:
        rel = entry['path']
        if not rel.startswith('arcana_source/') and before.get(rel) != entry['sha256']:
            raise ValueError(f'stage script differs from audited input: {rel}')

    def saved(rel):
        data = read(checked(world / rel, world))
        return fields(Nbt(gzip.decompress(data) if data.startswith(b'\x1f\x8b') else data).root()[1])

    level = fields(saved('level.dat')[b'Data'])
    enabled = [tag.value() for tag in members(fields(level[b'DataPacks'])[b'Enabled'], 8)]
    if enabled != context['enabled_datapacks'] or any(name.startswith('file/') and not any(
        rel.startswith('datapacks/' + name.removeprefix('file/') + '/') for rel in before) for name in enabled):
        raise ValueError('datapack activation differs from the audit or is not an inspected directory')
    for rel, val in context['typed_saved_data_and_world_metadata'].items():
        if rel == 'level.dat#Data.spawn':
            current = typed(level[b'spawn'])
        elif rel.endswith('.dat'):
            current = {'type': 'Compound', 'value': {decode_mutf(k): typed(v) for k, v in saved(rel).items()}}
        else:
            current = read(checked(world / rel, world)).decode('utf-8').replace('\r\n', '\n')
            val = val.replace('\r\n', '\n')
        if current != val:
            raise ValueError(f'saved command/region metadata changed: {rel}')


def packed_indices(storage, palette):
    original = storage.get(b'data')
    width = max(4, (len(palette) - 1).bit_length())
    per = 64 // width
    if original is None and len(palette) == 1:
        return [0] * 4096, width, None
    if original is None or original.kind != 12 or len(original.data) != ((4096 + per - 1) // per) * 8:
        raise ValueError('invalid 26.3 packed LongArray')
    words = [val for val, in struct.iter_unpack('>Q', original.data)]
    mask = (1 << width) - 1
    indices = [(words[i//per] >> (i%per * width)) & mask for i in range(4096)]
    if any(i >= len(palette) for i in indices):
        raise ValueError('corrupt palette index')
    return indices, width, words


def pack_indices(width, words, changes):
    per = 64//width
    mask = (1 << width) - 1
    if words is None:
        words = [0] * ((4096 + per - 1) // per)
    else:
        words = words.copy()
    for i, idx in changes:
        shift = i % per * width
        words[i//per] = (words[i//per] & ~(mask << shift)) | (idx << shift)
    return Tag(12, b''.join(struct.pack('>Q', word) for word in words))


def local_index(pos):
    x, y, z = pos
    return ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)


def target_entry(origin):
    if origin.kind == 8 and origin.value() == PREVIEW:
        return string(TARGET)
    if origin.kind == 10 and origin.data == {b'': string(PREVIEW)}:
        return Tag(10, {b'': string(TARGET)})
    raise ValueError('unsupported exact typed source palette entry')


def by_section(root):
    result = {}
    for section in members(root[b'sections'], 10):
        sy = value(fields(section).get(b'Y'), 1)
        if sy is None or sy in result:
            raise ValueError('ambiguous section Y')
        result[sy] = fields(section)
    return result


def read_coord(data):
    return tuple(t.value() if t is not None and t.kind in (1, 2, 3, 4) else None for t in (data.get(k) for k in (b'x', b'y', b'z')))


def change_chunk(raw, position, rows, item_map):
    if {row[0]['chunk_raw_nbt_sha256'] for row in rows.values()} != {sha(raw)}:
        raise ValueError(f'source chunk NBT hash differs: {position}')
    name, before = Nbt(raw).root()
    if encode_nbt((name, before)) != raw:
        raise ValueError('source NBT cannot round-trip byte exactly')
    after = deepcopy(before)
    root = fields(after)
    if tuple(value(root.get(k), 3) for k in (b'xPos', b'zPos', b'DataVersion')) != (*position, 5023) or root.keys() & {b'Level', b'TileEntities'}:
        raise ValueError('wrong or ambiguous 26.3 root')
    bes = members(root[b'block_entities'], 10)
    by_pos = defaultdict(list)
    for i, tag in enumerate(bes):
        p = read_coord(fields(tag))
        if None in p or (p[0]//16, p[2]//16) != position or value(fields(tag).get(b'id'), 8) == TARGET:
            raise ValueError('ambiguous, misplaced or already-converted block entity')
        by_pos[p].append(i)
    for key in (b'block_ticks', b'fluid_ticks'):
        for tick in members(root[key], 10) if key in root else ():
            p = read_coord(fields(tick))
            if None in p or p in rows:
                raise ValueError(f'ambiguous pending tick at or near a proposed cell: {p}')
    section_rows = defaultdict(dict)
    for pos, row in rows.items():
        section_rows[pos[1] // 16][pos] = row
    sections = by_section(root)
    for sy, selected in section_rows.items():
        section = sections[sy]
        if section.keys() & {b'Palette', b'BlockStates'}:
            raise ValueError('ambiguous dual palette layout')
        storage = fields(section[b'block_states'])
        palette_tag = storage[b'palette']
        palette = members(palette_tag, 8, 10)
        if not 1 <= len(palette) < 4096 or any(palette_name(e).partition('[')[0] == TARGET for e in palette):
            raise ValueError('unsupported or already-targeted palette')
        old_indices, width, words = packed_indices(storage, palette)
        edits, entries = {}, []
        for pos, (row, source, target, expected, profile) in selected.items():
            i = local_index(pos)
            state = palette[old_indices[i]]
            locations = by_pos[pos]
            if len(locations) != 1:
                raise ValueError(f'missing or duplicate block entity at {pos}')
            bi = locations[0]
            be = bes[bi]
            if (state != source[b'palette_entry'] or be != source[b'block_entity'] or
                unchanged_prestate(pos, state, [be]) != row['source_prestate_sha256'] or
                classify(pos, state, [be], expected, item_map)[0] != 'verified_visual_keep' or
                sha(root_bytes(fields(be)[b'SpawnData'])) != profile['slots'][0]['typed_spawn_payload_sha256']):
                raise ValueError(f'raw cell/BE/decoration identity changed: {pos}')
            spawn = fields(fields(be)[b'SpawnData'])[b'entity']
            stack = fields(fields(spawn)[b'equipment'])[b'mainhand']
            exact_target = target_block_entity(be, stack)
            if (sha(root_bytes(stack)) != row['source_preview_stack_nbt_sha256'] or target != exact_target or
                encode_nbt((b'', target)) != encode_nbt((b'', exact_target))):
                raise ValueError(f'target NBT does not preserve exact audited preview: {pos}')
            new_entry = target_entry(state)
            if new_entry not in entries:
                entries.append(new_entry)
            edits[i] = len(palette) + entries.index(new_entry)
            bes[bi] = target
        new_palette = palette + entries
        new_width = max(4, (len(new_palette) - 1).bit_length())
        storage[b'palette'] = Tag(9, (palette_tag.data[0], new_palette))
        if new_width == width:
            storage[b'data'] = pack_indices(width, words, edits.items())
        else:
            storage[b'data'] = pack_indices(new_width, None, ((i, edits.get(i, value)) for i, value in enumerate(old_indices)))
    updated = encode_nbt((name, after))
    verify_chunk(raw, updated, rows)
    return updated


def verify_chunk(original, replacement, rows):
    name, before_tag = Nbt(original).root()
    new_name, after_tag = Nbt(replacement).root()
    before, after = fields(before_tag), fields(after_tag)
    candidate = deepcopy(after_tag)
    restored = fields(candidate)
    bes = members(restored[b'block_entities'], 10)
    old_bes = members(before[b'block_entities'], 10)
    if name != new_name or len(bes) != len(old_bes):
        raise ValueError('chunk readback changed root name or BE length')
    verified = set()
    for i, (old, new) in enumerate(zip(old_bes, bes)):
        pos = read_coord(fields(old))
        if pos in rows:
            if pos in verified or rows[pos][2] != new or encode_nbt((b'', rows[pos][2])) != encode_nbt((b'', new)):
                raise ValueError(f'target exact typed BE readback mismatch at {pos}')
            verified.add(pos)
            bes[i] = old
    if verified != rows.keys():
        raise ValueError('not every exact target BE was re-read')
    sections = defaultdict(dict)
    for pos in rows:
        sections[pos[1]//16][local_index(pos)] = pos
    earlier, later, undo = map(by_section, (before, after, restored))
    for sy, selected in sections.items():
        bs = fields(earlier[sy][b'block_states'])
        ns = fields(later[sy][b'block_states'])
        prevs = members(bs[b'palette'], 8, 10)
        news = members(ns[b'palette'], 8, 10)
        if ns[b'palette'].data[0] != bs[b'palette'].data[0] or news[:len(prevs)] != prevs or len(news) != len(prevs) + 1:
            raise ValueError('palette shape changed beyond the target append')
        a, old_width, old_words = packed_indices(bs, prevs)
        b, new_width, _ = packed_indices(ns, news)
        expected_data = (pack_indices(old_width, old_words, ((i, len(prevs)) for i in selected)) if old_width == new_width
                         else pack_indices(new_width, None, ((i, len(prevs) if i in selected else idx) for i, idx in enumerate(a))))
        if ns[b'data'] != expected_data:
            raise ValueError('packed data changed outside the exact selected indices or needed re-encoding')
        for i in range(4096):
            if i in selected:
                if b[i] != len(prevs) or news[b[i]] != target_entry(prevs[a[i]]):
                    raise ValueError(f'target selected palette index failed readback at {selected[i]}')
            elif b[i] != a[i]:
                raise ValueError('nonselected palette index changed')
        logical = fields(undo[sy][b'block_states'])
        logical[b'palette'] = bs[b'palette']
        if b'data' in bs:
            logical[b'data'] = bs[b'data']
        else:
            logical.pop(b'data')
    if encode_nbt((new_name, candidate)) != original:
        raise ValueError('unrelated typed chunk data changed')


def region_bytes(region, changed):
    """Replace just selected sector records; never relocate an untouched chunk."""
    out = bytearray(region.data)
    for slot, payload in sorted(changed.items()):
        chunk = region.chunks[slot]
        if chunk.external or chunk.compression not in (1, 2, 3):
            raise ValueError('selected chunk must be inline with supported compression')
        if chunk.compression in (1, 2):
            compressor = zlib.compressobj(wbits=31 if chunk.compression == 1 else zlib.MAX_WBITS)
            payload = compressor.compress(payload) + compressor.flush()
        replacement = struct.pack('>IB', len(payload) + 1, chunk.compression) + payload
        loc, = struct.unpack_from('>I', region.data, slot*4)
        offset, count = loc >> 8, loc & 255
        if len(replacement) > count * SECTOR:
            out.extend(bytes(-len(out) % SECTOR))
            offset = len(out)//SECTOR
            count = (len(replacement) + SECTOR - 1)//SECTOR
            if count > 255 or offset >= 1 << 24:
                raise ValueError('target needs an unsupported Anvil allocation')
            struct.pack_into('>I', out, slot * 4, (offset << 8) | count)
            out.extend(replacement + bytes(count*SECTOR-len(replacement)))
        else:
            start = offset*SECTOR
            out[start:start+len(replacement)] = replacement
    return bytes(out)


def assert_region(region, replacement, chunks, groups):
    current = Region(region.path, raw=replacement)
    region.verify_replacement(current, chunks)
    for i in range(1024):
        if i not in chunks and region.data[4*i:4*i+4] != replacement[4*i:4*i+4]:
            raise ValueError('untouched Anvil slot relocated')
    for slot, rows in groups.items():
        verify_chunk(region.chunks[slot].payload(region.path), current.chunks[slot].payload(region.path), rows)


def flush_dir(path):
    if os.name != 'nt':
        fd = os.open(path, os.O_RDONLY | getattr(os, 'O_DIRECTORY', 0))
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def write_new(path, payload):
    target = path.open('xb')
    try:
        with target:
            target.write(payload)
            target.flush()
            os.fsync(target.fileno())
    except BaseException:
        path.unlink(missing_ok=True)
        raise


def state_file(tx, state, **extra):
    temp = tx / '.state.new'
    write_new(temp, stable(dict(extra, state=state)) + b'\n')
    try:
        os.replace(temp, tx / 'state.json')
        flush_dir(tx)
    finally:
        temp.unlink(missing_ok=True)


def execute(world, groups, audit_manifest, audit, item_map, jar_path, jar_sha, report, identity, lock, hook=None):
    """Apply with in-process rollback; the durable one-use journal quarantines interrupted stages."""
    guard_stage(world)
    guard_lock(world, lock)
    before = manifest(world, lock)
    check_inventory(before, audit_manifest)
    metadata_binding(world, audit['known_uses_and_commands'], before)
    if sha(read(jar_path)) != jar_sha:
        raise ValueError('candidate JAR changed after proof validation')
    tx = world.parent / JOURNAL
    tx.mkdir()  # Exclusive, permanent one-use tombstone. Never clean up the directory itself.
    flush_dir(tx.parent)
    staged, installed = [], []
    published = False
    try:
        state_file(tx, 'preparing', **identity)
        for n, (rel, region_groups) in enumerate(sorted(groups.items())):
            path = checked(world / rel, world)
            raw = read(path)
            if sha(raw) != before[rel]:
                raise ValueError(f'stage region changed before staging: {rel}')
            r = Region(path, raw=raw)
            if r.errors:
                raise ValueError(f'invalid Anvil region: {rel}')
            replacements = {}
            for slot, rows in region_groups.items():
                chunk = r.chunks[slot]
                if chunk.external:
                    raise ValueError('unsupported external selected chunk')
                replacements[slot] = change_chunk(chunk.payload(path), chunk.position, rows, item_map)
            cooked = region_bytes(r, replacements)
            assert_region(r, cooked, replacements, region_groups)
            backup, new = tx / f'{n}.before', tx / f'{n}.after'
            write_new(backup, raw)
            write_new(new, cooked)
            staged.append((rel, path, backup, new, sha(cooked), replacements))
        if not staged or manifest(world, lock) != before:
            raise ValueError('stage changed during preflight, or there are no verified writes')
        region_ledger = {rel: {'before': backup.name, 'after': new.name, 'before_sha256': before[rel], 'after_sha256': after_sha}
                         for rel, _, backup, new, after_sha, _ in staged}
        write_new(tx / 'regions.json', stable(region_ledger) + b'\n')
        state_file(tx, 'prepared', **identity)
        for rel, path, backup, new, after_sha, replacements in staged:
            guard_lock(world, lock)
            guard_stage(world, True)
            if sha(read(path)) != before[rel] or sha(read(new)) != after_sha or sha(read(backup)) != before[rel]:
                raise ValueError(f'staged region or backup changed: {rel}')
            installed.append((rel, path, backup, after_sha))  # Record before swap, to cover interrupts around replace.
            os.replace(new, path)
            flush_dir(path.parent)
            if hook is not None:
                hook(rel)
        expected = dict(before)
        for rel, path, backup, _, after_sha, replacements in staged:
            expected[rel] = after_sha
            opened = read(path)
            if sha(opened) != after_sha:
                raise ValueError(f'region readback SHA mismatch: {rel}')
            assert_region(Region(path, raw=read(backup)), opened, replacements, groups[rel])
        if manifest(world, lock) != expected:
            raise ValueError('full-world postwrite inventory differs beyond approved region updates')
        guard_lock(world, lock)
        if sha(read(jar_path)) != jar_sha:
            raise ValueError('candidate JAR changed during commit')
        receipt = dict(identity, schema='arcana-hub17-spawner-apply-v1', status='verified_stage_only', journal=str(tx),
                       changed_cells=sum(len(rows) for g in groups.values() for rows in g.values()), changed_regions=len(staged),
                       changed_chunks=sum(map(len, groups.values())), preserved_world_files=len(before)-len(staged),
                       before_world_manifest_sha256=sha(stable(before)), after_world_manifest_sha256=sha(stable(expected)),
                       changed_region_sha256={rel: expected[rel] for rel, *_ in staged}, promotion_authorized=False)
        # Persist final state last; on any preceding error we can roll back from the backup set.
        write_new(report, stable(receipt) + b'\n')
        published = True
        flush_dir(report.parent)
        state_file(tx, 'committed', **identity)
        return receipt
    except BaseException as exc:
        rollback_failures = []
        for rel, path, backup, after_sha in reversed(installed):
            try:
                current_sha = sha(read(path))
                if current_sha != before[rel]:
                    if current_sha != after_sha:
                        raise ValueError('unexpected third-party region bytes; not overwritten')
                    restore = backup.with_suffix('.restore')
                    original = read(backup)
                    if sha(original) != before[rel]:
                        raise ValueError('backup SHA mismatch')
                    write_new(restore, original)
                    os.replace(restore, path)
                    flush_dir(path.parent)
            except (OSError, ValueError) as error:
                rollback_failures.append(f'{rel}: {error}')
        try:
            if manifest(world, lock) != before:
                rollback_failures.append('rollback world inventory differs from the preflight inventory')
        except (OSError, ValueError) as error:
            rollback_failures.append(f'rollback verification: {error}')
        if published:
            try:
                report.unlink()
            except OSError as error:
                rollback_failures.append(f'report removal: {error}')
        try:
            state_file(tx, 'rollback_failed' if rollback_failures else 'rolled_back', error=str(exc), rollback_failures=rollback_failures, **identity)
        except OSError as error:
            rollback_failures.append(f'journal update: {error}')
        if rollback_failures:
            raise RuntimeError('stage quarantined after rollback failure: ' + '; '.join(rollback_failures)) from exc
        raise


def contract(policy, approved_sha):
    independent(policy.build, True)
    plan_raw, audit_raw = (read(policy.build / name) for name in (PLAN_FILE, AUDIT_FILE))
    plan_sha, audit_sha = sha(plan_raw), sha(audit_raw)
    if plan_sha != approved_sha or plan_sha != policy.plan_sha:
        raise ValueError('plan/audit differ from the pinned accepted SHA-256')
    plan, audit = document(plan_raw), document(audit_raw)
    if plan['source_audit']['sha256'] != audit_sha:
        raise ValueError('plan/audit differ from the pinned accepted SHA-256')
    groups, audit_manifest = require_plan(plan, audit, policy)
    return plan, audit, plan_sha, audit_sha, groups, audit_manifest


def describe_proofs(policy=Policy()):
    """Supply receipt inputs only. This never opens a world, candidate JAR or log."""
    plan, audit, plan_sha, audit_sha, groups, audit_manifest = contract(policy, policy.plan_sha)
    context = audit['known_uses_and_commands']
    representatives = {}
    for row in plan['coordinate_proposals']:
        representatives.setdefault(row['profile'], {'profile_id': row['profile'], 'xyz': row['xyz'], 'block': TARGET,
                                                     'typed_block_entity': row['target']['typed_block_entity']})
    return {'plan': str(policy.build / PLAN_FILE), 'audit': str(policy.build / AUDIT_FILE),
            'candidate_layout': str(policy.root / 'fabric-hub17-stage-*/world'),
            'candidate_marker': {'filename': MARKER, 'exact_utf8': MARKER_BYTES.decode('ascii')},
            'candidate_jar_relative_to_world_parent': 'mods/arcana-1.7.0.jar', 'jar_internal_map_path': ITEM_MAP,
            'common': {'schema': SCHEMA, 'status': 'passed', 'plan_sha256': plan_sha, 'audit_sha256': audit_sha,
                       'required_other_fields': ['kind', 'jar_sha256', 'log_sha256'],
                       'files': '<proof-dir>/<kind>.json and <proof-dir>/<kind>.log',
                       'required_log_binding_line': 'ARCANA_HUB_SPAWNER_PROOF_JAR_SHA256=<actual candidate JAR SHA-256>'},
            'server_gametest': {'true_checks': sorted(GAME_CHECKS),
                                'allowed_log_markers': ['ARCANA_HUB_SPAWNER_DECOR_GAMETEST_OK',
                                    f'ARCANA_HUB_SPAWNER_DECOR_NATIVE_BLOCK_OK profiles={policy.profiles}'],
                                'required_suite_summary': 'All <positive n> required tests passed'},
            'renderer': {'profile_ids': sorted(representatives), 'cells': policy.cells,
                         'required_log_marker': f'ARCANA_HUB_SPAWNER_DECOR_NATIVE_PREVIEW_OK profiles={policy.profiles} cells={policy.cells}'},
            'command_clearance': {'commands_sha256': sha(stable(context['commands'])),
                                  'command_review_required_keys': sorted(needs_review(context), key=int),
                                  'function_review_required_keys': sorted(context['unresolved_function_references']),
                                  'entry_fields': {'disposition': ['no_dependency', 'compatible_without_spawner'], 'basis': 'specific evidence'},
                                  'required_log_marker': 'ARCANA_HUB_SPAWNER_DECOR_COMMAND_REVIEW_OK'},
            'cold_representative': {'formal_only': True, 'true_checks': sorted(COLD_CHECKS),
                                    'required_other_fields': ['cold_world_manifest_sha256', 'representatives'],
                                    'example_representatives': [representatives[k] for k in sorted(representatives)],
                                    'required_log_marker': f'ARCANA_HUB_SPAWNER_DECOR_COLD_OK profiles={policy.profiles}'},
            'frozen_scope': {'cells': policy.cells, 'profiles': policy.profiles, 'changed_regions': len(groups),
                             'changed_chunks': sum(map(len, groups.values())), 'audited_anvil_files': len(audit_manifest)}}


def run(args, policy=Policy()):
    if args.role not in ROLES:
        raise ValueError('unknown role')
    world = stage_path(args.world, policy)
    proof_dir = Path(os.path.abspath(args.proof_dir))
    report = Path(os.path.abspath(args.report))
    if proof_dir.parent != policy.build or report.parent != policy.build or report.suffix != '.json' or os.path.lexists(report):
        raise ValueError('proof directory and fresh .json report must be direct children of Arcana Fabric build')
    independent(proof_dir, True)
    plan, audit, plan_sha, audit_sha, groups, audit_manifest = contract(policy, args.plan_sha256)
    mods = world.parent / 'mods'
    independent(mods, True)
    jar = mods / 'arcana-1.7.0.jar'
    if sorted(p.name for p in mods.glob('arcana*.jar')) != [jar.name]:
        raise ValueError('stage must have exactly one candidate Arcana JAR')
    jar_data = read(jar)
    jar_sha = sha(jar_data)
    if args.jar_sha256 != jar_sha:
        raise ValueError('actual candidate JAR does not match explicit SHA-256')
    for other in sorted(mods.glob('*.jar')):
        if other == jar:
            continue
        other_raw = read(other)
        with ZipFile(io.BytesIO(other_raw)) as archive:
            if ('fabric.mod.json' in archive.namelist() and
                document(archive.read('fabric.mod.json')).get('id') == 'arcana'):
                raise ValueError('a second Arcana mod is present under a different JAR name')
    item_map = registry_match(io.BytesIO(jar_data), audit)
    accepted = proofs(proof_dir, args.role, plan, audit, plan_sha, audit_sha, jar_sha, policy)
    with session(world) as lock:
        return execute(world, groups, audit_manifest, audit, item_map, jar, jar_sha, report,
                       {'world': str(world), 'role': args.role, 'plan_sha256': plan_sha, 'audit_sha256': audit_sha,
                        'jar_sha256': jar_sha, 'proof_sha256': accepted}, lock)


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    parser = argparse.ArgumentParser(description=__doc__, epilog='Run with --describe-proof alone to print the receipt contract without opening a world.')
    parser.add_argument('--world', required=True, type=Path)
    parser.add_argument('--role', choices=ROLES, required=True)
    parser.add_argument('--plan-sha256', required=True)
    parser.add_argument('--jar-sha256', required=True)
    parser.add_argument('--proof-dir', required=True, type=Path)
    parser.add_argument('--report', required=True, type=Path)
    try:
        if argv == ['--describe-proof']:
            print(json.dumps(describe_proofs(), indent=2, ensure_ascii=True))
            return 0
        result = run(parser.parse_args(argv))
        print(f'{result["status"]}: {result["changed_cells"]} cells; no promotion or shutdown')
        return 0
    except (OSError, ValueError, RuntimeError, KeyError, TypeError, BadZipFile, EOFError, zlib.error, struct.error) as error:
        print(f'1.7 spawner decoration apply stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
