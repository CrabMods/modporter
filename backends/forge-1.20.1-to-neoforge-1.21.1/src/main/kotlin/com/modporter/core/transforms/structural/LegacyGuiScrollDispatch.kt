package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.mapping.LegacyMembers
import com.modporter.mapping.TargetMembers

/**
 * A 1.20.1 Screen override receives the old **vertical** value; the existing four-parameter
 * signature migration binds that body to NeoForge's normalized final (Y) parameter. A proven
 * old call into a widget needs only a typed zero as its new horizontal *callee* argument.
 * Never suppress an incoming callback (including pure X), forward the host's X to a legacy
 * callee, combine provider calls, or introduce a fall-through on false.
 *
 * The source-body default is target Y where the 1.21.1 API cannot expose raw input provenance.
 * This does not emulate Forge's macOS raw-X fallback or either loader's host event ordering.
 * Docs: docs/LEGACY_GUI_SCROLL.md.
 */
internal object LegacyGuiScrollDispatch {
    const val RULE_ID = "struct-legacy-gui-scroll-dispatch"
    const val POLICY = "Use target normalized Y as the legacy delta; insert horizontal 0.0D only in proven legacy calls. Existing pure-X dispatch is not suppressed. Forge macOS raw-axis fallback and loader hook ordering are not reproduced."
    private const val NAME = "mouseScrolled"
    private const val GUI = "net.minecraft.client.gui.components.events.GuiEventListener"
    private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
    private const val OLD = "(DDD)Z"
    private const val TARGET = "(DDDD)Z"

    data class Result(val source: String, val changedLines: List<Int>, val unresolvedLines: List<Int>)
    private data class Edit(val offset: Int, val line: Int)

    fun rewrite(source: String, declarations: ProjectSourceDeclarations): Result {
        val unchanged = Result(source, emptyList(), emptyList())
        if (!source.contains(NAME)) return unchanged
        // Escape translation can make JavaParser source positions differ from raw offsets;
        // keep the file unchanged rather than splice at an unverified coordinate.
        if (Regex("""\\u+[0-9a-fA-F]{4}""").containsMatchIn(source)) return unchanged
        if (!LegacyMembers.declaresMethod(GUI, NAME, OLD) || !nativeGui(GUI)) return unchanged
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) return unchanged
        val unit = parsed.result.orElse(null) ?: return unchanged
        if (declarations.declares(GUI) || declarations.declares(SCREEN)) return unchanged
        val starts = buildList {
            add(0)
            source.forEachIndexed { i, c -> if (c == '\n' || c == '\r' && source.getOrNull(i + 1) != '\n') add(i + 1) }
        }

        val edits = mutableListOf<Edit>()
        val unresolved = mutableListOf<Int>()
        for (screen in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            // This slice proves only the actual Screen entry point. Arbitrary derived callbacks,
            // Mixin targets and external toolkit hierarchy keep their original rule coverage.
            val base = screen.extendedTypes.singleOrNull() ?: continue
            val baseName = (declarations.resolve(base, screen) as? ProjectSourceDeclarations.TypeRef.Named)?.name
            if (screen.isInterface || screen.fullyQualifiedName.isEmpty || baseName != SCREEN || !nativeGui(SCREEN)) continue
            val methods = screen.methods.filter { it.nameAsString == NAME }
            val legacy = methods.singleOrNull(::oldCallback) ?: continue
            // Do not add instructions to a method whose target signature may collide.
            if (methods.any { it !== legacy && (it.parameters.size == 4 || it.parameters.any { p -> p.isVarArgs }) }) continue
            val names = legacy.parameters.map { it.nameAsString }
            val body = legacy.body.orElse(null) ?: continue
            val nested = body.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == NAME && it.arguments.size == 3 &&
                    it.scope.orElse(null) is MethodCallExpr &&
                    it.findAncestor(CallableDeclaration::class.java).orElse(null) === legacy &&
                    generateSequence(it.parentNode.orElse(null)) { parent -> parent.parentNode.orElse(null) }
                        .takeWhile { parent -> parent !== legacy }
                        .none { parent -> parent is LambdaExpr || parent is ObjectCreationExpr || parent is ClassOrInterfaceDeclaration }
            }
            for (call in nested) {
                val line = call.name.range.orElse(null)?.begin?.line ?: continue
                val getter = call.scope.orElseThrow().asMethodCallExpr()
                val provider = getter.scope.orElse(null) as? NameExpr
                val branch = directThenReturnBranch(call)
                val sameArguments = call.arguments.map { (it as? NameExpr)?.nameAsString } == names
                val pattern = if (branch != null && provider != null) {
                    positivePatterns(branch.condition).singleOrNull { it.nameAsString == provider.nameAsString }
                } else null
                val widget = pattern?.let { provenWidgetReturn(declarations, it, getter) }
                // The branch must also prove a prior same-bound getter null check. Do not
                // accidentally generalize to negative/ambiguous guards or new callback paths.
                val guarded = branch != null && pattern != null && positiveNullCheck(branch.condition, getter)
                if (!sameArguments || widget == null || !guarded || call.typeArguments.isPresent) {
                    unresolved += line
                    continue
                }
                val second = call.arguments[1] as NameExpr
                val pos = second.range.orElse(null)?.end
                val start = pos?.let { starts.getOrNull(it.line - 1) }
                if (pos == null || start == null) {
                    unresolved += line
                    continue
                }
                val offset = start + pos.column
                val token = second.nameAsString
                if (offset !in token.length..source.length ||
                    source.substring(offset - token.length, offset) != token ||
                    source.getOrNull(offset)?.let { it.isJavaIdentifierPart() } == true) {
                    unresolved += line
                    continue
                }
                edits += Edit(offset, line)
            }
        }
        if (edits.map { it.offset }.distinct().size != edits.size) return unchanged
        var result = source
        for (edit in edits.sortedByDescending { it.offset }) {
            result = result.replaceRange(edit.offset, edit.offset, ", 0.0D")
        }
        return Result(result, edits.map { it.line }.sorted(), unresolved.distinct().sorted())
    }

    private fun oldCallback(method: MethodDeclaration): Boolean =
        method.isPublic && !method.isStatic && method.type.asString() == "boolean" &&
            method.typeParameters.isEmpty() && method.parameters.size == 3 &&
            method.parameters.all { !it.isVarArgs && it.type.asString() == "double" }

    private fun directThenReturnBranch(call: MethodCallExpr): IfStmt? {
        val ret = call.parentNode.orElse(null) as? ReturnStmt ?: return null
        val parent = ret.parentNode.orElse(null) ?: return null
        val thenNode: Node = if (parent is BlockStmt && parent.statements.singleOrNull() === ret) parent else ret
        val branch = thenNode.parentNode.orElse(null) as? IfStmt ?: return null
        return branch.takeIf { it.thenStmt === thenNode }
    }

    /** Only positive instanceof patterns in mandatory conjunctions; never follow OR, negation or else. */
    private fun positivePatterns(expression: Expression): List<TypePatternExpr> = when (expression) {
        is EnclosedExpr -> positivePatterns(expression.inner)
        is BinaryExpr -> if (expression.operator == BinaryExpr.Operator.AND) {
            positivePatterns(expression.left) + positivePatterns(expression.right)
        } else emptyList()
        is InstanceOfExpr -> listOfNotNull(expression.pattern.orElse(null) as? TypePatternExpr)
        else -> emptyList()
    }

    private fun positiveNullCheck(expression: Expression, getter: MethodCallExpr): Boolean = when (expression) {
        is EnclosedExpr -> positiveNullCheck(expression.inner, getter)
        is BinaryExpr -> when (expression.operator) {
            BinaryExpr.Operator.AND -> positiveNullCheck(expression.left, getter) ||
                positiveNullCheck(expression.right, getter)
            BinaryExpr.Operator.NOT_EQUALS -> {
                fun sameGetter(value: Expression): Boolean {
                    val call = value as? MethodCallExpr ?: return false
                    return call.nameAsString == getter.nameAsString && call.arguments.isEmpty() &&
                        call.typeArguments.isEmpty && (call.scope.orElse(null) as? NameExpr)?.nameAsString ==
                        (getter.scope.orElse(null) as? NameExpr)?.nameAsString
                }
                (expression.right.isNullLiteralExpr && sameGetter(expression.left)) ||
                    (expression.left.isNullLiteralExpr && sameGetter(expression.right))
            }
            else -> false
        }
        else -> false
    }

    private fun provenWidgetReturn(
        declarations: ProjectSourceDeclarations,
        pattern: TypePatternExpr,
        getter: MethodCallExpr
    ): String? {
        if (getter.arguments.isNotEmpty() || getter.typeArguments.isPresent ||
            (pattern.type as? ClassOrInterfaceType)?.typeArguments?.isPresent != false) return null
        val provider = (declarations.resolve(pattern.type, pattern) as? ProjectSourceDeclarations.TypeRef.Named)?.name
            ?: return null
        val providerType = declarations.type(provider) as? ClassOrInterfaceDeclaration ?: return null
        if (!providerType.isInterface || providerType.typeParameters.isNotEmpty()) return null
        val visible = declarations.methods(provider, getter.nameAsString, 0)?.singleOrNull() ?: return null
        val decl = visible.declaration
        if (decl.isStatic || decl.isPrivate || decl.typeParameters.isNotEmpty() ||
            (decl.type as? ClassOrInterfaceType)?.typeArguments?.isPresent != false) return null
        val widget = (declarations.resolve(decl.type, decl) as? ProjectSourceDeclarations.TypeRef.Named)?.name
            ?: return null
        if (!ownedLegacyWidget(declarations, widget)) return null
        return widget
    }

    /** A closed, project-owned legacy override on one known platform GUI superclass. */
    private fun ownedLegacyWidget(declarations: ProjectSourceDeclarations, owner: String): Boolean {
        val widget = declarations.type(owner) as? ClassOrInterfaceDeclaration ?: return false
        if (widget.isInterface || widget.typeParameters.isNotEmpty() || widget.implementedTypes.isNotEmpty()) return false
        val base = widget.extendedTypes.singleOrNull() ?: return false
        val name = (declarations.resolve(base, widget) as? ProjectSourceDeclarations.TypeRef.Named)?.name ?: return false
        if (declarations.declares(name)) return false
        val methods = widget.methods.filter { it.nameAsString == NAME }
        return methods.singleOrNull()?.let(::oldCallback) == true && nativeGui(name)
    }

    private fun nativeGui(name: String): Boolean {
        val binary = ProjectSourceDeclarations.platformBinary(name) ?: return false
        if (!TargetMembers.inheritsFrom(binary, GUI) ||
            TargetMembers.inheritedMethod(binary, NAME, TARGET)?.access != "public") return false
        val visited = mutableSetOf<String>()
        val owners = ArrayDeque(listOf(binary))
        while (owners.isNotEmpty()) {
            val current = owners.removeFirst()
            if (visited.add(current)) {
                if (TargetMembers.methodDescriptors(current, NAME).any { it != TARGET }) return false
                owners.addAll(TargetMembers.supertypesOf(current))
            }
        }
        return true
    }
}
