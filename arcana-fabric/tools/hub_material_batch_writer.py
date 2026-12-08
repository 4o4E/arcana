"""Pure typed-NBT substrate for proof-bound Hub material batches.

The caller binds native proof, exact plan and world identity before supplying
rules. This module neither opens worlds nor authorizes changes. It edits only
occupied palette ID strings; an index is held if even one of its cells cannot
be edited. In particular it never splits, repacks, merges or drops entries.
"""

from collections import Counter, defaultdict
from collections.abc import Mapping
from copy import deepcopy
from dataclasses import dataclass
from functools import lru_cache

from migration_codec import LIMIT, encode_nbt
from plan_hub_extended import (
    ADJACENT, AIR, CURRENT, cell_position, current_wire, decode_chunk, full_chunk,
    guards_for, selected_cells, unrelated_nbt,
)
from apply_hub_bulk_palette import change_id, index_at, occupancy, palette_items
from scan_hub_physical import automatic_reason, compound, parse_state, selected_runs

PREFIX = 'arcana:hub_material/'
WATER = 'minecraft:water'
WATER_TICKS = frozenset((WATER, 'minecraft:flowing_water'))
POTTED = frozenset(f'minecraft:potted_{wood}_sapling' for wood in ('acacia', 'birch', 'spruce'))
POLICIES = frozenset(('dry', 'inert_dry', 'proved_terrain', 'free_water', 'potted', 'ordinary'))
TERRAIN = frozenset(f'minecraft:{name}' for name in (
    'dirt', 'grass_block', 'netherrack', 'snow_block', 'granite', 'polished_granite',
    'purpur_block', 'prismarine', 'dark_prismarine', 'smooth_quartz', 'end_stone', 'sea_lantern'))
ADDITIONAL_DRY_TERRAIN = frozenset(f'minecraft:{name}' for name in (
    'sand', 'red_sand', 'gravel', 'snow', 'oak_leaves', 'spruce_leaves', 'birch_leaves', 'jungle_leaves',
    'acacia_leaves', 'dark_oak_leaves', 'spruce_wood', 'spruce_log', 'stripped_spruce_wood',
    'stripped_spruce_log', 'fern', 'short_grass'))
DOWN = (0, -1, 0)
_UNVERIFIED = object()

# These known contextual families cannot be admitted by relabeling them as dry
# or ordinary. Membership outside this list is NOT evidence of inertness;
# every editable state still needs the caller's explicit native policy/proof.
SPECIAL = frozenset('''
    anvil barrier beacon bell brewing_stand bubble_column cactus cake campfire candle chest
    cocoa cobweb command_block comparator conduit creaking_heart daylight_detector decorated_pot
    dispenser dropper enchanting_table end_gateway end_portal end_portal_frame flower_pot
    frosted_ice furnace grass_block gravel hopper ice iron_bars jukebox kelp kelp_plant ladder
    lantern lava lectern lever mangrove_propagule moving_piston nether_portal note_block observer
    obsidian piston piston_head powder_snow rail red_sand redstone_block redstone_lamp redstone_wire
    repeater sand scaffolding sea_pickle seagrass snow snow_block soul_campfire spawner sponge
    sticky_piston sugar_cane tall_seagrass torch trapped_chest trial_spawner vault vine wet_sponge
'''.split())
CONTEXT_ORDINARY = frozenset('''
    allium azure_bluet blue_orchid brown_mushroom_block dandelion dead_bush fern oxeye_daisy
    poppy red_mushroom_block short_grass
'''.split())
SPECIAL_SUFFIXES = (
    '_anvil', '_banner', '_bed', '_bell', '_button', '_candle', '_carpet', '_chest',
    '_command_block', '_concrete_powder', '_coral', '_coral_fan', '_coral_wall_fan',
    '_door', '_fence', '_fence_gate', '_head', '_lantern', '_leaves', '_pane',
    '_pressure_plate', '_rail', '_sapling', '_shulker_box', '_sign', '_skull', '_slab',
    '_stairs', '_torch', '_trapdoor', '_wall',
)


@dataclass(frozen=True, slots=True)
class Rule:
    """One exact source-state policy. All neighbor/support states are canonical.

    ``positions`` optionally limits matches to a set of absolute block positions.
    A palette entry may change only when all of its occupied positions qualify.
    Dry rules with no neighbor selectors still check saved adjacent context.
    The separate ``inert_dry`` policy permits own-cell-only guards after the
    caller binds the exact serialized same-JAR HubMaterialStaticWorldGameTests
    proof. It requires a property-free pair and empty neighbor/support/tick
    selectors. Other policies require exact neighbors; ordinary and potted
    also require an explicit downward support selector.
    """

    target: str
    policy: str
    neighbors: frozenset[str] = frozenset()
    support: frozenset[str] = frozenset()
    fluid_ticks: frozenset[str] = frozenset()
    positions: frozenset[tuple[int, int, int]] | None = None


@dataclass(frozen=True, slots=True)
class Neighbor:
    """Pinned, compatible saved cross-chunk context that will remain unchanged.

    The callback owner must validate the observation and all local guard records
    against the same snapshot/plan. An unverified observation must return None.
    """

    state: str
    guards: tuple[tuple[str, str | None], ...] = ()


def _exact(state):
    if not isinstance(state, str):
        raise ValueError('expected an exact canonical state string')
    canonical, name, props = parse_state(state)
    if canonical != state:
        raise ValueError(f'expected an exact canonical state: {state!r}')
    return name, props


def _point(value, dimensions):
    return (isinstance(value, tuple) and len(value) == dimensions and
            all(type(n) is int for n in value))


@lru_cache(maxsize=32768)
def _special(state):
    name = state.partition('[')[0]
    if name == WATER:
        return 'free_water'
    if name in POTTED:
        return 'potted'
    path = name.split(':', 1)[1]
    if (path in SPECIAL or path.startswith('potted_') or path.endswith(SPECIAL_SUFFIXES) or
            automatic_reason(state) is not None and name not in AIR):
        return 'special'
    if path in CONTEXT_ORDINARY or path.endswith('_tulip'):
        return 'ordinary'
    return None


_WATER_LEVELS = frozenset(str(level) for level in range(16))


@lru_cache(maxsize=128)
def _water_state(state):
    name, props = _exact(state)
    return (name in (WATER, PREFIX + 'water') and
            (not props or props.keys() == {'level'} and props['level'] in _WATER_LEVELS))


def _validate_rules(rules):
    if not isinstance(rules, Mapping):
        raise ValueError('rules must map exact canonical source states to Rule instances')
    for state, rule in rules.items():
        source, props = _exact(state)
        if not isinstance(rule, Rule) or not isinstance(rule.policy, str) or rule.policy not in POLICIES:
            raise ValueError(f'invalid explicit policy for {state!r}')
        target, target_props = _exact(rule.target)
        if (not source.startswith('minecraft:') or target != PREFIX + source.split(':', 1)[1] or
                props != target_props):
            raise ValueError(f'not an exact same-path, ID-only material counterpart: {state!r}')
        for states in (rule.neighbors, rule.support, rule.fluid_ticks):
            if not isinstance(states, frozenset):
                raise ValueError(f'expected immutable exact selectors for {state!r}')
            for item in states:
                _exact(item)
        if rule.policy == 'inert_dry' and (props or rule.neighbors or rule.support or rule.fluid_ticks):
            raise ValueError(f'inert_dry requires a property-free pair and empty neighbor/support/tick selectors: {state!r}')
        if rule.policy == 'proved_terrain' and (
                source not in TERRAIN | ADDITIONAL_DRY_TERRAIN or rule.neighbors or rule.support or rule.fluid_ticks
                or props.get('waterlogged') == 'true'
                or source in TERRAIN and props and (source != 'minecraft:grass_block'
                                                      or props not in ({'snowy': 'false'}, {'snowy': 'true'}))):
            raise ValueError(f'proved_terrain is limited to explicit native terrain states: {state!r}')
        if (not rule.fluid_ticks <= WATER_TICKS or rule.fluid_ticks and rule.policy != 'free_water'):
            raise ValueError(f'only exact vanilla fluid ticks are allowed by free_water: {state!r}')
        if rule.positions is not None and (not isinstance(rule.positions, frozenset) or
                                           any(not _point(pos, 3) for pos in rule.positions)):
            raise ValueError(f'invalid exact cell selector for {state!r}')


def _policy_reason(state, rule):
    name, props = _exact(state)
    family = _special(state)
    if rule.policy == 'proved_terrain':
        # Granted only by the full native terrain witness, never by a name wildcard.
        return None if name in TERRAIN | ADDITIONAL_DRY_TERRAIN else 'protected_source_family'
    if name in AIR or family == 'special' or family is not None and family != rule.policy:
        return 'protected_source_family'
    if rule.policy == 'free_water':
        if name != WATER or not _water_state(state):
            return 'unverified_free_water_state'
    elif rule.policy == 'potted':
        if name not in POTTED or props:
            return 'unverified_potted_state'
    if rule.policy not in ('dry', 'inert_dry') and (not rule.neighbors or
                                                   rule.policy in ('ordinary', 'potted') and not rule.support):
        return 'missing_exact_context_policy'
    return None


def _wire(chunk, section, position):
    return (current_wire(chunk, section, position) and
            compound(section.tag)[b'block_states'].data.keys() <= {b'palette', b'data'})


def _entry_wire(item, state):
    if item.kind == 8:
        return True  # Already decoded by the typed scanner.
    fields = compound(item)
    if fields.keys() == {b''}:
        return fields[b''].kind == 8
    if fields.keys() == {b'id'}:
        return b'[' not in fields[b'id'].data and '[' not in state
    if fields.keys() == {b'id', b'properties'}:
        return bool(compound(fields[b'properties'])) and '[' in state
    return False


def _protected_unscoped_neighbor(state):
    return not state.startswith('minecraft:') or _special(state) is not None


def _guard_reason(records, allowed_ticks):
    for kind, ident in records:
        if kind in ('block_entity', 'pending_block_entity'):
            return 'block_entity'
        if kind != 'fluid_tick' or ident not in allowed_ticks:
            return 'pending_tick'
    return None


def transform_chunk(raw: bytes, position, *, external=False, rules, outside=None, native_ticks=False):
    """Return (replacement or None, ledger) from uncompressed 5023 chunk NBT.

    Ledger keys: data_version, observed and changed (counts by exact source),
    retained (counts by source and reason), and edits (exact section/index/runs).
    Malformed typed payloads or invalid rule declarations raise ValueError. A
    valid but unsupported payload is reported as retained, not coerced to 5023.
    ``outside`` is an optional read-only evidence callback taking an absolute
    (x, y, z) tuple and returning Neighbor or None. The writer itself does no I/O.
    """
    if (not isinstance(raw, bytes) or len(raw) > LIMIT or not _point(position, 2) or
            type(external) is not bool or outside is not None and not callable(outside)):
        raise ValueError('invalid chunk payload, position, external flag or neighbor callback')
    _validate_rules(rules)
    chunk = decode_chunk(raw, position)
    chunk_reason = ('external_chunk_read_only' if external else 'unverified_data_version'
                    if chunk.version != CURRENT else 'chunk_is_not_full' if not full_chunk(chunk) else None)
    ledger = dict(data_version=chunk.version, observed=Counter(), changed=Counter(), retained={}, edits=[])
    retained = defaultdict(Counter)
    inventories, candidates, items = {}, {}, {}
    wire = {}
    for sy, section in chunk.sections.items():
        if not section.states:
            continue
        counts = occupancy(len(section.states), section.packed, section.padded, True)
        states = section.states
        inventories[sy] = counts
        wire[sy] = chunk_reason is None and _wire(chunk, section, position)
        items[sy] = palette_items(section.tag)
        existing = Counter(states)
        for idx, (count, _) in sorted(counts.items()):
            state = states[idx]
            ledger['observed'][state] += count
            rule = rules.get(state)
            if rule is None:
                reason = 'no_exact_rule' if _special(state) is None else 'no_exact_rule_for_protected_family'
            else:
                reason = (chunk_reason or (None if wire[sy] else 'unverified_modern_section_wire') or
                          _policy_reason(state, rule))
                if reason is None and not _entry_wire(items[sy][idx], state):
                    reason = 'unverified_palette_entry_wire'
                if reason is None and (existing[state] != 1 or existing[rule.target]):
                    reason = 'palette_collision'
            if reason is not None:
                retained[state][reason] += count
            else:
                candidates[sy, idx] = rule
    ledger['retained'] = retained
    if not candidates:
        return None, ledger

    guards = guards_for(chunk, position, native_ticks=native_ticks and chunk_reason is None and any(wire.values()))
    if guards is None:
        for sy, idx in candidates:
            retained[chunk.sections[sy].states[idx]]['untrusted_chunk_guards'] += inventories[sy][idx][0]
        return None, ledger

    outside_cache = {}

    def observe(point):
        x, y, z = point
        if (x // 16, z // 16) != position:
            if outside is None:
                return None, (), None
            if point not in outside_cache:
                found = outside(point)
                if found is not None:
                    if (not isinstance(found, Neighbor) or not isinstance(found.guards, tuple) or any(
                            not isinstance(record, tuple) or len(record) != 2 or
                            not isinstance(record[0], str) or record[1] is not None and not isinstance(record[1], str)
                            for record in found.guards)):
                        raise ValueError('outside must return a typed Neighbor or None')
                    _exact(found.state)
                outside_cache[point] = found
            found = outside_cache[point]
            return (None, (), None) if found is None else (found.state, found.guards, None)
        sy = y // 16
        at = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)
        records = guards.get(sy, {}).get(at, ())
        if sy not in wire:
            return None, records, None
        if not wire[sy]:
            return _UNVERIFIED, records, None
        section = chunk.sections[sy]
        idx = index_at(section.packed, len(section.states), section.padded, at)
        state = section.states[idx]
        if not _entry_wire(items[sy][idx], state):
            return _UNVERIFIED, records, None
        return state, records, candidates.get((sy, idx))

    def guard_cell(sy, at, rule):
        point = tuple(cell_position(position, sy, at))
        if rule.positions is not None and point not in rule.positions:
            return 'outside_exact_cell_selector'
        own = _guard_reason(guards.get(sy, {}).get(at, ()), rule.fluid_ticks)
        if own:
            return own
        for offset in ADJACENT:
            neighbor_pos = tuple(a + b for a, b in zip(point, offset))
            state, records, proposed = observe(neighbor_pos)
            allowed = rule.support if offset == DOWN and rule.support else rule.neighbors
            usable_ticks = rule.fluid_ticks if rule.fluid_ticks and state in allowed and _water_state(state) else ()
            protected = _guard_reason(records, usable_ticks)
            if protected:
                return 'neighbor_' + protected
            if state is _UNVERIFIED:
                return 'unverified_neighbor_wire'
            if allowed:
                if state is None:
                    return 'missing_saved_neighbor_context'
                if state not in allowed or proposed is not None and proposed.target not in allowed:
                    return 'support_state_not_allowed' if offset == DOWN and rule.support else 'neighbor_state_not_allowed'
            elif state is not None and _protected_unscoped_neighbor(state):
                return 'protected_neighbor_state'
        return None

    # The standard dry fast path still requires no protected adjacent context.
    scan_sections = {*guards}
    if outside is None and any(rule.policy == 'dry' for rule in candidates.values()):
        scan_sections.update(sy for sy, counts in inventories.items() if not wire[sy] or any(
            _protected_unscoped_neighbor(chunk.sections[sy].states[idx]) or
            not _entry_wire(items[sy][idx], chunk.sections[sy].states[idx]) for idx in counts))
    edits = defaultdict(dict)
    for sy, section in chunk.sections.items():
        selected = {idx for idx in inventories.get(sy, {}) if (sy, idx) in candidates}
        if not selected:
            continue
        runs = selected_runs(section.states, section.packed, section.padded, selected)
        plain_context = outside is None and scan_sections.isdisjoint((sy - 1, sy, sy + 1))
        inert_indices = {idx for idx in selected if candidates[sy, idx].policy in ('inert_dry', 'proved_terrain')}
        own_holds = {}
        if inert_indices:
            # This proof does not depend on adjacent cells. Map sparse guard
            # records directly to their own occupied index without scanning cells.
            for at, records in guards.get(sy, {}).items():
                idx = index_at(section.packed, len(section.states), section.padded, at)
                if idx in inert_indices and (reason := _guard_reason(records, ())):
                    own_holds.setdefault(idx, reason)
        for idx in sorted(selected):
            state, rule = section.states[idx], candidates[sy, idx]
            count, first = inventories[sy][idx]
            spans = runs.get(idx, ())
            if not spans or spans[0][0] != first or sum(size for _, size in spans) != count:
                raise ValueError('packed selection disagrees with the occupied palette count')
            if idx in inert_indices:
                reason = own_holds.get(idx)
                if reason is None and rule.positions is not None and any(
                        tuple(cell_position(position, sy, at)) not in rule.positions for at in selected_cells(spans)):
                    reason = 'outside_exact_cell_selector'
            else:
                plain_dry = (plain_context and rule.policy == 'dry' and rule.positions is None and
                             not rule.neighbors and not rule.support)
                reason = None
                for at in (() if plain_dry else selected_cells(spans)):
                    reason = guard_cell(sy, at, rule)
                    if reason:
                        break
            if reason:
                retained[state][reason] += count
                continue
            edits[sy][idx] = rule.target
            ledger['changed'][state] += count
            ledger['edits'].append(dict(section_y=sy, palette_index=idx, source=state,
                                        target=rule.target, count=count, runs=tuple(spans)))
    if not edits:
        return None, ledger

    if encode_nbt(chunk.root) != raw:
        raise ValueError('source chunk cannot be losslessly round-tripped')
    before = unrelated_nbt(chunk, edits)
    expected = {}
    for sy, changes in edits.items():
        expected[sy] = deepcopy(items[sy])
        for idx, target in changes.items():
            change_id(expected[sy][idx], target)
            change_id(items[sy][idx], target)
    replacement = encode_nbt(chunk.root)
    after = decode_chunk(replacement, position)
    if (replacement == raw or encode_nbt(after.root) != replacement or
            after.sections.keys() != chunk.sections.keys() or unrelated_nbt(after, edits) != before):
        raise ValueError('typed non-target data changed or the edited chunk did not round-trip')
    for sy, changes in edits.items():
        original, updated = chunk.sections[sy], after.sections[sy]
        states = tuple(changes.get(idx, state) for idx, state in enumerate(original.states))
        if (updated.states != states or updated.packed != original.packed or updated.padded != original.padded or
                palette_items(updated.tag) != expected[sy]):
            raise ValueError('ID-only readback changed packed indices, palette shape or typed properties')
    return replacement, ledger
