"""Cold-read, non-executable spawner replacement proposal and 26.3 geometry proof."""

import argparse
import base64
from collections import defaultdict
from functools import reduce
import itertools
import json
import math
from pathlib import Path
import struct
import sys
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from audit_hub_unused_spawners import (BASELINE, EVIDENCE, HUB, PROJECT, checked, classify, digest, evidence_rows,
    fields, members, palette_name, root_bytes, scoped_world, spawner_cells, typed, unchanged_prestate, value)
from migration_codec import Nbt, Region, compound, encode_nbt, string

BUILD = PROJECT / 'build'
AUDIT = BUILD / 'hub16-unused-spawners-audit.json'
JAR = BASELINE.parent / 'mods/arcana-1.6.0.jar'
CACHE = PROJECT / '.gradle/loom-cache/minecraftMaven/net/minecraft'
TARGET = 'arcana:hub_material/spawner_decoration'
IDENTITY = ((1, 0, 0), (0, 1, 0), (0, 0, 1))
CENTER = (.5, .5, .5)
EPS = 1e-8
AXIS = {'x': 0, 'y': 1, 'z': 2}
FACE = {'west': (0, 0), 'east': (0, 1), 'down': (1, 0), 'up': (1, 1), 'north': (2, 0), 'south': (2, 1)}


def f32(x):
    return struct.unpack('>f', struct.pack('>f', x))[0]


SPAWNER_SCALE = f32(f32(.53125) / f32(1.975))


def add(a, b):
    return tuple(x + y for x, y in zip(a, b))


def sub(a, b):
    return tuple(x - y for x, y in zip(a, b))


def mul(a, b):
    return tuple(x * y for x, y in zip(a, b))


def mv(matrix, vector):
    return tuple(sum(mul(row, vector)) for row in matrix)


def cat(left, right):
    a, t = left
    b, u = right
    return tuple(tuple(sum(mul(row, col)) for col in zip(*b)) for row in a), add(mv(a, u), t)


def translate(vector):
    return IDENTITY, vector


def scale(factors):
    return tuple(tuple(factors[i] if j == i else 0 for j in range(3)) for i in range(3)), (0, 0, 0)


def rotate(axis, degrees):
    c, s = math.cos(math.radians(degrees)), math.sin(math.radians(degrees))
    return {'x': ((1, 0, 0), (0, c, -s), (0, s, c)), 'y': ((c, 0, s), (0, 1, 0), (-s, 0, c)),
            'z': ((c, -s, 0), (s, c, 0), (0, 0, 1))}[axis], (0, 0, 0)


def point(matrix, p):
    return add(mv(matrix[0], p), matrix[1])


def preview_matrix(display):
    rotation = display['rotation']
    assert rotation[0] == 90 and rotation[2] == 0 and display['scale'] == [3.333] * 3
    tx, ty, tz = d = tuple(max(-5, min(5, f32(x / 16))) for x in display['translation'])
    base = SPAWNER_SCALE
    item_scale = f32(3.333)
    model_y = f32(-1.501)
    chain = (translate((.5, f32(.4), .5)), translate((0, f32(-.2), 0)), rotate('x', -30), scale((base,) * 3),
             rotate('y', 180), scale((-1, -1, 1)), translate((0, model_y, 0)), translate((-5/16, 2/16, 0)),
             rotate('x', 30), rotate('x', -90), rotate('y', 180), translate((1/16, 2/16, -10/16)),
             translate(d), rotate('x', 90), rotate('y', rotation[1]), scale((item_scale,) * 3), translate((-.5,) * 3))
    total = reduce(cat, chain)
    yaw = (180 + rotation[1]) % 360
    u = model_y + 2/16
    origin = (.5 + base * (-6/16 - tx), f32(.4) + f32(-.2) + base * (-u * math.sqrt(3)/2 - 10/16 + tz),
              .5 + base * (u/2 + 2/16 + ty))
    simplified = reduce(cat, (translate(origin), rotate('y', yaw), scale((base * item_scale,) * 3), translate((-.5,) * 3)))
    assert max(abs(a-b) for r1, r2 in zip(total[0], simplified[0]) for a, b in zip(r1, r2)) < 2e-15
    assert max(abs(a-b) for a, b in zip(total[1], simplified[1])) < 2e-15
    return total, yaw, origin


def normalized_asset(identifier, kind):
    namespace, path = identifier.split(':')
    return f'assets/{namespace}/{kind}/{path}.json'


def model_mesh(model):
    # FaceBakery bakeVertex: pixel -> block units, then CuboidRotation about its own pivot.
    # Source/candidate assets are all local, single-axis cuboids with no parent.
    assert 'parent' not in model and model['elements']
    quads = []
    for index, e in enumerate(model['elements']):
        lo, hi = (tuple(f32(x) / 16 for x in e[key]) for key in ('from', 'to'))
        rotation = e.get('rotation')
        if rotation:
            axis, angle = rotation['axis'], rotation['angle']
            pivot = tuple(f32(x) / 16 for x in rotation['origin'])
            turn = rotate(axis, angle)
            axis_factor = tuple(1 / max(map(abs, col)) for col in zip(*turn[0])) if rotation.get('rescale') else (1, 1, 1)
            elem = reduce(cat, (translate(pivot), turn, scale(axis_factor), translate(tuple(-x for x in pivot))))
        else:
            elem = translate((0, 0, 0))
        for face in e['faces']:
            normal_axis, sign = FACE[face]
            free = [i for i in range(3) if i != normal_axis]
            vertices = []
            for a, b in ((0, 0), (0, 1), (1, 1), (1, 0)):
                idx = {normal_axis: sign, free[0]: a, free[1]: b}
                vertices.append(point(elem, tuple((lo, hi)[idx[i]][i] for i in range(3))))
            quads.append(((index, face), tuple(vertices)))
    return quads


def transform(mesh, matrix):
    return [(key, tuple(point(matrix, p) for p in quad)) for key, quad in mesh]


def bounds(mesh):
    vertices = [p for _, quad in mesh for p in quad]
    return tuple(min(col) for col in zip(*vertices)), tuple(max(col) for col in zip(*vertices))


def clip(poly, axis, border, sign):
    if not poly:
        return []
    out = []
    a = poly[-1]
    for b in poly:
        da, db = (a[axis] - border) * sign, (b[axis] - border) * sign
        if (da >= 0) != (db >= 0):
            t = da / (da - db)
            out.append(tuple(x + t * (y - x) for x, y in zip(a, b)))
        if db >= 0:
            out.append(b)
        a = b
    return out


def has_area(poly):
    if len(poly) < 3:
        return False
    a = poly[0]
    for b, c in zip(poly[1:-1], poly[2:]):
        u, v = sub(b, a), sub(c, a)
        if any(abs(u[i] * v[j] - u[j] * v[i]) > EPS for i, j in ((0, 1), (0, 2), (1, 2))):
            return True
    return False


def footprint(mesh):
    """Cell offsets with nonzero face area in the open cell; ignore shared boundary contact."""
    lo, hi = bounds(mesh)
    out = []
    for cell in itertools.product(*(range(math.floor(a + EPS), math.ceil(b - EPS)) for a, b in zip(lo, hi))):
        for _, poly in mesh:
            for axis, offset in enumerate(cell):
                poly = clip(poly, axis, offset + EPS, 1)
                poly = clip(poly, axis, offset + 1 - EPS, -1)
                if len(poly) < 3:
                    break
            if has_area(poly):
                out.append(cell)
                break
    return out


def collision_witness(row):
    if len(row) < 3:
        raise ValueError('missing native collision catalog row')
    boxes = [tuple(float(t) / 16 for t in s.split(',')) for s in row[2].split(';') if s]
    # A missing strict interior sample proves inequality and survives horizontal rotation.
    cuts = [sorted({0, 1} | {box[i] for box in boxes} | {box[i+3] for box in boxes}) for i in range(3)]
    for p in itertools.product(*[[(a+b)/2 for a, b in zip(cut, cut[1:]) if 0 <= a < b <= 1] for cut in cuts]):
        if not any(all(box[i] < p[i] < box[i+3] for i in range(3)) for box in boxes):
            return p
    return None


def profile_geometry(profile, package):
    next_block = profile['next_real_block_profile']
    item_model_path = next_block['item_geometry']['source']
    state_path = next_block['candidate_blockstate']['source']
    input_hashes = {}

    def read_asset(path, proof=None):
        data = package.read(path)
        input_hashes[path] = digest(data)
        if proof is not None and input_hashes[path] != proof:
            raise ValueError(f'packaged/source resource mismatch: {path}')
        return json.loads(data)

    source = read_asset(item_model_path, next_block['item_geometry']['sha256'])
    item_json = next_block['item_definition']
    item_asset = read_asset(item_json['source'], item_json['sha256'])
    assert item_asset['model']['type'] == 'minecraft:model'
    assert normalized_asset(item_asset['model']['model'], 'models') == item_model_path
    held = source['display']['thirdperson_righthand']
    posed, yaw, transformed_center = preview_matrix(held)
    source_mesh = model_mesh(source)
    mesh = transform(source_mesh, posed)
    posed_bounds = bounds(mesh)
    variants = read_asset(state_path, next_block['candidate_blockstate']['sha256'])['variants']
    catalog_path = 'data/arcana/native_catalog/decorations.tsv'
    catalog_raw = package.read(catalog_path)
    input_hashes[catalog_path] = digest(catalog_raw)
    candidate_id = next_block['candidate_block'].split(':', 1)[1]
    catalog_rows = [line.split('\t')[1:] for line in catalog_raw.decode('utf-8').splitlines()
                    if line.startswith(candidate_id + '\t')]
    if catalog_rows != [next_block['candidate_catalog_row']]:
        raise ValueError(f'packaged/source collision catalog mismatch: {candidate_id}')
    witness = collision_witness(catalog_rows[0])
    checks = {}
    for facing, variant in sorted(variants.items()):
        assert set(variant) <= {'model', 'y'}
        native_path = normalized_asset(variant['model'], 'models')
        native = read_asset(native_path)
        angle = -variant.get('y', 0)
        around_cell = reduce(cat, (translate(CENTER), rotate('y', angle), translate((-.5,) * 3)))
        native_mesh = transform(model_mesh(native), around_cell)
        native_bounds = bounds(native_mesh)
        deltas = tuple(sub(a, b) for a, b in zip(posed_bounds, native_bounds))
        coincident = max(abs(d) for dim in deltas for d in dim) <= 1e-5
        same_elements = source['elements'] == native['elements']
        residual = None
        if same_elements:
            pairs = zip(mesh, native_mesh, strict=True)
            residual = max(abs(x-y) for (ka, a), (kb, b) in pairs if ka == kb for pa, pb in zip(a, b)
                           for x, y in zip(pa, pb))
        checks[facing] = {'candidate_model': variant['model'], 'json_y': variant.get('y', 0),
            'static_mesh_bounds': native_bounds, 'preview_minus_static_min_and_max': deltas,
            'bounds_equal_to_1e-5': coincident, 'same_authored_elements_before_transform': same_elements,
            'same_textures': source['textures'] == native['textures'], 'max_indexed_vertex_coordinate_delta': residual,
            'exact_equivalence': False if not coincident or witness is not None else None}
    if any(x['exact_equivalence'] is not False for x in checks.values()):
        raise ValueError('numeric comparison no longer disproves all candidate states')
    return {'source_legacy_model': profile['slots'][0]['legacy_model'], 'native_item': profile['slots'][0]['native_item'],
        'preview_item_model': profile['slots'][0]['native_item_model'], 'count': profile['count'],
        'native_model_assets_sha256': input_hashes, 'held_transform_pixels': held,
        'static_affine_rows_3x4_for_unposed_baked_item_vertex': [(*r, t) for r, t in zip(*posed)],
        'static_center_in_original_cell': transformed_center, 'static_yaw_right_handed_degrees': yaw,
        'static_uniform_scale': SPAWNER_SCALE * f32(3.333), 'preview_quad_count': len(mesh),
        'preview_mesh_bounds_relative_to_cage': posed_bounds, 'preview_mesh_area_cells_relative_to_cage': footprint(mesh),
        'native_candidate_block': next_block['candidate_block'], 'candidate_north_collision_gap_witness': witness,
        'native_facings': checks, 'same_cell_exact_existing_equivalent': False}


def target_block_entity(source_be, native_stack):
    coords = fields(source_be)
    stack = fields(native_stack)
    comp = fields(stack.get(b'components'))
    keys = {b'item': stack.get(b'id'), b'model': comp.get(b'minecraft:item_model'), b'damage': comp.get(b'minecraft:damage')}
    if tuple(tag.kind if tag else None for tag in keys.values()) != (8, 8, 3):
        raise ValueError('target expects String item, String model and Int damage')
    xyz = {key: coords.get(key) for key in (b'x', b'y', b'z')}
    if any(tag is None or tag.kind != 3 for tag in xyz.values()):
        raise ValueError('target expects three Int coordinates')
    return compound({b'id': string(TARGET), **xyz, b'preview': compound(keys)})


def source_records(world, source_audit, package):
    evidence_bytes = EVIDENCE.read_bytes()
    expected = evidence_rows(evidence_bytes)
    if digest(evidence_bytes) != source_audit['inputs']['evidence_sha256']:
        raise ValueError('nominated evidence changed since audit')
    mapping = package.read('arcana/hub-decoration-map.json')
    if digest(mapping) != source_audit['inputs']['native_item_map_sha256']:
        raise ValueError('packaged Arcana item map differs from audited item map')
    item_map = json.loads(mapping)['items']
    wanted = defaultdict(dict)
    expected_manifest = {row['path']: row['sha256'] for row in source_audit['region_input_manifest']}
    for audited in source_audit['inventory']:
        pos = tuple(audited['xyz'])
        x, y, z = pos
        cx, cz = x//16, z//16
        if pos in wanted[cx, cz] or audited['classification'] != 'verified_visual_keep' or audited['profile'] is None:
            raise ValueError(f'non-unique or not positively verified as decorative: {pos}')
        wanted[cx, cz][pos] = audited
    result = []
    regions = defaultdict(list)
    for cx, cz in wanted:
        regions[cx//32, cz//32].append((cx, cz))
    for (rx, rz), chunks in sorted(regions.items()):
        path = checked(world / f'dimensions/minecraft/witchcraft_and_wizardry/region/r.{rx}.{rz}.mca', world)
        rel = path.relative_to(world).as_posix()
        region = Region(path)
        region_hash = digest(region.data)
        if region.errors or expected_manifest.get(rel) != region_hash:
            raise ValueError(f'Anvil region not identical to audit: {rel}')
        for cx, cz in sorted(chunks):
            slot = cx % 32 + (cz % 32) * 32
            chunk = region.chunks[slot]
            if chunk.external:
                raise ValueError('excludes external chunks from exact patch proposal')
            raw = chunk.payload(path)
            chunk_hash = digest(raw)
            header, doc = Nbt(raw).root()
            if encode_nbt((header, doc)) != raw:
                raise ValueError(f'unexpected lossy typed roundtrip: {cx},{cz}')
            entries = fields(doc)
            if tuple(value(entries.get(k), 3) for k in (b'xPos', b'zPos', b'DataVersion')) != (cx, cz, 5023):
                raise ValueError(f'wrong exact 26.3 chunk root: {cx},{cz}')
            chunk_wanted = wanted[cx, cz]
            actual = spawner_cells(members(entries[b'sections'], 10), cx, cz, chunk_wanted)
            bes = defaultdict(list)
            for be in members(entries[b'block_entities'], 10):
                coords = (fields(be).get(k) for k in (b'x', b'y', b'z'))
                p = tuple(t.value() if t and t.kind in (1, 2, 3, 4) else None for t in coords)
                if p in chunk_wanted:
                    bes[p].append(be)
            for pos, audited in sorted(chunk_wanted.items()):
                state, block_entities = actual.get(pos), bes[pos]
                prestate = unchanged_prestate(pos, state, block_entities)
                profile_id = audited['profile']
                if classify(pos, state, block_entities, expected[pos], item_map)[0] != 'verified_visual_keep' or (
                    audited['prestate_sha256'] != prestate or audited['region'] != rel or audited['chunk'] != [cx, cz]):
                    raise ValueError(f'changed, misbound or no longer verified source: {pos}')
                be = block_entities[0]
                spawn = fields(fields(be)[b'SpawnData'])[b'entity']
                stack = fields(fields(spawn)[b'equipment'])[b'mainhand']
                template = source_audit['replacement_profiles'][profile_id]
                if template['slots'][0]['typed_spawn_payload_sha256'] != digest(root_bytes(fields(be)[b'SpawnData'])):
                    raise ValueError(f'profile guard mismatch: {pos}')
                original = encode_nbt((b'', compound({b'palette_entry': state, b'block_entity': be})))
                target = target_block_entity(be, stack)
                target_nbt = encode_nbt((b'', target))
                if Nbt(original).root()[1].data[b'block_entity'] != be or Nbt(target_nbt).root()[1] != target:
                    raise ValueError(f'typed proposal roundtrip failed: {pos}')
                result.append({'xyz': pos, 'dimension': HUB, 'region': rel, 'region_sha256': region_hash, 'chunk': (cx, cz),
                    'chunk_slot': slot, 'chunk_raw_nbt_sha256': chunk_hash, 'profile': profile_id,
                    'source_block_state': palette_name(state), 'source_block_entity_count': len(block_entities),
                    'source_prestate_sha256': prestate, 'exact_source_state_and_be_nbt_base64': base64.b64encode(original).decode('ascii'),
                    'source_preview_stack_nbt_sha256': digest(root_bytes(stack)), 'known_command_signals': audited['command_signals'],
                    'planned_action': 'replace_source_cell_in_place_no_adjacent_writes',
                    'target': {'block': TARGET, 'properties': {}, 'typed_block_entity': typed(target),
                               'block_entity_nbt_base64': base64.b64encode(target_nbt).decode('ascii'),
                               'block_entity_nbt_sha256': digest(target_nbt)},
                    'authorization': 'proposal_only_pinned_target_artifact_and_preview_parity_unverified'})
    if {tuple(row['xyz']) for row in result} != expected.keys():
        raise ValueError('candidate coverage differs from exact historical coordinate set')
    return sorted(result, key=lambda row: row['xyz'])


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--report', required=True, type=Path)
    args = cli.parse_args()
    output = args.report.resolve()
    if output.parent != BUILD or output.suffix != '.json' or output.exists() or args.report.is_symlink():
        cli.error('require a new .json directly in Arcana Fabric build')
    world = scoped_world(BASELINE)
    audit_bytes = AUDIT.read_bytes()
    audit = json.loads(audit_bytes)
    if (audit['schema'] != 'arcana-hub-unused-spawners-audit-v1' or Path(audit['world']) != world or
        not audit['hub_inventory_complete'] or audit['scan_errors'] or audit['counts']['proven_redundant'] != 0):
        cli.error('require the completed, unchanged 1.6 offline audit')
    with ZipFile(checked(JAR, BASELINE.parent)) as package:
        if any(p.startswith('assets/minecraft/') and 'spawner' in p for p in package.namelist()):
            raise ValueError('offline Arcana package overrides spawner assets')
        profiles = {k: profile_geometry(v, package) for k, v in audit['replacement_profiles'].items()}
        rows = source_records(world, audit, package)
    if (len(profiles), len(rows), sum(p['count'] for p in profiles.values())) != (36, 501, 501):
        raise ValueError('unexpected profile/coordinate coverage of nominated snapshot')
    prototype_id = max(profiles, key=lambda key: profiles[key]['count'])
    prototype = profiles[prototype_id]
    if prototype['source_legacy_model'] != 'arcana:floo/custom/statues/knight90' or prototype['count'] != 123:
        raise ValueError('prototype is not the repeated knight90')
    for row in rows:
        row['posed_mesh_area_cells_world'] = [add(row['xyz'], delta) for delta in profiles[row['profile']]['preview_mesh_area_cells_relative_to_cage']]
    receipt = {'schema': 'arcana-hub-spawner-read-only-replacement-proposal-v1', 'world': str(world), 'world_writes': 0,
        'deletions_authorized': 0, 'source_coordinates_verified': len(rows), 'replacement_candidates': len(rows),
        'replacement_authorized': 0, 'apply_supported': False, 'exact_existing_native_blocks': 0,
        'source_audit': {'path': str(AUDIT), 'sha256': digest(audit_bytes)},
        'known_use_limits': {'unresolved_function_references': audit['known_uses_and_commands']['unresolved_function_references'],
            'commands_screened': audit['known_uses_and_commands']['stored_and_function_command_count'],
            'positions_with_proximity_signals': audit['known_uses_and_commands']['positions_with_command_signals'],
            'meaning': 'No semantic proof against a dynamic block query or legacy plugin/region use.'},
        'native_comparison_summary': {'profile_facing_pairs': sum(len(p['native_facings']) for p in profiles.values()),
            'candidate_registry_ids': sorted({p['native_candidate_block'] for p in profiles.values()}),
            'minimum_absolute_top_height_difference_blocks': min(abs(f['preview_minus_static_min_and_max'][1][1])
                for p in profiles.values() for f in p['native_facings'].values())},
        'exact_source_coverage': {'positions': len(rows), 'chunks': len({row['chunk'] for row in rows}),
            'regions': len({row['region'] for row in rows})},
        'offline_arcana_1_6_assets': {'path': str(JAR), 'sha256': digest(JAR.read_bytes())},
        '26_3_bytecode': {side: {'path': str(p), 'sha256': digest(p.read_bytes())}
            for side in ('clientOnly', 'common') for p in [next(CACHE.glob(f'minecraft-{side}-*/26.3/*.jar'))]},
        'method': {'coordinates': 'Local block units, +Y up; affine rows multiply unposed baked item vertices (before ItemTransform centering).',
            'precision': 'Model evaluation in double using selected Java float input constants; bounds tolerance 1e-5 blocks, not pixel comparison.',
            'render': 'SpawnerRenderer -> TrialSpawnerRenderer.extractSpawnerData -> EntityRenderDispatcher -> ArmorStandRenderer/LivingEntityRenderer -> ArmorStandModel/HumanoidModel/ModelPart -> ItemInHandLayer -> ItemTransform / existing baked cuboid quads.',
            'spin': 'Range zero and strict distanceSquared < rangeSquared imply no spin update at or after a cold load.',
            'arm': {'model_pivot_pixels': [-5, 2, 0], 'pose_xyz_degrees': [30, 0, 0],
                'held_layer_rotations': ['Rx(-90)', 'Ry(180)'], 'held_layer_offset_pixels': [1, 2, -10]},
            'matrix_chain': 'T(.5,.4,.5)·T(0,-.2,0)·Rx(-30)·S(0.53125f/1.975f)·Ry(180)·S(-1,-1,1)·T(0,-1.501,0)·T(-5/16,2/16,0)·Rx(30)·Rx(-90)·Ry(180)·T(1/16,2/16,-10/16)·T(display.translation/16)·Rx(90)·Ry(display.rotation.y)·S(display.scale)·T(-.5,-.5,-.5)',
            'cage_shell': 'Stock minecraft:block/spawner -> cube_all_inner_faces, separate from the item; 1.6 JAR has no spawner resource override. Target intentionally omits cage visuals, not statue/furniture geometry. Conservative collision/outline is the unchanged source full unit cell; no adjacent writes.',
            'footprint': 'Per-profile mesh faces clipped against cell interiors, no opacity/neighbor occlusion test; old cage collision remains only at anchor. Never infer any adjacent writes.'},
        'prototype': {'profile_id': prototype_id, 'method': 'In-memory transformed authored faces and clipped footprint; no model or Java assets emitted.',
            'example_xyz': audit['replacement_profiles'][prototype_id]['example_xyz']},
        'target_gate': {'block_id': TARGET, 'block_properties': {}, 'block_entity_id': TARGET,
            'target_be_fields': {'id': 'String', 'x': 'Int', 'y': 'Int', 'z': 'Int',
                                 'preview': {'item': 'String', 'model': 'String', 'damage': 'Int'}},
            'accepted_target_jar_sha256': None,
            'required_before_any_apply': ['Bind exact registered target block/BE and typed payload contract to a pinned artifact.',
                'Prove item render position, assets, culling and lighting plus intentional omission of cage visuals; conservatively preserve full source-cell collision. No preview entity added to the world.',
                'Validate known command/region use and review deliberate source-block behavior differences separately.',
                'Use a marked fresh offline stage only; match data version, exact source scope, raw chunk/cell hashes and typed BE.',
                'In a transaction preserve unrelated palettes/indices/ticks/BEs, write only mapped anchor cells, and re-read target typed tags, actual states and unchanged neighboring blocks/entity stores.']},
        'profiles': profiles, 'coordinate_proposals': rows}
    with output.open('x', encoding='utf-8', newline='\n') as stream:
        json.dump(receipt, stream, indent=2, allow_nan=False)
        stream.write('\n')
    print(f'{len(rows)} guarded source coordinates; {len(profiles)} profiles; 0 exact native equivalents')
    print(f'knight90 prototype at {receipt["prototype"]["example_xyz"]}: {prototype["preview_mesh_bounds_relative_to_cage"]}')
    print(str(output))


if __name__ == '__main__':
    main()
