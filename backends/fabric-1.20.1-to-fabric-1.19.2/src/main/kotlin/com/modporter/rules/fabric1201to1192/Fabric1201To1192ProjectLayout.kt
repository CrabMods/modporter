package com.modporter.rules.fabric1201to1192

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle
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

internal object Fabric1201To1192ProjectLayout {
    enum class MappingMode { YARN, OFFICIAL, AMBIGUOUS }

    data class MixinDeclaration(
        val configName: String,
        val environment: String,
        val configPath: Path?,
        val packageName: String?,
        val required: Boolean,
        val commonMixins: List<String>,
        val clientMixins: List<String>,
        val serverMixins: List<String>,
        val singleInjectionAllowed: Boolean,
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
        val settingsGradlePath: Path?,
        val settingsGradleText: String?,
        val isKotlinDsl: Boolean,
        val mappingMode: MappingMode,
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

    internal fun rawGradleStringInner(tok: GradleDslToken): String? {
        if (tok.kind != GradleDslTokenKind.STRING) return null
        val delimLen = when (tok.quoteStyle) {
            GradleStringQuoteStyle.SINGLE, GradleStringQuoteStyle.DOUBLE -> 1
            GradleStringQuoteStyle.TRIPLE_SINGLE, GradleStringQuoteStyle.TRIPLE_DOUBLE -> 3
            null -> return null
        }
        if (tok.text.length < delimLen * 2) return null
        return tok.text.substring(delimLen, tok.text.length - delimLen)
    }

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
        val groovyBuild = root.resolve("build.gradle")
        val kotlinBuild = root.resolve("build.gradle.kts")
        val buildFile = when {
            groovyBuild.isRegularFile() -> groovyBuild
            kotlinBuild.isRegularFile() -> kotlinBuild
            else -> null
        }
        val isKotlinDsl = buildFile != null && buildFile.fileName.toString().endsWith(".kts")
        val buildText = buildFile?.readText()
        val groovySettings = root.resolve("settings.gradle")
        val kotlinSettings = root.resolve("settings.gradle.kts")
        val settingsFile = when {
            groovySettings.isRegularFile() -> groovySettings
            kotlinSettings.isRegularFile() -> kotlinSettings
            else -> null
        }
        val settingsText = settingsFile?.readText()

        val buildDialect = buildFile?.let { GradleDslDialect.fromFileName(it.fileName.toString()) } ?: GradleDslDialect.GROOVY
        val buildDoc = buildText?.let { GradleDslParser.parse(it, buildDialect) }
        val buildCodeTokens = buildDoc?.tokens?.filterNot { it.isTrivia }.orEmpty()
        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        if (root.resolve("src/client/java").isDirectory()) javaRels.add("src/client/java")
        if (root.resolve("src/client/resources").isDirectory()) resRels.add("src/client/resources")
        if (buildText != null) {
            val uncommentedBuild = GradleDslParser.maskCode(buildText, buildDialect, maskStrings = false)
            for (m in SRC_DIR_PLUS_EQ.findAll(uncommentedBuild)) {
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

        val hasYarn = buildCodeTokens.any { tok ->
            (tok.kind == GradleDslTokenKind.STRING &&
                ((rawGradleStringInner(tok) ?: "").contains("net.fabricmc:yarn:") ||
                    (rawGradleStringInner(tok) ?: "").contains("yarn_mappings"))) ||
                (tok.kind == GradleDslTokenKind.IDENTIFIER && tok.text == "yarn_mappings")
        }
        val hasOfficial = buildCodeTokens.any { tok ->
            tok.kind == GradleDslTokenKind.IDENTIFIER && tok.text == "officialMojangMappings"
        }
        val mappingMode = when {
            hasYarn && hasOfficial -> MappingMode.AMBIGUOUS
            hasOfficial -> MappingMode.OFFICIAL
            else -> MappingMode.YARN
        }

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
                    val injectors = cfgObj?.get("injectors")
                    val requiredCount = (injectors as? JsonObject)?.get("defaultRequire")
                    val singleAllowed = cfgObj != null && (injectors == null || injectors is JsonObject) &&
                        (requiredCount == null || (requiredCount is JsonPrimitive && !requiredCount.isString &&
                            requiredCount.content in setOf("0", "1")))
                    mixins.add(
                        MixinDeclaration(
                            configName = cfgName,
                            singleInjectionAllowed = singleAllowed,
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
        return ProjectInfo(root, javaRoots, resRoots, fmj, modId, mixins, parseProperties(root), buildFile, buildText, settingsFile, settingsText, isKotlinDsl, mappingMode)
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        if (!root.resolve("build.gradle").isRegularFile() && !root.resolve("build.gradle.kts").isRegularFile()) return false
        val info = inspect(root)
        if (info.fabricModJson != null) return true
        val buildText = info.buildGradleText ?: return false
        val dialect = info.buildGradlePath?.let { GradleDslDialect.fromFileName(it.fileName.toString()) } ?: GradleDslDialect.GROOVY
        val doc = GradleDslParser.parse(buildText, dialect)
        return doc.tokens.asSequence().filterNot { it.isTrivia }.any { tok ->
            tok.kind == GradleDslTokenKind.STRING &&
                tok.unquotedLiteralOrNull(dialect) in setOf(
                    "fabric-loom",
                    "net.fabricmc.fabric-loom",
                    "net.fabricmc.fabric-loom-remap",
                )
        }
    }
}
