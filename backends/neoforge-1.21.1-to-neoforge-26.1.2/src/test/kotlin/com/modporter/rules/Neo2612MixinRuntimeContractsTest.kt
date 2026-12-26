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
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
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

class Neo2612MixinRuntimeContractsTest {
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
            "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f { public Matrix4f set(Matrix4f o) { return this; } }",
            "org/joml/Vector3f.java" to "package org.joml; public class Vector3f {}",
            "org/joml/Quaternionf.java" to "package org.joml; public class Quaternionf {}",
            "com/mojang/blaze3d/platform/Window.java" to "package com.mojang.blaze3d.platform; public class Window { public long handle() { return 1L; } }",
            "com/mojang/blaze3d/platform/InputConstants.java" to "package com.mojang.blaze3d.platform; public class InputConstants { public static void updateRawMouseInput(Window w, boolean enabled) {} }",
            "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; public class RenderSystem { public static void flipFrame(long window) {} }",
            "com/mojang/blaze3d/opengl/GlDevice.java" to "package com.mojang.blaze3d.opengl; public class GlDevice { public void presentFrame() {} }",
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
            "net/minecraft/client/renderer/culling/Frustum.java" to "package net.minecraft.client.renderer.culling; public class Frustum {}",
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to "package net.minecraft.client.renderer.entity; public class EntityRenderDispatcher {}",
            "net/minecraft/client/renderer/GameRenderer.java" to "package net.minecraft.client.renderer; public class GameRenderer {}",
            "net/minecraft/client/renderer/ItemInHandRenderer.java" to "package net.minecraft.client.renderer; public class ItemInHandRenderer {}",
            "net/minecraft/client/renderer/RenderBuffers.java" to "package net.minecraft.client.renderer; public class RenderBuffers {}",
            "net/minecraft/client/resources/model/ModelManager.java" to "package net.minecraft.client.resources.model; public class ModelManager {}",
            "net/minecraft/client/renderer/state/level/CameraRenderState.java" to "package net.minecraft.client.renderer.state.level; public class CameraRenderState { public final org.joml.Matrix4f projectionMatrix = new org.joml.Matrix4f(); }",
            "net/minecraft/client/CameraType.java" to "package net.minecraft.client; public class CameraType { public boolean isMirrored() { return false; } }",
            "net/minecraft/client/Options.java" to "package net.minecraft.client; public class Options { public CameraType getCameraType() { return new CameraType(); } }",
            "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; public class Minecraft { public net.minecraft.client.multiplayer.ClientLevel level; public Options options; public static Minecraft getInstance() { return new Minecraft(); } }",
            "net/minecraft/client/Camera.java" to "package net.minecraft.client; public class Camera { public net.minecraft.world.entity.Entity entity() { return null; } public boolean isDetached() { return false; } public float getFov() { return 70f; } }",
            "net/minecraft/client/KeyboardHandler.java" to "package net.minecraft.client; public class KeyboardHandler {}",
            "net/minecraft/client/MouseHandler.java" to "package net.minecraft.client; public class MouseHandler {}",
            "net/minecraft/client/input/KeyEvent.java" to "package net.minecraft.client.input; public record KeyEvent(int key, int scancode, int modifiers) {}",
            "net/minecraft/client/input/CharacterEvent.java" to "package net.minecraft.client.input; public record CharacterEvent(int codepoint) {}",
            "net/minecraft/client/input/MouseButtonInfo.java" to "package net.minecraft.client.input; public record MouseButtonInfo(int button, int modifiers) {}",
            "net/minecraft/client/sounds/SoundEngine.java" to "package net.minecraft.client.sounds; public class SoundEngine { public enum PlayResult { STARTED, STARTED_SILENTLY, NOT_STARTED } }",
            "net/minecraft/client/sounds/SoundManager.java" to "package net.minecraft.client.sounds; public class SoundManager {}",
            "net/minecraft/client/resources/sounds/SoundInstance.java" to "package net.minecraft.client.resources.sounds; public interface SoundInstance {}",
            "net/minecraft/client/multiplayer/ClientLevel.java" to "package net.minecraft.client.multiplayer; public class ClientLevel implements net.minecraft.world.level.BlockGetter {}",
            "net/minecraft/world/level/BlockGetter.java" to "package net.minecraft.world.level; public interface BlockGetter {}",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
            "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel {}",
            "net/minecraft/gametest/framework/StructureUtils.java" to "package net.minecraft.gametest.framework; public class StructureUtils {}",
            "net/minecraft/world/level/block/entity/TestInstanceBlockEntity.java" to "package net.minecraft.world.level.block.entity; public class TestInstanceBlockEntity { public net.minecraft.world.phys.AABB getStructureBounds() { return null; } public Object getLevel() { return null; } }",
            "net/minecraft/network/Connection.java" to "package net.minecraft.network; public class Connection {}",
            "net/minecraft/network/PacketSendListener.java" to "package net.minecraft.network; public class PacketSendListener { public void onSuccess() {} }",
            "net/minecraft/network/protocol/Packet.java" to "package net.minecraft.network.protocol; public interface Packet<T> {}",
            "io/netty/channel/ChannelFutureListener.java" to "package io.netty.channel; public interface ChannelFutureListener {}",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; boolean remap() default true; }",
            "org/spongepowered/asm/mixin/Unique.java" to "package org.spongepowered.asm.mixin; public @interface Unique {}",
            "org/spongepowered/asm/mixin/gen/Invoker.java" to "package org.spongepowered.asm.mixin.gen; public @interface Invoker { String value() default \"\"; }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method() default {}; At[] at() default {}; boolean cancellable() default false; }",
            "org/spongepowered/asm/mixin/injection/Redirect.java" to "package org.spongepowered.asm.mixin.injection; public @interface Redirect { String[] method() default {}; At[] at() default {}; }",
            "org/spongepowered/asm/mixin/injection/ModifyArg.java" to "package org.spongepowered.asm.mixin.injection; public @interface ModifyArg { String[] method() default {}; At[] at() default {}; int index() default 0; }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo { public void cancel() {} public boolean isCancelled() { return false; } }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<R> extends CallbackInfo { public CallbackInfoReturnable(String n, boolean c, R r) {} public void setReturnValue(R r) {} public R getReturnValue() { return null; } }",
            "com/llamalad7/mixinextras/injector/wrapmethod/WrapMethod.java" to "package com.llamalad7.mixinextras.injector.wrapmethod; public @interface WrapMethod { String[] method() default {}; }",
            "com/llamalad7/mixinextras/injector/wrapoperation/Operation.java" to "package com.llamalad7.mixinextras.injector.wrapoperation; public interface Operation<R> { R call(Object... args); }"
        ).forEach { (k, v) -> put(api, k, v) }
        return api
    }

    @Test
    fun `transports connection, camera, input, sound, projection, entity render, swapbuffers, and encase mixins generically`() {
        val apiDir = api("api-mixin-contracts")
        val root = temp.resolve("proj-mixin-contracts")
        put(root, "gradle.properties", "mod_id=samplemod\n")

        val connGood = put(root, "src/main/java/sample/ConnGoodMixin.java", """
            package sample;
            import net.minecraft.network.Connection;
            import net.minecraft.network.PacketSendListener;
            import net.minecraft.network.protocol.Packet;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(Connection.class)
            public abstract class ConnGoodMixin {
                @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;Z)V", at = @At("HEAD"))
                private void onSend(Packet<?> packet, PacketSendListener listener, boolean flush, CallbackInfo ci) {
                    System.out.println(packet);
                }
            }
        """)

        val cameraMixin = put(root, "src/main/java/sample/CamMixin.java", """
            package sample;
            import net.minecraft.client.Camera;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.BlockGetter;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(Camera.class)
            public abstract class CamMixin {
                @Inject(method = "setup", at = @At("TAIL"))
                private void onSetup(BlockGetter level, Entity entity, boolean detached, boolean reversed, float partial, CallbackInfo ci) {
                    System.out.println(level.toString() + entity + detached + reversed + partial);
                }
                @Inject(method = "setup", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;move(FFF)V"))
                private void ignoredInvoke(BlockGetter level, Entity entity, boolean detached, boolean reversed, float partial, CallbackInfo ci) {}
            }
        """)

        val soundMixin = put(root, "src/main/java/sample/AudioMixin.java", """
            package sample;
            import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
            import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
            import net.minecraft.client.resources.sounds.SoundInstance;
            import net.minecraft.client.sounds.SoundEngine;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Redirect;
            @Mixin(SoundEngine.class)
            public abstract class AudioMixin {
                @WrapMethod(method = "play")
                private void onPlay(SoundInstance sound, Operation<Void> original) {
                    if (sound == null) return;
                    run(() -> original.call(sound));
                    original.call(sound);
                }
                private void run(Runnable r) { r.run(); }
                @Redirect(method = "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)V",
                    at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/SoundBufferLibrary;getCompleteBuffer(Lnet/minecraft/resources/ResourceLocation;)Ljava/util/concurrent/CompletableFuture;"))
                private Object onBuf(Object lib, Object rl) { return null; }
            }
        """)

        val keyMixin = put(root, "src/main/java/sample/KeyMixin.java", """
            package sample;
            import net.minecraft.client.KeyboardHandler;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(KeyboardHandler.class)
            public abstract class KeyMixin {
                @Invoker("keyPress") protected abstract void invokeKey(long window, int key, int scan, int action, int modifiers);
                @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
                private void onKey(long window, int key, int scan, int action, int modifiers, CallbackInfo ci) {
                    invokeKey(window, key, scan, action, modifiers);
                }
                @Inject(method = "charTyped", at = @At("HEAD"), cancellable = true)
                private void onChar(long window, int codepoint, int modifiers, CallbackInfo ci) {
                    if (codepoint == 0 && modifiers == 0) ci.cancel();
                }
            }
        """)

        val mouseAndInputMixin = put(root, "src/main/java/sample/MouseInputMixin.java", """
            package sample;
            import net.minecraft.client.MouseHandler;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(MouseHandler.class)
            public abstract class MouseInputMixin {
                @Inject(method = "onPress", at = @At("HEAD"), cancellable = true)
                private void onPress(long window, int button, int action, int modifiers, CallbackInfo ci) {
                    if (button == 0 && modifiers == 0) ci.cancel();
                }
            }
        """)

        val rawInputMixin = put(root, "src/main/java/sample/RawInputMixin.java", """
            package sample;
            import com.mojang.blaze3d.platform.InputConstants;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(InputConstants.class)
            public abstract class RawInputMixin {
                @Inject(method = "updateRawMouseInput", at = @At("HEAD"), cancellable = true)
                private static void onRaw(long window, boolean enabled, CallbackInfo ci) {
                    if (window == 0L && enabled) ci.cancel();
                }
            }
        """)

        val gameRendererMixin = put(root, "src/main/java/sample/ProjMixin.java", """
            package sample;
            import net.minecraft.client.renderer.GameRenderer;
            import org.joml.Matrix4f;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.ModifyArg;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(GameRenderer.class)
            public abstract class ProjMixin {
                @ModifyArg(method = "getProjectionMatrix", at = @At(value = "INVOKE", target = "Lorg/joml/Matrix4f;perspective(FFFF)Lorg/joml/Matrix4f;"), index = 2)
                private float nearPlane(float value) { return value * 0.5f; }
                @Inject(method = "getProjectionMatrix", at = @At("RETURN"))
                private void observeProj(double fov, CallbackInfoReturnable<Matrix4f> cir) {
                    if (fov > 0) cir.getReturnValue();
                }
            }
        """)

        val entityRenderGood = put(root, "src/main/java/sample/DispGoodMixin.java", """
            package sample;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(EntityRenderDispatcher.class)
            abstract class DispGoodMixin {
                @Inject(method = "render", at = @At("HEAD"), cancellable = true)
                private <E extends Entity> void skipRender(E entity, double x, double y, double z, float yaw, float pt, PoseStack poses, MultiBufferSource buffers, int light, CallbackInfo ci) {
                    if (entity != null) ci.cancel();
                }
            }
        """)

        val swapMixin = put(root, "src/main/java/sample/SwapMixin.java", """
            package sample;
            import com.mojang.blaze3d.systems.RenderSystem;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Redirect;
            @Mixin(RenderSystem.class)
            public abstract class SwapMixin {
                @Redirect(method = "flipFrame", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
                private static void swap(long window) {}
            }
        """)

        val encaseMixin = put(root, "src/main/java/sample/EncaseMixin.java", """
            package sample;
            import net.minecraft.gametest.framework.StructureUtils;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.phys.AABB;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(StructureUtils.class)
            public abstract class EncaseMixin {
                @Inject(method = "encaseStructure", at = @At("HEAD"), cancellable = true)
                private static void skipEncase(AABB bounds, ServerLevel level, boolean roof, CallbackInfo ci) {
                    if (bounds != null && level != null && roof) ci.cancel();
                }
            }
        """)

        val res1 = runApiPass(root, apiDir)
        assertTrue(res1.errors.isEmpty(), "Expected 0 errors on pass 1: ${res1.errors}")

        // 10. Connection#send PacketSendListener -> ChannelFutureListener
        val connGoodOut = connGood.readText()
        assertContains(connGoodOut, "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V")
        assertContains(connGoodOut, "ChannelFutureListener listener")
        assertFalse(connGoodOut.contains("PacketSendListener"))

        // 11. Camera#setup -> alignWithEntity (+ negative INVOKE)
        val camOut = cameraMixin.readText()
        assertContains(camOut, "method = \"alignWithEntity(F)V\"")
        assertContains(camOut, "private void onSetup(float partial, CallbackInfo ci)")
        assertContains(camOut, ".level;")
        assertContains(camOut, ".entity();")
        assertContains(camOut, ".isDetached();")
        assertContains(camOut, ".isMirrored();")
        assertContains(camOut, "@Inject(method = \"setup\", at = @At(value = \"INVOKE\"")

        // 12 + ResourceLocation descriptor remap
        val soundOut = soundMixin.readText()
        assertContains(soundOut, "PlayResult onPlay(SoundInstance sound, Operation<net.minecraft.client.sounds.SoundEngine.PlayResult> original)")
        assertContains(soundOut, "modporter\$playResult[0] = original.call(sound);")
        assertContains(soundOut, "return modporter\$playResult[0];")
        assertContains(soundOut, "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)Lnet/minecraft/client/sounds/SoundEngine\$PlayResult;")
        assertContains(soundOut, "Lnet/minecraft/resources/Identifier;")
        assertFalse(soundOut.contains("Lnet/minecraft/resources/ResourceLocation;"))

        // 13. KeyboardHandler
        val keyOut = keyMixin.readText()
        assertContains(keyOut, "@org.spongepowered.asm.mixin.gen.Invoker(\"keyPress\")")
        assertContains(keyOut, "modporter\$invokeKeyPress(")
        assertContains(keyOut, "new net.minecraft.client.input.KeyEvent(key, scan, modifiers)")
        assertContains(keyOut, "keyPress(JILnet/minecraft/client/input/KeyEvent;)V")
        assertContains(keyOut, "modporter\$keyEvent.scancode()")
        assertContains(keyOut, "charTyped(JLnet/minecraft/client/input/CharacterEvent;)V")
        assertContains(keyOut, "modporter\$charEvent.codepoint()")

        // 14. MouseHandler & InputConstants#updateRawMouseInput
        val mouseOut = mouseAndInputMixin.readText()
        assertContains(mouseOut, "onButton(JLnet/minecraft/client/input/MouseButtonInfo;I)V")
        assertContains(mouseOut, "modporter\$buttonInfo.button()")
        val rawOut = rawInputMixin.readText()
        assertContains(rawOut, "com.mojang.blaze3d.platform.Window")

        // 15. GameRenderer#getProjectionMatrix -> Camera hook
        val projOut = gameRendererMixin.readText()
        assertContains(projOut, "modporter\$registerCameraProjectionHooks")
        assertContains(projOut, "LegacyCameraProjectionHook.putNearPlaneModifier")
        assertContains(projOut, "LegacyCameraProjectionHook.putProjectionObserver")
        assertFalse(projOut.contains("@ModifyArg"))
        val hookFile = root.resolve("src/main/java/com/modporter/generated/samplemod/v2612/client/LegacyCameraProjectionHook.java")
        val camHookMixin = root.resolve("src/main/java/com/modporter/generated/samplemod/v2612/mixin/LegacyCameraProjectionMixin.java")
        assertTrue(hookFile.exists(), "Expected generated LegacyCameraProjectionHook.java")
        assertTrue(camHookMixin.exists(), "Expected generated LegacyCameraProjectionMixin.java")
        assertContains(hookFile.readText(), "synchronized")
        assertFalse(hookFile.readText().contains("java.lang.reflect"))

        // 16. EntityRenderDispatcher#render -> shouldRender
        val dispGoodOut = entityRenderGood.readText()
        assertContains(dispGoodOut, "shouldRender(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z")
        assertContains(dispGoodOut, "ci.setReturnValue(false)")

        // 17. RenderSystem#flipFrame -> GlDevice#presentFrame
        val swapOut = swapMixin.readText()
        assertContains(swapOut, "targets = \"com.mojang.blaze3d.opengl.GlDevice\"")
        assertContains(swapOut, "remap = false")
        assertContains(swapOut, "method = \"presentFrame\"")
        assertFalse(swapOut.contains("private static void swap"))

        // 18. StructureUtils#encaseStructure -> TestInstanceBlockEntity#encaseStructure
        val encaseOut = encaseMixin.readText()
        assertContains(encaseOut, "@Mixin(net.minecraft.world.level.block.entity.TestInstanceBlockEntity.class)")
        assertContains(encaseOut, "getStructureBounds()")
        assertContains(encaseOut, "skyAccess()")
        assertFalse(encaseOut.contains("private static void skipEncase"))

        // Pass 2 idempotency on all converted files
        val snapshots = listOf(connGood, cameraMixin, soundMixin, keyMixin, mouseAndInputMixin, rawInputMixin, gameRendererMixin, entityRenderGood, swapMixin, encaseMixin)
            .associateWith { it.readText() }
        val res2 = runApiPass(root, apiDir)
        assertTrue(res2.errors.isEmpty(), "Expected 0 errors on pass 2: ${res2.errors}")
        for ((path, expected) in snapshots) {
            assertEquals(expected, path.readText(), "Pass 2 modified $path")
        }
    }

    @Test
    fun `negative and fail-closed guards leave unsafe handlers untouched`() {
        val apiDir = api("api-mixin-neg")
        val root = temp.resolve("proj-mixin-neg")
        put(root, "gradle.properties", "mod_id=samplemod\n")

        val connBad = put(root, "src/main/java/sample/ConnBadMixin.java", """
            package sample;
            import net.minecraft.network.Connection;
            import net.minecraft.network.PacketSendListener;
            import net.minecraft.network.protocol.Packet;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(Connection.class)
            public abstract class ConnBadMixin {
                @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;Z)V", at = @At("HEAD"))
                private void onSend(Packet<?> packet, PacketSendListener listener, boolean flush, CallbackInfo ci) {
                    if (listener != null) listener.onSuccess();
                }
            }
        """)

        val dispBad = put(root, "src/main/java/sample/DispBadMixin.java", """
            package sample;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(EntityRenderDispatcher.class)
            abstract class DispBadMixin {
                @Inject(method = "render", at = @At("HEAD"), cancellable = true)
                private <E extends Entity> void readPoses(E entity, double x, double y, double z, float yaw, float pt, PoseStack poses, MultiBufferSource buffers, int light, CallbackInfo ci) {
                    if (poses != null) ci.cancel();
                }
            }
        """)

        val res = runApiPass(root, apiDir)
        assertTrue(res.errors.isEmpty(), "Expected 0 errors: ${res.errors}")
        assertContains(connBad.readText(), "Lnet/minecraft/network/PacketSendListener;")
        assertContains(dispBad.readText(), "@Inject(method = \"render\", at = @At(\"HEAD\"), cancellable = true)")
    }

    private fun runResourcesPass(project: Path): PassResult {
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(
                PlatformCoordinate("neoforge", "1.21.1"),
                PlatformCoordinate("neoforge", "26.1.2")
            ),
            allowExperimental = true
        )
        return Neo2612ResourcesPass(context).apply(project)
    }

    @Test
    fun `generates zero-reflection optional mixin plugin for Pseudo third-party string targets and is idempotent`() {
        val root = temp.resolve("proj-optional-mixin-pos")
        put(root, "gradle.properties", "mod_id=sample\n")
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[1,)"
            license="MIT"
            [[mods]]
            modId="sample"
            version="1.0.0"
            [[mixins]]
            config="sample.mixins.json"
        """)
        val cfg = put(root, "src/main/resources/sample.mixins.json", """
            {
              "required": true,
              "minVersion": "0.8",
              "package": "sample.mixin",
              "compatibilityLevel": "JAVA_21",
              "client": [
                "OptOverlayMixin",
                "VanillaMixin"
              ]
            }
        """)
        put(root, "src/main/java/sample/mixin/OptOverlayMixin.java", """
            package sample.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Pseudo;
            @Pseudo
            @Mixin(targets = "com.example.optmod.ClientOverlay", remap = false)
            abstract class OptOverlayMixin {}
        """)
        put(root, "src/main/java/sample/mixin/VanillaMixin.java", """
            package sample.mixin;
            import net.minecraft.client.Minecraft;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(Minecraft.class)
            abstract class VanillaMixin {}
        """)

        val res1 = runResourcesPass(root)
        assertTrue(res1.errors.isEmpty(), "Expected 0 errors on pass 1: ${res1.errors}")

        val pluginFile = root.resolve("src/main/java/com/modporter/generated/sample/v2612/mixin/OptionalTargetMixinPlugin.java")
        assertTrue(pluginFile.exists(), "Expected generated OptionalTargetMixinPlugin.java")
        val pluginText = pluginFile.readText()
        assertContains(pluginText, "implements IMixinConfigPlugin")
        assertContains(pluginText, "MixinService.getService().getBytecodeProvider().getClassNode(")
        assertContains(pluginText, "targetClassName,\n                true,")
        assertContains(pluginText, "\"sample.mixin.OptOverlayMixin\"")
        assertContains(pluginText, "public String getRefMapperConfig() {\n        return null;\n    }")
        assertFalse(pluginText.contains("VanillaMixin"), "Non-optional vanilla mixin must not be in OPTIONAL_MIXINS")
        assertFalse(pluginText.contains("Class.forName"))
        assertFalse(pluginText.contains("java.lang.reflect"))
        assertFalse(pluginText.contains("setAccessible"))
        assertFalse(pluginText.contains("getDeclared"))

        val cfgOut = cfg.readText()
        assertContains(cfgOut, "\"plugin\": \"com.modporter.generated.sample.v2612.mixin.OptionalTargetMixinPlugin\"")
        assertContains(cfgOut, "\"OptOverlayMixin\"")
        assertContains(cfgOut, "\"VanillaMixin\"")

        // Pass 2 idempotency
        val cfgSnap = cfgOut
        val pluginSnap = pluginText
        val res2 = runResourcesPass(root)
        assertTrue(res2.errors.isEmpty(), "Expected 0 errors on pass 2: ${res2.errors}")
        assertEquals(cfgSnap, cfg.readText(), "Pass 2 modified sample.mixins.json")
        assertEquals(pluginSnap, pluginFile.readText(), "Pass 2 modified OptionalTargetMixinPlugin.java")
    }

    @Test
    fun `negative guards skip configs with existing plugin, vanilla Pseudo targets, project-owned targets, and non-Pseudo targets`() {
        val root = temp.resolve("proj-optional-mixin-neg")
        put(root, "gradle.properties", "mod_id=sample\n")
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[1,)"
            license="MIT"
            [[mods]]
            modId="sample"
            version="1.0.0"
            [[mixins]]
            config="withplugin.mixins.json"
            [[mixins]]
            config="noguard.mixins.json"
        """)
        val withPlugin = put(root, "src/main/resources/withplugin.mixins.json", """
            {
              "required": true,
              "package": "sample.mixin",
              "plugin": "sample.CustomPlugin",
              "client": ["ExistingPluginOptMixin"]
            }
        """)
        val noGuard = put(root, "src/main/resources/noguard.mixins.json", """
            {
              "required": true,
              "package": "sample.mixin",
              "client": [
                "VanillaPseudoMixin",
                "OwnTargetPseudoMixin",
                "HardTargetMixin"
              ]
            }
        """)
        put(root, "src/main/java/sample/OwnClass.java", "package sample; public class OwnClass {}")
        put(root, "src/main/java/sample/mixin/ExistingPluginOptMixin.java", """
            package sample.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Pseudo;
            @Pseudo
            @Mixin(targets = "com.example.optmod.Foo", remap = false)
            abstract class ExistingPluginOptMixin {}
        """)
        put(root, "src/main/java/sample/mixin/VanillaPseudoMixin.java", """
            package sample.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Pseudo;
            @Pseudo
            @Mixin(targets = "net.minecraft.client.Minecraft", remap = false)
            abstract class VanillaPseudoMixin {}
        """)
        put(root, "src/main/java/sample/mixin/OwnTargetPseudoMixin.java", """
            package sample.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Pseudo;
            @Pseudo
            @Mixin(targets = "sample.OwnClass", remap = false)
            abstract class OwnTargetPseudoMixin {}
        """)
        put(root, "src/main/java/sample/mixin/HardTargetMixin.java", """
            package sample.mixin;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(targets = "com.example.optmod.Bar", remap = false)
            abstract class HardTargetMixin {}
        """)

        val withPluginBefore = withPlugin.readText()
        val noGuardBefore = noGuard.readText()
        val res = runResourcesPass(root)
        assertTrue(res.errors.isEmpty(), "Expected 0 errors: ${res.errors}")
        assertEquals(withPluginBefore, withPlugin.readText(), "Existing plugin must stay untouched")
        assertEquals(noGuardBefore, noGuard.readText(), "Non-qualifying targets must not add a plugin")
        val pluginFile = root.resolve("src/main/java/com/modporter/generated/sample/v2612/mixin/OptionalTargetMixinPlugin.java")
        assertFalse(pluginFile.exists(), "No plugin file should be generated when nothing qualifies")
    }

    @Test
    fun `implements VertexConsumer setLineWidth and setColor(int) on concrete and anonymous impls with negative and idempotency guards`() {
        val apiDir = api("api-vertex-consumer")
        put(apiDir, "com/mojang/blaze3d/vertex/VertexConsumer.java", """
            package com.mojang.blaze3d.vertex;
            public interface VertexConsumer {
                VertexConsumer addVertex(float x, float y, float z);
                VertexConsumer setColor(int r, int g, int b, int a);
            }
        """)
        val root = temp.resolve("proj-vertex-consumer")
        put(root, "gradle.properties", "mod_id=samplemod\n")

        val fakeVc = put(root, "src/main/java/sample/VertexConsumer.java", """
            package sample;
            public interface VertexConsumer {}
        """)

        val implFile = put(root, "src/main/java/sample/VertexConsumers.java", """
            package sample;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            public class VertexConsumers {
                static final class Concrete implements VertexConsumer {
                    @Override public VertexConsumer addVertex(float x, float y, float z) {
                        return new VertexConsumer() {
                            @Override public VertexConsumer addVertex(float a, float b, float c) { return this; }
                            @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
                        };
                    }
                    @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
                }
                static abstract class AbstractImpl implements VertexConsumer {}
                static final class AlreadyImpl implements VertexConsumer {
                    @Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
                    @Override public VertexConsumer setLineWidth(float w) { return this; }
                    @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
                    @Override public VertexConsumer setColor(int argb) { return this; }
                }
                static final class UnrelatedImpl implements sample.VertexConsumer {}
            }
        """)

        val res1 = runApiPass(root, apiDir)
        assertTrue(res1.errors.isEmpty(), "Expected 0 errors on pass 1: ${res1.errors}")
        val out = implFile.readText()
        assertEquals(2, Regex("setLineWidth\\(float ").findAll(out).count() - 1, "Expected 2 added setLineWidth methods (plus 1 existing), got:\n$out")
        assertEquals(2, Regex("setColor\\(int [^,)]+\\)").findAll(out).count() - 1, "Expected 2 added setColor(int) methods (plus 1 existing), got:\n$out")
        assertContains(out, "public com.mojang.blaze3d.vertex.VertexConsumer setLineWidth(float width)")
        assertContains(out, "public com.mojang.blaze3d.vertex.VertexConsumer setColor(int color)")
        assertFalse(fakeVc.readText().contains("setLineWidth"))
        assertFalse(fakeVc.readText().contains("setColor"))

        // Idempotency on pass 2
        val res2 = runApiPass(root, apiDir)
        assertTrue(res2.errors.isEmpty(), "Expected 0 errors on pass 2: ${res2.errors}")
        assertEquals(out, implFile.readText(), "Pass 2 must not duplicate setLineWidth or setColor(int)")
    }
}
