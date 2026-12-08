"""Rebind the literal-water runtime proof to a fresh exact appearance audit."""

from pathlib import Path
from zipfile import ZipFile

import build_hub_material_assets as assets
import plan_hub_material_water as native
from hub_material_workflow import BUILD, sha, read_document

RELEASE_PROOF = BUILD / 'hub-material-workflow-water-172-proof.json'
REGISTRY = BUILD / 'hub-material-workflow-water-172-registry.json'
GAME = BUILD / 'hub-material-workflow-water-172-game.log'
COLD = BUILD / 'hub-material-workflow-water-172-cold.log'
SPRITES = ('water_still.png', 'water_still.png.mcmeta', 'water_flow.png', 'water_flow.png.mcmeta', 'water_overlay.png')


def same_release_proof(jar: Path, jar_sha: str, evidence=None):
    release_proof, registry_path, game, cold = (
        path.absolute() for path in (evidence or (RELEASE_PROOF, REGISTRY, GAME, COLD)))
    if evidence is None and not release_proof.is_file():
        return None
    proof, proof_sha = read_document(release_proof)
    if proof['jar_sha256'] != jar_sha:
        if evidence is not None:
            raise ValueError('Explicit liquid proof belongs to a different JAR')
        return None
    if (proof['schema'], proof['minecraft'], proof['data_version']) != (native.PROOF_SCHEMA, '26.3', 5023):
        raise ValueError('Unexpected same-JAR literal-water proof version')
    registry, registry_sha = read_document(registry_path)
    if registry_sha != proof['target_registry_sha256'] or proof['game_test_log_sha256'] == proof['cold_reopen_log_sha256']:
        raise ValueError('Native registry or independent water log hash differs')
    native.new_registry(registry, jar_sha)
    native.verify_log(game, 'game_test', proof['game_test_log_sha256'], jar_sha)
    native.verify_log(cold, 'cold_reopen', proof['cold_reopen_log_sha256'], jar_sha)
    assets.verified_input(assets.PACK, assets.PACK_SHA)
    with ZipFile(jar) as package, ZipFile(assets.PACK) as pack:
        mapping = package.read(native.MAP_ENTRY)
        if sha(mapping) != proof['map_sha256'] or native.decode_json(mapping) != {'sources': {native.SOURCE: native.TARGET}}:
            raise ValueError('Packaged water registration does not match the native proof')
        copies = {}
        for leaf in SPRITES:
            actual = package.read(f'assets/arcana/textures/block/hub_material_fluid/{leaf}')
            expected = pack.read(f'assets/minecraft/textures/block/{leaf}')
            if actual != expected:
                raise ValueError(f'Packaged private water sprite or metadata differs: {leaf}')
            copies[leaf] = sha(actual)
    return {'scope': 'current literal water only; no wet hosts or bubble/water-plant replacements',
            'proof_sha256': proof_sha, 'jar_sha256': jar_sha, 'target_registry_sha256': registry_sha,
            'game_test_log_sha256': proof['game_test_log_sha256'], 'cold_reopen_log_sha256': proof['cold_reopen_log_sha256'],
            'exact_private_sprites': copies}


def audited_current_pairs(inventory, audit):
    pairs = {}
    expected_sprites = [(f'minecraft:block/water_{name}', role, 'changed') for name, role in (
        ('still', 'still'), ('flow', 'flowing'), ('overlay', 'neighbor-overlay'))]
    for raw, entry in inventory['states'].items():
        if not native.water_name(raw) or '5023' not in entry['by_version']:
            continue
        row = entry['by_version']['5023']
        if raw not in native.RAW_LEVELS or entry['scope'] != 'minecraft':
            raise ValueError(f'Unknown current literal water form: {raw}')
        classification = audit['raw_states'][raw]['by_version']['5023']
        canonical = native.exact_states(native.SOURCE)[native.RAW_LEVELS[raw]]
        rendered = audit['states'][canonical]
        proof = audit['proofs'][rendered['proof']]
        if (classification['status'] != 'native-render' or rendered['status'] != 'native-render'
                or classification['canonical_state'] != canonical or classification['cells'] != row['cells']
                or proof['has_block_entity'] is not False or proof['native_direct_touch'] is not True
                or proof['native_direct_unresolved'] is not False or len(proof['native']) != 1):
            raise ValueError(f'Fresh audit does not prove exact current liquid context: {raw}')
        effect = audit['native_proofs'][proof['native'][0]]
        if ((effect['type'], effect['fluid'], effect['direct_effect']) != ('fluid-tessellator', 'water', 'changed')
                or [(d['resource'], d['role'], d['status']) for d in effect['dependencies']] != expected_sprites):
            raise ValueError('Fresh audit lacks exact still/flow/overlay sprite provenance')
        pairs[raw] = native.counterpart(raw)
    return pairs
