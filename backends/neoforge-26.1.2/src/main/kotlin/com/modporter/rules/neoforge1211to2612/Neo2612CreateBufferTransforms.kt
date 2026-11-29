package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Route the removed fluent buffer transforms through the same pose stack on the target buffer. */
internal class Neo2612CreateBufferTransforms(private val project: Path, private val enabled: Boolean) {
    private data class Transform(val method: String, val parameters: List<String>, val reversed: Boolean)

    private val transforms = linkedSetOf<Transform>()
    private val target = "com.modporter.generated.create.v2612.client.render.LegacyCreateBufferTransforms"

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        flagTransform(unit, types)?.let(actions::add)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in TRANSFORMS) continue
            val scope = call.scope.orElse(null) ?: continue
            val receiver = runCatching { Neo2612Resolution.type(scope, types).erasure().describe() }.getOrNull()
            if (receiver != BUFFER) continue
            val method = Neo2612Resolution.method(call, types)
            val owner = method.declaringType().qualifiedName
            if (owner != BUFFER && !owner.startsWith(FLYWHEEL_TRANSFORMS)) continue
            val parameters = (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe().replace('$', '.') }
            val reversed = owner == BUFFER && method.name == "rotate" && parameters == listOf("net.minecraft.core.Direction.Axis", "float")
            require(!method.isStatic && parameters.size == call.arguments.size && parameters.all(TYPE::matches) && (owner != BUFFER || reversed)) {
                "Create's source buffer transform is outside the target pose-stack contract: $call"
            }
            transforms += Transform(method.name, parameters, reversed)
            actions += {
                val receiverNode = call.scope.orElseThrow()
                val inputs = call.arguments.toList()
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(target), method.name)
                check(call.replace(replacement)) { "Bound buffer transform was detached: $call" }
                replacement.addArgument(receiverNode)
                inputs.forEach { replacement.addArgument(it) }
            }
        }
        return actions
    }

    private fun flagTransform(unit: CompilationUnit, types: TypeSolver): (() -> Unit)? {
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        val buffer = FLAG_BUFFERS[owner] ?: return null
        val call = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "transformFlag" && it.scope.isEmpty && it.arguments.firstOrNull()?.toString() == buffer
        }
        val method = Neo2612Resolution.method(call, types)
        val receiver = call.getArgument(0)
        require(method.isStatic && method.declaringType().qualifiedName == owner &&
            method.getParam(0).type.erasure().describe() == "${FLYWHEEL_TRANSFORMS}Transform" &&
            Neo2612Resolution.type(receiver, types).erasure().describe() == BUFFER)
        return {
            call.setArgument(0, StaticJavaParser.parseExpression("${FLYWHEEL_TRANSFORMS}TransformStack.of($receiver.getTransforms())"))
        }
    }

    fun generated(): Map<Path, String> {
        if (transforms.isEmpty()) return emptyMap()
        val methods = transforms.sortedWith(compareBy({ it.method }, { it.parameters.joinToString() })).joinToString("\n\n") { transform ->
            val names = transform.parameters.indices.map { "argument$it" }
            val parameters = transform.parameters.zip(names).joinToString("") { (type, name) -> ", $type $name" }
            val arguments = (if (transform.reversed) names.reversed() else names).joinToString(", ")
            """
                public static <T extends SuperByteBuffer> T ${transform.method}(T buffer$parameters) {
                    TransformStack.of(buffer.getTransforms()).${transform.method}($arguments);
                    return buffer;
                }
            """.trimIndent().prependIndent("    ")
        }
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package ${target.substringBeforeLast('.')};

            import dev.engine_room.flywheel.lib.transform.TransformStack;
            import net.createmod.catnip.api.client.render.SuperByteBuffer;

            public final class LegacyCreateBufferTransforms {
                private LegacyCreateBufferTransforms() {}
        """.trimIndent() + "\n\n$methods\n}\n"
        return mapOf(project.resolve("src/main/java/${target.replace('.', '/')}.java") to source)
    }

    private companion object {
        const val BUFFER = "net.createmod.catnip.render.SuperByteBuffer"
        const val FLYWHEEL_TRANSFORMS = "dev.engine_room.flywheel.lib.transform."
        val FLAG_BUFFERS = mapOf(
            "com.simibubi.create.content.logistics.packagePort.postbox.PostboxRenderer" to "sbb",
            "com.simibubi.create.content.trains.station.StationRenderer" to "flagBB"
        )
        val TYPE = Regex("[A-Za-z_$][A-Za-z0-9_.$]*")
        val TRANSFORMS = setOf("translate", "translateBack", "center", "uncenter", "nudge", "rotate", "rotateTo", "rotateCentered",
            "rotateCenteredDegrees", "rotateX", "rotateY", "rotateZ", "rotateXDegrees", "rotateYDegrees", "rotateZDegrees",
            "rotateXCentered", "rotateYCentered", "rotateZCentered", "rotateXCenteredDegrees", "rotateYCenteredDegrees",
            "rotateZCenteredDegrees", "scale", "transform", "mulPose", "mulNormal", "pushPose", "popPose")
    }
}
