package com.modporter.rules.backport

import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportMetadataPassTest {
    @TempDir lateinit var root: Path
    private val next = PlatformCoordinate.parse("neoforge@26.1.2")
    private val middle = PlatformCoordinate.parse("neoforge@1.21.1")
    private val old = PlatformCoordinate.parse("forge@1.20.1")

    private fun neo(fileRoot: Path = root, mixins: Boolean = false): Path {
        val body = """license = "MIT"
            |[[mods]]
            |modId = "examplemod"
            |description = '''
            |[[dependencies.examplemod]]
            |versionRange = "[26.1.2]"
            |'''
            |[[dependencies.examplemod]]
            |modId = "neoforge"
            |type = "required" # retain this comment
            |versionRange = "[26.1.2.126,)"
            |ordering = "NONE"
            |side = "BOTH"
            |[[dependencies.examplemod]]
            |modId = "minecraft"
            |type = "required"
            |versionRange = "[26.1.2]"
            |ordering = "NONE"
            |side = "BOTH"
            |""".trimMargin()
        return fileRoot.resolve("src/main/resources/META-INF/neoforge.mods.toml").also {
            it.parent.createDirectories()
            it.writeText(body + if (mixins) "[[mixins]]\nconfig = \"examplemod.mixins.json\"\n" else "")
        }
    }

    @Test fun sameMetadataTravelsBothStagesAndDescriptionStaysOpaque() {
        val source = neo()
        val original = source.readText()
        val first = BackportMetadataPass(next, middle)
        val dry = first.analyze(root)
        assertTrue(dry.errors.isEmpty(), dry.errors.toString())
        assertEquals(original, source.readText())
        val one = first.apply(root)
        assertTrue(one.errors.isEmpty(), one.errors.toString())
        assertTrue("versionRange = \"[21.1,)\"" in source.readText())
        assertTrue("versionRange = \"[1.21.1,1.22)\"" in source.readText())
        assertTrue("modLoader = \"javafml\"" in source.readText())
        val second = BackportMetadataPass(middle, old)
        assertTrue(second.analyze(root).errors.isEmpty())
        val two = second.apply(root)
        assertTrue(two.errors.isEmpty(), two.errors.toString())
        assertFalse(source.exists())
        val result = source.resolveSibling("mods.toml").readText()
        assertTrue("modId = \"forge\"" in result)
        assertTrue("loaderVersion = \"[47,)\"" in result)
        assertTrue("versionRange = \"[1.20.1]\"" in result)
        assertTrue("mandatory = true # retain this comment" in result)
        assertTrue("description = '''\n[[dependencies.examplemod]]\nversionRange = \"[26.1.2]\"\n'''" in result)
    }

    @Test fun neoPreservesMixinsAndForgeRefusesThemWithoutAttachmentContract() {
        val normal = neo(root.resolve("moduleA"))
        val mixin = neo(root.resolve("moduleB"), mixins = true)
        mixin.parent.parent.resolve("examplemod.mixins.json").writeText("{}")
        val first = BackportMetadataPass(next, middle).apply(root)
        assertTrue(first.errors.isEmpty(), first.errors.toString())
        assertTrue("[[mixins]]\nconfig = \"examplemod.mixins.json\"" in mixin.readText())
        val before = normal.readText()
        val attempt = BackportMetadataPass(middle, old).apply(root)
        assertTrue(attempt.errors.any { "mixins" in it })
        assertTrue(attempt.changes.isEmpty(), "A refused all-or-nothing preflight did not write candidate changes")
        assertEquals(before, normal.readText())
        assertFalse(normal.resolveSibling("mods.toml").exists())
        assertTrue(mixin.exists())
    }

    @Test fun thirdPartyDependencyAndPreexistingForgeMetadataAreRefused() {
        val source = neo()
        val needed = source.readText() + "[[dependencies.examplemod]]\nmodId = \"external\"\ntype = \"optional\"\nversionRange = \"[1,)\"\nordering = \"NONE\"\nside = \"BOTH\"\n"
        source.writeText(needed)
        val first = BackportMetadataPass(next, middle)
        assertTrue(first.apply(root).errors.any { "Nonplatform dependency" in it })
        assertEquals(needed, source.readText())
        val collision = source.resolveSibling("mods.toml")
        collision.writeText("preserve me")
        assertTrue(first.apply(root).errors.any { "collides" in it })
        assertEquals("preserve me", collision.readText())
        assertEquals(needed, source.readText())
    }

    @Test fun requiredExternalNeoDeclarationIsPreservedButCannotApplyOrEnterForge() {
        val source = neo()
        val external = "[[dependencies.examplemod]]\n" +
            "modId = 'external' # keep id\ntype = \"required\"\nversionRange = '[1.2.3,)'\n" +
            "ordering = 'AFTER' # preserve order\nside = 'BOTH'\n"
        val original = (source.readText() + external).replace("\n", "\r\n")
        source.writeText(original)
        val pass = BackportMetadataPass(next, middle)
        val preview = pass.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.errors.toString())
        assertEquals("examplemod", preview.notes.single().text)
        assertTrue(preview.skipped.single().endsWith("backport-external-dependency-binding-pending: external"))
        val after = preview.changes.single().after
        assertEquals("modLoader = \"javafml\"\r\nloaderVersion = \"[1,)\"\r\n" +
            original.replace("[26.1.2.126,)", "[21.1,)").replace(
                "versionRange = \"[26.1.2]\"\r\nordering", "versionRange = \"[1.21.1,1.22)\"\r\nordering"), after)
        assertEquals(original, source.readText())
        val blockedApply = pass.apply(root)
        assertTrue(blockedApply.changes.isEmpty())
        assertEquals(preview.skipped, blockedApply.skipped)
        assertEquals(original, source.readText())
        source.writeText(after)
        val forge = BackportMetadataPass(middle, old).apply(root)
        assertTrue(forge.errors.single().contains("Nonplatform dependency"))
        assertEquals(after, source.readText())
        assertFalse(source.resolveSibling("mods.toml").exists())
    }

    @Test fun thirdPartyDoesNotExcuseAmbiguousOrUnprovedMetadata() {
        val source = neo()
        val base = source.readText()
        val extra = "[[dependencies.examplemod]]\nmodId = \"external\"\ntype = \"required\"\n" +
            "versionRange = \"[1.0.0,)\"\nordering = \"AFTER\"\nside = \"BOTH\"\n"
        val pass = BackportMetadataPass(next, middle)
        for ((bad, reason) in listOf(
            extra.replace("external", "minecraft") to "Repeated dependency id",
            extra.replace("external", "neoforge") to "Repeated dependency id",
            extra.replace("dependencies.examplemod", "dependencies.someone") to "does not belong",
            extra.replace("versionRange = \"[1.0.0,)\"", "versionRange = \"[1.0.0,2.0.0\"") to "shared JavaFML declaration",
            extra.replace("side = \"BOTH\"", "side = \"CLIENT\"") to "shared JavaFML declaration",
            extra.replace("type = \"required\"", "type = \"optional\"") to "shared JavaFML declaration",
            (extra + "custom = \"value\"\n") to "shared JavaFML declaration",
            (extra + "[[mods]]\nmodId = \"another\"\n") to "Exactly one literal mod owner"
        )) {
            val invalid = base + bad
            source.writeText(invalid)
            val refused = pass.apply(root)
            assertTrue(refused.errors.single().contains(reason), refused.errors.toString())
            assertTrue(refused.changes.isEmpty())
            assertTrue(refused.skipped.isEmpty())
            assertEquals(invalid, source.readText())
        }
    }

    @Test fun malformedBasicStringAndQuotedBooleanNeverReachTheOutput() {
        val source = neo()
        val original = source.readText()
        val pass = BackportMetadataPass(next, middle)
        for ((invalid, field) in listOf(
            original.replace("license = \"MIT\"", "license = \"MIT\\q\"") to "license",
            original.replace("modId = \"examplemod\"", "modId = \"examplemod\"\nlogoBlur = \"false\"") to "logoBlur"
        )) {
            source.writeText(invalid)
            val result = pass.apply(root)
            assertTrue(result.errors.any { field in it }, result.errors.toString())
            assertTrue(result.changes.isEmpty())
            assertEquals(invalid, source.readText())
        }
        source.writeText(original.replace("modId = \"examplemod\"", "modId = \"examplemod\"\nlogoBlur = false"))
        val accepted = pass.apply(root)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.toString())
        assertTrue("logoBlur = false" in source.readText())
    }

    @Test fun builtinMetadataFilesMustExistInTheirOwnSourceSet() {
        val ordinary = neo(root.resolve("moduleA"))
        val withMixins = neo(root.resolve("moduleB"), mixins = true)
        ordinary.parent.parent.resolve("examplemod.mixins.json").writeText("{}")
        val cfg = withMixins.readText() + "[[accessTransformers]]\nfile = \"META-INF/accesstransformer.cfg\"\n"
        withMixins.writeText(cfg)
        val previous = ordinary.readText()
        val pass = BackportMetadataPass(next, middle)
        val missingMixin = pass.apply(root)
        assertTrue(missingMixin.errors.any { "Missing mixins" in it }, missingMixin.errors.toString())
        assertTrue(missingMixin.changes.isEmpty())
        assertEquals(previous, ordinary.readText())
        assertEquals(cfg, withMixins.readText())
        withMixins.parent.parent.resolve("examplemod.mixins.json").writeText("{}")
        val missingAT = pass.apply(root)
        assertTrue(missingAT.errors.any { "Missing accessTransformers" in it }, missingAT.errors.toString())
        assertTrue(missingAT.changes.isEmpty())
        assertEquals(previous, ordinary.readText())
        assertEquals(cfg, withMixins.readText())
        withMixins.parent.resolve("accesstransformer.cfg").writeText("# metadata existence test\n")
        val accepted = pass.apply(root)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.toString())
        assertTrue("file = \"META-INF/accesstransformer.cfg\"" in withMixins.readText())
    }

    @Test fun unknownFieldAndBomAreRefusedWithoutEdits() {
        val source = neo()
        val original = source.readText()
        val first = BackportMetadataPass(next, middle)
        val unknown = "unexpectedLoaderKey = \"value\"\n" + original
        source.writeText(unknown)
        assertTrue(first.apply(root).errors.any { "root metadata" in it })
        assertEquals(unknown, source.readText())
        val bom = '\uFEFF' + original
        source.writeText(bom)
        assertTrue(first.apply(root).errors.any { "BOM" in it })
        assertEquals(bom, source.readText())
    }
}
