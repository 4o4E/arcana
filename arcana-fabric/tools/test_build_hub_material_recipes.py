import json
from pathlib import Path
import sys
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_hub_material_recipes import CLIENT, OUTPUT, RESOURCES, compile_recipes, derive, sources, sync


class MaterialRecipesTest(unittest.TestCase):
    def test_no_restored_result_replaces_a_vanilla_only_recipe(self):
        material = {'minecraft:iron_door': 'arcana:hub_material/iron_door'}
        recipe = {'type': 'minecraft:crafting_shaped', 'key': {'x': 'minecraft:iron_ingot'}, 'pattern': ['xx'],
                  'result': {'id': 'minecraft:iron_door'}}
        self.assertIsNone(derive(recipe, material, material, lambda _: ()))

    def test_repository_derivatives_anchor_to_a_private_input(self):
        replacements, material = sources(RESOURCES)
        with ZipFile(CLIENT) as archive:
            files = compile_recipes(archive, replacements, material)
        sync(RESOURCES / OUTPUT, files, True)
        recipes = {name: json.loads(data) for name, data in files.items()}
        variants = set(replacements.values())
        for name, recipe in recipes.items():
            if 'key' in recipe:
                inputs = recipe['key'].values()
            elif 'ingredients' in recipe:
                inputs = recipe['ingredients']
            else:
                inputs = (recipe['ingredient'],)
            self.assertTrue(any((slot in variants if isinstance(slot, str) else bool(slot) and set(slot) <= variants)
                                for slot in inputs), name)
        self.assertNotIn('iron_door.json', recipes)
        self.assertNotIn('charcoal.json', recipes)  # Existing vanilla #logs_that_burn is sufficient.
        self.assertEqual(recipes['coarse_dirt.json']['key'],
                         {'D': 'arcana:hub_material/dirt', 'G': 'arcana:hub_material/gravel'})
        self.assertEqual(recipes['oak_planks.json']['ingredients'], [[f'arcana:hub_material/{path}' for path in (
            'oak_log', 'oak_wood', 'stripped_oak_log', 'stripped_oak_wood')]])
        self.assertEqual(recipes['oak_planks.json']['result']['id'], 'arcana:hub_extended/oak_planks')
        self.assertEqual(recipes['terracotta.json']['ingredient'], 'arcana:hub_material/clay')
        self.assertEqual(recipes['sandstone_slab_from_sandstone_stonecutting.json']['result']['count'], 2)
        self.assertEqual(recipes['light_gray_dye_from_azure_bluet.json']['result']['id'], 'minecraft:light_gray_dye')
        for path in ('black', 'blue', 'brown', 'cyan', 'gray', 'green', 'light_blue', 'light_gray', 'lime', 'magenta',
                     'orange', 'pink', 'purple', 'red', 'white', 'yellow'):
            recipe = recipes[f'{path}_concrete_powder.json']
            self.assertEqual(recipe['ingredients'].count('arcana:hub_material/sand'), 4)
            self.assertEqual(recipe['ingredients'].count('arcana:hub_material/gravel'), 4)
            self.assertEqual(recipe['result'], {'count': 8, 'id': f'arcana:hub_material/{path}_concrete_powder'})


if __name__ == '__main__':
    unittest.main()
