package com.modporter.rules.fabric1171to1165

import com.google.gson.JsonParser
import com.modporter.registry.SdkPair
import java.nio.file.Path
import java.util.jar.JarFile

/** Only paired Tiny identities can activate a reviewed name change. */
internal data class YarnBindings(
    val source: Endpoint,
    val target: Endpoint,
    val types: Map<String, String>,
    val methods: Map<String, String>
) {
    data class Endpoint(val yarn: String, val loader: String, val api: String?)

    private data class Tiny(
        val endpoint: Endpoint,
        val classes: Map<String, String>,
        val stackMethods: Map<Pair<String, String>, String>
    )

    companion object {
        private const val TARGET_LOADER = "0.16.14"
        private const val STACK = "net/minecraft/class_1799"
        private const val COMPOUND = "Lnet/minecraft/class_2487;"
        private val signatures = mapOf(
            "getNbt" to "()$COMPOUND",
            "getOrCreateNbt" to "()$COMPOUND",
            "setNbt" to "($COMPOUND)V",
            "getSubNbt" to "(Ljava/lang/String;)$COMPOUND",
            "getOrCreateSubNbt" to "(Ljava/lang/String;)$COMPOUND"
        )

        fun satisfies(loader: String, minimum: String): Boolean {
            val version = Regex("""0\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]{0,2})""")
            fun order(value: String): Int {
                val match = requireNotNull(version.matchEntire(value)) { "Unsupported Fabric Loader version $value" }
                return match.groupValues[1].toInt() * 1000 + match.groupValues[2].toInt()
            }
            return order(loader) >= order(minimum)
        }

        fun read(pair: SdkPair): YarnBindings {
            val src = readEndpoint("1.17.1", pair.source, pair.sourceClasspath)
            val dst = readEndpoint("1.16.5", pair.target, pair.targetClasspath)
            require(dst.endpoint.loader == TARGET_LOADER && satisfies(TARGET_LOADER, src.endpoint.loader)) {
                "Expected a compatible locked target Fabric Loader $TARGET_LOADER"
            }
            val types = mutableMapOf<String, String>()
            val table = requireNotNull(YarnBindings::class.java.getResourceAsStream("/routes/fabric1171to1165/nbt-types.tsv"))
            table.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val (from, to) = line.split('\t')
                    val intermediary = src.classes.entries.singleOrNull { it.value == from }?.key ?: continue
                    if (dst.classes[intermediary] == to) {
                        require(dst.classes.values.count { it == to } == 1 && from !in types && to !in types.values)
                        types[from] = to
                    }
                }
            }
            val methods = mutableMapOf<String, String>()
            for ((name, descriptor) in signatures) {
                val key = src.stackMethods.entries.singleOrNull {
                    it.key.second == descriptor && it.value == name
                }?.key ?: continue
                val expected = name.removeSuffix("Nbt") + "Tag"
                if (dst.stackMethods[key] == expected) {
                    require(dst.stackMethods.count { it.key.second == descriptor && it.value == expected } == 1)
                    methods[name] = expected
                }
            }
            return YarnBindings(src.endpoint, dst.endpoint, types, methods)
        }

        private fun rejectManifestClasspath(archive: JarFile) {
            require(archive.manifest?.mainAttributes?.getValue("Class-Path") == null) {
                "Unlocked SDK manifest class path"
            }
        }

        private fun readEndpoint(version: String, sdk: Path, cp: List<Path>): Tiny {
            val yarnPattern = Regex("""yarn-(${Regex.escape(version)}\+build\.[0-9]+)-v2\.jar""")
            val yarn = cp.singleOrNull { yarnPattern.matches(it.fileName.toString()) }
                ?: error("Expected one locked Yarn v2 mapping archive for $version")
            val coordinate = yarnPattern.matchEntire(yarn.fileName.toString())!!.groupValues[1]
            val loader = mutableListOf<String>()
            val api = mutableListOf<String>()
            for (jar in cp) JarFile(jar.toFile()).use { archive ->
                rejectManifestClasspath(archive)
                require(archive.entries().asSequence().none {
                    it.name.startsWith("net/minecraft/") && it.name.endsWith(".class")
                }) { "Ambiguous Minecraft classpath: ${jar.fileName}" }
                archive.getJarEntry("fabric.mod.json")?.let { entry ->
                    val meta = archive.getInputStream(entry).reader().use { JsonParser.parseReader(it).asJsonObject }
                    when (meta["id"].asString) {
                        "fabricloader" -> loader += meta["version"].asString
                        "fabric", "fabric-api" -> api += meta["version"].asString
                    }
                }
            }
            require(loader.size == 1 && api.size <= 1) {
                "Expected one locked Fabric Loader and at most one Fabric API for $version"
            }
            if (api.isNotEmpty()) {
                val line = Regex.escape(version.substringBeforeLast('.'))
                require(Regex("""[0-9]+\.[0-9]+\.[0-9]+\+$line(?:\.${version.substringAfterLast('.')})?""").matches(api.single())) {
                    "Fabric API version is not bound to Minecraft $version"
                }
            }
            val classes = mutableMapOf<String, String>()
            val methods = mutableMapOf<Pair<String, String>, String>()
            JarFile(yarn.toFile()).use { archive ->
                val tiny = requireNotNull(archive.getJarEntry("mappings/mappings.tiny")) { "Missing Tiny mappings" }
                archive.getInputStream(tiny).bufferedReader().use { reader ->
                    require(reader.readLine() == "tiny\t2\t0\tintermediary\tnamed") { "Expected intermediary -> named Tiny v2" }
                    var owner = ""
                    reader.forEachLine { line ->
                        if (line.startsWith("c\t")) {
                            val row = line.split('\t')
                            owner = row[1]
                            require(row.size == 3 && classes.put(owner, row[2].replace('/', '.')) == null) {
                                "Duplicate or malformed Tiny class"
                            }
                        } else if (owner == STACK && line.startsWith("\tm\t")) {
                            val row = line.split('\t')
                            require(row.size == 5 && methods.put(row[3] to row[2], row[4]) == null) {
                                "Duplicate or malformed ItemStack method"
                            }
                        }
                    }
                }
            }
            require(classes[STACK] == "net.minecraft.item.ItemStack" &&
                classes.values.count { it == "net.minecraft.item.ItemStack" } == 1 &&
                classes["net/minecraft/class_2487"] in setOf("net.minecraft.nbt.NbtCompound", "net.minecraft.nbt.CompoundTag")) {
                "Missing or ambiguous named Yarn ItemStack or compound for $version"
            }
            JarFile(sdk.toFile()).use { archive ->
                rejectManifestClasspath(archive)
                val info = requireNotNull(archive.getJarEntry("version.json")) { "Missing named SDK version.json" }
                val id = archive.getInputStream(info).reader().use { JsonParser.parseReader(it).asJsonObject["id"].asString }
                require(id == version && archive.getJarEntry("net/minecraft/item/ItemStack.class") != null) {
                    "Expected named Minecraft $version SDK"
                }
                for (name in classes.values.filter { it.startsWith("net.minecraft.nbt.") }) {
                    require(archive.getJarEntry(name.replace('.', '/') + ".class") != null) { "SDK lacks Yarn type $name" }
                }
            }
            return Tiny(Endpoint(coordinate, loader.single(), api.singleOrNull()), classes, methods)
        }
    }
}
