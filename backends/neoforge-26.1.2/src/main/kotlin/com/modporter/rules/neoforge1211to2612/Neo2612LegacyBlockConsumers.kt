package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.platforms.neoforge.ResolvedSourceModule
import java.nio.file.Path

/** Held buffers with source-proven quad writers and shaded buffer/view bridges. */
internal class Neo2612LegacyBlockConsumers(
    sourceModules: () -> List<ResolvedSourceModule>,
    private val targetPonderPinned: Boolean
) {
    private var flatViewUsed = false
    private val sourcePonderProven by lazy {
        Neo2612LibraryApiSurfaces.matchesSourcePonderClass(sourceModules(), BUILDER, SOURCE_BUILDER_HASH)
    }
    private val sourceLightingProven by lazy {
        Neo2612LibraryApiSurfaces.matchesSourcePonderClass(sourceModules(), BUFFER, SOURCE_BUFFER_HASH)
    }

    fun plan(unit: CompilationUnit, call: MethodCallExpr, overrides: List<String>, pkg: String): List<() -> Unit>? {
        val consumer = call.getArgument(5)
        if (overrides.toSet() == setOf(NEOFORGE_VERTEX) && isStandardBufferSourceLocal(consumer)) {
            // Buffer comes from Minecraft.renderBuffers().bufferSource().getBuffer(...) with no custom quad writer.
            return emptyList()
        }
        if (overrides.toSet() != setOf(BUILDER, NEOFORGE_VERTEX) || !targetPonderPinned || !sourcePonderProven) return null

        val actions = unit.imports.mapNotNull { imported ->
            val target = if (imported.isStatic || imported.isAsterisk) null else TARGET_IMPORTS[imported.nameAsString]
            target?.let { { imported.setName(it); Unit } }
        }.toMutableList()
        val contraptionRenderInto = unit.findAll(ExpressionStmt::class.java).singleOrNull {
            val expression = it.expression as? MethodCallExpr ?: return@singleOrNull false
            expression.nameAsString == "renderInto" && expression.scope.orElse(null)?.toString() ==
                "sbb.transform(matrices.getModel()).useLevelLight(level, matrices.getWorld())"
        }
        if (contraptionRenderInto != null) {
            val rendered = """
                {
                    var modelPose = matrices.getModel().last();
                    var bufferPose = sbb.getTransforms().last();
                    bufferPose.pose().mul(modelPose.pose());
                    bufferPose.normal().mul(modelPose.normal());
                    sbb.useLevelLight((net.minecraft.client.renderer.block.BlockAndTintGetter) level, matrices.getWorld())
                        .renderInto(poseStack, vc);
                }
            """.trimIndent()
            actions += { check(contraptionRenderInto.replace(StaticJavaParser.parseBlock(rendered))) }
        } else {
            val draw = unit.primaryType.orElse(null)?.asClassOrInterfaceDeclaration()?.getMethodsByName("drawLayer")?.singleOrNull()
                ?: return null
            val body = draw.body.orElse(null) ?: return null
            val enable = body.statements.singleOrNull { it.toString() == "ModelBlockRenderer.enableCaching();" } ?: return null
            val modelData = draw.findAll(MethodCallExpr::class.java).singleOrNull {
                it.nameAsString == "getModelData" && it.arguments.size == 4 && it.getArgument(0).toString() == "renderWorld"
            } ?: return null
            if (call.getArgument(0).toString() != "renderWorld") return null
            flatViewUsed = true
            actions += {
                body.addStatement(body.statements.indexOf(enable) + 1,
                    StaticJavaParser.parseStatement("var renderView = $pkg.LegacyFlatBlockView.of(renderWorld);"))
                modelData.setArgument(0, StaticJavaParser.parseExpression("renderView"))
                call.setArgument(0, StaticJavaParser.parseExpression("renderView"))
            }
        }
        return actions
    }

    private fun isStandardBufferSourceLocal(expr: Expression): Boolean {
        val name = (expr as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString ?: return false
        val method = expr.findAncestor(MethodDeclaration::class.java).orElse(null)
        val decl = runCatching { expr.resolve().toAst().orElse(null) as? VariableDeclarator }.getOrNull()
            ?: method?.findAll(VariableDeclarator::class.java)?.singleOrNull { it.nameAsString == name }
            ?: return false
        val init = decl.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (init.nameAsString != "getBuffer" || init.arguments.size != 1) return false
        val owner = runCatching { init.resolve().declaringType().qualifiedName }.getOrNull()
        if (owner in setOf("net.minecraft.client.renderer.MultiBufferSource", "net.minecraft.client.renderer.MultiBufferSource.BufferSource")) {
            return true
        }
        val bufName = (init.scope.orElse(null) as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString ?: return false
        val bufDecl = method?.findAll(VariableDeclarator::class.java)?.singleOrNull { it.nameAsString == bufName } ?: return false
        return bufDecl.typeAsString in setOf("MultiBufferSource", "BufferSource", "MultiBufferSource.BufferSource")
    }

    fun planLighting(unit: CompilationUnit, types: TypeSolver, pkg: String): List<() -> Unit> {
        if (!targetPonderPinned) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "useLevelLight" || call.arguments.size != 2) continue
            val world = call.getArgument(0) as? FieldAccessExpr ?: continue
            if (!sourceLightingProven) continue
            val field = runCatching { Neo2612Resolution.field(world, types) }.getOrNull() ?: continue
            if (!field.isField || field.asField().isStatic || field.type.describe() != "net.minecraft.world.level.Level") continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != BUFFER || method.isStatic) continue
            flatViewUsed = true
            actions += {
                val view = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyFlatBlockView"), "lighting")
                    .addArgument(call.getArgument(0).clone())
                call.setArgument(0, view)
            }
        }
        return actions
    }

    fun planPartials(unit: CompilationUnit, types: TypeSolver, pkg: String): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "get" || call.arguments.isNotEmpty() || call.scope.isEmpty ||
                !usesLegacyModel(call, types)) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != PARTIAL_MODEL || method.returnType.describe() != BAKED_MODEL) continue
            actions += {
                val wrapped = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels"), "partial")
                    .addArgument(call.clone())
                check(call.replace(wrapped)) { "Bound Flywheel partial was detached: $call" }
            }
        }
        return actions
    }

    private fun usesLegacyModel(call: MethodCallExpr, types: TypeSolver): Boolean {
        var value: Expression = call
        while (true) {
            val parent = value.parentNode.orElse(null)
            when (parent) {
                is EnclosedExpr -> value = parent
                is ConditionalExpr -> {
                    if (parent.condition === value) return false
                    value = parent
                }
                is VariableDeclarator -> return parent.initializer.orElse(null) === value &&
                    runCatching { parent.type.resolve().describe() }.getOrNull() == BAKED_MODEL
                is ReturnStmt -> return runCatching {
                    parent.findAncestor(MethodDeclaration::class.java).orElseThrow().type.resolve().describe()
                }.getOrNull() == BAKED_MODEL
                is MethodCallExpr -> {
                    if (parent.scope.orElse(null) === value &&
                        (parent.nameAsString == "getQuads" && parent.arguments.size == 5 ||
                            parent.nameAsString == "getRenderTypes" && parent.arguments.size == 3)) {
                        return runCatching { Neo2612Resolution.method(parent, types).declaringType().qualifiedName }.getOrNull() ==
                            "net.neoforged.neoforge.client.extensions.IBakedModelExtension"
                    }
                    if (parent.arguments.firstOrNull() === value) {
                        val resolved = runCatching { Neo2612Resolution.method(parent, types) }.getOrNull() ?: return false
                        return resolved.numberOfParams > 0 && runCatching { resolved.getParam(0).type.describe() }.getOrNull() == BAKED_MODEL
                    }
                    return false
                }
                else -> return false
            }
        }
    }

    fun planView(unit: CompilationUnit, pkg: String): List<() -> Unit> {
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val shade = type.getMethodsByName("getShade").singleOrNull { it.parameters.size == 2 } ?: return emptyList()
        val body = shade.body.orElse(null)?.statements?.singleOrNull()?.asReturnStmt()?.expression?.orElse(null) ?: return emptyList()
        val lighting = "net.minecraft.world.level.CardinalLighting"
        val ancestors = runCatching { type.resolve().allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
        if ("net.minecraft.world.level.Level" in ancestors && body.toString() in setOf("1f", "1.0f", "1F", "1.0F")) {
            flatViewUsed = true
            return listOf({
                type.addImplementedType("net.minecraft.client.renderer.block.BlockAndTintGetter")
                check(shade.replace(StaticJavaParser.parseBodyDeclaration("@Override public $lighting cardinalLighting() { return $pkg.LegacyFlatBlockView.FLAT; }")))
                type.addMember(StaticJavaParser.parseBodyDeclaration("""
                    @Override
                    public int getBlockTint(net.minecraft.core.BlockPos pos, net.minecraft.world.level.ColorResolver resolver) {
                        return resolver.getColor(getBiome(pos).value(), pos.getX(), pos.getZ());
                    }
                """.trimIndent()))
            })
        }
        val delegation = body as? MethodCallExpr ?: return emptyList()
        if (delegation.nameAsString != "getShade" || delegation.arguments.size != 2 ||
            "net.minecraft.world.level.BlockAndTintGetter" !in ancestors) return emptyList()
        val delegate = delegation.scope.orElse(null) ?: return emptyList()
        return listOf({
            check(shade.replace(StaticJavaParser.parseBodyDeclaration("@Override public $lighting cardinalLighting() { return $delegate.cardinalLighting(); }")))
        })
    }

    fun flatView(): Boolean = flatViewUsed

    companion object {
        private const val BUILDER = "net.createmod.catnip.render.ShadedBlockSbbBuilder"
        private const val SOURCE_BUILDER_HASH = "8bd45f30c55f599baca8e352f0382aa9e73cfae6d28e3b2c2ff17a293cabdea0"
        private const val BUFFER = "net.createmod.catnip.render.SuperByteBuffer"
        private const val SOURCE_BUFFER_HASH = "08f2aa52a7fa434cafcd253a0878ad7153aed6e35a7192646e1752a89a1e541b"
        private const val PARTIAL_MODEL = "dev.engine_room.flywheel.lib.model.baked.PartialModel"
        private const val BAKED_MODEL = "net.minecraft.client.resources.model.BakedModel"
        private const val NEOFORGE_VERTEX = "net.neoforged.neoforge.client.extensions.IVertexConsumerExtension"
        private val TARGET_IMPORTS = listOf("ShadedBlockSbbBuilder", "SuperByteBuffer", "SuperByteBufferCache", "SuperRenderTypeBuffer")
            .associate { "net.createmod.catnip.render.$it" to "net.createmod.catnip.api.client.render.$it" } + mapOf(
                "net.createmod.catnip.animation.AnimationTickHolder" to "net.createmod.catnip.api.client.animation.AnimationTickHolder",
                "net.createmod.catnip.levelWrappers.SchematicLevel" to "net.createmod.catnip.api.level.wrapper.SchematicLevel"
            )
    }
}
