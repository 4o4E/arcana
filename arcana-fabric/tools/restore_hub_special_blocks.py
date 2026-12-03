"""Offline, residual-coordinate-only Arcana 1.3.0 native hub restoration."""

import argparse
from collections import Counter, defaultdict
from contextlib import contextmanager
from copy import deepcopy
from dataclasses import dataclass
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import struct
import sys

# Run with Python -IB. Only add the trusted tools directory to the import path.
TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
from migration_codec import Nbt, Region, Tag, encode_nbt, string
from scan_hub_physical import (CELLS, CURRENT, READ_ERRORS, RESOURCE, canonical, chunk_order,
                               compound, field, integer, members, packed_groups, palette_entry,
                               parse_runs, parse_state, section_data, unique_object, xyz)
from apply_hub_bulk_palette import (assert_lock, change_id, independent, packed_width, session_lock,
                                    stamp, VERSIONS)

WORLD = Path('E:/MCharry/fabric-restored-stage/world')
HUB_REGION = Path('dimensions/minecraft/witchcraft_and_wizardry/region')
MARKER = '.arcana-restored-candidate'
MARKER_CONTENT = b'arcana-hub-restored-v1'
JOURNAL = '.arcana-hub-restored-transaction'
MAP = TOOLS.parent / 'src/main/resources/arcana/hub-restored-map.json'
RESIDUAL = TOOLS.parent.parent / 'fabric-server/migration-reports/physical/hub-physical-residual.tsv.gz'
HEADER = '# arcana-hub-block-residual-v1'
PROOF_SCHEMA = 'arcana-hub-restored-datafixer-v1'
REPORT_SCHEMA = 'arcana-hub-restored-report-v1'
PREFIX = 'arcana:hub_restored/'
FORMS = {'flat_compound', 'nested_compound', 'nested_id_compound', 'nested_string', 'nested_wrapper'}
CORE = frozenset('minecraft:' + block for block in (
    'acacia_trapdoor', 'birch_trapdoor', 'dark_oak_trapdoor', 'iron_trapdoor',
    'jungle_trapdoor', 'oak_trapdoor', 'spruce_trapdoor',
    'coal_block', 'diamond_block', 'emerald_block', 'gold_block', 'iron_block',
    'coal_ore', 'diamond_ore', 'emerald_ore', 'gold_ore', 'iron_ore', 'lapis_ore', 'nether_quartz_ore',
))
REDSTONE = frozenset({'minecraft:redstone_block'})
IRON = 'minecraft:iron_block'
PUMPKINS = frozenset({'minecraft:carved_pumpkin', 'minecraft:jack_o_lantern'})
AIR = frozenset({'minecraft:air', 'minecraft:cave_air', 'minecraft:void_air'})
# TrapDoorBlock's defaults are identical in the native subclasses (also covered
# by the engine proof tests). Use them only for duplicate detection, never to
# synthesize saved properties or to authorize a rewrite.
TRAPDOOR_DEFAULTS = {'facing': 'north', 'half': 'bottom', 'open': 'false',
                     'powered': 'false', 'waterlogged': 'false'}
# CarvedPumpkinBlock's full iron golem pattern: (~^~, ###, ~#~).
GOLEM = ((-1, 1, AIR), (0, 1, PUMPKINS), (1, 1, AIR),
         (-1, 0, {IRON}), (0, 0, {IRON}), (1, 0, {IRON}),
         (-1, -1, AIR), (0, -1, {IRON}), (1, -1, AIR))
ERRORS = READ_ERRORS + (KeyError, TypeError, UnicodeError, EOFError)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def is_sha256(value):
    return isinstance(value, str) and len(value) == 64 and all(c in '0123456789abcdef' for c in value)


def json_input(path):
    raw = path.read_bytes()
    return json.loads(raw, object_pairs_hook=unique_object), digest(raw)


def load_map(path, redstone):
    data, sha = json_input(path)
    if not isinstance(data, dict) or not isinstance(data.get('sources'), dict) or not data['sources']:
        raise ValueError('expected a nonempty sources object in the native block map')
    active = {}
    for source, target in data['sources'].items():
        if (source not in CORE | REDSTONE or not isinstance(target, str)
                or target != PREFIX + source.removeprefix('minecraft:')):
            raise ValueError(f'non-native or invalid restore mapping: {source!r} -> {target!r}')
        if source in CORE or redstone:
            active[source] = target
    if not active:
        raise ValueError('no enabled native restorations in the source map')
    return active, sha


def load_proof(path, rules):
    if path is None:
        return {}, None, {}
    data, sha = json_input(path)
    if (not isinstance(data, dict) or data.get('schema') != PROOF_SCHEMA
            or type(data.get('current_data_version')) is not int or data['current_data_version'] != CURRENT
            or not isinstance(data.get('checks'), list)):
        raise ValueError('unsupported engine proof schema or target DataVersion')
    passed = {}
    for row in data['checks']:
        src, dst = row['source'], row['target']
        source, name, properties = parse_state(src)
        target, other, other_properties = parse_state(dst)
        version, form, ok = row['data_version'], row['form'], row['ok']
        if (src != source or dst != target or name not in CORE | REDSTONE or other != PREFIX + name[10:]
                or properties != other_properties or type(version) is not int or version not in VERSIONS
                or form not in FORMS or (form == 'flat_compound') == (version == CURRENT) or type(ok) is not bool):
            raise ValueError(f'invalid engine proof row: {row!r}')
        key = version, form, source, target
        if key in passed:
            raise ValueError(f'duplicate engine proof check: {key!r}')
        passed[key] = ok
    jar = data.get('jar_sha256')
    if jar is not None and not is_sha256(jar):
        raise ValueError('invalid engine proof JAR SHA-256')
    signal = data.get('redstone_signal_verified', False)
    if type(signal) is not bool:
        raise ValueError('invalid engine proof redstone_signal_verified flag')
    return ({key: value for key, value in passed.items() if parse_state(key[2])[1] in rules}, sha,
            {'jar_sha256': jar, 'redstone_signal_verified': signal})


class HashReader:
    def __init__(self, stream):
        self.stream = stream
        self.sha256 = hashlib.sha256()

    def read(self, amount=-1):
        data = self.stream.read(amount)
        self.sha256.update(data)
        return data


def read_scope(path, rules):
    """One sequential gzip pass; retain coordinates only for enabled source IDs."""
    regions = {}
    rows = duplicates = 0
    with path.open('rb') as stream:
        raw = HashReader(stream)
        with io.TextIOWrapper(gzip.GzipFile(fileobj=raw), encoding='utf-8') as text:
            if text.readline().rstrip('\n') != HEADER:
                raise ValueError('unexpected residual header')
            for lineno, line in enumerate(text, 2):
                parts = line.rstrip('\n').split('\t', 5)
                if len(parts) != 6:
                    raise ValueError(f'invalid residual record at line {lineno}')
                cx, cz, sy, state, reason, runs = parts
                name = state.partition('[')[0]
                if name not in rules:
                    continue
                try:
                    if not reason or parse_state(state)[0] != state:
                        raise ValueError('missing residual reason or noncanonical historical state')
                    cx, cz, sy = int(cx), int(cz), int(sy)
                    if not (-(1 << 27) <= cx < (1 << 27) and -(1 << 27) <= cz < (1 << 27)
                            and -128 <= sy <= 127):
                        raise ValueError('coordinate outside supported Anvil bounds')
                    runs = parse_runs(runs)
                except ValueError as error:
                    raise ValueError(f'residual line {lineno}: {error}') from error
                rx, rz, slot = chunk_order((cx, cz))
                cells = regions.setdefault((rx, rz), {}).setdefault(slot, {}).setdefault(sy, {})
                rows += 1
                for start, length in runs:
                    for cell in range(start, start + length):
                        if cell in cells:
                            duplicates += 1
                            cells[cell] = None  # Ambiguous claims are never rewritten.
                        else:
                            cells[cell] = name
        return regions, raw.sha256.hexdigest(), rows, duplicates


def check_world(path):
    # Test code can substitute WORLD in-process; the CLI has no bypass.
    if path.as_posix() != WORLD.as_posix() or WORLD.resolve(strict=True).as_posix() != WORLD.as_posix():
        raise ValueError(f'only the exact canonical candidate {WORLD} is allowed')
    for directory in (*reversed(WORLD.parents), WORLD):
        independent(directory, directory=True)
    marker = WORLD / MARKER
    independent(marker)
    with marker.open('rb') as stream:
        if stream.read(len(MARKER_CONTENT) + 3) not in (
                MARKER_CONTENT, MARKER_CONTENT + b'\n', MARKER_CONTENT + b'\r\n'):
            raise ValueError(f'incorrect restored candidate marker: {marker}')
    independent(WORLD / 'level.dat')
    for relative in (*reversed(HUB_REGION.parents[:-1]), HUB_REGION):
        independent(WORLD / relative, directory=True)
    return WORLD


def check_journal(directory):
    if os.path.lexists(directory / JOURNAL):
        raise ValueError('unfinished restored migration; discard the candidate and make a fresh snapshot')


@contextmanager
def transaction(directory, apply):
    if not apply:
        yield lambda: None
        return
    journal = directory / JOURNAL
    with journal.open('xb') as stream:
        stream.write(b'arcana-hub-restored-transaction-v1\n')
        stream.flush()
        os.fsync(stream.fileno())
    committing = False

    def begin_commit():
        nonlocal committing
        committing = True

    try:
        yield begin_commit
    except BaseException:
        if not committing:
            journal.unlink()
        raise
    else:
        journal.unlink()


class Accounting:
    def __init__(self):
        self.cells = Counter()
        self.sources = defaultdict(Counter)
        self.ticks = Counter()
        self.proof = Counter()
        self.examples = defaultdict(list)

    def cell(self, position, sy, idx, source, reason):
        self.cells[reason] += 1
        self.sources[source or '(ambiguous)'][reason] += 1
        if len(self.examples[reason]) < 4:
            self.examples[reason].append({'xyz': xyz(*position, sy, idx), 'source': source})

    def omit(self, position, sections, reason):
        for sy, cells in sections.items():
            for idx, source in cells.items():
                self.cell(position, sy, idx, source, 'ambiguous_residual_coordinate' if source is None else reason)


def unpack_indices(size, packed, padded):
    if packed is None:
        if size != 1:
            raise ValueError('multi-entry palette without packed data')
        return [0] * CELLS
    width = packed_width(size)
    mask = (1 << width) - 1
    values = []
    for _, length, word in packed_groups(packed, width, padded):
        for _ in range(length):
            value = word & mask
            if value >= size:
                raise ValueError(f'packed index {value} outside palette of size {size}')
            values.append(value)
            word >>= width
    return values


def encode_indices(indices, size, padded, old_size=1, original=None, edits=None):
    width = packed_width(size)
    per = 64 // width
    count = (CELLS + per - 1) // per if padded else CELLS * width // 64
    mask = (1 << width) - 1
    unchanged_width = original is not None and packed_width(old_size) == width and edits is not None
    # Update only changed bit ranges when possible, preserving even unused pad bits.
    words = [word for word, in struct.iter_unpack('>Q', original)] if unchanged_width else [0] * count
    for cell, value in (edits.items() if unchanged_width else enumerate(indices)):
        if padded:
            word, bit = divmod(cell, per)
            bit *= width
        else:
            word, bit = divmod(cell * width, 64)
        if bit + width <= 64:
            words[word] = (words[word] & ~(mask << bit)) | (value << bit)
        else:
            low = 64 - bit
            low_mask = (1 << low) - 1
            words[word] = (words[word] & ~(low_mask << bit)) | ((value & low_mask) << bit)
            words[word + 1] = (words[word + 1] & ~(mask >> low)) | (value >> low)
    return b''.join(struct.pack('>Q', word) for word in words)


@dataclass
class Section:
    sy: int
    states: tuple
    packed: bytes | None
    padded: bool | None
    storage: dict
    palette: Tag | None
    data_key: bytes
    nested: bool
    verified_layout: bool


def section_view(tag, version):
    sy, states, packed, padded = section_data(tag, version)
    fields = compound(tag)
    nested = b'block_states' in fields
    storage = compound(fields[b'block_states']) if nested else fields
    pal_key, data_key = (b'palette', b'data') if nested else (b'Palette', b'BlockStates')
    palette = field(storage, b'palette', b'Palette')
    actual_data_key = next((key for key in (b'data', b'BlockStates') if key in storage), data_key)
    layout_ok = nested == (version == CURRENT) and pal_key in storage and actual_data_key == data_key
    return Section(sy, states, packed, padded, storage, palette, actual_data_key, nested, layout_ok)


def palette_form(item, nested):
    if item.kind == 8:
        return 'nested_string' if nested else None
    fields = compound(item)
    if fields.keys() == {b''} and fields[b''].kind == 8:
        return 'nested_wrapper' if nested else None
    if (nested and fields.keys() in ({b'id'}, {b'id', b'properties'}) and fields[b'id'].kind == 8
            and RESOURCE.fullmatch(fields[b'id'].value())):
        return 'nested_id_compound'
    if not (fields.keys() in ({b'Name'}, {b'Name', b'Properties'}) and fields[b'Name'].kind == 8
            and RESOURCE.fullmatch(fields[b'Name'].value())):
        return None
    return 'nested_compound' if nested else 'flat_compound'


class GolemGuard:
    """Check the exact vanilla iron-golem stencil against the original chunk.

    Never open a neighboring region just for this guard. An otherwise plausible
    stencil that leaves the available chunk is conservatively not rewritten.
    """
    def __init__(self, sections, views, version):
        self.sections, self.views, self.version = sections, views, version
        self.decoded = {}
        self.checked = {}

    def sample(self, x, y, z):
        if not (0 <= x < 16 and 0 <= z < 16):
            return None
        sy = y // 16
        if sy not in self.decoded:
            section = self.views.get(sy)
            if section is None and sy in self.sections:
                section = section_view(self.sections[sy], self.version)
            self.decoded[sy] = (tuple(state.partition('[')[0] for state in section.states),
                                unpack_indices(len(section.states), section.packed, section.padded)) if (
                                    section is not None and section.states) else None
        values = self.decoded[sy]
        if values is None:
            return 'minecraft:air'  # Absent or light-only section has no stored blocks.
        names, indices = values
        return names[indices[((y & 15) << 8) | (z << 4) | x]]

    def stencil(self, x, y, z, dx, dz):
        key = x, y, z, dx, dz
        if key not in self.checked:
            outside = False
            result = None
            for off, dy, acceptable in GOLEM:
                found = self.sample(x + off * dx, y + dy, z + off * dz)
                if found is None:
                    outside = True
                elif found not in acceptable:
                    break
            else:
                result = 'unverifiable_iron_golem_pattern' if outside else 'protected_iron_golem_pattern'
            self.checked[key] = result
        return self.checked[key]

    def reason(self, sy, idx):
        x, y, z = idx & 15, sy * 16 + (idx >> 8), (idx >> 4) & 15
        boundary = None
        for dx, dz in ((1, 0), (0, 1)):
            for arm, dy in ((-1, 0), (0, 0), (1, 0), (0, -1)):
                result = self.stencil(x - arm * dx, y - dy, z - arm * dz, dx, dz)
                if result == 'protected_iron_golem_pattern':
                    return result
                boundary = boundary or result
        return boundary


def located(entry, position):
    try:
        pt = tuple(integer(entry.get(axis)) for axis in (b'x', b'y', b'z'))
    except ValueError:
        return None, 'unverifiable_coordinate'
    x, y, z = pt
    if (x // 16, z // 16) != position:
        return None, 'cross_chunk'
    if not -2048 <= y <= 2047:
        return None, 'unverifiable_coordinate'
    return (y // 16, ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)), None


def block_entities(fields, position):
    protected = set()
    for tag in members(field(fields, b'block_entities', b'TileEntities'), 10):
        at, reason = located(compound(tag), position)
        if reason:
            return None
        protected.add(at)
    return protected


def could_duplicate(target, a, b):
    # A bare or partial state can denote the same defaults as an explicit entry.
    if target.endswith('_trapdoor') and (a.keys() | b.keys()) <= TRAPDOOR_DEFAULTS.keys():
        return (TRAPDOOR_DEFAULTS | a) == (TRAPDOOR_DEFAULTS | b)
    return all(a[k] == b[k] for k in a.keys() & b.keys())


def plan_section(section, position, cells, protected, golem, version, rules, proof, counts, external):
    sy, states = section.sy, section.states
    if not states:
        counts.omit(position, {sy: cells}, 'missing_section_palette')
        return {}
    indices = unpack_indices(len(states), section.packed, section.padded)
    all_counts = Counter(indices)
    selected = defaultdict(list)
    source_states = {}
    names = [None] * len(states)
    props = [None] * len(states)
    for i, state in enumerate(states):
        _, names[i], props[i] = parse_state(state)
    for idx, source in cells.items():
        i = indices[idx]
        if source is None:
            reason = 'ambiguous_residual_coordinate'
        elif names[i] == rules[source]:
            reason = 'already_target'
        elif names[i] != source:
            reason = 'source_id_mismatch'
        elif external:
            reason = 'external_chunk'
        elif protected is None:
            reason = 'unverifiable_block_entity_coordinates'
        elif (sy, idx) in protected:
            reason = 'protected_block_entity'
        elif source == IRON and (reason := golem.reason(sy, idx)):
            pass
        elif not section.verified_layout:
            reason = 'unverified_palette_layout'
        else:
            selected[i].append(idx)
            source_states[i] = source
            continue
        counts.cell(position, sy, idx, source, reason)

    entries = section.palette.data[1]
    proposed = defaultdict(list)
    for i, source in source_states.items():
        proposed[rules[source]].append(i)
    existing = defaultdict(list)
    for i, name in enumerate(names):
        if name in proposed:
            existing[name].append(i)
    result = {}
    edits = {}
    for i, targets in sorted(selected.items()):
        source = source_states[i]
        target = rules[source]
        wanted = canonical(target, props[i])
        form = palette_form(entries[i], section.nested)
        reason = None
        if any(could_duplicate(target, props[i], props[j]) for j in existing[target]):
            reason = 'existing_target_palette_duplicate'
        elif any(i != j and could_duplicate(target, props[i], props[j]) for j in proposed[target]):
            reason = 'would_create_target_palette_duplicate'
        elif form is None:
            reason = 'unverified_palette_form'
        else:
            check = (version, form, states[i], wanted)
            ok = proof.get(check)
            counts.proof[(check, ok)] += len(targets)
            if ok is None:
                reason = 'missing_engine_proof'
            elif not ok:
                reason = 'engine_rejected_state'
        partial = len(targets) != all_counts[i]
        if reason is None and partial and len(entries) >= CELLS:
            reason = 'palette_capacity'
        if reason is not None:
            for idx in targets:
                counts.cell(position, sy, idx, source, reason)
            continue
        entry = deepcopy(entries[i])
        change_id(entry, target)
        if palette_entry(entry) != wanted:
            raise ValueError(f'rewritten palette entry does not match verified state {wanted!r}')
        if partial:
            for idx in targets:
                edits[idx] = len(entries)
            entries.append(entry)
        else:
            entries[i] = entry
        for idx in targets:
            result[(sy, idx)] = (source, target)
            counts.cell(position, sy, idx, source, 'replaced')

    if result:
        expected = [entries[index] for index in indices]
        for idx, new_value in edits.items():
            indices[idx] = new_value
            expected[idx] = entries[new_value]
        if edits:
            new_packed = encode_indices(indices, len(entries), section.padded, len(states), section.packed, edits)
            section.storage[section.data_key] = Tag(12, new_packed)
        else:
            new_packed = section.packed
        actual = unpack_indices(len(entries), new_packed, section.padded)
        if expected != [entries[index] for index in actual]:
            raise ValueError('coordinate verification failed for the rebuilt section')
    return result


def plan_ticks(fields, position, replacements, rules, counts):
    tags = field(fields, b'block_ticks', b'TileTicks')
    existing = Counter()
    rewrites = []
    target_ids = frozenset(rules.values())
    for tag in members(tags, 10):
        entry = compound(tag)
        at, reason = located(entry, position)
        ident = entry.get(b'i')
        if reason:
            counts[reason] += 1
            continue
        if ident is None or ident.kind != 8 or not RESOURCE.fullmatch(ident.value()):
            counts['unknown_id'] += 1
            continue
        old = ident.value()
        existing[(at, old)] += 1
        change = replacements.get(at)
        if change is None:
            counts['not_replaced_coordinate' if old in rules or old in target_ids else 'unmapped_id'] += 1
        elif change[0] == old:
            rewrites.append((at, ident, *change))
        else:
            counts['already_target' if change[1] == old else 'id_mismatch'] += 1
    for at, ident, source, target in rewrites:
        if existing[at, target]:
            counts['existing_target_duplicate'] += 1
        elif existing[at, source] > 1:
            counts['would_create_target_duplicate'] += 1
        else:
            ident.data = string(target).data
            counts['rewritten'] += 1
    # ProtoChunk queues use position-only short lists with no ID to compare.
    for queue in members(fields.get(b'ToBeTicked'), 9):
        counts['position_only_legacy_queue'] += len(members(queue, 2))


def chunk_plan(payload, position, sections, rules, proof, counts, external=False, current_only=False):
    root = Nbt(payload).root()
    outer = compound(root[1])
    fields = compound(outer[b'Level']) if b'Level' in outer else outer
    version_tag = outer.get(b'DataVersion')
    version = integer(version_tag or fields.get(b'DataVersion'))
    if fields is not outer and b'DataVersion' in fields and integer(fields[b'DataVersion']) != version:
        raise ValueError('conflicting DataVersion tags')
    actual = tuple(fields.get(axis) for axis in (b'xPos', b'zPos'))
    if not all(axis is not None and axis.kind == 3 for axis in actual) or tuple(axis.value() for axis in actual) != position:
        counts.omit(position, sections, 'unverifiable_chunk_coordinates')
        return None
    if version not in VERSIONS:
        counts.omit(position, sections, 'unsupported_data_version')
        return None
    if current_only and version != CURRENT:
        counts.omit(position, sections, 'legacy_excluded')
        return None
    tags = field(fields, b'sections', b'Sections')
    section_key = b'sections' if version == CURRENT else b'Sections'
    if (version_tag is None or version_tag.kind != 3 or (fields is outer) != (version == CURRENT)
            or (tags is not None and section_key not in fields) or (fields is not outer and
            (b'sections' in outer or b'Sections' in outer))):
        counts.omit(position, sections, 'unverified_chunk_layout')
        return None
    protected = block_entities(fields, position)
    saved = {}
    for tag in members(tags, 10):
        sy = integer(field(compound(tag), b'Y', b'y'))
        if sy in saved:
            raise ValueError(f'duplicate section Y={sy}')
        saved[sy] = tag
    views = {sy: section_view(saved[sy], version) for sy in sections.keys() & saved.keys()}
    golem = GolemGuard(saved, views, version)
    replacements = {}
    for sy, section in sorted(views.items()):
        replacements.update(plan_section(section, position, sections[sy], protected, golem,
                                         version, rules, proof, counts, external))
    counts.omit(position, {sy: cells for sy, cells in sections.items() if sy not in saved}, 'missing_section')
    plan_ticks(fields, position, replacements, rules, counts.ticks)
    if not replacements:
        return None
    encoded = encode_nbt(root)
    if encoded == payload or encode_nbt(Nbt(encoded).root()) != encoded:
        raise ValueError('changed NBT failed exact typed round-trip verification')
    return encoded


def scan_region(path, region_position, slots, rules, proof, counts, apply, current_only):
    rx, rz = region_position
    previous = stamp(path) if os.path.lexists(path) else None
    if previous is None:
        for slot, sections in slots.items():
            counts.omit((rx * 32 + slot % 32, rz * 32 + slot // 32), sections, 'missing_region')
        return previous, None, {'before': None, 'after': None, 'changed_chunks': 0}
    region = Region(path)
    if region.errors:
        raise ValueError(f'{path}: invalid Anvil allocation: {region.errors!r}')
    before = digest(region.data)
    changed = {}
    for slot, sections in sorted(slots.items()):
        chunk = region.chunks.get(slot)
        position = rx * 32 + slot % 32, rz * 32 + slot // 32
        if chunk is None:
            counts.omit(position, sections, 'missing_chunk')
            continue
        if chunk.external:
            independent(path.with_name(f'c.{position[0]}.{position[1]}.mcc'))
        try:
            encoded = chunk_plan(chunk.payload(path), position, sections, rules, proof, counts,
                                 chunk.external, current_only)
        except ERRORS as error:
            raise ValueError(f'{path} chunk {position}: {error}') from error
        if encoded is not None:
            changed[slot] = encoded
    temp = None
    try:
        after = before
        if changed:
            if apply:
                temp, _, _ = region.stage(changed)
                rebuilt = Region(path, staged=Path(temp))
            else:
                rebuilt = Region(path, raw=region.rebuild(changed))
            region.verify_replacement(rebuilt, changed)
            after = digest(rebuilt.data)
        if stamp(path) != previous:
            raise ValueError(f'region changed while processing: {path}')
        return previous, temp, {'before': before, 'after': after, 'changed_chunks': len(changed)}
    except BaseException:
        if temp is not None:
            os.unlink(temp)
        raise


def run(world, mode, map_path, residual, proof_path, redstone, lock, current_only=False):
    directory = world / HUB_REGION
    rules, map_hash = load_map(map_path, redstone)
    proof, proof_hash, provenance = load_proof(proof_path, rules)
    apply = mode == 'apply'
    if apply and proof_path is None:
        raise ValueError('--apply requires an actual engine --proof; use --dry-run to list missing checks')
    signal_ready = not redstone or provenance.get('redstone_signal_verified', False)
    if apply and not signal_ready:
        raise ValueError('--include-redstone requires explicit live signal verification in the engine proof')
    scope, residual_hash, rows, ambiguous = read_scope(residual, rules)
    scoped_cells = sum(len(cells) for slots in scope.values() for sections in slots.values() for cells in sections.values())
    if not scoped_cells:
        raise ValueError('no enabled sources in the residual input')
    counts = Accounting()
    ledger = {}
    stamps, staged = {}, {}
    with transaction(directory, apply) as begin_commit:
        try:
            for position, slots in sorted(scope.items()):
                name = f'r.{position[0]}.{position[1]}.mca'
                path = directory / name
                previous, temp, ledger[name] = scan_region(path, position, slots, rules, proof, counts,
                                                           apply, current_only)
                stamps[path] = previous
                if temp is not None:
                    staged[path] = temp
            if sum(counts.cells.values()) != scoped_cells:
                raise ValueError('not all residual coordinates were accounted for')
            assert_lock(world, lock)
            for path, previous in stamps.items():
                current = stamp(path) if os.path.lexists(path) else None
                if current != previous:
                    raise ValueError(f'candidate changed after preflight: {path}')
            if apply and counts.cells['missing_engine_proof']:
                raise ValueError(f"unproven prospective writes ({counts.cells['missing_engine_proof']} cells); review a dry run")
            if staged:
                begin_commit()
                for path, temp in staged.items():
                    assert_lock(world, lock)
                    if stamp(path) != stamps[path]:
                        raise ValueError(f'candidate changed immediately before commit: {path}')
                    os.replace(temp, path)
                    if file_digest(path) != ledger[path.name]['after']:
                        raise ValueError(f'published region does not match verified staging: {path}')
        finally:
            for temp in staged.values():
                if os.path.lexists(temp):
                    os.unlink(temp)
    checks = [{'data_version': version, 'form': form, 'source': source, 'target': target,
               'ok': ok, 'cells': cells} for ((version, form, source, target), ok), cells in sorted(counts.proof.items())]
    return {'schema': REPORT_SCHEMA, 'mode': mode, 'world': str(world), 'dimension': 'minecraft:witchcraft_and_wizardry',
            'current_only': current_only, 'include_redstone': redstone, 'map_sha256': map_hash,
            'proof_sha256': proof_hash, 'proof_provenance': provenance,
            'residual_sha256': residual_hash, 'scope_rows': rows, 'scope_cells': scoped_cells,
            'duplicate_residual_claims': ambiguous, 'cell_outcomes': dict(counts.cells),
            'outcomes_by_source': dict(counts.sources), 'block_tick_outcomes': dict(counts.ticks),
            'examples': dict(counts.examples), 'engine_checks': checks, 'regions': ledger,
            'changed_regions': sum(item['changed_chunks'] > 0 for item in ledger.values()),
            'changed_chunks': sum(item['changed_chunks'] for item in ledger.values()),
            'ready_to_apply': proof_path is not None and signal_ready and not counts.cells['missing_engine_proof']}


def file_digest(path):
    independent(path)
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def audit(world, ledger_path):
    from migration_codec import REGION
    data, sha = json_input(ledger_path)
    if (data.get('schema') != REPORT_SCHEMA or data.get('mode') not in ('dry-run', 'apply')
            or data.get('world') != str(world) or data.get('dimension') != 'minecraft:witchcraft_and_wizardry'
            or not data.get('ready_to_apply') or not isinstance(data.get('regions'), dict) or not data['regions']):
        raise ValueError('audit needs a complete proven dry-run or apply ledger from this exact candidate')
    mismatches = []
    for name, item in sorted(data['regions'].items()):
        if not REGION.fullmatch(name):
            raise ValueError(f'invalid ledger region {name!r}')
        expected = item['after']
        if expected is not None and not is_sha256(expected):
            raise ValueError(f'invalid ledger SHA-256 for {name}')
        path = world / HUB_REGION / name
        actual = file_digest(path) if os.path.lexists(path) else None
        if actual != expected:
            mismatches.append({'region': name, 'expected': expected, 'actual': actual})
    return {'schema': REPORT_SCHEMA, 'mode': 'audit', 'world': str(world), 'ledger_sha256': sha,
            'regions_checked': len(data['regions']), 'verified': not mismatches, 'mismatches': mismatches}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument('--dry-run', dest='mode', action='store_const', const='dry-run',
                       help='read-only plan; without --proof list exact engine checks needed')
    modes.add_argument('--apply', dest='mode', action='store_const', const='apply',
                       help='verify and atomically publish changed regions; requires --proof')
    modes.add_argument('--audit', dest='mode', action='store_const', const='audit',
                       help='read-only byte verification against --ledger; run before starting Minecraft')
    parser.add_argument('--world', type=Path, default=WORLD, help=f'exact canonical candidate, default {WORLD}')
    parser.add_argument('--map', type=Path, default=MAP)
    parser.add_argument('--residual', type=Path, default=RESIDUAL)
    parser.add_argument('--proof', type=Path, help=f'engine checks JSON ({PROOF_SCHEMA})')
    parser.add_argument('--ledger', type=Path, help='stdout JSON captured from a proven --dry-run or --apply')
    parser.add_argument('--current-only', action='store_true', help='explicitly exclude all legacy DataVersions')
    parser.add_argument('--include-redstone', action='store_true', help='only redstone_block, requires live signal proof')
    args = parser.parse_args(argv)
    if (args.mode == 'audit') != (args.ledger is not None):
        parser.error('--ledger is required in --audit and may not be used for planning/applying')
    if args.mode == 'audit' and (args.proof or args.include_redstone or args.current_only):
        parser.error('--audit reads the proof and scope selection from its ledger')
    if args.mode == 'apply' and args.proof is None:
        parser.error('--apply requires --proof')
    try:
        world = check_world(args.world)
        # Never create or rewrite the lock file, including in apply mode.
        with session_lock(world, False) as lock:
            check_journal(world / HUB_REGION)
            result = audit(world, args.ledger) if args.mode == 'audit' else run(
                world, args.mode, args.map, args.residual, args.proof,
                args.include_redstone, lock, args.current_only)
            assert_lock(world, lock)
        print(json.dumps(result, indent=2, sort_keys=True))
        return 0 if result.get('verified', True) else 1
    except ERRORS as error:
        print(f'restore_hub_special_blocks: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
