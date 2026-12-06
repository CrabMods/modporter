package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** Keep Create's rail projections, coupling movement and controller callbacks on the target minecart APIs. */
internal class Neo2612CreateMinecartRails(private val project: Path, private val enabled: Boolean,
                                         private val mixins: Neo2612GeneratedMixins) {
    private val helper by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity.LegacyMinecartRails" }
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        if (owner !in RAIL_USERS) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in METHODS && it.scope.isPresent }) {
            val name = call.nameAsString
            val (arity, expected) = METHODS.getValue(name)
            if (call.arguments.size != arity) continue
            val declaration = call.resolve()
            if (declaration.declaringType().qualifiedName != expected) continue
            used = true
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), name)
                replacement.setArguments(NodeList(listOf(call.scope.orElseThrow().clone()) + call.arguments.map { it.clone() }))
                check(call.replace(replacement)) { "Create rail sampling call was detached: $call" }
            }
        }
        if (owner == COUPLING) {
            val caps = unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "getMaxCartSpeedOnRail" }
            require(caps.size == 2 && caps.all { it.scope.asTypeExpr().type.resolve().describe() == MINECART })
            used = true
            caps.forEach { reference -> actions += {
                check(reference.replace(StaticJavaParser.parseExpression("$helper::getMaxCartSpeedOnRail")))
            } }
        }
        if (owner == SIMULATION) {
            val reads = unit.findAll(FieldAccessExpr::class.java).filter(::furnaceAxis)
            require(reads.size == 2)
            for (read in reads) {
                val axis = read.nameAsString.first()
                actions += { check(read.replace(StaticJavaParser.parseExpression("${read.scope}.push.$axis"))) }
            }
        }
        if (owner == CONTROLLER) actions += planFurnaceWrites(unit)
        if (owner == CONTROLLER || owner == ASSEMBLER) actions += planRailCallback(unit)
        if (owner == ASSEMBLER) {
            val eligible = unit.primaryType.orElseThrow().getMethodsByName("canAssembleTo").single().findAll(MethodCallExpr::class.java)
                .single { it.nameAsString == "canBeRidden" && it.scope.orElse(null)?.toString() == "cart" && it.arguments.isEmpty() }
            // Old NeoForge's default recognized the RIDEABLE kind; 26.1.2 exposes that kind directly on the cart.
            actions += { eligible.setName("isRideable") }
        }
        return actions
    }

    private fun planRailCallback(unit: CompilationUnit): () -> Unit {
        val block = unit.primaryType.orElseThrow().asClassOrInterfaceDeclaration()
        val hook = block.getMethodsByName("onMinecartPass").single()
        require(block.extendedTypes.single().nameAsString == "BaseRailBlock" && hook.isPublic && hook.type.isVoidType &&
            hook.parameters.map { it.typeAsString.substringAfterLast('.') } == listOf("BlockState", "Level", "BlockPos", "AbstractMinecart")) {
            "Create's rail no longer declares the source minecart callback: $hook"
        }
        val annotation = hook.annotations.single { it.nameAsString == "Override" }
        used = true
        registerControllerMixin("LegacyControllerRailOldMixin", "OldMinecartBehavior",
            "349b09471828e4c80e410caf2f016ad42ff7dbf542074a1deab4324c99cdbcf7")
        registerControllerMixin("LegacyControllerRailNewMixin", "NewMinecartBehavior",
            "84000ec92bee92dbc521051af647042f4030fad48c06ac6b20c46710b3d79beb")
        return { check(annotation.remove()) }
    }

    private fun registerControllerMixin(name: String, behavior: String, sha256: String) {
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }.replace("@RAILS@", helper)
        val target = "net.minecraft.world.entity.vehicle.minecart.$behavior"
        mixins.register(project, Neo2612GeneratedMixins.Mixin(name, template, target,
            target.replace('.', '/') + ".java", sha256, family = "Create controller rail callback"))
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
        const val RAIL_EXTENSION = "net.neoforged.neoforge.common.extensions.IBaseRailBlockExtension"
        const val SIMULATION = "com.simibubi.create.content.contraptions.minecart.MinecartSim2020"
        const val COUPLING = "com.simibubi.create.content.contraptions.minecart.CouplingPhysics"
        const val CONTROLLER = "com.simibubi.create.content.redstone.rail.ControllerRailBlock"
        const val ASSEMBLER = "com.simibubi.create.content.contraptions.mounted.CartAssemblerBlock"
        val RAIL_USERS = setOf(SIMULATION, COUPLING, CONTROLLER, ASSEMBLER, "com.simibubi.create.content.contraptions.OrientedContraptionEntity",
            "com.simibubi.create.content.contraptions.minecart.CouplingRenderer",
            "com.simibubi.create.content.contraptions.minecart.capability.MinecartController",
            "com.simibubi.create.content.contraptions.mounted.CartAssemblerBlockEntity")
        val METHODS = mapOf("getPos" to (3 to MINECART), "getPosOffs" to (4 to MINECART),
            "getSlopeAdjustment" to (0 to EXTENSION), "getCurrentRailPosition" to (0 to EXTENSION),
            "canUseRail" to (0 to MINECART), "getMaxSpeedWithRail" to (0 to MINECART),
            "getRailMaxSpeed" to (4 to RAIL_EXTENSION), "moveMinecartOnRail" to (1 to MINECART))
    }
}
