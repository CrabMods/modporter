package com.modporter.rules

import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Neo2612BlockEntityVisibilityLifecycleTest {
    @TempDir lateinit var temp: Path

    @Test fun `a controller follows its installed section mesh and leaves with it`() {
        val sources = mapOf(
            "net/minecraft/client/multiplayer/ClientLevel.java" to
                "package net.minecraft.client.multiplayer; public class ClientLevel {}",
            "net/minecraft/client/renderer/chunk/SectionCompiler.java" to
                "package net.minecraft.client.renderer.chunk; public class SectionCompiler { public static class Results {} }",
            "net/minecraft/client/renderer/chunk/SectionMesh.java" to
                "package net.minecraft.client.renderer.chunk; public class SectionMesh {}",
            "net/minecraft/world/level/block/entity/BlockEntity.java" to """
                package net.minecraft.world.level.block.entity;
                import net.minecraft.client.multiplayer.ClientLevel;
                public record BlockEntity(ClientLevel level, boolean[] flags) {
                    public ClientLevel getLevel() { return level; }
                    public boolean isRemoved() { return flags[1]; }
                }
            """,
            "generated/LegacyOffscreenBlocks.java" to template("LegacyOffscreenBlocks"),
            "generated/LegacyOffscreenBlockEntityRenderer.java" to template("LegacyOffscreenBlockEntityRenderer"),
            "probe/Visibility.java" to """
                package probe;
                import java.util.List;
                import java.util.concurrent.atomic.AtomicReference;
                import generated.LegacyOffscreenBlocks;
                import generated.LegacyOffscreenBlockEntityRenderer;
                import net.minecraft.client.multiplayer.ClientLevel;
                import net.minecraft.client.renderer.chunk.SectionCompiler;
                import net.minecraft.client.renderer.chunk.SectionMesh;
                import net.minecraft.world.level.block.entity.BlockEntity;

                public class Visibility {
                    private static final LegacyOffscreenBlockEntityRenderer<BlockEntity> renderer = entity -> entity.flags()[0];

                    public static void verify() {
                        var firstWorld = new ClientLevel();
                        var secondWorld = new ClientLevel();
                        var controller = new BlockEntity(firstWorld, new boolean[]{true, false});
                        var member = new BlockEntity(firstWorld, new boolean[]{false, false});
                        var foreign = new BlockEntity(secondWorld, new boolean[]{true, false});
                        var empty = new SectionMesh();
                        var mesh = new AtomicReference<>(empty);
                        var secondMesh = new AtomicReference<>(empty);
                        var result = new SectionCompiler.Results();
                        if (!LegacyOffscreenBlocks.collect(result, renderer, controller) ||
                            LegacyOffscreenBlocks.collect(result, renderer, member)) throw new AssertionError("wrong classification");
                        LegacyOffscreenBlocks.collect(result, renderer, controller);
                        var compiled = new SectionMesh();
                        LegacyOffscreenBlocks.compiled(compiled, result);
                        check(firstWorld);
                        LegacyOffscreenBlocks.swap(compiled, () -> mesh.getAndSet(compiled));
                        check(firstWorld, controller);
                        check(secondWorld);

                        controller.flags()[0] = false;
                        member.flags()[0] = true;
                        var rebuilt = compile(member);
                        check(firstWorld, controller);
                        LegacyOffscreenBlocks.swap(rebuilt, () -> mesh.getAndSet(rebuilt));
                        check(firstWorld, member);

                        var other = compile(foreign);
                        LegacyOffscreenBlocks.swap(other, () -> secondMesh.getAndSet(other));
                        check(secondWorld, foreign);
                        member.flags()[1] = true;
                        check(firstWorld);
                        LegacyOffscreenBlocks.swap(empty, () -> secondMesh.getAndSet(empty));
                        check(secondWorld);
                    }

                    private static SectionMesh compile(BlockEntity entity) {
                        var result = new SectionCompiler.Results();
                        if (!LegacyOffscreenBlocks.collect(result, renderer, entity)) throw new AssertionError("missing controller");
                        var mesh = new SectionMesh();
                        LegacyOffscreenBlocks.compiled(mesh, result);
                        return mesh;
                    }

                    private static void check(ClientLevel level, BlockEntity... expected) {
                        if (!LegacyOffscreenBlocks.snapshot(level).equals(List.of(expected))) throw new AssertionError("wrong global membership");
                    }
                }
            """
        )
        val files = sources.map { (relative, source) ->
            temp.resolve("src/$relative").also { file ->
                file.parent.createDirectories()
                file.writeText(source.trimIndent())
            }.toString()
        }
        val classes = temp.resolve("classes").createDirectories()
        val diagnostics = ByteArrayOutputStream()
        val options = listOf("-proc:none", "-encoding", "UTF-8", "-d", classes.toString()) + files
        assertEquals(0, assertNotNull(ToolProvider.getSystemJavaCompiler()).run(
            null, diagnostics, diagnostics, *options.toTypedArray()
        ), diagnostics.toString("UTF-8"))
        URLClassLoader(arrayOf(classes.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            loader.loadClass("probe.Visibility").getMethod("verify").invoke(null)
        }
    }

    private fun template(name: String) = assertNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/$name.java.template"
    )).bufferedReader().use { it.readText() }.replace("@PACKAGE@", "generated")
}
