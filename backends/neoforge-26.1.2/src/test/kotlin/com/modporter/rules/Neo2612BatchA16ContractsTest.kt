package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612Resolution
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA16ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, rel: String, text: String): Path =
        root.resolve(rel).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runApiPass(root: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }, mixins = Neo2612GeneratedMixins()).apply(root)
    }

    @Test
    fun `unwrapReferenceDecl handles F-bounded generic receivers without exponential recursion`() {
        val root = temp.resolve("fbound").createDirectories()
        val src = put(root, "src/main/java/example/FBoundUse.java", """
            package example;
            public class FBoundUse {
                public interface Self<T extends Self<T>> {
                    T self();
                    Self<?> parent();
                }
                public void check(Self<?> node) {
                    node.self().parent();
                }
            }
        """)
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
        val cu = com.github.javaparser.JavaParser(config).parse(src).result.orElseThrow()
        val call = cu.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).first { it.nameAsString == "parent" }
        val decl = Neo2612Resolution.unwrapReferenceDecl(call.scope.get(), solver)
        assertNotNull(decl)
        assertEquals("example.FBoundUse.Self", decl.qualifiedName)
    }

    @Test
    fun `getGuiGraphics pose alias migrates unused Matrix4f and innerFill callers cleanly`() {
        val root = temp.resolve("gfx-pose").createDirectories()
        val api = temp.resolve("gfx-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "org/joml/Matrix4f.java", "package org.joml; public class Matrix4f {}")
        put(api, "com/mojang/blaze3d/vertex/PoseStack.java", """
            package com.mojang.blaze3d.vertex;
            public class PoseStack {
                public static class Pose { public org.joml.Matrix4f pose() { return new org.joml.Matrix4f(); } }
                public void pushPose() {}
                public void popPose() {}
                public void translate(float x, float y, float z) {}
                public void translate(double x, double y, double z) {}
                public Pose last() { return new Pose(); }
            }
        """)
        put(api, "net/minecraft/client/gui/GuiGraphics.java", """
            package net.minecraft.client.gui;
            public class GuiGraphics {
                public com.mojang.blaze3d.vertex.PoseStack pose() { return new com.mojang.blaze3d.vertex.PoseStack(); }
                public void fill(int x1, int y1, int x2, int y2, int c) {}
            }
        """)
        put(api, "com/mojang/blaze3d/vertex/VertexConsumer.java", "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}")
        put(api, "com/mojang/blaze3d/vertex/BufferBuilder.java", "package com.mojang.blaze3d.vertex; public class BufferBuilder implements VertexConsumer { public Object buildOrThrow() { return null; } }")
        put(api, "com/mojang/blaze3d/vertex/BufferUploader.java", "package com.mojang.blaze3d.vertex; public class BufferUploader { public static void drawWithShader(Object o) {} }")
        put(api, "com/mojang/blaze3d/vertex/VertexFormat.java", "package com.mojang.blaze3d.vertex; public class VertexFormat { public enum Mode { QUADS } }")
        put(api, "com/mojang/blaze3d/vertex/DefaultVertexFormat.java", "package com.mojang.blaze3d.vertex; public class DefaultVertexFormat { public static final Object POSITION_COLOR = new Object(); }")
        put(api, "net/neoforged/neoforge/client/event/RenderGuiLayerEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RenderGuiLayerEvent {
                public net.minecraft.client.gui.GuiGraphics getGuiGraphics() { return null; }
            }
        """)
        val events = put(root, "src/main/java/example/GuiEvents.java", """
            package example;
            import com.mojang.blaze3d.vertex.BufferUploader;
            import com.mojang.blaze3d.vertex.DefaultVertexFormat;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexFormat;
            import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
            import org.joml.Matrix4f;
            public class GuiEvents {
                public static void renderOverlay(RenderGuiLayerEvent event) {
                    PoseStack poseStack = event.getGuiGraphics().pose();
                    poseStack.pushPose();
                    poseStack.translate(0, 0, 10);
                    Matrix4f unused = poseStack.last().pose();
                    event.getGuiGraphics().fill(0, 0, 10, 10, 0xFFFFFFFF);
                    poseStack.popPose();
                }
                public static void renderBlack(RenderGuiLayerEvent event) {
                    PoseStack poseStack = event.getGuiGraphics().pose();
                    poseStack.pushPose();
                    poseStack.translate(0, 0, 10);
                    Matrix4f matrix4f = poseStack.last().pose();
                    innerFill(matrix4f, 0, 0, 10, 10, 0xFF000000);
                    poseStack.popPose();
                }
                public static void innerFill(Matrix4f m, int x1, int y1, int x2, int y2, int c) {
                    // VertexFormat.Mode.QUADS DefaultVertexFormat.POSITION_COLOR
                    BufferUploader.drawWithShader(null);
                }
            }
        """)
        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val out = events.readText()
        assertTrue(out.contains("Matrix3x2fStack"), out)
        assertFalse(out.contains("last()"), out)
        assertFalse(out.contains("unused"), out)
        assertTrue(out.contains("innerFill(event.getGuiGraphics(), 0, 0, 10, 10, 0xFF000000)"), out)
    }

    @Test
    fun `Tuple, Optional ifPresent, Stream map, and RecipeManager byKey prove level getResultItemInLevel`() {
        val root = temp.resolve("tuple-bykey").createDirectories()
        val api = temp.resolve("tuple-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\n[[mods]]\nmodId=\"example\"\n")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public class HolderLookup { public interface Provider {} }")
        put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final Object ITEM = new Object(); }")
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", "package net.neoforged.neoforge.registries; public class DeferredRegister<T> { public static <T> DeferredRegister<T> createItems(String modid) { return new DeferredRegister<>(); } }")
        put(api, "net/minecraft/util/Tuple.java", "package net.minecraft.util; public class Tuple<A, B> { public Tuple(A a, B b) {} public A getA() { return null; } public B getB() { return null; } }")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public ItemStack(net.minecraft.world.item.Item i) {} }")
        put(api, "net/minecraft/world/item/crafting/Recipe.java", "package net.minecraft.world.item.crafting; public interface Recipe<T> { net.minecraft.world.item.ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider p); }")
        put(api, "net/minecraft/world/item/crafting/RecipeHolder.java", "package net.minecraft.world.item.crafting; public record RecipeHolder<T extends Recipe<?>>(Object id, T value) {}")
        put(api, "net/minecraft/world/item/crafting/RecipeManager.java", "package net.minecraft.world.item.crafting; public class RecipeManager { public java.util.Optional<RecipeHolder<?>> byKey(net.minecraft.resources.ResourceLocation k) { return java.util.Optional.empty(); } }")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level { public net.minecraft.world.item.crafting.RecipeManager getRecipeManager() { return null; } public net.minecraft.core.HolderLookup.Provider registryAccess() { return null; } }")
        put(api, "net/minecraft/client/multiplayer/ClientLevel.java", "package net.minecraft.client.multiplayer; public class ClientLevel extends net.minecraft.world.level.Level {}")
        put(api, "net/minecraft/client/Minecraft.java", "package net.minecraft.client; public class Minecraft { public net.minecraft.client.multiplayer.ClientLevel level; public static Minecraft getInstance() { return null; } }")

        put(root, "src/main/java/example/ModItems.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModItems {
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.createItems("example");
            }
        """)
        val grid = put(root, "src/main/java/example/JournalView.java", """
            package example;
            import java.util.*;
            import net.minecraft.client.Minecraft;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.util.Tuple;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.crafting.*;
            public class JournalView {
                private final List<Tuple<Item, Recipe<?>>> recipes = new ArrayList<>();
                public JournalView(ResourceLocation key, Item item) {
                    Optional<? extends Recipe<?>> recipe = Minecraft.getInstance().level.getRecipeManager().byKey(key).map(RecipeHolder::value);
                    recipe.ifPresent(r -> recipes.add(new Tuple<>(item, r)));
                }
                public List<Grid> build() {
                    return recipes.stream().map(r -> new Grid(r.getB())).toList();
                }
                public static class Grid {
                    private final ItemStack output;
                    public Grid(Recipe<?> recipe) {
                        this.output = Minecraft.getInstance().level != null
                            ? recipe.getResultItem(Minecraft.getInstance().level.registryAccess())
                            : new ItemStack(new Item());
                    }
                }
            }
        """)
        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val out = grid.readText()
        assertTrue(out.contains("LegacyRecipeResults.getResultItemInLevel(recipe, Minecraft.getInstance().level)"), out)
    }

    @Test
    fun `moon_phases sheet 4x2 slice migrates to celestial moon phase sprites and passes vanilla literal check`() {
        val root = temp.resolve("moon-slice").createDirectories()
        val api = temp.resolve("moon-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return new ResourceLocation(); } }")
        put(api, "com/mojang/blaze3d/systems/RenderSystem.java", "package com.mojang.blaze3d.systems; public class RenderSystem { public static void setShaderTexture(int unit, net.minecraft.resources.ResourceLocation tex) {} }")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level { public int getMoonPhase() { return 0; } }")
        val sky = put(root, "src/main/java/example/CustomSky.java", """
            package example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.Level;
            public class CustomSky {
                private static final ResourceLocation MOON_LOCATION = ResourceLocation.parse("textures/environment/moon_phases.png");
                public float draw(Level level) {
                    RenderSystem.setShaderTexture(0, MOON_LOCATION);
                    int moonPhase = level.getMoonPhase();
                    int textureX = moonPhase % 4;
                    int textureY = moonPhase / 4 % 2;
                    float uLeft = (float) (textureX) / 4.0F;
                    float vDown = (float) (textureY) / 2.0F;
                    float uRight = (float) (textureX + 1) / 4.0F;
                    float vUp = (float) (textureY + 1) / 2.0F;
                    return uLeft + vDown + uRight + vUp;
                }
            }
        """)
        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val out = sky.readText()
        assertFalse(out.contains("moon_phases.png"), out)
        assertTrue(out.contains("MoonPhase.values()[Math.floorMod(moonPhase, net.minecraft.world.level.MoonPhase.COUNT)].getSerializedName()"), out)
        assertTrue(out.contains("float uLeft = 0.0F;"), out)
        assertTrue(out.contains("float uRight = 1.0F;"), out)
    }
}
