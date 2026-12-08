"""Join same-JAR native fixtures to the modern structured migration routes.

Inputs are caller-pinned snapshots. No world, process, manifest, or output file
is opened by this module. Native state certification is not an appearance or
promotion receipt: the caller still chooses the exact audited states to allow.
"""

from itertools import product

from assemble_hub_material_water_proof import RUNNER, STDO
from assemble_hub_native_registry import CODEC, ENTRYPOINT as REGISTRY_ENTRYPOINT, SHA, assemble as native_registry
from hub_material_structured_routes import transform_chunk
from plan_hub_hopper_door_samples import DOOR, DOMAINS, HOPPER, TARGETS, VERSION
from plan_hub_material_static import decode_json, digest, stable_json
from scan_hub_physical import canonical

SCHEMA = 'arcana-hub-material-structured-native-v1'
CHUNK_SCHEMA = 'arcana-hub-material-structured-chunk-v1'
PREFIX = 'ARCANA_HUB_MATERIAL_STRUCTURED_NATIVE '
ENTRYPOINT = 'dev.mcharry.arcana.decor.material.HubMaterialStructuredGameTests'
CONSTRUCTION = {
    HOPPER: ('arcana/hub-material-tiles-map.json', 'runtime_declaration', 'HopperBlock'),
    DOOR: ('arcana/hub-material-blocks-map.json', 'runtime_map', 'DoorBlock'),
}
CHECKS = {'hopper_typed_save_load_resaves': 20, 'hopper_cooldown_native_transfer': True,
          'door_placed_coherent_groups': 32, 'door_manual_redstone_and_break': True}


def pin(raw, expected, label):
    if not isinstance(raw, bytes) or not isinstance(expected, str) or not SHA.fullmatch(expected) or digest(raw) != expected:
        raise ValueError(f'{label} does not match its independent SHA-256 pin')


def expected_product(source):
    domains = DOMAINS[source]
    keys = sorted(domains)
    return {canonical(source, props): canonical(TARGETS[source], props)
            for vals in product(*(sorted(domains[key]) for key in keys))
            for props in (dict(zip(keys, vals)),)}


def _observation(observed, jar_sha256, arcana_version):
    expected = dict(minecraft='26.3', data_version=VERSION, jar_sha256=jar_sha256, arcana_version=arcana_version)
    if (not isinstance(observed, dict) or observed.keys() != expected.keys() | {'pairs', 'checks'}
            or any(observed[name] != value for name, value in expected.items())
            or type(observed['data_version']) is not int):
        raise ValueError('Structured native observation has the wrong same-JAR identity')
    pairs, checks = observed['pairs'], observed['checks']
    if (not isinstance(pairs, dict) or pairs.keys() != TARGETS.keys() or
            any(pairs[source] != expected_product(source) for source in TARGETS)):
        raise ValueError('Structured native exact source/target property products are incomplete or changed')
    if (not isinstance(checks, dict) or checks.keys() != CHECKS.keys() or any(
            type(checks[name]) is not type(value) or checks[name] != value for name, value in CHECKS.items())):
        raise ValueError('Structured native persistence and paired-behavior checks are incomplete')


def _fixture_observation(suite_raw):
    # native_registry() has already validated the exact suite footer and process exit.
    lines = suite_raw.decode('utf-8').replace('\r\n', '\n').split('\n')
    start = next(i for i, line in enumerate(lines) if RUNNER['SUITE_STARTED'].fullmatch(line))
    finish = next(i for i, line in enumerate(lines) if RUNNER['SUITE_PASSED'].fullmatch(line))
    rows = []
    for i, line in enumerate(lines):
        if PREFIX.strip() not in line:
            continue
        match = STDO.fullmatch(line)
        if not start < i < finish or not match or not match[1].startswith(PREFIX):
            raise ValueError('Structured observation must be native GameTest stdout inside the executing suite')
        rows.append(decode_json(match[1][len(PREFIX):].encode('utf-8')))
    if len(rows) != 1:
        raise ValueError('Expected exactly one structured native fixture observation')
    return rows[0]


def assemble(jar_raw, suite_raw, manifest_raw, expected_count, *, jar_sha256, suite_log_sha256):
    """Return a deterministic native-only receipt from separately pinned raw inputs.

    Use the exact GameTest manifest bytes staged by the runner and the full
    declared test count including stock tests, not a number copied from the log.
    """
    pin(jar_raw, jar_sha256, 'Candidate JAR')
    pin(suite_raw, suite_log_sha256, 'Native suite log')
    entries = decode_json(manifest_raw)['entrypoints']['fabric-gametest']
    if (not isinstance(entries, list) or entries.count(ENTRYPOINT) != 1 or entries.count(REGISTRY_ENTRYPOINT) != 1
            or type(expected_count) is not int or expected_count < len(entries)):
        raise ValueError('Both native observers must be declared exactly once in the isolated suite')
    registry = native_registry(jar_raw, suite_raw, manifest_raw, expected_count)
    observed = _fixture_observation(suite_raw)
    _observation(observed, jar_sha256, registry['arcana_version'])
    maps = {}
    for source, target in TARGETS.items():
        member, kind, class_name = CONSTRUCTION[source]
        row = registry['blocks'].get(target, {})
        if (row.get('construction') != {'map': member, 'source': source, 'kind': kind}
                or row.get('native_class') != 'net.minecraft.world.level.block.' + class_name
                or row.get('codec') != CODEC or row.get('codec_roundtrip') is not True
                or row.get('properties') != {name: sorted(values) for name, values in DOMAINS[source].items()}
                or set(row.get('states', ())) != set(observed['pairs'][source].values())):
            raise ValueError(f'Structured fixture disagrees with the same-JAR native registry: {source}')
        maps[member] = registry['maps'][member]['sha256']
    return dict(observed, schema=SCHEMA, suite_log_sha256=suite_log_sha256, maps=maps,
                suite_manifest_sha256=registry['suite_manifest_sha256'],
                suite_log_body_sha256=registry['suite_log_body_sha256'], required_tests=registry['required_tests'])


def receipt_bytes(document):
    return (stable_json(document) + '\n').encode('ascii')


def certified_rules(proof_raw, *, proof_sha256, jar_sha256):
    """Read an independently pinned assembly result; do not use a caller-built state map."""
    pin(proof_raw, proof_sha256, 'Structured native receipt')
    proof = decode_json(proof_raw)
    metadata = {'schema', 'maps', 'suite_log_sha256', 'suite_manifest_sha256', 'suite_log_body_sha256', 'required_tests'}
    if (not isinstance(proof, dict) or metadata - proof.keys() or proof['schema'] != SCHEMA
            or type(proof['required_tests']) is not int or proof['required_tests'] < 2
            or not isinstance(proof['maps'], dict) or proof['maps'].keys() != {row[0] for row in CONSTRUCTION.values()}
            or any(not isinstance(s, str) or not SHA.fullmatch(s) for s in (
                jar_sha256, *proof['maps'].values(), proof['suite_log_sha256'], proof['suite_manifest_sha256'],
                proof['suite_log_body_sha256']))):
        raise ValueError('Invalid structured native receipt provenance')
    version = proof.get('arcana_version')
    if not isinstance(version, str) or not version:
        raise ValueError('Missing packaged release version in structured receipt')
    _observation({k: v for k, v in proof.items() if k not in metadata}, jar_sha256, version)
    return {old: new for source in TARGETS for old, new in proof['pairs'][source].items()}


class StructuredRoute:
    """Adapter restricted to audited exact rules from a pinned native receipt.

    `preview` returns replacement bytes, a JSON-safe ledger, and a proof row
    to put in the exact chunk/slot plan. `apply` recomputes all three from the
    bound stage preimage and rejects even a no-op with a different source.
    """

    def __init__(self, proof_raw, *, proof_sha256, jar_sha256, rules):
        certified = certified_rules(proof_raw, proof_sha256=proof_sha256, jar_sha256=jar_sha256)
        if not isinstance(rules, dict) or any(old not in certified or certified[old] != new for old, new in rules.items()):
            raise ValueError('Audited structured rules must be an exact subset of the native product')
        self._rules = dict(rules)
        self._proof_sha256 = proof_sha256
        self._rules_sha256 = digest(receipt_bytes(self._rules))

    def preview(self, raw, position, *, external=False):
        replacement, ledger = transform_chunk(raw, position, external=external, rules=self._rules)
        # Store the full deterministic ledger (including exact two-half coordinates) in JSON shape.
        ledger = decode_json(receipt_bytes(ledger))
        row = dict(schema=CHUNK_SCHEMA, native_proof_sha256=self._proof_sha256, rules_sha256=self._rules_sha256,
                   chunk=list(position), external=external, before_sha256=digest(raw),
                   after_sha256=digest(raw if replacement is None else replacement), ledger_sha256=digest(receipt_bytes(ledger)))
        return replacement, ledger, row

    def apply(self, raw, position, planned, *, external=False):
        replacement, ledger, actual = self.preview(raw, position, external=external)
        # Canonical JSON comparison retains type distinctions such as booleans versus integers.
        if receipt_bytes(actual) != receipt_bytes(planned):
            raise ValueError('Structured route no longer matches the exact planned chunk preimage, structure, or result')
        return replacement, ledger
