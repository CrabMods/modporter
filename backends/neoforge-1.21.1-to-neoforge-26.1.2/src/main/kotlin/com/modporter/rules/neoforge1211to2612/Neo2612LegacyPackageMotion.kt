package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import java.nio.file.Path

/** Transport legacy pre-spawn-data motion assignments using the target packet's decoded movement vector. */
internal class Neo2612LegacyPackageMotion(private val project: Path? = null) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val method = owner.getMethodsByName("recreateFromPacket").singleOrNull() ?: return emptyList()
        if (method.parameters.size != 1 ||
            runCatching { method.parameters.single().type.resolve().describe() }.getOrNull() !=
            "net.minecraft.network.protocol.game.ClientboundAddEntityPacket") return emptyList()
        val body = method.body.orElse(null) ?: return emptyList()
        val start = body.statements.indexOfFirst { it.toString() == "setDeltaMovement(packet.xa, packet.ya, packet.za);" }
        if (start <= 0 || body.statements.drop(start + 1).map { it.toString() } != listOf(
                "this.modporterLegacySpawnMotionX = packet.getXa();",
                "this.modporterLegacySpawnMotionY = packet.getYa();",
                "this.modporterLegacySpawnMotionZ = packet.getZa();",
                "this.modporterLegacySpawnMotionPending = true;"
            )) return emptyList()

        val replaced = body.statements.subList(start, start + 4).toList()
        val replacement = StaticJavaParser.parseBlock("""
            {
                var movement = packet.getMovement();
                int rawX = (int) (net.minecraft.util.Mth.clamp(movement.x(), -3.9, 3.9) * 8000.0);
                int rawY = (int) (net.minecraft.util.Mth.clamp(movement.y(), -3.9, 3.9) * 8000.0);
                int rawZ = (int) (net.minecraft.util.Mth.clamp(movement.z(), -3.9, 3.9) * 8000.0);
                setDeltaMovement(rawX, rawY, rawZ);
                this.modporterLegacySpawnMotionX = rawX / 8000.0;
                this.modporterLegacySpawnMotionY = rawY / 8000.0;
                this.modporterLegacySpawnMotionZ = rawZ / 8000.0;
            }
        """.trimIndent())
        val motion = owner.getMethodsByName("lerpMotion").singleOrNull() ?: return emptyList()
        val blend = motion.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "add" } ?: return emptyList()
        val deferred = owner.getMethodsByName("readSpawnData").singleOrNull()?.findAll(MethodCallExpr::class.java)
            ?.singleOrNull { it.nameAsString == "lerpMotion" } ?: return emptyList()
        if (motion.parameters.map { it.typeAsString } != listOf("double", "double", "double") ||
            blend.arguments.map { it.toString() } != motion.parameters.map { it.nameAsString } ||
            deferred.arguments.map { it.toString() } != listOf(
                "this.modporterLegacySpawnMotionX", "this.modporterLegacySpawnMotionY", "this.modporterLegacySpawnMotionZ")) {
            return emptyList()
        }
        return listOf({
            check(replaced.first().replace(replacement))
            replaced.drop(1).forEach { check(it.remove()) }
            motion.parameters.clear()
            motion.addParameter("net.minecraft.world.phys.Vec3", "motion")
            blend.setArguments(NodeList<Expression>(NameExpr("motion")))
            val vector = ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.phys.Vec3"),
                NodeList(deferred.arguments.map { it.clone() }))
            deferred.setArguments(NodeList<Expression>(vector))
        })
    }
}
