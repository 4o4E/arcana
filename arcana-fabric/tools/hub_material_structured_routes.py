"""In-memory, proof-bound 5023 hopper and paired spruce-door palette writes.

The caller binds the native same-JAR evidence and exact plan. This adapter
checks persisted state and structure, but never opens a world or loads proof
files. Writes change only palette IDs: occupied indexes are indivisible, so a
blocked door half also holds all indexes connected to it by coherent pairs.
"""

from collections import Counter, defaultdict, deque
from collections.abc import Mapping
from copy import deepcopy

from apply_hub_bulk_palette import change_id, occupancy, palette_items
from hub_material_batch_writer import _entry_wire, _exact, _point, _wire
from migration_codec import LIMIT, encode_nbt
from plan_hub_extended import cell_position, decode_chunk, full_chunk, selected_cells, unrelated_nbt
from plan_hub_hopper_door_samples import DOOR, DOMAINS, HOPPER, TARGETS, VERSION, guards, hopper_be
from scan_hub_physical import parse_state, selected_runs


def _complete(name, props):
    domain = DOMAINS[name]
    return props.keys() == domain.keys() and all(value in domain[key] for key, value in props.items())


def _validate_rules(rules):
    if not isinstance(rules, Mapping):
        raise ValueError('rules must map exact source states to exact target states')
    for source, target in rules.items():
        name, props = _exact(source)
        target_name, target_props = _exact(target)
        if (name not in TARGETS or not _complete(name, props) or
                target_name != TARGETS[name] or target_props != props):
            raise ValueError(f'not a certified-route, complete ID-only state pair: {source!r}')


def transform_chunk(raw: bytes, position, *, external=False, rules):
    """Return (replacement or None, ledger) for uncompressed chunk NBT.

    ``rules`` is a mapping of exact, canonical ``source -> target`` strings
    certified by the caller. ``door_pairs`` lists the changed (lower, upper)
    absolute positions. ``edits`` gives section-local packed-index runs; the
    other ledger entries give exact state counts and why an index was held.
    Unreadable NBT/packed data raises rather than guessing any saved state.
    """
    if not isinstance(raw, bytes) or len(raw) > LIMIT or not _point(position, 2) or type(external) is not bool:
        raise ValueError('invalid chunk payload, position or external flag')
    _validate_rules(rules)
    chunk = decode_chunk(raw, position)
    global_hold = ('external_chunk_read_only' if external else 'unverified_data_version'
                   if chunk.version != VERSION else 'chunk_is_not_full' if not full_chunk(chunk) else None)
    ledger = dict(data_version=chunk.version, observed=Counter(), changed=Counter(),
                  retained=defaultdict(Counter), edits=[], door_pairs=[])
    indexes, holds, palettes, cells = {}, {}, {}, {}
    for sy, section in chunk.sections.items():
        if not section.states:
            continue
        states = section.states
        counts = occupancy(len(states), section.packed, section.padded, True)
        selected = {idx for idx in counts if states[idx].partition('[')[0] in TARGETS}
        if not selected:
            continue
        section_hold = global_hold or (None if _wire(chunk, section, position) else 'unverified_modern_section_wire')
        palettes[sy] = palette_items(section.tag)
        existing = Counter(states)
        runs = selected_runs(states, section.packed, section.padded, selected)
        for idx in sorted(selected):
            key = (sy, idx)
            state = states[idx]
            _, name, props = parse_state(state)
            count, first = counts[idx]
            spans = tuple(runs[idx])
            if not spans or spans[0][0] != first or sum(n for _, n in spans) != count:
                raise ValueError('selected runs disagree with occupied palette indexes')
            indexes[key] = (state, name, props, count, spans)
            ledger['observed'][state] += count
            target = rules.get(state)
            reason = section_hold
            if reason is None:
                if not _complete(name, props):
                    reason = 'source_properties_not_explicit_and_complete'
                elif target is None:
                    reason = 'no_exact_rule'
                elif not _entry_wire(palettes[sy][idx], state):
                    reason = 'unverified_palette_entry_wire'
                elif existing[state] != 1 or existing[target]:
                    reason = 'palette_collision'
            if reason:
                holds[key] = reason
            if global_hold is None:
                for at in selected_cells(spans):
                    cells[tuple(cell_position(position, sy, at))] = key

    pairs, links = [], defaultdict(set)
    if cells and len(holds) != len(indexes):
        entities, ticks, guard_errors = guards(chunk.fields, position)
        if guard_errors:
            for key in indexes:
                holds.setdefault(key, guard_errors[0])
        else:
            for pos, key in cells.items():
                _, name, props, _, _ = indexes[key]
                if pos in ticks:
                    holds.setdefault(key, 'protected_scheduled_tick')
                at_cell = entities.get(pos, ())
                if name == HOPPER:
                    if key not in holds:
                        try:
                            _, reason = hopper_be(at_cell)
                        except ValueError:
                            reason = 'unverified_hopper_block_entity_shape'
                        if reason:
                            holds[key] = reason
                    continue
                if at_cell:
                    holds.setdefault(key, 'unexpected_door_block_entity')
                if not _complete(DOOR, props):
                    continue  # Already held; a complete opposite half checks us below.
                lower = props['half'] == 'lower'
                x, y, z = pos
                other_pos = (x, y + (1 if lower else -1), z)
                other = cells.get(other_pos)
                if other is None or indexes[other][1] != DOOR:
                    holds.setdefault(key, 'missing_saved_door_partner')
                    continue
                other_props = indexes[other][2]
                if not _complete(DOOR, other_props):
                    holds.setdefault(key, 'partner_properties_not_explicit_and_complete')
                    continue
                if (other_props['half'] == props['half'] or
                        any(other_props[k] != v for k, v in props.items() if k != 'half')):
                    holds.setdefault(key, 'partner_half_or_properties_mismatch')
                    continue
                if lower:
                    pairs.append((pos, other_pos, key, other))
                    links[key].add(other)
                    links[other].add(key)

    pending = deque(holds)
    while pending:
        key = pending.popleft()
        for other in links.get(key, ()):
            if other not in holds:
                holds[other] = 'atomic_partner_index_held'
                pending.append(other)

    edits = defaultdict(dict)
    door_count = 0
    for key, (state, name, _, count, spans) in indexes.items():
        if key in holds:
            ledger['retained'][state][holds[key]] += count
            continue
        sy, idx = key
        target = rules[state]
        edits[sy][idx] = target
        ledger['changed'][state] += count
        ledger['edits'].append(dict(section_y=sy, palette_index=idx, source=state,
                                    target=target, count=count, runs=spans))
        if name == DOOR:
            door_count += count
    for lower, upper, key, other in sorted(pairs):
        if (key in holds) != (other in holds):
            raise ValueError('door pair would be partially edited')
        if key not in holds:
            ledger['door_pairs'].append((lower, upper))
    if door_count != 2 * len(ledger['door_pairs']):
        raise ValueError('not all changed doors form exact two-half groups')
    if not edits:
        return None, ledger

    if encode_nbt(chunk.root) != raw:
        raise ValueError('original typed chunk does not round-trip')
    before = unrelated_nbt(chunk, edits)
    expected = {}
    for sy, replacements in edits.items():
        expected[sy] = deepcopy(palettes[sy])
        for idx, target in replacements.items():
            change_id(expected[sy][idx], target)
            change_id(palettes[sy][idx], target)
    replacement = encode_nbt(chunk.root)
    after = decode_chunk(replacement, position)
    if (replacement == raw or len(replacement) > LIMIT or encode_nbt(after.root) != replacement or
            after.sections.keys() != chunk.sections.keys() or unrelated_nbt(after, edits) != before):
        raise ValueError('structured rewrite changed unrelated typed NBT or failed readback')
    for sy, replacements in edits.items():
        old, new = chunk.sections[sy], after.sections[sy]
        expected_states = tuple(replacements.get(idx, state) for idx, state in enumerate(old.states))
        if (new.states != expected_states or new.packed != old.packed or new.padded != old.padded or
                palette_items(new.tag) != expected[sy]):
            raise ValueError('structured rewrite changed typed palette shape or packed indexes')
    return replacement, ledger
