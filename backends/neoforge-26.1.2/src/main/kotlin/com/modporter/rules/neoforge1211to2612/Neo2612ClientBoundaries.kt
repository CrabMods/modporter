package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr

/** Replace the supported client-only method contracts with explicit side dispatch on the target loader. */
internal object Neo2612ClientBoundaries {
    fun plan(unit: CompilationUnit, changingTypes: Set<String> = emptySet()): List<() -> Unit> {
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
            // Such a class already requires an unchanged SDK client superclass
            // or interface to link. The legacy annotation adds no server-side
            // loadability; remove it from that class and its members.
            val clientOwner = annotation.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (clientOwner != null && clientOwner.resolve().allAncestors.any {
                    it.qualifiedName.startsWith("net.minecraft.client.") && it.qualifiedName !in changingTypes
                }) {
                actions += { annotation.remove() }
                continue
            }
            val method = annotation.parentNode.orElse(null) as? MethodDeclaration
                ?: throw IllegalArgumentException("OnlyIn member stripping needs a target class/field/constructor transport: $annotation")
            // A primitive, zero-argument accessor has no client-only signature
            // types. Keep its client body and retain failure on a server call,
            // where the legacy loader would have stripped the method.
            val primitiveGetter = method.type.isPrimitiveType && method.parameters.isEmpty() &&
                !method.isAnnotationPresent("Override") &&
                method.resolve().declaringType().allAncestors.none { ancestor ->
                    ancestor.typeDeclaration.orElseThrow().declaredMethods.any {
                        it.name == method.nameAsString && it.numberOfParams == 0
                    }
                }
            require((method.type.isVoidType || primitiveGetter) && method.body.isPresent) {
                "OnlyIn return values need a target side-specific implementation: $method"
            }
            val tooltip = !method.isStatic && method.nameAsString == "appendHoverText" && method.parameters.size == 4 &&
                method.resolve().declaringType().allAncestors.any { it.qualifiedName == "net.minecraft.world.item.Item" } &&
                method.parameters.map { it.type.resolve().describe() } == listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.item.Item.TooltipContext",
                    "java.util.List<net.minecraft.network.chat.Component>", "net.minecraft.world.item.TooltipFlag")
            val blockAnimation = !method.isStatic && method.nameAsString == "animateTick" && method.type.isVoidType &&
                method.resolve().declaringType().allAncestors.any { it.qualifiedName == "net.minecraft.world.level.block.Block" } &&
                method.parameters.map { it.type.resolve().describe() } == listOf("net.minecraft.world.level.block.state.BlockState",
                    "net.minecraft.world.level.Level", "net.minecraft.core.BlockPos", "net.minecraft.util.RandomSource")
            require(tooltip || blockAnimation || method.isStatic || primitiveGetter) { "OnlyIn instance method needs its inherited server behavior: $method" }
            val signature = if (primitiveGetter) method.resolve().qualifiedSignature else ""
            actions += {
                // Tooltip parameters have already been transported into the target consumer signature.
                val fallback = if (tooltip || blockAnimation) "super.${method.nameAsString}(${method.parameters.joinToString(", ") { it.nameAsString }}); " else ""
                val stop = if (primitiveGetter) "throw new java.lang.NoSuchMethodError(\"Client-only method: $signature\");" else "${fallback}return;"
                method.body.orElseThrow().statements.addFirst(StaticJavaParser.parseStatement(
                    "if (net.neoforged.fml.loading.FMLLoader.getCurrent().getDist() != net.neoforged.api.distmarker.Dist.CLIENT) { $stop }"))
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
