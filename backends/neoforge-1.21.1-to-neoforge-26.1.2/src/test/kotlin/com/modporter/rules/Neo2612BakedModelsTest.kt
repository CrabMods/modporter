package com.modporter.rules

import kotlinx.serialization.json.*

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612BakedModels
import com.modporter.rules.neoforge1211to2612.Neo2612CutoutAtlas
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyGeometryResources
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BakedModelsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    @Test fun `a registered block entity renderer transports its context dispatcher and held model buffer`() {
        val root = project("context-dispatcher", """
            package example;
            import com.mojang.blaze3d.vertex.*;
            import net.minecraft.client.renderer.*;
            import net.minecraft.client.renderer.block.BlockRenderDispatcher;
            import net.minecraft.client.renderer.blockentity.*;
            import net.minecraft.client.resources.model.BakedModel;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.client.event.EntityRenderersEvent;
            import net.neoforged.neoforge.client.model.data.ModelData;
            public class RenderProbe implements BlockEntityRenderer<Object> {
                private final BlockRenderDispatcher renderer;
                public RenderProbe(BlockEntityRendererProvider.Context context) {
                    this.renderer = context.getBlockRenderDispatcher();
                }
                static void register(EntityRenderersEvent.RegisterRenderers event) {
                    event.registerBlockEntityRenderer(null, RenderProbe::new);
                }
                void draw(PoseStack.Pose pose, MultiBufferSource buffers, BakedModel model, BlockState state) {
                    final RenderType type = RenderType.cutout();
                    final VertexConsumer vertices = buffers.getBuffer(type);
                    renderer.getModelRenderer().renderModel(pose, vertices, state, model, 1, 1, 1, 0, 0, ModelData.EMPTY, type);
                    drawAgain(pose, vertices, state, model);
                }
                private void drawAgain(PoseStack.Pose pose, final VertexConsumer vertices, BlockState state, BakedModel model) {
                    renderer.getModelRenderer().renderModel(pose, vertices, state, model, 1, 1, 1, 0, 0, ModelData.EMPTY, RenderType.cutout());
                }
            }
            class ForwardedRenderer implements BlockEntityRenderer<Object> {
                protected final BlockRenderDispatcher dispatcher;
                ForwardedRenderer(BlockEntityRendererProvider.Context context, boolean ignored) {
                    this.dispatcher = context.getBlockRenderDispatcher();
                }
                void submit(Helper helper) { helper.render(dispatcher); }
            }
            class Helper {
                private VertexConsumer vertices;
                private RenderType captured;
                void bind(MultiBufferSource buffers, RenderType selected) {
                    this.captured = selected;
                    this.vertices = buffers.getBuffer(selected);
                }
                void render(BlockRenderDispatcher forwarded) {
                    RenderType filter = RenderType.cutout();
                    forwarded.getModelRenderer().renderModel(null, vertices, null, null, 1, 1, 1, 0, 0, ModelData.EMPTY, filter);
                }
            }
        """, file = "RenderProbe.java")
        val sdk = api()
        put(sdk, "com/mojang/blaze3d/vertex/PoseStack.java",
            "package com.mojang.blaze3d.vertex; public class PoseStack { public static class Pose {} }")
        put(sdk, "net/minecraft/client/renderer/blockentity/BlockEntityRenderer.java",
            "package net.minecraft.client.renderer.blockentity; public interface BlockEntityRenderer<T> {}")
        put(sdk, "net/minecraft/client/renderer/blockentity/BlockEntityRendererProvider.java", """
            package net.minecraft.client.renderer.blockentity;
            public interface BlockEntityRendererProvider<T> {
                BlockEntityRenderer<T> create(Context context);
                class Context {
                    public net.minecraft.client.renderer.block.BlockRenderDispatcher getBlockRenderDispatcher() { return null; }
                }
            }
        """)
        put(sdk, "net/neoforged/neoforge/client/event/EntityRenderersEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class EntityRenderersEvent {
                public static class RegisterRenderers {
                    public void registerBlockEntityRenderer(Object type, net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider<Object> factory) {}
                }
            }
        """)
        val modelRenderer = sdk.resolve("net/minecraft/client/renderer/block/ModelBlockRenderer.java")
        modelRenderer.writeText(modelRenderer.readText().trimEnd().dropLast(1) + """
            public void renderModel(com.mojang.blaze3d.vertex.PoseStack.Pose pose,
                com.mojang.blaze3d.vertex.VertexConsumer vertices, net.minecraft.world.level.block.state.BlockState state,
                net.minecraft.client.resources.model.BakedModel model, float r, float g, float b, int light, int overlay,
                net.neoforged.neoforge.client.model.data.ModelData data, net.minecraft.client.renderer.RenderType type) {}
            }
        """.trimIndent())
        val types = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(sdk, config))
        types.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
        types.add(ReflectionTypeSolver())
        val unit = JavaParser(config).parse(root.resolve("src/main/java/example/RenderProbe.java")).result.orElseThrow()
        val models = Neo2612BakedModels(root, listOf(unit), types)
        models.plan(unit).forEach { it() }
        val printed = unit.toString()
        assertFalse(printed.contains("BlockRenderDispatcher"), printed)
        assertContains(printed, "final VertexConsumer vertices = buffers.getBuffer(type);")
        assertContains(printed, "LegacyBlockRenderer.held(vertices, type)")
        assertContains(printed, "LegacyBlockRenderer.held(vertices, com.modporter.generated.example.v2612.client.model.LegacyRenderTypes.cutout())")
        assertContains(printed, "context.blockModelResolver()")
        assertContains(printed, "net.minecraft.client.renderer.block.BlockModelResolver forwarded")
        assertContains(printed, "LegacyBlockRenderer.held(vertices, this.captured)")
        assertContains(printed, "ModelData.EMPTY, filter)")
        assertFalse("LegacyBlockRenderer.held(vertices, filter)" in printed)
    }

    /** 1.21.1 / NeoForge 21.1 declarations the sources name. */
    private fun api(): Path {
        val api = temp.resolve("api")
        mapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP, DOWN; public enum Axis { X, Y, Z } }",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/util/RandomSource.java" to "package net.minecraft.util; public interface RandomSource { static RandomSource create(long seed) { return null; } }",
            "net/minecraft/resources/ResourceLocation.java" to """
                package net.minecraft.resources;
                public class ResourceLocation {
                    public String getPath() { return null; }
                    public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; }
                    public static ResourceLocation parse(String id) { return null; }
                }
            """,
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/ItemDisplayContext.java" to "package net.minecraft.world.item; public enum ItemDisplayContext { GUI, GROUND }",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity {}",
            "net/minecraft/client/multiplayer/ClientLevel.java" to "package net.minecraft.client.multiplayer; public class ClientLevel {}",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
            "net/minecraft/world/level/BlockAndTintGetter.java" to "package net.minecraft.world.level; public interface BlockAndTintGetter { net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(net.minecraft.core.BlockPos pos); }",
            "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType { public static RenderType cutout() { return null; } public static RenderType solid() { return null; } public static RenderType cutoutMipped() { return null; } }",
            "net/minecraft/client/renderer/texture/TextureAtlasSprite.java" to "package net.minecraft.client.renderer.texture; public class TextureAtlasSprite {}",
            "net/minecraft/client/renderer/block/model/BakedQuad.java" to """
                package net.minecraft.client.renderer.block.model;
                public class BakedQuad {
                    public BakedQuad(int[] vertices, int tint, net.minecraft.core.Direction face, net.minecraft.client.renderer.texture.TextureAtlasSprite sprite, boolean shade) {}
                    public int[] getVertices() { return null; }
                    public int getTintIndex() { return 0; }
                    public net.minecraft.core.Direction getDirection() { return null; }
                    public net.minecraft.client.renderer.texture.TextureAtlasSprite getSprite() { return null; }
                    public boolean isShade() { return true; }
                }
            """,
            "net/minecraft/client/renderer/block/model/ItemOverrides.java" to """
                package net.minecraft.client.renderer.block.model;
                public class ItemOverrides {
                    public static final ItemOverrides EMPTY = new ItemOverrides();
                    protected ItemOverrides() {}
                    public ItemOverrides(net.minecraft.client.resources.model.ModelBaker baker, net.minecraft.client.resources.model.UnbakedModel owner, java.util.List<Object> overrides,
                        java.util.function.Function<net.minecraft.client.resources.model.Material, net.minecraft.client.renderer.texture.TextureAtlasSprite> sprites) {}
                    public net.minecraft.client.resources.model.BakedModel resolve(net.minecraft.client.resources.model.BakedModel model, net.minecraft.world.item.ItemStack stack,
                        net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.entity.LivingEntity entity, int seed) { return model; }
                }
            """,
            "net/minecraft/client/renderer/block/model/ItemTransforms.java" to """
                package net.minecraft.client.renderer.block.model;
                public class ItemTransforms {
                    public ItemTransforms(ItemTransform a, ItemTransform b, ItemTransform c, ItemTransform d, ItemTransform e, ItemTransform f, ItemTransform g, ItemTransform h,
                        com.google.common.collect.ImmutableMap<net.minecraft.world.item.ItemDisplayContext, ItemTransform> modded) {}
                    public ItemTransforms(ItemTransforms other) {}
                    public ItemTransform getTransform(net.minecraft.world.item.ItemDisplayContext context) { return null; }
                }
            """,
            "net/minecraft/client/renderer/block/model/ItemTransform.java" to """
                package net.minecraft.client.renderer.block.model;
                public class ItemTransform {
                    public static final ItemTransform NO_TRANSFORM = null;
                    public final org.joml.Vector3f rotation = null, translation = null, scale = null, rightRotation = null;
                    public ItemTransform(org.joml.Vector3f rotation, org.joml.Vector3f translation, org.joml.Vector3f scale) {}
                    public void apply(boolean leftHand, com.mojang.blaze3d.vertex.PoseStack pose) {}
                    @Override public boolean equals(Object other) { return false; }
                    @Override public int hashCode() { return 0; }
                }
            """,
            "com/google/common/collect/ImmutableMap.java" to "package com.google.common.collect; public class ImmutableMap<K, V> { public static <K, V> ImmutableMap<K, V> of() { return null; } }",
            "net/minecraft/client/resources/model/Material.java" to """
                package net.minecraft.client.resources.model;
                public class Material {
                    public Material() {}
                    public Material(net.minecraft.resources.ResourceLocation atlas, net.minecraft.resources.ResourceLocation texture) {}
                }
            """,
            "net/minecraft/client/resources/model/ModelState.java" to """
                package net.minecraft.client.resources.model;
                public interface ModelState {
                    default com.mojang.math.Transformation getRotation() { return null; }
                    default boolean isUvLocked() { return false; }
                }
            """,
            "net/minecraft/client/resources/model/BlockModelRotation.java" to "package net.minecraft.client.resources.model; public enum BlockModelRotation implements ModelState { X0_Y0, X0_Y90 }",
            "net/minecraft/client/resources/model/UnbakedModel.java" to "package net.minecraft.client.resources.model; public interface UnbakedModel {}",
            "net/minecraft/client/renderer/block/model/BlockModel.java" to """
                package net.minecraft.client.renderer.block.model;
                public class BlockModel implements net.minecraft.client.resources.model.UnbakedModel {
                    public BlockModel(net.minecraft.resources.ResourceLocation parent, java.util.List<BlockElement> elements, java.util.Map<String, Object> textures,
                        Boolean ambientOcclusion, Object guiLight, ItemTransforms transforms, java.util.List<Object> overrides) {}
                    public void resolveParents(java.util.function.Function<net.minecraft.resources.ResourceLocation, net.minecraft.client.resources.model.UnbakedModel> getter) {}
                }
            """,
            "net/minecraft/client/resources/model/ModelResourceLocation.java" to """
                package net.minecraft.client.resources.model;
                public record ModelResourceLocation(net.minecraft.resources.ResourceLocation id, String variant) {}
            """,
            "net/neoforged/neoforge/client/extensions/IModelBakerExtension.java" to """
                package net.neoforged.neoforge.client.extensions;
                import java.util.function.Function;
                import net.minecraft.client.renderer.texture.TextureAtlasSprite;
                import net.minecraft.client.resources.model.*;
                import net.minecraft.resources.ResourceLocation;
                public interface IModelBakerExtension {
                    UnbakedModel getTopLevelModel(ModelResourceLocation location);
                    BakedModel bake(ResourceLocation location, ModelState state, Function<Material, TextureAtlasSprite> sprites);
                    BakedModel bakeUncached(UnbakedModel model, ModelState state, Function<Material, TextureAtlasSprite> sprites);
                    Function<Material, TextureAtlasSprite> getModelTextureGetter();
                }
            """,
            "net/minecraft/client/resources/model/ModelBaker.java" to """
                package net.minecraft.client.resources.model;
                import net.minecraft.resources.ResourceLocation;
                public interface ModelBaker extends net.neoforged.neoforge.client.extensions.IModelBakerExtension {
                    UnbakedModel getModel(ResourceLocation location);
                    BakedModel bake(ResourceLocation location, ModelState state);
                }
            """,
            "net/minecraft/client/resources/model/BakedModel.java" to """
                package net.minecraft.client.resources.model;
                import java.util.List;
                import net.minecraft.client.renderer.block.model.BakedQuad;
                public interface BakedModel extends net.neoforged.neoforge.client.extensions.IBakedModelExtension {
                    List<BakedQuad> getQuads(net.minecraft.world.level.block.state.BlockState state, net.minecraft.core.Direction side, net.minecraft.util.RandomSource random);
                    boolean useAmbientOcclusion();
                    boolean isGui3d();
                    boolean usesBlockLight();
                    boolean isCustomRenderer();
                    net.minecraft.client.renderer.texture.TextureAtlasSprite getParticleIcon();
                    net.minecraft.client.renderer.block.model.ItemOverrides getOverrides();
                    default net.minecraft.client.renderer.block.model.ItemTransforms getTransforms() { return null; }
                }
            """,
            "net/neoforged/neoforge/client/extensions/IBakedModelExtension.java" to """
                package net.neoforged.neoforge.client.extensions;
                import java.util.List;
                import net.minecraft.client.renderer.block.model.BakedQuad;
                import net.neoforged.neoforge.client.model.data.ModelData;
                public interface IBakedModelExtension {
                    default List<BakedQuad> getQuads(net.minecraft.world.level.block.state.BlockState state, net.minecraft.core.Direction side, net.minecraft.util.RandomSource random, ModelData data, net.minecraft.client.renderer.RenderType type) { return null; }
                    default ModelData getModelData(net.minecraft.world.level.BlockAndTintGetter level, net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, ModelData data) { return data; }
                    default net.neoforged.neoforge.client.ChunkRenderTypeSet getRenderTypes(net.minecraft.world.level.block.state.BlockState state, net.minecraft.util.RandomSource random, ModelData data) { return null; }
                    default net.minecraft.client.resources.model.BakedModel applyTransform(net.minecraft.world.item.ItemDisplayContext context, com.mojang.blaze3d.vertex.PoseStack pose, boolean left) { return null; }
                    default boolean isVanillaAdapter() { return true; }
                }
            """,
            "net/neoforged/neoforge/client/ChunkRenderTypeSet.java" to "package net.neoforged.neoforge.client; public final class ChunkRenderTypeSet implements Iterable<net.minecraft.client.renderer.RenderType> { public java.util.Iterator<net.minecraft.client.renderer.RenderType> iterator() { return null; } public static ChunkRenderTypeSet of(net.minecraft.client.renderer.RenderType... types) { return null; } }",
            "net/neoforged/neoforge/client/model/data/ModelData.java" to """
                package net.neoforged.neoforge.client.model.data;
                public final class ModelData {
                    public static final ModelData EMPTY = null;
                    public <T> T get(ModelProperty<T> property) { return null; }
                    public Builder derive() { return null; }
                    public static final class Builder { public <T> Builder with(ModelProperty<T> property, T value) { return this; } public ModelData build() { return null; } }
                }
            """,
            "net/neoforged/neoforge/client/model/data/ModelProperty.java" to "package net.neoforged.neoforge.client.model.data; public class ModelProperty<T> {}",
            "net/neoforged/neoforge/client/model/BakedModelWrapper.java" to """
                package net.neoforged.neoforge.client.model;
                public abstract class BakedModelWrapper<T extends net.minecraft.client.resources.model.BakedModel> implements net.minecraft.client.resources.model.BakedModel {
                    protected final T originalModel;
                    public BakedModelWrapper(T originalModel) { this.originalModel = originalModel; }
                    public java.util.List<net.minecraft.client.renderer.block.model.BakedQuad> getQuads(net.minecraft.world.level.block.state.BlockState state, net.minecraft.core.Direction side, net.minecraft.util.RandomSource random) { return null; }
                    public boolean useAmbientOcclusion() { return true; }
                    public boolean isGui3d() { return true; }
                    public boolean usesBlockLight() { return true; }
                    public boolean isCustomRenderer() { return false; }
                    public net.minecraft.client.renderer.texture.TextureAtlasSprite getParticleIcon() { return null; }
                    public net.minecraft.client.renderer.block.model.ItemOverrides getOverrides() { return null; }
                }
            """,
            "net/neoforged/neoforge/client/model/IDynamicBakedModel.java" to "package net.neoforged.neoforge.client.model; public interface IDynamicBakedModel extends net.minecraft.client.resources.model.BakedModel {}",
            "net/neoforged/neoforge/client/event/ModelEvent.java" to """
                package net.neoforged.neoforge.client.event;
                public abstract class ModelEvent {
                    public static class ModifyBakingResult extends ModelEvent {
                        public java.util.Map<net.minecraft.client.resources.model.ModelResourceLocation, net.minecraft.client.resources.model.BakedModel> getModels() { return null; }
                    }
                    public static class RegisterGeometryLoaders extends ModelEvent {
                        public void register(net.minecraft.resources.ResourceLocation id, net.neoforged.neoforge.client.model.geometry.IGeometryLoader<?> loader) {}
                    }
                    public static class RegisterAdditional extends ModelEvent {
                        public void register(net.minecraft.client.resources.model.ModelResourceLocation model) {}
                    }
                }
            """,
            "com/google/gson/JsonObject.java" to "package com.google.gson; public class JsonObject {}",
            "com/google/gson/JsonDeserializationContext.java" to "package com.google.gson; public interface JsonDeserializationContext {}",
            "org/joml/Vector3f.java" to "package org.joml; public class Vector3f { public Vector3f(float x, float y, float z) {} public float y() { return 0; } public Vector3f mul(float f) { return this; } }",
            "com/mojang/math/Transformation.java" to """
                package com.mojang.math;
                public final class Transformation {
                    public static Transformation identity() { return null; }
                    public boolean isIdentity() { return true; }
                    public Transformation compose(Transformation other) { return this; }
                }
            """,
            "net/minecraft/world/inventory/InventoryMenu.java" to "package net.minecraft.world.inventory; public class InventoryMenu { public static final net.minecraft.resources.ResourceLocation BLOCK_ATLAS = null; }",
            "net/neoforged/neoforge/client/model/geometry/IGeometryLoader.java" to """
                package net.neoforged.neoforge.client.model.geometry;
                public interface IGeometryLoader<T extends IUnbakedGeometry<T>> { T read(com.google.gson.JsonObject json, com.google.gson.JsonDeserializationContext context); }
            """,
            "net/neoforged/neoforge/client/model/geometry/IUnbakedGeometry.java" to """
                package net.neoforged.neoforge.client.model.geometry;
                import java.util.function.Function;
                import net.minecraft.client.renderer.texture.TextureAtlasSprite;
                import net.minecraft.client.resources.model.*;
                public interface IUnbakedGeometry<T extends IUnbakedGeometry<T>> {
                    BakedModel bake(IGeometryBakingContext context, ModelBaker baker, Function<Material, TextureAtlasSprite> spriteGetter, ModelState modelState,
                        net.minecraft.client.renderer.block.model.ItemOverrides overrides);
                    default void resolveParents(Function<net.minecraft.resources.ResourceLocation, UnbakedModel> getter, IGeometryBakingContext context) {}
                }
            """,
            "net/neoforged/neoforge/client/model/geometry/IGeometryBakingContext.java" to """
                package net.neoforged.neoforge.client.model.geometry;
                public interface IGeometryBakingContext {
                    String getModelName();
                    net.minecraft.client.resources.model.Material getMaterial(String name);
                    com.mojang.math.Transformation getRootTransform();
                    net.minecraft.resources.ResourceLocation getRenderTypeHint();
                    default net.neoforged.neoforge.client.RenderTypeGroup getRenderType(net.minecraft.resources.ResourceLocation name) { return null; }
                }
            """,
            "net/neoforged/neoforge/client/model/geometry/UnbakedGeometryHelper.java" to """
                package net.neoforged.neoforge.client.model.geometry;
                import net.minecraft.client.renderer.block.model.*;
                public class UnbakedGeometryHelper {
                    public static BakedQuad bakeElementFace(BlockElement element, BlockElementFace face, net.minecraft.client.renderer.texture.TextureAtlasSprite sprite,
                        net.minecraft.core.Direction direction, net.minecraft.client.resources.model.ModelState state) { return null; }
                    public static java.util.List<BakedQuad> bakeElements(java.util.List<BlockElement> elements, java.util.function.Function<net.minecraft.client.resources.model.Material,
                        net.minecraft.client.renderer.texture.TextureAtlasSprite> sprites, net.minecraft.client.resources.model.ModelState state) { return null; }
                }
            """,
            "net/neoforged/neoforge/client/RenderTypeGroup.java" to """
                package net.neoforged.neoforge.client;
                public record RenderTypeGroup(net.minecraft.client.renderer.RenderType block, net.minecraft.client.renderer.RenderType entity, net.minecraft.client.renderer.RenderType entityFabulous) {
                    public static RenderTypeGroup EMPTY = null;
                    public boolean isEmpty() { return true; }
                }
            """,
            "net/neoforged/neoforge/client/model/SimpleModelState.java" to """
                package net.neoforged.neoforge.client.model;
                public final class SimpleModelState implements net.minecraft.client.resources.model.ModelState {
                    public SimpleModelState(com.mojang.math.Transformation transformation) {}
                    public SimpleModelState(com.mojang.math.Transformation transformation, boolean uvLocked) {}
                }
            """,
            "net/neoforged/neoforge/client/model/CompositeModel.java" to "package net.neoforged.neoforge.client.model; public class CompositeModel {}",
            "net/minecraft/client/renderer/block/model/BlockElement.java" to """
                package net.minecraft.client.renderer.block.model;
                public class BlockElement {
                    public final org.joml.Vector3f from = null, to = null;
                    public final java.util.Map<net.minecraft.core.Direction, BlockElementFace> faces = null;
                    public final BlockElementRotation rotation = null;
                    public final boolean shade = true;
                    public BlockElement(org.joml.Vector3f from, org.joml.Vector3f to, java.util.Map<net.minecraft.core.Direction, BlockElementFace> faces, BlockElementRotation rotation, boolean shade) {}
                }
            """,
            "net/minecraft/client/renderer/block/model/BlockElementFace.java" to """
                package net.minecraft.client.renderer.block.model;
                public record BlockElementFace(net.minecraft.core.Direction cullForDirection, int tintIndex, String texture, BlockFaceUV uv) {}
            """,
            "net/minecraft/client/renderer/block/model/BlockFaceUV.java" to "package net.minecraft.client.renderer.block.model; public class BlockFaceUV { public BlockFaceUV(float[] uvs, int rotation) {} }",
            "net/minecraft/client/renderer/block/model/BlockElementRotation.java" to "package net.minecraft.client.renderer.block.model; public record BlockElementRotation(org.joml.Vector3f origin, net.minecraft.core.Direction.Axis axis, float angle, boolean rescale) {}",
            "net/minecraft/client/renderer/block/BlockRenderDispatcher.java" to """
                package net.minecraft.client.renderer.block;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.world.level.block.state.BlockState;
                public class BlockRenderDispatcher {
                    public net.minecraft.client.resources.model.BakedModel getBlockModel(BlockState state) { return null; }
                    public ModelBlockRenderer getModelRenderer() { return null; }
                    public void renderSingleBlock(BlockState state, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {}
                    public void renderSingleBlock(BlockState state, PoseStack pose, MultiBufferSource buffers, int light, int overlay,
                        net.neoforged.neoforge.client.model.data.ModelData data, net.minecraft.client.renderer.RenderType type) {}
                    public void renderBreakingTexture(BlockState state, net.minecraft.core.BlockPos pos, net.minecraft.world.level.BlockAndTintGetter level,
                        PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer consumer) {}
                    public void renderBreakingTexture(BlockState state, net.minecraft.core.BlockPos pos, net.minecraft.world.level.BlockAndTintGetter level,
                        PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer consumer, net.neoforged.neoforge.client.model.data.ModelData data) {}
                }
            """,
            "net/minecraft/client/renderer/block/ModelBlockRenderer.java" to """
                package net.minecraft.client.renderer.block;
                public class ModelBlockRenderer {
                    public static void enableCaching() {}
                    public static void clearCache() {}
                    public void tesselateBlock(net.minecraft.world.level.BlockAndTintGetter level, net.minecraft.client.resources.model.BakedModel model,
                        net.minecraft.world.level.block.state.BlockState state, net.minecraft.core.BlockPos pos, com.mojang.blaze3d.vertex.PoseStack pose,
                        com.mojang.blaze3d.vertex.VertexConsumer buffer, boolean checkSides, net.minecraft.util.RandomSource random, long seed, int overlay,
                        net.neoforged.neoforge.client.model.data.ModelData data, net.minecraft.client.renderer.RenderType type) {}
                }
            """,
            "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
            "net/minecraft/client/renderer/MultiBufferSource.java" to """
                package net.minecraft.client.renderer;
                public interface MultiBufferSource { com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type); }
            """,
            "net/minecraft/client/renderer/Sheets.java" to "package net.minecraft.client.renderer; public class Sheets { public static RenderType translucentCullBlockSheet() { return null; } }",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public abstract class Level implements BlockAndTintGetter {}",
            "net/minecraft/client/resources/model/ModelManager.java" to """
                package net.minecraft.client.resources.model;
                public class ModelManager {
                    public BakedModel getModel(ModelResourceLocation location) { return null; }
                    public BakedModel getMissingModel() { return null; }
                }
            """,
            "net/minecraft/client/renderer/ItemModelShaper.java" to """
                package net.minecraft.client.renderer;
                public class ItemModelShaper {
                    public net.minecraft.client.resources.model.BakedModel getItemModel(net.minecraft.world.item.Item item) { return null; }
                    public net.minecraft.client.resources.model.ModelManager getModelManager() { return null; }
                }
            """,
            "net/minecraft/client/renderer/entity/ItemRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                public class ItemRenderer {
                    public net.minecraft.client.renderer.ItemModelShaper getItemModelShaper() { return null; }
                    public void render(net.minecraft.world.item.ItemStack stack, net.minecraft.world.item.ItemDisplayContext context, boolean left,
                        com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light, int overlay,
                        net.minecraft.client.resources.model.BakedModel model) {}
                    public net.minecraft.client.resources.model.BakedModel getModel(net.minecraft.world.item.ItemStack stack, net.minecraft.world.level.Level level,
                        net.minecraft.world.entity.LivingEntity entity, int seed) { return null; }
                    public void renderModelLists(net.minecraft.client.resources.model.BakedModel model, net.minecraft.world.item.ItemStack stack, int light, int overlay,
                        com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer) {}
                    public static com.mojang.blaze3d.vertex.VertexConsumer getFoilBuffer(net.minecraft.client.renderer.MultiBufferSource buffers, net.minecraft.client.renderer.RenderType type,
                        boolean sheeted, boolean foil) { return null; }
                    public void renderQuadList(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer,
                        java.util.List<net.minecraft.client.renderer.block.model.BakedQuad> quads, net.minecraft.world.item.ItemStack stack, int light, int overlay) {}
                }
            """,
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                public class Minecraft {
                    public static Minecraft getInstance() { return null; }
                    public static boolean useFancyGraphics() { return true; }
                    public net.minecraft.client.renderer.block.BlockRenderDispatcher getBlockRenderer() { return null; }
                    public net.minecraft.client.resources.model.ModelManager getModelManager() { return null; }
                    public net.minecraft.client.renderer.entity.ItemRenderer getItemRenderer() { return null; }
                }
            """
        ).forEach { (path, code) -> put(api, path, code) }
        return api
    }

    private val wrapper = """
        package example;
        import java.util.List;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.renderer.RenderType;
        import net.minecraft.client.renderer.block.model.BakedQuad;
        import net.minecraft.client.renderer.texture.TextureAtlasSprite;
        import net.minecraft.client.resources.model.BakedModel;
        import net.minecraft.core.BlockPos;
        import net.minecraft.core.Direction;
        import net.minecraft.util.RandomSource;
        import net.minecraft.world.level.BlockAndTintGetter;
        import net.minecraft.world.level.block.state.BlockState;
        import net.neoforged.neoforge.client.event.ModelEvent;
        import net.neoforged.neoforge.client.model.BakedModelWrapper;
        import net.neoforged.neoforge.client.model.data.*;
        public class MountModel extends BakedModelWrapper<BakedModel> {
            private static final ModelProperty<Integer> SHIFT = new ModelProperty<>();
            public MountModel(BakedModel original) { super(original); }
            @Override public ModelData getModelData(BlockAndTintGetter level, BlockPos pos, BlockState state, ModelData data) {
                return level.getBlockEntity(pos) != null ? data.derive().with(SHIFT, 1).build() : data;
            }
            @Override public List<BakedQuad> getQuads(BlockState state, Direction side, RandomSource random, ModelData data, RenderType layer) {
                List<BakedQuad> quads = super.getQuads(state, side, random, data, layer);
                TextureAtlasSprite sprite = Minecraft.getInstance().getBlockRenderer().getBlockModel(state).getParticleIcon();
                return quads.stream().map(quad -> new BakedQuad(quad.getVertices().clone(), quad.getTintIndex(), quad.getDirection(), sprite, quad.isShade())).toList();
            }
            public static void bake(ModelEvent.ModifyBakingResult event) {
                event.getModels().replaceAll((location, model) -> location.id().getPath().startsWith("mount") ? new MountModel(model) : model);
            }
        }
    """

    private fun project(name: String, source: String, file: String = "MountModel.java", mod: Boolean = true, blocks: Boolean = mod): Path {
        val root = temp.resolve(name).createDirectories()
        if (mod) put(root, "gradle.properties", "mod_id=example\n") else put(root, "settings.gradle", "rootProject.name = 'shared'\n")
        put(root, "src/main/java/example/$file", source)
        if (blocks) {
            put(root, "src/main/resources/assets/example/blockstates/mount.json", """{"variants": {"": {"model": "example:block/mount"}}}""")
            put(root, "src/main/resources/assets/example/models/block/mount.json", """{"parent": "minecraft:block/cube_all", "render_type": "minecraft:translucent", "textures": {"all": "example:block/mount"}}""")
            put(root, "src/main/resources/assets/example/models/item/mount.json", """{"parent": "example:block/mount"}""")
            put(root, "src/main/resources/assets/example/models/item/rod.json", """{"parent": "minecraft:item/generated", "textures": {"layer0": "example:item/rod"}, "overrides": [{"predicate": {"example:lit": 1}, "model": "example:item/rod_lit"}]}""")
        }
        return root
    }

    private val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)

    private fun run(root: Path, atlas: Neo2612CutoutAtlas = Neo2612CutoutAtlas(), geometry: Neo2612LegacyGeometryResources = Neo2612LegacyGeometryResources()): com.modporter.core.pipeline.PassResult {
        val api = api()
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        return Neo2612ApiTypesPass(context, { config }, { solver }, cutoutAtlas = atlas, legacyGeometry = geometry).apply(root)
    }

    /** The API pass and then the resources pass, which writes the blocks atlas definition. */
    private fun runWithResources(root: Path): Pair<com.modporter.core.pipeline.PassResult, com.modporter.core.pipeline.PassResult> {
        val atlas = Neo2612CutoutAtlas()
        val geometry = Neo2612LegacyGeometryResources()
        val api = run(root, atlas, geometry)
        return api to Neo2612ResourcesPass(context, cutoutAtlas = atlas, legacyGeometry = geometry).apply(root)
    }

    /** The wrapper project without its predicate item model, whose override the item visual family gates. */
    private fun atlasProject(name: String) = project(name, wrapper).also { it.resolve("src/main/resources/assets/example/models/item/rod.json").deleteExisting() }

    private val shippedAtlas = """
        {
          "sources": [
            {"type": "single", "resource": "example:block/panel"},
            {"type": "directory", "source": "gui/slots", "prefix": "gui/slots/"},
            {"type": "minecraft:filter", "pattern": {"namespace": "minecraft", "path": "block/dirt"}},
            {"type": "paletted_permutations", "textures": ["example:trims/items/glove"], "palette_key": "trims/color_palettes/trim_palette",
             "permutations": {"quartz": "trims/color_palettes/quartz"}},
            {"type": "unstitch", "resource": "example:gui/sheet", "regions": [{"sprite": "example:gui/icon", "x": 0, "y": 0, "width": 8, "height": 8}]}
          ],
          "comment": "kept"
        }
    """

    @Test fun `plain block models get the cutout material runtime without legacy baked model consumers`() {
        val root = project("plain-cutout", "package example; import net.minecraft.resources.ResourceLocation; class Plain { ResourceLocation id; }", "Plain.java")
        val atlas = Neo2612CutoutAtlas()
        val result = run(root, atlas)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals("example:modporter_cutout_copies", atlas.requested(root))
        val model = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model")
        assertTrue(model.resolve("LegacyCutoutSprites.java").isRegularFile())
        assertFalse(model.resolve("LegacyBakedModels.java").exists())
        val marker = Json.parseToJsonElement(root.resolve("src/main/resources/assets/example/modporter/cutout-contract.json").readText()).jsonObject
        assertEquals(1, marker["version"]!!.jsonPrimitive.int)
        assertEquals("com.modporter.generated.example.v2612.client.model.LegacyCutoutSprites", marker["runtime"]!!.jsonPrimitive.content)
        assertEquals("example:modporter_cutout_copies", marker["source"]!!.jsonPrimitive.content)
    }

    @Test fun `a shipped blocks atlas keeps its document, sources and order and runs the cutout copy source last`() {
        val root = atlasProject("atlas-merge")
        put(root, "src/main/resources/assets/minecraft/atlases/blocks.json", shippedAtlas)
        put(root, "src/main/resources/assets/example/textures/gui/slots/ring.png", "png")
        val before = kotlinx.serialization.json.Json.parseToJsonElement(root.resolve("src/main/resources/assets/minecraft/atlases/blocks.json").readText())
        val (api, resources) = runWithResources(root)
        assertTrue(api.errors.isEmpty(), api.errors.joinToString())
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val after = kotlinx.serialization.json.Json.parseToJsonElement(root.resolve("src/main/resources/assets/minecraft/atlases/blocks.json").readText()) as kotlinx.serialization.json.JsonObject
        val original = (before as kotlinx.serialization.json.JsonObject)["sources"] as kotlinx.serialization.json.JsonArray
        val merged = after["sources"] as kotlinx.serialization.json.JsonArray
        assertEquals(original, kotlinx.serialization.json.JsonArray(merged.dropLast(1)))
        assertEquals("""{"type":"example:modporter_cutout_copies"}""", merged.last().toString())
        assertEquals(before.minus("sources"), after.minus("sources"))
        assertTrue(resources.changes.any { it.ruleId == Neo2612CutoutAtlas.RULE })
        // A repeated resources pass leaves the merged definition unchanged.
        val atlas = Neo2612CutoutAtlas().also { it.request(root, "example:modporter_cutout_copies") }
        assertTrue(Neo2612ResourcesPass(context, cutoutAtlas = atlas).apply(root).changes.none { it.ruleId == Neo2612CutoutAtlas.RULE })
    }

    @Test fun `a mod without a blocks atlas gets one holding only the cutout copy source`() {
        val root = atlasProject("atlas-new")
        val (api, resources) = runWithResources(root)
        assertTrue(api.errors.isEmpty() && resources.errors.isEmpty(), (api.errors + resources.errors).joinToString())
        assertEquals("""{"sources":[{"type":"example:modporter_cutout_copies"}]}""", root.resolve("src/main/resources/assets/minecraft/atlases/blocks.json").readText().trim())
    }

    @Test fun `a shipped atlas whose stitched ids the copies could change fails closed`() {
        val cases = mapOf(
            "prefix" to """{"sources": [{"type": "directory", "source": "block", "prefix": "modporter_cutout/"}]}""",
            "single" to """{"sources": [{"type": "single", "resource": "example:block/a", "sprite": "example:modporter_cutout/minecraft/stone"}]}""",
            "custom" to """{"sources": [{"type": "example:layered", "base": "example:block/a"}]}""",
            "unparsable" to """{"sources": [{"type": "single"}]}""",
            "conditional" to """{"sources": [{"type": "single", "resource": "example:block/a", "neoforge:conditions": [{"type": "neoforge:true"}]}]}""")
        for ((name, atlas) in cases) {
            val root = atlasProject("atlas-$name")
            put(root, "src/main/resources/assets/minecraft/atlases/blocks.json", atlas)
            put(root, "src/main/resources/assets/example/textures/block/minecraft/stone.png", "png")
            val (api, resources) = runWithResources(root)
            assertTrue(api.errors.isEmpty(), api.errors.joinToString())
            assertTrue(resources.errors.any { it.contains("legacy cutout sprite source") }, "$name: " + resources.errors.joinToString())
            assertEquals(atlas, root.resolve("src/main/resources/assets/minecraft/atlases/blocks.json").readText())
        }
        val generated = atlasProject("atlas-generated")
        put(generated, "src/generated/resources/assets/minecraft/atlases/blocks.json", """{"sources": []}""")
        val (_, resources) = runWithResources(generated)
        assertTrue(resources.errors.any { it.contains("outside src/main/resources") }, resources.errors.joinToString())
    }

    @Test fun `a wrapper model, its baking result replacement and a block model read port onto the legacy model runtime`() {
        val root = project("wrapper", wrapper)
        val atlas = Neo2612CutoutAtlas()
        val result = run(root, atlas)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals("example:modporter_cutout_copies", atlas.requested(root))
        val output = root.resolve("src/main/java/example/MountModel.java").readText()
        assertTrue(output.contains("LegacyBakedModelWrapper<"), output)
        assertTrue(output.contains("com.modporter.generated.example.v2612.client.model.LegacyBakedModels.models(event).replaceAll("), output)
        assertTrue(output.contains("com.modporter.generated.example.v2612.client.model.LegacyBakedModels.block(state).getParticleIcon()"), output)
        assertTrue(output.contains("getModelData(net.minecraft.client.renderer.block.BlockAndTintGetter level"), output)
        assertFalse(output.contains("import net.minecraft.world.level.BlockAndTintGetter;"), output)
        assertTrue(output.contains("LegacyBakedQuad"), output)
        assertTrue(output.contains("import net.neoforged.neoforge.model.data.*;"), output)
        val model = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model")
        for (name in listOf("LegacyBakedModel", "LegacyBakedModelWrapper", "LegacyBakedQuad", "LegacyBakedModels", "LegacyBlockModelBridge",
                "LegacyItemModelBridge", "LegacyCutoutSprites", "LegacyLayers", "LegacyRenderTypes", "LegacyChunkRenderTypeSet")) {
            assertTrue(model.resolve("$name.java").isRegularFile(), name)
        }
        val models = model.resolve("LegacyBakedModels.java").readText()
        assertTrue(models.contains("\"example:item/mount\", \"TRANSLUCENT\""), models)
        assertTrue(models.contains("\"example:item/rod\", \";overrides\""), models)
        assertTrue(model.resolve("LegacyLayers.java").readText().contains("Map.entry(\"minecraft:glass\", \"CUTOUT\")"))
        val layers = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyBlockLayers.java").readText()
        assertTrue(layers.contains("model instanceof Prelayered ? model : new Layered("), layers)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyBakedModelBreakingMixin.java").readText()
            .contains("bridge.breaking(level, state.blockPos(), state.blockState())"))
    }

    /** The benchmark's consumer shapes: a held dispatcher meshing a block per render type, single blocks, a standalone model's quads, an item particle. */
    private val consumers = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.Minecraft;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.RenderType;
        import net.minecraft.client.renderer.Sheets;
        import net.minecraft.client.renderer.block.BlockRenderDispatcher;
        import net.minecraft.client.resources.model.BakedModel;
        import net.minecraft.client.resources.model.ModelResourceLocation;
        import net.minecraft.core.BlockPos;
        import net.minecraft.core.Direction;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.util.RandomSource;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemDisplayContext;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.level.block.state.BlockState;
        import net.neoforged.neoforge.client.event.ModelEvent;
        import net.neoforged.neoforge.client.model.data.ModelData;
        public class Consumers {
            static final ModelResourceLocation SHIELD = new ModelResourceLocation(ResourceLocation.fromNamespaceAndPath("example", "item/shield"), "standalone");
            void falling(Level world, BlockState state, BlockPos pos, PoseStack stack, MultiBufferSource buffer) {
                BlockRenderDispatcher dispatcher = Minecraft.getInstance().getBlockRenderer();
                var model = dispatcher.getBlockModel(state);
                for (var renderType : model.getRenderTypes(state, RandomSource.create(42L), ModelData.EMPTY))
                    dispatcher.getModelRenderer().tesselateBlock(world, model, state, pos, stack, buffer.getBuffer(renderType), false, RandomSource.create(42L), 42L, 0, ModelData.EMPTY, renderType);
            }
            void single(BlockState state, PoseStack stack, MultiBufferSource buffers) {
                BlockRenderDispatcher held = Minecraft.getInstance().getBlockRenderer();
                held.renderSingleBlock(state, stack, buffers, 15, 0, ModelData.EMPTY, null);
                Minecraft.getInstance().getBlockRenderer().renderSingleBlock(state, stack, buffers, 15, 0, ModelData.EMPTY, RenderType.cutout());
            }
            boolean missing() {
                var manager = Minecraft.getInstance().getModelManager();
                var selected = manager.getModel(SHIELD);
                return selected == manager.getMissingModel();
            }
            void shield(PoseStack stack, MultiBufferSource buffer, RandomSource random) {
                BakedModel model = Minecraft.getInstance().getModelManager().getModel(SHIELD);
                Minecraft.getInstance().getItemRenderer().renderQuadList(stack, buffer.getBuffer(Sheets.translucentCullBlockSheet()),
                    model.getQuads(null, Direction.UP, random, ModelData.EMPTY, Sheets.translucentCullBlockSheet()), ItemStack.EMPTY, 15, 0);
            }
            Object particle(Item item) {
                return Minecraft.getInstance().getItemRenderer().getItemModelShaper().getItemModel(item).getParticleIcon(ModelData.EMPTY);
            }
            void trophy(PoseStack stack, MultiBufferSource buffers, ItemStack item) {
                BakedModel back = Minecraft.getInstance().getItemRenderer().getItemModelShaper().getModelManager().getModel(SHIELD);
                Minecraft.getInstance().getItemRenderer().render(item, ItemDisplayContext.GUI, false, stack, buffers, 15728880, 0, back.applyTransform(ItemDisplayContext.GUI, stack, false));
            }
            float entity(ItemStack item, Level level, PoseStack stack, MultiBufferSource buffers) {
                BakedModel model = Minecraft.getInstance().getItemRenderer().getModel(item, level, null, 7);
                float scale = model.getTransforms().getTransform(ItemDisplayContext.GROUND).scale.y();
                Minecraft.getInstance().getItemRenderer().render(item, ItemDisplayContext.GROUND, false, stack, buffers, 15, 0, model);
                Minecraft.getInstance().getItemRenderer().renderModelLists(model, item, 15, 0, stack, buffers.getBuffer(Sheets.cutoutBlockSheet()));
                return Minecraft.getInstance().getItemRenderer().getModel(item, level, null, 7).isGui3d() ? scale : 0.0F;
            }
            void skin(ItemStack item, PoseStack stack, MultiBufferSource buffers) {
                Minecraft mc = Minecraft.getInstance();
                BakedModel skinModel = mc.getItemRenderer().getModel(item, null, null, 0);
                mc.getItemRenderer().render(item, ItemDisplayContext.GUI, false, stack, buffers, 15, 0, skinModel);
            }
            Object held(ItemStack item) {
                net.minecraft.client.renderer.entity.ItemRenderer renderer = Minecraft.getInstance().getItemRenderer();
                return renderer.getModel(item, null, null, 0);
            }
            static void standalone(ModelEvent.RegisterAdditional event) {
                event.register(SHIELD);
            }
        }
    """

    @Test fun `a render layer argument follows the single block renderer even outside a model unit`() {
        val root = project("block-layer", """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.RenderType;
            import net.neoforged.neoforge.client.model.data.ModelData;
            class Flower {
                void draw(net.minecraft.world.level.block.state.BlockState state, com.mojang.blaze3d.vertex.PoseStack pose,
                          net.minecraft.client.renderer.MultiBufferSource buffers) {
                    Minecraft.getInstance().getBlockRenderer().renderSingleBlock(state, pose, buffers, 15, 0, ModelData.EMPTY, RenderType.cutout());
                }
            }
        """, "Flower.java")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Flower.java").readText()
        assertTrue("LegacyBlockRenderer.renderSingleBlock" in output && "LegacyRenderTypes.cutout()" in output, output)
    }

    @Test fun `1_21_1 block model consumers port onto the legacy block renderer and the standalone registry`() {
        val root = project("consumers", consumers, "Consumers.java")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Consumers.java").readText()
        val pkg = "com.modporter.generated.example.v2612.client.model"
        assertFalse(output.contains("BlockRenderDispatcher"), output)
        assertTrue(output.contains("var model = $pkg.LegacyBakedModels.block(state);"), output)
        assertTrue(output.contains("$pkg.LegacyBlockRenderer.tesselateBlock(world, model, state, pos, stack, $pkg.LegacyBlockRenderer.target(buffer, renderType), false,"), output)
        assertTrue(output.contains("$pkg.LegacyBlockRenderer.renderSingleBlock(state, stack, buffers, 15, 0, ModelData.EMPTY, null);"), output)
        assertTrue(output.contains("$pkg.LegacyBlockRenderer.renderSingleBlock(state, stack, buffers, 15, 0, ModelData.EMPTY, $pkg.LegacyRenderTypes.cutout());"), output)
        assertTrue(output.contains("$pkg.LegacyBakedModels.model(SHIELD)"), output)
        assertTrue(output.contains("selected == $pkg.LegacyBakedModels.missing()"), output)
        assertTrue(output.contains("var selected = $pkg.LegacyBakedModels.model(SHIELD)"), output)
        assertTrue(output.contains("$pkg.LegacyBlockRenderer.renderQuadList(stack, $pkg.LegacyBlockRenderer.target(buffer, $pkg.LegacyRenderTypes.translucentCullBlockSheet()),"), output)
        assertTrue(output.contains("$pkg.LegacyBakedModels.item(item).getParticleIcon(ModelData.EMPTY)"), output)
        assertTrue(output.contains("$pkg.LegacyBlockRenderer.render(item, ItemDisplayContext.GUI, false, stack, buffers, 15728880, 0, back.applyTransform(ItemDisplayContext.GUI, stack, false));"), output)
        assertTrue(output.contains("model = $pkg.LegacyBakedModels.itemModel(item, level, null, 7);"), output)
        assertTrue(output.contains("model.getTransforms().getTransform(ItemDisplayContext.GROUND).scale().y()"), output)
        assertTrue(output.contains("$pkg.LegacyBlockRenderer.render(item, ItemDisplayContext.GROUND, false, stack, buffers, 15, 0, model);"), output)
        assertTrue(output.contains("$pkg.LegacyBlockRenderer.renderModelLists(model, item, 15, 0, stack, $pkg.LegacyBlockRenderer.target(buffers, Sheets.cutoutBlockSheet()));"), output)
        assertTrue(output.contains("return $pkg.LegacyBakedModels.itemModel(item, level, null, 7).isGui3d() ? scale : 0.0F;"), output)
        assertTrue(output.contains("return $pkg.LegacyBakedModels.itemModel(item, null, null, 0);"), output)
        // The pass-through renderer can use migrated native item definitions for authored overrides.
        assertTrue(output.contains("skinModel = $pkg.LegacyBakedModels.itemModelForRender(item, null, null, 0);"), output)
        assertTrue(output.contains("$pkg.LegacyBlockRenderer.render(item, ItemDisplayContext.GUI, false, stack, buffers, 15, 0, skinModel);"), output)
        assertTrue(result.notes.any { it.text.contains("render, light and depth reads use the 26.1.2 model") &&
            it.text.contains("this project's items with migrated JSON overrides") }, result.notes.joinToString())
        assertFalse(output.contains("ItemRenderer renderer"), output)
        assertTrue(output.contains("ModelEvent.RegisterStandalone event"), output)
        assertTrue(output.contains("$pkg.LegacyBakedModels.registerStandalone(event, SHIELD);"), output)
        val renderer = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyBlockRenderer.java").readText()
        assertTrue(renderer.contains("Map.entry(\"minecraft:chest\", \"ENTITYBLOCK_ANIMATED\")"), renderer)
        assertTrue(renderer.contains("Map.entry(\"net.minecraft.world.level.block.BaseEntityBlock\", \"INVISIBLE\")"), renderer)
        assertTrue(renderer.contains("com.modporter.generated.example.v2612.client.render.LegacyBlockLayers.entityBlockAnimated(state)"), renderer)
        assertFalse(Regex("@[A-Z_]+@").containsMatchIn(renderer), renderer)
        // No item custom renderer transport in this project: the custom-renderer branch fails closed.
        assertTrue(renderer.contains("with the vanilla item renderer"), renderer)
        assertFalse(renderer.contains("instanceof com.modporter.generated.example.v2612.client.render.LegacyClientItemExtensions"), renderer)
        assertTrue(result.notes.any { it.text.contains("tesselateBlock") && it.text.contains("26.1.2 block lighter") }, result.notes.joinToString())
        assertTrue(result.notes.any { it.text.contains("ItemRenderer#render body") }, result.notes.joinToString())
    }

    @Test fun `blocks inheriting the 1_21_1 BaseEntityBlock render shape declare it and an inherited entity block animation fails closed`() {
        val api = api()
        val block = "net/minecraft/world/level/block"
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            public abstract class BlockBehaviour { protected net.minecraft.world.level.block.RenderShape getRenderShape(BlockState state) { return net.minecraft.world.level.block.RenderShape.MODEL; } }
        """)
        put(api, "$block/RenderShape.java", "package net.minecraft.world.level.block; public enum RenderShape { INVISIBLE, ENTITYBLOCK_ANIMATED, MODEL }")
        put(api, "$block/Block.java", "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {}")
        put(api, "$block/BaseEntityBlock.java", """
            package net.minecraft.world.level.block;
            public abstract class BaseEntityBlock extends Block { @Override protected RenderShape getRenderShape(net.minecraft.world.level.block.state.BlockState state) { return RenderShape.INVISIBLE; } }
        """)
        put(api, "$block/SignBlock.java", "package net.minecraft.world.level.block; public abstract class SignBlock extends BaseEntityBlock {}")
        put(api, "$block/StandingSignBlock.java", "package net.minecraft.world.level.block; public class StandingSignBlock extends SignBlock {}")
        put(api, "$block/BarrelBlock.java", """
            package net.minecraft.world.level.block;
            public class BarrelBlock extends BaseEntityBlock { @Override protected RenderShape getRenderShape(net.minecraft.world.level.block.state.BlockState state) { return RenderShape.MODEL; } }
        """)
        put(api, "$block/ChestBlock.java", """
            package net.minecraft.world.level.block;
            public class ChestBlock extends BaseEntityBlock { @Override protected RenderShape getRenderShape(net.minecraft.world.level.block.state.BlockState state) { return RenderShape.ENTITYBLOCK_ANIMATED; } }
        """)
        val source = """
            package example;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.level.block.state.BlockState;
            public class Shapes {
                public static abstract class Trophy extends BaseEntityBlock {
                    void keep() {}
                }
                public static class WallTrophy extends Trophy {}
                public static class Sign extends StandingSignBlock {}
                public static class Barrel extends BarrelBlock {}
                public static class Casket extends BaseEntityBlock {
                    @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.MODEL; }
                }
            }
        """
        val root = project("inherited-shapes", source, "Shapes.java", blocks = false)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Shapes.java").readText()
        val declared = "protected net.minecraft.world.level.block.RenderShape getRenderShape(net.minecraft.world.level.block.state.BlockState state) {"
        assertEquals(2, Regex(Regex.escape(declared)).findAll(output).count(), output)
        assertEquals(2, Regex(Regex.escape("return net.minecraft.world.level.block.RenderShape.INVISIBLE;")).findAll(output).count(), output)
        assertTrue(output.contains("public static class WallTrophy extends Trophy {}"), output)
        assertTrue(output.contains("public static class Barrel extends BarrelBlock {}"), output)
        assertTrue(result.notes.any { it.text.contains("`Trophy`") && it.text.contains("net.minecraft.world.level.block.BaseEntityBlock") }, result.notes.joinToString())
        assertTrue(result.notes.any { it.text.contains("`Sign`") }, result.notes.joinToString())
        // An inherited 1.21.1 ENTITYBLOCK_ANIMATED takes the block layer family's particle-only model and entity-scene gates.
        val chest = project("inherited-chest", "package example; public class MyChest extends net.minecraft.world.level.block.ChestBlock {}", "MyChest.java")
        val chestResult = run(chest)
        assertTrue(chestResult.errors.isEmpty(), chestResult.errors.joinToString())
        assertEquals("package example; public class MyChest extends net.minecraft.world.level.block.ChestBlock {}", chest.resolve("src/main/java/example/MyChest.java").readText())
        val layers = chest.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyBlockLayers.java").readText()
        assertTrue(layers.contains("Set.of(\"example.MyChest\")"), layers)
        put(api, "$block/BedBlock.java", """
            package net.minecraft.world.level.block;
            public class BedBlock extends Block { @Override protected RenderShape getRenderShape(net.minecraft.world.level.block.state.BlockState state) { return RenderShape.ENTITYBLOCK_ANIMATED; } }
        """)
        val bed = project("inherited-bed", "package example; public class MyBed extends net.minecraft.world.level.block.BedBlock {}", "MyBed.java")
        assertTrue(run(bed).errors.any { it.contains("inherited from net.minecraft.world.level.block.BedBlock") && it.contains("entity scenes") })
    }

    @Test fun `a model choosing the vanilla leaves layer by graphics mode reads the cutout leaves option`() {
        fun leaves(choice: String) = """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.resources.model.BakedModel;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.client.ChunkRenderTypeSet;
            import net.neoforged.neoforge.client.model.BakedModelWrapper;
            import net.neoforged.neoforge.client.model.data.ModelData;
            public class LeavesModel extends BakedModelWrapper<BakedModel> {
                public LeavesModel(BakedModel original) { super(original); }
                @Override public ChunkRenderTypeSet getRenderTypes(BlockState state, RandomSource random, ModelData data) {
                    return ChunkRenderTypeSet.of($choice);
                }
            }
        """
        val root = project("leaves", leaves("Minecraft.useFancyGraphics() ? RenderType.cutoutMipped() : RenderType.solid()"), "LeavesModel.java")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/LeavesModel.java").readText()
        val pkg = "com.modporter.generated.example.v2612.client.model"
        assertTrue(output.contains("net.minecraft.client.Minecraft.getInstance().options.cutoutLeaves().get() ? $pkg.LegacyRenderTypes.cutoutMipped() : $pkg.LegacyRenderTypes.solid()"), output)
        assertTrue(result.notes.any { it.text.contains("cutoutLeaves option") }, result.notes.joinToString())
        val other = project("leaves-other", leaves("Minecraft.useFancyGraphics() ? RenderType.cutout() : RenderType.solid()"), "LeavesModel.java")
        assertTrue(run(other).errors.any { it.contains("other than as the vanilla leaves layer") })
    }

    @Test fun `tesselateBlock into a held VertexConsumer writes the layer the caller names through the legacy block renderer`() {
        val structure = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.block.BlockRenderDispatcher;
            import net.minecraft.client.renderer.block.ModelBlockRenderer;
            import net.minecraft.core.BlockPos;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.client.model.data.ModelData;
            public class Structure {
                public interface Builder extends VertexConsumer {}
                void build(Level world, BlockState state, BlockPos pos, PoseStack stack, Builder builder, RandomSource random, RenderType layer) {
                    BlockRenderDispatcher dispatcher = Minecraft.getInstance().getBlockRenderer();
                    ModelBlockRenderer renderer = dispatcher.getModelRenderer();
                    ModelBlockRenderer.enableCaching();
                    var model = dispatcher.getBlockModel(state);
                    long seed = 42L;
                    renderer.tesselateBlock(world, model, state, pos, stack, builder, true, random, seed, 0, ModelData.EMPTY, layer);
                    ModelBlockRenderer.clearCache();
                }
            }
        """
        val root = project("held-consumer", structure, "Structure.java")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Structure.java").readText()
        val pkg = "com.modporter.generated.example.v2612.client.model"
        assertFalse(output.contains("BlockRenderDispatcher dispatcher"), output)
        assertFalse(output.contains("ModelBlockRenderer renderer"), output)
        assertTrue(output.contains("var model = $pkg.LegacyBakedModels.block(state);"), output)
        assertTrue(output.contains("$pkg.LegacyBlockRenderer.tesselateBlock(world, model, state, pos, stack, builder, true, random, seed, 0, ModelData.EMPTY, layer);"), output)
        assertTrue(output.contains("net.minecraft.client.renderer.block.BlockModelLighter.enableCaching();"), output)
        assertTrue(output.contains("net.minecraft.client.renderer.block.BlockModelLighter.clearCache();"), output)
        assertTrue(result.notes.any { it.text.contains("into the VertexConsumer it holds") && it.text.contains("alpha-binarized") }, result.notes.joinToString { it.text })
        assertTrue(result.notes.any { it.text.contains("BlockModelLighter") && it.text.contains("1.21.1 ModelBlockRenderer cache") }, result.notes.joinToString { it.text })
        val renderer = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyBlockRenderer.java").readText()
        assertTrue(renderer.contains("PoseStack poseStack, VertexConsumer consumer,"), renderer)
        assertTrue(renderer.contains("}, renderType == LegacyRenderTypes.CUTOUT, checkSides, random, seed, overlay, data, renderType);"), renderer)
        // The 10-argument overload names no layer, and a held renderer read otherwise has no transport.
        val refused = mapOf(
            "renderer.tesselateBlock(world, model, state, pos, stack, builder, true, random, seed, 0, ModelData.EMPTY, layer);" to
                "renderer.tesselateBlock(world, model, state, pos, stack, builder, true, random, seed, 0);" to "not taken from a buffer source",
            "ModelBlockRenderer.clearCache();" to "ModelBlockRenderer.clearCache(); Object escaped = renderer;" to "is read as",
            // A consumer that saw each quad at 1.21.1 putBulkData has no 26.1.2 entry point contract.
            "public interface Builder extends VertexConsumer {}" to "public interface Builder extends VertexConsumer { default void putBulkData(Object quad) {} }" to
                "example.Structure.Builder overrides")
        for ((case, expected) in refused) {
            val (from, to) = case
            val bad = project("held-consumer-refused-${expected.length}", structure.replace(from, to), "Structure.java")
            val errors = run(bad).errors
            assertTrue(errors.any { it.contains(expected) }, "$to: " + errors.joinToString())
        }
    }

    @Test fun `consumers the legacy block renderer cannot read fail closed precisely`() {
        val cases = mapOf(
            "escaping" to "BlockRenderDispatcher d = Minecraft.getInstance().getBlockRenderer(); keep(d);" to "is read as `keep(d)`",
            "reassigned" to "BlockRenderDispatcher d = Minecraft.getInstance().getBlockRenderer(); d = null; d.getBlockModel(state);" to "is reassigned",
            "reassigned-manager" to "net.minecraft.client.resources.model.ModelManager m = Minecraft.getInstance().getModelManager(); m = null; m.getModel(null);" to "held model manager",
            "escaped-manager" to "net.minecraft.client.resources.model.ModelManager m = Minecraft.getInstance().getModelManager(); keep(m); m.getMissingModel();" to "Missing-model identity",
            "opaque" to "com.mojang.blaze3d.vertex.VertexConsumer c = buffers.getBuffer(RenderType.cutout()); Minecraft.getInstance().getBlockRenderer().getModelRenderer().tesselateBlock(null, null, state, null, stack, c, false, null, 0L, 0, ModelData.EMPTY, null);" to "not taken from a buffer source",
            "item" to "net.minecraft.client.renderer.entity.ItemRenderer r = Minecraft.getInstance().getItemRenderer(); keep(r); r.render(null, net.minecraft.world.item.ItemDisplayContext.GUI, false, stack, buffers, 15, 0, Minecraft.getInstance().getModelManager().getModel(null));" to "render on a renderer other than Minecraft's",
            "transform" to "Minecraft.getInstance().getItemRenderer().getModel(null, null, null, 0).getTransforms().getTransform(net.minecraft.world.item.ItemDisplayContext.GROUND).scale.mul(2.0F);" to "read-only Vector3fc",
            "foil" to "Minecraft.getInstance().getItemRenderer().renderModelLists(null, null, 15, 0, stack, net.minecraft.client.renderer.entity.ItemRenderer.getFoilBuffer(buffers, RenderType.cutout(), true, true));" to "not taken from a buffer source")
        for ((case, expected) in cases) {
            val (name, body) = case
            val root = project("consumer-$name", """
                package example;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.client.renderer.RenderType;
                import net.minecraft.client.renderer.block.BlockRenderDispatcher;
                import net.minecraft.world.level.block.state.BlockState;
                import net.neoforged.neoforge.client.model.data.ModelData;
                public class Bad {
                    static void keep(Object value) {}
                    void draw(BlockState state, PoseStack stack, MultiBufferSource buffers) { $body }
                }
            """, "Bad.java")
            val result = run(root)
            assertTrue(result.errors.any { it.contains(expected) }, "$name: " + result.errors.joinToString())
        }
    }

    @Test fun `quad building, quad transformers and display transforms built in code port onto the legacy quad runtime`() {
        val api = api()
        put(api, "net/neoforged/neoforge/client/model/pipeline/QuadBakingVertexConsumer.java", """
            package net.neoforged.neoforge.client.model.pipeline;
            public class QuadBakingVertexConsumer implements com.mojang.blaze3d.vertex.VertexConsumer {
                public void setSprite(net.minecraft.client.renderer.texture.TextureAtlasSprite sprite) {}
                public net.minecraft.client.renderer.block.model.BakedQuad bakeQuad() { return null; }
            }
        """)
        put(api, "net/neoforged/neoforge/client/model/IQuadTransformer.java", """
            package net.neoforged.neoforge.client.model;
            public interface IQuadTransformer {
                void processInPlace(net.minecraft.client.renderer.block.model.BakedQuad quad);
                default net.minecraft.client.renderer.block.model.BakedQuad process(net.minecraft.client.renderer.block.model.BakedQuad quad) { return quad; }
            }
        """)
        put(api, "net/neoforged/neoforge/client/model/QuadTransformers.java", """
            package net.neoforged.neoforge.client.model;
            public final class QuadTransformers { public static IQuadTransformer applying(com.mojang.math.Transformation transform) { return null; } }
        """)
        val source = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.math.Transformation;
            import net.minecraft.client.renderer.block.model.BakedQuad;
            import net.minecraft.client.renderer.block.model.ItemTransform;
            import net.minecraft.client.renderer.block.model.ItemTransforms;
            import net.minecraft.client.renderer.texture.TextureAtlasSprite;
            import net.neoforged.neoforge.client.model.IQuadTransformer;
            import net.neoforged.neoforge.client.model.QuadTransformers;
            import net.neoforged.neoforge.client.model.pipeline.QuadBakingVertexConsumer;
            import org.joml.Vector3f;
            public class Quads {
                static final ItemTransform HAND = new ItemTransform(new Vector3f(0, 0, 55), new Vector3f(0, 0.12F, 0), new Vector3f(0.85F, 0.85F, 0.85F));
                static final ItemTransforms TRANSFORMS = new ItemTransforms(HAND, HAND, HAND, HAND, ItemTransform.NO_TRANSFORM, ItemTransform.NO_TRANSFORM,
                    ItemTransform.NO_TRANSFORM, ItemTransform.NO_TRANSFORM, com.google.common.collect.ImmutableMap.of());
                static BakedQuad quad(TextureAtlasSprite sprite, Transformation move, PoseStack pose) {
                    QuadBakingVertexConsumer builder = new QuadBakingVertexConsumer();
                    builder.setSprite(sprite);
                    IQuadTransformer transformer = QuadTransformers.applying(move);
                    HAND.apply(false, pose);
                    return transformer.process(builder.bakeQuad());
                }
            }
        """
        val root = project("quads", source, "Quads.java", blocks = false)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Quads.java").readText()
        val pkg = "com.modporter.generated.example.v2612.client.model"
        assertTrue(output.contains("ItemTransform.NO_TRANSFORM, net.minecraft.client.resources.model.cuboid.ItemTransform.NO_TRANSFORM, com.google.common.collect.ImmutableMap.of())"), output)
        assertTrue(output.contains("$pkg.LegacyItemTransforms.apply(HAND, false, pose);"), output)
        val model = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model")
        for (name in listOf("LegacyQuadBakingVertexConsumer", "LegacyQuadTransformer", "LegacyQuadTransformers")) {
            assertTrue(model.resolve("$name.java").isRegularFile(), name)
        }
        assertTrue(result.notes.any { it.text.contains("ON_SHELF") }, result.notes.joinToString())
        val refused = mapOf(
            "copy" to "static final ItemTransforms COPY = new ItemTransforms(TRANSFORMS);" to "copy constructor",
            "equals" to "static final boolean SAME = HAND.equals(ItemTransform.NO_TRANSFORM);" to "ItemTransform#equals")
        for ((case, expected) in refused) {
            val bad = project("quads-${case.first}", source.replace("public class Quads {", "public class Quads {\n    ${case.second}"), "Quads.java", blocks = false)
            assertTrue(run(bad).errors.any { expected in it }, case.first)
        }
    }

    @Test fun `a composite model built in code fails closed until the legacy composite exists`() {
        val root = project("composite", """
            package example;
            public abstract class Layers { abstract net.neoforged.neoforge.client.model.CompositeModel model(); }
        """, "Layers.java")
        val result = run(root)
        assertTrue(result.errors.any { it.contains("composite model built in code") }, result.errors.joinToString())
    }

    /** A 1.21.1 geometry loader in the shapes of the benchmark's door and force field loaders. */
    private val geometry = """
        package example;
        import com.google.gson.JsonDeserializationContext;
        import com.google.gson.JsonObject;
        import com.mojang.math.Transformation;
        import java.util.List;
        import java.util.Map;
        import java.util.function.Function;
        import net.minecraft.client.renderer.RenderType;
        import net.minecraft.client.renderer.block.model.*;
        import net.minecraft.client.renderer.texture.TextureAtlasSprite;
        import net.minecraft.client.resources.model.*;
        import net.minecraft.core.Direction;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.util.RandomSource;
        import net.minecraft.world.inventory.InventoryMenu;
        import net.minecraft.world.level.block.state.BlockState;
        import net.neoforged.neoforge.client.RenderTypeGroup;
        import net.neoforged.neoforge.client.event.ModelEvent;
        import net.neoforged.neoforge.client.model.IDynamicBakedModel;
        import net.neoforged.neoforge.client.model.SimpleModelState;
        import net.neoforged.neoforge.client.model.data.ModelData;
        import net.neoforged.neoforge.client.model.geometry.*;
        import org.joml.Vector3f;
        public class DoorGeometry implements IUnbakedGeometry<DoorGeometry> {
            static final String MOD = "example";
            public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(MOD, "door");
            private final BlockElement element = new BlockElement(new Vector3f(0, 0, 0), new Vector3f(16, 16, 16),
                Map.of(Direction.UP, new BlockElementFace(Direction.UP, 0, "", new BlockFaceUV(null, 0))), null, true);
            @Override
            public BakedModel bake(IGeometryBakingContext context, ModelBaker baker, Function<Material, TextureAtlasSprite> sprites, ModelState state, ItemOverrides overrides) {
                // the root transform composes into the variant state
                ModelState rotated = context.getRootTransform().isIdentity() ? state : new SimpleModelState(state.getRotation().compose(context.getRootTransform()), state.isUvLocked());
                ModelState flat = new SimpleModelState(Transformation.identity());
                TextureAtlasSprite sprite = sprites.apply(new Material(InventoryMenu.BLOCK_ATLAS, ResourceLocation.parse("example:block/door")));
                BakedQuad quad = UnbakedGeometryHelper.bakeElementFace(element, element.faces.get(Direction.UP), sprite, Direction.UP, rotated);
                ResourceLocation hint = context.getRenderTypeHint();
                RenderTypeGroup group = hint != null ? context.getRenderType(hint) : RenderTypeGroup.EMPTY;
                return new Door(List.of(quad), sprite, overrides);
            }
            public static final class Loader implements IGeometryLoader<DoorGeometry> {
                @Override public DoorGeometry read(JsonObject json, JsonDeserializationContext context) { return new DoorGeometry(); }
            }
            public static void register(ModelEvent.RegisterGeometryLoaders event) {
                event.register(ID, new Loader());
            }
            static final class Door implements IDynamicBakedModel {
                private final List<BakedQuad> quads; private final TextureAtlasSprite particle; private final ItemOverrides overrides;
                Door(List<BakedQuad> quads, TextureAtlasSprite particle, ItemOverrides overrides) { this.quads = quads; this.particle = particle; this.overrides = overrides; }
                @Override public List<BakedQuad> getQuads(BlockState state, Direction side, RandomSource random, ModelData data, RenderType type) { return side == null ? List.of() : this.quads; }
                @Override public List<BakedQuad> getQuads(BlockState state, Direction side, RandomSource random) { return List.of(); }
                @Override public boolean useAmbientOcclusion() { return true; }
                @Override public boolean isGui3d() { return true; }
                @Override public boolean usesBlockLight() { return true; }
                @Override public boolean isCustomRenderer() { return false; }
                @Override public TextureAtlasSprite getParticleIcon() { return this.particle; }
                @Override public ItemOverrides getOverrides() { return this.overrides; }
                @Override public net.neoforged.neoforge.client.ChunkRenderTypeSet getRenderTypes(BlockState state, RandomSource random, ModelData data) {
                    return state == null ? net.neoforged.neoforge.client.ChunkRenderTypeSet.of(RenderType.cutout()) : IDynamicBakedModel.super.getRenderTypes(state, random, data);
                }
            }
        }
    """

    private fun geometryProject(name: String, source: String = geometry): Path = atlasProject(name).also { root ->
        root.resolve("src/main/java/example/MountModel.java").deleteExisting()
        put(root, "src/main/java/example/DoorGeometry.java", source)
        put(root, "src/main/resources/assets/example/models/block/door.json",
            """{"parent": "minecraft:block/block", "loader": "example:door", "render_type": "minecraft:cutout", "textures": {"particle": "example:block/door"}}""")
        put(root, "src/main/resources/assets/example/models/block/door_open.json", """{"parent": "example:block/door", "textures": {"particle": "example:block/door_open"}}""")
        put(root, "src/main/resources/assets/example/models/item/door.json", """{"parent": "example:block/door"}""")
        put(root, "src/main/resources/assets/example/blockstates/door.json",
            """{"variants": {"open=false": {"model": "example:block/door"}, "open=true": {"model": "example:block/door_open", "y": 90, "uvlock": true}}}""")
        // Opaque textures: the client layer family proves the 1.21.1 cutout layer of the door by its texels.
        for (name in listOf("door", "door_open")) {
            val file = root.resolve("src/main/resources/assets/example/textures/block/$name.png").also { it.parent.createDirectories() }
            javax.imageio.ImageIO.write(java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, -1) }, "png", file.toFile())
        }
    }

    @Test fun `a geometry loader, its unbaked geometry and its dynamic model port onto the legacy geometry runtime`() {
        val root = geometryProject("geometry")
        val (api, resources) = runWithResources(root)
        assertTrue(api.errors.isEmpty(), api.errors.joinToString())
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val model = "com.modporter.generated.example.v2612.client.model"
        val output = root.resolve("src/main/java/example/DoorGeometry.java").readText()
        assertTrue(output.contains("$model.LegacyUnbakedGeometry<DoorGeometry>"), output)
        assertTrue(output.contains("$model.LegacyGeometries.register(event, ID, new Loader())"), output)
        assertTrue(output.contains("ModelEvent.RegisterLoaders event"), output)
        assertTrue(output.contains("$model.ModelBaker baker"), output)
        assertTrue(output.contains("Function<com.modporter.generated.example.v2612.client.render.LegacyMaterials.Material, TextureAtlasSprite>"), output)
        // One legacy Material per port: the baked runtime uses the generated LegacyMaterials.Material.
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyMaterials.java").exists())
        assertTrue(output.contains("$model.ModelBaker.ModelState rotated"), output)
        assertTrue(output.contains("net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS"), output)
        assertTrue(output.contains("Transformation.IDENTITY"), output)
        assertTrue(output.contains("$model.LegacyUnbakedGeometryHelper.bakeElementFace("), output)
        assertTrue(output.contains("implements LegacyDynamicBakedModel") && output.contains("import $model.LegacyDynamicBakedModel;"), output)
        assertTrue(output.contains("// the root transform composes into the variant state"), output)
        assertTrue(output.contains("$model.LegacyRenderTypes.cutout()"), output)
        assertTrue(output.contains("$model.LegacyDynamicBakedModel.super.getRenderTypes(state, random, data)"), output)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model")
        for (name in listOf("LegacyGeometries", "LegacyFaceBakery", "LegacyBlockElement", "LegacyExtraFaceData", "LegacyModelStates", "LegacyBlockModelBridge")) {
            assertTrue(generated.resolve("$name.java").isRegularFile(), name)
        }
        // The legacy composite loader registers the id the composite resource rewrite names (lead decision 2).
        val composite = generated.resolve("LegacyCompositeModel.java").readText()
        assertTrue(composite.contains("Identifier.fromNamespaceAndPath(\"example\", \"modporter_legacy_composite\")"), composite)
        assertTrue(composite.contains("LegacyGeometries.register(event, LOADER, Loader.INSTANCE)"), composite)
        assertTrue(composite.contains("child.model().parent()"), composite)
        assertFalse(Regex("@[A-Z_]+@").containsMatchIn(composite), composite)
        val geometries = generated.resolve("LegacyGeometries.java").readText()
        for (id in listOf("example:block/door", "example:block/door_open", "example:item/door")) assertTrue(geometries.contains("\"$id\", \"minecraft:cutout\""), geometries)
        val states = kotlinx.serialization.json.Json.parseToJsonElement(root.resolve("src/main/resources/assets/example/blockstates/door.json").readText()).toString()
        assertEquals("""{"variants":{"open=false":{"type":"example:modporter_legacy_geometry","model":"example:block/door"},""" +
            """"open=true":{"type":"example:modporter_legacy_geometry","model":"example:block/door_open","y":90,"uvlock":true}}}""", states)
        assertEquals("""{"model":{"type":"example:modporter_legacy_geometry_item","model":"example:item/door"}}""",
            legacyItemDefinitionPayload(root.resolve("src/main/resources/assets/example/items/door.json").readText(), "example:door"))
        assertFalse(root.resolve("src/main/resources/assets/example/blockstates/mount.json").readText().contains("modporter_legacy_geometry"))
    }

    @Test fun `the 1_21_1 composite loader builder of data generators writes the composite format the resource rewrite reads`() {
        val root = geometryProject("composite-builder")
        put(root, "src/main/java/example/Models.java", """
            package example;
            import net.neoforged.neoforge.client.model.generators.loaders.CompositeModelBuilder;
            public class Models {
                static Object keep(CompositeModelBuilder<?> builder) { return builder; }
            }
        """)
        val api = temp.resolve("api")
        put(api, "net/neoforged/neoforge/client/model/generators/ModelBuilder.java",
            "package net.neoforged.neoforge.client.model.generators; public abstract class ModelBuilder<T extends ModelBuilder<T>> {}")
        put(api, "net/neoforged/neoforge/client/model/generators/loaders/CompositeModelBuilder.java",
            "package net.neoforged.neoforge.client.model.generators.loaders; public class CompositeModelBuilder<T extends net.neoforged.neoforge.client.model.generators.ModelBuilder<T>> {}")
        val (result, resources) = runWithResources(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val builder = root.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/CompositeModelBuilder.java").readText()
        assertTrue(builder.contains("Set.of(\"example:door\")"), builder)
        assertTrue(builder.contains("\"example:modporter_legacy_composite\""), builder)
        assertTrue(builder.contains("renderTypeHint("), builder)
        assertTrue(root.resolve("src/main/java/example/Models.java").readText().contains("import com.modporter.generated.example.v2612.datagen.CompositeModelBuilder;"))
    }

    @Test fun `a library's generated block model builder gets the composite builder its custom loader names`() {
        // Registrate-shaped: a library (no mod id) whose generators name block state types but never the composite builder.
        val root = project("library-block-states", """
            package example;
            import net.neoforged.neoforge.client.model.generators.BlockStateProvider;
            public class States {
                static Object keep(BlockStateProvider provider) { return provider; }
            }
        """, "States.java", mod = false)
        put(temp.resolve("api"), "net/neoforged/neoforge/client/model/generators/BlockStateProvider.java",
            "package net.neoforged.neoforge.client.model.generators; public abstract class BlockStateProvider {}")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val datagen = root.resolve("src/main/java/com/modporter/generated/shared/v2612/datagen")
        val blockModels = datagen.resolve("BlockModelBuilder.java")
        assertTrue(blockModels.isRegularFile() && blockModels.readText().contains("CompositeModelBuilder<BlockModelBuilder>"), "no generated BlockModelBuilder")
        val composite = datagen.resolve("CompositeModelBuilder.java").readText()
        assertTrue(composite.contains("package com.modporter.generated.shared.v2612.datagen;"), composite)
        assertTrue(composite.contains("static final Set<String> LEGACY_LOADERS = Set.of();"), composite)
        assertTrue(composite.contains("\"shared:modporter_legacy_composite\""), composite)
        assertFalse(Regex("@[A-Z_]+@").containsMatchIn(composite), composite)
    }

    @Test fun `blocks whose every variant renders through legacy geometry skip the cutout alpha scan`() {
        val root = geometryProject("geometry-alpha")
        // Texels of alpha 64, which 1.21.1 cutout kept and 26.1.2 CUTOUT discards.
        for (name in listOf("door", "door_open")) {
            val file = root.resolve("src/main/resources/assets/example/textures/block/$name.png")
            javax.imageio.ImageIO.write(java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, 0x40FFFFFF) }, "png", file.toFile())
        }
        val api = api()
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        fun units() = listOf(com.github.javaparser.JavaParser(config).parse(root.resolve("src/main/java/example/DoorGeometry.java")).result.get())
        val covered = com.modporter.rules.neoforge1211to2612.Neo2612BakedModels(root, units(), solver).geometryBlocks()
        assertEquals(setOf("example:door"), covered)
        assertTrue(com.modporter.rules.neoforge1211to2612.Neo2612BlockLayers().projectErrors(root).any { "example:door" in it && "26..127" in it })
        assertTrue(com.modporter.rules.neoforge1211to2612.Neo2612BlockLayers().also { it.binarizedBlocks = covered }.projectErrors(root).none { "example:door" in it })
        // One variant outside the custom geometry renders through the static layer: the block keeps its scan.
        put(root, "src/main/resources/assets/example/blockstates/door.json",
            """{"variants": {"open=false": {"model": "example:block/door"}, "open=true": {"model": "example:block/mount"}}}""")
        assertEquals(emptySet(), com.modporter.rules.neoforge1211to2612.Neo2612BakedModels(root, units(), solver).geometryBlocks())
    }

    @Test fun `geometry shapes without a legacy transport fail closed precisely`() {
        val cases = mapOf(
            "ModelBaker#bake" to geometry.replace("TextureAtlasSprite sprite = sprites", "baker.bake(ResourceLocation.parse(MOD.toUpperCase()), state);\n        TextureAtlasSprite sprite = sprites"),
            "UnbakedGeometryHelper#bakeElements" to geometry.replace("ResourceLocation hint =", "UnbakedGeometryHelper.bakeElements(List.of(element), sprites, state);\n        ResourceLocation hint ="),
            "resolveParents" to geometry.replace("public static final class Loader", "@Override public void resolveParents(Function<ResourceLocation, UnbakedModel> getter, IGeometryBakingContext context) { getter.apply(ID); }\n    public static final class Loader"),
            "compile-time identifier" to geometry.replace("event.register(ID, new Loader())", "event.register(ResourceLocation.parse(MOD.toUpperCase()), new Loader())"))
        for ((message, source) in cases) {
            val result = run(geometryProject("geometry-${message.filter { it.isLetter() }}", source))
            assertTrue(result.errors.any { it.contains(message) }, "$message: " + result.errors.joinToString())
        }
        val weighted = geometryProject("geometry-weighted")
        put(weighted, "src/main/resources/assets/example/blockstates/door.json", """{"variants": {"": [{"model": "example:block/door"}, {"model": "example:block/door_open"}]}}""")
        runWithResources(weighted).let { (api, resources) -> assertTrue(resources.errors.any { it.contains("weighted variant list") }, (api.errors + resources.errors).joinToString()) }
        // A composite with a child reaching the geometry reads through the generated legacy composite loader (lead decision 2):
        // the resource rewrite renames its loader, and the variant bakes it through the legacy geometry block state type.
        val composite = geometryProject("geometry-composite")
        put(composite, "src/main/resources/assets/example/models/block/frame.json", """{"loader": "neoforge:composite", "children": {"door": {"parent": "example:block/door"}}}""")
        put(composite, "src/main/resources/assets/example/blockstates/door.json", """{"variants": {"": {"model": "example:block/frame"}}}""")
        runWithResources(composite).let { (api, resources) -> assertTrue((api.errors + resources.errors).isEmpty(), (api.errors + resources.errors).joinToString()) }
        val frame = composite.resolve("src/main/resources/assets/example/models/block/frame.json").readText()
        assertTrue(frame.contains("\"example:modporter_legacy_composite\""), frame)
        assertTrue(composite.resolve("src/main/resources/assets/example/blockstates/door.json").readText().contains("example:modporter_legacy_geometry"))
        // The NeoForge 21.1 separate-transforms model has no legacy transport yet.
        val separate = geometryProject("geometry-separate")
        put(separate, "src/main/resources/assets/example/models/block/frame.json", """{"loader": "neoforge:separate_transforms", "base": {"parent": "example:block/door"}}""")
        put(separate, "src/main/resources/assets/example/blockstates/door.json", """{"variants": {"": {"model": "example:block/frame"}}}""")
        runWithResources(separate).let { (api, resources) -> assertTrue(resources.errors.any { it.contains("separate_transforms") }, (api.errors + resources.errors).joinToString()) }
    }

    private val tool = """
        package example;
        import com.google.gson.JsonDeserializationContext;
        import com.google.gson.JsonObject;
        import java.util.ArrayList;
        import java.util.HashMap;
        import java.util.function.Function;
        import net.minecraft.client.renderer.block.model.BlockModel;
        import net.minecraft.client.renderer.block.model.ItemOverrides;
        import net.minecraft.client.renderer.texture.TextureAtlasSprite;
        import net.minecraft.client.resources.model.*;
        import net.minecraft.resources.ResourceLocation;
        import net.neoforged.neoforge.client.event.ModelEvent;
        import net.neoforged.neoforge.client.model.geometry.*;
        public class ToolGeometry implements IUnbakedGeometry<ToolGeometry> {
            static final String MOD = "example";
            public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(MOD, "tool");
            private final BlockModel base = new BlockModel(ResourceLocation.fromNamespaceAndPath(MOD, "item/tool_base"), new ArrayList<>(), new HashMap<>(), false, null, null, new ArrayList<>());
            @Override
            public BakedModel bake(IGeometryBakingContext context, ModelBaker baker, Function<Material, TextureAtlasSprite> sprites, ModelState state, ItemOverrides overrides) {
                BakedModel flat = baker.bake(ResourceLocation.fromNamespaceAndPath(MOD, "item/tool_base"), state, sprites);
                return baker.bake(ResourceLocation.fromNamespaceAndPath(MOD, "item/tool_held"), state);
            }
            @Override
            public void resolveParents(Function<ResourceLocation, UnbakedModel> getter, IGeometryBakingContext context) {
                base.resolveParents(getter);
            }
            public static final class Loader implements IGeometryLoader<ToolGeometry> {
                @Override public ToolGeometry read(JsonObject json, JsonDeserializationContext context) { return new ToolGeometry(); }
            }
            public static void register(ModelEvent.RegisterGeometryLoaders event) {
                event.register(ID, new Loader());
            }
        }
    """

    @Test fun `geometry baking compile-time models and resolving the parents of code-built block models marks them as dependencies`() {
        val root = geometryProject("geometry-dependencies")
        put(root, "src/main/java/example/ToolGeometry.java", tool)
        put(root, "src/main/resources/assets/example/models/item/tool_base.json", """{"parent": "minecraft:item/generated", "textures": {"layer0": "example:item/tool"}}""")
        put(root, "src/main/resources/assets/example/models/item/tool_held.json", """{"textures": {"0": "example:item/tool_held"}, "elements": []}""")
        val (api, resources) = runWithResources(root)
        assertTrue(api.errors.isEmpty(), api.errors.joinToString())
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val model = "com.modporter.generated.example.v2612.client.model"
        val output = root.resolve("src/main/java/example/ToolGeometry.java").readText()
        assertTrue(output.contains("private final $model.LegacyBlockModel base = new $model.LegacyBlockModel(Identifier.fromNamespaceAndPath(MOD, \"item/tool_base\")"), output)
        assertFalse(output.contains("import net.minecraft.client.renderer.block.model.BlockModel;"), output)
        assertTrue(output.contains("base.resolveParents(getter);") && output.contains("Function<Identifier, $model.ModelBaker.UnbakedModel> getter"), output)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model")
        assertTrue(generated.resolve("LegacyBlockModel.java").isRegularFile())
        val geometries = generated.resolve("LegacyGeometries.java").readText()
        assertTrue(geometries.contains("\"example.ToolGeometry\", \"example:item/tool_base example:item/tool_held\""), geometries)
        assertTrue(geometries.contains("parametersJson(") && geometries.contains("GENERATED_ITEM_PARENTS"), geometries)
        assertFalse(geometries.contains("@GEOMETRY_DEPENDENCIES@"), geometries)
        // A code-built BlockModel read for anything but resolving its parents keeps failing as a JSON block model in code.
        val read = geometryProject("geometry-dependencies-read")
        put(read, "src/main/java/example/ToolGeometry.java", tool.replace("BakedModel flat =", "Object kept = base;\n        BakedModel flat ="))
        val errors = run(read).errors
        assertTrue(errors.any { it.contains("JSON block model in code") }, errors.joinToString())
    }

    @Test fun `a 1_21_1 model method without a legacy declaration fails closed`() {
        val root = project("unknown", wrapper.replace("public static void bake(", "@Override public boolean isVanillaAdapter() { return false; }\n    public static void bake("))
        val result = run(root)
        assertTrue(result.errors.any { it.contains("isVanillaAdapter") }, result.errors.joinToString())
    }

    private val library = """
        package example;
        import java.util.Collections;
        import java.util.function.Function;
        import net.minecraft.client.renderer.block.model.ItemOverrides;
        import net.minecraft.client.renderer.texture.TextureAtlasSprite;
        import net.minecraft.client.resources.model.BakedModel;
        import net.minecraft.client.resources.model.Material;
        import net.minecraft.client.resources.model.ModelBaker;
        import net.minecraft.client.resources.model.ModelResourceLocation;
        import net.minecraft.client.resources.model.ModelState;
        import net.minecraft.client.resources.model.UnbakedModel;
        import net.minecraft.resources.ResourceLocation;
        public abstract class Dynamic implements BakedModel {
            private final ItemOverrides handler;
            public Dynamic() {
                ModelBaker baker = new ModelBaker() {
                    @Override public Function<Material, TextureAtlasSprite> getModelTextureGetter() { return null; }
                    @Override public BakedModel bake(ResourceLocation location, ModelState state, Function<Material, TextureAtlasSprite> sprites) { return null; }
                    @Override public UnbakedModel getModel(ResourceLocation location) { return null; }
                    @Override public BakedModel bake(ResourceLocation location, ModelState state) { return null; }
                    @Override public UnbakedModel getTopLevelModel(ModelResourceLocation location) {
                        // TODO Auto-generated method stub
                        return null;
                    }
                    @Override public BakedModel bakeUncached(UnbakedModel model, ModelState state, Function<Material, TextureAtlasSprite> sprites) {
                        // TODO Auto-generated method stub
                        return null;
                    }
                };
                this.handler = new ItemOverrides(baker, null, Collections.emptyList(), baker.getModelTextureGetter()) {};
            }
            @Override public ItemOverrides getOverrides() { return handler; }
        }
    """

    @Test fun `a library model keeps its 1_21_1 baker shape and gets only the model types`() {
        val root = project("library", library, "Dynamic.java", mod = false)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Dynamic.java").readText()
        assertTrue(output.contains("import com.modporter.generated.shared.v2612.client.render.LegacyMaterials.Material;"), output)
        assertTrue(output.contains("// TODO Auto-generated method stub"), output)
        assertTrue(output.contains("import com.modporter.generated.shared.v2612.client.model.ModelBaker;"), output)
        assertTrue(output.contains("import com.modporter.generated.shared.v2612.client.model.ModelBaker.UnbakedModel;"), output)
        assertFalse(output.contains("import net.minecraft.client.resources.model.Material;"), output)
        val model = root.resolve("src/main/java/com/modporter/generated/shared/v2612/client/model")
        assertTrue(model.resolve("LegacyBakedModel.java").isRegularFile())
        assertFalse(model.resolve("LegacyBakedModels.java").exists())
    }

    @Test fun `a mod without blocks or a model registry gets the model types only`() {
        val root = project("blockless", library, "Dynamic.java", mod = true, blocks = false)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val model = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model")
        assertFalse(model.resolve("LegacyLayers.java").readText().contains("client.render.LegacyBlockLayers"))
        assertFalse(model.resolve("LegacyBakedModels.java").exists())
        assertFalse(root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyBakedModelBreakingMixin.java").exists())
    }

    @Test fun `a library cannot install models through the baking result`() {
        val root = project("library-registry", wrapper, mod = false)
        val result = run(root)
        assertTrue(result.errors.any { it.contains("linked contract") }, result.errors.joinToString())
    }

    @Test fun `untransported IModelBakerExtension members fail closed`() {
        val source = """
            package example;
            import net.minecraft.client.resources.model.ModelBaker;
            import net.minecraft.client.resources.model.ModelResourceLocation;
            public class UnsupportedBakerCall {
                public Object fetch(ModelBaker baker, ModelResourceLocation location) {
                    return baker.getTopLevelModel(location);
                }
            }
        """
        val root = project("unsupported-baker-ext", source, "UnsupportedBakerCall.java", mod = false)
        val result = run(root)
        assertTrue(result.errors.any {
            it.contains("net.neoforged.neoforge.client.extensions.IModelBakerExtension#getTopLevelModel has no legacy geometry transport")
        }, result.errors.joinToString())
    }

    @Test fun `a project without Java geometry loaders still gets legacy composite runtime and bridge mixins for mixed composites`() {
        val root = project("loaderless-composite", "package example; import net.minecraft.resources.ResourceLocation; class Plain { ResourceLocation id; }", "Plain.java", blocks = false)
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/resources/assets/example/blockstates/display.json", """{"variants": {"": {"model": "example:block/display"}}}""")
        put(root, "src/main/resources/assets/example/models/item/display.json", """{"parent": "example:block/display"}""")
        put(root, "src/main/resources/assets/example/models/block/display.json", """
            {"loader": "neoforge:composite", "parent": "block/block",
             "textures": {"particle": "example:block/mount"},
             "children": {
               "base": {"render_type": "minecraft:cutout_mipped", "textures": {"0": "example:block/mount"}, "elements": []},
               "bulb": {"render_type": "minecraft:translucent", "textures": {"1": "example:block/bulb"}, "elements": []}
             }}
        """)
        val (api, resources) = runWithResources(root)
        assertTrue(api.errors.isEmpty(), api.errors.joinToString())
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model")
        assertTrue(generated.resolve("LegacyGeometries.java").isRegularFile())
        assertTrue(generated.resolve("LegacyCompositeModel.java").isRegularFile())
        val geometries = generated.resolve("LegacyGeometries.java").readText()
        assertTrue(geometries.contains("\"example:block/display\", \"\""), geometries)
        assertTrue(geometries.contains("\"example:item/display\", \"\""), geometries)
        val mixinDir = root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin")
        assertTrue(mixinDir.resolve("LegacyGeometryVariantRootMixin.java").isRegularFile())
        assertTrue(mixinDir.resolve("LegacyGeometryCuboidItemMixin.java").isRegularFile())
        val model = Json.parseToJsonElement(root.resolve("src/main/resources/assets/example/models/block/display.json").readText()).jsonObject
        assertEquals("example:modporter_legacy_composite", model["loader"]!!.jsonPrimitive.content)
        val state = Json.parseToJsonElement(root.resolve("src/main/resources/assets/example/blockstates/display.json").readText()).jsonObject
        assertEquals("example:modporter_legacy_geometry", state["variants"]!!.jsonObject[""]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test fun `models with out-of-bounds cuboid UVs register FaceBakery UV bounds mixin and in-bounds models do not`() {
        val clean = project("uv-clean", "package example; import net.minecraft.resources.ResourceLocation; class Clean { ResourceLocation id; }", "Clean.java")
        assertTrue(run(clean).errors.isEmpty())
        assertFalse(clean.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyFaceBakeryUvBoundsMixin.java").exists())

        val oob = project("uv-oob", "package example; import net.minecraft.resources.ResourceLocation; class Oob { ResourceLocation id; }", "Oob.java")
        put(oob, "src/main/resources/assets/example/models/block/motor.json", """
            {"parent": "block/block", "textures": {"0": "example:block/motor", "particle": "#0"},
             "elements": [{"from": [0,0,0], "to": [16,16,16], "faces": {"north": {"uv": [14, 4, 20, 10], "texture": "#0"}}}]}
        """)
        val res = run(oob)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val mixin = oob.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyFaceBakeryUvBoundsMixin.java")
        assertTrue(mixin.isRegularFile())
        assertTrue(mixin.readText().contains("Math.clamp(rawMaxU / 16.0F, 0.0F, 1.0F)"), mixin.readText())
    }

    @Test fun `LegacyItemModelBridge forwards custom renderer wrappers when custom item renderers exist and fails closed otherwise`() {
        val plain = project("bridge-no-custom-renderer", wrapper)
        assertTrue(run(plain).errors.isEmpty())
        val plainBridge = plain.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyItemModelBridge.java").readText()
        assertTrue(plainBridge.contains("this port generates no legacy item renderer transport for it"), plainBridge)
        assertFalse(plainBridge.contains("LegacyClientItemExtensions"), plainBridge)
        assertFalse(plainBridge.contains("LegacyItemRendererModel"), plainBridge)

        val apiDir = api()
        put(apiDir, "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher.java",
            "package net.minecraft.client.renderer.blockentity; public class BlockEntityRenderDispatcher {}")
        put(apiDir, "net/minecraft/client/model/geom/EntityModelSet.java",
            "package net.minecraft.client.model.geom; public class EntityModelSet {}")
        put(apiDir, "net/minecraft/client/renderer/BlockEntityWithoutLevelRenderer.java", """
            package net.minecraft.client.renderer;
            public class BlockEntityWithoutLevelRenderer {
                public BlockEntityWithoutLevelRenderer(net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher dispatcher,
                    net.minecraft.client.model.geom.EntityModelSet models) {}
                public void renderByItem(net.minecraft.world.item.ItemStack stack, net.minecraft.world.item.ItemDisplayContext context,
                    com.mojang.blaze3d.vertex.PoseStack pose, MultiBufferSource buffers, int light, int overlay) {}
            }
        """)
        put(apiDir, "net/neoforged/neoforge/client/extensions/common/IClientItemExtensions.java", """
            package net.neoforged.neoforge.client.extensions.common;
            public interface IClientItemExtensions {
                default net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer getCustomRenderer() { return null; }
            }
        """)
        val withCustom = project("bridge-with-custom-renderer", wrapper)
        put(withCustom, "src/main/java/example/CustomItemRenderer.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.world.item.ItemDisplayContext;
            import net.minecraft.world.item.ItemStack;
            public class CustomItemRenderer extends BlockEntityWithoutLevelRenderer {
                public CustomItemRenderer() { super(null, null); }
                @Override public void renderByItem(ItemStack stack, ItemDisplayContext context, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {}
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiDir, config)); solver.add(JavaParserTypeSolver(withCustom.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(withCustom)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val renderPkg = "com.modporter.generated.example.v2612.client.render"
        val customBridge = withCustom.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyItemModelBridge.java").readText()
        assertFalse(Regex("@[A-Z_]+@").containsMatchIn(customBridge), customBridge)
        assertTrue(customBridge.contains("IClientItemExtensions.of(item) instanceof $renderPkg.LegacyClientItemExtensions extensions"), customBridge)
        assertTrue(customBridge.contains("layer.setUsesBlockLight(resolved.usesBlockLight());"), customBridge)
        assertTrue(customBridge.contains("layer.setParticleMaterial(new Material.Baked(resolved.getParticleIcon(), false));"), customBridge)
        assertTrue(customBridge.contains("layer.setItemTransform(transform);"), customBridge)
        assertTrue(customBridge.contains("$renderPkg.LegacyItemRendererModel.setupLayer(layer, item, displayContext);"), customBridge)
        assertTrue(customBridge.contains("and the item has no migrated custom renderer (LegacyClientItemExtensions)"), customBridge)

        val rendererModel = withCustom.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyItemRendererModel.java").readText()
        assertFalse(Regex("@[A-Z_]+@").containsMatchIn(rendererModel), rendererModel)
        assertTrue(rendererModel.contains("public static void setupLayer("), rendererModel)

        val blockRenderer = withCustom.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyBlockRenderer.java").readText()
        assertFalse(Regex("@[A-Z_]+@").containsMatchIn(blockRenderer), blockRenderer)
        assertTrue(blockRenderer.contains("IClientItemExtensions.of(stack) instanceof $renderPkg.LegacyClientItemExtensions extensions"), blockRenderer)
    }

    @Test fun `item models using native 26_1_2 loaders stay readable and unregisterable templates are skipped via BuiltInRegistries`() {
        val root = project("native-item-loaders", wrapper)
        put(root, "src/main/resources/assets/example/models/block/template_obj.json",
            """{"loader": "neoforge:obj", "model": "example:models/block/tub.obj", "render_type": "cutout"}""")
        put(root, "src/main/resources/assets/example/models/item/tub_oak.json",
            """{"parent": "example:block/template_obj"}""")
        put(root, "src/main/resources/assets/example/models/item/empty_item.json",
            """{"loader": "neoforge:empty"}""")
        put(root, "src/main/resources/assets/example/models/item/layered_item.json",
            """{"loader": "neoforge:item_layers", "parent": "minecraft:item/generated", "textures": {"layer0": "example:item/layered"}}""")
        put(root, "src/main/resources/assets/example/models/item/native_composite.json",
            """{"loader": "neoforge:composite", "parent": "block/block", "children": {"a": {"elements": []}, "b": {"elements": []}}}""")
        put(root, "src/main/resources/assets/example/models/item/mixed_composite.json",
            """{"loader": "neoforge:composite", "parent": "block/block", "children": {"a": {"render_type": "cutout", "elements": []}, "b": {"render_type": "translucent", "elements": []}}}""")
        put(root, "src/main/resources/assets/example/models/item/separate_item.json",
            """{"loader": "neoforge:separate_transforms", "base": {"parent": "minecraft:item/generated"}, "perspectives": {}}""")
        put(root, "src/main/resources/assets/example/models/item/separate_item_with_perspectives.json",
            """{"loader": "neoforge:separate_transforms", "base": {"parent": "minecraft:item/generated"}, "perspectives": {"gui": {"parent": "minecraft:item/generated"}}}""")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val models = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyBakedModels.java").readText()
        assertTrue(models.contains("\"example:item/tub_oak\", \"CUTOUT\""), models)
        assertTrue(models.contains("\"example:item/empty_item\", \"\""), models)
        assertTrue(models.contains("\"example:item/layered_item\", \"\""), models)
        assertTrue(models.contains("\"example:item/native_composite\", \"\""), models)
        assertFalse(models.contains("\"example:item/mixed_composite\""), models)
        assertFalse(models.contains("\"example:item/separate_item\""), models)
        assertTrue(models.contains("\"example:item/separate_item_with_perspectives\", \"\""), models)
        assertTrue(models.contains("BuiltInRegistries.ITEM.containsKey(item)"), models)
        assertTrue(models.contains("BuiltInRegistries.ITEM.containsKey(key.id())"), models)
        assertTrue(models.contains("NATIVE_LOADERS"), models)
    }

    @Test fun `weighted blockstate variants reaching legacy composite rewrite cleanly and stay idempotent`() {
        val weightedComposite = geometryProject("weighted-composite")
        put(weightedComposite, "src/main/resources/assets/example/models/block/castle_rune_0.json", """
            {
              "loader": "neoforge:composite",
              "parent": "minecraft:block/block",
              "children": {
                "brick": {"parent": "minecraft:block/stone"},
                "runes": {"parent": "minecraft:block/stone", "render_type": "minecraft:cutout"}
              }
            }
        """.trimIndent())
        put(weightedComposite, "src/main/resources/assets/example/blockstates/castle_rune.json", """
            {"variants": {"": [
              {"model": "example:block/castle_rune_0", "weight": 1},
              {"model": "example:block/castle_rune_0", "y": 90, "weight": 2}
            ]}}
        """.trimIndent())
        runWithResources(weightedComposite).let { (api, resources) ->
            assertTrue((api.errors + resources.errors).isEmpty(), (api.errors + resources.errors).joinToString())
        }
        val blockstateFile = weightedComposite.resolve("src/main/resources/assets/example/blockstates/castle_rune.json")
        val blockstateText = blockstateFile.readText()
        assertTrue(blockstateText.contains("\"type\": \"example:modporter_legacy_geometry\""), blockstateText)
        assertTrue(weightedComposite.resolve("src/main/resources/assets/example/models/block/castle_rune_0.json").readText()
            .contains("\"example:modporter_legacy_composite\""))
        val geometriesText = weightedComposite.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyGeometries.java").readText()
        assertTrue(geometriesText.contains("bakeWeightedVariants"), geometriesText)
        val rootMixinText = weightedComposite.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyGeometryVariantRootMixin.java").readText()
        assertTrue(rootMixinText.contains("bakeWeightedVariants"), rootMixinText)
        // Idempotent when resources pass runs a second time on already-rewritten weighted blockstate + legacy composite.
        val geometry = Neo2612LegacyGeometryResources().apply {
            request(weightedComposite, Neo2612LegacyGeometryResources.Spec("example", setOf("example:door")))
        }
        val secondResources = Neo2612ResourcesPass(context, cutoutAtlas = Neo2612CutoutAtlas(), legacyGeometry = geometry).apply(weightedComposite)
        assertTrue(secondResources.errors.isEmpty(), secondResources.errors.joinToString())
        assertEquals(blockstateText, blockstateFile.readText())
    }

    @Test fun `pure RegisterGeometryLoaders forwarding wrapper transports onto LegacyGeometries and fails closed on non-constant callers`() {
        val wrapperSrc = """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.event.ModelEvent;
            import net.neoforged.neoforge.client.model.geometry.IGeometryLoader;
            public class LoaderEventWrapper {
                private final ModelEvent.RegisterGeometryLoaders e;
                public LoaderEventWrapper(ModelEvent.RegisterGeometryLoaders e) { this.e = e; }
                public void register(ResourceLocation id, IGeometryLoader<?> loader) {
                    e.register(id, loader);
                }
            }
        """
        val clean = project("geometry-forwarding-wrapper", wrapperSrc, "LoaderEventWrapper.java")
        val cleanRes = run(clean)
        assertTrue(cleanRes.errors.isEmpty(), cleanRes.errors.joinToString())
        val out = clean.resolve("src/main/java/example/LoaderEventWrapper.java").readText()
        assertTrue(out.contains("ModelEvent.RegisterLoaders e"), out)
        assertTrue(out.contains("com.modporter.generated.example.v2612.client.model.LegacyGeometries.register(e, id, loader)"), out)
        assertTrue(clean.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyGeometries.java").exists())

        val badCaller = project("geometry-forwarding-wrapper-dynamic-caller", wrapperSrc, "LoaderEventWrapper.java")
        put(badCaller, "src/main/java/example/Caller.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            public class Caller {
                static void bind(LoaderEventWrapper w, ResourceLocation dynamicId) {
                    w.register(dynamicId, null);
                }
            }
        """)
        val badRes = run(badCaller)
        assertTrue(badRes.errors.any { it.contains("not a compile-time identifier") }, badRes.errors.joinToString())
    }

    @Test fun `BlockRenderDispatcher renderBreakingTexture transports onto LegacyBlockRenderer while non-Minecraft receiver fails closed`() {
        val breakingSrc = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockAndTintGetter;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.client.model.data.ModelData;
            public class Breaker {
                public static void draw(BlockState state, BlockPos pos, BlockAndTintGetter level, PoseStack pose, VertexConsumer vc) {
                    Minecraft.getInstance().getBlockRenderer().renderBreakingTexture(state, pos, level, pose, vc, ModelData.EMPTY);
                }
            }
        """
        val root = project("breaking-ok", breakingSrc, "Breaker.java")
        put(root, "src/main/resources/assets/example/blockstates/stone.json", """{"variants": {"": {"model": "example:block/stone"}}}""")
        put(root, "src/main/resources/assets/example/models/block/stone.json", """{"parent": "minecraft:block/cube_all"}""")
        val res = run(root)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val out = root.resolve("src/main/java/example/Breaker.java").readText()
        assertTrue(out.contains("LegacyBlockRenderer.renderBreakingTexture(state, pos, level, pose, vc, ModelData.EMPTY)"), out)
        val gen = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/model/LegacyBlockRenderer.java").readText()
        assertTrue(gen.contains("public static void renderBreakingTexture("), gen)

        val badRoot = project("breaking-bad", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.block.BlockRenderDispatcher;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.BlockAndTintGetter;
            import net.minecraft.world.level.block.state.BlockState;
            public class BadBreaker {
                public static void draw(BlockRenderDispatcher custom, BlockState state, BlockPos pos, BlockAndTintGetter level, PoseStack pose, VertexConsumer vc) {
                    custom.renderBreakingTexture(state, pos, level, pose, vc);
                }
            }
        """, "BadBreaker.java")
        val badRes = run(badRoot)
        assertTrue(badRes.errors.any { "renderBreakingTexture" in it }, badRes.errors.joinToString())
    }

    @Test fun `entity renderer holding BlockRenderDispatcher from context binds renderSingleBlock and refuses escape`() {
        val sdk = api()
        put(sdk, "com/mojang/blaze3d/vertex/PoseStack.java", "package com.mojang.blaze3d.vertex; public class PoseStack {}")
        put(sdk, "net/minecraft/client/renderer/entity/EntityRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public abstract class EntityRenderer<T> {
                public EntityRenderer(EntityRendererProvider.Context context) {}
            }
        """.trimIndent())
        put(sdk, "net/minecraft/client/renderer/entity/EntityRendererProvider.java", """
            package net.minecraft.client.renderer.entity;
            public interface EntityRendererProvider<T> {
                EntityRenderer<T> create(Context context);
                class Context {
                    public net.minecraft.client.renderer.block.BlockRenderDispatcher getBlockRenderDispatcher() { return null; }
                }
            }
        """.trimIndent())
        put(sdk, "net/neoforged/neoforge/client/event/EntityRenderersEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class EntityRenderersEvent {
                public static class RegisterRenderers {
                    public void registerEntityRenderer(Object type, net.minecraft.client.renderer.entity.EntityRendererProvider<Object> factory) {}
                }
            }
        """.trimIndent())
        val okSrc = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.block.BlockRenderDispatcher;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.client.event.EntityRenderersEvent;
            import net.neoforged.neoforge.client.model.data.ModelData;
            public class FallingBlockLikeRenderer extends EntityRenderer<Object> {
                private final BlockRenderDispatcher blockRenderDispatcher;
                public FallingBlockLikeRenderer(EntityRendererProvider.Context context) {
                    super(context);
                    blockRenderDispatcher = context.getBlockRenderDispatcher();
                }
                void draw(BlockState state, PoseStack pose, MultiBufferSource buffers, int light) {
                    blockRenderDispatcher.renderSingleBlock(state, pose, buffers, light, 0, ModelData.EMPTY, null);
                }
                static void register(EntityRenderersEvent.RegisterRenderers event) {
                    event.registerEntityRenderer(null, FallingBlockLikeRenderer::new);
                }
            }
        """.trimIndent()
        val okRoot = project("entity-disp-ok", okSrc, "FallingBlockLikeRenderer.java")
        put(okRoot, "src/main/resources/assets/example/blockstates/stone.json", """{"variants": {"": {"model": "example:block/stone"}}}""")
        put(okRoot, "src/main/resources/assets/example/models/block/stone.json", """{"parent": "minecraft:block/cube_all"}""")
        val okRes = run(okRoot)
        assertTrue(okRes.errors.isEmpty(), okRes.errors.joinToString())
        val okOut = okRoot.resolve("src/main/java/example/FallingBlockLikeRenderer.java").readText()
        assertFalse(okOut.contains("private final BlockRenderDispatcher"), okOut)
        assertTrue(okOut.contains("LegacyBlockRenderer.renderSingleBlock("), okOut)

        val badSrc = okSrc.replace(
            "blockRenderDispatcher.renderSingleBlock(state, pose, buffers, light, 0, ModelData.EMPTY, null);",
            "blockRenderDispatcher.hashCode(); blockRenderDispatcher.renderSingleBlock(state, pose, buffers, light, 0, ModelData.EMPTY, null);"
        )
        val badRoot = project("entity-disp-escape", badSrc, "FallingBlockLikeRenderer.java")
        val badRes = run(badRoot)
        assertTrue(badRes.errors.any { "renderSingleBlock" in it && "held renderer" in it }, badRes.errors.joinToString())
    }

    @Test fun `unreferenced entity renderer holding BlockRenderDispatcher binds var-typed getBlockModel and tesselateBlock and refuses escape`() {
        val sdk = api()
        put(sdk, "com/mojang/blaze3d/vertex/PoseStack.java", "package com.mojang.blaze3d.vertex; public class PoseStack {}")
        put(sdk, "net/minecraft/client/renderer/entity/EntityRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public abstract class EntityRenderer<T> {
                public EntityRenderer(EntityRendererProvider.Context context) {}
            }
        """.trimIndent())
        put(sdk, "net/minecraft/client/renderer/entity/EntityRendererProvider.java", """
            package net.minecraft.client.renderer.entity;
            public interface EntityRendererProvider<T> {
                EntityRenderer<T> create(Context context);
                class Context {
                    public net.minecraft.client.renderer.block.BlockRenderDispatcher getBlockRenderDispatcher() { return null; }
                }
            }
        """.trimIndent())
        val okSrc = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.block.BlockRenderDispatcher;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.core.BlockPos;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.client.model.data.ModelData;
            public class UnusedModelEntityRenderer extends EntityRenderer<Object> {
                private final BlockRenderDispatcher dispatcher;
                public UnusedModelEntityRenderer(EntityRendererProvider.Context context) {
                    super(context);
                    this.dispatcher = context.getBlockRenderDispatcher();
                }
                void draw(Level level, BlockState state, BlockPos pos, PoseStack pose, MultiBufferSource buffers) {
                    var model = this.dispatcher.getBlockModel(state);
                    for (var renderType : model.getRenderTypes(state, RandomSource.create(42L), ModelData.EMPTY))
                        this.dispatcher.getModelRenderer().tesselateBlock(level, model, state, pos, pose, buffers.getBuffer(renderType), false, RandomSource.create(42L), 42L, 0, ModelData.EMPTY, renderType);
                }
            }
        """.trimIndent()
        val okRoot = project("entity-disp-var-ok", okSrc, "UnusedModelEntityRenderer.java")
        put(okRoot, "src/main/resources/assets/example/blockstates/stone.json", """{"variants": {"": {"model": "example:block/stone"}}}""")
        put(okRoot, "src/main/resources/assets/example/models/block/stone.json", """{"parent": "minecraft:block/cube_all"}""")
        val okRes = run(okRoot)
        assertTrue(okRes.errors.isEmpty(), okRes.errors.joinToString())
        val okOut = okRoot.resolve("src/main/java/example/UnusedModelEntityRenderer.java").readText()
        assertFalse(okOut.contains("private final BlockRenderDispatcher"), okOut)
        assertFalse(okOut.contains("getBlockRenderDispatcher"), okOut)
        assertTrue(okOut.contains("LegacyBakedModels.block(state)"), okOut)
        assertTrue(okOut.contains("LegacyBlockRenderer.tesselateBlock("), okOut)
        assertTrue(okOut.contains("LegacyBlockRenderer.target(buffers, renderType)"), okOut)

        val badSrc = okSrc.replace(
            "var model = this.dispatcher.getBlockModel(state);",
            "this.dispatcher.hashCode();\n        var model = this.dispatcher.getBlockModel(state);"
        )
        val badRoot = project("entity-disp-var-escape", badSrc, "UnusedModelEntityRenderer.java")
        val badRes = run(badRoot)
        assertTrue(badRes.errors.any { "getBlockModel" in it && "held renderer" in it }, badRes.errors.joinToString())
    }
}
