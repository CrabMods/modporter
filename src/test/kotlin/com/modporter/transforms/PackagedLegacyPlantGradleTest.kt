package com.modporter.transforms

import com.modporter.core.transforms.structural.PackagedLegacyPlantGradle
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PackagedLegacyPlantGradleTest {
    @Test
    fun `prepare stock Gradle bootstrap without a ModPorter checkout`(@TempDir owned: Path) {
        val javaHome = Files.createDirectories(owned.resolve("jdk21"))
        val executable = if (System.getProperty("os.name").startsWith("Windows", true)) "java.exe" else "java"
        val java = Files.createFile(Files.createDirectories(javaHome.resolve("bin")).resolve(executable))
        val staged = Files.createDirectory(owned.resolve("source"))

        val packaged = PackagedLegacyPlantGradle.prepare(owned, javaHome)

        assertEquals(owned, packaged.root.parent)
        assertTrue(Files.list(staged).use { it.count() == 0L })
        assertEquals(java.toString(), packaged.command.first())
        assertEquals(javaHome.toString(), packaged.environment["JAVA_HOME"])
        assertTrue("org.gradle.wrapper.GradleWrapperMain" in packaged.command)
        assertTrue(Files.readString(packaged.initScript).contains("modporterLegacyPlantResolve"))
        val wrapper = packaged.root.resolve("gradle/wrapper")
        ZipFile(wrapper.resolve("gradle-wrapper.jar").toFile()).use { archive ->
            assertNotNull(archive.getEntry("org/gradle/wrapper/GradleWrapperMain.class"))
        }
        assertTrue(Files.readString(wrapper.resolve("gradle-wrapper.properties")).contains("distributionSha256Sum="))
    }
}
