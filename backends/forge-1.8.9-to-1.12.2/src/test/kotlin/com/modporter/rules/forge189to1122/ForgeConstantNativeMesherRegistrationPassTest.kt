package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeConstantNativeMesherRegistrationPassTest {
    @TempDir lateinit var dir: Path

    private val original = """
        package example;
        import net.minecraft.client.Minecraft;
        import net.minecraft.init.Items;
        import net.minecraft.client.resources.model.ModelResourceLocation; // retained
        final class Models {
          void set() {
            Minecraft.getMinecraft().getRenderItem().getItemModelMesher().register(
                Items.apple, 5, new ModelResourceLocation(("example:" + "machine"), "facing=north,lit=false"));
            Minecraft.getMinecraft().getRenderItem().getItemModelMesher().register(
                Items.ARROW, 6, new ModelResourceLocation("example:arrow", "inventory"));
          }
        }
    """.trimIndent().replace("\n", "\r\n") + "\r\n"

    @Test fun importsOnlyAndKeepsMetadataStringsCommentsAndCrLf() {
        val file = write(original)
        val pass = ForgeConstantNativeMesherRegistrationPass()
        assertEquals(1, pass.analyze(dir).changes.size)
        assertEquals(original, Files.readString(file))
        assertEquals(1, pass.apply(dir).changes.size)
        assertEquals(original.replace("client.resources.model.ModelResourceLocation", "client.renderer.block.model.ModelResourceLocation"),
            Files.readString(file))
        assertEquals(0, pass.apply(dir).changes.size)
    }

    @Test fun portableIntegerPathWorksWithoutChangingRuntimeEvaluation() {
        val authored = original.replace("void set()", "void set(int code)")
            .replace("(\"example:\" + \"machine\")", "( \"example:machine_\" + (code) + \"/lod\" )")
        val file = write(authored)
        val pass = ForgeConstantNativeMesherRegistrationPass()
        assertEquals(1, pass.analyze(dir).changes.size)
        assertEquals(1, pass.apply(dir).changes.size)
        assertEquals(authored.replace("client.resources.model.ModelResourceLocation", "client.renderer.block.model.ModelResourceLocation"),
            Files.readString(file))
    }

    @Test fun unprovenDynamicStringOrNumericExpressionCannotBeSilentlyAccepted() {
        val template = original.replace("void set()", "void set(int code)")
            .replace("(\"example:\" + \"machine\")", "KEY")
        fun candidate(key: String) = template.replace("KEY", key)
        hold(candidate("\"example:machine_\" + userName"))
        hold(candidate("\"example:machine_\" + boxed").replace("int code", "Integer boxed"))
        hold(candidate("\"example:Machine_\" + code"))
        hold(candidate("\"example:machine_\" + code + \"#variant\""))
        hold(candidate("\"example:machine_\" + (code + 1)"))
        hold(candidate("code + \":machine\""))
        hold(candidate("\"example:\" + code"))
    }

    @Test fun noLegacyCandidateDoesNotBlockUnrelatedUnicodeOrUnparsedSource() {
        val escaped = "\\u0061"
        val source = "package reference; // import net.minecraft.client.resources.model.ModelResourceLocation; getItemModelMesher\n" +
            "class Odd { String s = \"$escaped\"; String comment = " +
            "\"import net.minecraft.client.resources.model.ModelResourceLocation; getItemModelMesher\"; }\n"
        val untouched = write(source)
        val malformed = Files.writeString(dir.resolve("Broken.java"), "class Broken { ???")
        val pass = ForgeConstantNativeMesherRegistrationPass()
        for (result in listOf(pass.analyze(dir), pass.apply(dir))) {
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.isEmpty())
            assertTrue(result.errors.isEmpty())
        }
        assertEquals(source, Files.readString(untouched))
        assertEquals("class Broken { ???", Files.readString(malformed))
    }

    @Test fun aRealLegacyCandidateStillRequiresACompleteWitnessCohort() {
        val authored = write(original)
        val escaped = "\\u0061"
        Files.writeString(dir.resolve("HasEscape.java"), "class HasEscape { String s = \"$escaped\"; }")
        val result = ForgeConstantNativeMesherRegistrationPass().apply(dir)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.skipped.single().contains("Unicode escapes"))
        assertEquals(original, Files.readString(authored))
    }

    @Test fun inlineAndCommentSeparatedRealImportsStillReachClosure() {
        val authored = original.replace("import net.minecraft.client.resources.model.ModelResourceLocation",
            "import /* keep */ net.minecraft.client.resources.model.ModelResourceLocation")
            .replace("package example;\r\nimport", "package example; import")
        val file = write(authored)
        val pass = ForgeConstantNativeMesherRegistrationPass()
        assertEquals(1, pass.apply(dir).changes.size)
        assertEquals(authored.replace("client.resources.model.ModelResourceLocation", "client.renderer.block.model.ModelResourceLocation"),
            Files.readString(file))
    }

    @Test fun mutableAndLocaleDependentKeysAreNotRewritten() {
        hold(original.replace("\"machine\"", "\"Machine\""))
        hold(original.replace("\"inventory\"", "\"INVENTORY\""))
        hold(original.replace("\"machine\"", "externalName()"))
        hold(original.replace("\"example:\"", "\"a:\""))
        hold(original.replace("\"inventory\"", "\"inventory#other\""))
    }

    @Test fun supportsOnlyRegisteredNativeItemSlotsAndExactCallShape() {
        hold(original.replace("Items.apple", "someItem"))
        hold(original.replace("Items.apple", "Items.external"))
        hold(original.replace("Items.apple", "new Item()"))
        hold(original.replace("getRenderItem()", "somethingElse()"))
        hold(original.replace("Items.apple, 5", "Items.apple, metadata"))
        hold(original.replace("register(", "put("))
    }

    @Test fun leavesWholeImportIfAnyUseEscapesNativePath() {
        hold(original.replace("void set() {", "void set() { ModelResourceLocation escaped;"))
        hold(original.replace("void set() {", "void set() { Runnable r = () -> { new ModelResourceLocation(\"example:key\", \"inventory\"); };"))
        hold(original.replace("void set() {", "void set() { Class<?> type = ModelResourceLocation.class;"))
        hold(original.replace("void set() {", "void set() { String name = \"net.minecraft.client.resources.model.ModelResourceLocation\";"))
    }

    @Test fun refusesShadowAndAuthorProjectCompetingNativeType() {
        hold(original.replace("void set()", "void set(Fake Minecraft)"))
        hold(original.replace("void set()", "void set(Fake Items)"))
        hold(original.replace("import net.minecraft.init.Items;", "import another.Items;"))
        Files.writeString(dir.resolve("CompetingPlatform.java"), "package net.minecraft.client; class Minecraft {}")
        hold(original)
    }

    @Test fun holdsOnConcurrentPreimageChangeInWitnessFile() {
        val file = write(original)
        val witness = Files.writeString(dir.resolve("Witness.java"), "class Witness {}")
        val result = ForgeConstantNativeMesherRegistrationPass {
            Files.writeString(witness, "class Witness { int n; }")
        }.apply(dir)
        assertEquals(0, result.changes.size)
        assertTrue(result.errors.single().contains("Native mesher witness changed"))
        assertEquals(original, Files.readString(file))
        assertEquals("class Witness { int n; }", Files.readString(witness))
    }

    private fun hold(source: String) {
        val file = write(source)
        val result = ForgeConstantNativeMesherRegistrationPass().apply(dir)
        assertEquals(0, result.changes.size)
        assertEquals(source, Files.readString(file))
    }
    private fun write(source: String): Path = Files.writeString(dir.resolve("Models.java"), source)
}
