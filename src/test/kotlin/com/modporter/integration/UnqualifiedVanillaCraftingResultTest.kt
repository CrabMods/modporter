package com.modporter.integration

import com.modporter.mapping.MappingDatabase
import com.modporter.resources.ResourceMigrationPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class UnqualifiedVanillaCraftingResultTest {
    private fun fixture(root: Path, name: String, raw: String): Path =
        root.resolve("src/main/resources/data/neutral/recipes/$name.json").also { file ->
            Files.createDirectories(file.parent)
            Files.writeString(file, raw)
        }

    @Test fun unqualifiedCraftingUsesTheKnownVanillaResultShape() {
        withLinkSandbox("modporter-unqualified-crafting-", ::verify)
    }

    @Test fun symbolicDirectoriesDoNotGainAccessFromTheNewRule() {
        withLinkSandbox("modporter-crafting-links-", ::verifySymbolicDirectories)
    }

    internal fun verifySymbolicDirectories(sandbox: Path) {
        val txt = """{"type":"crafting_shapeless","result":{"item":"neutral:out"}}"""
        fun directFixture(dir: Path): Path = dir.resolve("actual.json").also {
            Files.createDirectories(it.parent)
            Files.writeString(it, txt)
        }
        val cases = listOf("data-root", "recipe-root", "resources-parent")
        for (kind in cases) {
            val box = sandbox.resolve(kind)
            val project = box.resolve("project")
            // Every symlink target is created and remains within this test sandbox.
            val target = if (kind == "data-root") directFixture(box.resolve("arena/neutral/recipe"))
                else if (kind == "recipe-root") directFixture(box.resolve("arena"))
                else directFixture(project.resolve("in-project-physical/data/neutral/recipe"))
            val (link, destination) = when (kind) {
                "data-root" -> project.resolve("src/main/resources/data") to box.resolve("arena")
                "recipe-root" -> project.resolve("src/main/resources/data/neutral/recipe") to box.resolve("arena")
                else -> project.resolve("src/main/resources") to project.resolve("in-project-physical")
            }
            Files.createDirectories(link.parent)
            try {
                Files.createSymbolicLink(link, destination.toAbsolutePath())
            } catch (e: Exception) {
                org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic-link creation unavailable: ${e.message}")
                return
            }
            val pass = ResourceMigrationPass(MappingDatabase.load("/mappings/forge2neo"))
            val result = pass.apply(project)
            assertEquals(emptyList<String>(), result.errors, kind)
            assertEquals(false, result.changes.any { it.ruleId == "res-recipe-result-entry-id" }, kind)
            assertEquals(txt, Files.readString(target), kind)
            assertEquals(true, Files.isSymbolicLink(link), kind)
        }
    }

    internal fun verify(root: Path) {
        val active = linkedMapOf(
            "shapeless" to """{"type":"crafting_shapeless","category":"misc","ingredients":[{"item":"minecraft:stick"}],"result":{"item":"neutral:out","count":3},"opaque":{"result":{"item":"neutral:untouched"}}}""",
            "shaped" to """{"type":"crafting_shaped","pattern":["A"],"key":{"A":{"item":"minecraft:stick"}},"result":{"item":"neutral:out"}}""",
            "already_qualified" to """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:stick"}],"result":{"item":"neutral:out","count":1}}"""
        )
        val held = linkedMapOf(
            "foreign" to """{"type":"thirdparty:crafting_shapeless","result":{"item":"opaque"}}""",
            "other_prefix" to """{"type":"minecraft_extra:crafting_shaped","result":{"item":"opaque"}}""",
            "other_bare" to """{"type":"custom_assembler","result":{"item":"opaque"}}""",
            "uncovered_bare" to """{"type":"smithing_trim","result":{"item":"opaque"}}""",
            "missing" to """{"result":{"item":"opaque"}}""",
            "non_string_type" to """{"type":false,"result":{"item":"opaque"}}""",
            "id_present" to """{"type":"crafting_shaped","result":{"id":"neutral:out","count":1}}""",
            "same_old_and_new" to """{"type":"crafting_shapeless","result":{"item":"neutral:out","id":"neutral:out","count":2}}""",
            "conflicting_old_and_new" to """{"type":"crafting_shapeless","result":{"item":"neutral:old","id":"neutral:new","count":3}}""",
            "null_id_with_legacy" to """{"type":"crafting_shapeless","result":{"item":"neutral:old","id":null}}""",
            "invalid_number_item" to """{"type":"crafting_shaped","result":{"item":123}}""",
            "empty_item" to """{"type":"crafting_shaped","result":{"item":""}}""",
            "unknown_array" to """{"type":"crafting_shapeless","result":[{"item":"opaque"}]}""",
            "unknown_scalar" to """{"type":"crafting_shapeless","result":"opaque"}""",
            "only_nested" to """{"type":"thirdparty:composite","recipe":{"type":"crafting_shapeless","result":{"item":"opaque"}}}"""
        )
        for ((name, text) in active + held) fixture(root, name, "$text\n")
        val neighbors = listOf(
            "neutral/structure/neighbor.json", "neutral/loot_table/recipe/same_segment.json",
            "neutral/tags/item/recipe/same_segment_tag.json", "neutral/recipe_metadata/adjacent.json",
            "recipe/custom/namespace_named_recipe.json"
        ).map { root.resolve("src/main/resources/data/$it") }
        val otherCategory = """{"type":"crafting_shapeless","result":{"item":"opaque"}}"""
        for (neighbor in neighbors) {
            Files.createDirectories(neighbor.parent)
            Files.writeString(neighbor, otherCategory)
        }
        val nestedSource = root.resolve("src/main/resources/data/neutral/recipes/folders/descendant/nested.json")
        Files.createDirectories(nestedSource.parent)
        Files.writeString(nestedSource, otherCategory)

        val linkedFile = root.resolve("src/main/resources/data/neutral/recipes/link.json")
        val external = root.resolve("synthetic-outside-data.txt")
        Files.writeString(external, otherCategory)
        val linkedCreated = try {
            Files.createSymbolicLink(linkedFile, external.toAbsolutePath())
            true
        } catch (_: Exception) {
            false
        }

        val pass = ResourceMigrationPass(MappingDatabase.load("/mappings/forge2neo"))
        pass.analyze(root)
        for ((name, text) in active + held) assertEquals("$text\n", Files.readString(
            root.resolve("src/main/resources/data/neutral/recipes/$name.json")))
        val report = pass.apply(root)
        assertEquals(emptyList<String>(), report.errors)
        val transformed = report.changes.filter { it.ruleId == "res-recipe-result-entry-id" }.map { it.file.fileName.toString() }.toSet()
        assertEquals(active.keys.map { "$it.json" }.toSet() + "nested.json", transformed)
        val recipeDir = root.resolve("src/main/resources/data/neutral/recipe")
        for ((name, text) in active) {
            val before = Json.parseToJsonElement(text).jsonObject
            val after = Json.parseToJsonElement(Files.readString(recipeDir.resolve("$name.json"))).jsonObject
            val expected = JsonObject(before.toMutableMap().also { values ->
                values["result"] = JsonObject(before.getValue("result").jsonObject.toMutableMap().also {
                    it["id"] = checkNotNull(it.remove("item"))
                })
            })
            assertEquals(expected, after, name)
        }
        for ((name, text) in held) assertEquals("$text\n", Files.readString(recipeDir.resolve("$name.json")), name)
        for (neighbor in neighbors) assertEquals(otherCategory, Files.readString(neighbor), neighbor.toString())
        if (linkedCreated) assertEquals(true, Files.isSymbolicLink(recipeDir.resolve("link.json")))
        assertEquals(otherCategory, Files.readString(external), "external symlink target must not be written")
        val nested = recipeDir.resolve("folders/descendant/nested.json")
        assertEquals("opaque", Json.parseToJsonElement(Files.readString(nested)).jsonObject
            .getValue("result").jsonObject.getValue("id").jsonPrimitive.content)
        val stable = (active.keys + held.keys).associateWith { Files.readString(recipeDir.resolve("$it.json")) }
        val replay = pass.apply(root)
        assertEquals(emptyList<String>(), replay.errors)
        assertEquals(false, replay.changes.any { it.ruleId == "res-recipe-result-entry-id" })
        for ((name, text) in stable) assertEquals(text, Files.readString(recipeDir.resolve("$name.json")))
    }
}
