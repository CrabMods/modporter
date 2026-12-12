package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ExistingPacksTest {
    @TempDir lateinit var dir: Path
    private val build get() = dir.resolve("build.gradle")
    private val props get() = dir.resolve("gradle.properties")
    private val wrapper get() = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
    private val generated get() = dir.resolve("src/generated/resources")
    private val main get() = dir.resolve("src/main/resources")
    private val data = """
        plugins {
            id 'net.minecraftforge.gradle' version '[6.0,6.2)'
        }
        archivesBaseName = "${'$'}{mod_id}"
        minecraft {
            runs {
                data {
                    args '--mod', archivesBaseName, '--all',
                        '--existing', '"' + file('src/main/resources/') + '"',
                        '--existing', '"' + file('src/generated/resources/') + '"',
                        '--output', '"' + file('src/generated/resources/') + '"'
                    mods {
                        fieldnotes {
                            source sourceSets.main
                        }
                    }
                }
            }
        }
        sourceSets.main.resources {
            srcDir 'src/generated/resources'
        }
    """.trimIndent()
    private val pack = """{"pack":{"description":"Data","pack_format":15}}"""
    private val toml = "[[mods]]\nmodId=\"fieldnotes\"\n[[dependencies.fieldnotes]]\nmodId=\"forge\"\n"
    private val version = "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.1.1-bin.zip\n"

    private fun setup(script: String = data) {
        wrapper.parent.createDirectories()
        wrapper.writeText(version)
        props.writeText("mod_id=fieldnotes\n")
        build.writeText(script)
        main.resolve("META-INF").createDirectories().resolve("mods.toml").writeText(toml)
        main.resolve("pack.mcmeta").writeText(pack)
        main.resolve("assets/fieldnotes").createDirectories().resolve("lang.json").writeText("{}")
        generated.resolve("data/fieldnotes").createDirectories().resolve("tables.json").writeText("{}")
    }

    private fun reject() {
        val before = listOf(build, props, wrapper).associateWith { it.readText() }
        val dry = Forge1192GradlePins.analyze(dir)
        assertTrue(dry.errors.isNotEmpty() && dry.changes.isEmpty(), dry.toString())
        assertEquals(dry, Forge1192GradlePins.apply(dir))
        before.forEach { (p, content) -> assertEquals(content, p.readText()) }
    }

    @Test fun retainedOwnerAndFileArguments() {
        setup()
        val planned = Forge1192GradlePins.analyze(dir)
        assertTrue(planned.errors.isEmpty(), planned.toString())
        assertEquals(data, build.readText())
        assertEquals(3, planned.changes.size)
        assertEquals(planned, Forge1192GradlePins.apply(dir))
        val changed = build.readText()
        assertTrue("args '--mod', archivesBaseName, '--all'," in changed)
        assertTrue("'--existing-mod', archivesBaseName," in changed)
        assertTrue("'--output', file('src/generated/resources/')" in changed)
        assertFalse("'--existing'" in changed)
        val again = Forge1192GradlePins.apply(dir)
        assertTrue(again.changes.isEmpty() && again.errors.isEmpty())
        assertEquals(toml, main.resolve("META-INF/mods.toml").readText())
        assertEquals(pack, main.resolve("pack.mcmeta").readText())
    }

    @Test fun directPropertyAndFilesKeepTheirLineEndings() {
        val script = data.replace("archivesBaseName, ", "project.mod_id, ")
            .replace("'\"' + file", "project.file").replace(" + '\"'", "")
            .replace("\n", "\r\n").replace("fieldnotes", "tower_kit")
        setup(script)
        props.writeText("mod_id=tower_kit\r\n")
        main.resolve("META-INF/mods.toml").writeText(toml.replace("fieldnotes", "tower_kit"))
        val result = Forge1192GradlePins.apply(dir)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertTrue("'--existing-mod', project.mod_id,\r\n" in build.readText())
        assertTrue("'--output', project.file('src/generated/resources/')" in build.readText())
        assertTrue(build.readText().replace("\r\n", "").none { it == '\n' || it == '\r' })
    }

    @Test fun ordinaryMainPackOnlyIsNotSelected() {
        val script = data.lineSequence().filterNot { "--existing" in it && "src/generated/resources" in it }
            .joinToString("\n") + "\n// '--existing', 'src/generated/resources'\n"
        setup(script)
        val result = Forge1192GradlePins.apply(dir)
        assertTrue(result.errors.isEmpty() && result.changes.size == 2)
        assertEquals(script.replace("[6.0,6.2)", "6.0.54"), build.readText())
    }

    @Test fun unknownRunAndScriptOwnersDoNotWritePins() {
        for (variant in listOf(
            data.replace("fieldnotes {", "unrelated {"),
            data.replace("sourceSets.main\n", "sourceSets.client\n"),
            data.replace("srcDir ", "srcDirs "),
            data.replace("args '--mod'", "ignore '--mod'"),
            data.replace("archivesBaseName, ", "other, "),
            data.replace("archivesBaseName =", "alias ="),
            data.replace("minecraft {", "archivesBaseName = 'hijack'\nminecraft {"),
            data.replace("data {", "client {"),
            data.replaceFirst("'--existing',", "'--existing-mod',"),
            data.replace("'--output',", "'--input',"),
            data.replace("file('src/main/resources/')", "computed()"),
            data.replace("source sourceSets.main", "source sourceSets.main\n                    source sourceSets.extra"),
            data.replace("args '--mod'", "args '--include'\n            args '--mod'"),
            data.replace("plugins {", "plugins {\n    id 'additional.task.plugin'"),
            data.replace("data {", "data {\n            args = provider.get()"),
            data.replace("'--output',", "// retain this note\n                '--output',"),
            data + "\nprocessResources { exclude 'data/**' }",
            data + "\napply from: 'other.gradle'",
            data + "\nsourceSets.main.resources.srcDir 'extra'",
            "def script = '''\n" + data + "\n'''",
            "/*\n" + data + "\n*/",
            data.replace("archivesBaseName =", "println \"${'$'}{mutate()}\"\narchivesBaseName =")
        )) {
            setup(variant)
            reject()
        }
    }

    @Test fun resourceAndMetadataAmbiguityRejectBeforeWriting() {
        setup()
        val extra = listOf(
            generated.resolve("pack.mcmeta") to pack,
            generated.resolve("assets/fieldnotes/lang.json") to "{}",
            generated.resolve("assets/fieldnotes/LANG.json") to "{}",
            dir.resolve("settings.gradle") to "include ':another'",
            dir.resolve("buildSrc/build.gradle") to ""
        )
        for ((file, text) in extra) {
            file.parent.createDirectories()
            file.writeText(text)
            reject()
            Files.delete(file)
        }
        Files.delete(dir.resolve("buildSrc"))
        for (text in listOf(toml + "[[mods]]\nmodId='peer'\n", toml.replace("fieldnotes", "contrast"),
                "description='''\n" + toml + "'''\n", toml.replace("modId=", "modId='copy'\nmodId="))) {
            main.resolve("META-INF/mods.toml").writeText(text)
            reject()
        }
        main.resolve("META-INF/mods.toml").writeText(toml)
        for (text in listOf(pack.dropLast(1) + ",\"filter\":{}}", pack.replace("15", "16"), "bad-json")) {
            main.resolve("pack.mcmeta").writeText(text)
            reject()
        }
        main.resolve("pack.mcmeta").writeText(pack)
        for (text in listOf("mod_id=other\n", "mod_id=fieldnotes\nmodid=fieldnotes\n", "mod_id=field\\\nnotes\n", "x=y\n")) {
            props.writeText(text)
            reject()
        }
    }
}
