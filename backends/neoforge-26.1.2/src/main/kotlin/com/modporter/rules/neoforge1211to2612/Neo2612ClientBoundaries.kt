package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr

/** Replace the supported client-only method contracts with explicit side dispatch on the target loader. */
internal object Neo2612ClientBoundaries {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (annotation in unit.findAll(AnnotationExpr::class.java).filter { it.name.identifier == "OnlyIn" }) {
            if (annotation.resolve().qualifiedName != "net.neoforged.api.distmarker.OnlyIn") continue
            val side = when (annotation) {
                is SingleMemberAnnotationExpr -> annotation.memberValue
                is NormalAnnotationExpr -> annotation.pairs.singleOrNull { it.nameAsString == "value" }?.value
                else -> null
            }
            require(side != null && side.isFieldAccessExpr && side.asFieldAccessExpr().nameAsString == "CLIENT" &&
                side.calculateResolvedType().describe() == "net.neoforged.api.distmarker.Dist") {
                "OnlyIn side needs an explicit target dispatch contract: $annotation"
            }
            val method = annotation.parentNode.orElse(null) as? MethodDeclaration
                ?: throw IllegalArgumentException("OnlyIn member stripping needs a target class/field/constructor transport: $annotation")
            require(method.type.isVoidType && method.body.isPresent) { "OnlyIn return values need a target side-specific implementation: $method" }
            val tooltip = !method.isStatic && method.nameAsString == "appendHoverText" && method.parameters.size == 4 &&
                method.resolve().declaringType().allAncestors.any { it.qualifiedName == "net.minecraft.world.item.Item" } &&
                method.parameters.map { it.type.resolve().describe() } == listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.item.Item.TooltipContext",
                    "java.util.List<net.minecraft.network.chat.Component>", "net.minecraft.world.item.TooltipFlag")
            require(tooltip || method.isStatic) { "OnlyIn instance method needs its inherited server behavior: $method" }
            actions += {
                // Tooltip parameters have already been transported into the target consumer signature.
                val fallback = if (tooltip) "super.appendHoverText(${method.parameters.joinToString(", ") { it.nameAsString }}); " else ""
                method.body.orElseThrow().statements.addFirst(StaticJavaParser.parseStatement(
                    "if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() != net.neoforged.api.distmarker.Dist.CLIENT) { ${fallback}return; }"))
                annotation.remove()
            }
        }
        if (actions.isNotEmpty()) actions += {
            if (unit.findAll(AnnotationExpr::class.java).none { it.name.identifier == "OnlyIn" }) {
                unit.imports.filter { it.nameAsString == "net.neoforged.api.distmarker.OnlyIn" }.forEach { it.remove() }
            }
        }
        return actions
    }
}
