package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class PlainLanguagePackOrderTest {
    @TempDir lateinit var project: Path

    private val resources get() = project.resolve("src/main/resources")
    private val metadata get() = resources.resolve("pack.mcmeta")
    private val language get() = resources.resolve("assets/travel/lang/ja_jp.json")
    private val words = """{"screen.travel.map":"地図 8"}"""
    private val pass = run {
        val route = requireNotNull(MigrationRoutes.get("forge-1.18.2-to-forge-1.19.2"))
        val context = MigrationContext(
            route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
            allowExperimental = true
        )
        Forge1182ToForge1192RulePackProvider()
            .create(context, PipelineOptions(offline = true, resolveDeps = false))
            .single { it.name == "Forge plain language-pack metadata" }
    }

    private fun writePack(content: String) {
        Files.createDirectories(language.parent)
        Files.writeString(language, words)
        Files.writeString(metadata, content)
    }

    @Test fun migratesOnlyTheNumberInEitherOrder() {
        val description = """"description":"Travel 8, 地図 8/8""""
        for (reverse in listOf(false, true)) {
            fun pack(version: Int): String {
                val format = "\"pack_format\" : $version"
                val pair = if (reverse) "$description,\t$format" else "$format,\t$description"
                return "{\r\n\t\"pack\": { $pair }\n}\r\n"
            }
            val before = pack(8)
            val after = pack(9)
            writePack(before)
            val preview = pass.analyze(project)
            val change = preview.changes.single()
            assertEquals("forge-plain-language-pack-format", change.ruleId)
            assertEquals(before, change.before)
            assertEquals(after, change.after)
            assertEquals(before, Files.readString(metadata))
            assertEquals(preview, pass.apply(project))
            assertEquals(after, Files.readString(metadata))
            assertEquals(words, Files.readString(language))
            val repeated = pass.apply(project)
            assertTrue(repeated.changes.isEmpty() && repeated.skipped.isEmpty())
            assertEquals(after, Files.readString(metadata))
        }
    }

    @Test fun preservesUnicodeEscapeSpellingAndPairs() {
        val title = """Caf\u00e9 8, \u5730\u56F3 \uD83D\uDCD6"""
        for (body in listOf(
            """"description":"$title","pack_format":8""",
            """"pack_format":8,"description":"$title""""
        )) {
            val before = """{"pack":{$body}}""" + "\r\n"
            val after = before.replace("\"pack_format\":8", "\"pack_format\":9")
            writePack(before)
            val plan = pass.analyze(project)
            assertEquals(after, plan.changes.single().after)
            assertEquals(before, Files.readString(metadata))
            assertEquals(plan, pass.apply(project))
            assertEquals(after, Files.readString(metadata))
            assertEquals(words, Files.readString(language))
            val again = pass.apply(project)
            assertTrue(again.changes.isEmpty() && again.skipped.isEmpty())
            assertEquals(after, Files.readString(metadata))
        }
    }

    @Test fun decodedDescriptionMustStillBePlainText() {
        for (text in listOf(
            """Map\u000aGuide""", """Map\u007f""", """\u0022quoted\u0022""", """A\u005cB""",
            """\uD83D""", """\uDCD6""", """\uD83D\u5730""", """\uDCD6\uD83D"""
        )) {
            writePack("""{"pack":{"pack_format":8,"description":"$text"}}""")
            unchanged()
        }
    }

    @Test fun rawAndEscapedC1DescriptionsAreEquallyOutOfScope() {
        for (code in 0x80..0x9f) {
            val escaped = "\\u" + code.toString(16).padStart(4, '0')
            for (text in listOf(code.toChar().toString(), escaped)) {
                val input = """{"pack":{"description":"Map ${text} Guide","pack_format":8}}"""
                writePack(input)
                val preview = pass.analyze(project)
                assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
                assertEquals(listOf("Pack description is not plain text after decoding"), preview.skipped)
                assertTrue(input == Files.readString(metadata))
                assertTrue(preview == pass.apply(project))
                assertTrue(input == Files.readString(metadata))
            }
        }
    }

    @Test fun c1NeighboursAndLiteralSupplementaryTextRemainPlain() {
        val title = "~\u00a0地図\uD83D\uDCD6"
        val input = """{"pack":{"pack_format":8,"description":"${title}"}}"""
        val expected = """{"pack":{"pack_format":9,"description":"${title}"}}"""
        writePack(input)
        val preview = pass.analyze(project)
        assertTrue(preview.skipped.isEmpty())
        assertEquals(expected, preview.changes.single().after)
        assertEquals(input, Files.readString(metadata))
        assertEquals(preview, pass.apply(project))
        assertEquals(expected, Files.readString(metadata))
    }

    private fun unchanged() {
        val before = Files.readString(metadata)
        val preview = pass.analyze(project)
        assertTrue(preview.changes.isEmpty(), before)
        assertEquals(1, preview.skipped.size, before)
        assertEquals(preview, pass.apply(project))
        assertEquals(before, Files.readString(metadata))
    }

    @Test fun otherMetadataRemainsOutOfScope() {
        for (pack in listOf(
            """"description":"Travel","pack_format":7""",
            """"description":"Travel","pack_format":8.0""",
            """"description":"Travel","pack_format":"8"""",
            """"description":{"text":"Travel"},"pack_format":8""",
            """"description":"A\nB","pack_format":8""",
            """"description":"Travel","pack_format":8,"extra":1""",
            """"description":"Travel","description":"Atlas","pack_format":8""",
            """"pack_format":8,"description":"Travel","pack_format":8"""
        )) {
            writePack("""{"pack":{$pack}}""")
            unchanged()
        }
    }

    @Test fun descriptionFirstStillRequiresOnlyLanguageFiles() {
        writePack("""{"pack":{"description":"Travel","pack_format":8}}""")
        Files.delete(language)
        unchanged()
        Files.writeString(language, """{"map":8}""")
        unchanged()
        Files.writeString(language, words)
        val recipe = resources.resolve("data/travel/recipes/map.json")
        Files.createDirectories(recipe.parent)
        Files.writeString(recipe, "{}")
        unchanged()
        Files.delete(recipe)
        Files.createDirectories(project.resolve("src/generated"))
        unchanged()
    }
}
