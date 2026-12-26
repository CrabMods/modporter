package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612ClientAndEntityGapsTest {
    @TempDir
    lateinit var temp: Path

    private fun put(root: Path, rel: String, source: String): Path = root.resolve(rel).also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent())
    }

    private fun runApiPass(source: Path, api: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(
                PlatformCoordinate("neoforge", "1.21.1"),
                PlatformCoordinate("neoforge", "26.1.2")
            ),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    private fun api(name: String): Path {
        val api = temp.resolve(name)
        mapOf(
            "org/joml/Vector3fc.java" to "package org.joml; public interface Vector3fc { float x(); float y(); float z(); }",
            "org/joml/Vector3f.java" to "package org.joml; public class Vector3f implements Vector3fc { public float x, y, z; public Vector3f() {} public Vector3f(Vector3fc o) {} @Override public float x() { return x; } @Override public float y() { return y; } @Override public float z() { return z; } public Vector3f normalize() { return this; } }",
            "org/joml/Quaternionfc.java" to "package org.joml; public interface Quaternionfc { float x(); float y(); float z(); float w(); }",
            "org/joml/Quaternionf.java" to "package org.joml; public class Quaternionf implements Quaternionfc { public float x, y, z, w; public Quaternionf() {} public Quaternionf(Quaternionfc o) {} @Override public float x() { return x; } @Override public float y() { return y; } @Override public float z() { return z; } @Override public float w() { return w; } }",
            "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f {}",
            "org/joml/Matrix4fc.java" to "package org.joml; public interface Matrix4fc {}",
            "org/joml/Matrix3x2fStack.java" to "package org.joml; public class Matrix3x2fStack {}",
            "com/mojang/blaze3d/platform/Window.java" to "package com.mojang.blaze3d.platform; public class Window { public int getWidth() { return 1; } public int getHeight() { return 1; } }",
            "com/mojang/blaze3d/platform/NativeImage.java" to "package com.mojang.blaze3d.platform; public class NativeImage implements AutoCloseable { public int[] getPixelsRGBA() { return new int[0]; } public int[] getPixelsABGR() { return new int[0]; } public byte[] asByteArray() { return new byte[0]; } public int getWidth() { return 1; } public int getHeight() { return 1; } @Override public void close() {} }",
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack { public void pushPose() {} public void popPose() {} }",
            "com/mojang/blaze3d/vertex/MeshData.java" to "package com.mojang.blaze3d.vertex; public class MeshData {}",
            "com/mojang/blaze3d/vertex/VertexFormat.java" to "package com.mojang.blaze3d.vertex; public class VertexFormat { public enum Mode { QUADS } public enum IndexType { SHORT } }",
            "com/mojang/blaze3d/vertex/BufferUploader.java" to "package com.mojang.blaze3d.vertex; public class BufferUploader { public static void drawWithShader(MeshData m) {} public static void draw(MeshData m) {} }",
            "com/mojang/blaze3d/vertex/VertexBuffer.java" to "package com.mojang.blaze3d.vertex; public class VertexBuffer { public void draw() {} }",
            "com/mojang/blaze3d/opengl/GlCommandEncoder.java" to "package com.mojang.blaze3d.opengl; public class GlCommandEncoder {}",
            "com/mojang/blaze3d/opengl/GlRenderPass.java" to "package com.mojang.blaze3d.opengl; public class GlRenderPass {}",
            "com/mojang/blaze3d/opengl/GlRenderPipeline.java" to "package com.mojang.blaze3d.opengl; public final class GlRenderPipeline {}",
            "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; public class RenderSystem { public static void polygonOffset(float a, float b) {} public static void enablePolygonOffset() {} public static void disablePolygonOffset() {} public static void enableScissor(int x, int y, int w, int h) {} public static void disableScissor() {} public static void clearColor(float r, float g, float b, float a) {} public static void clear(int m, boolean c) {} public static void viewport(int x, int y, int w, int h) {} public static void setShaderTexture(int u, Object id) {} public static void setShaderTexture(int u, int id) {} }",
            "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; import com.mojang.blaze3d.vertex.PoseStack; public class GuiGraphics { public PoseStack pose() { return null; } public void flush() {} public void nextStratum() {} }",
            "net/minecraft/client/gui/GuiGraphicsExtractor.java" to "package net.minecraft.client.gui; public class GuiGraphicsExtractor { public org.joml.Matrix3x2fStack pose() { return null; } public void nextStratum() {} }",
            "net/minecraft/client/renderer/ShaderInstance.java" to "package net.minecraft.client.renderer; import com.mojang.blaze3d.vertex.*; import com.mojang.blaze3d.platform.Window; import org.joml.Matrix4f; public class ShaderInstance { public void setDefaultUniforms(VertexFormat.Mode m, Matrix4f v, Matrix4f p, Window w) {} public void apply() {} public void clear() {} }",
            "net/minecraft/client/resources/model/ModelBakery.java" to "package net.minecraft.client.resources.model; import net.minecraft.resources.*; public class ModelBakery { public static final FileToIdConverter MODEL_LISTER = null; public static final ModelResourceLocation MISSING_MODEL_VARIANT = null; }",
            "net/minecraft/client/resources/model/ModelResourceLocation.java" to "package net.minecraft.client.resources.model; import net.minecraft.resources.ResourceLocation; public class ModelResourceLocation { public static ModelResourceLocation inventory(ResourceLocation r) { return null; } }",
            "net/minecraft/resources/FileToIdConverter.java" to "package net.minecraft.resources; public class FileToIdConverter { public static FileToIdConverter json(String d) { return null; } }",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return null; } }",
            "net/minecraft/resources/Identifier.java" to "package net.minecraft.resources; public class Identifier { public static Identifier parse(String s) { return null; } }",
            "net/minecraft/server/packs/resources/ResourceManager.java" to "package net.minecraft.server.packs.resources; public interface ResourceManager {}",
            "net/minecraft/client/renderer/texture/AbstractTexture.java" to "package net.minecraft.client.renderer.texture; import net.minecraft.server.packs.resources.ResourceManager; import java.io.IOException; public abstract class AbstractTexture { public void load(ResourceManager rm) throws IOException {} }",
            "net/minecraft/client/renderer/texture/ReloadableTexture.java" to "package net.minecraft.client.renderer.texture; public abstract class ReloadableTexture extends AbstractTexture {}",
            "net/minecraft/client/renderer/texture/SimpleTexture.java" to "package net.minecraft.client.renderer.texture; import net.minecraft.resources.ResourceLocation; public class SimpleTexture extends ReloadableTexture { public SimpleTexture(ResourceLocation id) {} }",
            "net/minecraft/client/renderer/texture/DynamicTexture.java" to "package net.minecraft.client.renderer.texture; public class DynamicTexture extends AbstractTexture {}",
            "net/minecraft/client/renderer/texture/TextureManager.java" to "package net.minecraft.client.renderer.texture; import net.minecraft.resources.*; public class TextureManager { public void register(ResourceLocation id, AbstractTexture tex) {} public void register(Identifier id, AbstractTexture tex) {} }",
            "net/minecraft/network/syncher/EntityDataAccessor.java" to "package net.minecraft.network.syncher; public class EntityDataAccessor<T> {}",
            "net/minecraft/network/syncher/EntityDataSerializers.java" to "package net.minecraft.network.syncher; public class EntityDataSerializers { public static final Object VECTOR3 = new Object(); public static final Object QUATERNION = new Object(); }",
            "net/minecraft/network/syncher/SynchedEntityData.java" to "package net.minecraft.network.syncher; public class SynchedEntityData { public static <T> EntityDataAccessor<T> defineId(Class<?> c, Object s) { return null; } public <T> T get(EntityDataAccessor<T> k) { return null; } }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}",
            "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag {}",
            "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> { public static java.util.Optional<Entity> create(net.minecraft.nbt.CompoundTag tag, net.minecraft.world.level.Level level) { return java.util.Optional.empty(); } }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
            "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity { protected void customServerAiStep() {} protected void customServerAiStep(net.minecraft.server.level.ServerLevel level) {} }",
            "net/minecraft/world/entity/animal/Cow.java" to "package net.minecraft.world.entity.animal; import net.minecraft.world.level.Level; public class Cow extends net.minecraft.world.entity.Mob { public Cow(Object t, Level l) {} }",
            "net/minecraft/world/entity/animal/cow/Cow.java" to "package net.minecraft.world.entity.animal.cow; import net.minecraft.world.level.Level; public class Cow extends net.minecraft.world.entity.Mob { public Cow(Object t, Level l) {} }",
            "net/minecraft/util/thread/BlockableEventLoop.java" to "package net.minecraft.util.thread; public abstract class BlockableEventLoop<R extends Runnable> { public boolean isSameThread() { return true; } public void execute(Runnable r) {} }",
            "net/minecraft/network/PacketProcessor.java" to "package net.minecraft.network; public class PacketProcessor { public boolean isSameThread() { return true; } public void scheduleIfPossible(Runnable r) {} }",
            "net/neoforged/neoforge/common/extensions/ICommonPacketListener.java" to "package net.neoforged.neoforge.common.extensions; public interface ICommonPacketListener { net.minecraft.util.thread.BlockableEventLoop<?> getMainThreadEventLoop(); net.minecraft.network.PacketProcessor getPacketProcessor(); }",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; boolean remap() default true; }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method() default {}; At[] at() default {}; }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Coerce.java" to "package org.spongepowered.asm.mixin.injection; public @interface Coerce {}",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}"
        ).forEach { (k, v) -> put(api, k, v) }
        return api
    }

    @Test
    fun `native image refs and diamond lambda inference rewrite NativeImage and leave non-NativeImage untouched`() {
        val apiDir = api("api-nativeimg")
        val root = temp.resolve("proj-nativeimg")
        put(root, "gradle.properties", "mod_id=samplemod\n")
        val file = put(root, "src/main/java/sample/Images.java", """
            package sample;
            import com.mojang.blaze3d.platform.NativeImage;
            import java.util.function.Function;

            public class Images {
                private record Capture(NativeImage image, String tag) implements AutoCloseable {
                    @Override public void close() {}
                }
                private static final class Box<R extends AutoCloseable> {
                    @FunctionalInterface public interface Encoder<T> {
                        byte[] encode(T value) throws Exception;
                        default int kind() { return 0; }
                    }
                    Box(Encoder<R> encoder) {}
                }
                private static final class Unrelated {
                    public int[] getPixelsRGBA() { return new int[0]; }
                }

                private Box<NativeImage> directBox;
                private Box<Capture> recordBox;

                public void test(Function<NativeImage, int[]> f1, Function<NativeImage, byte[]> f2) {
                    Function<NativeImage, int[]> a = NativeImage::getPixelsRGBA;
                    Function<NativeImage, byte[]> b = NativeImage::asByteArray;
                    directBox = new Box<>(img -> {
                        int[] px = img.getPixelsRGBA();
                        return new byte[px.length];
                    });
                    recordBox = new Box<>(cap -> {
                        var img = cap.image();
                        return img.asByteArray();
                    });
                    Unrelated u = new Unrelated();
                    u.getPixelsRGBA();
                }
            }
        """)
        val res1 = runApiPass(root, apiDir)
        assertTrue(res1.errors.isEmpty(), "Expected 0 errors: ${res1.errors}")
        val out = file.readText()
        assertContains(out, "NativeImage::getPixelsABGR")
        assertContains(out, "LegacyTextures::asPngByteArray")
        assertContains(out, "img.getPixelsABGR()")
        assertContains(out, "LegacyTextures.asPngByteArray(img)")
        assertContains(out, "u.getPixelsRGBA()")
        assertFalse(out.contains("NativeImage::getPixelsRGBA"))
        assertFalse(out.contains("NativeImage::asByteArray"))

        // Idempotency
        val res2 = runApiPass(root, apiDir)
        assertTrue(res2.errors.isEmpty(), "Second pass failed: ${res2.errors}")
        assertEquals(out, file.readText(), "Second pass must be idempotent")
    }

    @Test
    fun `separate-file diamond GenericArchive with AutoCloseable bound and shadowed Encoder R infers NativeImage`() {
        val apiDir = api("api-archive")
        val root = temp.resolve("proj-archive")
        put(root, "gradle.properties", "mod_id=samplemod\n")
        put(root, "src/main/java/sample/GenericArchive.java", """
            package sample;
            import java.nio.file.Path;
            import java.util.Map;
            public final class GenericArchive<R extends AutoCloseable> {
                @FunctionalInterface public interface Encoder<R> {
                    byte[] encode(R image) throws Exception;
                    default Map<String, Long> lastStages() { return Map.of(); }
                }
                public GenericArchive(Path path, Encoder<R> encoder, int a, int b, long c, long d) {}
            }
        """)
        val userFile = put(root, "src/main/java/sample/UseArchive.java", """
            package sample;
            import java.nio.file.Path;
            public class UseArchive {
                private record Cap(com.mojang.blaze3d.platform.NativeImage image, Path file) implements AutoCloseable {
                    @Override public void close() {}
                }
                private static final class OtherCloseable implements AutoCloseable {
                    public int[] getPixelsRGBA() { return new int[0]; }
                    @Override public void close() {}
                }
                private static GenericArchive<com.mojang.blaze3d.platform.NativeImage> direct;
                private static GenericArchive<Cap> wrapped;
                private static GenericArchive<OtherCloseable> other;
                private static byte[] encode(int w, int h, int[] px) { return new byte[0]; }
                public static void start(Path p) {
                    direct = new GenericArchive<>(p, image -> encode(image.getWidth(), image.getHeight(), image.getPixelsRGBA()), 1, 1, 1L, 1L);
                    wrapped = new GenericArchive<>(p, capture -> {
                        var image = capture.image();
                        return encode(image.getWidth(), image.getHeight(), image.getPixelsRGBA());
                    }, 1, 1, 1L, 1L);
                    other = new GenericArchive<>(p, o -> encode(1, 1, o.getPixelsRGBA()), 1, 1, 1L, 1L);
                }
            }
        """)
        val res1 = runApiPass(root, apiDir)
        assertTrue(res1.errors.isEmpty(), "Expected 0 errors on pass 1: ${res1.errors}")
        val out = userFile.readText()
        assertFalse(out.contains("image.getPixelsRGBA()"), "All NativeImage diamond lambda calls must rewrite:\n$out")
        assertContains(out, "image.getPixelsABGR()")
        assertContains(out, "o.getPixelsRGBA()")

        val res2 = runApiPass(root, apiDir)
        assertTrue(res2.errors.isEmpty(), "Expected 0 errors on pass 2: ${res2.errors}")
        assertEquals(0, res2.changes.size, "Pass 2 must be no-op: ${res2.changes}")
        assertEquals(out, userFile.readText())
    }

    @Test
    fun `vector3fc var locals, render system GL, gui flush, shaders, mixin, model bakery, packet loop, cow anon, entity create, abstract texture`() {
        val apiDir = api("api-all")
        val root = temp.resolve("proj-all")
        put(root, "gradle.properties", "mod_id=samplemod\n")

        val mainFile = put(root, "src/main/java/sample/AllContracts.java", """
            package sample;
            import com.mojang.blaze3d.platform.Window;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.BufferUploader;
            import com.mojang.blaze3d.vertex.MeshData;
            import com.mojang.blaze3d.vertex.VertexFormat;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.renderer.ShaderInstance;
            import net.minecraft.client.renderer.texture.AbstractTexture;
            import net.minecraft.client.renderer.texture.TextureManager;
            import net.minecraft.client.resources.model.ModelBakery;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.syncher.EntityDataAccessor;
            import net.minecraft.network.syncher.EntityDataSerializers;
            import net.minecraft.network.syncher.SynchedEntityData;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.packs.resources.ResourceManager;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.animal.Cow;
            import net.neoforged.neoforge.common.extensions.ICommonPacketListener;
            import org.joml.Matrix4f;
            import org.joml.Vector3f;
            import java.io.IOException;

            public class AllContracts {
                private static final EntityDataAccessor<Vector3f> KEY = SynchedEntityData.defineId(AllContracts.class, EntityDataSerializers.VECTOR3);

                public static class PlainBox { public float x = 1, y = 2, z = 3; }
                public static class PlainLoop { public PlainLoop getMainThreadEventLoop() { return this; } public boolean isSameThread() { return true; } }

                public float readVec(SynchedEntityData data) {
                    var v = data.get(KEY);
                    var mutable = data.get(KEY);
                    mutable.normalize();
                    var plain = new PlainBox();
                    return v.x + v.y + v.z + mutable.x + plain.x;
                }

                public void glOps() {
                    RenderSystem.polygonOffset(-1, -1);
                    RenderSystem.enablePolygonOffset();
                    RenderSystem.disablePolygonOffset();
                    RenderSystem.enableScissor(0, 0, 10, 10);
                    RenderSystem.disableScissor();
                    RenderSystem.clearColor(0, 0, 0, 1);
                    RenderSystem.clear(0, false);
                    RenderSystem.viewport(0, 0, 10, 10);
                }

                public void renderHud(GuiGraphics graphics, ResourceLocation id, int glId, MeshData mesh) {
                    graphics.flush();
                    RenderSystem.setShaderTexture(0, glId);
                    RenderSystem.setShaderTexture(0, id);
                    drawHelper(mesh);
                }

                private void drawHelper(MeshData mesh) {
                    BufferUploader.drawWithShader(mesh);
                }

                public void shaders(ShaderInstance shader, VertexFormat.Mode mode, Matrix4f mv, Matrix4f proj, Window w, MeshData mesh) {
                    shader.setDefaultUniforms(mode, mv, proj, w);
                    shader.apply();
                    BufferUploader.draw(mesh);
                    shader.clear();
                }

                public Object models() {
                    return new Object[] { ModelBakery.MODEL_LISTER, ModelBakery.MISSING_MODEL_VARIANT };
                }

                public boolean packetCheck(ICommonPacketListener listener, PlainLoop other, Runnable r) {
                    listener.getMainThreadEventLoop().execute(r);
                    return listener.getMainThreadEventLoop().isSameThread() && other.getMainThreadEventLoop().isSameThread();
                }

                public void entitiesAndTextures(ServerLevel level, CompoundTag tag, TextureManager tm, ResourceLocation id) {
                    EntityType.create(tag, level);
                    Cow cow = new Cow(null, level) {
                        @Override
                        protected void customServerAiStep() {
                            super.customServerAiStep();
                        }
                    };
                    tm.register(id, new AbstractTexture() {
                        @Override
                        public void load(ResourceManager ignored) throws IOException {}
                    });
                }
            }
        """)

        val mixinFile = put(root, "src/main/java/sample/VertexMixin.java", """
            package sample;
            import com.mojang.blaze3d.vertex.VertexBuffer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            @Mixin(value = VertexBuffer.class, remap = false)
            public abstract class VertexMixin {
                @Inject(method = "draw", at = @At("HEAD"))
                private void onDraw(CallbackInfo ci) {}
            }
        """)

        val res1 = runApiPass(root, apiDir)
        assertTrue(res1.errors.isEmpty(), "Expected 0 errors on pass 1: ${res1.errors}")

        val out = mainFile.readText()
        assertContains(out, "EntityDataAccessor<org.joml.Vector3fc>")
        assertContains(out, "v.x() + v.y() + v.z()")
        assertContains(out, "new org.joml.Vector3f(data.get(KEY))")
        assertContains(out, "plain.x")
        assertContains(out, "LegacyRenderSystem.polygonOffset(")
        assertContains(out, "LegacyRenderSystem.enablePolygonOffset()")
        assertContains(out, "LegacyRenderSystem.disablePolygonOffset()")
        assertContains(out, "LegacyRenderSystem.enableScissor(")
        assertContains(out, "LegacyRenderSystem.disableScissor()")
        assertContains(out, "LegacyRenderSystem.clearColor(")
        assertContains(out, "LegacyRenderSystem.clear(")
        assertContains(out, "LegacyRenderSystem.viewport(")
        assertContains(out, "graphics.nextStratum();")
        assertContains(out, "LegacyRenderSystem.setShaderTexture(0, glId)")
        assertContains(out, "LegacyGuiQuads.setActiveTexture(id)")
        assertContains(out, "LegacyShaderInstance.drawMesh(mesh)")
        assertFalse(out.contains("import com.mojang.blaze3d.vertex.BufferUploader;"), out)
        assertContains(out, "FileToIdConverter.json(\"models\")")
        assertContains(out, "LegacyModelResourceLocation.MISSING_MODEL_VARIANT")
        assertContains(out, "listener.getPacketProcessor().scheduleIfPossible(r)")
        assertContains(out, "listener.getPacketProcessor().isSameThread()")
        assertContains(out, "other.getMainThreadEventLoop().isSameThread()")
        assertContains(out, "LegacyPersistence.createEntity(tag, level)")
        assertContains(out, "customServerAiStep(net.minecraft.server.level.ServerLevel modporterLevel)")
        assertContains(out, "super.customServerAiStep(modporterLevel)")
        assertContains(out, "LegacyTextures.register(tm, id, new com.modporter.generated.samplemod.v2612.client.LegacyLoadableAbstractTexture()")

        val mixinOut = mixinFile.readText()
        assertContains(mixinOut, "targets = \"com.mojang.blaze3d.opengl.GlCommandEncoder\"")
        assertContains(mixinOut, "method = \"drawFromBuffers\"")
        assertContains(mixinOut, "@org.spongepowered.asm.mixin.injection.Coerce Object modporter\$pass")

        val genRoot = root.resolve("src/main/java/com/modporter/generated/samplemod/v2612")
        val shaderGen = genRoot.resolve("client/LegacyShaderInstance.java").readText()
        assertContains(shaderGen, "public void setDefaultUniforms(")
        val rsGen = genRoot.resolve("client/LegacyRenderSystem.java").readText()
        assertContains(rsGen, "GlStateManager._polygonOffset(factor, units);")
        assertContains(rsGen, "GlStateManager._scissorBox(x, y, width, height);")
        assertContains(rsGen, "GlStateManager._clear(mask);")
        assertContains(rsGen, "GlStateManager._viewport(x, y, width, height);")
        val texGen = genRoot.resolve("client/LegacyTextures.java").readText()
        assertContains(texGen, "MissingTextureAtlasSprite.generateMissingImage()")
        assertContains(texGen, "texture instanceof LegacyLoadableAbstractTexture loadable")
        assertContains(texGen, "manager.registerAndLoad(id, reloadable)")
        assertTrue(genRoot.resolve("client/LegacyLoadableAbstractTexture.java").exists())
        val bakedGen = genRoot.resolve("client/model/LegacyBakedModels.java").readText()
        assertContains(bakedGen, "LegacyModelResourceLocation.MISSING_MODEL_VARIANT.equals(key)")
        assertContains(bakedGen, "if (key.isStandalone())")
        val locGen = genRoot.resolve("client/model/LegacyModelResourceLocation.java").readText()
        assertContains(locGen, "MISSING_MODEL_VARIANT")

        // Idempotency on ported user sources with generated v2612 helper stubs on classpath
        val root2 = temp.resolve("proj-all-pass2")
        put(root2, "gradle.properties", "mod_id=samplemod\n")
        val mainFile2 = root2.resolve("src/main/java/sample/AllContracts.java").also { it.parent.createDirectories(); it.writeText(out) }
        val mixinFile2 = root2.resolve("src/main/java/sample/VertexMixin.java").also { it.parent.createDirectories(); it.writeText(mixinOut) }
        put(apiDir, "com/modporter/generated/samplemod/v2612/client/LegacyShaderInstance.java", """
            package com.modporter.generated.samplemod.v2612.client;
            import com.mojang.blaze3d.platform.Window;
            import com.mojang.blaze3d.vertex.MeshData;
            import com.mojang.blaze3d.vertex.VertexFormat;
            import org.joml.Matrix4fc;
            public class LegacyShaderInstance {
                public void setDefaultUniforms(VertexFormat.Mode m, Matrix4fc mv, Matrix4fc p, Window w) {}
                public void apply() {}
                public void clear() {}
                public static void drawMesh(MeshData m) {}
            }
        """)
        put(apiDir, "com/modporter/generated/samplemod/v2612/client/LegacyRenderSystem.java", """
            package com.modporter.generated.samplemod.v2612.client;
            public final class LegacyRenderSystem {
                public static void polygonOffset(float a, float b) {}
                public static void enablePolygonOffset() {}
                public static void disablePolygonOffset() {}
                public static void enableScissor(int x, int y, int w, int h) {}
                public static void disableScissor() {}
                public static void clearColor(float r, float g, float b, float a) {}
                public static void clear(int m, boolean c) {}
                public static void viewport(int x, int y, int w, int h) {}
                public static void setShaderTexture(int u, int id) {}
            }
        """)
        put(apiDir, "com/modporter/generated/samplemod/v2612/gui/LegacyGuiQuads.java", """
            package com.modporter.generated.samplemod.v2612.gui;
            import com.mojang.blaze3d.vertex.MeshData;
            import net.minecraft.client.gui.GuiGraphicsExtractor;
            import net.minecraft.resources.Identifier;
            public final class LegacyGuiQuads {
                public static final class ActiveScope implements AutoCloseable { @Override public void close() {} }
                public static ActiveScope beginActive(GuiGraphicsExtractor g) { return new ActiveScope(); }
                public static void setActiveTexture(Identifier id) {}
                public static void drawActiveGuiMesh(MeshData m) {}
            }
        """)
        put(apiDir, "com/modporter/generated/samplemod/v2612/client/model/LegacyModelResourceLocation.java", """
            package com.modporter.generated.samplemod.v2612.client.model;
            public final class LegacyModelResourceLocation {
                public static final LegacyModelResourceLocation MISSING_MODEL_VARIANT = new LegacyModelResourceLocation();
            }
        """)
        put(apiDir, "com/modporter/generated/samplemod/v2612/nbt/LegacyPersistence.java", """
            package com.modporter.generated.samplemod.v2612.nbt;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.Level;
            public final class LegacyPersistence {
                public static void createEntity(CompoundTag tag, Level level) {}
            }
        """)
        put(apiDir, "com/modporter/generated/samplemod/v2612/client/LegacyLoadableAbstractTexture.java", """
            package com.modporter.generated.samplemod.v2612.client;
            import net.minecraft.client.renderer.texture.AbstractTexture;
            public abstract class LegacyLoadableAbstractTexture extends AbstractTexture {}
        """)
        put(apiDir, "com/modporter/generated/samplemod/v2612/client/LegacyTextures.java", """
            package com.modporter.generated.samplemod.v2612.client;
            import net.minecraft.client.renderer.texture.AbstractTexture;
            import net.minecraft.client.renderer.texture.TextureManager;
            import net.minecraft.resources.Identifier;
            public final class LegacyTextures {
                public static void register(TextureManager tm, Identifier id, AbstractTexture tex) {}
            }
        """)
        val res2 = runApiPass(root2, apiDir)
        assertTrue(res2.errors.isEmpty(), "Second pass failed: ${res2.errors}")
        assertEquals(0, res2.changes.size, "Second pass must produce zero changes: ${res2.changes}")
        assertEquals(out, mainFile2.readText(), "Main file second pass must be idempotent")
        assertEquals(mixinOut, mixinFile2.readText(), "Mixin file second pass must be idempotent")
    }
}
