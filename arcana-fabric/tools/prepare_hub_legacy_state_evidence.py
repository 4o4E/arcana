"""Select unresolved, genuinely stored legacy palette compounds for the native DFU reader."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import re


HUB = 'minecraft:witchcraft_and_wizardry'
NAME = re.compile(r'minecraft:[a-z0-9_./-]+\Z')
PROPERTY = re.compile(r'[a-z0-9_]+\Z')


def load(path):
    data = path.read_bytes()
    return json.loads(data), sha256(data).hexdigest()


def native_input(inventory, audit, inventory_digest, audit_digest):
    if (inventory.get('dimension') != HUB or inventory.get('complete') is not True
            or inventory.get('sha256_verified_pre_post') is not True or inventory.get('read_errors')):
        raise ValueError('Expected the undamaged, exact offline Hub inventory.')
    if (audit.get('schema') != 'arcana-hub-material-audit-v1'
            or audit['basis']['inventory']['sha256'] != inventory_digest
            or audit['raw_states'].keys() != inventory['states'].keys()):
        raise ValueError('Expected the exhaustive audit of this exact inventory.')
    cases, retained = [], 0
    for raw, state in sorted(inventory['states'].items()):
        if not raw.startswith('minecraft:'):
            continue
        rows = audit['raw_states'][raw]['by_version']
        for version, value in sorted(state['by_version'].items(), key=lambda item: int(item[0])):
            row = rows[version]
            if row['cells'] != value['cells']:
                raise ValueError(f'Raw occupancy mismatch: {raw} at {version}')
            if int(version) >= 5023 or row.get('status') != 'unresolved' or row.get('canonical_state') is not None:
                continue
            for index, form in enumerate(value['raw_forms']):
                name = form['name']
                properties = form.get('properties') or []
                if (form.get('encoding') != 'compound' or form.get('name_key') != 'Name' or not NAME.fullmatch(name)
                        or (properties and form.get('properties_key') != 'Properties')
                        or any(not PROPERTY.fullmatch(key) or not isinstance(val, str) for key, val in properties)
                        or len(dict(properties)) != len(properties)):
                    # A bare scalar or an unrecognized shape is not a legacy Name compound.
                    retained += form['cells']
                    continue
                raw_fields = [f'Name:{json.dumps(name)}']
                if form.get('properties_key') == 'Properties':
                    raw_fields.append('Properties:{' + ','.join(f'{key}:{json.dumps(val)}' for key, val in properties) + '}')
                cases.append({'key': f'{version}:{index}:{raw}', 'data_version': int(version),
                              'snbt': '{' + ','.join(raw_fields) + '}', 'example': form.get('example'),
                              'cells': form['cells']})
    return {'schema': 'arcana-legacy-material-state-input-v1', 'scope': 'individual_block_state_dfu_only',
            'candidate_write_authority': False, 'inventory_sha256': inventory_digest, 'audit_sha256': audit_digest,
            'unrepresented_legacy_cells': retained, 'cases': cases}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for name in ('inventory', 'audit', 'output'):
        p.add_argument('--' + name, type=Path, required=True)
    args = p.parse_args()
    try:
        inventory, ih = load(args.inventory)
        audit, ah = load(args.audit)
        report = native_input(inventory, audit, ih, ah)
        if not report['cases']:
            raise ValueError('No unresolved native legacy compounds selected.')
        with args.output.open('x', encoding='utf-8', newline='\n') as stream:
            json.dump(report, stream, indent=2)
            stream.write('\n')
    except (OSError, ValueError, TypeError, KeyError) as exc:
        p.exit(1, f'Legacy state evidence: {exc}\n')
    print(f'Selected {len(report["cases"])} exact forms covering {sum(row["cells"] for row in report["cases"]):,} occupied cells; no world writes authorized.')


if __name__ == '__main__':
    main()
