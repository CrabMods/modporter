package com.modporter.rules.fabric1165to1171

import com.modporter.registry.SdkPair
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The lock reader verifies artifact digests. This layer binds each artifact to its role. */
internal class Fabric1165Sdk(
    val source: List<Path>,
    val target: List<Path>,
    val old: Versions,
    val new: Versions,
    val types: Map<String, String>,
    val methods: Map<String, String>,
) {
    data class Versions(val yarn: String, val loader: String, val api: String?, val apiId: String?)

    companion object {
        private const val STACK = "net.minecraft.item.ItemStack"
        // The reviewed Loader implementation delegates both File getters to the Path getter
        // followed by Path.toFile(). Do not generalize that contract to other implementations.
        private const val LOADER = "9ed7b7f4197153ad97d71b4b9cd9148989e8f0c600934b035ce45f3ef003efc0"

        fun load(pair: SdkPair): Fabric1165Sdk {
            val source = listOf(pair.source) + pair.sourceClasspath
            val target = listOf(pair.target) + pair.targetClasspath
            val a = Endpoint(source, "1.16.5")
            val b = Endpoint(target, "1.17.1")
            require(b.versions.loader == "0.16.14" && b.reviewedLoader) { "Unverified target Fabric Loader" }
            val types = linkedMapOf<String, String>()
            val table = requireNotNull(javaClass.getResourceAsStream("/routes/fabric1165to1171/yarn-nbt.tsv"))
            table.bufferedReader().useLines { rows ->
                for (row in rows) {
                    val names = row.split('\t')
                    require(names.size == 2 && names[0] !in types && names[1] !in types.values)
                    val (from, to) = names
                    require(a.identity(from) == b.identity(to)) { "Yarn identity mismatch for $from" }
                    types[from] = to
                }
            }
            require(types.isNotEmpty() && a.identity(STACK) == b.identity(STACK))
            val methods = linkedMapOf<String, String>()
            for (name in listOf("getTag", "setTag", "hasTag", "getOrCreateTag", "getSubTag",
                "getOrCreateSubTag", "removeSubTag")) {
                val renamed = name.replace("Tag", "Nbt")
                val left = a.stackMethods[name]?.singleOrNull() ?: continue
                if (left == b.stackMethods[renamed]?.singleOrNull()) methods[name] = renamed
            }
            if (a.reviewedLoader) {
                methods["getGameDirectory"] = "getGameDir"
                methods["getConfigDirectory"] = "getConfigDir"
            }
            return Fabric1165Sdk(source, target, a.versions, b.versions, types, methods)
        }
    }

    private class Endpoint(paths: List<Path>, game: String) {
        private val classes = hashMapOf<String, String>()
        private val seen = hashSetOf<String>()
        val stackMethods = hashMapOf<String, MutableList<String>>()
        val versions: Versions
        val reviewedLoader: Boolean

        fun identity(name: String): String {
            require(name.replace('.', '/') + ".class" in seen) { "Missing named SDK class $name" }
            return classes.getValue(name)
        }

        init {
            val mods = mutableMapOf<String, Pair<Path, String>>()
            val yarn = paths.single { it.fileName.toString().matches(
                Regex("yarn-" + Regex.escape(game) + """\+build\.\d+-v2\.jar""")) }
            for (path in paths) JarFile(path.toFile()).use { jar ->
                require(jar.manifest?.mainAttributes?.getValue("Class-Path") == null) { "Unbound manifest classpath" }
                fun metadata(name: String) = jar.getInputStream(requireNotNull(jar.getJarEntry(name)) {
                    "Missing $name in ${path.fileName}"
                }).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
                if (path == paths.first()) {
                    require(metadata("version.json").getValue("id").jsonPrimitive.content == game &&
                        jar.getJarEntry("net/minecraft/item/ItemStack.class") != null) { "Expected named Minecraft $game" }
                }
                if (jar.getJarEntry("fabric.mod.json") != null) {
                    val mod = metadata("fabric.mod.json")
                    val id = mod.getValue("id").jsonPrimitive.content
                    val version = mod.getValue("version").jsonPrimitive.content
                    require(mods.put(id, path to version) == null) { "Duplicate SDK module $id" }
                }
                for (entry in jar.entries()) {
                    val name = entry.name
                    if (!name.endsWith(".class")) continue
                    if (name.startsWith("net/fabricmc/") || name.startsWith("net/minecraft/")) {
                        require(seen.add(name)) { "Duplicate SDK class $name" }
                        require(!name.startsWith("net/minecraft/") || path == paths.first()) { "Split Minecraft SDK" }
                    }
                }
                if (path == yarn) {
                    val tiny = requireNotNull(jar.getJarEntry("mappings/mappings.tiny"))
                    jar.getInputStream(tiny).bufferedReader().useLines { parseTiny(it) }
                } else require(jar.getJarEntry("mappings/mappings.tiny") == null) { "Competing Yarn tables" }
            }
            val (loader, version) = mods.getValue("fabricloader")
            require(version.matches(Regex("""\d+\.\d+\.\d+""")))
            val hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(loader))
            reviewedLoader = HexFormat.of().formatHex(hash) == LOADER
            val api = mods.keys.intersect(setOf("fabric", "fabric-api"))
            require(api.size <= 1) { "Ambiguous Fabric API coordinates" }
            val apiId = api.singleOrNull()
            val apiVersion = apiId?.let { mods.getValue(it).second }
            require(apiVersion == null || (apiVersion.substringBefore('+').matches(Regex("""\d+\.\d+\.\d+""")) &&
                apiVersion.substringAfter('+', "") in setOf(game, game.substringBeforeLast('.')))) {
                "Expected Fabric API for $game"
            }
            versions = Versions(yarn.fileName.toString().removePrefix("yarn-").removeSuffix("-v2.jar"),
                version, apiVersion, apiId)
        }

        private fun parseTiny(lines: Sequence<String>) {
            val rows = lines.iterator()
            require(rows.next() == "tiny\t2\t0\tintermediary\tnamed") { "Expected two-namespace Yarn v2" }
            val seen = hashSetOf<String>()
            var stack = false
            for (line in rows) {
                if (line.startsWith("c\t")) {
                    val parts = line.split('\t')
                    require(parts.size == 3 && seen.add(parts[1]) && parts[1].isNotEmpty())
                    val named = parts[2].replace('/', '.')
                    require(named.isNotEmpty() && classes.put(named, parts[1]) == null) { "Ambiguous Yarn class $named" }
                    stack = named == STACK
                } else if (stack && line.startsWith("\tm\t")) {
                    val p = line.split('\t')
                    require(p.size == 5 && p.drop(2).none { it.isEmpty() })
                    // Intermediary name AND descriptor must survive this hop.
                    stackMethods.getOrPut(p[4]) { mutableListOf() }.add(p[3] + p[2])
                }
            }
        }
    }
}
