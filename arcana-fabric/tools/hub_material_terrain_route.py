"""Bind explicit terrain, hopper and spruce-door previews to actual native and visual evidence."""

from zipfile import ZipFile

import assemble_hub_native_registry as oracle
import assemble_hub_material_structured_proof as structured
import build_hub_material_assets as assets
from hub_material_batch_writer import ADDITIONAL_DRY_TERRAIN, TERRAIN
from hub_material_workflow import BUILD, json_bytes, sha, strict_json
from scan_hub_physical import canonical, parse_state
from verify_hub_material_coverage import digest

TRANSCRIPT = BUILD / 'hub-material-terrain-and-structured-172-b.log'
TRANSCRIPT_SHA = '45c1de52ed7999fcd62ce2a6c9d3831fb508fca3b6c891dd07c22afc7120e5d8'
TESTED_JAR = '576585e3af68271b2513fbb5e9c5663e9fd02c4b237b1ef2407fb4e7a0573760'
MARKER = '[STDOUT]: ARCANA_HUB_NATIVE_TERRAIN_PAIR '
END = '[STDOUT]: ARCANA_HUB_NATIVE_TERRAIN_OK '


def base(state):
    return state.partition('[')[0]


def fill_omitted(state, default):
    _, name, saved = parse_state(state)
    _, _, defaults = parse_state(default)
    return canonical(name, defaults | saved)


def target_for_saved(raw, exact, compact):
    if raw in exact:
        return raw, exact[raw]
    name = base(raw)
    if name in compact:
        default, target = compact[name]
        full = fill_omitted(raw, default)
        if full in exact:
            return full, target + raw[len(name):]
    return None, None


def appearance_closure(jar, registry, pairs):
    mapping = {base(source): base(target) for source, target in pairs.items()}
    assets.verified_input(assets.PACK, assets.PACK_SHA)
    assets.verified_input(assets.CLIENT, assets.CLIENT_SHA)
    with ZipFile(assets.PACK) as pack, ZipFile(assets.CLIENT) as vanilla, ZipFile(jar) as package:
        files, _, receipt = assets.compile_assets(pack, vanilla, mapping, registry)
        files = {name: content for name, content in files.items()
                 if name.startswith('assets/arcana/') and not name.startswith(assets.LANG + '/')}
        for name, content in files.items():
            if package.read(name) != content:
                raise ValueError(f'The exact packaged terrain asset differs from the archived closure: {name}')
        for source, row in receipt['blocks'].items():
            if set(row['vanilla_fallback_states']) & pairs.keys():
                raise ValueError(f'Exact terrain state fell back to an unproved asset: {source}')
    return sha(json_bytes({name: sha(content) for name, content in files.items()}))


def proofs(jar, jar_sha, suite_log=None):
    if suite_log is None:
        if jar_sha != TESTED_JAR or not TRANSCRIPT.is_file():
            return {}, {}, {}, None, None
        suite_log, suite_sha = TRANSCRIPT, TRANSCRIPT_SHA
    else:
        suite_log = suite_log.absolute()
        suite_sha = digest(suite_log)
    archive = oracle.pinned_bytes(jar, jar_sha, 256 * 1024 * 1024, 'Candidate JAR')
    log = oracle.pinned_bytes(suite_log, suite_sha, 32 * 1024 * 1024, 'Terrain and structured native log')
    manifest = oracle.MANIFEST.read_bytes()
    count = oracle.declared_suite_size(manifest)
    observed = oracle.assemble(archive, log, manifest, count)
    evidence = structured.assemble(archive, log, manifest, count, jar_sha256=jar_sha, suite_log_sha256=suite_sha)
    evidence_raw = structured.receipt_bytes(evidence)
    mechanical = structured.certified_rules(evidence_raw, proof_sha256=sha(evidence_raw), jar_sha256=jar_sha)
    text = log.decode('utf-8').splitlines()
    raw_pairs = [line.split(MARKER, 1)[1].split() for line in text if MARKER in line]
    if (any(len(pair) != 2 for pair in raw_pairs) or len(dict(raw_pairs)) != len(raw_pairs)
            or [line.split(END, 1)[1] for line in text if END in line] != [str(len(raw_pairs))]):
        raise ValueError('Incomplete or duplicate native terrain witness')
    pairs = dict(raw_pairs)
    vanilla = strict_json(assets.STATES.read_bytes())['blocks']
    domain = {base(state) for state in pairs}
    if domain not in (TERRAIN, TERRAIN | ADDITIONAL_DRY_TERRAIN) or set(pairs) != {
            state for name in domain for state in vanilla[name]['states'] if 'waterlogged=true' not in state}:
        raise ValueError('Terrain fixture omitted a canonical vanilla state')
    compact = {}
    for source, target in pairs.items():
        old, new = base(source), base(target)
        row = observed['blocks'][new]
        if (new != assets.PREFIX + old.split(':')[1] or source[len(old):] != target[len(new):]
                or row.get('codec_roundtrip') is not True or target not in row['states']):
            raise ValueError(f'Terrain output does not retain its full original shape: {source}')
        if source == vanilla[old]['default_state'] and target == row['default_state']:
            compact[old] = (source, new)
    visual = appearance_closure(jar, vanilla, pairs | mechanical)
    return pairs, compact, mechanical, evidence_raw, {'jar_sha256': jar_sha, 'suite_log_sha256': suite_sha,
            'structured_receipt_sha256': sha(evidence_raw), 'exact_asset_closure_sha256': visual,
            'scope': 'exact native terrain, typed hopper and paired spruce door only'}
