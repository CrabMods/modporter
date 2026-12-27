package com.modporter.rules.forge189to1710

import org.junit.jupiter.api.Test
import kotlin.test.*

internal val build189 = """
    buildscript {
        repositories {
            mavenCentral()
            maven { url = 'https://maven.minecraftforge.net/' }
        }
        dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT' }
    }
    apply plugin: 'net.minecraftforge.gradle.forge'
    version = '1.8.9'
    minecraft {
        version = '1.8.9-11.15.1.2318-1.8.9'
        mappings = 'stable_22'
        runDir = 'run'
    }
""".trimIndent()

internal const val info189 = """[{"modid":"test","version":"1.8.9","mcversion":"1.8.9","description":"1.8.9"}]"""
internal const val wrapper27 = "distributionUrl=https\\://services.gradle.org/distributions/gradle-2.7-bin.zip\n"

class LegacyInputsTest {
    @Test fun onlyDirectLiteralStatementsInReviewedBlocksAreEditable() {
        val trivia = "/* } minecraft { mappings = 'other' } */"
        val source = build189.replace("mappings =", "$trivia mappings =")
        assertContains(LegacyBuild.script(source).text, trivia)
        for (bad in listOf(
            build189 + "\n/* unclosed",
            build189.replace("minecraft {", "minecraft { ->"),
            build189.replace("minecraft {", "minecraft { config ->"),
            build189.replace("repositories {", "project.repositories {"),
            build189.replace("mappings =", "mappings =\n"),
            build189.replace("mappings =", "mappings /* keep */ ="),
            build189.replace("'stable_22'", "\"${'$'}{mapping}\""),
            build189.replace("buildscript {", "if (enabled) buildscript {")
        )) assertFails(bad) { LegacyBuild.script(bad) }
    }

    @Test fun buildUsesOnlyScopedDeclarations() {
        val comment = "// apply plugin: 'another' 1.8.9\n"
        val result = LegacyBuild.script(comment + build189.replace("\n", "\r\n"))
        assertEquals(4, result.edits.size)
        assertTrue(result.text.startsWith(comment))
        assertContains(result.text, "ForgeGradle:1.2-20211118.175523-305")
        assertContains(result.text, "apply plugin: 'forge'")
        assertContains(result.text, "version = '1.8.9'\r\n")
        assertContains(result.text, "1.7.10-10.13.4.1614-1.7.10")
        assertFalse("mappings" in result.text)
        assertContains(LegacyBuild.script(build189.replace("2.1-SNAPSHOT", "2.1-20211118.174922-42")).text,
            "ForgeGradle:1.2-")
    }

    @Test fun buildRefusesUnresolvedOrAmbiguousGroovy() {
        for (bad in listOf(
            build189 + "\napply plugin: 'java'",
            build189 + "\nplugins { id 'extra' }",
            build189 + "\napply from: 'other.gradle'",
            build189 + "\nminecraft { version = '1.8.9-11.15.1.2318' }",
            build189.replace("stable_22", "snapshot_20200101"),
            build189.replace("stable_22", "${'$'}{project.mapping}"),
            build189.replace("mappings =", "if (x) mappings ="),
            build189.replace("2.1-SNAPSHOT", "2.3-SNAPSHOT"),
            build189.replace("classpath", "classpath 'some:other:1'; classpath"),
            build189.replace("buildscript", "unrelated"),
            build189.replace("apply plugin", "// apply plugin"),
            build189.replace("version = '1.8.9-", "version = '1.7.10-"),
            build189.replace("runDir = 'run'", "version = project.unknown"),
            build189.dropLast(1)
        )) assertFails(bad) { LegacyBuild.script(bad) }
        assertFails { LegacyBuild.settings("include ':child'") }
        assertFails { LegacyBuild.properties("minecraft_version=1.8.9") }
        assertEquals("rootProject.name = 'sample'", LegacyBuild.settings("rootProject.name = 'sample'").text)
    }

    @Test fun wrapperPinsBothUrlAndChecksum() {
        val result = LegacyBuild.wrapper(wrapper27)
        assertContains(result.text, "gradle-2.14-bin.zip")
        assertContains(result.text, "distributionSha256Sum=993b4f33b652c689e9721917d8e021cab6bbd3eae81b39ab2fd46fdb19a928d5")
        assertEquals(result.text, LegacyBuild.wrapper(result.text).text)
        for (bad in listOf(wrapper27 + wrapper27, wrapper27 + "distributionSha256Sum=unknown",
            wrapper27.replace("services.gradle.org", "untrusted.invalid"), wrapper27.replace("2.7", "8.8")))
            assertFails { LegacyBuild.wrapper(bad) }
    }

    @Test fun metadataChangesOnlyTheUniqueMinecraftVersion() {
        assertEquals(info189.replace("mcversion\":\"1.8.9", "mcversion\":\"1.7.10"),
            LegacyResources.metadata(info189).text)
        for (bad in listOf("[]", "{}", "[{},{}]", info189 + "[]", info189.replace("mcversion", "other"),
            info189.replace("1.8.9", "1.8"), info189.replace("\"mcversion\"", "\"mcversion\":\"1.8.9\",\"mcversion\""),
            info189.replace("\"description\"", "\"other\":{\"mcversion\":\"1.8.9\"},\"description\""),
            info189.replace("\"test\"", "null"))) assertFails(bad) { LegacyResources.metadata(bad) }
    }

    @Test fun resourcesAllowFlatTexturesAndRefuseAllModelSemantics() {
        for (p in listOf("textures/blocks/a.png", "textures/items/b.png", "lang/en_US.lang", "sounds/a.ogg"))
            LegacyResources.checkPath("assets/ns/$p")
        // A namespace-level sound event manifest needs its own compatibility review.
        assertFailsWith<IllegalArgumentException> { LegacyResources.checkPath("assets/ns/sounds.json") }
        val pack = """{"pack":{"pack_format":1,"description":"ok"}}"""
        assertEquals(pack, LegacyResources.pack(pack).text)
        assertFails { LegacyResources.pack(pack.replace(":1", ":2")) }
        for (p in listOf("blockstates/a.json", "models/item/b.json", "models/block/c.json",
            "textures/block/a.png", "textures/blocks/sub/a.png", "textures/items/a.png.mcmeta"))
            assertFails { LegacyResources.checkPath("assets/ns/$p") }
    }
}
