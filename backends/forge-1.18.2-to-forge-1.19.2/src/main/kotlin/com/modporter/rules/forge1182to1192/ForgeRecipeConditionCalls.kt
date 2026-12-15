package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Preserve the original short-overload delegation, not the implementation of a condition. */
internal class ForgeRecipeConditionCalls private constructor(
    private val output: ForwardOutput,
) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ProjectCopy.PortOutput, claimed: Boolean): ForgeRecipeConditionCalls? =
            select(context, ForwardOutput(output), claimed)

        @JvmSynthetic
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeRecipeConditionCalls? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeRecipeConditionCalls(output)
        }
    }

    override val name = "Forge recipe condition callers"
    override val order = 26
    private val rule = "forge-recipe-conditions-empty-context"
    override val registeredRuleIds = setOf(rule)
    private val helper = "net.minecraftforge.common.crafting.CraftingHelper"
    private val condition = "net.minecraftforge.common.crafting.conditions.ICondition"
    private val stock = setOf(helper, condition, "com.google.gson.JsonArray", "com.google.gson.JsonObject", "java.lang.String")
    private val reserved = stock.mapTo(mutableSetOf()) { it.substringAfterLast('.') }

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val roots = listOf("src", "src/main", "src/main/java").map { project.resolve(it) }
        val java = roots.last()
        if (roots.any(Files::isSymbolicLink)) return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val owners by lazy { sourceDeclaredOwners(project, java)?.mapTo(mutableSetOf()) { it.javaLookupKey() } }
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (helper !in text || condition !in text || "processConditions" !in text) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    skipped += "${project.relativize(file)}: invalid recipe condition source"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }
                if (helper !in imports || condition !in imports) continue
                val legacy = unit.findAll(MethodDeclaration::class.java).flatMap { method ->
                    method.findAll(MethodCallExpr::class.java).filter { shortCandidate(it, method) }
                }
                if (legacy.isEmpty()) continue
                val edits = plan(unit, legacy, owners, file, text)
                if (edits == null) {
                    skipped += "${project.relativize(file)}: unproved legacy recipe condition caller group"
                    continue
                }
                if (apply) {
                    val revised = StringBuilder(text)
                    for ((at, change) in edits.toSortedMap(reverseOrder()))
                        revised.replace(at, at + change.before.length, change.after)
                    output.writeString(file, revised.toString())
                }
                changes += edits.toSortedMap().values
            }
        }
        return PassResult(name, changes, skipped = skipped, acceptedMatches = changes.map { it.ruleId })
    }

    private fun helperCall(call: MethodCallExpr) =
        call.nameAsString == "processConditions" && (call.scope.orElse(null) as? NameExpr)?.nameAsString == "CraftingHelper"

    // Two arguments can also mean the already-native (JsonArray, IContext) call.
    private fun shortCandidate(call: MethodCallExpr, method: MethodDeclaration): Boolean {
        if (!helperCall(call)) return false
        if (call.arguments.size == 1) return true
        if (call.arguments.size != 2) return false
        if (call.arguments[1] is StringLiteralExpr) return true
        val first = call.arguments[0] as? NameExpr ?: return false
        return method.parameters.any {
            it.nameAsString == first.nameAsString && (it.type as? ClassOrInterfaceType)?.nameAsString == "JsonObject"
        }
    }

    private fun nativeEmpty(expression: Expression): Boolean {
        val field = expression as? FieldAccessExpr ?: return false
        val context = field.scope as? FieldAccessExpr ?: return false
        return field.nameAsString == "EMPTY" && !field.typeArguments.isPresent &&
            context.nameAsString == "IContext" && !context.typeArguments.isPresent &&
            (context.scope as? NameExpr)?.nameAsString == "ICondition"
    }

    private fun matches(call: MethodCallExpr, parameters: Map<String, String>, explicit: Boolean): Boolean {
        if (!helperCall(call) || call.typeArguments.isPresent) return false
        val args = call.arguments
        if (explicit && (args.isEmpty() || !nativeEmpty(args.last()))) return false
        val first = args.firstOrNull() as? NameExpr ?: return false
        return when (args.size - (if (explicit) 1 else 0)) {
            1 -> parameters[first.nameAsString] == "JsonArray"
            2 -> {
                val key = args[1]
                parameters[first.nameAsString] == "JsonObject" && (key is StringLiteralExpr ||
                    key is NameExpr && parameters[key.nameAsString] == "String")
            }
            else -> false
        }
    }

    private fun plan(
        unit: CompilationUnit, legacy: List<MethodCallExpr>, owners: Set<String>?, file: Path, text: String,
    ): Map<Int, Change>? {
        if (owners == null || text.any { Character.isSurrogate(it) } ||
            !unambiguousRoot(unit, text, owners, "net", true) ||
            stock.any { sourceOwnsQualifiedType(owners, it) } || unit.findAll(AnnotationExpr::class.java).isNotEmpty()) return null
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString.orEmpty()
        val localString = if (pkg.isEmpty()) "String" else "$pkg.String"
        if (localString.javaLookupKey() in owners) return null
        val imports = mutableSetOf<String>()
        for (entry in unit.imports) {
            if (entry.isStatic || entry.isAsterisk || entry.nameAsString !in stock ||
                !imports.add(entry.name.identifier)) return null
        }
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || owner.typeParameters.isNotEmpty() || owner.nameAsString.javaLookupKey() in reserved ||
            owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty() || owner.members.size > legacy.size) return null
        val pending = java.util.IdentityHashMap<MethodCallExpr, Boolean>()
        for (site in legacy) if (pending.put(site, true) != null) return null
        val offsets = mutableListOf(0)
        text.forEachIndexed { i, c -> if (c == '\n') offsets += i + 1 }
        val edits = mutableMapOf<Int, Change>()
        for (member in owner.members) {
            val method = member as? MethodDeclaration ?: return null
            val result = method.type as? PrimitiveType ?: return null
            if (!method.isPublic || !method.isStatic || result.type != PrimitiveType.Primitive.BOOLEAN ||
                method.typeParameters.isNotEmpty() || method.receiverParameter.isPresent ||
                method.thrownExceptions.isNotEmpty()) return null
            val parameters = mutableMapOf<String, String>()
            val found = mutableSetOf<String>()
            for (arg in method.parameters) {
                val type = arg.type as? ClassOrInterfaceType ?: return null
                val key = arg.nameAsString.javaLookupKey()
                if (arg.isVarArgs || type.typeArguments.isPresent || type.scope.isPresent || arg.nameAsString != key ||
                    key in reserved || !found.add(key)) return null
                val simple = type.nameAsString
                if (simple != "String" && (simple !in imports || simple !in setOf("JsonArray", "JsonObject"))) return null
                parameters[arg.nameAsString] = simple
            }
            val body = method.body.orElse(null)?.statements ?: return null
            if (body.size == 2) {
                // Every path after this exact early return completed the native EMPTY call.
                val guard = body[0] as? IfStmt ?: return null
                if (guard.elseStmt.isPresent) return null
                val negated = guard.condition as? UnaryExpr ?: return null
                if (negated.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT) return null
                val first = negated.expression as? MethodCallExpr ?: return null
                if (!matches(first, parameters, true)) return null
                val branch = guard.thenStmt
                val stop = (if (branch is BlockStmt) branch.statements.singleOrNull() else branch) as? ReturnStmt
                    ?: return null
                val stopped = stop.expression.orElse(null) as? BooleanLiteralExpr ?: return null
                if (stopped.value) return null
                val next = (body[1] as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: return null
                if (!matches(next, parameters, false) || pending.remove(next) == null) return null
                continue
            }
            val stmt = body.singleOrNull() as? ReturnStmt ?: return null
            val expression = stmt.expression.orElse(null) as? BinaryExpr ?: return null
            if (expression.operator != BinaryExpr.Operator.AND && expression.operator != BinaryExpr.Operator.OR) return null
            // Read the left-associated chain, but never rebuild or reorder it.
            // Reaching any short call implies the leading explicit EMPTY call ran.
            var first: Expression = expression
            while (first is BinaryExpr) {
                if (first.operator != expression.operator) return null
                val step = first.right as? MethodCallExpr ?: return null
                if (!matches(step, parameters, false) || pending.remove(step) == null) return null
                first = first.left
            }
            if (first !is MethodCallExpr || !matches(first, parameters, true)) return null
        }
        if (pending.isNotEmpty()) return null
        for (right in legacy) {
            val start = right.begin.orElse(null) ?: return null
            val end = right.end.orElse(null) ?: return null
            val from = (offsets.getOrNull(start.line - 1) ?: return null) + start.column - 1
            val at = (offsets.getOrNull(end.line - 1) ?: return null) + end.column - 1
            if (from < 0 || from >= at || text.getOrNull(at) != ')' || !text.startsWith("CraftingHelper", from) ||
                from in edits) return null
            val before = text.substring(from, at + 1)
            val after = before.dropLast(1) + ", ICondition.IContext.EMPTY)"
            edits[from] = Change(file, start.line, "Preserve the legacy empty recipe condition context",
                before, after, Confidence.HIGH, rule)
        }
        return edits
    }
}
