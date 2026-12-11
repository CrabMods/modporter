package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedCommonExpandedTranslationFormatPassTest {
    @TempDir lateinit var root: Path
    @Test fun writesNativeExpandedFormattingThenIsIdempotent() {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank())
        val profile = root.resolve("profile")
        Files.writeString(profile, "${ForgeTypedCommonTranslationLookupPass.formattedProfile}\n$old\n$target\n")
        val project = Files.createDirectory(root.resolve("project"))
        val dir = Files.createDirectories(project.resolve("src/main/java"))
        val path = dir.resolve("Sample.java")
        val original = "class Sample { String use(int i) {return net.minecraft.util.StatCollector.translateToLocalFormatted(\"counter\", i, \"suffix\");} }"
        Files.writeString(path, original)
        val pass = ForgeTypedCommonTranslationLookupPass(profile, formatted = true)
        assertEquals(1, pass.analyze(project).changes.size)
        assertEquals(original, Files.readString(path))
        assertEquals(1, pass.apply(project).changes.size)
        assertEquals(original.replace("net.minecraft.util.StatCollector", "net.minecraft.util.text.translation.I18n"), Files.readString(path))
        val repeated = pass.apply(project)
        assertTrue(repeated.errors.isEmpty())
        assertTrue(repeated.changes.isEmpty())
    }
}
