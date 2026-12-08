"""Read-only Anvil inventory and exact coordinate plans for the Fabric hub."""

import argparse
from collections import Counter, defaultdict
from contextlib import contextmanager
from functools import lru_cache
import gzip
import hashlib
import io
import json
import shutil
from math import gcd
import os
from pathlib import Path
import re
import struct
import sys
import tempfile
import zlib

# Python -IB omits the script directory. Never import from the world or cwd.
TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
from migration_codec import Nbt, REGION, Region, decode_mutf

PROJECT = TOOLS.parent
REGION_DIR = PROJECT.parent / 'fabric-server/world/dimensions/minecraft/witchcraft_and_wizardry/region'
BUILD = PROJECT / 'build'
MAP = PROJECT / 'src/main/resources/arcana/hub-physical-map.json'
CURRENT = 5023
ROOT_HEADER_PREFLIGHT = 1
PADDED_SINCE = 2529  # 20w17a: entries no longer straddle two longs.
CELLS = 4096
HEADER = '# arcana-hub-blocks-v1'
AIR = frozenset('minecraft:' + x for x in ('air', 'cave_air', 'void_air'))
SUPPORT = AIR | {'minecraft:barrier'}
# 26.3 DataFixers registers this exact LegacyBlockRenameFix at DataVersion 3692.
SOURCE_RENAMES = {('minecraft:grass', 'minecraft:short_grass'): 3692}
RESOURCE = re.compile(r'[a-z0-9_.-]+:[a-z0-9_/.-]+\Z')
PROPERTY = re.compile(r'[a-z0-9_]+\Z')
VALUE = re.compile(r'[a-z0-9_+.-]+\Z')
READ_ERRORS = (ValueError, OSError, zlib.error, struct.error, RecursionError)


def field(fields, *aliases):
    found = [fields[key] for key in aliases if key in fields]
    if len(found) > 1:
        raise ValueError(f'conflicting NBT fields: {aliases!r}')
    return found[0] if found else None


def integer(tag):
    if tag is None or tag.kind not in (1, 2, 3, 4):
        raise ValueError('expected an NBT integer')
    return tag.value()


def compound(tag):
    if tag is None or tag.kind != 10:
        raise ValueError('expected an NBT compound')
    return tag.data


def members(tag, *types):
    if tag is None:
        return ()
    if tag.kind != 9 or (tag.data[1] and tag.data[0] not in types):
        raise ValueError(f'expected NBT list with entries of type {types}')
    return tag.data[1]


def canonical(name, props=None):
    if not isinstance(name, str) or not RESOURCE.fullmatch(name):
        raise ValueError(f'invalid block name {name!r}')
    if props is None:
        props = {}
    if not isinstance(props, dict) or any(
        not isinstance(k, str) or not PROPERTY.fullmatch(k) or
        not isinstance(v, str) or not VALUE.fullmatch(v) for k, v in props.items()
    ):
        raise ValueError(f'invalid block properties {props!r}')
    return name + ('[' + ','.join(f'{k}={v}' for k, v in sorted(props.items())) + ']' if props else '')


def parse_state(text):
    name, sep, properties = text.partition('[')
    if not sep:
        return canonical(name), name, {}
    if not properties.endswith(']') or not properties[:-1]:
        raise ValueError(f'invalid canonical state {text!r}')
    props = {}
    for pair in properties[:-1].split(','):
        key, equals, value = pair.partition('=')
        if not equals or key in props:
            raise ValueError(f'invalid canonical property in {text!r}')
        props[key] = value
    return canonical(name, props), name, props


@lru_cache(maxsize=16384)
def string_state(raw):
    return parse_state(decode_mutf(raw))[0]


def palette_entry(tag):
    if tag.kind == 8:  # 26.3 stores the full state string, including properties.
        return string_state(tag.data)
    fields = compound(tag)
    # Heterogeneous list entries are wrapped in a compound with an empty key.
    if fields.keys() == {b''} and fields[b''].kind == 8:
        return string_state(fields[b''].data)
    name = field(fields, b'Name', b'name', b'id', b'Id')
    props = field(fields, b'Properties', b'properties')
    if name is None or name.kind != 8:
        raise ValueError('invalid compound palette block name')
    if props is None:
        return string_state(name.data)
    values = compound(props)
    if any(value.kind != 8 for value in values.values()):
        raise ValueError('non-string palette property')
    return compound_state(name.data, tuple(sorted((k, t.data) for k, t in values.items())))


@lru_cache(maxsize=16384)
def compound_state(name, props):
    return canonical(decode_mutf(name), {decode_mutf(k): decode_mutf(v) for k, v in props})


def packed_groups(packed, width, padded):
    """Yield (start index, length, little-bit-order logical packed group)."""
    if padded:
        per_long = 64 // width
        expected = (CELLS + per_long - 1) // per_long
        if len(packed) != expected * 8:
            raise ValueError(f'expected {expected} padded longs, got {len(packed) // 8}')
        for i, (word,) in enumerate(struct.iter_unpack('>Q', packed)):
            start = i * per_long
            yield start, min(per_long, CELLS - start), word
        return
    expected = CELLS * width // 64
    if len(packed) != expected * 8:
        raise ValueError(f'expected {expected} contiguous longs, got {len(packed) // 8}')
    per_group = 64 // gcd(64, width)
    if per_group * width == 64:
        yield from packed_groups(packed, width, True)
        return
    shift_count = per_group * width // 64
    words = iter(struct.iter_unpack('>Q', packed))
    for start in range(0, CELLS, per_group):
        word = sum(next(words)[0] << (64 * i) for i in range(shift_count))
        yield start, per_group, word


@lru_cache(maxsize=65536)
def group_summary(width, length, word):
    mask = (1 << width) - 1
    if not word:
        return ((0, (length, 0)),)
    counts = {}
    for pos in range(length):
        value = word & mask
        word >>= width
        if value in counts:
            count, first = counts[value]
            counts[value] = count + 1, first
        else:
            counts[value] = 1, pos
    return tuple(counts.items())


def occupied(states, packed, padded):
    """Palette index -> (actual count, first cell), validating every entry."""
    if packed is None:
        if len(states) != 1:
            raise ValueError('multi-entry palette has no packed data')
        return {0: (CELLS, 0)}
    width = max(4, (len(states) - 1).bit_length())
    # Count repeated packed groups once; keep their original first cell.
    words = {}
    for start, length, word in packed_groups(packed, width, padded):
        key = length, word & ((1 << (width * length)) - 1)
        if key in words:
            count, first = words[key]
            words[key] = count + 1, first
        else:
            words[key] = 1, start
    counts = {}
    for (length, word), (multiplier, start) in words.items():
        for idx, (count, local_first) in group_summary(width, length, word):
            if idx >= len(states):
                raise ValueError(f'packed index {idx} out of palette range {len(states)}')
            count *= multiplier
            first = start + local_first
            if idx in counts:
                previous, previous_first = counts[idx]
                count, first = count + previous, min(first, previous_first)
            counts[idx] = count, first
    return counts


def section_data(tag, version):
    fields = compound(tag)
    sy = integer(field(fields, b'Y', b'y'))
    modern = field(fields, b'block_states')
    legacy = field(fields, b'Palette', b'palette')
    legacy_data = field(fields, b'BlockStates', b'data')
    if modern is None:
        palette = legacy
        data = legacy_data
        if b'Blocks' in fields or b'Add' in fields:
            raise ValueError('unsupported pre-flattening numeric block states')
    else:
        if legacy is not None or legacy_data is not None:
            raise ValueError('section contains both nested and flat state storage')
        nested = compound(modern)
        palette = field(nested, b'palette', b'Palette')
        data = field(nested, b'data', b'BlockStates')
    if palette is None:
        if modern is not None or data is not None:
            raise ValueError('missing block palette')
        return sy, (), None, None  # Light/biome-only sections have no stored cell data.
    items = members(palette, 8, 10)
    if not 0 < len(items) <= CELLS:
        raise ValueError(f'invalid block palette size {len(items)}')
    if data is not None and data.kind != 12:
        raise ValueError('invalid packed block state type (expected long array)')
    return (sy, tuple(map(palette_entry, items)), None if data is None else data.data,
            modern is not None or version >= PADDED_SINCE)


ROOT_FIELDS = ((b'xPos', 3), (b'zPos', 3), (b'Status', 8), (b'DataVersion', 3))


def writer_root_header(fields, position):
    """Mirror CollectFields' exact root names/types, independent of legacy decoding."""
    if b'Level' in fields:
        return 'legacy_level_wrapper'
    missing = ','.join(key.decode('ascii') for key, _ in ROOT_FIELDS if key not in fields)
    if missing:
        return 'missing_root_fields:' + missing
    invalid = ','.join(key.decode('ascii') for key, kind in ROOT_FIELDS if fields[key].kind != kind)
    if invalid:
        return 'wrong_root_tag_type:' + invalid
    if (fields[b'xPos'].value(), fields[b'zPos'].value()) != position:
        return 'root_position_mismatch'
    if not 1 <= fields[b'DataVersion'].value() <= CURRENT:
        return 'root_data_version_out_of_range'
    return 'compatible'


def chunk_data(chunk, path):
    _, root = Nbt(chunk.payload(path)).root()
    outer = compound(root)
    level = outer.get(b'Level', root)
    fields = compound(level)
    tag = outer.get(b'DataVersion', fields.get(b'DataVersion'))
    version = integer(tag)
    if version < 1451:
        raise ValueError(f'unsupported pre-flattening DataVersion {version}')
    position = (integer(fields.get(b'xPos')), integer(fields.get(b'zPos')))
    if position != chunk.position:
        raise ValueError(f'chunk NBT position {position} does not match region slot {chunk.position}')
    return version, fields, members(field(fields, b'sections', b'Sections'), 10), writer_root_header(outer, position)


def saved_status(fields):
    status = fields.get(b'Status', fields.get(b'status'))
    if status is None:
        return 'missing'
    if status.kind != 8:
        return 'invalid_status_tag'
    return status.value().removeprefix('minecraft:')


def xyz(cx, cz, sy, idx):
    return [cx * 16 + (idx & 15), sy * 16 + (idx >> 8), cz * 16 + ((idx >> 4) & 15)]


def inventory(regions, observer=None):
    states, versions, shapes = Counter(), Counter(), Counter()
    version_cells, reps, errors, by_region = Counter(), {}, [], {}
    statuses, headers = Counter(), Counter()
    chunks = sections = empty_sections = unused_entries = 0
    for i, path in enumerate(regions, 1):
        try:
            region = Region(path)
        except READ_ERRORS as error:
            errors.append({'region': path.name, 'error': str(error)})
            continue
        for position, error in region.errors:
            errors.append({'region': path.name, 'chunk': position, 'error': error})
        region_cells, region_states, region_versions = 0, Counter(), Counter()
        status_runs, header_runs = defaultdict(list), defaultdict(list)
        for chunk in region.chunks.values():
            cx, cz = chunk.position
            context = {'region': path.name, 'chunk': chunk.position}
            try:
                version, fields, section_tags, header = chunk_data(chunk, path)
                chunks += 1
                versions[version] += 1
                region_versions[version] += 1
                status = saved_status(fields)
                statuses[status] += 1
                headers[header] += 1
                append_run(status_runs[status], chunk.slot, 1)
                append_run(header_runs[header], chunk.slot, 1)
                if observer:
                    observer.begin_chunk(cx, cz, fields)
                seen = set()
                for tag in section_tags:
                    sy = None
                    try:
                        sy, palette, packed, padded = section_data(tag, version)
                        if sy in seen:
                            raise ValueError(f'duplicate section Y={sy}')
                        seen.add(sy)
                        if not palette:
                            empty_sections += 1
                            continue
                        counts = occupied(palette, packed, padded)
                        sections += 1
                        unused_entries += len(palette) - len(counts)
                        version_cells[version] += CELLS
                        region_cells += CELLS
                        shapes['single_no_data' if packed is None else 'padded' if padded else 'contiguous'] += 1
                        for index, (count, first) in counts.items():
                            state = palette[index]
                            states[state] += count
                            region_states[state] += count
                            if state not in reps:
                                reps[state] = {'pos': xyz(cx, cz, sy, first), 'data_version': version}
                        if observer:
                            observer.section(cx, cz, sy, version, palette, packed, padded, counts)
                    except READ_ERRORS as error:
                        errors.append(dict(context, section_y=sy, error=str(error)))
            except READ_ERRORS as error:
                errors.append(dict(context, error=str(error)))
        by_region[path.name] = {'chunks': sum(region_versions.values()), 'data_versions': dict(region_versions),
                                'stored_cells': region_cells, 'states': dict(region_states),
                                'chunk_status_slots': dict(status_runs), 'writer_root_header_slots': dict(header_runs)}
        if i == 1 or i % 20 == 0 or i == len(regions):
            print(f'{i}/{len(regions)} regions; {chunks:,} chunks; {len(states):,} occupied states; '
                  f'{sum(states.values()):,} cells; {len(errors):,} read errors', file=sys.stderr, flush=True)
    return {'states': dict(states), 'representatives': reps, 'read_errors': errors,
            'data_versions': dict(versions), 'differing_versions': {v: n for v, n in versions.items() if v != CURRENT},
            'cells_by_data_version': dict(version_cells), 'stored_cells': sum(states.values()),
            'occupied_state_count': len(states), 'region_files': len(regions), 'chunks': chunks,
            'palette_sections': sections, 'sections_without_stored_cells': empty_sections,
            'unused_palette_entries': unused_entries, 'section_encodings': dict(shapes),
            'chunk_status_counts': dict(statuses), 'writer_root_header_counts': dict(headers),
            'writer_root_header_preflight': ROOT_HEADER_PREFLIGHT, 'by_region': by_region}


def region_paths(directory, requested):
    directory = directory.resolve(strict=True)
    if not directory.is_dir():
        raise ValueError(f'not a region directory: {directory}')
    names = requested or [p.name for p in directory.glob('*.mca')]
    if not names or len(set(names)) != len(names):
        raise ValueError('no regions or duplicate region arguments')
    if any(not REGION.fullmatch(name) for name in names):
        raise ValueError('invalid region filename')
    # Keep each chunk together in the plan, independent of file enumeration order.
    return [directory / name for name in sorted(names, key=lambda n: tuple(map(int, REGION.fullmatch(n).groups())))]


def region_snapshot(directory):
    result = {}
    for pattern in ('r.*.*.mca', 'c.*.*.mcc'):
        for path in directory.glob(pattern):
            stat = path.stat()
            result[path.name] = [stat.st_size, stat.st_mtime_ns]
    return result


def decode_slots(groups, rx, rz):
    slots = {}
    for label, runs in groups.items():
        for start, size in runs:
            if not (0 <= start < start + size <= 1024):
                raise ValueError('invalid inventory chunk slot run')
            for slot in range(start, start + size):
                pos = rx * 32 + slot % 32, rz * 32 + slot // 32
                if pos in slots:
                    raise ValueError(f'duplicate inventory chunk slot {pos}')
                slots[pos] = label
    return slots


def persisted_preflight(snapshot, directory):
    if (snapshot.get('writer_root_header_preflight') != ROOT_HEADER_PREFLIGHT or
            snapshot.get('read_errors') or snapshot.get('requested_regions') or
            Path(snapshot['region_directory']).resolve() != directory or
            snapshot.get('region_snapshot') != region_snapshot(directory)):
        raise ValueError('preflight requires a clean, unchanged full inventory with raw writer root headers; rerun inventory')
    statuses, headers = {}, {}
    for name, region in snapshot['by_region'].items():
        rx, rz = map(int, REGION.fullmatch(name).groups())
        status = decode_slots(region['chunk_status_slots'], rx, rz)
        header = decode_slots(region['writer_root_header_slots'], rx, rz)
        if len(status) != region['chunks'] or status.keys() != header.keys():
            raise ValueError(f'incomplete writer root header inventory for {name}')
        statuses.update(status)
        headers.update(header)
    if len(statuses) != snapshot['chunks']:
        raise ValueError('incomplete persisted chunk inventory')
    return statuses, headers


LIGHT_OR_LATER = {'initialize_light', 'light', 'spawn', 'full'}


def unsafe_neighbors(statuses, cx, cz):
    result = []
    for dz in range(-2, 3):
        for dx in range(-2, 3):
            pos = cx + dx, cz + dz
            status = statuses.get(pos, 'absent')
            inner = max(abs(dx), abs(dz)) <= 1
            if (inner and status != 'full') or (not inner and status not in LIGHT_OR_LATER):
                result.append({'chunk': pos, 'saved_status': status, 'required': 'full' if inner else 'initialize_light'})
    return result


def unsupported_headers(headers, cx, cz):
    failures = []
    for dz in range(-2, 3):
        for dx in range(-2, 3):
            pos = cx + dx, cz + dz
            header = headers.get(pos)
            # Missing chunks fail the existing persisted status test instead.
            if header is not None and header != 'compatible':
                item = {'chunk': pos, 'root_header': header}
                if dx == dz == 0:
                    failures.insert(0, item)
                else:
                    failures.append(item)
    return failures


def artifact(path):
    """Only permit output inside this project's build directory, never the world."""
    path = path.absolute()
    if (BUILD.resolve() != PROJECT.resolve() / 'build' or
            path.parent.resolve() != BUILD.resolve() or path.is_symlink()):
        raise ValueError(f'output must be a regular path directly under {BUILD}: {path}')
    return path


def write_json(path, value):
    path = artifact(path)
    fd, temporary = tempfile.mkstemp(dir=path.parent, prefix='.hub-physical-')
    try:
        with os.fdopen(fd, 'w', newline='\n', encoding='utf-8') as out:
            json.dump(value, out, ensure_ascii=True, sort_keys=True, indent=2)
            out.write('\n')
        os.replace(temporary, path)
    finally:
        Path(temporary).unlink(missing_ok=True)


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f'duplicate JSON key {key!r}')
        result[key] = value
    return result


def load_map(path):
    raw = path.read_bytes()
    doc = json.loads(raw.decode('utf-8'), object_pairs_hook=unique_object)
    if not isinstance(doc, dict) or not all(isinstance(doc.get(k), dict) for k in ('blocks', 'kept')):
        raise ValueError('map must contain blocks and kept objects')
    rules, kept = {}, {}
    for observed, row in doc['blocks'].items():
        normalized, name, props = parse_state(observed)
        if normalized != observed or not isinstance(row, dict) or not isinstance(row.get('properties'), dict):
            raise ValueError(f'invalid blocks map row: {observed!r}')
        source = row.get('source', observed)
        if not isinstance(source, str):
            raise ValueError(f'invalid source state override for {observed!r}')
        source_canonical, source_name, source_props = parse_state(source)
        if (source != source_canonical or not name.startswith('minecraft:') or
                (source_name != name and (name, source_name) not in SOURCE_RENAMES) or
                not props.items() <= source_props.items()):
            raise ValueError(f'source override must preserve the observed properties and use a verified ID: {observed!r} -> {source!r}')
        target = canonical(row.get('name'), row['properties'])
        if not target.startswith('arcana:hub_block/'):
            raise ValueError(f'not a physical hub target: {target!r}')
        guard = row.get('guard')
        if guard is not None and not isinstance(guard, (str, dict)):
            raise ValueError(f'invalid contextual guard for {observed!r}')
        bulk = row.get('bulk', False)
        if type(bulk) is not bool or (bulk and (guard is not None or automatic_reason(observed))):
            raise ValueError(f'invalid bulk route for {observed!r}')
        rules[observed] = source, target, guard, bulk
    for state, reason in doc['kept'].items():
        if parse_state(state)[0] != state or state in rules or not isinstance(reason, str) or not reason.strip() or any(
            ord(c) < 32 for c in reason
        ):
            raise ValueError(f'invalid or overlapping kept map row: {state!r}')
        kept[state] = reason
    return rules, kept, hashlib.sha256(raw).hexdigest()


def guarded_positions(cx, cz, fields, *, native_ticks=False):
    """Read only stored entities and pending ticks; keys use the plan's cell order."""
    guards = defaultdict(lambda: defaultdict(list))
    for kind, keys in (
        ('block_entity', (b'block_entities', b'TileEntities')),
        ('block_tick', (b'block_ticks', b'TileTicks')),
        ('fluid_tick', (b'fluid_ticks', b'LiquidTicks')),
    ):
        for tag in members(field(fields, *keys), 10):
            entry = compound(tag)
            x, y, z = (integer(entry.get(c)) for c in (b'x', b'y', b'z'))
            if (x // 16, z // 16) != (cx, cz):
                # SerializableChunkData filters current saved tick lists by owner chunk.
                # Keep the record bytes in the chunk; it cannot guard a local cell.
                if native_ticks and kind in ('block_tick', 'fluid_tick') and keys[0] in fields:
                    continue
                raise ValueError(f'{kind} at {(x, y, z)} does not belong to chunk {(cx, cz)}')
            ref = entry.get(b'id' if kind == 'block_entity' else b'i')
            ident = ref.value() if ref is not None and ref.kind == 8 else None
            # DUMMY is the legacy pending placeholder, not a real block entity.
            if kind == 'block_entity' and ident == 'DUMMY':
                continue
            idx = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)
            guards[y // 16][idx].append((kind, ident))
    for kind, key in (('queued_block_tick', b'ToBeTicked'), ('queued_fluid_tick', b'LiquidsToBeTicked')):
        base = fields.get(b'yPos')
        base = 0 if base is None else integer(base)
        for offset, queue in enumerate(members(fields.get(key), 9)):
            for tag in members(queue, 2):
                raw = integer(tag)
                if not 0 <= raw < CELLS:
                    raise ValueError(f'invalid packed {kind} coordinate {raw}')
                # ProtoChunk's queue uses X,Y,Z nibbles, unlike the plan's X,Z,Y.
                idx = (raw & 15) | ((raw & 240) << 4) | ((raw & 3840) >> 4)
                guards[base + offset][idx].append((kind, None))
    return guards


def append_run(runs, start, length):
    if runs and runs[-1][0] + runs[-1][1] == start:
        old_start, old_length = runs[-1]
        runs[-1] = old_start, old_length + length
    else:
        runs.append((start, length))


@lru_cache(maxsize=32768)
def group_runs(width, length, word):
    result = defaultdict(list)
    mask = (1 << width) - 1
    for offset in range(length):
        append_run(result[word & mask], offset, 1)
        word >>= width
    return result


def selected_runs(palette, packed, padded, selected):
    runs = defaultdict(list)
    if packed is None:
        if 0 in selected:
            runs[0].append((0, CELLS))
        return runs
    width = max(4, (len(palette) - 1).bit_length())
    for start, length, word in packed_groups(packed, width, padded):
        if not word:
            if 0 in selected:
                append_run(runs[0], start, length)
        else:
            word &= (1 << (width * length)) - 1
            for index, matches in group_runs(width, length, word).items():
                if index in selected:
                    for offset, size in matches:
                        append_run(runs[index], start + offset, size)
    return runs


def tsv(out, cx, cz, sy, state, target_or_reason, runs):
    encoded = ','.join(f'{start}:{length}' for start, length in runs)
    out.write(f'{cx}\t{cz}\t{sy}\t{state}\t{target_or_reason}\t{encoded}\n')
    return sum(length for _, length in runs)


@lru_cache(maxsize=32768)
def automatic_reason(state):
    _, name, props = parse_state(state)
    if name in SUPPORT:
        return 'protected_display_support'
    if name in {'minecraft:water', 'minecraft:lava', 'minecraft:bubble_column'} or props.get('waterlogged') == 'true':
        return 'protected_fluid'
    path = name.split(':', 1)[1]
    if path.endswith(('_stairs', '_fence', '_wall', '_pane')) or name == 'minecraft:iron_bars':
        return 'protected_live_connection'
    if (path.endswith(('_door', '_bed', '_fence_gate')) or props.get('half') in ('lower', 'upper') or
            path in {'piston_head', 'moving_piston', 'tall_grass', 'tall_seagrass', 'large_fern',
                     'lilac', 'peony', 'rose_bush', 'sunflower', 'pitcher_plant', 'big_dripleaf', 'big_dripleaf_stem'}):
        return 'protected_multi_cell'
    return None


class PhysicalNeighborhood:
    """Fetch exact saved cell states without assuming missing chunks/sections are air."""

    def __init__(self, directory):
        self.directory = directory

    @lru_cache(maxsize=4)
    def region(self, rx, rz):
        path = self.directory / f'r.{rx}.{rz}.mca'
        if not path.is_file():
            return None
        return Region(path)

    @lru_cache(maxsize=64)
    def chunk(self, cx, cz):
        region = self.region(cx // 32, cz // 32)
        if region is None:
            return None
        chunk = region.chunks.get((cz & 31) * 32 + (cx & 31))
        if chunk is None:
            return None
        version, _, sections, _ = chunk_data(chunk, region.path)
        by_y = {}
        for section in sections:
            sy, palette, packed, padded = section_data(section, version)
            if sy in by_y:
                raise ValueError(f'duplicate contextual section at {(cx, cz, sy)}')
            by_y[sy] = palette, packed, padded
        return by_y

    def state(self, x, y, z):
        chunk = self.chunk(x // 16, z // 16)
        if chunk is None or y // 16 not in chunk:
            return None
        palette, packed, padded = chunk[y // 16]
        if not palette:
            return None
        if packed is None:
            if len(palette) != 1:
                raise ValueError('contextual multi-entry palette has no packed data')
            return palette[0]
        width = max(4, (len(palette) - 1).bit_length())
        idx = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)
        if padded:
            word, cell = divmod(idx, 64 // width)
            shift = cell * width
        else:
            word, shift = divmod(idx * width, 64)
        value = struct.unpack_from('>Q', packed, word * 8)[0] >> shift
        if not padded and shift + width > 64:
            value |= struct.unpack_from('>Q', packed, (word + 1) * 8)[0] << (64 - shift)
        index = value & ((1 << width) - 1)
        if index >= len(palette):
            raise ValueError(f'contextual packed index {index} out of palette range')
        return palette[index]


ARTIFICIAL_SUBSTRATES = {'bricks', 'chiseled_sandstone', 'cut_sandstone', 'cut_red_sandstone', 'mossy_stone_bricks',
                         'cracked_stone_bricks', 'stone_bricks', 'nether_bricks', 'red_nether_bricks', 'purpur_block'}
HORIZONTAL = ((1, 0, 0), (-1, 0, 0), (0, 0, 1), (0, 0, -1))
FACING = {'east': (1, 0, 0), 'west': (-1, 0, 0), 'south': (0, 0, 1), 'north': (0, 0, -1)}
GUARDS = {'crop', 'sugar_cane', 'dry_coral', 'cocoa'}
COCOA_SUPPORT = {'minecraft:' + prefix + 'jungle_' + kind for prefix in ('', 'stripped_') for kind in ('log', 'wood')}
CROPS = {'minecraft:' + name for name in ('beetroots', 'carrots', 'melon_stem', 'nether_wart',
                                            'potatoes', 'pumpkin_stem', 'wheat')}


def artificial_substrate(state):
    if state is None:
        return False
    _, name, props = parse_state(state)
    namespace, path = name.split(':', 1)
    return (namespace == 'minecraft' and props.get('waterlogged') != 'true' and
            (path in ARTIFICIAL_SUBSTRATES or path.endswith(('_concrete', '_glazed_terracotta', '_planks'))))


def wet_context(state):
    if state is None:
        return True  # An unknown neighbor cannot prove a dry fixture.
    _, name, props = parse_state(state)
    return (name in {'minecraft:water', 'minecraft:lava', 'minecraft:bubble_column', 'minecraft:kelp',
                     'minecraft:kelp_plant', 'minecraft:seagrass', 'minecraft:tall_seagrass'} or
            props.get('waterlogged') == 'true')


def context_reason(guard, source, pos, neighbor_state):
    if not isinstance(guard, str) or guard not in GUARDS or neighbor_state is None:
        return 'context_guard_unverified'
    _, name, props = parse_state(source)
    x, y, z = pos

    def at(dx, dy, dz):
        return neighbor_state(x + dx, y + dy, z + dz)

    if guard in ('crop', 'sugar_cane'):
        if (guard == 'crop' and name not in CROPS) or (guard == 'sugar_cane' and name != 'minecraft:sugar_cane'):
            return 'context_guard_unverified'
        below = at(0, -1, 0)
        if not artificial_substrate(below):
            return 'context_plant_substrate_or_unknown'
        if guard == 'crop':
            return None
        above = at(0, 1, 0)
        if above is None or above.partition('[')[0] == name:
            return 'context_sugar_cane_column_or_unknown'
        if any(wet_context(at(dx, dy, dz)) for dx, _, dz in HORIZONTAL for dy in (-1, 0)):
            return 'context_sugar_cane_water_or_unknown'
        return None
    if guard == 'cocoa':
        facing = FACING.get(props.get('facing'))
        if name != 'minecraft:cocoa' or props.get('age') != '0' or facing is None:
            return 'context_cocoa_attachment_or_unknown'
        # CocoaBlock.canSurvive checks the block IN the FACING direction against
        # supports_cocoa (= jungle_logs), unlike wall coral's opposite direction.
        if not artificial_substrate(at(*facing)):
            return 'context_cocoa_attachment_or_unknown'
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for dz in (-1, 0, 1):
                    if dx == dy == dz == 0:
                        continue
                    nearby = at(dx, dy, dz)
                    if wet_context(nearby) or nearby.partition('[')[0] in COCOA_SUPPORT | {'minecraft:cocoa'}:
                        return 'context_cocoa_group_growth_water_or_unknown'
        return None
    if (not name.startswith('minecraft:dead_') or props.get('waterlogged') != 'false' or
            not name.endswith(('_coral', '_coral_fan', '_coral_wall_fan'))):
        return 'context_coral_not_proven_dry'
    if name.endswith('_coral_wall_fan'):
        facing = FACING.get(props.get('facing'))
        if facing is None:
            return 'context_coral_attachment_or_unknown'
        support = at(*(-direction for direction in facing))
    else:
        support = at(0, -1, 0)
    if not artificial_substrate(support):
        return 'context_coral_attachment_or_unknown'
    if any(wet_context(at(*move)) for move in (*HORIZONTAL, (0, -1, 0), (0, 1, 0))):
        return 'context_coral_not_proven_dry'
    return None


class Planner:
    def __init__(self, rules, kept, plan, residual, statuses, headers, neighborhood=None):
        self.rules, self.kept = rules, kept
        self.plan, self.residual, self.statuses, self.headers = plan, residual, statuses, headers
        self.neighborhood = neighborhood
        self.planned_by_region, self.unsafe_by_region = Counter(), Counter()
        self.header_chunks = {}
        self.header_cells_by_reason, self.header_cells_by_region = Counter(), Counter()
        self.bulk_by_source, self.bulk_by_target, self.bulk_by_region = Counter(), Counter(), Counter()
        self.unsafe_chunks = {}
        self.planned_by_source, self.planned_by_target, self.planned_by_data_version = Counter(), Counter(), Counter()
        self.residual_by_state, self.residual_by_reason, self.guard_hits = Counter(), Counter(), Counter()
        self.guard_samples = defaultdict(list)
        self.rows = self.chunks = self.residual_rows = 0
        self.last_planned_chunk = None
        self.guards = self.edge = self.header_failures = None
        self.fields = {}

    def begin_chunk(self, cx, cz, fields):
        self.guards = self.edge = self.header_failures = None
        self.fields = fields

    def residual_row(self, cx, cz, sy, state, reason, runs):
        count = tsv(self.residual, cx, cz, sy, state, reason, runs)
        self.residual_by_state[state] += count
        self.residual_by_reason[reason] += count
        self.residual_rows += 1

    def section(self, cx, cz, sy, version, palette, packed, padded, counts):
        region = f'r.{cx // 32}.{cz // 32}.mca'
        tracked = set()
        for index, (size, _) in counts.items():
            state = palette[index]
            rule = self.rules.get(state)
            if rule is not None and rule[3]:
                self.bulk_by_source[state] += size
                self.bulk_by_target[rule[1]] += size
                self.bulk_by_region[region] += size
            elif rule is not None or state in self.kept or state == 'minecraft:barrier':
                tracked.add(index)
        if not tracked:
            return
        rows = defaultdict(list)
        for index, runs in selected_runs(palette, packed, padded, tracked).items():
            state = palette[index]
            if sum(length for _, length in runs) != counts[index][0]:
                raise ValueError('planned coordinate runs do not match occupied counts')
            reason = self.kept.get(state) or automatic_reason(state)
            if reason:
                self.residual_row(cx, cz, sy, state, reason, runs)
                continue
            source, target, guard, _ = self.rules[state]
            rename_cutoff = SOURCE_RENAMES.get((state.partition('[')[0], source.partition('[')[0]))
            if rename_cutoff is not None and version >= rename_cutoff:
                self.residual_row(cx, cz, sy, state, 'source_rename_not_applicable', runs)
                continue
            if self.guards is None:
                self.guards = guarded_positions(cx, cz, self.fields)
            guards = self.guards.get(sy, {})
            planned, blocked = [], defaultdict(list)
            protected = sorted(guards)
            cursor = 0
            for start, length in runs:
                end = start + length
                while cursor < len(protected) and protected[cursor] < start:
                    cursor += 1
                while cursor < len(protected) and protected[cursor] < end:
                    idx = protected[cursor]
                    records = guards[idx]
                    reasons = set()
                    for kind, ident in records:
                        if kind == 'block_tick' and ident is not None and ident != source.partition('[')[0]:
                            kind = 'stale_block_tick'
                        reasons.add(kind)
                        self.guard_hits[kind] += 1
                        samples = self.guard_samples[kind]
                        if len(samples) < 20:
                            samples.append({'state': state, 'ref': ident, 'pos': xyz(cx, cz, sy, idx)})
                    if start < idx:
                        append_run(planned, start, idx - start)
                    append_run(blocked['+'.join(sorted(reasons))], idx, 1)
                    start = idx + 1
                    cursor += 1
                if start < end:
                    append_run(planned, start, end - start)
            if guard is not None and planned:
                if not isinstance(guard, str) or guard not in GUARDS or self.neighborhood is None:
                    blocked['context_guard_unverified'] = planned
                    planned = []
                else:
                    contextual = []
                    for start, length in planned:
                        for idx in range(start, start + length):
                            reason = context_reason(guard, source, xyz(cx, cz, sy, idx), self.neighborhood.state)
                            append_run(blocked[reason] if reason else contextual, idx, 1)
                    planned = contextual
            for reason, held in blocked.items():
                self.residual_row(cx, cz, sy, state, reason, held)
            if not planned:
                continue
            count = sum(length for _, length in planned)
            if self.header_failures is None:
                self.header_failures = unsupported_headers(self.headers, cx, cz)
            if self.header_failures:
                pos = cx, cz
                first = self.header_failures[0]
                reason = 'unsupported_root_header_target' if first['chunk'] == pos else 'unsupported_root_header_halo'
                self.residual_row(cx, cz, sy, state, reason, planned)
                blocked_chunk = self.header_chunks.setdefault(pos, {
                    'chunk': pos, 'cells': 0, 'data_version': version, 'reason': reason,
                    'failed_header_count': len(self.header_failures), 'first_failed_header': first})
                blocked_chunk['cells'] += count
                self.header_cells_by_reason[reason] += count
                self.header_cells_by_region[region] += count
                continue
            if self.edge is None:
                self.edge = unsafe_neighbors(self.statuses, cx, cz)
            if self.edge:
                self.residual_row(cx, cz, sy, state, 'unsafe_chunk_neighborhood', planned)
                edge = self.unsafe_chunks.setdefault((cx, cz), {
                    'chunk': (cx, cz), 'cells': 0, 'failed_neighbor_count': len(self.edge),
                    'first_failed_neighbor': self.edge[0]})
                edge['cells'] += count
                self.unsafe_by_region[region] += count
                continue
            rows[source, target].extend(planned)
            self.planned_by_source[state] += count
            self.planned_by_target[target] += count
            self.planned_by_data_version[version] += count
            self.planned_by_region[region] += count
        for (source, target), runs in sorted(rows.items()):
            merged = []
            for start, length in sorted(runs):
                append_run(merged, start, length)
            tsv(self.plan, cx, cz, sy, source, target, merged)
            self.rows += 1
            if self.last_planned_chunk != (cx, cz):
                self.last_planned_chunk = cx, cz
                self.chunks += 1

    def summary(self, observed):
        unmanaged = set(observed) - self.rules.keys() - self.kept.keys() - SUPPORT
        return {'planned_count': sum(self.planned_by_source.values()), 'planned_rows': self.rows,
                'planned_chunks': self.chunks, 'planned_by_observed_source': dict(self.planned_by_source),
                'planned_by_target': dict(self.planned_by_target), 'planned_by_data_version': dict(self.planned_by_data_version),
                'planned_by_region': dict(self.planned_by_region),
                'unsafe_edge_cells': sum(self.unsafe_by_region.values()), 'unsafe_edge_chunks': list(self.unsafe_chunks.values()),
                'unsafe_edge_cells_by_region': dict(self.unsafe_by_region),
                'unsupported_root_header_cells': sum(self.header_cells_by_reason.values()),
                'unsupported_root_header_cells_by_reason': dict(self.header_cells_by_reason),
                'unsupported_root_header_cells_by_region': dict(self.header_cells_by_region),
                'unsupported_root_header_chunks': list(self.header_chunks.values()),
                'bulk_routed_count': sum(self.bulk_by_source.values()), 'bulk_routed_by_source': dict(self.bulk_by_source),
                'bulk_routed_by_target': dict(self.bulk_by_target), 'bulk_routed_by_region': dict(self.bulk_by_region),
                'residual_rows': self.residual_rows, 'residual_count': sum(self.residual_by_state.values()),
                'residual_by_state': dict(self.residual_by_state), 'residual_by_reason': dict(self.residual_by_reason),
                'guard_records_on_matching_positions': dict(self.guard_hits), 'guard_representatives': dict(self.guard_samples),
                'unmanaged_state_counts': {s: observed[s] for s in unmanaged},
                'stored_display_support_counts': {s: observed[s] for s in SUPPORT if s in observed},
                'map_states_not_observed': sorted((self.rules.keys() | self.kept.keys()) - observed.keys())}


@contextmanager
def staged_file(path):
    fd, temporary = tempfile.mkstemp(dir=path.parent, prefix='.hub-physical-')
    os.close(fd)
    try:
        yield Path(temporary)
    finally:
        Path(temporary).unlink(missing_ok=True)


@contextmanager
def gzip_output(path):
    with path.open('wb') as raw, gzip.GzipFile(filename='', fileobj=raw, mode='wb', mtime=0) as compressed:
        with io.TextIOWrapper(compressed, newline='\n', encoding='utf-8') as text:
            yield text


def load_json(path):
    with path.open('r', encoding='utf-8') as stream:
        return json.load(stream, object_pairs_hook=unique_object)


def plan_regions(regions, map_path, baseline, plan_path, residual_path, report, limited=False):
    rules, kept, digest = load_map(map_path)
    directory = regions[0].parent
    statuses, headers = persisted_preflight(baseline, directory)
    with staged_file(plan_path) as temp_plan, staged_file(residual_path) as temp_res:
        with gzip_output(temp_plan) as plan_out, gzip_output(temp_res) as res:
            plan_out.write(HEADER + '\n')
            res.write('# arcana-hub-block-residual-v1\n')
            planner = Planner(rules, kept, plan_out, res, statuses, headers, PhysicalNeighborhood(directory))
            result = inventory(regions, planner)
        observed = result.pop('states')
        summary = planner.summary(observed)
        summary['target_counts_before'] = {key: observed.get(key, 0) for _, key, _, _ in rules.values()}
        summary['source_counts_before'] = {key: observed.get(key, 0) for key in rules}
        summary['target_counts_expected_after_ordinary_only'] = {
            key: value + summary['planned_by_target'].get(key, 0)
            for key, value in summary['target_counts_before'].items()}
        for state in rules.keys() | kept.keys():
            accounted = (planner.planned_by_source[state] + planner.residual_by_state[state] + planner.bulk_by_source[state])
            if observed.get(state, 0) != accounted:
                result['read_errors'].append({'state': state, 'error': f'accounted for {accounted} of {observed.get(state, 0)} cells'})
        summary['unmanaged_representatives'] = {s: result['representatives'][s] for s in summary['unmanaged_state_counts']}
        result.pop('representatives')
        result.pop('by_region')
        if region_snapshot(directory) != baseline['region_snapshot']:
            result['read_errors'].append({'error': 'region files changed during planning'})
        if sha256_file(map_path) != digest:
            result['read_errors'].append({'error': 'map changed during planning'})
        clean = not result['read_errors']
        summary.update(result, map_path=str(map_path), map_sha256=digest, candidate_path=str(plan_path),
                       residual_path=str(residual_path), candidate_ready=clean and summary['planned_count'] > 0,
                       scanned_regions=[p.name for p in regions], limited=limited, region_directory=str(directory),
                       region_snapshot=baseline['region_snapshot'])
        if clean:
            summary['candidate_sha256'] = sha256_file(temp_plan)
            os.replace(temp_res, residual_path)
            os.replace(temp_plan, plan_path)
        write_json(report, summary)
    return summary


def sha256_file(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def publish_plan(report_path, output, expected):
    report = load_json(report_path)
    if (report.get('writer_root_header_preflight') != ROOT_HEADER_PREFLIGHT or
            not report['candidate_ready'] or report['limited'] or report['read_errors'] or
            expected <= 0 or expected != report['planned_count']):
        raise ValueError('only a complete clean candidate matching the positive reviewed count can be published')
    if (region_snapshot(Path(report['region_directory'])) != report['region_snapshot'] or
            sha256_file(Path(report['map_path'])) != report['map_sha256']):
        raise ValueError('source region or map changed since the candidate was calculated')
    candidate = Path(report['candidate_path'])
    if candidate == output:
        raise ValueError('candidate and final plan paths must differ')
    with staged_file(output) as staged:
        shutil.copyfile(candidate, staged)
        digest = sha256_file(staged)
        if digest != report['candidate_sha256']:
            raise ValueError('candidate plan checksum mismatch')
        os.replace(staged, output)
    jvm = [f'-Darcana.hubBlocks.plan={output}', f'-Darcana.hubBlocks.expected={expected}',
           f'-Darcana.hubBlocks.sha256={digest}']
    report.update(plan_path=str(output), plan_sha256=digest, runtime_jvm_args=jvm)
    write_json(report_path, report)
    return jvm


def parse_runs(text):
    result = []
    prior_end = 0
    for token in text.split(','):
        start, size = map(int, token.split(':'))
        if start < prior_end or size <= 0 or start + size > CELLS:
            raise ValueError(f'invalid plan run {token!r}')
        result.append((start, size))
        prior_end = start + size
    return result


def plan_rows(stream):
    if stream.readline().rstrip('\n') != HEADER:
        raise ValueError('invalid physical plan version')
    for line in stream:
        cx, cz, sy, source, target, runs = line.rstrip('\n').split('\t')
        if parse_state(source)[0] != source or parse_state(target)[0] != target:
            raise ValueError('noncanonical plan state')
        yield (int(cx), int(cz)), int(sy), source, target, parse_runs(runs)


def chunk_order(pos):
    cx, cz = pos
    return cx // 32, cz // 32, (cz & 31) * 32 + (cx & 31)


def overlap_count(left, right):
    i = j = total = 0
    while i < len(left) and j < len(right):
        a, al = left[i]
        b, bl = right[j]
        end_a, end_b = a + al, b + bl
        total += max(0, min(end_a, end_b) - max(a, b))
        i += end_a <= end_b
        j += end_b <= end_a
    return total


class Audit:
    def __init__(self, rows):
        self.rows = iter(rows)
        self.next = next(self.rows, None)
        self.by_target, self.correct, self.missing = Counter(), Counter(), Counter()
        self.samples = []
        self.in_chunk = {}

    def next_chunk(self):
        position = self.next[0]
        rows, used = defaultdict(list), defaultdict(int)
        while self.next is not None and self.next[0] == position:
            _, sy, source, target, runs = self.next
            for start, size in runs:
                mask = ((1 << size) - 1) << start
                if used[sy] & mask:
                    raise ValueError(f'overlapping plan cells in chunk {position}, section {sy}')
                used[sy] |= mask
            self.by_target[target] += sum(size for _, size in runs)
            rows[sy].append((source, target, runs))
            self.next = next(self.rows, None)
        if self.next is not None and chunk_order(self.next[0]) <= chunk_order(position):
            raise ValueError('plan chunk rows out of order or not adjacent')
        return rows

    def absent(self, rows, position):
        for sy, section in rows.items():
            for source, target, runs in section:
                self.missing[target] += sum(size for _, size in runs)
                self.sample(position, sy, source, target, runs, 'chunk_or_section_not_saved')

    def sample(self, pos, sy, source, target, runs, reason):
        if len(self.samples) < 50:
            self.samples.append({'pos': xyz(*pos, sy, runs[0][0]), 'source': source, 'target': target, 'reason': reason})

    def begin_chunk(self, cx, cz, fields):
        self.absent(self.in_chunk, self.position if self.in_chunk else (cx, cz))
        position = self.position = cx, cz
        while self.next is not None and chunk_order(self.next[0]) < chunk_order(position):
            missing_pos = self.next[0]
            self.absent(self.next_chunk(), missing_pos)
        self.in_chunk = self.next_chunk() if self.next is not None and self.next[0] == position else {}

    def section(self, cx, cz, sy, version, palette, packed, padded, counts):
        rows = self.in_chunk.pop(sy, ())
        if not rows:
            return
        targets = {target for _, target, _ in rows}
        interested = {i for i in counts if palette[i] in targets}
        observed = defaultdict(list)
        for index, runs in selected_runs(palette, packed, padded, interested).items():
            observed[palette[index]].extend(runs)
        for actual in observed.values():
            actual.sort()
        for source, target, runs in rows:
            correct = overlap_count(runs, observed[target])
            self.correct[target] += correct
            missed = sum(size for _, size in runs) - correct
            if missed:
                self.missing[target] += missed
                if len(self.samples) < 50:
                    first = next(idx for start, length in runs for idx in range(start, start + length)
                                 if not overlap_count([(idx, 1)], observed[target]))
                    self.sample((cx, cz), sy, source, target, [(first, 1)], 'wrong_target_at_planned_cell')

    def finish(self):
        if self.in_chunk:
            self.absent(self.in_chunk, self.position)
        while self.next is not None:
            position = self.next[0]
            self.absent(self.next_chunk(), position)


def audit_regions(regions, report, plan_path, bulk_report):
    if (report.get('writer_root_header_preflight') != ROOT_HEADER_PREFLIGHT or
            report['read_errors'] or not report['candidate_ready']):
        raise ValueError('audit requires a clean plan report with writer root header preflight')
    if [p.name for p in regions] != report['scanned_regions']:
        raise ValueError('audit region coverage differs from the original plan')
    if sha256_file(plan_path) != report.get('plan_sha256', report['candidate_sha256']):
        raise ValueError('plan checksum does not match the reviewed plan report')
    before_scan = region_snapshot(regions[0].parent)
    with gzip.open(plan_path, 'rt', encoding='utf-8') as stream:
        audit = Audit(plan_rows(stream))
        current = inventory(regions, audit)
        audit.finish()
    if dict(audit.by_target) != report['planned_by_target']:
        raise ValueError('plan run totals do not match the reviewed plan report')
    if before_scan != region_snapshot(regions[0].parent):
        current['read_errors'].append({'error': 'after region files changed during audit'})
    routed = report['bulk_routed_by_target']
    applied = {} if bulk_report is None else bulk_report.get('applied_by_target')
    if not isinstance(applied, dict) or any(k not in routed or type(v) is not int or not 0 <= v <= routed[k] for k, v in applied.items()):
        raise ValueError('bulk audit must report valid applied_by_target counts within the recorded route totals')
    before = report['target_counts_before']
    after = {k: current['states'].get(k, 0) for k in before}
    deltas = {k: after[k] - count for k, count in before.items()}
    expected = {k: audit.by_target[k] + applied.get(k, 0) for k in before}
    unexplained = {k: deltas[k] - expected[k] for k in before if deltas[k] != expected[k] and
                   (bulk_report is not None or k not in routed)}
    unverified_bulk = {k: deltas[k] - expected[k] for k in routed} if bulk_report is None else {}
    matched = sum(audit.correct.values())
    result = {'region_directory': str(regions[0].parent), 'original_region_directory': report['region_directory'],
              'planned_cells': report['planned_count'], 'verified_planned_cells': matched,
              'exact_cells_match': matched == report['planned_count'], 'missing_planned_by_target': dict(audit.missing),
              'verified_planned_by_target': dict(audit.correct), 'exact_cell_mismatch_representatives': audit.samples,
              'target_counts_original': before, 'target_counts_after': after, 'target_count_deltas': deltas,
              'target_count_expected_deltas': expected, 'unexplained_target_count_deltas': unexplained,
              'bulk_manifest_supplied': bulk_report is not None, 'bulk_applied_by_target': applied,
              'bulk_unverified_target_deltas': unverified_bulk,
              'source_counts_original': report['source_counts_before'],
              'source_counts_after': {k: current['states'].get(k, 0) for k in report['source_counts_before']},
              'read_errors': current['read_errors']}
    result['passed'] = result['exact_cells_match'] and not unexplained and not current['read_errors']
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=['inventory', 'plan', 'publish', 'audit'])
    parser.add_argument('--region-dir', type=Path, default=REGION_DIR)
    parser.add_argument('--region', action='append', help='limit to this exact region filename (repeatable)')
    parser.add_argument('--output', type=Path)
    parser.add_argument('--map', type=Path, default=MAP)
    parser.add_argument('--inventory', type=Path, default=BUILD / 'hub-physical-inventory.json')
    parser.add_argument('--plan-report', type=Path, default=BUILD / 'hub-physical-plan-report.json')
    parser.add_argument('--plan', type=Path, default=BUILD / 'hub-physical-plan.tsv.gz')
    parser.add_argument('--residual', type=Path, default=BUILD / 'hub-physical-residual.tsv.gz')
    parser.add_argument('--bulk-audit', type=Path)
    parser.add_argument('--expected-count', type=int)
    args = parser.parse_args(argv)
    try:
        if args.mode == 'publish':
            if args.expected_count is None:
                parser.error('publish requires --expected-count from the reviewed dry run')
            for arg in publish_plan(artifact(args.plan_report), artifact(args.output or args.plan), args.expected_count):
                print(arg)
            return 0
        regions = region_paths(args.region_dir, args.region)
        directory = regions[0].parent
        if args.mode == 'inventory':
            output = artifact(args.output or args.inventory)
            before = region_snapshot(directory)
            result = inventory(regions)
            result.update(region_directory=str(directory), region_snapshot=before)
            if args.region:
                result['requested_regions'] = args.region
            if before != region_snapshot(directory):
                result['read_errors'].append({'error': 'region files changed during inventory'})
            write_json(output, result)
            print(f'{output}: {result["occupied_state_count"]:,} states, {result["stored_cells"]:,} cells, '
                  f'{len(result["read_errors"]):,} errors', flush=True)
            return int(bool(result['read_errors']))
        if args.mode == 'plan':
            candidate = artifact(args.output or BUILD / 'hub-physical-plan-dry-run.tsv.gz')
            residual, report = artifact(args.residual), artifact(args.plan_report)
            if len({candidate, residual, report, artifact(args.plan), artifact(args.inventory)}) != 5:
                raise ValueError('candidate, residual, final plan, inventory, and report paths must differ')
            result = plan_regions(regions, args.map.resolve(strict=True), load_json(args.inventory), candidate,
                                  residual, report, bool(args.region))
            print(f'{report}: {result["planned_count"]:,} ordinary cells in {result["planned_chunks"]:,} chunks; '
                  f'{result["bulk_routed_count"]:,} bulk-routed; {result["unsafe_edge_cells"]:,} at unsafe edges; '
                  f'{len(result["read_errors"]):,} errors', flush=True)
            return int(bool(result['read_errors']))
        result = audit_regions(regions, load_json(args.plan_report), args.plan, args.bulk_audit and load_json(args.bulk_audit))
        output = artifact(args.output or BUILD / 'hub-physical-audit.json')
        write_json(output, result)
        print(f'{output}: {result["verified_planned_cells"]:,} / {result["planned_cells"]:,} exact targets; '
              f'{len(result["read_errors"]):,} read errors', flush=True)
        return int(not result['passed'])
    except (ValueError, OSError, KeyError) as error:
        parser.error(str(error))


if __name__ == '__main__':
    sys.exit(main())
