package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration

/** Hanging entity spawn data with six directions when the target setter only accepts horizontal four. */
internal object Neo2612LegacyBlueprintDirection {
    private const val HANGING_ENTITY = "net.minecraft.world.entity.decoration.HangingEntity"

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val entity = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (entity.isInterface) return emptyList()
        val isHanging = runCatching {
            entity.resolve().allAncestors.any { it.qualifiedName == HANGING_ENTITY }
        }.getOrDefault(false)
        if (!isHanging) return emptyList()
        if (entity.getFieldByName("verticalOrientation").isEmpty) return emptyList()
        val data = entity.getMethodsByName("defineSynchedData").singleOrNull() ?: return emptyList()
        val body = data.body.orElse(null) ?: return emptyList()
        if (!body.statements.isEmpty() || data.parameters.size != 1) return emptyList()
        if (entity.getFieldByName("direction").isPresent ||
            entity.getMethodsByName("getDirection").isNotEmpty() ||
            entity.getMethodsByName("setDirectionRaw").isNotEmpty()) {
            return emptyList()
        }
        val hasUpdateFacing = entity.getMethodsByName("updateFacingWithBoundingBox").any { it.parameters.size == 2 }
        if (!hasUpdateFacing) return emptyList()

        val builder = data.getParameter(0).nameAsString
        val box = entity.getMethodsByName("calculateBoundingBox").singleOrNull { method ->
            method.parameters.size == 2 && method.getParameter(0).nameAsString.startsWith("modporterAnchor") &&
                method.getParameter(1).nameAsString.startsWith("modporterFacing")
        }
        val staleGuards = box?.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).orEmpty().filter {
            val guard = it.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.IfStmt
            guard != null && guard.thenStmt === it && guard.condition.toString() in setOf("this.direction == null", "this.verticalOrientation == null")
                && it.expression.orElse(null)?.toString() == "this.getBoundingBox()"
        }
        return listOf({
            for (guard in staleGuards) guard.setExpression(StaticJavaParser.parseExpression(
                "this.getBoundingBox().move(this.position().subtract(this.getBoundingBox().getCenter()))"))
            body.addStatement("super.defineSynchedData($builder);")
            entity.members.addFirst(StaticJavaParser.parseBodyDeclaration(
                "protected net.minecraft.core.Direction direction = net.minecraft.core.Direction.SOUTH;"
            ))
            entity.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public net.minecraft.core.Direction getDirection() { return this.direction; }
            """.trimIndent()))
            entity.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                protected void setDirectionRaw(net.minecraft.core.Direction facing) { this.direction = facing; }
            """.trimIndent()))
            entity.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                protected void setDirection(net.minecraft.core.Direction facing) {
                    if (facing.getAxis().isHorizontal()) {
                        super.setDirection(facing);
                        return;
                    }
                    this.updateFacingWithBoundingBox(facing,
                        this.verticalOrientation == null ? net.minecraft.core.Direction.DOWN : this.verticalOrientation);
                }
            """.trimIndent()))
        })
    }
}
