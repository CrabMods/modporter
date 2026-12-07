package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import java.nio.file.Path

/** Keep the first port's minecart kinds and constructor initialization in mounted contraption and scene code. */
internal class Neo2612LegacyMinecartFactories(private val project: Path? = null) {
    private val factoriesFqn: String? by lazy {
        project?.let { Neo2612ModMetadata.modIdOrNull(it) }?.let { "com.modporter.generated.$it.compat.LegacyMinecartFactories" }
    }

    private fun resolveFactoriesFqn(unit: CompilationUnit): String? = factoriesFqn
        ?: unit.imports.firstOrNull { !it.isAsterisk && it.nameAsString.startsWith("com.modporter.generated.") && it.nameAsString.contains(".compat.LegacyMinecartFactories") }
            ?.nameAsString?.substringBefore(".LegacyMinecartFactories")?.let { "$it.LegacyMinecartFactories" }

    fun replacement(unit: CompilationUnit): String? {
        val fqn = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) ?: return null
        if (!fqn.endsWith(".compat.LegacyMinecartFactories")) return null
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        return requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyMinecartFactories.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg)
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val factories = resolveFactoriesFqn(unit) ?: return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getMinecartType" && call.arguments.isEmpty() && call.scope.isPresent) {
                val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
                if (resolved.declaringType().qualifiedName == "net.minecraft.world.entity.vehicle.AbstractMinecart") {
                    actions += {
                        val query = MethodCallExpr(StaticJavaParser.parseExpression(factories), "typeOf")
                            .addArgument(call.scope.orElseThrow().clone())
                        check(call.replace(query)) { "Minecart kind query left its original receiver" }
                    }
                }
            }
        }
        actions += planPonderCartScenes(unit, factories)
        return actions
    }

    private fun planPonderCartScenes(unit: CompilationUnit, factories: String): List<() -> Unit> {
        val references = mutableListOf<Pair<MethodReferenceExpr, String>>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "createCart" && it.arguments.size == 3 }) {
            val method = runCatching { call.resolve() }.getOrNull() ?: continue
            if (runCatching { method.getParam(2).type.describe() }.getOrNull() !=
                "net.createmod.ponder.api.element.MinecartElement.MinecartConstructor") continue
            val reference = call.getArgument(2) as? MethodReferenceExpr ?: continue
            if (reference.identifier != "new" || !reference.scope.isTypeExpr) continue
            val type = runCatching { reference.scope.asTypeExpr().type.resolve().describe() }.getOrNull() ?: continue
            val targetMethod = PONDER_FACTORIES[type] ?: continue
            references += reference to targetMethod
        }
        if (references.isEmpty()) return emptyList()
        val imports = unit.imports.filter { it.nameAsString in PONDER_FACTORIES }
        return listOf({
            for ((reference, method) in references) {
                check(reference.replace(StaticJavaParser.parseExpression("$factories::$method")))
            }
            imports.forEach { imported ->
                val simple = imported.nameAsString.substringAfterLast('.')
                if (unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString == simple } &&
                    unit.findAll(MethodReferenceExpr::class.java).none { it.scope.toString() == simple }) {
                    imported.remove()
                }
            }
        })
    }

    companion object {
        const val RULE = "neo2612-legacy-minecart-factories"
        const val SOURCE_TYPE = "net.minecraft.world.entity.vehicle.AbstractMinecart.Type"
        fun targetType(modId: String) = "com.modporter.generated.$modId.compat.LegacyMinecartFactories.Type"
        private val PONDER_FACTORIES = mapOf(
            "net.minecraft.world.entity.vehicle.Minecart" to "rideable",
            "net.minecraft.world.entity.vehicle.MinecartChest" to "chest",
            "net.minecraft.world.entity.vehicle.MinecartFurnace" to "furnace"
        )
    }
}
