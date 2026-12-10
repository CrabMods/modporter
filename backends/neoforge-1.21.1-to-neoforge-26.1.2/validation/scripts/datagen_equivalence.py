"""Recipe and loot table JSON of a 26.1.2 data run against the 1.21.1 data run of the same input.

Library helpers whose 26.1.2 counterpart differs are ported as replicas of their 1.21.1 bodies (Neo2612LibraryDatagen
REPLICA helpers and loot re-exports); a replica is judged by what it generates. This gate (modporter.datagen-equivalence.v1)
compares every recipe and loot table JSON file of the 26.1.2 data run with the file of the same path of the 1.21.1 data
run, after applying the codec-backed format/default rules listed in RULES. Each rule cites the codecs of
both versions and changes vanilla's own data the same way (`--vanilla` re-checks that over the two vanilla jars). Both
runs must provide the same recipe and loot table paths. The candidate may also provide provenance-bound carried outputs
of unavailable optional integrations; these join the checked generated tree, and collisions refuse. Any other difference
is a finding, and a finding fails the gate.

The 1.21.1 baseline is a record (modporter.datagen-baseline.v1): the generated resource root of a hidden 1.21.1 data run
of the exact input (bound by its tree digest), every generated file's SHA-256, and how the run was made.
"""
import argparse
import copy
import hashlib
import json
import re
from pathlib import Path
import sys
import zipfile

SCHEMA = 'modporter.datagen-equivalence.v1'
BASELINE_SCHEMA = 'modporter.datagen-baseline.v1'
KINDS = ('recipe', 'loot_table')

# Ingredient-bearing fields that use the vanilla ingredient codec in both versions.
INGREDIENT_FIELDS = {
    'minecraft:crafting_shaped': dict(map=['key']),
    'create:mechanical_crafting': dict(map=['key']),
    'minecraft:crafting_shapeless': dict(list=['ingredients']),
    'minecraft:smelting': dict(single=['ingredient']),
    'minecraft:blasting': dict(single=['ingredient']),
    'minecraft:smoking': dict(single=['ingredient']),
    'minecraft:campfire_cooking': dict(single=['ingredient']),
    'minecraft:stonecutting': dict(single=['ingredient']),
    'minecraft:smithing_transform': dict(single=['base'], optional=['template', 'addition']),
    'minecraft:smithing_trim': dict(single=['template', 'base', 'addition']),
}
# Recipe types whose `result` is an item stack in both versions (1.21.1 ItemStack.STRICT_CODEC / CODEC,
# 26.1.2 ItemStackTemplate.CODEC).
STACK_RESULTS = {'minecraft:crafting_shaped', 'minecraft:crafting_shapeless', 'minecraft:smelting', 'minecraft:blasting',
                 'minecraft:smoking', 'minecraft:campfire_cooking', 'minecraft:stonecutting', 'minecraft:smithing_transform',
                 'create:mechanical_crafting'}
# These Create serializers use ProcessingRecipeSerializer, which interleaves vanilla and fluid inputs.
CREATE_PROCESSING = {f'create:{name}' for name in (
    'crushing', 'milling', 'cutting', 'splashing', 'sandpaper_polishing', 'deploying', 'mixing',
    'compacting', 'pressing', 'filling', 'emptying', 'haunting', 'item_application',
)}
ITEM_RENAMES = {'minecraft:chain': 'minecraft:iron_chain'}

RULES = {
    'vanilla-ingredient-item-rename': (
        'Minecraft 26.1.2 DataFixers.java:1616, sha256 '
        'd542bd4fcd4cf3d199c22373618b3b42f3a3fe66ae4ce0932c88f590f0740eb7: '
        'ItemRenameFix v4541 maps minecraft:chain to minecraft:iron_chain. Apply this only to source item '
        'references in known ingredient fields, preserving tags, other namespaces and all target values.'),
    'smithing-trim-explicit-pattern': (
        '1.21.1 SmithingTrimRecipe#assemble calls TrimPatterns#getFromTemplate, matching the pattern template_item. '
        '26.1.2 SmithingTrimRecipe.MAP_CODEC stores an explicit TrimPattern.CODEC holder key. Only a direct singleton '
        'template with one pattern in the bound 1.21.1 vanilla and input resources is converted. The pattern is the '
        'registry file key, not asset_id. Tags, unions, custom ingredients, absent and ambiguous bindings refuse.'),
    'recipe-ingredient-holder-set': (
        '1.21.1 ingredients are {"item": id} / {"tag": id} map ingredients or lists of them (NeoForge '
        'CraftingHelper#makeIngredientCodec); 26.1.2 Ingredient.CODEC (IngredientCodecs#codec over HolderSetCodec) writes '
        '"id", "#tag", a homogeneous id list, or a neoforge:compound of mixed children (Neo2612RecipeData). Same items and '
        'tags in the same order, including compound/intersection/difference children. Non-strict neoforge:components '
        'with positive custom_data object values, non-negative integer damage (ExtraCodecs.NON_NEGATIVE_INT), or '
        'potion_contents without custom_effects/custom_name changes only the ingredient discriminator: each codec reads '
        'the same value format and compares by equality. Strict/exhaustive and other component codecs refuse.'),
    'recipe-result-default-count': (
        '1.21.1 ItemStack.CODEC writes "count" always (ExtraCodecs.intRange(1, 99).fieldOf("count").orElse(1), '
        'ItemStack.java:107); 26.1.2 ItemStackTemplate.MAP_CODEC omits the default (optionalFieldOf("count", 1), '
        'ItemStackTemplate.java:24). Both read an absent count as 1.'),
    'recipe-result-item-rename': (
        'Minecraft 26.1.2 DataFixers.java:1616 ItemRenameFix v4541 renames minecraft:chain to minecraft:iron_chain. '
        'Apply the rename to the old item stack result id, keeping recipe keys, counts and component patches exact.'),
    'create-processing-ingredient-codecs': (
        'Create ProcessingRecipeSerializer encodes item inputs with 1.21.1 Ingredient.CODEC and 26.1.2 '
        'LegacyEmptyIngredient.CODEC. The latter reads singleton item/tag objects and their native holder-set strings. '
        'Compare both representations and migrate the source discriminator of Create BlockTagIngredient. '
        'NeoForge IntersectionIngredient retains a list of the same Ingredient children; migrate its discriminator '
        'and the singleton item/tag children in that order. '
        'Leave fluid inputs, other custom ingredient fields, order, multiplicity and results unchanged.'),
    'recipe-notification-default': (
        '1.21.1 ShapedRecipe.Serializer.CODEC and 26.1.2 Recipe.CommonInfo.MAP_CODEC both read '
        'show_notification with optionalFieldOf(..., true). Canonicalize only the explicit boolean true and '
        'the absent default for minecraft:crafting_shaped on either side; false and other recipe types remain exact.'),
    'loot-air-native-entry': (
        'The exact generated LegacyAirLootItem registers its native singleton codec and emits new ItemStack(Items.AIR), '
        'as the source LootItem did. Only the AIR entry discriminator/name change; weight, quality, conditions, '
        'functions and containing pools are retained. The generated source must equal the reviewed template.'),
    'loot-empty-nested-table': (
        '1.21.1 NestedLootTable.lootTableReference(BuiltInLootTables.EMPTY) writes {"type": "minecraft:loot_table", '
        '"value": "minecraft:empty"} and 26.1.2 EmptyLootItem.emptyItem() writes {"type": "minecraft:empty"}; '
        'both emit zero items while retaining weight, quality, conditions and functions (BuiltInLootTables.EMPTY was removed in 26.1.2).'),
}


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def tree_digest(root):
    """RouteCandidateSupport.ps1 Get-TreeDigest: SHA-256 over "path<TAB>sha256<TAB>bytes<LF>" rows in ordinal path order."""
    root = Path(root)
    rows = sorted((path.relative_to(root).as_posix(), sha(path), path.stat().st_size) for path in root.rglob('*') if path.is_file())
    return hashlib.sha256(''.join(f'{p}\t{h}\t{b}\n' for p, h, b in rows).encode('utf-8')).hexdigest()


def recipe_type(recipe):
    raw = recipe.get('type') if isinstance(recipe, dict) else None
    if not isinstance(raw, str):
        return None
    return raw if ':' in raw else 'minecraft:' + raw


def valid_component_entry(key, data):
    if not isinstance(key, str) or key.startswith('!'):
        return False
    full = key if ':' in key else 'minecraft:' + key
    if full == 'minecraft:custom_data':
        return isinstance(data, dict)
    if full == 'minecraft:damage':
        return type(data) is int and data >= 0
    if full == 'minecraft:potion_contents':
        if isinstance(data, str):
            return bool(data.strip())
        if isinstance(data, dict) and set(data).issubset({'potion', 'custom_color'}):
            potion_ok = 'potion' not in data or (isinstance(data['potion'], str) and bool(data['potion'].strip()))
            color_ok = 'custom_color' not in data or type(data['custom_color']) is int
            return potion_ok and color_ok
        return False
    return False


def rename_component_items(items, where, applied):
    def rename_one(item):
        if not isinstance(item, str):
            raise ValueError(f'Component ingredient item is not a string: {where}')
        if item.startswith('#'):
            return item
        replacement = ITEM_RENAMES.get(item if ':' in item else f'minecraft:{item}')
        if replacement is not None:
            applied['vanilla-ingredient-item-rename'] = applied.get('vanilla-ingredient-item-rename', 0) + 1
            return replacement
        return item

    if isinstance(items, str):
        return rename_one(items)
    if isinstance(items, list) and items:
        return [rename_one(item) for item in items]
    raise ValueError(f'Component ingredient items must be a string or non-empty list: {where}')


def ingredient(value, where, applied):
    if isinstance(value, list):
        if not value:
            raise ValueError(f'Empty ingredient has no 26.1.2 form: {where}')
        children = [ingredient(child, f'{where}[{index}]', applied) for index, child in enumerate(value)]
        if len(children) == 1:
            return children[0]
        if all(isinstance(child, str) and not child.startswith('#') for child in children):
            return children
        return {'neoforge:ingredient_type': 'neoforge:compound', 'children': children}
    if isinstance(value, dict):
        if value.get('type') == 'neoforge:compound':
            keys = [k for k in ('children', 'ingredients') if k in value]
            if len(keys) != 1 or not isinstance(value[keys[0]], list) or not value[keys[0]]:
                raise ValueError(f'Compound ingredient needs one non-empty children list: {where}')
            key = keys[0]
            return {'neoforge:ingredient_type': 'neoforge:compound',
                    'children': [ingredient(child, f'{where}.{key}[{i}]', applied) for i, child in enumerate(value[key])]}
        if value.get('type') == 'neoforge:intersection':
            children = value.get('children')
            if not isinstance(children, list) or not children:
                raise ValueError(f'Intersection ingredient needs a non-empty children list: {where}')
            return {'neoforge:ingredient_type': 'neoforge:intersection',
                    'children': [ingredient(child, f'{where}.children[{i}]', applied) for i, child in enumerate(children)]}
        if value.get('type') == 'neoforge:difference':
            if 'base' not in value or 'subtracted' not in value:
                raise ValueError(f'Difference ingredient needs base and subtracted: {where}')
            return {'neoforge:ingredient_type': 'neoforge:difference',
                    'base': ingredient(value['base'], f'{where}.base', applied),
                    'subtracted': ingredient(value['subtracted'], f'{where}.subtracted', applied)}
        if value.get('type') == 'neoforge:components':
            if value.get('strict', False) is not False:
                raise ValueError(f'Strict component ingredient needs an item-default field contract: {where}')
            components = value.get('components')
            if not isinstance(components, dict) or not all(valid_component_entry(k, v) for k, v in components.items()):
                raise ValueError(f'Component ingredient needs a component-value field contract: {where}')
            if 'items' not in value:
                raise ValueError(f'Component ingredient has no items: {where}')
            migrated = {k: copy.deepcopy(v) for k, v in value.items() if k != 'type'}
            migrated['items'] = rename_component_items(migrated['items'], f'{where}.items', applied)
            return {'neoforge:ingredient_type': value['type'], **migrated}
        if 'neoforge:ingredient_type' in value or 'type' in value:
            raise ValueError(f'Custom ingredient needs its own field contract: {where}')
        if set(value) == {'item'}:
            item = value['item']
            if not isinstance(item, str):
                raise ValueError(f'1.21.1 ingredient item is not an identifier string: {where}')
            replacement = ITEM_RENAMES.get(item if ':' in item else f'minecraft:{item}')
            if replacement is not None:
                rule = 'vanilla-ingredient-item-rename'
                applied[rule] = applied.get(rule, 0) + 1
                return replacement
            return item
        if set(value) == {'tag'}:
            return '#' + value['tag']
        raise ValueError(f'1.21.1 ingredient value needs exactly one of item or tag: {where}')
    if isinstance(value, str):
        return value
    raise ValueError(f'Ingredient is not a string, list or object: {where}')


def create_processing_inputs(recipe, where, applied, source):
    if recipe_type(recipe) not in CREATE_PROCESSING or not isinstance(recipe.get('ingredients'), list):
        return recipe
    result = copy.deepcopy(recipe)
    for index, value in enumerate(recipe['ingredients']):
        if not isinstance(value, dict):
            continue
        if set(value) == {'item'} and isinstance(value['item'], str):
            result['ingredients'][index] = ingredient(value, f'{where}#ingredients[{index}]', applied) if source else value['item']
        elif set(value) == {'tag'} and isinstance(value['tag'], str):
            result['ingredients'][index] = '#' + value['tag']
        elif source and set(value) == {'type', 'tag'} and value['type'] == 'create:block_tag_ingredient':
            result['ingredients'][index] = {'neoforge:ingredient_type': value['type'], 'tag': value['tag']}
        elif source and set(value) == {'type', 'children'} and value['type'] == 'neoforge:intersection':
            children = value['children']
            if isinstance(children, list) and len(children) >= 2 and all(
                    isinstance(child, dict) and set(child) in ({'item'}, {'tag'}) for child in children):
                result['ingredients'][index] = {
                    'neoforge:ingredient_type': value['type'],
                    'children': [ingredient(child, f'{where}#ingredients[{index}].children[{i}]', applied)
                                 for i, child in enumerate(children)],
                }
    if result['ingredients'] != recipe['ingredients']:
        applied['create-processing-ingredient-codecs'] = 1
    return result


def normalize_recipe(recipe, where, applied, trim_patterns=None):
    """The 1.21.1 recipe in its 26.1.2 form under RULES, or the recipe unchanged when its type has no rule here."""
    kind = recipe_type(recipe)
    result = copy.deepcopy(recipe)
    fields = INGREDIENT_FIELDS.get(kind)
    if fields:
        before = json.dumps(result, sort_keys=True)
        for name in fields.get('single', []):
            result[name] = ingredient(recipe[name], f'{where}#{name}', applied)
        for name in fields.get('list', []):
            result[name] = [ingredient(value, f'{where}#{name}[{index}]', applied) for index, value in enumerate(recipe[name])]
        for name in fields.get('map', []):
            result[name] = {key: ingredient(value, f'{where}#{name}.{key}', applied) for key, value in recipe[name].items()}
        for name in fields.get('optional', []):
            if name not in recipe:
                continue
            if recipe[name] == []:
                del result[name]
            else:
                result[name] = ingredient(recipe[name], f'{where}#{name}', applied)
        if json.dumps(result, sort_keys=True) != before:
            applied['recipe-ingredient-holder-set'] = applied.get('recipe-ingredient-holder-set', 0) + 1
    elif (isinstance(recipe.get('pattern'), list) and recipe['pattern'] and
          all(isinstance(row, str) for row in recipe['pattern']) and
          isinstance(recipe.get('key'), dict) and recipe['key'] and
          all(isinstance(k, str) and len(k) == 1 and isinstance(v, (dict, list)) for k, v in recipe['key'].items())):
        before = json.dumps(result, sort_keys=True)
        result['key'] = {key: ingredient(value, f'{where}#key.{key}', applied) for key, value in recipe['key'].items()}
        if json.dumps(result, sort_keys=True) != before:
            applied['recipe-ingredient-holder-set'] = applied.get('recipe-ingredient-holder-set', 0) + 1
    result = create_processing_inputs(result, where, applied, source=True)
    if kind == 'minecraft:smithing_trim':
        template = result.get('template')
        if not isinstance(template, str) or template.startswith('#'):
            raise ValueError(f'Smithing trim pattern requires one direct template item: {where}')
        item = template if ':' in template else 'minecraft:' + template
        patterns = (trim_patterns or {}).get(item, [])
        if len(patterns) != 1:
            raise ValueError(f'Smithing trim pattern for {item} is not uniquely source-bound: {patterns}: {where}')
        if 'pattern' in result and result['pattern'] != patterns[0]:
            raise ValueError(f'Smithing trim explicit pattern contradicts its source template: {where}')
        result['pattern'] = patterns[0]
        applied['smithing-trim-explicit-pattern'] = applied.get('smithing-trim-explicit-pattern', 0) + 1
    if kind in STACK_RESULTS and isinstance(result.get('result'), dict):
        stack = result['result']
        if stack.get('count') == 1:
            del stack['count']
            applied['recipe-result-default-count'] = applied.get('recipe-result-default-count', 0) + 1
        item = stack.get('id')
        if isinstance(item, str) and (replacement := ITEM_RENAMES.get(item if ':' in item else f'minecraft:{item}')):
            stack['id'] = replacement
            applied['recipe-result-item-rename'] = 1
    return notification_default(result, applied)


def notification_default(recipe, applied):
    result = copy.deepcopy(recipe)
    if recipe_type(result) == 'minecraft:crafting_shaped' and result.get('show_notification') is True:
        del result['show_notification']
        applied['recipe-notification-default'] = 1
    return result


def normalize(kind, value, where, applied, air_type=None, trim_patterns=None):
    if kind == 'recipe':
        return normalize_recipe(value, where, applied, trim_patterns)
    result = copy.deepcopy(value)
    def walk(node):
        if isinstance(node, list):
            for child in node:
                walk(child)
        elif isinstance(node, dict):
            for key, children in node.items():
                if key in ('entries', 'children') and isinstance(children, list):
                    for entry in children:
                        if not isinstance(entry, dict):
                            continue
                        if air_type and entry.get('type') in ('item', 'minecraft:item') and entry.get('name') in ('air', 'minecraft:air'):
                            entry['type'] = air_type
                            del entry['name']
                            applied['loot-air-native-entry'] = applied.get('loot-air-native-entry', 0) + 1
                        elif entry.get('type') in ('loot_table', 'minecraft:loot_table') and entry.get('value') in ('empty', 'minecraft:empty'):
                            entry['type'] = 'minecraft:empty'
                            del entry['value']
                            applied['loot-empty-nested-table'] = applied.get('loot-empty-nested-table', 0) + 1
                walk(children)
    walk(result)
    return result


def differences(expected, actual, pointer=''):
    """JSON differences; numbers compare by value (the codecs read 1 and 1.0 alike), everything else exactly."""
    if isinstance(expected, dict) and isinstance(actual, dict):
        found = []
        for key in sorted(set(expected) | set(actual)):
            if key not in actual:
                found.append(dict(pointer=f'{pointer}/{key}', kind='missing', expected=expected[key]))
            elif key not in expected:
                found.append(dict(pointer=f'{pointer}/{key}', kind='extra', actual=actual[key]))
            else:
                found += differences(expected[key], actual[key], f'{pointer}/{key}')
        return found
    if isinstance(expected, list) and isinstance(actual, list):
        if len(expected) != len(actual):
            return [dict(pointer=pointer or '/', kind='length', expected=expected, actual=actual)]
        found = []
        for index, (left, right) in enumerate(zip(expected, actual)):
            found += differences(left, right, f'{pointer}/{index}')
        return found
    numbers = (int, float)
    if isinstance(expected, numbers) and isinstance(actual, numbers) and not isinstance(expected, bool) and not isinstance(actual, bool):
        return [] if expected == actual else [dict(pointer=pointer or '/', kind='value', expected=expected, actual=actual)]
    if type(expected) is type(actual) and expected == actual:
        return []
    return [dict(pointer=pointer or '/', kind='value', expected=expected, actual=actual)]


def kind_of(relative):
    parts = relative.split('/')
    if len(parts) >= 4 and parts[0] == 'data' and parts[2] in KINDS and relative.endswith('.json'):
        return parts[2]
    return None


def scan(root, legacy_recipe_paths=False):
    files = {}
    for path in sorted(Path(root).rglob('*.json')):
        relative = path.relative_to(root).as_posix()
        if '.cache' in relative.split('/'):
            continue
        parts = relative.split('/')
        if legacy_recipe_paths and len(parts) >= 4 and parts[0] == 'data' and parts[2] == 'recipes':
            # The signed source baseline contains the original custom provider's output path.
            # Compare its recipe payload with the target provider's corrected singular directory.
            parts[2] = 'recipe'
            relative = '/'.join(parts)
        if kind_of(relative):
            if relative in files:
                raise ValueError(f'Data baseline contains two sources for {relative}')
            files[relative] = path
    return files


def compare_trees(baseline, candidate, air_type=None, trim_patterns=None):
    """Compare (relative path -> loaded JSON) maps; returns (compared entries, findings, applied rule counts)."""
    applied, compared, findings = {}, [], []
    for relative in sorted(set(baseline) - set(candidate)):
        findings.append(dict(path=relative, kind='missing-in-26.1.2'))
    for relative in sorted(set(candidate) - set(baseline)):
        findings.append(dict(path=relative, kind='extra-in-26.1.2'))
    for relative in sorted(set(baseline) & set(candidate)):
        rules = {}
        try:
            expected = normalize(kind_of(relative), baseline[relative], relative, rules, air_type, trim_patterns)
        except (ValueError, KeyError, TypeError, AttributeError) as error:
            # A 1.21.1 recipe the rules cannot map (an empty ingredient, a missing or malformed vanilla field).
            findings.append(dict(path=relative, kind='no-26.1.2-form', detail=f'{type(error).__name__}: {error}'))
            continue
        actual = candidate[relative]
        if kind_of(relative) == 'recipe':
            actual = notification_default(create_processing_inputs(actual, relative, rules, source=False), rules)
        delta = differences(expected, actual)
        for name, count in rules.items():
            applied[name] = applied.get(name, 0) + count
        compared.append(dict(path=relative, equal=not delta, rules=sorted(rules)))
        if delta:
            findings.append(dict(path=relative, kind='content', differences=delta[:20]))
    return compared, findings, applied


def load_tree(files):
    return {relative: json.loads(Path(path).read_text(encoding='utf-8')) for relative, path in files.items()}


def verify_baseline(record_path, input_digest=None):
    record = json.loads(Path(record_path).read_text(encoding='utf-8'))
    if record.get('schema') != BASELINE_SCHEMA:
        raise ValueError('Not a 1.21.1 data run baseline record')
    root = Path(record['root'])
    present = {path.relative_to(root).as_posix(): path for path in root.rglob('*') if path.is_file()
               and '.cache' not in path.relative_to(root).parts}
    if set(present) != set(record['files']):
        raise ValueError(f'Baseline files differ from their record: {sorted(set(present) ^ set(record["files"]))[:10]}')
    for relative, expected in record['files'].items():
        if sha(present[relative]) != expected:
            raise ValueError(f'Baseline file changed: {relative}')
    if input_digest is not None and record['input']['treeDigest'] != input_digest:
        raise ValueError(f'Baseline was made from another 1.21.1 input: {record["input"]["treeDigest"]} != {input_digest}')
    return record, root


def carried_outputs(project, generated):
    """Only the provenance-bound carried root may join generated outputs; identical-path collisions also refuse."""
    provenance = project / 'MODPORTER-PROVENANCE.json'
    record = json.loads(provenance.read_text(encoding='utf-8-sig')).get('carriedDataOutputs') if provenance.is_file() else None
    if record is None:
        if (project / 'src/carried/resources').is_dir() and any((project / 'src/carried/resources').rglob('*.json')):
            raise ValueError('Carried resources have no provenance record')
        return {}, None
    if record.get('root') != 'src/carried/resources' or record.get('rule') != 'neo2612-optional-integration-carried-output':
        raise ValueError('Unrecognized carried resource root/rule')
    root = project / record['root']
    expected = {f['path']: f['sha256'] for f in record['files']}
    if len(expected) != len(record['files']):
        raise ValueError('Duplicate carried resource record')
    present = {p.relative_to(root).as_posix(): p for p in root.rglob('*') if p.is_file()}
    if set(present) != set(expected):
        raise ValueError('Carried resource file set differs from provenance')
    for name, path in present.items():
        if path.is_symlink() or not path.resolve().is_relative_to(root.resolve()) or sha(path) != expected[name]:
            raise ValueError(f'Carried resource changed or escaped its root: {name}')
        if name in generated:
            raise ValueError(f'Generated/carried resource collision: {name}')
    selected = {name: p for name, p in present.items() if kind_of(name)}
    return selected, dict(root=str(root.resolve()), provenance=dict(path=str(provenance.resolve()), sha256=sha(provenance)),
                          files={name: sha(p) for name, p in selected.items()})


def air_contract(project, template):
    files = sorted((project / 'src/main/java/com/modporter/generated').glob('*/v2612/loot/LegacyAirLootItem.java'))
    if not files:
        return None, []
    if len(files) != 1 or template is None:
        raise ValueError('AIR loot helper needs its one reviewed native codec template')
    path = files[0]
    mod = path.parent.parent.parent.name
    if not re.fullmatch(r'[a-z][a-z0-9_]*', mod):
        raise ValueError('Invalid AIR loot helper mod id')
    package = path.relative_to(project / 'src/main/java').parent.as_posix().replace('/', '.')
    expected = Path(template).read_text(encoding='utf-8').replace('@PACKAGE@', package).replace('@MODID@', mod)
    if path.read_text(encoding='utf-8') != expected:
        raise ValueError('AIR loot helper differs from the reviewed native codec template')
    return mod + ':modporter_legacy_air', [dict(source=dict(path=str(path.resolve()), sha256=sha(path)),
        template=dict(path=str(Path(template).resolve()), sha256=sha(template)), type=mod + ':modporter_legacy_air')]


def trim_pattern_contract(roots, pinned):
    """Bind pattern REGISTRY keys to source template_item fields, independently of the generator's Kotlin rule."""
    if pinned is None:
        raise ValueError('Smithing trim equivalence needs the pinned 1.21.1 vanilla pattern bindings')
    pinned = Path(pinned)
    data = json.loads(pinned.read_text(encoding='utf-8'))
    if data.get('from') != 'neoforge@1.21.1' or not isinstance(data.get('patterns'), dict):
        raise ValueError('Invalid pinned trim pattern bindings')
    patterns = dict(data['patterns'])
    files, own = [], {}
    for root in roots:
        root = Path(root)
        for path in sorted((root / 'data').glob('*/trim_pattern/**/*.json')):
            if path.is_symlink() or not path.resolve().is_relative_to(root.resolve()):
                raise ValueError(f'Trim pattern escapes source resource root: {path}')
            relative = path.relative_to(root).as_posix()
            parts = relative.split('/')
            key = parts[1] + ':' + '/'.join(parts[3:])[:-5]
            value = json.loads(path.read_text(encoding='utf-8')).get('template_item')
            if not isinstance(value, str):
                raise ValueError(f'Source trim pattern {key} has no literal template_item: {path}')
            item = value if ':' in value else 'minecraft:' + value
            if key in own and own[key] != item:
                raise ValueError(f'Conflicting source trim pattern templates: {key}')
            own[key] = item
            files.append(dict(path=str(path.resolve()), sha256=sha(path), pattern=key, template=item))
    patterns.update(own)
    by_template = {}
    for key, item in sorted(patterns.items()):
        if not isinstance(item, str) or not re.fullmatch(r'[a-z0-9_.-]+:[a-z0-9/._-]+', item):
            raise ValueError(f'Invalid source trim template identifier: {item}')
        if not re.fullmatch(r'[a-z0-9_.-]+:[a-z0-9/._-]+', key):
            raise ValueError(f'Invalid source trim pattern identifier: {key}')
        by_template.setdefault(ITEM_RENAMES.get(item, item), []).append(key)
    return by_template, dict(rule='smithing-trim-explicit-pattern', pinned=dict(path=str(pinned.resolve()), sha256=sha(pinned)), files=files)


def run(baseline_record, candidate_root, input_digest=None, project=None, air_template=None, input_root=None, trim_patterns_file=None):
    record, root = verify_baseline(baseline_record, input_digest)
    baseline_files, candidate_files = scan(root, legacy_recipe_paths=True), scan(candidate_root)
    carried, carried_record, air_type, contracts = {}, None, None, []
    if project is not None:
        project = Path(project).resolve()
        if Path(candidate_root).resolve() != project / 'src/generated/resources':
            raise ValueError('Generated root does not belong to the supplied candidate project')
        carried, carried_record = carried_outputs(project, candidate_files)
        air_type, contracts = air_contract(project, air_template)
    old = load_tree(baseline_files)
    trim_patterns = None
    if any(recipe_type(value) == 'minecraft:smithing_trim' for value in old.values()):
        if input_root is None or tree_digest(input_root) != record['input']['treeDigest']:
            raise ValueError('Smithing trim bindings need the exact baseline 1.21.1 input tree')
        trim_patterns, proof = trim_pattern_contract([Path(input_root) / 'src/main/resources', Path(input_root) / 'src/generated/resources', root], trim_patterns_file)
        contracts.append(proof)
    compared, findings, applied = compare_trees(old, load_tree(candidate_files | carried), air_type, trim_patterns)
    return dict(
        schema=SCHEMA, passed=not findings and bool(compared), kinds=list(KINDS),
        baseline=dict(record=str(Path(baseline_record).resolve()), recordSha256=sha(baseline_record), root=str(root),
                      files={k: sha(v) for k, v in baseline_files.items()}),
        candidate=dict(root=str(Path(candidate_root).resolve()), files={k: sha(v) for k, v in candidate_files.items()}),
        carried=carried_record, supportContracts=contracts,
        comparedCount=len(compared), equalCount=sum(1 for entry in compared if entry['equal']),
        rules={name: dict(text=RULES[name], applied=count) for name, count in sorted(applied.items())},
        compared=compared, findings=findings)


def jar_tree(jar):
    with zipfile.ZipFile(jar) as archive:
        return {name: json.loads(archive.read(name).decode('utf-8')) for name in archive.namelist()
                if name.startswith('data/minecraft/') and kind_of(name)}


def vanilla(old_jar, new_jar):
    """The rules over vanilla's own data: how many 1.21.1 files they make equal to the 26.1.2 file of the same path."""
    old, new = jar_tree(old_jar), jar_tree(new_jar)
    trim_patterns = {}
    with zipfile.ZipFile(old_jar) as archive:
        for name in archive.namelist():
            if name.startswith('data/minecraft/trim_pattern/') and name.endswith('.json'):
                template = json.loads(archive.read(name))['template_item']
                trim_patterns.setdefault(ITEM_RENAMES.get(template, template), []).append('minecraft:' + name.split('trim_pattern/', 1)[1][:-5])
    compared, findings, applied = compare_trees(old, new, trim_patterns=trim_patterns)
    content = [f for f in findings if f['kind'] == 'content']
    return dict(commonFiles=len(compared), equalAfterRules=sum(1 for e in compared if e['equal']),
                ruleApplications=applied, equalWithRule={name: sum(1 for e in compared if e['equal'] and name in e['rules'])
                                                        for name in RULES},
                differingFiles=len(content), onlyIn1211=sum(1 for f in findings if f['kind'] == 'missing-in-26.1.2'),
                onlyIn2612=sum(1 for f in findings if f['kind'] == 'extra-in-26.1.2'),
                differing=[f['path'] for f in content][:200])


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--baseline', type=Path, help='modporter.datagen-baseline.v1 record of the 1.21.1 data run')
    parser.add_argument('--candidate', type=Path, help='generated resource root of the 26.1.2 data run')
    parser.add_argument('--input', type=Path, help='the 1.21.1 input the candidate was ported from (its tree digest binds the baseline)')
    parser.add_argument('--project', type=Path, help='candidate module root for checked carried outputs and generated support')
    parser.add_argument('--air-loot-template', type=Path, help='reviewed LegacyAirLootItem native codec template')
    parser.add_argument('--trim-pattern-bindings', type=Path, help='pinned 1.21.1 vanilla trim pattern bindings')
    parser.add_argument('--output', type=Path)
    parser.add_argument('--vanilla', nargs=2, type=Path, metavar=('JAR_1211', 'JAR_2612'))
    args = parser.parse_args(argv)
    if args.vanilla:
        print(json.dumps(vanilla(*args.vanilla), indent=2))
        return 0
    if not (args.baseline and args.candidate and args.input and args.output):
        parser.error('--baseline, --candidate, --input and --output are required')
    if args.output.exists():
        raise SystemExit(f'Refusing to overwrite {args.output}')
    digest = tree_digest(args.input)
    report = run(args.baseline, args.candidate, digest, args.project, args.air_loot_template, args.input, args.trim_pattern_bindings)
    report['input'] = dict(root=str(args.input.resolve()), treeDigest=digest)
    args.output.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(dict(passed=report['passed'], compared=report['comparedCount'], equal=report['equalCount'],
                          findings=report['findings'][:10]), indent=2))
    return 0 if report['passed'] else 2


if __name__ == '__main__':
    sys.exit(main())
