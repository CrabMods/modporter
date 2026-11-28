package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit

/** Blueprint spawn data carries six directions. The target hanging entity's ordinary setter only accepts four. */
internal object Neo2612CreateBlueprintDirection {
    fun plan(unit: CompilationUnit, pinnedCreate: Boolean): List<() -> Unit> {
        val blueprint = unit.getClassByName("BlueprintEntity").orElse(null) ?: return emptyList()
        if (!pinnedCreate || blueprint.fullyQualifiedName.orElse(null) != OWNER) return emptyList()
        val data = blueprint.getMethodsByName("defineSynchedData").single()
        val body = data.body.orElseThrow()
        require(body.statements.isEmpty() && data.parameters.size == 1 && blueprint.getFieldByName("direction").isEmpty &&
            blueprint.getMethodsByName("getDirection").isEmpty() && blueprint.getMethodsByName("setDirectionRaw").isEmpty()) {
            "Create blueprint direction and sync declarations differ from the audited source"
        }
        val builder = data.getParameter(0).nameAsString
        return listOf({
            body.addStatement("super.defineSynchedData($builder);")
            blueprint.members.addFirst(StaticJavaParser.parseBodyDeclaration(
                "protected net.minecraft.core.Direction direction = net.minecraft.core.Direction.SOUTH;"
            ))
            blueprint.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public net.minecraft.core.Direction getDirection() { return this.direction; }
            """.trimIndent()))
            blueprint.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                protected void setDirectionRaw(net.minecraft.core.Direction facing) { this.direction = facing; }
            """.trimIndent()))
            blueprint.addMember(StaticJavaParser.parseBodyDeclaration("""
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

    private const val OWNER = "com.simibubi.create.content.equipment.blueprint.BlueprintEntity"
}
