"""Build Arcana's Hub-only client pack from the verified user resource archive."""

import argparse
import json
from pathlib import Path
import sys
from zipfile import ZIP_DEFLATED, ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from audit_hub_materials import pinned_snapshot_archive
from build_hub_material_assets import CLIENT_SHA, PACK, PACK_SHA, choose_root, full_states, selected
from build_hub_physical_assets import PhysicalArchive

CLIENT = Path('D:/game/MC/26.3/versions/26.3/26.3.jar')
SELECTOR_STATES = Path(__file__).with_name('hub-archive-native-states.json')


def compatible_root(name, native, archive, states):
    result, origin, blocker, gaps = choose_root(name, native, archive, states)
    if origin != 'vanilla-fallback':
        return result, gaps
    if name != 'minecraft:mushroom_stem' or 'multipart' not in archive:
        raise ValueError(f'Cannot retain archived selectors for {name}: {blocker}')
    # The archive has exact six-face keys for the chess pieces. Add native
    # faces only for state combinations with no archived part at all.
    archived = selected(archive, states, allow_gaps=True)
    normal = selected(native, states)
    additions = [(props, choices) for props, old, choices in zip(states, archived, normal) if not old and choices]
    result = dict(archive, multipart=[*archive['multipart'], *(
        {'when': props, 'apply': choice} for props, choices in additions for choice in choices)])
    if selected(result, states) != [old if old else base for old, base in zip(archived, normal)]:
        raise ValueError('Completing multipart mushroom states changed an archived chess piece')
    return result, tuple(props for props, _ in additions)


def included(name, owned):
    return name.startswith('assets/minecraft/') or (name.startswith((
        'assets/arcana/models/', 'assets/arcana/items/', 'assets/arcana/textures/')) and name not in owned)


def build(output, owned):
    state_source = json.loads(SELECTOR_STATES.read_text(encoding='utf-8'))
    if (state_source['minecraft'], state_source['client_sha256'], state_source['pack_sha256']) != ('26.3', CLIENT_SHA, PACK_SHA):
        raise ValueError('The selector domains are for a different archive or Minecraft client')
    registry = state_source['blocks']
    output.parent.mkdir(parents=True, exist_ok=True)
    temp = output.with_suffix('.tmp')
    try:
        with (pinned_snapshot_archive(PACK, PACK_SHA) as original,
              pinned_snapshot_archive(CLIENT, CLIENT_SHA) as client,
              ZipFile(temp, 'w', compression=ZIP_DEFLATED) as result):
            native = PhysicalArchive(client, client)
            native.pack_index = {}
            metadata = json.loads(original.read('pack.mcmeta'))
            metadata['pack']['description'] = 'Arcana Hub • Complete world materials'
            result.writestr('pack.mcmeta', json.dumps(metadata))
            files = 0
            gaps = {}
            prefix = 'assets/minecraft/blockstates/'
            for name in sorted(original.namelist()):
                if name.endswith('/') or not included(name, owned):
                    continue
                content = original.read(name)
                if name.startswith(prefix) and name.endswith('.json'):
                    block_id = 'minecraft:' + name.removeprefix(prefix).removesuffix('.json')
                    root, completed = compatible_root(block_id, native.root(block_id), json.loads(content),
                                                      full_states(registry, block_id))
                    content = json.dumps(root, separators=(',', ':')).encode('utf-8')
                    if completed:
                        gaps[block_id] = len(completed)
                result.writestr(name, content)
                files += 1
            result.writestr('arcana-hub-archive.json', json.dumps({'source_sha256': PACK_SHA, 'files': files,
                                                                  'native_selector_additions': gaps}, sort_keys=True))
        temp.replace(output)
        print(f'Bundled {files:,} Hub resources. Completed exact native selectors: {gaps}')
    finally:
        temp.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    source = Path(__file__).resolve().parents[1] / 'src'
    owned = {path.relative_to(resources).as_posix() for resources in
             (source / 'main/resources', source / 'client/resources')
             for path in (resources / 'assets/arcana').rglob('*') if path.is_file()}
    build(args.output, owned)


if __name__ == '__main__':
    main()
