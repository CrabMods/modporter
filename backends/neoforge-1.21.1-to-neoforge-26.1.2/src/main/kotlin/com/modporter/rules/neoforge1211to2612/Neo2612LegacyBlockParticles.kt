package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import java.nio.file.Path

/** Keep supplied terrain-particle positions and direct ParticleEngine#crack block-hit calls. */
internal class Neo2612LegacyBlockParticles(
    private val project: Path,
    private val enabled: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated." + Neo2612Datagen().modId(project) + ".v2612.client" }
    private var engineAccess: String? = null

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "setPos" && call.arguments.size == 1) {
                val particle = call.scope.orElse(null) as? ObjectCreationExpr ?: continue
                val particleType = runCatching { particle.type.resolve().erasure().describe() }.getOrNull()
                if ((particleType == "net.minecraft.core.particles.BlockParticleOption" ||
                        (particleType == null && particle.type.nameAsString == "BlockParticleOption")) &&
                    particle.arguments.size == 2 && particle.anonymousClassBody.isEmpty) {
                    actions += {
                        val replacement = particle.clone()
                        replacement.addArgument(call.getArgument(0).clone())
                        check(call.replace(StaticJavaParser.parseExpression(replacement.toString())))
                    }
                }
            } else if (call.nameAsString == "crack" && call.arguments.size == 2 &&
                call.findAncestor(MethodDeclaration::class.java).orElse(null)?.nameAsString == "addHitEffects" &&
                isParticleEngine(call.scope.orElse(null))) {
                engineAccess = engineAccess ?: mixins.register(project, Neo2612GeneratedMixins.Mixin(
                    "LegacyParticleEngineAccess", template("LegacyParticleEngineAccess"),
                    "net.minecraft.client.particle.ParticleEngine", "net/minecraft/client/particle/ParticleEngine.java",
                    "a21ba65cf71d10d2376af9ff357fd9e2c35f8ae8f140a6314e35f56678b6586e",
                    Neo2612GeneratedMixins.Side.CLIENT, family = "direct block hit particles"
                ))
                actions += {
                    val receiver = call.scope.orElseThrow().clone()
                    call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockHitParticles"))
                    call.arguments.addFirst(receiver)
                }
            }
        }
        return actions
    }

    private fun isParticleEngine(scope: com.github.javaparser.ast.expr.Expression?): Boolean {
        val resolved = runCatching { scope?.calculateResolvedType()?.asReferenceType()?.qualifiedName }.getOrNull()
        return resolved == "net.minecraft.client.particle.ParticleEngine"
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
