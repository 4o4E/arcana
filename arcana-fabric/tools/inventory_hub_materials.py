"""Exact occupied-state inventory for the verified post-1.6 Hub QA reopen (read only).

Run with Python -IB. The CLI accepts no alternative world or region subset.
No registry, default state, DataFixer, or migration policy is used to rewrite IDs.
"""

import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
from functools import lru_cache
import hashlib
import io
import os
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub_bulk_palette import independent
from migration_codec import LIMIT, REGION, decode_mutf
from scan_hub_physical import (AIR, BUILD, CURRENT, READ_ERRORS, artifact, compound, field,
                               integer, inventory, members, palette_entry, parse_state,
                               write_json, xyz)

SCHEMA = 'arcana-hub-materials-inventory-v1'
DIMENSION = 'minecraft:witchcraft_and_wizardry'
REGION_SUBPATH = Path('dimensions/minecraft/witchcraft_and_wizardry/region')
QA_WORLD = Path('E:/MCharry/fabric-hub16-reopen-ddq1lyax/world')
QA_WORLD_ROLE = 'verified_post_1_6_qa_reopen'
WORKFLOW_WORLD_ROLE = 'hub_material_workflow_candidate'
WORKSPACE = Path(__file__).resolve().parents[2]
WORKFLOW_DIRECTORY = re.compile(r'fabric-hub-material-run-[a-z0-9_]+\Z')
WORKFLOW_MARKER = '.arcana-hub-material-workflow'
WORKFLOW_MARKER_BYTES = b'arcana-hub-material-workflow-v1\n'
OUTPUT = BUILD / 'hub-materials-inventory.json'
EXTERNAL = re.compile(r'c\.(-?\d+)\.(-?\d+)\.mcc\Z')
NO_STATE_FIELDS = {b'Y', b'y', b'BlockLight', b'SkyLight', b'block_light', b'sky_light', b'biomes'}


def location(name, pattern, prefix, suffix):
    match = pattern.fullmatch(name)
    if match is None:
        raise ValueError(f'invalid Anvil filename: {name}')
    x, z = map(int, match.groups())
    if name != f'{prefix}.{x}.{z}.{suffix}':
        raise ValueError(f'noncanonical Anvil filename: {name}')
    return x, z


def validate_qa_world():
    world = QA_WORLD.absolute()
    for directory in (*reversed(world.parents), world):
        independent(directory, directory=True)
    return world


def validate_workflow_world(world):
    """Check an orchestrator-marked isolated copy; the caller holds its lock and pins."""
    world = Path(world)
    if (not world.is_absolute() or world.name != 'world' or world.parent.parent != WORKSPACE
            or not WORKFLOW_DIRECTORY.fullmatch(world.parent.name)):
        raise ValueError(f'expected a canonical isolated Hub material workflow world: {world}')
    for directory in (*reversed(world.parents), world):
        independent(directory, directory=True)
    resolved = world.resolve(strict=True)
    if world.as_posix() != resolved.as_posix():
        raise ValueError(f'expected canonical spelling of Hub material workflow world: {world}')
    marker = world.parent / WORKFLOW_MARKER
    signature = file_signature(independent(marker))
    with marker.open('rb') as stream:
        if (file_signature(os.fstat(stream.fileno())) != signature
                or stream.read(len(WORKFLOW_MARKER_BYTES) + 1) != WORKFLOW_MARKER_BYTES
                or file_signature(os.fstat(stream.fileno())) != signature):
            raise ValueError(f'incorrect or changed Hub material workflow marker: {marker}')
    if file_signature(independent(marker)) != signature:
        raise ValueError(f'changed Hub material workflow marker: {marker}')
    return resolved


def region_directory(world):
    directory = world
    for name in REGION_SUBPATH.parts:
        directory = directory / name
        independent(directory, directory=True)
    return directory


def file_signature(info):
    # Windows path and handle APIs can report different st_ctime_ns values.
    return info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_nlink


def anvil_snapshot(directory):
    """Index every MCA and MCC, including unallocated regions and orphan sidecars."""
    independent(directory, directory=True)
    result = {}
    for path in directory.iterdir():
        suffix = path.suffix.lower()
        if suffix == '.mca':
            coord = location(path.name, REGION, 'r', 'mca')
        elif suffix == '.mcc':
            coord = location(path.name, EXTERNAL, 'c', 'mcc')
        elif suffix == '.mcr':
            raise ValueError(f'unsupported non-Anvil region storage (not assumed empty): {path}')
        else:
            continue
        before = independent(path)
        signature = file_signature(before)
        with path.open('rb') as stream:
            if file_signature(os.fstat(stream.fileno())) != signature:
                raise ValueError(f'Anvil input changed while opening: {path}')
            digest = hashlib.file_digest(stream, 'sha256').hexdigest()
            if file_signature(os.fstat(stream.fileno())) != signature:
                raise ValueError(f'Anvil input changed while hashing: {path}')
        if file_signature(independent(path)) != signature:
            raise ValueError(f'Anvil file path changed while hashing: {path}')
        result[path.name] = {'path': (REGION_SUBPATH / path.name).as_posix(), 'sha256': digest,
                             'bytes': before.st_size, 'position': list(coord)}
    if not any(REGION.fullmatch(name) for name in result):
        raise ValueError(f'no MCA files in {directory}')
    return result


def checked_bytes(path, record, limit=None):
    before = file_signature(independent(path))
    with path.open('rb') as stream:
        if file_signature(os.fstat(stream.fileno())) != before:
            raise ValueError(f'Anvil input changed while opening: {path}')
        data = stream.read() if limit is None else stream.read(limit + 1)
        if file_signature(os.fstat(stream.fileno())) != before:
            raise ValueError(f'Anvil input changed while reading: {path}')
    if (limit is not None and len(data) > limit) or len(data) != record['bytes'] or (
            hashlib.sha256(data).hexdigest() != record['sha256']):
        raise ValueError(f'Anvil bytes differ from the pre-scan inventory or exceed decoder limit: {path}')
    return data


@dataclass
class CheckedRegionPath:
    """The path operations used by migration_codec.Region/Chunk, bound to actual digests."""
    path: Path
    snapshot: dict
    references: dict

    @property
    def name(self):
        return self.path.name

    def read_bytes(self):
        return checked_bytes(self.path, self.snapshot[self.name])

    def with_name(self, name):
        if not EXTERNAL.fullmatch(name) or name not in self.snapshot:
            raise ValueError(f'missing indexed external Anvil chunk: {name}')
        return CheckedExternalPath(self.path.with_name(name), self.snapshot[name], self.references, self.name)


@dataclass
class CheckedExternalPath:
    path: Path
    record: dict
    references: dict
    region: str

    def open(self, mode):
        if mode != 'rb':
            raise ValueError('external Anvil payload must be opened read-only')
        name = self.path.name
        if name in self.references:
            raise ValueError(f'external Anvil payload referenced more than once: {name}')
        data = checked_bytes(self.path, self.record, LIMIT)
        self.references[name] = self.region
        return io.BytesIO(data)


@lru_cache(maxsize=32768)
def string_form(encoding, raw):
    return (encoding, decode_mutf(raw))


@lru_cache(maxsize=65536)
def compound_form(name_key, name_raw, props_key, pairs):
    return ('compound', decode_mutf(name_key), decode_mutf(name_raw),
            None if props_key is None else decode_mutf(props_key),
            tuple((decode_mutf(k), decode_mutf(v)) for k, v in pairs))


def raw_form(tag, expected):
    if palette_entry(tag) != expected:
        raise ValueError('raw palette entry does not match decoded state')
    if tag.kind == 8:
        return string_form('string', tag.data)
    fields = compound(tag)
    if fields.keys() == {b''} and fields[b''].kind == 8:
        return string_form('wrapped_string', fields[b''].data)
    name_key = next(k for k in (b'Name', b'name', b'id', b'Id') if k in fields)
    props_key = next((k for k in (b'Properties', b'properties') if k in fields), None)
    unknown = fields.keys() - {name_key, props_key}
    if unknown:
        raise ValueError(f'unknown occupied palette metadata: {sorted(unknown)!r}')
    return compound_form(name_key, fields[name_key].data, props_key,
                         () if props_key is None else tuple((k, v.data) for k, v in compound(fields[props_key]).items()))


def form_json(key):
    if key[0] != 'compound':
        return {'encoding': key[0], 'text': key[1]}
    return {'encoding': key[0], 'name_key': key[1], 'name': key[2], 'properties_key': key[3],
            'properties': [list(pair) for pair in key[4]]}


def section_palette(section):
    modern = section.get(b'block_states')
    if modern is not None:
        nested = compound(modern)
        unknown = nested.keys() - {b'palette', b'Palette', b'data', b'BlockStates'}
        if unknown:
            raise ValueError(f'unknown nested block-state storage: {sorted(unknown)!r}')
        return field(nested, b'palette', b'Palette')
    return field(section, b'Palette', b'palette')


class RawObserver:
    def __init__(self):
        self.states = {}
        self.version_totals = Counter()

    def begin_chunk(self, cx, cz, fields):
        self.palettes = {}
        for entry in members(field(fields, b'sections', b'Sections'), 10):
            section = compound(entry)
            sy = integer(field(section, b'Y', b'y'))
            if sy in self.palettes:
                raise ValueError(f'duplicate section Y={sy}')
            palette = section_palette(section)
            if palette is None and (unknown := section.keys() - NO_STATE_FIELDS):
                raise ValueError(f'cannot classify section Y={sy} without a palette; unknown keys: {sorted(unknown)!r}')
            self.palettes[sy] = palette

    def section(self, cx, cz, sy, version, palette, packed, padded, counts):
        raw = members(self.palettes[sy], 8, 10)
        if len(raw) != len(palette):
            raise ValueError('raw and decoded palette sizes differ')
        for i, (cells, cell) in counts.items():
            canonical = palette[i]
            form = raw_form(raw[i], canonical)
            example = xyz(cx, cz, sy, cell)
            state = self.states.get(canonical)
            if state is None:
                state = self.states[canonical] = {'cells': 0, 'example': example, 'by_version': {}}
            row = state['by_version'].get(version)
            if row is None:
                row = state['by_version'][version] = {'cells': 0, 'example': example, 'raw_forms': {}}
            group = row['raw_forms'].get(form)
            if group is None:
                group = row['raw_forms'][form] = {'cells': 0, 'example': example}
            for target in (state, row, group):
                target['cells'] += cells
            self.version_totals[version] += cells

    def finish(self):
        # Evidence only: versions have independent observed key sets. A name-only
        # state without a witnessed peer is neither proven complete nor padded.
        keys = defaultdict(set)
        parsed = {}
        for canonical, state in self.states.items():
            _, name, props = parsed[canonical] = parse_state(canonical)
            if name.startswith('minecraft:'):
                for version in state['by_version']:
                    keys[name, version].update(props)
        for canonical, state in self.states.items():
            _, name, props = parsed[canonical]
            scope = ('arcana' if name.startswith('arcana:') else 'outside' if not name.startswith('minecraft:')
                     else 'explicit_air' if canonical in AIR else 'minecraft')
            state.update(name=name, properties=props, scope=scope)
            for version, row in state['by_version'].items():
                missing = sorted(keys[name, version] - props.keys())
                row['property_status'] = ('incomplete_properties' if missing else 'observed_properties'
                                          if props else 'name_only')
                if missing:
                    row['missing_observed_properties'] = missing
                row['raw_forms'] = [dict(form_json(form), **values) for form, values in row['raw_forms'].items()]
        return self.states


def scan_materials(world, *, world_role=QA_WORLD_ROLE):
    """Read a known copy; the workflow caller must hold its isolation lock and pins."""
    if world_role == WORKFLOW_WORLD_ROLE:
        world = validate_workflow_world(world)
    elif world_role == QA_WORLD_ROLE:
        world = world.absolute()
    else:
        raise ValueError(f'unsupported Hub material inventory world role: {world_role!r}')
    directory = region_directory(world)
    before = anvil_snapshot(directory)
    references = {}
    names = sorted((n for n in before if REGION.fullmatch(n)), key=lambda n: before[n]['position'])
    regions = [CheckedRegionPath(directory / name, before, references) for name in names]
    observer = RawObserver()
    baseline = inventory(regions, observer)
    directory = region_directory(world)
    after = anvil_snapshot(directory)
    errors = baseline['read_errors']
    unknown_versions = sorted(v for v in baseline['data_versions'] if v > CURRENT)
    if unknown_versions:
        errors.append({'error': 'unsupported future DataVersions, not assumed known or empty',
                       'data_versions': unknown_versions})
    if before != after:
        changed = sorted(k for k in before.keys() | after.keys() if before.get(k) != after.get(k))
        errors.append({'error': 'Anvil SHA-256 inventory changed during scan', 'files': changed})
    orphans = sorted(k for k in before if EXTERNAL.fullmatch(k) and k not in references)
    if orphans:
        errors.append({'error': 'unreferenced external Anvil payloads (not assumed empty)', 'files': orphans})
    if ({k: v['cells'] for k, v in observer.states.items()} != baseline['states'] or
            observer.version_totals != baseline['cells_by_data_version']):
        errors.append({'error': 'raw-form totals differ from the physical occupancy scan'})
    by_region = baseline.pop('by_region')
    sidecars = defaultdict(list)
    for name, region in references.items():
        sidecars[region].append(name)
    return {'schema': SCHEMA, 'world': world.as_posix(), 'world_role': world_role,
            'dimension': DIMENSION, 'complete': not errors,
            'sha256_verified_pre_post': before == after, 'read_errors': errors,
            'regions': {name: dict(before[name], **{k: v for k, v in by_region.get(name, {}).items()
                                                   if k in {'chunks', 'data_versions', 'stored_cells'}},
                                   external_chunks=sorted(sidecars[name])) for name in names},
            'external_files': {name: dict(before[name], referenced_by=references.get(name))
                               for name in sorted(before) if EXTERNAL.fullmatch(name)},
            'states': observer.finish(),
            **{key: baseline[key] for key in ('chunks', 'data_versions', 'cells_by_data_version', 'stored_cells',
                 'occupied_state_count', 'palette_sections', 'sections_without_stored_cells',
                 'unused_palette_entries', 'section_encodings')}}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, default=OUTPUT)
    args = parser.parse_args(argv)
    try:
        output = artifact(args.output)
        world = validate_qa_world()
        result = scan_materials(world)
        if not result['complete']:
            for issue in result['read_errors'][:20]:
                print(issue, file=sys.stderr)
            parser.exit(1, f"Inventory incomplete ({len(result['read_errors']):,} errors); no output published.\n")
        write_json(output, result)
        print(f"{output}: {len(result['regions']):,} MCA, {len(result['external_files']):,} MCC, "
              f"{result['chunks']:,} chunks, {len(result['states']):,} states, {result['stored_cells']:,} stored cells; "
              "pre/post SHA-256 verified", flush=True)
    except READ_ERRORS as error:
        parser.exit(1, f'Inventory failed; no output published: {error}\n')
    return 0


if __name__ == '__main__':
    sys.exit(main())
