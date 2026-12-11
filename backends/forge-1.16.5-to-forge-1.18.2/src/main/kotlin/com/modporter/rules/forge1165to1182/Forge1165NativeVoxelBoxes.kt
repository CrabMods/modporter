package com.modporter.rules.forge1165to1182

import com.sun.source.tree.ExpressionTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.Tree
import com.sun.source.tree.UnaryTree
import com.sun.source.util.Trees
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** Old AABB normalized its vertices. The target factory rejects reversed vertices
 * and culls very thin shapes, so an unrestricted static rename is not valid. */
internal object Forge1165NativeVoxelBoxes {
    const val oldBlock = "net.minecraft.block.Block"
    const val oldShape = "net.minecraft.util.math.shapes.VoxelShape"
    const val newBlock = "net.minecraft.world.level.block.Block"
    const val newShape = "net.minecraft.world.phys.shapes.VoxelShape"
    const val oldMethod = "makeCuboidShape"
    const val newMethod = "box"

    fun exact(method: ExecutableElement?, trees: Trees, old: Boolean): Boolean {
        if (method == null) return false
        val owner = method.enclosingElement as? TypeElement ?: return false
        val result = (method.returnType as? DeclaredType)?.asElement() as? TypeElement ?: return false
        return method.simpleName.contentEquals(if (old) oldMethod else newMethod) &&
            owner.qualifiedName.contentEquals(if (old) oldBlock else newBlock) &&
            result.qualifiedName.contentEquals(if (old) oldShape else newShape) &&
            trees.getPath(method) == null && trees.getPath(owner) == null && trees.getPath(result) == null &&
            method.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.STATIC)) &&
            method.parameters.size == 6 && method.parameters.all { it.asType().kind == TypeKind.DOUBLE } &&
            !method.isVarArgs
    }

    fun supported(arguments: List<ExpressionTree>): Boolean {
        if (arguments.size != 6) return false
        val values = arguments.map { operand ->
            val value = numericLiteral(operand) ?: return false
            // Keep the first proved geometry slice within ordinary block/model units.
            if (!value.isFinite() || value !in -4.0..32.0 || value.toRawBits() == Long.MIN_VALUE) return false
            value / 16.0
        }
        // First guard the target's distinct emptiness cutoff, then prove the
        // two stock factories choose the same coordinate representation.
        if ((0 until 3).any { axis -> values[axis + 3] - values[axis] < 1e-5 }) return false
        val old = (0 until 3).map { bits(values[it], values[it + 3], target = false) }
        val target = (0 until 3).map { bits(values[it], values[it + 3], target = true) }
        return (old.any { it < 0 } && target.any { it < 0 }) || old == target
    }

    // Forge 36.2.34 getPrecisionBits vs Forge 40.3.0 findBits. The first
    // floors with a fixed epsilon; the second rounds with a scaled epsilon.
    private fun bits(min: Double, max: Double, target: Boolean): Int {
        if (min < -1e-7 || max > 1.0000001) return -1
        for (bits in 0..3) {
            val scale = (1 shl bits).toDouble()
            val epsilon = if (target) 1e-7 * scale else 1e-7
            fun precise(value: Double): Boolean {
                val scaled = value * scale
                val integer = if (target) Math.round(scaled).toDouble() else Math.floor(scaled)
                return Math.abs(scaled - integer) < epsilon
            }
            if (precise(min) && precise(max)) return bits
        }
        return -1
    }

    private fun numericLiteral(expression: ExpressionTree): Double? = when (expression) {
        is LiteralTree -> (expression.value as? Number)?.toDouble()
        is ParenthesizedTree -> numericLiteral(expression.expression)
        is UnaryTree -> when (expression.kind) {
            Tree.Kind.UNARY_MINUS -> numericLiteral(expression.expression)?.let { -it }
            Tree.Kind.UNARY_PLUS -> numericLiteral(expression.expression)
            else -> null
        }
        else -> null
    }
}
