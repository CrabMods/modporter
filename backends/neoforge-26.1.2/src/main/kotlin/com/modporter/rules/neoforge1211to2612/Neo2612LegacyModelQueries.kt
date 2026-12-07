package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

/** Retain legacy model state-key, axis-delta, camera-transform, partial-head, and buffered-block queries. */
internal class Neo2612LegacyModelQueries(
    private val project: Path,
    private val enabled: Boolean = true,
    private val units: List<CompilationUnit> = emptyList()
) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.model" }
    private val modId by lazy { Neo2612ModMetadata.supportOwner(project) }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        stateKey(unit)?.let(actions::add)
        deltaDirection(unit)?.let(actions::add)
        headTransform(unit)?.let(actions::add)
        offhandTransform(unit)?.let(actions::add)
        wheelBuffer(unit)?.let(actions::add)
        return actions
    }

    private fun offhandTransform(unit: CompilationUnit): (() -> Unit)? {
        val call = unit.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "handleCameraTransforms" && it.arguments.size == 4 &&
                runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == "net.neoforged.neoforge.client.ClientHooks"
        } ?: return null
        val model = call.getArgument(1) as? MethodCallExpr ?: return null
        if (model.nameAsString != "getModel" || model.arguments.size != 4) return null
        return {
            val transformed = MethodCallExpr(call.getArgument(1).clone(), "applyTransform")
            transformed.addArgument(call.getArgument(2).clone())
            transformed.addArgument(call.getArgument(0).clone())
            transformed.addArgument(call.getArgument(3).clone())
            check(call.replace(transformed))
            if (unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).none { it.nameAsString == "ClientHooks" }) {
                unit.imports.removeIf { it.nameAsString == "net.neoforged.neoforge.client.ClientHooks" }
            }
        }
    }

    private fun wheelBuffer(unit: CompilationUnit): (() -> Unit)? {
        val call = unit.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "createForBlock" && it.arguments.size == 3 &&
                runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == "net.createmod.catnip.render.SuperBufferFactory" &&
                it.parentNode.orElse(null) is ReturnStmt &&
                runCatching { it.getArgument(0).calculateResolvedType().describe() }.getOrNull() == "net.minecraft.client.resources.model.BakedModel"
        } ?: return null
        val factory = call.scope.orElse(null) ?: return null
        val modelArg = call.getArgument(0).clone()
        val state = call.getArgument(1)
        val returned = call.parentNode.orElseThrow() as ReturnStmt
        val body = returned.parentNode.orElse(null) as? BlockStmt ?: return null
        return {
            body.addStatement(body.statements.indexOf(returned), StaticJavaParser.parseStatement("var modporterBuffers = $factory;"))
            body.addStatement(body.statements.indexOf(returned), StaticJavaParser.parseStatement("BlockState modporterState = $state;"))
            call.setScope(StaticJavaParser.parseExpression("modporterBuffers"))
            call.setArgument(0, StaticJavaParser.parseExpression("new $pkg.LegacyBlockModelBridge($modelArg, modporterState)"))
            call.setArgument(1, StaticJavaParser.parseExpression("modporterState"))
        }
    }

    private fun stateKey(unit: CompilationUnit): (() -> Unit)? {
        val calls = unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "stateToModelLocation" && it.arguments.size == 2 &&
                (it.scope.orElse(null)?.toString() == "BlockModelShaper" ||
                    runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.client.renderer.block.BlockModelShaper")
        }
        if (calls.isEmpty()) return null
        return {
            calls.forEach { it.setScope(StaticJavaParser.parseExpression("$pkg.LegacyModelResourceLocation")) }
            unit.imports.removeIf { it.nameAsString == "net.minecraft.client.renderer.block.BlockModelShaper" }
        }
    }

    private fun deltaDirection(unit: CompilationUnit): (() -> Unit)? {
        val calls = unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "fromDelta" && it.arguments.size == 3 &&
                (it.scope.orElse(null)?.toString() == "Direction" ||
                    runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.core.Direction")
        }
        if (calls.isEmpty()) return null
        return { calls.forEach { it.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels")).setName("directionFromDelta") } }
    }

    private fun headTransform(unit: CompilationUnit): (() -> Unit)? {
        val method = unit.primaryType.orElse(null)?.getMethodsByName("applyTransform")?.singleOrNull() ?: return null
        if (method.parameters.size != 3) return null
        val partialCall = method.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "applyTransform" && it.arguments.size == 3 &&
                it.scope.orElse(null)?.let { s -> s is MethodCallExpr && s.nameAsString == "get" && s.arguments.isEmpty() } == true
        } ?: return null
        val branch = partialCall.findAncestor(IfStmt::class.java).orElse(null) ?: return null
        if (!branch.condition.toString().contains("HEAD")) return null
        val returned = partialCall.parentNode.orElse(null) as? ReturnStmt ?: return null
        val getExpr = partialCall.scope.orElseThrow() as MethodCallExpr
        val partialFieldAccess = getExpr.scope.orElse(null) as? FieldAccessExpr ?: return null
        val fieldName = partialFieldAccess.nameAsString
        val modelPath = resolvePartialBlockPath(fieldName) ?: return null
        val modelFile = project.resolve("src/main/resources/assets/$modId/models/block/$modelPath.json")
        if (!Files.isRegularFile(modelFile)) return null
        val head = Json.parseToJsonElement(Files.readString(modelFile)).jsonObject["display"]?.jsonObject?.get("head")?.jsonObject
            ?: return null
        val translation = head["translation"]?.jsonArray?.map { it.jsonPrimitive.float } ?: listOf(0f, 0f, 0f)
        val scale = head["scale"]?.jsonArray?.map { it.jsonPrimitive.float } ?: listOf(1f, 1f, 1f)
        val matName = partialCall.getArgument(1).toString()
        return {
            check(returned.replace(StaticJavaParser.parseBlock("""
                {
                    $matName.translate(${translation[0]}F / 16.0F, ${translation[1]}F / 16.0F, ${translation[2]}F / 16.0F);
                    $matName.scale(${scale[0]}F, ${scale[1]}F, ${scale[2]}F);
                    return java.util.Objects.requireNonNull($pkg.LegacyBakedModels.partial($getExpr));
                }
            """.trimIndent())))
        }
    }

    private fun resolvePartialBlockPath(fieldName: String): String? {
        for (u in units) {
            for (assign in u.findAll(AssignExpr::class.java)) {
                if (assign.target.toString().substringAfterLast('.') != fieldName) continue
                val call = assign.value as? MethodCallExpr ?: continue
                if (call.nameAsString == "block" && call.arguments.singleOrNull() is StringLiteralExpr) {
                    return (call.getArgument(0) as StringLiteralExpr).asString()
                }
            }
            for (decl in u.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                if (decl.nameAsString != fieldName) continue
                val call = decl.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (call.nameAsString == "block" && call.arguments.singleOrNull() is StringLiteralExpr) {
                    return (call.getArgument(0) as StringLiteralExpr).asString()
                }
            }
        }
        return null
    }
}
