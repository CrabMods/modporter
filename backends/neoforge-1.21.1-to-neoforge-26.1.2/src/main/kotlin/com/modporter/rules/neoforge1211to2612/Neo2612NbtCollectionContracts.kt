package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * Rewrites 1.21.1 NBT CollectionTag / ByteArrayTag / IntArrayTag / LongArrayTag List-backed members
 * (`getElementType()`, `CollectionTag#add`, `arrayTag.contains(...)`, `Lists.transform(arrayTag, fn)`,
 * and enhanced-for over `ByteTag`/`IntTag`/`LongTag`) to `LegacyNbtCollections`.
 */
internal class Neo2612NbtCollectionContracts {
    private val users = mutableSetOf<Path>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val helper = helper(project)

        fun resolvedErasedFqn(expr: Expression): String? = runCatching {
            Neo2612Resolution.erased(expr, types)?.qualifiedName
                ?: Neo2612Resolution.type(expr, types).takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
        }.getOrNull()

        fun wrapCall(call: MethodCallExpr, helperMethod: String, args: List<Expression>) {
            users.add(project)
            actions += call to {
                val movedArgs = args.map { arg ->
                    val placeholder = NullLiteralExpr()
                    if (arg.parentNode.isPresent) {
                        arg.replace(placeholder)
                    }
                    arg
                }
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), helperMethod)
                movedArgs.forEach { replacement.addArgument(it) }
                check(call.replace(replacement)) { "Failed to replace NBT collection call: $call" }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when (call.nameAsString) {
                "getElementType" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val receiver = call.scope.orElse(null) ?: continue
                    val ownerFqn = runCatching {
                        Neo2612Resolution.method(call, types).declaringType().qualifiedName
                    }.getOrNull() ?: resolvedErasedFqn(receiver)
                    if (ownerFqn !in COLLECTION_TYPES) continue
                    wrapCall(call, "getElementType", listOf(receiver))
                }
                "add" -> {
                    if (call.arguments.size != 1) continue
                    val receiver = call.scope.orElse(null) ?: continue
                    val receiverType = resolvedErasedFqn(receiver)
                    // ListTag keeps AbstractList#add in 26.1.2; only static CollectionTag variables/casts lost List#add.
                    if (receiverType != COLLECTION_TAG) continue
                    val declaring = runCatching {
                        Neo2612Resolution.method(call, types).declaringType().qualifiedName
                    }.getOrNull()
                    if (declaring != null && declaring !in setOf(
                            COLLECTION_TAG,
                            "java.util.List",
                            "java.util.Collection",
                            "java.util.AbstractList",
                            "java.util.AbstractCollection"
                        )
                    ) continue
                    wrapCall(call, "add", listOf(receiver, call.getArgument(0)))
                }
                "contains" -> {
                    if (call.arguments.size != 1) continue
                    val receiver = call.scope.orElse(null) ?: continue
                    val receiverType = resolvedErasedFqn(receiver)
                    if (receiverType !in ARRAY_TYPES) continue
                    val declaring = runCatching {
                        Neo2612Resolution.method(call, types).declaringType().qualifiedName
                    }.getOrNull()
                    if (declaring != null && declaring !in (ARRAY_TYPES + setOf(
                            COLLECTION_TAG,
                            "java.util.List",
                            "java.util.Collection",
                            "java.util.AbstractList",
                            "java.util.AbstractCollection"
                        ))
                    ) continue
                    wrapCall(call, "contains", listOf(receiver, call.getArgument(0)))
                }
                "transform" -> {
                    if (call.arguments.size != 2) continue
                    val declaring = runCatching {
                        Neo2612Resolution.method(call, types).declaringType().qualifiedName
                    }.getOrNull()
                    if (declaring != Neo2612Resolution.guavaOwner("collect.Lists")) continue
                    val listArg = call.getArgument(0)
                    if (resolvedErasedFqn(listArg) !in ARRAY_TYPES) continue
                    users.add(project)
                    actions += listArg to {
                        val placeholder = NullLiteralExpr()
                        check(listArg.replace(placeholder))
                        val wrapped = MethodCallExpr(StaticJavaParser.parseExpression(helper), "asList", NodeList(listArg))
                        check(placeholder.replace(wrapped))
                    }
                }
            }
        }

        for (stmt in unit.findAll(ForEachStmt::class.java)) {
            val varType = stmt.variable.variables.singleOrNull()?.type ?: continue
            val varFqn = runCatching { varType.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (varFqn !in ARRAY_ELEMENT_TYPES) continue
            val iterExpr = stmt.iterable
            val iterFqn = resolvedErasedFqn(iterExpr) ?: continue
            if (iterFqn !in ARRAY_TYPES) continue
            users.add(project)
            actions += stmt to {
                val currentIter = stmt.iterable
                val placeholder = NullLiteralExpr()
                stmt.setIterable(placeholder)
                val wrapped = MethodCallExpr(StaticJavaParser.parseExpression(helper), "asList", NodeList(currentIter))
                stmt.setIterable(wrapped)
            }
        }

        return actions
    }

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "NBT collection adapter needs a literal owning mod_id or rootProject.name"
        }
        return "com.modporter.generated.$owner.v2612.nbt.LegacyNbtCollections"
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in users) return emptyMap()
        val qualified = helper(project)
        val template = requireNotNull(
            javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyNbtCollections.java.template")
        ).bufferedReader().use { it.readText() }
        val source = template.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    companion object {
        private const val COLLECTION_TAG = "net.minecraft.nbt.CollectionTag"
        private const val LIST_TAG = "net.minecraft.nbt.ListTag"
        private const val BYTE_ARRAY_TAG = "net.minecraft.nbt.ByteArrayTag"
        private const val INT_ARRAY_TAG = "net.minecraft.nbt.IntArrayTag"
        private const val LONG_ARRAY_TAG = "net.minecraft.nbt.LongArrayTag"
        private val ARRAY_TYPES = setOf(BYTE_ARRAY_TAG, INT_ARRAY_TAG, LONG_ARRAY_TAG)
        private val COLLECTION_TYPES = ARRAY_TYPES + setOf(COLLECTION_TAG, LIST_TAG)
        private val ARRAY_ELEMENT_TYPES = setOf(
            "net.minecraft.nbt.ByteTag",
            "net.minecraft.nbt.IntTag",
            "net.minecraft.nbt.LongTag"
        )
        val names = listOf("CollectionTag", "ListTag", "ByteArrayTag", "IntArrayTag", "LongArrayTag", "getElementType")
    }
}
