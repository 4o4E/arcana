"""Inventory and migrate positively identified Paper hub decoration, offline."""

import argparse
import json
import math
import os
import re
import struct
import sys
import tempfile
import uuid
import zlib
from collections import Counter, defaultdict
from contextlib import contextmanager, nullcontext
from pathlib import Path

# Isolated mode intentionally excludes CWD and the script directory. Add only
# the resolved, trusted tools directory so `python -IB <this script>` works.
if __name__ == '__main__' and sys.flags.isolated:
    sys.path.insert(0, str(Path(__file__).resolve().parent))

from migration_codec import Nbt, Region, compound, crc, decode_mutf, encode_nbt, number, string

PROJECT = Path(__file__).resolve().parents[1]
PAPER = PROJECT.parent / 'paper/world'
TARGET = PROJECT.parent / 'fabric-server/world'
LEGACY = PROJECT.parent / 'arcana'
DEFAULT_MAP = PROJECT / 'src/main/resources/arcana/hub-decoration-map.json'
MARKER = '.arcana-paper-copy.json'
FLOO = 'arcana:floo/'
HIDDEN = FLOO + 'hidden'
ITEM_DISPLAY = 'arcana:placed_item_decoration'
BLOCK_DISPLAY = 'arcana:placed_block_decoration'
INTERACTION = 'arcana:decoration_interaction'
NPC = {'minecraft:' + name for name in ('villager', 'zombie_villager', 'zombified_piglin', 'drowned',
    'zombie', 'skeleton', 'wither_skeleton', 'husk', 'piglin', 'wandering_trader')}
NPC_TAGS = {'npc', 'fpActor', 'fpEngine', 'invisibleNPC', 'useVillagerScaleOnHead', 'useZombieScaleOnHead'}
STAND = 'minecraft:armor_stand'
FRAMES = {'minecraft:item_frame', 'minecraft:glow_item_frame'}
EQUIPMENT = {b'head': 'HEAD', b'mainhand': 'HAND', b'offhand': 'OFF_HAND'}
HUB = 'dimensions/minecraft/witchcraft_and_wizardry'
RESOURCE = re.compile(r'[a-z0-9_.-]+:[a-z0-9_./-]+\Z')
SLOT = re.compile(r'SpawnPotentials\[(\d+)\]\.data\Z')


def obj(tag):
    return tag.data if tag is not None and tag.kind == 10 else {}


def value(tag, default=None):
    return default if tag is None else tag.value()


def get(data, key, default=None):
    return value(data.get(key), default)


def sub(data, key):
    return obj(data.get(key))


def elements(tag):
    return tag.data[1] if tag is not None and tag.kind == 9 else ()


def unpack_values(tag):
    return tuple(item.value() for item in elements(tag))


def proper_model(raw):
    return HIDDEN if raw == '-' else FLOO + raw


def identity(entity):
    tag = entity.get(b'UUID')
    return str(uuid.UUID(bytes=tag.data)) if tag and tag.kind == 11 and len(tag.data) == 16 else None


def canonical_state(name, properties):
    if not isinstance(name, str) or not RESOURCE.fullmatch(name):
        raise ValueError('missing or invalid block_state identifier')
    if any(not isinstance(k, str) or not isinstance(v, str) or not k or not v or
           re.search(r'[,=\[\]]', k + v) for k, v in properties.items()):
        raise ValueError('invalid block_state properties')
    return name + ('[' + ','.join(f'{k}={v}' for k, v in sorted(properties.items())) + ']' if properties else '')


def state_key(tag):
    if tag is not None and tag.kind == 8:
        state = tag.value()
        name, sep, properties = state.partition('[')
        if not sep:
            return canonical_state(name, {})
        if not properties.endswith(']'):
            raise ValueError('unterminated block_state properties')
        pairs = [row.split('=', 1) for row in properties[:-1].split(',')]
        fields = dict(pairs)
        if len(fields) != len(pairs):
            raise ValueError('duplicate block_state property')
        return canonical_state(name, fields)
    data = obj(tag)
    properties = sub(data, b'Properties') or sub(data, b'properties')
    return canonical_state(get(data, b'Name') or get(data, b'name') or get(data, b'id'),
                           {decode_mutf(k): v.value() for k, v in properties.items()})


def split_state(key):
    name, _, properties = key.partition('[')
    return name, dict(pair.split('=', 1) for pair in properties[:-1].split(',')) if properties else {}


def block_lookup_keys(saved, original):
    """Build aliases only from matching Paper provenance and render-neutral false waterlogging."""
    name, props = split_state(saved)
    old_name, old_props = split_state(original or saved)
    effective = old_props if name == old_name and props.items() <= old_props.items() else props
    keys = [canonical_state(name, effective)]
    if effective.get('waterlogged') == 'false':
        keys.append(canonical_state(name, {k: v for k, v in effective.items() if k != 'waterlogged'}))
    # Actual serialized state is the trusted fallback; conflicting historical provenance never wins.
    keys.append(saved)
    return tuple(dict.fromkeys(keys))


def stack_model(stack):
    return get(sub(stack, b'components'), b'minecraft:item_model')


def floo(model):
    return isinstance(model, str) and model.startswith(FLOO)


def profile_signature(category, slot, stack):
    components = sub(stack, b'components')
    custom = elements(sub(components, b'minecraft:custom_model_data').get(b'floats'))
    custom_id = int(value(custom[0])) if custom else 0
    return (category, slot, get(stack, b'id'), get(components, b'minecraft:damage', 0),
            custom_id, int(b'minecraft:unbreakable' in components))


def rows(path, size):
    for index, line in enumerate(path.read_text(encoding='utf-8').splitlines(), 1):
        fields = line.split('\t')
        if len(fields) != size:
            raise ValueError(f'{path}:{index}: expected {size} tab-separated fields')
        yield fields


class Evidence:
    def __init__(self, legacy):
        source = legacy / 'src/main/resources'
        self.catalog = {}
        self.profiles = defaultdict(set)
        self.spawners = {}
        for uid, slot, model, material in rows(source / 'hub-decor-items.tsv', 4):
            key = str(uuid.UUID(uid)), slot
            if key in self.catalog:
                raise ValueError(f'duplicate item catalog key {key}')
            self.catalog[key] = proper_model(model), material
        self.sources = {uid for uid, _ in self.catalog}
        for carrier, slot, material, damage, custom, unbreakable, model in rows(source / 'hub-decor-profiles.tsv', 7):
            self.profiles[carrier, slot, material, int(damage), int(custom), int(unbreakable)].add(proper_model(model))
        for x, y, z, variant, damage, model, current in rows(legacy / 'build/hub-decor-spawners-verified.tsv', 7):
            key = (int(x), int(y), int(z)), variant
            if key in self.spawners or current != proper_model(model) or (variant != 'SpawnData' and not SLOT.fullmatch(variant)):
                raise ValueError(f'invalid verified spawner row {key}')
            self.spawners[key] = int(damage), current


class Migration:
    def __init__(self, evidence, mapping=None):
        self.evidence, self.mapping = evidence, mapping
        self.native_items = {(row['id'], row['model']) for row in mapping['items'].values()} if mapping else set()
        self.native_blocks = {canonical_state(row['name'], row['properties']) for row in mapping['blocks'].values()} if mapping else set()
        self.items, self.blocks, self.counts, self.compressions = Counter(), Counter(), Counter(), Counter()
        self.item_roles = defaultdict(Counter)
        self.block_roles = defaultdict(Counter)
        self.errors, self.residual, self.regions = [], [], []
        self.interactions = Counter()
        self.block_aliases = Counter()
        self.samples = {}
        self.verified = set()
        self.catalog_seen = set()
        self.location = {}
        self.hub = False
        self.handled = set()

    def error(self, message, **extra):
        self.errors.append({**self.location, **extra, 'message': message})

    def keep(self, reason, **extra):
        self.counts['residual:' + reason] += 1
        self.residual.append({**self.location, **extra, 'reason': reason})

    def bucket(self, role, status):
        self.counts[f'{role}:{status}'] += 1

    def sample(self, bucket, **evidence):
        pos = self.location.get('pos')
        if not self.hub or not pos or len(pos) != 3 or not all(isinstance(v, (int, float)) and math.isfinite(v) for v in pos):
            return
        score = sum((a - b) ** 2 for a, b in zip(pos, (758, 67, 348)))
        if bucket not in self.samples or score < self.samples[bucket]['distance_squared_from_spawn']:
            self.samples[bucket] = {**self.location, **evidence, 'distance_squared_from_spawn': score}

    def observe_item(self, role, model):
        self.items[model] += 1
        self.item_roles[role][model] += 1
        self.sample(role, model=model)
        self.sample(role + ':' + model, model=model)

    def migrate_stack(self, stack, model, role, fixed_count=False, require_native_model=True):
        self.handled.add(id(stack))
        self.bucket(role, 'candidate')
        self.observe_item(role, model)
        if self.mapping is None:
            self.bucket(role, 'inventoried')
            return False
        target = self.mapping['items'].get(model)
        if target is None:
            self.bucket(role, 'unresolved')
            self.error('missing native item mapping', role=role, model=model)
            return False
        item_id, new_model = target['id'], target['model']
        if require_native_model and get(stack, b'id') == item_id and stack_model(stack) == new_model and (
                not fixed_count or get(stack, b'count') == 1):
            self.bucket(role, 'already_native')
            return False
        stack[b'id'] = string(item_id)
        if fixed_count:
            stack[b'count'] = number(1)
        if b'components' not in stack:
            stack[b'components'] = compound()
        if stack[b'components'].kind != 10:
            raise ValueError('item stack components are not a compound')
        sub(stack, b'components')[b'minecraft:item_model'] = string(new_model)
        self.bucket(role, 'converted')
        return True

    def is_native_stack(self, stack):
        item_id, model = get(stack, b'id'), stack_model(stack)
        return (isinstance(item_id, str) and (item_id.startswith('arcana:decor/') or item_id == 'arcana:hub_decoration_carrier')
                and isinstance(model, str) and (floo(model) or model.startswith('arcana:hub/item/')))

    def display(self, entity, kind, tags, persistent):
        item = kind in ('minecraft:item_display', ITEM_DISPLAY)
        role = 'item_display' if item else 'block_display'
        if kind in (ITEM_DISPLAY, BLOCK_DISPLAY):
            self.bucket(role, 'preexisting_native')
            if item:
                stack = sub(entity, b'item')
                self.handled.add(id(stack))
                if not self.is_native_stack(stack) or get(stack, b'count') != 1 or (
                        self.mapping is not None and (get(stack, b'id'), stack_model(stack)) not in self.native_items):
                    self.error('native display has invalid or unmapped item stack')
            else:
                native_state = state_key(entity.get(b'block_state'))
                if not native_state.startswith('arcana:hub_state/') or (self.mapping is not None and native_state not in self.native_blocks):
                    self.error('native display has invalid or unmapped block state')
            return False
        if item:
            stack = sub(entity, b'item')
            model = stack_model(stack)
            marked = 'arcana_floo_item' in tags or b'arcana:floo_decor_source' in persistent
            if not (marked or floo(model)):
                return False
            if not floo(model):
                self.bucket(role, 'candidate')
                self.bucket(role, 'unresolved')
                self.error('marked ItemDisplay without legacy model', item_model=model)
                return False
            source = get(persistent, b'arcana:floo_decor_source')
            if source is not None:
                self.counts['source_display:catalog' if source in self.evidence.sources else 'source_display:other'] += 1
            changed = self.migrate_stack(stack, model, role, fixed_count=True, require_native_model=False)
            if changed:
                entity[b'id'] = string(ITEM_DISPLAY)
            return changed
        marked = tags.intersection({'arcana_hub_display', 'arcana_floo_block'}) or b'arcana:hub_furniture_original' in persistent
        if not marked:
            return False
        self.bucket(role, 'candidate')
        try:
            key = state_key(entity.get(b'block_state'))
            original = persistent.get(b'arcana:hub_furniture_original')
            original_key = state_key(original) if original is not None else None
            keys = block_lookup_keys(key, original_key)
            if original_key is not None and original_key != key:
                self.keep('blockdisplay-omitted-default-properties' if keys[0] == original_key else 'blockdisplay-original-differs',
                          state=key, original=original_key)
        except ValueError as error:
            self.bucket(role, 'unresolved')
            self.error(f'marked BlockDisplay: {error}')
            return False
        self.blocks[key] += 1
        view = unpack_values(entity.get(b'Pos'))
        grid = len(view) == 3 and all(math.isfinite(x) and x == int(x) for x in view)
        self.block_roles['on_grid' if grid else 'off_grid'][key] += 1
        # The runtime proxy is noCollision/noOcclusion but still selects like a
        # full cube. It cannot replace air without changing click/ray semantics;
        # table supports additionally have intentional invisible collision.
        self.bucket(role, 'grid_merge_ineligible' if grid else 'off_grid_fallback')
        transform = {decode_mutf(k): unpack_values(v) for k, v in sub(entity, b'transformation').items() if v.kind == 9}
        sample = {'state': key, 'original_state': original_key, 'rotation': unpack_values(entity.get(b'Rotation')),
                  'display_width': get(entity, b'width'), 'display_height': get(entity, b'height'), 'transformation': transform}
        self.sample(role, **sample)
        self.sample(role + ':' + key.split('[')[0], **sample)
        if self.mapping is None:
            self.bucket(role, 'inventoried')
            return False
        lookup = next((alias for alias in keys if alias in self.mapping['blocks']), None)
        if lookup is None:
            self.bucket(role, 'unresolved')
            self.error('missing native block state mapping', state=key, lookup_keys=keys)
            return False
        target = self.mapping['blocks'][lookup]
        if lookup != key:
            self.block_aliases[f'{key} -> {lookup}'] += 1
        saved = obj(entity.get(b'block_state')).copy()
        for old in (b'Name', b'name', b'id', b'Properties', b'properties'):
            saved.pop(old, None)
        # Target is the same Minecraft data version as the Paper world; the modern
        # BlockState codec writes {id,properties}, not the old {Name,Properties}.
        saved[b'id'] = string(target['name'])
        if target['properties']:
            saved[b'properties'] = compound({k.encode(): string(v) for k, v in target['properties'].items()})
        entity[b'block_state'] = compound(saved)
        entity[b'id'] = string(BLOCK_DISPLAY)
        self.bucket(role, 'converted')
        return True

    def interaction(self, entity, kind, tags, persistent):
        role = 'interaction'
        if kind == INTERACTION:
            self.bucket(role, 'preexisting_native')
            if get(entity, b'arcana_furniture_kind') not in ('table', 'seat'):
                self.error('invalid native Interaction kind')
            return False
        has_tag = 'arcana_hub_furniture' in tags
        trigger = get(persistent, b'arcana:hub_furniture')
        if not has_tag and trigger is None:
            return False
        self.bucket(role, 'candidate')
        if not has_tag or trigger not in ('TABLE', 'SEAT'):
            self.bucket(role, 'retained')
            self.keep('ambiguous-furniture-interaction', kind=trigger, tags=sorted(tags))
            return False
        facing = get(persistent, b'arcana:hub_furniture_facing')
        yaw = persistent.get(b'arcana:hub_furniture_seat_yaw')
        variant = f'{trigger}:{"integrated" if yaw is not None else facing or "default"}'
        self.interactions[variant] += 1
        evidence = {'kind': trigger, 'facing': facing, 'legacy_seat_yaw': value(yaw), 'width': get(entity, b'width'),
                    'height': get(entity, b'height'), 'response': get(entity, b'response')}
        self.sample('interaction:' + variant, **evidence)
        self.sample('interaction:' + trigger, **evidence)
        if yaw is not None and (yaw.kind != 5 or not math.isfinite(yaw.value())):
            self.bucket(role, 'unresolved')
            self.error('invalid legacy seat yaw')
            return False
        if self.mapping is None:
            self.bucket(role, 'inventoried')
            return False
        entity[b'id'] = string(INTERACTION)
        entity[b'arcana_furniture_kind'] = string(trigger.lower())
        if trigger == 'SEAT':
            entity[b'arcana_seat_yaw'] = yaw or number({'NORTH': 0, 'EAST': 90, 'WEST': -90}.get(facing, 180), 5)
            entity[b'arcana_seat_integrated'] = number(int(yaw is not None), 1)
        self.bucket(role, 'converted')
        return True

    def equipment(self, entity, kind, uid, tags):
        if kind not in FRAMES | NPC | {STAND}:
            return False
        slots = []
        if kind in FRAMES:
            slots.append(('FRAME', sub(entity, b'Item')))
        else:
            slots.extend((EQUIPMENT[key], obj(tag)) for key, tag in sub(entity, b'equipment').items() if key in EQUIPMENT)
            for key, i, slot in ((b'ArmorItems', 3, 'HEAD'), (b'HandItems', 0, 'HAND'), (b'HandItems', 1, 'OFF_HAND')):
                values = elements(entity.get(key))
                if len(values) > i:
                    slots.append((slot, obj(values[i])))
        changed = False
        for slot, stack in slots:
            material = get(stack, b'id')
            if not material or material == 'minecraft:air':
                continue
            self.handled.add(id(stack))
            existing = stack_model(stack)
            role = ('frame_equipment' if kind in FRAMES else 'stand_equipment' if kind == STAND else 'npc_equipment')
            if self.is_native_stack(stack):
                if self.mapping is not None and (material, existing) not in self.native_items:
                    self.error('native equipment has unmapped item stack', slot=slot, material=material, model=existing)
                hidden = self.mapping['items'].get(HIDDEN) if self.mapping is not None else None
                role += '_hidden' if existing in (HIDDEN, 'arcana:hub/item/hidden', hidden and hidden['model']) else ''
                self.bucket(role, 'preexisting_native')
                continue
            catalog = self.evidence.catalog.get((uid, slot)) if self.hub else None
            if catalog:
                self.catalog_seen.add((uid, slot))
            expected = None
            if not existing or floo(existing):
                if catalog and material == catalog[1]:
                    expected = catalog[0]
                if self.hub and kind not in FRAMES:
                    legacy_stand = kind == STAND and get(entity, b'Invisible') and any(get(entity, flag) for flag in
                        (b'Small', b'Marker', b'Invulnerable'))
                    legacy_actor = get(entity, b'Paper.SpawnReason') in ('DEFAULT', 'COMMAND') and (
                        legacy_stand or (kind != STAND and NPC_TAGS.intersection(tags)))
                    if (legacy_actor or catalog) and (slot in EQUIPMENT.values()):
                        profile = self.evidence.profiles.get(profile_signature('STAND' if kind == STAND else 'NPC', slot, stack))
                        if profile and len(profile) == 1:
                            expected = next(iter(profile))
                        elif profile and existing not in profile and expected not in profile:
                            self.keep('ambiguous-equipment-profile', slot=slot, models=sorted(profile), material=material)
            if floo(existing) and expected and existing != expected:
                self.keep('equipment-model-differs-from-legacy-profile', slot=slot, model=existing, expected=expected)
            if existing and not floo(existing):
                if catalog:
                    self.keep('catalog-equipment-has-other-model', slot=slot, model=existing)
                self.bucket('equipment', 'protected_non_decoration')
                continue
            model = existing if floo(existing) else expected
            if model is None:
                if catalog:
                    self.keep('catalog-equipment-material-differs', slot=slot, material=material, expected=catalog[1])
                self.bucket('equipment', 'protected_non_decoration')
                continue
            role += '_hidden' if model == HIDDEN else ''
            changed = self.migrate_stack(stack, model, role) or changed
        return changed

    def entity(self, tag):
        entity = obj(tag)
        kind, uid = get(entity, b'id'), identity(entity)
        at = self.location
        self.location = {**at, 'entity': kind, 'uuid': uid, 'pos': unpack_values(entity.get(b'Pos'))}
        try:
            self.counts['entities_examined'] += 1
            persistent = sub(entity, b'PublicBukkitValues') | sub(entity, b'BukkitValues')
            tags = set(unpack_values(entity.get(b'Tags')))
            changed = False
            if kind in ('minecraft:item_display', 'minecraft:block_display', ITEM_DISPLAY, BLOCK_DISPLAY):
                changed = self.display(entity, kind, tags, persistent)
            elif kind in ('minecraft:interaction', INTERACTION):
                changed = self.interaction(entity, kind, tags, persistent)
            else:
                changed = self.equipment(entity, kind, uid, tags)
                decoration_markers = {t for t in tags if isinstance(t, str) and t.startswith(('arcana_floo', 'arcana_hub'))}
                decoration_pdc = {k.decode('ascii') for k in persistent if k.startswith((b'arcana:floo', b'arcana:hub_'))}
                if decoration_markers or decoration_pdc:
                    self.keep('unclassified-entity-decoration-marker', tags=sorted(decoration_markers), pdc=sorted(decoration_pdc))
            for passenger in elements(entity.get(b'Passengers')):
                changed = self.entity(passenger) or changed
            return changed
        finally:
            self.location = at

    def spawner(self, data):
        position = tuple(get(data, key) for key in (b'x', b'y', b'z'))
        variants = [('SpawnData', sub(data, b'SpawnData'))]
        variants.extend((f'SpawnPotentials[{i}].data', sub(obj(row), b'data'))
                        for i, row in enumerate(elements(data.get(b'SpawnPotentials'))))
        preview = get(data, b'RequiredPlayerRange') == 0 and get(data, b'MaxNearbyEntities') == 0
        changed = False
        for variant, spawn in variants:
            verified_key = position, variant
            verified = self.evidence.spawners.get(verified_key) if self.hub else None
            stack = sub(sub(sub(spawn, b'entity'), b'equipment'), b'mainhand')
            model = stack_model(stack)
            native = self.is_native_stack(stack)
            if not (verified or floo(model) or native):
                continue
            at = self.location
            self.location = {**at, 'block_entity': 'minecraft:mob_spawner', 'pos': position, 'variant': variant}
            self.handled.add(id(stack))
            try:
                if verified:
                    self.verified.add(verified_key)
                components = sub(stack, b'components')
                found = get(stack, b'id'), get(components, b'minecraft:damage'), b'minecraft:unbreakable' in components
                if native and verified and preview:
                    expected = self.mapping['items'].get(verified[1]) if self.mapping is not None else None
                    if (self.mapping is not None and
                        (expected is None or (found[0], model) != (expected['id'], expected['model']))) or (
                            found[1:] != (verified[0], True) or get(stack, b'count') != 1):
                        self.error('native spawner preview differs from verified slot evidence', model=model, verified=verified,
                                   stack_profile=found, count=get(stack, b'count'))
                    self.bucket('spawner_preview', 'preexisting_native')
                    continue
                if not verified or not preview or found != ('minecraft:diamond_sword', verified[0], True) or model not in (None, verified[1]):
                    self.bucket('spawner_preview', 'candidate')
                    self.bucket('spawner_preview', 'unresolved')
                    self.error('spawner preview evidence mismatch', model=model, verified=verified, stack_profile=found,
                               preview_flags=preview)
                    continue
                changed = self.migrate_stack(stack, verified[1], 'spawner_preview', fixed_count=True) or changed
            finally:
                self.location = at
        return changed

    def residual_stacks(self, tag, path=()):
        if tag.kind == 10:
            data = tag.data
            model = stack_model(data)
            if floo(model) and id(data) not in self.handled and not self.is_native_stack(data):
                self.keep('unclassified-floo-stack', nbt_path=path, model=model, material=get(data, b'id'))
            if id(data) not in self.handled and data.get(b'minecraft:item_model') is not None and (
                    len(path) < 2 or path[-1] != 'components'):
                model = get(data, b'minecraft:item_model')
                if floo(model):
                    self.keep('unclassified-floo-component', nbt_path=path, model=model)
            for key, child in data.items():
                if child.kind in (9, 10):
                    self.residual_stacks(child, path + (decode_mutf(key),))
        elif tag.kind == 9 and tag.data[0] in (9, 10):
            for index, child in enumerate(tag.data[1]):
                self.residual_stacks(child, path + (index,))

    def chunk(self, raw, storage):
        self.handled.clear()
        if storage not in ('entities', 'region'):
            return None
        if storage == 'region' and not any(token in raw for token in (
            b'minecraft:mob_spawner', b'minecraft:spawner', b'arcana:floo', b'arcana_floo', b'arcana_hub', b'arcana:hub_'
        )):
            return None
        root = Nbt(raw).root()
        data = obj(root[1])
        legacy = sub(data, b'Level') or data
        changed = False
        for entity in elements(legacy.get(b'Entities')):
            changed = self.entity(entity) or changed
        if storage == 'region':
            for block in elements(legacy.get(b'block_entities') or legacy.get(b'TileEntities')):
                block_data = obj(block)
                if get(block_data, b'id') in ('minecraft:mob_spawner', 'minecraft:spawner'):
                    self.counts['spawner_blocks_examined'] += 1
                    changed = self.spawner(block_data) or changed
        if b'arcana:floo/' in raw:
            self.residual_stacks(root[1])
        if not changed:
            return None
        result = encode_nbt(root)
        if result == raw:
            raise ValueError('candidate mutation did not change NBT')
        return result

    def report(self, world):
        missing = self.evidence.spawners.keys() - self.verified
        if missing:
            self.location = {}
            self.error('verified spawner slots absent from saved hub', total=len(missing), positions=sorted(missing))
        for count_key, count in tuple(self.counts.items()):
            if not count_key.endswith(':candidate'):
                continue
            role = count_key.partition(':')[0]
            accounted = sum(self.counts[f'{role}:{status}'] for status in (
                'inventoried', 'already_native', 'converted', 'retained', 'unresolved'))
            if count != accounted:
                self.error('migration accounting does not close', role=role, candidates=count, accounted=accounted)
        return {'world': str(world), 'items': dict(self.items), 'blocks': dict(self.blocks),
                'counts': dict(self.counts), 'compressions': dict(self.compressions),
                'item_roles': {role: dict(counter) for role, counter in self.item_roles.items()},
                'block_roles': {role: dict(counter) for role, counter in self.block_roles.items()},
                'block_lookup_aliases': dict(self.block_aliases), 'representatives_near_spawn': self.samples,
                'grid_merge_decision': 'Native proxies have a selectable outline and would change ray interaction relative to air; preserve display and support block for all placements.',
                'interaction_kinds': dict(self.interactions), 'catalog_rows': len(self.evidence.catalog),
                'catalog_saved_slots_seen': len(self.catalog_seen), 'verified_spawner_slots': len(self.verified),
                'errors': self.errors, 'residual': self.residual, 'changed_regions': self.regions}


def discover(world):
    if not world.is_dir():
        raise ValueError(f'world directory does not exist: {world}')
    paths = []
    for root in (world, world / 'DIM-1', world / 'DIM1', *sorted(p for p in (world / 'dimensions').rglob('*') if p.is_dir())):
        for storage in ('entities', 'region'):
            directory = root / storage
            if directory.is_dir():
                paths.extend(sorted(directory.glob('r.*.*.mca')))
    if not paths:
        raise ValueError(f'no Anvil entity or terrain regions under {world}')
    return list(dict.fromkeys(paths))


def scan_world(world, migration, hub=HUB, apply=False):
    for path in discover(world):
        rel = path.relative_to(world)
        migration.location = {'region': rel.as_posix()}
        migration.hub = rel.parent.parent.as_posix() == hub
        if apply and path.resolve(strict=True) != path:
            migration.error('refusing to stage through a linked region or directory')
            continue
        storage = path.parent.name
        try:
            region = Region(path)
            migration.counts['region_files:' + storage] += 1
        except (OSError, ValueError) as error:
            migration.error(str(error))
            continue
        for position, error in region.errors:
            migration.error(error, chunk=position)
        changed = {}
        for slot, chunk in region.chunks.items():
            migration.location = {'region': rel.as_posix(), 'chunk': chunk.position}
            migration.counts['chunks:' + storage] += 1
            migration.compressions[str(chunk.compression)] += 1
            try:
                replacement = migration.chunk(chunk.payload(path), storage)
                if replacement is not None:
                    if chunk.external:
                        raise ValueError('changed external chunk requires unsupported separate-file replacement')
                    changed[slot] = replacement
            except (OSError, ValueError, TypeError, OverflowError, struct.error, zlib.error) as error:
                migration.error(str(error))
        if changed:
            yield region, changed


def no_duplicate_keys(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f'duplicate JSON key: {key}')
        result[key] = value
    return result


def read_json(path):
    return json.loads(path.read_text(encoding='utf-8'), object_pairs_hook=no_duplicate_keys)


def read_map(path):
    result = read_json(path)
    if not isinstance(result, dict) or any(not isinstance(result.get(group), dict) for group in ('items', 'blocks')):
        raise ValueError('mapping requires items and blocks objects')
    for key, row in result['items'].items():
        if not floo(key) or not RESOURCE.fullmatch(key) or not isinstance(row, dict):
            raise ValueError(f'invalid item mapping key {key!r}')
        item_id, model = row.get('id'), row.get('model')
        if not isinstance(item_id, str) or not RESOURCE.fullmatch(item_id) or not (
                item_id.startswith('arcana:decor/') or item_id == 'arcana:hub_decoration_carrier'):
            raise ValueError(f'invalid native item id for {key}: {item_id!r}')
        if not isinstance(model, str) or not RESOURCE.fullmatch(model) or not (
                model.startswith('arcana:hub/item/') or floo(model)):
            raise ValueError(f'invalid native item model for {key}: {model!r}')
    for key, row in result['blocks'].items():
        if not isinstance(row, dict) or state_key(string(key)) != key:
            raise ValueError(f'invalid or noncanonical block state mapping key {key!r}')
        name, properties = row.get('name'), row.get('properties', {})
        if not isinstance(name, str) or not name.startswith('arcana:hub_state/') or not isinstance(properties, dict):
            raise ValueError(f'invalid native block state for {key}: {row!r}')
        canonical_state(name, properties)
        row['properties'] = properties
    return result


def checked_hub_path(value):
    if value == '.':
        return value
    if not isinstance(value, str) or not re.fullmatch(r'dimensions/[a-z0-9_.-]+/[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*', value) or (
            any(part in ('.', '..') for part in value.split('/'))):
        raise ValueError('hub dimension must be . or a relative dimensions/<namespace>/<path> storage path')
    return value


def checked_target(world, world_arg):
    if world != TARGET or Path(os.path.abspath(world_arg)) != TARGET or TARGET.is_symlink():
        raise ValueError(f'--apply is restricted to the exact Fabric copy {TARGET}')
    marker = world / MARKER
    if marker.resolve(strict=True) != marker or not marker.is_file():
        raise ValueError(f'use an independent Fabric world copy with marker {marker}')
    data = read_json(marker)
    if not isinstance(data, dict) or data.get('purpose') != 'arcana-paper-to-fabric-copy' or not isinstance(data.get('source'), str) or (
            Path(data['source']).resolve() != PAPER.resolve()):
        raise ValueError(f'copy marker {marker} does not attest to the expected Paper source')
    return checked_hub_path(data.get('hub_dimension', HUB))


@contextmanager
def world_lock(world):
    path = world / 'session.lock'
    if path.resolve() != path or (path.exists() and (not path.is_file() or path.stat().st_nlink != 1)):
        raise ValueError(f'copy must have its own independent session.lock: {path}')
    with path.open('a+b') as lock:
        lock.seek(0)
        try:
            if os.name == 'nt':
                import msvcrt
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.lockf(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as error:
            raise ValueError(f'Fabric copy is in use or cannot be safely locked: {path}') from error
        yield


def inspect_world(world, migration, hub, apply=False):
    staged = []
    try:
        for before, changed in scan_world(world, migration, hub, apply=apply):
            migration.location = {'region': before.path.relative_to(world).as_posix()}
            try:
                if apply:
                    temporary, before_crc, after_crc = before.stage(changed)
                    temp = Path(temporary)
                    staged.append((temp, before.path, before_crc, after_crc))
                    after = Region(before.path, staged=temp)
                else:
                    after = Region(before.path, raw=before.rebuild(changed))
                    before_crc, after_crc = crc(before.data), crc(after.data)
                before.verify_replacement(after, changed)
                if crc(after.data) != after_crc:
                    raise ValueError('staged Anvil CRC differs from in-memory reconstruction')
                migration.regions.append({**migration.location, 'chunks': len(changed), 'before_crc32': before_crc,
                                          'after_crc32': after_crc, 'status': 'staged' if apply else 'dry_run'})
            except (OSError, ValueError, TypeError, struct.error, zlib.error) as error:
                migration.error(f'cannot rebuild and verify region: {error}')
        migration.location = {}
        report = migration.report(world)
        if apply and not migration.errors:
            for _, path, before_crc, _ in staged:
                if path.resolve(strict=True) != path or crc(path.read_bytes()) != before_crc:
                    migration.error('region changed during offline migration; no files replaced', region=path.relative_to(world).as_posix())
            if not migration.errors:
                for (temp, path, _, after_crc), record in zip(staged, migration.regions, strict=True):
                    try:
                        os.replace(temp, path)
                        record['status'] = 'replaced'
                        if crc(path.read_bytes()) != after_crc:
                            raise ValueError('written region CRC does not match staged file')
                        record['status'] = 'verified'
                    except (OSError, ValueError) as error:
                        migration.error(f'atomic region replacement or CRC verification failed: {error}', region=record['region'])
                        break
        return report
    finally:
        for temp, *_ in staged:
            temp.unlink(missing_ok=True)


def check_report_path(report_path, world):
    resolved = report_path.resolve()
    if any(resolved.is_relative_to(path.resolve()) for path in (world, PAPER.parent, TARGET.parent)):
        raise ValueError('report files must not be written inside a world or server directory')
    return resolved


def write_report(path, report):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False, prefix='.hub-inventory-',
                                     mode='w', encoding='utf-8', newline='\n') as file:
        temporary = Path(file.name)
        try:
            json.dump(report, file, indent=2, sort_keys=True, ensure_ascii=True)
            file.write('\n')
            file.flush()
            os.fsync(file.fileno())
            file.close()
            os.replace(temporary, path)
        finally:
            file.close()
            temporary.unlink(missing_ok=True)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--world', type=Path, default=PAPER)
    parser.add_argument('--report', type=Path)
    parser.add_argument('--map', type=Path, default=DEFAULT_MAP, dest='mapping')
    parser.add_argument('--hub-dimension', type=checked_hub_path, help='read-only hub storage override; --apply uses copy marker')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--inventory', action='store_true', help='scan without loading a native mapping')
    mode.add_argument('--dry-run', action='store_true', help='validate exact proposed changes without saving (default)')
    mode.add_argument('--apply', action='store_true', help='replace regions only in the explicitly marked, offline Fabric copy')
    args = parser.parse_args(argv)
    try:
        world = args.world.resolve(strict=True)
        report_path = check_report_path(args.report, world) if args.report else None
        hub = args.hub_dimension or HUB
        if args.apply:
            if not report_path:
                raise ValueError('--apply requires --report for the migration and CRC ledger')
            if args.hub_dimension is not None:
                raise ValueError('--apply selects the hub dimension only from the attested copy marker')
            hub = checked_target(world, args.world)
        elif world == TARGET and args.hub_dimension is None and (world / MARKER).exists():
            hub = checked_target(world, args.world)
        migration = Migration(Evidence(LEGACY), None if args.inventory else read_map(args.mapping))
        with world_lock(world) if args.apply else nullcontext():
            report = inspect_world(world, migration, hub, args.apply)
        report['mode'] = 'apply' if args.apply else 'inventory' if args.inventory else 'dry-run'
        report['hub_dimension'] = hub
        if report_path:
            write_report(report_path, report)
        print(f'{len(migration.items)} model keys, {len(migration.blocks)} block-state keys, '
              f'{len(migration.regions)} changed regions, {len(migration.errors)} errors, {len(migration.residual)} residual records')
        return 1 if migration.errors else 0
    except (OSError, ValueError, TypeError) as error:
        print(f'Migration stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
