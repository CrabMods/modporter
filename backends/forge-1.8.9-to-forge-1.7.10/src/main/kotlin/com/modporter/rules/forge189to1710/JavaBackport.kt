package com.modporter.rules.forge189to1710

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.platforms.SourceMask

internal const val MOD = "net.minecraftforge.fml.common.Mod"
internal const val OLD_MOD = "cpw.mods.fml.common.Mod"

internal object JavaBackport {
    fun rewrite(source: String): Rewrite {
        requireInput(!Regex("""\\u+[0-9a-fA-F]{4}""").containsMatchIn(source)) { "Unicode escapes need lexical resolution" }
        val parser = JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val result = parser.parse(source)
        requireInput(result.isSuccessful) { "Invalid Java 8 source" }
        val plan = JavaPlan(result.result.orElseThrow(), source)
        plan.checkOwners()
        plan.mod()
        plan.worldPositions()
        plan.directions()
        val rewrite = plan.finish()
        requireInput(rewrite.edits.isEmpty() || parser.parse(rewrite.text).isSuccessful) { "Generated Java did not parse" }
        return rewrite
    }
}

internal val Node.parent: Node? get() = parentNode.orElse(null)

internal tailrec fun Expression.unwrapped(): Expression = if (this is EnclosedExpr) inner.unwrapped() else this

/** Look outwards from this use. A declaration in another method or sibling block has no bearing here. */
internal fun Expression.declaredType(): String? {
    val expr = unwrapped()
    val name = when (expr) {
        is NameExpr -> expr.nameAsString
        is FieldAccessExpr -> {
            val owner = expr.scope.unwrapped() as? ThisExpr ?: return null
            if (owner.typeName.isPresent) return null
            expr.nameAsString
        }
        is CastExpr -> return expr.type.toString()
        is ObjectCreationExpr -> return expr.type.toString()
        is TypeExpr -> return expr.type.toString()
        else -> return null
    }
    fun local(expressions: Iterable<Expression>): String? = expressions.filterIsInstance<VariableDeclarationExpr>()
        .flatMap { it.variables }.lastOrNull { it.nameAsString == name && it.begin.get() < expr.begin.get() }?.typeAsString
    var child: Node = expr
    for (scope in generateSequence(expr.parent) { it.parent }) {
        if (scope is TypeDeclaration<*>) {
            return scope.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == name }?.typeAsString
        }
        if (scope is ObjectCreationExpr && scope.anonymousClassBody.isPresent) return null
        if (expr is NameExpr) {
            val type = when (scope) {
                is BlockStmt -> local(scope.statements.filterIsInstance<ExpressionStmt>().map { it.expression })
                is ForStmt -> local(scope.initialization)
                is ForEachStmt -> if (child === scope.body) local(listOf(scope.variable)) else null
                is TryStmt -> if (child === scope.tryBlock) local(scope.resources) else null
                is CatchClause -> scope.parameter.takeIf { it.nameAsString == name }?.typeAsString
                is LambdaExpr -> scope.parameters.singleOrNull { it.nameAsString == name }?.typeAsString
                is CallableDeclaration<*> -> scope.parameters.singleOrNull { it.nameAsString == name }?.typeAsString
                else -> null
            }
            if (type != null) return type.takeIf { it.isNotBlank() }
        }
        child = scope
    }
    return null
}

internal class JavaPlan(val unit: CompilationUnit, private val source: String) {
    private val keyInput = unit.imports.any { it.nameAsString in setOf(INPUT, TICK) }
    private val owners = setOf(WORLD, BLOCK, BLOCKS, POSITION, STATE, FACING, DIRECTION, MOD) +
        if (keyInput) clientFmlImports + setOf(FORGE, CLIENT, PLAYER, KEY_BINDING, GAME_SETTINGS, RENDER_OVERLAY) else emptySet()
    private val code = SourceMask.mask(source).filterNot { it.isWhitespace() }
    private val imports = unit.imports.filterNot { it.isStatic || it.isAsterisk }.map { it.nameAsString }
    private val definitions = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
        unit.findAll(TypeParameter::class.java).map { it.nameAsString }
    private val bindings = unit.findAll(Parameter::class.java).map { it.nameAsString } +
        unit.findAll(VariableDeclarator::class.java).map { it.nameAsString }
    private val edits = mutableListOf<Pair<IntRange, Edit>>()
    private val starts = listOf(0) + Regex("""\r\n?|\n""").findAll(source).map { it.range.last + 1 }.toList()
    private val reserved = unit.findAll(SimpleName::class.java).map { it.identifier }.toMutableSet()

    fun exact(text: String, owner: String): Boolean =
        text == owner || (text == owner.substringAfterLast('.') && owner in imports)

    fun references(owner: String): Boolean = owner in imports || owner in code

    fun checkOwners() {
        val names = owners.map { it.substringAfterLast('.') }.toSet()
        requireInput(unit.imports.none { it.isAsterisk && (it.nameAsString.startsWith("net.minecraft") ||
            owners.any { owner -> owner.startsWith(it.nameAsString + ".") }) }) { "Ambiguous Minecraft wildcard import" }
        requireInput(unit.imports.none { it.isStatic && (it.nameAsString.substringAfterLast('.') in names ||
            owners.any { owner -> it.nameAsString.startsWith("$owner.") }) }) { "Unsupported static owner" }
        requireInput(unit.packageDeclaration.map { !it.nameAsString.startsWith("net.minecraft") }.orElse(true)) {
            "Project source shadows an SDK namespace"
        }
        val relevant = imports.any { it in owners } || owners.any { it in code }
        if (relevant) {
            requireInput(unit.imports.none { it.isAsterisk }) { "Wildcard imports obscure owner proof" }
            requireInput(imports.map { it.substringAfterLast('.') }.distinct().size == imports.size) { "Conflicting imports" }
            requireInput((definitions + bindings).none { it in names || it == "net" }) { "Shadowed API name" }
            requireInput(imports.none { it.endsWith(".net") || it.substringAfterLast('.') in names && it !in owners }) {
                "Conflicting API name"
            }
        }
        requireInput(unit.imports.none { it.nameAsString.startsWith("net.minecraftforge.fml.") &&
            it.nameAsString != MOD && !(keyInput && it.nameAsString in clientFmlImports) }) {
            "Unreviewed FML import"
        }
        requireInput(!keyInput || MOD in imports) { "Key listeners require an explicit @Mod owner" }
    }

    fun fail(node: Node, rule: Rule, why: String): Nothing =
        throw Unsupported(rule, node.begin.orElseThrow().line, why)

    fun fresh(name: String, node: Node, rule: Rule): String {
        if (!reserved.add(name)) fail(node, rule, "Generated local would shadow $name")
        return name
    }

    private fun range(node: Node): IntRange {
        val r = node.range.orElseThrow()
        return (starts[r.begin.line - 1] + r.begin.column - 1)..(starts[r.end.line - 1] + r.end.column - 1)
    }

    fun covered(node: Node): Boolean {
        val r = range(node)
        return edits.any { (span, _) -> r.first >= span.first && r.last <= span.last }
    }

    fun replace(node: Node, after: String, rule: Rule) {
        if (node is MethodCallExpr && !after.endsWith(')') && (node.parent is ExpressionStmt ||
                (node.parent as? ForStmt)?.let { loop ->
                    (loop.initialization + loop.update).any { it === node }
                } == true)) fail(node, rule, "A field read cannot replace a statement expression")
        val span = range(node)
        val before = source.substring(span)
        if ("//" in before || "/*" in before) fail(node, rule, "Edit would lose a comment")
        if (edits.any { (other, _) -> other.first <= span.last && span.first <= other.last })
            fail(node, rule, "Overlapping Java rewrites")
        edits += span to Edit(rule, node.begin.orElseThrow().line, before, after)
    }

    /** Only a direct method of an ordinary top-level class has a proven lexical environment. */
    fun method(node: Node, rule: Rule): MethodDeclaration {
        val path = generateSequence(node.parent) { it.parent }.toList()
        val method = path.filterIsInstance<MethodDeclaration>().firstOrNull()
            ?: fail(node, rule, "Missing method scope")
        val type = method.parent as? ClassOrInterfaceDeclaration
        if (type == null || type.parent !== unit || type.isInterface || type.extendedTypes.isNotEmpty() ||
            type.implementedTypes.isNotEmpty() || path.takeWhile { it !== method }.any {
                it is LambdaExpr || it is TypeDeclaration<*> || it is ObjectCreationExpr && it.anonymousClassBody.isPresent
            }) fail(node, rule, "Unproven nested, inherited or captured binding")
        return method
    }

    fun parameter(node: Node, name: String, type: String, rule: Rule): Boolean {
        val method = method(node, rule)
        val param = method.parameters.singleOrNull { it.nameAsString == name } ?: return false
        return !param.isVarArgs && exact(param.typeAsString, type) &&
            method.findAll(Parameter::class.java).count { it.nameAsString == name } == 1 &&
            method.findAll(VariableDeclarator::class.java).none { it.nameAsString == name }
    }

    /** A single direct local, with every occurrence checked in this method by identity. */
    fun local(variable: VariableDeclarator, rule: Rule, consume: (ExpressionStmt, List<NameExpr>) -> Unit) {
        val method = method(variable, rule)
        val expr = variable.parent as? VariableDeclarationExpr ?: fail(variable, rule, "Expected local variable")
        val stmt = expr.parent as? ExpressionStmt ?: fail(variable, rule, "Not a standalone declaration")
        val block = stmt.parent as? BlockStmt
        val name = variable.nameAsString
        if (block == null || method.body.orElse(null) !== block || expr.variables.size != 1 ||
            expr.annotations.isNotEmpty() || expr.modifiers.any { it.keyword.asString() != "final" } ||
            method.findAll(VariableDeclarator::class.java).count { it.nameAsString == name } != 1 ||
            method.findAll(Parameter::class.java).any { it.nameAsString == name })
            fail(variable, rule, "Ambiguous local $name")
        val reads = method.findAll(NameExpr::class.java).filter { it.nameAsString == name }
        if (reads.isEmpty() || reads.any { this.method(it, rule) !== method || range(it).first <= range(stmt).last })
            fail(variable, rule, "Unproven use of $name")
        consume(stmt, reads)
    }

    private fun constantStringOn(owner: ClassOrInterfaceDeclaration, expr: Expression): Boolean {
        if (expr.isStringLiteralExpr) return true
        val fieldName = when (expr) {
            is NameExpr -> expr.nameAsString
            is FieldAccessExpr -> if ((expr.scope as? NameExpr)?.nameAsString == owner.nameAsString) expr.nameAsString else return false
            else -> return false
        }
        val fields = owner.fields.filter { f -> f.variables.any { it.nameAsString == fieldName } }
        val field = fields.singleOrNull() ?: return false
        val decl = field.variables.singleOrNull { it.nameAsString == fieldName } ?: return false
        return field.isPublic && field.isStatic && field.isFinal && field.annotations.isEmpty() &&
            decl.typeAsString == "String" && decl.initializer.map { it.isStringLiteralExpr }.orElse(false)
    }

    fun mod() {
        val old = unit.imports.singleOrNull { it.nameAsString == MOD } ?: return
        val annotations = unit.findAll(AnnotationExpr::class.java).filter { it.nameAsString == "Mod" }
        requireInput(annotations.size == 1 && annotations.single().isNormalAnnotationExpr) { "Expected one literal @Mod" }
        val annotation = annotations.single().asNormalAnnotationExpr()
        val owner = annotation.parent as? ClassOrInterfaceDeclaration
        requireInput(owner != null && owner.parent === unit) { "Expected top-level @Mod" }
        val keys = mutableSetOf<String>()
        var clientSideOnly = false
        for (pair in annotation.pairs) {
            val key = pair.nameAsString
            if (!keys.add(key)) fail(pair, Rule.MOD, "Duplicate @Mod attribute: $key")
            when (key) {
                "modid", "name", "version" ->
                    if (!constantStringOn(owner!!, pair.value)) fail(pair, Rule.MOD, "Unsupported @Mod attribute: $key")
                "acceptedMinecraftVersions" -> {
                    if (!pair.value.isStringLiteralExpr || pair.value.asStringLiteralExpr().value != "[1.8.9]")
                        fail(pair, Rule.MOD, "Unproven version range")
                    replace(pair.value, "\"[1.7.10]\"", Rule.MOD)
                }
                "clientSideOnly" -> {
                    if (!keyInput || !pair.value.isBooleanLiteralExpr || !pair.value.asBooleanLiteralExpr().value)
                        fail(pair, Rule.MOD, "Unsupported @Mod attribute: $key")
                    clientSideOnly = true
                    replace(pair, "acceptableRemoteVersions = \"*\"", Rule.MOD)
                }
                else -> fail(pair, Rule.MOD, "Unsupported @Mod attribute: $key")
            }
        }
        requireInput("modid" in keys && unit.findAll(SimpleName::class.java).none { it.identifier == "Mod" } &&
            unit.findAll(AnnotationExpr::class.java).none { it.nameAsString.startsWith("Mod.") &&
                !(keyInput && it.nameAsString == "Mod.EventHandler") }) {
            "Unproven @Mod declaration or extra Mod use"
        }
        if (keyInput) keyListener(clientSideOnly)
        replace(old, "import $OLD_MOD;", Rule.MOD)
    }

    fun finish(): Rewrite {
        val removed = mapOf(POSITION to Rule.POSITION, STATE to Rule.STATE, FACING to Rule.DIRECTION)
        for ((owner, rule) in removed) {
            val simple = owner.substringAfterLast('.')
            val imported = unit.imports.filter { it.nameAsString == owner }
            for (use in unit.findAll(SimpleName::class.java).filter { it.identifier == simple && !covered(it) }) {
                val unrelated = imports.any { it.endsWith(".$simple") && it != owner } || simple in definitions
                if (!unrelated || imported.isNotEmpty() || owner in code) fail(use, rule, "Unsupported $simple use")
            }
            for (entry in imported) replace(entry, "", rule)
        }
        val out = StringBuilder(source)
        for ((r, edit) in edits.sortedByDescending { it.first.first }) out.replace(r.first, r.last + 1, edit.after)
        val text = out.toString()
        val outputCode = SourceMask.mask(text)
        val qualified = outputCode.replace(Regex("""\s*\.\s*"""), ".")
        requireInput(!Regex("""\bnet\.minecraftforge\.fml\b""").containsMatchIn(qualified)) {
            "Unreviewed FML reference"
        }
        requireInput(!Regex("""\bnet\.minecraft\.(?:util\.(?:BlockPos|EnumFacing)|block\.(?:state|properties))\b""")
            .containsMatchIn(qualified)) { "Unsupported nested Minecraft owner or state API" }
        return Rewrite(text, edits.sortedBy { it.first.first }.map { it.second })
    }
}
