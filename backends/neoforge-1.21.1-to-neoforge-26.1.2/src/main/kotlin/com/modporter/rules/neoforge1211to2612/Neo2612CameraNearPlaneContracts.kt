package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver

/**
 * Fail-closed admission for the source Camera#getNearPlane() compatibility helper.
 * Camera.java SHA-256: source 21.1.230 3f3d37289e5cef1cf23f6c913f13a381fd478bae2fab71f2bba38d5c6690187e;
 * target 26.1.2.126 7cdf0c619b91061bb72dda1e79546b741183d1189fa92a204c1a18e46aab7395.
 */
internal object Neo2612CameraNearPlaneContracts {
    private const val CAMERA = "net.minecraft.client.Camera"
    private const val NEAR_PLANE = "net.minecraft.client.Camera.NearPlane"
    private const val DISPATCHER = "net.minecraft.client.renderer.entity.EntityRenderDispatcher"
    private const val VEC3 = "net.minecraft.world.phys.Vec3"
    private val collisionNames = setOf("getNearPlane", "forwardVector", "upVector", "leftVector")

    fun requireSupported(
        unit: CompilationUnit,
        call: MethodCallExpr,
        types: TypeSolver,
        allUnits: Collection<CompilationUnit>
    ) {
        require(call.findCompilationUnit().orElse(null) === unit && unit.findAll(MethodCallExpr::class.java).any { it === call }) {
            "Camera#getNearPlane admission needs the current source node"
        }

        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrElse {
            throw IllegalArgumentException("Cannot resolve source Camera#getNearPlane: $call", it)
        }
        require(method.declaringType().qualifiedName == CAMERA && method.name == "getNearPlane" &&
            !method.isStatic && method.numberOfParams == 0 && method.returnType.describe() == NEAR_PLANE) {
            "Not the native source Camera#getNearPlane(): $call"
        }

        val cameraField = call.scope.orElse(null) as? FieldAccessExpr
            ?: throw IllegalArgumentException("Camera#getNearPlane needs the source dispatcher camera field: $call")
        val value = runCatching { Neo2612Resolution.field(cameraField, types) }.getOrElse {
            throw IllegalArgumentException("Cannot resolve the source dispatcher camera field: $cameraField", it)
        }
        require(value.isField) { "Camera receiver is not a field: $cameraField" }
        val field = value.asField()
        require(field.declaringType().qualifiedName == DISPATCHER && field.name == "camera" &&
            !field.isStatic && field.type.describe() == CAMERA) {
            "Camera#getNearPlane is not read from native EntityRenderDispatcher.camera: $call"
        }

        rejectProjectCameraCollisions(allUnits)
        requireImmediateConsumption(call, types)
    }

    private fun requireImmediateConsumption(call: MethodCallExpr, types: TypeSolver) {
        val parent = call.parentNode.orElse(null)
        if (parent is ExpressionStmt && parent.expression === call) return
        val use = parent as? MethodCallExpr
        require(use != null && use.scope.orElse(null) === call) {
            "Camera.NearPlane identity/result may not escape; consume it immediately through a source point method: $call"
        }
        val method = runCatching { Neo2612Resolution.method(use, types) }.getOrElse {
            throw IllegalArgumentException("Cannot resolve immediate Camera.NearPlane use: $use", it)
        }
        require(method.declaringType().qualifiedName == NEAR_PLANE && !method.isStatic && method.returnType.describe() == VEC3) {
            "Unsupported Camera.NearPlane use: $use"
        }
        val shape = when (method.name) {
            "getTopLeft", "getTopRight", "getBottomLeft", "getBottomRight" -> method.numberOfParams == 0
            "getPointOnPlane" -> method.numberOfParams == 2 &&
                method.getParam(0).type.describe() == "float" && method.getParam(1).type.describe() == "float"
            else -> false
        }
        require(shape) { "Unsupported Camera.NearPlane point method: $use" }
    }

    private fun rejectProjectCameraCollisions(allUnits: Collection<CompilationUnit>) {
        for (unit in allUnits) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val collisions = type.methods.filter(::isCollision)
                if (collisions.isEmpty()) continue
                val (qualifiedName, isCamera) = runCatching {
                    val resolved = type.resolve()
                    resolved.qualifiedName to
                        (resolved.qualifiedName == CAMERA || resolved.allAncestors.any { it.qualifiedName == CAMERA })
                }.getOrElse {
                    throw IllegalArgumentException("Cannot prove hierarchy for camera-sensitive type ${type.nameAsString}", it)
                }
                if (isCamera) {
                    throw IllegalArgumentException(
                        "Camera subclass $qualifiedName declares source/target-colliding methods: " +
                            collisions.joinToString { it.signature.asString() }
                    )
                }
            }
            for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent }) {
                val collisions = creation.anonymousClassBody.get().filterIsInstance<MethodDeclaration>().filter(::isCollision)
                if (collisions.isEmpty()) continue
                val isCamera = runCatching {
                    val base = creation.type.resolve().asReferenceType().typeDeclaration.orElseThrow()
                    base.qualifiedName == CAMERA || base.allAncestors.any { it.qualifiedName == CAMERA }
                }.getOrElse {
                    throw IllegalArgumentException("Cannot prove anonymous camera hierarchy for $creation", it)
                }
                if (isCamera) {
                    throw IllegalArgumentException(
                        "Anonymous Camera subclass declares source/target-colliding methods: " +
                            collisions.joinToString { it.signature.asString() }
                    )
                }
            }
        }
    }

    private fun isCollision(method: MethodDeclaration): Boolean =
        method.nameAsString in collisionNames && method.parameters.isEmpty()
}
