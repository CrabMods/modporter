package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import java.nio.file.Path

/** Retain the two Extendo Grip use branches and the limb packet's interpolation duration. */
internal class Neo2612CreateInteractionPackets(
    private val project: Path,
    private val enabled: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated." + Neo2612Datagen().modId(project) + ".v2612.entity" }
    private var extendo = false
    private var interpolationAccess: String? = null

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        return when (unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)) {
            "com.simibubi.create.content.equipment.extendoGrip.ExtendoGripInteractionPacket" -> listOf(extendo(unit))
            "com.simibubi.create.content.contraptions.sync.LimbSwingUpdatePacket" -> listOf(limbSwing(unit))
            else -> emptyList()
        }
    }

    private fun extendo(unit: CompilationUnit): () -> Unit {
        val calls = unit.primaryType.orElseThrow().getMethodsByName("handle").single().findAll(MethodCallExpr::class.java)
        val general = calls.single { it.nameAsString == "interactOn" && it.scope.orElse(null)?.toString() == "sender" }
        val positioned = calls.single { it.nameAsString == "interactAt" && it.scope.orElse(null)?.toString() == "entityByID" }
        require(general.arguments.map(Any::toString) == listOf("entityByID", "interactionHand") &&
            positioned.arguments.map(Any::toString) == listOf("sender", "specificPoint", "interactionHand"))
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyExtendoGripUseMixin", template("LegacyExtendoGripUseMixin").replace("@ENTITY_PACKAGE@", pkg),
            "net.minecraft.world.entity.player.Player", "net/minecraft/world/entity/player/Player.java",
            "b8a46f24e18ecd1e83ec553881732ed8a44f5768f38d749e46733676b3d128ef", family = "Create Extendo Grip interaction"
        ))
        extendo = true
        return {
            val helper = "$pkg.LegacyExtendoGripInteractions"
            general.setScope(StaticJavaParser.parseExpression(helper)).setName("interact")
            general.arguments.addFirst(NameExpr("sender"))
            positioned.setScope(StaticJavaParser.parseExpression(helper))
            positioned.arguments.addFirst(NameExpr("entityByID"))
        }
    }

    private fun limbSwing(unit: CompilationUnit): () -> Unit {
        val call = unit.primaryType.orElseThrow().getMethodsByName("handle").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "lerpTo" && it.scope.orElse(null)?.toString() == "entity"
        }
        require(call.arguments.map(Any::toString) == listOf(
            "position.x", "position.y", "position.z", "entity.getYRot()", "entity.getXRot()", "2"
        ))
        interpolationAccess = mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyLimbInterpolationAccess", template("LegacyLimbInterpolationAccess"),
            "net.minecraft.world.entity.InterpolationHandler", "net/minecraft/world/entity/InterpolationHandler.java",
            "148d697c7c32b7c44bce5e754a28314f8ad2a644e7e1aafcc5694f1d9254c451", family = "Create two-tick limb interpolation"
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
        if (!extendo && interpolationAccess == null) return@buildMap
        val root = project.resolve("src/main/java/" + pkg.replace('.', '/'))
        if (extendo) put(root.resolve("LegacyExtendoGripInteractions.java"),
            template("LegacyExtendoGripInteractions").replace("@PACKAGE@", pkg))
        interpolationAccess?.let { access -> put(root.resolve("LegacyLimbSwingMotion.java"),
            template("LegacyLimbSwingMotion").replace("@PACKAGE@", pkg).replace("@INTERPOLATION_ACCESS@", access)) }
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/$name.java.template"
    )).bufferedReader().use { it.readText() }
}
