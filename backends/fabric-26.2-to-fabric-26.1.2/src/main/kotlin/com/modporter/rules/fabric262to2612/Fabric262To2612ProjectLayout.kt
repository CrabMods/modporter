package com.modporter.rules.fabric262to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParseResult
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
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
            val dialect = if (isKotlinDsl) GradleDslDialect.KOTLIN else GradleDslDialect.GROOVY
            val maskedBuild = GradleDslParser.maskCode(buildText, dialect, maskStrings = false)
            for (m in SRC_DIR_PLUS_EQ.findAll(maskedBuild)) {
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
        val maskedBuild = info.buildGradleText?.let {
            GradleDslParser.maskCode(it, if (info.isKotlinDsl) GradleDslDialect.KOTLIN else GradleDslDialect.GROOVY, maskStrings = false)
        }
        return info.fabricModJson != null || (maskedBuild?.contains("fabric-loom") == true)
    }

    /**
     * Parses Java source while accepting Java 22+ JEP 456 unnamed variables/patterns (`_`),
     * which are native on Java 25 (used by both Minecraft 26.2 and 26.1.2) but rejected by
     * JavaParser 3.26's Java 21 `UnderscoreKeywordValidator`. Every `_` token is strictly
     * verified to occupy a legal JEP 456 unnamed-variable or pattern position; any other `_`
     * usage or any other parse problem still fails closed.
     */
    fun parseJavaFile(parser: JavaParser, file: Path): ParseResult<CompilationUnit> =
        acceptJep456UnnamedVariables(parser.parse(file))

    fun parseJavaSource(parser: JavaParser, source: String): ParseResult<CompilationUnit> =
        acceptJep456UnnamedVariables(parser.parse(source))

    private fun acceptJep456UnnamedVariables(result: ParseResult<CompilationUnit>): ParseResult<CompilationUnit> {
        if (result.isSuccessful || result.result.isEmpty) return result
        if (result.problems.isEmpty() || result.problems.any { !it.message.contains("'_' is a reserved keyword") }) {
            return result
        }
        val cu = result.result.get()
        val underscores = cu.findAll(SimpleName::class.java).filter { it.identifier == "_" }
        if (underscores.isEmpty() || !underscores.all { isValidJep456UnnamedPosition(it) }) {
            return result
        }
        return ParseResult(cu, emptyList(), result.commentsCollection.orElse(null))
    }

    private fun isValidJep456UnnamedPosition(name: SimpleName): Boolean {
        val parent = name.parentNode.orElse(null) ?: return false
        return when (parent) {
            is Parameter -> {
                val gp = parent.parentNode.orElse(null)
                gp is LambdaExpr || gp is CatchClause
            }
            is VariableDeclarator -> {
                val gp = parent.parentNode.orElse(null)
                if (gp !is VariableDeclarationExpr) return false
                val ggp = gp.parentNode.orElse(null)
                when (ggp) {
                    is ForEachStmt -> ggp.variable === gp
                    is ExpressionStmt -> parent.initializer.isPresent
                    is ForStmt -> ggp.initialization.any { it === gp } && parent.initializer.isPresent
                    is TryStmt -> ggp.resources.any { it === gp } && parent.initializer.isPresent
                    else -> false
                }
            }
            is TypePatternExpr -> true
            else -> false
        }
    }
}
