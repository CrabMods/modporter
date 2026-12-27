package com.modporter.rules.fabric1165to1171

import kotlinx.serialization.json.Json

internal class Fabric1165Resources(private val plan: Fabric1165Plan) {
    fun plan() {
        val mod = "src/main/resources/fabric.mod.json"
        val pack = "src/main/resources/pack.mcmeta"
        for (file in plan.files) {
            val name = file.substringAfterLast('/')
            require((name != "fabric.mod.json" || file == mod) && (name != "pack.mcmeta" || file == pack) &&
                !name.endsWith(".accesswidener") && !(name.endsWith(".json") && name.contains("mixin", true))) {
                "Unreviewed nested metadata, Mixin or access widener: $file"
            }
        }
        val metadata = Document(plan.read(mod))
        val root = metadata.root.members
        require(root["schemaVersion"]?.raw == "1" && root.getValue("id").string().isNotBlank() &&
            root.getValue("version").string().isNotBlank()) { "Expected Fabric schema 1 metadata" }
        require(root.keys.intersect(setOf("mixins", "accessWidener", "jars", "languageAdapters",
            "breaks", "conflicts", "recommends", "suggests")).isEmpty()) { "Unreviewed integration metadata" }
        val dependencies = root.getValue("depends")
        val depends = dependencies.members
        require(depends.keys.all { it in setOf("minecraft", "fabricloader", "java", "fabric", "fabric-api") }) {
            "Unverified integration dependency"
        }
        val minecraft = depends.getValue("minecraft")
        val target = when (val v = minecraft.string()) {
            "1.16.5", "=1.16.5" -> "1.17.1"
            "1.16.x", "1.16.*", "~1.16", "~1.16.5" -> ">=1.17.1 <1.18"
            else -> {
                require(v.matches(Regex(""">=1\.16(?:\.[0-5])? <1\.17(?:\.0)?"""))) {
                    "Unsupported Minecraft predicate $v"
                }
                ">=1.17.1 <1.18"
            }
        }
        metadata.replace(minecraft, "\"$target\"")
        val java = depends["java"]
        if (java == null) metadata.insert(dependencies, "\"java\": \">=16\"")
        else {
            require(java.string() in setOf("8", "=8", ">=8", ">=1.8")) { "Unsupported Java predicate" }
            metadata.replace(java, if (java.string().startsWith(">")) "\">=16\"" else "\"16\"")
        }
        depends["fabricloader"]?.let { loader ->
            val predicate = loader.string()
            val source = plan.sdk.old.loader
            require(predicate in setOf("*", source, "=$source", ">=$source")) { "Unverified Loader predicate" }
            val prefix = if (predicate == "*" || predicate.startsWith(">=")) ">=" else ""
            metadata.replace(loader, "\"" + prefix + plan.sdk.new.loader + "\"")
        }
        val apis = depends.keys.intersect(setOf("fabric", "fabric-api"))
        require(apis.size <= 1)
        for (key in apis) {
            require(plan.read("gradle.properties").lineSequence().any {
                it.matches(Regex("""\s*fabric_version\s*=.*"""))
            } && depends.getValue(key).string() == "*" && plan.sdk.old.apiId == key && plan.sdk.new.apiId == key) {
                "Fabric API dependency requires a locked build coordinate and a shared wildcard"
            }
        }
        plan.edit(mod, metadata.output(), "Retarget Fabric Minecraft and Java requirements")
        if (pack in plan.files) {
            val document = Document(plan.read(pack))
            val fields = document.root.members.getValue("pack").members
            val format = fields.getValue("pack_format")
            require(format.raw == "6" && "supported_formats" !in fields && "overlays" !in document.root.members) {
                "Expected one unambiguous numeric pack_format 6"
            }
            document.replace(format, "7")
            plan.edit(pack, document.output(), "Upgrade pack.pack_format from 6 to 7")
        }
    }

    /** Retain original byte ranges, reject duplicate decoded keys, and touch only proven JSON values. */
    private class Document(private val text: String) {
        class Value(val start: Int, val raw: String, val members: Map<String, Value>) {
            fun string(): String {
                require(raw.startsWith('"')) { "Expected JSON string" }
                return Json.decodeFromString<String>(raw)
            }
        }

        private val edits = sortedMapOf<Int, Pair<Int, String>>()
        private var pos = 0
        private val string = Regex(""""(?:[^"\\\x00-\x1f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*"""")
        private val atom = Regex("""true|false|null|-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[Ee][+-]?\d+)?""")
        val root = value(0)

        init {
            whitespace()
            require(pos == text.length && root.raw.startsWith('{')) { "Expected one JSON object" }
        }

        private fun whitespace() {
            while (pos < text.length && text[pos] in " \t\r\n") pos++
        }

        private fun take(c: Char): Boolean {
            whitespace()
            if (text.getOrNull(pos) != c) return false
            pos++
            return true
        }

        private fun token(pattern: Regex): String {
            val match = requireNotNull(pattern.matchAt(text, pos)) { "Invalid JSON token at $pos" }
            pos += match.value.length
            return match.value
        }

        private fun value(depth: Int): Value {
            require(depth < 100) { "Excessive JSON nesting" }
            whitespace()
            val start = pos
            val fields = linkedMapOf<String, Value>()
            when {
                take('{') -> if (!take('}')) {
                    do {
                        whitespace()
                        val key = Json.decodeFromString<String>(token(string))
                        require(key !in fields && take(':')) { "Duplicate or malformed JSON key $key" }
                        fields[key] = value(depth + 1)
                    } while (take(','))
                    require(take('}'))
                }
                take('[') -> if (!take(']')) {
                    do { value(depth + 1) } while (take(','))
                    require(take(']'))
                }
                text.getOrNull(pos) == '"' -> token(string)
                else -> token(atom)
            }
            return Value(start, text.substring(start, pos), fields)
        }

        fun replace(value: Value, after: String) {
            require(edits.put(value.start, value.raw.length to after) == null)
        }

        fun insert(parent: Value, field: String) {
            require(parent.members.isNotEmpty())
            require(edits.put(parent.start + 1, 0 to "$field, ") == null)
        }

        fun output(): String {
            val output = StringBuilder(text)
            for ((start, edit) in edits.entries.reversed()) output.replace(start, start + edit.first, edit.second)
            return output.toString()
        }
    }
}
