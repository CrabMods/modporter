package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** Keep rail projections, coupling movement, and rail controller callbacks on target minecart APIs. */
internal class Neo2612LegacyMinecartRails(private val project: Path, private val mixins: Neo2612GeneratedMixins) {
    private val helper by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity.LegacyMinecartRails" }
    private var used = false
    private var controllerMixinsRegistered = false
    private val passBlocks = linkedSetOf<String>()

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in METHODS && it.scope.isPresent }) {
            val name = call.nameAsString
            val (arity, expected) = METHODS.getValue(name)
            if (call.arguments.size != arity) continue
            val declaration = runCatching { call.resolve() }.getOrNull() ?: continue
            if (declaration.declaringType().qualifiedName != expected) continue
            used = true
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), name)
                replacement.setArguments(NodeList(listOf(call.scope.orElseThrow().clone()) + call.arguments.map { it.clone() }))
                check(call.replace(replacement)) { "Rail sampling call was detached: $call" }
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "getMaxCartSpeedOnRail" }) {
            val typeDesc = runCatching { reference.scope.asTypeExpr().type.resolve().describe() }.getOrNull() ?: continue
            if (typeDesc != MINECART) continue
            used = true
            actions += {
                check(reference.replace(StaticJavaParser.parseExpression("$helper::getMaxCartSpeedOnRail")))
            }
        }

        val furnaceActions = planFurnacePushFields(unit)
        actions += furnaceActions

        for (block in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (block.isInterface) continue
            val hook = block.getMethodsByName("onMinecartPass").singleOrNull { m ->
                m.isPublic && m.type.isVoidType &&
                    m.parameters.map { it.typeAsString.substringAfterLast('.') } == listOf("BlockState", "Level", "BlockPos", "AbstractMinecart")
            }
            if (hook != null && runCatching { block.resolve().allAncestors.any { it.qualifiedName == BASE_RAIL_BLOCK } }.getOrDefault(false)) {
                block.fullyQualifiedName.ifPresent { passBlocks += it }
                val annotation = hook.annotations.firstOrNull { it.nameAsString in setOf("Override", "java.lang.Override") }
                used = true
                if (!controllerMixinsRegistered) {
                    controllerMixinsRegistered = true
                    registerControllerMixin("LegacyControllerRailOldMixin", "OldMinecartBehavior",
                        "349b09471828e4c80e410caf2f016ad42ff7dbf542074a1deab4324c99cdbcf7")
                    registerControllerMixin("LegacyControllerRailNewMixin", "NewMinecartBehavior",
                        "84000ec92bee92dbc521051af647042f4030fad48c06ac6b20c46710b3d79beb")
                }
                if (annotation != null) actions += { check(annotation.remove()) }
            }
        }
        unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "canBeRidden" && it.arguments.isEmpty() && it.scope.isPresent
        }.forEach { eligible ->
            val declaring = runCatching { eligible.resolve().declaringType().qualifiedName }.getOrNull()
            val scopeRef = runCatching { eligible.scope.orElseThrow().calculateResolvedType().asReferenceType() }.getOrNull()
            val isCartScope = scopeRef != null && (
                scopeRef.qualifiedName in setOf(MINECART, TARGET_MINECART) ||
                    scopeRef.allAncestors.any { it.qualifiedName in setOf(MINECART, TARGET_MINECART) }
                )
            if (isCartScope || declaring in setOf(MINECART, TARGET_MINECART, EXTENSION)) {
                actions += { eligible.setName("isRideable") }
            }
        }
        return actions
    }

    private fun registerControllerMixin(name: String, behavior: String, sha256: String) {
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }.replace("@RAILS@", helper)
        val target = "net.minecraft.world.entity.vehicle.minecart.$behavior"
        mixins.register(project, Neo2612GeneratedMixins.Mixin(name, template, target,
            target.replace('.', '/') + ".java", sha256, family = "legacy controller rail callback"))
    }

    private fun furnaceAxis(field: FieldAccessExpr): Boolean {
        if (field.nameAsString !in setOf("xPush", "zPush")) return false
        if (runCatching { field.resolve().asField().declaringType().qualifiedName in setOf(FURNACE, TARGET_FURNACE) }.getOrDefault(false)) {
            return true
        }
        val scopeName = (field.scope as? NameExpr)?.nameAsString ?: return false
        val encMethod = field.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null) ?: return false
        return encMethod.findAll(TypePatternExpr::class.java).any { pattern ->
            pattern.nameAsString == scopeName && (
                runCatching { pattern.type.resolve().describe() in setOf(FURNACE, TARGET_FURNACE) }.getOrDefault(false) ||
                    pattern.typeAsString.substringAfterLast('.') == "MinecartFurnace"
                )
        }
    }

    private fun planFurnacePushFields(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val handledWrites = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<FieldAccessExpr, Boolean>())

        for (assign in unit.findAll(AssignExpr::class.java)) {
            val target = assign.target as? FieldAccessExpr ?: continue
            if (!furnaceAxis(target)) continue
            if (assign.value is AssignExpr) {
                val inner = assign.value as AssignExpr
                val innerTarget = inner.target as? FieldAccessExpr ?: continue
                if (target.nameAsString == "xPush" && innerTarget.nameAsString == "zPush" &&
                    inner.value.toString() in setOf("0", "0.0", "0D", "0.0D")) {
                    handledWrites += target
                    handledWrites += innerTarget
                    val scopeStr = target.scope.toString()
                    val stmt = assign.parentNode.orElse(null) ?: continue
                    actions += { check(stmt.replace(StaticJavaParser.parseStatement("$scopeStr.push = net.minecraft.world.phys.Vec3.ZERO;"))) }
                }
            } else if (target.nameAsString == "xPush") {
                val first = assign.parentNode.orElse(null) ?: continue
                val block = first.parentNode.orElse(null) as? BlockStmt ?: continue
                val idx = block.statements.indexOf(first)
                val second = block.statements.getOrNull(idx + 1) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: continue
                val secondAssign = second.expression as? AssignExpr ?: continue
                val secondTarget = secondAssign.target as? FieldAccessExpr ?: continue
                if (secondTarget.nameAsString == "zPush" && furnaceAxis(secondTarget) &&
                    secondTarget.scope.toString() == target.scope.toString()) {
                    handledWrites += target
                    handledWrites += secondTarget
                    val scopeStr = target.scope.toString()
                    val vx = assign.value.clone()
                    val vz = secondAssign.value.clone()
                    actions += {
                        check(first.replace(StaticJavaParser.parseStatement("$scopeStr.push = new net.minecraft.world.phys.Vec3($vx, 0, $vz);")))
                        check(second.remove())
                    }
                }
            }
        }

        for (field in unit.findAll(FieldAccessExpr::class.java).filter(::furnaceAxis)) {
            if (field in handledWrites) continue
            val parentAssign = field.parentNode.orElse(null) as? AssignExpr
            if (parentAssign?.target === field) continue
            val axis = field.nameAsString.first()
            actions += { check(field.replace(StaticJavaParser.parseExpression("${field.scope}.push.$axis"))) }
        }
        return actions
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val onPassBody = if (passBlocks.isEmpty()) "        // No custom rail pass blocks detected."
        else passBlocks.mapIndexed { index, fqn ->
            val prefix = if (index == 0) "if" else "else if"
            "        $prefix (state.getBlock() instanceof $fqn rail$index) rail$index.onMinecartPass(state, level, pos, cart);"
        }.joinToString("\n")
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyMinecartRails.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", helper.substringBeforeLast('.'))
            .replace("@ON_PASS_BODY@", onPassBody)
        return mapOf(project.resolve("src/main/java/${helper.replace('.', '/')}.java") to source)
    }

    private companion object {
        const val MINECART = "net.minecraft.world.entity.vehicle.AbstractMinecart"
        const val TARGET_MINECART = "net.minecraft.world.entity.vehicle.minecart.AbstractMinecart"
        const val FURNACE = "net.minecraft.world.entity.vehicle.MinecartFurnace"
        const val TARGET_FURNACE = "net.minecraft.world.entity.vehicle.minecart.MinecartFurnace"
        const val BASE_RAIL_BLOCK = "net.minecraft.world.level.block.BaseRailBlock"
        const val EXTENSION = "net.neoforged.neoforge.common.extensions.IAbstractMinecartExtension"
        const val RAIL_EXTENSION = "net.neoforged.neoforge.common.extensions.IBaseRailBlockExtension"
        val METHODS = mapOf(
            "getPos" to (3 to MINECART), "getPosOffs" to (4 to MINECART),
            "getSlopeAdjustment" to (0 to EXTENSION), "getCurrentRailPosition" to (0 to EXTENSION),
            "canUseRail" to (0 to MINECART), "getMaxSpeedWithRail" to (0 to MINECART),
            "getRailMaxSpeed" to (4 to RAIL_EXTENSION), "moveMinecartOnRail" to (1 to MINECART)
        )
    }
}
