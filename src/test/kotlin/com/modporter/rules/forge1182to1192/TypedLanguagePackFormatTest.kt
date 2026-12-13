package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class TypedLanguagePackFormatTest {
    private val description = "\"description\" : \"Cirrus \\u96ea, 9, 8\""
    private val base = "\"pack_format\": 9"
    private val client = "\"forge:resource_pack_format\"  : 8"
    private val server = "\"forge:data_pack_format\":\t9"
    private val fields = listOf(description, base, client, server)
    private val old = pack(fields)
    private val target = pack(fields.map(::upgrade))
    private val resources = Path.of("src/main/resources")
    private val lang = resources.resolve("assets/cirrus/lang/en_us.json")
    private val rule = "forge-plain-language-pack-format"
    private val pass = run {
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.18.2"), PlatformCoordinate.parse("forge@1.19.2")
        )
        val context = MigrationEngine.context(plan, allowExperimental = true)
        Forge1182ToForge1192RulePackProvider().create(context, PipelineOptions())
            .single { it.name == "Forge plain language-pack metadata" }
    }

    private fun upgrade(field: String) = when (field) {
        client -> client.dropLast(1) + "9"
        server -> server.dropLast(1) + "10"
        else -> field
    }

    private fun pack(parts: List<String>) = parts.joinToString(",\r\n\t", " {\"pack\":{\r\n\t", "\r\n}}\r\n")

    private fun language(root: Path, text: String = """{"sky.cirrus": "Cirrus"}""") {
        Files.createDirectories(root.resolve(lang).parent)
        Files.writeString(root.resolve(lang), text)
    }

    private fun check(root: Path, input: String, expected: String?) {
        val metadata = Files.createDirectories(root.resolve(resources)).resolve("pack.mcmeta")
        Files.writeString(metadata, input)
        val preview = pass.analyze(root)
        assertEquals(input, Files.readString(metadata))
        val actual = pass.apply(root)
        assertEquals(preview, actual)
        assertEquals(0, actual.errorCount)
        assertEquals(if (expected == null) 1 else 0, actual.skipped.size, input)
        val ids = if (expected != null && expected != input) listOf(rule) else emptyList()
        assertEquals(ids, actual.changes.map { it.ruleId })
        assertEquals(setOf(rule), pass.registeredRuleIds)
        assertEquals(ids, actual.acceptedMatches)
        assertEquals(expected ?: input, Files.readString(metadata))
    }

    @Test
    fun `every key order preserves whitespace and the literal description`(@TempDir root: Path) {
        language(root)
        var count = 0
        fun visit(chosen: List<String>, left: List<String>) {
            if (left.isEmpty()) {
                check(root, pack(chosen), pack(chosen.map(::upgrade)))
                count++
            } else {
                for (field in left) visit(chosen + field, left - field)
            }
        }
        visit(emptyList(), fields)
        assertEquals(24, count)
    }

    @Test
    fun `the target is idempotent and the original plain pair still works`(@TempDir root: Path) {
        language(root)
        check(root, target, target)
        val source = "\"pack_format\": 8"
        check(root, pack(listOf(source, description)), pack(listOf(base, description)))
        check(root, pack(listOf(description, source)), pack(listOf(description, base)))
    }

    @Test
    fun `partial inconsistent duplicate and extended shapes are refused`(@TempDir root: Path) {
        language(root)
        for (other in listOf(
            fields - client, fields - server, fields - base, fields - description,
            fields + client, fields + description, fields + "\"added\": 1",
            fields - server + client, fields - server + description
        )) check(root, pack(other), null)
        for (other in listOf(
            old.replace(base, "\"pack_format\": 8"), old.replace(server, upgrade(server)),
            old.replace(client, upgrade(client)), old.replace(client, client + ".0"),
            old.replace(client, client.dropLast(1) + "\"8\""),
            old.replace(client, client.dropLast(1) + "08"),
            old.replace("\\u96ea", "\\u001f"), old.replace("\\u96ea", "\\uD800"),
            old.replace(description, "\"description\": {\"text\": \"Cloud\"}"),
            old.replace("}}", "},\"overlay\":{}}"), old.replace("}}", ",}}")
        )) check(root, other, null)
    }

    @Test
    fun `both old and target require real language files and no other payload`(@TempDir root: Path) {
        val mixed = root.resolve("mixed")
        language(mixed)
        val extra = mixed.resolve(resources).resolve("data/cirrus/recipes/decoration.json")
        Files.createDirectories(extra.parent)
        Files.writeString(extra, "{}")
        val generated = root.resolve("generated")
        language(generated)
        Files.createDirectories(generated.resolve("src/generated/resources"))
        val nonText = root.resolve("nonText")
        language(nonText, """{"sky.cirrus": 7}""")
        for (dir in listOf(root.resolve("empty"), mixed, generated, nonText)) {
            check(dir, old, null)
            check(dir, target, null)
        }
    }

    @Test
    fun `known rule without metadata has no observed match`(@TempDir root: Path) {
        language(root)
        val preview = pass.analyze(root)
        assertEquals(preview, pass.apply(root))
        assertEquals(setOf(rule), pass.registeredRuleIds)
        assertEquals(0, preview.errorCount)
        assertTrue(preview.skipped.isEmpty())
        assertTrue(preview.changes.isEmpty())
        assertTrue(preview.acceptedMatches.isEmpty())
        assertFalse(Files.exists(root.resolve(resources).resolve("pack.mcmeta")))
    }
}
