package com.modporter.rules.fabric1182toforge1182

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.modporter.platforms.PlatformProfile
import kotlinx.serialization.json.JsonPrimitive
import java.io.StringReader

internal data class FabricMetadata(val id: String, val main: String, val client: String?) {
    companion object {
        private const val RES = "src/main/resources/"
        private val className = Regex("""[a-zA-Z_]\w*(?:\.[a-zA-Z_]\w*)+""")

        // Parsing directly from the token stream prevents a duplicate field from
        // hiding an unsupported declaration, including inside depends or entrypoints.
        private fun JsonReader.fields(visit: (String) -> Unit) {
            require(peek() == JsonToken.BEGIN_OBJECT) { "Expected JSON object" }
            beginObject()
            val keys = mutableSetOf<String>()
            while (hasNext()) {
                val key = nextName()
                require(keys.add(key)) { "Duplicate JSON key" }
                visit(key)
            }
            endObject()
        }

        private fun JsonReader.string(allowVersion: Boolean = false): String {
            require(peek() == JsonToken.STRING) { "Expected metadata string" }
            val text = nextString()
            require(text.isNotBlank() && text.none { it == '\u007f' || it in '\uD800'..'\uDFFF' } &&
                ('$' !in text || (allowVersion && text == "\${version}"))) {
                "Blank, templated or unsupported metadata text"
            }
            return text
        }

        private fun JsonReader.strings(): List<String> {
            require(peek() == JsonToken.BEGIN_ARRAY) { "Expected metadata array" }
            beginArray()
            val values = mutableListOf<String>()
            while (hasNext()) values += string()
            endArray()
            require(values.isNotEmpty()) { "Empty metadata array" }
            return values
        }

        // No condition mapping has been verified for Forge 40. Check decoded
        // keys at every depth, including nested recipes and escaped names.
        fun inspectData(text: String) {
            JsonReader(StringReader(text)).use { reader ->
                fun value(depth: Int, key: String? = null) {
                    require(depth <= 128) { "Data JSON is too deeply nested to verify" }
                    when (reader.peek()) {
                        JsonToken.BEGIN_OBJECT -> reader.fields { field ->
                            require(field.substringAfterLast(':') !in setOf("load_conditions", "conditions")) {
                                "Unverified resource conditions in data JSON"
                            }
                            value(depth + 1, field)
                        }
                        JsonToken.BEGIN_ARRAY -> {
                            reader.beginArray()
                            while (reader.hasNext()) value(depth + 1)
                            reader.endArray()
                        }
                        JsonToken.STRING -> {
                            val literal = reader.nextString()
                            require(key != "type" || literal != "forge:conditional") {
                                "Unsupported conditional recipe"
                            }
                        }
                        JsonToken.NUMBER, JsonToken.BOOLEAN, JsonToken.NULL -> reader.skipValue()
                        else -> throw IllegalArgumentException("Invalid data JSON")
                    }
                }
                value(0)
                require(reader.peek() == JsonToken.END_DOCUMENT) { "Trailing data JSON" }
            }
        }

        fun plan(plan: ProjectPlan, build: LoomBuild, target: PlatformProfile): FabricMetadata {
            val text = plan.read(RES + "fabric.mod.json", "metadata")
            val fields = mutableMapOf<String, String>()
            val entries = mutableMapOf<String, String>()
            val depends = mutableMapOf<String, String>()
            var schema = false
            JsonReader(StringReader(text)).use { reader ->
                reader.fields { key ->
                    when (key) {
                        "schemaVersion" -> {
                            require(reader.peek() == JsonToken.NUMBER && reader.nextString() == "1") { "Expected Fabric schema 1" }
                            schema = true
                        }
                        "entrypoints" -> reader.fields { side ->
                            require(side in setOf("main", "client")) { "Unsupported entrypoint kind" }
                            val entry = reader.strings().singleOrNull()
                            require(entry != null && className.matches(entry)) { "Expected one class for $side" }
                            entries[side] = entry
                        }
                        "depends" -> reader.fields { depends[it] = reader.string() }
                        "authors" -> fields[key] = reader.strings().joinToString(", ")
                        "environment" -> require(reader.string() == "*") { "Expected a common mod" }
                        "id", "name", "description", "license", "version" ->
                            fields[key] = reader.string(allowVersion = key == "version")
                        else -> throw IllegalArgumentException("Unsupported Fabric metadata key")
                    }
                }
                require(reader.peek() == JsonToken.END_DOCUMENT) { "Trailing metadata" }
            }
            require(schema) { "Missing schemaVersion" }
            val main = requireNotNull(entries["main"]) { "Missing main class" }
            require(!main.equals(entries["client"], ignoreCase = true)) { "Shared client and common class" }
            val id = requireNotNull(fields["id"]) { "Missing id" }
            val props = build.properties
            require(id !in setOf("minecraft", "forge", "fabric", "fabricloader", "java")) {
                "Reserved platform id cannot identify a Forge mod"
            }
            require(id.matches(Regex("[a-z][a-z0-9_]{1,63}")) && ("mod_id" !in props || props["mod_id"] == id)) {
                "Invalid Forge id or inconsistent identity"
            }
            val version = props.getValue("mod_version")
            require(fields["version"] == version || (build.expandVersion && fields["version"] == "\${version}")) {
                "Unverified version or missing resource expansion"
            }
            val allowed = setOf("minecraft", "java", "fabricloader", "fabric-api")
            require(depends.keys.all { it in allowed } && depends["minecraft"] == "1.18.2" &&
                ("java" !in depends || depends["java"] == ">=17") &&
                depends["fabricloader"] in setOf(">=0.14.21", ">=${props.getValue("loader_version")}", props.getValue("loader_version")) &&
                ("fabric-api" in depends) == build.api &&
                (!build.api || depends["fabric-api"] in setOf("*", props.getValue("fabric_version")))) {
                "Unproven loader, game, Java, Fabric API module or external dependency"
            }
            val name = requireNotNull(fields["name"]) { "Missing display name" }
            val license = requireNotNull(fields["license"]) { "Missing license" }
            fun quote(value: String) = JsonPrimitive(value).toString()
            val toml = buildString {
                appendLine("modLoader=\"javafml\"")
                appendLine("loaderVersion=${quote(requireNotNull(target.loaderRange))}")
                appendLine("license=${quote(license)}")
                appendLine("[[mods]]")
                appendLine("modId=${quote(id)}")
                appendLine("version=${quote(version)}")
                appendLine("displayName=${quote(name)}")
                for (field in listOf("authors", "description")) fields[field]?.let { appendLine("$field=${quote(it)}") }
                for ((dependency, range) in listOf("minecraft" to "[1.18.2]", "forge" to "[${target.loaderVersion},41)")) {
                    appendLine("[[dependencies.$id]]")
                    appendLine("modId=${quote(dependency)}")
                    appendLine("mandatory=true")
                    appendLine("versionRange=${quote(range)}")
                    appendLine("ordering=\"NONE\"")
                    appendLine("side=\"BOTH\"")
                }
            }
            val resources = requireNotNull(target.resourcePackFormat)
            val data = requireNotNull(target.dataPackFormat)
            val pack = """{"pack":{"pack_format":$resources,"forge:resource_pack_format":$resources,"forge:data_pack_format":$data,"description":${quote(name)}}}"""
            plan.replace(RES + "META-INF/mods.toml", toml, "metadata", "Fabric schema 1", "javafml $id $version")
            plan.replace(RES + "pack.mcmeta", pack + "\n", "pack", "No existing pack", pack)
            plan.replace(RES + "fabric.mod.json", null, "metadata", "fabric.mod.json", "Retired Fabric descriptor")
            return FabricMetadata(id, main, entries["client"])
        }
    }
}
