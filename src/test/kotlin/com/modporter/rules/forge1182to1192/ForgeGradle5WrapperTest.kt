package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeGradle5WrapperTest {
    @TempDir lateinit var root: Path
    private val pin = "stock-wrapper-1:" + "0".repeat(64)

    private fun setup() {
        Files.writeString(root.resolve("gradlew"), "not a launcher")
        Files.writeString(root.resolve("gradlew.bat"), "not a launcher")
        val wrapper = Files.createDirectories(root.resolve("gradle/wrapper"))
        Files.writeString(wrapper.resolve("gradle-wrapper.jar"), "not an archive")
        Files.writeString(wrapper.resolve("gradle-wrapper.properties"), "distributionUrl=file:/relative")
    }

    private fun denied(reason: String, field: String = pin) {
        val problem = assertThrows(IllegalArgumentException::class.java) {
            ForgeGradle5Wrapper.review(root.toRealPath(), field)
        }
        assertEquals(reason, problem.message)
    }

    @Test fun rejectsInventedOrAmbiguousProfileIdentifiers() {
        for (invalid in listOf("", "0".repeat(64), pin.uppercase(), pin + " ", pin + "\n", pin.dropLast(1))) {
            denied("Invalid wrapper pin", invalid)
        }
    }

    @Test fun requiresAllLaunchersBeforeExaminingTheirContents() {
        setup()
        Files.delete(root.resolve("gradlew.bat"))
        denied("Missing wrapper component")
    }

    @Test fun rejectsOtherOwnersAtEachDirectoryLevel() {
        setup()
        for (extra in listOf("gradlew.cmd", "gradle/libs.versions.toml", "gradle/wrapper/alt.jar")) {
            val file = Files.writeString(root.resolve(extra), "candidate")
            denied("Unexpected wrapper entry")
            Files.delete(file)
        }
    }

    @Test fun aComponentsNameNeverSubstitutesForItsBytes() {
        setup()
        denied("Unreviewed wrapper component")
        Files.write(root.resolve("gradlew"), ByteArray(65537))
        denied("Indirect or invalid input")
    }

    @Test fun theOldFiveFieldsStillRefuseAGradleDirectory() {
        setup()
        val script = Files.writeString(root.resolve("build.gradle"), "untouched")
        for (extra in listOf("", "\t", "\t" + pin, "\t" + pin + "\t")) {
            val profile = ForgeGradle5Workspace("0\t-\t0\t0\t/no/list" + extra, false)
            for (outcome in listOf(profile.preflight.analyze(root), profile.preflight.apply(root), profile.apply(root))) {
                assertEquals("forge-official-gradle-five-workspace", outcome.refusals.single().ruleId)
                assertTrue(outcome.changes.isEmpty())
                assertEquals("untouched", Files.readString(script))
            }
        }
    }
}
