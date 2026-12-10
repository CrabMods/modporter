package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.mapping.TargetMembers

/**
 * Old DamageSource.isIndirect and target DamageSource.isDirect test complementary
 * native entity identity. Do not substitute a virtual legacy call unless the
 * receiver is proven to be the actual platform class, not a source subclass.
 */
internal object NativeDamageSourceDirectness {
    const val RULE_ID = "struct-native-damage-source-directness"
    const val OWNER = "net.minecraft.world.damagesource.DamageSource"
    private const val SIMPLE = "DamageSource"
    private const val OLD = "isIndirect"
    private const val TARGET = "isDirect"

    private data class Edit(val from: Int, val until: Int, val text: String)
    private val unicodeEscape = Regex("""\\u+[0-9a-fA-F]{4}""")

    fun migrate(source: String, shadowed: () -> Boolean = { false }): String {
        // Java translation may hide delimiters or names before parser ranges are assigned.
        // Keep those files for review, rather than applying projected coordinates.
        if (!source.contains(OLD) || unicodeEscape.containsMatchIn(source) || shadowed()) return source
        val target = TargetMembers.inheritedMethod(OWNER, TARGET, "()Z")
        if (target?.owner != OWNER || target.access != "public" ||
            TargetMembers.declaresInHierarchy(OWNER, OLD, 0)) return source

        val parser = JavaParser(ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
            .setPreprocessUnicodeEscapes(false)
            .setTabSize(1))
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) return source
        val cu = parsed.result.orElse(null) ?: return source
        val semantics = ExactJavaSemantics(cu)
        val typeParameters = cu.findAll(TypeParameter::class.java).map { it.nameAsString }.toSet()
        val declaredTypes = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
        val lines = buildList {
            add(0)
            source.forEachIndexed { index, ch ->
                if (ch == '\n' || ch == '\r' && source.getOrNull(index + 1) != '\n') add(index + 1)
            }
        }
        fun offset(pos: Position): Int? {
            val begin = lines.getOrNull(pos.line - 1) ?: return null
            val end = lines.getOrNull(pos.line) ?: source.length
            return (begin + pos.column - 1).takeIf { it in begin until end }
        }

        fun exactType(name: String): Boolean = when (name) {
            OWNER -> "net" !in declaredTypes && "net" !in typeParameters &&
                cu.imports.none { !it.isAsterisk && it.name.identifier == "net" }
            SIMPLE -> SIMPLE !in declaredTypes && SIMPLE !in typeParameters &&
                semantics.hasExactImport(OWNER) &&
                cu.imports.count { !it.isStatic && !it.isAsterisk && it.name.identifier == SIMPLE } == 1
            else -> false
        }

        fun closedTypeLookup(site: Node): Boolean {
            // Omitted superclass/interfaces are known. An unresolved inherited member
            // type can shadow even an explicit import; never guess through that scope.
            return generateSequence(site.parentNode.orElse(null)) { it.parentNode.orElse(null) }.none {
                when (it) {
                    is ClassOrInterfaceDeclaration -> it.extendedTypes.isNotEmpty() || it.implementedTypes.isNotEmpty()
                    is EnumDeclaration -> it.implementedTypes.isNotEmpty()
                    is RecordDeclaration -> it.implementedTypes.isNotEmpty()
                    is ObjectCreationExpr -> it.anonymousClassBody.isPresent
                    else -> false
                }
            }
        }

        fun exactAllocation(receiver: Expression): Boolean {
            val creation = when (receiver) {
                is EnclosedExpr -> return exactAllocation(receiver.inner)
                is ObjectCreationExpr -> receiver
                else -> return false
            }
            if (creation.scope.isPresent || creation.anonymousClassBody.isPresent ||
                creation.typeArguments.isPresent || creation.type.typeArguments.isPresent ||
                !closedTypeLookup(creation)) return false
            return exactType(creation.type.nameWithScope)
        }

        fun exactReceiver(receiver: Expression): Boolean {
            // Follow only directly initialized final locals of exact native type.
            // For immutable alias chains the same allocated runtime object reaches
            // the call; parameters, fields, casts, factories and mutable links
            // deliberately remain unknown.
            val visited = java.util.Collections.newSetFromMap(
                java.util.IdentityHashMap<VariableDeclarator, Boolean>()
            )
            val originCallable = receiver.findAncestor(CallableDeclaration::class.java).orElse(null)
            var expression = receiver
            while (true) {
                when (expression) {
                    is EnclosedExpr -> expression = expression.inner
                    is NameExpr -> {
                        val declaration = semantics.declarationOf(expression) as? VariableDeclarator ?: return false
                        val local = declaration.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
                        val initializer = declaration.initializer.orElse(null) ?: return false
                        if (!local.isFinal ||
                            declaration.typeAsString != "var" && !exactType(declaration.typeAsString) ||
                            originCallable !== declaration.findAncestor(CallableDeclaration::class.java).orElse(null) ||
                            !visited.add(declaration)) return false
                        // A new alias link must also be an ordinary local statement.
                        // Do not extend V3 into resource headers or for declarations
                        // whose scope/evaluation may be represented differently.
                        if (!exactAllocation(initializer) &&
                            (local.parentNode.orElse(null) !is ExpressionStmt ||
                                originCallable == null)) return false
                        expression = initializer
                    }
                    else -> return exactAllocation(expression)
                }
            }
        }

        val edits = mutableListOf<Edit>()
        for (call in cu.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != OLD || call.arguments.isNotEmpty() ||
                call.typeArguments.isPresent) continue
            val receiver = call.scope.orElse(null) ?: continue
            if (!exactReceiver(receiver)) continue
            val parent = call.parentNode.orElse(null)
            // Grouped negation is not a statement expression. A direct expression
            // lambda needs separate functional-overload proof even when parenthesized:
            // changing its void compatibility could select a different overload.
            val parens = generateSequence(call.parentNode.orElse(null)) {
                if (it is EnclosedExpr) it.parentNode.orElse(null) else null
            }.lastOrNull()
            if (parens is ExpressionStmt && parens.parentNode.orElse(null) is LambdaExpr) continue
            if (parent is ExpressionStmt ||
                parent is ForStmt && (parent.initialization.any { it === call } ||
                    parent.update.any { it === call })) continue
            val whole = call.range.orElse(null) ?: return source
            val name = call.name.range.orElse(null) ?: return source
            val from = offset(whole.begin) ?: return source
            val until = (offset(whole.end) ?: return source) + 1
            val nameFrom = offset(name.begin) ?: return source
            val nameUntil = (offset(name.end) ?: return source) + 1
            if (from !in 0 until nameFrom || nameUntil > until || until > source.length ||
                source.substring(nameFrom, nameUntil) != OLD ||
                source[until - 1] != ')' ||
                source[from] != '(' && !source.startsWith("new", from) &&
                    !Character.isJavaIdentifierStart(source[from])) return source
            edits += Edit(from, from, "(!")
            edits += Edit(nameFrom, nameUntil, TARGET)
            edits += Edit(until, until, ")")
        }
        if (edits.isEmpty()) return source
        val result = StringBuilder(source)
        for (edit in edits.sortedByDescending { it.from }) {
            result.replace(edit.from, edit.until, edit.text)
        }
        val output = result.toString()
        // No nested expression is replaced wholesale: only single-token replacements
        // and boundary insertions. Refuse any unexpected parser-coordinate collision.
        return if (parser.parse(output).isSuccessful) output else source
    }
}
