package com.modporter.rules.fabric1182to1171

import com.modporter.registry.SdkPair
import java.nio.file.Path
import java.util.jar.JarFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal data class Member(val owner: String, val name: String, val descriptor: String)
internal data class FabricApi(val id: String, val version: String)
internal data class Endpoint(
    val classpath: List<Path>,
    val yarn: String,
    val loader: String,
    val api: FabricApi?,
    val mappings: YarnNames
)

internal data class YarnSdk(val source: Endpoint, val target: Endpoint) {
    companion object {
        fun open(pair: SdkPair) = YarnSdk(
            endpoint(pair.source, pair.sourceClasspath, "1.18.2", "0.16.10"),
            endpoint(pair.target, pair.targetClasspath, "1.17.1", "0.16.14")
        )

        private val versionedEntry = Regex("""^META-INF/versions/[0-9]+/""")

        private fun checkMinecraftOwners(jar: JarFile, game: Boolean) {
            val seen = hashSetOf<String>()
            for (entry in jar.entries().asSequence()) {
                if (!entry.name.endsWith(".class")) continue
                val owner = entry.name.replaceFirst(versionedEntry, "")
                if (owner.startsWith("net/minecraft/")) {
                    require(game && owner == entry.name && seen.add(owner)) { "Conflicting SDK owner $owner" }
                }
            }
        }

        private fun endpoint(game: Path, libraries: List<Path>, version: String, expectedLoader: String): Endpoint {
            JarFile(game.toFile()).use { jar ->
                require(jar.manifest?.mainAttributes?.getValue("Class-Path") == null) { "Unlocked SDK class path" }
                checkMinecraftOwners(jar, game = true)
                val info = requireNotNull(jar.getJarEntry("version.json")) { "Missing SDK version.json" }
                val json = jar.getInputStream(info).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
                require(json["id"]?.jsonPrimitive?.content == version &&
                    jar.getEntry("net/minecraft/util/math/MathHelper.class") != null) {
                    "Expected named Minecraft $version SDK"
                }
            }
            val yarnName = Regex("""yarn-(${Regex.escape(version)}\+build\.[0-9]+)-v2\.jar""")
            val mappingsJar = libraries.singleOrNull { yarnName.matches(it.fileName.toString()) }
                ?: error("Expected one locked yarn-$version+build.N-v2.jar")
            val yarn = yarnName.matchEntire(mappingsJar.fileName.toString())!!.groupValues[1]
            val mappings = JarFile(mappingsJar.toFile()).use { jar ->
                val entry = requireNotNull(jar.getJarEntry("mappings/mappings.tiny")) { "Missing Yarn v2 mapping" }
                jar.getInputStream(entry).bufferedReader().use { YarnNames.parse(it.readLines()) }
            }
            val mods = mutableMapOf<String, String>()
            val classpath = listOf(game) + (libraries - listOf(mappingsJar))
            for (file in classpath.drop(1)) {
                JarFile(file.toFile()).use { jar ->
                    require(jar.manifest?.mainAttributes?.getValue("Class-Path") == null) { "Unlocked class path in $file" }
                    checkMinecraftOwners(jar, game = false)
                    require(jar.getEntry("mappings/mappings.tiny") == null) { "Competing mappings in $file" }
                    val entry = jar.getEntry("fabric.mod.json") ?: return@use
                    val mod = jar.getInputStream(entry).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
                    val id = mod.getValue("id").jsonPrimitive.content
                    require(mods.put(id, mod.getValue("version").jsonPrimitive.content) == null) { "Duplicate SDK mod $id" }
                }
            }
            val loader = requireNotNull(mods["fabricloader"]) { "Missing locked Fabric Loader" }
            require(loader == expectedLoader) { "Unsupported Fabric Loader $loader" }
            val api = mods.filterKeys { it == "fabric" || it == "fabric-api" }
            require(api.size <= 1) { "Ambiguous Fabric API" }
            val aggregate = api.entries.singleOrNull()?.let { (id, value) ->
                val suffix = value.substringAfter('+')
                require(value.matches(Regex("""[0-9]+\.[0-9]+(?:\.[0-9]+)?\+[0-9]+\.[0-9]+(?:\.[0-9]+)?""")) &&
                    (suffix == version || (version == "1.17.1" && suffix == "1.17"))) {
                    "Fabric API version is not bound to Minecraft $version"
                }
                FabricApi(id, value)
            }
            return Endpoint(classpath, yarn, loader, aggregate, mappings)
        }
    }
}

/** Tiny v2, intermediary -> named. Only exact, injective owner/name/descriptor triples qualify. */
internal class YarnNames private constructor(
    private val toIntermediary: Map<Member, Member>,
    private val toNamed: Map<Member, Member>
) {
    fun project(source: Member, target: YarnNames): Member {
        val key = toIntermediary[source] ?: error("No source Yarn proof for $source")
        val named = target.toNamed[key] ?: error("No target Yarn proof for $key")
        require(named.owner == source.owner && named.descriptor == source.descriptor) {
            "Changed owner or signature for $source"
        }
        return named
    }

    companion object {
        // Deliberately small: names may vary between builds. No guessed spelling or overload matching.
        val owners = setOf(
            "net.minecraft.util.math.MathHelper", "net.minecraft.util.math.Vec3d",
            "net.minecraft.util.math.Vec3i", "net.minecraft.util.math.BlockPos",
            "net.minecraft.util.Identifier", "net.minecraft.item.ItemStack", "net.minecraft.nbt.NbtCompound"
        )

        fun parse(rows: List<String>): YarnNames {
            require(rows.firstOrNull() == "tiny\t2\t0\tintermediary\tnamed") { "Unsupported Yarn namespaces" }
            val classes = mutableMapOf<String, String>()
            val inverse = mutableSetOf<String>()
            for (row in rows) {
                if (!row.startsWith("c\t")) continue
                val parts = row.split('\t')
                require(parts.size == 3 && classes.put(parts[1], parts[2]) == null && inverse.add(parts[2])) {
                    "Conflicting Yarn class mapping"
                }
            }
            val forward = mutableMapOf<Member, Member>()
            val reverse = mutableMapOf<Member, Member>()
            val objectType = Regex("L([^;]+);")
            var owner = ""
            for (row in rows) {
                if (row.startsWith("c\t")) owner = row.split('\t')[1]
                if (!row.startsWith("\tm\t")) continue
                val namedOwner = classes.getValue(owner).replace('/', '.')
                if (namedOwner !in owners) continue
                val fields = row.split('\t')
                require(fields.size == 5) { "Invalid Tiny method" }
                if (!fields[3].startsWith("method_")) continue
                require(fields[3].removePrefix("method_").toIntOrNull() != null &&
                    javax.lang.model.SourceVersion.isIdentifier(fields[4])) { "Invalid Yarn method name" }
                val desc = objectType.replace(fields[2]) {
                    val type = it.groupValues[1]
                    if (type.startsWith("net/minecraft/")) "L${classes.getValue(type)};" else it.value
                }
                val named = Member(namedOwner, fields[4], desc)
                val intermediary = Member(owner, fields[3], fields[2])
                require(forward.put(named, intermediary) == null && reverse.put(intermediary, named) == null) {
                    "Conflicting Yarn method $named"
                }
            }
            require(forward.isNotEmpty()) { "No reviewed Yarn members in SDK" }
            return YarnNames(forward, reverse)
        }
    }
}
