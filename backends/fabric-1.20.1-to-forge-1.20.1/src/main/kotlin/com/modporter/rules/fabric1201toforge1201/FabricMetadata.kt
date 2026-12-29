package com.modporter.rules.fabric1201toforge1201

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
            require(peek() == JsonToken.BEGIN_OBJECT) { "Expected object at $path" }
            beginObject()
            val keys = mutableSetOf<String>()
            while (hasNext()) {
                val key = nextName()
                require(keys.add(key)) { "Duplicate key at $path" }
                visit(key)
            }
            endObject()
        }

        private fun JsonReader.string(allowVersion: Boolean = false): String {
            require(peek() == JsonToken.STRING) { "Expected string at $path" }
            val text = nextString()
            require(text.isNotBlank() && text.none { it == '\u007f' || it in '\uD800'..'\uDFFF' } &&
                ('$' !in text || (allowVersion && text == "\${version}"))) {
                "Blank, templated or unsupported text at $path"
            }
            return text
        }

        private fun JsonReader.strings(): List<String> {
            require(peek() == JsonToken.BEGIN_ARRAY) { "Expected array at $path" }
            beginArray()
            val values = mutableListOf<String>()
            while (hasNext()) values += string()
            endArray()
            require(values.isNotEmpty()) { "Empty array at $path" }
            return values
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
                            require(side in setOf("main", "client")) { "Unsupported entrypoint $side" }
                            val entry = reader.strings().singleOrNull()
                            require(entry != null && className.matches(entry)) { "Expected one class for $side" }
                            entries[side] = entry
                        }
                        "mixins" -> fields[key] = reader.strings().singleOrNull()
                            ?: throw IllegalArgumentException("Expected one common Mixin configuration")
                        "depends" -> reader.fields { depends[it] = reader.string() }
                        "authors" -> fields[key] = reader.strings().joinToString(", ")
                        "environment" -> require(reader.string() == "*") { "Expected a common mod" }
                        "id", "name", "description", "license", "version" ->
                            fields[key] = reader.string(allowVersion = key == "version")
                        else -> throw IllegalArgumentException("Unsupported Fabric metadata key $key")
                    }
                }
                require(reader.peek() == JsonToken.END_DOCUMENT) { "Trailing metadata" }
            }
            require(fields["mixins"] == plan.mixin && (plan.mixin == null || build.yarn)) {
                "Missing or unowned Mixin configuration"
            }
            require(schema) { "Missing schemaVersion" }
            val main = requireNotNull(entries["main"]) { "Missing main class" }
            require(main != entries["client"]) { "Shared client and common class" }
            val id = requireNotNull(fields["id"]) { "Missing id" }
            val props = build.properties
            require(id !in setOf("forge", "minecraft", "fabric", "fabricloader", "java", "fml", "javafml", "lowcodefml", "mclanguage") &&
                id.matches(Regex("[a-z][a-z0-9_]{1,63}")) && ("mod_id" !in props || props["mod_id"] == id)) {
                "Invalid Forge id or inconsistent identity"
            }
            val version = props.getValue("mod_version")
            require(fields["version"] == version || (build.expandVersion && fields["version"] == "\${version}")) {
                "Unverified version or missing resource expansion"
            }
            val allowed = setOf("minecraft", "java", "fabricloader", "fabric-api")
            require(depends.keys.all { it in allowed } && depends["minecraft"] == "1.20.1" &&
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
                for ((dependency, range) in listOf("minecraft" to "[1.20.1]", "forge" to "[${target.loaderVersion},48)")) {
                    appendLine("[[dependencies.$id]]")
                    appendLine("modId=${quote(dependency)}")
                    appendLine("mandatory=true")
                    appendLine("versionRange=${quote(range)}")
                    appendLine("ordering=\"NONE\"")
                    appendLine("side=\"BOTH\"")
                }
            }
            val pack = """{"pack":{"pack_format":${requireNotNull(target.resourcePackFormat)},"description":${quote(name)}}}"""
            plan.replace(RES + "META-INF/mods.toml", toml, "metadata", "Fabric schema 1", "javafml $id $version")
            plan.replace(RES + "pack.mcmeta", pack + "\n", "pack", "No existing pack", pack)
            plan.replace(RES + "fabric.mod.json", null, "metadata", "fabric.mod.json", "Retired Fabric descriptor")
            return FabricMetadata(id, main, entries["client"])
        }
    }
}
