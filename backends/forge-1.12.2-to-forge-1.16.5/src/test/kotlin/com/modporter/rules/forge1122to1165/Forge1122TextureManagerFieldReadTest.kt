package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122TextureManagerFieldReadTest {
    @TempDir lateinit var project: Path

    private fun pass(): Forge1122TextureCompatibilityPass {
        val source = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV)
        assumeTrue(source != null && target != null)
        return Forge1122TextureCompatibilityPass(checkNotNull(source), checkNotNull(target))
    }

    @Test fun nativeReadChangesButAuthorOwnedMemberIsNotTouched() {
        val dir = Files.createDirectories(project.resolve("src/main/java"))
        val file = dir.resolve("Read.java")
        Files.writeString(file, """
            import net.minecraft.client.Minecraft;
            class Read {
                Object nativeRead(Minecraft game) { return game.renderEngine; }
                Object ownRead(Local v) { return v.renderEngine; }
                static class Local { Object renderEngine; }
            }
        """.trimIndent())
        val result = pass().apply(project)
        check(result.errors.isEmpty() && result.changeCount == 1) { result.toString() }
        val out = Files.readString(file)
        check(out.contains("return game.textureManager;") && out.contains("return v.renderEngine;"))
    }

    @Test fun aRealLegacyMutationCannotPartiallyRewriteNeighboringRead() {
        val dir = Files.createDirectories(project.resolve("src/main/java"))
        val a = dir.resolve("A.java")
        val b = dir.resolve("B.java")
        val original = """
            import net.minecraft.client.Minecraft;
            class A { Object read(Minecraft m) { return m.renderEngine; } }
        """.trimIndent()
        val mutation = """
            import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
            import net.minecraft.client.renderer.texture.TextureManager;
            class B { void write(TileEntityRendererDispatcher d, TextureManager t) { d.renderEngine = t; } }
        """.trimIndent()
        Files.writeString(a, original)
        Files.writeString(b, mutation)
        val result = pass().apply(project)
        check(result.errors.single().contains("mutation is not") && result.changeCount == 0) { result.toString() }
        check(Files.readString(a)==original && Files.readString(b)==mutation)
    }
}
