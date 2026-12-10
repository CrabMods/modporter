package com.modporter.rules.forge1165to1182

import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.resolution.TypeSolver

/**
 * Repairs stale eager material-trait arguments only after native static registration is
 * already in place. No claim or edit of the legacy registration, supplier body, loader timing
 * beyond the checked existing binding, or material behavior outside native ID-only overloads.
 */
internal class TConExistingNativeMaterialRule(private val target: TypeSolver) {
    data class Output(val text: String, val sites: Int)
    private data class Site(val start: Int, val end: Int, val before: String, val after: String)

    fun plan(raw: String, unit: CompilationUnit, parseStaged: (String) -> CompilationUnit?): Output? = runCatching {
        if (unit.tokenRange.orElseThrow().toString().trimEnd() != raw.trimEnd()) return null
        val registration = TConAtomicStaticTraitRegistration(target, target)
        val bindings = registration.existingNativeBindings(unit) ?: return null
        val known = bindings.map { it.field }.toSet()
        val sites = mutableListOf<Site>()
        val expected = mutableListOf<TConLazyTraitArguments.Plan>()
        val beforeCalls = consumers(unit)
        if (unit.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).any {
                it.nameAsString == "addTraits" || it.nameAsString == "addDefaultTraits"
            }) return null // never redirect authored overloads to native behavior
        for (call in beforeCalls) {
            val count = if (call.nameAsString == "addTraits") 2 else 1
            if (call.arguments.size <= count) return null
            val arguments = call.arguments.drop(count).map { expression ->
                val get = expression as? MethodCallExpr
                if (get != null) {
                    if (get.nameAsString != "get" || get.arguments.isNotEmpty() || get.typeArguments.isPresent) return null
                    val method = get.resolve()
                    if (method.declaringType().qualifiedName != holder || method.toAst().isPresent || method.isStatic ||
                        method.accessSpecifier() != com.github.javaparser.ast.AccessSpecifier.PUBLIC || method.numberOfParams != 0)
                        return null
                }
                val recv = if (get == null) expression else get.scope.orElse(null) ?: return null
                val f = when (recv) {
                    is NameExpr -> recv.resolve().takeIf { it.isField }?.asField()
                    is FieldAccessExpr -> recv.resolve().takeIf { it.isField }?.asField()
                    else -> null
                } ?: return null
                val key = TConLazyTraitArguments.Handle(f.declaringType().qualifiedName, f.name)
                if (!f.isStatic || !f.type.isReferenceType || f.type.asReferenceType().qualifiedName != holder || key !in known) return null
                val range = expression.range.orElseThrow()
                val site = cut(raw, range, expression.toString(), recv.toString())
                if (get != null) sites.add(site)
                TConLazyTraitArguments.ArgumentEdit(range, site.before, site.after, key)
            }
            if (call.arguments.drop(count).any { it is MethodCallExpr } &&
                runCatching { call.resolve() }.isSuccess) return null // a valid eager call is not a stale overload
            expected.add(TConLazyTraitArguments.Plan(call.nameAsString, call.scope.map { it.toString() }.orElse(null),
                call.arguments.take(count).map { it.toString() }, arguments))
        }
        if (expected.isEmpty()) return null
        val ordered = sites.sortedBy { it.start }
        if (ordered.zipWithNext().any { (a,b) -> a.end > b.start }) return null
        val patched = StringBuilder(raw)
        for (s in ordered.asReversed()) patched.replace(s.start, s.end, s.after)
        val out = patched.toString()
        val candidate = parseStaged(out) ?: return null
        if (registration.existingNativeBindings(candidate) != bindings) return null
        val staged = consumers(candidate)
        val matcher = TConLazyTraitArguments(target, target)
        if (staged.size != expected.size || staged.zip(expected).any { (call, e) -> !matcher.validateStagedCall(call,e) }) return null
        Output(out, sites.size)
    }.getOrNull()

    private fun consumers(u: CompilationUnit): List<MethodCallExpr> =
        u.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "addTraits" || it.nameAsString == "addDefaultTraits" }

    private fun cut(raw: String, range: Range, before: String, after: String): Site {
        fun offset(line: Int, column: Int): Int {
            var index=0
            repeat(line - 1) { index=raw.indexOf('\n',index)+1; require(index>0) }
            return index + column - 1
        }
        val a=offset(range.begin.line,range.begin.column)
        val b=offset(range.end.line,range.end.column)+1
        require(raw.substring(a,b)==before)
        return Site(a,b,before,after)
    }

    private companion object {
        const val holder = "slimeknights.tconstruct.library.modifiers.util.StaticModifier"
    }
}
