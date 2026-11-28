package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Transport conductor hats onto legacy parent models or onto the target parent model actually being drawn. */
internal class Neo2612CreateHatLayer(
    private val project: Path,
    units: List<CompilationUnit>,
    private val pkg: () -> String,
    private val mixins: Neo2612GeneratedMixins
) {
    private val byType = units.mapNotNull { unit -> unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)?.let { it to unit } }.toMap()
    private val owner = byType[OWNER]
    private val listener = byType[LISTENER]
    private val accessor = byType[ACCESSOR]
    val used = owner != null && listener != null && accessor != null && Neo2612CreateSourceSnapshot().matches(project)

    init {
        if (used) mixins.retire(project, "create.mixins.json", "accessor.AgeableListModelAccessor")
    }

    fun retires(unit: CompilationUnit): Boolean = used && unit === accessor

    fun retargetsPattern(test: InstanceOfExpr): Boolean {
        if (!used || test.findCompilationUnit().orElse(null) !== owner) return false
        return when (test.findAncestor(MethodDeclaration::class.java).orElse(null)?.nameAsString) {
            "render" -> test.toString() in DRAW_TESTS
            "registerOn" -> test.toString() in REGISTRATION_TESTS
            else -> false
        }
    }

    fun legacyParentModel(type: ClassOrInterfaceType): Boolean {
        if (type.nameAsString !in setOf("AgeableListModel", "HierarchicalModel")) return false
        return type.findAncestor(InstanceOfExpr::class.java).map(::retargetsPattern).orElse(false)
    }

    fun retiresAccessorCall(expression: Expression): Boolean = used && expression is CastExpr &&
        expression.findCompilationUnit().orElse(null) === owner && expression.type.toString() == "AgeableListModelAccessor" &&
        expression.findAncestor(MethodDeclaration::class.java).orElse(null)?.nameAsString == "getHeadPart"

    fun plan(unit: CompilationUnit): List<() -> Unit> = when {
        !used -> emptyList()
        unit === owner -> listOf(bindLayer(unit))
        unit === listener -> listOf(bindEvent(unit))
        else -> emptyList()
    }

    private fun bindEvent(unit: CompilationUnit): () -> Unit {
        val method = unit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "addEntityRendererLayers" }
        val dispatcher = method.findAll(VariableDeclarator::class.java).single { it.nameAsString == "dispatcher" }
        val call = method.findAll(MethodCallExpr::class.java).single { it.toString() == "CreateHatArmorLayer.registerOnAll(dispatcher)" }
        val references = method.findAll(NameExpr::class.java).count { it.nameAsString == "dispatcher" }
        require(references == 2 && dispatcher.typeAsString == "EntityRenderDispatcher")
        val declaration = dispatcher.parentNode.orElseThrow().parentNode.orElseThrow()
        val imported = unit.imports.single { it.nameAsString == "net.minecraft.client.renderer.entity.EntityRenderDispatcher" }
        return {
            call.setArgument(0, NameExpr("event"))
            check(declaration.remove())
            check(imported.remove())
        }
    }

    private fun bindLayer(unit: CompilationUnit): () -> Unit {
        val type = unit.getType(0).asClassOrInterfaceDeclaration()
        val all = type.getMethodsByName("registerOnAll").single()
        val one = type.getMethodsByName("registerOn").single()
        val render = type.getMethodsByName("render").single().body.orElseThrow()
        val oldParts = type.getMethodsByName("getHeadPart").single()
        val variant = render.statements.filterIsInstance<IfStmt>().single { it.condition.toString() == DRAW_TESTS.first() }
        require(variant.elseStmt.orElseThrow().asIfStmt().condition.toString() == DRAW_TESTS.last())
        val draw = render.statements.filterIsInstance<IfStmt>().single { it.condition.toString() == "!partsToHead.isEmpty()" }
        val transform = render.statements.single { it.toString() == "var msr = TransformStack.of(ms);" }
        require(all.parameters.single().typeAsString == "EntityRenderDispatcher" && one.parameters.single().typeAsString == "EntityRenderer<?>")
        val oldImports = unit.imports.filter { it.nameAsString in REMOVED_IMPORTS }
        val scope = pkg()
        val target = "$scope.LegacyRenderLayerParent.Target"
        return {
            variant.setThenStmt(StaticJavaParser.parseBlock("""
                {
                    ModelPart head = model.prepareHeadAttachment(ms);
                    if (head != null) partsToHead.addAll(TrainHatInfo.getAdjustedPart(info, head, ""));
                }
            """.trimIndent()))
            val drawSource = draw.toString()
            check(transform.remove())
            check(draw.replace(StaticJavaParser.parseStatement("drawHat(ms, buffer, light, hat, info, partsToHead);")))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                private static void drawHat(PoseStack ms, MultiBufferSource buffer, int light, PartialModel hat,
                                            TrainHatInfo info, List<ModelPart> partsToHead) {
                    var msr = TransformStack.of(ms);
                    $drawSource
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                private static void renderNative(PoseStack ms, MultiBufferSource buffers, int light, LivingEntity entity, ModelPart root) {
                    PartialModel hat = EntityHats.getHatFor(entity);
                    if (hat == null) return;
                    TrainHatInfo info = TrainHatInfoReloadListener.getHatInfoFor(entity);
                    ms.pushPose();
                    try {
                        drawHat(ms, buffers, light, hat, info, $scope.LegacyCreateHatParts.resolve(entity.getType(), root, info.part()));
                    } finally {
                        ms.popPose();
                    }
                }
            """.trimIndent()))
            all.setParameters(NodeList(StaticJavaParser.parseParameter("net.neoforged.neoforge.client.event.EntityRenderersEvent.AddLayers event")))
            all.setBody(StaticJavaParser.parseBlock("""
                {
                    for (var skin : event.getSkins()) registerOn($scope.LegacyVanillaLayers.playerTarget(event, skin));
                    $scope.LegacyVanillaLayers.livingTargets(event).forEach(CreateHatArmorLayer::registerOn);
                    $scope.LegacyVanillaLayers.addNativeModelLayers(event, $scope.LegacyCreateHatParts::eligible, CreateHatArmorLayer::renderNative);
                }
            """.trimIndent()))
            one.setParameters(NodeList(StaticJavaParser.parseParameter("$target<?, ?> renderer")))
            one.setBody(StaticJavaParser.parseBlock("""
                {
                    if (renderer == null) return;
                    var model = renderer.legacyModel();
                    if (!(model instanceof $scope.LegacyAgeableListModel<?>) && !(model instanceof $scope.LegacyHierarchicalModel<?>)) return;
                    (($target) renderer).addLayer(new CreateHatArmorLayer(renderer));
                }
            """.trimIndent()))
            check(oldParts.remove())
            oldImports.forEach { it.remove() }
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val name = "LegacyCreateHatParts"
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
        val scope = pkg()
        return mapOf(project.resolve("src/main/java/${scope.replace('.', '/')}/$name.java") to text.replace("@PACKAGE@", scope))
    }

    private companion object {
        const val OWNER = "com.simibubi.create.content.equipment.hats.CreateHatArmorLayer"
        const val LISTENER = "com.simibubi.create.foundation.events.ClientEvents"
        const val ACCESSOR = "com.simibubi.create.foundation.mixin.accessor.AgeableListModelAccessor"
        val DRAW_TESTS = listOf("entityModel instanceof AgeableListModel<?> model", "entityModel instanceof HierarchicalModel<?> model")
        val REGISTRATION_TESTS = setOf("entityRenderer instanceof LivingEntityRenderer<?, ?> livingRenderer",
            "model instanceof HierarchicalModel", "model instanceof AgeableListModel")
        val REMOVED_IMPORTS = setOf(ACCESSOR, "net.minecraft.client.renderer.entity.EntityRenderDispatcher",
            "net.minecraft.client.renderer.entity.EntityRenderer", "net.minecraft.client.renderer.entity.LivingEntityRenderer",
            "net.minecraft.world.entity.player.Player")
    }
}
