package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Route removed fluent buffer transforms through the same pose stack on the target buffer. */
internal class Neo2612LegacyBufferTransforms(private val project: Path, private val enabled: Boolean) {
    private data class Transform(val method: String, val parameters: List<String>, val reversed: Boolean)

    private val transforms = linkedSetOf<Transform>()
    private val target by lazy {
        "com.modporter.generated.${Neo2612ModMetadata.supportOwner(project)}.v2612.client.render.LegacyBufferTransforms"
    }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        actions += rendererTransforms(unit, types)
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
                "Source buffer transform is outside the target pose-stack contract: $call"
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

    private fun rendererTransforms(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val primary = unit.primaryType.orElse(null) ?: return emptyList()
        val owner = primary.fullyQualifiedName.orElse(null) ?: return emptyList()
        val staticCalls = primary.methods.filter { method ->
            method.isStatic && method.parameters.any { parameter ->
                // Keep an unresolved declaration for call-site binding. Known non-Flywheel helpers cannot be rewritten.
                runCatching { parameter.type.resolve().erasure().describe().startsWith(FLYWHEEL_TRANSFORMS) }.getOrDefault(true)
            }
        }.mapTo(mutableSetOf()) { it.nameAsString to it.parameters.size }
        if (staticCalls.isEmpty()) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.scope.isPresent || call.arguments.isEmpty()) continue
            if ((call.nameAsString to call.arguments.size) !in staticCalls) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (!method.isStatic || method.declaringType().qualifiedName != owner || method.numberOfParams != call.arguments.size) continue
            for (index in 0 until method.numberOfParams) {
                val paramType = runCatching { method.getParam(index).type.erasure().describe().substringBefore('<') }.getOrNull() ?: continue
                if (!paramType.startsWith(FLYWHEEL_TRANSFORMS)) continue
                val arg = call.getArgument(index)
                val argType = runCatching { Neo2612Resolution.type(arg, types).erasure().describe() }.getOrNull() ?: continue
                if (argType != BUFFER) continue
                actions += {
                    call.setArgument(index, StaticJavaParser.parseExpression(
                        "${FLYWHEEL_TRANSFORMS}TransformStack.of($arg.getTransforms())"))
                }
            }
        }
        return actions
    }

    fun generated(): Map<Path, String> {
        if (transforms.isEmpty()) return emptyMap()
        val methods = transforms.sortedWith(compareBy({ it.method }, { it.parameters.joinToString() })).joinToString("\n\n") { transform ->
            val names = transform.parameters.indices.map { "argument$it" }
            val parameters = transform.parameters.zip(names).joinToString("") { (type, name) -> ", $type $name" }
            val vertical = transform.method == "translateY"
            val arguments = if (vertical) "0.0F, ${names.single()}, 0.0F"
                else (if (transform.reversed) names.reversed() else names).joinToString(", ")
            val targetMethod = if (vertical) "translate" else transform.method
            """
                public static <T extends SuperByteBuffer> T ${transform.method}(T buffer$parameters) {
                    TransformStack.of(buffer.getTransforms()).$targetMethod($arguments);
                    return buffer;
                }
            """.trimIndent().prependIndent("    ")
        }
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package ${target.substringBeforeLast('.')};

            import dev.engine_room.flywheel.lib.transform.TransformStack;
            import net.createmod.catnip.api.client.render.SuperByteBuffer;

            public final class LegacyBufferTransforms {
                private LegacyBufferTransforms() {}
        """.trimIndent() + "\n\n$methods\n}\n"
        return mapOf(project.resolve("src/main/java/${target.replace('.', '/')}.java") to source)
    }

    private companion object {
        const val BUFFER = "net.createmod.catnip.render.SuperByteBuffer"
        const val FLYWHEEL_TRANSFORMS = "dev.engine_room.flywheel.lib.transform."
        val TYPE = Regex("[A-Za-z_$][A-Za-z0-9_.$]*")
        val TRANSFORMS = setOf("translate", "translateY", "translateBack", "center", "uncenter", "nudge", "rotate", "rotateTo", "rotateCentered",
            "rotateCenteredDegrees", "rotateX", "rotateY", "rotateZ", "rotateXDegrees", "rotateYDegrees", "rotateZDegrees",
            "rotateXCentered", "rotateYCentered", "rotateZCentered", "rotateXCenteredDegrees", "rotateYCenteredDegrees",
            "rotateZCenteredDegrees", "scale", "transform", "mulPose", "mulNormal", "pushPose", "popPose")
    }
}
