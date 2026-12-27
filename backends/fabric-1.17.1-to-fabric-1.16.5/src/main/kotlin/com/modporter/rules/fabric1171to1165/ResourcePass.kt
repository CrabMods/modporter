package com.modporter.rules.fabric1171to1165

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken

internal object ResourcePass {
    private val json = GsonBuilder().disableHtmlEscaping().serializeNulls().setPrettyPrinting().create()
    private val languageFile = Regex("""assets/[a-z0-9_.-]+/lang/[a-z0-9_]+\.json""")

    fun isLanguageFile(resource: String) = languageFile.matches(resource)

    fun plan(plan: DeferredPlan, sdk: YarnBindings) {
        plan.at("metadata", "src/main/resources/fabric.mod.json")
        val mod = parse(plan.read())
        require(mod["schemaVersion"]?.toString() == "1") { "Expected Fabric metadata schema 1" }
        require(listOf("mixins", "accessWidener", "jars", "breaks", "conflicts").none(mod::has)) {
            "Unverified Mixin, access widener, nested mod or exclusion constraint"
        }
        val deps = mod["depends"] as? JsonObject ?: error("Missing depends object")
        require(deps.keySet().all { it in setOf("minecraft", "fabricloader", "java", "fabric", "fabric-api") }) {
            "Required integration needs separate target-version proof"
        }
        val minecraft = when (deps.string("minecraft")) {
            "1.17.1", "=1.17.1" -> "1.16.5"
            "1.17.x", "1.17.*", "~1.17", "~1.17.1", ">=1.17 <1.18",
            ">=1.17.1 <1.18", ">=1.17.1 <1.18.0" -> ">=1.16.5 <1.17"
            else -> error("Expected an exact or bounded Minecraft 1.17.x dependency")
        }
        deps.addProperty("minecraft", minecraft)
        if (deps.has("java")) {
            val java = when (deps.string("java")) {
                ">=16", ">=16.0.0" -> ">=8"
                "16", "=16" -> "8"
                else -> error("Unsupported Java constraint")
            }
            deps.addProperty("java", java)
        }
        if (deps.has("fabricloader")) {
            val loader = deps.string("fabricloader")
            when {
                loader == sdk.source.loader -> deps.addProperty("fabricloader", sdk.target.loader)
                loader == "*" -> Unit
                loader.startsWith(">=") -> {
                    val minimum = loader.removePrefix(">=")
                    require(YarnBindings.satisfies(sdk.source.loader, minimum) &&
                        YarnBindings.satisfies(sdk.target.loader, minimum)) { "Unproven Fabric Loader minimum" }
                }
                else -> error("Unproven Fabric Loader requirement")
            }
        }
        val api = listOf("fabric", "fabric-api").filter(deps::has)
        require(api.size <= 1) { "Ambiguous Fabric API dependency" }
        for (key in api) {
            val from = requireNotNull(sdk.source.api) { "Missing Fabric API in source SDK" }
            val to = requireNotNull(sdk.target.api) { "Missing Fabric API in target SDK" }
            when (deps.string(key)) {
                "*" -> Unit
                from -> deps.addProperty(key, to)
                ">=$from" -> deps.addProperty(key, ">=$to")
                else -> error("Unsupported Fabric API range")
            }
        }
        plan.stage(json.toJson(mod) + "\n", "Retarget Fabric platform requirements")

        plan.at("pack", "src/main/resources/pack.mcmeta")
        if (plan.exists()) {
            val root = parse(plan.read())
            val pack = root["pack"] as? JsonObject ?: error("Missing pack object")
            require(pack["pack_format"]?.toString() == "7" && !pack.has("supported_formats") && !root.has("overlays")) {
                "Expected an unambiguous numeric pack_format 7"
            }
            pack.addProperty("pack_format", 6)
            plan.stage(json.toJson(root) + "\n", "Backport pack format 7 to 6")
        }
    }

    private fun JsonObject.string(key: String): String {
        val value = get(key) as? JsonPrimitive
        require(value != null && value.isString) { "Expected string dependency $key" }
        return value.asString
    }

    // Tree parsers normally let a later duplicate hide a competing constraint.
    private fun parse(text: String): JsonObject = JsonReader(text.reader()).use { reader ->
        fun element(depth: Int): JsonElement {
            require(depth < 128) { "Excessive JSON nesting" }
            return when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        require(!has(key)) { "Duplicate JSON key $key" }
                        add(key, element(depth + 1))
                    }
                    reader.endObject()
                }
                JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                    reader.beginArray()
                    while (reader.hasNext()) add(element(depth + 1))
                    reader.endArray()
                }
                JsonToken.NUMBER -> JsonPrimitive(reader.nextString().toBigDecimal())
                JsonToken.STRING -> JsonPrimitive(reader.nextString())
                JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                JsonToken.NULL -> JsonNull.INSTANCE.also { reader.nextNull() }
                else -> error("Invalid JSON value")
            }
        }
        val result = element(0)
        require(reader.peek() == JsonToken.END_DOCUMENT && result.isJsonObject) { "Expected one JSON object" }
        result.asJsonObject
    }
}
