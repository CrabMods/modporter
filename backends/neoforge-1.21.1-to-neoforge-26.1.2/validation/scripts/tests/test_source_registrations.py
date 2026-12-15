"""Registered item ids derive statically from DeferredRegister/Registrate source, or are refused."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
DERIVER = ROOT / 'scripts' / 'source_registrations.py'

MOD = '''package example;
public final class Example { public static final String MODID = "example"; private Example() {} }
'''
ITEMS = '''package example.registry;
import example.Example;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
public final class ModItems {
    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, Example.MODID);
    private static final String WAND = "stone_wand";
    // ITEMS.register("commented_out", Item::new) must not count
    public static final DeferredHolder<Item, Item> STONE = ITEMS.register(WAND, () -> new Item(new Item.Properties()));
    public static final DeferredHolder<Item, Item> CORE = ITEMS.register("core_" + "angel", () -> new Item(new Item.Properties()));
    public static void register(net.neoforged.bus.api.IEventBus bus) { ITEMS.register(bus); }
    public static int count() { return ITEMS.getEntries().size(); }
}
'''
BLOCKS = '''package example.registry;
import java.util.function.Supplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
public final class ModBlocks {
    public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(Registries.BLOCK, example.Example.MODID);
    public static final DeferredHolder<Block, Block> TUB = registerBlock("bath_tub", () -> new Block(null));
    public static final DeferredHolder<Block, Block> HIDDEN = BLOCKS.register("no_item", () -> new Block(null));
    private static <T extends Block> DeferredHolder<Block, T> registerBlock(String name, Supplier<T> block) {
        DeferredHolder<Block, T> holder = BLOCKS.register(name, block);
        registerBlockItem(name, holder);
        return holder;
    }
    private static <T extends Block> DeferredHolder<Item, Item> registerBlockItem(String name, DeferredHolder<Block, T> block) {
        return ModItems.ITEMS.register(name, () -> new BlockItem(block.get(), new Item.Properties()));
    }
    private static <T extends Block> DeferredHolder<Block, T> unused(String name, Supplier<T> block) {
        return registerBlock(name, block);
    }
}
'''


class SourceRegistrationTests(unittest.TestCase):
    def derive(self, files, extra_args=()):
        with tempfile.TemporaryDirectory(prefix='modporter-registrations-') as directory:
            root = Path(directory) / 'source'
            for name, text in files.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding='utf-8')
            output = Path(directory) / 'ids.json'
            result = subprocess.run([sys.executable, '-B', '-I', str(DERIVER), str(root), 'example', str(output), *extra_args],
                                    capture_output=True, text=True, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            document = json.loads(output.read_text(encoding='utf-8'))
            self.assertEqual(result.returncode, 2 if document['refused'] else 0, result.stderr)
            return document

    def base(self, items=ITEMS, blocks=BLOCKS):
        return {'src/main/java/example/Example.java': MOD,
                'src/main/java/example/registry/ModItems.java': items,
                'src/main/java/example/registry/ModBlocks.java': blocks}

    def test_block_item_factories_anchor_runtime_receipts_without_claiming_static_completeness(self):
        java = '''package example;
        import net.neoforged.neoforge.registries.DeferredHolder;
        import net.neoforged.neoforge.registries.DeferredRegister;
        public class Index {
            static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("example");
            static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("example");
            public static final class Blocks {
                static final DeferredHolder<Block, Block> A = create("clock", () -> new Clock());
                static final DeferredHolder<Block, Block> B = wall("shelf", () -> new Shelf());
                private static DeferredHolder<Block, Block> create(String name, Supplier<Block> make) {
                    return both(name, make, Items::asItem);
                }
                private static DeferredHolder<Block, Block> wall(String name, Supplier<Block> make) {
                    return both(name, make, block -> Items.add(block.getId().getPath(), () -> new WallItem(block.get())));
                }
                private static DeferredHolder<Block, Block> both(String path, Supplier<Block> create, Function<Holder, Holder> fn) {
                    final DeferredHolder<Block, Block> key = BLOCKS.register(path, create);
                    final DeferredHolder<Item, Item> item = fn.apply(key);
                    return key;
                }
            }
            public static final class Items {
                private static DeferredHolder<Item, Item> asItem(DeferredHolder<Block, Block> holder) {
                    return add(holder.getId().getPath(), () -> new BlockItem(holder.get()));
                }
                private static DeferredHolder<Item, Item> add(String path, Supplier<Item> make) {
                    return ITEMS.register(path, make);
                }
            }
        }'''
        def subset(text):
            result = self.derive({'src/main/java/example/Index.java': text})
            self.assertTrue(result['refused'])
            self.assertEqual(result['itemIds'], [])
            return result['provableSubsetItemIds']
        self.assertEqual(subset(java), ['example:clock', 'example:shelf'])
        self.assertEqual(subset(java.replace('fn.apply(key)', 'fn.apply(other)')), [])
        self.assertEqual(subset(java.replace('createBlocks("example")', 'createBlocks("other")')), [])
        self.assertEqual(subset(java.replace('holder.getId()', 'other.getId()')), ['example:shelf'])
        self.assertEqual(subset(java.replace('block.getId().getPath()', 'block.getId().getPath() + "_wall"')), ['example:clock'])

    def test_direct_constant_and_wrapper_registrations(self):
        document = self.derive(self.base())
        self.assertFalse(document['refused'], document['reasons'])
        self.assertEqual(document['itemIds'], ['example:bath_tub', 'example:core_angel', 'example:stone_wand'])
        self.assertEqual(document['evidenceFiles'], ['src/main/java/example/Example.java',
                                                     'src/main/java/example/registry/ModBlocks.java',
                                                     'src/main/java/example/registry/ModItems.java'])

    def test_pinned_files_reproduce_the_same_ids(self):
        full = self.derive(self.base())
        again = self.derive(self.base(), ['--files', *full['evidenceFiles']])
        self.assertEqual(again['itemIds'], full['itemIds'])

    def test_unenumerable_registrations_are_refused(self):
        variants = {
            'dynamic-name': ITEMS.replace('register(WAND,', 'register(java.util.UUID.randomUUID().toString(),'),
            'escaping-register': ITEMS.replace('public static int count()', 'static void leak() { Helper.all(ITEMS); } public static int count()'),
            'foreign-namespace': ITEMS.replace('Registries.ITEM, Example.MODID', 'Registries.ITEM, "other"'),
            'direct-registry': ITEMS.replace('public static int count()',
                                            'static void raw() { net.minecraft.core.Registry.register(BuiltInRegistries.ITEM, null, null); } public static int count()'),
            'library-constant': ITEMS.replace('register(WAND,', 'register(java.io.File.separator,'),
        }
        for name, text in variants.items():
            with self.subTest(name):
                document = self.derive(self.base(items=text))
                self.assertTrue(document['refused'], name)
                self.assertEqual(document['itemIds'], [])
        loop = BLOCKS.replace('public static final DeferredHolder<Block, Block> HIDDEN',
                              'static { for (String n : java.util.List.of("a")) registerBlock(n, () -> null); } public static final DeferredHolder<Block, Block> HIDDEN')
        self.assertTrue(self.derive(self.base(blocks=loop))['refused'])

    def test_no_item_register_is_a_proven_zero_with_its_proof(self):
        # The manifest's zero-item form: nothing refused, no id, every scanned file pinned, each mechanism absent.
        document = self.derive({'src/main/java/example/Example.java': MOD})
        self.assertFalse(document['refused'], document['reasons'])
        self.assertTrue(document['noItemRegistrations'])
        self.assertEqual(document['itemIds'], [])
        self.assertEqual(document['evidenceFiles'], ['src/main/java/example/Example.java'])
        proof = document['zeroItemProof']
        self.assertEqual(proof['rule'], 'modporter.no-item-registrations.v1')
        self.assertEqual(proof['scannedFileCount'], 1)
        self.assertTrue(proof['mechanismsAbsent'])
        self.assertTrue(all(mechanism['sites'] == 0 for mechanism in proof['mechanismsAbsent']))

    def test_empty_source_is_refused(self):
        document = self.derive({'README.md': 'no Java here\n'})
        self.assertTrue(document['refused'])
        self.assertFalse(document['noItemRegistrations'])

    def test_registrate_items_and_block_items(self):
        registrate = '''package example.registry;
public final class ModRegistrate {
    public static final com.tterrag.registrate.Registrate REGISTRATE = com.tterrag.registrate.Registrate.create(example.Example.MODID);
    public static final Object WRENCH = REGISTRATE.item("wrench", Object::new).register();
    public static final Object CASING = REGISTRATE.block("casing", Object::new).simpleItem().register();
    public static final Object PIPE = REGISTRATE.block("pipe", Object::new).register();
}
'''
        document = self.derive({'src/main/java/example/Example.java': MOD, 'src/main/java/example/registry/ModRegistrate.java': registrate})
        self.assertEqual(document['itemIds'], ['example:casing', 'example:wrench'])
        transformed = registrate.replace('.simpleItem()', '.transform(example.Example::x).simpleItem()')
        self.assertTrue(self.derive({'src/main/java/example/Example.java': MOD,
                                     'src/main/java/example/registry/ModRegistrate.java': transformed})['refused'])
        # The chain's own top-level calls decide: an item() after a lambda body still counts, one inside a lambda does not.
        lambdas = registrate.replace(
            'REGISTRATE.block("pipe", Object::new).register()',
            'REGISTRATE.block("pipe", Object::new).recipe((c, p) -> { p.item(c); p.save(); }).item().build().register()').replace(
            'REGISTRATE.block("casing", Object::new).simpleItem().register()',
            'REGISTRATE.block("casing", Object::new).loot((t, b) -> { t.item(b); }).register()')
        document = self.derive({'src/main/java/example/Example.java': MOD, 'src/main/java/example/registry/ModRegistrate.java': lambdas})
        self.assertFalse(document['refused'], document['reasons'])
        self.assertEqual(document['itemIds'], ['example:pipe', 'example:wrench'])

    def test_registrate_object_chains(self):
        # Registrate's own test mod: object(name) names the builder that follows (contracts registrate-object-name etc.).
        registrate = '''package example;
public final class TestMod {
    private final com.tterrag.registrate.Registrate registrate = com.tterrag.registrate.Registrate.create("example");
    private final Object tab = registrate.object("tab").defaultCreativeTab(t -> t.withLabelColor(1)).register();
    private final Object item = registrate.object("thing").item(Object::new).properties(p -> p.item(1)).register();
    private final Object duplicate = registrate.object("thing").entity(Object::new, null).loot((t, e) -> t.add(e)).register();
    private final Object block = registrate.object("cube").block(Object::new).transform(TestMod::drops).item().build().register();
    private final Object plain = registrate.object("plain").block(Object::new).register();
    private final Object mob = registrate.object("mob").entity(Object::new, null).defaultSpawnEgg(1, 2).register();
    private final Object goo = registrate.object("goo").fluid(null, null).properties(p -> p.lightLevel(15)).noBucket().register();
    private final Object menu = registrate.object("box").menu(null, null).register();
    private final java.lang.Object CUSTOM = registrate.makeRegistry("custom", Object::new);
    private final ResourceKey<Registry<Object>> KEY = registrate.makeRegistry("custom2", Object::new);
    private final Object custom = registrate.object("entry").simple(KEY, Object::new);
    private static <T> T drops(T builder) { return builder.loot((prov, b) -> prov.dropOther(b, Items.DIAMOND)); }
}
'''
        files = {'src/test/java/example/TestMod.java': registrate}
        document = self.derive(files, ['--source-set', 'test'])
        self.assertFalse(document['refused'], document['reasons'])
        self.assertEqual(document['itemIds'], ['example:cube', 'example:mob_spawn_egg', 'example:thing'])
        self.assertEqual(sorted(document['contracts']), ['registrate-block-item', 'registrate-fluid-no-bucket',
                                                         'registrate-make-registry', 'registrate-object-name', 'registrate-spawn-egg'])
        refused = {
            'transform helper registers': registrate.replace('builder.loot(', 'builder.item().build().loot('),
            'transform calls another helper': registrate.replace('return builder.loot(', 'return more(builder).loot('),
            'transform of another class': registrate.replace('transform(TestMod::drops)', 'transform(Other::drops)'),
            'simple entry of the item registry': registrate.replace('simple(KEY,', 'simple(Registries.ITEM,'),
            'fluid with a bucket': registrate.replace('.noBucket()', ''),
        }
        for name, text in refused.items():
            with self.subTest(name):
                document = self.derive({'src/test/java/example/TestMod.java': text}, ['--source-set', 'test'])
                self.assertTrue(document['refused'], name)

    def test_registrate_uses_that_may_register_unnamed_items_are_refused(self):
        registrate = '''package example.registry;
public final class ModRegistrate {
    public static final com.tterrag.registrate.Registrate REGISTRATE = com.tterrag.registrate.Registrate.create(example.Example.MODID);
    public static final Object WRENCH = REGISTRATE.item("wrench", Object::new).register();
    static String modid() { return REGISTRATE.getModid(); }
}
'''
        files = {'src/main/java/example/Example.java': MOD}
        variants = {
            'object-fluid-bucket': 'public static final Object TAR = REGISTRATE.object("tar").fluid().register();',
            'object-custom-builder': 'public static final Object PIPE = REGISTRATE.object("pipe").pipe(Object::new).register();',
            'object-helper-transform': 'public static final Object EGG = REGISTRATE.object("egg").entity(Object::new, null)'
                                       '.transform(ModRegistrate::eggs).register();\n    static Object eggs(Object b) { return addEgg(b); }',
            'fluid-bucket': 'public static final Object TAR = REGISTRATE.fluid("tar").register();',
            'custom-helper': 'public static final Object PIPE = REGISTRATE.pipe("pipe").register();',
            'passed-on': 'static { Helper.fill(REGISTRATE); }',
        }
        for name, line in variants.items():
            with self.subTest(name):
                text = registrate.replace('    static String modid()', '    ' + line + '\n    static String modid()')
                document = self.derive({**files, 'src/main/java/example/registry/ModRegistrate.java': text})
                self.assertTrue(document['refused'], name)
                self.assertEqual(document['itemIds'], [])
                self.assertEqual(document['provableSubsetItemIds'], ['example:wrench'])
        other = 'package example.registry;\nfinal class Other { Object x = ModRegistrate.REGISTRATE.item("hidden", Object::new).register(); }\n'
        document = self.derive({**files, 'src/main/java/example/registry/ModRegistrate.java': registrate,
                                'src/main/java/example/registry/Other.java': other})
        self.assertTrue(document['refused'])
        self.assertIn('used outside its declaring class', ' '.join(document['reasons']))
        tests = self.derive({**files, 'src/test/java/example/TestMod.java': registrate.replace('package example.registry;', 'package example;')},
                            ['--source-set', 'test'])
        self.assertEqual((tests['sourceSet'], tests['itemIds']), ('test', ['example:wrench']))

    # --- evidence-based shapes from the pinned benchmark sources -------------------------------------------------
    EGGS = '''package example.registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import static example.registry.Names.prefix;
public final class ModEntities {
    public static final DeferredRegister<Item> SPAWN_EGGS = DeferredRegister.create(ForgeRegistries.ITEMS, example.Example.MODID);
    public static final Object BOAR = make(Names.BOAR, 0x83653b, 0xffefca);
    public static final Object GHOST = make(Names.GHOST, 0, 0);
    private static Object make(ResourceLocation id, int primary, int secondary) {
        return build(id, false, primary, secondary);
    }
    private static Object build(ResourceLocation id, boolean fireproof, int primary, int secondary) {
        if (primary != 0 && secondary != 0) {
            SPAWN_EGGS.register(id.getPath() + "_spawn_egg", () -> new Item(null));
        }
        return null;
    }
}
'''
    NAMES = '''package example.registry;
import java.util.Locale;
import net.minecraft.resources.ResourceLocation;
public final class Names {
    public static final ResourceLocation BOAR = prefix("Boar");
    public static final ResourceLocation GHOST = prefix("ghost");
    public static ResourceLocation prefix(String name) { return new ResourceLocation(example.Example.MODID, name.toLowerCase(Locale.ROOT)); }
}
'''

    def test_guarded_location_wrappers_evaluate_each_call(self):
        files = {'src/main/java/example/Example.java': MOD, 'src/main/java/example/registry/ModEntities.java': self.EGGS,
                 'src/main/java/example/registry/Names.java': self.NAMES}
        document = self.derive(files)
        self.assertFalse(document['refused'], document['reasons'])
        self.assertEqual(document['itemIds'], ['example:boar_spawn_egg'])
        self.assertIn('resource-location-path', document['contracts'])
        refused = dict(files)
        refused['src/main/java/example/registry/ModEntities.java'] = self.EGGS.replace('if (primary != 0 && secondary != 0)', 'if (System.nanoTime() > 0)')
        self.assertTrue(self.derive(refused)['refused'])

    def test_holder_ids_bus_arrays_read_only_arguments_and_alike_branches(self):
        blocks = '''package example.registry;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.registries.*;
public final class Holders {
    public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, example.Example.MODID);
    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, example.Example.MODID);
    public static final RegistryObject<Block> STONE = BLOCKS.register("stone_brick", () -> new Block(null));
    public static final RegistryObject<Item> STONE_ITEM = fromBlock(STONE);
    public static final java.util.Optional<RegistryObject<Item>> PIE;
    static {
        if (net.minecraftforge.fml.ModList.get().isLoaded("farmersdelight")) {
            PIE = java.util.Optional.of(ITEMS.register("pie", () -> new Item(null)));
        } else {
            PIE = java.util.Optional.of(ITEMS.register("pie", () -> new Item(null)));
        }
    }
    private static <B extends Block> RegistryObject<Item> fromBlock(RegistryObject<B> blockObject) {
        return ITEMS.register(blockObject.getId().getPath(), () -> new BlockItem(blockObject.get(), null));
    }
    public static void init(net.minecraftforge.eventbus.api.IEventBus bus) {
        DeferredRegister<?>[] registers = { BLOCKS, ITEMS };
        for (DeferredRegister<?> register : registers) {
            register.register(bus);
        }
        alias(ITEMS, BLOCKS);
        bus.addListener(Other::register);
    }
    private static void alias(DeferredRegister<?>... registries) {
        for (DeferredRegister<?> registry : registries) {
            registry.addAlias(null, null);
        }
    }
}
'''
        files = {'src/main/java/example/Example.java': MOD, 'src/main/java/example/registry/Holders.java': blocks}
        document = self.derive(files)
        self.assertFalse(document['refused'], document['reasons'])
        self.assertEqual(document['itemIds'], ['example:pie', 'example:stone_brick'])
        self.assertIn('deferred-holder-id', document['contracts'])
        variants = {
            'different-branches': blocks.replace('} else {\n            PIE = java.util.Optional.of(ITEMS.register("pie"', '} else {\n            PIE = java.util.Optional.of(ITEMS.register("tart"'),
            'escaping-array': blocks.replace('alias(ITEMS, BLOCKS);', 'alias(ITEMS, BLOCKS); Leak.keep(registers);'),
            'writing-helper': blocks.replace('registry.addAlias(null, null);', 'Leak.keep(registry);'),
            'foreign-holder': blocks.replace('BLOCKS.register("stone_brick"', 'OTHER_BLOCKS.register("stone_brick"').replace(
                'public static final DeferredRegister<Item> ITEMS', 'public static final DeferredRegister<Block> OTHER_BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, "other");\n    public static final DeferredRegister<Item> ITEMS'),
        }
        for name, text in variants.items():
            with self.subTest(name):
                self.assertTrue(self.derive({**files, 'src/main/java/example/registry/Holders.java': text})['refused'], name)

    def test_enum_key_mapper_with_constructor_fields_and_builder_names(self):
        registry = '''package example.registry;
import cn.mcmod_mmf.mmlib.registry.ItemRegistryUtil;
import net.minecraft.world.item.Item;
import net.minecraftforge.registries.*;
public final class Foods {
    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, example.Example.MODID);
    public static final java.util.Map<Material, RegistryObject<Item>> MATERIALS = ItemRegistryUtil.mapOfKeys(Material.class, m -> register(m.getName(), () -> new Item(null)));
    public static final java.util.Map<Food, RegistryObject<Item>> FOODS = ItemRegistryUtil.mapOfKeys(Food.class, f -> register(f.getInfo().getName(), () -> new Item(null)));
    private static <V extends Item> RegistryObject<V> register(String name, java.util.function.Supplier<V> item) {
        return ITEMS.register(name, item);
    }
}
'''
        material = '''package example.registry;
public enum Material {
    SALT("salt"),
    STRAW("straw"),;
    private final String name;
    private Material(String name) { this.name = name; }
    public String getName() { return name; }
}
'''
        food = '''package example.registry;
import cn.mcmod_mmf.mmlib.item.info.FoodInfo;
public enum Food {
    SHRIMP(FoodInfo.builder().name("shrimp").amountAndCalories(2, 0.6F).build()),
    TOMATO(FoodInfo.builder().amountAndCalories(2, 0.2F).name("tomato").build());
    private final FoodInfo info;
    Food(FoodInfo info) { this.info = info; }
    public FoodInfo getInfo() { return info; }
}
'''
        files = {'src/main/java/example/Example.java': MOD, 'src/main/java/example/registry/Foods.java': registry,
                 'src/main/java/example/registry/Material.java': material, 'src/main/java/example/registry/Food.java': food}
        document = self.derive(files)
        self.assertFalse(document['refused'], document['reasons'])
        self.assertEqual(document['itemIds'], ['example:salt', 'example:shrimp', 'example:straw', 'example:tomato'])
        self.assertEqual(sorted(document['contracts']), ['builder-name', 'enum-key-mapper'])
        again = self.derive(files, ['--files', *document['evidenceFiles']])
        self.assertEqual(again['itemIds'], document['itemIds'])
        variants = {
            'class-body': {'src/main/java/example/registry/Material.java': material.replace('STRAW("straw"),', 'STRAW("straw") { public String getName() { return "hay"; } },')},
            'unknown-mapper': {'src/main/java/example/registry/Foods.java': registry.replace('import cn.mcmod_mmf.mmlib.registry.ItemRegistryUtil;', 'import other.ItemRegistryUtil;')},
            'two-names': {'src/main/java/example/registry/Food.java': food.replace('.name("shrimp")', '.name("shrimp").name("prawn")')},
        }
        for name, change in variants.items():
            with self.subTest(name):
                self.assertTrue(self.derive({**files, **change})['refused'], name)

    def test_module_scan_and_zero_item_mods(self):
        mod = 'package example.forge; public final class ForgeMod { void list() { for (Object o : java.util.List.of()) { } } }\n'
        reads = (
            'package example.forge;\n'
            'import net.minecraft.core.registries.BuiltInRegistries;\n'
            'import net.minecraft.core.registries.Registries;\n'
            'import net.minecraft.tags.TagKey;\n'
            'final class Reads {\n'
            '    Object a(Object id) { return BuiltInRegistries.ITEM.get(id); }\n'
            '    Object b() { return BuiltInRegistries.ITEM.keySet(); }\n'
            '    Object c(Object id) { return TagKey.create(Registries.ITEM, id); }\n'
            '    Object d(Object server) { return server.registryAccess().registryOrThrow(Registries.ITEM); }\n'
            '    Object e() { return net.minecraft.core.registries.Registries.BLOCK; }\n'
            '}\n')
        files = {'example-forge/src/main/java/example/forge/ForgeMod.java': mod,
                 'example-forge/src/main/java/example/forge/Reads.java': reads,
                 'example-core/src/main/java/example/core/Core.java': ITEMS}
        document = self.derive(files, ['--module', 'example-forge'])
        self.assertFalse(document['refused'], document['reasons'])
        self.assertTrue(document['noItemRegistrations'])
        self.assertEqual(document['scannedFileCount'], 2)
        self.assertEqual(document['evidenceFiles'], sorted(name for name in files if name.startswith('example-forge/')))
        self.assertEqual(document['zeroItemProof']['module'], 'example-forge')
        self.assertEqual(len(document['zeroItemProof']['itemRegistryReads']), 4)
        # The pinned files re-derive the same proof.
        again = self.derive(files, ['--module', 'example-forge', '--files', *document['evidenceFiles']])
        self.assertTrue(again['noItemRegistrations'])
        self.assertFalse(again['refused'])

    def test_zero_items_are_refused_when_a_mechanism_or_write_may_register_one(self):
        base = 'package example.forge;\nimport net.minecraft.core.registries.BuiltInRegistries;\nfinal class Uses {\n    BODY\n}\n'
        variants = {
            'registry-passed-on': 'void a() { Helper.fill(BuiltInRegistries.ITEM); }',
            'registry-stored': 'Object registry = BuiltInRegistries.ITEM;',
            'registry-written': 'void a(Object k, Object v) { net.minecraft.core.Registry.register(BuiltInRegistries.ITEM, k, v); }',
            'register-event': 'void a(net.neoforged.neoforge.registries.RegisterEvent event) { }',
            'registrate': 'Object r = com.tterrag.registrate.Registrate.create("example");',
            'deferred-items': 'Object r = net.neoforged.neoforge.registries.DeferredRegister.createItems("example");',
            'vanilla-helper': 'Object i = net.minecraft.world.item.Items.registerItem("x", null);',
            'unknown-deferred-register': 'static final Object R = net.neoforged.neoforge.registries.DeferredRegister.create(KEY, "example");',
        }
        for name, body in variants.items():
            with self.subTest(name):
                document = self.derive({'src/main/java/example/forge/Uses.java': base.replace('BODY', body)})
                self.assertTrue(document['refused'], name)
                self.assertFalse(document['noItemRegistrations'], name)
                self.assertEqual(document['evidenceFiles'], [])
        static_import = ('package example.forge;\nimport static net.minecraft.core.registries.BuiltInRegistries.ITEM;\n'
                         'final class Uses { Object a(Object id) { return ITEM.get(id); } }\n')
        self.assertTrue(self.derive({'src/main/java/example/forge/Uses.java': static_import})['refused'])
        kotlin = {'src/main/java/example/Example.java': MOD, 'src/main/kotlin/example/Items.kt': 'object Items\n'}
        document = self.derive(kotlin)
        self.assertTrue(document['refused'])
        self.assertFalse(document['noItemRegistrations'])

    def test_separate_java_source_sets_are_examined_for_the_zero_item_proof(self):
        extra = 'src/gameTest/java/example/ExampleGameTests.java'
        files = {'src/main/java/example/Example.java': MOD, extra: 'package example; final class ExampleGameTests {}'}
        document = self.derive(files)
        self.assertFalse(document['refused'], document['reasons'])
        self.assertTrue(document['noItemRegistrations'])
        self.assertIn(extra, document['evidenceFiles'])
        self.assertEqual(document['zeroItemProof']['scannedFileCount'], 2)
        files[extra] = 'package example; final class ExampleGameTests { Object r = DeferredRegister.createItems("example"); }'
        document = self.derive(files)
        self.assertTrue(document['refused'])
        self.assertIn(extra, ' '.join(document['reasons']))

    def test_refused_derivations_report_only_their_proven_subset(self):
        dynamic = ITEMS.replace('register("core_" + "angel",', 'register(java.util.UUID.randomUUID().toString(),')
        document = self.derive(self.base(items=dynamic))
        self.assertTrue(document['refused'])
        self.assertEqual(document['itemIds'], [])
        self.assertEqual(document['evidenceFiles'], [])
        self.assertIn('example:stone_wand', document['provableSubsetItemIds'])
        self.assertNotIn('example:core_angel', document['provableSubsetItemIds'])
        self.assertIn('src/main/java/example/registry/ModItems.java', document['provableSubsetFiles'])
        full = self.derive(self.base())
        self.assertEqual(full['provableSubsetItemIds'], [])


if __name__ == '__main__':
    unittest.main()
