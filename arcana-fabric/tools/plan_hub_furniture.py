"""Read-only, UUID/Paper-PDC-joined inventory for the Hub's physical furniture.

Run with Python -I -B. Never opens the live world or extracts the Paper archive.
The same planner is run under the candidate lock by apply_hub_furniture.py.
"""

import argparse
from collections import Counter, defaultdict
from contextlib import contextmanager
from dataclasses import dataclass
import hashlib
import json
import math
import os
from pathlib import Path
import re
import stat
import struct
import sys
import tempfile
import zipfile
from functools import lru_cache

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
from migrate_paper_world import (BLOCK_DISPLAY, INTERACTION, ITEM_DISPLAY, HUB, get, identity,
                                 read_json, split_state, stack_model, state_key, sub)
from migration_codec import REGION, Nbt, Region, encode_nbt, number
from scan_hub_physical import (AIR, CURRENT, compound, guarded_positions, members, saved_status,
                               writer_root_header)
from restore_hub_special_blocks import palette_form, section_view, unpack_indices

BASE = TOOLS.parents[1]
BACKUP = BASE / 'fabric-server/world-backups/before-arcana-1.5.0-20261203T111505Z-hj81pl44/world'
PAPER_ZIP = BASE / 'paper/world.zip'
SOURCE_ASSETS = TOOLS.parent / 'src/main/resources'
MARKER = '.arcana-hub16-candidate'
MARKER_CONTENT = b'arcana-hub-1.6-candidate\n'
JOURNAL = '.arcana-hub-furniture-transaction'
DIMENSION = 'minecraft:witchcraft_and_wizardry'
SCHEMA = 'arcana-hub-furniture-plan-v1'
WITNESS_SCOPE = 'sha256-of-canonical-hub-entity-zip-member-sha256-map-v1'
NATIVE = {BLOCK_DISPLAY, ITEM_DISPLAY, INTERACTION}
MARKED = {'arcana_hub_display', 'arcana_floo_block', 'arcana_floo_item',
          'arcana_hub_furniture', 'arcana_hub_bench'}
OLD_KIND = {BLOCK_DISPLAY: 'minecraft:block_display', ITEM_DISPLAY: 'minecraft:item_display',
            INTERACTION: 'minecraft:interaction'}
PDC_ORIGINAL = b'arcana:hub_furniture_original'
PDC_BENCH = b'arcana:hub_furniture_bench'
PDC_KIND = b'arcana:hub_furniture'
PDC_FACING = b'arcana:hub_furniture_facing'
PDC_YAW = b'arcana:hub_furniture_seat_yaw'
PRIMARY_TAG = 'arcana_hub_furniture'
BENCH_TAG = 'arcana_hub_bench'
CARDINAL = {0: 'north', 90: 'east', 180: 'south', 270: 'west'}
SEAT_YAW = {'north': 0, 'east': 90, 'south': 180, 'west': -90}
TABLES = {'small_table', 'small_table_cloth', 'large_table_end', 'large_table_middle',
          'large_table_middle_leg'}
TABLE_PROFILES = {'table/45_bench', 'table/45_no_bench', 'table/45_no_bench_wooden_floor'}
PROFILE_IDS = TABLES | TABLE_PROFILES | {'chair', 'bench1', 'bench2', 'couch/couch1', 'couch/couch2'}
POSE = {b'left_rotation': (0, 0, 0, 1), b'right_rotation': (0, 0, 0, 1),
        b'translation': (0, 0, 0), b'scale': (1, 1, 1)}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def sha256_file(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def canonical_json(data):
    return json.dumps(data, sort_keys=True, separators=(',', ':'), ensure_ascii=True,
                      allow_nan=False).encode('ascii') + b'\n'


def write_output(path, data):
    """Publish a fresh caller-selected artifact without following an existing file."""
    path = independent(path.parent, directory=True) / path.name
    if path.exists() or path.is_symlink():
        raise ValueError(f'output must be a new file: {path}')
    stream = tempfile.NamedTemporaryFile(dir=path.parent, prefix='.arcana-furniture-proof-', delete=False)
    staged = Path(stream.name)
    try:
        with stream:
            stream.write(canonical_json(data))
            stream.flush()
            os.fsync(stream.fileno())
        if os.name == 'nt':
            os.rename(staged, path)  # Windows rename cannot overwrite an existing output.
        else:
            os.link(staged, path)    # Atomically publish without overwriting a concurrent writer.
    finally:
        staged.unlink(missing_ok=True)


def independent(path, directory=False):
    path = Path(os.path.abspath(path))
    if path.resolve(strict=True) != path:
        raise ValueError(f'path redirects: {path}')
    for entry in (path, *path.parents):
        info = entry.lstat()
        if stat.S_ISLNK(info.st_mode) or getattr(info, 'st_file_attributes', 0) & 0x400:
            raise ValueError(f'path includes a symlink or reparse point: {entry}')
    if (not path.is_dir() if directory else not path.is_file()):
        raise ValueError(f'expected an independent {"directory" if directory else "file"}: {path}')
    if not directory and path.stat().st_nlink != 1:
        raise ValueError(f'hard-linked file is not allowed: {path}')
    return path


def check_world(path, *, apply=False):
    proposed = Path(os.path.abspath(path))
    if proposed == BACKUP and not apply:
        world = independent(proposed, directory=True)
    elif (proposed.name == 'world' and proposed.parent.name.startswith('fabric-hub16-stage-') and
          not any(proposed.is_relative_to(root) for root in (BASE / 'fabric-server/world',
                     BASE / 'fabric-server/world-backups', BASE / 'paper'))):
        world = independent(proposed, directory=True)
        if apply:
            independent(world / 'session.lock')
        if independent(world / MARKER).read_bytes() != MARKER_CONTENT:
            raise ValueError('missing exact Hub 1.6 candidate marker')
        if (world / JOURNAL).exists() or (world / JOURNAL).is_symlink():
            raise ValueError('candidate has an unfinished furniture transaction; do not promote it')
    else:
        raise ValueError('only the approved offline backup or a marked offline Hub 1.6 candidate is allowed')
    for folder in ('region', 'entities'):
        independent(world / HUB / folder, directory=True)
    return world


def check_output(path, world):
    path = Path(os.path.abspath(path))
    if (path.is_relative_to(world) or path.is_relative_to(BASE / 'fabric-server/world') or
            path.is_relative_to(BASE / 'fabric-server/world-backups') or path.is_relative_to(BASE / 'paper')):
        raise ValueError('review/ledger output must be outside candidate, production, and witness worlds')
    independent(path.parent, directory=True)
    if path.exists() or path.is_symlink():
        raise ValueError('output already exists; use a fresh file')
    return path


def region_paths(directory):
    paths = {}
    for path in sorted(directory.iterdir()):
        if path.suffix not in ('.mca', '.mcc'):
            continue
        if path.suffix == '.mcc':
            # An external payload requires a different atomic editor. Fail closed.
            raise ValueError(f'external Anvil payload is not supported: {path}')
        match = REGION.fullmatch(path.name)
        if not match:
            raise ValueError(f'invalid Anvil path: {path}')
        key = tuple(map(int, match.groups()))
        if key in paths:
            raise ValueError(f'duplicate Anvil coordinate: {path}')
        paths[key] = independent(path)
    return paths


def checked_region(path, raw=None):
    region = Region(path, raw=raw)
    if region.errors:
        raise ValueError(f'invalid Anvil header {path}: {region.errors[:4]}')
    if any(chunk.external for chunk in region.chunks.values()):
        raise ValueError(f'external Anvil chunks are not supported: {path}')
    return region


def list_values(tag, kind, length):
    if tag is None or tag.kind != 9 or tag.data[0] != kind or len(tag.data[1]) != length:
        raise ValueError('mis-typed vector')
    values = tuple(item.value() for item in tag.data[1])
    if not all(math.isfinite(v) for v in values):
        raise ValueError('non-finite vector')
    return values


def tagged(fields, key, kind):
    tag = fields.get(key)
    if tag is None or tag.kind != kind:
        raise ValueError(f'missing or mis-typed {key!r}')
    return tag.value()


def entity_root(chunk, path):
    payload = chunk.payload(path)
    root = Nbt(payload).root()
    if encode_nbt(root) != payload:
        raise ValueError(f'entity chunk is not exactly round-trippable: {path} {chunk.position}')
    fields = compound(root[1])
    if tagged(fields, b'Position', 11) != chunk.position:
        raise ValueError(f'entity chunk position disagrees with slot: {path}, {chunk.position}')
    if tagged(fields, b'DataVersion', 3) != CURRENT:
        raise ValueError(f'entity chunk has unsupported DataVersion: {path}, {chunk.position}')
    if b'Entities' not in fields:
        raise ValueError(f'missing Entities list: {path}, {chunk.position}')
    return root, members(fields[b'Entities'], 10)


@dataclass
class Entity:
    uid: str | None
    kind: str
    pos: tuple | None
    tags: tuple
    region: str
    chunk: tuple
    data: dict
    sha256: str
    top: bool

    def report(self):
        out = {'uuid': self.uid, 'type': self.kind, 'pos': self.pos, 'tags': self.tags,
               'region': self.region, 'chunk': self.chunk, 'sha256': self.sha256}
        if self.kind in (BLOCK_DISPLAY, OLD_KIND[BLOCK_DISPLAY]):
            try:
                out['saved_state'] = state_key(self.data.get(b'block_state'))
            except (TypeError, ValueError, UnicodeError):
                out['saved_state'] = None
        elif self.kind in (ITEM_DISPLAY, OLD_KIND[ITEM_DISPLAY]):
            out['saved_model'] = stack_model(sub(self.data, b'item'))
        elif self.kind == INTERACTION:
            out['interaction_kind'] = get(self.data, b'arcana_furniture_kind')
            out['seat_yaw'] = get(self.data, b'arcana_seat_yaw')
            out['seat_offset'] = get(self.data, b'arcana_seat_offset')
        if self.kind in (BLOCK_DISPLAY, ITEM_DISPLAY, OLD_KIND[BLOCK_DISPLAY], OLD_KIND[ITEM_DISPLAY]):
            try:
                out['transformation'] = {key.decode('ascii'): list_values(tag, 5, 4 if b'rotation' in key else 3)
                                         for key, tag in sub(self.data, b'transformation').items()}
                out['rotation'] = list_values(self.data.get(b'Rotation'), 5, 2)
            except (TypeError, ValueError, UnicodeError):
                out['transformation'] = None
        return out


def records(region, path, relative):
    def walk(tag, position, top):
        d = compound(tag)
        try:
            pos = list_values(d.get(b'Pos'), 6, 3)
        except ValueError:
            pos = None
        tags = tuple(item.value() for item in members(d.get(b'Tags'), 8))
        yield Entity(identity(d), tagged(d, b'id', 8), pos, tags, relative, position, d,
                     digest(encode_nbt((b'', tag))), top)
        for child in members(d.get(b'Passengers'), 10):
            yield from walk(child, position, False)

    for slot in region.chunks.values():
        _, entities = entity_root(slot, path)
        for tag in entities:
            yield from walk(tag, slot.position, True)


def paper_pdc(d):
    old = sub(d, b'BukkitValues')
    new = sub(d, b'PublicBukkitValues')
    if any(old[key] != new[key] for key in old.keys() & new.keys()):
        raise ValueError('conflicting historical PDC aliases')
    return old | new


def historical_index(path):
    indexed = defaultdict(list)
    fingerprint = historical_witness(path, indexed)
    return indexed, fingerprint


def historical_witness(path, indexed=None):
    """Fingerprint exact decompressed Hub entity members, never other world data."""
    path = independent(path)
    if path != PAPER_ZIP:
        raise ValueError('only the approved historical Paper ZIP is allowed')
    prefix = f'world/{HUB}/entities/'
    read = {}
    seen = set()
    original = path.stat()
    with zipfile.ZipFile(path) as archive:
        for entry in archive.infolist():
            if not entry.filename.startswith(prefix) or entry.filename == prefix:
                continue
            name = entry.filename[len(prefix):]
            match = REGION.fullmatch(name)
            if not match or entry.file_size > 256 * 1024 * 1024:
                raise ValueError(f'unapproved historical entity member: {entry.filename}')
            key = tuple(map(int, match.groups()))
            if key in seen:
                raise ValueError('duplicate historical ZIP Anvil coordinate')
            seen.add(key)
            raw = archive.read(entry)
            read[entry.filename] = digest(raw)
            if indexed is not None:
                region = checked_region(Path(name), raw=raw)
                for item in records(region, region.path, entry.filename):
                    if item.uid:
                        indexed[item.uid].append(item)
    final = path.stat()
    if not seen or any(getattr(original, k) != getattr(final, k) for k in ('st_size', 'st_mtime_ns', 'st_ino')):
        raise ValueError('historical witness empty or changed during the read')
    return digest(canonical_json(read))


def world_entities(world):
    by_uuid = defaultdict(list)
    at_pos = defaultdict(list)
    static = defaultdict(list)
    hashes = {}
    native = []
    unexpected_markers = []
    for path in region_paths(world / HUB / 'entities').values():
        relative = path.relative_to(world).as_posix()
        region = checked_region(path)
        hashes[relative] = digest(region.data)
        for item in records(region, path, relative):
            if item.uid:
                by_uuid[item.uid].append(item)
            if item.kind in NATIVE:
                native.append(item)
            elif set(item.tags) & MARKED:
                unexpected_markers.append(item)
            if item.pos is not None:
                if item.kind in (INTERACTION, 'minecraft:interaction'):
                    at_pos[item.pos].append(item)
                if item.kind in NATIVE | set(OLD_KIND.values()):
                    static[tuple(map(math.floor, item.pos))].append(item)
    return native, by_uuid, at_pos, static, hashes, unexpected_markers


def witness(current, old, all_current):
    if current.uid is None or len(all_current.get(current.uid, ())) != 1:
        raise ValueError('missing or duplicate current UUID')
    matches = old.get(current.uid, ())
    if len(matches) != 1:
        raise ValueError('missing or duplicate historical UUID')
    previous = matches[0]
    if (not current.top or not previous.top or b'Passengers' in current.data or b'Passengers' in previous.data
            or current.pos is None or previous.pos != current.pos or previous.kind != OLD_KIND[current.kind]
            or set(previous.tags) != set(current.tags) or len(set(current.tags)) != len(current.tags)):
        raise ValueError('historical/current entity types, tags, positions, or passenger scope differ')
    cx, cz = math.floor(current.pos[0]) // 16, math.floor(current.pos[2]) // 16
    if current.chunk != (cx, cz) or previous.chunk != (cx, cz):
        raise ValueError('actual position does not belong to both saved entity slots')
    for key in (b'Pos', b'Rotation', b'Motion', b'width', b'height', b'response', b'transformation', b'billboard',
                b'view_range', b'brightness', b'shadow_strength', b'shadow_radius', b'glow_color_override',
                b'interpolation_duration', b'teleport_duration', b'Glowing'):
        if current.data.get(key) != previous.data.get(key):
            raise ValueError(f'historical/current entity attribute differs: {key.decode()}')
    if b'Paper.Origin' in previous.data and list_values(previous.data[b'Paper.Origin'], 6, 3) != current.pos:
        raise ValueError('historical Paper origin disagrees with the saved location')
    return previous, paper_pdc(previous.data)


def pose_identity(item):
    d = item.data
    tx = sub(d, b'transformation')
    return (set(tx) == set(POSE) and all(list_values(tx[key], 5, len(expected)) == expected
                                        for key, expected in POSE.items())
            and list_values(d.get(b'Rotation'), 5, 2) == (0, 0)
            and list_values(d.get(b'Motion'), 6, 3) == (0, 0, 0)
            and tagged(d, b'billboard', 8) == 'fixed'
            and tagged(d, b'width', 5) == tagged(d, b'height', 5) == 2.0
            and b'brightness' not in d
            and all(get(d, key, default) == default for key, default in (
                (b'view_range', 1.0), (b'shadow_strength', 1.0), (b'shadow_radius', 0.0),
                (b'glow_color_override', -1), (b'interpolation_duration', 0), (b'teleport_duration', 0),
                (b'Glowing', 0))))


class Models:
    def __init__(self, jar):
        self.mapping_path = SOURCE_ASSETS / 'arcana/hub-decoration-map.json'
        self.mapping = read_json(self.mapping_path)['blocks']
        self.jar = jar
        self.hashes = {'arcana/hub-decoration-map.json': sha256_file(self.mapping_path)}

    @lru_cache(maxsize=None)
    def asset(self, name, packaged=False, kind='blockstates'):
        path = f'assets/arcana/{kind}/{name}.json'
        if packaged and self.jar:
            with zipfile.ZipFile(self.jar) as jar:
                raw = jar.read(path)
        else:
            raw = (SOURCE_ASSETS / path).read_bytes()
        self.hashes[('jar:' if packaged and self.jar else '') + path] = digest(raw)
        return json.loads(raw)

    def target(self, saved, original):
        mapping = self.mapping.get(original)
        if mapping is None or saved != mapping['name'] or mapping['properties']:
            raise ValueError('legacy state does not map exactly to the saved display state')
        model = self.asset(saved.removeprefix('arcana:'))['variants'].get('')
        if not isinstance(model, dict) or model.keys() - {'model', 'y'}:
            raise ValueError('legacy model is not a single cardinal world transform')
        profile = model['model'].removeprefix('arcana:hub/model/block/minecraft/custom/')
        y = model.get('y', 0)
        if profile not in PROFILE_IDS or y not in CARDINAL:
            raise ValueError('marked block has no supported furniture model')
        return profile, CARDINAL[y], y

    def cells(self, profile, facing, anchor):
        if profile in TABLES:
            layout = ((0, 0, 0, f'decor/{profile}'),)
        elif profile == 'chair':
            layout = ((0, 0, 0, 'decor/chair'), (0, 1, 0, 'furniture/chair/up'))
        elif profile in TABLE_PROFILES:
            offsets = [(-1, 0, 0, 'west'), (0, 0, -1, 'north'), (0, 0, 1, 'south'),
                       (1, 0, 0, 'east'), (1, 0, 1, 'south_east')]
            if profile == 'table/45_bench':
                offsets.append((-1, 0, 1, 'south_west'))
            rotations = {'north': lambda x, z: (x, z), 'east': lambda x, z: (-z, x),
                         'south': lambda x, z: (-x, -z), 'west': lambda x, z: (z, -x)}
            layout = [(0, 0, 0, f'decor/{profile}')]
            for x, dy, z, key in offsets:
                dx, dz = rotations[facing](x, z)
                layout.append((dx, dy, dz, f'furniture/{profile}/{key}'))
        else:
            raise ValueError('runtime profile layout/interaction contract not confirmed')
        cells = []
        for dx, dy, dz, block in layout:
            variant = f'facing={facing}'
            if self.jar or block.startswith('decor/'):
                variants = self.asset(block, packaged=True)['variants']
                # Invisible parts share one render model; their logical facing is still
                # required and controls the per-cell native collision shape.
                if block.startswith('furniture/'):
                    if variants != {'': {'model': 'arcana:furniture/part'}}:
                        raise ValueError('collision part does not use the expected invisible model')
                elif variant not in variants:
                    raise ValueError('target visual anchor has no exact facing variant')
                if dx == dy == dz == 0:
                    baked = variants[variant]
                    target_name = f'legacy/minecraft/custom/{profile}'
                    if (not isinstance(baked, dict) or baked.keys() - {'model', 'y'} or
                            baked.get('model') != f'arcana:{target_name}' or baked.get('y', 0) % 360 !=
                            next(y for y, direction in CARDINAL.items() if direction == facing)):
                        raise ValueError('target baked variant does not preserve the old model rotation')
                    source = self.asset(f'hub/model/block/minecraft/custom/{profile}', kind='models')
                    target = self.asset(target_name, packaged=True, kind='models')
                    if not source.get('elements') or source['elements'] != target.get('elements'):
                        raise ValueError('target baked model does not preserve exact source geometry')
            cells.append((tuple(a + b for a, b in zip(anchor, (dx, dy, dz), strict=True)),
                          f'arcana:{block}[{variant}]'))
        return cells


def source_kind(state):
    name, props = split_state(state)
    direction = props.get('facing', 'south')
    if props.get('waterlogged', 'false') != 'false':
        raise ValueError('unsupported waterlogged historical carrier')
    if name == 'minecraft:anvil' and direction in SEAT_YAW:
        return 'seat', direction
    if name == 'minecraft:cocoa' and props.get('age') in ('1', '2') and direction in SEAT_YAW:
        return 'seat', direction
    if name in ('minecraft:gray_glazed_terracotta', 'minecraft:lime_glazed_terracotta') and direction in SEAT_YAW:
        return 'table', direction
    if name == 'minecraft:piston_head' and props.get('short') == 'false':
        if direction == 'up':
            return 'table', direction
        if direction in SEAT_YAW:
            return 'seat', direction
    if (name == 'minecraft:prismarine_brick_stairs' and direction in SEAT_YAW and props.get('half') == 'top'
            and props.get('shape') in ('straight', 'outer_left', 'outer_right')):
        return 'table', direction
    raise ValueError('not a supported historical furniture carrier')


def find_interaction(location, kind, direction, integrated, current_at, current_uuid, old, group):
    nearby = current_at.get(location, ())
    if len(nearby) != 1 or nearby[0].kind != INTERACTION:
        raise ValueError(f'missing, foreign, or ambiguous exact {"bench" if integrated else kind} interaction')
    candidate = nearby[0]
    previous, pdc = witness(candidate, old, current_uuid)
    group['entities'].append({**candidate.report(), 'paper': previous.report()})
    desired_tags = {PRIMARY_TAG, BENCH_TAG} if integrated else {PRIMARY_TAG}
    if set(candidate.tags) != desired_tags or tagged(pdc, PDC_KIND, 8) != kind.upper():
        raise ValueError('interaction kind/tags disagree with historical provenance')
    if integrated:
        if set(pdc) != {PDC_KIND, PDC_YAW}:
            raise ValueError('unexpected integrated bench provenance')
        yaw = tagged(pdc, PDC_YAW, 5)
        sx = 1 if direction in ('east', 'north') else -1
        sz = 1 if direction in ('east', 'south') else -1
        if yaw != math.degrees(math.atan2(sx, -sz)):
            raise ValueError('legacy bench yaw is inconsistent with the parent carrier')
        box = (0.64, 0.65)
        offset = 0.43
    else:
        if (set(pdc) != {PDC_KIND, PDC_FACING} or tagged(pdc, PDC_FACING, 8) != direction.upper()):
            raise ValueError('interaction facing disagrees with the exact historical carrier')
        yaw = SEAT_YAW[direction] if kind == 'seat' else 0
        box = (0.82, 1.24) if kind == 'seat' else (1.1, 0.4)
        offset = 0.52
    d = candidate.data
    if (tagged(d, b'arcana_furniture_kind', 8) != kind or tagged(d, b'arcana_seat_yaw', 5) != yaw
            or tagged(d, b'arcana_seat_offset', 6) != offset or tagged(d, b'response', 1) != 1
            or d.get(b'width') != number(box[0], 5) or d.get(b'height') != number(box[1], 5)
            or list_values(d.get(b'Rotation'), 5, 2) != (0, 0)
            or list_values(d.get(b'Motion'), 6, 3) != (0, 0, 0)):
        raise ValueError('native interaction does not exactly match historical click/seat parameters')
    group['entities'][-1]['paper']['pdc'] = {key.decode(): tag.value() for key, tag in pdc.items()}
    return candidate


def resolve_group(display, current_at, current_uuid, old, models, group):
    previous, pdc = witness(display, old, current_uuid)
    group['entities'][0]['paper'] = {**previous.report(), 'pdc': {key.decode(): tag.value() for key, tag in pdc.items()}}
    if set(display.tags) != {'arcana_hub_display'} or not pose_identity(display):
        raise ValueError('display is not an exact identity-transformed Paper furniture display')
    if not all(x == int(x) for x in display.pos):
        raise ValueError('display is off the block grid')
    anchor = tuple(map(int, display.pos))
    group['anchor'] = anchor
    x, y, z = anchor
    if not 0 <= y < 256:
        raise ValueError('outside the legacy Paper furniture sweep height')
    original = tagged(pdc, PDC_ORIGINAL, 8)
    if state_key(pdc[PDC_ORIGINAL]) != original:
        raise ValueError('historical carrier is not canonical')
    serialized = state_key(previous.data.get(b'block_state'))
    old_name, old_props = split_state(original)
    saved_name, saved_props = split_state(serialized)
    if old_name != saved_name or not saved_props.items() <= old_props.items():
        raise ValueError('historical display and PDC disagree')
    group['original_state'] = original
    group['historical_display_state'] = serialized
    kind, direction = source_kind(original)
    group.update(kind=kind, legacy_facing=direction)
    saved = state_key(display.data.get(b'block_state'))
    profile, facing, angle = models.target(saved, original)
    group.update(profile=profile, facing=facing, model_y=angle)
    integrated = PDC_BENCH in pdc
    if (set(pdc) != ({PDC_ORIGINAL, PDC_BENCH} if integrated else {PDC_ORIGINAL}) or
            (integrated and (tagged(pdc, PDC_BENCH, 1) != 1 or profile != 'table/45_bench')) or
            (profile == 'table/45_bench' and not integrated)):
        raise ValueError('integrated bench ownership is missing, contradictory, or not supported')
    find_interaction((x + 0.5, y + (0.8 if kind == 'table' else 0), z + 0.5), kind,
                     direction, False, current_at, current_uuid, old, group)
    if integrated:
        sx = 1 if direction in ('east', 'north') else -1
        sz = 1 if direction in ('east', 'south') else -1
        # Paper first constructs .5 + .67 * sign, then adds it to the integer origin.
        find_interaction((x + (0.5 + 0.67 * sx), float(y), z + (0.5 + 0.67 * sz)), 'seat',
                         direction, True, current_at, current_uuid, old, group)
    group['cells'] = [{'pos': pos, 'after': state,
                       'required': 'minecraft:barrier' if i == 0 and kind == 'table' else 'air'}
                      for i, (pos, state) in enumerate(models.cells(profile, facing, anchor))]


def address(pos):
    x, y, z = pos
    return (x // 16, z // 16), y // 16, ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)


class TerrainChunk:
    def __init__(self, chunk, path):
        payload = chunk.payload(path)
        self.root = Nbt(payload).root()
        if encode_nbt(self.root) != payload:
            raise ValueError('terrain chunk is not exactly round-trippable')
        self.fields = compound(self.root[1])
        if (writer_root_header(self.fields, chunk.position) != 'compatible' or
                tagged(self.fields, b'DataVersion', 3) != CURRENT or saved_status(self.fields) != 'full'):
            raise ValueError('terrain chunk is not current full Chunk NBT')
        self.position = chunk.position
        self.guards = guarded_positions(*chunk.position, self.fields)
        # Also treat DUMMY block entities as occupied (the generic scanner omits this placeholder).
        entities = self.fields.get(b'block_entities')
        if entities is None:
            raise ValueError('missing exact modern block entity list')
        for entry in members(entities, 10):
            pos = tuple(tagged(compound(entry), key, 3) for key in (b'x', b'y', b'z'))
            _, sy, i = address(pos)
            self.guards[sy][i].append(('block_entity', None))
        self.sections = {}
        for tag in members(self.fields.get(b'sections'), 10):
            section = section_view(tag, CURRENT)
            if section.sy in self.sections:
                raise ValueError('duplicate terrain chunk section')
            self.sections[section.sy] = section
        self.indices = {}
        base_section = tagged(self.fields, b'yPos', 3)
        self.base = base_section * 16
        post_processing = members(self.fields.get(b'PostProcessing'), 9)
        if len(post_processing) > 24:
            raise ValueError('too many section post-processing queues')
        for offset, queue in enumerate(post_processing):
            for raw in members(queue, 2):
                pos = raw.value()
                if not 0 <= pos < 4096:
                    raise ValueError('invalid post-processing coordinate')
                # Stored X,Y,Z nibbles differ from packed block palette X,Z,Y.
                i = (pos & 15) | ((pos & 240) << 4) | ((pos & 3840) >> 4)
                self.guards[base_section + offset][i].append(('post_processing', None))
        self.heights = compound(self.fields.get(b'Heightmaps'))
        known = {b'WORLD_SURFACE', b'OCEAN_FLOOR', b'MOTION_BLOCKING', b'MOTION_BLOCKING_NO_LEAVES'}
        if self.base != -64 or set(self.heights) != known or any(
                tag.kind != 12 or len(tag.data) != 37 * 8 for tag in self.heights.values()):
            raise ValueError('unsupported Hub heightmap form')

    def inspect(self, pos, *, guards=True):
        cxcz, sy, index = address(pos)
        if cxcz != self.position:
            raise ValueError('wrong terrain chunk for cell')
        section = self.sections.get(sy)
        if (section is None or not section.verified_layout or section.palette is None
                or not section.nested or not section.padded or section.palette.data[0] != 10):
            raise ValueError('missing or unsupported writable section palette')
        if sy not in self.indices:
            if any(palette_form(item, True) is None for item in section.palette.data[1]):
                raise ValueError('unknown terrain palette encoding')
            self.indices[sy] = unpack_indices(len(section.states), section.packed, True)
        if guards and self.guards[sy].get(index):
            raise ValueError('protected block entity, scheduled tick or post-processing in exclusive cell')
        state = section.states[self.indices[sy][index]]
        return state


class Terrain:
    def __init__(self, world):
        self.world = world
        self.paths = region_paths(world / HUB / 'region')
        self.hashes = {}

    @lru_cache(maxsize=8)
    def region(self, region_pos):
        path = self.paths.get(region_pos)
        if path is None:
            raise ValueError(f'missing terrain region {region_pos}')
        r = checked_region(path)
        relative = path.relative_to(self.world).as_posix()
        hashed = digest(r.data)
        if self.hashes.setdefault(relative, hashed) != hashed:
            raise ValueError('terrain region changed during inventory')
        return r

    @lru_cache(maxsize=48)
    def chunk(self, pos):
        cx, cz = pos
        r = self.region((cx // 32, cz // 32))
        index = (cz & 31) * 32 + (cx & 31)
        chunk = r.chunks.get(index)
        if chunk is None:
            raise ValueError(f'missing terrain chunk {pos}')
        return TerrainChunk(chunk, r.path)

    def inspect(self, pos):
        chunk, _, _ = address(pos)
        return self.chunk(chunk).inspect(pos)


def make_plan(world, historical, witness_sha, jar=None):
    native, by_uid, at_pos, static, hashes, unexpected = world_entities(world)
    models = Models(jar)
    jar_sha = sha256_file(jar) if jar else None
    terrain = Terrain(world)
    rows = []
    review = []
    seen_ids = set()
    uid_claims = defaultdict(set)
    cell_claims = defaultdict(set)
    for display in native:
        if display.kind != BLOCK_DISPLAY or 'arcana_hub_display' not in display.tags:
            continue
        index = len(rows)
        group = {'entities': [display.report()]}
        rows.append(group)
        try:
            resolve_group(display, at_pos, by_uid, historical, models, group)
        except (ValueError, KeyError, TypeError, OSError, UnicodeError) as error:
            group['reason'] = str(error)
        if group.get('anchor') is not None:
            cell_claims[group['anchor']].add(index)
        for cell in group.get('cells', ()):
            cell_claims[cell['pos']].add(index)
        for entity in group['entities']:
            if entity['uuid']:
                uid_claims[entity['uuid']].add(index)
    conflicts = {i for claims in (*uid_claims.values(), *cell_claims.values()) if len(claims) > 1 for i in claims}
    supported = []
    for index, group in enumerate(rows):
        seen_ids.update(entity['uuid'] for entity in group['entities'] if entity['uuid'])
        if index in conflicts:
            group['reason'] = 'overlapping exclusive cell or entity ownership among candidate groups'
        if 'reason' not in group:
            try:
                owned = {entity['uuid'] for entity in group['entities']}
                for cell in group['cells']:
                    pos = cell['pos']
                    if any(entity.uid not in owned for entity in static.get(pos, ())):
                        raise ValueError(f'foreign static decoration in exclusive cell {pos}')
                    before = terrain.inspect(pos)
                    cell['before'] = before
                    expected = cell['required']
                    if not (before == expected or expected == 'air' and before in AIR):
                        raise ValueError(f'exclusive cell {pos}: expected {expected}, found {before}')
            except (ValueError, OSError, TypeError, KeyError, struct.error) as error:
                group['reason'] = str(error)
        if 'reason' in group:
            review.append(group)
        else:
            supported.append(group)
    for item in (*native, *unexpected):
        if item.uid is not None and item.uid in seen_ids:
            continue
        row = {'entities': [item.report()]}
        if item.kind == BLOCK_DISPLAY and 'arcana_floo_block' in item.tags:
            row['reason'] = 'marked non-furniture block display; no approved physical contract'
        elif item.kind == ITEM_DISPLAY:
            row['reason'] = 'item display; no approved physical contract'
        elif item.kind == INTERACTION:
            row['reason'] = 'interaction without proven exclusive furniture group'
        else:
            row['reason'] = 'unexpected marked entity; no approved physical contract'
        if item.kind in NATIVE:
            try:
                previous, pdc = witness(item, historical, by_uid)
                row['entities'][0]['paper'] = {**previous.report(),
                                              'pdc': {key.decode(): tag.value() for key, tag in pdc.items()}}
            except (ValueError, KeyError, TypeError, UnicodeError):
                pass
        review.append(row)
    # Catch changes to entity files even for groups whose entity UUID was absent at preflight.
    fresh = region_paths(world / HUB / 'entities')
    if {path.relative_to(world).as_posix() for path in fresh.values()} != hashes.keys() or any(
            sha256_file(path) != hashes[path.relative_to(world).as_posix()] for path in fresh.values()):
        raise ValueError('entity Anvil inputs changed during inventory')
    if any(sha256_file(independent(world / relative)) != value for relative, value in terrain.hashes.items()):
        raise ValueError('terrain Anvil inputs changed during inventory')
    if jar and sha256_file(jar) != jar_sha:
        raise ValueError('runtime JAR changed during inventory')
    hashes.update(terrain.hashes)
    return {'schema': SCHEMA, 'dimension': DIMENSION, 'world': str(world), 'witness_sha256': witness_sha,
            'witness_scope': WITNESS_SCOPE, 'jar_sha256': jar_sha, 'asset_sha256': models.hashes,
            'input_mca_sha256': hashes,
            'inventory': dict(Counter(item.kind for item in native)),
            'supported_by_profile': dict(Counter(group['profile'] for group in supported)),
            'review_reasons': dict(Counter(group['reason'] for group in review)),
            'supported': supported, 'review': review}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--world', type=Path, default=BACKUP)
    parser.add_argument('--jar', type=Path, help='pin this built runtime JAR and check registration assets')
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args(argv)
    try:
        world = check_world(args.world)
        output = check_output(args.output, world)
        jar = independent(args.jar) if args.jar else None
        historical, witness_sha = historical_index(PAPER_ZIP)
        plan = make_plan(world, historical, witness_sha, jar)
        write_output(output, plan)
        print(json.dumps({k: plan[k] for k in ('inventory', 'supported_by_profile', 'review_reasons')}, sort_keys=True))
        return 0
    except (OSError, ValueError, KeyError, TypeError, struct.error, zipfile.BadZipFile) as error:
        print(f'Hub furniture inventory refused: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
