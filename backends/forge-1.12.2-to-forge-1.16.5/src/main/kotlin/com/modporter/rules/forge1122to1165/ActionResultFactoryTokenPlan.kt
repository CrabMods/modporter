package com.modporter.rules.forge1122to1165

import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt

/** Requires separately authenticated old/target binary and source attribution. No install in this planner. */
internal object ActionResultFactoryTokenPlan {
    private val states = setOf("SUCCESS", "PASS", "FAIL")
    data class Edit(val range: Range, val old: String, val replacement: String)
    data class Plan(val edits: List<Edit>, val calls: Int)

    fun forDirectReturns(
        unit: CompilationUnit,
        nativeFactory: (MethodCallExpr) -> Boolean,
        nativeEnumField: (FieldAccessExpr) -> Boolean,
    ): Plan? {
        val wrapper = "net.minecraft.util.ActionResult"
        val legacy = "net.minecraft.util.EnumActionResult"
        fun explicit(name: String) = unit.imports.singleOrNull {
            !it.isAsterisk && !it.isStatic && it.nameAsString == name
        }
        if (explicit(wrapper) == null) return null
        val oldImport = explicit(legacy) ?: return null
        if (unit.imports.any { it.isAsterisk || it.isStatic && it.nameAsString.startsWith(wrapper + ".") }) return null
        if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "newResult" }) return null
        val methods = unit.findAll(MethodCallExpr::class.java)
        // Keep any potential transitive enum observation outside this source-only capsule.
        if (methods.any { it.nameAsString in setOf("getType", "ordinal", "values") }) return null
        val calls = methods.filter { it.nameAsString == "newResult" }
        if (calls.isEmpty()) return null

        val edits = mutableListOf<Edit>()
        val allowed = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<SimpleName, Boolean>())
        fun state(e: Expression): Boolean = when (e) {
            is EnclosedExpr -> state(e.inner)
            is ConditionalExpr -> state(e.thenExpr) && state(e.elseExpr)
            is NullLiteralExpr -> true
            is FieldAccessExpr -> {
                val n = (e.scope as? NameExpr)?.name
                val proven = n?.asString() == "EnumActionResult" && e.nameAsString in states && nativeEnumField(e)
                if (proven) allowed.add(requireNotNull(n))
                proven
            }
            else -> false
        }

        for (call in calls) {
            val scope = call.scope.orElse(null) as? NameExpr ?: return null
            if (scope.nameAsString != "ActionResult" || call.typeArguments.isPresent ||
                call.arguments.size != 2 || call.parentNode.orElse(null) !is ReturnStmt ||
                !nativeFactory(call) || !state(call.getArgument(0))) return null
            val start = scope.begin.orElse(null) ?: return null
            val end = call.name.end.orElse(null) ?: return null
            edits.add(Edit(Range(start, end), "ActionResult.newResult", "new ActionResult<>"))
        }
        val enumNames = unit.findAll(SimpleName::class.java).filter { it.asString() == "EnumActionResult" }
        if (enumNames.size != allowed.size || enumNames.any { it !in allowed }) return null
        val importRange = oldImport.name.range.orElse(null) ?: return null
        edits.add(Edit(importRange, legacy, "net.minecraft.util.ActionResultType"))
        for (n in enumNames) {
            val r = n.range.orElse(null) ?: return null
            edits.add(Edit(r, "EnumActionResult", "ActionResultType"))
        }
        return Plan(edits, calls.size)
    }
}

