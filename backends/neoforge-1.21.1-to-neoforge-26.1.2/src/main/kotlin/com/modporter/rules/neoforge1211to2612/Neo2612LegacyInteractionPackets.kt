package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import java.nio.file.Path

/** Retain extended entity interaction branches and two-tick limb interpolation packets. */
internal class Neo2612LegacyInteractionPackets(
    private val project: Path,
    private val enabled: Boolean = true,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated." + Neo2612Datagen().modId(project) + ".v2612.entity" }
    private var extendedUse = false
    private var interpolationAccess: String? = null

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val type = unit.primaryType.orElse(null) ?: return emptyList()
        val handle = type.getMethodsByName("handle").singleOrNull() ?: return emptyList()
        val calls = handle.findAll(MethodCallExpr::class.java)
        if (isExtendedInteractionPacket(calls)) return listOf(extendedInteraction(calls))
        if (isLimbInterpolationPacket(calls)) return listOf(limbSwing(calls))
        return emptyList()
    }

    private fun isExtendedInteractionPacket(calls: List<MethodCallExpr>): Boolean {
        val general = calls.singleOrNull { it.nameAsString == "interactOn" && it.scope.orElse(null)?.toString() == "sender" } ?: return false
        val positioned = calls.singleOrNull { it.nameAsString == "interactAt" && it.scope.orElse(null)?.toString() == "entityByID" } ?: return false
        return general.arguments.map(Any::toString) == listOf("entityByID", "interactionHand") &&
            positioned.arguments.map(Any::toString) == listOf("sender", "specificPoint", "interactionHand")
    }

    private fun isLimbInterpolationPacket(calls: List<MethodCallExpr>): Boolean {
        val call = calls.singleOrNull { it.nameAsString == "lerpTo" && it.scope.orElse(null)?.toString() == "entity" } ?: return false
        return call.arguments.map(Any::toString) == listOf(
            "position.x", "position.y", "position.z", "entity.getYRot()", "entity.getXRot()", "2"
        )
    }

    private fun extendedInteraction(calls: List<MethodCallExpr>): () -> Unit {
        val general = calls.single { it.nameAsString == "interactOn" && it.scope.orElse(null)?.toString() == "sender" }
        val positioned = calls.single { it.nameAsString == "interactAt" && it.scope.orElse(null)?.toString() == "entityByID" }
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyPositionedInteractionMixin", template("LegacyPositionedInteractionMixin").replace("@ENTITY_PACKAGE@", pkg),
            "net.minecraft.world.entity.player.Player", "net/minecraft/world/entity/player/Player.java",
            "b8a46f24e18ecd1e83ec553881732ed8a44f5768f38d749e46733676b3d128ef", family = "Legacy extended entity interaction"
        ))
        val generalTarget = general.getArgument(0).clone()
        val generalHand = general.getArgument(1).clone()
        val positionedEntity = positioned.scope.orElseThrow().clone()
        val positionedPlayer = positioned.getArgument(0).clone()
        val positionedHit = positioned.getArgument(1).clone()
        val positionedHand = positioned.getArgument(2).clone()
        extendedUse = true
        return {
            val helper = "$pkg.LegacyInteractionEntities"
            general.setScope(StaticJavaParser.parseExpression(helper)).setName("interact")
                .setArguments(com.github.javaparser.ast.NodeList(NameExpr("sender"), generalTarget, generalHand))
            positioned.setScope(StaticJavaParser.parseExpression(helper)).setName("interactAt")
                .setArguments(com.github.javaparser.ast.NodeList(positionedEntity, positionedPlayer, positionedHit, positionedHand))
        }
    }

    private fun limbSwing(calls: List<MethodCallExpr>): () -> Unit {
        val call = calls.single { it.nameAsString == "lerpTo" && it.scope.orElse(null)?.toString() == "entity" }
        interpolationAccess = mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyLimbInterpolationAccess", template("LegacyLimbInterpolationAccess"),
            "net.minecraft.world.entity.InterpolationHandler", "net/minecraft/world/entity/InterpolationHandler.java",
            "148d697c7c32b7c44bce5e754a28314f8ad2a644e7e1aafcc5694f1d9254c451", family = "Legacy two-tick limb interpolation"
        ))
        return {
            call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyLimbSwingMotion")).setName("update")
            call.setArgument(0, NameExpr("entity"))
            call.setArgument(1, NameExpr("position"))
            call.arguments.removeAt(2)
            call.arguments.removeLast()
        }
    }

    fun generated(): Map<Path, String> = buildMap {
        if (!extendedUse && interpolationAccess == null) return@buildMap
        val root = project.resolve("src/main/java/" + pkg.replace('.', '/'))
        if (extendedUse) put(root.resolve("LegacyInteractionEntities.java"),
            template("LegacyInteractionEntities").replace("@PACKAGE@", pkg))
        interpolationAccess?.let { access -> put(root.resolve("LegacyLimbSwingMotion.java"),
            template("LegacyLimbSwingMotion").replace("@PACKAGE@", pkg).replace("@INTERPOLATION_ACCESS@", access)) }
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/$name.java.template"
    )).bufferedReader().use { it.readText() }
}
