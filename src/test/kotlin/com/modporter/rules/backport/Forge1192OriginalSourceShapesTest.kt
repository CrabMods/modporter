package com.modporter.rules.backport

import com.modporter.core.pipeline.Pass
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192OriginalSourceShapesTest {
    @TempDir lateinit var dir: Path

    private val props = "gradle.properties"
    private val build = "build.gradle"
    private val wrapper = "gradle/wrapper/gradle-wrapper.properties"
    private val toml = "src/main/resources/META-INF/mods.toml"
    private val pack = "src/main/resources/pack.mcmeta"
    private val exactVersions = """
        minecraft_version=1.20.1
        forge_version=47.4.16
        mapping_channel=official
        mapping_version=1.20.1
        minecraft_version_range=[1.20.1,1.21)
        forge_version_range=[47,)
        loader_version_range=[4,)
        mod_id=examplemod
    """.trimIndent() + "\n"
    private val exactBuild = """
        plugins {
            id 'net.minecraftforge.gradle' version '[6.0,6.2)'
        }
        tasks.named('processResources', ProcessResources).configure {
            var replaceProperties = [
                loader_version_range: loader_version_range, mod_id: mod_id,
            ]
            inputs.properties replaceProperties

            filesMatching(['META-INF/mods.toml', 'pack.mcmeta']) {
                expand replaceProperties + [project: project]
            }
        }
    """.trimIndent() + "\n"
    private val exactWrapper = "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n"
    private val exactToml = """
        modLoader="javafml"
        loaderVersion="${'$'}{loader_version_range}"
        [[mods]]
        modId="${'$'}{mod_id}"
        [[dependencies.${'$'}{mod_id}]]
        modId="forge"
        type="required" #mandatory
        mandatory=true
        versionRange="[47,)"
        [[dependencies.${'$'}{mod_id}]]
        modId="optionalmod"
        type="optional"
        mandatory=false
        versionRange="[2,)"
        [modproperties.${'$'}{mod_id}]
        type="retained metadata"
    """.trimIndent() + "\n"
    private val exactPack = """{"pack":{"description":{"text":"Original"},"pack_format":15}}""" + "\n"

    private fun put(name: String, contents: String) = dir.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(contents)
    }

    private fun snapshot(vararg files: String) = files.associateWith { dir.resolve(it).readText() }

    private fun rejected(rule: Pass, vararg files: String) {
        val before = snapshot(*files)
        val result = rule.apply(dir)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(before, snapshot(*files))
    }

    private fun applied(rule: Pass, expected: Int, vararg files: String) {
        val before = snapshot(*files)
        val dry = rule.analyze(dir)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(expected, dry.changes.size)
        assertEquals(before, snapshot(*files))
        assertEquals(dry, rule.apply(dir))
        val second = rule.apply(dir)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty(), second.toString())
    }

    @Test fun `retargets exact old loader spelling in the loader property only`() {
        val input = put(props, exactVersions)
        applied(Forge1192VersionProperties, 6, props)
        assertEquals(
            exactVersions.replace("minecraft_version=1.20.1", "minecraft_version=1.19.2")
                .replace("forge_version=47.4.16", "forge_version=43.5.0")
                .replace("mapping_version=1.20.1", "mapping_version=1.19.2")
                .replace("minecraft_version_range=[1.20.1,1.21)", "minecraft_version_range=[1.19.2]")
                .replace("forge_version_range=[47,)", "forge_version_range=[43,)")
                .replace("loader_version_range=[4,)", "loader_version_range=[43,)"),
            input.readText()
        )
    }

    @Test fun `old loader range does not accept unrelated Forge or Minecraft versions`() {
        for (bad in listOf(
            exactVersions.replace("loader_version_range=[4,)", "loader_version_range=[4.1,)"),
            exactVersions.replace("forge_version_range=[47,)", "forge_version_range=[4,)"),
            exactVersions.replace("forge_version=47.4.16", "forge_version=46.4.16"),
            exactVersions.replace("minecraft_version=1.20.1", "minecraft_version=1.20.4"),
        )) {
            put(props, bad)
            rejected(Forge1192VersionProperties, props)
        }
    }

    @Test fun `retargets the exact official 8_12 wrapper and leaves properties alone`() {
        put(props, exactVersions)
        put(build, exactBuild)
        put(wrapper, exactWrapper)
        applied(Forge1192GradlePins, 2, props, build, wrapper)
        assertEquals(exactVersions, dir.resolve(props).readText())
        assertEquals(exactBuild.replace("[6.0,6.2)", "6.0.54"), dir.resolve(build).readText())
        assertEquals(exactWrapper.replace("8.12", "8.8"), dir.resolve(wrapper).readText())
    }

    @Test fun `never rewrites unknown wrapper versions or caller checksums`() {
        put(props, exactVersions)
        put(build, exactBuild)
        for (bad in listOf(
            exactWrapper.replace("8.12", "8.13"),
            exactWrapper.replace("services.gradle.org", "downloads.gradle.org"),
            exactWrapper + "distributionSha256Sum=" + "0".repeat(64) + "\n",
        )) {
            put(wrapper, bad)
            rejected(Forge1192GradlePins, props, build, wrapper)
        }
    }

    @Test fun `migrates canonical Gradle expanded table metadata and split pack`() {
        put(props, exactVersions)
        put(build, exactBuild)
        put(toml, exactToml)
        put(pack, exactPack)
        applied(Forge1192Metadata, 4, props, build, toml, pack)
        val actualToml = dir.resolve(toml).readText()
        val expectedToml = exactToml.replace("versionRange=\"[47,)\"", "versionRange=\"[43,)\"")
            .replace("type=\"required\" #mandatory\n", "")
            .replace("type=\"optional\"\n", "")
        assertEquals(expectedToml, actualToml)
        val actualPack = Json.parseToJsonElement(dir.resolve(pack).readText()).jsonObject.getValue("pack").jsonObject
        assertEquals("Original", actualPack.getValue("description").jsonObject.getValue("text").jsonPrimitive.content)
        assertEquals(9, actualPack.getValue("pack_format").jsonPrimitive.int)
        assertEquals(9, actualPack.getValue("forge:resource_pack_format").jsonPrimitive.int)
        assertEquals(10, actualPack.getValue("forge:data_pack_format").jsonPrimitive.int)
    }

    @Test fun `an inert or unrelated Gradle block does not prove table interpolation`() {
        put(props, exactVersions)
        put(toml, exactToml)
        put(pack, exactPack)
        val executable = exactBuild.substringAfter("}\n")
        for (bad in listOf(
            "def doc = '''\n" + executable + "'''\n",
            "/*\n" + executable + "*/\n",
            "if (false) {\n" + executable + "}\n",
            "if (false)\n" + executable,
            exactBuild.replace("expand replaceProperties + [project: project]", "if (false) { expand replaceProperties + [project: project] }"),
            exactBuild.replace("mod_id: mod_id,", "mod_id: projectId,"),
        )) {
            put(build, bad)
            rejected(Forge1192Metadata, props, build, toml, pack)
        }
        put(build, exactBuild)
        put(props, exactVersions + "mod_id=othermod\n")
        rejected(Forge1192Metadata, props, build, toml, pack)
    }

    @Test fun `unknown interpolation or nonredundant dependency type preserves both files`() {
        put(props, exactVersions)
        put(build, exactBuild)
        put(pack, exactPack)
        for (bad in listOf(
            exactToml.replace("dependencies.${'$'}{mod_id}", "dependencies.${'$'}{project_id}"),
            exactToml.replace("type=\"required\"", "type=\"incompatible\""),
            exactToml.replace("mandatory=true", "mandatory=false"),
            exactToml.replace("mandatory=true\n", ""),
            exactToml.replace("mandatory=true", "mandatory=true\nmandatory=false"),
        )) {
            put(toml, bad)
            rejected(Forge1192Metadata, props, build, toml, pack)
        }
    }

    @Test fun `moves only native proven registry fields and preserves full qualification`() {
        val imported = "src/main/java/example/Imported.java"
        val qualified = "src/main/java/example/Qualified.java"
        put(imported, """
            package example;
            import net.minecraft.core.registries.BuiltInRegistries;
            class Imported {
                void check() {
                    var a = BuiltInRegistries.ITEM;
                    var b = BuiltInRegistries.MOB_EFFECT;
                }
            }
        """.trimIndent())
        put(qualified, """
            package example;
            class Qualified {
                void check() { var a = net.minecraft.core.registries.BuiltInRegistries.FLUID; }
            }
        """.trimIndent())
        applied(Forge1192RegistryOwners, 3, imported, qualified)
        assertContains(dir.resolve(imported).readText(), "import net.minecraft.core.Registry;")
        assertContains(dir.resolve(imported).readText(), "Registry.ITEM;")
        assertContains(dir.resolve(imported).readText(), "Registry.MOB_EFFECT;")
        assertContains(dir.resolve(qualified).readText(), "net.minecraft.core.Registry.FLUID;")
        assertFalse(dir.resolve(qualified).readText().contains("import "))
    }

    private fun registryHold(file: String, line: Int, reason: String, vararg related: String) {
        val before = snapshot(file, *related)
        val dry = Forge1192RegistryOwners.analyze(dir)
        assertTrue(dry.errors.isEmpty() && dry.changes.isEmpty(), dry.toString())
        val refusal = dry.refusals.single()
        assertEquals("forge1192-registry-owner", refusal.ruleId)
        assertEquals(dir.resolve(file), refusal.file)
        assertEquals(line, refusal.line)
        assertContains(refusal.reason, reason)
        assertEquals(before, snapshot(file, *related))
        assertEquals(dry, Forge1192RegistryOwners.apply(dir))
        assertEquals(before, snapshot(file, *related))
    }

    @Test fun `unrelated owners and shadowed or unsupported fields are not rewritten`() {
        val java = "src/main/java/example/Unproved.java"
        for (bad in listOf(
            "package example; import unrelated.BuiltInRegistries; class Unproved { Object a = BuiltInRegistries.ITEM; }",
            "package example; class Unproved { void method(Object net) { var a = net.minecraft.core.registries.BuiltInRegistries.FLUID; } }",
            "package example; class Unproved { Object a = net.minecraft.core.registries.BuiltInRegistries.CREATIVE_MODE_TAB; }",
        )) {
            put(java, bad)
            rejected(Forge1192RegistryOwners, java)
        }
    }

    @Test fun `an inherited or anonymous receiver requires a scope proof`() {
        val java = "src/main/java/example/Unproved.java"
        for (bad in listOf(
            "package example; class Unproved extends Other { Object a = net.minecraft.core.registries.BuiltInRegistries.ITEM; }",
            "package example; enum Unproved { A; Object a = net.minecraft.core.registries.BuiltInRegistries.FLUID; }",
            "package example; class Unproved { Object o = new Other() { Object a = net.minecraft.core.registries.BuiltInRegistries.FLUID; }; }",
        )) {
            put(java, bad)
            registryHold(java, 1, "inherited member or anonymous receiver")
        }
    }

    @Test fun `unshadowed qualified BLOCK has an exact counterpart`() {
        val java = "src/main/java/example/Unproved.java"
        put(java, "package example; class Unproved { Object a = net.minecraft.core.registries.BuiltInRegistries.BLOCK; }")
        val dry = Forge1192RegistryOwners.analyze(dir)
        assertTrue(dry.refusals.isEmpty())
        assertEquals("forge1192-registry-owner", dry.changes.single().ruleId)
        assertEquals(com.modporter.core.pipeline.Confidence.HIGH, dry.changes.single().confidence)
        applied(Forge1192RegistryOwners, 1, java)
        assertEquals("package example; class Unproved { Object a = net.minecraft.core.Registry.BLOCK; }",
            dir.resolve(java).readText())
    }

    @Test fun `a type on demand may hide the root of a dotted registry expression`() {
        val ready = "src/main/java/a/Ready.java"
        val local = "src/main/java/b/Names.java"
        val use = "src/main/java/c/Read.java"
        put(ready, "package a; class Ready { Object v = net.minecraft.core.registries.BuiltInRegistries.ITEM; }")
        for (field in listOf("BLOCK", "FLUID")) {
            put(local, """
                package b;
                public class Names {
                    public static class net {
                        public static class minecraft {
                            public static class core {
                                public static class registries {
                                    public static class BuiltInRegistries { public static final int $field = 17; }
                                }
                                public static class Registry { public static final int $field = 29; }
                            }
                        }
                    }
                }
            """.trimIndent())
            put(use, """
                package c;
                import b.Names.*;
                class Read { int v = net.minecraft.core.registries.BuiltInRegistries.$field; }
            """.trimIndent())
            registryHold(use, 3, "Unproved registry expression binding", ready, local)
        }
    }

    @Test fun `an explicit single type import does not require a dotted package root`() {
        val java = "src/main/java/example/Read.java"
        put(java, """
            package example;
            import java.util.*;
            import net.minecraft.core.registries.BuiltInRegistries;
            class Read { Object v = BuiltInRegistries.BLOCK; }
        """.trimIndent())
        applied(Forge1192RegistryOwners, 1, java)
        assertEquals("""
            package example;
            import java.util.*;
            import net.minecraft.core.Registry;
            class Read { Object v = Registry.BLOCK; }
        """.trimIndent(), dir.resolve(java).readText())
    }
}
