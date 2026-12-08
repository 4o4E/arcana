"""Check the full Hub material audit; a missing receipt never grants promotion permission."""
import argparse
import hashlib
import json
from pathlib import Path
import re


HUB = 'minecraft:witchcraft_and_wizardry'
AIR = {'minecraft:air', 'minecraft:cave_air', 'minecraft:void_air'}
SHA = re.compile(r'[0-9a-f]{64}\Z')
RESIDUE = ('changed_cells', 'unresolved_cells', 'native_render_touched_cells', 'native_render_unresolved_cells')


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def json_file(path):
    data = path.read_bytes()

    def unique(items):
        value = dict(items)
        if len(value) != len(items):
            raise ValueError(f'Duplicate key in {path}')
        return value

    return json.loads(data.decode('utf-8-sig'), object_pairs_hook=unique), hashlib.sha256(data).hexdigest()


def positive(value, name):
    if type(value) is not int or value <= 0:
        raise ValueError(f'Invalid occupied-cell count: {name}')
    return value


def is_sha(value):
    return isinstance(value, str) and SHA.fullmatch(value) is not None


def material_status(audit, row):
    status = row.get('status')
    if status == 'native-render':
        exact = audit['states'][row['canonical_state']]
        proof = audit['proofs'][exact['proof']]
        if (proof['static_status'] == 'unchanged' and proof['native_direct_touch'] is False
                and proof['native_direct_unresolved'] is False):
            return 'unchanged'
    return status


def check(audit, inventory, pack_digest, inventory_digest, audit_digest, native=None, jar_digest=None):
    if audit.get('schema') != 'arcana-hub-material-audit-v1' or inventory.get('dimension') != HUB:
        raise ValueError('Expected a full Arcana material audit of the Hub dimension.')
    basis = audit['basis']
    if (basis['archive']['sha256'] != pack_digest or basis['inventory']['sha256'] != inventory_digest
            or basis.get('inventory_kind') == 'historical-report'):
        raise ValueError('The selected texture pack or exact inventory differs from the audit inputs.')
    if (inventory.get('complete') is not True or inventory.get('sha256_verified_pre_post') is not True
            or inventory.get('read_errors')):
        raise ValueError('Unreadable or unstable sections cannot be treated as unchanged or unoccupied.')
    wanted = inventory['states']
    raw = audit['raw_states']
    if not wanted or raw.keys() != wanted.keys():
        raise ValueError('Every raw occupied state must be represented in the material audit.')
    material = audit['summary']['residue']
    if not all(type(material.get(k)) is int and material[k] >= 0 for k in RESIDUE):
        raise ValueError('Missing or invalid exact residue accounting.')

    aliases = {}
    if native is not None:
        if (native.get('schema') != 'arcana-hub-material-native-coverage-v1'
                or not is_sha(jar_digest) or native.get('jar_sha256') != jar_digest
                or native.get('audit_sha256') != audit_digest or native.get('inventory_sha256') != inventory_digest
                or native.get('archive_sha256') != pack_digest):
            raise ValueError('Native coverage must bind this exact candidate inventory, audit, pack and release.')
        aliases = native['states']
        for state, receipt in aliases.items():
            if (state not in wanted or not state.startswith('arcana:')
                    or receipt.get('status') not in ('verified-native', 'verified-unrelated')
                    or receipt.get('cells') != wanted[state]['cells'] or not is_sha(receipt.get('evidence_sha256'))):
                raise ValueError(f'Native appearance receipt is incomplete or unexpected: {state}')

    total, vanilla_unsettled, alias_unsettled = 0, 0, 0
    examples = []
    for state, observed in wanted.items():
        detail = raw[state]
        count = positive(observed['cells'], state)
        total += count
        if count != detail['cells'] or observed['by_version'].keys() != detail['by_version'].keys():
            raise ValueError(f'Native audit omitted or changed storage-version coverage: {state}')
        by_version = detail['by_version']
        counted = 0
        for version, row in observed['by_version'].items():
            n = positive(row['cells'], f'{state} at {version}')
            if n != by_version[version]['cells']:
                raise ValueError(f'Mismatched occupied-cell coverage: {state} at {version}')
            counted += n
        if counted != count:
            raise ValueError(f'Inconsistent DataVersion accounting: {state}')

        if state.startswith('arcana:'):
            if state not in aliases:
                alias_unsettled += count
        elif state not in AIR:
            # Same-id stateful render dependencies need a positively unchanged
            # result. Unknown, fallback, and native-render-only aren't passes.
            pending = sum(row['cells'] for row in by_version.values() if material_status(audit, row) != 'unchanged')
            vanilla_unsettled += pending
            if pending and len(examples) < 8:
                examples.append({'state': state, 'cells': pending, 'example': observed.get('example')})

    failed = vanilla_unsettled or alias_unsettled or any(material[k] for k in RESIDUE)
    return {'schema': 'arcana-hub-material-coverage-review-v1', 'complete': not failed,
            'inventory_sha256': inventory_digest, 'audit_sha256': audit_digest, 'archive_sha256': pack_digest,
            'occupied_stored_cells': total, 'vanilla_cells_not_verified_unchanged': vanilla_unsettled,
            'arcana_cells_without_exact_appearance_receipt': alias_unsettled,
            'declared_residue': {key: material[key] for key in RESIDUE}, 'examples': examples}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('audit', 'inventory', 'pack'):
        parser.add_argument('--' + name, required=True, type=Path)
    parser.add_argument('--native-proof', type=Path)
    parser.add_argument('--jar', type=Path)
    parser.add_argument('--require-complete', action='store_true')
    args = parser.parse_args()
    try:
        if bool(args.native_proof) != bool(args.jar):
            raise ValueError('Native appearance receipts and the exact release JAR must be provided together.')
        audit, audit_sha = json_file(args.audit)
        inventory, inventory_sha = json_file(args.inventory)
        proof = json_file(args.native_proof)[0] if args.native_proof else None
        result = check(audit, inventory, digest(args.pack), inventory_sha, audit_sha, proof,
                       digest(args.jar) if args.jar else None)
    except (OSError, ValueError, KeyError, TypeError) as exc:
        parser.exit(1, f'Hub coverage: {exc}\n')
    print(json.dumps(result, ensure_ascii=False, sort_keys=True))
    if args.require_complete and not result['complete']:
        parser.exit(2, 'Arcana Hub migration is incomplete; formal promotion is not authorized.\n')


if __name__ == '__main__':
    main()
