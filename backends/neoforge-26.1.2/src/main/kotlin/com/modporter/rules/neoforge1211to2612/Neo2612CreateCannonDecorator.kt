package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Path

/** The half-size ammo item sits above the cannon and its bar, and below the count text. */
internal class Neo2612CreateCannonDecorator(private val project: Path, private val mixins: Neo2612GeneratedMixins) {
    private val snapshot = Neo2612CreateSourceSnapshot()

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.fullyQualifiedName.orElse(null) != OWNER || !snapshot.matches(project)) return null
        val decorator = owner.fields.flatMap { it.variables }.single { it.nameAsString == "DECORATOR" }
        require(decorator.typeAsString == "IItemDecorator")
        val lambda = decorator.initializer.orElseThrow().asLambdaExpr()
        require(lambda.parameters.map { it.nameAsString } == listOf("guiGraphics", "font", "stack", "xOffset", "yOffset"))
        val body = lambda.body.asBlockStmt()
        val pose = body.findAll(VariableDeclarator::class.java).single { it.typeAsString == "PoseStack" }
        require(pose.nameAsString == "poseStack" && pose.initializer.orElseThrow().toString() == "guiGraphics.pose()")
        val operations = body.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == "poseStack" }
        require(operations.map(Any::toString) == listOf(
            "poseStack.pushPose()", "poseStack.translate(xOffset, yOffset + 8, 100)",
            "poseStack.scale(.5f, .5f, .5f)", "poseStack.popPose()"))
        val item = body.findAll(MethodCallExpr::class.java).single { it.toString() == "guiGraphics.renderItem(ammo.stack(), 0, 0)" }
        val resource = "/rules/neoforge1211to2612/LegacyCannonDecoratorCount.java.template"
        val source = requireNotNull(javaClass.getResourceAsStream(resource)).bufferedReader().use { it.readText() }
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyCannonDecoratorCount", source, "net.minecraft.client.gui.GuiGraphicsExtractor",
            "net/minecraft/client/gui/GuiGraphicsExtractor.java",
            "5dc724e2ba65106e86634276c20da932a6b33a9aa59c31a59069d5981fe453cc",
            Neo2612GeneratedMixins.Side.CLIENT, family = "Create cannon ammo decoration"
        ))
        return listOf({
            pose.setType("org.joml.Matrix3x2fStack")
            operations[0].setName("pushMatrix")
            operations[1].arguments.removeLast()
            operations[2].arguments.removeLast()
            operations[3].setName("popMatrix")
            item.setName("item")
        })
    }

    private companion object {
        const val OWNER = "com.simibubi.create.content.equipment.potatoCannon.PotatoCannonItemRenderer"
    }
}
