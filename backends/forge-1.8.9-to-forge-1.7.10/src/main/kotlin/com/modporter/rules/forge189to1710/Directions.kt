package com.modporter.rules.forge189to1710

import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*

internal const val FACING = "net.minecraft.util.EnumFacing"
internal const val DIRECTION = "net.minecraftforge.common.util.ForgeDirection"
internal val sharedFaces = setOf("DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST")
internal val offsets = mapOf("getFrontOffsetX" to "offsetX", "getFrontOffsetY" to "offsetY", "getFrontOffsetZ" to "offsetZ")

private fun JavaPlan.constant(face: FieldAccessExpr): String {
    if (!exact(face.scope.toString(), FACING)) fail(face, Rule.DIRECTION, "Unknown direction owner")
    requireInput(face.nameAsString in sharedFaces) { "Unshared EnumFacing constant" }
    return "$DIRECTION.${face.nameAsString}"
}

private fun JavaPlan.offset(expr: Expression, target: String) {
    val call = expr.parent as? MethodCallExpr
    if (call == null || call.scope.orElse(null) !== expr || call.arguments.isNotEmpty() ||
        call.typeArguments.isPresent || call.nameAsString !in offsets)
        fail(expr, Rule.DIRECTION, "Only shared direction offsets are proven")
    method(call, Rule.DIRECTION)
    replace(call, "$target.${offsets.getValue(call.nameAsString)}", Rule.DIRECTION)
}

internal fun JavaPlan.directions() {
    for (v in unit.findAll(VariableDeclarator::class.java).filter { exact(it.typeAsString, FACING) }) {
        local(v, Rule.DIRECTION) { stmt, reads ->
            val face = v.initializer.orElse(null) as? FieldAccessExpr
                ?: fail(v, Rule.DIRECTION, "Expected one of the six direction constants")
            replace(stmt, "final $DIRECTION ${v.nameAsString} = ${constant(face)};", Rule.DIRECTION)
            for (read in reads) offset(read, read.nameAsString)
        }
    }
    for (face in unit.findAll(FieldAccessExpr::class.java)) {
        if (!covered(face) && exact(face.scope.toString(), FACING)) offset(face, constant(face))
    }
}
