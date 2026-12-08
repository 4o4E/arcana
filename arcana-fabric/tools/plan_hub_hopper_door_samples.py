"""Read-only hopper / spruce-door samples from the pinned post-1.6 QA reopen.

Run with python -IB. The CLI accepts no world, receipt or output path. JSON goes
only to stdout. Proposals are evidence for a future writer, never write authority.
"""

import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path
import json
import sys
from zipfile import ZipFile

TOOLS = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
sys.path.insert(0, str(TOOLS))
from inventory_hub_materials import (BUILD, DIMENSION, QA_WORLD, anvil_snapshot, checked_bytes,
                                     independent, raw_form, form_json, region_directory,
                                     section_palette, validate_qa_world)
from migration_codec import Nbt, Region, compound as nbt_compound, encode_nbt
from scan_hub_physical import (canonical, compound, field, integer, members, occupied,
                               parse_state, section_data, selected_runs, writer_root_header, xyz)

VERSION = 5023
HOPPER = 'minecraft:hopper'
DOOR = 'minecraft:spruce_door'
TARGETS = {name: 'arcana:hub_material/' + name.split(':')[1] for name in (HOPPER, DOOR)}
CARDINAL = frozenset(('north', 'south', 'east', 'west'))
BOOL = frozenset(('false', 'true'))
DOMAINS = {
    HOPPER: {'enabled': BOOL, 'facing': CARDINAL | {'down'}},
    DOOR: {'facing': CARDINAL, 'half': {'lower', 'upper'}, 'hinge': {'left', 'right'},
           'open': BOOL, 'powered': BOOL},
}
INVENTORY = ('hub-materials-inventory.json', 'b0e7507c301c0ccc4a6aa1df69aa85444aef0cbb14deddf8308683dfa141ab4b')
CROSSCHECK = ('hub-material-crosscheck-physical.json', '523402cbb07a68ef348bea919bab9d67dfc492350e42bed91456870fe46eb4bf')
JAR = ('libs/arcana-1.7.1.jar', '31edf385155702925cc592ba682deebd7de5e30c20f1b0fa3f1eeeeb558bedf6')
TICKS = (b'block_ticks', b'fluid_ticks')
OLD_GUARDS = {b'TileEntities', b'TileTicks', b'LiquidTicks', b'ToBeTicked', b'LiquidsToBeTicked'}


def digest(blob):
    return sha256(blob).hexdigest()


def read_pin(pin):
    relative, expected = pin
    path = BUILD / relative
    for parent in reversed(path.parents):
        independent(parent, directory=True)
    return checked_bytes(path, {'bytes': independent(path).st_size, 'sha256': expected})


def typed_digest(tag):
    if tag is None:
        return None
    # A standalone unnamed root with a fixed child name supplies unambiguous
    # framing, including the child's NBT type. Original key order is untouched.
    blob = encode_nbt((b'', nbt_compound({b'value': tag})))
    return {'tag_type': tag.kind, 'sha256': digest(blob), 'bytes': len(blob)}


def target_evidence():
    from io import BytesIO
    result = {}
    with ZipFile(BytesIO(read_pin(JAR))) as archive:
        for name, family in ((HOPPER, 'tiles'), (DOOR, 'blocks')):
            entry = f'arcana/hub-material-{family}-map.json'
            payload = archive.read(entry)
            if json.loads(payload)['sources'].get(name) != TARGETS[name]:
                raise ValueError(f'candidate JAR does not declare {name} -> {TARGETS[name]}')
            result[name] = {'target': TARGETS[name], 'map_member': entry, 'map_sha256': digest(payload)}
    return {'path': str(BUILD / JAR[0]), 'sha256': JAR[1], 'mappings': result}


@dataclass(frozen=True)
class Section:
    tag: object
    palette: tuple
    entries: list
    packed: bytes | None
    padded: bool

    @property
    def current_wire(self):
        fields = compound(self.tag)
        store = fields.get(b'block_states')
        return (b'Y' in fields and fields[b'Y'].kind == 1 and store is not None and
                compound(store).keys() in ({b'palette'}, {b'palette', b'data'}))

    def index_at(self, at):
        if self.packed is None:
            if len(self.palette) != 1:
                raise ValueError('missing packed cell indices')
            return 0
        if not self.padded:
            raise ValueError('non-current packed layout used for a door partner')
        width = max(4, (len(self.palette) - 1).bit_length())
        per_word = 64 // width
        if len(self.packed) != ((4096 + per_word - 1) // per_word) * 8:
            raise ValueError('invalid packed cell index length')
        word, offset = divmod(at, per_word)
        start = word * 8
        value = (int.from_bytes(self.packed[start:start + 8], 'big') >> (offset * width)) & ((1 << width) - 1)
        if value >= len(self.palette):
            raise ValueError('occupied index exceeds palette size')
        return value


@dataclass(frozen=True)
class Cell:
    pos: tuple
    sy: int
    section: Section
    index: int

    @property
    def state(self):
        return self.section.palette[self.index]

    @property
    def properties(self):
        return parse_state(self.state)[2]

    def evidence(self):
        entry = self.section.entries[self.index]
        return {'pos': self.pos, 'section_y': self.sy, 'palette_index': self.index,
                'source_state': self.state, 'raw': form_json(raw_form(entry, self.state)),
                'properties': self.properties, 'palette_entry_nbt': typed_digest(entry),
                'packed_longs_sha256': digest(self.section.packed) if self.section.packed is not None else None}


def cell_index(pos):
    x, y, z = pos
    return ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)


def exact_properties(cell, name):
    props = cell.properties
    domain = DOMAINS[name]
    return props.keys() == domain.keys() and all(value in domain[key] for key, value in props.items())


def records(tag):
    if tag is None:
        return ()
    if tag.kind != 9 or tag.data[0] not in (0, 10):
        raise ValueError('expected a typed compound list')
    if tag.data[0] == 0 and tag.data[1]:
        raise ValueError('nonempty end-tag list')
    return tag.data[1]


def record_pos(fields):
    tags = [fields.get(key) for key in (b'x', b'y', b'z')]
    if any(tag is None or tag.kind != 3 for tag in tags):
        raise ValueError('expected exact TAG_Int position')
    return tuple(tag.value() for tag in tags)


def guards(fields, chunk_pos):
    """No defaults: an unreadable or misplaced guard holds its owner chunk."""
    entity, ticks = defaultdict(list), defaultdict(list)
    damaged = set()
    for key in (b'block_entities', *TICKS):
        try:
            for tag in records(fields.get(key)):
                row = compound(tag)
                pos = record_pos(row)
                (entity if key == b'block_entities' else ticks)[pos].append((key.decode(), tag))
                if (pos[0] // 16, pos[2] // 16) != chunk_pos:
                    damaged.add('misplaced_guard_record')
        except ValueError:
            damaged.add('unreadable_guard_records')
    if fields.keys() & OLD_GUARDS:
        damaged.add('legacy_guard_layout_in_current_chunk')
    return entity, ticks, sorted(damaged)


def hopper_be(entries):
    if len(entries) != 1:
        return None, 'missing_hopper_block_entity' if not entries else 'duplicate_hopper_block_entity'
    tag = entries[0][1]
    fields = compound(tag)
    ident = fields.get(b'id')
    if ident is None or ident.kind != 8 or ident.value() != HOPPER:
        return None, 'wrong_hopper_block_entity_type'
    try:
        if b'Items' not in fields or fields[b'TransferCooldown'].kind != 3:
            raise ValueError('required hopper fields')
        item_count = len(records(fields[b'Items']))
    except (KeyError, ValueError):
        return None, 'unverified_hopper_block_entity_shape'
    return {'id': HOPPER, 'typed_nbt': typed_digest(tag), 'field_count': len(fields),
            'item_entries': item_count, 'transfer_cooldown_tag_type': fields[b'TransferCooldown'].kind,
            'proposed_operation': 'none_keep_entire_original_typed_compound'}, None


def read_cases(payload, chunk_pos, external=False):
    root = Nbt(payload).root()
    outer = compound(root[1])
    fields = compound(outer.get(b'Level', root[1]))
    version = integer(outer.get(b'DataVersion', fields.get(b'DataVersion')))
    if tuple(integer(fields.get(k)) for k in (b'xPos', b'zPos')) != chunk_pos:
        raise ValueError('chunk coordinates do not match region slot')
    sections, cells = {}, []
    for raw in members(field(fields, b'sections', b'Sections'), 10):
        sy, palette, packed, padded = section_data(raw, version)
        if sy in sections:
            raise ValueError('duplicate section Y')
        entries = members(section_palette(compound(raw)), 8, 10)
        section = sections[sy] = Section(raw, palette, entries, packed, padded)
        selected = {i for i, state in enumerate(palette) if state.split('[', 1)[0] in TARGETS}
        if not selected:
            continue
        hist = occupied(palette, packed, padded)
        runs = selected_runs(palette, packed, padded, selected)
        for i in sorted(selected):
            matches = runs.get(i, ())
            if sum(length for _, length in matches) != hist.get(i, (0, 0))[0]:
                raise ValueError('occupied runs disagree with packed-index histogram')
            for start, length in matches:
                cells.extend(Cell(tuple(xyz(*chunk_pos, sy, at)), sy, section, i) for at in range(start, start + length))
    if not cells:
        return version, [], []
    observed = [(cell.state, cell.pos) for cell in cells]
    if version != VERSION:
        return version, observed, []
    if encode_nbt(root) != payload:
        raise ValueError('typed NBT decode/encode does not reproduce original payload bytes')
    status = fields.get(b'Status')
    full_wire = (writer_root_header(outer, chunk_pos) == 'compatible' and b'sections' in outer and
                 status is not None and status.kind == 8 and status.value() in ('minecraft:full', 'full'))
    entity, ticks, guard_errors = guards(fields, chunk_pos)
    chunk_proof = {'chunk': chunk_pos, 'data_version': version, 'payload_sha256': digest(payload),
                   'typed_roundtrip_exact': True,
                   'tick_lists': {key.decode(): typed_digest(fields.get(key)) for key in TICKS}}

    def retain_reasons(cell):
        why = list(guard_errors)
        if external or not full_wire or not cell.section.current_wire:
            why.append('external_or_unverified_current_full_wire_layout')
        if cell.pos in ticks:
            why.append('protected_scheduled_tick')
        return why

    def describe(name, group, reasons, **extra):
        evidence = [cell.evidence() for cell in group]
        if not reasons:
            for row in evidence:
                row['proposed_state'] = canonical(TARGETS[name], row['properties'])
        touched = {row['pos'] for row in evidence}
        return {'source': name, 'decision': 'held' if reasons else 'sample_proposal',
                'reasons': sorted(set(reasons)), 'cells': evidence, **chunk_proof,
                'scheduled_ticks_at_cells': [{'pos': pos, 'list': kind, 'typed_nbt': typed_digest(tag)}
                                             for pos in sorted(touched) for kind, tag in ticks.get(pos, ())], **extra}

    def partner_at(pos):
        sy = pos[1] // 16
        section = sections.get(sy)
        if section is None:
            return None, 'section_not_stored'
        if not section.palette:
            return None, 'section_without_block_states'
        if not section.current_wire:
            return None, 'unverified_section_wire'
        return Cell(pos, sy, section, section.index_at(cell_index(pos))), 'stored_cell'

    results, paired = [], set()
    for cell in sorted(cells, key=lambda c: c.pos):
        name = cell.state.split('[', 1)[0]
        if cell.pos in paired:
            continue
        reasons = retain_reasons(cell)
        if not exact_properties(cell, name):
            reasons.append('source_properties_not_explicit_and_complete')
        at_cell = entity.get(cell.pos, ())
        if name == HOPPER:
            be, why = hopper_be(at_cell)
            extra = {'block_entity': be}
            if why and at_cell:
                extra['unaccepted_block_entities'] = [typed_digest(tag) for _, tag in at_cell]
            results.append(describe(name, [cell], reasons + ([why] if why else []), **extra))
            continue
        if not exact_properties(cell, name):
            results.append(describe(name, [cell], reasons, partner={'status': 'not_inferred_from_incomplete_half'}))
            continue
        if not cell.section.current_wire:
            results.append(describe(name, [cell], reasons, partner={'status': 'unverified_source_section'}))
            continue
        lower = cell.properties['half'] == 'lower'
        x, y, z = cell.pos
        other_pos = (x, y + (1 if lower else -1), z)
        other, lookup = partner_at(other_pos)
        partner = {'pos': other_pos, 'lookup': lookup, 'observed': other.evidence() if other else None}
        if other is None or other.state.split('[', 1)[0] != DOOR:
            why = 'missing_saved_door_partner'
        elif not exact_properties(other, DOOR):
            why = 'partner_properties_not_explicit_and_complete'
        elif (other.properties['half'] == cell.properties['half'] or
              any(other.properties[key] != value for key, value in cell.properties.items() if key != 'half')):
            why = 'partner_half_or_properties_mismatch'
        else:
            why = None
        if why:
            results.append(describe(name, [cell], reasons + [why], partner=partner))
            continue
        group = [cell, other] if lower else [other, cell]
        paired.update(c.pos for c in group)
        reasons += retain_reasons(other)
        associated_entities = [{'pos': c.pos, 'typed_nbt': typed_digest(tag)}
                               for c in group for _, tag in entity.get(c.pos, ())]
        if associated_entities:
            reasons.append('unexpected_door_block_entity')
        results.append(describe(name, group, reasons, atomic_pair=True, block_entities=associated_entities))
    if sum(len(row['cells']) for row in results) != len(cells):
        raise ValueError('decisions do not account for all occupied source cells')
    return version, observed, results


def scan(samples_per_outcome):
    inventory, cross = (json.loads(read_pin(pin)) for pin in (INVENTORY, CROSSCHECK))
    if (inventory['world'] != QA_WORLD.as_posix() or inventory['dimension'] != DIMENSION or
            inventory['world_role'] != 'verified_post_1_6_qa_reopen' or not inventory['complete'] or
            not inventory['sha256_verified_pre_post'] or inventory['read_errors'] or inventory['external_files'] or
            cross['read_errors'] or cross['by_region'].keys() != inventory['regions'].keys()):
        raise ValueError('the two pinned receipts do not describe the complete isolated QA reopen')
    candidate = target_evidence()
    directory = region_directory(validate_qa_world())
    expected_files = {name: {key: row[key] for key in ('path', 'position', 'bytes', 'sha256')}
                      for name, row in inventory['regions'].items()}

    def verify_snapshot():
        if anvil_snapshot(directory) != expected_files:
            raise ValueError('Anvil files differ from the pinned isolated QA inventory')

    verify_snapshot()
    scope, census, buckets, samples = {}, Counter(), Counter(), defaultdict(list)
    for filename, report in sorted(cross['by_region'].items()):
        expected = Counter({state: count for state, count in report['states'].items() if state.split('[', 1)[0] in TARGETS})
        if not expected:
            continue
        record = inventory['regions'][filename]
        path = directory / filename
        region = Region(path, raw=checked_bytes(path, record))
        if region.errors or any(chunk.external for chunk in region.chunks.values()):
            raise ValueError(f'unexpected bad region or sidecar in {filename}')
        scope[filename] = record['sha256']
        found = Counter()
        for chunk in region.chunks.values():
            version, observed, decisions = read_cases(chunk.payload(path), chunk.position)
            for state, _ in observed:
                found[state] += 1
                census[state, version] += 1
            for row in decisions:
                source = row['source']
                stock = (row.get('block_entity') or {}).get('item_entries', 0)
                bucket = (source, row['decision'], tuple(row['reasons']), 'nonempty_items' if stock else '')
                buckets[bucket, 'groups'] += 1
                buckets[bucket, 'cells'] += len(row['cells'])
                if len(samples[bucket]) < samples_per_outcome:
                    samples[bucket].append(row | {'region': filename, 'region_sha256': record['sha256']})
        if found != expected:
            raise ValueError(f'occupied state evidence disagrees in {filename}')
    expected = Counter({(state, int(version)): row['cells'] for state, entry in inventory['states'].items()
                        if state.split('[', 1)[0] in TARGETS for version, row in entry['by_version'].items()})
    if census != expected:
        raise ValueError('occupied raw state / DataVersion census differs from the pinned inventory')
    verify_snapshot()
    return {'schema': 'arcana-hub-hopper-door-samples-v1', 'world': str(QA_WORLD), 'dimension': DIMENSION,
            'data_version': VERSION, 'writes_performed': False, 'candidate_write_authority': False,
            'evidence': {'inventory_sha256': INVENTORY[1], 'crosscheck_sha256': CROSSCHECK[1],
                         'candidate_jar': candidate, 'snapshot_regions_hashed_before_and_after': len(expected_files),
                         'decoded_region_sha256': scope},
            'scope': {'samples_per_outcome': samples_per_outcome, 'guard_scope': 'stored records in the owning chunk',
                      'typed_digest': 'unnamed root compound containing the original typed tag under value',
                      'operation': 'propose cell ID only, no BE or tick changes; no default-state expansion'},
            'occupied': [{'state': state, 'data_version': dv, 'cells': count,
                          **({'held_reason': 'outside_current_data_version'} if dv != VERSION else {})}
                         for (state, dv), count in sorted(census.items())],
            'outcomes': [{'source': source, 'decision': decision, 'reasons': reasons,
                          **({'hopper_payload': stock} if stock else {}),
                          'groups': buckets[key, 'groups'], 'cells': buckets[key, 'cells'], 'samples': rows}
                         for key, rows in sorted(samples.items()) for source, decision, reasons, stock in (key,)]}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--samples-per-outcome', type=int, choices=range(1, 11), default=2)
    args = parser.parse_args(argv)
    try:
        report = scan(args.samples_per_outcome)
    except (OSError, ValueError) as error:
        parser.exit(1, f'{parser.prog}: {error}\n')
    print(json.dumps(report, indent=2, sort_keys=True))


if __name__ == '__main__':
    main()
