package com.modporter.rules.fabric1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric1182MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeSyntheticProject(
        root: Path,
        javaFiles: Map<String, String>,
        mappingsLine: String = """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
        extraResources: Map<String, String> = emptyMap(),
    ) {
        val javaDir = root.resolve("src/main/java/com/synth/demo")
        val resDir = root.resolve("src/main/resources")
        Files.createDirectories(javaDir)
        Files.createDirectories(resDir)
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.4.2-bin.zip\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.18.2
            yarn_mappings=1.18.2+build.4
            loader_version=0.14.21
            fabric_version=0.77.0+1.18.2
            """.trimIndent() + "\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '0.12-SNAPSHOT'
            }
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                $mappingsLine
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            """.trimIndent() + "\n"
        )
        resDir.resolve("fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "synthdemo",
              "version": "1.0.0",
              "depends": { "fabricloader": ">=0.14.21", "minecraft": "~1.18.2", "fabric-api": "*" }
            }
            """.trimIndent() + "\n"
        )
        for ((rel, body) in javaFiles) {
            val target = root.resolve("src/main/java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
        for ((rel, body) in extraResources) {
            val target = resDir.resolve(rel)
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
    }

    @Test
    fun `migrates LiteralText TranslatableText KeybindText SelectorText ScoreText EMPTY and pack_mcmeta`() {
        val proj = tempDir.resolve("match-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/DemoText.java" to """
                    package com.synth.demo;
                    import net.minecraft.text.BaseText;
                    import net.minecraft.text.KeybindText;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.text.ScoreText;
                    import net.minecraft.text.SelectorText;
                    import net.minecraft.text.Text;
                    import net.minecraft.text.TranslatableText;
                    import java.util.Optional;
                    public class DemoText {
                        public Text empty() { return LiteralText.EMPTY; }
                        public BaseText lit(String s) { return new LiteralText(s); }
                        public Text tr(String k, Object... a) { return new TranslatableText(k, a); }
                        public Text kb(String k) { return new KeybindText(k); }
                        public Text sel(String p) { return new SelectorText(p, Optional.empty()); }
                        public Text sc(String n, String o) { return new ScoreText(n, o); }
                    }
                """.trimIndent(),
            ),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":8,"description":"Assets pack"}}""",
                "assets/synthdemo/lang/en_us.json" to """{"k":"v"}""",
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rBuild = Fabric1182GradleBuildPass(ctx).apply(proj)
        assertEquals(0, rBuild.errorCount, "Unexpected build refusals: ${rBuild.refusals}")
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected api refusals: ${rApi.refusals}")
        val rRes = Fabric1182ResourceAndValidationPass(ctx).apply(proj)
        assertEquals(0, rRes.errorCount, "Unexpected resource refusals: ${rRes.refusals}")

        val java = proj.resolve("src/main/java/com/synth/demo/DemoText.java").readText()
        assertTrue(java.contains("Text.empty()"), java)
        assertTrue(java.contains("Text.literal(s)"), java)
        assertTrue(java.contains("Text.translatable(k, a)"), java)
        assertTrue(java.contains("Text.keybind(k)"), java)
        assertTrue(java.contains("Text.selector(p, Optional.empty())"), java)
        assertTrue(java.contains("Text.score(n, o)"), java)
        assertTrue(java.contains("public MutableText lit(String s)"), java)
        assertFalse(java.contains("import net.minecraft.text.LiteralText"), java)
        assertFalse(java.contains("import net.minecraft.text.TranslatableText"), java)
        assertTrue(java.contains("import net.minecraft.text.MutableText"), java)

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"minecraft\": \"~1.19\""), fmj)
        val mcmeta = proj.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue(mcmeta.contains("\"pack_format\": 9"), mcmeta)
    }

    @Test
    fun `preserves shadowed user LiteralText comments and string literals`() {
        val proj = tempDir.resolve("shadow-proj")
        writeSyntheticProject(
            proj,
            mapOf(
                "com/synth/demo/ShadowGuard.java" to """
                    package com.synth.demo;
                    import net.minecraft.text.LiteralText;
                    public class ShadowGuard {
                        // new LiteralText("comment")
                        static class LiteralText {
                            final String v;
                            LiteralText(String v) { this.v = v; }
                        }
                        public LiteralText userLit() {
                            return new LiteralText("not-mc");
                        }
                        public String strLit() {
                            return "new net.minecraft.text.LiteralText(\"x\")";
                        }
                        public net.minecraft.text.Text realMcLit() {
                            return new net.minecraft.text.LiteralText("real");
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric1182SdkContext(null)
        val rApi = Fabric1182TypedApiPass(ctx).apply(proj)
        assertEquals(0, rApi.errorCount, "Unexpected refusals: ${rApi.refusals}")
        val java = proj.resolve("src/main/java/com/synth/demo/ShadowGuard.java").readText()
        assertTrue(java.contains("// new LiteralText(\"comment\")"), java)
        assertTrue(java.contains("return new LiteralText(\"not-mc\");"), java)
        assertTrue(java.contains("return \"new net.minecraft.text.LiteralText(\\\"x\\\")\";"), java)
        assertTrue(java.contains("return net.minecraft.text.Text.literal(\"real\");"), java)
    }

    @Test
    fun `refuses official mappings, LiteralText subclassing, instanceof, and NbtText`() {
        val official = tempDir.resolve("official-proj")
        writeSyntheticProject(
            official,
            emptyMap(),
            mappingsLine = "mappings loom.officialMojangMappings()",
        )
        val ctx = Fabric1182SdkContext(null)
        val rOff = Fabric1182GradleBuildPass(ctx).apply(official)
        assertTrue(rOff.refusals.any { it.ruleId == "fabric.1182.loom-plugin" })

        val badText = tempDir.resolve("refusal-text-proj")
        writeSyntheticProject(
            badText,
            mapOf(
                "com/synth/demo/BadText.java" to """
                    package com.synth.demo;
                    import net.minecraft.text.LiteralText;
                    import net.minecraft.text.NbtText;
                    import net.minecraft.text.Text;
                    public class BadText {
                        static class MyText extends LiteralText {
                            MyText(String s) { super(s); }
                        }
                        public boolean isLit(Text t) {
                            return t instanceof LiteralText;
                        }
                        public Object nbt() {
                            return new NbtText.EntityNbtText("raw", false, "sel");
                        }
                    }
                """.trimIndent(),
            ),
        )
        val rBad = Fabric1182TypedApiPass(ctx).apply(badText)
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.1182.text-component-type" && it.reason.contains("extends removed") }, rBad.refusals.toString())
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.1182.text-component-type" && it.reason.contains("instanceof") }, rBad.refusals.toString())
        assertTrue(rBad.refusals.any { it.ruleId == "fabric.1182.text-component-factory" && it.reason.contains("NbtText") }, rBad.refusals.toString())
    }

    @Test
    fun `migrates data-only pack_mcmeta to format 10`() {
        val dataOnly = tempDir.resolve("data-only")
        writeSyntheticProject(
            dataOnly,
            emptyMap(),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":9,"description":"Data pack"}}""",
                "data/synthdemo/tags/items/test.json" to """{"values":[]}""",
            ),
        )
        val r = Fabric1182ResourceAndValidationPass(Fabric1182SdkContext(null)).apply(dataOnly)
        assertEquals(0, r.errorCount, "Unexpected refusals: ${r.refusals}")
        val mcmeta = dataOnly.resolve("src/main/resources/pack.mcmeta").readText()
        assertTrue(mcmeta.contains("\"pack_format\": 10"), mcmeta)
    }
}
