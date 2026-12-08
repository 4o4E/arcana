"""Audit the complete Hub and migrate states with exact native Arcana counterparts."""

import argparse
from collections import Counter, defaultdict
from functools import cache
from pathlib import Path
import sys
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from apply_hub_bulk_palette import assert_lock, session_lock
from audit_hub_materials import Audit, CLIENT, CLIENT_SHA, PACK_SHA, Resources, normalize, pinned_snapshot_archive
from hub_material_workflow import BUILD, ROLE, artifact, hash_tree, json_bytes, new_file, open_candidate, strict_json, tree_sha, write_regions
from inventory_hub_materials import scan_materials
from migrate_hub_materials import VANILLA_STATES, bound_tree, catalogue, jar_identity, rebuild_registry
from migrate_hub_sample_blocks import edit_regions, name, native_rule, read_baseline, target_state
from scan_hub_physical import canonical, parse_state


PACK_PREFIX = 'resourcepacks/hub_archive/'


def cold_samples(report):
    samples = [row['example'] for row in report['families'].values()]
    special = set(report['pack']['native_selector_additions']) | {'minecraft:piston', 'minecraft:bone_block',
        'minecraft:tripwire_hook', 'minecraft:chorus_plant', 'minecraft:water_cauldron'}
    for raw, row in report['vanilla_states'].items():
        if name(raw) not in special or row['decision'] == 'same_material_in_original_pack':
            continue
        state = row['state']
        if row['decision'] == 'native_arcana_migration':
            source = name(state)
            state = report['families'][source]['target'] + state[len(source):]
        samples.append({'position': row['example'], 'state': state})
    return list({(tuple(row['position']), row['state']): row for row in samples}.values())


def verified_pack(release, pack):
    packed = {member for member in release.namelist() if member.startswith(PACK_PREFIX) and not member.endswith('/')}
    expected = {PACK_PREFIX + member for member in pack.namelist()}
    if packed != expected or any(release.read(PACK_PREFIX + member) != pack.read(member) for member in pack.namelist()):
        raise ValueError('The exact audited resources differ from the candidate JAR')
    proof = strict_json(pack.read('arcana-hub-archive.json'))
    if proof['source_sha256'] != PACK_SHA:
        raise ValueError('The bundled pack does not identify the selected user archive')
    return proof


def plan(inventory, jar, registry, pack_path):
    candidates, rules, details = set(), {}, {}
    skipped = Counter()
    vanilla = strict_json(VANILLA_STATES.read_bytes())
    mappings = catalogue(jar)
    with (pinned_snapshot_archive(CLIENT, CLIENT_SHA) as client, ZipFile(jar) as release,
          ZipFile(pack_path) as pack):
        proof = verified_pack(release, pack)
        entries = set(release.namelist())
        base = Resources(client)
        audit = Audit(base, Resources(client, pack), vanilla)
        published = Resources(client, release)

        @cache
        def domains(block):
            values = defaultdict(set)
            for state in audit.blocks[block]['states']:
                for key, value in parse_state(state)[2].items():
                    values[key].add(value)
            return values

        @cache
        def eligible(block):
            if audit.blocks[block].get('has_block_entity'):
                return None
            try:
                return native_rule(block, audit.blocks, mappings, entries, registry)
            except (KeyError, ValueError):
                return None

        for raw, row in inventory['states'].items():
            amount = row['cells']
            source = name(raw)
            if source.startswith('arcana:'):
                # This is a resource-availability check. Registered furniture
                # and other custom decorations need no vanilla alias.
                if 'assets/arcana/blockstates/' + source.split(':', 1)[1] + '.json' not in published.paths:
                    raise ValueError(f'Missing packaged model definition for occupied {source}')
                skipped['existing_arcana'] += amount
                continue
            if source in ('minecraft:air', 'minecraft:cave_air', 'minecraft:void_air'):
                skipped['air'] += amount
                continue
            state, reason = normalize(raw, 5023, audit.blocks, audit.native_states)
            if state is None:
                raise ValueError(f'No valid 26.3 interpretation for {raw}: {reason}')
            _, _, props = parse_state(state)
            appearance = audit.classify(source, props, audit.blocks[source], domains(source))
            witness = audit.state_proofs[appearance['proof']]
            if witness['static_status'] == 'unresolved' or witness['native_direct_unresolved']:
                # Some vanilla geometry is drawn by a special engine model.
                # Keep it on the original block ID and record the load gap.
                decision = 'unresolved_model_dependency'
            elif witness['static_status'] == 'unchanged' and not witness['native_direct_touch']:
                decision = 'same_material_in_original_pack'
            else:
                rule = eligible(source)
                if rule is None:
                    decision = 'archive_rendering_with_native_id'
                else:
                    decision = 'native_arcana_migration'
                    candidates.add(raw)
                    rules[source] = rule
            if decision != 'native_arcana_migration':
                skipped[decision] += amount
            details[raw] = {'cells': amount, 'state': state, 'decision': decision,
                            'pack_models': sorted(witness['archive_overlay'].get('models', {})),
                            'example': row['example']}
    if sum(skipped.values()) + sum(details[state]['cells'] for state in candidates) != inventory['stored_cells']:
        raise ValueError('The visual plan did not account for every stored cell')
    return rules, candidates, details, skipped, proof


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('world', 'jar', 'registry', 'registry-log', 'pack', 'baseline', 'output'):
        parser.add_argument('--' + arg, type=Path, required=True)
    args = parser.parse_args()
    jar, digest = jar_identity(args.jar)
    registry, registry_sha = rebuild_registry(jar, args.registry, args.registry_log.absolute())
    world, source, source_sha = open_candidate(args.world)
    output = artifact(args.output, fresh=True)
    with session_lock(world, False) as lock:
        frozen = bound_tree(world, source, source_sha, lock)
        before = read_baseline(world, args.baseline)
        if set(before['data_versions']) != {5023}:
            raise ValueError('The complete Hub must already use 26.3 terrain')
        rules, selected, details, skipped, pack_proof = plan(before, jar, registry, args.pack)
        print('Cells by visual route:', dict(skipped), 'native replacements:',
              sum(details[state]['cells'] for state in selected), flush=True)
        if not selected:
            raise ValueError('The candidate has no material changes')
        changed, ticks = Counter(), Counter()
        receipt = write_regions(world, source_sha, frozen, edit_regions(world, before, rules, changed, ticks, selected), lock)
        after = scan_materials(world, world_role=ROLE)
        expected = Counter({state: row['cells'] for state, row in before['states'].items()})
        for state, amount in changed.items():
            expected[state] -= amount
            expected[target_state(state, rules)] += amount
        actual = Counter({state: row['cells'] for state, row in after['states'].items()})
        if (not after['complete'] or expected != actual or any(actual[state] for state in selected)
                or before['data_versions'] != after['data_versions']
                or tree_sha(hash_tree(world)) != receipt['after_world_sha256']):
            raise ValueError('Independent full Hub rescan does not match the migration')
        assert_lock(world, lock)

    families = {}
    for state, cells in sorted(changed.items()):
        source_name = name(state)
        target = target_state(state, rules)
        if source_name not in families:
            _, _, props = parse_state(details[state]['state'])
            families[source_name] = {'target': name(target), 'changed_cells': 0,
                'example': {'state': canonical(name(target), props), 'position': after['states'][target]['example']}}
        families[source_name]['changed_cells'] += cells
    report = {'scope': 'complete-archive', 'world': world.as_posix(), 'jar_sha256': digest,
              'registry_sha256': registry_sha, 'before_world_sha256': tree_sha(frozen),
              'after_world_sha256': receipt['after_world_sha256'], 'changed_regions': len(receipt['changed_regions']),
              'scanned_regions': len(after['regions']), 'scanned_chunks': after['chunks'],
              'changed_cells': changed.total(), 'block_ticks_retargeted': ticks.total(),
              'remaining_sample_cells': sum(actual[state] for state in selected),
              'pack': pack_proof, 'other_cells': skipped, 'vanilla_states': details, 'families': families}
    new_file(output, json_bytes(report))
    print(f'{changed.total():,} native replacements, {len(selected)} exact source states, report: {output}', flush=True)


if __name__ == '__main__':
    main()
