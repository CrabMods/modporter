package com.modporter.rules.fabric1192to1182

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
import kotlin.io.path.relativeTo

/**
 * Discovers a Fabric Gradle project's source roots, resource roots, metadata,
 * mapping mode, and mixin registrations without mod-specific assumptions.
 */
internal object Fabric1192ProjectLayout {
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
        val isKotlinDsl: Boolean,
    ) {
        val allJavaFiles: List<Path>
            get() = javaRoots.filter { it.isDirectory() }.flatMap { dir ->
                Files.walk(dir).use { stream ->
                    stream.filter { it.isRegularFile() && it.extension == "java" }
                        .sorted()
                        .toList()
                }
            }.distinct()

        fun relativeUnix(path: Path): String =
            path.toAbsolutePath().normalize().relativeTo(root.toAbsolutePath().normalize()).toString().replace('\\', '/')
    }

    private val SRC_DIR_PLUS_EQ = Regex(
        """(?m)^\s*sourceSets\.main\.(java|resources)\.srcDirs\s*\+=\s*(?:\[\s*)?([^\]\r\n]+?)(?:\s*\])?\s*$"""
    )
    private val QUOTED_LITERAL = Regex("""['"]([^'"]+)['"]""")

    fun parseProperties(projectDir: Path, textProvider: (Path) -> String = { it.readText() }): Map<String, String> {
        val propsFile = projectDir.resolve("gradle.properties")
        if (!propsFile.isRegularFile()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (raw in textProvider(propsFile).lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':')
            if (eq <= 0) continue
            result[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return result
    }

    fun stripBuildComments(buildText: String): String =
        buildText
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""//[^\r\n]*"""), "")

    fun detectMappingMode(buildText: String?, isKotlinDsl: Boolean = false): MappingMode {
        if (buildText == null) return MappingMode.UNKNOWN
        val dsl = Fabric1192GradleDsl.parse(buildText, isKotlinDsl)
        var hasYarn = false
        var hasOfficial = false
        val code = dsl.codeTokens
        for (depBlock in dsl.projectDependencyBlocks()) {
            for (stmtStart in dsl.directStatementStartsIn(depBlock)) {
                val stmtEnd = dsl.statementEndIdx(stmtStart)
                val stmt = code.subList(stmtStart, stmtEnd)
                if (stmt.isEmpty()) continue
                val first = stmt[0]
                if (first.kind == Fabric1192GradleDsl.Kind.IDENT && first.text in setOf("def", "val", "var")) continue
                for (k in stmt.indices) {
                    val tok = stmt[k]
                    if (tok.kind == Fabric1192GradleDsl.Kind.STRING && !tok.isMultilineString && tok.unquoted.startsWith("net.fabricmc:yarn:")) {
                        hasYarn = true
                    } else if (tok.kind == Fabric1192GradleDsl.Kind.IDENT && tok.text == "yarn" &&
                        k + 2 < stmt.size &&
                        stmt[k + 1].kind == Fabric1192GradleDsl.Kind.LPAREN &&
                        stmt[k + 2].kind == Fabric1192GradleDsl.Kind.STRING && !stmt[k + 2].isMultilineString
                    ) {
                        hasYarn = true
                    } else if (tok.kind == Fabric1192GradleDsl.Kind.IDENT && tok.text == "officialMojangMappings" &&
                        k + 2 < stmt.size &&
                        stmt[k + 1].kind == Fabric1192GradleDsl.Kind.LPAREN &&
                        stmt[k + 2].kind == Fabric1192GradleDsl.Kind.RPAREN
                    ) {
                        hasOfficial = true
                    }
                }
            }
        }
        return when {
            hasYarn && hasOfficial -> MappingMode.AMBIGUOUS
            hasYarn -> MappingMode.YARN
            hasOfficial -> MappingMode.OFFICIAL
            else -> MappingMode.UNKNOWN
        }
    }

    fun inspect(projectDir: Path, textProvider: (Path) -> String = { it.readText() }): ProjectInfo {
        val root = projectDir.toAbsolutePath().normalize()
        val groovyBuild = root.resolve("build.gradle")
        val ktsBuild = root.resolve("build.gradle.kts")
        val isKotlinDsl = !groovyBuild.isRegularFile() && ktsBuild.isRegularFile()
        val buildText = when {
            groovyBuild.isRegularFile() -> textProvider(groovyBuild)
            ktsBuild.isRegularFile() -> textProvider(ktsBuild)
            else -> null
        }

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        if (buildText != null) {
            val dsl = Fabric1192GradleDsl.parse(buildText, isKotlinDsl)
            val code = dsl.codeTokens
            val hasSplitEnv = code.indices.any { i ->
                !dsl.isInsideExcludedBlock(i) &&
                    code[i].kind == Fabric1192GradleDsl.Kind.IDENT && code[i].text == "splitEnvironmentSourceSets" &&
                    i + 2 < code.size &&
                    code[i + 1].kind == Fabric1192GradleDsl.Kind.LPAREN &&
                    code[i + 2].kind == Fabric1192GradleDsl.Kind.RPAREN
            }
            if (hasSplitEnv) {
                javaRels.add("src/client/java")
                resRels.add("src/client/resources")
            }
            val strippedBuild = stripBuildComments(buildText)
            for (m in SRC_DIR_PLUS_EQ.findAll(strippedBuild)) {
                val target = if (m.groupValues[1] == "java") javaRels else resRels
                for (lit in QUOTED_LITERAL.findAll(m.groupValues[2])) {
                    val rel = lit.groupValues[1].trim()
                    if (rel.isNotEmpty()) target.add(rel)
                }
            }
        }

        val existingJava = javaRels.map { root.resolve(it) }.filter { it.isDirectory() }
        val existingRes = resRels.map { root.resolve(it) }.filter { it.isDirectory() }
        val javaRoots = existingJava.ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = existingRes.ifEmpty { listOf(root.resolve("src/main/resources")) }

        val fabricModJson = resRoots.map { it.resolve("fabric.mod.json") }.firstOrNull { it.isRegularFile() }
        var modId: String? = null
        val mixins = mutableListOf<MixinDeclaration>()

        if (fabricModJson != null) {
            val obj = runCatching { Json.parseToJsonElement(textProvider(fabricModJson)).jsonObject }.getOrNull()
            modId = obj?.get("id")?.jsonPrimitive?.content
            val mixinArray = obj?.get("mixins") as? JsonArray
            if (mixinArray != null) {
                for (el in mixinArray) {
                    val (cfgName, env) = when (el) {
                        is JsonPrimitive -> el.content to "*"
                        is JsonObject -> (el["config"]?.jsonPrimitive?.content ?: continue) to
                            (el["environment"]?.jsonPrimitive?.content ?: "*")
                        else -> continue
                    }
                    val cfgPath = resRoots.map { it.resolve(cfgName) }.firstOrNull { it.isRegularFile() }
                    val cfgObj = cfgPath?.let { p -> runCatching { Json.parseToJsonElement(textProvider(p)).jsonObject }.getOrNull() }
                    val pkg = cfgObj?.get("package")?.jsonPrimitive?.content
                    val req = cfgObj?.get("required")?.jsonPrimitive?.booleanOrNull ?: true
                    val common = (cfgObj?.get("mixins") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    val client = (cfgObj?.get("client") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    val server = (cfgObj?.get("server") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                    mixins.add(MixinDeclaration(cfgName, env, cfgPath, pkg, req, common, client, server))
                }
            }
        }

        return ProjectInfo(
            root = root,
            javaRoots = javaRoots,
            resourceRoots = resRoots,
            fabricModJson = fabricModJson,
            modId = modId,
            mappingMode = detectMappingMode(buildText, isKotlinDsl),
            mixinDeclarations = mixins,
            properties = parseProperties(root, textProvider),
            buildGradleText = buildText,
            isKotlinDsl = isKotlinDsl,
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
