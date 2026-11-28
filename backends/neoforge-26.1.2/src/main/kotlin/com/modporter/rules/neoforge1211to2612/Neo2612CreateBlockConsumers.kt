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

/** Held buffers with a source-proven quad writer in the pinned Create renderers. */
internal class Neo2612CreateBlockConsumers(
    private val project: Path,
    private val snapshot: Neo2612CreateSourceSnapshot,
    sourceModules: () -> List<ResolvedSourceModule>,
    private val targetPonderPinned: Boolean
) {
    private var flatViewUsed = false
    private val sourcePonderProven by lazy {
        Neo2612CreateSourceSnapshot.matchesSourcePonderClass(sourceModules(), BUILDER, SOURCE_BUILDER_HASH)
    }
    private val sourceLightingProven by lazy {
        Neo2612CreateSourceSnapshot.matchesSourcePonderClass(sourceModules(), BUFFER, SOURCE_BUFFER_HASH)
    }

    fun plan(unit: CompilationUnit, call: MethodCallExpr, overrides: List<String>, pkg: String): List<() -> Unit>? {
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        val consumer = call.getArgument(5).toString()
        if (owner == SYMMETRY_WAND && consumer == "builder" && overrides.toSet() == setOf(NEOFORGE_VERTEX) && snapshot.matches(project)) {
            // The pinned initializer is Minecraft.renderBuffers().bufferSource().getBuffer(RenderType.solid()).
            // No custom quad writer is installed on that buffer.
            return emptyList()
        }
        if (owner !in SHADED_OWNERS || consumer != "sbbBuilder" || overrides.toSet() != setOf(BUILDER, NEOFORGE_VERTEX) ||
            !targetPonderPinned || !snapshot.matches(project) || !sourcePonderProven) return null

        // Catnip's 26.1.2 putBakedQuad still runs prepareForGeometry(shade) before writing the quad to BufferBuilder.
        // Target class SHA-256: df250a7550274d2dd0e69a8ed2da7d9da8ac9ac13da6ad4d965846dbddc519f5.
        val actions = unit.imports.mapNotNull { imported ->
            val target = if (imported.isStatic || imported.isAsterisk) null else TARGET_IMPORTS[imported.nameAsString]
            target?.let { { imported.setName(it); Unit } }
        }.toMutableList()
        if (owner == CONTRAPTION) {
            val statement = unit.findAll(ExpressionStmt::class.java).single {
                val expression = it.expression as? MethodCallExpr ?: return@single false
                expression.nameAsString == "renderInto" && expression.scope.orElse(null)?.toString() ==
                    "sbb.transform(matrices.getModel()).useLevelLight(level, matrices.getWorld())"
            }
            // Flywheel Transform#transform(PoseStack) passes the two matrices to the old buffer's raw pose and normal multiplies.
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
            actions += { check(statement.replace(StaticJavaParser.parseBlock(rendered))) }
        } else {
            // Catnip's new SchematicLevel implements the common level API, while the model and lighter read a client view.
            val draw = unit.primaryType.orElseThrow().asClassOrInterfaceDeclaration().getMethodsByName("drawLayer").single()
            val body = draw.body.orElseThrow()
            val enable = body.statements.single { it.toString() == "ModelBlockRenderer.enableCaching();" }
            val modelData = draw.findAll(MethodCallExpr::class.java).single {
                it.nameAsString == "getModelData" && it.arguments.size == 4 && it.getArgument(0).toString() == "renderWorld"
            }
            require(call.getArgument(0).toString() == "renderWorld")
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

    fun planLighting(unit: CompilationUnit, types: TypeSolver, pkg: String): List<() -> Unit> {
        if (!targetPonderPinned) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "useLevelLight" || call.arguments.size != 2) continue
            val world = call.getArgument(0) as? FieldAccessExpr ?: continue
            if (world.nameAsString != "world" || !snapshot.matches(project) || !sourceLightingProven) continue
            val field = runCatching { Neo2612Resolution.field(world, types) }.getOrNull() ?: continue
            if (!field.isField || field.asField().declaringType().qualifiedName != MOVEMENT_CONTEXT ||
                field.type.describe() != "net.minecraft.world.level.Level") continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != BUFFER || method.isStatic) continue
            flatViewUsed = true
            // Target Catnip's shaded buffer still samples world light at the transformed position.
            // Its light sampler uses block states and brightness from the same Level via BlockAndLightGetter.
            actions += {
                val view = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyFlatBlockView"), "lighting")
                    .addArgument(call.getArgument(0).clone())
                call.setArgument(0, view)
            }
        }
        return actions
    }

    fun planPartials(unit: CompilationUnit, types: TypeSolver, pkg: String): List<() -> Unit> {
        val owner = unit.primaryType.orElse(null) ?: return emptyList()
        if (owner.nameAsString !in PARTIAL_OWNERS || !snapshot.matches(project)) return emptyList()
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
                    val expectedOwner = when {
                        parent.scope.orElse(null) === value &&
                            (parent.nameAsString == "getQuads" && parent.arguments.size == 5 ||
                                parent.nameAsString == "getRenderTypes" && parent.arguments.size == 3) ->
                            "net.neoforged.neoforge.client.extensions.IBakedModelExtension"
                        parent.arguments.firstOrNull() === value && parent.nameAsString in PARTIAL_DRAWS -> PARTIAL_ITEM_RENDERER
                        else -> return false
                    }
                    return runCatching { Neo2612Resolution.method(parent, types).declaringType().qualifiedName }.getOrNull() == expectedOwner
                }
                else -> return false
            }
        }
    }

    fun planView(unit: CompilationUnit, pkg: String): List<() -> Unit> {
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val owner = type.fullyQualifiedName.orElse(null)
        if ((owner != VIRTUAL_WORLD && owner !in SHADE_DELEGATES) || !snapshot.matches(project)) return emptyList()
        val shade = type.getMethodsByName("getShade").single()
        val body = shade.body.orElseThrow().statements.single().asReturnStmt().expression.orElseThrow()
        val lighting = "net.minecraft.world.level.CardinalLighting"
        if (owner == VIRTUAL_WORLD) {
            require(body.toString() == "1f") { "The Create virtual world has a different source shade contract: $shade" }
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
        val delegation = body.asMethodCallExpr()
        val delegate = delegation.scope.orElseThrow()
        require(delegation.nameAsString == "getShade" && delegation.arguments.size == 2) { "Unexpected source shade delegation: $shade" }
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
        private const val MOVEMENT_CONTEXT = "com.simibubi.create.content.contraptions.behaviour.MovementContext"
        private const val PARTIAL_MODEL = "dev.engine_room.flywheel.lib.model.baked.PartialModel"
        private const val BAKED_MODEL = "net.minecraft.client.resources.model.BakedModel"
        private const val PARTIAL_ITEM_RENDERER = "com.simibubi.create.foundation.item.render.PartialItemModelRenderer"
        private val PARTIAL_DRAWS = setOf("render", "renderSolid", "renderGlowing", "renderSolidGlowing")
        private val PARTIAL_OWNERS = setOf("BeltModel", "WaterWheelRenderer", "SymmetryHandler", "SymmetryWandItemRenderer",
            "ExtendoGripItemRenderer", "PotatoCannonItemRenderer", "CardboardSwordItemRenderer", "WrenchItemRenderer",
            "WorldshaperItemRenderer", "LinkedControllerItemRenderer", "ConnectedGirderModel", "FactoryPanelModel",
            "PipeAttachmentModel", "TableClothModel")
        private const val NEOFORGE_VERTEX = "net.neoforged.neoforge.client.extensions.IVertexConsumerExtension"
        private const val CONTRAPTION = "com.simibubi.create.content.contraptions.render.ContraptionEntityRenderer"
        private const val SYMMETRY_WAND = "com.simibubi.create.content.equipment.symmetryWand.SymmetryHandler"
        private const val VIRTUAL_WORLD = "com.simibubi.create.foundation.virtualWorld.VirtualRenderWorld"
        private val SHADE_DELEGATES = setOf(
            "com.modporter.generated.create.compat.LegacyModelDataBlockAndTintGetter",
            "com.simibubi.create.foundation.utility.worldWrappers.WrappedBlockAndTintGetter",
            "com.simibubi.create.content.decoration.copycat.FilteredBlockAndTintGetter"
        )
        private val SHADED_OWNERS = setOf(CONTRAPTION, "com.simibubi.create.content.schematics.client.SchematicRenderer")
        private val TARGET_IMPORTS = listOf("ShadedBlockSbbBuilder", "SuperByteBuffer", "SuperByteBufferCache", "SuperRenderTypeBuffer")
            .associate { "net.createmod.catnip.render.$it" to "net.createmod.catnip.api.client.render.$it" } + mapOf(
                "net.createmod.catnip.animation.AnimationTickHolder" to "net.createmod.catnip.api.client.animation.AnimationTickHolder",
                "net.createmod.catnip.levelWrappers.SchematicLevel" to "net.createmod.catnip.api.level.wrapper.SchematicLevel"
            )
    }
}
