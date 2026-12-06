package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
import com.modporter.rules.neoforge1211to2612.Neo2612ProvenancePass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612PackagingProvenanceTest {
    @TempDir lateinit var temp: Path
    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }

    @Test fun `ModDev packages JarJar without its legacy ForgeGradle finalizer`() {
        val build = put(temp, "build.gradle", """
            plugins { id("net.neoforged.moddev") version "2.0.140" }
            dependencies {
                jarJar("example:embedded:1.0")
            }
            tasks.jarJar.finalizedBy('reobfJarJar')
            tasks.jarJar.finalizedBy("reobfJarJar"); // keep the explanation
            tasks.jarJar.finalizedBy('signJar')
            tasks.otherArchive.finalizedBy('reobfJarJar')
            // tasks.jarJar.finalizedBy('reobfJarJar')
            build {
                dependsOn 'jarJar'
            }
        """.trimIndent())
        val pass = Neo2612BuildPass(context())
        val first = pass.apply(temp)
        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        val output = build.readText()
        assertFalse(output.lineSequence().any { it.startsWith("tasks.jarJar.finalizedBy") && "reobfJarJar" in it }, output)
        assertTrue("jarJar(\"example:embedded:1.0\")" in output && "dependsOn 'jarJar'" in output, output)
        assertTrue("tasks.jarJar.finalizedBy('signJar')" in output && "tasks.otherArchive.finalizedBy('reobfJarJar')" in output, output)
        assertTrue("// keep the explanation" in output && "// tasks.jarJar.finalizedBy('reobfJarJar')" in output, output)
        assertEquals(0, pass.apply(temp).changeCount)
    }

    @Test fun `archive profile rewrites only the root game-version label and leaves nested settings and documentation intact`() {
        for (kotlin in listOf(false, true)) {
            val root = temp.resolve(if (kotlin) "kotlin" else "groovy").createDirectories()
            val build = put(root, if (kotlin) "build.gradle.kts" else "build.gradle", """
                version = "1.21.1-2.12-modporter.1"
                // version = "1.21.1-example"
                defDoc = "version = '1.21.1-example'"
                unrelated {
                    version = "1.21.1-nested"
                }
            """.trimIndent())
            if (kotlin) build.appendText("\ntasks.withType<JavaCompile>().configureEach {\n    options.release.set(21)\n}\n")
            val settings = put(root, if (kotlin) "settings.gradle.kts" else "settings.gradle", "rootProject.name = \"example\"\n")
            val pass = Neo2612BuildPass(context())
            val before = build.readText()
            assertTrue(pass.analyze(root).errors.isEmpty())
            assertEquals(before, build.readText())
            val result = pass.apply(root)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val output = build.readText()
            assertTrue(output.contains("version = \"26.1.2-2.12-modporter.1\""), output)
            assertTrue(output.contains("version = \"1.21.1-nested\""), output)
            assertTrue(output.contains("// version = \"1.21.1-example\""))
            assertTrue(output.contains("defDoc = \"version = '1.21.1-example'\""))
            assertTrue(output.contains(".cache/**"))
            assertTrue(output.contains("MODPORTER-LICENSES"))
            if (kotlin) assertTrue(output.contains("options.release.set(25)"), output)
            assertFalse(settings.readText().contains("modporter-neo2612-packaging"))
            assertEquals(0, pass.apply(root).changeCount)
            build.writeText(output.replace(".cache/**", "altered/**"))
            val altered = build.readText()
            assertTrue(pass.apply(root).errors.any { "archive contract was changed" in it })
            assertEquals(altered, build.readText())
        }
    }
    @Test fun `new provenance retains the original port and notice while binding current support sources and preserving upstream license`() {
        val root = temp.resolve("candidate").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "build.gradle", "version = '26.1.2-2.12-modporter.1'\n")
        val license = put(root, "LICENSE", "Original upstream MIT license fixture\n")
        val helper = put(root, "src/main/java/com/modporter/generated/example/v2612/Support.java", "// SPDX-License-Identifier: Apache-2.0\nclass Support {}\n")
        val old = """{"schemaVersion":1,"candidate":{"version":"1.21.1-2.12-modporter.1","displayName":"Example"},"generator":{"name":"ModPorter","jarSha256":"previous-generator"},"upstream":{"license":"MIT","commit":"original-revision"},"generatedSupportSources":[],"policy":{"metadataAndPackagingEditsOnly":true}}"""
        val meta = put(root, "MODPORTER-PROVENANCE.json", old)
        val notice = put(root, "MODPORTER-NOTICE", "Previous port notice: no generated support sources.\n")
        val pass = Neo2612ProvenancePass(context())
        val preview = pass.analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.errors.joinToString())
        assertEquals(old, meta.readText())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val document = Json.parseToJsonElement(meta.readText()).jsonObject
        assertEquals(Json.parseToJsonElement(old), document["inputPort"])
        assertEquals("Previous port notice: no generated support sources.\n", document.getValue("inputPortNotice").jsonPrimitive.content)
        assertEquals("26.1.2-2.12-modporter.1", document.getValue("candidate").jsonObject.getValue("version").jsonPrimitive.content)
        assertEquals("neoforge@26.1.2", document.getValue("migration").jsonObject.getValue("to").jsonPrimitive.content)
        assertEquals("original-revision", document.getValue("upstream").jsonObject.getValue("commit").jsonPrimitive.content)
        assertEquals("Apache-2.0", document.getValue("supportLicense").jsonPrimitive.content)
        assertEquals(1, document.getValue("generatedSupportSources").jsonArray.size)
        assertEquals("Original upstream MIT license fixture\n", license.readText())
        assertTrue(root.resolve("MODPORTER-LICENSES/neoforge-26.1.2/Apache-2.0.txt").readText().contains("Apache License"))
        assertTrue(notice.readText().contains("neoforge@1.21.1 -> neoforge@26.1.2"))
        assertFalse(meta.readText().contains(root.toString().replace('\\', '/')))
        assertEquals(0, pass.apply(root).changeCount)
        helper.appendText("// changed\n")
        val sealed = meta.readText()
        assertTrue(pass.apply(root).errors.any { "no longer matches" in it })
        assertEquals(sealed, meta.readText())
    }

    @Test fun `an input without a ModPorter record gets a new record in its mod project naming the producer and generated files`() {
        // A multi-project build whose mod is the worldedit-forge-shaped subproject.
        val root = temp.resolve("multi").createDirectories()
        put(root, "settings.gradle.kts", "rootProject.name = \"example\"\ninclude(\"example-neoforge\")\n")
        put(root, "build.gradle.kts", "println(\"root\")\n")
        val module = root.resolve("example-neoforge")
        put(module, "build.gradle.kts", "plugins { id(\"net.neoforged.moddev\") }\nversion = \"7.3.0\"\n")
        put(module, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"\n")
        put(module, "src/main/java/example/Mod.java", "package example; class Mod {}\n")
        put(module, "src/main/java/com/modporter/generated/example/v2612/Support.java", "// SPDX-License-Identifier: Apache-2.0\nclass Support {}\n")
        val pass = Neo2612ProvenancePass(context())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(root.resolve("MODPORTER-PROVENANCE.json").exists())
        val document = Json.parseToJsonElement(module.resolve("MODPORTER-PROVENANCE.json").readText()).jsonObject
        assertEquals(2, document.getValue("schemaVersion").jsonPrimitive.int)
        assertEquals("example", document.getValue("candidate").jsonObject.getValue("modId").jsonPrimitive.content)
        assertEquals(JsonNull, document.getValue("inputPort"))
        assertEquals("neoforge@26.1.2", document.getValue("migration").jsonObject.getValue("to").jsonPrimitive.content)
        assertTrue(document.getValue("generator").jsonObject.containsKey("distribution"))
        val sources = document.getValue("generatedSupportSources").jsonArray
        assertEquals("src/main/java/com/modporter/generated/example/v2612/Support.java", sources.single().jsonObject.getValue("path").jsonPrimitive.content)
        // A second run over its own output finds the record current.
        assertEquals(0, pass.apply(root).changeCount)
    }
}
