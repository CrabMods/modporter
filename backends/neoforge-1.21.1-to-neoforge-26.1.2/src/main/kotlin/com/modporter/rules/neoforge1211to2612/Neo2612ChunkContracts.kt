package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver

/**
 * Chunk position and chunk dirty-flag contracts (26.1.2 `world/level/ChunkPos.java`, `world/level/chunk/ChunkAccess.java`).
 *
 * - `ChunkPos` became `record ChunkPos(int x, int z)`: `new ChunkPos(BlockPos)` is `ChunkPos.containing(BlockPos)` and
 *   `new ChunkPos(long)` is `ChunkPos.unpack(long)` (identical bodies), and the public final fields `x`/`z` are read
 *   through the record accessors `x()`/`z()`.
 * - `ChunkAccess.setUnsaved(true)` is `markUnsaved()` (a `LevelChunk` also reports itself to the chunk map's save
 *   queue, which is how 26.1.2 finds the chunks a 1.21.1 save scanned by flag); `setUnsaved(false)` as a statement is
 *   `tryMarkSaved()`, which clears the flag. A non-literal argument has no single target call and stays unmigrated.
 */
internal object Neo2612ChunkContracts {
    private const val CHUNK_POS = "net.minecraft.world.level.ChunkPos"
    private const val CHUNK_ACCESS = "net.minecraft.world.level.chunk.ChunkAccess"
    val names = listOf(CHUNK_POS, CHUNK_ACCESS)

    fun plan(unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "ChunkPos" || creation.arguments.size != 1 || creation.anonymousClassBody.isPresent) continue
            // An unbound creation stays: the record has no one-argument constructor in the target compiler.
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: continue
            if (constructor.declaringType().qualifiedName != CHUNK_POS) continue
            val factory = when (constructor.getParam(0).type.describe()) {
                "net.minecraft.core.BlockPos" -> "containing"
                "long" -> "unpack"
                else -> continue
            }
            actions += creation to {
                val argument = creation.getArgument(0)
                val placeholder = NullLiteralExpr()
                argument.replace(placeholder)
                val call = MethodCallExpr(StaticJavaParser.parseExpression(creation.type.asString()), factory, NodeList(argument))
                creation.replace(call)
            }
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString != "x" && access.nameAsString != "z") continue
            // An unbound read stays: the record's private component field rejects it in the target compiler.
            val field = runCatching { Neo2612Resolution.field(access, types) }.getOrNull() ?: continue
            if (!field.isField || field.asField().declaringType().qualifiedName != CHUNK_POS) continue
            val parent = access.parentNode.orElse(null)
            require(!(parent is AssignExpr && parent.target === access) && !(parent is UnaryExpr)) { "ChunkPos component is written: $parent" }
            actions += access to {
                val scope = access.scope
                val placeholder = NullLiteralExpr()
                scope.replace(placeholder)
                access.replace(MethodCallExpr(scope, access.nameAsString))
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "setUnsaved" || call.arguments.size != 1) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            if (owner.qualifiedName != CHUNK_ACCESS && runCatching { owner.allAncestors.none { it.qualifiedName == CHUNK_ACCESS } }.getOrDefault(true)) continue
            val flag = call.getArgument(0) as? BooleanLiteralExpr ?: continue
            if (!flag.value && call.parentNode.orElse(null) !is ExpressionStmt) continue
            actions += call to {
                call.setName(if (flag.value) "markUnsaved" else "tryMarkSaved")
                call.arguments.clear()
            }
        }
        return actions
    }
}
