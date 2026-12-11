package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165ClientWindowTest {
    @TempDir lateinit var root: Path

    private fun run(mode: String, source: String, reverse: Boolean = false): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val old = System.getProperty("modporter.clientWindow.source")
        val target = System.getProperty("modporter.clientWindow.target")
        assumeTrue(old != null && target != null, "Requires two pinned stock Forge SDKs")
        val project = Files.createDirectory(root.resolve(mode))
        val f = project.resolve("src/main/java/proof/Probe.java")
        Files.createDirectories(f.parent)
        Files.writeString(f, source)
        val marker = root.resolve("$mode.marker")
        val inputs = if (reverse) "$target\n$old" else "$old\n$target"
        val deps = listOf("oldDist", "newDist", "lwjgl", "opengl").map {
            System.getProperty("modporter.clientWindow.$it")
        }
        assumeTrue(deps.none { it == null }, "Requires pinned compile dependency roles")
        Files.writeString(marker, "${Forge1165ClientWindowPass.profile}\n$inputs\n"+deps.joinToString("\n")+"\n")
        return f to Forge1165ClientWindowPass(marker).apply(project)
    }



    private fun source(body: String, dist: String = "CLIENT") = """
        package proof;
        import net.minecraft.client.MainWindow;
        import net.minecraft.client.Minecraft;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.api.distmarker.OnlyIn;
        @OnlyIn(Dist.$dist)
        public final class Probe {
            public int width() {
                MainWindow w = Minecraft.getInstance().getWindow();
                $body
            }
        }
    """.trimIndent()

    @Test fun localClientReadRebindsWithoutMovingCall() {
        val (f,r)=run("positive",source("return w.getGuiScaledWidth() + w.getGuiScaledHeight();"))
        assertEquals(1,r.changes.size)
        assertTrue(r.errors.isEmpty())
        assertTrue(r.skipped.isEmpty())
        assertTrue(Files.readString(f).contains("com.mojang.blaze3d.platform.Window w = Minecraft.getInstance().getWindow()"))
        assertTrue(Files.readString(f).contains("return w.getGuiScaledWidth() + w.getGuiScaledHeight();"))
    }

    @Test fun dedicatedSideIsNotAdmitted() {
        val before=source("return w.getGuiScaledWidth();","DEDICATED_SERVER")
        val (f,r)=run("server",before)
        assertTrue(r.skipped.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun aliasedOrMutatedLocalsCannotWrite() {
        for ((n,body) in listOf("aliased" to "Object o = w; return w.getGuiScaledWidth();",
            "mutated" to "w = null; return w.getGuiScaledWidth();")) {
            val before=source(body)
            val (f,r)=run(n,before)
            assertTrue(r.skipped.isNotEmpty())
            assertTrue(r.changes.isEmpty())
            assertEquals(before,Files.readString(f))
        }
    }

    @Test fun inverseRolesCannotWrite() {
        val before=source("return w.getGuiScaledWidth();")
        val (f,r)=run("inverse",before,reverse=true)
        assertTrue(r.errors.isNotEmpty())
        assertTrue(r.changes.isEmpty())
        assertEquals(before,Files.readString(f))
    }
}
