package com.modporter.rules.forge1122to1165

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr

/**
 * Only native read methods with native ABI and behavior parity. Run in a planned list-type
 * companion migration; do not by itself change NBTTagList's assignability or method overloads.
 */
internal object Forge1122NbtListReads {
    const val RULE = "forge1122-1165.native-nbt-list-reads"
    private const val LIST = "net.minecraft.nbt.NBTTagList"
    private const val COMPOUND = "net.minecraft.nbt.NBTTagCompound"

    private data class Contract(val owner: String, val params: List<String>, val result: String, val target: String)
    private val aliases = mapOf(
        "getTagList" to Contract(COMPOUND, listOf("java.lang.String", "int"), LIST, "getList"),
        "getCompoundTagAt" to Contract(LIST, listOf("int"), COMPOUND, "getCompound"),
        "tagCount" to Contract(LIST, emptyList(), "int", "size"),
    )
    private val explicitlyHeld = setOf("get", "appendTag", "set", "removeTag", "getStringTagAt")

    data class Edit(val call: MethodCallExpr, val target: String)
    data class Plan(val edits: List<Edit>, val refused: List<Pair<MethodCallExpr, String>>)

    fun inspect(unit: CompilationUnit, includeHeld: Boolean = true): Plan {
        val edits = mutableListOf<Edit>()
        val refused = mutableListOf<Pair<MethodCallExpr, String>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val alias = aliases[call.nameAsString]
            if (alias == null && (!includeHeld || call.nameAsString !in explicitlyHeld)) continue
            if (alias != null && alias.params.size != call.arguments.size) continue
            val method = runCatching { call.resolve() }.getOrNull()
            if (method == null) {
                if (alias != null) refused += call to "legacy typed list API owner is unresolved"
                continue
            }
            val owner = method.declaringType().qualifiedName
            if (alias == null) {
                if (owner == LIST) refused += call to "legacy list behavior outside proved read scope"
                continue
            }
            if (owner != alias.owner || method.isStatic || method.returnType.describe() != alias.result ||
                (0 until method.numberOfParams).map { method.getParam(it).type.describe() } != alias.params) continue
            val receiver = call.scope.orElse(null)
            if (receiver == null || runCatching { receiver.calculateResolvedType().describe() }.getOrNull() != owner) {
                refused += call to "direct native list owner receiver not proved"
                continue
            }
            edits += Edit(call, alias.target)
        }
        return Plan(edits, refused)
    }

    fun apply(plan: Plan) {
        plan.edits.forEach { (call, target) -> call.setName(target) }
    }
}
