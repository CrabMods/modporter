package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter

/**
 * Dual-SDK-verified `net.minecraft.nbt.ListTag` backport rules (`neoforge@26.1.2 -> neoforge@1.21.1`):
 * - `ListTag#getStringOr(int, "")` -> `ListTag#getString(int)`
 * - `ListTag#getCompoundOrEmpty(int)` -> `ListTag#getCompound(int)`
 *
 * SDK proof:
 * - 26.1.2: `ListTag.getStringOr(ILjava/lang/String;)Ljava/lang/String;`, `ListTag.getCompoundOrEmpty(I)Lnet/minecraft/nbt/CompoundTag;`
 * - 1.21.1: `ListTag.getString(I)Ljava/lang/String;` (returns `""` on missing/type mismatch),
 *           `ListTag.getCompound(I)Lnet/minecraft/nbt/CompoundTag;` (returns empty `CompoundTag` on missing/type mismatch).
 */
internal object NeoBackportListTag {
    private const val LIST_TAG = "net.minecraft.nbt.ListTag"

    fun candidate(source: String): Boolean =
        ("ListTag" in source || "net.minecraft.nbt." in source) &&
            ("getStringOr" in source || "getCompoundOrEmpty" in source)

    fun edits(
        source: String,
        unit: CompilationUnit,
        lineStarts: List<Int>,
        resolved: Boolean
    ): List<NeoBackportItemPredicateOwner.Edit> {
        val stringCalls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getStringOr" }
        val compoundCalls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getCompoundOrEmpty" }
        if (stringCalls.isEmpty() && compoundCalls.isEmpty()) return emptyList()

        val imported = unit.imports.any { !it.isAsterisk && !it.isStatic && it.nameAsString == LIST_TAG }
        val qualified = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameWithScope == LIST_TAG }
        if (!resolved && !imported && !qualified) {
            return emptyList()
        }

        // Shadow guard when relying on AST typing (without full symbol resolution)
        val shadowed = !resolved && unit.findAll(SimpleName::class.java).any { n ->
            n.asString() in setOf("net", "ListTag") &&
                n.parentNode.map { p ->
                    p is VariableDeclarator || p is Parameter || p is TypeDeclaration<*> ||
                        p is TypeParameter || p is EnumConstantDeclaration
                }.orElse(false)
        }

        fun isListTagReceiver(call: MethodCallExpr): Boolean {
            if (resolved) {
                val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                return owner == LIST_TAG
            }
            if (shadowed) return false
            val scope = call.scope.orElse(null) ?: return false
            val name = scope.toString()
            if (!name.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*"))) return false
            val callable = generateSequence<Node>(call) { it.parentNode.orElse(null) }
                .firstOrNull { it is CallableDeclaration<*> } ?: return false
            // Check local variable declarations first
            val localMatches = callable.findAll(VariableDeclarator::class.java).filter { it.nameAsString == name }
            if (localMatches.size == 1) {
                return isDeclaredListTag(localMatches[0].type, imported)
            }
            if (localMatches.size > 1) return false
            // Check parameters
            val paramMatches = callable.findAll(Parameter::class.java).filter { it.nameAsString == name }
            if (paramMatches.size == 1) {
                return isDeclaredListTag(paramMatches[0].type, imported)
            }
            if (paramMatches.size > 1) return false
            // Check enclosing type fields
            val enclosing = generateSequence<Node>(callable) { it.parentNode.orElse(null) }
                .firstOrNull { it is TypeDeclaration<*> } as? TypeDeclaration<*> ?: return false
            val fieldMatches = enclosing.members.filterIsInstance<FieldDeclaration>()
                .flatMap { it.variables }
                .filter { it.nameAsString == name }
            return fieldMatches.size == 1 && isDeclaredListTag(fieldMatches[0].type, imported)
        }

        fun bounds(node: Node): Pair<Int, Int> {
            val r = node.range.orElseThrow()
            return (lineStarts[r.begin.line - 1] + r.begin.column - 1) to
                (lineStarts[r.end.line - 1] + r.end.column)
        }

        val out = mutableListOf<NeoBackportItemPredicateOwner.Edit>()

        for (call in stringCalls) {
            if (!isListTagReceiver(call)) continue
            val refs = unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "getStringOr" }
            require(refs.isEmpty()) { "Native ListTag#getStringOr method reference requires original function type" }
            require(
                call.typeArguments.isEmpty &&
                    call.arguments.size == 2 &&
                    call.getArgument(1).isStringLiteralExpr &&
                    call.getArgument(1).asStringLiteralExpr().asString().isEmpty()
            ) {
                "Only the exact native ListTag.getStringOr(index, \"\") empty default is equivalent"
            }
            val (nameStart, nameEnd) = bounds(call.name)
            val (_, firstEnd) = bounds(call.getArgument(0))
            val (_, secondEnd) = bounds(call.getArgument(1))
            val trailer = source.substring(firstEnd, secondEnd)
            require(
                source.substring(nameStart, nameEnd) == "getStringOr" &&
                    trailer.replace(Regex("\\s+"), "") == ",\"\""
            ) {
                "Cannot discard ListTag.getStringOr lexemes or comments"
            }
            out += NeoBackportItemPredicateOwner.Edit(nameStart, "getStringOr", "getString")
            out += NeoBackportItemPredicateOwner.Edit(firstEnd, trailer, "")
        }

        for (call in compoundCalls) {
            if (!isListTagReceiver(call)) continue
            require(call.typeArguments.isEmpty && call.arguments.size == 1) {
                "Only single-index native ListTag.getCompoundOrEmpty(index) is equivalent"
            }
            val (nameStart, nameEnd) = bounds(call.name)
            require(source.substring(nameStart, nameEnd) == "getCompoundOrEmpty") {
                "ListTag.getCompoundOrEmpty token drifted"
            }
            out += NeoBackportItemPredicateOwner.Edit(nameStart, "getCompoundOrEmpty", "getCompound")
        }

        return out
    }

    private fun isDeclaredListTag(type: com.github.javaparser.ast.type.Type, imported: Boolean): Boolean {
        if (!type.isClassOrInterfaceType) return false
        val c = type.asClassOrInterfaceType()
        if (c.typeArguments.isPresent) return false
        val s = c.nameWithScope
        return s == LIST_TAG || (imported && s == "ListTag")
    }
}
