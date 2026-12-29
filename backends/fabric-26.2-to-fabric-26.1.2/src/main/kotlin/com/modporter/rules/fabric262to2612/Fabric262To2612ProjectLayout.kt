package com.modporter.rules.fabric262to2612

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectFileJournal
import com.modporter.core.pipeline.RuleRefusal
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
                Files.walk(ProjectFileJournal.checked(dir)).use { s ->
                    s.filter { ProjectFileJournal.checked(it).isRegularFile() && it.extension == "java" }.sorted().toList()
                }
            }.distinct()
    }

    const val SOURCE_ROOTS = "fabric-26.2-to-fabric-26.1.2.build.source-roots"

    class UnsupportedRoots(private val file: Path, cause: IllegalArgumentException) :
        IllegalArgumentException("Unsupported Gradle source directories", cause) {
        fun refuse(pass: Pass, sdk: Fabric262To2612SdkContext): PassResult {
            sdk.hasPriorRefusal = true
            sdk.discard()
            val refusal = RuleRefusal(SOURCE_ROOTS, file.fileName, 1,
                "[AMBIGUOUS_OWNERSHIP] Cannot prove Gradle source roots. Expected literal additions to main Java or resources.")
            return PassResult(pass.name, emptyList(), refusals = listOf(refusal), registeredRuleIds = pass.registeredRuleIds)
        }
    }

    private fun sourceDirs(script: String, dialect: GradleDslDialect, java: MutableSet<String>, resources: MutableSet<String>) {
        val doc = GradleDslParser.parse(script, dialect)
        // Account for every directory declaration, including nested closures and expressions
        // that the parser cannot classify as standalone statements.
        val approved = mutableSetOf<Int>()
        for (statement in doc.allStatements) {
            val t = statement.tokens
            // A copy task consumes compiled output without exposing a mutable source set.
            if (statement.trailingBlock == null && t.map { it.text } ==
                listOf("from", "(", "sourceSets", ".", "main", ".", "output", ")")) {
                approved.add(t[2].startOffset)
                continue
            }
            if (statement.depth != 0) continue
            val target = when (t.take(8).map { it.text }) {
                listOf("sourceSets", ".", "main", ".", "java", ".", "srcDirs", "+=") -> java
                listOf("sourceSets", ".", "main", ".", "resources", ".", "srcDirs", "+=") -> resources
                else -> continue
            }
            approved.add(t[0].startOffset)
            approved.add(t[6].startOffset)
            require(doc.diagnostics.isEmpty() && statement.trailingBlock == null) { "Malformed source set" }
            val args = t.drop(8)
            val values = if (args.firstOrNull()?.text == "[" && args.lastOrNull()?.text == "]") {
                args.drop(1).dropLast(1)
            } else {
                require(args.size == 1) { "Expected literal source directory" }
                args
            }
            require(values.size % 2 == 1) { "Malformed source directories" }
            for ((index, token) in values.withIndex()) {
                if (index % 2 == 1) require(token.text == ",")
                else {
                    require('\\' !in token.text) { "Escaped source directory" }
                    target.add(requireNotNull(token.unquotedLiteralOrNull(dialect)) { "Computed source directory" })
                }
            }
        }
        val sourceReceivers = setOf("sourceSets", "getSourceSets")
        val directoryMethods = setOf("srcDir", "srcDirs", "setSrcDirs", "setSrcDir")
        val code = doc.tokens.filterNot { it.isTrivia || it.text.isBlank() }
        for ((i, token) in code.withIndex()) {
            if (token.startOffset in approved) continue
            val name = token.text.trim('`')
            val previous = code.getOrNull(i - 1)?.text
            val member = if (previous in setOf(".", "?.")) {
                token.unquotedLiteralOrNull(dialect) ?: name
            } else name
            // Once a receiver escapes into a variable, argument or closure we cannot
            // prove what will mutate it. Account for the reference at its origin.
            val lookup = (previous == "[" && code.getOrNull(i - 2)?.text == "project") ||
                (previous == "(" && code.getOrNull(i - 2)?.text in setOf("property", "findProperty", "getByName"))
            require(member !in sourceReceivers && !(lookup && token.unquotedLiteralOrNull(dialect) == "sourceSets")) {
                "Unproven Gradle source set reference"
            }
            for (span in token.interpolations) {
                val expression = GradleDslParser.lex(span.slice(script).drop(1), dialect).first
                require(expression.none { it.text.trim('`') in sourceReceivers }) { "Source set in interpolation" }
            }
            if (member !in directoryMethods) continue
            // A local binding and a read of the existing directories do not add roots.
            val next = code.getOrNull(i + 1)?.text
            if (previous in setOf("def", "val", "var") && next == "=") continue
            if (next in setOf(null, ")", ",", ";", "}") && (member == "srcDirs" || previous != ".")) continue
            throw IllegalArgumentException("Unsupported Gradle source directory declaration")
        }
    }

    private fun uniqueResource(roots: List<Path>, name: String): Path? {
        val files = roots.map { ProjectFileJournal.child(it, name) }.distinct().filter { it.isRegularFile() }
        require(files.size <= 1) { "Ambiguous resource ownership" }
        return files.singleOrNull()
    }

    fun parseProperties(projectDir: Path, inputs: ProjectFileJournal = ProjectFileJournal(projectDir)): Map<String, String> {
        val f = ProjectFileJournal.child(projectDir, "gradle.properties")
        if (!f.isRegularFile()) return emptyMap()
        val out = linkedMapOf<String, String>()
        for (raw in inputs.readText(f).lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':')
            if (eq <= 0) continue
            out[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
        }
        return out
    }

    fun inspect(projectDir: Path, inputs: ProjectFileJournal = ProjectFileJournal(projectDir)): ProjectInfo {
        require(inputs.root == projectDir.toAbsolutePath().normalize())
        val root = projectDir.toAbsolutePath().normalize()
        val groovyFile = ProjectFileJournal.child(root, "build.gradle")
        val ktsFile = ProjectFileJournal.child(root, "build.gradle.kts")
        val buildFile = when {
            groovyFile.isRegularFile() -> groovyFile
            ktsFile.isRegularFile() -> ktsFile
            else -> null
        }
        val buildText = buildFile?.let(inputs::readText)
        val isKotlinDsl = buildFile?.fileName?.toString() == "build.gradle.kts"

        val javaRels = linkedSetOf("src/main/java")
        val resRels = linkedSetOf("src/main/resources")
        for (cand in listOf("src/client/java")) {
            if (ProjectFileJournal.child(root, cand).isDirectory()) javaRels.add(cand)
        }
        for (cand in listOf("src/client/resources")) {
            if (ProjectFileJournal.child(root, cand).isDirectory()) resRels.add(cand)
        }
        if (buildFile != null && buildText != null) {
            try {
                sourceDirs(buildText, GradleDslDialect.fromFileName(buildFile.fileName.toString()), javaRels, resRels)
            } catch (invalid: IllegalArgumentException) {
                throw UnsupportedRoots(buildFile, invalid)
            }
        }
        val javaRoots = javaRels.map { ProjectFileJournal.child(root, it) }.filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/java")) }
        val resRoots = resRels.map { ProjectFileJournal.child(root, it) }.filter { it.isDirectory() }
            .ifEmpty { listOf(root.resolve("src/main/resources")) }

        val fmj = uniqueResource(resRoots, "fabric.mod.json")
        var modId: String? = null
        val mixins = mutableListOf<MixinDeclaration>()
        if (fmj != null) {
            val obj = Json.parseToJsonElement(inputs.readText(fmj)).jsonObject
            modId = obj["id"]?.jsonPrimitive?.content
            val arr = obj["mixins"] as? JsonArray
            if (arr != null) {
                for (el in arr) {
                    val (cfgName, env) = when (el) {
                        is JsonPrimitive -> el.also { require(it.isString) }.content to "*"
                        is JsonObject -> requireNotNull(el["config"]?.jsonPrimitive?.takeIf { it.isString }?.content) to
                            (el["environment"]?.jsonPrimitive?.content ?: "*")
                        else -> throw IllegalArgumentException("Invalid mixin path")
                    }
                    val cfgPath = uniqueResource(resRoots, cfgName)
                    val cfgObj = cfgPath?.let { p ->
                        Json.parseToJsonElement(inputs.readText(p)).jsonObject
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
            properties = parseProperties(root, inputs),
            buildGradleFile = buildFile,
            buildGradleText = buildText,
            isKotlinDsl = isKotlinDsl,
        )
    }

    fun isFabricProject(projectDir: Path): Boolean {
        val root = projectDir.toAbsolutePath().normalize()
        if (!ProjectFileJournal.child(root, "build.gradle").isRegularFile() && !ProjectFileJournal.child(root, "build.gradle.kts").isRegularFile()) {
            return false
        }
        // Keep an unprovable layout visible to the passes so they can report a refusal.
        val info = try { inspect(root) } catch (_: UnsupportedRoots) { return true }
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
