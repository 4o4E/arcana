"""Read-only inventory and reproducible preflight for Arcana's offline Hub 1.6 migration.

Run with python -IB. Without --candidate this only reads the named historical
backup. Formal planning requires an explicit marked offline --candidate and
an independently produced --proof for the staged JAR; it never opens a lock.
"""

import argparse
from collections import Counter
from copy import deepcopy
from dataclasses import dataclass
from functools import lru_cache
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import sys
from zipfile import BadZipFile, ZipFile

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))  # Trusted helpers, never the world directory.
from migration_codec import Nbt, REGION, Region, Tag, encode_nbt
from scan_hub_physical import (
    CELLS, READ_ERRORS, artifact, canonical, compound, field, integer, members,
    parse_state, region_paths, section_data, selected_runs, unique_object, writer_root_header,
)
from apply_hub_bulk_palette import (
    change_id, exact_state, fingerprint, file_sha256, independent, index_at,
    occupancy, packed_width, palette_items, protected_cells, publish_report, stamp,
)

PROJECT = TOOLS.parent
WORKSPACE = PROJECT.parent
HISTORY = WORKSPACE / ('fabric-server/world-backups/'
                       'before-arcana-1.5.0-20261203T111505Z-hj81pl44/world')
HUB_REGION = Path('dimensions/minecraft/witchcraft_and_wizardry/region')
MAP = PROJECT / 'src/main/resources/arcana/hub-extended-map.json'
MARKER = '.arcana-hub16-candidate'
MARKER_CONTENT = b'arcana-hub-1.6-candidate\n'
TRANSACTION = '.arcana-hub16-transaction'
JAR_NAME = 'arcana-1.6.0.jar'
PREFIX = 'arcana:hub_extended/'
INVENTORY_SCHEMA = 'arcana-hub-extended-inventory-v1'
PLAN_SCHEMA = 'arcana-hub-extended-plan-v1'
PROOF_SCHEMA = 'arcana-hub-extended-runtime-proof-v1'
IO_ERRORS = READ_ERRORS + (TypeError, UnicodeError, BadZipFile)
DIMENSION = 'minecraft:witchcraft_and_wizardry'
SHA = re.compile(r'[0-9a-f]{64}\Z')
EXTERNAL = re.compile(r'c\.-?\d+\.-?\d+\.mcc\Z')
VERSIONS = frozenset((1628, 1631, 2230, 2567, 2578, 2580, 5023))
CURRENT = 5023
STATIC = frozenset('minecraft:' + x for x in (
    'lime_concrete', 'polished_diorite', 'acacia_planks', 'cut_red_sandstone',
    'spruce_planks', 'cracked_stone_bricks', 'red_concrete', 'white_terracotta',
    'oak_planks', 'jungle_planks', 'diorite', 'chiseled_sandstone',
))
STAIRS = frozenset(('minecraft:acacia_stairs', 'minecraft:sandstone_stairs'))
CONTEXTUAL = frozenset(('minecraft:jungle_button', 'minecraft:sea_pickle'))
WATCH = STATIC | STAIRS | CONTEXTUAL | {'minecraft:obsidian', 'minecraft:sponge', 'minecraft:wet_sponge'}
RETAIN = {'minecraft:obsidian': 'unverified_portal_frame_crystal_or_decorative_context',
          'minecraft:sponge': 'unverified_absorption_and_dry_to_wet_transition',
          'minecraft:wet_sponge': 'unverified_drying_and_wet_to_dry_transition'}
CARDINAL = {'north': (0, 0, -1), 'south': (0, 0, 1), 'east': (1, 0, 0), 'west': (-1, 0, 0)}
ADJACENT = (*CARDINAL.values(), (0, 1, 0), (0, -1, 0))
AIR = frozenset(('minecraft:air', 'minecraft:cave_air', 'minecraft:void_air'))
SOURCE_WATER = frozenset(('minecraft:water', 'minecraft:water[level=0]'))
# Exact, property-free vanilla full cubes only. Exclude every registry-map
# source below, so a second simultaneous edit cannot invalidate the guard.
SUPPORT = frozenset('minecraft:' + block for block in (
    'stone', 'cobblestone', 'mossy_cobblestone', 'smooth_stone', 'stone_bricks',
    'mossy_stone_bricks', 'chiseled_stone_bricks', 'sandstone', 'cut_sandstone',
    'smooth_sandstone', 'red_sandstone', 'smooth_red_sandstone', 'bricks',
    'terracotta', 'andesite', 'granite', 'polished_andesite', 'polished_granite',
    'bedrock',
))
BASE_CHECKS = frozenset(('native_registry', 'exact_state', 'save_reload'))
ROLE_CHECKS = {
    'static': {'static_parity'},
    'stairs': {'native_stair_block', 'mixed_vanilla_shapes', 'water_tick'},
    'button': {'strong_support', 'button_redstone', 'wooden_arrow_release'},
    'pickle': {'strong_support', 'pickle_water_tick', 'pickle_cluster_light'},
}
CONTEXT_SUPPORT_FIELD = 'context_support'
# Engine receipts cover all six SupportType.FULL faces, full collision, no
# fluid, random tick, block entity, or direct/analog redstone source, and
# survival of both registry families' buttons (all faces) and pickles (up).
CONTEXT_SUPPORT_CHECKS = BASE_CHECKS | {'full_face_support', 'static_dry_non_signal', 'button_survival', 'pickle_survival'}
COLORS = ('white', 'orange', 'magenta', 'light_blue', 'yellow', 'lime', 'pink', 'gray',
          'light_gray', 'cyan', 'purple', 'blue', 'brown', 'green', 'red', 'black')
# Explicitly bounded full-cube candidates, not a registry-wide allowlist.
# Membership only permits testing: it does not establish sturdy faces.
PRIOR_STATIC_PATHS = frozenset((
    'andesite', 'bedrock', 'bookshelf', 'bricks', 'clay', 'coarse_dirt', 'cobblestone', 'cut_sandstone',
    'dark_oak_planks', 'dark_prismarine', 'dirt', 'lapis_block', 'melon', 'mossy_cobblestone',
    'mossy_stone_bricks', 'nether_bricks', 'netherrack', 'polished_andesite', 'prismarine',
    'prismarine_bricks', 'purpur_block', 'quartz_block', 'red_nether_bricks', 'sandstone',
    'smooth_sandstone', 'smooth_stone', 'stone', 'stone_bricks', 'terracotta',
)) | {f'{color}_{shape}' for color in COLORS for shape in ('concrete', 'terracotta', 'wool', 'stained_glass')}
# Exact immutable Arcana physical registry IDs whose model source is a full
# cube with a fixed axis. Slabs, anvils, trapdoors and display proxies never qualify.
PRIOR_AXIS_VARIANTS = frozenset((
    'acacia_log/50e83fa401fd0bfe', 'birch_log/ed5b06b490c2e84d', 'oak_log/93deaf70c2ff9570',
    'purpur_pillar/846ffa5403148fb0', 'purpur_pillar/b6c354547610f1a1',
    'stripped_spruce_log/0c5ca8d009393e38',
))
PRIOR_RESTORED_STATIC = frozenset((
    'coal_block', 'coal_ore', 'diamond_block', 'diamond_ore', 'emerald_block', 'emerald_ore',
    'gold_block', 'gold_ore', 'iron_block', 'iron_ore', 'lapis_ore', 'nether_quartz_ore',
))
MOD_MAP_ENTRY = 'arcana/hub-extended-map.json'


@dataclass(slots=True)
class Section:
    tag: object
    states: tuple
    packed: bytes | None
    padded: bool | None


@dataclass(slots=True)
class ChunkData:
    root: tuple
    fields: dict
    version: int
    status: str | None
    sections: dict


def read_json(path):
    raw = path.read_bytes()
    return json.loads(raw.decode('utf-8'), object_pairs_hook=unique_object), hashlib.sha256(raw).hexdigest()


def digest_matches(value):
    return isinstance(value, str) and SHA.fullmatch(value) is not None


def json_digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, ensure_ascii=True, separators=(',', ':'),
                                     allow_nan=False).encode('ascii')).hexdigest()


@lru_cache(maxsize=16384)
def state_name(state):
    return state.partition('[')[0]


def load_map(path):
    document, digest = read_json(path)
    if not isinstance(document, dict) or not isinstance(document.get('sources'), dict) or not document['sources']:
        raise ValueError('extended map must contain a nonempty sources object')
    mapping = document['sources']
    for source, target in mapping.items():
        if (not source.startswith('minecraft:') or canonical(source) != source or
                target != PREFIX + source.partition(':')[2]):
            raise ValueError(f'invalid source -> extended registry ID: {source!r} -> {target!r}')
    return mapping, digest


def check_tree(path):
    for node in (*reversed(path.parents), path):
        independent(node, directory=True)


def hub_directory(world):
    check_tree(world / HUB_REGION)
    return world / HUB_REGION


def path_snapshot(directory):
    independent(directory, directory=True)
    result = {}
    for path in directory.iterdir():
        if path.suffix.lower() in ('.mca', '.mcc'):
            if not (REGION.fullmatch(path.name) or EXTERNAL.fullmatch(path.name)) or any(
                    str(int(part)) != part for part in path.name.split('.')[1:3]):
                raise ValueError(f'unexpected or noncanonical Anvil filename: {path}')
            result[path.name] = stamp(path)
    return result


def decode_chunk(payload, position):
    root = Nbt(payload).root()
    outer = compound(root[1])
    fields = compound(outer.get(b'Level', root[1]))
    version = integer(outer.get(b'DataVersion', fields.get(b'DataVersion')))
    if fields is not outer:
        if b'DataVersion' in fields and integer(fields[b'DataVersion']) != version:
            raise ValueError('conflicting chunk DataVersion values')
        if b'sections' in outer or b'Sections' in outer:
            raise ValueError('chunk has both outer sections and legacy Level')
    if tuple(integer(fields.get(key)) for key in (b'xPos', b'zPos')) != position:
        raise ValueError('chunk NBT coordinates do not match its region slot')
    status_tag = field(fields, b'Status', b'status')
    if status_tag is not None and status_tag.kind != 8:
        raise ValueError('chunk status is not a string')
    status = status_tag.value() if status_tag is not None else None
    sections = {}
    for tag in members(field(fields, b'sections', b'Sections'), 10):
        sy, states, packed, padded = section_data(tag, version)
        if sy in sections:
            raise ValueError(f'duplicate section Y={sy}')
        sections[sy] = Section(tag, states, packed, padded)
    return ChunkData(root, fields, version, status, sections)


def payload_at(region, chunk, snapshot):
    if chunk.external:
        external = f'c.{chunk.position[0]}.{chunk.position[1]}.mcc'
        if external not in snapshot or stamp(region.path.with_name(external)) != snapshot[external]:
            raise ValueError(f'missing or changed external Anvil file {external}')
    return chunk.payload(region.path)


def cell_position(position, sy, idx):
    return [position[0] * 16 + (idx & 15), sy * 16 + (idx >> 8), position[1] * 16 + ((idx >> 4) & 15)]


def inventory(world, requested, mapping, map_sha256=None):
    directory = hub_directory(world)
    baseline = path_snapshot(directory)
    paths = region_paths(directory, requested)
    watched = WATCH | mapping.keys()
    targets = set(mapping.values())
    report = {'schema': INVENTORY_SCHEMA, 'world': str(world), 'dimension': 'minecraft:witchcraft_and_wizardry',
              'map_sha256': map_sha256, 'region_files': len(paths), 'hub_region_files': sum(
                  name.endswith('.mca') for name in baseline), 'requested_regions': requested,
              'data_versions': Counter(), 'chunk_statuses': Counter(), 'palette_sections': Counter(),
              'errors': [], 'regions': {}, 'tracked': {}, 'tracked_ids': sorted(watched | targets)}
    for ordinal, path in enumerate(paths, 1):
        versions = Counter()
        per_region = {'data_versions': versions, 'tracked': {}, 'external_chunks': 0}
        report['regions'][path.name] = per_region
        try:
            region = Region(path)
        except IO_ERRORS as error:
            report['errors'].append({'region': path.name, 'error': str(error)})
            continue
        report['errors'].extend({'region': path.name, 'chunk': pos, 'error': error} for pos, error in region.errors)
        for chunk in region.chunks.values():
            per_region['external_chunks'] += chunk.external
            try:
                data = decode_chunk(payload_at(region, chunk, baseline), chunk.position)
                versions[data.version] += 1
                report['chunk_statuses'][data.status or '<missing>'] += 1
                for sy, section in data.sections.items():
                    if not section.states:
                        report['palette_sections']['without_block_storage'] += 1
                        continue
                    report['palette_sections']['stored'] += 1
                    selected = {i: state for i, state in enumerate(section.states)
                                if state_name(state) in watched or state_name(state) in targets}
                    if not selected:
                        continue  # No tracked index exists in this section.
                    occupied = occupancy(len(section.states), section.packed, section.padded, True)
                    for i, state in selected.items():
                        count, first = occupied.get(i, (0, None))
                        for group in (report['tracked'], per_region['tracked']):
                            row = group.setdefault(state, {}).setdefault(data.version, {
                                'occupied_cells': 0, 'occupied_palette_entries': 0, 'unused_palette_entries': 0})
                            row['occupied_cells'] += count
                            row['occupied_palette_entries' if count else 'unused_palette_entries'] += 1
                            if first is not None and group is report['tracked']:
                                row.setdefault('example_position', cell_position(chunk.position, sy, first))
            except IO_ERRORS as error:
                report['errors'].append({'region': path.name, 'chunk': chunk.position, 'error': str(error)})
        report['data_versions'].update(versions)
        if ordinal == 1 or ordinal % 20 == 0 or ordinal == len(paths):
            print(f'{ordinal}/{len(paths)} Hub regions; {report["data_versions"].total():,} decoded chunks',
                  file=sys.stderr, flush=True)
    if path_snapshot(directory) != baseline:
        raise ValueError('Hub region file set or stamps changed during inventory')
    report['decoded_chunks'] = report['data_versions'].total()
    report['candidate_cells_authorized'] = 0
    return report


def check_candidate(arg):
    path = Path(os.path.abspath(arg))
    stage = path.parent
    if (path.name != 'world' or not stage.name.startswith('fabric-hub16-stage-') or
            stage.name == 'fabric-hub16-stage-' or stage.parent not in (WORKSPACE, PROJECT / 'build')):
        raise ValueError('expected an explicit offline fabric-hub16-stage-*/world under the workspace or project build')
    hub_directory(path)  # Reject reparse points/symlinks in every ancestor.
    marker = path / MARKER
    if independent(marker).st_size != len(MARKER_CONTENT) or marker.read_bytes() != MARKER_CONTENT:
        raise ValueError(f'incorrect offline candidate marker: {marker}')
    if os.path.lexists(path / TRANSACTION) or any((path / HUB_REGION).glob('.arcana-migration-*')):
        raise ValueError('unfinished migration transaction; discard the candidate rather than rerun')
    return path


def check_jar(world, jar_hash, map_hash):
    mods = world.parent / 'mods'
    independent(mods, directory=True)
    arcana_names = sorted(p.name for p in mods.iterdir()
                          if p.name.lower().startswith('arcana-') and p.suffix.lower() == '.jar')
    if arcana_names != [JAR_NAME]:
        raise ValueError(f'candidate must contain only {JAR_NAME} among Arcana JARs, found {arcana_names!r}')
    jar = mods / JAR_NAME
    before = stamp(jar)
    if file_sha256(jar) != jar_hash:
        raise ValueError('staged Arcana JAR does not match runtime proof SHA-256')
    with ZipFile(jar) as zipped:
        if any(zipped.namelist().count(name) != 1 for name in (MOD_MAP_ENTRY, 'fabric.mod.json')):
            raise ValueError('staged JAR lacks a unique registry map or Fabric descriptor')
        if hashlib.sha256(zipped.read(MOD_MAP_ENTRY)).hexdigest() != map_hash:
            raise ValueError('runtime proof map differs from the registry map inside the staged JAR')
        mod = json.loads(zipped.read('fabric.mod.json'), object_pairs_hook=unique_object)
        if not isinstance(mod, dict) or (mod.get('id'), mod.get('version')) != ('arcana', '1.6.0'):
            raise ValueError('staged JAR is not Fabric Arcana 1.6.0')
    # A renamed unrelated JAR is fine, but a renamed second Arcana is not.
    for other in mods.iterdir():
        if other == jar or other.suffix.lower() != '.jar':
            continue
        independent(other)
        with ZipFile(other) as zipped:
            if 'fabric.mod.json' in zipped.namelist():
                mod = json.loads(zipped.read('fabric.mod.json'), object_pairs_hook=unique_object)
                if isinstance(mod, dict) and mod.get('id') == 'arcana':
                    raise ValueError(f'duplicate staged Arcana mod: {other.name}')
    if stamp(jar) != before:
        raise ValueError('staged Arcana JAR changed while checking it')
    return jar


@lru_cache(maxsize=16384)
def classify(state):
    _, name, props = parse_state(state)
    if name in STATIC:
        return (None, 'unexpected_static_properties') if props else ('static', None)
    if name in RETAIN:
        return None, RETAIN[name]
    if name in STAIRS:
        valid = (props.keys() == {'facing', 'half', 'shape', 'waterlogged'} and props['facing'] in CARDINAL and
                 props['half'] in ('bottom', 'top') and props['shape'] in
                 ('straight', 'inner_left', 'inner_right', 'outer_left', 'outer_right') and
                 props['waterlogged'] in ('false', 'true'))
        return ('stairs', None) if valid else (None, 'incomplete_or_unrecognized_stair_properties')
    if name == 'minecraft:jungle_button':
        valid = (props.keys() == {'face', 'facing', 'powered'} and props['face'] in ('ceiling', 'floor', 'wall') and
                 props['facing'] in CARDINAL and props['powered'] in ('true', 'false'))
        return ('button', None) if valid else (None, 'incomplete_or_unrecognized_button_properties')
    if name == 'minecraft:sea_pickle':
        valid = (props.keys() == {'pickles', 'waterlogged'} and props['pickles'] in ('1', '2', '3', '4') and
                 props['waterlogged'] in ('false', 'true'))
        return ('pickle', None) if valid else (None, 'incomplete_or_unrecognized_pickle_properties')
    return None, 'no_vetted_policy'


def target_state(source, target_id):
    return target_id + source[len(state_name(source)):]


def support_scope(state, mapping):
    name = state_name(state)
    if name.startswith('arcana:hub_block/'):
        return state == name and name.removeprefix('arcana:hub_block/') in (PRIOR_STATIC_PATHS | PRIOR_AXIS_VARIANTS)
    if name.startswith('arcana:hub_restored/'):
        return state == name and name.removeprefix('arcana:hub_restored/') in PRIOR_RESTORED_STATIC
    if name.startswith(PREFIX):
        return state == name and any(name == target and source in STATIC for source, target in mapping.items())
    if not name.startswith('minecraft:'):
        return False
    return state == name and (name in STATIC or name in SUPPORT or
                              name.removeprefix('minecraft:') in (PRIOR_STATIC_PATHS | PRIOR_RESTORED_STATIC))


def load_context_support(rows, mapping):
    if not isinstance(rows, list):
        raise ValueError(f'{CONTEXT_SUPPORT_FIELD} must be an array of exact runtime receipts')
    supported = set()
    for row in rows:
        if not isinstance(row, dict):
            raise ValueError('context support receipt must be an object')
        state, version, checks = exact_state(row.get('state')), row.get('data_version'), row.get('checks')
        if (state in supported or not support_scope(state, mapping) or version != CURRENT or type(version) is not int or
                not isinstance(checks, list) or any(not isinstance(check, str) or not check for check in checks) or
                len(set(checks)) != len(checks) or not CONTEXT_SUPPORT_CHECKS <= set(checks)):
            raise ValueError(f'invalid or out-of-scope context support receipt: {state!r}')
        supported.add(state)
    return sorted(supported)


def supported_context_states(states, mapping, verified):
    trusted = set(states)
    for state in trusted.copy():
        # Original terrain may be replaced in this very pass, including across
        # a chunk/region boundary. Require evidence for both possible states.
        if state in mapping and (verified.get((state, CURRENT)) != mapping[state] or mapping[state] not in trusted):
            trusted.remove(state)
    return trusted


def load_proof(path, mapping, map_hash):
    document, digest = read_json(path)
    if (not isinstance(document, dict) or document.get('schema') != PROOF_SCHEMA or
            document.get('minecraft') != '26.3' or document.get('map_sha256') != map_hash or
            not digest_matches(document.get('jar_sha256')) or not isinstance(document.get('pairs'), list) or
            not document['pairs']):
        raise ValueError('expected independent 26.3 runtime proof bound to the exact map and staged JAR')
    eligible, seen = {}, set()
    for row in document['pairs']:
        if not isinstance(row, dict):
            raise ValueError('runtime pair must be an object')
        source, target = exact_state(row.get('source')), exact_state(row.get('target'))
        name = state_name(source)
        version, checks = row.get('data_version'), row.get('checks')
        if (name not in mapping or target != target_state(source, mapping[name]) or
                type(version) is not int or version not in VERSIONS or not isinstance(checks, list) or
                any(not isinstance(check, str) or not check for check in checks) or len(set(checks)) != len(checks)):
            raise ValueError(f'invalid versioned ID-only runtime pair: {source!r} -> {target!r}')
        key = source, version
        if key in seen:
            raise ValueError(f'duplicate runtime pair: {key!r}')
        seen.add(key)
        role, _ = classify(source)
        if role is None:
            continue  # A registry receipt alone never overrides retained policies.
        required = BASE_CHECKS | ROLE_CHECKS[role]
        if version != CURRENT:
            required |= {'raw_legacy_chunk_roundtrip'}
        if required <= set(checks):
            eligible[key] = target
    if not eligible:
        raise ValueError('no runtime pairs satisfy the version-specific migration policy')
    metadata = {'map_sha256': map_hash, 'proof_sha256': digest, 'jar_sha256': document['jar_sha256']}
    if CONTEXT_SUPPORT_FIELD in document:
        metadata[CONTEXT_SUPPORT_FIELD] = load_context_support(document[CONTEXT_SUPPORT_FIELD], mapping)
    return eligible, metadata


def full_chunk(data):
    return data.status in ('full', 'minecraft:full')


def current_wire(data, section, position):
    outer = compound(data.root[1])
    row = compound(section.tag)
    entry = row.get(b'block_states')
    if (b'sections' not in outer or writer_root_header(outer, position) != 'compatible' or
            b'Y' not in row or row[b'Y'].kind != 1 or entry is None):
        return False
    nested = compound(entry)
    return b'palette' in nested and b'BlockStates' not in nested


def guards_for(data, position, *, native_ticks=False):
    try:
        return protected_cells(*position, data.fields, native_ticks=native_ticks)
    except IO_ERRORS:
        # Imported saves can contain malformed cross-chunk tick records; this
        # chunk is diagnostically readable, but nothing in it is safe to edit.
        return None


def add_pos(left, right):
    return tuple(a + b for a, b in zip(left, right))


def context_geometry(role, props, pos):
    face = 'up'
    offset = (0, -1, 0)
    if role == 'button' and props['face'] == 'wall':
        face = props['facing']
        offset = tuple(-x for x in CARDINAL[face])
    elif role == 'button' and props['face'] == 'ceiling':
        face = 'down'
        offset = (0, 1, 0)
    support_pos = add_pos(pos, offset)
    points = {add_pos(pos, d) for d in ADJACENT}
    if role == 'button':
        # A powered strong support can drive redstone on its other faces.
        points.update(add_pos(support_pos, d) for d in ADJACENT)
    return support_pos, face, points - {pos, support_pos}


class Neighbourhood:
    """Complete persisted current-version context only, including region edges."""

    def __init__(self, path, baseline, mapping, context_support=(), verified=None):
        self.path, self.baseline = path, baseline
        self.support = (SUPPORT - mapping.keys()) | supported_context_states(context_support, mapping, verified or {})
        self.primary = None
        self.cached_region = lru_cache(maxsize=3)(self.open_region)
        self.cached_chunk = lru_cache(maxsize=128)(self.open_chunk)

    def open_region(self, name):
        if self.primary is not None and self.primary.path.name == name:
            return self.primary
        return Region(self.path / name) if name in self.baseline else None

    def open_chunk(self, cx, cz):
        try:
            region = self.cached_region(f'r.{cx // 32}.{cz // 32}.mca')
            if region is None or region.errors:
                return None, None
            chunk = region.chunks.get((cz & 31) * 32 + (cx & 31))
            if chunk is None:
                return None, None
            data = decode_chunk(payload_at(region, chunk, self.baseline), (cx, cz))
            return data, guards_for(data, (cx, cz))
        except IO_ERRORS:
            return None, None

    def observe(self, pos, current, position, local_guards):
        """Return the exact persisted state, version and reason it may not be trusted."""
        x, y, z = pos
        cx, cz = x // 16, z // 16
        data, guards = ((current, local_guards) if (cx, cz) == position else self.cached_chunk(cx, cz))
        if data is None:
            return None, None, 'no_readable_saved_chunk'
        sy = y // 16
        idx = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)
        section = data.sections.get(sy)
        if section is None or not section.states:
            return None, data.version, 'no_saved_section_cells'
        try:
            checked = occupancy(len(section.states), section.packed, section.padded, True)
            index = index_at(section.packed, len(section.states), section.padded, idx)
            raw = section.states[index] if index in checked else None
        except IO_ERRORS:
            raw = None
        if raw is None:
            return None, data.version, 'invalid_packed_cell'
        if data.version != CURRENT or not full_chunk(data) or not current_wire(data, section, (cx, cz)):
            return raw, data.version, 'unverified_chunk_version_status_or_wire'
        if guards is None:
            return raw, data.version, 'untrusted_chunk_guards'
        if idx in guards.get(sy, {}):
            return raw, data.version, 'pending_tick_or_block_entity'
        return raw, data.version, None

    def state(self, pos, current, position, local_guards):
        raw, _, reason = self.observe(pos, current, position, local_guards)
        return raw if reason is None else None

    def reason(self, role, state, pos, current, position, guards):
        _, _, props = parse_state(state)
        if role == 'button' and props['powered'] != 'false':
            return 'powered_button'
        support_pos, _, points = context_geometry(role, props, pos)
        if self.state(support_pos, current, position, guards) not in self.support:
            return 'support_is_not_proven_strong_vanilla_block'
        wet_pickle = role == 'pickle' and props['waterlogged'] == 'true'
        allowed = (SOURCE_WATER if wet_pickle else AIR) | self.support
        surroundings = {self.state(point, current, position, guards) for point in points}
        if not surroundings <= allowed:
            return 'unverified_dynamic_neighbourhood'
        if wet_pickle and not surroundings & SOURCE_WATER:
            return 'unverified_wet_pickle_water_context'
        return None


def selected_cells(runs):
    for first, count in runs:
        yield from range(first, first + count)


def pack_indices(indices, palette_size, padded):
    width = packed_width(palette_size)
    per = 64 // width
    words = [0] * ((CELLS + per - 1) // per if padded else CELLS * width // 64)
    for i, index in enumerate(indices):
        word, bit = divmod(i, per) if padded else divmod(i * width, 64)
        if padded:
            bit *= width
        words[word] |= (index << bit) & 0xFFFFFFFFFFFFFFFF
        if bit + width > 64:
            words[word + 1] |= index >> (64 - bit)
    return struct.pack(f'>{len(words)}Q', *words)


def rewrite_section(section, edits, data_version):
    """Edits map palette index to (target state, None for all or explicit cells)."""
    original = section.states
    palette = palette_items(section.tag)
    by_state = {state: i for i, state in reversed(list(enumerate(original)))}
    remap_indices, remap_cells = {}, {}
    for old_index, (target, cells) in edits.items():
        new_index = by_state.get(target)
        if new_index is None:
            if cells is None:
                new_index = old_index
                change_id(palette[old_index], target)
            else:
                new_index = len(palette)
                if new_index >= CELLS:
                    raise ValueError('partially selected section would exceed the 4096-entry palette')
                item = deepcopy(palette[old_index])
                change_id(item, target)
                palette.append(item)
            by_state[target] = new_index
        if new_index != old_index:
            if cells is None:
                remap_indices[old_index] = new_index
            else:
                remap_cells.update((at, new_index) for at in cells)
    if remap_cells or remap_indices:
        mapped = []
        for at in range(CELLS):
            old_idx = index_at(section.packed, len(original), section.padded, at)
            mapped.append(remap_cells.get(at, remap_indices.get(old_idx, old_idx)))
        data = pack_indices(mapped, len(palette), section.padded)
        fields = compound(section.tag)
        nested = fields.get(b'block_states')
        fields = compound(nested) if nested is not None else fields
        tag = field(fields, b'data', b'BlockStates')
        if tag is None:
            fields[b'data' if nested is not None else b'BlockStates'] = Tag(12, data)
        else:
            tag.data = data
    _, after, packed, padded = section_data(section.tag, data_version)
    if not remap_cells and not remap_indices:
        if (packed != section.packed or padded != section.padded or
                after != tuple(edits[i][0] if i in edits else s for i, s in enumerate(original))):
            raise ValueError('ID-only palette rewrite verification failed')
    else:
        for at in range(CELLS):
            old_idx = index_at(section.packed, len(original), section.padded, at)
            new_idx = index_at(packed, len(after), padded, at)
            expected = edits[old_idx][0] if old_idx in remap_indices or at in remap_cells or (
                old_idx in edits and edits[old_idx][1] is None) else original[old_idx]
            if after[new_idx] != expected:
                raise ValueError('coordinate-level palette split verification failed')


def tick_allowed(items, role, state):
    if not items:
        return True
    if role not in ('stairs', 'pickle') or parse_state(state)[2].get('waterlogged') != 'true':
        return False
    # Only untouched, explicit vanilla water ticks. Do not reinterpret queued
    # tick formats or rewrite tick IDs when editing a palette.
    return all(item == ('fluid_tick', 'minecraft:water') for item in items)


def policy_reason(state, version, status_full, external, source_ids, verified):
    name = state_name(state)
    if name in RETAIN:
        return RETAIN[name]
    if name not in source_ids:
        return 'not_registered_for_migration'
    role, reason = classify(state)
    if reason is not None:
        return reason
    if (state, version) not in verified:
        return 'unverified_historical_data_version' if version != CURRENT else 'no_exact_runtime_pair'
    if not status_full:
        return 'chunk_is_not_full'
    if external:
        return 'external_chunk_read_only'
    return None


def unrelated_nbt(chunk, edited):
    """Lossless fingerprint excluding only the palette and indices we permit editing."""
    outer = dict(compound(chunk.root[1]))
    fields = outer
    if b'Level' in outer:
        fields = dict(compound(outer[b'Level']))
        outer[b'Level'] = Tag(10, fields)
    sections_key = b'sections' if b'sections' in fields else b'Sections'
    section_tag = fields[sections_key]
    items = []
    for sy, section in chunk.sections.items():
        if sy not in edited:
            items.append(section.tag)
            continue
        row = dict(compound(section.tag))
        if b'block_states' in row:
            nested = {k: t for k, t in compound(row[b'block_states']).items()
                      if k not in (b'palette', b'Palette', b'data', b'BlockStates')}
            row[b'block_states'] = Tag(10, nested)
        else:
            row = {k: t for k, t in row.items() if k not in (b'palette', b'Palette', b'data', b'BlockStates')}
        items.append(Tag(10, row))
    fields[sections_key] = Tag(9, (section_tag.data[0], items))
    return hashlib.sha256(encode_nbt((chunk.root[0], Tag(10, outer)))).digest()


def compare_chunk(before, after, position, edited, previous_unrelated):
    """Verify the decoded final bytes changed only the selected palette/data."""
    result = decode_chunk(after, position)
    if result.sections.keys() != before.sections.keys() or unrelated_nbt(result, edited) != previous_unrelated:
        raise ValueError('typed non-target NBT changed')
    if encode_nbt(result.root) != after or encode_nbt(before.root) != after:
        raise ValueError('lossless typed Anvil readback failed')


def transform_chunk(payload, position, external, mapping, verified, neighbours, report):
    data = decode_chunk(payload, position)
    report['data_versions'][str(data.version)] += 1
    tracked = WATCH | mapping.keys()
    guards, checked_guards = None, False
    is_full = full_chunk(data)
    section_changes = {}
    for sy, section in data.sections.items():
        states = section.states
        if not states:
            continue
        selected = {i: state for i, state in enumerate(states) if state_name(state) in tracked}
        counts = occupancy(len(states), section.packed, section.padded, bool(selected))
        if not selected:
            continue
        edits, enumerate_later = {}, {}
        for pal, state in selected.items():
            observed, first = counts.get(pal, (0, None))
            row = report['tracked'].setdefault(state, {}).setdefault(str(data.version), {
                'occupied_cells': 0, 'changed_cells': 0, 'unused_palette_entries': 0, 'retained': Counter()})
            if not observed:
                row['unused_palette_entries'] += 1
                continue
            row['occupied_cells'] += observed
            row.setdefault('example_position', cell_position(position, sy, first))
            reason = policy_reason(state, data.version, is_full, external, mapping, verified)
            if reason is None and data.version == CURRENT and not current_wire(data, section, position):
                reason = 'unverified_current_chunk_wire_layout'
            if reason:
                row['retained'][reason] += observed
                continue
            if not checked_guards:
                guards, checked_guards = guards_for(data, position), True
            if guards is None:
                row['retained']['untrusted_local_chunk_guards'] += observed
                continue
            local = guards.get(sy, {})
            role, _ = classify(state)
            target = verified[state, data.version]
            blocked = {at for at, items in local.items()
                       if not tick_allowed(items, role, state) and
                       index_at(section.packed, len(states), section.padded, at) == pal}
            row['retained'].update({'pending_tick_or_block_entity': len(blocked)} if blocked else {})
            if observed == len(blocked):
                continue
            if role not in ('button', 'pickle') and not blocked:
                row['changed_cells'] += observed
                row.setdefault('example_changed_position', cell_position(position, sy, first))
                edits[pal] = target, None
                continue
            enumerate_later[pal] = (state, target, role, blocked, observed, row)
        if enumerate_later:
            runs = selected_runs(states, section.packed, section.padded, enumerate_later)
            for pal, (state, target, role, blocked, observed, row) in enumerate_later.items():
                allowed = []
                if sum(length for _, length in runs.get(pal, ())) != observed:
                    raise ValueError('packed coordinate enumeration disagrees with the occupied palette count')
                for at in selected_cells(runs[pal]):
                    if at in blocked:
                        continue
                    if role in ('button', 'pickle'):
                        pos = tuple(cell_position(position, sy, at))
                        reason = neighbours.reason(role, state, pos, data, position, guards)
                        if reason:
                            row['retained'][reason] += 1
                            continue
                    allowed.append(at)
                if allowed:
                    row['changed_cells'] += len(allowed)
                    row.setdefault('example_changed_position', cell_position(position, sy, allowed[0]))
                    edits[pal] = target, None if len(allowed) == observed else allowed
        if edits:
            section_changes[sy] = edits
    if not section_changes:
        return None, 0
    if encode_nbt(data.root) != payload:
        raise ValueError('original chunk cannot be losslessly encoded')
    previous_unrelated = unrelated_nbt(data, section_changes)
    changed_count = 0
    for sy, edits in section_changes.items():
        section = data.sections[sy]
        counts = occupancy(len(section.states), section.packed, section.padded, True)
        changed_count += sum(counts[i][0] if cells is None else len(cells) for i, (_, cells) in edits.items())
        rewrite_section(section, edits, data.version)
    replacement = encode_nbt(data.root)
    if payload == replacement:
        raise ValueError('planned changes did not change chunk bytes')
    compare_chunk(data, replacement, position, section_changes, previous_unrelated)
    return replacement, changed_count


def relative_region(name):
    return (HUB_REGION / name).as_posix()


def collect_plan(world, mapping, verified, metadata, stage=None):
    directory = hub_directory(world)
    baseline = path_snapshot(directory)
    paths = region_paths(directory, None)
    if {p.name for p in paths} != {n for n in baseline if n.endswith('.mca')}:
        raise ValueError('Hub Anvil file set changed during enumeration')
    neighbours = Neighbourhood(directory, baseline, mapping, metadata.get(CONTEXT_SUPPORT_FIELD, ()), verified)
    report = dict(metadata, schema=PLAN_SCHEMA, world=str(world), dimension=DIMENSION, regions=[], external_files=[],
                  tracked={}, data_versions=Counter(), errors=[], changed_chunks=0, changed_cells=0)
    for ordinal, path in enumerate(paths, 1):
        record = {'path': relative_region(path.name), 'changed_chunks': 0, 'changed_cells': 0}
        report['regions'].append(record)
        try:
            region = Region(path)
            neighbours.primary = region
            record['before_crc32'], record['before_sha256'] = fingerprint(region.data)
            if region.errors:
                raise ValueError(f'malformed region allocation(s): {region.errors[:10]}')
            replacements = {}
            for slot, chunk in sorted(region.chunks.items()):
                try:
                    replacement, count = transform_chunk(payload_at(region, chunk, baseline), chunk.position,
                                                         chunk.external, mapping, verified, neighbours, report)
                    if replacement is not None:
                        replacements[slot] = replacement
                        record['changed_cells'] += count
                except IO_ERRORS as error:
                    report['errors'].append({'path': record['path'], 'chunk': chunk.position, 'error': str(error)})
            record['changed_chunks'] = len(replacements)
            if replacements and not report['errors']:
                rebuilt = region.rebuild(replacements)
                region.verify_replacement(Region(path, raw=rebuilt), replacements)
                record['after_crc32'], record['after_sha256'] = fingerprint(rebuilt)
                if stage is not None:
                    stage(record, path, rebuilt)
            report['changed_chunks'] += record['changed_chunks']
            report['changed_cells'] += record['changed_cells']
        except IO_ERRORS as error:
            report['errors'].append({'path': record['path'], 'error': str(error)})
        if ordinal == 1 or ordinal % 20 == 0 or ordinal == len(paths):
            print(f'{ordinal}/{len(paths)} candidate Hub regions; {len(report["errors"])} errors',
                  file=sys.stderr, flush=True)
    for name in sorted(n for n in baseline if n.endswith('.mcc')):
        report['external_files'].append({'path': relative_region(name), 'before_sha256': file_sha256(directory / name)})
    if path_snapshot(directory) != baseline:
        raise ValueError('candidate Hub changed during preflight')
    if report['changed_cells'] != sum(row['changed_cells'] for by_version in report['tracked'].values()
                                      for row in by_version.values()):
        raise ValueError('inconsistent plan replacement totals')
    report['status'] = 'verified' if not report['errors'] and report['changed_cells'] else 'blocked'
    return report


def fresh_report(path):
    path = artifact(path)
    if path.suffix != '.json' or os.path.lexists(path):
        raise ValueError('choose a fresh .json report directly under project build/')
    return path


def evidence_file(path):
    path = artifact(path)
    independent(path)
    if path.suffix != '.json':
        raise ValueError('proof and plan must be independent JSON files under project build/')
    return path


def project_map(required):
    if not required and not os.path.lexists(MAP):
        return {}, None
    check_tree(MAP.parent)
    independent(MAP)
    return load_map(MAP)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--region', action='append', default=[], help='limit historical inventory (never formal plans)')
    parser.add_argument('--candidate', '--world', type=Path, help='explicit marked offline candidate world')
    parser.add_argument('--proof', type=Path, help='independent runtime proof directly under project build/')
    parser.add_argument('--report', type=Path, required=True)
    args = parser.parse_args(argv)
    if bool(args.candidate) != bool(args.proof) or (args.candidate and args.region):
        parser.error('formal planning requires --candidate and --proof and scans the entire Hub dimension')
    try:
        report_path = fresh_report(args.report)
        if args.candidate:
            world = check_candidate(args.candidate)
            mapping, map_sha = project_map(required=True)
            verified, metadata = load_proof(evidence_file(args.proof), mapping, map_sha)
            check_jar(world, metadata['jar_sha256'], map_sha)
            result = collect_plan(world, mapping, verified, metadata)
            check_candidate(world)
            check_jar(world, metadata['jar_sha256'], map_sha)
            publish_report(report_path, result)
            print(f'{result["changed_cells"]:,} proposed cells; {len(result["errors"])} errors; '
                  f'{result["status"]}; plan SHA-256 {file_sha256(report_path)}; report: {report_path}')
            return int(result['status'] != 'verified')
        mapping, map_sha = project_map(required=False)
        result = inventory(HISTORY, args.region, mapping, map_sha)
        publish_report(report_path, result)
        print(f'{result["decoded_chunks"]:,} decoded chunks; {len(result["errors"])} errors; report: {report_path}')
        return int(bool(result['errors']))
    except IO_ERRORS as error:
        print(f'Extended Hub planning stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
