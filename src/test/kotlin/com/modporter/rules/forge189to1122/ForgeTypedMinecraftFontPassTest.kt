package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedMinecraftFontPassTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesReadOnEvaluatedMinecraftReceiver() {
        val (pass, root) = fixture()
        val before = """
            package alpha;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.FontRenderer;
            final class Sample {
                Minecraft get(Minecraft owner){return owner;}
                FontRenderer read(Minecraft owner){return get(owner).fontRendererObj;}
            }
        """.trimIndent()
        val unit = write(root, before)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(1, result.acceptedMatches.size, result.toString())
        assertEquals(before.replace("get(owner).fontRendererObj", "get(owner).fontRenderer"), Files.readString(unit))
    }

    @Test fun preservesNativeWriteAndDoesNotCaptureAuthorHomonym() {
        val (pass, root) = fixture()
        val before = """
            package beta;
            final class Sample {
                final Object fontRendererObj = this;
                Object own(Sample namesake){return namesake.fontRendererObj;}
                net.minecraft.client.gui.FontRenderer next(){return null;}
                void put(net.minecraft.client.Minecraft host){host.fontRendererObj=next();}
            }
        """.trimIndent()
        val unit = write(root, before)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(1, result.acceptedMatches.size, result.toString())
        assertEquals(before.replace("host.fontRendererObj", "host.fontRenderer"), Files.readString(unit))
    }

    @Test fun leavesGuiScreenSlotsToTheirOwnRouteAndRequiresWholeTargetAttribution() {
        val (pass, root) = fixture()
        val before = """
            package gamma;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiScreen;
            import net.minecraft.client.gui.FontRenderer;
            final class Sample {
                static class Screen extends GuiScreen { FontRenderer reader(){return this.fontRendererObj;} }
                FontRenderer read(Minecraft host){return host.fontRendererObj;}
            }
        """.trimIndent()
        val unit = write(root, before)
        val result = pass.apply(root)
        assertEquals(0, result.changeCount, result.toString())
        assertTrue(result.errorCount > 0 || result.refusals.isNotEmpty(), result.toString())
        assertEquals(before, Files.readString(unit))
    }

    private fun write(root: Path, input: String): Path = root.resolve("src/main/java/Sample.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it, input)
    }

    private fun fixture(): Pair<ForgeTypedMinecraftFontPass, Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_CLIENT_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact named client SDKs not configured")
        val manifest = temp.resolve("profile")
        Files.writeString(manifest, "${ForgeTypedMinecraftFontPass.profile}\n$old\n$target\n")
        return ForgeTypedMinecraftFontPass(manifest) to temp.resolve("project").toAbsolutePath()
    }
}
