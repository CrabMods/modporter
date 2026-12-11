package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612AccessWidenings
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyScreenInput
import com.modporter.rules.neoforge1211to2612.Neo2612RenderContracts
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA20ContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runPass(project: Path, api: Map<String, String>, widenings: Neo2612AccessWidenings = Neo2612AccessWidenings()) {
        val stubs = temp.resolve("stubs-${project.fileName}").createDirectories()
        api.forEach { (k, v) -> put(stubs, k, v) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, widenings = widenings).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
    }

    @Test fun `batch A20 emits LegacyVirtualBlockEntities, SKY_RENDERER_AT for VertexBuffer, and RandomPatch support for unused import`() {
        val project = temp.resolve("proj-a20-gen").createDirectories()
        val widenings = Neo2612AccessWidenings()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/java/example/RenderOnly.java", """
            package example;
            import com.mojang.blaze3d.vertex.VertexBuffer;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
            public class RenderOnly {
                static void vbo() { VertexBuffer.unbind(); }
                static void draw(BlockEntityRenderer<Object> r) { r.render(null, 0f, null, null, 0, 0); }
            }
        """)
        put(project, "src/main/java/example/ImportOnlyFeature.java", """
            package example;
            import net.minecraft.world.level.levelgen.feature.configurations.RandomPatchConfiguration;
            public class ImportOnlyFeature {}
        """)

        runPass(project, mapOf(
            "com/mojang/blaze3d/vertex/VertexBuffer.java" to "package com.mojang.blaze3d.vertex; public class VertexBuffer { public static void unbind() {} }",
            "net/minecraft/client/renderer/blockentity/BlockEntityRenderer.java" to "package net.minecraft.client.renderer.blockentity; public interface BlockEntityRenderer<T> { void render(T be, float pt, Object pose, Object buf, int light, int overlay); }",
            "net/minecraft/world/level/levelgen/feature/configurations/RandomPatchConfiguration.java" to "package net.minecraft.world.level.levelgen.feature.configurations; public class RandomPatchConfiguration {}"
        ), widenings)

        val genRoot = project.resolve("src/main/java/com/modporter/generated/example/v2612")
        assertTrue(genRoot.resolve("client/render/LegacyBlockEntityRenderer.java").exists())
        assertTrue(genRoot.resolve("client/render/LegacyVirtualBlockEntities.java").exists())
        assertTrue(genRoot.resolve("client/LegacyVertexBuffer.java").exists())
        assertTrue(genRoot.resolve("worldgen/LegacyRandomPatchConfiguration.java").exists())
        assertTrue(widenings.entries(project).any { it.line == "public net.minecraft.client.renderer.LevelRenderer skyRenderer" })
    }

    @Test fun `batch A20 widens SKY_RENDERER_AT on VertexBuffer import, retires ModRecipeBookCategories, and rewrites getOcclusionShape calls and legacy screen input`() {
        val project = temp.resolve("proj-a20-rules").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/java/com/modporter/generated/example/compat/ModRecipeBookCategories.java", """
            package com.modporter.generated.example.compat;
            import net.minecraft.client.RecipeBookCategories;
            import net.minecraft.world.item.crafting.CraftingBookCategory;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.neoforge.client.event.RegisterRecipeBookCategoriesEvent;
            public final class ModRecipeBookCategories {
                private ModRecipeBookCategories() {}
                public static void register(IEventBus modEventBus) { modEventBus.addListener(ModRecipeBookCategories::registerRecipeCategories); }
                public static void registerRecipeCategories(RegisterRecipeBookCategoriesEvent event) { event.registerRecipeCategoryFinder(null, r -> fromCraftingCategory(CraftingBookCategory.MISC)); }
                private static RecipeBookCategories fromCraftingCategory(CraftingBookCategory c) { return RecipeBookCategories.CRAFTING_MISC; }
            }
        """)
        put(project, "src/main/java/example/CanopyBlock.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.phys.shapes.VoxelShape;
            public class CanopyBlock extends Block {
                public VoxelShape getShape(BlockState s, BlockGetter g, BlockPos p, Object ctx) { return getOcclusionShape(s, g, p); }
                @Override public VoxelShape getOcclusionShape(BlockState s, BlockGetter g, BlockPos p) { return null; }
            }
        """)
        put(project, "src/main/java/example/HelperBehavior.java", """
            package example;
            import net.minecraft.client.gui.components.events.GuiEventListener;
            public interface HelperBehavior {
                default boolean charTyped(GuiEventListener target, char codePoint, int modifiers) { return target.charTyped(codePoint, modifiers); }
            }
        """)
        put(project, "src/main/java/example/MyScreen.java", """
            package example;
            import net.minecraft.client.gui.components.events.GuiEventListener;
            public class MyScreen implements GuiEventListener, HelperBehavior {
                @Override public boolean charTyped(char codePoint, int modifiers) {
                    return HelperBehavior.super.charTyped(this, codePoint, modifiers) || GuiEventListener.super.charTyped(codePoint, modifiers);
                }
            }
        """)
        put(project, "src/main/java/example/SkyUser.java", """
            package example;
            import com.mojang.blaze3d.vertex.VertexBuffer;
            public class SkyUser { static void clear() { VertexBuffer.unbind(); } }
        """)

        runPass(project, mapOf(
            "com/mojang/blaze3d/vertex/VertexBuffer.java" to "package com.mojang.blaze3d.vertex; public class VertexBuffer { public static void unbind() {} }",
            "net/minecraft/client/RecipeBookCategories.java" to "package net.minecraft.client; public enum RecipeBookCategories { CRAFTING_MISC }",
            "net/minecraft/world/item/crafting/CraftingBookCategory.java" to "package net.minecraft.world.item.crafting; public enum CraftingBookCategory { MISC }",
            "net/neoforged/bus/api/IEventBus.java" to "package net.neoforged.bus.api; public interface IEventBus { void addListener(Object o); }",
            "net/neoforged/neoforge/client/event/RegisterRecipeBookCategoriesEvent.java" to "package net.neoforged.neoforge.client.event; public class RegisterRecipeBookCategoriesEvent { public void registerRecipeCategoryFinder(Object a, Object b) {} }",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/world/level/BlockGetter.java" to "package net.minecraft.world.level; public interface BlockGetter {}",
            "net/minecraft/world/level/block/state/BlockBehaviour.java" to "package net.minecraft.world.level.block.state; import net.minecraft.core.BlockPos; import net.minecraft.world.level.BlockGetter; import net.minecraft.world.phys.shapes.VoxelShape; public class BlockBehaviour { public VoxelShape getOcclusionShape(BlockState s, BlockGetter g, BlockPos p) { return null; } }",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {}",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/phys/shapes/VoxelShape.java" to "package net.minecraft.world.phys.shapes; public class VoxelShape {}",
            "net/minecraft/client/gui/components/events/GuiEventListener.java" to "package net.minecraft.client.gui.components.events; public interface GuiEventListener { default boolean charTyped(char codePoint, int modifiers) { return false; } }"
        ))

        val compat = project.resolve("src/main/java/com/modporter/generated/example/compat/ModRecipeBookCategories.java").readText()
        assertFalse(compat.contains("RegisterRecipeBookCategoriesEvent"), compat)
        assertTrue(compat.contains("public static void register(IEventBus modEventBus)"), compat)

        val canopy = project.resolve("src/main/java/example/CanopyBlock.java").readText()
        assertTrue(canopy.contains("return getOcclusionShape(s);"), canopy)

        val helper = project.resolve("src/main/java/example/HelperBehavior.java").readText()
        assertTrue(helper.contains("target.charTyped(com.modporter.generated.example.v2612.client.input.LegacyCharacterModifiers.event(codePoint, modifiers))"), helper)

        val screen = project.resolve("src/main/java/example/MyScreen.java").readText()
        assertTrue(screen.contains("charTyped(net.minecraft.client.input.CharacterEvent"), screen)
        assertTrue(screen.contains("char codePoint = (char) modporterInput.codepoint();"), screen)
        assertTrue(screen.contains("LegacyCharacterModifiers.modifiers(modporterInput)"), screen)
        assertTrue(screen.contains("HelperBehavior.super.charTyped(this, codePoint, modifiers)"), screen)
        assertTrue(screen.contains("GuiEventListener.super.charTyped(modporterInput)"), screen)
    }
}
