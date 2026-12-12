"""Check the public field guide against the production Fabric JAR and the in-game catalogue."""
import argparse
import json
from pathlib import Path
import re
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
MODULE = ROOT / 'arcana-fabric'
JAVA = MODULE / 'src/main/java/dev/mcharry/arcana'
ASSETS = 'assets/arcana/'
DATA = 'data/arcana/'
TOOLS = {
    'field_permit', 'field_guide', 'adoption_voucher', 'occamy_bait_teapot', 'pixie_ribbon_cage',
    'swooping_cocoon_glove', 'classroom_wisp_reel', 'classroom_wisp_reel_from_plume',
    'imp_jingle_cord', 'reserve_beacon', 'reserve_crag', 'vale_quest_boulder',
}


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def verify(jar):
    names = set(jar.namelist())

    def read(path):
        return json.loads(jar.read(path))

    def items(folder, suffix):
        return {n[len(folder):-len(suffix)] for n in names if n.startswith(folder) and n.endswith(suffix)
                and '/' not in n[len(folder):]}

    version = re.search(r'^version=(.+)$', (MODULE / 'gradle.properties').read_text(), re.M)[1]
    mod = read('fabric.mod.json')
    require((mod['id'], mod['version']) == ('arcana', version), 'Wrong mod or version')
    for cls in ('effect/Possessions', 'effect/SpellBodies', 'client/effect/PossessionView',
                'nature/FieldGuide', 'nature/FieldLessons', 'nature/PossessionRules', 'net/PossessionNet'):
        require('dev/mcharry/arcana/' + cls + '.class' in names, cls)
    require(not any(n.endswith(('GameTests.class', 'PreviewDirector.class')) for n in names), 'Test classes')
    require(read('arcana/spells.json')['spells']['imperio']['name'] == '魂魄出窍', 'Imperio spell data')

    entries = json.loads((ROOT / 'storybook/nature.json').read_bytes())
    animals = [e['id'] for e in entries[:40]]
    plants = {e['id'] for e in entries[40:]}
    permit = (JAVA / 'nature/permit/FieldPermits.java').read_text(encoding='utf-8')
    species = re.search(r'DESIGN\s*=\s*List\.of\((.*?)\);', permit, re.S)[1]
    require(animals == re.findall(r'"([a-z_]+)"', species), 'Public animal order differs from FieldPermits')
    eggs = items(ASSETS + 'items/', '_spawn_egg.json') - {'dementor', 'training_dummy'}
    require(len(eggs) == 40 and eggs == set(animals), f'Unmatched spawn eggs: {eggs ^ set(animals)}')
    require(all(e.get('ability') for e in entries[:40]), 'Missing possession instructions')
    beds = re.search(r'ACTIVE_BEDS\s*=\s*List\.of\((.*?)\);',
                     (JAVA / 'nature/FieldGuide.java').read_text(encoding='utf-8'), re.S)[1]
    crops = items(ASSETS + 'items/', '_seedling.json')
    discovered = set(re.findall(r'"([a-z_]+)"', beds)) | {'puffapod_seed'} | {x + '_crop' for x in crops}
    require(len(entries) == 60 and len(plants) == 20 and plants == discovered, f'Plant IDs: {plants ^ discovered}')
    recipes = TOOLS | (plants - {c + '_crop' for c in crops}) | {c + '_seedling' for c in crops}
    unlocked = {key for n in names if n.startswith(DATA + 'advancement/recipes/') and n.endswith('.json')
                for key in read(n).get('rewards', {}).get('recipes', [])}
    expected_items = {a + '_spawn_egg' for a in animals}
    for key in sorted(recipes):
        recipe = read(DATA + 'recipe/natural_history/' + key + '.json')
        output = key.removesuffix('_from_plume')
        require(recipe['result']['id'] == 'arcana:' + output, f'Incorrect recipe output: {key}')
        require('arcana:natural_history/' + key in unlocked, f'No recipe hint: {key}')
        require(recipe.get('ingredients') or recipe.get('key'), f'Empty recipe: {key}')
        expected_items.add(output)
    for language in ('en_us', 'zh_cn'):
        lang = read(ASSETS + 'lang/' + language + '.json')
        for sid in animals + sorted(plants):
            require(any(lang.get(f'{prefix}.arcana.{sid}') for prefix in ('entity', 'block', 'item')),
                    f'{language}: {sid}')
        for action in ('sniff', 'alert', 'track', 'swim', 'flap', 'leap', 'dash'):
            require(lang.get('arcana.field.ability.' + action), f'{language}: {action}')
    for item in expected_items:
        model = read(ASSETS + 'items/' + item + '.json')['model']['model']
        if model.startswith('arcana:'):
            definition = read(ASSETS + 'models/' + model[7:] + '.json')
            for texture in definition.get('textures', {}).values():
                if texture.startswith('arcana:'):
                    require(jar.read(ASSETS + 'textures/' + texture[7:] + '.png').startswith(b'\x89PNG\r\n\x1a\n'), texture)
    print(f'Arcana {version}: 40 animals, 20 plants, {len(recipes)} recipes with hints and Imperio verified.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, required=True)
    with ZipFile(parser.parse_args().jar) as archive:
        verify(archive)
