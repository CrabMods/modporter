package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** Keep Create's old rail projections and horizontal furnace-cart thrust on the target minecart types. */
internal class Neo2612CreateMinecartRails(private val project: Path, private val enabled: Boolean) {
    private val helper by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity.LegacyMinecartRails" }
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        if (owner == CONTROLLER) return planFurnaceWrites(unit)
        if (owner !in SAMPLERS) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in SAMPLING_METHODS && it.scope.isPresent }) {
            val name = call.nameAsString
            if (call.arguments.size != SAMPLING_METHODS.getValue(name)) continue
            val declaration = call.resolve()
            val expected = if (name == "getSlopeAdjustment") EXTENSION else MINECART
            if (declaration.declaringType().qualifiedName != expected) continue
            used = true
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), name)
                replacement.setArguments(NodeList(listOf(call.scope.orElseThrow().clone()) + call.arguments.map { it.clone() }))
                check(call.replace(replacement)) { "Create rail sampling call was detached: $call" }
            }
        }
        if (owner == SIMULATION) {
            val reads = unit.findAll(FieldAccessExpr::class.java).filter(::furnaceAxis)
            require(reads.size == 2)
            for (read in reads) {
                val axis = read.nameAsString.first()
                actions += { check(read.replace(StaticJavaParser.parseExpression("${read.scope}.push.$axis"))) }
            }
        }
        return actions
    }

    private fun furnaceAxis(field: FieldAccessExpr): Boolean = field.nameAsString in setOf("xPush", "zPush") &&
        field.resolve().asField().declaringType().qualifiedName == FURNACE

    private fun planFurnaceWrites(unit: CompilationUnit): List<() -> Unit> {
        val fields = unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in setOf("xPush", "zPush") }
        require(fields.size == 4 && fields.all { field ->
            val branch = field.findAncestor(IfStmt::class.java).orElseThrow()
            val pattern = branch.condition.asInstanceOfExpr().pattern.orElseThrow().asTypePatternExpr()
            branch.thenStmt.isAncestorOf(field) && field.scope.toString() == pattern.nameAsString &&
                pattern.type.resolve().describe() == FURNACE
        }) { "Create's controller rail writes are no longer bound to a furnace cart" }
        val clear = unit.findAll(AssignExpr::class.java).single { it.toString() == "fme.xPush = fme.zPush = 0" }
        val xPush = unit.findAll(AssignExpr::class.java).single { it.toString() == "fme.xPush = accelerationVec.x" }
        val zPush = unit.findAll(AssignExpr::class.java).single { it.toString() == "fme.zPush = accelerationVec.z" }
        val clearStatement = clear.parentNode.orElseThrow()
        val first = xPush.parentNode.orElseThrow()
        val second = zPush.parentNode.orElseThrow()
        val body = first.parentNode.orElseThrow() as BlockStmt
        require(body.statements[body.statements.indexOf(first) + 1] === second)
        return listOf({
            check(clearStatement.replace(StaticJavaParser.parseStatement("fme.push = net.minecraft.world.phys.Vec3.ZERO;")))
            check(first.replace(StaticJavaParser.parseStatement("fme.push = new net.minecraft.world.phys.Vec3(accelerationVec.x, 0, accelerationVec.z);")))
            check(second.remove())
        })
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyMinecartRails.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helper.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${helper.replace('.', '/')}.java") to source)
    }

    private companion object {
        const val MINECART = "net.minecraft.world.entity.vehicle.AbstractMinecart"
        const val FURNACE = "net.minecraft.world.entity.vehicle.MinecartFurnace"
        const val EXTENSION = "net.neoforged.neoforge.common.extensions.IAbstractMinecartExtension"
        const val SIMULATION = "com.simibubi.create.content.contraptions.minecart.MinecartSim2020"
        const val CONTROLLER = "com.simibubi.create.content.redstone.rail.ControllerRailBlock"
        val SAMPLERS = setOf(SIMULATION, "com.simibubi.create.content.contraptions.OrientedContraptionEntity",
            "com.simibubi.create.content.contraptions.minecart.CouplingRenderer")
        val SAMPLING_METHODS = mapOf("getPos" to 3, "getPosOffs" to 4, "getSlopeAdjustment" to 0)
    }
}
