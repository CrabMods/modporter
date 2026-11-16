package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import java.nio.file.Path

/** Consumer-side item handlers use a transactional adapter; provider implementations need their own transport. */
class Neo2612TransferContracts {
    private var used = false
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val old = "net.neoforged.neoforge.items.IItemHandler"
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ItemStackHandler" &&
                it.resolve().asReferenceType().qualifiedName == "net.neoforged.neoforge.items.ItemStackHandler" }) used = true
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "IItemHandler" && it.resolve().asReferenceType().qualifiedName == old }) used = true
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.resolve().allAncestors.none { it.qualifiedName == old }) continue
            require(!type.isInterface && type.implementedTypes.any { it.resolve().asReferenceType().qualifiedName == old }) {
                "Item handler provider needs transactional snapshot ownership: ${type.nameAsString}; custom interface or subclass transport is not yet bound"
            }
            Neo2612ItemHandlerProviders.verify(type)
            val bridge = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer.LegacyItemHandler"
            val delegate = type.fields.filter { it.isFinal && !it.isStatic }.flatMap { it.variables }
                .single { it.type.resolve().describe() == old }.nameAsString
            actions += {
                type.addImplementedType(bridge)
                type.constructors.single().body.addStatement("$bridge.nativeOf(this.$delegate);")
            }
            used = true
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("getCapability", "registerBlockEntity", "registerEntity", "registerItem") || call.arguments.isEmpty()) continue
            val argument = call.getArgument(0) as? FieldAccessExpr ?: continue
            val field = argument.resolve()
            if (!field.isField || field.asField().declaringType().qualifiedName != "net.neoforged.neoforge.capabilities.Capabilities.ItemHandler") continue
            val target = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer.LegacyItemHandler"
            used = true
            val owner = call.resolve().declaringType().qualifiedName
            if (call.nameAsString == "getCapability" && call.arguments.size == 1 && argument.nameAsString == "ITEM") {
                require(owner in setOf("net.minecraft.world.item.ItemStack", "net.neoforged.neoforge.common.extensions.IItemStackExtension")) {
                    "Item handler capability needs a source-bound ItemStack receiver: $call"
                }
                val scope = call.scope.orElseThrow()
                actions += { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "of").addArgument(scope.clone())) }
            } else if (call.nameAsString == "getCapability") {
                require(owner in setOf("net.neoforged.neoforge.common.extensions.ILevelExtension", "net.neoforged.neoforge.common.extensions.IEntityExtension",
                    "net.minecraft.world.level.Level", "net.minecraft.world.entity.Entity")) { "Item capability query has an unknown source receiver: $call" }
                actions += {
                    val raw = call.clone()
                    raw.getArgument(0).asFieldAccessExpr().setScope(StaticJavaParser.parseExpression("net.neoforged.neoforge.capabilities.Capabilities.Item"))
                    call.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "wrap").addArgument(raw))
                }
            } else {
                require(owner == "net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent") { "Capability registration owner is not bound: $call" }
                require(call.nameAsString != "registerItem") {
                    "Item capability provider needs explicit ItemAccess context transport: $call"
                }
                require(call.arguments.size == 3) { "Capability registration has an unknown source overload: $call" }
                val factory = call.arguments.last() as? LambdaExpr
                    ?: throw IllegalArgumentException("Item capability provider needs an explicit source lambda: $call")
                val expressions = if (factory.body is ExpressionStmt) listOf((factory.body as ExpressionStmt).expression)
                    else factory.body.findAll(ReturnStmt::class.java).filter { returned ->
                        generateSequence(returned.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                            .firstOrNull { it is LambdaExpr || it is com.github.javaparser.ast.body.CallableDeclaration<*> } === factory
                    }
                        .map { it.expression.orElseThrow() }
                require(expressions.isNotEmpty()) { "Item capability provider has no explicit return: $factory" }
                actions += { argument.setScope(StaticJavaParser.parseExpression("net.neoforged.neoforge.capabilities.Capabilities.Item")) }
                for (expression in expressions) actions += {
                    expression.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "nativeOf").addArgument(expression.clone()))
                }
            }
        }
        return actions
    }
    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer"
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemHandler.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemHandler.java") to template)
    }
}
