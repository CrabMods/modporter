package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class ConstantValue(val owner: String, val name: String, val sourceValue: String, val sourceEvidence: String,
    val targetValue: String, val targetEvidence: String, val targetSource: String, val targetSourceSha256: String,
    val replacement: String? = null, val replacementEvidence: String? = null)

@Serializable
private data class ConstantValues(val from: String, val to: String, val constants: List<ConstantValue>,
    val unchanged: List<String> = emptyList())

/**
 * Compile-time constants whose value changed between 1.21.1 and 26.1.2. javac inlines the target value into the ported
 * class, so a source reference would silently take the 26.1.2 value. Each reference is rewritten to the 26.1.2 constant
 * that carries the 1.21.1 value (see constant-values.json for both source lines), or fails closed when none exists.
 */
internal object Neo2612ConstantValues {
    private val data: ConstantValues by lazy {
        Json.decodeFromString<ConstantValues>(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/constant-values.json"))
            .bufferedReader().use { it.readText() })
    }

    /** Qualified names whose simple names select the files that need symbols. */
    val names: List<String> get() = data.constants.map { "${it.owner}.${it.name}" }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val byName = data.constants.groupBy { it.name }
        val actions = mutableListOf<() -> Unit>()
        fun constant(resolved: ResolvedValueDeclaration): ConstantValue? {
            if (!resolved.isField) return null
            val owner = resolved.asField().declaringType().qualifiedName
            return byName[resolved.name]?.singleOrNull { it.owner == owner }
        }
        fun replacement(constant: ConstantValue, at: Expression): String = constant.replacement
            ?: throw IllegalArgumentException("${constant.owner}.${constant.name} changed from ${constant.sourceValue} " +
                "(${constant.sourceEvidence}) to ${constant.targetValue} (${constant.targetEvidence}) and 26.1.2 has no constant with the 1.21.1 value: $at")
        fun qualified(constant: ConstantValue, at: Expression): Expression {
            require(!JavaParserFactory.getContext(at, types).solveSymbol(constant.owner.substringBefore('.')).isSolved) {
                "Constant owner package is shadowed by a value: $at"
            }
            return StaticJavaParser.parseExpression("${constant.owner}.${replacement(constant, at)}")
        }
        val rewritten = mutableSetOf<ConstantValue>()
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString !in byName) continue
            val resolved = runCatching { field.resolve() }.getOrElse {
                throw IllegalArgumentException("Cannot prove the owner of a constant whose value changed in 26.1.2: $field")
            }
            val constant = constant(resolved) ?: continue
            val target = replacement(constant, field)
            val scope = field.scope
            val context = JavaParserFactory.getContext(scope, types)
            val scopeText = scope.toString()
            // A static field read through an instance still evaluates the instance expression.
            val typeScope = (scope is NameExpr || scope is FieldAccessExpr) && !context.solveSymbol(scopeText.substringBefore('.')).isSolved &&
                context.solveType(scopeText).isSolved
            require(typeScope) { "Constant whose value changed is read through an instance expression: $field" }
            val ownerScope = context.solveType(scopeText).correspondingDeclaration.qualifiedName == constant.owner
            rewritten += constant
            actions += {
                if (ownerScope) field.setName(target) else field.replace(qualified(constant, field))
            }
        }
        for (name in unit.findAll(NameExpr::class.java)) {
            if (name.nameAsString !in byName) continue
            val resolved = runCatching { name.resolve() }.getOrElse {
                throw IllegalArgumentException("Cannot prove the owner of a constant whose value changed in 26.1.2: $name")
            }
            val constant = constant(resolved) ?: continue
            val replacement = qualified(constant, name)
            rewritten += constant
            actions += { name.replace(replacement) }
        }
        // Single static imports of a rewritten constant are no longer referenced.
        for (imported in unit.imports.filter { it.isStatic && !it.isAsterisk }) {
            val member = imported.nameAsString.substringAfterLast('.')
            val holder = imported.nameAsString.substringBeforeLast('.')
            val constant = rewritten.singleOrNull { it.name == member } ?: continue
            val declaration = runCatching { types.solveType(holder) }.getOrNull() ?: continue
            if (declaration.qualifiedName != constant.owner && declaration.allAncestors.none { it.qualifiedName == constant.owner }) continue
            actions += { imported.remove() }
        }
        return actions
    }
}
