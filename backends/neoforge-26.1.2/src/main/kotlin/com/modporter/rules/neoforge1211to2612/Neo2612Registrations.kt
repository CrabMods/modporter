package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.UnknownType

/** Registration factories receive their real registry identifier before constructing properties. */
internal object Neo2612Registrations {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val usedNames = unit.findAll(NameExpr::class.java).map { it.nameAsString }.toMutableSet()
        unit.findAll(Parameter::class.java).forEach { usedNames += it.nameAsString }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "register" && it.arguments.size == 2 && it.scope.isPresent }) {
            val scope = call.scope.orElseThrow()
            val reference = runCatching { scope.calculateResolvedType() }.getOrNull() ?: continue
            if (!reference.isReferenceType) continue
            val type = reference.asReferenceType()
            val registry = when (type.qualifiedName) {
                "net.neoforged.neoforge.registries.DeferredRegister.Items" -> "ITEM"
                "net.neoforged.neoforge.registries.DeferredRegister.Blocks" -> "BLOCK"
                "net.neoforged.neoforge.registries.DeferredRegister" -> when (type.typeParametersValues().singleOrNull()?.describe()) {
                    "net.minecraft.world.item.Item" -> "ITEM"
                    "net.minecraft.world.level.block.Block" -> "BLOCK"
                    else -> null
                }
                else -> null
            } ?: continue
            val resolved = call.resolve()
            require(resolved.declaringType().qualifiedName.startsWith("net.neoforged.neoforge.registries.DeferredRegister"))
            val factory = call.getArgument(1)
            require(factory is LambdaExpr && factory.parameters.size <= 1) {
                "Registry factory needs an explicit constructor/properties contract: $call"
            }
            val returned = if (factory.body is ExpressionStmt) listOf((factory.body as ExpressionStmt).expression)
                else factory.body.findAll(ReturnStmt::class.java).map { it.expression.orElseThrow() }
            require(returned.isNotEmpty() && returned.all { it is ObjectCreationExpr }) {
                "Indirect registry factories need identifier transport through their source call graph: $call"
            }
            val propertiesType = if (registry == "ITEM") "net.minecraft.world.item.Item.Properties"
                else "net.minecraft.world.level.block.state.BlockBehaviour.Properties"
            val properties = returned.map { expression ->
                val creation = expression as ObjectCreationExpr
                val constructor = creation.resolve()
                val index = (0 until constructor.numberOfParams).singleOrNull { constructor.getParam(it).type.describe() == propertiesType }
                require(index != null && index < creation.arguments.size) { "Constructor properties are not directly bound: $creation" }
                creation to index
            }
            var identifier = factory.parameters.firstOrNull()?.nameAsString ?: "modporterRegistrationId"
            if (factory.parameters.isEmpty()) {
                var suffix = 0
                while (identifier in usedNames) identifier = "modporterRegistrationId${++suffix}"
                usedNames += identifier
            }
            val id = identifier
            actions += {
                if (factory.parameters.isEmpty()) {
                    factory.setParameters(NodeList(Parameter(UnknownType(), id)))
                    factory.setEnclosingParameters(false)
                }
                for ((creation, index) in properties) {
                    val key = "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.$registry, $id)"
                    val value = MethodCallExpr(creation.getArgument(index).clone(), "setId")
                    value.addArgument(StaticJavaParser.parseExpression(key))
                    creation.setArgument(index, value)
                }
            }
        }
        return actions
    }
}
