package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192GradlePinsTest {
    @TempDir lateinit var dir: Path
    private val build get() = dir.resolve("build.gradle")
    private val props get() = dir.resolve("gradle.properties")
    private val wrapper get() = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
    private val forge = "net.minecraftforge.gradle"
    private val sourceBuild = "plugins {\n    id '$forge' version '[6.0,6.2)'\n}\n"
    private val sourceWrapper = "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.1.1-bin.zip\n"
    private fun inputs(script: String = sourceBuild, properties: String = "mod_id=fixture\n") {
        wrapper.parent.createDirectories()
        wrapper.writeText(sourceWrapper)
        build.writeText(script)
        props.writeText(properties)
    }

    @Test fun `retargets supported plugin and wrapper without unrelated mutations`() {
        inputs()
        val dry = Forge1192GradlePins.analyze(dir)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changes.size)
        assertEquals(sourceBuild, build.readText())
        assertEquals(sourceWrapper, wrapper.readText())
        assertEquals(dry, Forge1192GradlePins.apply(dir))
        assertEquals(sourceBuild.replace("[6.0,6.2)", "6.0.54"), build.readText())
        assertEquals(sourceWrapper.replace("8.1.1", "8.8"), wrapper.readText())
        assertEquals("mod_id=fixture\n", props.readText())
        val twice = Forge1192GradlePins.apply(dir)
        assertTrue(twice.errors.isEmpty() && twice.changes.isEmpty(), twice.toString())
    }

    @Test fun `rejects unknown legacy dependency input before writing any file`() {
        inputs(properties = "jei_version=15.2.0.19\n")
        val rejected = Forge1192GradlePins.apply(dir)
        assertTrue(rejected.errors.isNotEmpty() && rejected.changes.isEmpty(), rejected.toString())
        assertEquals(sourceBuild, build.readText())
        assertEquals(sourceWrapper, wrapper.readText())
        assertEquals("jei_version=15.2.0.19\n", props.readText())
    }
}
