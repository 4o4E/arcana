"""Offline 26.3 CHUNK normalizer for an already verified, immutable Hub snapshot.

Call with a region batch of RawChunk records for *occupied* legacy slots. The
caller must establish occupancy from the Anvil header, authenticate the source
snapshot (including the Hub's flat generator), and recheck it independently.
The normalizer binds the caller's context evidence SHA-256, but cannot verify
that evidence from a digest alone and does not authorize candidate writes.

`with NativeChunkNormalizer() as native: output, proof = native.normalize(
    chunks, context_proof_sha256=verified_context_digest)`

The output maps each requested slot to serialized native, uncompressed NBT.
Only caller-provided bytes enter the worker: no world paths are accepted. The
worker stages fresh raw artifacts under build scratch, verifies the entire
batch, and removes scratch on return. The transaction can persist the returned
proof and raw bytes itself for resumable processing, with its own source and
artifact provenance checks.
"""

from dataclasses import dataclass
import io
from itertools import islice
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import zipfile

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
from migration_codec import LIMIT, Nbt
from scan_hub_physical import writer_root_header
from verify_hub_legacy_chunk_dfu import (BUILD, BUNDLE, BUNDLE_SHA, DIMENSION, GENERATOR,
                                        JDK, MAX_PAYLOAD, SOURCE, CURRENT, digest,
                                        independent, java_env, json_bytes, pinned)

JAVA_FILES = tuple(SOURCE / (name + '.java') for name in ('LegacyHubChunkNormalizer', 'LegacyHubChunkEvidence'))
MAIN = 'dev.mcharry.arcana.decor.material.LegacyHubChunkNormalizer'
REQUEST = 'arcana-hub-native-chunk-normalize-request-v1'
RECEIPT = 'arcana-hub-native-chunk-normalize-receipt-v2'
TYPED_SECTIONS = 'typed_section_list'
ABSENT_EMPTY_SECTIONS = 'absent_empty_protochunk'
MIN_VERSION = 1451
MAX_RECEIPT = 4 * 1024 * 1024
SHA = re.compile('[0-9a-f]{64}')
COVERAGE_FIELDS = {'sections_with_palettes', 'sections_without_palettes', 'stored_cells', 'compound_palette_entries',
                   'text_palette_entries', 'non_vanilla_palette_entries', 'non_vanilla_cells'}


@dataclass(frozen=True, slots=True)
class RawChunk:
    slot: int
    x: int
    z: int
    version: int
    raw: bytes
    sha256: str


def _sha(value):
    return isinstance(value, str) and SHA.fullmatch(value) is not None


def _compile(work):
    # Keep the previous evidence runner byte-for-byte: its checked receipts
    # themselves bind its source. Use the same pinned native runtime contract.
    bundle = pinned(BUNDLE, BUNDLE_SHA, 96 * 1024 * 1024)
    jars, jars_dir = [], work / 'pinned-runtime'
    jars_dir.mkdir()
    with zipfile.ZipFile(io.BytesIO(bundle)) as archive:
        for folder in ('versions', 'libraries'):
            listing = archive.read(f'META-INF/{folder}.list').decode('ascii')
            for line in listing.splitlines():
                sha, _, entry = line.split('\t')
                data = archive.read(f'META-INF/{folder}/{entry}')
                if digest(data) != sha:
                    raise ValueError(f'pinned Minecraft bundle entry digest mismatch: {entry}')
                path = jars_dir / f'{len(jars)}.jar'
                path.write_bytes(data)
                jars.append(path)
    classes = work / 'classes'
    classes.mkdir()
    classpath = os.pathsep.join(map(str, jars))
    subprocess.run([str(JDK / 'javac.exe'), '--release', '25', '-encoding', 'UTF-8', '-proc:none', '-cp', classpath,
                    '-d', str(classes), *map(str, JAVA_FILES)], check=True, timeout=120, cwd=work, env=java_env())
    if not all((classes / MAIN.rsplit('.', 1)[0].replace('.', '/') / (source.stem + '.class')).is_file()
               for source in JAVA_FILES):
        raise ValueError('scoped javac did not produce the normalization classes')
    return os.pathsep.join((str(classes), classpath))


def _request(chunks, context_sha):
    if not _sha(context_sha):
        raise ValueError('expected the verified flat Hub context proof SHA-256')
    if not 1 <= len(chunks) <= 1024:
        raise ValueError('expected one nonempty region batch (1 to 1024 occupied slots)')
    total = 0
    seen = set()
    rows = []
    region = None
    for chunk in chunks:
        if (not isinstance(chunk, RawChunk) or any(type(n) is not int for n in (chunk.slot, chunk.x, chunk.z, chunk.version))
                or not -2**31 <= chunk.x < 2**31 or not -2**31 <= chunk.z < 2**31):
            raise ValueError('expected integer slot, x/z and DataVersion in every RawChunk')
        location = (chunk.x // 32, chunk.z // 32)
        region = location if region is None else region
        if (location != region or chunk.slot != (chunk.z & 31) * 32 + (chunk.x & 31) or chunk.slot in seen):
            raise ValueError('batch has a duplicate slot, mixed regions or a wrong occupied-slot address')
        seen.add(chunk.slot)
        if not MIN_VERSION <= chunk.version < CURRENT:
            raise ValueError(f'unsupported legacy DataVersion at slot {chunk.slot}: {chunk.version}')
        if type(chunk.raw) is not bytes or not 0 < len(chunk.raw) <= LIMIT:
            raise ValueError(f'expected bounded raw uncompressed NBT bytes at slot {chunk.slot}')
        total += len(chunk.raw)
        if total > MAX_PAYLOAD:
            raise ValueError('total raw NBT exceeds the region batch byte limit')
        if not _sha(chunk.sha256) or digest(chunk.raw) != chunk.sha256:
            raise ValueError(f'raw NBT SHA-256 mismatch at slot {chunk.slot}')
        rows.append({'slot': chunk.slot, 'x': chunk.x, 'z': chunk.z, 'version': chunk.version,
                     'bytes': len(chunk.raw), 'sha256': chunk.sha256})
    return {'schema': REQUEST, 'target': CURRENT, 'dimension': DIMENSION, 'generator': GENERATOR,
            'context_proof_sha256': context_sha, 'region_x': region[0], 'region_z': region[1],
            'chunks': sorted(rows, key=lambda row: row['slot'])}


def _wire_coverage(raw, address, *, sectionless_source=False):
    """Audit the serialized layout, distinguishing actual tags from Java's unwrapped list view."""
    name, tag = Nbt(raw).root()
    fields = tag.data
    if name != b'' or writer_root_header(fields, address) != 'compatible' or b'__context' in fields:
        raise ValueError(f'invalid native normalized NBT header at {address}')
    sections = fields.get(b'sections')
    coverage = dict.fromkeys(('compound', 'string', 'wrapped_string'), 0)
    if (sections is None and sectionless_source and fields[b'Status'].value() in ('empty', 'minecraft:empty')
            and fields.keys().isdisjoint({b'Sections', b'Blocks', b'blocks', b'Add', b'Data',
                                         b'Palette', b'palette', b'BlockStates', b'block_states'})):
        return fields[b'DataVersion'].value(), 0, 0, coverage
    if sections is None or sections.kind != 9 or (sections.data[1] and sections.data[0] != 10):
        raise ValueError(f'invalid native normalized section list at {address}')
    palette_sections = 0
    for section in sections.data[1]:
        block_states = section.data.get(b'block_states')
        if block_states is None:
            continue
        palette_sections += 1
        if block_states.kind != 10:
            raise ValueError(f'unprovable serialized block_states compound at {address}')
        palette = block_states.data.get(b'palette')
        if palette is None or palette.kind != 9 or not palette.data[1] or palette.data[0] not in (8, 10):
            raise ValueError(f'unprovable serialized state palette at {address}')
        for item in palette.data[1]:
            if item.kind == 8:
                coverage['string'] += 1
            elif item.data.keys() == {b''} and item.data[b''].kind == 8:
                coverage['wrapped_string'] += 1
            elif item.data.keys() in ({b'id'}, {b'id', b'properties'}):
                coverage['compound'] += 1
            else:
                raise ValueError(f'unprovable serialized string/compound state wire at {address}')
    return fields[b'DataVersion'].value(), palette_sections, len(sections.data[1]) - palette_sections, coverage


def _result(scratch, request, request_bytes):
    path = scratch / 'receipt.json'
    independent(path)
    with path.open('rb') as stream:
        data = stream.read(MAX_RECEIPT + 1)
    if len(data) > MAX_RECEIPT:
        raise ValueError('oversized native normalization receipt')
    receipt = json.loads(data)
    expected = {key: request[key] for key in ('dimension', 'generator', 'context_proof_sha256', 'region_x', 'region_z')}
    expected.update(schema=RECEIPT, minecraft_version='26.3', target_data_version=CURRENT,
                    requests_sha256=digest(request_bytes), context_proof_verified_by_worker=False,
                    candidate_write_authority=False)
    if (receipt.keys() != expected.keys() | {'chunks'} or any(receipt[key] != value for key, value in expected.items())
            or receipt['candidate_write_authority'] is not False or receipt['context_proof_verified_by_worker'] is not False
            or not isinstance(receipt['chunks'], list) or len(receipt['chunks']) != len(request['chunks'])):
        raise ValueError('native normalization receipt does not cover the exact bound region batch')
    directory = scratch / 'normalized'
    independent(directory, directory=True)
    expected_files = {f'chunk-{row["slot"]}.nbt' for row in request['chunks']}
    if {path.name for path in directory.iterdir()} != expected_files:
        raise ValueError('native normalization artifacts do not match the occupied requests')
    outputs, output_total = {}, 0
    for req, result in zip(request['chunks'], receipt['chunks'], strict=True):
        slot = req['slot']
        name = f'chunk-{slot}.nbt'
        extra = {'normalized_file', 'normalized_data_version', 'normalized_bytes', 'normalized_sha256',
                 'non_vanilla_cells_verified_in_place', 'source_state_coverage', 'native_state_coverage',
                 'source_section_layout'}
        if (result.keys() != req.keys() | extra or any(type(result[k]) is not type(v) or result[k] != v for k, v in req.items())
                or result['normalized_file'] != name or result['normalized_data_version'] != CURRENT
                or type(result['normalized_bytes']) is not int or not 0 < result['normalized_bytes'] <= LIMIT
                or not _sha(result['normalized_sha256'])):
            raise ValueError(f'native normalization before/after binding mismatch at slot {slot}')
        output_total += result['normalized_bytes']
        if output_total > MAX_PAYLOAD:
            raise ValueError('native normalized NBT exceeds the region batch byte limit')
        path = directory / name
        independent(path)
        with path.open('rb') as stream:
            out = stream.read(result['normalized_bytes'] + 1)
        if len(out) != result['normalized_bytes'] or digest(out) != result['normalized_sha256']:
            raise ValueError(f'native normalized NBT SHA-256 mismatch at slot {slot}')
        source, target = result['source_state_coverage'], result['native_state_coverage']
        layout = result['source_section_layout']
        version, with_palettes, without_palettes, wire = _wire_coverage(
            out, (req['x'], req['z']), sectionless_source=layout == ABSENT_EMPTY_SECTIONS)
        if (version != CURRENT or any(r.keys() != COVERAGE_FIELDS or any(type(n) is not int or n < 0 for n in r.values())
                                    or r['stored_cells'] != 4096 * r['sections_with_palettes'] for r in (source, target))
                or layout not in (TYPED_SECTIONS, ABSENT_EMPTY_SECTIONS)
                or layout == ABSENT_EMPTY_SECTIONS and any(source.values())
                or type(result['non_vanilla_cells_verified_in_place']) is not int
                or result['non_vanilla_cells_verified_in_place'] != source['non_vanilla_cells']
                or target['non_vanilla_cells'] != source['non_vanilla_cells']
                or target['sections_with_palettes'] != with_palettes or target['sections_without_palettes'] != without_palettes
                or target['compound_palette_entries'] != wire['compound']
                or target['text_palette_entries'] != wire['string'] + wire['wrapped_string']):
            raise ValueError(f'native normalized state coverage mismatch at slot {slot}')
        result['native_palette_wire_entries'] = wire
        outputs[slot] = out
    receipt['native_receipt_sha256'] = digest(data)
    return outputs, receipt


class NativeChunkNormalizer:
    """Reuse one bootstrapped DataFixer across transactional scratch batches."""

    def __init__(self):
        self._temp = None
        self._work = None
        self._classpath = None
        self._binding = None
        self._process = None

    def __enter__(self):
        if self._temp is not None:
            raise RuntimeError('normalizer is already open')
        independent(BUILD, directory=True)
        self._temp = tempfile.TemporaryDirectory(prefix='hub-native-compile-', dir=BUILD)
        try:
            self._work = Path(self._temp.name)
            sources = (*JAVA_FILES, *(TOOLS / name for name in (Path(__file__).name, 'migration_codec.py',
                       'legacy_world.py', 'scan_hub_physical.py', 'verify_hub_legacy_chunk_dfu.py')))
            hashes = {path.name: digest(path.read_bytes()) for path in sources}
            self._classpath = _compile(self._work)
            if any(digest(path.read_bytes()) != hashes[path.name] for path in sources):
                raise ValueError('native normalization sources changed during scoped compilation')
            self._binding = {'minecraft_bundle_sha256': BUNDLE_SHA, 'source_sha256': hashes}
            return self
        except BaseException:
            self.__exit__(None, None, None)
            raise

    def __exit__(self, *_):
        try:
            self._stop_worker()
        finally:
            self._temp.cleanup()
            self._temp = self._work = self._classpath = self._binding = None

    def _stop_worker(self):
        if self._process is None:
            return
        process, self._process = self._process, None
        try:
            process.stdin.close()
        except BrokenPipeError:
            pass
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()

    def _run_batch(self, scratch):
        log = self._work / 'worker.log'
        if self._process is None or self._process.poll() is not None:
            self._stop_worker()
            with log.open('wb') as output:
                self._process = subprocess.Popen(
                    [str(JDK / 'java.exe'), '-Xmx2G', '-XX:ActiveProcessorCount=4', '-cp', self._classpath,
                     MAIN, '--batch-loop'], stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT,
                    cwd=self._work, env=java_env())
        try:
            self._process.stdin.write((scratch.name + '\n').encode('ascii'))
            self._process.stdin.flush()
            deadline = time.monotonic() + 600
            while not (scratch / 'receipt.json').is_file():
                if self._process.poll() is not None or time.monotonic() >= deadline:
                    break
                time.sleep(0.05)
            else:
                return
        except BrokenPipeError:
            pass
        code = self._process.poll()
        self._stop_worker()
        with log.open('rb') as stream:
            stream.seek(max(0, log.stat().st_size - 12000))
            details = stream.read().decode('utf-8', 'replace').strip()
        raise ValueError(f'native 26.3 Hub CHUNK normalization rejected the batch (exit {code}): {details}')

    def normalize(self, chunks, *, context_proof_sha256):
        if self._classpath is None:
            raise RuntimeError('open NativeChunkNormalizer as a context manager before normalizing')
        # Bound iteration even for callers providing generators.
        chunks = tuple(islice(chunks, 1025))
        request = _request(chunks, context_proof_sha256)
        request_bytes = json_bytes(request)
        with tempfile.TemporaryDirectory(prefix='legacy-chunk-normalizer-', dir=self._work) as scratch_name:
            scratch = Path(scratch_name)
            (scratch / 'requests.json').write_bytes(request_bytes)
            with (scratch / 'input.nbt').open('xb') as payload:
                for chunk in sorted(chunks, key=lambda c: c.slot):
                    payload.write(chunk.raw)
            self._run_batch(scratch)
            outputs, receipt = _result(scratch, request, request_bytes)
        receipt['worker_binding'] = {'minecraft_bundle_sha256': self._binding['minecraft_bundle_sha256'],
                                     'source_sha256': dict(self._binding['source_sha256'])}
        return outputs, receipt
