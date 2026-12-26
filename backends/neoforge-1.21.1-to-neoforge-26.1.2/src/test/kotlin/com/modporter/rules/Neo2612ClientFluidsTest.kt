package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612SourceSets
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ClientFluidsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun api(): Path = temp.resolve("api").also { api ->
        if (api.exists()) return@also
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to """
                package net.minecraft.resources;
                public final class ResourceLocation { public static ResourceLocation fromNamespaceAndPath(String a, String b) { return null; }
                    public static ResourceLocation withDefaultNamespace(String p) { return null; } public static ResourceLocation parse(String p) { return null; } }
            """,
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/world/level/LevelHeightAccessor.java" to "package net.minecraft.world.level; public interface LevelHeightAccessor { int getHeight(); }",
            "net/minecraft/world/level/BlockGetter.java" to """
                package net.minecraft.world.level;
                public interface BlockGetter extends LevelHeightAccessor { net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos); }
            """,
            "net/minecraft/world/level/BlockAndTintGetter.java" to """
                package net.minecraft.world.level;
                public interface BlockAndTintGetter extends BlockGetter { int getBlockTint(net.minecraft.core.BlockPos pos, Object resolver); }
            """,
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/material/Fluid.java" to "package net.minecraft.world.level.material; public class Fluid { public FluidState defaultFluidState() { return null; } }",
            "net/minecraft/world/level/material/FluidState.java" to "package net.minecraft.world.level.material; public class FluidState { public Fluid getType() { return null; } }",
            "net/neoforged/neoforge/fluids/FluidStack.java" to "package net.neoforged.neoforge.fluids; public class FluidStack { public net.minecraft.world.level.material.Fluid getFluid() { return null; } }",
            "net/neoforged/neoforge/fluids/FluidType.java" to """
                package net.neoforged.neoforge.fluids;
                public class FluidType { public FluidType(Object properties) {}
                    public void initializeClient(java.util.function.Consumer<net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions> consumer) {} }
            """,
            "net/neoforged/neoforge/client/extensions/common/IClientFluidTypeExtensions.java" to """
                package net.neoforged.neoforge.client.extensions.common;
                import net.minecraft.core.BlockPos;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.level.BlockAndTintGetter;
                import net.minecraft.world.level.material.Fluid;
                import net.minecraft.world.level.material.FluidState;
                import net.neoforged.neoforge.fluids.FluidStack;
                public interface IClientFluidTypeExtensions {
                    IClientFluidTypeExtensions DEFAULT = new IClientFluidTypeExtensions() {};
                    static IClientFluidTypeExtensions of(FluidState state) { return DEFAULT; }
                    static IClientFluidTypeExtensions of(Fluid fluid) { return DEFAULT; }
                    static IClientFluidTypeExtensions of(net.neoforged.neoforge.fluids.FluidType type) { return DEFAULT; }
                    default int getTintColor() { return -1; }
                    default ResourceLocation getStillTexture() { return null; }
                    default ResourceLocation getFlowingTexture() { return null; }
                    default ResourceLocation getOverlayTexture() { return null; }
                    default ResourceLocation getStillTexture(FluidState state, BlockAndTintGetter getter, BlockPos pos) { return null; }
                    default int getTintColor(FluidState state, BlockAndTintGetter getter, BlockPos pos) { return -1; }
                    default int getTintColor(FluidStack stack) { return -1; }
                    default ResourceLocation getStillTexture(FluidStack stack) { return null; }
                    default org.joml.Vector3f modifyFogColor(Object camera, float partialTick, Object level, int renderDistance, float darken, org.joml.Vector3f color) { return color; }
                    default void modifyFogRender(Object camera, net.minecraft.client.renderer.FogRenderer.FogMode mode, float renderDistance, float partialTick,
                        float nearDistance, float farDistance, com.mojang.blaze3d.shaders.FogShape shape) {}
                }
            """,
            "org/joml/Vector3f.java" to "package org.joml; public class Vector3f {}",
            "org/slf4j/Logger.java" to "package org.slf4j; public interface Logger { void warn(String message); void warn(String message, Object argument); }",
            "com/mojang/blaze3d/shaders/FogShape.java" to "package com.mojang.blaze3d.shaders; public enum FogShape { SPHERE, CYLINDER }",
            "com/mojang/blaze3d/systems/RenderSystem.java" to """
                package com.mojang.blaze3d.systems;
                public class RenderSystem { public static void setShaderFogStart(float v) {} public static void setShaderFogEnd(float v) {}
                    public static void setShaderFogShape(com.mojang.blaze3d.shaders.FogShape s) {} public static float getShaderFogEnd() { return 0; } }
            """,
            "net/minecraft/client/renderer/FogRenderer.java" to "package net.minecraft.client.renderer; public class FogRenderer { public enum FogMode { FOG_SKY, FOG_TERRAIN } }",
            "net/minecraft/client/renderer/texture/TextureAtlasSprite.java" to """
                package net.minecraft.client.renderer.texture;
                public class TextureAtlasSprite { public com.mojang.blaze3d.vertex.VertexConsumer wrap(com.mojang.blaze3d.vertex.VertexConsumer buffer) { return buffer; } }
            """,
            "net/minecraft/client/renderer/texture/TextureAtlas.java" to """
                package net.minecraft.client.renderer.texture;
                public class TextureAtlas { public static final net.minecraft.resources.ResourceLocation LOCATION_BLOCKS = null;
                    public static final net.minecraft.resources.ResourceLocation LOCATION_PARTICLES = null; }
            """,
            "net/minecraft/world/inventory/InventoryMenu.java" to """
                package net.minecraft.world.inventory;
                public class InventoryMenu { public static final net.minecraft.resources.ResourceLocation BLOCK_ATLAS = null;
                    public static final net.minecraft.resources.ResourceLocation EMPTY_ARMOR_SLOT_HELMET = null, EMPTY_ARMOR_SLOT_BOOTS = null, EMPTY_ARMOR_SLOT_SHIELD = null; }
            """,
            "net/minecraft/world/inventory/Slot.java" to """
                package net.minecraft.world.inventory;
                public class Slot { public com.mojang.datafixers.util.Pair<net.minecraft.resources.ResourceLocation, net.minecraft.resources.ResourceLocation> getNoItemIcon() { return null; } }
            """,
            "com/mojang/datafixers/util/Pair.java" to "package com.mojang.datafixers.util; public class Pair<F, S> { public static <F, S> Pair<F, S> of(F first, S second) { return null; } }",
            "net/minecraft/client/renderer/entity/EntityRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                public abstract class EntityRenderer<T> { public abstract net.minecraft.resources.ResourceLocation getTextureLocation(T entity); }
            """,
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                public class Minecraft { public static Minecraft getInstance() { return null; }
                    public java.util.function.Function<net.minecraft.resources.ResourceLocation, net.minecraft.client.renderer.texture.TextureAtlasSprite> getTextureAtlas(net.minecraft.resources.ResourceLocation atlas) { return null; } }
            """,
            "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
            "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType { public static RenderType entityCutout(net.minecraft.resources.ResourceLocation texture) { return null; } }",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type); }",
            "net/minecraft/client/resources/model/Material.java" to """
                package net.minecraft.client.resources.model;
                import net.minecraft.resources.ResourceLocation;
                public class Material { public Material(ResourceLocation atlas, ResourceLocation texture) {}
                    public net.minecraft.client.renderer.texture.TextureAtlasSprite sprite() { return null; }
                    public com.mojang.blaze3d.vertex.VertexConsumer buffer(net.minecraft.client.renderer.MultiBufferSource buffers, java.util.function.Function<ResourceLocation, net.minecraft.client.renderer.RenderType> factory) { return null; }
                    public com.mojang.blaze3d.vertex.VertexConsumer buffer(net.minecraft.client.renderer.MultiBufferSource buffers, java.util.function.Function<ResourceLocation, net.minecraft.client.renderer.RenderType> factory, boolean glint) { return null; } }
            """,
            "net/minecraft/client/renderer/LightTexture.java" to """
                package net.minecraft.client.renderer;
                public class LightTexture { public static final int FULL_BRIGHT = 15728880; public static final int FULL_BLOCK = 240;
                    public static int pack(int block, int sky) { return 0; } public static int block(int packed) { return 0; } public static int sky(int packed) { return 0; } }
            """,
            "net/minecraft/util/FastColor.java" to """
                package net.minecraft.util;
                public class FastColor { public static class ARGB32 { public static int red(int c) { return 0; }
                    public static int colorFromFloat(float a, float r, float g, float b) { return 0; } } }
            """,
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
            "net/minecraft/client/renderer/Sheets.java" to "package net.minecraft.client.renderer; public class Sheets { public static net.minecraft.client.resources.model.Material chest() { return null; }\n" +
                "    public static net.minecraft.client.resources.model.Material chooseMaterial(net.minecraft.world.level.block.entity.BlockEntity be, net.minecraft.world.level.block.state.properties.ChestType type, boolean holiday) { return null; }\n" +
                "    public static final net.minecraft.resources.ResourceLocation CHEST_SHEET = null, SHIELD_SHEET = null, BANNER_SHEET = null, BED_SHEET = null, SHULKER_SHEET = null, SIGN_SHEET = null, DECORATED_POT_SHEET = null; }",
            "net/minecraft/world/level/block/state/properties/ChestType.java" to "package net.minecraft.world.level.block.state.properties; public enum ChestType { SINGLE, LEFT, RIGHT }",
            "net/minecraft/client/renderer/blockentity/ChestRenderer.java" to """
                package net.minecraft.client.renderer.blockentity;
                public class ChestRenderer<T> { protected net.minecraft.client.resources.model.Material getMaterial(T blockEntity, net.minecraft.world.level.block.state.properties.ChestType type) { return null; } }
            """
        ).forEach { (path, code) -> put(api, path, code) }
    }

    private val fluidType = """
        package example;
        import java.util.function.Consumer;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.level.BlockAndTintGetter;
        import net.minecraft.world.level.material.FluidState;
        import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
        import net.neoforged.neoforge.fluids.FluidType;
        public class ExampleFluidType extends FluidType {
            private final ResourceLocation still;
            private ResourceLocation flowing;
            private final int tint;
            public ExampleFluidType(Object properties, ResourceLocation still, ResourceLocation flowing, int tint) {
                super(properties);
                this.still = still;
                this.flowing = flowing;
                this.tint = tint;
            }
            @Override
            public void initializeClient(Consumer<IClientFluidTypeExtensions> consumer) {
                super.initializeClient(consumer);
                consumer.accept(new IClientFluidTypeExtensions() {
                    @Override
                    public ResourceLocation getStillTexture() {
                        return still;
                    }
                    @Override
                    public ResourceLocation getFlowingTexture() {
                        return flowing;
                    }
                    @Override
                    public ResourceLocation getOverlayTexture() {
                        return ResourceLocation.withDefaultNamespace("block/water_overlay");
                    }
                    @Override
                    public int getTintColor() {
                        return tint;
                    }
                    @Override
                    public int getTintColor(FluidState state, BlockAndTintGetter getter, BlockPos pos) {
                        return getter.getHeight() > 0 ? tint : 0;
                    }
                    BODY
                });
            }
        }
    """

    private val reader = """
        package example;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.renderer.texture.TextureAtlasSprite;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.inventory.InventoryMenu;
        import net.minecraft.world.level.material.Fluid;
        import net.minecraft.world.level.material.FluidState;
        import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
        public class Reader {
            static TextureAtlasSprite still(Fluid fluid) {
                IClientFluidTypeExtensions extensions = IClientFluidTypeExtensions.of(fluid);
                return Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(extensions.getStillTexture());
            }
            private static TextureAtlasSprite positional(net.minecraft.world.level.BlockAndTintGetter level, BlockPos pos, FluidState state) {
                net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions extensions = net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions.of(state);
                return Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(extensions.getStillTexture(state, level, pos));
            }
        }
    """

    private val renderer = """
        package example;
        import com.mojang.blaze3d.vertex.VertexConsumer;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.RenderType;
        import net.minecraft.client.resources.model.Material;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.inventory.InventoryMenu;
        public class Renderer {
            public static final Material SHELL = new Material(InventoryMenu.BLOCK_ATLAS, ResourceLocation.fromNamespaceAndPath("example", "entity/conduit/shell"));
            VertexConsumer draw(MultiBufferSource buffers, boolean open) {
                return (open ? SHELL : SHELL).buffer(buffers, RenderType::entityCutout);
            }
        }
    """

    private fun project(name: String, sources: Map<String, String>): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=example\n")
        sources.forEach { (path, code) -> put(root, "src/main/java/example/$path", code) }
    }

    private fun run(root: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config))
        Neo2612SourceSets.conventionalJavaRoots(root).forEach { solver.add(JavaParserTypeSolver(it, config)) }
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
    }

    private fun fails(root: Path, text: String) { val errors = run(root).errors.joinToString(); assertTrue(errors.contains(text), errors) }

    private val render = "src/main/java/com/modporter/generated/example/v2612/client/render"
    private val legacy = "com.modporter.generated.example.v2612.client.render.LegacyClientFluidTypeExtensions"

    @Test fun `1_21_1 fluid extensions become FluidModels and readers keep their accessors`() {
        val root = project("accepted", mapOf("ExampleFluidType.java" to fluidType.replace("BODY", ""), "Reader.java" to reader, "Renderer.java" to renderer))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val type = root.resolve("src/main/java/example/ExampleFluidType.java").readText()
        assertTrue(type.contains("import $legacy;"), type)
        assertTrue(type.contains("public void initializeClient(Consumer<LegacyClientFluidTypeExtensions> consumer)"), type)
        assertFalse(type.contains("super.initializeClient(consumer);"), type)
        // The hook overrides the generated LegacyFluidType, which the class now extends.
        assertTrue(Regex("@Override\\s+public void initializeClient").containsMatchIn(type), type)
        assertTrue(type.contains("public class ExampleFluidType extends com.modporter.generated.example.v2612.client.render.LegacyFluidType {"), type)
        assertTrue(type.contains("new LegacyClientFluidTypeExtensions()"), type)
        assertTrue(type.contains("public int getTintColor(FluidState state, net.minecraft.world.level.BlockGetter getter, BlockPos pos)"), type)
        assertFalse(type.contains("import net.minecraft.world.level.BlockAndTintGetter;"), type)
        val models = root.resolve("$render/LegacyFluidModels.java").readText()
        assertTrue(models.contains("if (type instanceof LegacyFluidType source) {"), models)
        assertTrue(models.contains("presentOverlay(legacy.getOverlayTexture())"), models)
        assertTrue(models.contains("LegacyClientFluidTypeExtensions.tint(legacy), LegacyClientFluidTypeExtensions.renderer(legacy)), fluid);"), models)
        assertFalse(models.contains("@DISPATCH@") || models.contains("@LINKED_EXTENSIONS@"), models)
        assertTrue(root.resolve("$render/LegacyFluidType.java").readText().contains("public abstract class LegacyFluidType extends FluidType {"))
        assertTrue(models.contains("@EventBusSubscriber(modid = \"example\", value = Dist.CLIENT)"), models)
        assertTrue(root.resolve("$render/LegacyClientFluidTypeExtensions.java").exists())
        assertFalse(root.resolve("$render/LegacyAtlases.java").readText().contains("@SOURCE_SHA256@"))
        val reads = root.resolve("src/main/java/example/Reader.java").readText()
        assertTrue(reads.contains("com.modporter.generated.example.v2612.client.render.LegacyAtlases.blocks().apply(extensions.getStillTexture())"), reads)
        assertTrue(reads.contains("positional(net.minecraft.world.level.BlockGetter level, BlockPos pos, FluidState state)"), reads)
        assertTrue(reads.contains("LegacyClientFluidTypeExtensions.of(fluid)"), reads)
        val draws = root.resolve("src/main/java/example/Renderer.java").readText()
        assertTrue(draws.contains("import com.modporter.generated.example.v2612.client.render.LegacyMaterials.Material;"), draws)
        assertTrue(draws.contains("new Material(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS, "), draws)
        assertTrue(root.resolve("$render/LegacyMaterials.java").exists())
    }

    @Test fun `library test mod owns model events and calls the library fluid extensions`() {
        val root = temp.resolve("owned-fluid-model")
        put(root, "settings.gradle", "rootProject.name = 'FluidLibrary'")
        put(root, "src/test/java/example/ExampleFluidType.java", fluidType.replace("BODY", ""))
        put(root, "src/test/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[2,)"
            [[mods]]
            modId="testmod"
        """)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val models = root.resolve("src/test/java/com/modporter/generated/testmod/v2612/client/render/LegacyFluidModels.java").readText()
        assertContains(models, "@EventBusSubscriber(modid = \"testmod\", value = Dist.CLIENT)")
        assertContains(models, "import com.modporter.generated.fluidlibrary.v2612.client.render.LegacyFluidType;")
        assertContains(models, "type instanceof LegacyFluidType source && own(type)")
        assertContains(models, "!NAMESPACE.equals(BuiltInRegistries.FLUID.getKey(fluid).getNamespace())")
        assertFalse(root.resolve("src/main/java/com/modporter/generated/fluidlibrary/v2612/client/render/LegacyFluidModels.java").exists())
    }

    @Test fun `chest sheet materials of a ChestRenderer getMaterial override become proven 26_1_2 sprite ids`() {
        val chests = """
            package example;
            import java.util.EnumMap;
            import net.minecraft.client.renderer.Sheets;
            import net.minecraft.client.renderer.blockentity.ChestRenderer;
            import net.minecraft.client.resources.model.Material;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.level.block.state.properties.ChestType;
            public class Chests<T extends Object> extends ChestRenderer<T> {
                static final EnumMap<ChestType, Material> MATERIALS = new EnumMap<>(ChestType.class);
                static { MATERIALS.put(ChestType.SINGLE, new Material(Sheets.CHEST_SHEET, ResourceLocation.fromNamespaceAndPath("example", "model/chest/oak"))); }
                @Override
                protected Material getMaterial(T blockEntity, ChestType chestType) {
                    Material material = MATERIALS.get(chestType);
                    return material != null ? material : super.getMaterial(blockEntity, chestType);
                }
            }
        """
        val atlas = """{"sources":[{"type":"minecraft:single","resource":"example:model/chest/oak"},{"type":"directory","source":"entity/chest","prefix":"x/"}]}"""
        val root = project("chests", mapOf("Chests.java" to chests))
        put(root, "src/generated/resources/assets/minecraft/atlases/chests.json", atlas)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Chests.java").readText()
        assertTrue(output.contains("protected net.minecraft.client.resources.model.sprite.SpriteId getCustomSprite(T blockEntity, " +
            "net.minecraft.client.renderer.blockentity.state.ChestRenderState renderState)") && output.contains("this.getMaterial(blockEntity, renderState.type)") &&
            output.contains("return material != null ? material : null;") && output.contains("new Material(Sheets.CHEST_SHEET, "), output)
        assertFalse(Regex("""@Override\s+protected Material getMaterial""").containsMatchIn(output), output)
        val materials = root.resolve("$render/LegacyMaterials.java").readText()
        assertTrue(materials.contains("Set.of(\"example:model/chest/oak\")") && materials.contains("public SpriteId spriteId()"), materials)
        assertTrue(result.notes.joinToString { it.text }.contains("ChestRenderer#getCustomSprite(T, ChestRenderState)"))
        // No atlas definition proves the sprite; a vanilla selection that is not returned has no 26.1.2 counterpart.
        fails(project("unproven", mapOf("Chests.java" to chests)), "stitches no sprite of its own")
        val kept = project("kept", mapOf("Chests.java" to chests.replace("return material != null ? material : super.getMaterial(blockEntity, chestType);",
            "Material vanilla = super.getMaterial(blockEntity, chestType); return material != null ? material : vanilla;")))
        put(kept, "src/main/resources/assets/minecraft/atlases/chests.json", atlas)
        fails(kept, "outside a value returned by the renderer's getMaterial(T, ChestType) override")
        // A directory source proves the project's own textures under it.
        val listed = project("listed", mapOf("Chests.java" to chests))
        put(listed, "src/main/resources/assets/minecraft/atlases/chests.json", """{"sources":[{"type":"directory","source":"entity/tiles/chest","prefix":"entity/tiles/chest/"}]}""")
        listed.resolve("src/main/resources/assets/example/textures/entity/tiles/chest/sub").createDirectories()
        listed.resolve("src/main/resources/assets/example/textures/entity/tiles/chest/sub/oak.png").writeBytes(byteArrayOf(0))
        assertTrue(run(listed).errors.isEmpty())
        assertTrue(listed.resolve("$render/LegacyMaterials.java").readText().contains("Set.of(\"example:entity/tiles/chest/sub/oak\")"))
    }

    @Test fun `Sheets chooseMaterial migrates to LegacyMaterials chooseChestMaterial and supports chest sprites`() {
        val root = project("choose-chest", mapOf("ChestUse.java" to """
            package example;
            import net.minecraft.client.renderer.Sheets;
            import net.minecraft.client.resources.model.Material;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.properties.ChestType;
            public class ChestUse {
                Material pick(BlockEntity entity, ChestType type, boolean holiday) {
                    return Sheets.chooseMaterial(entity, type, holiday);
                }
            }
        """))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/ChestUse.java").readText()
        assertTrue(out.contains("LegacyMaterials.chooseChestMaterial(entity, type, holiday)"), out)
        val materials = root.resolve("$render/LegacyMaterials.java").readText()
        assertTrue(materials.contains("VANILLA_CHEST_SPRITES") && materials.contains("Sheets.chooseSprite("), materials)
    }

    @Test fun `1_21_1 LightTexture packed light statics keep their values`() {
        val root = project("light", mapOf("Light.java" to """
            package example;
            import net.minecraft.client.renderer.LightTexture;
            public class Light {
                int full = LightTexture.FULL_BRIGHT;
                int block = LightTexture.FULL_BLOCK;
                int packed(int a, int b) { return LightTexture.pack(a, b) + LightTexture.block(a + b) + LightTexture.sky(a); }
            }
        """))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Light.java").readText()
        assertTrue(output.contains("int full = net.minecraft.util.LightCoordsUtil.FULL_BRIGHT;"), output)
        assertTrue(output.contains("int block = 240;"), output)
        assertTrue(output.contains("net.minecraft.util.LightCoordsUtil.pack(a, b) + (((a + b) & 0xFFFF) >> 4) + ((a) >> 20 & 65535)"), output)
        assertFalse(output.contains("import net.minecraft.client.renderer.LightTexture;"), output)
    }

    @Test fun `1_21_1 FastColor keeps its unmasked arithmetic`() {
        val root = project("color", mapOf("Color.java" to """
            package example;
            import net.minecraft.util.FastColor;
            public class Color {
                int red(int color) { return FastColor.ARGB32.red(color) + FastColor.ARGB32.colorFromFloat(1.5F, 1F, 0F, 0F); }
            }
        """))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Color.java").readText()
        assertTrue(output.contains("import com.modporter.generated.example.v2612.util.LegacyFastColor;"), output)
        assertTrue(output.contains("LegacyFastColor.ARGB32.red(color) + LegacyFastColor.ARGB32.colorFromFloat("), output)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/util/LegacyFastColor.java").readText()
        assertTrue(generated.contains("return alpha << 24 | red << 16 | green << 8 | blue;"), generated)
    }

    @Test fun `positional textures, fog hooks and anonymous fluid types keep their 1_21_1 reads`() {
        val body = """
            @Override
            public ResourceLocation getStillTexture(FluidState state, BlockAndTintGetter getter, BlockPos pos) { return definition(getter, pos); }
            @Override
            public ResourceLocation getStillTexture(net.neoforged.neoforge.fluids.FluidStack stack) { return still; }
            @Override
            public org.joml.Vector3f modifyFogColor(Object camera, float partialTick, Object level, int renderDistance, float darken, org.joml.Vector3f color) { return color; }
            @Override
            public void modifyFogRender(Object camera, net.minecraft.client.renderer.FogRenderer.FogMode mode, float renderDistance, float partialTick,
                                        float nearDistance, float farDistance, com.mojang.blaze3d.shaders.FogShape shape) {
                float modifier = partialTick > 0 ? 2f : 1f;
                if (modifier != 1f) {
                    com.mojang.blaze3d.systems.RenderSystem.setShaderFogShape(com.mojang.blaze3d.shaders.FogShape.CYLINDER);
                    com.mojang.blaze3d.systems.RenderSystem.setShaderFogStart(-8);
                    com.mojang.blaze3d.systems.RenderSystem.setShaderFogEnd(96.0f * modifier);
                }
            }
        """
        val type = fluidType.replace("BODY", body).replace("    public ExampleFluidType(",
            "    private static ResourceLocation definition(BlockAndTintGetter getter, BlockPos pos) { return getter.getHeight() > 0 ? null : null; }\n    public ExampleFluidType(")
        val anonymous = """
            package example;
            import java.util.function.Consumer;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
            import net.neoforged.neoforge.fluids.FluidType;
            public class Types {
                public static FluidType create(Object properties, ResourceLocation still) {
                    return new FluidType(properties) {
                        @Override
                        public void initializeClient(Consumer<IClientFluidTypeExtensions> consumer) {
                            consumer.accept(new IClientFluidTypeExtensions() {
                                @Override
                                public ResourceLocation getStillTexture() { return still; }
                            });
                        }
                    };
                }
            }
        """
        val root = project("dynamic-fog", mapOf("ExampleFluidType.java" to type, "Types.java" to anonymous))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/ExampleFluidType.java").readText()
        assertTrue(output.contains("public Identifier getStillTexture(FluidState state, net.minecraft.world.level.BlockGetter getter, BlockPos pos)"), output)
        assertTrue(output.contains("private static Identifier definition(net.minecraft.world.level.BlockGetter getter, BlockPos pos)"), output)
        assertTrue(Regex(Regex.escape("public void modifyFogRender(Object camera, net.minecraft.client.renderer.fog.environment.FogEnvironment modporterFogEnvironment, " +
            "float modporterRenderDistance, float partialTick, net.minecraft.client.renderer.fog.FogData modporterFogData") + "\\s*\\)").containsMatchIn(output), output)
        assertTrue(output.contains("modporterFogData.environmentalStart = Float.MAX_VALUE;") &&
            output.contains("modporterFogData.environmentalEnd = Float.MAX_VALUE;"), output)
        assertTrue(output.contains("modporterFogData.renderDistanceStart = -8;"), output)
        assertTrue(output.contains("modporterFogData.renderDistanceEnd = modporterFogData.skyEnd = modporterFogData.cloudEnd = 96.0f * modifier;"), output)
        assertFalse(output.contains("setShaderFogShape") || output.contains("RenderSystem"), output)
        val types = root.resolve("src/main/java/example/Types.java").readText()
        assertTrue(types.contains("return new com.modporter.generated.example.v2612.client.render.LegacyFluidType(properties) {"), types)
        val mixin = root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyFogColorMixin.java").readText()
        assertTrue(mixin.contains("com.modporter.generated.example.v2612.client.render.LegacyClientFluidTypeExtensions.FogColors.afterEvent(dest);"), mixin)
        val notes = result.notes.joinToString { it.text }
        assertTrue(notes.contains("answers a texture per position") && notes.contains("answers a texture per FluidStack") &&
            notes.contains("26.1.2 cylindrical render-distance fog") && notes.contains("bridged to the 26.1.2 Vector4f hook"), notes)
    }

    @Test fun `a texture accessor logging before a constant fallback keeps its texture with a note`() {
        fun logged(argument: String) = fluidType.replace("BODY", "")
            .replace("private final ResourceLocation still;", "private static final org.slf4j.Logger LOG = null;\n    private final ResourceLocation still;")
            .replace("return still;", "if (still == null) {\n LOG.warn($argument);\n return ResourceLocation.fromNamespaceAndPath(\"minecraft\", \"block/water_still\");\n }\n return still;")
        val root = project("logged", mapOf("ExampleFluidType.java" to logged("\"Still texture is null! Defaulting to water.\"")))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val notes = result.notes.joinToString { it.text }
        assertTrue(notes.contains("answers a constant texture and logs (`LOG.warn(\"Still texture is null! Defaulting to water.\")`)") &&
            notes.contains("the number of these log lines differs"), notes)
        assertTrue(root.resolve("$render/LegacyFluidModels.java").exists())
        fails(project("logged-dynamic", mapOf("ExampleFluidType.java" to logged("\"Still texture {}\", System.nanoTime()"))), "is not a constant texture")
    }

    @Test fun `vanilla armour slot icons and plain renderer atlas ids keep their 1_21_1 picture`() {
        val menu = """
            package example;
            import com.mojang.datafixers.util.Pair;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.inventory.InventoryMenu;
            import net.minecraft.world.inventory.Slot;
            public class Menu {
                private static final ResourceLocation[] ICONS = new ResourceLocation[] { InventoryMenu.EMPTY_ARMOR_SLOT_BOOTS, InventoryMenu.EMPTY_ARMOR_SLOT_HELMET };
                Slot armour(int index) {
                    return new Slot() {
                        @Override
                        public Pair<ResourceLocation, ResourceLocation> getNoItemIcon() {
                            return Pair.of(InventoryMenu.BLOCK_ATLAS, ICONS[index]);
                        }
                    };
                }
                Slot shield() {
                    return new Slot() {
                        @Override
                        public Pair<ResourceLocation, ResourceLocation> getNoItemIcon() {
                            return Pair.of(InventoryMenu.BLOCK_ATLAS, InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD);
                        }
                    };
                }
            }
        """
        val thrown = """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.inventory.InventoryMenu;
            public class Thrown extends net.minecraft.client.renderer.entity.EntityRenderer<Object> {
                @Override
                public ResourceLocation getTextureLocation(Object entity) {
                    return InventoryMenu.BLOCK_ATLAS;
                }
            }
        """
        val custom = menu.replace(
            "private static final ResourceLocation[] ICONS",
            "private static final String MOD_ID = \"example\";\n" +
                "private static final ResourceLocation CUSTOM = ResourceLocation.fromNamespaceAndPath(MOD_ID, \"item/slot\");\n" +
                "private static final ResourceLocation[] ICONS"
        ).replace("InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD);", "CUSTOM);")
        val customRoot = project("owned-slot", mapOf("Menu.java" to custom))
        val assets = customRoot.resolve("src/main/resources/assets/example/textures")
        val authored = assets.resolve("item/slot.png")
        authored.parent.createDirectories()
        val pixels = java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        pixels.setRGB(0, 0, 0xff336699.toInt())
        assertTrue(javax.imageio.ImageIO.write(pixels, "png", authored.toFile()))
        val customResult = run(customRoot)
        assertTrue(customResult.errors.isEmpty(), customResult.errors.joinToString())
        assertContains(customRoot.resolve("src/main/java/example/Menu.java").readText(),
            "return net.minecraft.resources.Identifier.fromNamespaceAndPath(\"example\", \"modporter_slot_icon/item/slot\");")
        assertContentEquals(authored.readBytes(), assets.resolve("gui/sprites/modporter_slot_icon/item/slot.png").readBytes())
        assertFalse(assets.resolve("gui/sprites/item/slot.png").exists())
        assertTrue(authored.exists())

        val root = project("slots", mapOf("Menu.java" to menu, "Thrown.java" to thrown))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Menu.java").readText()
        assertEquals(2, Regex(Regex.escape("public net.minecraft.resources.Identifier getNoItemIcon()")).findAll(output).count(), output)
        assertTrue(output.contains("return ICONS[index];") && output.contains("return InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD;"), output)
        val renderer = root.resolve("src/main/java/example/Thrown.java").readText()
        assertTrue(renderer.contains("return net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS;"), renderer)
        fails(project("slot-sprite", mapOf("Menu.java" to menu.replace("InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD)", "ResourceLocation.withDefaultNamespace(\"item/shield_slot\"))"))),
            "answers blocks atlas sprite")
        fails(project("slot-constant", mapOf("Menu.java" to menu.replace("Slot shield() {", "ResourceLocation helmet() { return InventoryMenu.EMPTY_ARMOR_SLOT_HELMET; }\n Slot shield() {"))),
            "outside a slot icon")
        fails(project("slot-array", mapOf("Menu.java" to menu.replace("Slot shield() {", "ResourceLocation first() { return ICONS[0]; }\n Slot shield() {"))),
            "answers blocks atlas sprite")
        fails(project("texture-read", mapOf("Thrown.java" to thrown.replace("@Override", "ResourceLocation read(Object e) { return this.getTextureLocation(e); }\n @Override"))),
            "project code reads its texture location")
    }

    @Test fun `accessors without a FluidModel counterpart fail closed`() {
        val fogInput = project("fog-input", mapOf("ExampleFluidType.java" to fluidType.replace("BODY", """
            public void modifyFogRender(Object camera, net.minecraft.client.renderer.FogRenderer.FogMode mode, float renderDistance, float partialTick,
                                        float nearDistance, float farDistance, com.mojang.blaze3d.shaders.FogShape shape) {
                com.mojang.blaze3d.systems.RenderSystem.setShaderFogEnd(renderDistance);
            }
        """)))
        fails(fogInput, "reads the 1.21.1 fog render distance")
        val fogState = project("fog-state", mapOf("ExampleFluidType.java" to fluidType.replace("BODY", """
            public void modifyFogRender(Object camera, net.minecraft.client.renderer.FogRenderer.FogMode mode, float renderDistance, float partialTick,
                                        float nearDistance, float farDistance, com.mojang.blaze3d.shaders.FogShape shape) {
                com.mojang.blaze3d.systems.RenderSystem.setShaderFogStart(com.mojang.blaze3d.systems.RenderSystem.getShaderFogEnd());
            }
        """)))
        fails(fogState, "uses 1.21.1 RenderSystem fog state other than a set statement")
        val positional = project("positional-tint", mapOf("ExampleFluidType.java" to fluidType.replace("BODY",
            "public ResourceLocation getStillTexture(FluidState state, BlockAndTintGetter getter, BlockPos pos) { return getter.getBlockTint(pos, null) > 0 ? still : null; }")))
        fails(positional, "reads its level as a 1.21.1 BlockAndTintGetter")
        val dynamic = project("dynamic", mapOf("ExampleFluidType.java" to fluidType.replace("return flowing;", "return System.nanoTime() > 0 ? flowing : still;").replace("BODY", "")))
        fails(dynamic, "is not a constant texture")
        val reassigned = project("reassigned", mapOf("ExampleFluidType.java" to fluidType.replace("BODY", "").replace("public ExampleFluidType(", "void swap(ResourceLocation next) { flowing = next; }\n            public ExampleFluidType(")))
        fails(reassigned, "is not a constant texture")
        val level = project("level", mapOf("ExampleFluidType.java" to fluidType.replace("getter.getHeight() > 0", "getter.getBlockTint(pos, null) > 0").replace("BODY", "")))
        fails(level, "reads its level as a 1.21.1 BlockAndTintGetter")
        val atlas = project("atlas", mapOf("Renderer.java" to renderer.replace("InventoryMenu.BLOCK_ATLAS", "net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_PARTICLES")))
        fails(atlas, "only the blocks atlas has a proven 26.1.2 sprite counterpart")
        val sheets = project("sheets", mapOf("Renderer.java" to renderer.replace("(open ? SHELL : SHELL)", "(open ? SHELL : net.minecraft.client.renderer.Sheets.chest())")))
        fails(sheets, "returns a client Material, which 26.1.2 replaced by SpriteId")
        val glint = project("glint", mapOf("Renderer.java" to renderer.replace("RenderType::entityCutout)", "RenderType::entityCutout, true)")))
        fails(glint, "has no LegacyMaterials counterpart")
    }

    @Test fun `vanilla sign atlas stitches ordinary and hanging signs without a second atlas file`() {
        val code = """
            package example;
            import net.minecraft.client.renderer.Sheets;
            import net.minecraft.client.resources.model.Material;
            import net.minecraft.resources.ResourceLocation;
            class Signs {
                static final Material SIGN = new Material(Sheets.SIGN_SHEET,
                    ResourceLocation.fromNamespaceAndPath("example", "entity/signs/linen"));
            }
        """
        val fixture = project("sign-directories", mapOf("Signs.java" to code))
        put(fixture, "src/main/resources/assets/example/textures/entity/signs/linen.png", "test")
        put(fixture, "src/generated/resources/assets/example/textures/entity/signs/hanging/linen.png", "test")
        put(fixture, "src/main/resources/assets/example/textures/entity/other/linen.png", "test")
        val result = run(fixture)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val materials = fixture.resolve("$render/LegacyMaterials.java").readText()
        assertContains(materials, "example:entity/signs/linen")
        assertContains(materials, "example:entity/signs/hanging/linen")
        assertFalse("example:entity/other/linen" in materials)
        val unproven = project("absent-sign", mapOf("Signs.java" to code))
        put(unproven, "src/main/resources/assets/example/textures/entity/signs/linen.png.mcmeta", "{}")
        fails(unproven, "stitches no sprite of its own")
    }

    @Test fun `standard non-block Sheets materials read stitched sprites from their atlas definitions`() {
        val shield = """
            package example;
            import net.minecraft.client.renderer.Sheets;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.minecraft.client.resources.model.Material;
            import net.minecraft.resources.ResourceLocation;
            public class ShieldUse {
                TextureAtlasSprite icon() {
                    return new Material(Sheets.SHIELD_SHEET, ResourceLocation.fromNamespaceAndPath("example", "model/custom_shield")).sprite();
                }
            }
        """
        fails(project("unproven-shield", mapOf("ShieldUse.java" to shield)), "stitches no sprite of its own")
        val proven = project("proven-shield", mapOf("ShieldUse.java" to shield))
        put(proven, "src/generated/resources/assets/minecraft/atlases/shield_patterns.json", """{"sources":[{"type":"minecraft:single","resource":"example:model/custom_shield"}]}""")
        val result = run(proven)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val materials = proven.resolve("$render/LegacyMaterials.java").readText()
        assertTrue(materials.contains("textures/atlas/shield_patterns.png") && materials.contains("\"example:model/custom_shield\""), materials)
        assertTrue(materials.contains("SHEET_SPRITES.get(this.atlasLocation)"), materials)
    }
}
