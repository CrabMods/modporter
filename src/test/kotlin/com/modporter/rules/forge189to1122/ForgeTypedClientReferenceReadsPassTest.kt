package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedClientReferenceReadsPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private val profile = ForgeTypedClientReferenceReadsPass.profile

    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_CLIENT_REFERENCE_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return PipelineOptions(routeRuleInputs = Path.of(requireNotNull(manifest)),
            validatedRouteRuleInputProfile = profile)
    }
    private fun rule() = provider.create(context, options()).single()
    private val first = """
        package sample;
        import net.minecraft.client.Minecraft;
        class Fixture {
            private final Minecraft client = Minecraft.getMinecraft();
            Object world(Minecraft mc) { return mc.theWorld; }
            Object player() { return this.client.thePlayer; }
            Object other() { return Minecraft.getMinecraft().thePlayer; }
        }
    """.trimIndent() + "\n"
    private val second = """
        package sample;
        import net.minecraft.client.gui.GuiScreen;
        class Screen extends GuiScreen {
            Object value() { return this.mc.thePlayer; }
        }
    """.trimIndent() + "\n"
    private fun sources(label: String, body: String = first, screen: String = second): Path {
        val root = temp.resolve(label)
        val dir = Files.createDirectories(root.resolve("src/main/java/sample"))
        Files.writeString(dir.resolve("Fixture.java"), body)
        Files.writeString(dir.resolve("Screen.java"), screen)
        return root
    }
    private fun read(root: Path, name: String) = Files.readString(root.resolve("src/main/java/sample/$name.java"))
    private fun held(label: String, body: String = first, screen: String = second) {
        val root = sources(label, body, screen)
        val result = rule().apply(root)
        assertTrue(result.acceptedMatches.isEmpty() && result.changes.isEmpty() &&
            (result.refusals.isNotEmpty() || result.errors.isNotEmpty()), "$label: $result")
        assertEquals(body, read(root, "Fixture"))
        assertEquals(screen, read(root, "Screen"))
    }

    @Test fun optInOnlyAndDistinctFromWholeCompilerProof() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertFalse(provider.create(context, PipelineOptions()).any { profile in it.registeredRuleIds })
        assertEquals(setOf(profile), rule().registeredRuleIds)
        assertTrue(ForgeTypedMinecraftClientFieldPass.profile in provider.routeRuleInputProfiles)
    }

    @Test fun readBothFieldsAndKeepCommentsAndLineEndings() {
        val comment = "// mc.theWorld and this.mc.thePlayer\r\n"
        val crlf = first.replace("\n", "\r\n")
        val root = sources("positive", comment + crlf)
        val preview = rule().analyze(root)
        assertEquals(4, preview.acceptedMatches.size, preview.toString())
        assertEquals(comment + crlf, read(root, "Fixture"))
        assertEquals(second, read(root, "Screen"))
        val result = rule().apply(root)
        assertEquals(4, result.acceptedMatches.size, result.toString())
        assertEquals(2, result.changes.size)
        assertTrue(result.errors.isEmpty() && result.refusals.isEmpty())
        val expected = comment + crlf.replace(".theWorld", ".world").replace(".thePlayer", ".player")
        assertEquals(expected, read(root, "Fixture"))
        assertEquals(second.replace(".thePlayer", ".player"), read(root, "Screen"))
        val again = rule().apply(root)
        assertTrue(again.errors.isEmpty() && again.changes.isEmpty() && again.refusals.isEmpty())
        assertEquals(expected, read(root, "Fixture"))
    }

    @Test fun holdWholeFileSetOnAWrite() {
        held("assign", first.replace("return mc.theWorld;", "mc.theWorld = null; return null;"))
        held("wrapped", first.replace("return mc.theWorld;", "(mc.theWorld) = null; return null;"))
    }

    @Test fun rejectForeignOwnersAndOpenDispatch() {
        held("foreign", screen = """
            package sample;
            class Screen {
                static class Mine { Object thePlayer; }
                Object get(Mine mc) { return mc.thePlayer; }
            }
        """.trimIndent())
        held("mutable", first.replace("private final", "private"))
        held("indirect", first.replace("Object world", "Minecraft next() { return client; } Object world")
            .replace("mc.theWorld", "next().theWorld"))
        held("evaluatedStatic", first.replace("return Minecraft.getMinecraft()", "return client.getMinecraft()"))
    }

    @Test fun retainIndependentTargetErrorsButNotNewOnes() {
        val body = first.replace("return mc.theWorld;", "Object ref = mc.theWorld; return net.minecraft.block.material.Material.water;")
        val root = sources("unrelated", body)
        val result = rule().apply(root)
        assertEquals(4, result.acceptedMatches.size, result.toString())
        assertEquals(body.replace(".thePlayer", ".player").replace(".theWorld", ".world"), read(root, "Fixture"))
        held("newFailure", first.replace("return this.client.thePlayer;", "return this.client.thePlayer.worldObj;"))
    }

    @Test fun holdEscapesBrokenTreesAndMixedNames() {
        held("otherError", first.replace("class Fixture {", "class Fixture { Absent missing;"))
        held("escaped", first.replace("theWorld", "theW\\u006frld"))
        held("gap", first.replace("mc.theWorld", "mc./* note */theWorld"))
        held("mixture", first.replace(".theWorld", ".world"))
    }

    @Test fun staleInputsCannotPublish() {
        val known = requireNotNull(options().routeRuleInputs)
        val rows = Files.readAllLines(known).toMutableList()
        rows[rows.lastIndex] = rows[rows.lastIndex - 1]
        val stale = Files.write(temp.resolve("stale.txt"), rows)
        val root = sources("stale")
        val result = ForgeTypedClientReferenceReadsPass(stale).apply(root)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty())
        assertEquals(first, read(root, "Fixture"))
        assertEquals(second, read(root, "Screen"))
    }
}
