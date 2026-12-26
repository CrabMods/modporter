package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612BlockEntityRenderers
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BlockEntityRendererContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    @Test
    fun `Create custom renderers emit a target pattern with a legacy default parser`() {
        val project = temp.resolve("create")
        put(project, "gradle.properties", "mod_id=create\n")
        val sources = project.resolve("src/main/java")
        val renderers = "com/simibubi/create/foundation/item/render"
        put(sources, "net/neoforged/neoforge/client/extensions/common/IClientItemExtensions.java", """
            package net.neoforged.neoforge.client.extensions.common;
            public interface IClientItemExtensions {
                static IClientItemExtensions of(Object item) { return null; }
                Object getCustomRenderer();
            }
        """)
        put(sources, "net/minecraft/client/renderer/BlockEntityWithoutLevelRenderer.java", """
            package net.minecraft.client.renderer;
            public class BlockEntityWithoutLevelRenderer {}
        """)
        put(sources, "$renderers/CustomRenderedItemModelRenderer.java", """
            package com.simibubi.create.foundation.item.render;
            public class CustomRenderedItemModelRenderer extends net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer {}
        """)
        val source = put(sources, "$renderers/CustomRenderedItems.java", """
            package com.simibubi.create.foundation.item.render;
            import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
            public class CustomRenderedItems {
                public static boolean forEach(Object item) {
                    return !(IClientItemExtensions.of(item).getCustomRenderer() instanceof CustomRenderedItemModelRenderer);
                }
            }
        """)
        val types = CombinedTypeSolver(JavaParserTypeSolver(sources), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = LexicalPreservingPrinter.setup(parser.parse(source).result.orElseThrow())
        val previous = StaticJavaParser.getParserConfiguration()
        StaticJavaParser.setConfiguration(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_11))
        try {
            val planner = Neo2612BlockEntityRenderers(project, listOf(unit))
            planner.plan(unit).single().invoke()
            val text = Neo2612PrintedSource.printVerified(unit, parser) { LexicalPreservingPrinter.print(unit) }.source
            assertContains(text, "LegacyClientItemExtensions extensions")
            assertContains(text, "&& extensions.getCustomRenderer() instanceof CustomRenderedItemModelRenderer")
            assertEquals(1, text.split("IClientItemExtensions.of(item)").size - 1)
            assertEquals(ParserConfiguration.LanguageLevel.JAVA_11, StaticJavaParser.getParserConfiguration().languageLevel)
        } finally {
            StaticJavaParser.setConfiguration(previous)
        }
    }

    private val renderer = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
        import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
        import net.minecraft.client.renderer.entity.ItemRenderer;
        import net.minecraft.world.item.ItemDisplayContext;
        import net.minecraft.world.item.ItemStack;
        public class BoardRenderer implements BlockEntityRenderer<Board> {
            public BoardRenderer(BlockEntityRendererProvider.Context context) {}
            @Override
            public boolean shouldRenderOffScreen(Board ignored) { return true; }
            @Override
            public void render(Board board, float partialTicks, PoseStack poseStack, MultiBufferSource buffer, int light, int overlay) {
                ItemStack stack = board.stack();
                poseStack.pushPose();
                ItemRenderer itemRenderer = Minecraft.getInstance().getItemRenderer();
                if (itemRenderer.getModel(stack, board.getLevel(), null, 0).isGui3d()) poseStack.translate(0.5D, 0.27D, 0.5D);
                Minecraft.getInstance().getItemRenderer().renderStatic(stack, ItemDisplayContext.FIXED, light, overlay, poseStack, buffer, board.getLevel(), 7);
                drawAgain(board, poseStack, buffer, light, overlay);
                poseStack.popPose();
            }
            private static void drawAgain(Board board, PoseStack poseStack, MultiBufferSource buffers, int light, int overlay) {
                Minecraft.getInstance().getItemRenderer().renderStatic(board.stack(), ItemDisplayContext.FIXED, light, overlay, poseStack, buffers, board.getLevel(), 3);
            }
        }
        class Elsewhere {
            void draw(ItemRenderer renderer, MultiBufferSource buffers, PoseStack pose) {
                renderer.renderStatic(new ItemStack(), ItemDisplayContext.FIXED, 0, 0, pose, buffers, null, 0);
            }
        }
    """

    private fun fixture(name: String, source: String = renderer): Pair<Path, Path> {
        val root = temp.resolve(name).createDirectories(); val api = temp.resolve("api")
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/BoardRenderer.java", source)
        put(root, "src/main/java/example/Board.java", """
            package example;
            public class Board extends net.minecraft.world.level.block.entity.BlockEntity { public net.minecraft.world.item.ItemStack stack() { return null; } }
        """)
        mapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack { public void pushPose() {} public void popPose() {} public void translate(double x, double y, double z) {} }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/ItemDisplayContext.java" to "package net.minecraft.world.item; public enum ItemDisplayContext { NONE, FIXED }",
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity { public net.minecraft.world.level.Level getLevel() { return null; } }",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
            "net/minecraft/client/resources/model/BakedModel.java" to "package net.minecraft.client.resources.model; public interface BakedModel { boolean isGui3d(); }",
            "net/minecraft/client/renderer/entity/ItemRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                import net.minecraft.world.item.*;
                public class ItemRenderer {
                    public void renderStatic(ItemStack stack, ItemDisplayContext context, int light, int overlay, com.mojang.blaze3d.vertex.PoseStack pose,
                        net.minecraft.client.renderer.MultiBufferSource buffers, net.minecraft.world.level.Level level, int seed) {}
                    public net.minecraft.client.resources.model.BakedModel getModel(ItemStack stack, net.minecraft.world.level.Level level,
                        net.minecraft.world.entity.LivingEntity entity, int seed) { return null; }
                }
            """,
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                public class Minecraft {
                    public net.minecraft.client.renderer.GameRenderer gameRenderer;
                    public static Minecraft getInstance() { return null; }
                    public net.minecraft.client.renderer.entity.ItemRenderer getItemRenderer() { return null; }
                }
            """,
            "net/minecraft/client/Camera.java" to "package net.minecraft.client; public class Camera {}",
            "net/minecraft/client/renderer/GameRenderer.java" to "package net.minecraft.client.renderer; public class GameRenderer { public net.minecraft.client.Camera getMainCamera() { return null; } }",
            "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher.java" to """
                package net.minecraft.client.renderer.blockentity;
                public class BlockEntityRenderDispatcher {
                    public net.minecraft.client.Camera camera;
                    public <E extends net.minecraft.world.level.block.entity.BlockEntity> boolean renderItem(E blockEntity, com.mojang.blaze3d.vertex.PoseStack pose,
                        net.minecraft.client.renderer.MultiBufferSource buffers, int light, int overlay) { return false; }
                }
            """,
            "net/minecraft/client/renderer/blockentity/BlockEntityRendererProvider.java" to """
                package net.minecraft.client.renderer.blockentity;
                public interface BlockEntityRendererProvider<T extends net.minecraft.world.level.block.entity.BlockEntity> {
                    class Context { public BlockEntityRenderDispatcher getBlockEntityRenderDispatcher() { return null; } }
                }
            """,
            "net/minecraft/client/renderer/blockentity/BlockEntityRenderer.java" to """
                package net.minecraft.client.renderer.blockentity;
                public interface BlockEntityRenderer<T extends net.minecraft.world.level.block.entity.BlockEntity> {
                    void render(T blockEntity, float partialTick, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light, int overlay);
                    default boolean shouldRenderOffScreen(T blockEntity) { return false; }
                }
            """
        ).forEach { (path, code) -> put(api, path, code) }
        return root to api
    }

    private fun run(root: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
    }
    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readText() } }

    @Test fun `immediate block entity renderers keep their source body behind the submission bridge`() {
        val (root, api) = fixture("accepted")
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/BoardRenderer.java").readText()
        assertTrue(output.contains("implements com.modporter.generated.example.v2612.client.render.LegacyBlockEntityRenderer<Board>"), output)
        assertTrue(output.contains("LegacyItemRenderer itemRenderer = com.modporter.generated.example.v2612.client.render.LegacyItemRenderer.instance();"), output)
        assertTrue(output.contains("com.modporter.generated.example.v2612.client.render.LegacyItemRenderer.instance().renderStatic(stack, ItemDisplayContext.FIXED, light, overlay, poseStack, buffer, board.getLevel(), 7);"), output)
        assertTrue(output.contains("itemRenderer.getModel(stack, board.getLevel(), null, 0).isGui3d()"), output)
        assertTrue(output.contains("public boolean shouldRenderOffScreen() { return true; }") || output.contains("public boolean shouldRenderOffScreen() {\n        return true;"), output)
        assertTrue(output.contains("LegacyItemRenderer.instance().renderStatic(board.stack(), ItemDisplayContext.FIXED, light, overlay, poseStack, buffers, board.getLevel(), 3);"), output)
        // Item rendering outside a migrated renderer keeps its source shape for the target compiler.
        assertTrue(output.contains("void draw(ItemRenderer renderer, MultiBufferSource buffers, PoseStack pose)"), output)
        assertTrue(output.contains("import net.minecraft.client.renderer.entity.ItemRenderer;"), output)
        val source = StaticJavaParser.parse(renderer.trimIndent()).getClassByName("BoardRenderer").orElseThrow().getMethodsByName("render").single()
        val target = StaticJavaParser.parse(output).getClassByName("BoardRenderer").orElseThrow().getMethodsByName("render").single()
        assertEquals(source.parameters, target.parameters)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/render")
        assertTrue(generated.resolve("LegacyBlockEntityRenderer.java").readText().contains("submitCustomGeometry"))
        assertTrue(generated.resolve("LegacyItemRenderer.java").readText().contains("getZsize() > 0.0625F"))
    }

    private val mortarItem = """
        package example;
        import java.util.function.Consumer;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.world.item.ItemDisplayContext;
        import net.minecraft.world.item.ItemStack;
        import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
        public class MortarItem extends net.minecraft.world.item.Item {
            @SuppressWarnings("removal")
            @Override
            public void initializeClient(Consumer<IClientItemExtensions> consumer) {
                super.initializeClient(consumer);
                consumer.accept(new IClientItemExtensions() {
                    BlockEntityWithoutLevelRenderer renderer;
                    @Override
                    public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                        if (renderer == null) renderer = new BlockEntityWithoutLevelRenderer(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getEntityModels()) {
                            private Board board;
                            @Override
                            public void renderByItem(ItemStack stack, ItemDisplayContext context, PoseStack pose, MultiBufferSource buffer, int light, int overlay) {
                                if (board == null) board = new Board();
                                Minecraft.getInstance().getBlockEntityRenderDispatcher().renderItem(board, pose, buffer, light, overlay);
                            }
                        };
                        return renderer;
                    }
                });
            }
        }
    """

    private fun itemApi(api: Path) = mapOf(
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;
            public class Item {
                public Item() {}
                public Item(Properties properties) {}
                public void initializeClient(java.util.function.Consumer<net.neoforged.neoforge.client.extensions.common.IClientItemExtensions> consumer) {}
                public static class Properties {}
            }
        """,
        "net/neoforged/neoforge/client/extensions/common/IClientItemExtensions.java" to """
            package net.neoforged.neoforge.client.extensions.common;
            public interface IClientItemExtensions { default net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer getCustomRenderer() { return null; } }
        """,
        "net/minecraft/client/model/geom/EntityModelSet.java" to "package net.minecraft.client.model.geom; public class EntityModelSet {}",
        "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher.java" to """
            package net.minecraft.client.renderer.blockentity;
            public class BlockEntityRenderDispatcher {
                public <E extends net.minecraft.world.level.block.entity.BlockEntity> boolean renderItem(E blockEntity, com.mojang.blaze3d.vertex.PoseStack pose,
                    net.minecraft.client.renderer.MultiBufferSource buffers, int light, int overlay) { return false; }
            }
        """,
        "net/minecraft/client/renderer/BlockEntityWithoutLevelRenderer.java" to """
            package net.minecraft.client.renderer;
            public class BlockEntityWithoutLevelRenderer {
                public BlockEntityWithoutLevelRenderer(net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher dispatcher, net.minecraft.client.model.geom.EntityModelSet models) {}
                public void renderByItem(net.minecraft.world.item.ItemStack stack, net.minecraft.world.item.ItemDisplayContext context, com.mojang.blaze3d.vertex.PoseStack pose,
                    MultiBufferSource buffers, int light, int overlay) {}
            }
        """,
        "net/minecraft/client/Minecraft.java" to """
            package net.minecraft.client;
            public class Minecraft {
                public static Minecraft getInstance() { return null; }
                public net.minecraft.client.renderer.entity.ItemRenderer getItemRenderer() { return null; }
                public net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher getBlockEntityRenderDispatcher() { return null; }
                public net.minecraft.client.model.geom.EntityModelSet getEntityModels() { return null; }
            }
        """
    ).forEach { (path, code) -> put(api, path, code) }

    @Test fun `legacy item renderers and client extension hooks bind to the generated item model`() {
        val (root, api) = fixture("item-renderer")
        itemApi(api)
        val item = put(root, "src/main/java/example/MortarItem.java", mortarItem)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = item.readText()
        val method = StaticJavaParser.parse(output).getClassByName("MortarItem").orElseThrow().getMethodsByName("initializeClient").single()
        assertFalse(method.isAnnotationPresent("Override"), output)
        assertFalse(output.contains("super.initializeClient(consumer);"), output)
        assertTrue(output.contains("new com.modporter.generated.example.v2612.client.render.LegacyClientItemExtensions()"), output)
        assertTrue(output.contains("import com.modporter.generated.example.v2612.client.render.LegacyItemStackRenderer;"), output)
        assertTrue(output.contains("public LegacyItemStackRenderer getCustomRenderer()"), output)
        assertTrue(output.contains("com.modporter.generated.example.v2612.client.render.LegacyItemStackRenderer.renderBlockEntity(board, pose, buffer, light, overlay);"), output)
        val model = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyItemRendererModel.java").readText()
        assertTrue(model.contains("if (item instanceof example.MortarItem source) {"), model)
        assertTrue(model.contains("Identifier.fromNamespaceAndPath(\"example\", \"modporter_legacy_item_renderer\")"), model)
        assertTrue(model.contains("slots.getMaterial(\"particle\")"), model)
        assertTrue(model.contains("MissingTextureAtlasSprite.getLocation()"), model)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyClientItemExtensions.java").exists())
    }

    @Test fun `builtin entity item models bind to the generated item model only when its source is emitted`() {
        val root = temp.resolve("resources").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val model = put(root, "src/main/resources/assets/example/models/item/mortar.json", """
            {"parent": "builtin/entity", "textures": {"particle": "block/cobblestone"}, "display": {"gui": {"rotation": [30, 45, 0], "scale": [0.625, 0.625, 0.625]}}}
        """)
        val texturelessModel = put(root, "src/main/resources/assets/example/models/item/plain_custom.json", """
            {"parent": "builtin/entity", "gui_light": "front"}
        """)
        val before = model.readText()
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val refused = com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context, null, legacyItemModels = com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels()).apply(root)
        assertTrue(refused.errors.any { "Special item renderer" in it }, refused.errors.joinToString())
        assertEquals(before, model.readText())
        val models = com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels().also { it.type = "example:modporter_legacy_item_renderer" }
        val result = com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context, null, legacyItemModels = models).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val base = kotlinx.serialization.json.Json.parseToJsonElement(model.readText()).toString()
        assertFalse(base.contains("builtin/entity"), base)
        assertTrue(base.contains("\"display\""), base)
        val definition = legacyItemDefinitionPayload(root.resolve("src/main/resources/assets/example/items/mortar.json").readText(), "example:mortar")
        assertEquals("""{"model":{"type":"example:modporter_legacy_item_renderer","base":"example:item/mortar"}}""", definition)
        val texturelessBase = kotlinx.serialization.json.Json.parseToJsonElement(texturelessModel.readText()).toString()
        assertFalse(texturelessBase.contains("builtin/entity"), texturelessBase)
        assertEquals("""{"model":{"type":"example:modporter_legacy_item_renderer","base":"example:item/plain_custom"}}""",
            legacyItemDefinitionPayload(root.resolve("src/main/resources/assets/example/items/plain_custom.json").readText(), "example:plain_custom"))
    }

    @Test fun `item models reaching builtin entity through a vanilla parent bind to the custom renderer of a proven item`() {
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        fun project(name: String, parent: String): Pair<Path, Path> {
            val root = temp.resolve(name).createDirectories()
            put(root, "gradle.properties", "mod_id=example\n")
            // A project ancestor between the item model and the vanilla model is followed.
            put(root, "src/main/resources/assets/example/models/block/bed_base.json", """{"parent": "$parent"}""")
            return root to put(root, "src/main/resources/assets/example/models/item/sky_bed.json", """{"parent": "example:block/bed_base"}""")
        }
        fun models(vararg items: String) = com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels().also {
            it.type = "example:modporter_legacy_item_renderer"; it.customRendererItems = items.toSet()
        }
        val (root, model) = project("vanilla-parent", "minecraft:item/template_bed")
        val before = model.readText()
        val result = com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context, null, legacyItemModels = models("sky_bed")).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(before, model.readText())
        val definition = legacyItemDefinitionPayload(root.resolve("src/main/resources/assets/example/items/sky_bed.json").readText(), "example:sky_bed")
        assertEquals("""{"model":{"type":"example:modporter_legacy_item_renderer","base":"example:item/sky_bed","custom_renderer_required":true}}""", definition)
        assertTrue(result.notes.any { "minecraft:item/template_bed > minecraft:builtin/entity" in it.text && "on_shelf" in it.text }, result.notes.joinToString { it.text })
        // The vanilla chest model resolves the same transforms through its 26.1.2 template parent.
        val (chestRoot, _) = project("vanilla-chest", "item/chest")
        assertTrue(com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context, null, legacyItemModels = models("sky_bed")).apply(chestRoot).errors.isEmpty())
        // Refused: no proven custom-renderer item, a vanilla model whose 26.1.2 resolution differs, no generated item model.
        val refusals = listOf(
            project("vanilla-unproven", "minecraft:item/template_bed") to models("other"),
            project("vanilla-different", "minecraft:item/shield") to models("sky_bed"),
            project("vanilla-untyped", "minecraft:item/template_bed") to com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels())
        for ((index, refusal) in refusals.withIndex()) {
            val (site, itemModels) = refusal
            val (refusedRoot, refusedModel) = site
            val refusedBefore = refusedModel.readText()
            val refused = com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context, null, legacyItemModels = itemModels).apply(refusedRoot)
            assertTrue(refused.errors.any { "builtin/entity renderer through" in it }, "vanilla builtin parent accepted: $index ${refused.errors}")
            assertEquals(refusedBefore, refusedModel.readText())
            assertFalse(refusedRoot.resolve("src/main/resources/assets/example/items/sky_bed.json").exists())
        }
    }

    @Test fun `escaped submission buffers direct renders and off-screen queries refuse atomically`() {
        val variants = listOf(
            renderer.replace("poseStack, buffer, board.getLevel(), 7);", "poseStack, saved, board.getLevel(), 7);")
                .replace("public BoardRenderer(BlockEntityRendererProvider.Context context) {}", "MultiBufferSource saved;\n    public BoardRenderer(BlockEntityRendererProvider.Context context) {}"),
            renderer.replace("public BoardRenderer(BlockEntityRendererProvider.Context context) {}",
                "public BoardRenderer(BlockEntityRendererProvider.Context context) {}\n    void again(Board b, PoseStack p, MultiBufferSource m) { render(b, 0, p, m, 0, 0); }"),
            renderer.replace("public boolean shouldRenderOffScreen(Board ignored) { return true; }",
                "public boolean shouldRenderOffScreen(Board ignored) { return ignored.stack() != null; }"),
            renderer.replace("void draw(ItemRenderer renderer, MultiBufferSource buffers, PoseStack pose) {",
                "void draw(ItemRenderer renderer, MultiBufferSource buffers, PoseStack pose) { BoardRenderer.drawAgain(null, pose, buffers, 0, 0);")
                .replace("private static void drawAgain", "static void drawAgain"))
        for ((index, text) in variants.withIndex()) {
            val (root, api) = fixture("refused-$index", text)
            val before = snapshot(root)
            val result = run(root, api)
            assertTrue(result.errors.isNotEmpty(), "unsupported block entity renderer transport accepted: $index")
            assertEquals(before, snapshot(root))
        }
    }

    /** A library builder holding a renderer factory for any block entity type, as Registrate's BlockEntityBuilder does. */
    private fun builder(extra: String = "") = """
        package example;
        import java.util.function.Function;
        import java.util.function.Supplier;
        import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
        import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
        public class RendererBuilder<T extends net.minecraft.world.level.block.entity.BlockEntity> {
            private Supplier<Function<BlockEntityRendererProvider.Context, BlockEntityRenderer<? super T>>> renderer;
            public RendererBuilder<T> renderer(Supplier<Function<BlockEntityRendererProvider.Context, BlockEntityRenderer<? super T>>> renderer) {
                this.renderer = renderer;
                return this;
            }
            $extra
        }
    """

    @Test fun `renderer value types of a library builder keep any 26_1_2 renderer of their block entity`() {
        val (root, api) = fixture("builder")
        put(root, "src/main/java/example/RendererBuilder.java", builder(
            "java.util.List<BlockEntityRenderer<? super T>> made() { return new java.util.ArrayList<BlockEntityRenderer<? super T>>(); }"))
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/RendererBuilder.java").readText()
        assertTrue(output.contains("private Supplier<Function<BlockEntityRendererProvider.Context, BlockEntityRenderer<? super T, ?>>> renderer;"), output)
        assertTrue(output.contains("public RendererBuilder<T> renderer(Supplier<Function<BlockEntityRendererProvider.Context, BlockEntityRenderer<? super T, ?>>> renderer)"), output)
        // Return and creation types (the creation is reprinted whole).
        assertTrue(output.contains("java.util.List<BlockEntityRenderer<? super T, ?>> made() {"), output)
        assertTrue(output.contains("new java.util.ArrayList<BlockEntityRenderer<? super T, ?>>()"), output)
        // One value type shared by several variables of a declaration has no printable form.
        val (sharedRoot, sharedApi) = fixture("builder-shared")
        put(sharedRoot, "src/main/java/example/RendererBuilder.java", builder("BlockEntityRenderer<T> first, second;"))
        val shared = run(sharedRoot, sharedApi)
        assertTrue(shared.errors.joinToString().contains("shared by several variables"), shared.errors.joinToString())
        // A 1.21.1 renderer member called on such a value has no 26.1.2 counterpart.
        val (refusedRoot, refusedApi) = fixture("builder-call")
        put(refusedRoot, "src/main/java/example/RendererBuilder.java", builder(
            "boolean offScreen(BlockEntityRendererProvider.Context context, T entity) { return renderer.get().apply(context).shouldRenderOffScreen(entity); }"))
        val refused = run(refusedRoot, refusedApi)
        // The refusal is the reason of its own file: the other units keep their own reasons.
        assertTrue(refused.errors.any { "RendererBuilder.java" in it && "BlockEntityRenderer member called on a renderer value" in it }, refused.errors.joinToString())
    }

    @Test fun `BER context dispatcher getter and camera field rewrite to 26_1_2`() {
        val customRenderer = renderer.replace(
            "public BoardRenderer(BlockEntityRendererProvider.Context context) {}",
            "net.minecraft.client.Camera cam;\n    public BoardRenderer(BlockEntityRendererProvider.Context context) { cam = context.getBlockEntityRenderDispatcher().camera; }"
        )
        val (root, api) = fixture("dispatcher-camera", customRenderer)
        val helper = put(root, "src/main/java/example/Helper.java", """
            package example;
            import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
            class Helper {
                Object dispatcher(BlockEntityRendererProvider.Context ctx) { return ctx.getBlockEntityRenderDispatcher(); }
            }
        """)
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/BoardRenderer.java").readText()
        assertTrue(output.contains("net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera()"), output)
        assertTrue(helper.readText().contains("ctx.blockEntityRenderDispatcher()"), helper.readText())
    }

    @Test fun `BlockEntityRenderer render called on a renderer value rewrites to LegacyBlockEntityRenderer`() {
        val (root, api) = fixture("renderer-value-render")
        put(root, "src/main/java/example/RendererBuilder.java", builder(
            "void draw(BlockEntityRendererProvider.Context context, T entity, float pt, com.mojang.blaze3d.vertex.PoseStack pose, " +
                "net.minecraft.client.renderer.MultiBufferSource buffers, int light, int overlay) { " +
                "BlockEntityRenderer<? super T> r = renderer.get().apply(context); if (r != null) r.render(entity, pt, pose, buffers, light, overlay); }"))
        val result = run(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/RendererBuilder.java").readText()
        assertTrue(output.contains("com.modporter.generated.example.v2612.client.render.LegacyBlockEntityRenderer.render(r, entity, pt, pose, buffers, light, overlay)"), output)
        val helper = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyBlockEntityRenderer.java").readText()
        assertTrue(helper.contains("static void render(BlockEntityRenderer renderer, @Nullable BlockEntity blockEntity,"), helper)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacySubmissions.java").exists())
    }

    @Test fun `transitive project builtin_entity parent strips template parent and binds item definition`() {
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val root = temp.resolve("transitive-builtin").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val template = put(root, "src/main/resources/assets/example/models/item/template_trophy.json", """{"parent": "builtin/entity"}""")
        put(root, "src/main/resources/assets/example/models/item/alpha_trophy.json", """{"parent": "example:item/template_trophy", "display": {}}""")
        put(root, "src/main/resources/assets/example/models/item/beta_trophy.json", """{"parent": "example:item/template_trophy", "display": {}}""")
        val models = com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels().also { it.type = "example:modporter_legacy_item_renderer" }
        val result = com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context, null, legacyItemModels = models).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(kotlinx.serialization.json.Json.parseToJsonElement(template.readText()).toString().contains("builtin/entity"), template.readText())
        for (name in listOf("alpha_trophy", "beta_trophy")) {
            val definition = legacyItemDefinitionPayload(root.resolve("src/main/resources/assets/example/items/$name.json").readText(), "example:$name")
            assertEquals("""{"model":{"type":"example:modporter_legacy_item_renderer","base":"example:item/$name"}}""", definition)
        }
    }

    @Test fun `anonymous Item initializeClient dispatches reflectively and populates customRendererItemNames via DeferredRegister`() {
        val (root, api) = fixture("anon-init-client")
        itemApi(api)
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            import java.util.function.Supplier;
            public class DeferredRegister<T> {
                public <I extends T> Object register(String name, Supplier<? extends I> sup) { return null; }
                public static class Items extends DeferredRegister<net.minecraft.world.item.Item> {
                    public <I extends net.minecraft.world.item.Item> Object registerItem(String name, Supplier<I> sup) { return null; }
                }
            }
        """)
        val regFile = put(root, "src/main/java/example/RegistryItems.java", """
            package example;
            import java.util.function.Consumer;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemDisplayContext;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class RegistryItems {
                public static final DeferredRegister.Items ITEMS = new DeferredRegister.Items();
                public static final Object DIRECT = ITEMS.register("canopy_chest", () -> new Item(new Item.Properties()) {
                    @Override
                    public void initializeClient(Consumer<IClientItemExtensions> consumer) {
                        super.initializeClient(consumer);
                        consumer.accept(new IClientItemExtensions() {
                            @Override
                            public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                                return new BlockEntityWithoutLevelRenderer(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getEntityModels()) {
                                    @Override
                                    public void renderByItem(ItemStack stack, ItemDisplayContext context, PoseStack pose, MultiBufferSource buffer, int light, int overlay) {}
                                };
                            }
                        });
                    }
                });
                public static final Object HELPER = regChest("helper_chest");
                private static Object regChest(String name) {
                    return ITEMS.register(name, () -> new Item(new Item.Properties()) {
                        @Override
                        public void initializeClient(Consumer<IClientItemExtensions> consumer) {
                            consumer.accept(new IClientItemExtensions() {
                                @Override
                                public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                                    return new BlockEntityWithoutLevelRenderer(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getEntityModels()) {
                                        @Override
                                        public void renderByItem(ItemStack stack, ItemDisplayContext context, PoseStack pose, MultiBufferSource buffer, int light, int overlay) {}
                                    };
                                }
                            });
                        }
                    });
                }
            }
        """)
        val legacyItemModels = com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels()
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, legacyItemModels = legacyItemModels).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val rewritten = regFile.readText()
        assertFalse(rewritten.contains("super.initializeClient("), rewritten)
        val model = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyItemRendererModel.java").readText()
        assertTrue(model.contains("\"example.RegistryItems\""), model)
        assertTrue(model.contains("getDeclaredMethod(\"initializeClient\", Consumer.class)"), model)
        assertTrue("canopy_chest" in legacyItemModels.customRendererItems, legacyItemModels.customRendererItems.toString())
        assertTrue("helper_chest" in legacyItemModels.customRendererItems, legacyItemModels.customRendererItems.toString())
    }

    @Test fun `builtin_entity item model with predicate overrides wraps base and targets inside overrides`() {
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val root = temp.resolve("builtin-overrides").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val shield = put(root, "src/main/resources/assets/example/models/item/shield.json", """
            {
              "parent": "builtin/entity",
              "display": {},
              "overrides": [{"predicate": {"blocking": 1}, "model": "example:item/shield_blocking"}]
            }
        """)
        val blocking = put(root, "src/main/resources/assets/example/models/item/shield_blocking.json", """
            {
              "parent": "builtin/entity",
              "display": {}
            }
        """)
        val models = com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels().also { it.type = "example:modporter_legacy_item_renderer" }
        val visuals = com.modporter.rules.neoforge1211to2612.Neo2612ItemVisuals()
        val result = com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context, visuals, legacyItemModels = models).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        for (modelFile in listOf(shield, blocking)) {
            val parsed = kotlinx.serialization.json.Json.parseToJsonElement(modelFile.readText()).toString()
            assertFalse(parsed.contains("builtin/entity"), parsed)
            assertFalse(parsed.contains("overrides"), parsed)
        }
        val def = kotlinx.serialization.json.Json.parseToJsonElement(root.resolve("src/main/resources/assets/example/items/shield.json").readText()).toString()
        assertTrue(def.contains("\"type\":\"example:modporter_legacy_overrides\""), def)
        assertTrue(def.contains("\"id\":\"minecraft:blocking\""), def)
        assertTrue(def.contains("\"base\":\"example:item/shield_blocking\",\"custom_renderer_required\":true"), def)
        assertTrue(def.contains("\"fallback\":{\"type\":\"example:modporter_legacy_item_renderer\",\"base\":\"example:item/shield\"}"), def)
    }

    @Test fun `block entity renderer subclass overriding render with super call migrates cleanly while direct call refuses`() {
        val (root, api) = fixture("ber-subclass-super", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
            import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
            import net.minecraft.world.item.ItemDisplayContext;
            public class BoardRenderer implements BlockEntityRenderer<Board> {
                public BoardRenderer(BlockEntityRendererProvider.Context context) {}
                @Override
                public void render(Board board, float partialTicks, PoseStack poseStack, MultiBufferSource buffer, int light, int overlay) {}
            }
            class ChildRenderer extends BoardRenderer {
                public ChildRenderer(BlockEntityRendererProvider.Context context) { super(context); }
                @Override
                public void render(Board board, float partialTicks, PoseStack poseStack, MultiBufferSource buffer, int light, int overlay) {
                    super.render(board, partialTicks, poseStack, buffer, light, overlay);
                    Minecraft.getInstance().getItemRenderer().renderStatic(board.stack(), ItemDisplayContext.FIXED, light, overlay, poseStack, buffer, board.getLevel(), 0);
                }
            }
        """)
        val accepted = run(root, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val output = root.resolve("src/main/java/example/BoardRenderer.java").readText()
        assertTrue(output.contains("super.render(board, partialTicks, poseStack, buffer, light, overlay);"), output)
        assertTrue(output.contains("LegacyItemRenderer.instance().renderStatic(board.stack(), ItemDisplayContext.FIXED, light, overlay, poseStack, buffer, board.getLevel(), 0);"), output)

        val (badRoot, badApi) = fixture("ber-direct-call-refused", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
            import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
            public class BoardRenderer implements BlockEntityRenderer<Board> {
                public BoardRenderer(BlockEntityRendererProvider.Context context) {}
                @Override
                public void render(Board board, float partialTicks, PoseStack poseStack, MultiBufferSource buffer, int light, int overlay) {}
            }
            class ChildRenderer extends BoardRenderer {
                private BoardRenderer sibling;
                public ChildRenderer(BlockEntityRendererProvider.Context context) { super(context); }
                @Override
                public void render(Board board, float partialTicks, PoseStack poseStack, MultiBufferSource buffer, int light, int overlay) {
                    sibling.render(board, partialTicks, poseStack, buffer, light, overlay);
                }
            }
        """)
        val refused = run(badRoot, badApi)
        assertTrue(refused.errors.any { it.contains("Direct legacy block entity rendering needs a target submission contract") }, refused.errors.joinToString())
    }

    @Test fun `migrates SignRenderer and HangingSignRenderer subclasses with Context font() and ModelLayers`() {
        val (root, api) = fixture("sign-renderers", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.model.geom.ModelLayers;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
            import net.minecraft.client.renderer.blockentity.HangingSignRenderer;
            import net.minecraft.client.renderer.blockentity.SignRenderer;
            import net.minecraft.world.level.block.entity.SignBlockEntity;
            import net.minecraft.world.level.block.state.properties.WoodType;
            public class CustomSignRenderer extends SignRenderer {
                private final SignModel model;
                public CustomSignRenderer(BlockEntityRendererProvider.Context ctx) {
                    super(ctx);
                    this.model = new SignRenderer.SignModel(ctx.bakeLayer(ModelLayers.createSignModelName(WoodType.SPRUCE)));
                    ctx.getFont();
                }
                @Override
                public void render(SignBlockEntity sign, float partialTick, PoseStack poseStack, MultiBufferSource buffer, int light, int overlay) {
                    super.render(sign, partialTick, poseStack, buffer, light, overlay);
                }
            }
            class CustomHangingRenderer extends HangingSignRenderer {
                private final HangingSignRenderer.HangingSignModel model;
                public CustomHangingRenderer(BlockEntityRendererProvider.Context ctx) {
                    super(ctx);
                    this.model = new HangingSignRenderer.HangingSignModel(ctx.bakeLayer(ModelLayers.createHangingSignModelName(WoodType.SPRUCE)));
                }
            }
        """)
        put(api, "net/minecraft/client/renderer/blockentity/BlockEntityRendererProvider.java", """
            package net.minecraft.client.renderer.blockentity;
            public interface BlockEntityRendererProvider<T extends net.minecraft.world.level.block.entity.BlockEntity> {
                class Context {
                    public BlockEntityRenderDispatcher getBlockEntityRenderDispatcher() { return null; }
                    public Object bakeLayer(Object loc) { return null; }
                    public Object getFont() { return null; }
                }
            }
        """)
        put(api, "net/minecraft/world/level/block/entity/SignBlockEntity.java",
            "package net.minecraft.world.level.block.entity; public class SignBlockEntity extends Board {}")
        put(api, "net/minecraft/world/level/block/state/properties/WoodType.java",
            "package net.minecraft.world.level.block.state.properties; public class WoodType { public static final WoodType SPRUCE = new WoodType(); }")
        put(api, "net/minecraft/client/model/geom/ModelLayers.java",
            "package net.minecraft.client.model.geom; public class ModelLayers { public static Object createSignModelName(Object w) { return null; } public static Object createHangingSignModelName(Object w) { return null; } }")
        put(api, "net/minecraft/client/renderer/blockentity/SignRenderer.java", """
            package net.minecraft.client.renderer.blockentity;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.world.level.block.entity.SignBlockEntity;
            public class SignRenderer implements BlockEntityRenderer<SignBlockEntity> {
                public SignRenderer(BlockEntityRendererProvider.Context ctx) {}
                @Override public void render(SignBlockEntity sign, float partialTick, PoseStack poseStack, MultiBufferSource buffer, int light, int overlay) {}
                public static final class SignModel { public SignModel(Object part) {} }
            }
        """)
        put(api, "net/minecraft/client/renderer/blockentity/HangingSignRenderer.java", """
            package net.minecraft.client.renderer.blockentity;
            public class HangingSignRenderer extends SignRenderer {
                public HangingSignRenderer(BlockEntityRendererProvider.Context ctx) { super(ctx); }
                public static final class HangingSignModel { public HangingSignModel(Object part) {} }
            }
        """)
        val res = run(root, api)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val out = root.resolve("src/main/java/example/BoardRenderer.java").readText()
        val pkg = "com.modporter.generated.example.v2612.client.render"
        assertTrue(out.contains("extends $pkg.LegacySignRenderer"), out)
        assertTrue(out.contains("extends $pkg.LegacyHangingSignRenderer"), out)
        assertTrue(out.contains("$pkg.LegacySignRenderer.SignModel"), out)
        assertTrue(out.contains("$pkg.LegacyHangingSignRenderer.HangingSignModel"), out)
        assertTrue(out.contains("ModelLayers.createStandingSignModelName(WoodType.SPRUCE)"), out)
        assertTrue(out.contains("ModelLayers.createHangingSignModelName(WoodType.SPRUCE, net.minecraft.world.level.block.HangingSignBlock.Attachment.CEILING)"), out)
        assertTrue(out.contains("ctx.font();"), out)
        assertTrue(root.resolve("src/main/java/${pkg.replace('.', '/')}/LegacySignRenderer.java").toFile().isFile())
        val hangingTemplate = root.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyHangingSignRenderer.java").readText()
        assertTrue(hangingTemplate.contains("hangingSignModels"), hangingTemplate)
        assertTrue(hangingTemplate.contains("model.evaluateVisibleParts(state);"), hangingTemplate)
        assertTrue(hangingTemplate.contains("Sheets.getHangingSignSprite(woodType)"), hangingTemplate)
        val signTemplate = root.resolve("src/main/java/${pkg.replace('.', '/')}/LegacySignRenderer.java").readText()
        assertTrue(signTemplate.contains("this.signModels.computeIfAbsent("), signTemplate)
        assertTrue(signTemplate.contains("this.getSignSprite(woodType)"), signTemplate)
    }

    @Test fun `provably unregistered unreferenced builtin_entity item models are skipped while registered referenced and dynamic cases fail closed`() {
        fun setup(name: String, extraReg: String = "", bladeModel: String = """{"parent":"minecraft:item/generated"}"""): Pair<Path, Path> {
            val (root, api) = fixture(name)
            itemApi(api)
            put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = new Object(); }")
            put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> { public static <T> TagKey<T> create(Object registry, Object id) { return null; } }")
            put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
                package net.neoforged.neoforge.registries;
                import java.util.function.Supplier;
                public class DeferredRegister<T> {
                    public static <T> DeferredRegister<T> create(Object registry, String modid) { return new DeferredRegister<>(); }
                    public <I extends T> Object register(String name, Supplier<? extends I> sup) { return null; }
                }
            """)
            put(root, "src/main/java/example/ModMain.java", """
                package example;
                public class ModMain { public static final String MOD_ID = "example"; }
            """)
            put(root, "src/main/java/example/ModItems.java", """
                package example;
                import net.minecraft.core.registries.Registries;
                import net.minecraft.tags.TagKey;
                import net.minecraft.world.item.Item;
                import net.neoforged.neoforge.registries.DeferredRegister;
                public class ModItems {
                    public static final TagKey<Item> SOME_TAG = TagKey.create(Registries.ITEM, null);
                    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, ModMain.MOD_ID);
                    public static final Object BLADE = ITEMS.register("blade", () -> new Item(new Item.Properties()));
                    public static final Object GEM = helper("helper_gem");
                    private static Object helper(String name) {
                        return ITEMS.register(name, () -> new Item(new Item.Properties()));
                    }
                    $extraReg
                }
            """)
            put(root, "src/main/resources/assets/example/models/item/blade.json", bladeModel)
            put(root, "src/main/resources/assets/example/models/item/orphan_shield.json",
                """{"parent":"builtin/entity","overrides":[{"predicate":{"blocking":1},"model":"example:item/orphan_shield_blocking"}]}""")
            put(root, "src/main/resources/assets/example/models/item/orphan_shield_blocking.json",
                """{"parent":"builtin/entity"}""")
            return root to api
        }

        fun runBoth(root: Path, api: Path): Triple<com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels, com.modporter.core.pipeline.PassResult, com.modporter.core.pipeline.PassResult> {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            val legacyItemModels = com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels()
            val visuals = com.modporter.rules.neoforge1211to2612.Neo2612ItemVisuals()
            val apiRes = Neo2612ApiTypesPass(context, { config }, { solver }, legacyItemModels = legacyItemModels).apply(root)
            val resRes = com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context, visuals, legacyItemModels = legacyItemModels).apply(root)
            return Triple(legacyItemModels, apiRes, resRes)
        }

        // 1. Positive: closed-world unregistered unreferenced orphan builtin/entity models are skipped.
        val (okRoot, okApi) = setup("orphan-ok")
        val (okModels, okApiRes, okRes) = runBoth(okRoot, okApi)
        assertEquals(setOf("blade", "helper_gem"), okModels.provenRegisteredItems)
        assertTrue(okApiRes.errors.isEmpty(), okApiRes.errors.joinToString())
        assertTrue(okRes.errors.isEmpty(), okRes.errors.joinToString())
        assertTrue(okRoot.resolve("src/main/resources/assets/example/items/blade.json").exists())
        assertFalse(okRoot.resolve("src/main/resources/assets/example/items/orphan_shield.json").exists())
        assertFalse(okRoot.resolve("src/main/resources/assets/example/items/orphan_shield_blocking.json").exists())
        assertTrue(okRes.notes.any { it.section == "Orphan item models" }, okRes.notes.joinToString())

        // 2. Negative: registered item using builtin/entity fails closed.
        val (regRoot, regApi) = setup("orphan-registered", bladeModel = """{"parent":"builtin/entity"}""")
        val (_, regApiRes, regRes) = runBoth(regRoot, regApi)
        assertTrue(regApiRes.errors.isEmpty(), regApiRes.errors.joinToString())
        assertTrue(regRes.errors.any { "Special item renderer requires an explicit target definition" in it && "blade.json" in it }, regRes.errors.joinToString())

        // 3. Negative: orphan builtin/entity model referenced by a registered item fails closed.
        val (refRoot, refApi) = setup("orphan-referenced", bladeModel = """{"parent":"example:item/orphan_shield_blocking"}""")
        val (_, refApiRes, refRes) = runBoth(refRoot, refApi)
        assertTrue(refApiRes.errors.isEmpty(), refApiRes.errors.joinToString())
        assertTrue(refRes.errors.any {
            ("inherits a special item renderer" in it && "blade.json" in it) ||
                ("Special item renderer requires an explicit target definition" in it && "orphan_shield_blocking.json" in it)
        }, refRes.errors.joinToString())

        // 4. Negative: dynamic item registration invalidates closed-world proof and fails closed.
        val (dynRoot, dynApi) = setup("orphan-dynamic", extraReg = """static void extra(String prefix) { ITEMS.register(prefix + "_item", () -> new Item(new Item.Properties())); }""")
        val (dynModels, dynApiRes, dynRes) = runBoth(dynRoot, dynApi)
        assertNull(dynModels.provenRegisteredItems)
        assertTrue(dynApiRes.errors.isEmpty(), dynApiRes.errors.joinToString())
        assertTrue(dynRes.errors.any { "Special item renderer requires an explicit target definition" in it }, dynRes.errors.joinToString())
    }
}
