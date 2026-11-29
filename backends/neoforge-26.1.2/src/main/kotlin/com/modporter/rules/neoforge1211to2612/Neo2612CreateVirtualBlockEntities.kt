package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import java.nio.file.Path

/** Create renders both native and mod-owned block entities into its virtual scene's own buffers. */
internal class Neo2612CreateVirtualBlockEntities(private val project: Path) {
    private val snapshot = Neo2612CreateSourceSnapshot()

    class Binding(val immediateCall: MethodCallExpr, val rewrite: () -> Unit)

    fun bind(unit: CompilationUnit, pkg: () -> String): Binding? {
        val owner = unit.getClassByName("BlockEntityRenderHelper").orElse(null) ?: return null
        if (owner.fullyQualifiedName.orElse(null) != OWNER || !snapshot.matches(project)) return null
        val method = owner.getMethodsByName("renderBlockEntities").single()
        val body = method.body.orElseThrow()
        val loop = body.statements[0].asForStmt()
        val reset = body.statements[1].asIfStmt()
        val call = loop.findAll(MethodCallExpr::class.java).single { it.nameAsString == "render" }
        require(body.statements.size == 2 && call.scope.orElseThrow().toString() == "renderer" &&
            call.arguments.map(Any::toString) == listOf("blockEntity", "pt", "ms", "buffer", "light", "OverlayTexture.NO_OVERLAY") &&
            call.resolve().declaringType().qualifiedName == "net.minecraft.client.renderer.blockentity.BlockEntityRenderer") {
            "Create virtual block entities no longer share the pinned immediate render path: $call"
        }
        val translate = loop.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "translate" && it.scope.orElse(null)?.toString() == "TransformStack.of(ms)"
        }
        val lightReads = loop.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "getLightColor" && it.arguments.size == 2 &&
                it.resolve().declaringType().qualifiedName == "net.minecraft.client.renderer.LevelRenderer"
        }
        require(lightReads.size == 2) { "Create virtual block entities no longer read the source packed light twice" }
        val registryHelper = unit.imports.single { it.nameAsString == "net.createmod.catnip.registry.RegisteredObjectsHelper" }
        return Binding(call) {
            val bridge = "${pkg()}.LegacyVirtualBlockEntities"
            call.setScope(NameExpr("virtualRender"))
            call.arguments.removeAt(3) // The opened scope owns this same buffer source.
            call.arguments.removeLast() // No breaking overlay in the source virtual render.
            call.arguments.addFirst(NameExpr("renderer"))
            check(translate.replace(StaticJavaParser.parseExpression("ms.translate(pos.getX(), pos.getY(), pos.getZ())")))
            // Neo2612LightCoords already owns both packed-light calls.

            val scoped = StaticJavaParser.parseStatement("try (var virtualRender = $bridge.open(buffer)) {} finally {}").asTryStmt()
            check(loop.replace(scoped))
            scoped.tryBlock.addStatement(loop)
            check(reset.remove())
            scoped.finallyBlock.orElseThrow().addStatement(reset)
            unit.imports.removeIf { it.nameAsString in UNUSED_IMPORTS }
            registryHelper.setName("net.createmod.catnip.api.registry.RegisteredObjectsHelper")
        }
    }

    private companion object {
        const val OWNER = "com.simibubi.create.foundation.render.BlockEntityRenderHelper"
        val UNUSED_IMPORTS = setOf("net.minecraft.client.renderer.texture.OverlayTexture", "dev.engine_room.flywheel.lib.transform.TransformStack")
    }
}
