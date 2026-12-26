package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ItemColorContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private val itemColors = """
        package example;
        import net.minecraft.world.item.Item;
        import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
        public class Colors {
            static final Item ITEM = new Item();
            public static void items(RegisterColorHandlersEvent.Item event) {
                event.register((stack, layer) -> 0x112233, ITEM);
            }
        }
    """

    private val blockColors = """
        package example;
        import net.minecraft.world.level.block.Block;
        import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
        public class BlockColorsOnly {
            static final Block BLOCK = new Block();
            public static void blocks(RegisterColorHandlersEvent.Block event) {
                event.register((state, level, pos, layer) -> 0x445566, BLOCK);
            }
        }
    """

    private fun api(): Path = temp.resolve("api").also { api ->
        if (api.exists()) return@also
        mapOf(
            "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike { public Item() {} public Item(Properties properties) {} public static class Properties {} }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public ItemStack() {} public ItemStack(Item item) {} public Item getItem() { return null; } public boolean isEmpty() { return false; } }",
            "net/minecraft/world/level/block/state/BlockBehaviour.java" to "package net.minecraft.world.level.block.state; public class BlockBehaviour { public static class Properties { public static Properties of() { return new Properties(); } } }",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block implements net.minecraft.world.level.ItemLike { public Block() {} public Block(net.minecraft.world.level.block.state.BlockBehaviour.Properties properties) {} public net.minecraft.world.level.block.state.BlockState defaultBlockState() { return null; } }",
            "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items { public static final Item AIR = new Item(); public static final Item OAK_LEAVES = new Item(); public static final Item DIAMOND = new Item(); }",
            "net/minecraft/world/item/BlockItem.java" to "package net.minecraft.world.item; public class BlockItem extends Item { public BlockItem(net.minecraft.world.level.block.Block block, Properties properties) { super(properties); } }",
            "net/minecraft/world/item/DoubleHighBlockItem.java" to "package net.minecraft.world.item; public class DoubleHighBlockItem extends BlockItem { public DoubleHighBlockItem(net.minecraft.world.level.block.Block block, Properties properties) { super(block, properties); } }",
            "net/minecraft/world/item/PlaceOnWaterBlockItem.java" to "package net.minecraft.world.item; public class PlaceOnWaterBlockItem extends BlockItem { public PlaceOnWaterBlockItem(net.minecraft.world.level.block.Block block, Properties properties) { super(block, properties); } }",
            "net/neoforged/bus/api/IEventBus.java" to "package net.neoforged.bus.api; public interface IEventBus {}",
            "net/neoforged/neoforge/registries/DeferredHolder.java" to "package net.neoforged.neoforge.registries; public class DeferredHolder<R, T extends R> { public T get() { return null; } }",
            "net/neoforged/neoforge/registries/DeferredBlock.java" to "package net.neoforged.neoforge.registries; public class DeferredBlock<T extends net.minecraft.world.level.block.Block> extends DeferredHolder<net.minecraft.world.level.block.Block, T> {}",
            "net/neoforged/neoforge/registries/DeferredItem.java" to "package net.neoforged.neoforge.registries; public class DeferredItem<T extends net.minecraft.world.item.Item> extends DeferredHolder<net.minecraft.world.item.Item, T> {}",
            "external/mod/ExternalItems.java" to """
                package external.mod;
                import net.minecraft.world.item.Item;
                import net.neoforged.neoforge.registries.DeferredItem;
                public class ExternalItems {
                    public static final DeferredItem<Item> FLASK = null;
                }
            """,
            "net/neoforged/neoforge/registries/DeferredRegister.java" to """
                package net.neoforged.neoforge.registries;
                public class DeferredRegister<T> {
                    public <I extends T> DeferredHolder<T, I> register(String name, java.util.function.Supplier<? extends I> supplier) { return null; }
                    public <I extends T> DeferredHolder<T, I> register(String name, java.util.function.Function<String, ? extends I> factory) { return null; }
                    public void register(net.neoforged.bus.api.IEventBus bus) {}
                }
            """,
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/block/Blocks.java" to "package net.minecraft.world.level.block; public class Blocks { public static final Block SHORT_GRASS = new Block(); }",
            "net/minecraft/client/color/item/ItemColor.java" to "package net.minecraft.client.color.item; public interface ItemColor { int getColor(net.minecraft.world.item.ItemStack stack, int layer); }",
            "net/minecraft/client/color/item/ItemColors.java" to "package net.minecraft.client.color.item; public class ItemColors { public int getColor(net.minecraft.world.item.ItemStack stack, int layer) { return -1; } }",
            "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; public class Minecraft { public static Minecraft getInstance() { return null; } public net.minecraft.client.color.item.ItemColors getItemColors() { return null; } }",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return null; } public static ResourceLocation withDefaultNamespace(String s) { return null; } public static ResourceLocation fromNamespaceAndPath(String n, String p) { return null; } }",
            "net/minecraft/client/renderer/item/ItemPropertyFunction.java" to "package net.minecraft.client.renderer.item; public interface ItemPropertyFunction { float call(net.minecraft.world.item.ItemStack s, net.minecraft.client.multiplayer.ClientLevel l, net.minecraft.world.entity.LivingEntity e, int seed); }",
            "net/minecraft/client/renderer/item/ClampedItemPropertyFunction.java" to "package net.minecraft.client.renderer.item; public interface ClampedItemPropertyFunction extends ItemPropertyFunction { float unclampedCall(net.minecraft.world.item.ItemStack s, net.minecraft.client.multiplayer.ClientLevel l, net.minecraft.world.entity.LivingEntity e, int seed); }",
            "net/minecraft/client/renderer/item/ItemProperties.java" to "package net.minecraft.client.renderer.item; public class ItemProperties { public static void register(net.minecraft.world.item.Item item, net.minecraft.resources.ResourceLocation id, ItemPropertyFunction fn) {} }",
            "net/minecraft/client/multiplayer/ClientLevel.java" to "package net.minecraft.client.multiplayer; public class ClientLevel {}",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity {}",
            "net/minecraft/client/color/block/BlockColor.java" to "package net.minecraft.client.color.block; public interface BlockColor { int getColor(net.minecraft.world.level.block.state.BlockState state, Object level, Object pos, int layer); }",
            "net/minecraft/client/color/block/BlockColors.java" to "package net.minecraft.client.color.block; public class BlockColors { public int getColor(net.minecraft.world.level.block.state.BlockState state, Object level, Object pos, int layer) { return 0; } }",
            "net/neoforged/neoforge/client/event/RegisterColorHandlersEvent.java" to """
                package net.neoforged.neoforge.client.event;
                public class RegisterColorHandlersEvent {
                    public static class Item {
                        public void register(net.minecraft.client.color.item.ItemColor color, net.minecraft.world.level.ItemLike... items) {}
                        public net.minecraft.client.color.item.ItemColors getItemColors() { return null; }
                        public net.minecraft.client.color.block.BlockColors getBlockColors() { return null; }
                    }
                    public static class ItemTintSources {}
                    public static class Block {
                        public void register(net.minecraft.client.color.block.BlockColor color, net.minecraft.world.level.block.Block... blocks) {}
                        public net.minecraft.client.color.block.BlockColors getBlockColors() { return null; }
                    }
                }
            """,
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject {}"
        ).forEach { (path, code) -> put(api, path, code) }
    }

    private fun project(name: String, modId: Boolean, files: Map<String, String>): Path = temp.resolve(name).createDirectories().also { root ->
        if (modId) put(root, "gradle.properties", "mod_id=example\n") else put(root, "settings.gradle", "rootProject.name = 'Library'\n")
        files.forEach { (path, code) -> put(root, "src/main/java/example/$path", code) }
    }

    private fun run(root: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }, com.modporter.rules.neoforge1211to2612.Neo2612ItemVisuals()).apply(root)
    }
    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readText() } }

    @Test fun `item colours of a mod register through the generated owner`() {
        val root = project("mod", true, mapOf("Colors.java" to itemColors))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Colors.java").readText()
        assertTrue(output.contains("items(net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event)"), output)
        assertTrue(output.contains("com.modporter.generated.example.v2612.client.LegacyItemVisuals.registerColor((stack, layer) -> 0x112233, ITEM);"), output)

        val mixinColors = project("mod-mixin", true, mapOf("FlaskColorMixin.java" to """
            package example;
            import external.mod.ExternalItems;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            import org.spongepowered.asm.mixin.injection.Inject;
            public class FlaskColorMixin {
                @Inject
                private static void fixFlask(RegisterColorHandlersEvent.Item event) {
                    event.register((stack, layer) -> 0x112233, ExternalItems.FLASK.get());
                }
            }
        """))
        val mixinResult = run(mixinColors)
        assertTrue(mixinResult.errors.isEmpty(), mixinResult.errors.joinToString())
        val mixinOutput = mixinColors.resolve("src/main/java/example/FlaskColorMixin.java").readText()
        assertTrue(mixinOutput.contains("fixFlask(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.ItemTintSources event)"), mixinOutput)
        assertTrue(mixinOutput.contains("registerColor((stack, layer) -> 0x112233, ExternalItems.FLASK.get())"), mixinOutput)
    }

    private val registration = """
        package example;
        import net.minecraft.world.item.BlockItem;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.level.block.Block;
        import net.neoforged.neoforge.registries.DeferredHolder;
        import net.neoforged.neoforge.registries.DeferredRegister;
        public class Registration {
            private static final DeferredRegister<Block> BLOCKS = new DeferredRegister<>();
            private static final DeferredRegister<Item> ITEMS = new DeferredRegister<>();
            public static final DeferredHolder<Block, Block> GRASS = BLOCKS.register("grass", () -> new Block());
            public static final DeferredHolder<Block, Block> POTTED = BLOCKS.register("potted", () -> new Block());
            public static final DeferredHolder<Item, Item> GRASS_ITEM = fromBlock(GRASS);
            public static final DeferredHolder<Item, Item> PHIAL = ITEMS.register("phial", Item::new);
            public static final DeferredHolder<Item, Item>[] ALL = new DeferredHolder[] {PHIAL, GRASS_ITEM};
            private static DeferredHolder<Item, Item> fromBlock(DeferredHolder<Block, Block> block) {
                return ITEMS.register("item", () -> new BlockItem(block.get(), null));
            }
            public static void init(net.neoforged.bus.api.IEventBus bus) { BLOCKS.register(bus); ITEMS.register(bus); }
        }
    """

    /** Why each registered ItemLike of the colour registration in Colors.java may be AIR (null: proven not). */
    private fun airReasons(root: Path): List<String?> {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val parser = com.github.javaparser.JavaParser(config)
        val units = Files.walk(root.resolve("src/main/java")).use { paths -> paths.filter { it.toString().endsWith(".java") }.toList() }
            .map { parser.parse(it).result.orElseThrow() }
        val call = units.flatMap { it.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java) }
            .single { it.nameAsString == "register" && it.scope.map { scope -> scope.toString() == "event" }.orElse(false) }
        val proof = com.modporter.rules.neoforge1211to2612.Neo2612NonAirItems(units)
        return call.arguments.drop(1).map { proof.reason(it) }
    }

    @Test fun `streamed map of deferred concrete items keeps its registration order and excludes AIR`() {
        val colors = """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.ItemLike;
            import net.neoforged.neoforge.registries.DeferredItem;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            public class Colors {
                public static class Painted extends Item {}
                static java.util.Map<String, DeferredItem<Painted>> all;
                static int color(ItemStack stack, int layer) { return 1; }
                public static void items(RegisterColorHandlersEvent.Item event) {
                    event.register(Colors::color, all.values().stream().map(item -> item.get()).toArray(ItemLike[]::new));
                }
            }
        """
        val root = project("map-colors", true, mapOf("Colors.java" to colors))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Colors.java").readText()
        assertTrue("registerColor(Colors::color, all.values().stream().map(item -> item.get()).toArray(ItemLike[]::new))" in output, output)
        for ((i, invalid) in listOf(colors.replace("DeferredItem<Painted>", "DeferredItem<Item>"),
            colors.replace("item -> item.get()", "item -> new Item()")).withIndex()) {
            assertTrue(airReasons(project("map-bad-$i", true, mapOf("Colors.java" to invalid))).single() != null)
        }
    }

    @Test fun `item colours register only items proven not to resolve to air`() {
        fun colors(items: String) = itemColors.replace("ITEM);", "$items);")
        val root = project("air", true, mapOf("Registration.java" to registration, "Colors.java" to colors("ITEM, Registration.PHIAL.get(), Registration.GRASS.get()")))
        assertEquals(listOf<String?>(null, null, null), airReasons(root))
        // The generated table takes ItemLikes and rejects AIR at run time as well.
        val result = run(project("air-mod", true, mapOf("Colors.java" to itemColors)))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val helper = temp.resolve("air-mod/src/main/java/com/modporter/generated/example/v2612/client/LegacyItemVisuals.java").readText()
        assertTrue(helper.contains("public static void registerColor(ColorFunction function, ItemLike... items)") && helper.contains("if (item == Items.AIR)"), helper)
        assertTrue(helper.contains("(color & 0xFF000000) == 0 ? (color | 0xFF000000) : color"), helper)
        // A block without a registered BlockItem resolved to AIR in 1.21.1, whose colour ran for empty stacks: fail closed.
        val cases = mapOf(
            "potted" to Pair(registration, colors("Registration.POTTED.get()")),
            "unattached" to Pair(registration.replace(" ITEMS.register(bus);", ""), colors("Registration.GRASS.get()")),
            "air" to Pair(registration, colors("net.minecraft.world.item.Items.AIR")),
            "untraced" to Pair(registration, colors("Registration.PHIAL.get().asItem()")))
        for ((name, files) in cases) {
            val refused = project("air-$name", true, mapOf("Registration.java" to files.first, "Colors.java" to files.second))
            val reasons = airReasons(refused)
            assertTrue(reasons.single() != null, "$name: $reasons")
        }
        assertTrue(airReasons(project("air-potted-msg", true, mapOf("Registration.java" to registration, "Colors.java" to colors("Registration.POTTED.get()"))))
            .single()!!.contains("no proven registered BlockItem"))
        // ConstructionWand's shape: a local holding `holder.get()` of each holder of a never-written static final array.
        val loop = """
            package example;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            import net.neoforged.neoforge.registries.DeferredHolder;
            public class Colors {
                public static void items(RegisterColorHandlersEvent.Item event) {
                    for (DeferredHolder<Item, Item> holder : Registration.ALL) {
                        Item item = holder.get();
                        event.register((stack, layer) -> 0x112233, item);
                    }
                }
            }
        """
        assertEquals(listOf<String?>(null), airReasons(project("air-loop", true, mapOf("Registration.java" to registration, "Colors.java" to loop))))
        val written = registration.replace("public static void init(", "static void clobber() { ALL[0] = null; }\n    public static void init(")
        assertTrue(airReasons(project("air-loop-written", true, mapOf("Registration.java" to written, "Colors.java" to loop))).single() != null)
    }

    @Test fun `block colour handlers of a library do not need an item visual owner`() {
        val root = project("library-blocks", false, mapOf("BlockColorsOnly.java" to blockColors))
        val result = run(root)
        assertTrue(result.errors.none { "Item visual codecs" in it }, result.errors.joinToString())
    }

    @Test fun `library item colours and block colour reads refuse atomically with their reason`() {
        val library = project("library-items", false, mapOf("Colors.java" to itemColors))
        val before = snapshot(library)
        val refused = run(library)
        assertTrue(refused.errors.any { "declares none (a library)" in it }, refused.errors.joinToString())
        assertEquals(before, snapshot(library))
        // A listener that is not a source-bound handler parameter (Registrate's builder form).
        val listener = itemColors.replace("""public static void items(RegisterColorHandlersEvent.Item event) {
                event.register((stack, layer) -> 0x112233, ITEM);
            }""", """static void listen(Class<RegisterColorHandlersEvent.Item> type, java.util.function.Consumer<RegisterColorHandlersEvent.Item> listener) {}
            static void items() { listen(RegisterColorHandlersEvent.Item.class, e -> e.register((stack, layer) -> 0x112233, ITEM)); }""")
        assertNotEquals(itemColors, listener)
        for ((name, modId, reason) in listOf(Triple("library-listener", false, "declares none (a library)"), Triple("mod-listener", true, "source-bound"))) {
            val root = project(name, modId, mapOf("Colors.java" to listener))
            val listenerBefore = snapshot(root)
            val result = run(root)
            assertTrue(result.errors.any { reason in it }, "$name: " + result.errors.joinToString())
            assertEquals(listenerBefore, snapshot(root))
        }
        // A block colour read with a level is not the level-free colour 26.1.2 BlockTintSource.color gives.
        val reads = project("block-reads", true, mapOf("Colors.java" to itemColors.replace("(stack, layer) -> 0x112233",
            "(stack, layer) -> event.getBlockColors().getColor(null, new Object(), null, layer)")))
        val readsBefore = snapshot(reads)
        val result = run(reads)
        assertTrue(result.errors.any { "reads 1.21.1 block colours" in it }, result.errors.joinToString())
        assertEquals(readsBefore, snapshot(reads))
    }

    @Test fun `block colours become per-layer tint sources and item colours read their level-free colour`() {
        val handler = """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.client.color.block.BlockColor;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            public class Tints {
                static final Block BLOCK = new Block();
                static final Item ITEM = new Item();
                static class Constant implements BlockColor {
                    public int getColor(net.minecraft.world.level.block.state.BlockState state, Object level, Object pos, int layer) { return level != null ? 1 : 2; }
                }
                public static void blocks(RegisterColorHandlersEvent.Block event) {
                    event.register((state, level, pos, layer) -> level != null && pos != null ? 0x445566 : 0x112233, BLOCK);
                    event.register(new Constant(), BLOCK);
                }
                public static void items(RegisterColorHandlersEvent.Item event) {
                    event.register((stack, layer) -> event.getBlockColors().getColor(null, (Object) null, null, layer), ITEM);
                }
            }
        """
        val root = project("block-colours", true, mapOf("Tints.java" to handler))
        put(root, "src/main/resources/assets/example/models/block/tinted.json", """{"elements":[{"faces":{"up":{"texture":"#all","tintindex":3}}}]}""")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Tints.java").readText()
        val tints = "com.modporter.generated.example.v2612.client.LegacyBlockTints"
        assertTrue(output.contains("blocks(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.BlockTintSources event)"), output)
        assertTrue(output.contains("event.register($tints.layers((state, level, pos, layer) -> level != null && pos != null ? 0x445566 : 0x112233), BLOCK);"), output)
        assertTrue(output.contains("event.register($tints.layers(new Constant()), BLOCK);"), output)
        assertTrue(output.contains("static class Constant implements $tints.BlockColor"), output)
        assertTrue(output.contains("registerColor((stack, layer) -> $tints.color(null, layer), ITEM)"), output)
        assertFalse(output.contains("import net.minecraft.client.color.block.BlockColor;"), output)
        val helper = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyBlockTints.java").readText()
        // tintindex 3 in a project model: four layers.
        assertTrue(helper.contains("public static final int LAYERS = 4;"), helper)
        assertTrue(helper.contains("opaqueIfAlphaZero(function.getColor("), helper)
        assertTrue(helper.contains("(color & 0xFF000000) == 0 ? (color | 0xFF000000) : color"), helper)
        // A handler that reads other block colours is not a registration.
        val reading = project("block-colours-read", true, mapOf("Tints.java" to handler.replace("event.register(new Constant(), BLOCK);", "event.register(new Constant(), BLOCK); event.hashCode();")))
        val before = snapshot(reading)
        assertTrue(run(reading).errors.isNotEmpty())
        assertEquals(before, snapshot(reading))
        // The listener's BlockColors read at colour time for a block it colours calls that block's 1.21.1 BlockColor.
        val derived = handler.replace("event.register(new Constant(), BLOCK);", "net.minecraft.client.color.block.BlockColors colors = event.getBlockColors();\n" +
            "        event.register((state, level, pos, layer) -> colors.getColor(BLOCK.defaultBlockState(), level, pos, layer) & 0xFF, OTHER);")
            .replace("static final Item ITEM = new Item();", "static final Item ITEM = new Item(); static final Block OTHER = new Block();")
        val derivedRoot = project("block-colours-derived", true, mapOf("Tints.java" to derived))
        val derivedResult = run(derivedRoot)
        assertTrue(derivedResult.errors.isEmpty(), derivedResult.errors.joinToString())
        val derivedOutput = derivedRoot.resolve("src/main/java/example/Tints.java").readText()
        assertTrue(derivedOutput.contains("$tints.layers((state, level, pos, layer) -> $tints.getColor(BLOCK.defaultBlockState(), level, pos, layer) & 0xFF), OTHER);"), derivedOutput)
        assertFalse(derivedOutput.contains("getBlockColors"), derivedOutput)
        assertTrue(derivedRoot.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyBlockTints.java").readText()
            .contains("public static int getColor(BlockState state, @Nullable BlockAndTintGetter level, @Nullable BlockPos pos, int tintIndex)"))
        // A read of a block this listener does not colour has no 1.21.1 BlockColor this port can call.
        val foreign = project("block-colours-foreign", true, mapOf("Tints.java" to derived.replace("colors.getColor(BLOCK.defaultBlockState()", "colors.getColor(OTHER.defaultBlockState()")
            .replace("& 0xFF, OTHER);", "& 0xFF, BLOCK);")))
        val foreignBefore = snapshot(foreign)
        assertTrue(run(foreign).errors.any { "read other than as getColor" in it })
        assertEquals(foreignBefore, snapshot(foreign))
    }

    @Test fun `deferred BlockColor lambda calling BlockColors getColor passes`() {
        val tints = "com.modporter.generated.example.v2612.client.LegacyBlockTints"
        val src = """
            package example;
            import net.minecraft.client.color.block.BlockColors;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.Blocks;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            public class Tints {
                static final Block BLOCK = new Block();
                static void register(RegisterColorHandlersEvent.Block event) {
                    BlockColors colors = event.getBlockColors();
                    event.register((state, level, pos, tint) -> colors.getColor(Blocks.SHORT_GRASS.defaultBlockState(), level, pos, tint), BLOCK);
                }
            }
        """.trimIndent()
        val root = project("block-colors-deferred", true, mapOf("Tints.java" to src))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/Tints.java").readText()
        assertTrue(out.contains("$tints.getColor(Blocks.SHORT_GRASS.defaultBlockState(), level, pos, tint)"), out)
        val helper = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyBlockTints.java").readText()
        assertTrue(helper.contains("BlockTintSource source"), helper)
    }

    @Test fun `item colour listener holding BlockColors in a local migrates reads across multiple registers`() {
        val tints = "com.modporter.generated.example.v2612.client.LegacyBlockTints"
        val src = """
            package example;
            import net.minecraft.client.color.block.BlockColors;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            public class ItemTints {
                static final Item FIRST = new Item();
                static final Item SECOND = new Item();
                public static void registerItems(RegisterColorHandlersEvent.Item event) {
                    BlockColors blockColors = event.getBlockColors();
                    event.register((stack, tintIndex) -> stack.getItem() instanceof BlockItem bi
                        ? blockColors.getColor(bi.getBlock().defaultBlockState(), null, null, tintIndex)
                        : 0xFFFFFF, FIRST);
                    event.register((stack, tintIndex) -> 0x112233, SECOND);
                }
            }
        """.trimIndent()
        val root = project("item-colors-local-blockcolors", true, mapOf("ItemTints.java" to src))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/ItemTints.java").readText()
        assertFalse(out.contains("getBlockColors"), out)
        assertTrue(out.contains("$tints.color(bi.getBlock().defaultBlockState(), tintIndex)"), out)
        assertEquals(2, Regex("LegacyItemVisuals\\.registerColor\\(").findAll(out).count(), out)
        assertTrue(out.contains("registerItems(net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event)"), out)
    }

    @Test fun `co-registration block helper across attached registers and air-inert potted block clear non-air gate`() {
        val helpers = "com.modporter.generated.example.v2612.client.LegacyItemVisuals"
        val sources = mapOf(
            "ModMain.java" to """
                package example;
                import net.neoforged.bus.api.IEventBus;
                public class ModMain {
                    public ModMain(IEventBus bus) {
                        ModBlocks.BLOCKS.register(bus);
                        ModItems.ITEMS.register(bus);
                    }
                }
            """.trimIndent(),
            "ModItems.java" to """
                package example;
                import net.minecraft.world.item.Item;
                import net.neoforged.neoforge.registries.DeferredRegister;
                public class ModItems {
                    public static final DeferredRegister<Item> ITEMS = new DeferredRegister<>();
                }
            """.trimIndent(),
            "ModBlocks.java" to """
                package example;
                import java.util.function.Supplier;
                import net.minecraft.world.item.BlockItem;
                import net.minecraft.world.item.DoubleHighBlockItem;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.level.block.Block;
                import net.minecraft.world.level.block.state.BlockBehaviour;
                import net.neoforged.neoforge.registries.DeferredHolder;
                import net.neoforged.neoforge.registries.DeferredRegister;
                public class ModBlocks {
                    public static final DeferredRegister<Block> BLOCKS = new DeferredRegister<>();
                    public static final DeferredHolder<Block, Block> DOOR = registerDouble("door", () -> new Block(BlockBehaviour.Properties.of()));
                    public static final DeferredHolder<Block, Block> CHEST = registerBewlr("chest", () -> new Block(BlockBehaviour.Properties.of()));
                    public static final DeferredHolder<Block, Block> POTTED = BLOCKS.register("potted", () -> new Block(BlockBehaviour.Properties.of()));
                    private static <T extends Block> DeferredHolder<Block, T> registerDouble(String name, Supplier<T> block) {
                        DeferredHolder<Block, T> ret = BLOCKS.register(name, block);
                        ModItems.ITEMS.register(name, () -> new DoubleHighBlockItem(ret.get(), new Item.Properties()));
                        return ret;
                    }
                    private static <T extends Block> DeferredHolder<Block, T> registerBewlr(String name, Supplier<T> block) {
                        DeferredHolder<Block, T> ret = BLOCKS.register(name, block);
                        ModItems.ITEMS.register(name, () -> new BlockItem(ret.get(), new Item.Properties()) {
                            public int marker() { return 1; }
                        });
                        return ret;
                    }
                }
            """.trimIndent(),
            "ItemTints.java" to """
                package example;
                import net.minecraft.world.item.BlockItem;
                import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
                public class ItemTints {
                    public static void registerItems(RegisterColorHandlersEvent.Item event) {
                        event.register((stack, layer) -> 0x112233, ModBlocks.DOOR.get(), ModBlocks.CHEST.get());
                        event.register((stack, layer) -> {
                            if (stack.getItem() instanceof BlockItem bi) {
                                return 0x445566;
                            }
                            return 0xFFFFFF;
                        }, ModBlocks.DOOR.get(), ModBlocks.POTTED.get());
                    }
                }
            """.trimIndent()
        )
        val root = project("item-colors-co-reg", true, sources)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/ItemTints.java").readText()
        assertTrue(out.contains("$helpers.registerColor("), out)
        assertTrue(out.contains("$helpers.registerColorSkippingAir("), out)
        val helper = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyItemVisuals.java").readText()
        assertTrue(helper.contains("public static void registerColorSkippingAir("), helper)

        // Constant (non-AIR-inert) colour on the potted block without BlockItem must still fail closed.
        val unsafeRoot = project(
            "item-colors-co-reg-unsafe",
            true,
            sources + ("ItemTints.java" to """
                package example;
                import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
                public class ItemTints {
                    public static void registerItems(RegisterColorHandlersEvent.Item event) {
                        event.register((stack, layer) -> 0x112233, ModBlocks.POTTED.get());
                    }
                }
            """.trimIndent())
        )
        val failed = run(unsafeRoot)
        assertFalse(failed.errors.isEmpty())
        assertTrue(failed.errors.joinToString().contains("minecraft:air"), failed.errors.joinToString())
    }

    @Test fun `item holder list stream toArray resolves non-air and rejects unverified element`() {
        val helpers = "com.modporter.generated.example.v2612.client.LegacyItemVisuals"
        val validSources = mapOf(
            "ModMain.java" to """
                package example;
                import net.neoforged.bus.api.IEventBus;
                public class ModMain {
                    public ModMain(IEventBus bus) {
                        ModItems.register(bus);
                    }
                }
            """.trimIndent(),
            "ModItems.java" to """
                package example;
                import com.google.common.collect.ImmutableList;
                import java.util.ArrayList;
                import java.util.List;
                import java.util.function.Supplier;
                import net.minecraft.world.item.Item;
                import net.neoforged.bus.api.IEventBus;
                import net.neoforged.neoforge.registries.DeferredHolder;
                import net.neoforged.neoforge.registries.DeferredRegister;
                public class ModItems {
                    public static final DeferredRegister<Item> ITEMS = new DeferredRegister<>();
                    private static final List<DeferredHolder<Item, ? extends Item>> VIALS = new ArrayList<>();
                    public static void register(IEventBus bus) {
                        ITEMS.register(bus);
                        VIALS.add(UNKNOWN_VIAL);
                    }
                    public static final DeferredHolder<Item, Item> CHARNIA_VIAL = registerVial("charnia");
                    public static final DeferredHolder<Item, Item> UNKNOWN_VIAL = ITEMS.register("unknown_vial", () -> new Item(new Item.Properties()));
                    private static DeferredHolder<Item, Item> registerVial(String name) {
                        DeferredHolder<Item, Item> vial = register(name + "_vial", () -> new Item(new Item.Properties()));
                        VIALS.add(vial);
                        return vial;
                    }
                    private static DeferredHolder<Item, Item> register(String name, Supplier<Item> supplier) {
                        return ITEMS.register(name, supplier);
                    }
                    public static List<DeferredHolder<Item, ? extends Item>> getVialItems() {
                        return ImmutableList.copyOf(VIALS);
                    }
                }
            """.trimIndent(),
            "ItemTints.java" to """
                package example;
                import net.minecraft.world.item.Item;
                import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
                import net.neoforged.neoforge.registries.DeferredHolder;
                public class ItemTints {
                    public static void registerItems(RegisterColorHandlersEvent.Item event) {
                        event.register((stack, layer) -> 0x112233, ModItems.getVialItems().stream().map(DeferredHolder::get).toList().toArray(new Item[0]));
                    }
                }
            """.trimIndent()
        )
        val extraApi = mapOf(
            "com/google/common/collect/ImmutableList.java" to "package com.google.common.collect; public class ImmutableList { public static <T> java.util.List<T> copyOf(java.util.List<T> list) { return list; } }"
        )
        val root = project("item-colors-stream-array", true, validSources)
        val apiDir = api()
        extraApi.forEach { (k, v) -> put(apiDir, k, v) }
        val res = run(root)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val out = root.resolve("src/main/java/example/ItemTints.java").readText()
        assertTrue(out.contains("$helpers.registerColor("), out)

        val nestedRoot = project("item-colors-stream-array-nested", true, mapOf(
            "ModMain.java" to """
                package example;
                import net.neoforged.bus.api.IEventBus;
                public class ModMain {
                    public ModMain(IEventBus bus) {
                        OuterRegistry.ItemReg.register(bus);
                    }
                }
            """.trimIndent(),
            "OuterRegistry.java" to """
                package example;
                import com.google.common.collect.ImmutableList;
                import java.util.ArrayList;
                import java.util.List;
                import java.util.function.Supplier;
                import net.minecraft.world.item.Item;
                import net.neoforged.bus.api.IEventBus;
                import net.neoforged.neoforge.registries.DeferredHolder;
                import net.neoforged.neoforge.registries.DeferredRegister;
                public class OuterRegistry {
                    private static final DeferredRegister<Item> ITEMS = new DeferredRegister<>();
                    public static final class ItemReg {
                        private static final List<DeferredHolder<Item, ? extends Item>> VIALS = new ArrayList<>();
                        public static void register(IEventBus bus) {
                            ITEMS.register(bus);
                            VIALS.add(UNKNOWN_VIAL);
                        }
                        public static final DeferredHolder<Item, Item> CHARNIA_VIAL = registerVial("charnia");
                        public static final DeferredHolder<Item, Item> UNKNOWN_VIAL = ITEMS.register("unknown_vial", () -> new Item(new Item.Properties()));
                        private static DeferredHolder<Item, Item> registerVial(String name) {
                            DeferredHolder<Item, Item> vial = register(name + "_vial", () -> new Item(new Item.Properties()));
                            VIALS.add(vial);
                            return vial;
                        }
                        private static DeferredHolder<Item, Item> register(String name, Supplier<Item> supplier) {
                            return ITEMS.register(name, supplier);
                        }
                        public static List<DeferredHolder<Item, ? extends Item>> getVialItems() {
                            return ImmutableList.copyOf(VIALS);
                        }
                    }
                }
            """.trimIndent(),
            "ItemTints.java" to """
                package example;
                import net.minecraft.world.item.Item;
                import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
                import net.neoforged.neoforge.registries.DeferredHolder;
                public class ItemTints {
                    public static void registerItems(RegisterColorHandlersEvent.Item event) {
                        event.register((stack, layer) -> 0x112233, OuterRegistry.ItemReg.getVialItems().stream().map(DeferredHolder::get).toList().toArray(new Item[0]));
                    }
                }
            """.trimIndent()
        ))
        val nestedRes = run(nestedRoot)
        assertTrue(nestedRes.errors.isEmpty(), nestedRes.errors.joinToString())
        assertTrue(nestedRoot.resolve("src/main/java/example/ItemTints.java").readText().contains("$helpers.registerColor("))

        val escapedRoot = project("item-colors-stream-array-bad", true, validSources + ("ModItems.java" to """
            package example;
            import com.google.common.collect.ImmutableList;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.Items;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModItems {
                public static final DeferredRegister<Item> ITEMS = new DeferredRegister<>();
                private static final List<DeferredHolder<Item, ? extends Item>> VIALS = new ArrayList<>();
                public static void register(IEventBus bus) { ITEMS.register(bus); }
                public static final DeferredHolder<Item, Item> BAD = ITEMS.register("bad", () -> Items.AIR);
                static { VIALS.add(BAD); }
                public static List<DeferredHolder<Item, ? extends Item>> getVialItems() { return ImmutableList.copyOf(VIALS); }
            }
        """.trimIndent()))
        val failed = run(escapedRoot)
        assertFalse(failed.errors.isEmpty())
    }

    @Test fun `dynamic non-vanilla local item property ids and clamped local callbacks transport and fail closed on vanilla collision`() {
        val valid = project("dynamic-item-prop", true, mapOf(
            "Holder.java" to """
                package example;
                public class Holder {
                    public final String modid;
                    public Holder(String modid) { this.modid = modid; }
                }
            """.trimIndent(),
            "Props.java" to """
                package example;
                import net.minecraft.client.renderer.item.ClampedItemPropertyFunction;
                import net.minecraft.client.renderer.item.ItemProperties;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.item.Item;
                public class Props {
                    public static void bind(Holder h, Item item) {
                        ResourceLocation loc = ResourceLocation.withDefaultNamespace(h.modid + "_dyed");
                        ClampedItemPropertyFunction fn = (stack, level, entity, seed) -> 0.5F;
                        ItemProperties.register(item, loc, fn);
                    }
                }
            """.trimIndent()
        ))
        val res = run(valid)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val helpers = "com.modporter.generated.example.v2612.client.LegacyItemVisuals"
        val out = valid.resolve("src/main/java/example/Props.java").readText()
        assertTrue(out.contains("$helpers.PropertyFunction fn = $helpers.clamped((stack, level, entity, seed) -> 0.5F);"), out)
        assertTrue(out.contains("$helpers.registerProperty(item, loc, fn);"), out)
        assertFalse(out.contains("ClampedItemPropertyFunction"), out)
        val generated = valid.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyItemVisuals.java")
        assertTrue(generated.exists(), "LegacyItemVisuals should be generated for dynamic property")

        // Mutable field or vanilla-colliding suffix fails closed.
        val mutableBad = project("dynamic-item-prop-mutable", true, mapOf(
            "Holder.java" to "package example; public class Holder { public String modid; }",
            "Props.java" to """
                package example;
                import net.minecraft.client.renderer.item.ItemProperties;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.item.Item;
                public class Props {
                    public static void bind(Holder h, Item item) {
                        ResourceLocation loc = ResourceLocation.withDefaultNamespace(h.modid + "_dyed");
                        ItemProperties.register(item, loc, (stack, level, entity, seed) -> 1.0F);
                    }
                }
            """.trimIndent()
        ))
        assertFalse(run(mutableBad).errors.isEmpty())

        val vanillaSuffixBad = project("dynamic-item-prop-vanilla-suffix", true, mapOf(
            "Holder.java" to "package example; public class Holder { public final String modid = \"x\"; }",
            "Props.java" to """
                package example;
                import net.minecraft.client.renderer.item.ItemProperties;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.item.Item;
                public class Props {
                    public static void bind(Holder h, Item item) {
                        ResourceLocation loc = ResourceLocation.withDefaultNamespace(h.modid + "_type");
                        ItemProperties.register(item, loc, (stack, level, entity, seed) -> 1.0F);
                    }
                }
            """.trimIndent()
        ))
        assertFalse(run(vanillaSuffixBad).errors.isEmpty())
    }

    @Test fun `pure RegisterColorHandlersEvent Item wrapper classes transport onto LegacyItemColors and fail closed on extra event calls`() {
        val valid = project("item-color-wrapper", true, mapOf(
            "EventWrapper.java" to """
                package example;
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.color.item.ItemColor;
                import net.minecraft.client.color.item.ItemColors;
                import net.minecraft.world.level.ItemLike;
                import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
                public class EventWrapper {
                    private final RegisterColorHandlersEvent.Item e;
                    public EventWrapper(RegisterColorHandlersEvent.Item e) { this.e = e; }
                    public void register(ItemColor c, ItemLike... items) { e.register(c, items); }
                    public ItemColors getItemColors() { return e.getItemColors(); }
                    public static ItemColors current() { return Minecraft.getInstance().getItemColors(); }
                }
            """.trimIndent()
        ))
        val res = run(valid)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client"
        val out = valid.resolve("src/main/java/example/EventWrapper.java").readText()
        assertTrue(out.contains("RegisterColorHandlersEvent.ItemTintSources e;"), out)
        assertTrue(out.contains("public EventWrapper(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.ItemTintSources e)"), out)
        assertTrue(out.contains("$pkg.LegacyItemColors.register(c, items);"), out)
        assertTrue(out.contains("return $pkg.LegacyItemColors.instance();"), out)
        assertTrue(out.contains("$pkg.LegacyItemColors.ItemColor c"), out)
        assertTrue(out.contains("public $pkg.LegacyItemColors getItemColors()"), out)
        assertTrue(valid.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyItemColors.java").exists())
        val visuals = valid.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyItemVisuals.java").readText()
        assertTrue(visuals.contains("$pkg.LegacyItemColors.get(item)"), visuals)

        val badWrapper = project("item-color-wrapper-bad", true, mapOf(
            "EventWrapper.java" to """
                package example;
                import net.minecraft.client.color.block.BlockColors;
                import net.minecraft.client.color.item.ItemColor;
                import net.minecraft.world.level.ItemLike;
                import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
                public class EventWrapper {
                    private final RegisterColorHandlersEvent.Item e;
                    public EventWrapper(RegisterColorHandlersEvent.Item e) { this.e = e; }
                    public void register(ItemColor c, ItemLike... items) { e.register(c, items); }
                    public BlockColors blocks() { return e.getBlockColors(); }
                }
            """.trimIndent()
        ))
        assertFalse(run(badWrapper).errors.isEmpty())
    }

    @Test fun `delegated vanilla block color read via event getItemColors converts while arbitrary item refuses`() {
        val okRoot = project("item-colors-oak-leaves", true, mapOf(
            "VanillaLeaves.java" to """
                package example;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.item.Items;
                import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
                public class VanillaLeaves {
                    static final Item CUSTOM = new Item();
                    static void onItemColors(RegisterColorHandlersEvent.Item event) {
                        event.register((stack, i) -> event.getItemColors().getColor(new ItemStack(Items.OAK_LEAVES), 0), CUSTOM);
                    }
                }
            """.trimIndent()
        ))
        val okRes = run(okRoot)
        assertTrue(okRes.errors.isEmpty(), okRes.errors.joinToString())
        val okOut = okRoot.resolve("src/main/java/example/VanillaLeaves.java").readText()
        assertTrue(okOut.contains("LegacyBlockTints.color(net.minecraft.world.level.block.Blocks.OAK_LEAVES.defaultBlockState(), 0)"), okOut)

        val badRoot = project("item-colors-diamond", true, mapOf(
            "VanillaLeaves.java" to """
                package example;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.item.Items;
                import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
                public class VanillaLeaves {
                    static final Item CUSTOM = new Item();
                    static void onItemColors(RegisterColorHandlersEvent.Item event) {
                        event.register((stack, i) -> event.getItemColors().getColor(new ItemStack(Items.DIAMOND), 0), CUSTOM);
                    }
                }
            """.trimIndent()
        ))
        assertTrue(run(badRoot).errors.any { "Color event has non-registration behavior" in it })
    }
}
