package com.modporter.core.transforms.structural

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.isRegularFile
import kotlin.io.path.inputStream

/** Gradle inputs shipped with ModPorter. Minecraft platform artifacts are resolved by Gradle. */
internal class PackagedLegacyPlantGradle private constructor(
    val root: Path,
    val initScript: Path,
    val command: List<String>,
    val environment: Map<String, String>
) {
    companion object {
        private const val WRAPPER_RESOURCES = "/modporter/legacy-resolver/gradle/wrapper"
        private val javaExecutable = if (System.getProperty("os.name").startsWith("Windows", true)) {
            "java.exe"
        } else {
            "java"
        }

        /** Use the inventory producer's owned directory, outside both hashed Gradle projects. */
        fun prepare(stagingRoot: Path, javaHome: Path = findJava21()): PackagedLegacyPlantGradle {
            val root = Files.createTempDirectory(stagingRoot, "legacy-resolver-")
            val wrapper = Files.createDirectories(root.resolve("gradle/wrapper"))
            extract("$WRAPPER_RESOURCES/gradle-wrapper.payload", wrapper.resolve("gradle-wrapper.jar"))
            extract("$WRAPPER_RESOURCES/gradle-wrapper.properties", wrapper.resolve("gradle-wrapper.properties"))
            val init = root.resolve("legacy-plant-resolve.init.gradle")
            extract("/legacy-plant-resolve.init.gradle", init)
            val home = javaHome.toAbsolutePath().normalize()
            val executable = home.resolve("bin").resolve(javaExecutable)
            require(executable.isRegularFile()) { "Java 21 executable not found at $executable" }
            return PackagedLegacyPlantGradle(
                root,
                init,
                listOf(
                    executable.toString(),
                    "-classpath",
                    wrapper.resolve("gradle-wrapper.jar").toString(),
                    "org.gradle.wrapper.GradleWrapperMain",
                    "--no-daemon",
                    "--console=plain",
                    "-Dorg.gradle.java.home=$home"
                ),
                mapOf("JAVA_HOME" to home.toString())
            )
        }

        private fun findJava21(): Path {
            val explicit = System.getenv("MODPORTER_JAVA_21_HOME")?.takeIf(String::isNotBlank)
            return listOfNotNull(
                explicit,
                System.getenv("JAVA_HOME_21_X64"),
                System.getenv("JAVA_HOME"),
                System.getProperty("java.home")
            ).asSequence()
                .map { Path.of(it).toAbsolutePath().normalize() }
                .firstOrNull { home ->
                    val release = home.resolve("release")
                    release.isRegularFile() &&
                        home.resolve("bin").resolve(javaExecutable).isRegularFile() &&
                        Properties().apply { release.inputStream().use { load(it) } }
                            .getProperty("JAVA_VERSION", "").trim('"').substringBefore('.') == "21"
                }
                ?: error("Java 21 is required for the legacy dependency resolver; set MODPORTER_JAVA_21_HOME")
        }

        private fun extract(resource: String, output: Path) {
            val packaged = PackagedLegacyPlantGradle::class.java.getResourceAsStream(resource)
                ?: error("ModPorter distribution is missing the Gradle resolver resource $resource")
            packaged.use { Files.copy(it, output) }
        }
    }
}
