"""Recipe and loot table JSON of a 26.1.2 data run equals the 1.21.1 data run's under the listed platform rules only."""
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import datagen_equivalence as equivalence  # noqa: E402


class DatagenEquivalenceTests(unittest.TestCase):
    def tree(self, root, files):
        for name, value in files.items():
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(json.dumps(value, indent=2), encoding='utf-8')

    def baseline(self, root, files, digest='d' * 64):
        generated = root / 'generated'
        self.tree(generated, files)
        record = dict(schema=equivalence.BASELINE_SCHEMA, root=str(generated),
                      files={name: hashlib.sha256((generated / name).read_bytes()).hexdigest() for name in files},
                      input=dict(treeDigest=digest, fileCount=1))
        path = root / 'record.json'
        path.write_text(json.dumps(record), encoding='utf-8')
        return path

    smelting_1211 = {'type': 'minecraft:smelting', 'category': 'blocks', 'cookingtime': 200, 'experience': 1.0,
                     'ingredient': {'item': 'testmod:testblock'}, 'result': {'count': 1, 'id': 'minecraft:diamond_block'}}
    smelting_2612 = {'type': 'minecraft:smelting', 'category': 'blocks', 'cookingtime': 200, 'experience': 1.0,
                     'ingredient': 'testmod:testblock', 'result': {'id': 'minecraft:diamond_block'}}
    shaped_1211 = {'type': 'minecraft:crafting_shaped', 'category': 'misc', 'key': {'D': {'item': 'minecraft:diamond'},
                   'E': [{'item': 'minecraft:egg'}, {'tag': 'c:eggs'}]}, 'pattern': ['DDD', 'DED', 'DDD'],
                   'result': {'count': 2, 'id': 'testmod:testblock'}}
    shaped_2612 = {'type': 'minecraft:crafting_shaped', 'category': 'misc', 'key': {'D': 'minecraft:diamond',
                   'E': {'neoforge:ingredient_type': 'neoforge:compound', 'children': ['minecraft:egg', '#c:eggs']}},
                   'pattern': ['DDD', 'DED', 'DDD'], 'result': {'count': 2, 'id': 'testmod:testblock'}}
    loot = {'type': 'minecraft:block', 'pools': [{'bonus_rolls': 0.0, 'rolls': 1.0, 'entries': [
        {'type': 'minecraft:item', 'name': 'minecraft:diamond'}]}], 'random_sequence': 'testmod:blocks/testblock'}

    def test_source_provider_plural_path_must_become_a_target_recipe(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            record = self.baseline(root / 'b', {'data/testmod/recipes/manual/a.json': self.smelting_1211})
            self.tree(root / 'c', {'data/testmod/recipe/manual/a.json': self.smelting_2612})
            report = equivalence.run(record, root / 'c')
            self.assertTrue(report['passed'], report['findings'])
            self.assertEqual(report['comparedCount'], 1)

    def test_platform_rules_make_equal_data_equal(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            record = self.baseline(root / 'b', {'data/testmod/recipe/a.json': self.smelting_1211,
                                                'data/testmod/recipe/b.json': self.shaped_1211,
                                                'data/testmod/loot_table/blocks/t.json': self.loot,
                                                'assets/testmod/lang/en_us.json': {'x': 'y'}})
            loot = json.loads(json.dumps(self.loot))
            loot['pools'][0]['rolls'] = 1  # same number for the codec
            self.tree(root / 'c', {'data/testmod/recipe/a.json': self.smelting_2612, 'data/testmod/recipe/b.json': self.shaped_2612,
                                   'data/testmod/loot_table/blocks/t.json': loot})
            report = equivalence.run(record, root / 'c', 'd' * 64)
            self.assertTrue(report['passed'], report['findings'])
            self.assertEqual(report['comparedCount'], 3)
            self.assertEqual(report['rules']['recipe-result-default-count']['applied'], 1)
            self.assertEqual(report['rules']['recipe-ingredient-holder-set']['applied'], 2)

    def test_any_other_difference_and_a_different_file_set_fail(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            record = self.baseline(root / 'b', {'data/testmod/recipe/a.json': self.smelting_1211,
                                                'data/testmod/loot_table/blocks/t.json': self.loot})
            changed = dict(self.smelting_2612, category='misc')
            self.tree(root / 'c', {'data/testmod/recipe/a.json': changed, 'data/testmod/recipe/extra.json': self.smelting_2612})
            report = equivalence.run(record, root / 'c')
            self.assertFalse(report['passed'])
            kinds = sorted(f['kind'] for f in report['findings'])
            self.assertEqual(kinds, ['content', 'extra-in-26.1.2', 'missing-in-26.1.2'])
            content = next(f for f in report['findings'] if f['kind'] == 'content')
            self.assertEqual(content['differences'], [dict(pointer='/category', kind='value', expected='blocks', actual='misc')])

    def test_create_codec_changes_preserve_ingredient_and_result_values(self):
        processing = 'data/create/recipe/mixing/example.json'
        mechanical = 'data/create/recipe/mechanical_crafting/example.json'
        fluid = {'fluid': 'minecraft:water', 'amount': 250, 'nbt': {}}
        block_tag = 'create:block_tag_ingredient'
        old_processing = {'type': 'create:mixing', 'ingredients': [
            {'item': 'minecraft:dirt'}, {'tag': 'c:slime_balls'}, {'type': block_tag, 'tag': 'minecraft:logs'}, fluid,
        ], 'results': [{'item': 'minecraft:mud'}]}
        new_processing = dict(old_processing, ingredients=[
            'minecraft:dirt', '#c:slime_balls', {'neoforge:ingredient_type': block_tag, 'tag': 'minecraft:logs'}, fluid,
        ])
        old_processing['ingredients'].append({'type': 'neoforge:intersection', 'children': [{'tag': 'c:glass_blocks'}, {'tag': 'c:dyed'}]})
        new_processing['ingredients'].append({'neoforge:ingredient_type': 'neoforge:intersection', 'children': ['#c:glass_blocks', '#c:dyed']})
        old_mechanical = dict(self.shaped_1211, type='create:mechanical_crafting', result={'id': 'testmod:testblock', 'count': 1})
        new_mechanical = dict(self.shaped_2612, type='create:mechanical_crafting', result={'id': 'testmod:testblock'})
        old = {processing: old_processing, mechanical: old_mechanical}
        new = {processing: new_processing, mechanical: new_mechanical}
        _, findings, applied = equivalence.compare_trees(old, new)
        self.assertEqual(findings, [])
        self.assertEqual(applied['create-processing-ingredient-codecs'], 1)
        legacy_items = dict(new_processing, ingredients=[*old_processing['ingredients'][:2], *new_processing['ingredients'][2:]])
        _, findings, _ = equivalence.compare_trees(old, {**new, processing: legacy_items})
        self.assertEqual(findings, [])
        broken = dict(new_processing, ingredients=[*new_processing['ingredients'][:3], dict(fluid, amount=1000), new_processing['ingredients'][4]])
        _, findings, _ = equivalence.compare_trees(old, {**new, processing: broken})
        self.assertEqual([finding['path'] for finding in findings], [processing])

    def test_iron_chain_rename_requires_the_target_item_and_keeps_other_fields_exact(self):
        name = 'data/testmod/recipe/fixture.json'
        old = dict(self.shaped_1211, key={'A': {'item': 'minecraft:chain'}, 'B': {'item': 'testmod:chain'},
                                          'C': [{'item': 'chain'}, {'tag': 'minecraft:chain'}]})
        target = dict(old, key={'A': 'minecraft:iron_chain', 'B': 'testmod:chain',
                                'C': {'neoforge:ingredient_type': 'neoforge:compound',
                                      'children': ['minecraft:iron_chain', '#minecraft:chain']}})
        _, findings, applied = equivalence.compare_trees({name: old}, {name: target})
        self.assertEqual(findings, [])
        self.assertEqual(applied['vanilla-ingredient-item-rename'], 2)
        for key, incorrect in [('A', 'minecraft:chain'), ('B', 'testmod:iron_chain'),
                               ('C', {'neoforge:ingredient_type': 'neoforge:compound',
                                      'children': ['minecraft:iron_chain', '#minecraft:iron_chain']})]:
            with self.subTest(key=key):
                broken = dict(target, key={**target['key'], key: incorrect})
                _, findings, _ = equivalence.compare_trees({name: old}, {name: broken})
                self.assertEqual([finding['kind'] for finding in findings], ['content'])

        old_result = dict(self.shaped_1211, result={'count': 2, 'id': 'minecraft:chain'})
        new_result = dict(self.shaped_2612, result={'count': 2, 'id': 'minecraft:iron_chain'})
        _, findings, applied = equivalence.compare_trees({name: old_result}, {name: new_result})
        self.assertEqual(findings, [])
        self.assertEqual(applied['recipe-result-item-rename'], 1)

    def test_the_baseline_is_bound_to_its_record_and_input(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            record = self.baseline(root / 'b', {'data/testmod/recipe/a.json': self.smelting_1211})
            self.tree(root / 'c', {'data/testmod/recipe/a.json': self.smelting_2612})
            with self.assertRaisesRegex(ValueError, 'another 1.21.1 input'):
                equivalence.run(record, root / 'c', 'e' * 64)
            (root / 'b' / 'generated' / 'data/testmod/recipe/a.json').write_text('{}', encoding='utf-8')
            with self.assertRaisesRegex(ValueError, 'Baseline file changed'):
                equivalence.run(record, root / 'c')

    def test_shaped_notification_true_is_the_codec_default_but_false_and_other_fields_stay_exact(self):
        name = 'data/testmod/recipe/a.json'
        for source, target in [(self.shaped_1211, dict(self.shaped_2612, show_notification=True)),
                               (dict(self.shaped_1211, show_notification=True), self.shaped_2612)]:
            compared, findings, _ = equivalence.compare_trees({name: source}, {name: target})
            self.assertEqual(findings, [])
            self.assertTrue(compared[0]['equal'])
            self.assertIn('recipe-notification-default', compared[0]['rules'])
        _, findings, _ = equivalence.compare_trees({name: self.shaped_1211}, {name: dict(self.shaped_2612, show_notification=False)})
        self.assertEqual(findings[0]['kind'], 'content')
        _, findings, _ = equivalence.compare_trees({name: {'type':'testmod:custom'}}, {name: {'type':'testmod:custom','show_notification':True}})
        self.assertEqual(findings[0]['kind'], 'content')

    def test_an_ingredient_without_a_26_1_2_form_is_a_finding(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            record = self.baseline(root / 'b', {'data/testmod/recipe/a.json': dict(self.smelting_1211, ingredient=[])})
            self.tree(root / 'c', {'data/testmod/recipe/a.json': self.smelting_2612})
            report = equivalence.run(record, root / 'c')
            self.assertFalse(report['passed'])
            self.assertEqual(report['findings'][0]['kind'], 'no-26.1.2-form')

    def carried(self, project, name, value):
        self.tree(project / 'src/carried/resources', {name: value})
        path = project / 'src/carried/resources' / name
        provenance = dict(carriedDataOutputs=dict(root='src/carried/resources', rule='neo2612-optional-integration-carried-output',
            files=[dict(path=name, sha256=equivalence.sha(path))]))
        (project / 'MODPORTER-PROVENANCE.json').write_text(json.dumps(provenance), encoding='utf-8')

    def test_checked_carried_outputs_join_the_comparison_and_missing_data_still_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            files = {'data/testmod/recipe/a.json': self.smelting_1211, 'data/testmod/recipe/b.json': self.shaped_1211}
            record = self.baseline(root / 'b', files)
            project = root / 'c'
            generated = project / 'src/generated/resources'
            self.tree(generated, {'data/testmod/recipe/a.json': self.smelting_2612})
            self.assertFalse(equivalence.run(record, generated, project=project)['passed'])
            self.carried(project, 'data/testmod/recipe/b.json', self.shaped_2612)
            result = equivalence.run(record, generated, project=project)
            self.assertTrue(result['passed'], result['findings'])
            self.assertEqual(result['comparedCount'], 2)
            self.assertEqual(set(result['carried']['files']), {'data/testmod/recipe/b.json'})
            self.tree(generated, {'data/testmod/recipe/b.json': self.shaped_2612})
            with self.assertRaisesRegex(ValueError, 'collision'):
                equivalence.run(record, generated, project=project)

    def test_altered_or_unrecorded_carried_outputs_refuse(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            record = self.baseline(root / 'b', {'data/testmod/recipe/a.json': self.smelting_1211})
            project = root / 'c'
            generated = project / 'src/generated/resources'
            generated.mkdir(parents=True)
            self.carried(project, 'data/testmod/recipe/a.json', self.smelting_2612)
            self.tree(project / 'src/carried/resources', {'data/testmod/recipe/a.json': dict(self.smelting_2612, experience=7)})
            with self.assertRaisesRegex(ValueError, 'Carried resource changed'):
                equivalence.run(record, generated, project=project)
            (project / 'MODPORTER-PROVENANCE.json').write_text('{}', encoding='utf-8')
            with self.assertRaisesRegex(ValueError, 'no provenance'):
                equivalence.run(record, generated, project=project)

    def test_air_entry_format_requires_the_exact_reviewed_native_helper_and_preserves_other_fields(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = json.loads(json.dumps(self.loot))
            source['pools'][0]['entries'][0] = dict(type='minecraft:item', name='minecraft:air', weight=7, quality=-2,
                conditions=[dict(condition='minecraft:random_chance', chance=.7)])
            target = json.loads(json.dumps(source))
            target['pools'][0]['entries'][0]['type'] = 'testmod:modporter_legacy_air'
            del target['pools'][0]['entries'][0]['name']
            name = 'data/testmod/loot_table/blocks/t.json'
            record = self.baseline(root / 'b', {name: source})
            project = root / 'c'
            generated = project / 'src/generated/resources'
            self.tree(generated, {name: target})
            self.assertFalse(equivalence.run(record, generated, project=project)['passed'])
            template = Path(__file__).resolve().parents[3] / 'src/main/resources/rules/neoforge1211to2612/LegacyAirLootItem.java.template'
            helper = project / 'src/main/java/com/modporter/generated/testmod/v2612/loot/LegacyAirLootItem.java'
            helper.parent.mkdir(parents=True)
            helper.write_text(template.read_text().replace('@PACKAGE@', 'com.modporter.generated.testmod.v2612.loot').replace('@MODID@', 'testmod'))
            report = equivalence.run(record, generated, project=project, air_template=template)
            self.assertTrue(report['passed'], report['findings'])
            self.assertEqual(report['rules']['loot-air-native-entry']['applied'], 1)
            self.assertEqual(len(report['supportContracts']), 1)
            target['pools'][0]['entries'][0]['weight'] = 8
            self.tree(generated, {name: target})
            self.assertFalse(equivalence.run(record, generated, project=project, air_template=template)['passed'])
            helper.write_text(helper.read_text().replace('new ItemStack(Items.AIR)', 'ItemStack.EMPTY'))
            with self.assertRaisesRegex(ValueError, 'differs from the reviewed'):
                equivalence.run(record, generated, project=project, air_template=template)


    def test_non_strict_custom_data_ingredient_only_changes_its_discriminator(self):
        name = 'data/testmod/recipe/components.json'
        component = dict(type='neoforge:components', items='testmod:shard', components={'minecraft:custom_data':{'challenge':7,'nested':[1,2,3]}})
        potion = dict(type='neoforge:components', items='minecraft:potion', components={'minecraft:potion_contents':{'potion':'minecraft:strength'}})
        damage = dict(type='neoforge:components', items='testmod:scepter', components={'minecraft:damage':9})
        compound = dict(type='neoforge:compound', children=[potion])
        old = dict(type='minecraft:crafting_shapeless', ingredients=[component, compound, damage], result={'id':'testmod:halo'})
        target = dict(old, ingredients=[dict(component), dict(compound), dict(damage)])
        target['ingredients'][0]['neoforge:ingredient_type'] = target['ingredients'][0].pop('type')
        target['ingredients'][1] = {'neoforge:ingredient_type': 'neoforge:compound',
                                     'children': [{'neoforge:ingredient_type': 'neoforge:components',
                                                   'items': 'minecraft:potion',
                                                   'components': {'minecraft:potion_contents': {'potion': 'minecraft:strength'}}}]}
        target['ingredients'][2]['neoforge:ingredient_type'] = target['ingredients'][2].pop('type')
        compared, findings, _ = equivalence.compare_trees({name:old}, {name:target})
        self.assertFalse(findings, findings)
        self.assertTrue(compared[0]['equal'])
        for changed in [dict(component, strict=True), dict(component, components={'minecraft:damage': -1}),
                        dict(component, components={'minecraft:potion_contents': {'potion': 'minecraft:strength', 'custom_effects': []}}),
                        dict(component, components={'minecraft:custom_data':'{challenge:7}'}),
                        dict(component, components={'minecraft:custom_name': '"x"'})]:
            _, findings, _ = equivalence.compare_trees({name:dict(old,ingredients=[changed])}, {name:target})
            self.assertEqual(findings[0]['kind'], 'no-26.1.2-form')

    def test_smithing_trim_pattern_is_bound_to_source_registry_key_and_input_digest(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / 'input'
            self.tree(source / 'src/main/resources', {'data/testmod/trim_pattern/nested/pattern.json': {
                'asset_id': 'testmod:different_visual_asset', 'template_item': 'testmod:template', 'description': 'Pattern'}})
            digest = equivalence.tree_digest(source)
            old = {'type': 'minecraft:smithing_trim', 'template': {'item': 'testmod:template'},
                   'base': {'tag': 'minecraft:trimmable_armor'}, 'addition': {'tag': 'minecraft:trim_materials'}}
            name = 'data/testmod/recipe/trim.json'
            record = self.baseline(root / 'b', {name: old}, digest)
            target = dict(type='minecraft:smithing_trim', template='testmod:template', base='#minecraft:trimmable_armor',
                          addition='#minecraft:trim_materials', pattern='testmod:nested/pattern')
            self.tree(root / 'c', {name: target})
            pinned = Path(__file__).resolve().parents[3] / 'src/main/resources/rules/neoforge1211to2612/vanilla-trim-patterns.json'
            result = equivalence.run(record, root / 'c', digest, input_root=source, trim_patterns_file=pinned)
            self.assertTrue(result['passed'], result['findings'])
            self.assertEqual(result['rules']['smithing-trim-explicit-pattern']['applied'], 1)
            self.assertEqual(result['supportContracts'][0]['files'][0]['pattern'], 'testmod:nested/pattern')
            self.tree(root / 'c', {name: dict(target, pattern='testmod:different_visual_asset')})
            self.assertFalse(equivalence.run(record, root / 'c', digest, input_root=source, trim_patterns_file=pinned)['passed'])
            with self.assertRaisesRegex(ValueError, 'exact baseline'):
                equivalence.run(record, root / 'c', digest, trim_patterns_file=pinned)
            self.tree(source / 'src/main/resources', {'data/testmod/trim_pattern/another.json': {
                'template_item': 'testmod:template', 'asset_id': 'testmod:another', 'description': 'Another'}})
            with self.assertRaisesRegex(ValueError, 'exact baseline'):
                equivalence.run(record, root / 'c', digest, input_root=source, trim_patterns_file=pinned)

    def test_smithing_trim_unbound_ambiguous_tag_union_and_contradictory_pattern_refuse(self):
        name = 'data/testmod/recipe/trim.json'
        base = {'type': 'minecraft:smithing_trim', 'template': {'item': 'testmod:template'},
                'base': {'tag': 'minecraft:trimmable_armor'}, 'addition': {'tag': 'minecraft:trim_materials'}}
        bindings = {'testmod:template': ['testmod:pattern']}
        for recipe, bound in [
                (base, None), (base, {'testmod:template': ['testmod:one', 'testmod:two']}),
                (dict(base, template={'tag': 'testmod:templates'}), bindings),
                (dict(base, template=[{'item': 'testmod:template'}, {'item': 'testmod:other'}]), bindings),
                (dict(base, pattern='testmod:wrong'), bindings)]:
            _, findings, _ = equivalence.compare_trees({name: recipe}, {name: {}}, trim_patterns=bound)
            self.assertEqual(findings[0]['kind'], 'no-26.1.2-form')

    def test_empty_nested_loot_table_and_embedded_shaped_pattern_keys_normalize(self):
        loot_name = 'data/testmod/loot_table/entities/empty_ref.json'
        loot_1211 = {'type': 'minecraft:entity', 'pools': [{'rolls': 1.0, 'entries': [
            {'type': 'minecraft:loot_table', 'value': 'minecraft:empty'},
            {'type': 'minecraft:item', 'name': 'minecraft:paper'},
        ]}]}
        loot_2612 = {'type': 'minecraft:entity', 'pools': [{'rolls': 1.0, 'entries': [
            {'type': 'minecraft:empty'},
            {'type': 'minecraft:item', 'name': 'minecraft:paper'},
        ]}]}
        recipe_name = 'data/testmod/recipe/custom_shaped.json'
        recipe_1211 = {'type': 'testmod:custom_shaped', 'pattern': ['AA', 'AA'], 'key': {'A': {'item': 'minecraft:arrow'}}}
        recipe_2612 = {'type': 'testmod:custom_shaped', 'pattern': ['AA', 'AA'], 'key': {'A': 'minecraft:arrow'}}
        compared, findings, applied = equivalence.compare_trees(
            {loot_name: loot_1211, recipe_name: recipe_1211},
            {loot_name: loot_2612, recipe_name: recipe_2612})
        self.assertFalse(findings, findings)
        self.assertEqual(len(compared), 2)
        self.assertEqual(applied['loot-empty-nested-table'], 1)
        self.assertEqual(applied['recipe-ingredient-holder-set'], 1)


if __name__ == '__main__':
    unittest.main()
