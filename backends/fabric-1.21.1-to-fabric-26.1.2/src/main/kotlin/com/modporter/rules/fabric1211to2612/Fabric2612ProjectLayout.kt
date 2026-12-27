package com.modporter.rules.fabric1211to2612

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

internal object Fabric2612ProjectLayout {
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
    )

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
        val extraStagedJavaFiles: List<Path> = emptyList(),
    ) {
        val primaryJavaRoot: Path get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")
        val clientJavaRoot: Path get() = root.resolve("src/client/java").takeIf { it.isDirectory() } ?: primaryJavaRoot
        val primaryResourceRoot: Path get() = resourceRoots.firstOrNull() ?: root.resolve("src/main/resources")
        val allJavaFiles: List<Path>
            get() = (javaRoots.filter { it.isDirectory() }.flatMap { dir ->
                Files.walk(dir).use { s ->
                    s.filter { it.isRegularFile() && it.extension == "java" }.sorted().toList()
                }
            }.map { it.toAbsolutePath().normalize() } + extraStagedJavaFiles.map { it.toAbsolutePath().normalize() })
                .distinct()
                .sorted()
    }

    private val SRC_DIR_PLUS_EQ = Regex(
        """(?m)^\s*sourceSets\.main\.(java|resources)\.srcDirs\s*\+=\s*(?:\[\s*)?([^\]\r\n]+?)(?:\s*\])?\s*$"""
    )
    private val QUOTED = Regex("""['"]([^'"]+)['"]""")

    fun parseProperties(projectDir: Path, sdk: Fabric2612SdkContext? = null): Map<String, String> {
        val root = projectDir.toAbsolutePath().normalize()
        val f = root.resolve("gradle.properties")
        val exists = sdk?.fileExists(root, f) ?: f.isRegularFile()
        if (!exists) return emptyMap()
        val text = sdk?.readText(root, f) ?: f.readText()
        val out = linkedMapOf<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':')
            if (eq <= 0) continue
            out[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return out
    }

    fun findVersionCatalogFiles(projectDir: Path, sdk: Fabric2612SdkContext? = null): List<Path> {
        val root = projectDir.toAbsolutePath().normalize()
        fun exists(p: Path): Boolean = sdk?.fileExists(root, p) ?: p.isRegularFile()
        fun read(p: Path): String = sdk?.readText(root, p) ?: p.readText()
        val found = linkedSetOf<Path>()
        val std = root.resolve("gradle/libs.versions.toml").normalize()
        if (exists(std)) found.add(std)
        val settingsFile = listOf(root.resolve("settings.gradle.kts"), root.resolve("settings.gradle")).firstOrNull { exists(it) }
        if (settingsFile != null) {
            val sText = read(settingsFile)
            val fromFilesRx = Regex("""from\s*\(\s*files\s*\(\s*['"]([^'"]+\.toml)['"]\s*\)\s*\)""")
            for (m in fromFilesRx.findAll(sText)) {
                val p = root.resolve(m.groupValues[1]).normalize()
                if (p.startsWith(root) && exists(p)) found.add(p)
            }
        }
        return found.toList()
    }

    fun detectMappingMode(buildText: String?, catalogTexts: List<String> = emptyList()): MappingMode {
        if (buildText == null) return MappingMode.UNKNOWN
        val catalogHasYarn = catalogTexts.any { t ->
            t.contains("net.fabricmc") && Regex("""\bname\s*=\s*['"]yarn['"]|net\.fabricmc:yarn""").containsMatchIn(t)
        }
        val hasYarn = Regex("""\bmappings\s*\(?\s*['"]net\.fabricmc:yarn:""").containsMatchIn(buildText) ||
            (catalogHasYarn && Regex("""\bmappings\b[^\r\n]*\byarn\b""").containsMatchIn(buildText))
        val hasOfficial = Regex("""\bmappings\s*\(?\s*loom\.officialMojangMappings\s*\(\s*\)""").containsMatchIn(buildText)
        return when {
            hasYarn && hasOfficial -> MappingMode.AMBIGUOUS
            hasYarn -> MappingMode.YARN
            hasOfficial -> MappingMode.OFFICIAL
            else -> MappingMode.UNKNOWN
        }
    }

    fun inspect(projectDir: Path, sdk: Fabric2612SdkContext? = null): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        fun exists(p: Path): Boolean = sdk?.fileExists(root, p) ?: p.isRegularFile()
        fun read(p: Path): String = sdk?.readText(root, p) ?: p.readText()
        val buildFile = root.resolve("build.gradle").takeIf { exists(it) }
            ?: root.resolve("build.gradle.kts").takeIf { exists(it) }
        val buildText = buildFile?.let { read(it) }

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        if (root.resolve("src/client/java").isDirectory()) javaRels.add("src/client/java")
        if (root.resolve("src/client/resources").isDirectory()) resRels.add("src/client/resources")
        if (buildText != null) {
            for (m in SRC_DIR_PLUS_EQ.findAll(buildText)) {
                val target = if (m.groupValues[1] == "java") javaRels else resRels
                for (lit in QUOTED.findAll(m.groupValues[2])) {
                    val rel = lit.groupValues[1].trim()
                    if (rel.isNotEmpty()) target.add(rel)
                }
            }
        }
        val javaRoots = javaRels.map { root.resolve(it) }.filter { it.isDirectory() }.ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = resRels.map { root.resolve(it) }.filter { it.isDirectory() }.ifEmpty { listOf(root.resolve("src/main/resources")) }

        val props = parseProperties(root, sdk)
        val catalogTexts = findVersionCatalogFiles(root, sdk).map { read(it) }
        val fmj = resRoots.map { it.resolve("fabric.mod.json") }.firstOrNull { exists(it) }
        var modId: String? = null
        val mixins = mutableListOf<MixinDeclaration>()
        if (fmj != null) {
            val obj = runCatching { Json.parseToJsonElement(read(fmj)).jsonObject }.getOrNull()
            val rawModId = obj?.get("id")?.jsonPrimitive?.content
            modId = rawModId?.let { raw ->
                val ph = Regex("""^\$\{([A-Za-z0-9_.-]+)\}$""").matchEntire(raw.trim())
                if (ph != null) props[ph.groupValues[1]] ?: raw else raw
            }
            val arr = obj?.get("mixins") as? JsonArray
            if (arr != null) {
                for (el in arr) {
                    val (cfgName, env) = when (el) {
                        is JsonPrimitive -> el.content to "*"
                        is JsonObject -> (el["config"]?.jsonPrimitive?.content ?: continue) to
                            (el["environment"]?.jsonPrimitive?.content ?: "*")
                        else -> continue
                    }
                    val cfgPath = resRoots.map { it.resolve(cfgName) }.firstOrNull { exists(it) }
                    val cfgObj = cfgPath?.let { p -> runCatching { Json.parseToJsonElement(read(p)).jsonObject }.getOrNull() }
                    mixins.add(
                        MixinDeclaration(
                            configName = cfgName,
                            environment = env,
                            configPath = cfgPath,
                            packageName = cfgObj?.get("package")?.jsonPrimitive?.content,
                            required = cfgObj?.get("required")?.jsonPrimitive?.booleanOrNull ?: true,
                            commonMixins = (cfgObj?.get("mixins") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            clientMixins = (cfgObj?.get("client") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            serverMixins = (cfgObj?.get("server") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                        )
                    )
                }
            }
        }
        val extraStaged = sdk?.stagedJavaFiles(root, javaRoots).orEmpty()
        return ProjectInfo(root, javaRoots, resRoots, fmj, modId, detectMappingMode(buildText, catalogTexts), mixins, props, buildText, extraStaged)
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        if (!root.resolve("build.gradle").isRegularFile() && !root.resolve("build.gradle.kts").isRegularFile()) return false
        val info = inspect(root)
        return info.fabricModJson != null ||
            (info.buildGradleText?.contains("fabric-loom") == true) ||
            (info.buildGradleText?.contains("libs.plugins.loom") == true)
    }
}
