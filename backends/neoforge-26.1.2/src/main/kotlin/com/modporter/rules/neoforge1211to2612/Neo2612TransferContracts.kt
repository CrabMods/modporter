package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Consumer-side item handlers use a transactional adapter; provider implementations need their own transport. */
class Neo2612TransferContracts {
    private var used = false
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val old = "net.neoforged.neoforge.items.IItemHandler"
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "IItemHandler" && it.resolve().asReferenceType().qualifiedName == old }) used = true
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.resolve().allAncestors.none { it.qualifiedName == old }) continue
            require(!type.isInterface && type.implementedTypes.any { it.resolve().asReferenceType().qualifiedName == old }) {
                "Item handler provider needs transactional snapshot ownership: ${type.nameAsString}; custom interface or subclass transport is not yet bound"
            }
            Neo2612ItemHandlerProviders.verify(type)
            used = true
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getCapability" || call.arguments.size != 1) continue
            val argument = call.getArgument(0) as? FieldAccessExpr ?: continue
            if (argument.nameAsString != "ITEM") continue
            val field = argument.resolve()
            if (!field.isField || field.asField().declaringType().qualifiedName != "net.neoforged.neoforge.capabilities.Capabilities.ItemHandler") continue
            require(call.resolve().declaringType().qualifiedName in setOf("net.minecraft.world.item.ItemStack", "net.neoforged.neoforge.common.extensions.IItemStackExtension")) {
                "Item handler capability needs a source-bound ItemStack receiver: $call"
            }
            val scope = call.scope.orElseThrow()
            val target = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer.LegacyItemHandler"
            used = true
            actions += { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "of").addArgument(scope.clone())) }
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
