package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserParameterDeclaration
import java.nio.file.Path

/** Carry the legacy sender's position through the native 26.1.2 queue for the audited Create snapshot. */
internal class Neo2612CreateNeighborOrigins(
    private val project: Path,
    private val enabled: Boolean,
    mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.world" }
    private val helper get() = "$pkg.LegacyNeighborOrigins"

    init {
        if (enabled) Neo2612NeighborOriginMixins.register(project, helper, mixins)
    }

    fun generated(): Map<Path, String> = if (enabled) mapOf(
        project.resolve("src/main/java/${helper.replace('.', '/')}.java") to
            Neo2612NeighborOriginMixins.template("LegacyNeighborOrigins").replace("@PACKAGE@", pkg)
    ) else emptyMap()

    fun sender(unit: CompilationUnit, types: TypeSolver): MethodCallExpr? {
        if (!enabled) return null
        val arguments = when (unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)) {
            "com.simibubi.create.foundation.utility.BlockHelper" -> 3
            "com.simibubi.create.content.logistics.vault.ItemVaultBlockEntity" -> 5
            else -> return null
        }
        val call = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "neighborChanged" }
        val resolved = Neo2612Resolution.method(call, types)
        val expected = if (arguments == 3) listOf(POS, BLOCK, POS) else listOf(STATE, POS, BLOCK, POS, "boolean")
        require(call.scope.isPresent && call.arguments.size == arguments &&
            resolved.declaringType().qualifiedName == LEVEL &&
            (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() } == expected) {
            "Create source-position notification does not bind to the legacy Level overload: $call"
        }
        return call
    }

    fun plan(unit: CompilationUnit, sender: MethodCallExpr?): List<() -> Unit> {
        if (!enabled) return emptyList()
        if (sender != null) return listOf({
            val receiver = sender.scope.orElseThrow()
            sender.setScope(StaticJavaParser.parseExpression(helper))
            sender.arguments.addFirst(receiver)
        })
        val owner = unit.primaryType.orElse(null) ?: return emptyList()
        if (!owner.fullyQualifiedName.orElse("").startsWith("com.simibubi.create.")) return emptyList()
        if (owner.nameAsString == "FluidPropagator") {
            val validate = owner.getMethodsByName("validateNeighbourChange").single()
            val body = validate.body.orElseThrow()
            require(validate.getParameter(4).nameAsString == "neighborPos" && body.statements.first() is IfStmt)
            return listOf({ body.addStatement(1, StaticJavaParser.parseStatement("if (neighborPos == null) return null;")) })
        }
        val reads = CALLBACKS[owner.nameAsString] ?: return emptyList()
        val method = owner.getMethodsByName("neighborChanged").single()
        require(method.parameters.map { it.typeAsString } ==
            listOf("BlockState", "Level", "BlockPos", "Block", "BlockPos", "boolean") &&
            method.type.isVoidType && method.annotations.any { it.nameAsString == "Override" })
        val oldOrigin = method.getParameter(4)
        val bound = method.findAll(NameExpr::class.java).filter { it.nameAsString == oldOrigin.nameAsString }
        require(bound.size == reads && bound.all {
            (it.resolve() as? JavaParserParameterDeclaration)?.wrappedNode === oldOrigin
        }) { "Create neighbor origin reads changed in ${owner.nameAsString}" }
        require(method.findAll(NameExpr::class.java).none { it.nameAsString == ORIENTATION_NAME })
        return listOf({
            for (read in bound) rewriteRead(method, read)
            oldOrigin.setType("net.minecraft.world.level.redstone.@org.jspecify.annotations.Nullable Orientation")
                .setName(ORIENTATION_NAME)
        })
    }

    private fun rewriteRead(method: MethodDeclaration, read: NameExpr) {
        val parameters = method.parameters
        val origin = StaticJavaParser.parseExpression<Expression>(
            "$helper.origin(${parameters[1].nameAsString}, ${parameters[2].nameAsString}, ${parameters[3].nameAsString})"
        )
        val call = read.parentNode.orElse(null) as? MethodCallExpr
        when {
            call?.nameAsString == "neighborChanged" && call.scope.orElse(null)?.isSuperExpr == true -> {
                require(call.getArgument(4) === read)
                check(read.replace(NameExpr(ORIENTATION_NAME)))
            }
            call?.nameAsString == "equals" && call.scope.orElse(null) === read -> {
                require(call.arguments.size == 1)
                call.setScope(StaticJavaParser.parseExpression("java.util.Objects"))
                call.arguments.addFirst(origin)
            }
            call?.nameAsString == "onNeighborChanged" -> {
                val receiver = call.scope.orElseThrow().asNameExpr()
                require(receiver.nameAsString == "behaviour" && call.arguments.single() === read)
                call.setScope(StaticJavaParser.parseExpression(helper)).setName("ifKnown")
                call.setArgument(0, origin)
                call.addArgument(StaticJavaParser.parseExpression<Expression>("behaviour::onNeighborChanged"))
            }
            else -> check(read.replace(origin))
        }
    }

    private companion object {
        const val POS = "net.minecraft.core.BlockPos"
        const val LEVEL = "net.minecraft.world.level.Level"
        const val BLOCK = "net.minecraft.world.level.block.Block"
        const val STATE = "net.minecraft.world.level.block.state.BlockState"
        const val ORIENTATION_NAME = "modporterOrientation"

        val CALLBACKS = mapOf(
            "AbstractChuteBlock" to 2, "AbstractFunnelBlock" to 1, "AxisPipeBlock" to 1,
            "BeltTunnelBlock" to 1, "DisplayLinkBlock" to 2, "EncasedPipeBlock" to 1,
            "FluidPipeBlock" to 1, "FluidValveBlock" to 1, "GantryCarriageBlock" to 1,
            "HandCrankBlock" to 1, "MechanicalCrafterBlock" to 1, "MechanicalPistonBlock" to 1,
            "NozzleBlock" to 1, "PackagerBlock" to 1, "PumpBlock" to 1, "RedstoneLinkBlock" to 1,
            "SmartChuteBlock" to 1, "SmartFluidPipeBlock" to 1, "SmartObserverBlock" to 1,
            "SpeedControllerBlock" to 1
        )
    }
}
