package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** Render virtual-scene block entities into an isolated LegacyVirtualBlockEntities submission scope. */
internal class Neo2612LegacyVirtualBlockEntities(private val project: Path) {
    class Binding(val immediateCall: MethodCallExpr, val rewrite: () -> Unit)

    fun bind(unit: CompilationUnit, pkg: () -> String): Binding? {
        val method = unit.findAll(MethodDeclaration::class.java).singleOrNull { it.nameAsString == "renderBlockEntities" }
            ?: return null
        val body = method.body.orElse(null) ?: return null
        if (body.statements.size != 2) return null
        val loop = body.statements[0] as? ForStmt ?: return null
        val reset = body.statements[1] as? IfStmt ?: return null
        val call = loop.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "render" && it.arguments.size == 6 &&
                runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() ==
                "net.minecraft.client.renderer.blockentity.BlockEntityRenderer"
        } ?: return null
        if (call.scope.orElse(null)?.toString() != "renderer" ||
            call.arguments.map(Any::toString) != listOf("blockEntity", "pt", "ms", "buffer", "light", "OverlayTexture.NO_OVERLAY")) {
            return null
        }
        val translate = loop.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "translate" && it.scope.orElse(null)?.toString() == "TransformStack.of(ms)"
        } ?: return null
        val lightReads = loop.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "getLightColor" && it.arguments.size == 2 &&
                runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.client.renderer.LevelRenderer"
        }
        require(lightReads.size == 2) { "Virtual block entities no longer read the source packed light twice" }
        val registryHelper = unit.imports.singleOrNull { it.nameAsString == "net.createmod.catnip.registry.RegisteredObjectsHelper" }
        return Binding(call) {
            val bridge = "${pkg()}.LegacyVirtualBlockEntities"
            call.setScope(NameExpr("virtualRender"))
            call.arguments.removeAt(3)
            call.arguments.removeLast()
            call.arguments.addFirst(NameExpr("renderer"))
            check(translate.replace(StaticJavaParser.parseExpression("ms.translate(pos.getX(), pos.getY(), pos.getZ())")))

            val scoped = StaticJavaParser.parseStatement("try (var virtualRender = $bridge.open(buffer)) {} finally {}").asTryStmt()
            check(loop.replace(scoped))
            scoped.tryBlock.addStatement(loop)
            check(reset.remove())
            scoped.finallyBlock.orElseThrow().addStatement(reset)
            unit.imports.removeIf { it.nameAsString in UNUSED_IMPORTS }
            registryHelper?.setName("net.createmod.catnip.api.registry.RegisteredObjectsHelper")
        }
    }

    private companion object {
        val UNUSED_IMPORTS = setOf("net.minecraft.client.renderer.texture.OverlayTexture", "dev.engine_room.flywheel.lib.transform.TransformStack")
    }
}
