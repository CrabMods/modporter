package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Transport custom hat layers onto legacy parent models or onto the target parent model actually being drawn. */
internal class Neo2612LegacyHatLayer(
    private val project: Path,
    units: List<CompilationUnit>,
    private val pkg: () -> String,
    private val mixins: Neo2612GeneratedMixins
) {
    private val accessor = units.firstOrNull { unit ->
        val decl = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return@firstOrNull false
        val targetsAgeable = decl.annotations.any { ann ->
            ann.nameAsString == "Mixin" && (
                ann.findAll(ClassExpr::class.java).any { it.typeAsString.substringAfterLast('.') == "AgeableListModel" } ||
                    ann.findAll(StringLiteralExpr::class.java).any { it.asString().substringAfterLast('.') == "AgeableListModel" }
                )
        }
        targetsAgeable && decl.methods.any { m ->
            m.annotations.any { a -> a.nameAsString == "Invoker" && a.toString().contains("headParts") }
        } && decl.methods.any { m ->
            m.annotations.any { a -> a.nameAsString == "Invoker" && a.toString().contains("bodyParts") }
        }
    }
    private val accessorFqn = accessor?.primaryType?.flatMap { it.fullyQualifiedName }?.orElse(null)
    private val accessorSimple = accessorFqn?.substringAfterLast('.')

    private val ownerClass = units.asSequence()
        .mapNotNull { it.primaryType.orElse(null) as? ClassOrInterfaceDeclaration }
        .firstOrNull { type ->
            val all = type.getMethodsByName("registerOnAll").singleOrNull() ?: return@firstOrNull false
            val one = type.getMethodsByName("registerOn").singleOrNull() ?: return@firstOrNull false
            val render = type.getMethodsByName("render").firstOrNull() ?: return@firstOrNull false
            val headPart = type.getMethodsByName("getHeadPart").singleOrNull() ?: return@firstOrNull false
            all.parameters.singleOrNull()?.typeAsString == "EntityRenderDispatcher" &&
                one.parameters.singleOrNull()?.typeAsString == "EntityRenderer<?>" &&
                one.findAll(InstanceOfExpr::class.java).map { it.toString() }.toSet().containsAll(REGISTRATION_TESTS) &&
                render.findAll(InstanceOfExpr::class.java).map { it.toString() }.toSet().containsAll(DRAW_TESTS) &&
                headPart.findAll(CastExpr::class.java).any { it.type.toString() == accessorSimple }
        }
    private val owner = ownerClass?.findCompilationUnit()?.orElse(null)
    private val ownerSimple = ownerClass?.nameAsString

    private val registrationCalls: List<Pair<CompilationUnit, MethodCallExpr>> = if (ownerSimple == null) emptyList() else {
        units.flatMap { unit ->
            unit.findAll(MethodCallExpr::class.java).mapNotNull { call ->
                if (call.nameAsString != "registerOnAll" || call.arguments.size != 1) return@mapNotNull null
                if (call.scope.orElse(null)?.toString() != ownerSimple) return@mapNotNull null
                val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return@mapNotNull null
                val param = enclosing.parameters.singleOrNull() ?: return@mapNotNull null
                if (param.typeAsString.substringAfterLast('.') != "AddLayers") return@mapNotNull null
                unit to call
            }
        }
    }

    val used = owner != null && accessor != null && registrationCalls.isNotEmpty()

    init {
        if (used && accessorFqn != null) mixins.retireMainRegistration(project, accessorFqn)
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
        expression.findCompilationUnit().orElse(null) === owner && expression.type.toString() == accessorSimple &&
        expression.findAncestor(MethodDeclaration::class.java).orElse(null)?.nameAsString == "getHeadPart"

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!used) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        if (unit === owner) actions += bindLayer(unit)
        val calls = registrationCalls.filter { it.first === unit }.map { it.second }
        if (calls.isNotEmpty()) actions += bindEvent(unit, calls)
        return actions
    }

    private fun bindEvent(unit: CompilationUnit, calls: List<MethodCallExpr>): () -> Unit = {
        for (call in calls) {
            val method = call.findAncestor(MethodDeclaration::class.java).orElseThrow()
            val eventName = method.parameters.single().nameAsString
            val prevArg = call.getArgument(0) as? NameExpr
            call.setArgument(0, NameExpr(eventName))
            if (prevArg != null) {
                val varName = prevArg.nameAsString
                val dispatcher = method.findAll(VariableDeclarator::class.java).singleOrNull {
                    it.nameAsString == varName && it.typeAsString == "EntityRenderDispatcher"
                }
                if (dispatcher != null && method.findAll(NameExpr::class.java).none { it.nameAsString == varName }) {
                    val declaration = dispatcher.parentNode.orElseThrow().parentNode.orElseThrow()
                    check(declaration.remove())
                    unit.imports.removeIf { it.nameAsString == "net.minecraft.client.renderer.entity.EntityRenderDispatcher" }
                }
            }
        }
    }

    private fun bindLayer(unit: CompilationUnit): () -> Unit {
        val type = unit.getType(0).asClassOrInterfaceDeclaration()
        val typeSimple = type.nameAsString
        val all = type.getMethodsByName("registerOnAll").single()
        val one = type.getMethodsByName("registerOn").single()
        val render = type.getMethodsByName("render").single().body.orElseThrow()
        val oldParts = type.getMethodsByName("getHeadPart").single()
        val variant = render.statements.filterIsInstance<IfStmt>().single { it.condition.toString() == DRAW_TESTS.first() }
        require(variant.elseStmt.orElseThrow().asIfStmt().condition.toString() == DRAW_TESTS.last())
        val draw = render.statements.filterIsInstance<IfStmt>().single { it.condition.toString() == "!partsToHead.isEmpty()" }
        val transform = render.statements.single { it.toString() == "var msr = TransformStack.of(ms);" }
        require(all.parameters.single().typeAsString == "EntityRenderDispatcher" && one.parameters.single().typeAsString == "EntityRenderer<?>")
        val removedImports = REMOVED_BASE_IMPORTS + listOfNotNull(accessorFqn)
        val oldImports = unit.imports.filter { it.nameAsString in removedImports }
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
                        drawHat(ms, buffers, light, hat, info, $scope.LegacyHatParts.resolve(entity.getType(), root, info.part()));
                    } finally {
                        ms.popPose();
                    }
                }
            """.trimIndent()))
            all.setParameters(NodeList(StaticJavaParser.parseParameter("net.neoforged.neoforge.client.event.EntityRenderersEvent.AddLayers event")))
            all.setBody(StaticJavaParser.parseBlock("""
                {
                    for (var skin : event.getSkins()) registerOn($scope.LegacyVanillaLayers.playerTarget(event, skin));
                    $scope.LegacyVanillaLayers.livingTargets(event).forEach($typeSimple::registerOn);
                    $scope.LegacyVanillaLayers.addNativeModelLayers(event, $scope.LegacyHatParts::eligible, $typeSimple::renderNative);
                }
            """.trimIndent()))
            one.setParameters(NodeList(StaticJavaParser.parseParameter("$target<?, ?> renderer")))
            one.setBody(StaticJavaParser.parseBlock("""
                {
                    if (renderer == null) return;
                    var model = renderer.legacyModel();
                    if (!(model instanceof $scope.LegacyAgeableListModel<?>) && !(model instanceof $scope.LegacyHierarchicalModel<?>)) return;
                    (($target) renderer).addLayer(new $typeSimple(renderer));
                }
            """.trimIndent()))
            check(oldParts.remove())
            oldImports.forEach { it.remove() }
        }
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val name = "LegacyHatParts"
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
        val scope = pkg()
        return mapOf(project.resolve("src/main/java/${scope.replace('.', '/')}/$name.java") to text.replace("@PACKAGE@", scope))
    }

    private companion object {
        val DRAW_TESTS = listOf("entityModel instanceof AgeableListModel<?> model", "entityModel instanceof HierarchicalModel<?> model")
        val REGISTRATION_TESTS = setOf("entityRenderer instanceof LivingEntityRenderer<?, ?> livingRenderer",
            "model instanceof HierarchicalModel", "model instanceof AgeableListModel")
        val REMOVED_BASE_IMPORTS = setOf("net.minecraft.client.renderer.entity.EntityRenderDispatcher",
            "net.minecraft.client.renderer.entity.EntityRenderer", "net.minecraft.client.renderer.entity.LivingEntityRenderer",
            "net.minecraft.world.entity.player.Player")
    }
}
