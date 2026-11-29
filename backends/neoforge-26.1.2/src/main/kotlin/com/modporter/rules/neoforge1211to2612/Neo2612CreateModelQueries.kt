package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

/** Retain the pinned Create models' legacy face, state-key and axis queries on the target platform. */
internal class Neo2612CreateModelQueries(private val project: Path, private val enabled: Boolean) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.model" }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        return when (unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)) {
            in FACE_OWNERS -> listOf(faceQuery(unit))
            "com.simibubi.create.foundation.model.ModelSwapper" -> listOf(stateKey(unit))
            "com.simibubi.create.content.logistics.factoryBoard.FactoryPanelModel" -> listOf(deltaDirection(unit))
            "com.simibubi.create.content.equipment.goggles.GogglesModel" -> listOf(gogglesTransform(unit))
            else -> emptyList()
        }
    }

    private fun faceQuery(unit: CompilationUnit): () -> Unit {
        val call = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "shouldRenderFace" && it.scope.orElse(null)?.toString() == "Block" && it.arguments.size == 5
        }
        require(call.arguments.map(Any::toString) in FACE_ARGUMENTS)
        require(call.resolve().declaringType().qualifiedName == "net.minecraft.world.level.block.Block")
        return { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels")) }
    }

    private fun stateKey(unit: CompilationUnit): () -> Unit {
        val call = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "stateToModelLocation" && it.scope.orElse(null)?.toString() == "BlockModelShaper"
        }
        require(call.arguments.map(Any::toString) == listOf("blockRl", "state") &&
            unit.imports.any { it.nameAsString == "net.minecraft.client.renderer.block.BlockModelShaper" })
        return {
            call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyModelResourceLocation"))
            unit.imports.removeIf { it.nameAsString == "net.minecraft.client.renderer.block.BlockModelShaper" }
        }
    }

    private fun deltaDirection(unit: CompilationUnit): () -> Unit {
        val call = unit.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "fromDelta" && it.scope.orElse(null)?.toString() == "Direction"
        }
        require(call.arguments.map(Any::toString) ==
            listOf("(int) Math.round(quadNormal.x)", "(int) Math.round(quadNormal.y)", "(int) Math.round(quadNormal.z)"))
        return { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels")).setName("directionFromDelta") }
    }

    private fun gogglesTransform(unit: CompilationUnit): () -> Unit {
        val method = unit.primaryType.orElseThrow().getMethodsByName("applyTransform").single()
        val call = method.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "applyTransform" && it.scope.orElse(null)?.toString() == "AllPartialModels.GOGGLES.get()"
        }
        require(call.arguments.map(Any::toString) == listOf("cameraItemDisplayContext", "mat", "leftHanded"))
        val returned = call.parentNode.orElseThrow() as ReturnStmt
        val model = project.resolve("src/main/resources/assets/create/models/block/goggles.json")
        val head = Json.parseToJsonElement(Files.readString(model)).jsonObject.getValue("display").jsonObject.getValue("head").jsonObject
        require(head.keys == setOf("translation", "scale") &&
            head.getValue("translation").jsonArray.map { it.jsonPrimitive.float } == listOf(0f, 5.75f, 0f) &&
            head.getValue("scale").jsonArray.map { it.jsonPrimitive.float } == listOf(1.6f, 1.6f, 1.6f)) {
            "The goggles head transform has changed"
        }
        return {
            // The target partial exposes the baked block model. Apply its authored head transform before returning the item view.
            check(returned.replace(StaticJavaParser.parseBlock("""
                {
                    mat.translate(0.0F, 5.75F / 16.0F, 0.0F);
                    mat.scale(1.6F, 1.6F, 1.6F);
                    return java.util.Objects.requireNonNull($pkg.LegacyBakedModels.partial(AllPartialModels.GOGGLES.get()));
                }
            """.trimIndent())))
        }
    }

    private companion object {
        val FACE_OWNERS = setOf(
            "com.simibubi.create.content.decoration.copycat.CopycatModel",
            "com.simibubi.create.foundation.block.connected.CTModel",
            "com.simibubi.create.content.logistics.tableCloth.TableClothModel"
        )
        val FACE_ARGUMENTS = setOf(
            listOf("material", "world", "pos", "face", "neighbourPos"),
            listOf("state", "world", "pos", "face", "mutablePos.setWithOffset(pos, face)"),
            listOf("state", "world", "pos", "side", "pos.relative(side)")
        )
    }
}
