package com.modporter.rules.legacy

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** Proved six-face ForgeDirection subset; UNKNOWN and arithmetically unproved index accesses refuse. */
internal object Forge1710To189Directions {
    private const val oldOwner = "net.minecraftforge.common.util.ForgeDirection"
    private const val targetOwner = "net.minecraft.util.EnumFacing"
    private const val oldName = "ForgeDirection"
    private const val targetName = "EnumFacing"
    private val constants = setOf("DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST")
    private val offsets = mapOf("offsetX" to "getFrontOffsetX", "offsetY" to "getFrontOffsetY", "offsetZ" to "getFrontOffsetZ")
    data class Edit(val line: Int, val before: String, val after: String)
    data class Result(val source: String, val edits: List<Edit>, val refused: Set<String>)

    fun rewrite(source: String): Result {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Cannot parse Java 8 source: ${parsed.problems.joinToString()}" }
        val unit = parsed.result.orElseThrow()
        val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == oldOwner }
            ?: return Result(source, emptyList(), emptySet())
        val names = setOf(oldName, targetName)
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in names } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in names } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in names } ||
            unit.imports.any { it !== imported && it.nameAsString.substringAfterLast('.') in names && it.nameAsString != targetOwner }
        ) return Result(source, emptyList(), setOf("A local or imported name shadows the direction API"))
        fun boundToOld(use: FieldAccessExpr, name: String): Boolean {
            val ancestors = generateSequence(use.parentNode.orElse(null)) { it.parentNode.orElse(null) }.toList()
            val nearestMethod = ancestors.filterIsInstance<MethodDeclaration>().firstOrNull() ?: return false
            val nearestClass = ancestors.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull() ?: return false
            val inner = ancestors.takeWhile { it !== nearestClass }
            if (inner.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return false
            fun isOld(type: String) = type == oldName || type == oldOwner
            for (scope in inner) {
                val binding = when (scope) {
                    is LambdaExpr -> scope.parameters.firstOrNull { it.nameAsString == name }?.typeAsString
                    is CatchClause -> scope.parameter.takeIf { it.nameAsString == name }?.typeAsString
                    is ForEachStmt -> scope.variable.variables.firstOrNull { it.nameAsString == name }?.typeAsString
                    is BlockStmt -> scope.statements.filterIsInstance<ExpressionStmt>()
                        .mapNotNull { s -> s.expression.takeIf { it.isVariableDeclarationExpr } }
                        .flatMap { it.asVariableDeclarationExpr().variables }
                        .lastOrNull { v ->
                            v.nameAsString == name && v.begin.orElseThrow().isBefore(use.begin.orElseThrow())
                        }?.typeAsString
                    is MethodDeclaration -> scope.parameters.firstOrNull { it.nameAsString == name }?.typeAsString
                    else -> null
                }
                if (binding != null) return isOld(binding)
            }
            // Unknown lexical binders (for initializers, local classes, etc.) must not be
            // mistaken for a same-named direct field.
            if (nearestMethod.findAll(VariableDeclarator::class.java).any { it.nameAsString == name }) return false
            return nearestClass.getFieldByName(name).orElse(null)?.variables?.singleOrNull {
                it.nameAsString == name
            }?.typeAsString?.let(::isOld) == true
        }
        fun qualifier(scope: Node?) = scope is NameExpr && scope.nameAsString == oldName

        val outer = unit.findAll(MethodCallExpr::class.java).filter { qualifier(it.scope.orElse(null)) }
        val fields = unit.findAll(FieldAccessExpr::class.java).filter { qualifier(it.scope) }
        val fieldOffsets = unit.findAll(FieldAccessExpr::class.java).filter {
            it.nameAsString in offsets && !qualifier(it.scope) && it.scope is NameExpr &&
                boundToOld(it, (it.scope as NameExpr).nameAsString)
        }
        val unresolved = sortedSetOf<String>()
        val mutations = mutableListOf<() -> Edit>()
        fun record(node: Node, old: String, adjusted: String, action: () -> Unit) {
            val line = node.range.orElseThrow().begin.line
            mutations += { action(); Edit(line, old, adjusted) }
        }
        fun provenCallbackFace(methodCall: MethodCallExpr): String? {
            val index = methodCall.arguments.singleOrNull() as? NameExpr ?: return null
            val method = methodCall.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
            if (method.nameAsString != "onBlockActivated") return null
            val original = method.findAll(VariableDeclarator::class.java).singleOrNull {
                it.nameAsString == index.nameAsString && it.type.isPrimitiveType && it.typeAsString == "int"
            } ?: return null
            val declaration = original.initializer.orElse(null) as? MethodCallExpr ?: return null
            val facing = declaration.scope.orElse(null) as? NameExpr ?: return null
            if (declaration.nameAsString != "getIndex" || declaration.arguments.isNotEmpty() ||
                method.parameters.none { it.nameAsString == facing.nameAsString && it.typeAsString == targetOwner }
            ) return null
            val localStatement = original.parentNode.orElse(null)?.parentNode?.orElse(null) ?: return null
            val statements = method.body.orElse(null)?.statements ?: return null
            val bindingIndex = statements.indexOfFirst { it === localStatement }
            val callLine = methodCall.begin.orElseThrow()
            if (bindingIndex < 0 || localStatement.end.orElseThrow().line >= callLine.line ||
                method.findAll(AssignExpr::class.java).any { it.target.toString() == index.nameAsString } ||
                method.findAll(UnaryExpr::class.java).any {
                    it.expression.toString() == index.nameAsString &&
                        it.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
                            UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
                }
            ) return null
            return facing.nameAsString
        }
        for (call in outer) {
            val verified = if (call.nameAsString == "getOrientation") provenCallbackFace(call) else null
            if (verified == null) {
                unresolved += "Unproved static ForgeDirection call: ${call.nameAsString}"
                continue
            }
            record(call, call.toString(), verified) { check(call.replace(NameExpr(verified))) }
        }
        for (field in fields) {
            when {
                field.nameAsString in constants -> {
                    val old = field.toString()
                    record(field, old, "$targetName.${field.nameAsString}") { field.setScope(NameExpr(targetName)) }
                }
                field.nameAsString == "VALID_DIRECTIONS" && (field.parentNode.orElse(null) as? ForEachStmt)?.iterable === field ->
                    record(field, field.toString(), "$targetName.values()") {
                        check(field.replace(MethodCallExpr(NameExpr(targetName), "values")))
                    }
                else -> unresolved += "Unsupported static ForgeDirection member: ${field.nameAsString}"
            }
        }
        for (field in fieldOffsets) {
            val getter = offsets.getValue(field.nameAsString)
            val scope = (field.scope as NameExpr).nameAsString
            record(field, field.toString(), "$scope.$getter()") {
                check(field.replace(MethodCallExpr(NameExpr(scope), getter)))
            }
        }
        val types = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameWithScope == oldName }
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope == oldOwner }) {
            unresolved += "Mixed simple and fully qualified ForgeDirection types"
        }
        if (unresolved.isNotEmpty()) return Result(source, emptyList(), unresolved)
        if (types.isEmpty() && mutations.isEmpty()) return Result(source, emptyList(), emptySet())
        LexicalPreservingPrinter.setup(unit)
        for (type in types) {
            if (type.typeArguments.isPresent || type.annotations.isNotEmpty()) {
                return Result(source, emptyList(), setOf("A parameterized or annotated ForgeDirection type needs manual review"))
            }
            record(type, oldName, targetName) {
                // Replacing the type node makes JavaParser reattach array brackets. Change only
                // the parsed identifier token to keep both Java array declaration styles intact.
                val spelling = type.name.tokenRange.orElseThrow()
                require(spelling.begin === spelling.end && spelling.begin.text == oldName) {
                    "Unexpected direction type token"
                }
                spelling.begin.setText(targetName)
            }
        }
        record(imported, oldOwner, targetOwner) {
            if (unit.imports.any { it !== imported && it.nameAsString == targetOwner }) check(imported.remove())
            else imported.setName(targetOwner)
        }
        val changes = mutations.map { it() }
        val output = LexicalPreservingPrinter.print(unit)
        val verified = parser.parse(output)
        require(verified.isSuccessful && verified.result.orElseThrow()
            .findAll(ClassOrInterfaceType::class.java).none { it.nameWithScope == oldName || it.nameWithScope == oldOwner }
        ) { "Generated direction operations did not reparse with the intended enum type" }
        return Result(output, changes, emptySet())
    }
}
