package com.modporter.rules.fabric2612to1211

import com.modporter.core.pipeline.ProjectFiles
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

internal object Fabric2612To1211ProjectLayout {
    enum class SourceMappingMode { UNOBFUSCATED, NON_UNOBFUSCATED_CUSTOM_MAPPINGS }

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
        val buildGradlePath: Path?,
        val buildGradleText: String?,
        val isKotlinDsl: Boolean,
        val sourceMappingMode: SourceMappingMode,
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
        val root = ProjectFiles.checked(projectDir)
        ProjectFiles.verifyTree(root)
        val groovyBuild = root.resolve("build.gradle")
        val kotlinBuild = root.resolve("build.gradle.kts")
        val buildFile = when {
            groovyBuild.isRegularFile() -> groovyBuild
            kotlinBuild.isRegularFile() -> kotlinBuild
            else -> null
        }
        val isKotlinDsl = buildFile != null && buildFile.fileName.toString().endsWith(".kts")
        val buildText = buildFile?.readText()

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        if (root.resolve("src/client/java").isDirectory()) javaRels.add("src/client/java")
        if (root.resolve("src/client/resources").isDirectory()) resRels.add("src/client/resources")
        if (buildText != null) {
            val script = com.modporter.platforms.SourceMask.mask(buildText, literals = false)
            for (line in script.lineSequence()) {
                val code = line.trim()
                if (!Regex("""\b(?:srcDirs?|setSrcDirs)\b""").containsMatchIn(code)) continue
                require(QUOTED.containsMatchIn(code)) { "Computed Gradle source directory" }
                for (literal in QUOTED.findAll(code)) {
                    val dir = ProjectFiles.child(root, literal.groupValues[1])
                    if (Files.isDirectory(dir)) ProjectFiles.verifyTree(dir)
                }
            }
            for (m in SRC_DIR_PLUS_EQ.findAll(script)) {
                require(QUOTED.replace(m.groupValues[2], "").all { it == ',' || it.isWhitespace() }) {
                    "Computed Gradle source directory"
                }
                val target = if (m.groupValues[1] == "java") javaRels else resRels
                for (lit in QUOTED.findAll(m.groupValues[2])) {
                    val rel = lit.groupValues[1]
                    ProjectFiles.child(root, rel)
                    target.add(rel)
                }
            }
        }
        val javaRoots = javaRels.map { ProjectFiles.child(root, it) }.filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = resRels.map { ProjectFiles.child(root, it) }.filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/resources")) }

        // Detect non-unobfuscated custom mappings on 26.1.2 inputs (e.g. fabric-loom-remap + modern-yarn)
        val hasRemapPlugin = buildText != null && Regex("""net\.fabricmc\.fabric-loom-remap""").containsMatchIn(buildText)
        val hasMappingsDecl = buildText != null && Regex("""(?m)^\s*mappings(?:\s+|\s*\()""").containsMatchIn(buildText)
        val sourceMappingMode = if (hasRemapPlugin || hasMappingsDecl) {
            SourceMappingMode.NON_UNOBFUSCATED_CUSTOM_MAPPINGS
        } else {
            SourceMappingMode.UNOBFUSCATED
        }

        val descriptors = resRoots.map { ProjectFiles.child(it, "fabric.mod.json") }.filter { it.isRegularFile() }
        require(descriptors.size <= 1) { "Ambiguous fabric.mod.json ownership" }
        val fmj = descriptors.singleOrNull()
        var modId: String? = null
        val mixins = mutableListOf<MixinDeclaration>()
        if (fmj != null) {
            val obj = Json.parseToJsonElement(fmj.readText()).jsonObject
            for (field in listOf("accessWidener", "classTweaker")) {
                obj[field]?.let { entry -> resRoots.forEach { ProjectFiles.child(it, entry.jsonPrimitive.content) } }
            }
            obj["icon"]?.let { icon ->
                val paths = if (icon is JsonObject) icon.values else listOf(icon)
                paths.forEach { ProjectFiles.child(root, it.jsonPrimitive.content) }
            }
            require("jars" !in obj || obj["jars"] is JsonArray) { "Malformed nested JAR paths" }
            for (jar in (obj["jars"] as? JsonArray).orEmpty()) {
                val file = requireNotNull(jar.jsonObject["file"]) { "Missing nested JAR path" }
                resRoots.forEach { ProjectFiles.child(it, file.jsonPrimitive.content) }
            }
            require("mixins" !in obj || obj["mixins"] is JsonArray) { "Malformed mixin declarations" }
            modId = obj["id"]?.jsonPrimitive?.content
            val arr = obj["mixins"] as? JsonArray
            if (arr != null) {
                for (el in arr) {
                    val (cfgName, env) = when (el) {
                        is JsonPrimitive -> el.content to "*"
                        is JsonObject -> (el["config"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Missing mixin path")) to
                            (el["environment"]?.jsonPrimitive?.content ?: "*")
                        else -> throw IllegalArgumentException("Invalid mixin declaration")
                    }
                    val cfgPath = requireNotNull(resRoots.map { ProjectFiles.child(it, cfgName) }
                        .singleOrNull { it.isRegularFile() }) { "Missing or ambiguous mixin config" }
                    val cfgObj = Json.parseToJsonElement(cfgPath.readText()).jsonObject
                    cfgObj["refmap"]?.let { ProjectFiles.child(root, it.jsonPrimitive.content) }
                    mixins.add(
                        MixinDeclaration(
                            configName = cfgName,
                            environment = env,
                            configPath = cfgPath,
                            packageName = cfgObj["package"]?.jsonPrimitive?.content,
                            required = cfgObj["required"]?.jsonPrimitive?.booleanOrNull ?: true,
                            commonMixins = (cfgObj["mixins"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            clientMixins = (cfgObj["client"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                            serverMixins = (cfgObj["server"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
                        )
                    )
                }
            }
        }
        return ProjectInfo(root, javaRoots, resRoots, fmj, modId, mixins, parseProperties(root), buildFile, buildText, isKotlinDsl, sourceMappingMode)
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = ProjectFiles.checked(projectDir)
        ProjectFiles.verifyTree(root)
        if (!root.resolve("build.gradle").isRegularFile() && !root.resolve("build.gradle.kts").isRegularFile()) return false
        val info = inspect(root)
        return info.fabricModJson != null || (info.buildGradleText?.contains("fabric-loom") == true)
    }
}
