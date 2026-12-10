package com.modporter.rules.forge1122to1165

import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.TypeSolver

/** Rename a proven public read where the receiving owner and exposed field descriptor are unchanged. */
internal object ForgeNativePublicFieldReads {
    data class Binding(val owner: String, val old: String, val replacement: String, val type: String)
    data class Plan(val text: String?, val edits: Int, val held: String?)
    private val mutators = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT,
        UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
    fun plan(unit: CompilationUnit, target: TypeSolver, bindings: List<Binding>): Plan {
        fun hold(why: String) = Plan(null, 0, why)
        if(bindings.map { it.owner to it.old }.distinct().size != bindings.size) return hold("ambiguous field projection")
        val grouped = bindings.groupBy { it.old }
        val authored = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        if (unit.types.any { declaration -> bindings.any { it.owner == authored + "." + declaration.nameAsString } })
            return hold("authored native owner shadow")
        val changes = mutableListOf<Pair<FieldAccessExpr, String>>()
        for (use in unit.findAll(FieldAccessExpr::class.java)) {
            val relevant = grouped[use.nameAsString] ?: continue
            val resolution = runCatching { use.resolve() }.getOrElse { return hold("unresolved native field candidate") }
            if (!resolution.isField) continue
            val field = resolution.asField()
            val rule = relevant.singleOrNull { it.owner == field.declaringType().qualifiedName } ?: continue
            val receiver = runCatching { use.scope.calculateResolvedType().describe() }.getOrNull()
            if (field.isStatic || field.accessSpecifier() != AccessSpecifier.PUBLIC ||
                field.type.describe() != rule.type || receiver != rule.owner)
                return hold("legacy public field receiver or descriptor was not proved")
            val parent = use.parentNode.orElse(null)
            if ((parent is AssignExpr && parent.target === use) || (parent is UnaryExpr && parent.operator in mutators))
                return hold("native field mutation is not an equivalent read")
            val exact = runCatching {
                target.solveType(rule.owner).allFields.any {
                    it.declaringType().qualifiedName == rule.owner && it.name == rule.replacement &&
                        !it.isStatic && it.type.describe() == rule.type && it.accessSpecifier() == AccessSpecifier.PUBLIC
                }
            }.getOrDefault(false)
            if (!exact) return hold("exact target public field not found")
            changes += use to rule.replacement
        }
        if (changes.isEmpty()) return Plan(null, 0, null)
        LexicalPreservingPrinter.setup(unit)
        changes.forEach { (use, name) -> use.setName(name) }
        return Plan(LexicalPreservingPrinter.print(unit), changes.size, null)
    }
}

