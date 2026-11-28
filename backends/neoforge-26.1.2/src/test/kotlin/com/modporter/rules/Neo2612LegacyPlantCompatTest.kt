package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyPlantCompat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** ModPorter's own legacy plant runtime subproject follows the NeoForge 26.1.2 edition, or fails closed. */
class Neo2612LegacyPlantCompatTest {
    @TempDir lateinit var temp: Path
    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }
    private val pkg = "com/modporter/compat/plant/v1"
    private val component = "src/main/resources/META-INF/modporter/legacy-plant-compat"
    private fun material(path: String) = checkNotNull(javaClass.getResourceAsStream(path)).use { it.readBytes() }.toString(Charsets.UTF_8)

    /** A project as ModPorter 0.4.0 emits it: the canonical 1.21.1 runtime, its request and the owning build's wiring. */
    private fun project(name: String): Path {
        val old = Neo2612LegacyPlantCompat.neoforge1211
        val root = temp.resolve(name).createDirectories()
        put(root, "settings.gradle", "rootProject.name = '$name'\n\ninclude(':modporterLegacyPlantCompat')\nproject(':modporterLegacyPlantCompat').projectDir = file('.modporter/legacy-plant-compat')\n")
        put(root, "gradle.properties", "minecraft_version=1.21.1\nneo_version=21.1.230\n")
        put(root, "src/main/java/example/Mod.java", "package example;\n\npublic class Mod {\n}\n")
        put(root, "build.gradle", """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
            }
            dependencies {
                implementation(project(':modporterLegacyPlantCompat')) {
                    // modporterLegacyPlantCompatJarVariant implementation
                }
                jarJar(project(':modporterLegacyPlantCompat')) {
                    // modporterLegacyPlantCompatJarVariant jarJar
                }
            }

            // modporterLegacyPlantCompatMetadata
            tasks.named('jarJar', net.neoforged.moddevgradle.tasks.JarJar).configure {
                doLast {
                    if (entry.version.artifactVersion != '${old.version}') {
                        throw new GradleException('Legacy plant JarJar artifact version changed')
                    }
                    entry.version.range = '[${old.version},${old.version}]'
                    if (digest != '${old.jarSha256}') {
                        throw new GradleException('Legacy plant runtime JAR hash changed: ' + digest)
                    }
                }
            }
        """.trimIndent() + "\n")
        put(root, ".modporter/legacy-plant-compat.required",
            "schema=legacy-plant-runtime-request-v1\npackage=com.modporter.compat.plant.v1\nsourceSha256=${old.sourceSha256}\njarSha256=${old.jarSha256}\n")
        val runtime = root.resolve(".modporter/legacy-plant-compat")
        put(runtime, "build.gradle", "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\nversion = '${old.version}'\nneoForge {\n    version = '21.1.230'\n}\n// ${old.jarSha256}\n")
        old.sources.forEach { (name, source) -> put(runtime, "src/main/java/$pkg/$name.java", source); put(runtime, "$component/sources/$pkg/$name.java", source) }
        put(runtime, "src/main/resources/modporter-legacy-plant-dt.mixins.json", old.mixinConfig)
        mapOf("META-INF/modporter/LICENSE" to "/META-INF/modporter/LICENSE", "META-INF/modporter/NOTICE" to "/compat/legacy-plant-compat-v1.NOTICE",
            "META-INF/modporter/third-party/minecraftforge/LICENSE.txt" to "/META-INF/modporter/third-party/minecraftforge/LICENSE.txt",
            "META-INF/modporter/third-party/minecraftforge/README.md" to "/META-INF/modporter/third-party/minecraftforge/README.md",
            "META-INF/modporter/third-party/dynamictrees/LICENSE" to "/META-INF/modporter/third-party/dynamictrees/LICENSE",
            "META-INF/modporter/third-party/dynamictrees/README.md" to "/META-INF/modporter/third-party/dynamictrees/README.md"
        ).forEach { (path, source) -> put(runtime, "src/main/resources/$path", material(source)) }
        put(runtime, "$component/build.gradle.recipe", "recipe\n")
        put(runtime, "$component/BUILD.md", "build\n")
        put(runtime, "$component/provenance.json", "{\n  \"templateSourceSha\": \"${old.sourceSha256}\"\n}\n")
        put(root, ".modporter/legacy-plant-inventory/runs/seed.properties", "evidence of the 1.20.1 -> 1.21.1 conversion\n")
        return root
    }

    @Test fun `the 1_21_1 identity is ModPorter 0_4_0's canonical runtime`() {
        val old = Neo2612LegacyPlantCompat.neoforge1211
        assertEquals("376cc9acf6ba32203325b11586c3d934e3a1e4bba2245fe316711fa54aec52b7", old.sourceSha256)
        assertEquals("1.0.2-376cc9acf6ba3220", old.version)
        assertEquals("a0c7d6da2c61f0d162392a8097c70e1fba0f528f239ff0785c706791fc162147", old.jarSha256)
    }

    @Test fun `the 26_1_2 edition changes only the proven adapters`() {
        val old = Neo2612LegacyPlantCompat.neoforge1211
        val new = Neo2612LegacyPlantCompat.neoforge2612
        fun body(source: String, sha: String) = source.replace(sha, "@SHA@").replace(", and on 2026-11-17 for its NeoForge 26.1.2 edition", "")
        val changed = Neo2612LegacyPlantCompat.JAVA_NAMES.filter { body(old.sources.getValue(it), old.sourceSha256) != body(new.sources.getValue(it), new.sourceSha256) }
        assertEquals(listOf("LegacyPlantables", "LegacyPlantAdapterProfile", "ReviewedExternalPlantAdapters"), changed)
        val plantables = new.sources.getValue("LegacyPlantables")
        assertTrue(plantables.contains("import net.minecraft.util.TriState;") && plantables.contains("instanceof VegetationBlock"), plantables)
        assertTrue(plantables.contains("soil.is(BlockTags.SAND)\n                || soil.is(BlockTags.TERRACOTTA)\n                || soil.is(BlockTags.SUBSTRATE_OVERWORLD);"))
        assertFalse(Regex("""(?m)^[^*/]*\bBushBlock\b""").containsMatchIn(plantables), "the 26.1.2 BushBlock is a different block")
        assertTrue(new.mixinConfig.contains("\"compatibilityLevel\": \"JAVA_25\""))
        assertTrue(new.sources.getValue("LegacyPlantAdapterProfile").contains("\"1.8.0\"") && !new.sources.getValue("LegacyPlantAdapterProfile").contains("getSecureJar"))
        assertNotEquals(old.sourceSha256, new.sourceSha256)
        assertEquals("2.0.0-" + new.sourceSha256.take(16), new.version)
    }

    @Test fun `a canonical 1_21_1 runtime is replaced by the 26_1_2 edition`() {
        val root = project("runtime")
        val old = Neo2612LegacyPlantCompat.neoforge1211
        val new = Neo2612LegacyPlantCompat.neoforge2612
        val request = root.resolve(".modporter/legacy-plant-compat.required").readText()
        val result = Neo2612BuildPass(context()).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val runtime = root.resolve(".modporter/legacy-plant-compat")
        val build = runtime.resolve("build.gradle").readText()
        assertTrue(build.contains("id 'net.neoforged.moddev' version '2.0.148'") && build.contains("version = '26.1.2.126'") &&
            build.contains("JavaLanguageVersion.of(25)") && build.contains("version = '${new.version}'") && build.contains(new.jarSha256), build)
        assertEquals(new.sources.getValue("LegacyPlantables"), runtime.resolve("src/main/java/$pkg/LegacyPlantables.java").readText())
        assertEquals(new.sources.getValue("LegacyPlantables"), runtime.resolve("$component/sources/$pkg/LegacyPlantables.java").readText())
        assertEquals(new.mixinConfig, runtime.resolve("src/main/resources/modporter-legacy-plant-dt.mixins.json").readText())
        val provenance = runtime.resolve("$component/provenance.json").readText()
        assertTrue(provenance.contains("\"templateSourceSha\": \"${new.sourceSha256}\"") && provenance.contains("\"runtimeVersion\": \"${old.version}\""), provenance)
        assertTrue(runtime.resolve("$component/build.gradle.recipe").readText().startsWith("plugins {"))
        val owning = root.resolve("build.gradle").readText()
        assertEquals(3, Regex(Regex.escape(new.version)).findAll(owning).count(), owning)
        assertTrue(owning.contains("entry.version.range = '[${new.version},${new.version}]'") && owning.contains(new.jarSha256) && !owning.contains(old.version), owning)
        assertEquals(request, root.resolve(".modporter/legacy-plant-compat.required").readText(), "the 1.21.1 request stays as its record")
        val edition = root.resolve(Neo2612LegacyPlantCompat.EDITION).readText()
        assertTrue(edition.contains("sourceSha256=${new.sourceSha256}") && edition.contains("replacesJarSha256=${old.jarSha256}"), edition)
        assertTrue(root.resolve(".modporter/legacy-plant-inventory/runs/seed.properties").exists())
        assertTrue(result.notes.any { it.section == "ModPorter runtime libraries" && it.text.contains(new.version) }, result.notes.toString())

        // The rest of the build pass is not re-runnable on its own output; the runtime rule itself is idempotent.
        val again = Neo2612LegacyPlantCompat.plan(root, root, root.resolve("build.gradle") to owning, "2.0.148", "26.1.2.126", 25)
        assertTrue(again.writes.isEmpty() && again.notes.single().contains("already installed"), "a second port leaves the installed edition as it is")
    }

    @Test fun `a modified or unknown runtime fails closed`() {
        val modified = project("modified")
        val source = modified.resolve(".modporter/legacy-plant-compat/src/main/java/$pkg/PlantType.java")
        source.writeText(source.readText().replace("\"plains\"", "\"meadow\""))
        val before = modified.resolve("build.gradle").readText()
        val result = Neo2612BuildPass(context()).apply(modified)
        assertTrue(result.errors.any { it.contains("Modified legacy plant runtime file .modporter/legacy-plant-compat/src/main/java/$pkg/PlantType.java") }, result.errors.joinToString())
        assertEquals(before, modified.resolve("build.gradle").readText())

        val unknown = project("unknown")
        unknown.resolve(".modporter/legacy-plant-compat.required").writeText(
            "schema=legacy-plant-runtime-request-v1\npackage=com.modporter.compat.plant.v1\nsourceSha256=${"1".repeat(64)}\njarSha256=${"2".repeat(64)}\n")
        assertTrue(Neo2612BuildPass(context()).apply(unknown).errors.any { it.contains("is not ModPorter's canonical 1.21.1 edition") })

        val extra = project("extra")
        put(extra, ".modporter/legacy-plant-compat/src/main/java/$pkg/Extra.java", "package com.modporter.compat.plant.v1;\nclass Extra {}\n")
        assertTrue(Neo2612BuildPass(context()).apply(extra).errors.any { it.contains("unexpected files") && it.contains("Extra.java") })
    }
}
