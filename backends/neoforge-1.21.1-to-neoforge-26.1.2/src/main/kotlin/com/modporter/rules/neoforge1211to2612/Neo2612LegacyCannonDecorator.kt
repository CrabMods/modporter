package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import java.nio.file.Path

/** Preserve item decorators that scale down and draw an extra icon into the 26.1.2 GUI matrix stack. */
internal class Neo2612LegacyCannonDecorator(
    private val project: Path,
    private val mixins: Neo2612GeneratedMixins,
    private val units: List<CompilationUnit> = emptyList()
) {
    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val ownerSimple = owner.nameAsString
        val matches = owner.fields.flatMap { it.variables }.mapNotNull { decorator ->
            if (decorator.typeAsString != "IItemDecorator") return@mapNotNull null
            val lambda = decorator.initializer.orElse(null)?.takeIf { it.isLambdaExpr }?.asLambdaExpr() ?: return@mapNotNull null
            if (lambda.parameters.map { it.nameAsString } != listOf("guiGraphics", "font", "stack", "xOffset", "yOffset")) return@mapNotNull null
            val body = lambda.body.takeIf { it.isBlockStmt }?.asBlockStmt() ?: return@mapNotNull null
            val pose = body.findAll(VariableDeclarator::class.java).singleOrNull {
                it.typeAsString == "PoseStack" && it.initializer.orElse(null)?.toString() == "guiGraphics.pose()"
            } ?: return@mapNotNull null
            val poseName = pose.nameAsString
            val operations = body.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == poseName }
            if (operations.size != 4 || operations[0].nameAsString != "pushPose" || operations[0].arguments.isNotEmpty() ||
                operations[1].nameAsString != "translate" || operations[1].arguments.size != 3 ||
                operations[2].nameAsString != "scale" || operations[2].arguments.size != 3 ||
                operations[3].nameAsString != "popPose" || operations[3].arguments.isNotEmpty()) return@mapNotNull null
            val renderItems = body.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "renderItem" && it.scope.orElse(null)?.toString() == "guiGraphics" && it.arguments.size == 3
            }
            if (renderItems.size != 1) return@mapNotNull null
            Triple(decorator, pose, operations to renderItems.single())
        }
        if (matches.isEmpty()) return null
        val (_, pose, opsAndItem) = matches.single()
        val (decorator, _, _) = matches.single()
        val (operations, item) = opsAndItem

        val registrations = findDecoratedItems(unit, ownerSimple, decorator.nameAsString)
        val imports = registrations.flatMap { it.first }.distinct().sorted().joinToString("\n")
        val predicate = registrations.map { it.second }.distinct().joinToString(" || ") { "stack.is(($it).asItem())" }
        require(predicate.isNotEmpty()) {
            "Item decorator ${ownerSimple}.${decorator.nameAsString} requires a matching RegisterItemDecorationsEvent registration"
        }
        val resource = "/rules/neoforge1211to2612/LegacyItemDecoratorCountMixin.java.template"
        val source = requireNotNull(javaClass.getResourceAsStream(resource)).bufferedReader().use { it.readText() }
            .replace("@IMPORTS@", imports)
            .replace("@ITEM_PREDICATE@", predicate)
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyItemDecoratorCountMixin", source, "net.minecraft.client.gui.GuiGraphicsExtractor",
            "net/minecraft/client/gui/GuiGraphicsExtractor.java",
            "5dc724e2ba65106e86634276c20da932a6b33a9aa59c31a59069d5981fe453cc",
            Neo2612GeneratedMixins.Side.CLIENT, family = "item decorator count layering"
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

    private fun findDecoratedItems(
        ownerUnit: CompilationUnit,
        ownerSimple: String,
        decoratorName: String
    ): List<Pair<List<String>, String>> {
        val scanUnits = if (units.isEmpty()) listOf(ownerUnit) else units
        val results = mutableListOf<Pair<List<String>, String>>()
        for (u in scanUnits) {
            for (call in u.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "register" || call.arguments.size != 2) continue
                val arg1 = call.getArgument(1)
                val matchesDecorator = arg1.toString() == "$ownerSimple.$decoratorName" || arg1.toString() == decoratorName
                if (!matchesDecorator) continue
                val scopeType = runCatching { call.scope.orElse(null)?.calculateResolvedType()?.asReferenceType()?.qualifiedName }.getOrNull()
                if (scopeType != "net.neoforged.neoforge.client.event.RegisterItemDecorationsEvent") continue
                val itemArg = call.getArgument(0)
                val imports = collectImports(u, itemArg)
                results += imports to itemArg.toString()
            }
        }
        return results
    }

    private fun collectImports(unit: CompilationUnit, expr: com.github.javaparser.ast.expr.Expression): List<String> {
        val rootName = when (expr) {
            is FieldAccessExpr -> generateSequence(expr.scope) { (it as? FieldAccessExpr)?.scope }.lastOrNull()?.let { (it as? NameExpr)?.nameAsString }
            is NameExpr -> expr.nameAsString
            is MethodCallExpr -> generateSequence(expr.scope.orElse(null)) { (it as? MethodCallExpr)?.scope?.orElse(null) ?: (it as? FieldAccessExpr)?.scope }
                .lastOrNull()?.let { (it as? NameExpr)?.nameAsString }
            else -> null
        } ?: return emptyList()
        return unit.imports.filter { imported ->
            !imported.isAsterisk && (imported.nameAsString.substringAfterLast('.') == rootName)
        }.map { it.toString().trim() }
    }
}
