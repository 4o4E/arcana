"""Read-only, resumable full-Hub native normalization preparation (Python -IB).

Use prepare() on a fresh offline material-workflow copy and its explicitly pinned
inventory and appearance audit. The only persistent output is a SQLite archive
under build. It contains native-read, uncompressed-NBT hashes, compressed raw
artifacts, and typed summaries, not patched regions or a write permit.
"""

from collections import Counter
from contextlib import closing, ExitStack
import hashlib
import os
from pathlib import Path
import re
import sqlite3
import sys
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub172_formal_clone import PACKS, canonical_tree, hash_tree
from apply_hub_bulk_palette import assert_lock, independent, session_lock
from audit_hub_materials import CLIENT_SHA, PACK_SHA
from hub_material_workflow import (BUILD, HUB_REGION, NORMALIZATION, ROLE, TRANSACTION, Edit, artifact, json_bytes,
                                   open_candidate, sha, strict_json, tree_sha)
from inventory_hub_materials import (DIMENSION, EXTERNAL, REGION_SUBPATH, SCHEMA as INVENTORY,
                                     CheckedRegionPath, checked_bytes, location, region_directory)
from migration_codec import LIMIT, REGION, Nbt, Region
import normalize_hub_legacy_chunks as native
from scan_hub_physical import CELLS, compound, field, members, occupied, packed_groups, section_data
from verify_hub_legacy_chunk_dfu import GENERATOR

SCHEMA = 'arcana-hub-native-normalization-queue-v1'
PACK = 'arcana_map_registration'
DEFINITION = f'datapacks/{PACK}/data/minecraft/dimension/witchcraft_and_wizardry.json'
# Full per-state appearance reports include the exact native registry and asset proofs.
MAX_REPORT_BYTES = 160 * 1024 * 1024
DEFAULT_BATCH_BYTES = 64 * 1024 * 1024
DEFAULT_BATCH_CHUNKS = 1024
TAG_NAMES = ('end', 'byte', 'short', 'int', 'long', 'float', 'double', 'byte_array', 'string',
             'list', 'compound', 'int_array', 'long_array')
DDL = (
    'CREATE TABLE basis (id INTEGER PRIMARY KEY CHECK(id=1), body BLOB NOT NULL)',
    'CREATE TABLE batch (region TEXT NOT NULL, ordinal INTEGER NOT NULL, body BLOB NOT NULL, '
    'digest TEXT NOT NULL, PRIMARY KEY(region, ordinal)) WITHOUT ROWID',
    'CREATE TABLE artifact (region TEXT NOT NULL, ordinal INTEGER NOT NULL, slot INTEGER NOT NULL, '
    'zlib_nbt BLOB NOT NULL, PRIMARY KEY(region, ordinal, slot), '
    'FOREIGN KEY(region, ordinal) REFERENCES batch(region, ordinal)) WITHOUT ROWID',
)
WORKER_SOURCES = (*native.JAVA_FILES, *(native.TOOLS / name for name in (
    'normalize_hub_legacy_chunks.py', 'migration_codec.py', 'legacy_world.py', 'scan_hub_physical.py',
    'verify_hub_legacy_chunk_dfu.py')))


def _snapshot_context(world, files):
    # The fixed native worker supplies only the dimension key and flat generator
    # key to CHUNK DFU. Bind the actual definition/settings and level.dat, not
    # caller-supplied context labels or the top-level server generator.
    packs = world / 'datapacks'
    independent(packs, directory=True)
    independent(packs / PACK, directory=True)
    if {entry.name for entry in packs.iterdir()} != {PACK}:
        raise ValueError('Expected only the exact Hub registration filesystem datapack')
    raw = checked_bytes(world / DEFINITION, files[DEFINITION], LIMIT)
    level = checked_bytes(world / 'level.dat', files['level.dat'], LIMIT)
    definition = strict_json(raw)
    if (definition.get('type') != 'minecraft:overworld'
            or definition.get('generator', {}).get('type') != GENERATOR
            or not isinstance(definition['generator'].get('settings'), (dict, str))):
        raise ValueError('Expected minecraft:witchcraft_and_wizardry with the flat overworld generator')
    data = _inflate(level, LIMIT, 31) if level.startswith(b'\x1f\x8b') else level
    saved = compound(compound(Nbt(data).root()[1])[b'Data'])
    config = compound(saved[b'DataPacks'])
    enabled, disabled = ([tag.value() for tag in members(config[key], 8)] for key in (b'Enabled', b'Disabled'))
    if enabled != PACKS or set(enabled) & set(disabled):
        raise ValueError('Unexpected active Hub registration datapack configuration')
    worldgen = saved.get(b'WorldGenSettings')
    dimensions = compound(worldgen).get(b'dimensions') if worldgen is not None else None
    stored = compound(dimensions).get(DIMENSION.encode('ascii')) if dimensions is not None else None
    if stored is not None:
        dimension = compound(stored)
        generator = compound(dimension[b'generator'])
        if (dimension[b'type'].kind != 8 or dimension[b'type'].value() != 'minecraft:overworld'
                or generator[b'type'].kind != 8 or generator[b'type'].value() != GENERATOR):
            raise ValueError('Persisted Hub worldgen conflicts with the flat registration pack')
    return {'dimension': DIMENSION, 'generator': GENERATOR, 'enabled_packs': enabled,
            'definition_sha256': sha(raw), 'level_data_sha256': sha(level)}


def _inflate(raw, limit, wbits=zlib.MAX_WBITS):
    decoder = zlib.decompressobj(wbits)
    result = decoder.decompress(raw, limit + 1)
    if len(result) > limit or not decoder.eof or decoder.unused_data or decoder.unconsumed_tail:
        raise ValueError('Invalid, trailing or oversized compressed NBT')
    return result


def _pinned_report(path, digest):
    if not native._sha(digest):
        raise ValueError('Explicit inventory and audit SHA-256 pins are required')
    path = artifact(Path(path))
    with path.open('rb') as stream:
        raw = stream.read(MAX_REPORT_BYTES + 1)
    if len(raw) > MAX_REPORT_BYTES or sha(raw) != digest:
        raise ValueError(f'Report does not match the explicit SHA-256 or size limit: {path.name}')
    return strict_json(raw)


def _counts(raw):
    if not isinstance(raw, dict):
        raise ValueError('Expected a DataVersion census')
    result = Counter()
    for version, count in raw.items():
        if (not re.fullmatch(r'[1-9][0-9]{0,9}', version) or not native.MIN_VERSION <= int(version) <= native.CURRENT
                or type(count) is not int or count <= 0):
            raise ValueError(f'Unsupported version or count in audited census: {version!r}')
        result[int(version)] = count
    return result


def _match(world, files, source_sha, inv, inv_sha, audit):
    if (inv['schema'] != INVENTORY or inv['world'] != world.as_posix() or inv['dimension'] != DIMENSION
            or inv['world_role'] != ROLE or inv['complete'] is not True or inv['sha256_verified_pre_post'] is not True
            or inv['read_errors'] != [] or inv['workflow'] != {'source_manifest_sha256': source_sha,
                                                              'world_tree_sha256': tree_sha(files)}):
        raise ValueError('Inventory is not the complete bound Hub rehearsal')
    basis = audit['basis']
    if (audit['schema'] != 'arcana-hub-material-audit-v1'
            or (basis['world'], basis['world_role'], basis['dimension'], basis['native_data_version']) !=
            (world.as_posix(), ROLE, DIMENSION, native.CURRENT) or basis['inventory']['sha256'] != inv_sha
            or basis['archive']['sha256'] != PACK_SHA or basis['vanilla_client']['sha256'] != CLIENT_SHA
            or basis['regions'] != len(inv['regions']) or basis['chunks'] != inv['chunks']
            or audit['raw_states'].keys() != inv['states'].keys()):
        raise ValueError('Audit does not cover this exact pinned Hub inventory and resources')
    for state, row in inv['states'].items():
        audited = audit['raw_states'][state]
        if (audited['cells'] != row['cells'] or audited['by_version'].keys() != row['by_version'].keys()
                or any(part['cells'] != audited['by_version'][dv]['cells'] for dv, part in row['by_version'].items())):
            raise ValueError(f'Audit version/occupancy coverage differs for {state!r}')
    prefix = REGION_SUBPATH.as_posix() + '/'
    snapshot, region_counts, total = {}, {}, Counter()
    for name, record in sorted((inv['regions'] | inv['external_files']).items()):
        pattern, kind, extension = (REGION, 'r', 'mca') if name in inv['regions'] else (EXTERNAL, 'c', 'mcc')
        coords = location(name, pattern, kind, extension)
        rel = prefix + name
        if (name in inv['regions'] and name in inv['external_files'] or record['path'] != rel
                or record['position'] != list(coords)
                or files.get(rel) != {key: record[key] for key in ('bytes', 'sha256')}):
            raise ValueError(f'Inventory Anvil preimage differs: {name}')
        snapshot[name] = record
        if kind == 'r':
            counts = _counts(record['data_versions'])
            if type(record['chunks']) is not int or record['chunks'] != counts.total() or counts.total() > 1024:
                raise ValueError(f'Invalid occupied-slot census: {name}')
            region_counts[name] = counts
            total.update(counts)
    actual = {name.removeprefix(prefix) for name in files if name.startswith(prefix)
              and Path(name).suffix.lower() in ('.mca', '.mcc', '.mcr')}
    if (not region_counts or actual != snapshot.keys() or total != _counts(inv['data_versions'])
            or inv['chunks'] != total.total()):
        raise ValueError('Inventory omits Anvil files or disagrees with its whole-Hub census')
    return snapshot, region_counts


def _root(raw, position, *, expected=None):
    name, tag = Nbt(raw).root()
    fields = compound(tag)
    inner = compound(fields.get(b'Level', tag))
    required = (fields[b'DataVersion'], inner[b'xPos'], inner[b'zPos'])
    if (name != b'' or any(item.kind != 3 for item in required) or b'__context' in fields or b'__context' in inner
            or (inner is not fields and ({b'xPos', b'zPos', b'Sections', b'sections'} & fields.keys()
                                          or b'DataVersion' in inner))):
        raise ValueError(f'Ambiguous chunk NBT header at {position}')
    version, x, z = (item.value() for item in required)
    if ((x, z) != position or not native.MIN_VERSION <= version <= native.CURRENT
            or (expected is not None and (version != expected or inner is not fields))):
        raise ValueError(f'Unexpected chunk version or position at {position}')
    return version, fields, inner


def _palettes(fields, version):
    result = {}
    for tag in members(field(fields, b'sections', b'Sections'), 10):
        sy, states, data, padded = section_data(tag, version)
        if sy in result:
            raise ValueError(f'Duplicate palette section Y={sy}')
        result[sy] = (states, data, padded) if states else None
    return {sy: value for sy, value in result.items() if value is not None}


def _indexes(states, packed, padded):
    if packed is None:
        yield from (0 for _ in range(CELLS))
        return
    width = max(4, (len(states) - 1).bit_length())
    mask = (1 << width) - 1
    for _, length, word in packed_groups(packed, width, padded):
        for _ in range(length):
            yield word & mask
            word >>= width


def _pairs(before, after):
    a, raw_a, pad_a = before
    b, raw_b, pad_b = after
    if raw_a is None or raw_b is None or (raw_a == raw_b and pad_a == pad_b
           and max(4, (len(a) - 1).bit_length()) == max(4, (len(b) - 1).bit_length())):
        pairs = Counter()
        if raw_a is None:
            for j, (n, _) in occupied(*after).items():
                pairs[a[0], b[j]] += n
        else:
            for i, (n, _) in occupied(*before).items():
                pairs[a[i], b[0 if raw_b is None else i]] += n
        return pairs
    pairs = Counter(zip(_indexes(*before), _indexes(*after), strict=True))
    states = Counter()
    for (i, j), n in pairs.items():
        states[a[i], b[j]] += n
    return states


def _typed_changes(source, after):
    address = source.x, source.z
    _, before_root, before_fields = _root(source.raw, address)
    _, after_root, after_fields = _root(after, address, expected=native.CURRENT)
    layer_a, layer_b = _palettes(before_fields, source.version), _palettes(after_fields, native.CURRENT)
    tags, terrain = Counter(), Counter()
    for key in before_root.keys() | after_root.keys():
        a, b = before_root.get(key), after_root.get(key)
        if a is None:
            tags[f'added:{TAG_NAMES[b.kind]}'] += 1
        elif b is None:
            tags[f'removed:{TAG_NAMES[a.kind]}'] += 1
        elif a.kind != b.kind:
            tags[f'type_changed:{TAG_NAMES[a.kind]}->{TAG_NAMES[b.kind]}'] += 1
        elif a != b:
            tags[f'value_changed:{TAG_NAMES[a.kind]}'] += 1
    for sy in layer_a.keys() | layer_b.keys():
        a, b = layer_a.get(sy), layer_b.get(sy)
        left = {s for s in a[0] if s.startswith('arcana:')} if a else set()
        right = {s for s in b[0] if s.startswith('arcana:')} if b else set()
        if left != right:
            raise ValueError(f'Arcana palette membership/properties changed at {address} Y={sy}')
        terrain['arcana_distinct_section_palette_states_retained'] += len(left)
        if a is None or b is None:
            terrain['added_stored_cells' if a is None else 'removed_stored_cells'] += CELLS
            continue
        for (old, new), count in _pairs(a, b).items():
            if old != new and (old.startswith('arcana:') or new.startswith('arcana:')):
                raise ValueError(f'Occupied Arcana state changed at {address} Y={sy}')
            if old == new and old.startswith('arcana:'):
                terrain['arcana_cells_retained'] += count
            bucket = ('unchanged_cells' if old == new else 'block_id_changed_cells'
                      if old.partition('[')[0] != new.partition('[')[0] else 'properties_changed_cells')
            terrain[bucket] += count
    return tags, terrain


def _binding():
    def file_sha(path):
        independent(path)
        with path.open('rb') as stream:
            return hashlib.file_digest(stream, 'sha256').hexdigest()
    return {'worker': {'minecraft_bundle_sha256': native.BUNDLE_SHA,
                       'source_sha256': {path.name: file_sha(path) for path in WORKER_SOURCES}},
            'queue_sha256': file_sha(Path(__file__).resolve()),
            'java_runtime_sha256': {path.name: file_sha(path) for path in (
                native.JDK / 'java.exe', native.JDK / 'javac.exe', native.JDK.parent / 'lib' / 'modules')}}


def _open_checkpoint(stack, path, basis, *, prepared_basis_sha=None):
    read_only = prepared_basis_sha is not None
    path = Path(path).absolute()
    canonical_tree(BUILD)
    if path.parent != BUILD or not re.fullmatch(r'hub-material-native-[a-zA-Z0-9_-]+\.sqlite3', path.name):
        raise ValueError('Checkpoint must be hub-material-native-*.sqlite3 directly under arcana-fabric/build')
    for suffix in ('', '-journal', '-wal', '-shm'):
        node = path.with_name(path.name + suffix)
        if os.path.lexists(node):
            independent(node)
            if suffix in ('-wal', '-shm'):
                raise ValueError('WAL checkpoint sidecars are not supported')
    db = stack.enter_context(closing(sqlite3.connect(path.as_uri() + '?mode=ro' if read_only else path,
                                                   uri=read_only, timeout=0)))
    db.setlimit(sqlite3.SQLITE_LIMIT_LENGTH, MAX_REPORT_BYTES)
    db.execute('PRAGMA trusted_schema=OFF')
    db.execute('PRAGMA foreign_keys=ON')
    db.execute('PRAGMA synchronous=FULL')
    if db.execute('PRAGMA journal_mode').fetchone() != ('delete',):
        raise ValueError('Unexpected checkpoint journal mode')
    existing = {row[0] for row in db.execute('SELECT sql FROM sqlite_schema')}
    body = json_bytes(basis)
    if read_only and existing == set(DDL):
        row = db.execute('SELECT body FROM basis WHERE id=1').fetchone()
        if row is None or sha(row[0]) != prepared_basis_sha:
            raise ValueError('Checkpoint does not match the completed preparation receipt')
        recorded = strict_json(row[0])
        # The complete preparation receipt binds the producer. The reader verifies
        # the same world, worker and request shape even if orchestration changed.
        body = json_bytes(basis | {'queue_sha256': recorded['queue_sha256']})
    if not existing and not read_only:
        with db:
            db.execute('BEGIN IMMEDIATE')
            for sql in DDL:
                db.execute(sql)
            db.execute('INSERT INTO basis VALUES (1, ?)', (body,))
    elif existing != set(DDL) or db.execute('SELECT id, body FROM basis').fetchall() != [(1, body)]:
        raise ValueError('Checkpoint schema or exact world/audit/context/worker/batch binding differs')
    if db.execute('PRAGMA foreign_key_check').fetchone() is not None:
        raise ValueError('Checkpoint contains orphan artifacts')
    return db, sha(body)


def _batch_result(db, region, ordinal, chunks, external, context_sha, worker_binding, worker, *, verified=None):
    key = region, ordinal
    request = native._request(chunks, context_sha)
    request_sha = sha(native.json_bytes(request))
    saved = db.execute('SELECT body, digest FROM batch WHERE region=? AND ordinal=?', key).fetchone()
    if saved is None and worker is None:
        return None
    if saved:
        raw, digest = saved
        if sha(raw) != digest:
            raise ValueError(f'Checkpoint receipt SHA-256 mismatch: {region} batch {ordinal}')
        report = strict_json(raw)
        proof = report['native']
    else:
        fixed, proof = worker.normalize(chunks, context_proof_sha256=context_sha)
    if (proof['requests_sha256'] != request_sha or proof['context_proof_sha256'] != context_sha
            or proof['worker_binding'] != worker_binding or proof['candidate_write_authority'] is not False
            or len(proof['chunks']) != len(chunks)):
        raise ValueError(f'Native proof binding differs: {region} batch {ordinal}')
    tags, terrain = Counter(), Counter()
    if saved:
        if report['external_slots'] != external:
            raise ValueError(f'Checkpoint storage type differs: {region} batch {ordinal}')
        stored = iter(db.execute('SELECT slot, zlib_nbt FROM artifact WHERE region=? AND ordinal=? ORDER BY slot', key))
    else:
        stored = ((slot, fixed[slot]) for slot in sorted(fixed))
    for chunk, row, (slot, payload) in zip(chunks, proof['chunks'], stored, strict=True):
        if (slot != chunk.slot or (row['slot'], row['sha256'], row['normalized_data_version']) !=
                (slot, chunk.sha256, native.CURRENT) or not 0 < row['normalized_bytes'] <= LIMIT):
            raise ValueError(f'Checkpoint output differs from occupied request: {region} slot {slot}')
        after = _inflate(payload, row['normalized_bytes']) if saved else payload
        if len(after) != row['normalized_bytes'] or sha(after) != row['normalized_sha256']:
            raise ValueError(f'Checkpoint artifact SHA-256 mismatch: {region} slot {slot}')
        if verified is not None:
            verified[slot] = after
        if not saved:
            t, s = _typed_changes(chunk, after)
            tags.update(t)
            terrain.update(s)
    if not saved:
        report = {'native': proof, 'external_slots': external, 'root_nbt_tags': dict(tags), 'terrain': dict(terrain)}
        raw = json_bytes(report)
        digest = sha(raw)
        with db:
            db.execute('INSERT INTO batch VALUES (?, ?, ?, ?)', (*key, raw, digest))
            db.executemany('INSERT INTO artifact VALUES (?, ?, ?, ?)',
                           ((*key, c.slot, zlib.compress(fixed[c.slot], level=1)) for c in chunks))
    return digest, report['root_nbt_tags'], report['terrain']


def _batches(region, path, expected, count, byte_limit):
    census, current, external, byte_total = Counter(), [], [], 0
    for slot, item in sorted(region.chunks.items()):
        raw = item.payload(path)
        version, _, _ = _root(raw, item.position)
        census[version] += 1
        if census[version] > expected[version]:
            raise ValueError(f'Occupied chunk DataVersions differ from audited census: {path.name} slot {slot}')
        if version == native.CURRENT:
            continue
        if current and (len(current) >= count or byte_total + len(raw) > byte_limit):
            yield current, external
            current, external, byte_total = [], [], 0
        if len(raw) > byte_limit:
            raise ValueError(f'Raw chunk exceeds selected batch byte limit: {path.name} slot {slot}')
        current.append(native.RawChunk(slot, *item.position, version, raw, sha(raw)))
        byte_total += len(raw)
        if item.external:
            external.append(slot)
    if census != expected:
        raise ValueError(f'Occupied chunk DataVersions differ from audited census: {path.name}')
    if current:
        yield current, external


def _basis(world, files, source_sha, inventory_sha256, audit_sha256, batch_chunks, batch_bytes):
    context = _snapshot_context(world, files)
    return {'schema': SCHEMA, 'world': world.as_posix(), 'world_tree_sha256': tree_sha(files),
            'source_manifest_sha256': source_sha, 'context': context, 'context_sha256': sha(json_bytes(context)),
            'inventory_sha256': inventory_sha256, 'audit_sha256': audit_sha256, 'target': native.CURRENT,
            'batch_chunks': batch_chunks, 'batch_bytes': batch_bytes, **_binding()}


def checkpoint_edits(world, files, source_sha, inv, inv_sha, audit, audit_sha, checkpoint_path, receipt, lock):
    """Read back a finished checkpoint and rebuild only its exact captured Hub region slots."""
    if receipt.get('schema') != SCHEMA or receipt.get('complete') is not True:
        raise ValueError('Legacy checkpoint preparation is incomplete')
    basis = _basis(world, files, source_sha, inv_sha, audit_sha, DEFAULT_BATCH_CHUNKS, DEFAULT_BATCH_BYTES)
    snapshot, regions = _match(world, files, source_sha, inv, inv_sha, audit)
    if inv['external_files']:
        raise ValueError('Legacy checkpoint application requires a region-only snapshot')
    directory = region_directory(world)
    with ExitStack() as stack:
        db, bound = _open_checkpoint(stack, checkpoint_path, basis, prepared_basis_sha=receipt['basis_sha256'])
        known = set(db.execute('SELECT region, ordinal FROM batch'))
        chain = hashlib.sha256(bytes.fromhex(bound))
        total = 0
        for name, expected in regions.items():
            path = CheckedRegionPath(directory / name, snapshot, {})
            region = Region(path)
            if region.errors or len(region.chunks) != expected.total():
                raise ValueError(f'Malformed or inconsistent Anvil occupancy: {name}')
            updates, slots = {}, {}
            for ordinal, (chunks, external) in enumerate(_batches(
                    region, path, expected, basis['batch_chunks'], basis['batch_bytes'])):
                key = name, ordinal
                if key not in known or external:
                    raise ValueError(f'Missing or external legacy checkpoint data: {name}, batch {ordinal}')
                result = _batch_result(db, name, ordinal, chunks, external, basis['context_sha256'], basis['worker'],
                                       None, verified=updates)
                known.remove(key)
                chain.update(json_bytes([name, ordinal, result[0]]))
                slots.update({str(chunk.slot): {'position': [chunk.x, chunk.z], 'before_sha256': chunk.sha256,
                                                'after_sha256': sha(updates[chunk.slot])} for chunk in chunks})
            if updates:
                total += len(updates)
                image = region.rebuild(updates)
                region.verify_replacement(Region(path, raw=image), updates)
                yield Edit(HUB_REGION + name, region.data, image, slots)
        if (known or total != receipt['audited_old_chunks'] or total != receipt['prepared_old_chunks']
                or chain.hexdigest() != receipt['checkpoint_sha256'] or hash_tree(world) != files):
            raise ValueError('Checkpoint entries or complete world fingerprint did not reconcile')
        assert_lock(world, lock)


def prepare(world, inventory_path, audit_path, checkpoint_path, *, inventory_sha256, audit_sha256,
            batch_chunks=DEFAULT_BATCH_CHUNKS, batch_bytes=DEFAULT_BATCH_BYTES, max_new_batches=None, progress=None):
    """Prepare all audited old slots; optionally cap new JVM runs for this invocation.

    A capped invocation still scans the audit scope, and reports complete=False
    if work is pending. A JVM, I/O or validation failure propagates; only whole
    successful batches are committed. Resume with the same pins and batch shape.
    The returned digest is a deterministic binding, not an apply manifest.
    """
    if (type(batch_chunks) is not int or not 1 <= batch_chunks <= 1024 or type(batch_bytes) is not int
            or not 1 <= batch_bytes <= DEFAULT_BATCH_BYTES or (max_new_batches is not None
                and (type(max_new_batches) is not int or max_new_batches < 0))):
        raise ValueError('Invalid bounded normalization batch settings')
    world, source, source_sha = open_candidate(Path(world))
    if any(os.path.lexists(world.parent / journal) for journal in (NORMALIZATION, TRANSACTION)):
        raise ValueError('Only a fresh isolated workflow copy can be prepared')
    inv = _pinned_report(inventory_path, inventory_sha256)
    audit = _pinned_report(audit_path, audit_sha256)
    with ExitStack() as stack:
        lock = stack.enter_context(session_lock(world, False))
        files = hash_tree(world)
        if files != source['files']:
            raise ValueError('Rehearsal does not match the exact source manifest')
        snapshot, regions = _match(world, files, source_sha, inv, inventory_sha256, audit)
        basis = _basis(world, files, source_sha, inventory_sha256, audit_sha256, batch_chunks, batch_bytes)
        db, bound = _open_checkpoint(stack, checkpoint_path, basis)
        directory = region_directory(world)
        known = set(db.execute('SELECT region, ordinal FROM batch'))
        chain, references = hashlib.sha256(bytes.fromhex(bound)), {}
        tags, terrain, totals = Counter(), Counter(), Counter()
        worker = None
        for name, expected in regions.items():
            region_references = {}
            path = CheckedRegionPath(directory / name, snapshot, region_references)
            region = Region(path)
            if region.errors or len(region.chunks) != expected.total():
                raise ValueError(f'Malformed or inconsistent Anvil occupancy: {name}')
            old = expected.total() - expected[native.CURRENT]
            totals['old_regions'] += bool(old)
            totals['audited_old_chunks'] += old
            for ordinal, (chunks, external) in enumerate(_batches(region, path, expected, batch_chunks, batch_bytes)):
                key = name, ordinal
                exists = key in known
                has_budget = max_new_batches is None or totals['new_batches'] < max_new_batches
                if not exists and has_budget and worker is None:
                    worker = stack.enter_context(native.NativeChunkNormalizer())
                result = _batch_result(db, name, ordinal, chunks, external, basis['context_sha256'],
                                       basis['worker'], worker if has_budget and not exists else None)
                if result is None:
                    totals['pending_batches'] += 1
                    continue
                known.discard(key)
                digest, root, block = result
                chain.update(json_bytes([name, ordinal, digest]))
                tags.update(root)
                terrain.update(block)
                totals['resumed_batches' if exists else 'new_batches'] += 1
                totals['prepared_old_chunks'] += len(chunks)
                totals['prepared_external_chunks'] += len(external)
                if progress is not None and not exists:
                    progress(name, ordinal, totals['prepared_old_chunks'])
            if (sorted(region_references) != snapshot[name]['external_chunks']
                    or references.keys() & region_references.keys()):
                raise ValueError(f'External Anvil references differ from the audited inventory: {name}')
            references.update(region_references)
        if (known or set(inv['external_files']) != references.keys()
                or any(snapshot[child]['referenced_by'] != parent for child, parent in references.items())):
            raise ValueError('Checkpoint contains unknown batches or audited external references do not reconcile')
        if hash_tree(world) != files or _snapshot_context(world, files) != basis['context']:
            raise ValueError('Read-only Hub snapshot or flat context changed during preparation')
        assert_lock(world, lock)
    return {'schema': SCHEMA, 'basis_sha256': bound, 'checkpoint_sha256': chain.hexdigest(),
            'complete': totals['prepared_old_chunks'] == totals['audited_old_chunks'] and not totals['pending_batches'],
            'world_writes': False, 'promotion_authorized': False, 'candidate_jar_registry_verified': False,
            'audited_regions': len(regions), **{key: totals[key] for key in ('audited_old_chunks', 'prepared_old_chunks',
                'old_regions', 'prepared_external_chunks', 'new_batches', 'resumed_batches', 'pending_batches')},
            'changes': {'root_nbt_tags': dict(tags), 'terrain': dict(terrain)}}
