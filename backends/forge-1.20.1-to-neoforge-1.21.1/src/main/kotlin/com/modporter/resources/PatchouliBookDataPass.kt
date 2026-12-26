package com.modporter.resources

import com.modporter.core.pipeline.*
import com.modporter.platforms.SourceMask
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.*

/**
 * The old custom recipe identifies the book, while a matching reward supplies
 * the actual book item and identifying NBT. Patchouli 1.21.1-93's ItemModBook
 * factory writes that identifier to PatchouliDataComponents.BOOK instead.
 */
class PatchouliBookDataPass : Pass {
    override val name = "Patchouli book recipes and rewards"
    override val order = 3
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    override fun isApplicable(projectDir: Path): Boolean {
        val script = projectDir.resolve("build.gradle")
        return script.isRegularFile(NOFOLLOW_LINKS) &&
            Regex("""(?m)^[ \t]*runtimeOnly\s+fg\.deobf\(['"]vazkii\.patchouli:Patchouli:1\.20\.1-84\.1-FORGE['"]\)\s*$""")
                .containsMatchIn(SourceMask.mask(script.readText(), literals = false))
    }

    private fun process(project: Path, write: Boolean): PassResult {
        if (!isApplicable(project)) return PassResult(name, emptyList())
        val data = project.toAbsolutePath().normalize().resolve("src/main/resources/data")
        if (!data.isDirectory()) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val format = Json { prettyPrint = true }
        fun source(file: Path): String {
            require(file.startsWith(data) && file.normalize() == file && file.toRealPath() == file &&
                file.isRegularFile(NOFOLLOW_LINKS)) { "Not a project-owned resource: $file" }
            return file.readText()
        }
        fun edit(path: Path, from: String, to: JsonObject) {
            require(changes.none { it.file == path }) { "Multiple book rewrites for $path" }
            changes += Change(path, 1, "Write the original guide book ID as a data component", from,
                format.encodeToString(JsonObject.serializer(), to) + "\n", Confidence.HIGH, "res-patchouli-book-components")
        }
        try {
            for (file in Files.walk(data).use { it.filter { p -> p.isRegularFile(NOFOLLOW_LINKS) &&
                    p.extension == "json" && data.relativize(p).nameCount >= 3 &&
                    data.relativize(p).getName(1).toString() == "recipes" }.sorted().toList() }) {
                val raw = source(file)
                if ("patchouli:shapeless_book_recipe" !in raw) continue
                val recipe = Json.parseToJsonElement(raw).jsonObject
                if (recipe["type"] != JsonPrimitive("patchouli:shapeless_book_recipe")) continue
                val book = recipe.getValue("book").jsonPrimitive
                require(recipe.keys == setOf("type","ingredients","book") && book.isString &&
                    book.content.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")) &&
                    recipe.getValue("ingredients").jsonArray.size in 1..9) { "Unknown book recipe: $file" }
                val (ns, id) = book.content.split(':')
                require(ns == data.relativize(file).first().toString() && ns !in listOf(".", "..") &&
                    id.split('/').none { it.isBlank() || it in listOf(".", "..") })
                val definition = Json.parseToJsonElement(source(data.resolve("$ns/patchouli_books/$id/book.json"))).jsonObject
                require("custom_book_item" !in definition && "extend" !in definition) { "Custom book binding: $book" }
                val rewardFile = data.resolve("$ns/loot_tables/$id.json")
                val originalReward = source(rewardFile)
                val reward = Json.parseToJsonElement(originalReward).jsonObject
                require(reward["type"]?.jsonPrimitive?.content in setOf("advancement_reward", "minecraft:advancement_reward"))
                val pool = reward.getValue("pools").jsonArray.single().jsonObject
                val item = pool.getValue("entries").jsonArray.single().jsonObject
                require(item["type"]?.jsonPrimitive?.content in setOf("item","minecraft:item") &&
                    item["name"] == JsonPrimitive("patchouli:guide_book") && item.keys == setOf("type","name","functions"))
                val fn = item.getValue("functions").jsonArray.single().jsonObject
                require(fn.keys == setOf("function","tag") &&
                    fn["function"]?.jsonPrimitive?.content in setOf("set_nbt","minecraft:set_nbt"))
                val components = buildJsonObject { put("patchouli:book", book) }
                require(Json.parseToJsonElement(fn.getValue("tag").jsonPrimitive.content) == components) {
                    "Book recipe and reward must agree exactly: $file"
                }
                edit(file, raw, buildJsonObject {
                    put("type", "minecraft:crafting_shapeless")
                    put("ingredients", recipe.getValue("ingredients"))
                    putJsonObject("result") {
                        put("id", item.getValue("name"))
                        put("components", components)
                    }
                })
                val function = buildJsonObject {
                    put("function", "minecraft:set_components")
                    put("components", components)
                }
                val entry = JsonObject(item + ("functions" to JsonArray(listOf(function))))
                val newPool = JsonObject(pool + ("entries" to JsonArray(listOf(entry))))
                edit(rewardFile, originalReward, JsonObject(reward + ("pools" to JsonArray(listOf(newPool)))))
            }
        } catch (e: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Unverified Patchouli book migration: ${e.message}"))
        }
        if (write) changes.forEach { it.file.writeText(it.after) }
        return PassResult(name, changes)
    }
}
