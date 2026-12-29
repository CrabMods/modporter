package com.modporter.rules.fabric1171to1182

import com.modporter.registry.SdkPair
import java.nio.file.Path
import java.util.jar.JarFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal data class Fabric1171Sdk(
    val source: YarnNames.Side,
    val target: YarnNames.Side,
    val sourceYarn: String,
    val targetYarn: String,
    val sourceLoader: String,
    val targetLoader: String,
    val sourceApi: String?,
    val targetApi: String?,
    val targetApiIds: Set<String>,
) {
    companion object {
        fun load(pair: SdkPair): Fabric1171Sdk {
            val old = endpoint(pair.source, pair.sourceClasspath, "1.17.1")
            val new = endpoint(pair.target, pair.targetClasspath, "1.18.2")
            require(new.loader == "0.16.10") { "Target loader disagrees with the Fabric profile" }
            return Fabric1171Sdk(old.side, new.side, old.yarn, new.yarn, old.loader, new.loader, old.api, new.api, new.apiIds)
        }

        private data class Endpoint(val side: YarnNames.Side, val yarn: String, val loader: String, val api: String?,
                                    val apiIds: Set<String>)

        private const val VERSIONS = "META-INF/versions/"
        private val releaseNumber = Regex("[1-9][0-9]*")

        // javac opens a ZIP filesystem. Reject aliases before comparing raw JarFile
        // names, and never permit a release overlay to supply a Minecraft class.
        private fun checkClasses(jar: JarFile, primary: Boolean, seen: MutableSet<String>) {
            for (entry in jar.entries().asSequence()) {
                val name = entry.name
                if (!name.trimEnd('/').endsWith(".class")) continue
                require('\\' !in name && ':' !in name && '\u0000' !in name &&
                    name.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
                    "Noncanonical SDK class entry"
                }
                val versioned = name.startsWith(VERSIONS)
                val effective = if (versioned) {
                    val rest = name.removePrefix(VERSIONS)
                    require('/' in rest && releaseNumber.matches(rest.substringBefore('/')) &&
                        !rest.substringAfter('/').startsWith(VERSIONS)) { "Noncanonical SDK class entry" }
                    rest.substringAfter('/')
                } else name
                if (effective.startsWith("net/minecraft/")) {
                    require(primary && !versioned && seen.add(effective)) { "Conflicting SDK owner $name" }
                }
            }
        }

        private fun endpoint(game: Path, libraries: List<Path>, version: String): Endpoint {
            val seen = hashSetOf<String>()
            var yarn: String? = null
            var names: YarnNames? = null
            var loader: String? = null
            var api: String? = null
            val apiIds = mutableSetOf<String>()
            for (path in listOf(game) + libraries) JarFile(path.toFile()).use { jar ->
                require(jar.manifest?.mainAttributes?.getValue("Class-Path") == null) {
                    "Unlocked SDK manifest class path"
                }
                checkClasses(jar, path == game, seen)
                fun json(file: String) = jar.getInputStream(requireNotNull(jar.getJarEntry(file)) {
                    "Missing $file in $path"
                }).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
                if (path == game) {
                    require(json("version.json")["id"]?.jsonPrimitive?.content == version &&
                        jar.getJarEntry("net/minecraft/world/World.class") != null) {
                        "Expected a named $version Minecraft development jar"
                    }
                }
                val mapping = jar.getJarEntry("mappings/mappings.tiny")
                if (mapping != null && path.fileName.toString().startsWith("yarn-")) {
                    val match = Regex("""yarn-(${Regex.escape(version)}\+build\.\d+)-v2\.jar""")
                        .matchEntire(path.fileName.toString())
                    require(match != null && names == null) { "Missing or conflicting $version Yarn coordinates" }
                    yarn = match.groupValues[1]
                    names = jar.getInputStream(mapping).bufferedReader().use { YarnNames(it) }
                }
                if (jar.getJarEntry("fabric.mod.json") != null) {
                    val meta = json("fabric.mod.json")
                    val value = meta.getValue("version").jsonPrimitive.content
                    when (val id = meta.getValue("id").jsonPrimitive.content) {
                        "fabricloader" -> {
                            require(loader == null && value.matches(Regex("""\d+\.\d+\.\d+"""))) { "Ambiguous loader" }
                            loader = value
                        }
                        "fabric", "fabric-api" -> {
                            val gameVersion = value.substringAfter('+')
                            require(api == null && value.matches(Regex("""\d+\.\d+\.\d+\+\d+\.\d+(?:\.\d+)?""")) &&
                                (gameVersion == version || (version == "1.17.1" && gameVersion == "1.17"))) {
                                "Ambiguous or mismatched Fabric API for $version"
                            }
                            api = value
                            apiIds.add(id)
                            meta["provides"]?.jsonArray?.forEach { apiIds.add(it.jsonPrimitive.content) }
                        }
                    }
                }
            }
            val bindings = requireNotNull(names) { "Missing Yarn mappings for $version" }
            bindings.id("net/minecraft/world/World")
            return Endpoint(YarnNames.Side(listOf(game) + libraries, bindings), requireNotNull(yarn),
                requireNotNull(loader) { "Missing Fabric Loader for $version" }, api, apiIds)
        }
    }
}
