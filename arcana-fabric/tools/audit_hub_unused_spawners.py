"""Read-only audit of the 1.6 cold-reopen hub. No apply mode or world write paths."""

import argparse
from collections import Counter, defaultdict
import gzip
import hashlib
import json
import math
from pathlib import Path
import re
import struct
import sys
import zlib

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))  # trusted code only, including under python -IB
from migration_codec import Nbt, REGION, Region, Tag, decode_mutf, encode_nbt

PROJECT = TOOLS.parent
BASELINE = PROJECT.parent / 'fabric-hub16-reopen-ddq1lyax/world'
EVIDENCE = PROJECT.parent / 'arcana/build/hub-decor-spawners-verified.tsv'
RESOURCES = PROJECT / 'src/main/resources'
HUB = 'minecraft:witchcraft_and_wizardry'
PREVIEW = 'minecraft:spawner'
SPAWNER_BE = {'minecraft:mob_spawner', PREVIEW, 'MobSpawner'}
ARMOR_STAND = 'minecraft:armor_stand'
TYPES = ('End', 'Byte', 'Short', 'Int', 'Long', 'Float', 'Double', 'ByteArray',
         'String', 'List', 'Compound', 'IntArray', 'LongArray')
RESOURCE = re.compile(r'[a-z0-9_.-]+:[a-z0-9_./-]+\Z')
SLOT = re.compile(r'SpawnData|SpawnPotentials\[(?:0|[1-9][0-9]*)\]\.data')
COMMAND_KEYS = {b'Command', b'command', b'run_command', b'suggest_command'}
COMMAND_BYTES = tuple(b'\x08' + struct.pack('>H', len(k)) + k for k in COMMAND_KEYS) + (b'run_command', b'suggest_command')
TRIPLE = r'([+-]?\d{1,10})\s+([+-]?\d{1,10})\s+([+-]?\d{1,10})'
POINTS = re.compile(r'(?<!\S)' + TRIPLE + r'(?!\S)')
BOXES = re.compile(r'(?<![\w:])(?:minecraft:)?(fill|clone|blocks)\s+' + TRIPLE + r'\s+' + TRIPLE + r'(?!\S)')
FN_REF = re.compile(r'(?<![\w:])(?:minecraft:)?function\s+(#?[a-z0-9_.-]+:[a-z0-9_./-]+)')
SPAWNER_TEXT = re.compile(r'(?<![\w:/])(?:minecraft:)?(?:mob_spawner|spawner)\b|SpawnPotentials|SpawnData|RequiredPlayerRange|MaxNearbyEntities', re.I)
PATCH_TEXT = re.compile(r'(?:^|\s)(?:minecraft:)?(?:fill|clone|setblock|blockdata|place|structure|data\s+(?:get|merge|modify|remove)|(?:if|unless)\s+blocks?)(?:\s|$)')


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def root_bytes(tag):
    return encode_nbt((b'', Tag(10, {b'value': tag})))


def fields(tag):
    return tag.data if tag is not None and tag.kind == 10 else {}


def value(tag, kind):
    return tag.value() if tag is not None and tag.kind == kind else None


def members(tag, *kinds):
    if tag is None or tag.kind != 9:
        raise ValueError('missing or invalid NBT list')
    element, values = tag.data
    if element not in kinds and not (not values and element == 0):
        raise ValueError(f'expected NBT list of {kinds}, got {element}')
    return values


def typed(tag):
    """Readable NBT, retaining list element types and exact float/array payloads."""
    if tag.kind == 10:
        return {'type': 'Compound', 'value': {decode_mutf(k): typed(t) for k, t in tag.data.items()}}
    if tag.kind == 9:
        element, values = tag.data
        return {'type': 'List', 'element_type': TYPES[element], 'value': [typed(t) for t in values]}
    if tag.kind in (7, 11, 12):
        return {'type': TYPES[tag.kind], 'hex': tag.data.hex()}
    v = tag.value()
    row = {'type': TYPES[tag.kind], 'value': None if isinstance(v, float) and not math.isfinite(v) else v}
    if tag.kind in (5, 6):
        row['hex'] = tag.data.hex()
    return row


def checked(path, root):
    if path.is_symlink() or not path.resolve().is_relative_to(root):
        raise ValueError(f'path escapes the offline audit input: {path}')
    return path


def evidence_rows(raw):
    result = defaultdict(dict)
    for line_no, line in enumerate(raw.decode('utf-8').splitlines(), 1):
        try:
            x, y, z, slot, damage, legacy, model = line.split('\t')
            pos = tuple(map(int, (x, y, z)))
            damage = int(damage)
            expected = 'arcana:floo/' + ('hidden' if legacy == '-' else legacy)
            if slot in result[pos] or not SLOT.fullmatch(slot) or model != expected or not RESOURCE.fullmatch(model):
                raise ValueError('duplicate slot or invalid model/slot')
            result[pos][slot] = {'line': line_no, 'damage': damage, 'legacy_model': model}
        except ValueError as exc:
            raise ValueError(f'invalid verified TSV row {line_no}: {exc}') from exc
    if not result:
        raise ValueError('verified TSV is empty')
    return dict(result)


def palette_name(tag):
    if tag.kind == 8:
        return tag.value()
    data = fields(tag)
    if data.keys() == {b''} and data[b''].kind == 8:
        return data[b''].value()  # 26.3 heterogeneous list wrapper
    names = [data[k] for k in (b'Name', b'name', b'id') if k in data]
    if len(names) != 1 or names[0].kind != 8:
        raise ValueError('unrecognized palette entry')
    name = names[0].value()
    if name == PREVIEW:
        props = [data[k] for k in (b'Properties', b'properties') if k in data]
        if len(props) > 1 or any(p.kind != 10 or p.data for p in props):
            name += '[unexpected-properties]'
    return name


def spawner_cells(sections, cx, cz, candidates):
    """Resolve real occupied cells, not mere appearances in the section palette."""
    cells = {}
    ys = set()
    for section in sections:
        data = fields(section)
        sy = value(data.get(b'Y'), 1)
        if sy is None or sy in ys:
            raise ValueError('missing/wrong-type or duplicate section Y')
        ys.add(sy)
        storage = data.get(b'block_states')
        if storage is None:
            if data.keys() & {b'Palette', b'BlockStates', b'Blocks'}:
                raise ValueError('unexpected legacy palette layout in cold-reopen candidate chunk')
            continue
        storage = fields(storage)
        palette = members(storage.get(b'palette'), 8, 10)
        if not 1 <= len(palette) <= 4096:
            raise ValueError('invalid palette size')
        spawner_indices = {i for i, tag in enumerate(palette) if palette_name(tag).partition('[')[0] == PREVIEW}
        wanted = {((y & 15) << 8) | ((z & 15) << 4) | (x & 15) for x, y, z in candidates if y // 16 == sy}
        if not spawner_indices and not wanted:
            continue
        packed = storage.get(b'data')
        width = max(4, (len(palette) - 1).bit_length())
        per = 64 // width
        if packed is None and len(palette) == 1:
            indices = (0 for _ in range(4096))
        else:
            if packed is None or packed.kind != 12 or len(packed.data) != ((4096 + per - 1) // per) * 8:
                raise ValueError('invalid packed palette data')
            longs = [word for word, in struct.iter_unpack('>Q', packed.data)]
            indices = ((longs[i // per] >> ((i % per) * width)) & ((1 << width) - 1) for i in range(4096))
        for i, idx in enumerate(indices):
            if idx >= len(palette):
                raise ValueError('palette index out of bounds')
            if idx in spawner_indices or i in wanted:
                pos = cx * 16 + (i & 15), sy * 16 + (i >> 8), cz * 16 + ((i >> 4) & 15)
                cells[pos] = palette[idx]
    return cells


def actual_slots(be):
    data = fields(be)
    slots = {}
    if b'SpawnData' in data:
        slots['SpawnData'] = data[b'SpawnData']
    if b'SpawnPotentials' in data:
        for i, entry in enumerate(members(data[b'SpawnPotentials'], 10)):
            row = fields(entry)
            weight = value(row.get(b'weight'), 3)
            if weight is None or weight <= 0 or b'data' not in row:
                raise ValueError(f'SpawnPotentials[{i}] has no positive Int weight and data')
            slots[f'SpawnPotentials[{i}].data'] = row[b'data']
    return slots


def unchanged_prestate(pos, state, block_entities):
    """Hash NBT type/order/payload as read, including absolute coordinates and BE multiplicity."""
    tag = Tag(10, {
        b'position': Tag(11, struct.pack('>iii', *pos)),
        **({b'palette_entry': state} if state is not None else {}),
        b'block_entities': Tag(9, (10, block_entities)),
    })
    return digest(encode_nbt((b'', tag)))


def classify(pos, state, block_entities, expected, item_map):
    if state is None or palette_name(state) != PREVIEW:
        return 'state_missing_or_mismatched_keep', [], 'actual cell is not exactly minecraft:spawner'
    if len(block_entities) != 1 or value(fields(block_entities[0]).get(b'id'), 8) != 'minecraft:mob_spawner':
        return 'block_entity_missing_duplicate_or_mismatched_keep', [], 'requires exactly one matching typed block entity'
    be = block_entities[0]
    data = fields(be)
    if tuple(value(data.get(k), 3) for k in (b'x', b'y', b'z')) != pos:
        return 'block_entity_missing_duplicate_or_mismatched_keep', [], 'block-entity coordinates must be Int tags'
    disabled = all(value(data.get(k), 2) == 0 for k in (b'RequiredPlayerRange', b'MaxNearbyEntities'))
    try:
        slots = actual_slots(be)
    except ValueError as exc:
        return 'unresolved_keep', [], str(exc)
    if not expected:
        if not slots or all(tag.kind == 10 and (not tag.data or tag.data.keys() == {b'entity'} and
                           tag.data[b'entity'].kind == 10 and not tag.data[b'entity'].data) for tag in slots.values()):
            return 'no_explicit_payload_keep', [], 'empty NBT is not proof against default or script/physical use'
        return 'unverified_spawner_keep', [], 'no matching historical coordinate/slot provenance'
    if not disabled or 'SpawnData' not in slots or not slots.keys() - {'SpawnData'} or slots.keys() != expected.keys():
        return 'unresolved_keep', [], 'requires both Short zero flags and exact TSV coverage of primary and weighted slots'
    descriptors = []
    for slot, tag in slots.items():
        row = expected[slot]
        entity = fields(fields(tag).get(b'entity'))
        item = fields(fields(entity.get(b'equipment')).get(b'mainhand'))
        components = fields(item.get(b'components'))
        native = item_map.get(row['legacy_model'], {})
        item_id = value(item.get(b'id'), 8)
        model = value(components.get(b'minecraft:item_model'), 8)
        unbreakable = components.get(b'minecraft:unbreakable')
        if (value(entity.get(b'id'), 8) != ARMOR_STAND or value(entity.get(b'Invisible'), 1) != 1 or
                not isinstance(item_id, str) or not item_id.startswith('arcana:') or
                row['legacy_model'] == 'arcana:floo/hidden' or not isinstance(model, str) or
                model in ('arcana:floo/hidden', 'arcana:hub/item/hidden') or
                item_id != native.get('id') or model != native.get('model') or
                value(item.get(b'count'), 3) != 1 or value(components.get(b'minecraft:damage'), 3) != row['damage'] or
                unbreakable is None or unbreakable.kind != 10 or unbreakable.data):
            return 'unresolved_keep', [], f'{slot}: typed entity/item evidence differs from verified native preview'
        descriptors.append({'slot': slot, 'legacy_model': row['legacy_model'], 'damage': row['damage'],
                            'native_item': item_id, 'native_item_model': model,
                            'typed_spawn_payload_sha256': digest(root_bytes(tag))})
    if len({r['legacy_model'] for r in descriptors}) != 1 or len({r['typed_spawn_payload_sha256'] for r in descriptors}) != 1:
        return 'unresolved_keep', descriptors, 'preview payload varies between slots; no single validated visual profile'
    return 'verified_visual_keep', descriptors, 'non-empty armor-stand preview supplies the decoration model'


def walk_commands(tag, path=()):
    if tag.kind == 10:
        data = tag.data
        action = value(data.get(b'action'), 8)
        for key, child in data.items():
            here = path + (decode_mutf(key),)
            if child.kind == 8:
                text = child.value()
                if text.strip() and (key in COMMAND_KEYS or (action in ('run_command', 'suggest_command') and
                    key in (b'value', b'contents')) or ('"run_command"' in text or '"suggest_command"' in text)):
                    yield here, text
            elif child.kind in (9, 10):
                yield from walk_commands(child, here)
    elif tag.kind == 9 and tag.data[0] in (9, 10):
        for i, child in enumerate(tag.data[1]):
            yield from walk_commands(child, path + (i,))
    elif tag.kind == 9 and tag.data[0] == 8:
        for i, child in enumerate(tag.data[1]):
            text = child.value()
            if '"run_command"' in text or '"suggest_command"' in text:
                yield path + (i,), text


def command_refs(text, positions, local=None):
    # Broad literal/cuboid screen. Neither this nor proximity is a semantic command parser.
    scan = text.lstrip('/')
    hits = defaultdict(set)
    for point in POINTS.finditer(scan):
        pos = tuple(map(int, point.groups()))
        if pos in positions:
            hits[pos].add('literal_xyz')
    for box in BOXES.finditer(scan):
        op = box[1]
        first, last = tuple(map(int, box.groups()[1:4])), tuple(map(int, box.groups()[4:7]))
        lo, hi = tuple(map(min, first, last)), tuple(map(max, first, last))
        cuboids = [(lo, hi, f'{op}_absolute_cuboid')]
        if op == 'clone' and (dest := re.match(r'\s+' + TRIPLE + r'(?!\S)', scan[box.end():])):
            start = tuple(map(int, dest.groups()))
            cuboids.append((start, tuple(x + b - a for x, a, b in zip(start, lo, hi)), 'clone_absolute_destination'))
        for a, b, reason in cuboids:
            for pos in positions:
                if all(m <= x <= n for m, x, n in zip(a, pos, b)):
                    hits[pos].add(reason)
    if local is not None:
        for pos in positions:
            if sum((x-y)**2 for x, y in zip(pos, local)) <= 16**2:
                hits[pos].add('stored_command_within_16_blocks')
    return [{'xyz': pos, 'signals': sorted(hits[pos])} for pos in sorted(hits)]


def region_scan(world, expected):
    by_chunk = defaultdict(set)
    for pos in expected:
        by_chunk[pos[0] // 16, pos[2] // 16].add(pos)
    counts, all_cells, commands, files, errors = Counter(), {}, [], [], []
    dimensions = checked(world / 'dimensions', world)
    for namespace in sorted(dimensions.iterdir()):
        if not namespace.is_dir():
            continue
        checked(namespace, world)
        for dim in sorted(namespace.iterdir()):
            if not dim.is_dir():
                continue
            checked(dim, world)
            dimension = f'{namespace.name}:{dim.name}'
            for storage in ('region', 'entities'):
                folder = checked(dim / storage, world)
                if not folder.is_dir():
                    continue
                for path in sorted(folder.glob('*.mca')):
                    rel = path.relative_to(world).as_posix()
                    try:
                        r = Region(checked(path, world))
                        files.append({'path': rel, 'chunks': len(r.chunks), 'sha256': digest(r.data)})
                        errors += [{'path': rel, 'chunk': p, 'error': e} for p, e in r.errors]
                        counts[f'{dimension}/{storage}_files'] += 1
                    except (OSError, ValueError, struct.error) as exc:
                        errors.append({'path': rel, 'error': str(exc)})
                        continue
                    for chunk in r.chunks.values():
                        try:
                            if chunk.external:
                                cx, cz = chunk.position
                                external = checked(path.with_name(f'c.{cx}.{cz}.mcc'), world)
                                files.append({'path': external.relative_to(world).as_posix(), 'sha256': digest(external.read_bytes())})
                            raw = chunk.payload(path)
                            counts[f'{dimension}/{storage}_chunks'] += 1
                            terrain = dimension == HUB and storage == 'region'
                            bound = by_chunk.get(chunk.position, ()) if terrain else ()
                            has_spawner = terrain and (b'spawner' in raw or b'MobSpawner' in raw)
                            has_command = any(key in raw for key in COMMAND_BYTES)
                            if not (has_spawner or bound or has_command):
                                continue
                            _, root = Nbt(raw).root()
                            chunk_fields = fields(root)
                            if terrain and (has_spawner or bound):
                                if tuple(value(chunk_fields.get(k), 3) for k in (b'xPos', b'zPos')) != chunk.position:
                                    raise ValueError('root xPos/zPos do not match Anvil slot')
                                bes = defaultdict(list)
                                spawner_pos = set()
                                block_entity_list = chunk_fields.get(b'block_entities')
                                if chunk_fields.keys() & {b'Level', b'TileEntities'}:
                                    raise ValueError('unexpected legacy or ambiguous block-entity layout')
                                for tag in members(block_entity_list, 10) if block_entity_list is not None else ():
                                    data = fields(tag)
                                    # A mis-typed duplicate must not disappear from the uniqueness check.
                                    coord_tags = [data.get(k) for k in (b'x', b'y', b'z')]
                                    pos = tuple(t.value() if t and t.kind in (1, 2, 3, 4) else None for t in coord_tags)
                                    entity_id = value(data.get(b'id'), 8)
                                    if entity_id in SPAWNER_BE:
                                        if None in pos or not -(1 << 31) <= pos[1] < 1 << 31 or (pos[0] // 16, pos[2] // 16) != chunk.position:
                                            raise ValueError(f'malformed or mislocated spawner BE {pos}')
                                        spawner_pos.add(pos)
                                    if None not in pos:
                                        bes[pos].append(tag)
                                targets = spawner_pos | set(bound)
                                cells = spawner_cells(members(chunk_fields.get(b'sections'), 10), *chunk.position, targets)
                                for pos in set(cells) | targets:
                                    all_cells[pos] = (cells.get(pos), bes.get(pos, []), rel, chunk.position)
                            if has_command:
                                for nbt_path, text in walk_commands(root):
                                    origin = None
                                    if len(nbt_path) == 3 and nbt_path[0] == 'block_entities':
                                        block_entities = members(chunk_fields.get(b'block_entities'), 10)
                                        be = fields(block_entities[nbt_path[1]])
                                        xyz = tuple(value(be.get(k), 3) for k in (b'x', b'y', b'z'))
                                        if None not in xyz:
                                            origin = xyz
                                    commands.append({'path': rel, 'dimension': dimension, 'chunk': chunk.position,
                                                     'xyz': origin, 'nbt_path': nbt_path, 'command': text})
                        except (OSError, ValueError, IndexError, struct.error, zlib.error) as exc:
                            errors.append({'path': rel, 'chunk': chunk.position, 'error': str(exc)})
    if not counts[f'{HUB}/region_chunks']:
        raise ValueError('no readable hub terrain chunks')
    return all_cells, commands, counts, files, errors


def saved_nbt(path, world):
    raw = checked(path, world).read_bytes()
    return Nbt(gzip.decompress(raw) if raw.startswith(b'\x1f\x8b') else raw).root()[1]


def world_context(world, commands, positions, resources):
    hub_dir = world / 'dimensions/minecraft/witchcraft_and_wizardry'
    level = fields(fields(saved_nbt(world / 'level.dat', world)).get(b'Data'))
    packs = fields(level.get(b'DataPacks'))
    enabled = [tag.value() for tag in members(packs.get(b'Enabled'), 8)]
    contexts = {}
    if b'spawn' in level:
        contexts['level.dat#Data.spawn'] = typed(level[b'spawn'])
    for path in (world / 'data/minecraft/scheduled_events.dat', hub_dir / 'data/minecraft/scheduled_events.dat',
                 hub_dir / 'data/paper/persistent_data_container.dat', hub_dir / 'data/minecraft/world_border.dat'):
        if path.is_file():
            contexts[path.relative_to(world).as_posix()] = typed(saved_nbt(path, world))
    listing = {}
    for folder in (world / 'renwu', world / 'data', hub_dir / 'data', world / 'datapacks'):
        listing[folder.relative_to(world).as_posix()] = [checked(p, world).relative_to(world).as_posix()
            for p in sorted(checked(folder, world).rglob('*')) if p.is_file()]
    files = listing['datapacks']
    definitions = set()
    source_files = []
    local_inputs = [(world / p, p) for p in files if p.endswith(('.mcfunction', '.json', '.mcmeta'))]
    bundled_functions = [(p, 'arcana_source/' + p.relative_to(resources).as_posix())
                         for p in sorted((resources / 'data').glob('**/*.mcfunction'))]
    source_config = hub_dir / 'paper-world.yml'
    if source_config.is_file():
        local_inputs.append((checked(source_config, world), source_config.relative_to(world).as_posix()))
    stored_count = len(commands)
    stored_by_dimension = Counter(row['dimension'] for row in commands)
    for path, label in local_inputs + bundled_functions:
        raw = path.read_bytes()
        text = raw.decode('utf-8')
        source_files.append({'path': label, 'sha256': digest(raw)})
        if path == source_config:
            contexts[label] = text
        if path.suffix == '.mcfunction':
            match = re.search(r'/data/([^/]+)/functions?/(.+)\.mcfunction$', label)
            if match:
                definitions.add(f'{match[1]}:{match[2]}')
            for n, line in enumerate(text.splitlines(), 1):
                if line.strip() and not line.lstrip().startswith('#'):
                    commands.append({'path': label, 'line': n, 'command': line})
        elif path.suffix == '.json':
            # Advancement rewards can link functions without a command string.
            for name in re.findall(r'"function"\s*:\s*"([a-z0-9_.-]+:[a-z0-9_./-]+)"', text):
                commands.append({'path': label, 'field': 'function', 'command': f'function {name}'})
    refs, unresolved, counts = defaultdict(list), Counter(), Counter()
    family = Counter()
    for i, row in enumerate(commands, 1):
        row['id'] = i
        text = row['command']
        flags = []
        if SPAWNER_TEXT.search(text):
            flags.append('explicit_spawner_or_spawn_nbt_token')
        if PATCH_TEXT.search(text.lstrip('/')):
            flags.append('block_access_or_mutation_command_token')
        if row.get('dimension') == HUB:
            local = row.get('xyz')
        else:
            local = None
        matches = command_refs(text, positions, local)
        if matches:
            row['coordinate_signals'] = matches
            for match in matches:
                refs[match['xyz']].append({'command_id': i, 'signals': match['signals']})
        for fn in FN_REF.findall(text):
            family[fn.lstrip('#').split(':')[0]] += 1
            if fn not in definitions:
                unresolved[fn] += 1
        if flags:
            row['flags'] = flags
            counts.update(flags)
    return {'enabled_datapacks': enabled, 'files': listing, 'inspected_script_files': source_files,
            'typed_saved_data_and_world_metadata': contexts, 'stored_nonempty_command_count': stored_count,
            'stored_commands_by_dimension': stored_by_dimension, 'stored_and_function_command_count': len(commands),
            'command_signal_counts': counts, 'coordinate_signal_counts': Counter(
                signal for entries in refs.values() for entry in entries for signal in entry['signals']),
            'positions_with_command_signals': len(refs), 'defined_functions': sorted(definitions),
            'referenced_function_namespaces': family, 'unresolved_function_references': unresolved,
            'screen_limits': ['Only the specified save and Arcana source function resources; no live/plugin/legacy archives.',
                              'Stored NBT Command/command fields and literal click commands; no dynamic execution or function expansion.',
                              'Coordinate signals are lexical (absolute triples and fill/clone/blocks boxes) or proximity, not proof of dependency or independence.',
                              'Unavailable function packs, dynamic selectors/positions, and missing region metadata are not evidence of no use.'],
            'commands': commands}, refs


def visual_assets(descriptor, resources, catalog):
    block = descriptor['native_item']
    model = descriptor['native_item_model']

    def load(asset, kind):
        if not isinstance(asset, str) or not RESOURCE.fullmatch(asset):
            return None
        namespace, name = asset.split(':')
        if namespace in ('.', '..') or any(part in ('', '.', '..') for part in name.split('/')):
            return None
        path = checked(resources / 'assets' / namespace / kind / (name + '.json'), resources)
        if not path.is_file():
            return None
        raw = path.read_bytes()
        return {'source': path.relative_to(resources).as_posix(), 'sha256': digest(raw), 'json': json.loads(raw)}

    item_asset = load(model, 'items')
    baked = None
    if item_asset:
        model_id = item_asset['json'].get('model', {}).get('model')
        if model_id:
            baked = load(model_id, 'models')
            if baked:
                baked['display_transforms'] = baked.pop('json').get('display', {})
    return {'status': 'candidate_assets_only_not_equivalence', 'item_definition': item_asset,
            'item_geometry': baked, 'candidate_block': block, 'candidate_blockstate': load(block, 'blockstates'),
            'candidate_catalog_row': catalog.get(block),
            'required_proof': ['Resolve the exact oriented baked world model and hand-to-block scale, pose, origin and footprint.',
                               'Prove silhouette, facing, occlusion, collision, support, script/region behavior and unchanged nearby entities.',
                               'Only then consider exact typed block and BE replacement on a fresh offline stage with readback.']}


def audit(world, evidence, resources=RESOURCES):
    raw = evidence.read_bytes()
    expected = evidence_rows(raw)
    mapping = (resources / 'arcana/hub-decoration-map.json').read_bytes()
    item_map = json.loads(mapping)['items']
    catalog_path = resources / 'data/arcana/native_catalog/decorations.tsv'
    catalog = {}
    if catalog_path.is_file():
        for line in catalog_path.read_text(encoding='utf-8').splitlines():
            if line and not line.startswith('#'):
                columns = line.split('\t')
                catalog['arcana:' + columns[0]] = columns[1:]
    cells, commands, counts, files, errors = region_scan(world, expected)
    positions = set(cells) | expected.keys()
    context, refs = world_context(world, commands, positions, resources)
    profiles, inventory, category, families = {}, [], Counter(), Counter()
    matched_slots = 0
    for pos in sorted(positions):
        state, bes, file, chunk = cells.get(pos, (None, [], None, None))
        rows = expected.get(pos, {})
        result, descriptors, reason = classify(pos, state, bes, rows, item_map)
        profile_id = None
        if result == 'verified_visual_keep':
            matched_slots += len(descriptors)
            category[result] += 1
            family = descriptors[0]['legacy_model'].split('/')[2] if descriptors[0]['legacy_model'].count('/') >= 2 else 'other'
            families[family] += 1
            template = Tag(10, {k: v for k, v in fields(bes[0]).items() if k not in (b'x', b'y', b'z')})
            profile_id = digest(root_bytes(template))
            if profile_id not in profiles:
                profiles[profile_id] = {'count': 0, 'family': family, 'example_xyz': pos, 'slots': descriptors,
                    'typed_block_entity_without_xyz': typed(template), 'next_real_block_profile': visual_assets(descriptors[0], resources, catalog)}
            profiles[profile_id]['count'] += 1
        else:
            category[result] += 1
        row = {'xyz': pos, 'chunk': chunk, 'region': file, 'block_state': palette_name(state) if state else None,
               'typed_palette_entry': typed(state) if state else None, 'block_entity_count': len(bes),
               'block_entity_ids': [value(fields(be).get(b'id'), 8) for be in bes], 'profile': profile_id,
               'expected_slots': rows, 'classification': result, 'reason': reason, 'disposition': 'retain',
               'prestate_sha256': unchanged_prestate(pos, state, bes), 'command_signals': refs[pos]}
        if profile_id is None:
            row['typed_block_entities'] = [typed(be) for be in bes]
        inventory.append(row)
    return {'schema': 'arcana-hub-unused-spawners-audit-v1', 'mode': 'read_only', 'world': str(world),
            'hub_dimension': HUB, 'hub_inventory_complete': not errors, 'world_writes': 0, 'apply_supported': False,
            'inputs': {'evidence': str(evidence), 'evidence_sha256': digest(raw), 'native_item_map_sha256': digest(mapping)},
            'counts': {'evidence_coordinates': len(expected), 'evidence_slots': sum(map(len, expected.values())),
                       'verified_slots': matched_slots, 'occupied_spawner_cells': sum(row['block_state'] is not None and
                           row['block_state'].partition('[')[0] == PREVIEW for row in inventory),
                       'spawner_block_entities': sum(sum(entity_id in SPAWNER_BE for entity_id in row['block_entity_ids']) for row in inventory),
                       'classifications': category, 'decorative_families': families, 'exact_visual_profiles': len(profiles),
                       'proven_redundant': 0, 'approved_replacements': 0},
            'decision': 'No deletion: a preview, an unknown, disabled settings or missing payload never establish redundancy. No tested real-block equivalent is authorized by this audit.',
            'prestate_definition': 'SHA-256 of empty-name NBT compound: IntArray position, raw typed palette entry when present, ordered list of all typed block entities at that cell.',
            'region_counts': counts, 'region_input_manifest': files, 'scan_errors': errors,
            'known_uses_and_commands': context, 'replacement_profiles': profiles, 'inventory': inventory}


def scoped_world(path):
    world = path.resolve()
    if world != BASELINE or path.is_symlink():
        raise ValueError(f'only the nominated offline 1.6 snapshot is allowed: {BASELINE}')
    marker = json.loads(checked(world / '.arcana-paper-copy.json', world).read_text(encoding='utf-8'))
    if marker.get('purpose') != 'arcana-paper-to-fabric-copy':
        raise ValueError('offline copy marker mismatch')
    return world


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--world', type=Path, default=BASELINE)
    parser.add_argument('--evidence', type=Path, default=EVIDENCE)
    parser.add_argument('--report', type=Path, required=True, help='new JSON path inside the Arcana Fabric build directory')
    args = parser.parse_args()
    try:
        world = scoped_world(args.world)
        evidence = args.evidence.resolve()
        if evidence != EVIDENCE:
            raise ValueError(f'only the nominated historical TSV is allowed: {EVIDENCE}')
        output = args.report.resolve()
        if args.report.is_symlink() or output.suffix.lower() != '.json' or not output.is_relative_to(PROJECT / 'build'):
            raise ValueError('report must be a new .json under the project build directory')
        if output.exists() or not output.parent.is_dir():
            raise ValueError('report path already exists or its parent directory is missing')
        result = audit(world, evidence)
        with output.open('x', encoding='utf-8', newline='\n') as stream:
            json.dump(result, stream, ensure_ascii=True, indent=2, allow_nan=False)
            stream.write('\n')
        print(json.dumps(result['counts'], sort_keys=True))
        print(f'{len(result["scan_errors"])} scan errors; report: {output}')
        return 0 if result['hub_inventory_complete'] else 2
    except (OSError, ValueError, KeyError) as exc:
        parser.exit(2, f'audit refused: {exc}\n')


if __name__ == '__main__':
    raise SystemExit(main())
