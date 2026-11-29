package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import java.nio.file.Path

/** Keep the supplied terrain-particle position and the water wheel's direct master-block hit effect. */
internal class Neo2612CreateBlockParticles(
    private val project: Path,
    private val enabled: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated." + Neo2612Datagen().modId(project) + ".v2612.client" }
    private var engineAccess: String? = null

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        return when (owner) {
            "com.simibubi.create.content.contraptions.chassis.StickerBlock" -> listOf(positioned(unit, "pos"))
            "com.simibubi.create.foundation.mixin.client.EntityContraptionInteractionMixin" -> listOf(positioned(unit, "particlePos"))
            "com.simibubi.create.content.kinetics.waterwheel.WaterWheelStructuralBlock" -> listOf(wheelHit(unit))
            else -> emptyList()
        }
    }

    private fun positioned(unit: CompilationUnit, position: String): () -> Unit {
        val call = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "setPos" && it.scope.orElse(null) is ObjectCreationExpr &&
                it.arguments.singleOrNull()?.toString() == position
        }
        val particle = call.scope.orElseThrow().asObjectCreationExpr()
        require(particle.type.nameAsString == "BlockParticleOption" && particle.arguments.size == 2 &&
            particle.getArgument(0).toString() == "ParticleTypes.BLOCK" && particle.anonymousClassBody.isEmpty &&
            call.getArgument(0) is NameExpr)
        // The source constructor and setPos only stored their arguments. The position is a local read.
        return {
            val replacement = particle.clone()
            replacement.addArgument(call.getArgument(0).clone())
            check(call.replace(StaticJavaParser.parseExpression(replacement.toString())))
        }
    }

    private fun wheelHit(unit: CompilationUnit): () -> Unit {
        val call = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "crack" && it.scope.orElse(null)?.toString() == "manager"
        }
        require(call.findAncestor(MethodDeclaration::class.java).orElseThrow().nameAsString == "addHitEffects" &&
            call.arguments.map(Any::toString) == listOf(
                "WaterWheelStructuralBlock.getMaster(level, targetPos, state)", "bhr.getDirection()"
            ))
        engineAccess = mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyParticleEngineAccess", template("LegacyParticleEngineAccess"),
            "net.minecraft.client.particle.ParticleEngine", "net/minecraft/client/particle/ParticleEngine.java",
            "a21ba65cf71d10d2376af9ff357fd9e2c35f8ae8f140a6314e35f56678b6586e",
            Neo2612GeneratedMixins.Side.CLIENT, family = "Create direct block hit particles"
        ))
        return {
            val receiver = call.scope.orElseThrow().clone()
            call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockHitParticles"))
            call.arguments.addFirst(receiver)
        }
    }

    fun generated(): Map<Path, String> {
        val accessor = engineAccess ?: return emptyMap()
        val source = template("LegacyBlockHitParticles").replace("@PACKAGE@", pkg).replace("@ENGINE_ACCESS@", accessor)
        return mapOf(project.resolve("src/main/java/" + pkg.replace('.', '/') + "/LegacyBlockHitParticles.java") to source)
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/$name.java.template"
    )).bufferedReader().use { it.readText() }
}
