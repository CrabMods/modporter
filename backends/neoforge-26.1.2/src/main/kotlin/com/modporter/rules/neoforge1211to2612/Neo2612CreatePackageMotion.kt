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

/** Transport the legacy pre-spawn-data motion assignments using the target packet's decoded vector. */
internal class Neo2612CreatePackageMotion(private val project: Path) {
    private val source = Neo2612CreateSourceSnapshot()

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (owner.fullyQualifiedName.orElse(null) != "com.simibubi.create.content.logistics.box.PackageEntity" ||
            !source.matches(project)) return emptyList()
        val method = owner.getMethodsByName("recreateFromPacket").single()
        val body = method.body.orElseThrow()
        val start = body.statements.indexOfFirst { it.toString() == "setDeltaMovement(packet.xa, packet.ya, packet.za);" }
        require(method.parameters.single().type.resolve().describe() == "net.minecraft.network.protocol.game.ClientboundAddEntityPacket" &&
            start > 0 && body.statements.drop(start + 1).map { it.toString() } == listOf(
                "this.modporterLegacySpawnMotionX = packet.getXa();",
                "this.modporterLegacySpawnMotionY = packet.getYa();",
                "this.modporterLegacySpawnMotionZ = packet.getZa();",
                "this.modporterLegacySpawnMotionPending = true;"
            )) { "Create package spawn motion no longer has its pinned assignment order" }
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
        val motion = owner.getMethodsByName("lerpMotion").single()
        val blend = motion.findAll(MethodCallExpr::class.java).single { it.nameAsString == "add" }
        val deferred = owner.getMethodsByName("readSpawnData").single().findAll(MethodCallExpr::class.java)
            .single { it.nameAsString == "lerpMotion" }
        require(motion.parameters.map { it.typeAsString } == listOf("double", "double", "double") &&
            blend.arguments.map { it.toString() } == motion.parameters.map { it.nameAsString } &&
            deferred.arguments.map { it.toString() } == listOf(
                "this.modporterLegacySpawnMotionX", "this.modporterLegacySpawnMotionY", "this.modporterLegacySpawnMotionZ")) {
            "Create package motion no longer uses its three component blend"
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
