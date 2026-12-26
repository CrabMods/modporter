package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612BlockLayers
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BlockLayersTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun api(): Path = temp.resolve("api").also { api ->
        if (api.exists()) return@also
        mapOf(
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState extends StateHolder {}",
            "net/minecraft/world/level/block/state/StateHolder.java" to """
                package net.minecraft.world.level.block.state;
                public abstract class StateHolder { public <T extends Comparable<T>> T getValue(net.minecraft.world.level.block.state.properties.Property<T> property) { return null; } }
            """,
            "net/minecraft/world/level/block/state/properties/Property.java" to "package net.minecraft.world.level.block.state.properties; public abstract class Property<T extends Comparable<T>> {}",
            "net/minecraft/world/level/block/RenderShape.java" to "package net.minecraft.world.level.block; public enum RenderShape { INVISIBLE, ENTITYBLOCK_ANIMATED, MODEL }",
            "net/minecraft/world/level/block/Block.java" to """
                package net.minecraft.world.level.block;
                public class Block { protected RenderShape getRenderShape(net.minecraft.world.level.block.state.BlockState state) { return RenderShape.MODEL; } }
            """,
            "net/minecraft/world/level/block/BedBlock.java" to "package net.minecraft.world.level.block; public class BedBlock extends Block {}",
            "net/minecraft/world/level/material/Fluid.java" to "package net.minecraft.world.level.material; public class Fluid {}",
            "net/minecraft/client/renderer/RenderType.java" to """
                package net.minecraft.client.renderer;
                public class RenderType { public static RenderType solid() { return null; } public static RenderType cutout() { return null; }
                    public static RenderType cutoutMipped() { return null; } public static RenderType translucent() { return null; } public static RenderType tripwire() { return null; } }
            """,
            "net/minecraft/client/renderer/ItemBlockRenderTypes.java" to """
                package net.minecraft.client.renderer;
                public class ItemBlockRenderTypes {
                    public static void setRenderLayer(net.minecraft.world.level.block.Block block, RenderType type) {}
                    public static void setRenderLayer(net.minecraft.world.level.material.Fluid fluid, RenderType type) {}
                }
            """,
            "example/registry/Holder.java" to "package example.registry; public class Holder<T> { public T get() { return null; } public static <T> Holder<T> register(String name) { return new Holder<>(); } public static <T> Holder<T> register(String name, java.util.function.Supplier<? extends T> supplier) { return new Holder<>(); } }"
        ).forEach { (path, code) -> put(api, path, code) }
    }

    @Test fun `a library source-set owner gets its own chunk fluid hook`() {
        val root = temp.resolve("library-fluid-owner").createDirectories()
        put(root, "settings.gradle", "rootProject.name = 'Lib'\n")
        put(root, "src/test/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[2,)"
            [[mods]]
            modId="testmod"
        """)
        val owner = com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins.Owner("test", "testmod")
        val layers = com.modporter.rules.neoforge1211to2612.Neo2612BlockLayers()
        layers.linkFluid("com.modporter.generated.lib.v2612.client.LegacyBlockLayers", "TRANSLUCENT", owner)

        val mixin = assertNotNull(layers.fluidMixin(root))
        assertEquals(owner, mixin.owner)
        assertTrue(mixin.source.contains(
            "return com.modporter.generated.testmod.v2612.client.render.LegacyBlockLayers.fluidLayer(fluidState.getType(), original);"))
        val generated = layers.generated(root)
        val path = root.resolve("src/test/java/com/modporter/generated/testmod/v2612/client/render/LegacyBlockLayers.java")
        assertEquals(setOf(path), generated.keys)
        val source = generated.getValue(path)
        assertTrue(source.contains("com.modporter.generated.lib.v2612.client.LegacyBlockLayers.Layer linked ="), source)
        assertTrue(source.contains("case TRANSLUCENT -> ChunkSectionLayer.TRANSLUCENT;"), source)
        assertTrue(source.contains("? ChunkSectionLayer.SOLID : original;"), source)
        assertFalse(source.contains("ModelEvent.ModifyBakingResult"), source)
        assertFalse(source.contains("net.minecraft.client.renderer.rendertype.RenderTypes"), source)
    }

    @Test fun `generic registry lambda registrations retain block and fluid overload ownership`() {
        val root = project("generic-layers", mapOf("Client.java" to """
            package example;
            import net.minecraft.client.renderer.ItemBlockRenderTypes;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.material.Fluid;
            class Entry<R, T extends R> implements java.util.function.Supplier<T> { public T get() { return null; } }
            class Registry<T> { java.util.Collection<Entry<T, ? extends T>> getEntries() { return null; } }
            public class Client {
                static Registry<Block> BLOCKS;
                static Registry<Fluid> FLUIDS;
                static void setup() {
                    BLOCKS.getEntries().forEach(block -> {
                        ItemBlockRenderTypes.setRenderLayer(block.get(), RenderType.cutoutMipped());
                    });
                    FLUIDS.getEntries().forEach(fluid -> {
                        ItemBlockRenderTypes.setRenderLayer(fluid.get(), RenderType.translucent());
                    });
                }
            }
        """))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = root.resolve("src/main/java/example/Client.java").readText()
        com.github.javaparser.StaticJavaParser.parse(text)
        val helper = "com.modporter.generated.example.v2612.client.render.LegacyBlockLayers"
        assertTrue(text.contains("$helper.block(block.get(), $helper.Layer.CUTOUT_MIPPED);"), text)
        assertTrue(text.contains("$helper.fluid(fluid.get(), $helper.Layer.TRANSLUCENT);"), text)
        assertFalse(text.contains("ItemBlockRenderTypes"), text)
    }

    private val client = """
        package example;
        import example.registry.Holder;
        import net.minecraft.client.renderer.ItemBlockRenderTypes;
        import net.minecraft.client.renderer.RenderType;
        import net.minecraft.world.level.block.Block;
        public class Client {
            static final Holder<Block> FLOWER = Holder.register("flower");
            static final Holder<Block> GRASS = Holder.register("grass");
            static void setup() {
                ItemBlockRenderTypes.setRenderLayer(FLOWER.get(), RenderType.cutoutMipped());
                ItemBlockRenderTypes.setRenderLayer(GRASS.get(), RenderType.cutout());
            }
        }
    """

    private fun texture(root: Path, name: String, vararg alphas: Int) {
        val image = BufferedImage(alphas.size, 1, BufferedImage.TYPE_INT_ARGB)
        alphas.forEachIndexed { x, alpha -> image.setRGB(x, 0, (alpha shl 24) or 0x336699) }
        val file = root.resolve("src/main/resources/assets/example/textures/block/$name.png").also { it.parent.createDirectories() }
        ImageIO.write(image, "png", file.toFile())
    }

    private fun project(name: String, sources: Map<String, String>, grassAlpha: Int = 0): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=example\n")
        sources.forEach { (path, code) -> put(root, "src/main/java/example/$path", code) }
        val assets = "src/main/resources/assets/example"
        put(root, "$assets/blockstates/flower.json", """{"variants":{"":{"model":"example:block/flower"}}}""")
        put(root, "$assets/models/block/flower.json", """{"parent":"block/cross","textures":{"cross":"example:block/flower"}}""")
        put(root, "$assets/blockstates/grass.json", """{"variants":{"":{"model":"example:block/grass"}}}""")
        put(root, "$assets/models/block/grass.json", """{"parent":"block/cross","textures":{"cross":"example:block/grass"}}""")
        // render_type is inherited from a project parent, as NeoForge 1.21.1 BlockGeometryBakingContext did.
        put(root, "$assets/blockstates/glass.json", """{"multipart":[{"apply":{"model":"example:block/glass"}},{"apply":[{"model":"example:block/glass_side"}]}]}""")
        put(root, "$assets/models/block/glass_base.json", """{"parent":"block/cube_all","render_type":"translucent"}""")
        put(root, "$assets/models/block/glass.json", """{"parent":"example:block/glass_base","textures":{"all":"example:block/glass"}}""")
        put(root, "$assets/models/block/glass_side.json", """{"parent":"example:block/glass_base","textures":{"all":"example:block/glass"}}""")
        put(root, "$assets/blockstates/stone.json", """{"variants":{"":{"model":"example:block/stone"}}}""")
        put(root, "$assets/models/block/stone.json", """{"parent":"block/cube_all","textures":{"all":"example:block/stone"}}""")
        texture(root, "flower", 0, 128, 255)
        texture(root, "grass", 0, grassAlpha, 255)
    }

    private fun run(root: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
    }
    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readText(Charsets.ISO_8859_1) } }
    private val helper = "src/main/java/com/modporter/generated/example/v2612/client/render/LegacyBlockLayers.java"

    @Test fun `every block keeps its 1_21_1 layer through registrations inherited render types and the solid default`() {
        val root = project("accepted", mapOf("Client.java" to client))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Client.java").readText()
        assertTrue(output.contains("com.modporter.generated.example.v2612.client.render.LegacyBlockLayers.block(FLOWER.get(), com.modporter.generated.example.v2612.client.render.LegacyBlockLayers.Layer.CUTOUT_MIPPED);"), output)
        assertTrue(output.contains("LegacyBlockLayers.block(GRASS.get(), com.modporter.generated.example.v2612.client.render.LegacyBlockLayers.Layer.CUTOUT);"), output)
        assertFalse(output.contains("import net.minecraft.client.renderer.ItemBlockRenderTypes;"), output)
        val generated = root.resolve(helper).readText()
        assertTrue(generated.contains("Map.entry(\"example:glass\", Layer.TRANSLUCENT)"), generated)
        assertFalse(generated.contains("\"example:stone\""), generated)
        assertTrue(generated.contains("@EventBusSubscriber(modid = \"example\", value = Dist.CLIENT)"), generated)
        assertTrue(generated.contains("private static final Set<String> ENTITY_BLOCK_ANIMATED = Set.of();"), generated)
        // Alphas below 26 or above 127 make the same level-0 decision under 0.1 and 0.5.
        for (alpha in listOf(20, 128, 180)) {
            val edge = project("edge-$alpha", mapOf("Client.java" to client), grassAlpha = alpha)
            val edgeResult = run(edge)
            assertTrue(edgeResult.errors.isEmpty(), "$alpha: " + edgeResult.errors.joinToString())
        }
        // A translucent fluid layer (vanilla lava in 1.21.1 mods) is read at every fluid tesselation through the generated mixin.
        val fluid = project("fluid-translucent", mapOf("Client.java" to client.replace("RenderType.cutoutMipped());",
            "RenderType.cutoutMipped());\n        ItemBlockRenderTypes.setRenderLayer(new net.minecraft.world.level.material.Fluid(), RenderType.translucent());")))
        val fluidResult = run(fluid)
        assertTrue(fluidResult.errors.isEmpty(), fluidResult.errors.joinToString())
        assertTrue(fluid.resolve("src/main/java/example/Client.java").readText().contains(
            "LegacyBlockLayers.fluid(new net.minecraft.world.level.material.Fluid(), com.modporter.generated.example.v2612.client.render.LegacyBlockLayers.Layer.TRANSLUCENT);"))
        val mixin = fluid.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyFluidLayersMixin.java").readText()
        assertTrue(mixin.contains("return com.modporter.generated.example.v2612.client.render.LegacyBlockLayers.fluidLayer(fluidState.getType(), original);"), mixin)
        assertTrue(fluid.resolve(helper).readText().contains("public static ChunkSectionLayer fluidLayer("))
        // A mod without any layer registration still gets the 1.21.1 solid default for its blocks.
        val plain = project("plain", mapOf("Plain.java" to "package example; public class Plain { net.minecraft.world.level.block.RenderShape shape = net.minecraft.world.level.block.RenderShape.MODEL; }"))
        assertTrue(run(plain).errors.isEmpty())
        assertTrue(plain.resolve(helper).exists())
    }

    @Test fun `cutout needs binary alpha and other unproven layers refuse atomically`() {
        val variants = listOf(
            // cutout over a texture with an alpha that 0.1 keeps and 0.5 discards
            "grass-alpha" to project("grass-alpha", mapOf("Client.java" to client), grassAlpha = 77),
            "fluid" to project("fluid", mapOf("Client.java" to client.replace("RenderType.cutoutMipped());", "RenderType.cutoutMipped());\n        ItemBlockRenderTypes.setRenderLayer(new net.minecraft.world.level.material.Fluid(), RenderType.cutout());"))),
            "tripwire" to project("tripwire", mapOf("Client.java" to client.replace("RenderType.cutoutMipped()", "RenderType.tripwire()"))),
            "dynamic" to project("dynamic", mapOf("Client.java" to client.replace("RenderType.cutoutMipped()", "FLOWER == null ? RenderType.solid() : RenderType.cutoutMipped()"))))
        // A vanilla texture is proven by the two client-jar scans: stone and water_still (alpha 180) are, stained glass (alpha 102) is not.
        val vanillaStone = project("vanilla-stone", mapOf("Client.java" to client)).also { root ->
            put(root, "src/main/resources/assets/example/models/block/grass.json", """{"parent":"block/cross","textures":{"cross":"minecraft:block/stone"}}""")
        }
        val stoneResult = run(vanillaStone)
        assertTrue(stoneResult.errors.isEmpty(), stoneResult.errors.joinToString())
        val vanillaWater = project("vanilla-water", mapOf("Client.java" to client)).also { root ->
            put(root, "src/main/resources/assets/example/models/block/grass.json", """{"parent":"block/cross","textures":{"cross":"minecraft:block/water_still"}}""")
        }
        val waterResult = run(vanillaWater)
        assertTrue(waterResult.errors.isEmpty(), waterResult.errors.joinToString())
        // 26.1.2 renamed block/chain to the pixel-identical block/iron_chain, where its 26.1.2 alpha scan read it.
        val vanillaChain = project("vanilla-chain", mapOf("Client.java" to client)).also { root ->
            put(root, "src/main/resources/assets/example/models/block/grass.json", """{"parent":"block/cross","textures":{"cross":"minecraft:block/chain"}}""")
        }
        val chainResult = run(vanillaChain)
        assertTrue(chainResult.errors.isEmpty(), chainResult.errors.joinToString())
        // A 1.21.1 vanilla texture 26.1.2 dropped without a proven counterpart has nothing to scan.
        val vanillaGone = "vanilla-gone" to project("vanilla-gone", mapOf("Client.java" to client)).also { root ->
            put(root, "src/main/resources/assets/example/models/block/grass.json", """{"parent":"block/cross","textures":{"cross":"minecraft:item/spawn_egg"}}""")
        }
        val vanillaGlass = "vanilla-glass" to project("vanilla-glass", mapOf("Client.java" to client)).also { root ->
            put(root, "src/main/resources/assets/example/models/block/grass.json", """{"parent":"block/cross","textures":{"cross":"minecraft:block/black_stained_glass"}}""")
        }
        val disagree = project("disagree", mapOf("Client.java" to client)).also { root ->
            put(root, "src/main/resources/assets/example/blockstates/glass.json", """{"multipart":[{"apply":[{"model":"example:block/glass"},{"model":"example:block/glass_side"}]}]}""")
            put(root, "src/main/resources/assets/example/models/block/glass_side.json", """{"parent":"block/cube_all","render_type":"cutout_mipped","textures":{"all":"example:block/glass"}}""")
        }
        for ((name, root) in variants + vanillaGlass + vanillaGone + ("disagree" to disagree)) {
            val before = snapshot(root)
            val result = run(root)
            assertTrue(result.errors.isNotEmpty(), "unproven render layer accepted: $name")
            if (name == "grass-alpha") assertTrue(result.errors.any { "example:block/grass" in it && "77" in it }, result.errors.joinToString())
            if (name == "vanilla-glass") assertTrue(result.errors.any { "minecraft:block/black_stained_glass" in it && "102" in it }, result.errors.joinToString())
            if (name == "vanilla-gone") assertTrue(result.errors.any { "minecraft:item/spawn_egg" in it && "no proven counterpart" in it }, result.errors.joinToString())
            assertEquals(before, snapshot(root), name)
        }
    }

    @Test fun `native cutout wrappers remap proven model quads and still refuse unreadable references`() {
        val source = project("native-cutout", emptyMap(), grassAlpha = 77)
        fun admitted() = Neo2612BlockLayers().apply {
            copyNativeCutoutSprites = true
            link("example.library.Layers", "CUTOUT", "grass")
        }
        val layers = admitted()
        assertTrue(layers.projectErrors(source).isEmpty())
        assertContains(layers.generated(source).values.single(),
            "if (layer == Layer.CUTOUT) quad = com.modporter.generated.example.v2612.client.model.LegacyCutoutSprites.binarized(quad);")

        put(source, "src/main/resources/assets/example/blockstates/grass.json", """{"variants":{"":{"model":"example:block/missing"}}}""")
        assertTrue(admitted().projectErrors(source).any { "example:block/missing" in it })
    }

    @Test fun `entity block animation chosen by the state's own properties keeps its 1_21_1 shape as a static twin`() {
        val block = """
            package example;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.block.state.properties.Property;
            public class Casket extends Block {
                public static final Property<Logged> LOGGED = null;
                public enum Logged {
                    AIR(true), WATER(false);
                    private final boolean empty;
                    Logged(boolean empty) { this.empty = empty; }
                    public boolean isEmpty() { return empty; }
                }
                @Override
                public RenderShape getRenderShape(BlockState state) {
                    // ENTITYBLOCK_ANIMATED only when nothing is logged
                    return state.getValue(LOGGED).isEmpty() ? RenderShape.ENTITYBLOCK_ANIMATED : RenderShape.MODEL;
                }
            }
        """
        val root = project("animated-state", mapOf("Casket.java" to block))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Casket.java").readText()
        assertTrue(output.contains("public static String modporter\$legacyRenderShape(BlockState state) {"), output)
        assertTrue(output.contains("return state.getValue(LOGGED).isEmpty() ? \"ENTITYBLOCK_ANIMATED\" : \"MODEL\";"), output)
        assertTrue(output.contains("public net.minecraft.world.level.block.RenderShape getRenderShape(BlockState state) {"), output)
        assertTrue(output.contains("return \"INVISIBLE\".equals(modporter\$legacyRenderShape(state)) ? net.minecraft.world.level.block.RenderShape.INVISIBLE : net.minecraft.world.level.block.RenderShape.MODEL;"), output)
        assertEquals(1, Regex("@Override").findAll(output).count(), output)
        val generated = root.resolve(helper).readText()
        assertTrue(generated.contains("Map.entry(\"example.Casket\", (java.util.function.Function<BlockState, String>) example.Casket::modporter\$legacyRenderShape)"), generated)
        assertTrue(generated.contains("Set.of();"), generated)
        // A body reading anything but its own state's properties and constants has no proven per-state model.
        for ((index, impure) in listOf("hashCode() == 0", "state.getValue(LOGGED).ordinal() == 0", "state == LAST").withIndex()) {
            val text = block.replace("state.getValue(LOGGED).isEmpty()", impure).replace("public static final Property", "static BlockState LAST;\n    public static final Property")
            val refused = project("animated-state-refused-$index", mapOf("Casket.java" to text))
            val before = snapshot(refused)
            assertTrue(run(refused).errors.any { "reading only its own state's properties and constants" in it }, impure)
            assertEquals(before, snapshot(refused))
        }
    }

    private fun cube(textures: String, face: String = "#0") =
        """{"textures":{$textures},"elements":[{"from":[0,0,0],"to":[16,16,16],"faces":{"north":{"uv":[0,0,16,16],"texture":"$face"},"up":{"uv":[0,0,16,16],"texture":"$face"}}}]}"""

    @Test fun `models that disagree on render_type keep their own layer per blockstate variant`() {
        val root = project("per-variant", mapOf("Client.java" to client)).also { root ->
            val assets = "src/main/resources/assets/example"
            put(root, "$assets/blockstates/dish.json", """{"variants":{"facing=north,servings=0":{"model":"example:block/dish_0"},"facing=north,servings=1":{"model":"example:block/dish","y":90},"facing=south":[{"model":"example:block/dish_0"},{"model":"example:block/dish_0_alt"}]}}""")
            // Alpha 77 only in the solid (no render_type) models: 1.21.1 drew them in the block's solid layer.
            put(root, "$assets/models/block/dish_0.json", cube(""""0":"example:block/dish_rice""""))
            put(root, "$assets/models/block/dish_0_alt.json", cube(""""0":"example:block/dish_rice""""))
            put(root, "$assets/models/block/dish.json", """{"parent":"example:block/dish_base","render_type":"cutout","textures":{"0":"example:block/dish"}}""")
            put(root, "$assets/models/block/dish_base.json", cube(""""particle":"#0""""))
            texture(root, "dish_rice", 0, 77, 255)
            texture(root, "dish", 0, 255)
        }
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val generated = root.resolve(helper).readText()
        assertTrue(generated.contains("Map.entry(\"example:dish\", Map.ofEntries(Map.entry(\"facing=north,servings=0\", \"\"), " +
            "Map.entry(\"facing=north,servings=1\", \"CUTOUT\"), Map.entry(\"facing=south\", \"\")))"), generated)
        assertFalse(generated.contains("Map.entry(\"example:dish\", Layer."), generated)
        assertTrue(generated.contains("VariantSelector.predicate(state.getBlock().getStateDefinition(), variant.getKey()).test(state)"), generated)
        // The cutout variant's textures are scanned: alpha 77 there is refused.
        val cutoutAlpha = project("per-variant-alpha", mapOf("Client.java" to client)).also { other ->
            snapshot(root).filterKeys { it.startsWith("src${java.io.File.separator}main${java.io.File.separator}resources") && it.endsWith(".json") }
                .forEach { (path, text) -> put(other, path.replace('\\', '/'), text) }
            texture(other, "dish_rice", 0, 255)
            texture(other, "dish", 0, 77, 255)
        }
        assertTrue(run(cutoutAlpha).errors.any { "example:block/dish" in it && "77" in it })
        // One state drawing models with different render types (weighted variants, multipart) has no single 26.1.2 layer.
        val weighted = project("per-variant-weighted", mapOf("Client.java" to client)).also { other ->
            snapshot(root).filterKeys { it.startsWith("src${java.io.File.separator}main${java.io.File.separator}resources") && it.endsWith(".json") }
                .forEach { (path, text) -> put(other, path.replace('\\', '/'), text) }
            put(other, "src/main/resources/assets/example/blockstates/dish.json", """{"variants":{"servings=0":[{"model":"example:block/dish_0"},{"model":"example:block/dish"}],"servings=1":{"model":"example:block/dish"}}}""")
            texture(other, "dish_rice", 0, 255); texture(other, "dish", 0, 255)
        }
        val before = snapshot(weighted)
        assertTrue(run(weighted).errors.any { "example:dish" in it && "within one block state" in it })
        assertEquals(before, snapshot(weighted))
    }

    @Test fun `cutout scan reads only the textures element faces draw`() {
        // The particle slot names a texture that exists nowhere: never meshed into the chunk layer on either side.
        val particle = project("particle-only", mapOf("Client.java" to client)).also { root ->
            put(root, "src/main/resources/assets/example/models/block/grass.json", cube(""""0":"example:block/grass","particle":"grass_front_on""""))
        }
        val result = run(particle)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        // A face naming the slot draws it.
        val drawn = project("particle-drawn", mapOf("Client.java" to client)).also { root ->
            put(root, "src/main/resources/assets/example/models/block/grass.json", cube(""""0":"example:block/grass","particle":"grass_front_on"""", face = "#particle"))
        }
        assertTrue(run(drawn).errors.any { "minecraft:grass_front_on" in it }, "particle drawn by a face accepted")
        // Geometry from a parent outside this project is unknown: every texture of the model is scanned.
        val vanillaParent = project("particle-vanilla-parent", mapOf("Client.java" to client)).also { root ->
            put(root, "src/main/resources/assets/example/models/block/grass.json", """{"parent":"block/cross","textures":{"cross":"example:block/grass","particle":"grass_front_on"}}""")
        }
        assertTrue(run(vanillaParent).errors.any { "minecraft:grass_front_on" in it })
        // An explicit solid render_type wins over the block's cutout registration (SimpleBakedModel.getRenderTypes).
        val solid = project("hint-solid", mapOf("Client.java" to client), grassAlpha = 77).also { root ->
            put(root, "src/main/resources/assets/example/models/block/grass.json", """{"parent":"block/cross","render_type":"solid","textures":{"cross":"example:block/grass"}}""")
        }
        val solidResult = run(solid)
        assertTrue(solidResult.errors.isEmpty(), solidResult.errors.joinToString())
        assertTrue(solid.resolve(helper).readText().contains("Map.entry(\"example:grass\", Layer.SOLID)"))
    }

    @Test fun `constant entity block animation keeps a particle-only model and other forms refuse`() {
        val block = """
            package example;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.level.block.state.BlockState;
            public class Mortar extends Block {
                @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.ENTITYBLOCK_ANIMATED; }
                public static class Inner extends Block {
                    @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.ENTITYBLOCK_ANIMATED; }
                }
            }
        """
        val root = project("animated", mapOf("Mortar.java" to block))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Mortar.java").readText()
        assertTrue(output.contains("return net.minecraft.world.level.block.RenderShape.MODEL;"), output)
        assertFalse(output.contains("ENTITYBLOCK_ANIMATED"), output)
        val generated = root.resolve(helper).readText()
        assertTrue(generated.contains("Set.of(\"example.Mortar\", \"example.Mortar\$Inner\")"), generated)
        val refused = listOf(
            block.replaceFirst("return RenderShape.ENTITYBLOCK_ANIMATED;", "return hashCode() == 0 ? RenderShape.MODEL : RenderShape.ENTITYBLOCK_ANIMATED;"),
            block.replace("public class Mortar extends Block", "public class Mortar extends BedBlock"))
        for ((index, text) in refused.withIndex()) {
            val refusedRoot = project("animated-refused-$index", mapOf("Mortar.java" to text))
            val before = snapshot(refusedRoot)
            assertTrue(run(refusedRoot).errors.isNotEmpty(), "unproven entity block animation accepted: $index")
            assertEquals(before, snapshot(refusedRoot))
        }
        // A transported custom item renderer of this mod draws the states in entity scenes, as 1.21.1 renderSingleBlock did.
        put(api(), "net/minecraft/client/renderer/BlockEntityWithoutLevelRenderer.java", "package net.minecraft.client.renderer; public class BlockEntityWithoutLevelRenderer {}")
        val withRenderer = project("animated-renderer", mapOf("Mortar.java" to block,
            "Renderer.java" to "package example; class Renderer extends net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer {}"))
        val accepted = run(withRenderer)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val scenes = withRenderer.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyEntityBlockModels.java").readText()
        assertTrue(scenes.contains("RegisterBlockModelsEvent event") && scenes.contains("\"example\".equals("), scenes)
    }

    @Test fun `multipart differing render types, weighted solid defaults, and auto cutout binarization pass`() {
        val sources = """
            package example;
            import example.registry.Holder;
            import net.minecraft.world.level.block.Block;
            public class BlocksInit {
                static final Holder<Block> PLANKS = Holder.register("planks", () -> new Block());
            }
        """
        val root = project("multipart-solid-cutout", mapOf("BlocksInit.java" to sources), grassAlpha = 48).also { dir ->
            val assets = "src/main/resources/assets/example"
            // Weighted variants mixing "minecraft:solid" and omitted render_type on a proven non-LeavesBlock agree on SOLID.
            put(dir, "$assets/blockstates/planks.json", """{"variants":{"":[{"model":"example:block/planks"},{"model":"example:block/planks_flipped"}]}}""")
            put(dir, "$assets/models/block/planks.json", """{"parent":"block/cube_all","render_type":"minecraft:solid","textures":{"all":"example:block/planks"}}""")
            put(dir, "$assets/models/block/planks_flipped.json", """{"parent":"block/cube_all","textures":{"all":"example:block/planks"}}""")
            // Multipart blockstate with translucent base and conditional cutout_mipped overlay.
            put(dir, "$assets/blockstates/portal.json", """{"multipart":[{"apply":{"model":"example:block/portal_base"}},{"apply":{"model":"example:block/portal_bar"},"when":{"lit":"true"}}]}""")
            put(dir, "$assets/models/block/portal_base.json", cube(""""0":"example:block/portal"""") .replaceFirst("{", "{\"render_type\":\"minecraft:translucent\","))
            put(dir, "$assets/models/block/portal_bar.json", cube(""""0":"example:block/portal_bar"""") .replaceFirst("{", "{\"render_type\":\"minecraft:cutout_mipped\","))
            // Mark grass model itself as cutout (Client.java is omitted here so Holder registrations keep plain Block).
            put(dir, "$assets/models/block/grass.json", """{"parent":"block/cross","render_type":"minecraft:cutout","textures":{"cross":"example:block/grass"}}""")
        }
        val atlas = com.modporter.rules.neoforge1211to2612.Neo2612CutoutAtlas()
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val apiResult = Neo2612ApiTypesPass(context, { config }, { solver }, cutoutAtlas = atlas, hasCutoutAtlasConsumer = true).apply(root)
        assertTrue(apiResult.errors.isEmpty(), apiResult.errors.joinToString())
        val resResult = com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context, cutoutAtlas = atlas).apply(root)
        assertTrue(resResult.errors.isEmpty(), resResult.errors.joinToString())

        val generatedLayers = root.resolve(helper).readText()
        assertTrue(generatedLayers.contains("Map.entry(\"example:planks\", Layer.SOLID)"), generatedLayers)
        assertTrue(generatedLayers.contains("MULTIPART_LAYERS") && generatedLayers.contains("new MultipartLayered("), generatedLayers)
        assertTrue(generatedLayers.contains("Map.entry(\"example:portal\", List.of(new MultipartSelector(\"\", \"TRANSLUCENT\"), new MultipartSelector("), generatedLayers)
        assertTrue(generatedLayers.contains("LegacyCutoutSprites.binarized(quad)"), generatedLayers)
        val cutout = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyCutoutSprites.java").readText()
        assertTrue(cutout.contains("LEGACY_COPIES = true;"), cutout)
        val atlasJson = root.resolve("src/main/resources/assets/minecraft/atlases/blocks.json").readText()
        assertTrue(atlasJson.contains("\"example:modporter_cutout_copies\""), atlasJson)
    }

    @Test fun `constant-factory RenderType map fields retype to LegacyBlockLayers Layer and escaping or unsupported maps refuse`() {
        val base = """
            package example;
            import java.util.EnumMap;
            import java.util.Map;
            import net.minecraft.client.renderer.RenderType;
            public abstract class BaseExt {
                public enum Kind { SOLID, CUTOUT, CUTOUT_MIPPED, TRANSLUCENT }
                protected final Map<Kind, RenderType> resolvedTypes = new EnumMap<>(Kind.class);
                public BaseExt() {
                    resolvedTypes.put(Kind.SOLID, RenderType.solid());
                    resolvedTypes.put(Kind.CUTOUT, RenderType.cutout());
                    resolvedTypes.put(Kind.CUTOUT_MIPPED, RenderType.cutoutMipped());
                    resolvedTypes.put(Kind.TRANSLUCENT, RenderType.translucent());
                }
            }
        """
        val sub = """
            package example;
            import net.minecraft.client.renderer.ItemBlockRenderTypes;
            import net.minecraft.world.level.block.Block;
            public class SubExt extends BaseExt {
                protected void apply(Block block, Kind layer) {
                    ItemBlockRenderTypes.setRenderLayer(block, resolvedTypes.get(layer));
                }
            }
        """
        val root = project("layer-map-ok", mapOf("BaseExt.java" to base, "SubExt.java" to sub))
        texture(root, "stone", 255)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val baseOut = root.resolve("src/main/java/example/BaseExt.java").readText()
        val subOut = root.resolve("src/main/java/example/SubExt.java").readText()
        val layerEnum = "com.modporter.generated.example.v2612.client.render.LegacyBlockLayers.Layer"
        assertTrue(baseOut.contains("Map<Kind, $layerEnum> resolvedTypes"), baseOut)
        assertTrue(baseOut.contains("resolvedTypes.put(Kind.SOLID, $layerEnum.SOLID);"), baseOut)
        assertTrue(baseOut.contains("resolvedTypes.put(Kind.CUTOUT_MIPPED, $layerEnum.CUTOUT_MIPPED);"), baseOut)
        assertFalse(baseOut.contains("import net.minecraft.client.renderer.RenderType;"), baseOut)
        assertTrue(subOut.contains("com.modporter.generated.example.v2612.client.render.LegacyBlockLayers.block(block, resolvedTypes.get(layer));"), subOut)
        assertFalse(subOut.contains("ItemBlockRenderTypes"), subOut)
        val genLayers = root.resolve(helper).readText()
        assertTrue(genLayers.contains("public static @Nullable Set<Layer> layers(Block block)") && genLayers.contains("claimNamespace"), genLayers)

        // Refusal 1: tripwire() in map has no 26.1.2 counterpart
        val badTripwire = project("layer-map-tripwire", mapOf(
            "BaseExt.java" to base.replace("RenderType.translucent()", "RenderType.tripwire()"),
            "SubExt.java" to sub
        ))
        val beforeTripwire = snapshot(badTripwire)
        val resTripwire = run(badTripwire)
        assertTrue(resTripwire.errors.any { "not a constant chunk type" in it }, resTripwire.errors.joinToString())
        assertEquals(beforeTripwire, snapshot(badTripwire))

        // Refusal 2: map escapes through a getter method
        val badEscape = project("layer-map-escape", mapOf(
            "BaseExt.java" to base.replace("                    resolvedTypes.put(Kind.TRANSLUCENT, RenderType.translucent());\n                }",
                "                    resolvedTypes.put(Kind.TRANSLUCENT, RenderType.translucent());\n                }\n                public Map<Kind, RenderType> leak() { return resolvedTypes; }"),
            "SubExt.java" to sub
        ))
        val beforeEscape = snapshot(badEscape)
        val resEscape = run(badEscape)
        assertTrue(resEscape.errors.any { "not a constant chunk type" in it }, resEscape.errors.joinToString())
        assertEquals(beforeEscape, snapshot(badEscape))
    }

    @Test fun `chunks large model layer maps into helper methods to avoid clinit overflow`() {
        val count = 50
        val root = project("chunked-model-layers", mapOf("BlocksInit.java" to """
            package example;
            import net.minecraft.world.level.block.Block;
            public class BlocksInit {
                ${(0 until count).joinToString("\n                ") { "static final Block B$it = new Block();" }}
            }
        """)).also { dir ->
            val assets = "src/main/resources/assets/example"
            for (i in 0 until count) {
                val id = "block_$i"
                put(dir, "$assets/blockstates/$id.json", """{"variants":{"":{"model":"example:block/$id"}}}""")
                put(dir, "$assets/models/block/$id.json", """{"parent":"block/cube_all","render_type":"minecraft:cutout","textures":{"all":"example:block/grass"}}""")
            }
        }
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val generated = root.resolve(helper).readText()
        assertTrue(generated.contains("buildModelLayers()"), generated)
        assertTrue(generated.contains("populateModelLayers0("), generated)
        assertTrue(generated.contains("populateModelLayers1("), generated)
        assertTrue(generated.contains("putEntries("), generated)
        assertTrue(generated.contains("Map.entry(\"example:block_0\", Layer.CUTOUT)"), generated)
        assertTrue(generated.contains("Map.entry(\"example:block_49\", Layer.CUTOUT)"), generated)
        val parsed = com.github.javaparser.JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
        ).parse(generated)
        assertTrue(parsed.isSuccessful, parsed.problems.joinToString())
    }
}
