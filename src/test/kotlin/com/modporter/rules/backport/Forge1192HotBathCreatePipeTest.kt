package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192HotBathCreatePipeTest {
    @TempDir lateinit var project: Path
    private val rule = Forge1192HotBathCreatePipe
    private val proper = """
        dependencies {
            // Create - Disabled runtime: Flywheel causes AbstractClientPlayer early loading
            compileOnly fg.deobf("$FROM")
            // runtimeOnly fg.deobf("$FROM")
            compileOnly fg.deobf("curse.maven:unrelated-1:2")
        }
    """.trimIndent()
    private val build get() = project.resolve("build.gradle")
    private val provider get() = project.resolve("src/main/java/com/crabmod/hotbath/compat/CreateIntegration.java")

    @Test fun preservesCompileOnlyRuntimeCommentAndUnrelatedDependencies() {
        assertEquals(proper.replace(FROM, TO), rule.retargetCreatePin(proper))
        assertContains(rule.retargetCreatePin(proper).orEmpty(), "// runtimeOnly fg.deobf(\"$TO\")")
    }

    @Test fun rejectsUnexpectedActiveDuplicateMissingOrMixedVendorDeclarations() {
        listOf(
            proper.replace("// runtimeOnly", "runtimeOnly"),
            proper.replace("compileOnly", "implementation"),
            proper + "\nrepositories { url '$FROM' }\n",
            proper.replaceFirst(FROM, TO),
            proper.replace(FROM, TO),
            proper.lines().filterNot { it.contains("Disabled runtime") }.joinToString("\n"),
        ).forEach { assertNull(rule.retargetCreatePin(it)) }
    }

    @Test fun leavesUnrelatedProjectUsingIdenticalOptionalArtifactUntouched() {
        build.writeText(proper)
        val result = rule.apply(project)
        assertTrue(result.changes.isEmpty() && result.errors.isEmpty(), result.toString())
        assertEquals(proper, build.readText())
    }

    @Test fun changedProviderAbortsEntireAdaptationIncludingVerifiedBuildStanza() {
        build.writeText(proper)
        provider.parent.createDirectories()
        val unrelated = "package com.crabmod.hotbath.compat; class CreateIntegration {}"
        provider.writeText(unrelated)
        val dry = rule.analyze(project)
        assertTrue(dry.changes.isEmpty() && dry.errors.size == 1, dry.toString())
        assertEquals(dry, rule.apply(project))
        assertEquals(unrelated, provider.readText())
        assertEquals(proper, build.readText())
    }

    @Test fun refusesSymlinkInProviderPath() {
        build.writeText(proper)
        provider.parent.parent.createDirectories()
        val unrelated = project.resolve("elsewhere").also { it.createDirectories() }
        unrelated.resolve(provider.fileName).writeText("class CreateIntegration {}")
        Files.createSymbolicLink(provider.parent, unrelated)
        val refusal = rule.apply(project)
        assertTrue(refusal.changes.isEmpty() && refusal.errors.size == 1, refusal.toString())
        assertContains(refusal.errors.single(), "linked path")
        assertEquals(proper, build.readText())
    }

    companion object {
        private const val FROM = "curse.maven:create-328085:7178761"
        private const val TO = "curse.maven:create-328085:5797604"
    }
}
