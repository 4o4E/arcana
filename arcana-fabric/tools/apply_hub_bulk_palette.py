"""Offline, ID-only Anvil bulk migration of the marked Fabric Hub candidate.

Run with python -IB. A successful --apply report, exit 0, and no transaction
marker are required before the operator considers promotion. This tool never
promotes a candidate or opens a production world.
"""

import argparse
import base64
from collections import Counter, defaultdict
from contextlib import contextmanager
from functools import lru_cache
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import struct
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from migration_codec import Nbt, Region, crc, encode_nbt
from scan_hub_physical import (
    CELLS, MAP, READ_ERRORS, artifact, automatic_reason, canonical, compound,
    field, guarded_positions, integer, members, occupied, palette_entry,
    parse_state, region_paths, section_data, unique_object, xyz,
)

WORLD = Path('E:/MCharry/fabric-block-stage/world')
HUB_REGION = Path('dimensions/minecraft/witchcraft_and_wizardry/region')
MARKER = '.arcana-native-block-candidate'
MARKER_CONTENT = b'arcana-hub-native-blocks-v1'
TRANSACTION = '.arcana-hub-bulk-transaction'
ARCANA_JAR = 'arcana-1.2.0.jar'
SHA256 = re.compile(r'[a-f0-9]{64}\Z')
VERSIONS = frozenset((1628, 1631, 2230, 2567, 2578, 2580, 5023))
PREFIX = 'arcana:hub_block/'
SCHEMA = 'arcana-hub-bulk-palette-v1'
COORD_SCHEMA = 'arcana-hub-bulk-coordinates-v1'
IO_ERRORS = READ_ERRORS + (TypeError, UnicodeError)
ZERO_PACKED = bytes(CELLS * 2)


def read_json(path):
    raw = path.read_bytes()
    return json.loads(raw.decode('utf-8'), object_pairs_hook=unique_object), hashlib.sha256(raw).hexdigest()


def exact_state(value):
    if not isinstance(value, str) or parse_state(value)[0] != value:
        raise ValueError(f'expected a canonical full block state: {value!r}')
    return value


def load_rules(map_path, proof_path):
    mapping, map_hash = read_json(map_path)
    proof, proof_hash = read_json(proof_path)
    if not isinstance(mapping, dict) or not isinstance(mapping.get('blocks'), dict):
        raise ValueError('physical map must contain a blocks object')
    if not isinstance(proof, dict) or not isinstance(proof.get('pairs'), list) or not proof['pairs']:
        raise ValueError('independent runtime proof must contain a nonempty pairs array')
    if proof.get('minecraft') != '26.3' or proof.get('map_sha256') != map_hash:
        raise ValueError('runtime proof must identify Minecraft 26.3 and hash the exact registry map bytes')
    jar_hash = proof.get('jar_sha256')
    if not isinstance(jar_hash, str) or not SHA256.fullmatch(jar_hash):
        raise ValueError('runtime proof must include a lowercase jar_sha256 digest')
    pairs = set()
    for pair in proof['pairs']:
        if not isinstance(pair, dict):
            raise ValueError('verified pair must be an object')
        source, target = exact_state(pair.get('source')), exact_state(pair.get('target'))
        if not source.startswith('minecraft:') or not target.startswith(PREFIX) or target == PREFIX:
            raise ValueError(f'invalid verified bulk namespaces: {source!r} -> {target!r}')
        if (source, target) in pairs:
            raise ValueError(f'duplicate verified pair: {source!r} -> {target!r}')
        pairs.add((source, target))
    rules, used = {}, set()
    for observed, row in mapping['blocks'].items():
        if not isinstance(row, dict) or ('bulk' in row and type(row['bulk']) is not bool):
            raise ValueError(f'invalid bulk map row or flag: {observed!r}')
        if row.get('bulk') is not True:
            continue
        _, observed_name, observed_props = parse_state(exact_state(observed))
        source = exact_state(row.get('source', observed))
        _, source_name, source_props = parse_state(source)
        if (not observed_name.startswith('minecraft:') or observed_name != source_name or
                not observed_props.items() <= source_props.items()):
            raise ValueError(f'invalid source override for {observed!r}: {source!r}')
        if not isinstance(row.get('properties'), dict):
            raise ValueError(f'map row lacks a properties object: {observed!r}')
        target = canonical(row.get('name'), row['properties'])
        if not row['name'].startswith(PREFIX) or row['name'] == PREFIX:
            raise ValueError(f'invalid Arcana target for {observed!r}: {target!r}')
        reason = automatic_reason(observed)
        if reason is None and row.get('guard') is not None:
            reason = 'context_guard'
        if reason is None and source != observed:
            reason = 'source_override_not_exact_on_disk'
        if reason is None and observed_props != row['properties']:
            reason = 'target_properties_differ'
        if reason is None and (source, target) not in pairs:
            reason = 'missing_exact_verified_pair'
        if reason is None:
            used.add((source, target))
        rules[observed] = (source, target, reason)
    if not used:
        raise ValueError('no ID-only bulk map rules have an exact, independently verified pair')
    return rules, {
        'map_sha256': map_hash, 'verified_sha256': proof_hash, 'jar_sha256': jar_hash, 'minecraft': '26.3',
        'rules': {old: {'source': src, 'target': dst, 'retained_reason': reason}
                  for old, (src, dst, reason) in sorted(rules.items())},
        'unmatched_verified_pairs': [{'source': src, 'target': dst} for src, dst in sorted(pairs - used)],
    }


def independent(path, directory=False):
    info = path.lstat()
    valid_type = stat.S_ISDIR if directory else stat.S_ISREG
    if (not valid_type(info.st_mode) or (not directory and info.st_nlink != 1) or
            getattr(info, 'st_file_attributes', 0) & getattr(stat, 'FILE_ATTRIBUTE_REPARSE_POINT', 0) or
            path.resolve(strict=True) != path):
        raise ValueError(f'not an independent canonical {"directory" if directory else "file"}: {path}')
    return info


def check_world(arg):
    if Path(os.path.abspath(arg)) != WORLD or WORLD.resolve(strict=True) != WORLD:
        raise ValueError(f'both modes are restricted to the exact candidate path {WORLD}')
    for path in (*reversed(WORLD.parents), WORLD):
        independent(path, directory=True)
    marker = WORLD / MARKER
    independent(marker)
    with marker.open('rb') as stream:
        content = stream.read(len(MARKER_CONTENT) + 3)
    if content not in (MARKER_CONTENT, MARKER_CONTENT + b'\n', MARKER_CONTENT + b'\r\n'):
        raise ValueError(f'incorrect candidate marker: {marker}')
    for relative in (*reversed(HUB_REGION.parents[:-1]), HUB_REGION):
        independent(WORLD / relative, directory=True)
    return WORLD


def require_unstarted(world):
    if os.path.lexists(world / TRANSACTION) or any((world / HUB_REGION).glob('.arcana-migration-*')):
        raise ValueError('incomplete/failed transaction found; discard this candidate rather than rerun it')


@contextmanager
def session_lock(world, apply):
    path = world / 'session.lock'
    flags = os.O_RDWR | getattr(os, 'O_BINARY', 0) | getattr(os, 'O_NOFOLLOW', 0)
    if not os.path.lexists(path):
        if not apply:
            raise ValueError(f'dry run requires an existing independent session.lock (an empty file is fine): {path}')
        fd = os.open(path, flags | os.O_CREAT | os.O_EXCL, 0o600)
    else:
        independent(path)
        fd = os.open(path, flags)
    try:
        if not os.path.samestat(os.fstat(fd), independent(path)):
            raise ValueError('session.lock changed while opening')
        try:
            if os.name == 'nt':
                import msvcrt
                msvcrt.locking(fd, msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.lockf(fd, fcntl.LOCK_EX | fcntl.LOCK_NB, 1)
        except OSError as error:
            raise ValueError(f'candidate is in use or cannot be safely locked: {path}') from error
        yield fd
    finally:
        os.close(fd)


def stamp(path):
    info = independent(path)
    return (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns)


def snapshot(directory):
    independent(directory, directory=True)
    return {p.name: stamp(p) for p in directory.iterdir()
            if p.suffix.lower() in ('.mca', '.mcc')}


def assert_lock(world, fd):
    if not os.path.samestat(os.fstat(fd), independent(world / 'session.lock')):
        raise ValueError('session.lock was replaced during the transaction')


def palette_items(tag):
    fields = compound(tag)
    nested = fields.get(b'block_states')
    return members(field(compound(nested), b'palette', b'Palette') if nested is not None
                   else field(fields, b'Palette', b'palette'), 8, 10)


def change_id(tag, target):
    """Change one string tag, preserving the surrounding typed representation."""
    if tag.kind != 8:
        fields = compound(tag)
        if fields.keys() == {b''}:
            tag = fields[b'']
        else:
            tag = field(fields, b'Name', b'name', b'id', b'Id')
    if tag is None or tag.kind != 8:
        raise ValueError('no writable palette ID string')
    _, bracket, properties = tag.data.partition(b'[')
    tag.data = target.partition('[')[0].encode('ascii') + bracket + properties


def packed_width(size):
    return max(4, (size - 1).bit_length())


def packed_length(size, padded):
    width = packed_width(size)
    per_long = 64 // width
    return 8 * ((CELLS + per_long - 1) // per_long if padded else CELLS * width // 64)


@lru_cache(maxsize=4096)
def hist(size, packed, padded):
    # Uniform zero and absent data are handled before this cache. The scanner
    # additionally caches per-word histograms, even for unique section arrays.
    return occupied(range(size), packed, padded)


def occupancy(size, packed, padded, tracked):
    if packed is None:
        if size != 1:
            raise ValueError('multi-entry palette has no packed data')
        return {0: (CELLS, 0)} if tracked else {}
    if len(packed) != packed_length(size, padded):
        raise ValueError(f'invalid packed length {len(packed)} for a {size}-entry palette')
    if ZERO_PACKED.startswith(packed):
        return {0: (CELLS, 0)} if tracked else {}
    # If all bit patterns are valid and neither a source nor target is present,
    # the buffer needs no histogram or index validation at all.
    if not tracked and size == 1 << packed_width(size):
        return {}
    checked = hist(size, packed, padded)
    return checked if tracked else {}


def index_at(packed, size, padded, index):
    if packed is None:
        return 0
    width = packed_width(size)
    per_long = 64 // width
    word, bit = divmod(index, per_long) if padded else divmod(index * width, 64)
    if padded:
        bit *= width
    value = struct.unpack_from('>Q', packed, word * 8)[0] >> bit
    if bit + width > 64:
        value |= struct.unpack_from('>Q', packed, (word + 1) * 8)[0] << (64 - bit)
    return value & ((1 << width) - 1)


def protected_cells(cx, cz, fields, *, native_ticks=False):
    result = guarded_positions(cx, cz, fields, native_ticks=native_ticks)
    # The plan scanner treats DUMMY as a placeholder, but here it is a stored
    # pending block entity and must keep its original block ID as well.
    for t in members(field(fields, b'block_entities', b'TileEntities'), 10):
        entry = compound(t)
        ident = entry.get(b'id')
        if ident is not None and ident.kind == 8 and ident.data == b'DUMMY':
            x, y, z = (integer(entry.get(key)) for key in (b'x', b'y', b'z'))
            result[y // 16][((y & 15) << 8) | ((z & 15) << 4) | (x & 15)].append(
                ('pending_block_entity', 'DUMMY'))
    return result


def chunk_plan(payload, position, rules, targets, external=False):
    root = Nbt(payload).root()
    outer = compound(root[1])
    fields = compound(outer.get(b'Level', root[1]))
    version = integer(outer.get(b'DataVersion', fields.get(b'DataVersion')))
    if version not in VERSIONS:
        raise ValueError(f'unsupported DataVersion {version}')
    if fields is not outer and b'DataVersion' in fields and integer(fields[b'DataVersion']) != version:
        raise ValueError('conflicting chunk DataVersion values')
    if tuple(integer(fields.get(key)) for key in (b'xPos', b'zPos')) != position:
        raise ValueError('chunk NBT coordinates do not match the region slot')
    if fields is not outer and (b'sections' in outer or b'Sections' in outer):
        raise ValueError('chunk has both outer sections and legacy Level')
    seen, guards, rows, target_counts = set(), None, [], Counter()
    cx, cz = position
    stored = 0
    changed = False
    for tag in members(field(fields, b'sections', b'Sections'), 10):
        sy, states, packed, padded = section_data(tag, version)
        if sy in seen:
            raise ValueError(f'duplicate section Y={sy}')
        seen.add(sy)
        if not states:
            continue
        stored += CELLS
        size = len(states)
        selected = {i: rules[s] for i, s in enumerate(states) if s in rules}
        bounds = {i: s for i, s in enumerate(states) if s in targets}
        try:
            counts = occupancy(size, packed, padded, bool(selected or bounds))
        except ValueError as error:
            raise ValueError(f'section Y={sy}: {error}') from error
        for i, s in bounds.items():
            if i in counts:
                target_counts[s] += counts[i][0]
        unused = [i for i in selected if i not in counts]
        selected = {i: rule for i, rule in selected.items() if i in counts}
        if not selected and not unused:
            continue
        viable = {i: dst for i, (_, dst, reason) in selected.items() if reason is None}
        protected = defaultdict(list)
        if viable and not external:
            if guards is None:
                guards = protected_cells(cx, cz, fields)
            for cell, records in sorted(guards.get(sy, {}).items()):
                i = index_at(packed, size, padded, cell)
                if i in viable:
                    protected[i].append({'pos': xyz(cx, cz, sy, cell), 'records': records})
        collisions = Counter(viable.values())
        results = []
        for i, (source, target, reason) in selected.items():
            if reason is None:
                if external:
                    reason = 'external_chunk_not_atomically_writable'
                elif i in protected:
                    reason = 'protected_palette_index'
                elif target in states:
                    reason = 'target_already_in_palette'
                elif collisions[target] != 1:
                    reason = 'would_create_duplicate_target'
            index_count, first = counts[i]
            result = {'index': i, 'observed': states[i], 'source': source, 'target': target,
                      'count': index_count, 'first': xyz(cx, cz, sy, first),
                      'action': 'keep' if reason is not None else 'replace'}
            if reason is not None:
                result['reason'] = reason
                if i in protected:
                    result['protected'] = protected[i]
            else:
                item = palette_items(tag)[i]
                change_id(item, target)
                if palette_entry(item) != target:
                    raise ValueError(f'section Y={sy}, index {i}: changed ID does not yield exact verified target')
                changed = True
            results.append(result)
        # An absent array, or any single occupied index, has a full-section
        # coordinate selector. Otherwise embed the original untouched longs.
        row = {'chunk': position, 'section_y': sy, 'data_version': version,
               'palette_size': size, 'indices': results,
               'unused_bulk_entries': [{'index': i, 'observed': states[i]} for i in unused]}
        if selected:
            if len(counts) == 1:
                row['uniform_index'] = next(iter(counts))
            else:
                row['packing'] = 'padded' if padded else 'contiguous'
                row['packed_indices_be64'] = base64.b64encode(packed).decode('ascii')
        rows.append(row)
    if not changed:
        return None, version, stored, target_counts, rows
    encoded = encode_nbt(root)
    if encoded == payload:
        raise ValueError('planned replacements did not alter the NBT')
    return encoded, version, stored, target_counts, rows


def fingerprint(data):
    return crc(data), hashlib.sha256(data).hexdigest()


def line(stream, data):
    stream.write(json.dumps(data, separators=(',', ':'), ensure_ascii=True).encode('ascii') + b'\n')


def scan_region(path, rules, targets, ledger, summary):
    region = Region(path)
    record = {'region': path.name, 'chunks': len(region.chunks), 'stored_cells': 0,
              'target_before': Counter(), 'replaced_by_observed': Counter(), 'replaced_by_target': Counter(),
              'retained_by_observed': Counter(), 'retained_by_reason': Counter(),
              'unused_bulk_entries': Counter(), 'data_versions': Counter(), 'status': 'unchanged'}
    for pos, error in region.errors:
        summary['errors'].append({'region': path.name, 'chunk': pos, 'error': error})
    changed = {}
    for slot, chunk in region.chunks.items():
        try:
            replacement, version, stored, native, rows = chunk_plan(
                chunk.payload(path), chunk.position, rules, targets, chunk.external)
        except IO_ERRORS as error:
            summary['errors'].append({'region': path.name, 'chunk': chunk.position, 'error': str(error)})
            continue
        record['stored_cells'] += stored
        record['data_versions'][version] += 1
        record['target_before'].update(native)
        if replacement is not None:
            changed[slot] = replacement
        for row in rows:
            line(ledger, row)
            record['unused_bulk_entries'].update(item['observed'] for item in row['unused_bulk_entries'])
            for item in row['indices']:
                count, state = item['count'], item['observed']
                if item['action'] == 'replace':
                    record['replaced_by_observed'][state] += count
                    record['replaced_by_target'][item['target']] += count
                else:
                    record['retained_by_observed'][state] += count
                    record['retained_by_reason'][item['reason']] += count
    record['changed_chunks'] = len(changed)
    if changed:
        record['status'] = 'planned'
    record['replaced_cells'] = record['replaced_by_observed'].total()
    record['retained_cells'] = record['retained_by_observed'].total()
    summary['regions'].append(record)
    return region, changed, record


def finalize_counts(summary, rules):
    for key in ('target_before', 'replaced_by_observed', 'replaced_by_target', 'retained_by_observed',
                'retained_by_reason', 'unused_bulk_entries', 'data_versions'):
        total = Counter()
        for region in summary['regions']:
            total.update(region[key])
        summary[key] = dict(total)
    for key in ('stored_cells', 'replaced_cells', 'retained_cells', 'chunks', 'changed_chunks'):
        summary[key] = sum(r[key] for r in summary['regions'])
    summary['bulk_observed_before'] = {
        old: summary['replaced_by_observed'].get(old, 0) + summary['retained_by_observed'].get(old, 0)
        for old in rules}
    summary['bulk_expected_after'] = {old: summary['retained_by_observed'].get(old, 0) for old in rules}
    summary['target_expected_after'] = {
        target: summary['target_before'].get(target, 0) + summary['replaced_by_target'].get(target, 0)
        for _, target, _ in rules.values()}
    if summary['replaced_cells'] != sum(summary['replaced_by_target'].values()):
        raise ValueError('inconsistent replacement counts')


def stamp_transaction(path, report_path):
    with path.open('xb') as stream:
        stream.write(f'{SCHEMA}\n{report_path}\n'.encode('utf-8'))
        stream.flush()
        os.fsync(stream.fileno())


def publish_report(path, data):
    tmp = None
    try:
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False, prefix='.hub-bulk-report-',
                                         mode='w', encoding='utf-8', newline='\n') as stream:
            tmp = Path(stream.name)
            json.dump(data, stream, ensure_ascii=True, indent=2, sort_keys=True)
            stream.write('\n')
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(tmp, path)
    finally:
        if tmp is not None:
            tmp.unlink(missing_ok=True)


def file_sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def check_stage_jar(world, expected_hash):
    mods = world.parent / 'mods'
    independent(mods, directory=True)
    names = sorted(p.name for p in mods.iterdir()
                   if p.name.lower().startswith('arcana-') and p.suffix.lower() == '.jar')
    if names != [ARCANA_JAR]:
        raise ValueError(f'expected only {ARCANA_JAR} among staged Arcana JARs; found {names!r}')
    jar = mods / ARCANA_JAR
    before = stamp(jar)
    if file_sha256(jar) != expected_hash or stamp(jar) != before:
        raise ValueError('staged Arcana JAR does not match jar_sha256 in the runtime proof, or changed during verification')
    return jar


def run(world, apply, rules, metadata, report_path, coordinates, lock_fd, retained_regions=None):
    directory = world / HUB_REGION
    transaction = world / TRANSACTION
    require_unstarted(world)
    first = snapshot(directory)
    paths = region_paths(directory, None)
    listed = {p.name for p in paths}
    if listed != {n for n in first if n.lower().endswith('.mca')}:
        raise ValueError('unexpected region names or concurrent changes in the candidate')
    retained_regions = retained_regions or {}
    if retained_regions.keys() - listed:
        raise ValueError(f'cannot retain a missing region: {sorted(retained_regions.keys() - listed)}')
    untouched = [{'region': p.name, 'reason': retained_regions[p.name], 'sha256': file_sha256(p)}
                 for p in paths if p.name in retained_regions]
    paths = [p for p in paths if p.name not in retained_regions]
    targets = frozenset(dst for _, dst, _ in rules.values())
    summary = dict(metadata, schema=SCHEMA, mode='apply' if apply else 'dry-run', world=str(world),
                   region_directory=str(directory), region_files=len(listed), scanned_region_files=len(paths),
                   explicitly_retained_regions=untouched, errors=[], regions=[],
                   promotable=False, replaced_region_files=0, applied_by_target={})
    if apply:
        summary['stage_jar'] = str(check_stage_jar(world, metadata['jar_sha256']))
    staged = []
    temp_coords = None
    commit_record = None
    try:
        with tempfile.NamedTemporaryFile(dir=coordinates.parent, delete=False, prefix='.hub-bulk-coordinates-') as raw:
            temp_coords = Path(raw.name)
            with gzip.GzipFile(filename='', fileobj=raw, mode='wb', compresslevel=3, mtime=0) as ledger:
                line(ledger, {'schema': COORD_SCHEMA, 'cell_order': 'x+16*z+256*y (section-local)',
                              'coordinate_rule': 'all cells with matching palette index; uniform_index specifies all 4096',
                              'map_sha256': metadata['map_sha256'], 'verified_sha256': metadata['verified_sha256']})
                for n, path in enumerate(paths, 1):
                    try:
                        before, changed, record = scan_region(path, rules, targets, ledger, summary)
                        if changed and not summary['errors']:
                            if apply:
                                name, before_crc, after_crc = before.stage(changed)
                                temp = Path(name)
                                staged.append((temp, path, record))
                                after = Region(path, staged=temp)
                            else:
                                temp = None
                                after = Region(path, raw=before.rebuild(changed))
                                before_crc, after_crc = crc(before.data), crc(after.data)
                            before.verify_replacement(after, changed)
                            pre, post = fingerprint(before.data), fingerprint(after.data)
                            if pre[0] != before_crc or post[0] != after_crc:
                                raise ValueError('staged or original region CRC mismatch')
                            record.update(status='staged' if temp else 'dry_run_verified',
                                          before_crc32=pre[0], after_crc32=post[0],
                                          before_sha256=pre[1], after_sha256=post[1])
                            del after
                        del before, changed
                    except IO_ERRORS as error:
                        summary['errors'].append({'region': path.name, 'error': str(error)})
                    if n == 1 or n % 20 == 0 or n == len(paths):
                        print(f'{n}/{len(paths)} candidate regions; {len(summary["errors"])} errors',
                              file=sys.stderr, flush=True)
            raw.flush()
            os.fsync(raw.fileno())
        summary['coordinates_sha256'] = file_sha256(temp_coords)
        summary['coordinates'] = str(coordinates)
        finalize_counts(summary, rules)
        assert_lock(world, lock_fd)
        if snapshot(directory) != first:
            raise ValueError('candidate region files changed during validation; no files replaced')
        if apply and not summary['errors'] and staged:
            for temp, path, record in staged:
                commit_record = record
                if (fingerprint(path.read_bytes()) != (record['before_crc32'], record['before_sha256']) or
                        fingerprint(temp.read_bytes()) != (record['after_crc32'], record['after_sha256'])):
                    raise ValueError('a staged or original region changed before commit; no files replaced')
            commit_record = None
            check_stage_jar(world, metadata['jar_sha256'])
            stamp_transaction(transaction, report_path)
            # A later failure can leave this disposable clone partially changed.
            # It retains the transaction marker and is never safe to promote.
            after_stamps = dict(first)
            for temp, path, record in staged:
                commit_record = record
                assert_lock(world, lock_fd)
                if stamp(path) != first[path.name]:
                    raise ValueError('original region changed immediately before atomic replacement')
                os.replace(temp, path)
                record['status'] = 'replaced_unverified'
                summary['replaced_region_files'] += 1
                if fingerprint(path.read_bytes()) != (record['after_crc32'], record['after_sha256']):
                    raise ValueError('written region differs from the verified staged bytes')
                after_stamps[path.name] = stamp(path)
                record['status'] = 'written_verified'
                for target, count in record['replaced_by_target'].items():
                    applied = summary['applied_by_target']
                    applied[target] = applied.get(target, 0) + count
            commit_record = None
            assert_lock(world, lock_fd)
            if snapshot(directory) != after_stamps:
                raise ValueError('candidate regions changed during/after atomic replacements')
            check_stage_jar(world, metadata['jar_sha256'])
            if summary['applied_by_target'] != summary['replaced_by_target']:
                raise ValueError('written replacement counts do not match validated plan')
            for evidence in untouched:
                if file_sha256(directory / evidence['region']) != evidence['sha256']:
                    raise ValueError(f'explicitly retained region changed: {evidence["region"]}')
    except IO_ERRORS as error:
        summary['errors'].append({'region': commit_record['region'] if commit_record else None, 'error': str(error)})
    finally:
        for temp, _, _ in staged:
            try:
                temp.unlink(missing_ok=True)
            except OSError as error:
                summary['errors'].append({'error': f'could not remove staged file {temp}: {error}'})
    try:
        if temp_coords is not None and 'coordinates_sha256' in summary:
            os.replace(temp_coords, coordinates)
        summary['promotable'] = bool(apply and not summary['errors'] and staged and
                                     summary['replaced_region_files'] == len(staged))
        if summary['promotable']:
            try:
                publish_report(report_path, summary)
                transaction.unlink()
            except IO_ERRORS as error:
                summary['promotable'] = False
                summary['errors'].append({'error': f'failed to finalize candidate transaction: {error}'})
                publish_report(report_path, summary)
        else:
            publish_report(report_path, summary)
        return summary
    finally:
        if temp_coords is not None:
            temp_coords.unlink(missing_ok=True)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--dry-run', action='store_true', help='validate and publish a plan without writing world files')
    mode.add_argument('--apply', action='store_true', help='stage, verify and replace candidate region files')
    parser.add_argument('--world', type=Path, default=WORLD, help='must be the exact marked candidate world')
    parser.add_argument('--verified', type=Path, required=True, help='independent 26.3 runtime JSON proof of exact pairs')
    parser.add_argument('--report', type=Path, required=True, help='new JSON output directly under arcana-fabric/build')
    parser.add_argument('--retain-region', action='append', default=[], metavar='REGION',
                        help='deliberately preserve a known malformed region byte-for-byte')
    parser.add_argument('--retain-reason', help='audit reason for all explicitly retained regions')
    args = parser.parse_args(argv)
    if bool(args.retain_region) != bool(args.retain_reason and args.retain_reason.strip()):
        parser.error('--retain-region and an explicit --retain-reason must be supplied together')
    retained_regions = dict.fromkeys(args.retain_region, args.retain_reason)
    try:
        world = check_world(args.world)
        if args.verified.resolve(strict=True) == MAP.resolve(strict=True):
            raise ValueError('runtime proof must be independent from the registry map')
        rules, metadata = load_rules(MAP, args.verified)
        metadata.update(map=str(MAP), verified=str(args.verified.resolve(strict=True)))
        report = artifact(args.report)
        if report.suffix != '.json':
            raise ValueError('--report must end in .json')
        coordinates = artifact(report.with_suffix('.coordinates.jsonl.gz'))
        with session_lock(world, args.apply) as lock_fd:
            if any(os.path.lexists(p) for p in (report, coordinates)):
                raise ValueError('choose fresh report/coordinate output filenames; existing results are never reused')
            summary = run(world, args.apply, rules, metadata, report, coordinates, lock_fd, retained_regions)
        print(f'{summary.get("replaced_cells", 0):,} planned replacements; '
              f'{summary.get("retained_cells", 0):,} retained bulk cells; '
              f'{summary["replaced_region_files"]} region files written; '
              f'{len(summary["errors"])} errors; promotable={summary["promotable"]}; report: {report}')
        return 1 if summary['errors'] or (args.apply and not summary['promotable']) else 0
    except IO_ERRORS as error:
        print(f'Bulk palette migration stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
