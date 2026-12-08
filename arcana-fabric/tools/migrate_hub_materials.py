"""Scan, plan, rehearse and verify actual occupied Hub material states (Python -IB)."""

import argparse
from collections import Counter
from pathlib import Path
import sys
from zipfile import BadZipFile, ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import audit_hub_materials as audit_engine
import build_hub_material_assets as assets
from apply_hub_bulk_palette import assert_lock, independent, session_lock
from hub_material_workflow import (BUILD, HEX, HUB_REGION, ROLE, TRANSACTION, NORMALIZATION, Edit, artifact, hash_tree,
                                   copy_rehearsal, init_rehearsal, json_bytes, new_file, open_candidate, phase_tree,
                                   read_document, sha, snapshot_formal, strict_json, tree_sha, write_regions)
from inventory_hub_materials import CheckedRegionPath, anvil_snapshot, region_directory, scan_materials
from migration_codec import REGION, Region
from verify_hub_material_coverage import AIR, HUB, check as coverage_check, material_status

COLD = BUILD / 'hub172-cold-b.json'
COLD_LOG = BUILD / 'hub172-cold-b.log'
GAME_LOG = BUILD / 'arcana-1.7.2-samples-and-cages-b.log'
VANILLA_STATES = BUILD / 'hub-material-vanilla-states.json'
PLAN_SCHEMA = 'arcana-hub-material-batch-plan-v1'


def bound_tree(world, source, source_sha, lock):
    assert_lock(world, lock)
    expected = phase_tree(world, source, source_sha)
    if hash_tree(world) != expected:
        raise ValueError('The isolated world differs from the bound snapshot or committed transaction')
    return expected


def scan_world(args):
    world, source, source_sha = open_candidate(args.world)
    inventory, audit = artifact(args.inventory, fresh=True), artifact(args.audit, fresh=True)
    if inventory == audit:
        raise ValueError('Inventory and appearance report need distinct paths')
    with session_lock(world, False) as lock:
        expected = bound_tree(world, source, source_sha, lock)
        result = scan_materials(world, world_role=ROLE)
        if not result['complete'] or not result['sha256_verified_pre_post'] or result['read_errors']:
            raise ValueError(f'Incomplete terrain inventory: {result["read_errors"][:3]}')
        if hash_tree(world) != expected:
            raise ValueError('Whole-tree input changed during inventory')
        assert_lock(world, lock)
        result['workflow'] = {'source_manifest_sha256': source_sha, 'world_tree_sha256': tree_sha(expected)}
        raw = json_bytes(result)
        new_file(inventory, raw)
        print(f'Inventoried {result["chunks"]:,} chunks, {len(result["states"]):,} occupied states: {inventory}', flush=True)
        audit_engine.run(inventory, VANILLA_STATES, output=audit, snapshot_world=world,
                         snapshot_inventory_sha256=sha(raw))
        if hash_tree(world) != expected:
            raise ValueError('Whole-tree input changed during appearance comparison')
        assert_lock(world, lock)


def matched_inputs(world, source_sha, files, inventory_file, audit_file):
    inventory, inv_sha = read_document(artifact(inventory_file))
    audit, audit_sha = read_document(artifact(audit_file))
    if (inventory.get('workflow') != {'source_manifest_sha256': source_sha, 'world_tree_sha256': tree_sha(files)}
            or inventory.get('world') != world.as_posix() or inventory.get('world_role') != ROLE
            or inventory.get('dimension') != HUB or inventory.get('complete') is not True
            or inventory.get('sha256_verified_pre_post') is not True or inventory.get('read_errors')):
        raise ValueError('Inventory is not the complete current workflow image')
    basis = audit['basis']
    if (audit.get('schema') != 'arcana-hub-material-audit-v1' or basis['world'] != world.as_posix()
            or basis['inventory']['sha256'] != inv_sha or basis['archive']['sha256'] != assets.PACK_SHA
            or basis['vanilla_client']['sha256'] != assets.CLIENT_SHA or basis.get('world_role') != ROLE
            or set(audit['raw_states']) != set(inventory['states'])):
        raise ValueError('Audit does not match this exact inventory and canonical resource pack')
    return inventory, inv_sha, audit, audit_sha


def derive_rehearsal(args):
    world, source, source_sha = open_candidate(args.world)
    output = artifact(args.new_inventory, fresh=True)
    audit_output = artifact(args.new_audit, fresh=True)
    if output == audit_output:
        raise ValueError('Inventory and audit require separate output paths')
    with session_lock(world, False) as lock:
        expected = bound_tree(world, source, source_sha, lock)
        inventory, inv_sha, audit, audit_sha = matched_inputs(world, source_sha, expected, args.inventory, args.audit)
        derived, derived_manifest_sha = copy_rehearsal(world, expected, lock, {
            'input_manifest_sha256': source_sha, 'input_world_tree_sha256': tree_sha(expected),
            'input_inventory_sha256': inv_sha, 'input_audit_sha256': audit_sha})
        # Same world bytes, but a new physical path, marker and custody chain.
        inventory['world'] = derived.as_posix()
        inventory['workflow'] = {'source_manifest_sha256': derived_manifest_sha, 'world_tree_sha256': tree_sha(expected)}
        inv_raw = json_bytes(inventory)
        new_file(output, inv_raw)
        audit['basis']['world'] = derived.as_posix()
        audit['basis']['inventory'] = {'path': output.as_posix(), 'sha256': sha(inv_raw)}
        new_file(audit_output, json_bytes(audit))
    print(derived.as_posix())


def jar_identity(path):
    path = path.absolute()
    independent(path)
    with ZipFile(path) as release:
        if len(release.namelist()) != len(set(release.namelist())):
            raise ValueError('Duplicate archive entries in candidate JAR')
        manifest = strict_json(release.read('fabric.mod.json'))
        if (manifest['id'] != 'arcana' or manifest['depends']['minecraft'] != '26.3'
                or path.name != f'arcana-{manifest["version"]}.jar'):
            raise ValueError('Expected the exact production-named Arcana Fabric artifact for 26.3')
    return path, assets.verified_input(path, file_digest(path))


def file_digest(path):
    import hashlib
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def catalogue(jar):
    mapping = {}
    with ZipFile(jar) as release:
        for name in (*assets.MAPS, *assets.OPTIONAL_MAPS, 'arcana/hub-material-fluids-map.json',
                     'arcana/hub-extended-map.json', 'arcana/hub-restored-map.json'):
            if name not in release.namelist():
                continue
            data = strict_json(release.read(name))
            for source, target in data.get('sources', data).items():
                if isinstance(target, str) and source.startswith('minecraft:') and target.startswith('arcana:'):
                    mapping.setdefault(source, []).append(target)
    return mapping


def static_proof(jar, jar_sha, evidence=None):
    """Recheck the narrow native pair fixture and exact archive/JAR render closure; never infer a family."""
    receipt, cold_log, game_log = (path.absolute() for path in (evidence or (COLD, COLD_LOG, GAME_LOG)))
    cold, receipt_sha = read_document(receipt)
    if cold.get('jar_sha256') != jar_sha:
        if evidence is not None:
            raise ValueError('Explicit static proof belongs to a different JAR')
        return {}, None
    independent(cold_log)
    independent(game_log)
    raw = game_log.read_bytes()
    cold_raw = cold_log.read_bytes()
    if (cold['schema'] != 'arcana-hub17-cold-fixture-v1' or cold['gametest_log_sha256'] != sha(raw)
            or cold['cold_log_sha256'] != sha(cold_raw)
            or not cold_raw.rstrip().endswith(b'ARCANA_HUB17_COLD_REOPEN_OK')):
        raise ValueError('The same-JAR static fixture receipt has changed')
    _, _, trailer = raw.removesuffix(b'\n').rpartition(b'\n')
    prefix = b'ARCANA_RESTORED_TEST_SUITE_OK '
    if not trailer.startswith(prefix):
        raise ValueError('Native suite must record the actual successful runner exit')
    exit_ = strict_json(trailer[len(prefix):])
    if (exit_['exit_code'] != 0 or exit_['jar_sha256'] != jar_sha
            or sha(raw[:-len(trailer) - 1]) != exit_['log_body_sha256']):
        raise ValueError('Native suite did not pass on the exact same artifact')
    pairs = dict(cold['native_static_pairs'])
    if len(pairs) != len(cold['native_static_pairs']) or any('[' in k or '[' in v or
            not k.startswith('minecraft:') or v != assets.PREFIX + k.split(':')[1] or
            f'ARCANA_HUB17_STATIC_NATIVE_PAIR {k} {v}'.encode('ascii') not in raw for k, v in pairs.items()):
        raise ValueError('Unexpected or unsupported static fixture scope')
    assets.verified_input(assets.PACK, assets.PACK_SHA)
    assets.verified_input(assets.CLIENT, assets.CLIENT_SHA)
    with ZipFile(assets.PACK) as pack, ZipFile(assets.CLIENT) as vanilla, ZipFile(jar) as package:
        expected, _, proof = assets.compile_assets(pack, vanilla, pairs, strict_json(VANILLA_STATES.read_bytes())['blocks'])
        for name, content in expected.items():
            if name.startswith(assets.LANG + '/'):
                continue  # The full release includes translations for additional families.
            if package.read(name) != content:
                raise ValueError(f'Packaged static material differs from the exact archived closure: {name}')
        if any(row['vanilla_fallback_states'] for row in proof['blocks'].values()):
            raise ValueError('A certified static selector silently fell back to a different model')
    return pairs, {'jar_sha256': jar_sha, 'native_log_sha256': cold['gametest_log_sha256'],
                   'cold_log_sha256': cold['cold_log_sha256'], 'fixture_receipt_sha256': receipt_sha,
                   'visual_closure_sha256': sha(json_bytes({k: sha(v) for k, v in expected.items()}))}


def classify(inventory, audit, maps, safe, liquid=None, terrain=None, structured=None):
    liquid = {} if liquid is None else liquid
    terrain = {} if terrain is None else terrain
    structured = {} if structured is None else structured
    totals, held, examples, readiness = Counter(), Counter(), {}, Counter()
    for raw, observed in inventory['states'].items():
        row = audit['raw_states'][raw]
        if row['cells'] != observed['cells'] or set(row['by_version']) != set(observed['by_version']):
            raise ValueError(f'Incomplete occupied-version coverage for {raw}')
        for version, seen in observed['by_version'].items():
            classified = row['by_version'][version]
            n = seen['cells']
            if type(n) is not int or n <= 0 or classified['cells'] != n:
                raise ValueError(f'Mismatched occupancy for {raw}@{version}')
            if raw in AIR:
                totals['stored_air'] += n
                continue
            status, canonical = material_status(audit, classified), classified.get('canonical_state')
            if raw.startswith('arcana:'):
                reason = 'existing_arcana_requires_appearance_receipt'
            elif status == 'unchanged':
                totals['unchanged'] += n
                continue
            elif not canonical or status == 'unresolved':
                reason = 'unresolved_exact_state_or_visual'
            elif version != '5023':
                reason = 'native_chunk_normalization_required'
            elif status == 'changed' and raw == canonical and raw in safe:
                totals['proved_static_candidate'] += n
                readiness[raw] += n
                continue
            elif status == 'changed' and raw in terrain:
                totals['proved_native_terrain_candidate'] += n
                readiness[raw] += n
                continue
            elif status == 'changed' and raw == canonical and raw in structured:
                totals['proved_structured_candidate'] += n
                readiness[raw] += n
                continue
            elif status == 'native-render' and raw in liquid:
                totals['proved_literal_water_candidate'] += n
                readiness[raw] += n
                continue
            elif status == 'native-render':
                reason = 'native_renderer_or_context_proof_required'
            elif canonical.partition('[')[0] not in maps:
                reason = 'missing_arcana_registration'
            else:
                reason = 'native_target_or_placement_rule_not_yet_proved'
            totals['arcana_to_verify' if raw.startswith('arcana:') else 'blocked_vanilla_or_other'] += n
            held[reason] += n
            if len(examples.setdefault(reason, [])) < 12:
                examples[reason].append({'raw': raw, 'data_version': int(version), 'count': n,
                                         'example': seen.get('example'), 'canonical_state': canonical})
    if sum(totals.values()) != inventory['stored_cells']:
        raise ValueError('Plan census disagrees with exact stored occupancy')
    return dict(totals), dict(held), examples, dict(readiness)


def make_plan(world, source_sha, files, args):
    inventory, inv_sha, audit, audit_sha = matched_inputs(world, source_sha, files, args.inventory, args.audit)
    jar, jar_sha = jar_identity(args.jar)
    from hub_material_liquid_route import audited_current_pairs, same_release_proof
    from hub_material_terrain_route import proofs as terrain_proofs, target_for_saved
    safe, static = static_proof(jar, jar_sha, getattr(args, 'static_evidence', None))
    water = same_release_proof(jar, jar_sha, getattr(args, 'water_evidence', None))
    liquid = audited_current_pairs(inventory, audit) if water else {}
    exact, compact, structured, structure_raw, terrain_proof = terrain_proofs(jar, jar_sha, getattr(args, 'suite_log', None))
    terrain = {}
    for raw, entry in audit['raw_states'].items():
        canonical = entry['by_version'].get('5023', {}).get('canonical_state')
        source, target = target_for_saved(raw, exact, compact)
        if target and source == canonical:
            terrain[raw] = target
    counts, holds, examples, ready = classify(inventory, audit, catalogue(jar), safe, liquid, terrain, structured)
    targets = {k: (v, policy) for data, policy in ((safe, 'inert_dry'), (liquid, 'literal_water'),
               (terrain, 'proved_terrain'), (structured, 'structured')) for k, v in data.items()}
    return {'schema': PLAN_SCHEMA, 'world': world.as_posix(), 'dimension': HUB, 'purpose': 'read_only_plan',
            'source_manifest_sha256': source_sha, 'world_tree_sha256': tree_sha(files),
            'inventory_sha256': inv_sha, 'audit_sha256': audit_sha, 'pack_sha256': assets.PACK_SHA, 'jar_sha256': jar_sha,
            'counts': counts, 'held': holds, 'held_examples': examples, 'static_proof': static, 'liquid_proof': water,
            'terrain_proof': terrain_proof, 'structured_receipt': strict_json(structure_raw) if structure_raw else None,
            'modern_regions': {name: entry['external_chunks'] for name, entry in inventory['regions'].items()
                               if entry.get('data_versions', {}).get('5023', 0)},
            'rules': {k: {'target': targets[k][0], 'policy': targets[k][1], 'cells': n} for k, n in sorted(ready.items())},
            'complete': not holds, 'promotion_authorized': False}


def plan_world(args):
    world, source, source_sha = open_candidate(args.world)
    output = artifact(args.output, fresh=True)
    with session_lock(world, False) as lock:
        files = bound_tree(world, source, source_sha, lock)
        report = make_plan(world, source_sha, files, args)
        preview = {}
        for _ in edits_for(world, files, report, preview):
            pass
        report['preview'] = preview
        if any(preview['held'].values()):
            report['complete'] = False
        if hash_tree(world) != files:
            raise ValueError('Candidate changed during plan compilation')
        assert_lock(world, lock)
        raw = json_bytes(report)
        new_file(output, raw)
    print(f'Plan SHA-256: {sha(raw)}; {report["counts"]}; holds: {report["held"]}; '
          f'dry-run admits {sum(preview["eligible_cells"].values()):,} across {len(preview["regions"])} regions; {output}')


def edits_for(world, before, report, preview, expected=None):
    from assemble_hub_material_structured_proof import StructuredRoute, receipt_bytes
    from hub_material_batch_writer import Rule, transform_chunk
    from plan_hub_material_water import transform as transform_water
    rules = {k: Rule(target=v['target'], policy=v['policy']) for k, v in report['rules'].items()
             if v['policy'] in ('inert_dry', 'proved_terrain')}
    mechanical = {k: v['target'] for k, v in report['rules'].items() if v['policy'] == 'structured'}
    route = None
    if mechanical:
        data = receipt_bytes(report['structured_receipt'])
        route = StructuredRoute(data, proof_sha256=report['terrain_proof']['structured_receipt_sha256'],
                                jar_sha256=report['jar_sha256'], rules=mechanical)
    liquid = {k: {'observed': 0, 'planned': 0, 'retained': Counter()} for k, v in report['rules'].items()
              if v['policy'] == 'literal_water'}
    water_observed = Counter()
    required = {k: v['cells'] for k, v in report['rules'].items()}
    observed, changed, held, regions = Counter(), Counter(), Counter(), {}
    if not required:
        preview.update({'eligible_cells': {}, 'held': {}, 'regions': {}})
        return
    directory = region_directory(world)
    initial = anvil_snapshot(directory)
    references = {}
    tokens = tuple(k.partition('[')[0].encode('ascii') for k in rules)
    mechanical_tokens = tuple(sorted({k.partition('[')[0].encode('ascii') for k in mechanical}))

    def tally(row, selected):
        if row['data_version'] == 5023:
            observed.update({key: value for key, value in row['observed'].items() if key in selected})
            for key, reasons in row['retained'].items():
                if key in selected:
                    held.update(reasons)
        changed.update(row['changed'])

    modern_regions = report['modern_regions']
    if any(name not in initial or not REGION.fullmatch(name) for name in modern_regions):
        raise ValueError('Modern region list is not a subset of the current frozen snapshot')
    for ordinal, name in enumerate(sorted(modern_regions), 1):
        locked_path = CheckedRegionPath(directory / name, initial, references)
        region = Region(locked_path)
        if region.errors:
            raise ValueError(f'Malformed region: {name}')
        updates, slots = {}, {}
        for slot, chunk in region.chunks.items():
            raw = chunk.payload(locked_path)
            dry, may_have_water = any(token in raw for token in tokens), bool(liquid and b'minecraft:water' in raw)
            has_structure = route is not None and any(token in raw for token in mechanical_tokens)
            if not (dry or may_have_water or has_structure):
                continue
            updated, static_edits, structure = None, [], None
            if dry:
                updated, row = transform_chunk(raw, chunk.position, external=chunk.external, rules=rules, native_ticks=True)
                tally(row, rules)
                static_edits = row['edits']
            if has_structure:
                mechanical_after, row, proof = route.preview(updated or raw, chunk.position, external=chunk.external)
                tally(row, mechanical)
                structure = {'proof': proof, 'edits': row['edits'], 'door_pairs': row['door_pairs']}
                if mechanical_after is not None:
                    updated = mechanical_after
            water_cells, native_fluid_ticks = {}, 0
            if may_have_water:
                liquid_after, water_cells, native_fluid_ticks = transform_water(
                    updated or raw, chunk.position, chunk.external, water_observed, liquid)
                updated = liquid_after if liquid_after is not None else updated
                changed.update(water_cells)
            if updated is not None:
                updates[slot] = updated
                slots[str(slot)] = {'position': list(chunk.position), 'before_sha256': sha(raw),
                                    'after_sha256': sha(updated), 'edits': static_edits, 'structured': structure,
                                    'literal_water_cells': dict(water_cells), 'native_fluid_ticks_preserved': native_fluid_ticks}
        if updates:
            image = region.rebuild(updates)
            region.verify_replacement(Region(locked_path, raw=image), updates)
            signature = {'before_sha256': initial[name]['sha256'], 'after_sha256': sha(image),
                         'positions_sha256': sha(json_bytes(slots)), 'changed_chunks': len(slots)}
            regions[name] = signature
            if expected is not None and expected['regions'].get(name) != signature:
                raise ValueError(f'Region differs from the approved dry-run: {name}')
            yield Edit(HUB_REGION + name, region.data, image, slots)
        if ordinal == 1 or ordinal % 40 == 0:
            print(f'{ordinal}/{len(modern_regions)} regions containing current chunks checked', flush=True)
    observed.update({state: count for (version, state), count in water_observed.items() if version == 5023})
    for state, outcome in liquid.items():
        if outcome['observed'] != observed[state] or outcome['planned'] != changed[state]:
            raise ValueError(f'Literal-water proof counts did not agree at {state}')
        held.update(outcome['retained'])
    if (observed != required or sum(changed.values()) + sum(held.values()) != sum(observed.values())
            or {n for external in modern_regions.values() for n in external} != set(references)
            or anvil_snapshot(directory) != initial or hash_tree(world) != before):
        raise ValueError('Exact dry census, sidecar references, or candidate preimage did not reconcile')
    preview.update({'eligible_cells': dict(changed), 'held': dict(held), 'regions': regions})
    if expected is not None and preview != expected:
        raise ValueError('Recomputed preview does not match the approved whole candidate')


def apply_world(args):
    world, source, source_sha = open_candidate(args.world)
    if (world.parent / TRANSACTION).exists():
        raise ValueError('The isolated copy already has a material write transaction')
    approved, plan_sha = read_document(artifact(args.plan))
    if args.plan_sha256 != plan_sha or not HEX.fullmatch(plan_sha):
        raise ValueError('Explicit plan digest does not match')
    if approved.get('complete') is not True and not args.rehearsal_partial:
        raise ValueError('Plan has blockers; only an explicit partial rehearsal is supported, never production')
    with session_lock(world, False) as lock:
        files = bound_tree(world, source, source_sha, lock)
        current = make_plan(world, source_sha, files, args)
        expected = approved['preview']
        current['complete'] = current['complete'] and not any(expected['held'].values())
        if approved != (current | {'preview': expected}) or not current['rules'] or not expected['eligible_cells']:
            raise ValueError('Plan changed or has no positive same-JAR placement rules')
        receipt = write_regions(world, source_sha, files, edits_for(world, files, current, {}, expected), lock)
    print(f'Applied exact rehearsal rules to {len(receipt["changed_regions"])} regions; never a production permit.')


def normalization_context(world, files):
    from apply_hub172_formal_clone import checked_content, fields, members, saved_nbt
    definition = 'datapacks/arcana_map_registration/data/minecraft/dimension/witchcraft_and_wizardry.json'
    if {name.split('/')[1] for name in files if name.startswith('datapacks/')} != {'arcana_map_registration'}:
        raise ValueError('Cannot prove the active Hub generator when another filesystem datapack may override it')
    packed = checked_content(world / definition, files[definition])
    dimension = strict_json(packed)
    level_raw = checked_content(world / 'level.dat', files['level.dat'])
    data = fields(fields(saved_nbt(level_raw))[b'Data'])
    packs = fields(data[b'DataPacks'])
    active = [tag.value() for tag in members(packs[b'Enabled'], 8)]
    if (dimension.get('type') != 'minecraft:overworld' or dimension['generator']['type'] != 'minecraft:flat'
            or [pack for pack in active if pack.startswith('file/')] != ['file/arcana_map_registration']
            or 'file/arcana_map_registration' in [tag.value() for tag in members(packs[b'Disabled'], 8)]):
        raise ValueError('Native DFU is scoped to the exact enabled flat Hub definition')
    return sha(json_bytes({'dimension': HUB, 'generator': 'minecraft:flat', 'definition_sha256': sha(packed),
                           'level_data_sha256': sha(level_raw), 'active_packs': active}))


def normalize_prepare(args):
    from hub_native_normalization_queue import prepare

    output = artifact(args.output, fresh=True)
    result = prepare(args.world, args.inventory, args.audit, args.checkpoint,
                     inventory_sha256=file_digest(args.inventory), audit_sha256=file_digest(args.audit),
                     max_new_batches=args.max_new_batches,
                     progress=lambda name, part, done: print(
                         f'{name} batch {part + 1}: {done:,} legacy chunks verified', flush=True))
    new_file(output, json_bytes(result))
    print(f'Legacy normalization checkpoint: {result["prepared_old_chunks"]:,}/'
          f'{result["audited_old_chunks"]:,} chunks; {output}')


def normalize_checkpoint(args):
    from hub_native_normalization_queue import checkpoint_edits

    world, source, source_sha = open_candidate(args.world)
    if any((world.parent / journal).exists() for journal in (NORMALIZATION, TRANSACTION)):
        raise ValueError('Checkpoint application requires a fresh offline copy')
    prepared, digest = read_document(artifact(args.receipt))
    if digest != args.receipt_sha256:
        raise ValueError('Checkpoint preparation receipt SHA-256 differs')
    with session_lock(world, False) as lock:
        files = bound_tree(world, source, source_sha, lock)
        inv, inv_sha, audit, audit_sha = matched_inputs(world, source_sha, files, args.inventory, args.audit)
        edits = checkpoint_edits(world, files, source_sha, inv, inv_sha, audit, audit_sha, args.checkpoint, prepared, lock)
        receipt = write_regions(world, source_sha, files, edits, lock, phase='legacy_native_normalized')
    print(f'Applied and read back {len(receipt["changed_regions"])} native-normalized regions in {world}')


def native_edits(world, expected, context, args, regions, approved=None):
    from normalize_hub_legacy_chunks import NativeChunkNormalizer, RawChunk
    from plan_hub_extended import decode_chunk
    directory = region_directory(world)
    before = anvil_snapshot(directory)
    references = {}
    with NativeChunkNormalizer() as native:
        for name in args.region:
            if not REGION.fullmatch(name) or name not in before:
                raise ValueError(f'Not a region in this exact snapshot: {name}')
            path = CheckedRegionPath(directory / name, before, references)
            region = Region(path)
            if region.errors:
                raise ValueError(f'Malformed region: {name}')
            batch = []
            for slot, chunk in sorted(region.chunks.items()):
                raw = chunk.payload(path)
                decoded = decode_chunk(raw, chunk.position)
                if decoded.version == 5023:
                    continue
                if chunk.external:
                    raise ValueError(f'External legacy payload requires a separate typed conversion route: {chunk.position}')
                batch.append(RawChunk(slot, *chunk.position, decoded.version, raw, sha(raw)))
                if len(batch) == args.limit_chunks:
                    break
            if not batch:
                continue
            fixed, proof = native.normalize(batch, context_proof_sha256=context)
            image = region.rebuild(fixed)
            region.verify_replacement(Region(path, raw=image), fixed)
            entry = {'before_sha256': before[name]['sha256'], 'hypothetical_region_sha256': sha(image),
                     'native_legacy_chunks': len(batch), 'native_receipt': proof}
            regions[name] = entry
            if approved is not None and approved.get(name) != entry:
                raise ValueError(f'Native normalization did not reproduce the approved exact region: {name}')
            print(f'{name}: {len(batch)} native old chunks, region round-trip proved', flush=True)
            yield Edit(HUB_REGION + name, region.data, image, {str(row['slot']): row for row in proof['chunks']})
    if (not regions or hash_tree(world) != expected or anvil_snapshot(directory) != before
            or approved is not None and regions != approved):
        raise ValueError('No supported old chunks selected, different proof, or the exact world changed')


def normalize_preview(args):
    world, source, source_sha = open_candidate(args.world)
    if (source['purpose'] != 'rehearsal' or len(set(args.region)) != len(args.region)
            or any((world.parent / journal).exists() for journal in (NORMALIZATION, TRANSACTION))):
        raise ValueError('Native normalization requires a fresh rehearsal with unique selected regions')
    if not 1 <= args.limit_chunks <= 64:
        raise ValueError('Choose 1–64 old chunks per region for the native preview')
    regions = {}
    with session_lock(world, False) as lock:
        expected = bound_tree(world, source, source_sha, lock)
        context = normalization_context(world, expected)
        report = {'schema': 'arcana-hub-legacy-normalization-preview-v1', 'world': world.as_posix(),
                  'world_tree_sha256': tree_sha(expected), 'context_sha256': context,
                  'world_writes': False, 'promotion_authorized': False}
        if args.command == 'normalize-preview':
            output = artifact(args.output, fresh=True)
            for _ in native_edits(world, expected, context, args, regions):
                pass
            assert_lock(world, lock)
            new_file(output, json_bytes(report | {'region_proofs': regions}))
            print(f'Native legacy preview: {output}; original terrain was not written')
        else:
            approved, approved_sha = read_document(artifact(args.preview))
            if args.preview_sha256 != approved_sha or approved != (report | {'region_proofs': approved['region_proofs']}):
                raise ValueError('Normalization proof does not match this exact frozen candidate')
            receipt = write_regions(world, source_sha, expected,
                        native_edits(world, expected, context, args, regions, approved['region_proofs']), lock,
                        phase='legacy_native_normalized')
            print(f'Created an isolated engine-normalized control in {len(receipt["changed_regions"])} regions; rescan before planning.')


def rebuild_registry(jar, registry_path, game_log):
    import assemble_hub_native_registry as oracle
    registry, registry_sha = read_document(artifact(registry_path))
    independent(game_log)
    if game_log.absolute().parent != BUILD or game_log.suffix != '.log':
        raise ValueError('Use the exact native GameTest log under build')
    archive = oracle.pinned_bytes(jar, registry['jar_sha256'], 256 * 1024 * 1024, 'Candidate JAR')
    transcript = oracle.pinned_bytes(game_log, registry['suite_log_sha256'], 32 * 1024 * 1024, 'Native log')
    manifest = oracle.MANIFEST.read_bytes()
    measured = oracle.assemble(archive, transcript, manifest, oracle.declared_suite_size(manifest))
    if measured != registry:
        raise ValueError('The actual native transcript does not reproduce the supplied registry')
    return measured, registry_sha


def proved_appearance(inv, inv_sha, audit_sha, jar, jar_sha, registry, registry_sha, *,
                      static_evidence=None, water_evidence=None, suite_log=None):
    from hub_material_liquid_route import same_release_proof
    from hub_material_terrain_route import fill_omitted, proofs as terrain_proofs
    from plan_hub_material_water import TARGET as WATER, exact_states
    from scan_hub_physical import parse_state

    pairs, proof = static_proof(jar, jar_sha, static_evidence)
    states = {}
    for target in pairs.values():
        observed = inv['states'].get(target)
        actual = registry['blocks'].get(target)
        if (not observed or not actual or actual.get('states') != [target]
                or actual.get('codec_roundtrip') is not True
                or actual.get('construction', {}).get('kind') not in ('runtime_map', 'runtime_declaration')
                or set(observed['by_version']) != {'5023'}):
            continue
        witness = {'state': target, 'static_fixture': proof, 'native_registry_sha256': registry_sha}
        states[target] = {'status': 'verified-native', 'cells': observed['cells'],
                          'evidence_sha256': sha(json_bytes(witness)), 'witness': witness}
    liquid = same_release_proof(jar, jar_sha, water_evidence)
    actual = registry['blocks'].get(WATER)
    if liquid is not None and actual and actual.get('codec_roundtrip') is True:
        domain = set(exact_states(WATER))
        if set(actual.get('states', ())) != domain or actual.get('default_state') != WATER + '[level=0]':
            raise ValueError('Independent native registry disagrees with the literal-water fixture')
        for target in sorted(domain | {WATER}):
            observed = inv['states'].get(target)
            if not observed or set(observed['by_version']) != {'5023'}:
                continue
            forms = observed['by_version']['5023']['raw_forms']
            level = target.partition('[level=')[2].removesuffix(']')
            if target == WATER:
                supported = all(row.get('encoding') in ('string', 'wrapped_string') for row in forms)
            else:
                supported = all((row.get('encoding'), row.get('name_key'), row.get('properties_key'), row.get('properties'))
                                == ('compound', 'id', 'properties', [['level', level]]) for row in forms)
            if supported:
                witness = {'state': target, 'literal_water_fixture': liquid, 'native_registry_sha256': registry_sha}
                states[target] = {'status': 'verified-native', 'cells': observed['cells'],
                                  'evidence_sha256': sha(json_bytes(witness)), 'witness': witness}
    terrain, compact, mechanical, _, terrain_proof = terrain_proofs(jar, jar_sha, suite_log)
    additional = {target: target for target in (*terrain.values(), *mechanical.values())}
    defaults = {target: terrain[source] for source, target in compact.values()}
    targets = set(terrain.values())
    for saved in inv['states']:
        block = saved.partition('[')[0]
        if block in defaults:
            canonical = fill_omitted(saved, defaults[block])
            if canonical in targets:
                additional[saved] = canonical
    for target, canonical in additional.items():
        observed = inv['states'].get(target)
        actual = registry['blocks'].get(target.partition('[')[0], {})
        if (not observed or set(observed['by_version']) != {'5023'} or canonical not in actual.get('states', ())
                or actual.get('codec_roundtrip') is not True
                or actual.get('construction', {}).get('kind') not in ('runtime_map', 'runtime_declaration')):
            continue
        _, block, properties = parse_state(target)
        forms = observed['by_version']['5023']['raw_forms']
        supported = all(
            form.get('encoding') in ('string', 'wrapped_string') and parse_state(form['text'])[0] == target
            or form.get('encoding') == 'compound' and form.get('name_key') == 'id' and form.get('name') == block
            and form.get('properties_key') in (('properties',) if properties else (None, 'properties'))
            and dict(form.get('properties', ())) == properties for form in forms)
        if supported:
            witness = {'state': target, 'native_state': canonical, 'terrain_and_structure_fixture': terrain_proof,
                       'native_registry_sha256': registry_sha}
            states[target] = {'status': 'verified-native', 'cells': observed['cells'],
                              'evidence_sha256': sha(json_bytes(witness)), 'witness': witness}
    return {'schema': 'arcana-hub-material-native-coverage-v1', 'inventory_sha256': inv_sha,
            'audit_sha256': audit_sha, 'archive_sha256': assets.PACK_SHA, 'jar_sha256': jar_sha,
            'scope': 'proved dry, literal-water, terrain and structured states only; other aliases require individual evidence',
            'states': states}


def verify_placement_totals(world, source_sha, files, inv, plan_path, before_path):
    plan, plan_sha = read_document(artifact(plan_path))
    before, before_sha = read_document(artifact(before_path))
    receipt, receipt_sha = read_document(world.parent / TRANSACTION / 'receipt.json')
    if (plan['schema'] != PLAN_SCHEMA or plan['world'] != world.as_posix() or plan['inventory_sha256'] != before_sha
            or plan['source_manifest_sha256'] != source_sha or receipt['before_world_sha256'] != plan['world_tree_sha256']
            or receipt['after_world_sha256'] != tree_sha(files) or before['chunks'] != inv['chunks']
            or before['stored_cells'] != inv['stored_cells'] or before['data_versions'] != inv['data_versions']):
        raise ValueError('Post-write inventory or application plan does not match the committed region transaction')
    expected = Counter({(raw, version): part['cells'] for raw, entry in before['states'].items()
                        for version, part in entry['by_version'].items()})
    for raw, count in plan['preview']['eligible_cells'].items():
        expected[raw, '5023'] -= count
        if expected[raw, '5023'] < 0:
            raise ValueError(f'Plan exceeds saved occupancy for {raw}')
        expected[plan['rules'][raw]['target'], '5023'] += count
    actual = Counter({(raw, version): part['cells'] for raw, entry in inv['states'].items()
                      for version, part in entry['by_version'].items()})
    if actual != expected:
        differences = sorted((actual - expected).items())[:8], sorted((expected - actual).items())[:8]
        raise ValueError(f'Independent post-write state census differs from the expected deltas: {differences}')
    return {'changed_cells': sum(plan['preview']['eligible_cells'].values()), 'regions_scanned': len(inv['regions']),
            'chunks_scanned': inv['chunks'], 'before_inventory_sha256': before_sha,
            'plan_sha256': plan_sha, 'transaction_receipt_sha256': receipt_sha}


def verify_world(args):
    world, source, source_sha = open_candidate(args.world)
    native, jar_sha = None, None
    flag = (args.jar, args.registry, args.registry_log, args.appearance_output)
    if any(flag) and not all(flag):
        raise ValueError('Supply --jar, --registry, --registry-log and --appearance-output together')
    if bool(args.plan) != bool(args.before_inventory):
        raise ValueError('Supply both --plan and --before-inventory for independent placement reconciliation')
    coverage_path = artifact(args.coverage_output, fresh=True) if args.coverage_output else None
    with session_lock(world, False) as lock:
        files = bound_tree(world, source, source_sha, lock)
        inv, inv_sha, audit, audit_sha = matched_inputs(world, source_sha, files, args.inventory, args.audit)
        if all(flag):
            jar, jar_sha = jar_identity(args.jar)
            registry, registry_sha = rebuild_registry(jar, args.registry, args.registry_log)
            if registry['jar_sha256'] != jar_sha:
                raise ValueError('Native registry proves a different JAR')
            native = proved_appearance(inv, inv_sha, audit_sha, jar, jar_sha, registry, registry_sha,
                                       static_evidence=args.static_evidence, water_evidence=args.water_evidence,
                                       suite_log=args.suite_log)
        result = coverage_check(audit, inv, assets.verified_input(assets.PACK, assets.PACK_SHA), inv_sha, audit_sha,
                                native=native, jar_digest=jar_sha)
        if args.plan:
            result['placement_reconciliation'] = verify_placement_totals(world, source_sha, files, inv, args.plan,
                                                                         args.before_inventory)
        if hash_tree(world) != files:
            raise ValueError('Candidate changed during verification')
        assert_lock(world, lock)
        if native is not None:
            new_file(artifact(args.appearance_output, fresh=True), json_bytes(native))
        if coverage_path is not None:
            new_file(coverage_path, json_bytes(result))
    print(json_bytes(result).decode('ascii'), end='')
    return int(not result['complete'])


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    init = sub.add_parser('init-rehearsal', help='clone a previously approved disposable test snapshot, not the formal world')
    init.add_argument('--source', type=Path, required=True)
    init.add_argument('--cold-proof', type=Path, required=True)
    sub.add_parser('snapshot-formal', help='take a verified working copy of the stopped Fabric world')
    derive = sub.add_parser('derive-rehearsal', help='fork a committed offline candidate and rebind its reports only if the complete world bytes agree')
    for key in ('world', 'inventory', 'audit', 'new-inventory', 'new-audit'):
        derive.add_argument(f'--{key}', type=Path, required=True)
    prepare = sub.add_parser('normalize-prepare', help='resume the native DataFixer queue on an offline copy')
    for key in ('world', 'inventory', 'audit', 'checkpoint', 'output'):
        prepare.add_argument(f'--{key}', type=Path, required=True)
    prepare.add_argument('--max-new-batches', type=int)
    checkpoint = sub.add_parser('normalize-checkpoint', help='apply a complete verified checkpoint to its offline copy')
    for key in ('world', 'inventory', 'audit', 'checkpoint', 'receipt'):
        checkpoint.add_argument(f'--{key}', type=Path, required=True)
    checkpoint.add_argument('--receipt-sha256', required=True)
    for mode in ('normalize-preview', 'normalize-apply'):
        legacy = sub.add_parser(mode, help='prove or apply native 26.3 CHUNK normalization on an isolated control')
        legacy.add_argument('--world', type=Path, required=True)
        legacy.add_argument('--region', action='append', required=True)
        legacy.add_argument('--limit-chunks', type=int, default=8)
        if mode == 'normalize-preview':
            legacy.add_argument('--output', type=Path, required=True)
        else:
            legacy.add_argument('--preview', type=Path, required=True)
            legacy.add_argument('--preview-sha256', required=True)
    for name in ('scan', 'plan', 'apply', 'verify'):
        child = sub.add_parser(name)
        for key in ('world', 'inventory', 'audit'):
            child.add_argument(f'--{key}', type=Path, required=True)
        if name in ('plan', 'apply'):
            child.add_argument('--jar', type=Path, required=True)
        elif name == 'verify':
            for key in ('jar', 'registry', 'registry-log', 'appearance-output', 'coverage-output', 'plan', 'before-inventory'):
                child.add_argument(f'--{key}', type=Path)
        if name in ('plan', 'apply', 'verify'):
            child.add_argument('--suite-log', type=Path)
            child.add_argument('--static-evidence', type=Path, nargs=3, metavar=('RECEIPT', 'COLD_LOG', 'GAME_LOG'))
            child.add_argument('--water-evidence', type=Path, nargs=4, metavar=('RECEIPT', 'REGISTRY', 'GAME_LOG', 'COLD_LOG'))
        if name == 'plan':
            child.add_argument('--output', type=Path, required=True)
        if name == 'apply':
            child.add_argument('--plan', type=Path, required=True)
            child.add_argument('--plan-sha256', required=True)
            child.add_argument('--rehearsal-partial', action='store_true')
    args = parser.parse_args(argv)
    try:
        if args.command == 'init-rehearsal':
            print(init_rehearsal(args.source, args.cold_proof).as_posix())
        elif args.command == 'snapshot-formal':
            print(snapshot_formal().as_posix())
        elif args.command == 'derive-rehearsal':
            derive_rehearsal(args)
        elif args.command == 'normalize-prepare':
            normalize_prepare(args)
        elif args.command == 'normalize-checkpoint':
            normalize_checkpoint(args)
        elif args.command in ('normalize-preview', 'normalize-apply'):
            normalize_preview(args)
        else:
            function = {'scan': scan_world, 'plan': plan_world, 'apply': apply_world, 'verify': verify_world}[args.command]
            return function(args) or 0
    except (OSError, ValueError, KeyError, RuntimeError, BadZipFile, TypeError) as error:
        parser.exit(1, f'Hub material workflow stopped: {error}\n')
    return 0


if __name__ == '__main__':
    sys.exit(main())
