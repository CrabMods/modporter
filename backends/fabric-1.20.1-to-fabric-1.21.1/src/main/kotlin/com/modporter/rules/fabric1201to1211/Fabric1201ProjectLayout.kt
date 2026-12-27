package com.modporter.rules.fabric1201to1211

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.relativeTo

/**
 * Discovers a Fabric Gradle project's source roots, resource roots, metadata,
 * mapping mode, and mixin registrations without mod-specific assumptions.
 */
internal object Fabric1201ProjectLayout {
    enum class MappingMode { YARN, OFFICIAL, UNKNOWN, AMBIGUOUS }

    data class MixinDeclaration(
        val configName: String,
        val environment: String,
        val configPath: Path?,
        val packageName: String?,
        val required: Boolean,
        val commonMixins: List<String>,
        val clientMixins: List<String>,
        val serverMixins: List<String>,
    ) {
        val clientFqns: Set<String>
            get() = if (packageName == null) emptySet() else clientMixins.map { "$packageName.$it" }.toSet()

        val commonFqns: Set<String>
            get() = if (packageName == null) emptySet() else commonMixins.map { "$packageName.$it" }.toSet()
    }

    data class ProjectInfo(
        val root: Path,
        val javaRoots: List<Path>,
        val resourceRoots: List<Path>,
        val fabricModJson: Path?,
        val modId: String?,
        val mappingMode: MappingMode,
        val mixinDeclarations: List<MixinDeclaration>,
        val properties: Map<String, String>,
        val buildGradleText: String?,
        val isSplitEnvironment: Boolean = false,
        val clientJavaRoot: Path = javaRoots.firstOrNull() ?: root.resolve("src/main/java"),
        val clientResourceRoot: Path = resourceRoots.firstOrNull() ?: root.resolve("src/main/resources"),
    ) {
        val primaryJavaRoot: Path
            get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")

        val primaryResourceRoot: Path
            get() = resourceRoots.firstOrNull() ?: root.resolve("src/main/resources")

        val allJavaFiles: List<Path>
            get() = javaRoots.filter { it.isDirectory() }.flatMap { dir ->
                Files.walk(dir).use { stream ->
                    stream.filter { it.isRegularFile() && it.extension == "java" }
                        .sorted()
                        .toList()
                }
            }.distinct()

        val unconditionalClientMixinFqns: Set<String>
            get() = mixinDeclarations.filter { it.required }.flatMap { it.clientFqns }.toSet()

        val allClientMixinFqns: Set<String>
            get() = mixinDeclarations.flatMap { it.clientFqns }.toSet()

        fun relativeUnix(path: Path): String =
            path.toAbsolutePath().normalize().relativeTo(root.toAbsolutePath().normalize()).toString().replace('\\', '/')
    }

    private val SRC_DIR_PLUS_EQ = Regex(
        """(?m)^\s*sourceSets\.(main|client|gametest)\.(java|resources)\.srcDirs\s*\+=\s*(?:\[\s*)?([^\]\r\n]+?)(?:\s*\])?\s*$"""
    )
    private val QUOTED_LITERAL = Regex("""['"]([^'"]+)['"]""")

    enum class MinecraftRange { COMPATIBLE, RETARGET, OLDER_RELEASE, INCOMPATIBLE, UNSUPPORTED }

    // Only reviewed release predicates can prove admission. In particular, a failed
    // parse (pre-release bounds, overflow, dynamic syntax) is never a compatible range.
    private val releasePredicate = Regex("""(>=?|<=?|=|~|\^)?1\.(0|[1-9]\d*)(?:\.(0|[1-9]\d*|x|X|\*))?""")

    fun minecraftRange(raw: String): MinecraftRange {
        val range = raw.trim()
        if (range == "*") return MinecraftRange.COMPATIBLE
        val terms = range.split(Regex("""\s+"""))
        if (terms.size !in 1..2) return MinecraftRange.UNSUPPORTED
        var source = true
        var target = true
        for ((i, term) in terms.withIndex()) {
            val parts = releasePredicate.matchEntire(term)?.groupValues ?: return MinecraftRange.UNSUPPORTED
            val op = parts[1]
            val minor = parts[2].toIntOrNull() ?: return MinecraftRange.UNSUPPORTED
            val wildcard = parts[3] in setOf("x", "X", "*")
            if (wildcard && op.isNotEmpty()) return MinecraftRange.UNSUPPORTED
            val patch = if (wildcard) 0 else parts[3].ifEmpty { "0" }.toIntOrNull() ?: return MinecraftRange.UNSUPPORTED
            if (terms.size == 2 && !op.startsWith(if (i == 0) ">" else "<")) return MinecraftRange.UNSUPPORTED
            fun admits(version: Int): Boolean {
                val cmp = if (version == minor) 1.compareTo(patch) else version.compareTo(minor)
                return when (op) {
                    ">=" -> cmp >= 0
                    ">" -> cmp > 0
                    "<=" -> cmp <= 0
                    "<" -> cmp < 0
                    "~" -> version == minor && cmp >= 0
                    "^" -> cmp >= 0
                    else -> if (wildcard) minor == version else cmp == 0
                }
            }
            source = source && admits(20)
            target = target && admits(21)
            if (terms.size == 1 && op.isEmpty() && !wildcard && !source && !target &&
                (minor < 20 || minor == 20 && patch == 0) && range != "1.20") return MinecraftRange.OLDER_RELEASE
        }
        return when {
            target -> MinecraftRange.COMPATIBLE
            range in setOf("1.20.1", "=1.20.1", "~1.20", "~1.20.1", "1.20.x", "1.20") ||
                terms.size == 2 && source -> MinecraftRange.RETARGET
            else -> MinecraftRange.INCOMPATIBLE
        }
    }

    fun is120LockedMinecraftRange(raw: String) = minecraftRange(raw) == MinecraftRange.RETARGET

    fun parseProperties(projectDir: Path): Map<String, String> {
        val propsFile = projectDir.resolve("gradle.properties")
        if (!propsFile.isRegularFile()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (raw in propsFile.readText().lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':')
            if (eq <= 0) continue
            result[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return result
    }

    fun detectMappingMode(buildText: String?): MappingMode {
        if (buildText == null) return MappingMode.UNKNOWN
        val stripped = buildText
            .replace(Regex("""/\*[\s\S]*?\*/"""), " ")
            .replace(Regex("""(?m)(^|[\s;{])//.*$"""), "$1")
        val hasYarn = Regex("""\bmappings\s*\(?\s*['"]net\.fabricmc:yarn:""").containsMatchIn(stripped)
        val hasOfficial = Regex("""\bmappings\s*\(?\s*loom\.officialMojangMappings\s*\(\s*\)""").containsMatchIn(stripped)
        return when {
            hasYarn && hasOfficial -> MappingMode.AMBIGUOUS
            hasYarn -> MappingMode.YARN
            hasOfficial -> MappingMode.OFFICIAL
            else -> MappingMode.UNKNOWN
        }
    }

    fun inspect(projectDir: Path): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        val buildFile = root.resolve("build.gradle").takeIf { it.isRegularFile() }
            ?: root.resolve("build.gradle.kts").takeIf { it.isRegularFile() }
        val buildText = buildFile?.readText()

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        val isSplitEnvironment = buildText != null &&
            Regex("""\bsplitEnvironmentSourceSets\s*\(\s*\)""").containsMatchIn(buildText)
        if (isSplitEnvironment) {
            javaRels.add("src/client/java")
            resRels.add("src/client/resources")
        }
        if (root.resolve("src/main/generated").isDirectory()) {
            resRels.add("src/main/generated")
        }
        if (root.resolve("src/gametest/java").isDirectory()) {
            javaRels.add("src/gametest/java")
        }
        if (root.resolve("src/gametest/resources").isDirectory()) {
            resRels.add("src/gametest/resources")
        }
        if (buildText != null) {
            for (m in SRC_DIR_PLUS_EQ.findAll(buildText)) {
                val target = if (m.groupValues[2] == "java") javaRels else resRels
                for (lit in QUOTED_LITERAL.findAll(m.groupValues[3])) {
                    val rel = lit.groupValues[1].trim()
                    if (rel.isNotEmpty()) target.add(rel)
                }
            }
        }

        // Discover pure-Fabric Gradle subprojects declared in settings.gradle (e.g. :api), excluding multi-loader modules
        val settingsFile = root.resolve("settings.gradle").takeIf { it.isRegularFile() }
            ?: root.resolve("settings.gradle.kts").takeIf { it.isRegularFile() }
        if (settingsFile != null) {
            val multiLoaderNames = setOf("forge", "neoforge", "common", "quilt", "xplat", "shared")
            val includeRx = Regex("""(?m)^\s*include\s*\(?\s*([^\r\n)]+)""")
            for (m in includeRx.findAll(settingsFile.readText())) {
                for (q in QUOTED_LITERAL.findAll(m.groupValues[1])) {
                    val sub = q.groupValues[1].trim().removePrefix(":").replace(':', '/')
                    val segs = sub.split('/').map { it.lowercase() }
                    if (sub.isBlank() || ".." in sub || segs.any { it in multiLoaderNames }) continue
                    if (root.resolve("$sub/src/main/java").isDirectory()) javaRels.add("$sub/src/main/java")
                    if (root.resolve("$sub/src/client/java").isDirectory()) javaRels.add("$sub/src/client/java")
                    if (root.resolve("$sub/src/main/resources").isDirectory()) resRels.add("$sub/src/main/resources")
                    if (root.resolve("$sub/src/main/generated").isDirectory()) resRels.add("$sub/src/main/generated")
                    if (root.resolve("$sub/src/client/resources").isDirectory()) resRels.add("$sub/src/client/resources")
                }
            }
        }

        // Keep only existing directories, preferring authored non-default roots if default is absent
        val existingJava = javaRels.map { root.resolve(it) }.filter { it.isDirectory() }
        val existingRes = resRels.map { root.resolve(it) }.filter { it.isDirectory() }
        val javaRoots = existingJava.ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = existingRes.ifEmpty { listOf(root.resolve("src/main/resources")) }
        val clientJavaRoot = if (isSplitEnvironment) root.resolve("src/client/java") else javaRoots.first()
        val clientResourceRoot = if (isSplitEnvironment) root.resolve("src/client/resources") else resRoots.first()

        val allFabricModJsons = resRoots.map { it.resolve("fabric.mod.json") }.filter { it.isRegularFile() }
        val fabricModJson = allFabricModJsons.firstOrNull()
        var modId: String? = null
        val mixins = mutableListOf<MixinDeclaration>()
        val seenMixinConfigs = mutableSetOf<String>()

        for (fmj in allFabricModJsons) {
            val obj = runCatching { Json.parseToJsonElement(fmj.readText().removePrefix("\uFEFF")).jsonObject }.getOrNull() ?: continue
            if (modId == null) modId = obj["id"]?.jsonPrimitive?.content
            val mixinArray = obj["mixins"] as? JsonArray ?: continue
            val fmjResRoot = fmj.parent
            for (el in mixinArray) {
                val (cfgName, env) = when (el) {
                    is JsonPrimitive -> el.content to "*"
                    is JsonObject -> (el["config"]?.jsonPrimitive?.content ?: continue) to
                        (el["environment"]?.jsonPrimitive?.content ?: "*")
                    else -> continue
                }
                val cfgPath = fmjResRoot.resolve(cfgName).takeIf { it.isRegularFile() }
                    ?: resRoots.map { it.resolve(cfgName) }.firstOrNull { it.isRegularFile() }
                val dedupeKey = cfgPath?.toAbsolutePath()?.normalize()?.toString() ?: cfgName
                if (!seenMixinConfigs.add(dedupeKey)) continue
                val cfgObj = cfgPath?.let { p -> runCatching { Json.parseToJsonElement(p.readText().removePrefix("\uFEFF")).jsonObject }.getOrNull() }
                val pkg = cfgObj?.get("package")?.jsonPrimitive?.content
                val req = cfgObj?.get("required")?.jsonPrimitive?.booleanOrNull ?: true
                val common = (cfgObj?.get("mixins") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                val client = (cfgObj?.get("client") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                val server = (cfgObj?.get("server") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                mixins.add(MixinDeclaration(cfgName, env, cfgPath, pkg, req, common, client, server))
            }
        }

        return ProjectInfo(
            root = root,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            fabricModJson = fabricModJson,
            modId = modId,
            mappingMode = detectMappingMode(buildText),
            mixinDeclarations = mixins,
            properties = parseProperties(root),
            buildGradleText = buildText,
            isSplitEnvironment = isSplitEnvironment,
            clientJavaRoot = clientJavaRoot,
            clientResourceRoot = clientResourceRoot,
        )
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        val hasBuild = root.resolve("build.gradle").isRegularFile() || root.resolve("build.gradle.kts").isRegularFile()
        if (!hasBuild) return false
        val info = inspect(root)
        return info.fabricModJson != null || (info.buildGradleText?.contains("fabric-loom") == true)
    }
}
