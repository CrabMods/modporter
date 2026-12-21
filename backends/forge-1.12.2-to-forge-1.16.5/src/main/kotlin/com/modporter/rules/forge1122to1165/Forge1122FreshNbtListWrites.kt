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
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Fresh homogeneous native compound collections only. This is not an NBT list API alias table. */
internal object Forge1122FreshNbtListWrites {
    const val RULE = "forge1122-1165.fresh-homogeneous-nbt-list-write"
    private const val LIST = "net.minecraft.nbt.NBTTagList"
    private const val COMPOUND = NbtCompoundCalls.OWNER
    private const val BASE = "net.minecraft.nbt.NBTBase"

    data class Plan(val types: List<ClassOrInterfaceType>, val calls: List<MethodCallExpr>, val refused: List<String>)
    private class Hold(message: String) : RuntimeException(message)
    private data class Local(val binding: VariableDeclarator, val declaration: VariableDeclarationExpr,
                             val statement: ExpressionStmt, val block: BlockStmt)

    fun inspect(unit: CompilationUnit, compounds: NbtCompoundCalls.Result,
                compoundTypes: List<ClassOrInterfaceType>): Plan {
        val types = mutableListOf<ClassOrInterfaceType>()
        val calls = mutableListOf<MethodCallExpr>()
        val refused = mutableListOf<String>()
        for (created in unit.findAll(ObjectCreationExpr::class.java)) {
            if (created.type.nameAsString != "NBTTagList") continue
            val owner = runCatching { created.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (owner != LIST) continue
            try {
                verifyNew(created, LIST)
                val list = local(created.parentNode.orElse(null) as? VariableDeclarator)
                val listType = nativeType(list.binding, LIST)
                if (list.binding.initializer.orElse(null) !== created || listType.scope.isPresent ||
                    created.type.scope.isPresent)
                    throw Hold("original list declaration and constructor must have ordinary unqualified spelling")
                val append = mutableListOf<MethodCallExpr>()
                val attach = mutableListOf<MethodCallExpr>()
                for (ref in list.block.findAll(NameExpr::class.java)) {
                    if (ref.nameAsString != list.binding.nameAsString) continue
                    val binding = binding(ref) ?: throw Hold("unresolved same-spelled list reference")
                    if (binding !== list.binding) continue
                    if (!sameBoundary(list.binding, ref)) throw Hold("list reference captured in other execution scope")
                    val call = ref.parentNode.orElse(null) as? MethodCallExpr
                        ?: throw Hold("list reference is not an exact append or joint attach")
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt
                        ?: throw Hold("append and attach require standalone statements")
                    if (stmt.parentNode.orElse(null) is LambdaExpr)
                        throw Hold("expression lambda return may change")
                    if (call.scope.orElse(null) === ref) {
                        verifyAppend(call, compoundTypes)
                        append += call
                    } else {
                        if (call.arguments.size != 2 || call.getArgument(1) !== ref ||
                            compounds.edits.none {
                                it.call === call && it.call.nameAsString == "setTag" && it.replacement == "put"
                            }) throw Hold("list escapes without the exact joint native compound attachment")
                        val receiver = call.scope.orElse(null) as? NameExpr
                            ?: throw Hold("attachment receiver is not an exact fresh compound local")
                        verifyCompound(binding(receiver), compoundTypes)
                        attach += call
                    }
                }
                val sink = attach.singleOrNull() ?: throw Hold("expected exactly one joint compound attachment")
                if (append.isEmpty()) throw Hold("expected at least one proved homogeneous append")
                val sinkStatement = sink.parentNode.orElseThrow() as ExpressionStmt
                val parent = sinkStatement.parentNode.orElse(null)
                val directSink = when {
                    parent === list.block -> sinkStatement
                    parent is IfStmt -> parent.takeIf { it.thenStmt === sinkStatement && it.elseStmt.isEmpty }
                    parent is BlockStmt -> (parent.parentNode.orElse(null) as? IfStmt)?.takeIf {
                        it.thenStmt === parent && it.elseStmt.isEmpty && parent.statements.size == 1
                    }
                    else -> null
                } ?: throw Hold("attachment is not a single ordered sibling or a lone guarded then statement")
                val end = list.block.statements.indexOfFirst { it === directSink }
                val begin = list.block.statements.indexOfFirst { it === list.statement }
                if (begin < 0 || end <= begin) throw Hold("attachment may run before all appends")
                for (call in append) {
                    val sibling = generateSequence<Node>(call) { it.parentNode.orElse(null) }
                        .firstOrNull { it.parentNode.orElse(null) === list.block } as? Statement
                    val slot = list.block.statements.indexOfFirst { it === sibling }
                    if (slot <= begin || slot >= end) throw Hold("list may be touched after attachment")
                }
                types += listType
                types += created.type
                calls += append
            } catch (held: Hold) {
                refused += "${created.begin.map { it.line }.orElse(0)} fresh native NBT list held: ${held.message}"
            }
        }
        return Plan(types, calls, refused)
    }

    private fun verifyAppend(call: MethodCallExpr, compoundTypes: List<ClassOrInterfaceType>) {
        if (call.nameAsString != "appendTag" || call.arguments.size != 1 || call.typeArguments.isPresent)
            throw Hold("list operation is not the permitted append")
        val method = runCatching { call.resolve() }.getOrNull() ?: throw Hold("native append owner is unresolved")
        if (method.isStatic || method.declaringType().qualifiedName != LIST || method.numberOfParams != 1 ||
            method.getParam(0).type.describe() != BASE || method.returnType.describe() != "void")
            throw Hold("append descriptor is not the native homogeneous candidate")
        when (val item = call.getArgument(0)) {
            is NameExpr -> verifyCompound(binding(item), compoundTypes)
            is ObjectCreationExpr -> {
                verifyNew(item, COMPOUND)
                if (compoundTypes.none { it === item.type }) throw Hold("fresh item type missing immutable joint compound edit")
            }
            else -> throw Hold("append item may be null, End, heterogeneous, or produced by an unproved factory")
        }
    }

    private fun verifyCompound(binding: VariableDeclarator?, compoundTypes: List<ClassOrInterfaceType>) {
        val local = local(binding)
        val type = nativeType(local.binding, COMPOUND)
        val created = local.binding.initializer.orElse(null) as? ObjectCreationExpr
            ?: throw Hold("compound local is not a fresh native constructor result")
        verifyNew(created, COMPOUND)
        if (compoundTypes.none { it === type } || compoundTypes.none { it === created.type })
            throw Hold("compound local constructor/type missing immutable joint compound edit")
    }

    private fun verifyNew(node: ObjectCreationExpr, owner: String) {
        if (node.arguments.isNotEmpty() || node.scope.isPresent || node.typeArguments.isPresent ||
            node.anonymousClassBody.isPresent || node.type.annotations.isNotEmpty() || node.type.typeArguments.isPresent)
            throw Hold("constructor is not an ordinary exact fresh native no-argument value")
        val ctor = runCatching { node.resolve() }.getOrNull() ?: throw Hold("native constructor unresolved")
        if (ctor.declaringType().qualifiedName != owner || ctor.numberOfParams != 0)
            throw Hold("constructor is not the exact native no-argument owner")
    }

    private fun nativeType(binding: VariableDeclarator, owner: String): ClassOrInterfaceType {
        val type = binding.type as? ClassOrInterfaceType ?: throw Hold("not a native class occurrence")
        if (type.annotations.isNotEmpty() || type.typeArguments.isPresent ||
            runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() != owner)
            throw Hold("local type is not the exact native class occurrence")
        return type
    }

    private fun local(binding: VariableDeclarator?): Local {
        val value = binding ?: throw Hold("local source binding is unknown")
        val declaration = value.parentNode.orElse(null) as? VariableDeclarationExpr
            ?: throw Hold("value is not a direct local declaration")
        if (!declaration.isFinal || declaration.variables.size != 1)
            throw Hold("value is not a single final local")
        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt
            ?: throw Hold("value is not declared by a lexical statement")
        val block = statement.parentNode.orElse(null) as? BlockStmt
            ?: throw Hold("value is not declared in a lexical block")
        return Local(value, declaration, statement, block)
    }

    private fun binding(ref: NameExpr): VariableDeclarator? = when (
        val node = runCatching { ref.resolve().toAst().orElse(null) }.getOrNull()
    ) {
        is VariableDeclarator -> node
        is VariableDeclarationExpr -> node.variables.singleOrNull { it.nameAsString == ref.nameAsString }
        else -> null
    }

    private fun sameBoundary(a: Node, b: Node): Boolean {
        fun edges(node: Node) = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .filter { it is CallableDeclaration<*> || it is LambdaExpr || it is TypeDeclaration<*> ||
                (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) }.toList()
        val one = edges(a)
        val two = edges(b)
        return one.size == two.size && one.indices.all { one[it] === two[it] }
    }
}
