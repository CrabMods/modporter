package com.modporter.resources

import com.modporter.core.pipeline.*
import com.modporter.platforms.SourceMask
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile
import kotlin.io.path.*

/**
 * Botany Pots changed category intersection to an item ingredient, replaced
 * harvest entries with drop providers, and split display state from options.
 * Resolve categories from the actual source jar plus the mod's soil recipes.
 * The dependency mapping selects the corresponding NeoForge serializer jar.
 */
class BotanyPotRecipesPass : Pass {
    override val name = "Botany Pots data contracts"
    override val order = 3

    private val source = "curse.maven:botany-pots-353928:6348581"
    private val destination = "maven.modrinth:botany-pots:RjHfHgSn"
    private val types = setOf("botanypots:soil", "botanypots:crop", "botanypots:pot_interaction")
    private val format = Json { prettyPrint = true }

    override fun isApplicable(projectDir: Path): Boolean {
        val file = projectDir.resolve("build.gradle")
        if (!file.isRegularFile(NOFOLLOW_LINKS)) return false
        val active = SourceMask.mask(file.readText(), literals = false)
        return Regex("""(?m)^[ \t]*runtimeOnly\s*\(\s*fg\.deobf\(\s*["']${Regex.escape(source)}["']\s*\)\s*\)\s*$""").containsMatchIn(active)
    }

    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private fun jar(coordinate: String, digest: String): Path {
        val (group, artifact, version) = coordinate.split(':')
        val home = System.getenv("GRADLE_USER_HOME")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
            ?: Path.of(System.getProperty("user.home"), ".gradle")
        val dir = home.resolve("caches/modules-2/files-2.1/$group/$artifact/$version")
        require(dir.isDirectory()) { "No cached dependency for $coordinate" }
        val file = Files.walk(dir, 2).use { paths ->
            requireNotNull(paths.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.name == "$artifact-$version.jar" }.toList().singleOrNull())
        }
        require(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.readBytes())) == digest) {
            "Unverified serializer dependency $coordinate"
        }
        return file
    }

    private fun process(project: Path, write: Boolean): PassResult {
        if (!isApplicable(project)) return PassResult(name, emptyList())
        val root = project.toAbsolutePath().normalize()
        val sources = linkedMapOf<String, JsonObject>()
        val originals = linkedMapOf<String, String>()
        val edits = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        try {
            val data = root.resolve("src/main/resources/data")
            if (!data.isDirectory()) return PassResult(name, emptyList())
            Files.walk(data).use { paths ->
                paths.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.extension == "json" }.sorted().forEach { file ->
                    val rel = data.relativize(file)
                    if (rel.nameCount < 3 || rel.getName(1).toString() != "recipes") return@forEach
                    val raw = file.readText()
                    if ("botanypots:" !in raw) return@forEach
                    val obj = Json.parseToJsonElement(raw).jsonObject
                    if (obj["type"]?.jsonPrimitive?.content !in types) return@forEach
                    require(file.toRealPath() == root.toRealPath().resolve(root.relativize(file))) { "Linked recipe $rel" }
                    sources[rel.invariantSeparatorsPathString] = obj
                    originals[rel.invariantSeparatorsPathString] = raw
                }
            }
            if (sources.isEmpty()) return PassResult(name, emptyList())
            val owner = root.resolve("gradle.properties").readLines().single { it.matches(Regex("""\s*mod_id\s*=\s*[a-z][a-z0-9_]*\s*""")) }
                .substringAfter('=').trim()
            val sourceJar = jar(source, "1d65b688af6cfc70bf0b4e8ccf3d9542e6d6fb0f82083c130c1b9673d402b0de")
            val targetJar = jar(destination, "45b23ac195511f724f62ab5f0c2d7a1c2c2403ff324a7403a1142e28a7d65edd")
            val soils = linkedMapOf<String, JsonObject>()
            ZipFile(sourceJar.toFile()).use { zip ->
                for (entry in zip.entries().asSequence()) {
                    if (!entry.name.startsWith("data/") || "/recipes/" !in entry.name || !entry.name.endsWith(".json")) continue
                    val raw = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                    if ("botanypots:soil" !in raw) continue
                    val obj = Json.parseToJsonElement(raw).jsonObject
                    if (obj["type"] == JsonPrimitive("botanypots:soil")) soils[entry.name.removePrefix("data/")] = obj
                }
            }
            require(soils.isNotEmpty()) { "Missing dependency soil definitions" }
            val nativeCategories = ZipFile(targetJar.toFile()).use { zip ->
                zip.entries().asSequence().map { it.name }.filter { it.startsWith("data/botanypots/tags/item/soil/") && it.endsWith(".json") }
                    .map { it.removePrefix("data/botanypots/tags/item/soil/").removeSuffix(".json") }.toSet()
            }
            val result = translate(owner, sources, soils, nativeCategories)
            for ((path, obj) in result) {
                val file = data.resolve(path)
                require(file.normalize() == file && file.startsWith(data) && file.toAbsolutePath() == file &&
                    generateSequence(file.parent) { it.parent }.takeWhile { it != root }.none { it.isSymbolicLink() })
                if (path !in sources) {
                    val target = path.replace("/loot_tables/", "/loot_table/").replace("/tags/items/", "/tags/item/")
                    require(listOf("main", "generated").all { set ->
                        listOf(path, target).all { key -> !root.resolve("src/$set/resources/data/$key").exists(NOFOLLOW_LINKS) }
                    }) { "Generated data would overwrite $path" }
                }
                val text = format.encodeToString(JsonObject.serializer(), obj) + "\n"
                edits[file] = text
                changes += Change(file, 1, "Migrate Botany Pots soil membership, display, interaction or harvest data",
                    originals[path].orEmpty(), text, Confidence.HIGH, "res-botany-pots-121")
            }
            require(originals.all { (path, raw) -> data.resolve(path).readText() == raw }) { "Recipe changed during planning" }
        } catch (e: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Botany Pots data refused: ${e.message}"))
        }
        if (write) edits.forEach { (file, text) -> file.parent.createDirectories(); file.writeText(text) }
        return PassResult(name, changes)
    }

    private fun JsonObject.keysOnly(vararg allowed: String) {
        require(keys.all { it in allowed }) { "Unsupported fields ${keys - allowed.toSet()}" }
    }
    private fun JsonElement.text() = jsonPrimitive.also { require(it.isString) }.content
    private fun JsonObject.id(key: String) = getValue(key).text().also {
        require(it.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")) && it.split('/').none { p -> p == ".." || p == "." })
    }
    private fun JsonElement.elements() = if (this is JsonArray) this.toList() else listOf(this)
    private fun JsonObject.categories() = getValue("categories").jsonArray.map {
        it.text().lowercase().also { id -> require(id.matches(Regex("[a-z0-9_][a-z0-9_.-]*"))) }
    }.toSet().also { require(it.isNotEmpty()) }
    private fun JsonObject.items(key: String) = getValue(key).elements().map {
        it.jsonObject.run { keysOnly("item"); id("item") }
    }.toSet().also { require(it.isNotEmpty()) }

    /** Returns resource paths before the ordinary 1.21 folder pass. */
    fun translate(owner: String, recipes: Map<String, JsonObject>, dependencySoils: Map<String, JsonObject>,
                  nativeCategories: Set<String>): Map<String, JsonObject> {
        require(owner.matches(Regex("[a-z][a-z0-9_]*")))
        val result = linkedMapOf<String, JsonObject>()
        val soils = (dependencySoils + recipes).filterValues { it["type"] == JsonPrimitive("botanypots:soil") }
        val membership = linkedMapOf<String, MutableMap<String, Boolean>>()
        val contributions = linkedMapOf<String, MutableSet<String>>()
        val seen = mutableSetOf<String>()
        for ((path, soil) in soils) {
            val items = soil.items("input")
            val conditions = soil["bookshelf:load_conditions"]?.jsonArray
            if (conditions != null) {
                val test = conditions.single().jsonObject
                test.keysOnly("type", "values")
                require(test["type"] == JsonPrimitive("bookshelf:item_exists") &&
                    test.getValue("values").elements().map { it.text() }.toSet() == items) { "Unknown soil condition in $path" }
            }
            for (item in items) require(seen.add(item)) { "Overlapping soil definitions for $item" }
            for (category in soil.categories()) {
                val members = membership.getOrPut(category) { sortedMapOf() }
                // These tags index potentially available soils. The legacy test
                // considered loaded recipes, so a missing entry cannot invalidate
                // the other soils. Keep the recipe's own item and display strict.
                for (item in items) members[item] = path !in recipes && conditions == null
                if (path in recipes && category in nativeCategories) contributions.getOrPut(category) { sortedSetOf() }.addAll(items)
            }
        }
        fun tag(members: Map<String, Boolean>) = buildJsonObject {
            put("replace", false)
            putJsonArray("values") {
                members.toSortedMap().forEach { (id, required) ->
                    if (required) add(id) else addJsonObject { put("id", id); put("required", false) }
                }
            }
        }
        for ((category, items) in contributions) result["botanypots/tags/items/soil/$category.json"] =
            tag(items.associateWith { false })
        for ((path, value) in recipes) {
            require(path.matches(Regex("""[a-z0-9_.-]+/recipes/[a-z0-9_./-]+\.json""")) &&
                path.split('/').none { it == "." || it == ".." || it.isEmpty() })
            val key = "modporter/botanypots/" + path.replace("/recipes/", "/").removeSuffix(".json")
            val converted = try {
                when (value.id("type")) {
                    "botanypots:soil" -> soil(value)
                    "botanypots:pot_interaction" -> interaction(value)
                    "botanypots:crop" -> {
                        // The old test is an OR of category intersections. The target
                        // tests the actual soil item. Keep the original categories'
                        // union independent of the new platform's broader defaults.
                        val members = linkedMapOf<String, Boolean>()
                        for (category in value.categories()) membership[category]?.let { members.putAll(it) }
                        require(members.isNotEmpty()) { "No proven soil matches" }
                        result["$owner/tags/items/$key.json"] = tag(members)
                        result["$owner/loot_tables/$key.json"] = harvest(value.getValue("drops").jsonArray)
                        crop(value, "$owner:$key")
                    }
                    else -> error("Unexpected recipe")
                }
            } catch (e: Exception) {
                throw IllegalArgumentException("$path: ${e.message}", e)
            }
            result[path] = converted
        }
        return result
    }

    private fun display(value: JsonObject): JsonObject = buildJsonObject {
        val type = value["type"]?.text() ?: "botanypots:simple"
        put("type", type)
        when (type) {
            "botanypots:transitional" -> {
                value.keysOnly("type", "phases")
                val phases = value.getValue("phases").jsonArray
                require(phases.isNotEmpty() && phases.none { it.jsonObject["type"]?.text() == type })
                put("phases", JsonArray(phases.map { display(it.jsonObject) }))
            }
            "botanypots:aging" -> {
                value.keysOnly("type", "block")
                put("block", value.id("block"))
            }
            "botanypots:simple" -> {
                value.keysOnly("type", "block", "properties", "scale", "offset", "rotation", "renderFluid")
                putJsonObject("block_state") {
                    put("block", value.id("block"))
                    value["properties"]?.jsonObject?.let { props ->
                        put("properties", JsonObject(props.mapValues { (_, v) ->
                            require(v !is JsonNull)
                            JsonPrimitive(v.jsonPrimitive.content)
                        }))
                    }
                }
                val options = buildJsonObject {
                    for (key in listOf("scale", "offset")) value[key]?.jsonArray?.let { vector ->
                        require(vector.size == 3 && vector.all { it.jsonPrimitive.float.isFinite() })
                        put(key, vector)
                    }
                    value["rotation"]?.let { rotations ->
                        put("rotation", JsonArray(rotations.elements().map { JsonPrimitive(it.text()) }))
                    }
                    value["renderFluid"]?.let { put("render_fluid", it.jsonPrimitive.boolean) }
                }
                if (options.isNotEmpty()) put("options", options)
            }
            else -> error("Unsupported Botany Pots display $type")
        }
    }

    private fun JsonObject.light() = (get("lightLevel")?.jsonPrimitive?.int ?: 0).also { require(it in 0..15) }

    private fun soil(value: JsonObject) = buildJsonObject {
        value.keysOnly("type", "input", "display", "growthModifier", "lightLevel", "categories")
        put("type", "botanypots:soil")
        put("input", value.getValue("input"))
        put("display", display(value.getValue("display").jsonObject))
        val factor = value["growthModifier"]?.jsonPrimitive?.float ?: 1f
        // The new soil modifier is added to the global multiplier (default 1).
        val delta = factor - 1f
        require(factor.isFinite() && factor > 0f && delta + 1f == factor) { "Inexact growth modifier $factor" }
        put("growth_modifier", delta)
        put("light_level", value.light())
    }

    private fun interaction(value: JsonObject) = buildJsonObject {
        value.keysOnly("type", "held_ingredient", "soil_ingredient", "soil_output", "sound", "damage_held")
        value.items("held_ingredient")
        value.items("soil_ingredient")
        put("type", "botanypots:pot_interaction")
        put("held_item", value.getValue("held_ingredient"))
        put("soil_item", value.getValue("soil_ingredient"))
        val damage = value["damage_held"]?.jsonPrimitive?.boolean ?: true
        put("damage_held", damage)
        put("consume_held", !damage)
        put("notify_sculk", false)
        val output = value.getValue("soil_output").jsonObject
        output.keysOnly("item", "count")
        putJsonObject("new_soil") {
            put("id", output.id("item"))
            put("count", (output["count"]?.jsonPrimitive?.int ?: 1).also { require(it in 1..99) })
        }
        value["sound"]?.jsonObject?.let { sound ->
            sound.keysOnly("sound", "category", "pitch", "volume")
            putJsonObject("sound_effect") {
                put("id", sound.id("sound"))
                sound["category"]?.let { put("category", it.text().uppercase()) }
                for (key in listOf("pitch", "volume")) sound[key]?.let { put(key, it) }
            }
        }
    }

    private fun crop(value: JsonObject, data: String) = buildJsonObject {
        value.keysOnly("type", "seed", "categories", "growthTicks", "lightLevel", "display", "drops", "#comment")
        value.items("seed")
        put("type", "botanypots:crop")
        value["#comment"]?.let { put("#comment", it) }
        put("input", value.getValue("seed"))
        putJsonObject("soil") { put("tag", data) }
        put("grow_time", value.getValue("growthTicks").jsonPrimitive.int.also { require(it > 0) })
        put("light_level", value.light())
        put("display", JsonArray(value.getValue("display").elements().map { display(it.jsonObject) }))
        putJsonArray("drops") {
            addJsonObject { put("type", "botanypots:loot_table"); put("table_id", data) }
        }
    }

    /** Each legacy entry tests chance once, then rolls an inclusive count of
     * independent copies. A list of independent simple drops would change this
     * distribution. Use one loot pool per entry, in source order. */
    private fun harvest(drops: JsonArray) = buildJsonObject {
        require(drops.isNotEmpty())
        put("type", "minecraft:generic")
        putJsonArray("pools") {
            for (element in drops) addJsonObject {
                val entry = element.jsonObject
                entry.keysOnly("chance", "minRolls", "maxRolls", "output")
                val item = entry.getValue("output").jsonObject
                item.keysOnly("item")
                val min = entry["minRolls"]?.jsonPrimitive?.int ?: 1
                val max = entry["maxRolls"]?.jsonPrimitive?.int ?: 1
                require(min in 0..max)
                val chance = entry.getValue("chance").jsonPrimitive.float
                require(chance in 0f..1f)
                putJsonArray("conditions") {
                    addJsonObject {
                        put("condition", "minecraft:random_chance")
                        // Random.nextFloat() <= chance becomes a strict float comparison.
                        put("chance", if (chance == 1f) chance else Math.nextUp(chance))
                    }
                }
                if (min == max) put("rolls", min)
                else putJsonObject("rolls") { put("type", "minecraft:uniform"); put("min", min); put("max", max) }
                putJsonArray("entries") {
                    addJsonObject { put("type", "minecraft:item"); put("name", item.id("item")) }
                }
            }
        }
    }
}
