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
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Item rendering through a locally held 1.21.1 ItemRenderer inside a migrated block entity renderer (Create's depot shape). */
class Neo2612BakedItemConsumersTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun renderer(read: String) = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
        import net.minecraft.client.renderer.entity.ItemRenderer;
        import net.minecraft.client.resources.model.BakedModel;
        import net.minecraft.world.item.ItemDisplayContext;
        import net.minecraft.world.item.ItemStack;
        public class DepotRenderer implements BlockEntityRenderer<Depot> {
            @Override
            public void render(Depot depot, float partialTicks, PoseStack poseStack, MultiBufferSource buffer, int light, int overlay) {
                ItemStack stack = depot.stack();
                ItemRenderer itemRenderer = Minecraft.getInstance().getItemRenderer();
                $read
            }
        }
    """

    private fun project(name: String, read: String): Path {
        val root = temp.resolve(name).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/DepotRenderer.java", renderer(read))
        put(root, "src/main/java/example/Depot.java", """
            package example;
            public class Depot extends net.minecraft.world.level.block.entity.BlockEntity { public net.minecraft.world.item.ItemStack stack() { return null; } }
        """)
        put(root, "src/main/resources/assets/example/blockstates/depot.json", """{"variants": {"": {"model": "example:block/depot"}}}""")
        put(root, "src/main/resources/assets/example/models/block/depot.json", """{"parent": "minecraft:block/cube_all", "textures": {"all": "example:block/depot"}}""")
        return root
    }

    private fun api(): Path {
        val api = temp.resolve("api")
        mapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack { public void scale(float x, float y, float z) {} }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/ItemDisplayContext.java" to "package net.minecraft.world.item; public enum ItemDisplayContext { NONE, FIXED }",
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity { public net.minecraft.world.level.Level getLevel() { return null; } }",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
            "net/minecraft/client/resources/model/BakedModel.java" to "package net.minecraft.client.resources.model; public interface BakedModel { boolean isGui3d(); boolean usesBlockLight(); }",
            "net/minecraft/client/renderer/entity/ItemRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                import net.minecraft.world.item.*;
                public class ItemRenderer {
                    public net.minecraft.client.resources.model.BakedModel getModel(ItemStack stack, net.minecraft.world.level.Level level,
                        net.minecraft.world.entity.LivingEntity entity, int seed) { return null; }
                    public void render(ItemStack stack, ItemDisplayContext context, boolean leftHand, com.mojang.blaze3d.vertex.PoseStack pose,
                        net.minecraft.client.renderer.MultiBufferSource buffers, int light, int overlay, net.minecraft.client.resources.model.BakedModel model) {}
                }
            """,
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                public class Minecraft {
                    public static Minecraft getInstance() { return null; }
                    public net.minecraft.client.renderer.entity.ItemRenderer getItemRenderer() { return null; }
                }
            """,
            "net/minecraft/client/renderer/blockentity/BlockEntityRenderer.java" to """
                package net.minecraft.client.renderer.blockentity;
                public interface BlockEntityRenderer<T extends net.minecraft.world.level.block.entity.BlockEntity> {
                    void render(T blockEntity, float partialTick, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light, int overlay);
                }
            """
        ).forEach { (path, code) -> put(api, path, code) }
        return api
    }

    private fun run(root: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
    }

    @Test fun `a held item renderer drawing the model it resolved for the stack ports onto the legacy item consumers`() {
        val root = project("depot", """
            BakedModel bakedModel = itemRenderer.getModel(stack, null, null, 0);
            boolean blockItem = bakedModel.isGui3d();
            poseStack.scale(blockItem ? .5f : .375f, blockItem ? .5f : .375f, blockItem ? .5f : .375f);
            itemRenderer.render(stack, ItemDisplayContext.FIXED, false, poseStack, buffer, light, overlay, bakedModel);
        """)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/DepotRenderer.java").readText()
        val pkg = "com.modporter.generated.example.v2612.client.model"
        assertTrue(output.contains("implements com.modporter.generated.example.v2612.client.render.LegacyBlockEntityRenderer<Depot>"), output)
        assertFalse(output.contains("itemRenderer"), output)
        assertTrue(output.contains("bakedModel = $pkg.LegacyBakedModels.itemModelForRender(stack, null, null, 0);"), output)
        assertTrue(output.contains("$pkg.LegacyBlockRenderer.render(stack, ItemDisplayContext.FIXED, false, poseStack, buffer, light, overlay, bakedModel);"), output)
        assertTrue(result.notes.any { it.text.contains("isGui3d() read of such an item answers the 26.1.2 model depth") }, result.notes.joinToString())
        val models = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyBakedModels.java").readText()
        assertTrue(models.contains("getModelBoundingBox().getZsize() > 0.0625F"), models)
    }

    @Test fun `a held item renderer whose model gui3d query is direct stays with the block entity renderer family`() {
        val root = project("direct", """
            if (itemRenderer.getModel(stack, depot.getLevel(), null, 0).isGui3d()) poseStack.scale(.5f, .5f, .5f);
        """)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/DepotRenderer.java").readText()
        assertTrue(output.contains("LegacyItemRenderer itemRenderer = com.modporter.generated.example.v2612.client.render.LegacyItemRenderer.instance();"), output)
        assertTrue(output.contains("itemRenderer.getModel(stack, depot.getLevel(), null, 0).isGui3d()"), output)
    }
}
