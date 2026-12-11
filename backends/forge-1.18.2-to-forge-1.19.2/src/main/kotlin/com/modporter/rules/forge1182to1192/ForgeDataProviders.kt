package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Keeps every original scheduled data provider enabled when it reaches the same call site. */
internal class ForgeDataProviders : Pass {
    override val name = "Forge data provider scheduling"
    override val order = 15
    private val generator = "net.minecraft.data.DataGenerator"
    private val oldEvent = "net.minecraftforge.forge.event.lifecycle.GatherDataEvent"
    private val targetEvent = "net.minecraftforge.data.event.GatherDataEvent"

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parts = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = parts.last()
        if (parts.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if ("addProvider" !in text || listOf(generator, oldEvent, targetEvent).none { it in text }) continue
                val result = parser.parse(text)
                if (!result.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    skipped += "${project.relativize(file)}: invalid or unsupported Java"
                    continue
                }
                val unit = result.result.orElseThrow()
                val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
                val types = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                fun importsNative(simple: String, names: Set<String>) = simple !in types &&
                    imports[simple]?.singleOrNull()?.nameAsString in names

                val edits = mutableListOf<Int>()
                for (method in unit.findAll(MethodDeclaration::class.java)) {
                    val body = method.body.orElse(null) ?: continue
                    val shadowed = body.findAll(Parameter::class.java).map { it.nameAsString }.toSet() +
                        body.findAll(VariableDeclarator::class.java).map { it.nameAsString }
                    val generators = method.parameters.filter {
                        !it.isVarArgs && it.typeAsString == "DataGenerator" && importsNative("DataGenerator", setOf(generator))
                    }.map { it.nameAsString }.toSet() - shadowed
                    val events = method.parameters.filter {
                        !it.isVarArgs && it.typeAsString == "GatherDataEvent" &&
                            importsNative("GatherDataEvent", setOf(oldEvent, targetEvent))
                    }.map { it.nameAsString }.toSet() - shadowed
                    fun eventGenerator(scope: MethodCallExpr) =
                        scope.nameAsString == "getGenerator" && scope.arguments.isEmpty() &&
                            scope.typeArguments.isEmpty && (scope.scope.orElse(null) as? NameExpr)?.nameAsString in events
                    val allLocals = body.findAll(VariableDeclarator::class.java)
                    val localAliases = allLocals.mapNotNull { local ->
                        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return@mapNotNull null
                        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return@mapNotNull null
                        val initializer = local.initializer.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
                        if (local.typeAsString != "DataGenerator" || !importsNative("DataGenerator", setOf(generator)) ||
                            statement.parentNode.orElse(null) !== body || !eventGenerator(initializer) ||
                            allLocals.count { it.nameAsString == local.nameAsString } != 1 ||
                            body.findAll(Parameter::class.java).any { it.nameAsString == local.nameAsString })
                            return@mapNotNull null
                        local.nameAsString to local.end.orElseThrow()
                    }.toMap()
                    if (generators.isEmpty() && events.isEmpty() && localAliases.isEmpty()) continue
                    for (call in body.findAll(MethodCallExpr::class.java)) {
                        if (call.nameAsString != "addProvider" || call.arguments.size != 1 || call.typeArguments.isPresent ||
                            call.parentNode.orElse(null) !is ExpressionStmt ||
                            call.findAncestor(MethodDeclaration::class.java).orElse(null) !== method) continue
                        val scope = call.scope.orElse(null)
                        if (scope is NameExpr && scope.nameAsString in generators) {
                            skipped += "${project.relativize(file)}:${call.begin.orElseThrow().line}: open DataGenerator parameter may override historical addProvider"
                            continue
                        }
                        val native = (scope is NameExpr &&
                            localAliases[scope.nameAsString]?.let { scope.begin.orElseThrow() > it } == true) ||
                            (scope is MethodCallExpr && eventGenerator(scope))
                        if (!native) continue
                        val position = call.arguments.single().begin.orElseThrow()
                        var lineStart = 0
                        repeat(position.line - 1) { lineStart = text.indexOf('\n', lineStart) + 1 }
                        edits += lineStart + position.column - 1
                        changes += Change(file, position.line, "Preserve unconditional scheduling at the original call site",
                            "addProvider(provider)", "addProvider(true, provider)", Confidence.MEDIUM, "forge-data-provider-enabled")
                    }
                }
                if (apply && edits.isNotEmpty()) Files.writeString(file, edits.sortedDescending().fold(text) { source, at ->
                    source.replaceRange(at, at, "true, ")
                })
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }
}

internal class ForgeOriginalDataProviderReview(private val property: String) : com.modporter.core.pipeline.ProjectScopedPass {
    private val rule = "forge-data-provider-typed-schedule-review"
    override val name = "Forge original data-provider scheduling review"
    override val order = -1
    // Structured refusals count as errors for review, but must not skip later existing passes.
    override val abortOnErrors = false
    override val registeredRuleIds: Set<String> = setOf(rule)
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path): PassResult = review(projectDir)
    override fun apply(projectDir: Path): PassResult = review(projectDir)

    private fun review(project: Path): PassResult {
        val old = project.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(old, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val fields = property.split('\t')
        if (fields.size != 3 || !fields[0].matches(Regex("[0-9a-f]{64}")))
            return fail("Invalid explicit historical data-provider SDK evidence")
        return try {
            val result = TypedGatherDataSchedulingProfile(Path.of(fields[1]), fields[0], Path.of(fields[2])).inspect(old)
            val details = result.map {
                val file = old.resolve(it.path()).normalize()
                require(file.startsWith(old))
                val why = when (it.reason()) {
                    "HOLD_GENERATOR_REASSIGNED" -> "Generator alias is reassigned"
                    "HOLD_PROVIDER_NAME_NOT_CLOSED" -> "Exact provider name purity and stability not proved"
                    "HOLD_REQUIRE_ACTUAL_STOCK_CALLBACK" -> "Native Forge MOD-bus producer source path not proved"
                    "HOLD_MULTIPLE_FORGE_MOD_BUS_SOURCE_EDGES" -> "Multiple Forge MOD-bus source edges require ordering review"
                    "HOLD_NOT_STATEMENT" -> "Scheduling is not an original standalone statement"
                    "HOLD_NATIVE_NAME_TIMING_AND_UNPROVED_GENERATOR_COHORT" ->
                        "Provider-name and MOD-bus source proof found; native 43.5 asks for names earlier and the exact single-generator cohort is not proved"
                    else -> throw IllegalStateException("Unexpected historical scheduling finding")
                }
                com.modporter.core.pipeline.RuleRefusal(rule, file, it.line(), why)
            }
            val notes = if (result.isEmpty()) emptyList() else listOf(
                com.modporter.core.pipeline.ReportNote(name,
                    "Reviewed " + result.size + " typed old var or fully qualified generator scheduling site(s); " +
                    result.count { it.busProof().isNotEmpty() } + " have a source-proved Forge MOD-bus edge and " +
                    result.count { it.nameProof().isNotEmpty() } + " have stable name-source evidence. " +
                    "This diagnostic applies no edits; it does not certify provider caching, merging, or mod acceptance.")
            )
            PassResult(name, emptyList(), refusals = details, notes = notes)
        } catch (ex: Exception) {
            fail(ex.message ?: "Historical data-provider source review failed")
        }
    }
    private fun fail(reason: String) = PassResult(name, emptyList(), errors = listOf(reason))
}
