package com.modporter.rules.forge189to1710

import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*

internal const val WORLD = "net.minecraft.world.World"
internal const val BLOCKS = "net.minecraft.init.Blocks"
internal const val POSITION = "net.minecraft.util.BlockPos"
internal const val STATE = "net.minecraft.block.state.IBlockState"
internal const val BLOCK = "net.minecraft.block.Block"
internal val coordinateCalls = mapOf("getTileEntity" to "Lnet/minecraft/tileentity/TileEntity;",
    "isAirBlock" to "Z", "markBlockForUpdate" to "V", "setBlockToAir" to "Z")

private fun JavaPlan.integer(expr: Expression): String {
    val value = expr.toString()
    if (expr is NameExpr && parameter(expr, expr.nameAsString, "int", Rule.POSITION)) return value
    if (value.matches(Regex("""-?(0|[1-9]\d*)""")) && value.toIntOrNull() != null) return value
    fail(expr, Rule.POSITION, "Expected an int parameter or signed decimal int literal")
}

private fun JavaPlan.coordinates(expr: Expression): List<String> {
    if (expr !is ObjectCreationExpr || !exact(expr.type.toString(), POSITION) ||
        expr.scope.isPresent || expr.anonymousClassBody.isPresent || expr.typeArguments.isPresent ||
        expr.arguments.size != 3) fail(expr, Rule.POSITION, "Expected new BlockPos(int, int, int)")
    return expr.arguments.map { integer(it) }
}

private data class PairValue(val block: String, val meta: String)

// Wool uses the same sixteen dye metadata values. Arbitrary Block implementations
// can discard, normalize or reinterpret metadata in getStateFromMeta.
private fun JavaPlan.wool(expr: Expression): PairValue {
    val call = expr as? MethodCallExpr ?: fail(expr, Rule.STATE, "No proven metadata constructor")
    val field = call.scope.orElse(null) as? FieldAccessExpr
    val meta = call.arguments.singleOrNull()
    if (field == null || !exact(field.scope.toString(), BLOCKS) || field.nameAsString != "wool" ||
        call.nameAsString != "getStateFromMeta" || call.typeArguments.isPresent ||
        meta !is IntegerLiteralExpr || meta.value !in (0..15).map { it.toString() })
        fail(call, Rule.STATE, "Only Blocks.wool.getStateFromMeta with a literal 0..15 is proven")
    return PairValue(field.toString(), meta.value)
}

private fun JavaPlan.projection(read: NameExpr, pair: PairValue) {
    val call = read.parent as? MethodCallExpr ?: fail(read, Rule.STATE, "State escapes its local scope")
    if (call.nameAsString == "getMetaFromState" && call.arguments.singleOrNull() === read) {
        val block = call.scope.orElse(null) as? MethodCallExpr
        if (block == null || block.nameAsString != "getBlock" || block.arguments.isNotEmpty() ||
            block.typeArguments.isPresent || call.typeArguments.isPresent ||
            block.scope.orElse(null)?.toString() != read.nameAsString)
            fail(call, Rule.STATE, "Metadata owner differs from the state")
        replace(call, pair.meta, Rule.STATE)
    } else if (call.nameAsString == "getBlock" && call.scope.orElse(null) === read &&
        call.arguments.isEmpty() && !call.typeArguments.isPresent) {
        val outer = call.parent as? MethodCallExpr
        if (outer != null && outer.scope.orElse(null) === call && outer.nameAsString == "getMetaFromState") {
            if (outer.arguments.singleOrNull()?.toString() != read.nameAsString)
                fail(outer, Rule.STATE, "Different metadata argument")
            // Replaced once, when visiting the argument.
        } else replace(call, pair.block, Rule.STATE)
    } else fail(call, Rule.STATE, "Unsupported state use")
}

internal fun JavaPlan.worldPositions() {
    val positions = java.util.IdentityHashMap<NameExpr, List<String>>()
    val states = java.util.IdentityHashMap<NameExpr, PairValue>()
    for (v in unit.findAll(VariableDeclarator::class.java)) {
        val name = v.nameAsString
        when {
            exact(v.typeAsString, POSITION) -> local(v, Rule.POSITION) { stmt, reads ->
                val xyz = coordinates(v.initializer.orElseThrow())
                val names = listOf("X", "Y", "Z").map { fresh(name + it, v, Rule.POSITION) }
                replace(stmt, "final int " + names.zip(xyz).joinToString(", ") { (n, x) -> "$n = $x" } + ";", Rule.POSITION)
                reads.forEach { positions[it] = names }
            }
            exact(v.typeAsString, STATE) -> local(v, Rule.STATE) { stmt, reads ->
                val init = wool(v.initializer.orElseThrow())
                val pair = PairValue(fresh(name + "Block", v, Rule.STATE), fresh(name + "Meta", v, Rule.STATE))
                replace(stmt, "final $BLOCK ${pair.block} = ${init.block}; final int ${pair.meta} = ${init.meta};", Rule.STATE)
                reads.forEach { states[it] = pair }
            }
        }
    }
    val worldNames = unit.findAll(VariableDeclarator::class.java).filter { exact(it.typeAsString, WORLD) }
        .map { it.nameAsString }.toSet()
    val calls = unit.findAll(MethodCallExpr::class.java)
    for (call in calls) {
        val op = call.nameAsString
        if (op !in coordinateCalls && op != "getBlockState" && op != "setBlockState") continue
        val pos = call.arguments.firstOrNull()
        val receiver = call.scope.orElse(null) as? NameExpr
        val knownPosition = (pos is ObjectCreationExpr && exact(pos.type.toString(), POSITION)) ||
            (pos is NameExpr && positions.containsKey(pos))
        val worldParameter = receiver != null && call.findAncestor(MethodDeclaration::class.java)
            .orElse(null)?.parameters?.any { it.nameAsString == receiver.nameAsString && exact(it.typeAsString, WORLD) } == true
        val scope = call.scope.orElse(null)
        val worldVariable = (receiver != null && receiver.nameAsString in worldNames) ||
            (scope is FieldAccessExpr && scope.nameAsString in worldNames)
        if (!knownPosition && !worldParameter && !worldVariable) continue
        if (receiver == null || !parameter(call, receiver.nameAsString, WORLD, Rule.POSITION) ||
            call.typeArguments.isPresent || pos == null)
            fail(call, Rule.POSITION, "Expected a direct, explicitly typed World parameter")
        val args = if (pos is NameExpr) positions[pos] ?: fail(pos, Rule.POSITION, "Unknown position")
            else coordinates(pos)
        val xyz = args.joinToString(", ")
        val world = receiver.nameAsString
        if (op == "setBlockState") {
            if (call.arguments.size != 3) fail(call, Rule.STATE, "Explicit update flags required")
            val state = call.arguments[1]
            val pair = if (state is NameExpr) states[state] ?: fail(state, Rule.STATE, "Unknown state")
                else wool(state)
            val flags = integer(call.arguments[2])
            replace(call, "$world.setBlock($xyz, ${pair.block}, ${pair.meta}, $flags)", Rule.STATE)
        } else {
            if (call.arguments.size != 1) fail(call, Rule.POSITION, "Unsupported World overload")
            if (op == "getBlockState") {
                val outer = call.parent as? MethodCallExpr
                if (outer == null || outer.scope.orElse(null) !== call || outer.nameAsString != "getBlock" ||
                    outer.arguments.isNotEmpty() || outer.typeArguments.isPresent)
                    fail(call, Rule.STATE, "Cannot split a world state into independent reads")
                replace(outer, "$world.getBlock($xyz)", Rule.POSITION)
            } else replace(call, "$world.$op($xyz)", Rule.POSITION)
        }
    }
    for (read in positions.keys) if (!covered(read)) fail(read, Rule.POSITION, "Unproven BlockPos use")
    for ((read, pair) in states.entries.sortedBy { it.key.begin.orElseThrow() }) {
        if (!covered(read)) projection(read, pair)
    }
    for (read in states.keys) if (!covered(read)) fail(read, Rule.STATE, "Unproven IBlockState use")

    // A chained state expression can contain no IBlockState type token at all.
    val blockNames = unit.findAll(Parameter::class.java).filter { exact(it.typeAsString, BLOCK) }
        .map { it.nameAsString } + unit.findAll(VariableDeclarator::class.java)
        .filter { exact(it.typeAsString, BLOCK) }.map { it.nameAsString }
    for (call in calls) {
        if (covered(call) || call.nameAsString !in setOf("getStateFromMeta", "getDefaultState", "getMetaFromState")) continue
        val owner = call.scope.orElse(null)
        if ((owner is NameExpr && owner.nameAsString in blockNames) ||
            (owner is FieldAccessExpr && (exact(owner.scope.toString(), BLOCKS) || owner.nameAsString in blockNames)))
            fail(call, Rule.STATE, "Unproven block state expression")
    }
}
