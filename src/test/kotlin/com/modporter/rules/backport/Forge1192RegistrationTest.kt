package com.modporter.rules.backport

import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.RuleOutcome
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192RegistrationTest {
    @TempDir lateinit var project: Path

    @Test fun registersOnlyEmittedIdsIncludingDelegatedGradleEdits() {
        assertEquals(
            setOf(
                "forge1192-properties-minecraft",
                "forge1192-properties-forge",
                "forge1192-properties-mapping",
                "forge1192-properties-minecraftRange",
                "forge1192-properties-forgeRange",
                "forge1192-properties-loaderRange",
            ),
            Forge1192VersionProperties.registeredRuleIds,
        )
        assertEquals(
            setOf(
                "forge1192-gradle-plugin",
                "forge1192-gradle-wrapper",
                "forge1192-gradle-legacy-classpath",
                "forge1192-dependency-jei_version",
                "forge1192-dependency-botania",
                "forge1192-datagen-existing-mod",
                "forge1192-jei-required-dev-runtime",
            ),
            Forge1192GradlePins.registeredRuleIds,
        )
        assertEquals(
            setOf(
                "forge1192-dual-native-pack",
                "forge1192-toml-loaderVersion",
                "forge1192-toml-versionRange",
                "forge1192-toml-redundant-type",
            ),
            Forge1192Metadata.registeredRuleIds,
        )
        assertEquals(
            setOf("forge1192-blockpos-containing"),
            Forge1192BlockPosContaining.registeredRuleIds,
        )
    }

    private fun source(body: String) = project.resolve("src/main/java/demo/Probe.java").also {
        it.parent.createDirectories()
        it.writeText("package demo;\nimport net.minecraft.core.BlockPos;\nclass Probe {\n$body\n}\n")
    }

    @Test fun anIdleRuleIsRegisteredButNotAccepted() {
        source("    BlockPos identity(BlockPos p) { return p; }")
        val result = Pipeline(listOf(Forge1192BlockPosContaining), dryRun = true).run(project)
        val pass = result.passResults.single()
        assertEquals(0, pass.errorCount)
        assertEquals(
            RuleOutcome("forge1192-blockpos-containing", true, 0, 0, 0, 0),
            pass.ruleOutcomes().single(),
        )
    }

    @Test fun aChangeAndARefusalStayDistinctFromAcceptance() {
        val file = source("""
            static int i;
            static BlockPos held = BlockPos.containing(i++, 1, 2);
            BlockPos point(double v) { return BlockPos.containing(v, 0, 0); }
        """.trimIndent())
        val before = file.readText()
        val passes = listOf(Forge1192BlockPosContaining)
        val dry = Pipeline(passes, dryRun = true).run(project).passResults.single()
        assertEquals(before, file.readText())
        assertEquals(
            RuleOutcome("forge1192-blockpos-containing", true, 1, 0, 0, 1),
            dry.ruleOutcomes().single(),
        )
        assertEquals(dry, Pipeline(passes).run(project).passResults.single())
        assertEquals(before.replace("BlockPos.containing(v,", "new BlockPos(v,"), file.readText())
    }
}
