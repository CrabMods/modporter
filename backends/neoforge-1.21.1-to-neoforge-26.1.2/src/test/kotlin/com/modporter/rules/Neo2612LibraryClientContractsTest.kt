package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.neoforge.ResolvedSourceModule
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.*
import kotlin.test.*

/** Registrate-shaped library colour and chunk layer registrations, their manifest, and a consumer linked to them. */
class Neo2612LibraryClientContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }
    private val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)

    private fun api(): Path = temp.resolve("api").also { api ->
        if (api.exists()) return@also
        mapOf(
            "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
            "net/minecraft/world/level/BlockAndTintGetter.java" to "package net.minecraft.world.level; public interface BlockAndTintGetter {}",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/material/Fluid.java" to "package net.minecraft.world.level.material; public class Fluid {}",
            "com/google/common/base/Preconditions.java" to "package com.google.common.base; public final class Preconditions { public static void checkArgument(boolean value, Object message) {} }",
            "net/minecraft/client/color/item/ItemColor.java" to "package net.minecraft.client.color.item; public interface ItemColor { int getColor(net.minecraft.world.item.ItemStack stack, int layer); }",
            "net/minecraft/client/color/block/BlockColor.java" to """
                package net.minecraft.client.color.block;
                public interface BlockColor { int getColor(net.minecraft.world.level.block.state.BlockState state, net.minecraft.world.level.BlockAndTintGetter level, net.minecraft.core.BlockPos pos, int layer); }
            """,
            "net/minecraft/client/renderer/RenderType.java" to """
                package net.minecraft.client.renderer;
                public class RenderType { public static RenderType solid() { return null; } public static RenderType cutout() { return null; }
                    public static RenderType cutoutMipped() { return null; } public static RenderType translucent() { return null; } public static RenderType tripwire() { return null; }
                    public static java.util.List<RenderType> chunkBufferLayers() { return null; } }
            """,
            "net/minecraft/client/renderer/ItemBlockRenderTypes.java" to """
                package net.minecraft.client.renderer;
                public class ItemBlockRenderTypes {
                    public static void setRenderLayer(net.minecraft.world.level.block.Block block, RenderType type) {}
                    public static void setRenderLayer(net.minecraft.world.level.block.Block block, java.util.function.Predicate<RenderType> predicate) {}
                    public static void setRenderLayer(net.minecraft.world.level.material.Fluid fluid, RenderType type) {}
                }
            """,
            "net/neoforged/neoforge/client/event/RegisterColorHandlersEvent.java" to """
                package net.neoforged.neoforge.client.event;
                public class RegisterColorHandlersEvent {
                    public static class Item { public void register(net.minecraft.client.color.item.ItemColor color, net.minecraft.world.level.ItemLike... items) {} }
                    public static class Block { public void register(net.minecraft.client.color.block.BlockColor color, net.minecraft.world.level.block.Block... blocks) {} }
                }
            """
        ).forEach { (path, code) -> put(api, path, code) }
    }

    /** Registrate's 1.21.1 builder shapes (ItemBuilder/BlockBuilder/FluidBuilder and OneTimeEventReceiver). */
    private val library = mapOf(
        "Events.java" to """
            package example.lib;
            public final class Events {
                public static <T> void listenItems(Class<? super T> type, java.util.function.Consumer<? super T> listener) {}
                public static <T> void listenBlocks(Class<? super T> type, java.util.function.Consumer<? super T> listener) {}
            }
        """,
        "ItemBuilder.java" to """
            package example.lib;
            import java.util.function.Supplier;
            import net.minecraft.client.color.item.ItemColor;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            public class ItemBuilder {
                private final Item entry = new Item();
                private Supplier<Supplier<ItemColor>> colorHandler;
                public static ItemBuilder item(String name) { return new ItemBuilder(); }
                public ItemBuilder color(Supplier<Supplier<ItemColor>> colorHandler) {
                    if (this.colorHandler == null) registerItemColor();
                    this.colorHandler = colorHandler;
                    return this;
                }
                protected void registerItemColor() {
                    Events.listenItems(RegisterColorHandlersEvent.Item.class, e -> {
                        Supplier<Supplier<ItemColor>> colorHandler = this.colorHandler;
                        if (colorHandler != null) {
                            e.register(colorHandler.get().get(), entry);
                        }
                    });
                }
            }
        """,
        "BlockBuilder.java" to """
            package example.lib;
            import com.google.common.base.Preconditions;
            import java.util.ArrayList;
            import java.util.List;
            import java.util.Set;
            import java.util.function.Supplier;
            import java.util.stream.Collectors;
            import net.minecraft.client.color.block.BlockColor;
            import net.minecraft.client.renderer.ItemBlockRenderTypes;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            public class BlockBuilder {
                private final Block entry = new Block();
                private List<Supplier<Supplier<RenderType>>> renderLayers = new ArrayList<>(1);
                private Supplier<Supplier<BlockColor>> colorHandler;
                public static BlockBuilder block(String name) { return new BlockBuilder(); }
                public BlockBuilder other() { return this; }
                public BlockBuilder addLayer(Supplier<Supplier<RenderType>> layer) {
                    Preconditions.checkArgument(RenderType.chunkBufferLayers().contains(layer.get().get()), "Invalid block layer: " + layer);
                    if (this.renderLayers.isEmpty()) registerLayers();
                    this.renderLayers.add(layer);
                    return this;
                }
                protected void registerLayers() {
                    if (renderLayers.size() == 1) {
                        final RenderType layer = renderLayers.get(0).get().get();
                        ItemBlockRenderTypes.setRenderLayer(entry, layer);
                    } else if (renderLayers.size() > 1) {
                        final Set<RenderType> layers = renderLayers.stream().map(s -> s.get().get()).collect(Collectors.toSet());
                        ItemBlockRenderTypes.setRenderLayer(entry, layers::contains);
                    }
                }
                public BlockBuilder color(Supplier<Supplier<BlockColor>> colorHandler) {
                    if (this.colorHandler == null) registerBlockColor();
                    this.colorHandler = colorHandler;
                    return this;
                }
                protected void registerBlockColor() {
                    Events.listenBlocks(RegisterColorHandlersEvent.Block.class, e -> {
                        Supplier<Supplier<BlockColor>> colorHandler = this.colorHandler;
                        if (colorHandler != null) e.register(colorHandler.get().get(), entry);
                    });
                }
            }
        """,
        "FluidBuilder.java" to """
            package example.lib;
            import com.google.common.base.Preconditions;
            import java.util.function.Supplier;
            import net.minecraft.client.renderer.ItemBlockRenderTypes;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.world.level.material.Fluid;
            public class FluidBuilder {
                private final Fluid entry = new Fluid();
                private Supplier<Supplier<RenderType>> layer = null;
                public static FluidBuilder fluid(String name) { return new FluidBuilder(); }
                public FluidBuilder renderType(Supplier<Supplier<RenderType>> layer) {
                    Preconditions.checkArgument(RenderType.chunkBufferLayers().contains(layer.get().get()), "Invalid render type: " + layer);
                    this.layer = layer;
                    return this;
                }
                protected void registerRenderType() {
                    if (this.layer != null) {
                        RenderType layer = this.layer.get().get();
                        ItemBlockRenderTypes.setRenderLayer(entry, layer);
                    }
                }
            }
        """)

    private fun solver(vararg roots: Path): Pair<ParserConfiguration, CombinedTypeSolver> {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); roots.forEach { solver.add(JavaParserTypeSolver(it, config)) }; solver.add(ReflectionTypeSolver())
        return config to solver
    }

    private fun libraryProject(name: String, files: Map<String, String> = library): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "settings.gradle", "rootProject.name = 'Lib'\n")
        files.forEach { (path, code) -> put(root, "src/main/java/example/lib/$path", code) }
    }

    private fun portLibrary(root: Path, mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()): com.modporter.core.pipeline.PassResult {
        val roots = Neo2612SourceSets.conventionalJavaRoots(root).filter { it.isDirectory() }.toTypedArray()
        val (config, solver) = solver(*roots)
        return Neo2612ApiTypesPass(context, { config }, { solver }, Neo2612ItemVisuals(), mixins = mixins).apply(root)
    }

    private fun testMod(root: Path, toml: Boolean = true) {
        put(root, "src/test/java/example/test/TestMod.java", """
            package example.test;
            import example.lib.FluidBuilder;
            import net.minecraft.client.renderer.RenderType;
            public final class TestMod {
                static final FluidBuilder HONEY = FluidBuilder.fluid("honey").renderType(() -> RenderType::translucent);
            }
        """)
        if (toml) put(root, "src/test/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[2,)"
            [[mods]]
            modId="testmod"
        """)
    }

    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readText() } }
    private val pkg = "com.modporter.generated.lib.v2612.client"

    @Test fun `library colour and layer registrations record into generated tables with a manifest`() {
        val root = libraryProject("library")
        val result = portLibrary(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val java = root.resolve("src/main/java/example/lib")
        val item = java.resolve("ItemBuilder.java").readText()
        assertTrue(item.contains("public ItemBuilder color(Supplier<Supplier<$pkg.LegacyItemColors.ItemColor>> colorHandler)"), item)
        assertTrue(item.contains("private Supplier<Supplier<$pkg.LegacyItemColors.ItemColor>> colorHandler;"), item)
        assertTrue(item.contains("Events.listenItems(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.ItemTintSources.class, e -> {"), item)
        assertTrue(item.contains("Supplier<Supplier<$pkg.LegacyItemColors.ItemColor>> colorHandler = this.colorHandler;"), item)
        assertTrue(item.contains("$pkg.LegacyItemColors.register(colorHandler.get().get(), entry);"), item)
        assertFalse(item.contains("import net.minecraft.client.color.item.ItemColor;"), item)
        val block = java.resolve("BlockBuilder.java").readText()
        assertTrue(block.contains("private List<Supplier<Supplier<$pkg.LegacyBlockLayers.Layer>>> renderLayers"), block)
        assertTrue(block.contains("public BlockBuilder addLayer(Supplier<Supplier<$pkg.LegacyBlockLayers.Layer>> layer)"), block)
        assertTrue(block.contains("Preconditions.checkArgument(layer.get().get() != null, \"Invalid block layer: \" + layer);"), block)
        assertTrue(block.contains("final $pkg.LegacyBlockLayers.Layer layer = renderLayers.get(0).get().get();"), block)
        assertTrue(block.contains("$pkg.LegacyBlockLayers.setRenderLayer(entry, layer);"), block)
        assertTrue(block.contains("final Set<$pkg.LegacyBlockLayers.Layer> layers = "), block)
        assertTrue(block.contains("$pkg.LegacyBlockLayers.setRenderLayer(entry, layers::contains);"), block)
        assertTrue(block.contains("Events.listenBlocks(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.BlockTintSources.class, e -> {"), block)
        assertTrue(block.contains("$pkg.LegacyBlockTints.register(e, colorHandler.get().get(), entry);"), block)
        assertFalse(Regex("""import net\.minecraft\.client\.renderer\.(rendertype\.)?RenderType;""").containsMatchIn(block), block)
        assertFalse(block.contains("import net.minecraft.client.renderer.ItemBlockRenderTypes;"), block)
        val fluid = java.resolve("FluidBuilder.java").readText()
        assertTrue(fluid.contains("private Supplier<Supplier<$pkg.LegacyBlockLayers.Layer>> layer = null;"), fluid)
        assertTrue(fluid.contains("$pkg.LegacyBlockLayers.Layer layer = this.layer.get().get();"), fluid)
        assertTrue(fluid.contains("$pkg.LegacyBlockLayers.setRenderLayer(entry, layer);"), fluid)
        val generated = java.parent.parent.resolve("com/modporter/generated/lib/v2612/client")
        listOf("LegacyItemColors", "LegacyBlockTints", "LegacyBlockLayers").forEach { assertTrue(generated.resolve("$it.java").isRegularFile(), it) }
        val manifest = kotlinx.serialization.json.Json.decodeFromString(ClientContractManifest.serializer(),
            root.resolve("src/main/resources/META-INF/modporter/client-contracts.json").readText())
        assertEquals("lib", manifest.library)
        assertEquals("$pkg.LegacyBlockLayers", manifest.blockLayers)
        val supplier = { type: String -> "java.util.function.Supplier<java.util.function.Supplier<$type>>" }
        assertEquals(setOf(
            ClientContractEntry("example.lib.BlockBuilder", "addLayer", listOf(supplier("net.minecraft.client.renderer.RenderType")), 0, "blockLayer"),
            ClientContractEntry("example.lib.BlockBuilder", "color", listOf(supplier("net.minecraft.client.color.block.BlockColor")), 0, "blockColor"),
            ClientContractEntry("example.lib.FluidBuilder", "renderType", listOf(supplier("net.minecraft.client.renderer.RenderType")), 0, "fluidLayer"),
            ClientContractEntry("example.lib.ItemBuilder", "color", listOf(supplier("net.minecraft.client.color.item.ItemColor")), 0, "itemColor")), manifest.entries.toSet())
    }

    @Test fun `a library test mod consumes its own fluid contract through a test-owned native hook`() {
        val root = libraryProject("library-own-fluid")
        testMod(root)
        val mixins = Neo2612GeneratedMixins()
        val result = portLibrary(root, mixins)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val test = root.resolve("src/test/java/example/test/TestMod.java")
        assertTrue(test.isRegularFile())
        val output = test.readText()
        assertTrue(output.contains("renderType(() -> () -> $pkg.LegacyBlockLayers.Layer.TRANSLUCENT)"), output)
        assertFalse(output.contains("com.modporter.generated.testmod.v2612.client.render.LegacyBlockLayers.Layer.TRANSLUCENT"), output)

        val runtime = root.resolve("src/test/java/com/modporter/generated/testmod/v2612/client/render/LegacyBlockLayers.java")
        assertTrue(runtime.isRegularFile())
        val runtimeText = runtime.readText()
        assertTrue(runtimeText.contains("$pkg.LegacyBlockLayers.Layer linked = $pkg.LegacyBlockLayers.fluid(fluid);"), runtimeText)
        assertTrue(runtimeText.contains("case TRANSLUCENT -> ChunkSectionLayer.TRANSLUCENT;"), runtimeText)
        assertTrue(runtimeText.contains("? ChunkSectionLayer.SOLID : original;"), runtimeText)
        assertFalse(runtimeText.contains("ModelEvent.ModifyBakingResult"), runtimeText)
        assertFalse(runtimeText.contains("net.minecraft.client.renderer.rendertype.RenderTypes"), runtimeText)

        val mixin = root.resolve("src/test/java/com/modporter/generated/testmod/v2612/mixin/LegacyFluidLayersMixin.java")
        assertTrue(mixin.isRegularFile())
        val mixinText = mixin.readText()
        assertTrue(mixinText.contains(
            "target = \"Lnet/minecraft/client/renderer/block/FluidModel;layer()Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;\""), mixinText)
        assertTrue(mixinText.contains(
            "return com.modporter.generated.testmod.v2612.client.render.LegacyBlockLayers.fluidLayer(fluidState.getType(), original);"), mixinText)
        assertFalse(root.resolve("src/main/java/com/modporter/generated/testmod/v2612/mixin/LegacyFluidLayersMixin.java").exists())

        val resources = Neo2612ResourcesPass(context, mixins = mixins).apply(root)
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val config = root.resolve("src/test/resources/testmod.modporter.mixins.json").readText()
        assertTrue(config.contains("\"package\": \"com.modporter.generated.testmod.v2612.mixin\""), config)
        assertTrue(config.contains("\"client\": [\"LegacyFluidLayersMixin\"]"), config)
        assertTrue(root.resolve("src/test/resources/META-INF/neoforge.mods.toml").readText()
            .endsWith("\n[[mixins]]\n    config = \"testmod.modporter.mixins.json\"\n"))
        assertFalse(root.resolve("src/main/resources/testmod.modporter.mixins.json").exists())
    }

    @Test fun `same-project fluid consumers without one source-set mod owner refuse atomically`() {
        for ((name, prepare, reason) in listOf<Triple<String, (Path) -> Unit, String>>(
            Triple("missing", { root -> testMod(root, toml = false) }, "has no single literal mod id"),
            Triple("ambiguous", { root ->
                testMod(root)
                put(root, "src/integrationTest/resources/META-INF/neoforge.mods.toml", """
                    modLoader="javafml"
                    loaderVersion="[2,)"
                    [[mods]]
                    modId="testmod"
                """)
            }, "does not have one unambiguous source-set owner")
        )) {
            val root = libraryProject("library-own-fluid-$name")
            prepare(root)
            val before = snapshot(root)
            val result = portLibrary(root)
            assertTrue(result.errors.any { reason in it }, "$name: ${result.errors.joinToString()}")
            assertEquals(before, snapshot(root), name)
        }
    }

    @Test fun ownBlockColorsLinkTheSourceSetNamespaceBeforeTheLibraryRegistersItsTint() {
        val blockBuilder = library.getValue("BlockBuilder.java").replace(
            "public BlockBuilder other() { return this; }",
            """
                public <P> Entry<P> child(java.util.function.Function<String, P> factory) { return new Entry<>(); }
                public static class Entry<P> {
                    public Entry<P> color(Supplier<Supplier<net.minecraft.client.color.item.ItemColor>> color) { return this; }
                }
            """.trimIndent()
        )
        val root = libraryProject("library-own-block-color", library + ("BlockBuilder.java" to blockBuilder))
        testMod(root)
        put(root, "src/test/java/example/test/ColoredBlock.java", """
            package example.test;
            import example.lib.BlockBuilder;
            class ColoredBlock {
                static final BlockBuilder.Entry<?> ITEM = BlockBuilder.block("tinted")
                    .color(() -> () -> (state, level, pos, layer) -> 0xff843316)
                    .child(String::length).color(() -> () -> (stack, layer) -> 0xff123456);
            }
        """)
        put(root, "src/test/resources/assets/testmod/models/block/tinted.json", """{"elements":[{"faces":{"north":{"tintindex":3}}}]}""")
        val result = portLibrary(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val file = root.resolve("src/test/java/com/modporter/generated/testmod/v2612/client/LegacyOwnedBlockTintLinks.java")
        val handler = file.readText()
        assertTrue(handler.contains("@EventBusSubscriber(modid = \"testmod\", value = Dist.CLIENT)"), handler)
        assertTrue(handler.contains("@SubscribeEvent(priority = EventPriority.HIGHEST)"), handler)
        assertTrue(handler.contains("$pkg.LegacyBlockTints.link(\"testmod\", 4);"), handler)
        assertFalse(root.resolve("src/main/java/com/modporter/generated/testmod/v2612/client/LegacyOwnedBlockTintLinks.java").exists())
    }

    @Test fun `library layer values with layer-dependent behaviour refuse atomically`() {
        val block = library.getValue("BlockBuilder.java")
        for ((name, source) in listOf(
            "printed" to block.replace("\"Invalid block layer: \" + layer", "\"Invalid block layer: \" + layer.get().get()"),
            "static" to block.replace("final RenderType layer = renderLayers.get(0).get().get();", "final RenderType layer = RenderType.solid();"),
            "returned" to block.replace("public BlockBuilder other() { return this; }", "public RenderType first() { return renderLayers.get(0).get().get(); }"))) {
            assertNotEquals(block, source, name)
            val root = libraryProject("refused-$name", library + ("BlockBuilder.java" to source))
            val before = snapshot(root)
            val result = portLibrary(root)
            assertTrue(result.errors.any { "RenderType" in it }, "$name: " + result.errors.joinToString())
            assertEquals(before, snapshot(root), name)
        }
    }

    /** A ported library jar (only the manifest and table class entries matter to the consumer port) pinned in a catalog. */
    private fun catalog(manifest: String): Pair<PortCandidateCatalog, Path> {
        val base = temp.resolve("catalog").createDirectories()
        val jar = base.resolve("maven/org/example/lib-port/1.0/lib-port-1.0.jar").also { it.parent.createDirectories() }
        ZipOutputStream(jar.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/modporter/client-contracts.json")); zip.write(manifest.toByteArray()); zip.closeEntry()
            for (table in listOf("LegacyItemColors", "LegacyBlockTints", "LegacyBlockLayers", "render/LegacyFluidType", "render/LegacyClientFluidTypeExtensions")) {
                zip.putNextEntry(ZipEntry("${pkg.replace('.', '/')}/$table.class")); zip.write(byteArrayOf(0)); zip.closeEntry()
            }
        }
        val receipt = put(base, "receipt.json", "{}")
        fun sha(file: Path) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val file = put(base, "ports.json", """
            {"schemaVersion":1,"candidates":[{"sourceModule":"example:lib","targetPlatform":"neoforge@26.1.2","coordinate":"org.example:lib-port:1.0",
             "repository":"maven","sha256":"${sha(jar)}","upstreamUrl":"https://example.invalid/lib","sourceRevision":"${"a".repeat(40)}",
             "license":"MIT","packagePrefixes":["example.lib."],"validationReceipt":"receipt.json","validationReceiptSha256":"${sha(receipt)}"}]}
        """)
        return PortCandidateCatalog.load(file) to jar
    }

    private fun consumer(name: String, content: String): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/Content.java", content)
        put(root, "src/main/java/example/DustColor.java", """
            package example;
            import net.minecraft.client.color.item.ItemColor;
            import net.minecraft.world.item.ItemStack;
            public class DustColor implements ItemColor { public int getColor(ItemStack stack, int layer) { return 0xFF112233; } }
        """)
        val assets = "src/main/resources/assets/example"
        for (block in listOf("flower", "glass")) {
            put(root, "$assets/blockstates/$block.json", """{"variants":{"":{"model":"example:block/$block"}}}""")
            put(root, "$assets/models/block/$block.json", """{"parent":"block/cube_all","textures":{"all":"example:block/$block"}}""")
        }
        put(root, "$assets/models/item/dust.json", """{"parent":"item/generated","textures":{"layer0":"example:item/dust","layer1":"example:item/dust_overlay"}}""")
    }

    private val content = """
        package example;
        import example.lib.BlockBuilder;
        import example.lib.FluidBuilder;
        import example.lib.ItemBuilder;
        import net.minecraft.client.renderer.RenderType;
        public class Content {
            static final BlockBuilder FLOWER = BlockBuilder.block("flower").addLayer(() -> RenderType::cutoutMipped).other().addLayer(() -> RenderType::cutoutMipped);
            static final BlockBuilder GLASS = BlockBuilder.block("glass").addLayer(() -> () -> RenderType.translucent()).color(() -> () -> (state, level, pos, tint) -> level != null ? 1 : 2);
            static final ItemBuilder DUST = ItemBuilder.item("dust").color(() -> DustColor::new);
        }
    """

    private fun portConsumer(root: Path, manifest: String, visuals: Neo2612ItemVisuals = Neo2612ItemVisuals()): com.modporter.core.pipeline.PassResult {
        val libraryApi = temp.resolve("library-api")
        if (!libraryApi.exists()) library.forEach { (path, code) -> put(libraryApi, "example/lib/$path", code) }
        val (config, solver) = solver(libraryApi, root.resolve("src/main/java"))
        val (catalog, jar) = catalog(manifest)
        val linked = Neo2612LinkedClientContracts(catalog, PlatformCoordinate("neoforge", "26.1.2")) {
            listOf(ResolvedSourceModule("example", "lib", "1.0", jar, "compileClasspath"))
        }
        return Neo2612ApiTypesPass(context, { config }, { solver }, visuals, linked = linked).apply(root)
    }

    private fun manifest(): String {
        val root = libraryProject("library-for-consumer")
        assertTrue(portLibrary(root).errors.isEmpty())
        return root.resolve("src/main/resources/META-INF/modporter/client-contracts.json").readText()
    }

    @Test fun `a consumer links library tables through the manifest of the ported library jar`() {
        val manifest = manifest()
        val root = consumer("consumer", content)
        val visuals = Neo2612ItemVisuals()
        val result = portConsumer(root, manifest, visuals)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val java = root.resolve("src/main/java/example")
        val output = java.resolve("Content.java").readText()
        assertEquals(2, Regex(Regex.escape("addLayer(() -> () -> $pkg.LegacyBlockLayers.Layer.CUTOUT_MIPPED)")).findAll(output).count(), output)
        assertTrue(output.contains("addLayer(() -> () -> $pkg.LegacyBlockLayers.Layer.TRANSLUCENT)"), output)
        assertTrue(output.contains(".color(() -> () -> (state, level, pos, tint) -> level != null ? 1 : 2)"), output)
        val dust = java.resolve("DustColor.java").readText()
        assertTrue(dust.contains("public class DustColor implements $pkg.LegacyItemColors.ItemColor"), dust)
        assertFalse(dust.contains("import net.minecraft.client.color.item.ItemColor;"), dust)
        val client = root.resolve("src/main/java/com/modporter/generated/example/v2612/client")
        val visualsHelper = client.resolve("LegacyItemVisuals.java").readText()
        assertTrue(visualsHelper.contains("$pkg.LegacyItemColors.ItemColor color = $pkg.LegacyItemColors.get(item);"), visualsHelper)
        assertTrue(visualsHelper.contains("if (function == null) return -1;") && visualsHelper.contains("(color & 0xFF000000) == 0 ? (color | 0xFF000000) : color"), visualsHelper)
        val layers = client.resolve("render/LegacyBlockLayers.java").readText()
        assertTrue(layers.contains("Set<$pkg.LegacyBlockLayers.Layer> layers = $pkg.LegacyBlockLayers.layers(block);"), layers)
        val tints = client.resolve("LegacyBlockTints.java").readText()
        assertTrue(tints.contains("public interface BlockColor extends $pkg.LegacyBlockTints.BlockColor {"), tints)
        assertTrue(tints.contains("$pkg.LegacyBlockTints.link(\"example\", LAYERS);"), tints)
        // The item definitions read the linked colours through this mod's tint source.
        val resources = Neo2612ResourcesPass(context, visuals).apply(root)
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val definition = root.resolve("src/main/resources/assets/example/items/dust.json").readText()
        assertTrue(definition.contains("\"type\": \"example:modporter_legacy_tint\"") && definition.contains("\"layer\": 1"), definition)
    }

    /**
     * Which rule owns a mod's own ItemColor class (lead request, client round 15 follow-up): the linked library rule when a
     * linked library declares an item colour table, else the project rule's generated interface, never an error.
     */
    @Test fun `a mod's own ItemColor goes to the linked table only when a linked library declares one`() {
        val projectInterface = "com.modporter.generated.example.v2612.client.LegacyItemColors"
        val layersOnly = """
            package example;
            import example.lib.BlockBuilder;
            import net.minecraft.client.renderer.RenderType;
            public class Content {
                static final BlockBuilder GLASS = BlockBuilder.block("glass").addLayer(() -> () -> RenderType.translucent());
            }
        """
        // A linked library with an item colour table: the linked rule retypes DustColor to the library's interface.
        val manifest = manifest()
        val withTable = consumer("consumer-with-table", layersOnly)
        val linked = portConsumer(withTable, manifest)
        assertTrue(linked.errors.isEmpty(), linked.errors.joinToString())
        val linkedDust = withTable.resolve("src/main/java/example/DustColor.java").readText()
        assertTrue(linkedDust.contains("public class DustColor implements $pkg.LegacyItemColors.ItemColor"), linkedDust)
        assertFalse(withTable.resolve("src/main/java/${projectInterface.replace('.', '/')}.java").exists())
        // The same mod linking a library whose manifest declares no item colour table: the project rule owns DustColor.
        val document = kotlinx.serialization.json.Json.parseToJsonElement(manifest) as kotlinx.serialization.json.JsonObject
        val noTable = kotlinx.serialization.json.JsonObject(document.filterKeys { it != "itemColors" } + ("entries" to
            kotlinx.serialization.json.JsonArray((document.getValue("entries") as kotlinx.serialization.json.JsonArray).filter {
                (it as kotlinx.serialization.json.JsonObject).getValue("kind").toString() != "\"itemColor\""
            })))
        assertFalse(noTable.containsKey("itemColors"))
        val withoutTable = consumer("consumer-without-table", layersOnly)
        val project = portConsumer(withoutTable, noTable.toString())
        assertTrue(project.errors.isEmpty(), project.errors.joinToString())
        val projectDust = withoutTable.resolve("src/main/java/example/DustColor.java").readText()
        assertTrue(projectDust.contains("public class DustColor implements $projectInterface.ItemColor"), projectDust)
        assertFalse(projectDust.contains("$pkg.LegacyItemColors"), projectDust)
        assertTrue(withoutTable.resolve("src/main/java/${projectInterface.replace('.', '/')}.java").readText().contains("int getColor(ItemStack stack, int tintIndex)"))
        // The layer registration still links the library's layer table.
        assertTrue(withoutTable.resolve("src/main/java/example/Content.java").readText().contains("$pkg.LegacyBlockLayers.Layer.TRANSLUCENT"))
    }

    @Test fun `consumer layer registrations without a single constant 26_1_2 layer refuse atomically`() {
        val manifest = manifest()
        val flower = "BlockBuilder.block(\"flower\").addLayer(() -> RenderType::cutoutMipped).other().addLayer(() -> RenderType::cutoutMipped)"
        for ((name, replacement, reason) in listOf(
            Triple("several", "BlockBuilder.block(\"flower\").addLayer(() -> RenderType::solid).addLayer(() -> RenderType::translucent)", "several chunk render layers"),
            Triple("tripwire", "BlockBuilder.block(\"flower\").addLayer(() -> RenderType::tripwire)", "not a constant"),
            Triple("variable", "BlockBuilder.block(\"flower\").addLayer(Content.layer())", "not a constant"))) {
            val source = content.replace(flower, replacement).replace("public class Content {",
                "public class Content {\n    static <T> T layer() { return null; }")
            val root = consumer("refused-$name", source)
            val before = snapshot(root)
            val result = portConsumer(root, manifest)
            assertTrue(result.errors.any { reason in it }, "$name: " + result.errors.joinToString())
            assertEquals(before, snapshot(root), name)
        }
        val fluid = consumer("refused-fluid", content.replace("static final ItemBuilder DUST",
            "static final FluidBuilder HONEY = FluidBuilder.fluid(\"honey\").renderType(() -> RenderType::cutout);\n    static final ItemBuilder DUST"))
        val before = snapshot(fluid)
        val result = portConsumer(fluid, manifest)
        assertTrue(result.errors.any { "CUTOUT fluid layer has no proven 26.1.2 pipeline counterpart" in it }, result.errors.joinToString())
        assertEquals(before, snapshot(fluid))
    }

    @Test fun `a consumer creating fluids only through a linked library builder registers their FluidModels`() {
        val original = manifest()
        val base = ClientContracts.json.decodeFromString(ClientContractManifest.serializer(), original)
        val manifest = ClientContracts.json.encodeToString(ClientContractManifest.serializer(),
            base.copy(fluidTypes = "$pkg.render.LegacyFluidType", fluidExtensions = "$pkg.render.LegacyClientFluidTypeExtensions"))
        // The consumer names no 1.21.1 fluid extensions: its fluid comes from the library's builder.
        val root = consumer("consumer-library-fluids", content.replace("static final ItemBuilder DUST",
            "static final FluidBuilder HONEY = FluidBuilder.fluid(\"honey\");\n    static final ItemBuilder DUST"))
        val result = portConsumer(root, manifest)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val render = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/render")
        val models = render.resolve("LegacyFluidModels.java").readText()
        assertTrue(models.contains("if (type instanceof $pkg.render.LegacyFluidType source && own(type)) {"), models)
        assertTrue(models.contains("if (registered instanceof $pkg.render.LegacyClientFluidTypeExtensions && NAMESPACE.equals("), models)
        for (file in listOf("LegacyClientFluidTypeExtensions.java", "LegacyFluidType.java", "LegacyAtlases.java")) assertTrue(render.resolve(file).exists(), file)
        // Without a linked library shipping fluid hooks, nothing fluid-related is generated.
        val plain = consumer("consumer-no-library-fluids", content)
        assertTrue(portConsumer(plain, original).errors.isEmpty())
        assertFalse(plain.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyFluidModels.java").exists())
    }

    @Test fun `a consumer links library fluid layers into its fluid layer hook`() {
        val manifest = manifest()
        val root = consumer("consumer-fluid", content.replace("static final ItemBuilder DUST",
            "static final FluidBuilder HONEY = FluidBuilder.fluid(\"honey\").renderType(() -> RenderType::translucent);\n    static final ItemBuilder DUST"))
        val result = portConsumer(root, manifest)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Content.java").readText()
        assertTrue(output.contains("renderType(() -> () -> $pkg.LegacyBlockLayers.Layer.TRANSLUCENT)"), output)
        val layers = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyBlockLayers.java").readText()
        assertTrue(layers.contains("$pkg.LegacyBlockLayers.Layer linked = $pkg.LegacyBlockLayers.fluid(fluid);"), layers)
        val mixin = root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyFluidLayersMixin.java")
        assertTrue(mixin.exists())
    }

    private fun bytecodeClass(nameFqn: String, isInterface: Boolean, methods: List<Pair<String, String>>): ByteArray {
        val cf = javassist.bytecode.ClassFile(isInterface, nameFqn, null)
        for ((name, desc) in methods) {
            cf.addMethod(javassist.bytecode.MethodInfo(cf.constPool, name, desc))
        }
        val bytes = java.io.ByteArrayOutputStream()
        cf.write(java.io.DataOutputStream(bytes))
        return bytes.toByteArray()
    }

    @Test fun `linked port package relocation and bytecode-proven Mixin client setup inject rewrite fail cleanly`() {
        fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val oldColorFqn = "example.lib.client.event.ColorHandler"
        val newColorFqn = "example.lib.client.ColorHandler"
        val oldDisjointFqn = "example.lib.client.event.DisjointHandler"
        val newDisjointFqn = "example.lib.client.DisjointHandler"
        val oldAmbiguousFqn = "example.lib.client.event.DupName"
        val setupDesc = "(Lnet/neoforged/fml/event/lifecycle/FMLClientSetupEvent;)V"

        val srcJar = temp.resolve("reloc-src.jar").also { jar ->
            ZipOutputStream(jar.outputStream()).use { zip ->
                for ((fqn, isIface, methods) in listOf(
                    Triple(oldColorFqn, false, listOf("registerItemColors" to "(Lnet/neoforged/neoforge/client/event/RegisterColorHandlersEvent\$Item;)V")),
                    Triple(oldDisjointFqn, false, listOf("onlyOldMethod" to "()V")),
                    Triple(oldAmbiguousFqn, false, listOf("ping" to "()V"))
                )) {
                    zip.putNextEntry(ZipEntry(fqn.replace('.', '/') + ".class"))
                    zip.write(bytecodeClass(fqn, isIface, methods))
                    zip.closeEntry()
                }
            }
        }
        val relocMeta = temp.resolve("reloc-meta").createDirectories()
        val dstJar = relocMeta.resolve("maven/org/example/reloc-port/1.0/reloc-port-1.0.jar").also { jar ->
            jar.parent.createDirectories()
            ZipOutputStream(jar.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("com/modporter/generated/reloclib/v2612/client/LegacyItemVisuals.class"))
                zip.write(bytecodeClass(
                    "com.modporter.generated.reloclib.v2612.client.LegacyItemVisuals",
                    false,
                    listOf("registerColor" to "(Lcom/modporter/generated/reloclib/v2612/client/LegacyItemVisuals\$ColorFunction;[Lnet/minecraft/world/level/ItemLike;)V")
                ))
                zip.closeEntry()
                for ((fqn, isIface, methods) in listOf(
                    Triple(newColorFqn, false, listOf("registerItemColors" to setupDesc)),
                    Triple(newDisjointFqn, false, listOf("completelyDifferentMethod" to "()V")),
                    Triple("example.lib.a.DupName", false, listOf("ping" to "()V")),
                    Triple("example.lib.b.DupName", false, listOf("ping" to "()V"))
                )) {
                    zip.putNextEntry(ZipEntry(fqn.replace('.', '/') + ".class"))
                    zip.write(bytecodeClass(fqn, isIface, methods))
                    zip.closeEntry()
                }
            }
        }
        val surface = Neo2612OptionalIntegrations.classSurface(
            bytecodeClass(newColorFqn, false, listOf("registerItemColors" to setupDesc))
        )
        assertFalse(surface.isInterface)
        assertEquals(listOf("registerItemColors" to setupDesc), surface.methods)

        val receipt = put(relocMeta, "receipt.json", "{}")
        val catalogFile = put(relocMeta, "ports.json", """
            {"schemaVersion":1,"candidates":[{"sourceModule":"example:reloclib","targetPlatform":"neoforge@26.1.2","coordinate":"org.example:reloc-port:1.0",
             "repository":"maven","sha256":"${sha(dstJar.readBytes())}","upstreamUrl":"https://example.invalid/reloc","sourceRevision":"${"b".repeat(40)}",
             "license":"MIT","packagePrefixes":["example.lib."],"validationReceipt":"receipt.json","validationReceiptSha256":"${sha(receipt.readBytes())}"}]}
        """)
        val catalog = PortCandidateCatalog.load(catalogFile)
        val linked = Neo2612LinkedClientContracts(catalog, PlatformCoordinate("neoforge", "26.1.2")) {
            listOf(ResolvedSourceModule("example", "reloclib", "1.0", srcJar, "compileClasspath"))
        }

        val relocs = linked.relocatedTypes()
        assertEquals(1, relocs.size, "Only unique shared-surface relocation should pass: $relocs")
        assertEquals(oldColorFqn, relocs.single().from)
        assertEquals(newColorFqn, relocs.single().to)
        assertEquals(listOf(setupDesc), linked.methodDescriptors(newColorFqn, "registerItemColors"))

        val apiDir = temp.resolve("reloc-api").createDirectories()
        val copy = api()
        put(copy, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }")
        put(copy, "org/spongepowered/asm/mixin/injection/At.java", "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }")
        put(copy, "org/spongepowered/asm/mixin/injection/Inject.java", "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At at(); boolean remap() default true; }")
        put(copy, "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java", "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}")
        put(copy, "net/neoforged/neoforge/registries/DeferredItem.java", "package net.neoforged.neoforge.registries; public class DeferredItem<T extends net.minecraft.world.item.Item> { public T get() { return null; } }")
        put(apiDir, "example/lib/client/event/ColorHandler.java", """
            package example.lib.client.event;
            public class ColorHandler {
                public static void registerItemColors(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item event) {}
            }
        """)
        put(apiDir, "example/lib/ModItems.java", "package example.lib; public class ModItems { public static final net.neoforged.neoforge.registries.DeferredItem<net.minecraft.world.item.Item> FLASK = null; }")

        val mod = temp.resolve("reloc-consumer").createDirectories()
        put(mod, "gradle.properties", "mod_id=consumer\n")
        val mixinFile = put(mod, "src/main/java/consumer/ColorMixin.java", """
            package consumer;
            import example.lib.ModItems;
            import example.lib.client.event.ColorHandler;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(ColorHandler.class)
            public class ColorMixin {
                @Inject(method = "registerItemColors", at = @At("TAIL"), remap = false)
                private static void fix(RegisterColorHandlersEvent.Item event, CallbackInfo ci) {
                    event.register((stack, tint) -> 0x112233, ModItems.FLASK.get());
                }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(copy, config))
        solver.add(JavaParserTypeSolver(apiDir, config))
        solver.add(JavaParserTypeSolver(mod.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())

        val result = Neo2612ApiTypesPass(context, { config }, { solver }, Neo2612ItemVisuals(), linked = linked).apply(mod)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val migrated = mixinFile.readText()
        assertTrue(migrated.contains("import example.lib.client.ColorHandler;"), migrated)
        assertFalse(migrated.contains("example.lib.client.event.ColorHandler"), migrated)
        assertTrue(migrated.contains("net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event"), migrated)
        assertTrue(migrated.contains("com.modporter.generated.reloclib.v2612.client.LegacyItemVisuals.registerColor"), migrated)
        assertFalse(mod.resolve("src/main/java/com/modporter/generated/consumer/v2612/client/LegacyItemVisuals.java").exists())
    }
}
