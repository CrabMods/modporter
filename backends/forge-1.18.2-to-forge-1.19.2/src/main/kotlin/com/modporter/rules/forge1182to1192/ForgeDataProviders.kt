package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Keeps every original scheduled data provider enabled when it reaches the same call site. */
internal class ForgeDataProviders : Pass {
    private var output = ProjectCopy.PortOutput()

    @JvmSynthetic
    internal fun forOutput(files: ProjectCopy.PortOutput) = also { it.output = files }

    override val name = "Forge data provider scheduling"
    override val order = 15
    private val enabledRule = "forge-data-provider-enabled"
    override val registeredRuleIds = setOf(enabledRule)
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
        val providerNames = DataProviderNameRisk()
        val callbackUses = mutableSetOf<String>()
        val authoredOwners by lazy {
            sourceOwnersWithCallbackUses(project, java, providerNames, callbackUses)
                ?.mapTo(mutableSetOf()) { it.javaLookupKey() }
        }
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

                fun generatorType(spelling: String) = spelling == generator ||
                    spelling == "DataGenerator" && importsNative("DataGenerator", setOf(generator))
                val qualifiedGenerator = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                    .any { it.nameWithScope == generator }
                val edits = mutableListOf<Int>()
                // Javac ignores some code points in identifiers. A different spelling
                // may hide a receiver assignment or a type that shadows a native import.
                // Compare only to refuse; keep the original syntax for all positive checks and offsets.
                val alternateNames by lazy {
                    unit.findAll(SimpleName::class.java).mapNotNull { name ->
                        name.identifier.javaLookupKey().takeIf { it != name.identifier }
                    }.toSet()
                }
                val stableEscapes by lazy { ForgeJavaLexicalLayout.stableEscapeLayout(text, unit) }
                val unstableProviderName by lazy { providerNames.holds(unit) }
                val holdGather by lazy { unverifiedGatherDelivery(unit, text, authoredOwners, callbackUses) }
                var deliveryReported = false
                for (method in unit.findAll(MethodDeclaration::class.java)) {
                    val body = method.body.orElse(null) ?: continue
                    val shadowed = body.findAll(Parameter::class.java).map { it.nameAsString }.toSet() +
                        body.findAll(VariableDeclarator::class.java).map { it.nameAsString }
                    val generators = method.parameters.filter {
                        !it.isVarArgs && generatorType(it.typeAsString)
                    }.map { it.nameAsString }.toSet() - shadowed
                    val events = method.parameters.filter {
                        !it.isVarArgs && it.typeAsString == "GatherDataEvent" &&
                            importsNative("GatherDataEvent", setOf(oldEvent, targetEvent))
                    }.map { it.nameAsString }.toSet() - shadowed
                    fun eventOwner(scope: MethodCallExpr): String? =
                        (scope.scope.orElse(null) as? NameExpr)?.nameAsString?.takeIf {
                            it in events && scope.nameAsString == "getGenerator" && scope.arguments.isEmpty() &&
                                scope.typeArguments.isEmpty
                        }

                    // A nested executable can bind the same spelling to a different declaration.
                    // Anonymous-class constructor arguments are evaluated here, not in that class body.
                    fun isOwnExecutable(node: Node): Boolean {
                        var leaf: Node = node
                        while (leaf !== body) {
                            val parent = leaf.parentNode.orElse(null) ?: return false
                            if (parent is MethodDeclaration || parent is LambdaExpr || parent is TypeDeclaration<*> ||
                                (parent is ObjectCreationExpr && parent.anonymousClassBody.orElse(null)?.any { it === leaf } == true))
                                return false
                            leaf = parent
                        }
                        return true
                    }
                    val writes = body.findAll(AssignExpr::class.java).mapNotNull { write ->
                        if (!isOwnExecutable(write)) return@mapNotNull null
                        var target = write.target
                        while (target is EnclosedExpr) target = target.inner
                        val name = (target as? NameExpr)?.nameAsString ?: return@mapNotNull null
                        name to write.begin.orElseThrow()
                    }
                    val allLocals = body.findAll(VariableDeclarator::class.java)
                    val localAliases = allLocals.mapNotNull { local ->
                        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return@mapNotNull null
                        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return@mapNotNull null
                        val initializer = local.initializer.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
                        val owner = eventOwner(initializer) ?: return@mapNotNull null
                        if ((!generatorType(local.typeAsString) && !local.type.isVarType) ||
                            statement.parentNode.orElse(null) !== body ||
                            allLocals.count { it.nameAsString == local.nameAsString } != 1 ||
                            body.findAll(Parameter::class.java).any { it.nameAsString == local.nameAsString })
                            return@mapNotNull null
                        local.nameAsString to (local.end.orElseThrow() to owner)
                    }.toMap()
                    if (generators.isEmpty() && events.isEmpty() && localAliases.isEmpty()) continue
                    fun exactCondition(guard: IfStmt, alias: String, op: BinaryExpr.Operator): Boolean {
                        val declaredAt = localAliases[alias]?.first
                        if (declaredAt != null && guard.begin.orElseThrow() <= declaredAt) return false
                        var test = guard.condition
                        while (test is EnclosedExpr) test = test.inner
                        val condition = test as? BinaryExpr ?: return false
                        if (condition.operator != op) return false
                        // For a direct parameter the true arm of equality proves the same
                        // receiver either way. Inspect the original operands, never reorder them.
                        val classFirst = op == BinaryExpr.Operator.EQUALS && declaredAt == null &&
                            condition.left is ClassExpr
                        val type = (if (classFirst) condition.left else condition.right) as? ClassExpr ?: return false
                        val instance = (if (classFirst) condition.right else condition.left) as? MethodCallExpr ?: return false
                        return generatorType(type.type.asString()) &&
                            instance.nameAsString == "getClass" && instance.typeArguments.isEmpty &&
                            instance.arguments.isEmpty() && (instance.scope.orElse(null) as? NameExpr)?.nameAsString == alias
                    }
                    fun explicitlyExactGenerator(call: MethodCallExpr, alias: String): Boolean {
                        // The original author, not ModPorter, must already exclude subclasses.
                        // Only a dominating exact arm or an earlier direct method-body return
                        // can prove the receiver. Never use a guard from a sibling branch.
                        var leaf: Node = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
                        while (leaf !== body) {
                            val parent = leaf.parentNode.orElse(null) ?: return false
                            if (parent is IfStmt && parent.thenStmt === leaf &&
                                exactCondition(parent, alias, BinaryExpr.Operator.EQUALS)) return true
                            // Only a direct parameter, not a GatherDataEvent alias, takes this path.
                            if (parent is IfStmt && parent.elseStmt.orElse(null) === leaf &&
                                localAliases[alias] == null &&
                                exactCondition(parent, alias, BinaryExpr.Operator.NOT_EQUALS)) return true
                            if (parent === body) {
                                return body.statements.takeWhile { it !== leaf }.any { prior ->
                                    if (prior !is IfStmt || prior.elseStmt.isPresent ||
                                        !exactCondition(prior, alias, BinaryExpr.Operator.NOT_EQUALS)) return@any false
                                    val then = prior.thenStmt
                                    val exit = if (then is BlockStmt) then.statements.singleOrNull() else then
                                    exit is ReturnStmt && !exit.expression.isPresent
                                }
                            }
                            leaf = parent
                        }
                        return false
                    }
                    for (call in body.findAll(MethodCallExpr::class.java)) {
                        if (call.nameAsString != "addProvider" || call.arguments.size != 1 || call.typeArguments.isPresent ||
                            call.parentNode.orElse(null) !is ExpressionStmt ||
                            !isOwnExecutable(call)) continue
                        val scope = call.scope.orElse(null)
                        val localName = (scope as? NameExpr)?.nameAsString
                        val parameter = localName != null && localName in generators
                        val alias = localName?.let { localAliases[it] }?.takeIf { scope.begin.orElseThrow() > it.first }
                        val visibleEvent = (scope as? MethodCallExpr)?.let(::eventOwner)
                        if (!parameter && alias == null && visibleEvent == null) continue
                        val unstable = when {
                            parameter -> writes.any { (name, _) -> name == localName }
                            alias != null -> writes.any { (name, at) ->
                                (name == localName && at > alias.first) || (name == alias.second && at < alias.first)
                            }
                            else -> writes.any { (name, _) -> name == visibleEvent }
                        }
                        if (unstable) {
                            skipped += "${project.relativize(file)}:${call.begin.orElseThrow().line}: data-generator receiver reassigned before a stock binding can be established"
                            continue
                        }
                        // Repeating event.getGenerator() would not prove object identity.
                        if ((!parameter && alias == null) || localName == null || !explicitlyExactGenerator(call, localName)) {
                            val kind = if (parameter) "DataGenerator parameter" else "GatherDataEvent generator"
                            skipped += "${project.relativize(file)}:${call.begin.orElseThrow().line}: open $kind may override historical addProvider"
                            continue
                        }
                        val owners = authoredOwners
                        if (owners == null || !stableEscapes || "DataGenerator" in alternateNames ||
                            localName.javaLookupKey() in alternateNames ||
                            (alias != null && ("GatherDataEvent" in alternateNames ||
                                alias.second.javaLookupKey() in alternateNames)) ||
                            sourceOwnsQualifiedType(owners, generator) ||
                            (alias != null && (sourceOwnsQualifiedType(owners, oldEvent) ||
                                sourceOwnsQualifiedType(owners, targetEvent))) ||
                            hasUnprovedInheritedQualifier(call) ||
                            (qualifiedGenerator && !unambiguousRoot(unit, text, owners, "net", true))) {
                            skipped += "${project.relativize(file)}:${call.begin.orElseThrow().line}: data-generator source owner is not proved stock"
                            continue
                        }
                        if (unstableProviderName) {
                            skipped += "${project.relativize(file)}:${call.begin.orElseThrow().line}: " +
                                "43.x can read an authored provider getName earlier; scheduling group unchanged"
                            continue
                        }
                        if (alias != null && holdGather) {
                            if (!deliveryReported) {
                                skipped += "${project.relativize(file)}: unverified canceled-event delivery for GatherDataEvent; alias scheduling unchanged"
                                deliveryReported = true
                            }
                            continue
                        }
                        val position = call.arguments.single().begin.orElseThrow()
                        var lineStart = 0
                        repeat(position.line - 1) { lineStart = text.indexOf('\n', lineStart) + 1 }
                        edits += lineStart + position.column - 1
                        changes += Change(file, position.line, "Preserve unconditional scheduling at the original call site",
                            "addProvider(provider)", "addProvider(true, provider)", Confidence.MEDIUM, enabledRule)
                    }
                }
                if (apply && edits.isNotEmpty()) output.writeString(file, edits.sortedDescending().fold(text) { source, at ->
                    source.replaceRange(at, at, "true, ")
                })
            }
        }
        return PassResult(name, changes, skipped = skipped, acceptedMatches = changes.map { it.ruleId })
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
