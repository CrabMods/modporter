package com.modporter.rules.fabric1171to1182

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal object Fabric1171Resources {
    fun plan(plan: EditPlan) {
        val src = plan.root.resolve("src")
        val resources = src.resolve("main/resources")
        val java = src.resolve("main/java")
        val metadata = resources.resolve("fabric.mod.json")
        val pack = resources.resolve("pack.mcmeta")
        val sources = mutableListOf<Path>()
        val paths = Files.walk(src).use { it.sorted().toList() }
        for (file in paths) {
            require(file.toRealPath() == file) { "Linked source or resource: $file" }
            if (Files.isDirectory(file)) continue
            val name = file.fileName.toString()
            val path = src.relativize(file).joinToString("/")
            when {
                name.endsWith(".java") -> {
                    require(file.startsWith(java)) { "Unsupported Java source root: $path" }
                    sources.add(file)
                }
                !file.startsWith(resources) -> error("Unsupported source layout: $path")
                name == "fabric.mod.json" -> require(file == metadata) { "Ambiguous Fabric descriptor" }
                name == "pack.mcmeta" -> require(file == pack) { "Unverified additional resource or data pack" }
                name.endsWith(".accesswidener") || name.endsWith(".jar") ||
                    (name.endsWith(".json") && "mixin" in name.lowercase()) ->
                    error("Unverified remapping input: $path")
                path.matches(Regex("""main/resources/data/[^/]+/(worldgen|dimension|dimension_type)/.*""")) ->
                    error("Unreviewed world generation data: $path")
            }
        }
        require(sources.isNotEmpty()) { "No Java sources under src/main/java" }
        plan.sources = sources

        val mod = Document(plan.read(metadata))
        val root = mod.root
        require(root["schemaVersion"] == JsonPrimitive(1) && root["id"]?.jsonPrimitive?.isString == true &&
            root.getValue("id").jsonPrimitive.content.isNotBlank() && root["version"]?.jsonPrimitive?.isString == true) {
            "Expected Fabric schema 1 with a string id and version"
        }
        require(("mixins" !in root || root["mixins"] == JsonArray(emptyList())) &&
            "accessWidener" !in root && "jars" !in root && "languageAdapters" !in root) {
            "Mixin targets, access wideners, nested jars and custom adapters need separate proofs"
        }
        for (section in listOf("breaks", "conflicts", "suggests", "recommends")) {
            val keys = root[section]?.jsonObject?.keys.orEmpty()
            require(keys.intersect(setOf("minecraft", "java", "fabricloader")).isEmpty()) {
                "Additional version constraint in $section"
            }
        }
        val depends = root.getValue("depends").jsonObject
        fun dependency(key: String): String {
            val value = depends.getValue(key).jsonPrimitive
            require(value.isString) { "Expected one $key dependency range" }
            return value.content
        }
        val range = when (dependency("minecraft")) {
            "1.17.1", "=1.17.1" -> "1.18.2"
            "1.17.x", "1.17.*", "~1.17", "~1.17.1", ">=1.17 <1.18", ">=1.17.1 <1.18" -> ">=1.18.2 <1.19"
            else -> error("Unverified Minecraft source range")
        }
        mod.set(listOf("depends", "minecraft"), JsonPrimitive(range))
        if ("java" in depends) {
            val javaRange = when (dependency("java")) {
                ">=16" -> ">=17"
                "16", "=16" -> "17"
                else -> error("Unverified Java source range")
            }
            mod.set(listOf("depends", "java"), JsonPrimitive(javaRange))
        }
        if ("fabricloader" in depends) {
            val min = dependency("fabricloader")
            val loader = when {
                min == plan.sdk.sourceLoader -> plan.sdk.targetLoader
                min.matches(Regex(""">=\d+\.\d+\.\d+""")) -> {
                    val bound = min.drop(2).split('.').map(String::toInt)
                    for (version in listOf(plan.sdk.sourceLoader, plan.sdk.targetLoader)) {
                        val diff = version.split('.').map(String::toInt).zip(bound).firstOrNull { it.first != it.second }
                        require(diff == null || diff.first > diff.second) { "Loader outside declared range" }
                    }
                    ">=${plan.sdk.targetLoader}"
                }
                else -> error("Unverified loader range")
            }
            mod.set(listOf("depends", "fabricloader"), JsonPrimitive(loader))
        }
        for (key in listOf("fabric", "fabric-api")) {
            if (key in depends) require(plan.declaresApi && key in plan.sdk.targetApiIds && dependency(key) == "*") {
                "Unverified Fabric API dependency constraint"
            }
        }
        plan.replace(metadata, mod.render())

        if (pack in paths) {
            val document = Document(plan.read(pack))
            val obj = document.root.getValue("pack").jsonObject
            require(obj["pack_format"] == JsonPrimitive(7) && "supported_formats" !in obj) {
                "Expected resource pack format 7"
            }
            document.set(listOf("pack", "pack_format"), JsonPrimitive(8))
            plan.replace(pack, document.render())
        }
    }

    /** Decode with the engine JSON library. Retain original scalar spans and reject duplicate
     * keys (including escaped keys) before the last value can conceal a conflicting declaration. */
    private class Document(private val text: String) {
        val root: JsonObject = Json.parseToJsonElement(text).jsonObject
        private val tokens = Regex(""""(?:\\.|[^"\\])*"|[{}\[\],:]|[^\s{}\[\],:"]+""")
            .findAll(text).iterator()
        private val spans = mutableMapOf<List<String>, IntRange>()
        private val replacements = sortedMapOf<Int, Pair<Int, String>>()
        private var next = tokens.next()

        init {
            visit(emptyList(), 0)
            require(!tokens.hasNext())
        }

        private fun take(): MatchResult {
            val previous = next
            if (tokens.hasNext()) next = tokens.next()
            return previous
        }

        private fun visit(path: List<String>, depth: Int) {
            require(depth < 128) { "Excessive JSON nesting" }
            val token = take()
            when (token.value) {
                "{" -> {
                    val keys = mutableSetOf<String>()
                    while (next.value != "}") {
                        val key = Json.parseToJsonElement(take().value).jsonPrimitive.content
                        require(keys.add(key)) { "Duplicate JSON key: $key" }
                        require(take().value == ":")
                        visit(path + key, depth + 1)
                        if (next.value != ",") break
                        take()
                    }
                    require(take().value == "}")
                }
                "[" -> {
                    var index = 0
                    while (next.value != "]") {
                        visit(path + (index++).toString(), depth + 1)
                        if (next.value != ",") break
                        take()
                    }
                    require(take().value == "]")
                }
                else -> spans[path] = token.range
            }
        }

        fun set(path: List<String>, value: JsonPrimitive) {
            val span = spans.getValue(path)
            replacements[span.first] = (span.last + 1) to value.toString()
        }

        fun render(): String {
            val result = StringBuilder(text)
            for ((start, replacement) in replacements.entries.reversed()) {
                result.replace(start, replacement.first, replacement.second)
            }
            return result.toString()
        }
    }
}
