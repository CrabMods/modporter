package com.modporter.rules.fabric262to2612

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

internal object Fabric262To2612ProjectLayout {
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
        val mixinDeclarations: List<MixinDeclaration>,
        val properties: Map<String, String>,
        val buildGradleFile: Path?,
        val buildGradleText: String?,
        val isKotlinDsl: Boolean,
    ) {
        val primaryJavaRoot: Path get() = javaRoots.firstOrNull() ?: root.resolve("src/main/java")
        val primaryResourceRoot: Path get() = resourceRoots.firstOrNull() ?: root.resolve("src/main/resources")
        val allJavaFiles: List<Path>
            get() = javaRoots.filter { it.isDirectory() }.flatMap { dir ->
                Files.walk(dir).use { s ->
                    s.filter { it.isRegularFile() && it.extension == "java" }.sorted().toList()
                }
            }.distinct()
    }

    private val SRC_DIR_PLUS_EQ = Regex(
        """(?m)^\s*sourceSets\.main\.(java|resources)\.srcDirs\s*\+=\s*(?:\[\s*)?([^\]\r\n]+?)(?:\s*\])?\s*$"""
    )
    private val QUOTED = Regex("""['"]([^'"]+)['"]""")

    fun parseProperties(projectDir: Path): Map<String, String> {
        val f = projectDir.resolve("gradle.properties")
        if (!f.isRegularFile()) return emptyMap()
        val out = linkedMapOf<String, String>()
        for (raw in f.readText().lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':')
            if (eq <= 0) continue
            out[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return out
    }

    fun inspect(projectDir: Path): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        val groovyFile = root.resolve("build.gradle")
        val ktsFile = root.resolve("build.gradle.kts")
        val buildFile = when {
            groovyFile.isRegularFile() -> groovyFile
            ktsFile.isRegularFile() -> ktsFile
            else -> null
        }
        val buildText = buildFile?.readText()
        val isKotlinDsl = buildFile?.fileName?.toString() == "build.gradle.kts"

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        for (cand in listOf("src/client/java")) {
            if (root.resolve(cand).isDirectory()) javaRels.add(cand)
        }
        for (cand in listOf("src/client/resources")) {
            if (root.resolve(cand).isDirectory()) resRels.add(cand)
        }
        if (buildText != null) {
            for (m in SRC_DIR_PLUS_EQ.findAll(buildText)) {
                val target = if (m.groupValues[1] == "java") javaRels else resRels
                for (lit in QUOTED.findAll(m.groupValues[2])) {
                    val rel = lit.groupValues[1].trim()
                    if (rel.isNotEmpty()) target.add(rel)
                }
            }
        }
        val javaRoots = javaRels.map { root.resolve(it) }.filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = resRels.map { root.resolve(it) }.filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/resources")) }

        val fmj = resRoots.map { it.resolve("fabric.mod.json") }.firstOrNull { it.isRegularFile() }
        var modId: String? = null
        val mixins = mutableListOf<MixinDeclaration>()
        if (fmj != null) {
            val obj = runCatching { Json.parseToJsonElement(fmj.readText()).jsonObject }.getOrNull()
            modId = obj?.get("id")?.jsonPrimitive?.content
            val arr = obj?.get("mixins") as? JsonArray
            if (arr != null) {
                for (el in arr) {
                    val (cfgName, env) = when (el) {
                        is JsonPrimitive -> el.content to "*"
                        is JsonObject -> (el["config"]?.jsonPrimitive?.content ?: continue) to
                            (el["environment"]?.jsonPrimitive?.content ?: "*")
                        else -> continue
                    }
                    val cfgPath = resRoots.map { it.resolve(cfgName) }.firstOrNull { it.isRegularFile() }
                    val cfgObj = cfgPath?.let { p ->
                        runCatching { Json.parseToJsonElement(p.readText()).jsonObject }.getOrNull()
                    }
                    mixins.add(
                        MixinDeclaration(
                            configName = cfgName,
                            environment = env,
                            configPath = cfgPath,
                            packageName = cfgObj?.get("package")?.jsonPrimitive?.content,
                            required = cfgObj?.get("required")?.jsonPrimitive?.booleanOrNull ?: true,
                            commonMixins = (cfgObj?.get("mixins") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            clientMixins = (cfgObj?.get("client") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            serverMixins = (cfgObj?.get("server") as? JsonArray)
                                ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                        )
                    )
                }
            }
        }
        return ProjectInfo(
            root = root,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            fabricModJson = fmj,
            modId = modId,
            mixinDeclarations = mixins,
            properties = parseProperties(root),
            buildGradleFile = buildFile,
            buildGradleText = buildText,
            isKotlinDsl = isKotlinDsl,
        )
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        if (!root.resolve("build.gradle").isRegularFile() && !root.resolve("build.gradle.kts").isRegularFile()) {
            return false
        }
        val info = inspect(root)
        return info.fabricModJson != null || (info.buildGradleText?.contains("fabric-loom") == true)
    }
}
