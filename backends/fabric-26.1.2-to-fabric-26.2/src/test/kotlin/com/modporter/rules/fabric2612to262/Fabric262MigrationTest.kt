package com.modporter.rules.fabric2612to262

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Fabric262MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeProject(
        root: Path,
        kotlinDsl: Boolean = false,
        packMcmeta: String? = null,
        javaFiles: Map<String, String> = emptyMap(),
    ) {
        Files.createDirectories(root.resolve("src/main/resources/assets/demo"))
        Files.createDirectories(root.resolve("src/main/resources/data/demo"))
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.5.0-bin.zip\n" +
                "distributionSha256Sum=553c78f50dafcd54d65b9a444649057857469edf836431389695608536d6b746\n"
        )
        root.resolve("gradle.properties").writeText(
            "minecraft_version=26.1.2\nloader_version=0.19.5\nfabric_version=0.155.5+26.1.2\n"
        )
        if (kotlinDsl) {
            root.resolve("build.gradle.kts").writeText(
                """
                plugins {
                    id("net.fabricmc.fabric-loom") version "1.17.21"
                }
                dependencies {
                    minecraft("com.mojang:minecraft:26.1.2")
                    implementation("net.fabricmc:fabric-loader:${'$'}{project.property("loader_version")}")
                    implementation("net.fabricmc.fabric-api:fabric-api:${'$'}{project.property("fabric_version")}")
                }
                """.trimIndent() + "\n"
            )
        } else {
            root.resolve("build.gradle").writeText(
                """
                plugins {
                    id 'net.fabricmc.fabric-loom' version '1.17.21'
                }
                dependencies {
                    minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                    implementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                    implementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
                }
                """.trimIndent() + "\n"
            )
        }
        root.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","mixins":["demo.mixins.json"],"depends":{"fabricloader":">=0.19.0","minecraft":"~26.1.2","java":">=21"}}"""
        )
        root.resolve("src/main/resources/demo.mixins.json").writeText(
            """{"required":true,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","mixins":[]}"""
        )
        if (packMcmeta != null) {
            root.resolve("src/main/resources/pack.mcmeta").writeText(packMcmeta)
        }
        for ((rel, body) in javaFiles) {
            val target = root.resolve("src/main/java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
    }

    @Test
    fun `migrates Groovy Fabric 26_1_2 project metadata and pack format to 26_2`() {
        val proj = tempDir.resolve("groovy-2612")
        writeProject(
            proj,
            kotlinDsl = false,
            packMcmeta = """{"pack":{"description":"Demo","min_format":[84,0],"max_format":[101,1]}}""",
            javaFiles = mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    public class DemoMod {
                        public String label() { return "26.1.2"; }
                    }
                """.trimIndent()
            ),
        )
        val ctx = Fabric262SdkContext(null)
        assertEquals(0, Fabric262ApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric262GradleAndResourcePass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric262ValidationPass(ctx).apply(proj).errorCount)

        val wrapper = proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue(wrapper.contains("gradle-9.9.4-bin.zip"))
        assertTrue(wrapper.contains(Fabric262GradleAndResourcePass.TARGET_GRADLE_SHA256))

        val props = proj.resolve("gradle.properties").readText()
        assertTrue(props.contains("minecraft_version=26.2"))

        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("id 'net.fabricmc.fabric-loom' version '1.20.2'"))

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains(""""minecraft": "~26.2""""))
        assertTrue(fmj.contains(""""java": ">=25""""))

        val mixins = proj.resolve("src/main/resources/demo.mixins.json").readText()
        assertTrue(mixins.contains(""""compatibilityLevel": "JAVA_25""""))

        val mcmeta = proj.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue(mcmeta.contains("88"))
        assertTrue(mcmeta.contains("107"))

        // Literal user string must never be rewritten
        val java = proj.resolve("src/main/java/com/synth/demo/DemoMod.java").readText()
        assertTrue(java.contains("""return "26.1.2";"""))
    }

    @Test
    fun `migrates Kotlin DSL Fabric 26_1_2 project to Loom 1_20_2`() {
        val proj = tempDir.resolve("kts-2612")
        writeProject(proj, kotlinDsl = true)
        val ctx = Fabric262SdkContext(null)
        assertEquals(0, Fabric262GradleAndResourcePass(ctx).apply(proj).errorCount)
        val build = proj.resolve("build.gradle.kts").readText()
        assertTrue(build.contains("""id("net.fabricmc.fabric-loom") version "1.20.2""""))
        assertTrue(build.contains("""minecraft("com.mojang:minecraft:26.2")"""))
    }

    @Test
    fun `refuses pack_mcmeta with overlays explicitly`() {
        val proj = tempDir.resolve("overlay-2612")
        writeProject(
            proj,
            packMcmeta = """{"pack":{"description":"Demo","min_format":[84,0],"max_format":[101,1]},"overlays":{"entries":[]}}""",
        )
        val res = Fabric262GradleAndResourcePass(Fabric262SdkContext(null)).apply(proj)
        assertTrue(res.refusals.any { it.ruleId == "fabric.262.pack-mcmeta" && it.reason.contains("overlays") })
    }

    @Test
    fun `refuses unparseable Java source cleanly`() {
        val proj = tempDir.resolve("broken-java")
        writeProject(
            proj,
            javaFiles = mapOf("com/synth/demo/Broken.java" to "public class Broken { void x( {"),
        )
        val res = Fabric262ApiPass(Fabric262SdkContext(null)).apply(proj)
        assertTrue(res.refusals.any { it.ruleId == "fabric.262.parse-check" })
    }
}
