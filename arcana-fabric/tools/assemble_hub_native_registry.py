"""Assemble registry-only evidence from a pinned candidate JAR and its isolated native GameTest log.

This tool never starts Minecraft or Gradle. Its receipt does not establish appearance,
world-save compatibility, block behavior, migration eligibility, or promotion approval.
"""

import argparse
from io import BytesIO
import json
from math import prod
from pathlib import Path
import re
import sys
from tempfile import TemporaryDirectory
from zipfile import BadZipFile, ZipFile

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))  # Only trusted workspace helpers, not input directories.
from assemble_hub_material_water_proof import (HEADER, MANIFEST, RUNNER, STDO, SUITE,
                                              declared_suite_size, publish)
from plan_hub_material_static import decode_json, digest, stable_json
from prove_hub16_save import absolute, check_path, new_output
from scan_hub_physical import PROPERTY, VALUE, parse_state

SCHEMA = 'arcana-hub-native-registry-v1'
PREFIX = 'ARCANA_HUB_NATIVE_REGISTRY_'
ENTRYPOINT = 'dev.mcharry.arcana.decor.material.HubNativeRegistryGameTests'
CODEC = 'BlockState.CODEC/NbtOps'
SHA = re.compile(r'[0-9a-f]{64}\Z')
CLASS = re.compile(r'(?:[A-Za-z_$][A-Za-z0-9_$]*\.)+[A-Za-z_$][A-Za-z0-9_$]*\Z')
MAP = re.compile(r'arcana/hub-[a-z-]+-map\.json\Z')
HUB_PREFIXES = ('arcana:hub_block/', 'arcana:hub_state/', 'arcana:hub_restored/', 'arcana:hub_extended/',
                'arcana:hub_material/')
CODE_ONLY = 'arcana:hub_material/spawner_decoration'
POTTERY, COCOA = 'arcana:hub_material/cocoa_pottery', 'arcana:hub_material/cocoa'
MAP_LIMIT = 4 * 1024 * 1024
OPTIONAL_MAPS = {'arcana/hub-material-pots-map.json'}
OWNERS = {
    'decoration': ('HubDecorations', 'runtime_proxy'),
    'extended': ('extension.HubExtendedBlocks', 'runtime_declaration'),
    'physical': ('physical.HubPhysicalDecorations', 'runtime_fixed_source'),
    'restored': ('restored.HubRestoredBlocks', 'runtime_declaration'),
    'material-barrier': ('material.barrier.HubMaterialBarrier', 'runtime_map'),
    'material-blocks': ('material.HubMaterialBlocks', 'runtime_map'),
    'material-circuits': ('material.circuit.HubMaterialCircuits', 'runtime_map'),
    'material-fixtures': ('material.fixture.HubMaterialFixtures', 'runtime_map'),
    'material-fluids': ('material.fluid.HubMaterialFluids', 'runtime_declaration'),
    'material-plants': ('material.plants.HubMaterialPlants', 'runtime_map'),
    'material-pots': ('material.plants.HubMaterialPots', 'runtime_map'),
    'material-samples': ('material.sample.HubMaterialSamples', 'runtime_map'),
    'material-saplings': ('material.sapling.HubMaterialSaplings', 'runtime_map'),
    'material-surfaces': ('material.surface.HubMaterialSurfaces', 'runtime_map'),
    'material-tiles': ('material.tiles.HubMaterialBlockEntities', 'runtime_declaration'),
    'material-utility': ('material.utility.HubMaterialUtilities', 'runtime_map'),
}


def pinned_bytes(path, sha, cap, label):
    path = check_path(absolute(path))
    with path.open('rb') as stream:
        raw = stream.read(cap + 1)
    if not 0 < len(raw) <= cap or not isinstance(sha, str) or not SHA.fullmatch(sha) or digest(raw) != sha:
        raise ValueError(f'{label} does not match its independent SHA-256 pin or size limit')
    return raw  # All validation thereafter uses this same pinned snapshot.


def object_keys(obj, keys, label):
    if not isinstance(obj, dict) or obj.keys() != set(keys):
        raise ValueError(f'Invalid {label} keys')


def exact_state(state, namespace):
    if not isinstance(state, str):
        raise ValueError('State must be a canonical string')
    canonical, name, props = parse_state(state)
    if canonical != state or not name.startswith(namespace + ':'):
        raise ValueError(f'Noncanonical {namespace} state: {state}')
    return name, props


def release_contract(raw):
    """Recreate only the expected construction join; never synthesize registry rows from it."""
    with ZipFile(BytesIO(raw)) as archive:
        names = archive.namelist()

        def member(name, cap):
            if names.count(name) != 1 or not 0 < archive.getinfo(name).file_size <= cap:
                raise ValueError(f'Missing, ambiguous or oversized candidate member: {name}')
            return archive.read(name)

        manifest = decode_json(member('fabric.mod.json', 65536))
        version = manifest['version']
        if (manifest['id'] != 'arcana' or manifest['depends']['minecraft'] != '26.3' or
                not isinstance(version, str) or not re.fullmatch(r'[0-9A-Za-z][0-9A-Za-z.+_-]{0,127}', version)):
            raise ValueError('Expected a packaged Arcana candidate for Minecraft 26.3')
        member('dev/mcharry/arcana/Arcana.class', MAP_LIMIT)
        expected_maps = {f'arcana/hub-{name}-map.json' for name in OWNERS}
        present_maps = [name for name in names if MAP.fullmatch(name)]
        if (len(set(present_maps)) != len(present_maps)
                or not expected_maps - OPTIONAL_MAPS <= set(present_maps) <= expected_maps):
            raise ValueError('Unexpected, missing or duplicate packaged Hub maps')
        maps, construction = {}, {}
        for name, (owner, kind) in OWNERS.items():
            path = f'arcana/hub-{name}-map.json'
            if path not in present_maps:
                continue
            owner = f'dev.mcharry.arcana.decor.{owner}'
            member(owner.replace('.', '/') + '.class', MAP_LIMIT)
            packed = member(path, MAP_LIMIT)
            maps[path] = {'sha256': digest(packed), 'owner_class': owner}
            document = decode_json(packed)

            def join(target, source, construction_kind):
                target_id, props = exact_state(target, 'arcana')
                if props or target_id == CODE_ONLY:
                    raise ValueError(f'Invalid construction ID {target}')
                row = {'map': path, 'source': source, 'kind': construction_kind}
                previous = construction.setdefault(target_id, row)
                if previous != row:
                    raise ValueError(f'Conflicting construction owners for {target_id}')

            if name in ('physical', 'decoration'):
                object_keys(document, ('blocks', 'kept' if name == 'physical' else 'items'), name + ' map')
                for key, block in document['blocks'].items():
                    target = block['name']
                    prefix = 'arcana:hub_block/' if name == 'physical' else 'arcana:hub_state/'
                    if name == 'decoration' and not target.startswith(prefix):
                        continue  # Only proxies are constructed by HubDecorations.
                    if not target.startswith(prefix) or block['properties'] != {}:
                        raise ValueError(f'Invalid legacy construction entry for {target}')
                    source = block.get('source', key) if name == 'physical' else key
                    exact_state(source, 'minecraft')
                    join(target, source if name == 'physical' else None, kind)
            else:
                if name == 'material-circuits':
                    sources = document
                elif name == 'material-samples':
                    object_keys(document, ('sources', 'decorations'), name + ' map')
                    if document['decorations'] != {POTTERY: COCOA} or document['sources'].get('minecraft:cocoa') != COCOA:
                        raise ValueError('Invalid cocoa decoration declaration')
                    join(POTTERY, COCOA, 'runtime_decoration')
                    sources = document['sources']
                else:
                    object_keys(document, ('sources',), name + ' map')
                    sources = document['sources']
                for source, target in sources.items():
                    source_id, props = exact_state(source, 'minecraft')
                    family = name if name in ('extended', 'restored') else 'material'
                    if props or target != f'arcana:hub_{family}/{source_id.partition(":")[2]}':
                        raise ValueError(f'Invalid {name} construction: {source} -> {target}')
                    join(target, source, kind)
            if not any(row['map'] == path for row in construction.values()):
                raise ValueError(f'Empty packaged construction map: {path}')
        return version, maps, construction


def suite_observations(raw, jar_sha, manifest_raw, expected_count):
    if not raw.endswith(b'\n'):
        raise ValueError('Unterminated GameTest log')
    lines = raw.decode('utf-8').replace('\r\n', '\n').split('\n')[:-1]
    if lines[0] != HEADER + jar_sha or sum(line.startswith(HEADER) for line in lines) != 1:
        raise ValueError('GameTest log header does not match the exact candidate JAR')
    if not lines[-1].startswith(SUITE) or any(SUITE in line for line in lines[:-1]):
        raise ValueError('Missing unique final positive GameTest process footer')
    body, separator, footer_line = raw[:-1].rpartition(b'\n')
    if not separator or not footer_line.startswith(SUITE.encode('ascii')):
        raise ValueError('GameTest footer is not on its own physical line')
    body += separator  # Digest exact bytes including Java CRLF, not the parsed text.
    footer = decode_json(footer_line[len(SUITE):])
    observed_count = RUNNER['suite_count'](body)
    expected = {'exit_code': 0, 'jar_sha256': jar_sha, 'required_tests': expected_count,
                'suite_manifest_sha256': digest(manifest_raw), 'log_body_sha256': digest(body)}
    if (observed_count != expected_count or footer != expected or type(footer['exit_code']) is not int or
            type(footer['required_tests']) is not int):
        raise ValueError('GameTest footer does not bind positive exit, full suite, exact JAR and raw log body')
    start = next(i for i, line in enumerate(lines) if RUNNER['SUITE_STARTED'].fullmatch(line))
    end = next(i for i, line in enumerate(lines) if RUNNER['SUITE_PASSED'].fullmatch(line))
    observations = []
    for idx, line in enumerate(lines):
        if PREFIX not in line:
            continue
        match = STDO.fullmatch(line)
        if not start < idx < end or not match or not match[1].startswith(PREFIX):
            raise ValueError('Registry observations must originate inside the executing native GameTest suite')
        kind, separator, value = match[1][len(PREFIX):].partition(' ')
        if not separator:
            raise ValueError('Missing registry observation payload')
        observations.append((kind, decode_json(value.encode('utf-8'))))
    if (len(observations) < 3 or observations[0][0] != 'HEADER' or observations[-1][0] != 'END' or
            any(kind != 'BLOCK' for kind, _ in observations[1:-1])):
        raise ValueError('Missing, repeated or out-of-order native registry observations')
    return observations[0][1], [row for _, row in observations[1:-1]], observations[-1][1], footer


def observed_block(row, expected_construction):
    object_keys(row, ('id', 'native_class', 'codec', 'codec_roundtrip', 'default_state', 'properties', 'states',
                      *(['construction'] if expected_construction is not None else [])), 'native block observation')
    block_id, props = exact_state(row['id'], 'arcana')
    states, domains, native_class = row['states'], row['properties'], row['native_class']
    if (props or not isinstance(native_class, str) or not CLASS.fullmatch(native_class) or row['codec'] != CODEC or
            row['codec_roundtrip'] is not True or row.get('construction') != expected_construction):
        raise ValueError(f'Invalid native class, codec, or packaged construction join for {block_id}')
    if not isinstance(domains, dict) or any(
            not PROPERTY.fullmatch(prop) or not isinstance(values, list) or not values or
            any(not isinstance(value, str) or not VALUE.fullmatch(value) for value in values) or
            values != sorted(set(values)) for prop, values in domains.items()):
        raise ValueError(f'Invalid native property domains for {block_id}')
    if (not isinstance(states, list) or not states or any(not isinstance(state, str) for state in states) or
            states[0] != row['default_state'] or len(states) != len(set(states)) or states[1:] != sorted(states[1:]) or
            len(states) != prod(map(len, domains.values()))):
        raise ValueError(f'Expected a complete, unique native state enumeration with the default first: {block_id}')
    allowed = {key: set(values) for key, values in domains.items()}
    for state in states:
        name, values = exact_state(state, 'arcana')
        if name != block_id or values.keys() != domains.keys() or any(value not in allowed[key] for key, value in values.items()):
            raise ValueError(f'Invalid or incomplete exact native state: {state}')
    if expected_construction is not None:
        kind = expected_construction['kind']
        known = {
            'runtime_proxy': 'net.minecraft.world.level.block.Block',
            'runtime_fixed_source': 'dev.mcharry.arcana.decor.physical.HubFixedBlock',
            'runtime_decoration': 'dev.mcharry.arcana.decor.material.sample.HubCocoaPotteryBlock',
        }
        if kind in known and (native_class != known[kind] or kind != 'runtime_decoration' and domains):
            raise ValueError(f'Legacy/display construction has the wrong class or state shape: {block_id}')
    return {key: value for key, value in row.items() if key != 'id'}


def assemble(jar_raw, suite_raw, manifest_raw, expected_count):
    version, maps, construction = release_contract(jar_raw)
    jar_sha = digest(jar_raw)
    header, rows, end, footer = suite_observations(suite_raw, jar_sha, manifest_raw, expected_count)
    counts = {'block_count': len(rows)}
    observed_header = {'minecraft': '26.3', 'data_version': 5023, 'arcana_version': version,
                       'jar_sha256': jar_sha, 'maps': maps, **counts}
    if (header != observed_header or end != counts or type(header['data_version']) is not int or
            type(header['block_count']) is not int or type(end['block_count']) is not int):
        raise ValueError('Native registry headers do not match the exact candidate or observed block count')
    blocks = {}
    for row in rows:
        block_id = row['id']
        if block_id in blocks:
            raise ValueError(f'Duplicate native block ID: {block_id}')
        blocks[block_id] = observed_block(row, construction.get(block_id))
    if list(blocks) != sorted(blocks):
        raise ValueError('Native block observations are not in registry-ID order')
    if {block for block in blocks if block.startswith(HUB_PREFIXES)} != {*construction, CODE_ONLY}:
        raise ValueError('Native registry did not cover exactly the packaged Hub constructions and known code-only ID')
    return {'schema': SCHEMA, 'minecraft': '26.3', 'data_version': 5023, 'arcana_version': version,
            'jar_sha256': jar_sha, 'suite_log_sha256': digest(suite_raw),
            'suite_manifest_sha256': footer['suite_manifest_sha256'], 'suite_log_body_sha256': footer['log_body_sha256'],
            'required_tests': expected_count, 'maps': maps, 'blocks': blocks}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('jar', 'suite-log', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    for name in ('jar', 'suite-log'):
        parser.add_argument('--' + name + '-sha256', required=True)
    args = parser.parse_args(argv)
    try:
        output = new_output(args.output)
        if output.suffix != '.json':
            raise ValueError('Output must be a fresh .json receipt file')
        jar_raw = pinned_bytes(args.jar, args.jar_sha256, 256 * 1024 * 1024, 'Candidate JAR')
        suite_raw = pinned_bytes(args.suite_log, args.suite_log_sha256, 32 * 1024 * 1024, 'Native GameTest log')
        manifest_raw = check_path(MANIFEST).read_bytes()
        if decode_json(manifest_raw)['entrypoints']['fabric-gametest'].count(ENTRYPOINT) != 1:
            raise ValueError('The packaged native observer is not declared exactly once in the GameTest suite')
        document = assemble(jar_raw, suite_raw, manifest_raw, declared_suite_size(manifest_raw))
        receipt = (stable_json(document) + '\n').encode('utf-8')
        with TemporaryDirectory(dir=output.parent, prefix='.hub-native-registry-') as temp:
            publish(Path(temp), output, receipt)
        print(f'Native Hub registry: {len(document["blocks"])} Arcana blocks; receipt {output}\nSHA-256: {digest(receipt)}')
        return 0
    except (OSError, ValueError, KeyError, AttributeError, TypeError, UnicodeError, BadZipFile) as error:
        print(f'Hub native registry evidence assembly stopped: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
