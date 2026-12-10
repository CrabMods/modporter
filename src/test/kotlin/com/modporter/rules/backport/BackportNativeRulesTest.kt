package com.modporter.rules.backport

import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportNativeRulesTest {
    @TempDir lateinit var root: Path
    private val next = PlatformCoordinate.parse("neoforge@26.1.2")
    private val middle = PlatformCoordinate.parse("neoforge@1.21.1")
    private val old = PlatformCoordinate.parse("forge@1.20.1")

    private fun fixture(name: String, text: String): Path = root.resolve(name).also {
        it.parent.createDirectories(); it.writeText(text)
    }

    @Test fun `identifier pass preserves comments and strings and converts declared owners`() {
        val src = fixture("module/src/main/java/demo/Example.java", """
            package demo;
            import net.minecraft.resources.Identifier;
            import static net.minecraft.resources.Identifier.parse;
            // Identifier text is not a Java type use.
            class Example {
                static final String LABEL = "net.minecraft.resources.Identifier";
                net.minecraft.resources.Identifier direct = parse("test:test");
                Identifier nested = Identifier.fromNamespaceAndPath("test", "test");
            }
        """.trimIndent())
        val original = src.readText()
        val pass = BackportIdentifierPass()
        assertEquals(1, pass.analyze(root).changes.size)
        assertEquals(original, src.readText())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val after = src.readText()
        assertTrue("import net.minecraft.resources.ResourceLocation;" in after)
        assertTrue("import static net.minecraft.resources.ResourceLocation.parse;" in after)
        assertTrue("net.minecraft.resources.ResourceLocation direct" in after)
        assertTrue("ResourceLocation nested = ResourceLocation.fromNamespaceAndPath" in after)
        assertTrue("String LABEL = \"net.minecraft.resources.Identifier\"" in after)
        assertTrue("// Identifier text" in after)
        assertTrue(pass.apply(root).changes.isEmpty())
    }

    @Test fun `fails closed on ambiguous wildcard type and leaves other files unchanged`() {
        val valid = fixture("src/main/java/demo/Using.java", "import net.minecraft.resources.Identifier; class Using { Identifier field; }")
        val before = valid.readText()
        fixture("src/main/java/demo/Ambiguous.java", "import net.minecraft.resources.*; class Ambiguous { Identifier field; }")
        assertTrue(BackportIdentifierPass().apply(root).errors.any { "Wildcard" in it })
        assertEquals(before, valid.readText())
    }

    @Test fun `recipe changes chain from compact form to Forge legacy and relocate the file`() {
        val relative = "src/generated/resources/data/demo/recipe/example.json"
        val source = fixture(relative, """{"type":"minecraft:crafting_shaped","pattern":["a"],"key":{"a":"#minecraft:planks"},"result":{"id":"demo:test","count":2}}""")
        val pre = source.readText()
        val first = BackportDataPass(next, middle)
        assertEquals(1, first.analyze(root).changes.size)
        assertEquals(pre, source.readText())
        assertTrue(first.apply(root).errors.isEmpty())
        val middleDoc = Json.parseToJsonElement(source.readText()).jsonObject
        assertEquals("minecraft:planks", middleDoc.getValue("key").jsonObject.getValue("a").jsonObject.getValue("tag").jsonPrimitive.content)
        val second = BackportDataPass(middle, old)
        assertTrue(second.apply(root).errors.isEmpty())
        assertFalse(source.exists())
        val legacyPath = root.resolve(relative.replace("/recipe/", "/recipes/"))
        val legacy = Json.parseToJsonElement(legacyPath.readText()).jsonObject
        assertEquals("demo:test", legacy.getValue("result").jsonObject.getValue("item").jsonPrimitive.content)
        assertEquals("2", legacy.getValue("result").jsonObject.getValue("count").jsonPrimitive.content)
    }

    @Test fun `known Forge recipe and recipe unlock tags map together without rewriting unknown tags`() {
        val dir = "src/generated/resources/data/demo"
        val recipe = fixture("$dir/recipe/example.json",
            """{"type":"minecraft:crafting_shapeless","ingredients":[{"tag":"c:gems/diamond"}],"result":{"id":"demo:test"}}""")
        val advancement = fixture("$dir/advancement/recipes/example.json",
            """{"parent":"minecraft:recipes/root","criteria":{"has_item":{"trigger":"minecraft:inventory_changed","conditions":{"items":[{"items":"#c:gems/diamond"}]}}},"requirements":[["has_item"]],"rewards":{"recipes":["demo:example"]}}""")
        val unknown = fixture("$dir/recipe/unknown.json",
            """{"type":"minecraft:crafting_shapeless","ingredients":[{"tag":"c:gems/unverified"}],"result":{"id":"demo:test"}}""")
        val pass = BackportDataPass(middle, old)
        val rejected = pass.apply(root)
        assertTrue(rejected.errors.any { "c:gems/unverified" in it })
        assertTrue(rejected.changes.isEmpty())
        assertTrue(recipe.exists())
        assertTrue(advancement.exists())
        java.nio.file.Files.delete(unknown)
        val accepted = pass.apply(root)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.toString())
        assertFalse(recipe.exists())
        assertFalse(advancement.exists())
        assertTrue("forge:gems/diamond" in root.resolve("$dir/recipes/example.json").readText())
        assertTrue("forge:gems/diamond" in root.resolve("$dir/advancements/recipes/example.json").readText())
    }

    @Test fun `resource collisions and unknown serializers block every edit`() {
        fixture("src/main/resources/data/demo/loot_table/only.json", "{}")
        fixture("src/main/resources/data/demo/loot_tables/only.json", "{}")
        fixture("src/main/resources/data/demo/recipe/custom.json", """{"type":"demo:custom"}""")
        val pack = fixture("src/main/resources/pack.mcmeta", """{"pack":{"pack_format":48,"description":"demo"}}""")
        val original = pack.readText()
        val result = BackportDataPass(middle, old).apply(root)
        assertTrue(result.errors.any { "collides" in it })
        assertTrue(result.errors.any { "No checked" in it })
        assertEquals(original, pack.readText())
    }

    @Test fun `Neo build pins map to checked Gradle and loader versions without editing other contracts`() {
        val build = fixture("build.gradle", """plugins {
            id("net.neoforged.moddev") version "2.0.148"
        }
        java.toolchain.languageVersion = JavaLanguageVersion.of(25)
        neoForge {
            runs {
                data {
                    clientData()
                }
            }
        }
        // JavaLanguageVersion.of(25)
        dependencies { compileOnly("example:dependency:26.1.2") }
        """.trimIndent())
        val props = fixture("gradle.properties", "minecraft_version=26.1.2\r\nneo_forge_version=26.1.2.126\r\n")
        val wrapper = fixture("gradle/wrapper/gradle-wrapper.properties", "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.2.1-bin.zip\n")
        val pass = BackportNeoBuildPass()
        assertEquals(3, pass.analyze(root).changes.size)
        assertTrue("2.0.148" in build.readText())
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue("2.0.140" in build.readText())
        assertTrue("JavaLanguageVersion.of(21)" in build.readText())
        assertTrue("data()" in build.readText())
        assertTrue("// JavaLanguageVersion.of(25)" in build.readText())
        assertTrue("example:dependency:26.1.2" in build.readText())
        assertEquals("minecraft_version=1.21.1\r\nneo_forge_version=21.1.230\r\n", props.readText())
        assertTrue("gradle-8.14.4-bin.zip" in wrapper.readText())
        assertTrue("distributionSha256Sum=f1771298a70f6db5a29daf62378c4e18a17fc33c9ba6b14362e0cdf40610380d" in wrapper.readText())
    }

    @Test fun `ambiguous literal version refuses all bootstrap edits`() {
        val properties = fixture("gradle.properties", "minecraft_version=26.1.2\nmc_version=26.1.2\nneo_forge_version=26.1.2.126\n")
        val original = properties.readText()
        val result = BackportNeoBuildPass().apply(root)
        assertTrue(result.errors.any { "unambiguous" in it })
        assertTrue(result.changes.isEmpty())
        assertEquals(original, properties.readText())
    }
}
