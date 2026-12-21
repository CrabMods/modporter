package com.modporter.rules.forge1122to1165

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.stmt.BlockStmt

/** Proves only closed local list reads; all compound input conversions must come from the same immutable source plan. */
internal object Forge1122ClosedNbtListReads {
    private const val LIST = "net.minecraft.nbt.NBTTagList"
    private const val COMPOUND = "net.minecraft.nbt.NBTTagCompound"
    private const val TARGET_LIST = "net.minecraft.nbt.ListNBT"
    private const val TARGET_COMPOUND = "net.minecraft.nbt.CompoundNBT"

    data class TypeEdit(val source: ClassOrInterfaceType, val targetFqn: String)
    data class Plan(val types: List<TypeEdit>, val calls: List<Forge1122NbtListReads.Edit>, val refused: List<String>)
    private class Hold(message: String) : RuntimeException(message)

    fun inspect(unit: CompilationUnit, compounds: NbtCompoundCalls.Result,
                compoundTypes: List<ClassOrInterfaceType>): Plan {
        val types = mutableListOf<TypeEdit>()
        val calls = mutableListOf<Forge1122NbtListReads.Edit>()
        val refused = mutableListOf<String>()
        val reads = Forge1122NbtListReads.inspect(unit, includeHeld = false)
        for ((call, reason) in reads.refused) {
            if (call.nameAsString == "getTagList" && NbtCompoundCalls.touchesNativeOwner(call)) {
                refused += "${call.begin.map { it.line }.orElse(0)} joint NBT list read held: $reason: $call"
            }
        }
        for (origin in reads.edits.filter { it.call.nameAsString == "getTagList" }) {
            val localTypes = mutableListOf<TypeEdit>()
            val localCalls = mutableListOf<Forge1122NbtListReads.Edit>()
            try {
                val ref = origin.call.scope.orElse(null) as? NameExpr
                    ?: throw Hold("no exact joint CompoundNBT local receiver")
                val parent = binding(ref) ?: throw Hold("unresolved joint CompoundNBT receiver")
                val parentType = checkType(parent, COMPOUND, TARGET_COMPOUND)
                val initializer = parent.initializer.orElse(null) as? MethodCallExpr
                    ?: throw Hold("joint CompoundNBT receiver has no native getter initializer")
                if (localFrom(initializer) !== parent || !(parent.parentNode.orElseThrow() as VariableDeclarationExpr).isFinal ||
                    compoundTypes.none { it === parentType.source } ||
                    compounds.edits.none {
                        it.call === initializer && it.call.nameAsString == "getCompoundTag" && it.replacement == "getCompound"
                    }) throw Hold("no exact joint CompoundNBT producer/type edit")
                val parentUses = uses(unit, parent)
                if (parentUses.none { it === origin.call } || parentUses.any { use ->
                        use !== origin.call && compounds.edits.none {
                            it.call === use && it.call.nameAsString == "getInteger" && it.replacement == "getInt"
                        }
                    }) throw Hold("joint CompoundNBT parent escapes or has an unproved read")
                val list = localFrom(origin.call)
                val listType = checkType(list, LIST, TARGET_LIST)
                if (listType.source.scope.isPresent) throw Hold("qualified original list type outside lexical scope")
                localTypes += listType
                localCalls += origin
                val touching = uses(unit, list)
                if (touching.isEmpty()) throw Hold("no proved native list use")
                for (call in touching) {
                    val read = reads.edits.singleOrNull { it.call === call }
                        ?: throw Hold("list use is not a proved typed read")
                    if (call.nameAsString == "tagCount") {
                        localCalls += read
                        continue
                    }
                    if (call.nameAsString != "getCompoundTagAt") throw Hold("unproved list consumer")
                    val child = localFrom(call)
                    val childType = checkType(child, COMPOUND, TARGET_COMPOUND)
                    if (compoundTypes.none { it === childType.source }) throw Hold("joint compound child type not in immutable edit plan")
                    localTypes += childType
                    // Same native signatures both sides; byte/int array value and liveness separately proved.
                    for (use in uses(unit, child)) {
                        val method = runCatching { use.resolve() }.getOrNull()
                            ?: throw Hold("unresolved typed CompoundNBT child use")
                        if (method.declaringType().qualifiedName != COMPOUND || method.isStatic ||
                            method.numberOfParams != 1 || method.getParam(0).type.describe() != "java.lang.String" ||
                            when (method.name) {
                                "getIntArray" -> method.returnType.describe() != "int[]"
                                "getByteArray" -> method.returnType.describe() != "byte[]"
                                "getByte" -> method.returnType.describe() != "byte"
                                else -> true
                            }) throw Hold("compound child consumer not covered by the local read proof")
                    }
                    localCalls += read
                }
                types += localTypes
                calls += localCalls
            } catch (held: Hold) {
                refused += "${origin.call.begin.map { it.line }.orElse(0)} ${held.message}: ${origin.call}"
            }
        }
        return Plan(types, calls, refused)
    }

    private fun localFrom(expr: MethodCallExpr): VariableDeclarator {
        val local = expr.parentNode.orElse(null) as? VariableDeclarator
            ?: throw Hold("typed NBT result escapes without an exact local declaration")
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr
            ?: throw Hold("typed NBT field/result is not a local declaration")
        if (declaration.variables.size != 1 || local.initializer.orElse(null) !== expr) {
            throw Hold("initialization not an exact single local declaration")
        }
        return local
    }

    private fun checkType(local: VariableDeclarator, source: String, target: String): TypeEdit {
        val node = local.type as? ClassOrInterfaceType ?: throw Hold("unproved local class type")
        if (runCatching { node.resolve().asReferenceType().qualifiedName }.getOrNull() != source ||
            node.annotations.isNotEmpty() || node.typeArguments.isPresent) throw Hold("unproved native local type")
        return TypeEdit(node, target)
    }

    private fun binding(ref: NameExpr): VariableDeclarator? = when (
        val located = runCatching { ref.resolve().toAst().orElse(null) }.getOrNull()
    ) {
        is VariableDeclarator -> located
        is VariableDeclarationExpr -> located.variables.singleOrNull { it.nameAsString == ref.nameAsString }
        else -> null
    }

    private fun uses(unit: CompilationUnit, declaration: VariableDeclarator): List<MethodCallExpr> {
        val statement = declaration.parentNode.orElseThrow().parentNode.orElseThrow()
        val block = statement.parentNode.orElse(null) as? BlockStmt
            ?: throw Hold("local declaration is not a direct statement in a lexical block")
        if (block.findCompilationUnit().orElse(null) !== unit) throw Hold("local outside current source")
        val result = mutableListOf<MethodCallExpr>()
        for (ref in block.findAll(NameExpr::class.java)) {
            if (ref.nameAsString != declaration.nameAsString) continue
            val actual = binding(ref) ?: throw Hold("same-spelled local use is unresolved")
            if (actual !== declaration) continue
            val a = boundaries(declaration)
            val b = boundaries(ref)
            if (a.size != b.size || a.indices.any { a[it] !== b[it] }) throw Hold("NBT object captured in another execution scope")
            val receiver = ref.parentNode.orElse(null) as? MethodCallExpr ?: throw Hold("NBT object escapes local native access")
            if (receiver.scope.orElse(null) !== ref) throw Hold("NBT object passed to a foreign consumer")
            result += receiver
        }
        return result
    }

    private fun boundaries(node: Node): List<Node> =
        generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .filter {
                it is CallableDeclaration<*> || it is LambdaExpr || it is TypeDeclaration<*> ||
                    (it is ObjectCreationExpr && it.anonymousClassBody.isPresent)
            }.toList()

}
