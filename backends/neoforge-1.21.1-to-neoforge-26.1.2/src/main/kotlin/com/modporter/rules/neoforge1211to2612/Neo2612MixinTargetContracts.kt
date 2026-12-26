package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Source-bound 1.21.1 → 26.1.2 Mixin target contract migrations (zero reflection).
 *
 * Each rule is anchored to exact pinned 26.1.2 Minecraft class layouts from `minecraft-patched-26.1.2.126-sources.jar`:
 * 1. `Block#descriptionId` moved to `BlockBehaviour#descriptionId` as `protected final String` (`BlockBehaviour.java:100`),
 *    and `Item#descriptionId` became `protected final String` (`Item.java:118`): retarget pure `descriptionId`
 *    `@Mixin(Block.class)` accessors to `BlockBehaviour.class` and add `@Mutable` to `descriptionId` setters.
 * 2. `BlockBehaviour#propagatesSkylightDown(BlockState, BlockGetter, BlockPos)` lost `(BlockGetter, BlockPos)`
 *    (`BlockBehaviour.java:378`): narrow `@Invoker("propagatesSkylightDown")` declarations and resolved call sites to 1 arg.
 * 3. `RegistryDataLoader#loadContentsFromManager` moved into `ResourceManagerRegistryLoadTask#load`
 *    (`ResourceManagerRegistryLoadTask.java:53-85`, `RegistryLoadTask.java:122-126`): retarget pure
 *    `loadContentsFromManager` `@At("RETURN")` injectors to `ResourceManagerRegistryLoadTask` using zero-reflection
 *    generated `@Accessor` mixins and `.thenRun(...)` on the returned `CompletableFuture<?>`.
 * 4. `GameRenderer#render` replaced its single `ProfilerFiller#popPush("gui")` with `ProfilerFiller#push("gui")`
 *    (`GameRenderer.java:427-483`, ordinal 2 after `push("render")` and `push("world")`).
 * 5. `StructureTemplate#placeInWorld` shifted its `BlockState state` local at `StructureBlockInfo.nbt` ordinal 0
 *    from slot 22 to slot 24 (`StructureTemplate.java:253-287`; slot 22 is now `BlockPos blockPos`).
 */
internal class Neo2612MixinTargetContracts(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins,
    private val detachedMixins: Neo2612DetachedMixinInterfaces = Neo2612DetachedMixinInterfaces(project, units, mixins)
) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val used = linkedSetOf<String>()
    private val canonicalUnits = IdentityHashMap<CompilationUnit, Boolean>()
    private val generatedFiles = linkedMapOf<Path, String>()
    private var emptyIngredientUsed = false
    private val modId by lazy { Neo2612Datagen().modId(project) }

    internal val detached: Neo2612DetachedMixinInterfaces get() = detachedMixins

    private fun isLoaderOnlyUnit(unit: CompilationUnit): Boolean = detachedMixins.isLoaderOnlyUnit(unit)

    init {
        planDescriptionIdAccessors()
        planPropagatesSkylightDownInvokers()
        planRegistryDataLoaderInjectors()
        planGameRendererProfilerInjectors()
        planStructureTemplateLocalSlots()
        planItemComponentsAccessors()
        planExplosionDamageSourceAccessors()
        planRecipeManagerAccessors()
        planSmithingTransformAccessors()
        planSmithingTrimInvokers()
        planIngredientGetItemsInjectors()
        planLootModifierManagerAccessors()
        planNeoForgeEventHandlerAccessors()
        planBlockBreakingMixins()
        planTrunkPlacerSetDirtMixins()
        planV38183ComponentSchemaMixins()
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun needsCanonicalPrint(unit: CompilationUnit): Boolean = canonicalUnits[unit] == true

    fun usesEmptyIngredient(): Boolean = emptyIngredientUsed

    fun generated(): Map<Path, String> = generatedFiles.toMap()

    fun notes(): List<ReportNote> = used.map { ReportNote("Mixin target contracts", it) }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    private fun planBlockBreakingMixins() {
        for (unit in units) {
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mixinAnn = findAnnotation(cls, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                val isBrdTarget = targets.any { it.second == BLOCK_RENDER_DISPATCHER } ||
                    annotationStringList(mixinAnn, "targets").any {
                        it == BLOCK_RENDER_DISPATCHER || it == BLOCK_RENDER_DISPATCHER.replace('.', '/')
                    }
                if (!isBrdTarget) continue
                require(!isLoaderOnlyUnit(unit)) { "BlockRenderDispatcher mixin must not live in a loader-only unit: ${cls.nameAsString}" }
                require(targets.size == 1 && annotationStringList(mixinAnn, "targets").isEmpty()) {
                    "BlockRenderDispatcher mixin with multiple or string targets has no proven LevelRenderer transport: ${cls.nameAsString}"
                }
                require(cls.members.all { member ->
                    (member is com.github.javaparser.ast.body.ConstructorDeclaration && member.parameters.isEmpty()) ||
                        (member is MethodDeclaration && findAnnotation(member, INJECT) != null)
                }) {
                    "BlockRenderDispatcher mixin has unsupported members outside renderBreakingTexture @Inject: ${cls.nameAsString}"
                }
                val injectors = cls.methods.filter { m -> findAnnotation(m, INJECT) != null }
                require(injectors.isNotEmpty()) {
                    "BlockRenderDispatcher mixin has no @Inject(method = \"renderBreakingTexture\") handler: ${cls.nameAsString}"
                }
                data class Spec(
                    val method: MethodDeclaration,
                    val injectAnn: AnnotationExpr,
                    val stateParam: String,
                    val posParam: String,
                    val levelParam: String?,
                    val ciParam: String,
                    val cancelCalls: List<MethodCallExpr>,
                    val trailingReturns: List<ReturnStmt>,
                    val earlyReturns: List<ReturnStmt>
                )
                val specs = mutableListOf<Spec>()
                var anyUsesLevel = false
                for (method in injectors) {
                    val injectAnn = findAnnotation(method, INJECT)!!
                    val methodsList = annotationStringList(injectAnn, "method")
                    require(methodsList.size == 1 && methodsList.single().startsWith("renderBreakingTexture")) {
                        "BlockRenderDispatcher mixin @Inject target is unsupported: ${method.declarationAsString}"
                    }
                    val atAnn = extractSingleAt(injectAnn)
                    require(atAnn != null && annotationString(atAnn, "value") == "HEAD" &&
                        annotationBoolean(injectAnn, "cancellable") == true) {
                        "BlockRenderDispatcher renderBreakingTexture @Inject must use @At(\"HEAD\") and cancellable = true: ${method.declarationAsString}"
                    }
                    require(!method.isStatic && method.type.isVoidType && (method.parameters.size == 6 || method.parameters.size == 7)) {
                        "BlockRenderDispatcher renderBreakingTexture @Inject has unexpected signature: ${method.declarationAsString}"
                    }
                    val paramDescs = method.parameters.map { p -> runCatching { p.type.resolve().describe() }.getOrNull() ?: p.typeAsString }
                    require(
                        (paramDescs[0] == BLOCK_STATE || paramDescs[0].endsWith("BlockState")) &&
                            (paramDescs[1] == BLOCK_POS || paramDescs[1].endsWith("BlockPos")) &&
                            (paramDescs[2] == BLOCK_AND_TINT_GETTER || paramDescs[2] == BLOCK_GETTER || paramDescs[2].endsWith("BlockAndTintGetter") || paramDescs[2].endsWith("BlockGetter")) &&
                            (paramDescs[3] == POSE_STACK || paramDescs[3].endsWith("PoseStack")) &&
                            (paramDescs[4] == VERTEX_CONSUMER || paramDescs[4].endsWith("VertexConsumer")) &&
                            (method.parameters.size == 6 || paramDescs[5] == MODEL_DATA || paramDescs[5].endsWith("ModelData")) &&
                            (paramDescs.last() == CALLBACK_INFO || paramDescs.last().endsWith("CallbackInfo"))
                    ) {
                        "BlockRenderDispatcher renderBreakingTexture parameters do not match 1.21.1 signature: ${method.declarationAsString}"
                    }
                    val body = method.body.orElse(null)
                        ?: throw IllegalArgumentException("BlockRenderDispatcher @Inject has no body: ${method.declarationAsString}")
                    val forbiddenNames = buildList {
                        add(method.getParameter(3).nameAsString)
                        add(method.getParameter(4).nameAsString)
                        if (method.parameters.size == 7) add(method.getParameter(5).nameAsString)
                    }.toSet()
                    val forbiddenUse = body.findAll(NameExpr::class.java).firstOrNull { it.nameAsString in forbiddenNames }
                    require(forbiddenUse == null) {
                        "BlockRenderDispatcher renderBreakingTexture reads PoseStack/VertexConsumer/ModelData which is unavailable during LevelRenderer.extractBlockDestroyAnimation: $forbiddenUse"
                    }
                    val stateParam = method.getParameter(0).nameAsString
                    val posParam = method.getParameter(1).nameAsString
                    val levelParamRaw = method.getParameter(2).nameAsString
                    val levelUsed = body.findAll(NameExpr::class.java).any { it.nameAsString == levelParamRaw }
                    if (levelUsed) anyUsesLevel = true
                    val ciParam = method.parameters.last().nameAsString
                    val cancelCalls = mutableListOf<MethodCallExpr>()
                    val trailingReturns = mutableListOf<ReturnStmt>()
                    for (use in body.findAll(NameExpr::class.java).filter { it.nameAsString == ciParam }) {
                        val call = use.parentNode.orElse(null) as? MethodCallExpr
                        require(call != null && call.scope.orElse(null) === use && call.nameAsString == "cancel" && call.arguments.isEmpty()) {
                            "Unsupported CallbackInfo usage in BlockRenderDispatcher mixin (only ci.cancel() is supported): ${use.parentNode.orElse(use)}"
                        }
                        val stmt = call.parentNode.orElse(null) as? ExpressionStmt
                            ?: throw IllegalArgumentException("ci.cancel() must be a standalone statement: $call")
                        val block = stmt.parentNode.orElse(null) as? BlockStmt
                        if (block != null) {
                            val idx = block.statements.indexOf(stmt)
                            val next = block.statements.getOrNull(idx + 1) as? ReturnStmt
                            if (next != null && next.expression.isEmpty) {
                                trailingReturns += next
                            }
                        }
                        cancelCalls += call
                    }
                    val earlyReturns = body.findAll(ReturnStmt::class.java).filter { ret ->
                        ret.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) === method &&
                            ret.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty &&
                            ret !in trailingReturns
                    }
                    require(earlyReturns.all { it.expression.isEmpty }) {
                        "Unexpected valued return in void BlockRenderDispatcher @Inject: ${method.declarationAsString}"
                    }
                    specs += Spec(
                        method = method,
                        injectAnn = injectAnn,
                        stateParam = stateParam,
                        posParam = posParam,
                        levelParam = if (levelUsed) levelParamRaw else null,
                        ciParam = ciParam,
                        cancelCalls = cancelCalls,
                        trailingReturns = trailingReturns,
                        earlyReturns = earlyReturns
                    )
                }

                canonicalUnits[unit] = true
                used += "BlockRenderDispatcher#renderBreakingTexture -> LevelRenderer#extractBlockDestroyAnimation"
                add(unit) {
                    val classExpr = targets.single().first
                    classExpr.setType(StaticJavaParser.parseClassOrInterfaceType(LEVEL_RENDERER))
                    if (anyUsesLevel && cls.fields.none { f -> f.variables.any { it.nameAsString == "level" } }) {
                        cls.members.add(
                            0,
                            StaticJavaParser.parseBodyDeclaration(
                                "@org.spongepowered.asm.mixin.Shadow private net.minecraft.client.multiplayer.ClientLevel level;"
                            )
                        )
                    }
                    for (spec in specs) {
                        spec.injectAnn.replace(
                            StaticJavaParser.parseAnnotation(
                                "@Inject(method = \"$EXTRACT_BLOCK_DESTROY\", at = @At(\"RETURN\"))"
                            )
                        )
                        val body = spec.method.body.orElseThrow()
                        val usedNames = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() +
                            body.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
                            setOf(spec.stateParam, spec.posParam, spec.levelParam ?: "", spec.ciParam)
                        fun fresh(base: String): String {
                            var c = base
                            var i = 0
                            while (c in usedNames) c = "$base${++i}"
                            return c
                        }
                        val camParam = fresh("modporterCamera")
                        val renderStateParam = fresh("modporterRenderState")
                        val ciName = fresh("modporterCi")
                        val breakVar = fresh("modporterBreakState")
                        spec.method.setParameters(
                            com.github.javaparser.ast.NodeList(
                                Parameter(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.Camera"), camParam),
                                Parameter(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.state.level.LevelRenderState"), renderStateParam),
                                Parameter(StaticJavaParser.parseClassOrInterfaceType("CallbackInfo"), ciName)
                            )
                        )
                        for (r in spec.trailingReturns) r.remove()
                        for (r in spec.earlyReturns) r.setExpression(BooleanLiteralExpr(false))
                        for (c in spec.cancelCalls) {
                            (c.parentNode.orElseThrow() as ExpressionStmt).replace(ReturnStmt(BooleanLiteralExpr(true)))
                        }
                        val lambdaBody = BlockStmt()
                        lambdaBody.addStatement(
                            StaticJavaParser.parseStatement(
                                "final $BLOCK_STATE ${spec.stateParam} = $breakVar.blockState();"
                            )
                        )
                        lambdaBody.addStatement(
                            StaticJavaParser.parseStatement(
                                "final $BLOCK_POS ${spec.posParam} = $breakVar.blockPos();"
                            )
                        )
                        if (spec.levelParam != null) {
                            lambdaBody.addStatement(
                                StaticJavaParser.parseStatement(
                                    "final $BLOCK_AND_TINT_GETTER ${spec.levelParam} = this.level;"
                                )
                            )
                        }
                        for (s in body.statements.toList()) {
                            lambdaBody.addStatement(s)
                        }
                        lambdaBody.addStatement(ReturnStmt(BooleanLiteralExpr(false)))
                        val lambda = com.github.javaparser.ast.expr.LambdaExpr(
                            com.github.javaparser.ast.NodeList(Parameter(com.github.javaparser.ast.type.UnknownType(), breakVar)),
                            lambdaBody,
                            false
                        )
                        val removeIfCall = MethodCallExpr(
                            StaticJavaParser.parseExpression("$renderStateParam.blockBreakingRenderStates"),
                            "removeIf",
                            com.github.javaparser.ast.NodeList(lambda)
                        )
                        val wrapped = BlockStmt()
                        if (spec.levelParam != null) {
                            wrapped.addStatement(StaticJavaParser.parseStatement("if (this.level == null) return;"))
                        }
                        wrapped.addStatement(ExpressionStmt(removeIfCall))
                        spec.method.setBody(wrapped)
                    }
                    val removedImports = setOf(
                        BLOCK_RENDER_DISPATCHER,
                        POSE_STACK,
                        VERTEX_CONSUMER,
                        MODEL_DATA,
                        BLOCK_AND_TINT_GETTER
                    )
                    for (imp in unit.imports.toList()) {
                        if (imp.isStatic || imp.isAsterisk) continue
                        val qn = imp.nameAsString
                        if (qn !in removedImports) continue
                        val simple = qn.substringAfterLast('.')
                        val stillReferenced = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                            unit.findAll(NameExpr::class.java).any { it.nameAsString == simple }
                        if (!stillReferenced) imp.remove()
                    }
                }
            }
        }
    }

    private fun planTrunkPlacerSetDirtMixins() {
        for (unit in units) {
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mixinAnn = findAnnotation(cls, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                val isTrunkPlacer = targets.any { it.second == TRUNK_PLACER } ||
                    annotationStringList(mixinAnn, "targets").any {
                        it == TRUNK_PLACER || it == TRUNK_PLACER.replace('.', '/')
                    }
                if (!isTrunkPlacer) continue
                val hookFqns = setOf(
                    "org.spongepowered.asm.mixin.injection.Inject",
                    "org.spongepowered.asm.mixin.injection.Redirect",
                    "org.spongepowered.asm.mixin.injection.ModifyArg",
                    "org.spongepowered.asm.mixin.injection.ModifyArgs",
                    "org.spongepowered.asm.mixin.injection.ModifyVariable",
                    "org.spongepowered.asm.mixin.injection.ModifyConstant",
                    "org.spongepowered.asm.mixin.gen.Invoker",
                    "org.spongepowered.asm.mixin.Shadow",
                    "org.spongepowered.asm.mixin.Overwrite",
                    "com.llamalad7.mixinextras.injector.ModifyExpressionValue",
                    "com.llamalad7.mixinextras.injector.ModifyReturnValue",
                    "com.llamalad7.mixinextras.injector.ModifyReceiver",
                    "com.llamalad7.mixinextras.injector.WrapWithCondition",
                    "com.llamalad7.mixinextras.injector.v2.WrapWithCondition",
                    "com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation",
                    "com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod"
                )
                val hookSimpleNames = hookFqns.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
                for (method in cls.methods) {
                    for (ann in method.annotations) {
                        val annFqn = runCatching { ann.resolve().qualifiedName }.getOrNull()
                        val annSimple = ann.nameAsString.substringAfterLast('.')
                        if (annFqn != null) {
                            if (annFqn !in hookFqns) continue
                        } else if (annSimple !in hookSimpleNames) {
                            continue
                        }
                        val refs = annotationStringList(ann, "method") + annotationStringList(ann, "value")
                        val hitsSetDirt = refs.any { it == "setDirtAt" || it.startsWith("setDirtAt(") } ||
                            ((annFqn == "org.spongepowered.asm.mixin.Shadow" || (annFqn == null && annSimple == "Shadow")) &&
                                method.nameAsString == "setDirtAt")
                        if (!hitsSetDirt) continue
                        require(!isLoaderOnlyUnit(unit)) {
                            "TrunkPlacer#setDirtAt mixin must not live in a loader-only unit: ${cls.nameAsString}"
                        }
                        val methodsList = annotationStringList(ann, "method")
                        val isInject = findAnnotation(method, INJECT) === ann
                        require(
                            isInject &&
                                methodsList.size == 1 &&
                                methodsList.single() in setOf("setDirtAt", SET_DIRT_AT_1211_DESC) &&
                                method.parameters.size >= 6
                        ) {
                            "Unsupported TrunkPlacer#setDirtAt mixin handler (only single-target @Inject matching 1.21.1 signature is supported): ${cls.nameAsString}#${method.nameAsString}"
                        }
                        val p0 = method.getParameter(0)
                        val p0Desc = runCatching { p0.type.resolve().erasure().describe() }.getOrNull()
                        val isReader = p0Desc == LEVEL_SIMULATED_READER
                        val isWorldGen = p0Desc == WORLD_GEN_LEVEL
                        require(isReader || isWorldGen) {
                            "TrunkPlacer#setDirtAt @Inject parameter 0 must be LevelSimulatedReader or WorldGenLevel: ${cls.nameAsString}#${method.nameAsString}"
                        }
                        val body = method.body.orElse(null)
                        if (isReader && body != null) {
                            val p0Name = p0.nameAsString
                            val reassigned = body.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { assign ->
                                (assign.target as? NameExpr)?.nameAsString == p0Name
                            }
                            require(!reassigned) {
                                "TrunkPlacer#setDirtAt @Inject reassigns LevelSimulatedReader parameter `$p0Name` and cannot narrow to WorldGenLevel: ${cls.nameAsString}#${method.nameAsString}"
                            }
                        }
                        val methodPair = (ann as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == "method" }
                            ?: throw IllegalArgumentException("Expected method pair on @Inject: ${cls.nameAsString}#${method.nameAsString}")
                        val newMethodRef = if (methodsList.single() == "setDirtAt") "placeBelowTrunkBlock" else PLACE_BELOW_TRUNK_BLOCK_2612_DESC
                        val methodLits = when (val v = methodPair.value) {
                            is StringLiteralExpr -> listOf(v)
                            is ArrayInitializerExpr -> v.values.filterIsInstance<StringLiteralExpr>()
                            else -> emptyList()
                        }
                        require(methodLits.size == 1) { "Expected single literal in @Inject method: ${cls.nameAsString}#${method.nameAsString}" }
                        val targetLit = methodLits.single()
                        canonicalUnits[unit] = true
                        used += "TrunkPlacer#setDirtAt -> TrunkPlacer#placeBelowTrunkBlock"
                        add(unit) {
                            targetLit.setString(newMethodRef)
                            if (isReader) {
                                p0.setType(StaticJavaParser.parseClassOrInterfaceType(WORLD_GEN_LEVEL))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun planV38183ComponentSchemaMixins() {
        for (unit in units) {
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mixinAnn = findAnnotation(cls, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                val isV38183 = targets.any { it.second == V3818_3 } ||
                    annotationStringList(mixinAnn, "targets").any {
                        it == V3818_3 || it == V3818_3.replace('.', '/')
                    }
                if (!isV38183) continue
                for (method in cls.methods) {
                    val modifyArg = findAnnotation(method, MODIFY_ARG) ?: continue
                    val methodsList = annotationStringList(modifyArg, "method")
                    val matchesLambda = methodsList.any {
                        it == "lambda\$registerTypes\$0" || it.startsWith("lambda\$registerTypes\$0(")
                    }
                    if (!matchesLambda) continue
                    val atAnn = extractSingleAt(modifyArg) as? NormalAnnotationExpr ?: continue
                    val targetPair = atAnn.pairs.firstOrNull { it.nameAsString == "target" } ?: continue
                    val targetLit = targetPair.value as? StringLiteralExpr ?: continue
                    if (targetLit.asString() != DSL_OPTIONAL_FIELDS_1211) continue
                    require(!isLoaderOnlyUnit(unit)) {
                        "V3818_3 mixin must not live in a loader-only unit: ${cls.nameAsString}"
                    }
                    require(annotationString(atAnn, "value") == "INVOKE" && methodsList.size == 1) {
                        "Unsupported V3818_3 @ModifyArg shape: ${cls.nameAsString}#${method.nameAsString}"
                    }
                    require(
                        method.parameters.isNotEmpty() &&
                            isDfuPairArray(method.getParameter(0).type) &&
                            isDfuPairArray(method.type)
                    ) {
                        "V3818_3 @ModifyArg on DSL#optionalFields must take and return Pair<String, TypeTemplate>[]: ${cls.nameAsString}#${method.nameAsString}"
                    }
                    val body = method.body.orElse(null)
                        ?: throw IllegalArgumentException("V3818_3 @ModifyArg has no body: ${cls.nameAsString}#${method.nameAsString}")
                    val directReturns = body.findAll(ReturnStmt::class.java).filter { ret ->
                        ret.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) === method &&
                            ret.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty &&
                            ret.findAncestor(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)
                                .map { !it.anonymousClassBody.isPresent }.orElse(true)
                    }
                    require(directReturns.isNotEmpty() && directReturns.all { it.expression.isPresent }) {
                        "V3818_3 @ModifyArg must return Pair<String, TypeTemplate>[]: ${cls.nameAsString}#${method.nameAsString}"
                    }
                    canonicalUnits[unit] = true
                    used += "V3818_3#lambda\$registerTypes\$0 DSL#optionalFields(Pair[]) -> DSL#optionalFieldsLazy(Map)"
                    add(unit) {
                        targetLit.setString(DSL_OPTIONAL_FIELDS_LAZY_2612)
                        val p0 = method.getParameter(0)
                        val origParam = p0.nameAsString
                        val usedNames = method.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() +
                            method.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
                            method.parameters.map { it.nameAsString }
                        fun fresh(base: String): String {
                            var candidate = base
                            var i = 0
                            while (candidate in usedNames) candidate = "$base${++i}"
                            return candidate
                        }
                        val mapParam = fresh("modporterComponentsMap")
                        val idxVar = fresh("modporterIdx")
                        val entryVar = fresh("modporterEntry")
                        val resVar = fresh("modporterResult")
                        val nextVar = fresh("modporterNext")
                        val pairVar = fresh("modporterPair")
                        val tplVar = fresh("modporterTpl")
                        method.setType(StaticJavaParser.parseType(V3818_3_MAP_TYPE))
                        p0.setType(StaticJavaParser.parseType(V3818_3_MAP_TYPE))
                        p0.setName(mapParam)
                        for (ret in directReturns) {
                            val exprText = ret.expression.orElseThrow().toString()
                            val block = StaticJavaParser.parseBlock(
                                """
                                {
                                    $V3818_3_PAIR_TYPE[] $resVar = ($exprText);
                                    java.util.LinkedHashMap<java.lang.String, java.util.function.Supplier<com.mojang.datafixers.types.templates.TypeTemplate>> $nextVar = new java.util.LinkedHashMap<>();
                                    for ($V3818_3_PAIR_TYPE $pairVar : $resVar) {
                                        if ($pairVar != null) {
                                            final com.mojang.datafixers.types.templates.TypeTemplate $tplVar = $pairVar.getSecond();
                                            $nextVar.put($pairVar.getFirst(), () -> $tplVar);
                                        }
                                    }
                                    return $nextVar;
                                }
                                """.trimIndent()
                            )
                            ret.replace(block)
                        }
                        val prelude = listOf(
                            StaticJavaParser.parseStatement(
                                "@java.lang.SuppressWarnings(\"unchecked\") $V3818_3_PAIR_TYPE[] $origParam = new com.mojang.datafixers.util.Pair[$mapParam.size()];"
                            ),
                            StaticJavaParser.parseStatement("int $idxVar = 0;"),
                            StaticJavaParser.parseStatement(
                                "for (java.util.Map.Entry<java.lang.String, java.util.function.Supplier<com.mojang.datafixers.types.templates.TypeTemplate>> $entryVar : $mapParam.entrySet()) { $origParam[$idxVar++] = com.mojang.datafixers.util.Pair.of($entryVar.getKey(), $entryVar.getValue().get()); }"
                            )
                        )
                        prelude.asReversed().forEach { body.addStatement(0, it) }
                    }
                }
            }
        }
    }

    private fun isDfuPairArray(type: com.github.javaparser.ast.type.Type): Boolean {
        val arr = type as? com.github.javaparser.ast.type.ArrayType ?: return false
        if (arr.arrayLevel != 1) return false
        val comp = arr.componentType
        val compDesc = runCatching { comp.resolve().erasure().describe() }.getOrNull() ?: return false
        if (compDesc != "com.mojang.datafixers.util.Pair") return false
        val cit = comp as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: return true
        val args = cit.typeArguments.orElse(null) ?: return true
        if (args.size != 2) return false
        val arg0Desc = runCatching { args[0].resolve().erasure().describe() }.getOrNull() ?: return false
        val arg1Desc = runCatching { args[1].resolve().erasure().describe() }.getOrNull() ?: return false
        return arg0Desc == "java.lang.String" && arg1Desc == "com.mojang.datafixers.types.templates.TypeTemplate"
    }

    private fun planDescriptionIdAccessors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.size != 1) continue
                val (targetExpr, targetFqn) = targets.single()
                if (targetFqn !in setOf(BLOCK, BLOCK_BEHAVIOUR, ITEM)) continue

                val descAccessors = mutableListOf<MethodDeclaration>()
                var hasOtherMixinMember = false
                for (method in type.methods) {
                    val acc = findAnnotation(method, ACCESSOR)
                    val inv = findAnnotation(method, INVOKER)
                    if (acc != null) {
                        val fieldName = accessorFieldName(acc, method)
                        if (fieldName == "descriptionId") descAccessors += method
                        else hasOtherMixinMember = true
                    } else if (inv != null) {
                        hasOtherMixinMember = true
                    }
                }
                if (descAccessors.isEmpty()) continue

                if (targetFqn == BLOCK) {
                    require(!hasOtherMixinMember) {
                        "@Mixin(Block.class) ${type.nameAsString} mixes @Accessor(\"descriptionId\") with other Block members; " +
                            "cannot retarget the entire mixin to BlockBehaviour safely"
                    }
                    add(unit) {
                        targetExpr.setType(StaticJavaParser.parseType(BLOCK_BEHAVIOUR))
                    }
                    used += "Retargeted `@Mixin(Block.class)` `@Accessor(\"descriptionId\")` to `BlockBehaviour` (26.1.2 `BlockBehaviour.java:100`, sha256 `$BLOCK_BEHAVIOUR_SHA256`)."
                }

                for (method in descAccessors) {
                    val isSetter = method.type.isVoidType && method.parameters.size == 1
                    if (isSetter && findAnnotation(method, MUTABLE) == null) {
                        add(unit) {
                            method.addAnnotation(StaticJavaParser.parseAnnotation("@$MUTABLE"))
                        }
                        canonicalUnits[unit] = true
                        used += "Added `@Mutable` to final `descriptionId` setter `@Accessor` (26.1.2 `BlockBehaviour.java:100` / `Item.java:118`, sha256 `$ITEM_SHA256`)."
                    }
                }
            }
        }
    }

    private fun planPropagatesSkylightDownInvokers() {
        val invokers = linkedMapOf<String, Pair<CompilationUnit, MethodDeclaration>>()
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.isEmpty() || targets.none { isSubtypeOrEqual(it.second, BLOCK_BEHAVIOUR) }) continue

                for (method in type.methods) {
                    val inv = findAnnotation(method, INVOKER) ?: continue
                    val targetName = invokerTargetName(inv, method)
                    if (targetName != "propagatesSkylightDown") continue
                    if (method.parameters.size != 3) continue
                    val paramTypes = method.parameters.map { runCatching { it.type.resolve().erasure().describe() }.getOrNull() }
                    if (paramTypes != listOf(BLOCK_STATE, BLOCK_GETTER, BLOCK_POS)) continue
                    require(method.type.isPrimitiveType && method.typeAsString == "boolean") {
                        "@Invoker(\"propagatesSkylightDown\") has unexpected return type: ${method.declarationAsString}"
                    }
                    val resolved = runCatching { method.resolve() }.getOrElse {
                        throw IllegalArgumentException("Cannot resolve @Invoker(\"propagatesSkylightDown\"): ${method.declarationAsString}", it)
                    }
                    invokers[resolved.qualifiedSignature] = unit to method
                }
            }
        }
        if (invokers.isEmpty()) return

        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.arguments.size != 3) continue
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (resolved.qualifiedSignature in invokers) {
                    add(unit) {
                        call.getArgument(2).remove()
                        call.getArgument(1).remove()
                    }
                    used += "Trimmed removed `(BlockGetter, BlockPos)` arguments at `@Invoker(\"propagatesSkylightDown\")` call sites (26.1.2 `BlockBehaviour.java:378`, sha256 `$BLOCK_BEHAVIOUR_SHA256`)."
                }
            }
            for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                val resolved = runCatching { ref.resolve() }.getOrNull() ?: continue
                if (resolved.qualifiedSignature in invokers) {
                    throw IllegalArgumentException("Method reference to 3-arg @Invoker(\"propagatesSkylightDown\") has no 26.1.2 1-arg signature: $ref")
                }
            }
        }

        for ((_, pair) in invokers) {
            val (unit, method) = pair
            add(unit) {
                method.getParameter(2).remove()
                method.getParameter(1).remove()
            }
            used += "Narrowed `@Invoker(\"propagatesSkylightDown\")` from `(BlockState, BlockGetter, BlockPos)` to `(BlockState)` (26.1.2 `BlockBehaviour.java:378`, sha256 `$BLOCK_BEHAVIOUR_SHA256`)."
        }
    }

    private fun planRegistryDataLoaderInjectors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.size != 1) continue
                val (targetExpr, targetFqn) = targets.single()
                if (targetFqn != REGISTRY_DATA_LOADER) continue

                val matchingInjects = mutableListOf<Pair<MethodDeclaration, AnnotationExpr>>()
                val otherMixinMembers = mutableListOf<String>()

                for (field in type.fields) {
                    val mixinFieldAnns = field.annotations.filter { isMixinMemberAnnotation(it) }
                    if (mixinFieldAnns.isNotEmpty()) {
                        otherMixinMembers += "field ${field.variables.joinToString { it.nameAsString }}"
                    }
                }
                for (method in type.methods) {
                    val injectAnn = findAnnotation(method, INJECT)
                    val otherAnns = method.annotations.filter { it !== injectAnn && isMixinMemberAnnotation(it) }
                    if (otherAnns.isNotEmpty()) {
                        otherMixinMembers += "method ${method.nameAsString}"
                        continue
                    }
                    if (injectAnn == null) continue
                    val methods = annotationStringList(injectAnn, "method")
                    if (methods.any { it == "loadContentsFromManager" || it.startsWith("loadContentsFromManager(") }) {
                        require(methods.size == 1) {
                            "@Inject on RegistryDataLoader mixes loadContentsFromManager with other targets: $injectAnn"
                        }
                        val atValue = extractSingleAt(injectAnn)
                        require(atValue != null && annotationString(atValue, "value") == "RETURN" &&
                            annotationPair(atValue, "target") == null) {
                            "@Inject on RegistryDataLoader#loadContentsFromManager is only proven for @At(\"RETURN\"): $injectAnn"
                        }
                        require(annotationBoolean(injectAnn, "cancellable") != true) {
                            "Cancellable @Inject on RegistryDataLoader#loadContentsFromManager has no 26.1.2 counterpart: $injectAnn"
                        }
                        require(method.isStatic && method.type.isVoidType && method.parameters.size == 6) {
                            "@Inject on RegistryDataLoader#loadContentsFromManager must be a 6-arg static void method: ${method.declarationAsString}"
                        }
                        val paramTypes = method.parameters.map { runCatching { it.type.resolve().erasure().describe() }.getOrNull() }
                        require(paramTypes == listOf(RESOURCE_MANAGER, REGISTRY_INFO_LOOKUP, WRITABLE_REGISTRY, DECODER, JAVA_MAP, CALLBACK_INFO)) {
                            "@Inject on RegistryDataLoader#loadContentsFromManager has unexpected parameters $paramTypes: ${method.declarationAsString}"
                        }
                        matchingInjects += method to injectAnn
                    } else {
                        otherMixinMembers += "method ${method.nameAsString} ($injectAnn)"
                    }
                }

                if (matchingInjects.isEmpty()) continue
                require(otherMixinMembers.isEmpty()) {
                    "@Mixin(RegistryDataLoader.class) ${type.nameAsString} mixes loadContentsFromManager with other RegistryDataLoader members (${otherMixinMembers.joinToString()}); cannot retarget safely"
                }

                val taskAccessorFqn = mixins.register(
                    project,
                    Neo2612GeneratedMixins.Mixin(
                        name = "LegacyRegistryLoadTaskAccessor",
                        source = REGISTRY_LOAD_TASK_ACCESSOR_SOURCE,
                        target = REGISTRY_LOAD_TASK,
                        targetSource = "net/minecraft/resources/RegistryLoadTask.java",
                        targetSourceSha256 = REGISTRY_LOAD_TASK_SHA256,
                        family = "registry-data-loader"
                    )
                )
                val rmAccessorFqn = mixins.register(
                    project,
                    Neo2612GeneratedMixins.Mixin(
                        name = "LegacyResourceManagerRegistryLoadTaskAccessor",
                        source = RESOURCE_MANAGER_REGISTRY_LOAD_TASK_ACCESSOR_SOURCE,
                        target = RESOURCE_MANAGER_REGISTRY_LOAD_TASK,
                        targetSource = "net/minecraft/resources/ResourceManagerRegistryLoadTask.java",
                        targetSourceSha256 = RESOURCE_MANAGER_REGISTRY_LOAD_TASK_SHA256,
                        family = "registry-data-loader"
                    )
                )

                val invocations = matchingInjects.joinToString("\n") { (method, _) ->
                    """
                    ${method.nameAsString}(
                        (($rmAccessorFqn) (Object) this).modporter${'$'}resourceManager(),
                        modporterLookup,
                        modporterTask.modporter${'$'}registry(),
                        modporterTask.modporter${'$'}data().elementCodec(),
                        modporterTask.modporter${'$'}loadingErrors(),
                        new $CALLBACK_INFO("loadContentsFromManager", false)
                    );
                    """.trimIndent()
                }
                val hookSource = """
                    @SuppressWarnings({"unchecked", "rawtypes"})
                    @$INJECT(
                        method = "load(Lnet/minecraft/resources/RegistryOps${'$'}RegistryInfoLookup;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;",
                        at = @org.spongepowered.asm.mixin.injection.At("RETURN"),
                        cancellable = true
                    )
                    private void modporter${'$'}onLoadContentsFromManager(
                        $REGISTRY_INFO_LOOKUP modporterLookup,
                        java.util.concurrent.Executor modporterExecutor,
                        org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.util.concurrent.CompletableFuture<?>> modporterCir
                    ) {
                        java.util.concurrent.CompletableFuture<?> modporterFuture = modporterCir.getReturnValue();
                        if (modporterFuture == null) return;
                        modporterCir.setReturnValue(modporterFuture.thenRun(() -> {
                            $taskAccessorFqn modporterTask = ($taskAccessorFqn) (Object) this;
                            $invocations
                        }));
                    }
                """.trimIndent()

                add(unit) {
                    targetExpr.setType(StaticJavaParser.parseType(RESOURCE_MANAGER_REGISTRY_LOAD_TASK))
                    for ((method, injectAnn) in matchingInjects) {
                        injectAnn.remove()
                        if (findAnnotation(method, UNIQUE) == null) {
                            method.addAnnotation(StaticJavaParser.parseAnnotation("@$UNIQUE"))
                        }
                    }
                    type.addMember(StaticJavaParser.parseBodyDeclaration(hookSource))
                }
                canonicalUnits[unit] = true
                used += "Retargeted `@Mixin(RegistryDataLoader.class)` `@Inject(method = \"loadContentsFromManager\", at = @At(\"RETURN\"))` to `ResourceManagerRegistryLoadTask#load` via zero-reflection generated `@Accessor` mixins (26.1.2 `ResourceManagerRegistryLoadTask.java`, sha256 `$RESOURCE_MANAGER_REGISTRY_LOAD_TASK_SHA256`)."
            }
        }
    }

    private fun planGameRendererProfilerInjectors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.none { it.second == GAME_RENDERER }) continue

                for (method in type.methods) {
                    val injectAnn = findAnnotation(method, INJECT) ?: continue
                    val methods = annotationStringList(injectAnn, "method")
                    if (methods.size != 1 || methods.single() !in setOf("render", "render(Lnet/minecraft/client/DeltaTracker;Z)V")) continue
                    val atAnn = extractSingleAt(injectAnn) as? NormalAnnotationExpr ?: continue
                    if (annotationString(atAnn, "value") != "INVOKE") continue
                    if (annotationString(atAnn, "target") != PROFILER_POP_PUSH) continue
                    val existingOrdinal = annotationInt(atAnn, "ordinal")
                    require(existingOrdinal == null || existingOrdinal == 0) {
                        "Unexpected ordinal=$existingOrdinal on GameRenderer#render ProfilerFiller#popPush injection: $injectAnn"
                    }
                    add(unit) {
                        val targetPair = annotationPair(atAnn, "target")!!
                        targetPair.setValue(StringLiteralExpr(PROFILER_PUSH))
                        val ordinalPair = annotationPair(atAnn, "ordinal")
                        if (ordinalPair != null) {
                            ordinalPair.setValue(IntegerLiteralExpr("2"))
                        } else {
                            atAnn.addPair("ordinal", IntegerLiteralExpr("2"))
                        }
                    }
                    canonicalUnits[unit] = true
                    used += "Updated `GameRenderer#render` `ProfilerFiller#popPush` injection point to `ProfilerFiller#push` (`ordinal = 2`, 26.1.2 `GameRenderer.java:474`, sha256 `$GAME_RENDERER_SHA256`)."
                }
            }
        }
    }

    private fun planStructureTemplateLocalSlots() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.none { it.second == STRUCTURE_TEMPLATE }) continue

                for (method in type.methods) {
                    val modifyVar = findAnnotation(method, MODIFY_VARIABLE) as? NormalAnnotationExpr ?: continue
                    val methods = annotationStringList(modifyVar, "method")
                    if (methods.size != 1 || !methods.single().startsWith("placeInWorld")) continue
                    val atAnn = extractSingleAt(modifyVar) as? NormalAnnotationExpr ?: continue
                    if (annotationString(atAnn, "value") != "FIELD") continue
                    if (annotationString(atAnn, "target") != STRUCTURE_BLOCK_INFO_NBT) continue
                    if (annotationInt(atAnn, "ordinal") != 0) continue
                    if (annotationInt(modifyVar, "index") != 22) continue
                    val firstParam = method.parameters.firstOrNull() ?: continue
                    val firstParamType = runCatching { firstParam.type.resolve().erasure().describe() }.getOrNull()
                    val returnType = runCatching { method.type.resolve().erasure().describe() }.getOrNull()
                    if (firstParamType != BLOCK_STATE || returnType != BLOCK_STATE) continue

                    add(unit) {
                        annotationPair(modifyVar, "index")!!.setValue(IntegerLiteralExpr("24"))
                    }
                    used += "Updated `StructureTemplate#placeInWorld` `BlockState` local variable slot from `index = 22` to `index = 24` at `StructureBlockInfo.nbt` ordinal 0 (26.1.2 `StructureTemplate.java:253-287`, sha256 `$STRUCTURE_TEMPLATE_SHA256`)."
                }
            }
        }
    }

    private fun planItemComponentsAccessors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.size != 1 || targets.single().second != ITEM) continue
                if (type.fields.any { f -> f.annotations.any { isMixinMemberAnnotation(it) } }) continue

                val getters = mutableListOf<MethodDeclaration>()
                val setters = mutableListOf<MethodDeclaration>()
                var hasOtherMixinMember = false
                for (method in type.methods) {
                    val acc = findAnnotation(method, ACCESSOR)
                    val inv = findAnnotation(method, INVOKER)
                    if (acc != null && accessorFieldName(acc, method) == "components") {
                        val isGetter = !method.isStatic && method.parameters.isEmpty() && resolvedFqn(method.type) == DATA_COMPONENT_MAP
                        val isSetter = !method.isStatic && method.type.isVoidType && method.parameters.size == 1 &&
                            resolvedFqn(method.getParameter(0).type) == DATA_COMPONENT_MAP
                        if (isGetter) getters += method
                        else if (isSetter) setters += method
                        else hasOtherMixinMember = true
                    } else if (acc != null || inv != null) {
                        hasOtherMixinMember = true
                    }
                }
                if (getters.isEmpty() && setters.isEmpty()) continue
                require(!hasOtherMixinMember && type.methods.size == getters.size + setters.size) {
                    "@Mixin(Item.class) ${type.nameAsString} mixes @Accessor(\"components\") with unsupported members; cannot detach safely"
                }

                val ifaceFqn = detachedMixins.register(unit, type)
                val getterMethods = getters.joinToString("\n\n") { m ->
                    """
                    @Override
                    public $DATA_COMPONENT_MAP ${m.nameAsString}() {
                        return (($ITEM) (Object) this).components();
                    }
                    """.trimIndent().prependIndent("    ")
                }
                val setterMethods = setters.joinToString("\n\n") { m ->
                    val p = m.getParameter(0).nameAsString
                    """
                    @Override
                    public void ${m.nameAsString}($DATA_COMPONENT_MAP $p) {
                        (($ITEM) (Object) this).builtInRegistryHolder().bindComponents($p);
                    }
                    """.trimIndent().prependIndent("    ")
                }
                val mixinSource = buildString {
                    appendLine("// SPDX-License-Identifier: Apache-2.0")
                    appendLine("package @PACKAGE@;")
                    appendLine()
                    appendLine("import org.spongepowered.asm.mixin.Mixin;")
                    appendLine()
                    appendLine("@Mixin($ITEM.class)")
                    appendLine("public abstract class LegacyItemComponentsAccessMixin implements $ifaceFqn {")
                    if (getterMethods.isNotEmpty()) appendLine(getterMethods)
                    if (getterMethods.isNotEmpty() && setterMethods.isNotEmpty()) appendLine()
                    if (setterMethods.isNotEmpty()) appendLine(setterMethods)
                    appendLine("}")
                }
                mixins.register(
                    project,
                    Neo2612GeneratedMixins.Mixin(
                        name = "LegacyItemComponentsAccessMixin",
                        source = mixinSource,
                        target = ITEM,
                        targetSource = "net/minecraft/world/item/Item.java",
                        targetSourceSha256 = ITEM_SHA256,
                        family = "item-components-accessor",
                        loaderOnly = isLoaderOnlyUnit(unit)
                    )
                )
                detachInterfaceMixin(unit, type, mixinAnn)
                used += "Replaced `@Mixin(Item.class)` `@Accessor(\"components\")` on `$ifaceFqn` with `LegacyItemComponentsAccessMixin` delegating to `Item#components()` and `Holder.Reference#bindComponents` (26.1.2 `Item.java:157`, sha256 `$ITEM_SHA256`)."
            }
        }
    }

    private fun planExplosionDamageSourceAccessors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.size != 1) continue
                val (targetExpr, targetFqn) = targets.single()
                if (targetFqn != EXPLOSION) continue
                if (type.fields.any { f -> f.annotations.any { isMixinMemberAnnotation(it) } }) continue

                val accessors = mutableListOf<MethodDeclaration>()
                var hasOtherMixinMember = false
                for (method in type.methods) {
                    val acc = findAnnotation(method, ACCESSOR)
                    val inv = findAnnotation(method, INVOKER)
                    if (acc != null && accessorFieldName(acc, method) == "damageSource") {
                        require(!method.isStatic && method.parameters.isEmpty() && resolvedFqn(method.type) == DAMAGE_SOURCE) {
                            "@Mixin(Explosion.class) @Accessor(\"damageSource\") has unexpected signature: ${method.declarationAsString}"
                        }
                        accessors += method
                    } else if (acc != null || inv != null) {
                        hasOtherMixinMember = true
                    }
                }
                if (accessors.isEmpty()) continue
                require(!hasOtherMixinMember) {
                    "@Mixin(Explosion.class) ${type.nameAsString} mixes @Accessor(\"damageSource\") with other members; cannot retarget to ServerExplosion"
                }

                add(unit) {
                    targetExpr.setType(StaticJavaParser.parseType(SERVER_EXPLOSION))
                }
                canonicalUnits[unit] = true
                used += "Retargeted `@Mixin(Explosion.class)` `@Accessor(\"damageSource\")` to `ServerExplosion.class` (26.1.2 `ServerExplosion.java:49`, sha256 `$SERVER_EXPLOSION_SHA256`)."
            }
        }
    }

    private fun planRecipeManagerAccessors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.size != 1 || targets.single().second != RECIPE_MANAGER) continue
                if (type.fields.any { f -> f.annotations.any { isMixinMemberAnnotation(it) } }) continue

                var byTypeGet: MethodDeclaration? = null
                var byTypeSet: MethodDeclaration? = null
                var byNameGet: MethodDeclaration? = null
                var byNameSet: MethodDeclaration? = null
                var hasOther = false
                for (method in type.methods) {
                    val acc = findAnnotation(method, ACCESSOR)
                    val inv = findAnnotation(method, INVOKER)
                    val field = acc?.let { accessorFieldName(it, method) }
                    when {
                        field == "byType" && !method.isStatic && method.parameters.isEmpty() &&
                            resolvedFqn(method.type) == GUAVA_MULTIMAP -> byTypeGet = method
                        field == "byType" && !method.isStatic && method.type.isVoidType && method.parameters.size == 1 &&
                            resolvedFqn(method.getParameter(0).type) == GUAVA_MULTIMAP -> byTypeSet = method
                        field == "byName" && !method.isStatic && method.parameters.isEmpty() &&
                            resolvedFqn(method.type) == JAVA_MAP -> byNameGet = method
                        field == "byName" && !method.isStatic && method.type.isVoidType && method.parameters.size == 1 &&
                            resolvedFqn(method.getParameter(0).type) == JAVA_MAP -> byNameSet = method
                        acc != null || inv != null -> hasOther = true
                    }
                }
                val matchedCount = listOfNotNull(byTypeGet, byTypeSet, byNameGet, byNameSet).size
                if (matchedCount == 0) continue
                require(!hasOther && matchedCount == type.methods.size) {
                    "@Mixin(RecipeManager.class) ${type.nameAsString} mixes unsupported members with byType/byName accessors"
                }

                val ifaceFqn = detachedMixins.register(unit, type)
                val helperFqn = writeHelper("recipes", "LegacyRecipeManagerAccess", "LegacyRecipeManagerAccess.java.template")
                val mapMixinSource = """
                    // SPDX-License-Identifier: Apache-2.0
                    package @PACKAGE@;

                    import $GUAVA_MULTIMAP;
                    import java.util.Map;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.world.item.crafting.Recipe;
                    import net.minecraft.world.item.crafting.RecipeHolder;
                    import net.minecraft.world.item.crafting.RecipeMap;
                    import net.minecraft.world.item.crafting.RecipeType;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Mutable;
                    import org.spongepowered.asm.mixin.Shadow;

                    @Mixin($RECIPE_MAP.class)
                    public abstract class LegacyRecipeMapAccessMixin implements $helperFqn.RecipeMapBridge {
                        @Shadow
                        private Multimap<RecipeType<?>, RecipeHolder<?>> byType;

                        @Shadow
                        @Mutable
                        private Map<ResourceKey<Recipe<?>>, RecipeHolder<?>> byKey;

                        @Override
                        public Multimap<RecipeType<?>, RecipeHolder<?>> modporter${'$'}getByType() {
                            return this.byType;
                        }

                        @Override
                        public void modporter${'$'}setByType(Multimap<RecipeType<?>, RecipeHolder<?>> byType) {
                            this.byType = byType;
                        }

                        @Override
                        public Map<ResourceKey<Recipe<?>>, RecipeHolder<?>> modporter${'$'}getByKey() {
                            return this.byKey;
                        }

                        @Override
                        public void modporter${'$'}setByKey(Map<ResourceKey<Recipe<?>>, RecipeHolder<?>> byKey) {
                            this.byKey = byKey;
                        }
                    }
                """.trimIndent() + "\n"
                val managerMethods = buildString {
                    byTypeGet?.let {
                        appendLine(
                            """
                            @Override
                            public Multimap<RecipeType<?>, RecipeHolder<?>> ${it.nameAsString}() {
                                return $helperFqn.getByType(($RECIPE_MANAGER) (Object) this);
                            }
                            """.trimIndent().prependIndent("    ")
                        )
                    }
                    byTypeSet?.let {
                        val p = it.getParameter(0).nameAsString
                        appendLine(
                            """
                            @Override
                            public void ${it.nameAsString}(Multimap<RecipeType<?>, RecipeHolder<?>> $p) {
                                $helperFqn.setByType(($RECIPE_MANAGER) (Object) this, $p);
                            }
                            """.trimIndent().prependIndent("    ")
                        )
                    }
                    byNameGet?.let {
                        appendLine(
                            """
                            @Override
                            public Map<Identifier, RecipeHolder<?>> ${it.nameAsString}() {
                                return $helperFqn.getByName(($RECIPE_MANAGER) (Object) this);
                            }
                            """.trimIndent().prependIndent("    ")
                        )
                    }
                    byNameSet?.let {
                        val p = it.getParameter(0).nameAsString
                        appendLine(
                            """
                            @Override
                            public void ${it.nameAsString}(Map<Identifier, RecipeHolder<?>> $p) {
                                $helperFqn.setByName(($RECIPE_MANAGER) (Object) this, $p);
                            }
                            """.trimIndent().prependIndent("    ")
                        )
                    }
                }.trimEnd()
                val managerMixinSource = """
                    // SPDX-License-Identifier: Apache-2.0
                    package @PACKAGE@;

                    import $GUAVA_MULTIMAP;
                    import java.util.Map;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.world.item.crafting.RecipeHolder;
                    import net.minecraft.world.item.crafting.RecipeManager;
                    import net.minecraft.world.item.crafting.RecipeMap;
                    import net.minecraft.world.item.crafting.RecipeType;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;

                    @Mixin($RECIPE_MANAGER.class)
                    public abstract class LegacyRecipeManagerAccessMixin implements $helperFqn.RecipeManagerBridge, $ifaceFqn {
                        @Shadow
                        private RecipeMap recipes;

                        @Override
                        public RecipeMap modporter${'$'}getRecipes() {
                            return this.recipes;
                        }

                        @Override
                        public void modporter${'$'}setRecipes(RecipeMap recipes) {
                            this.recipes = recipes;
                        }

                    $managerMethods
                    }
                """.trimIndent() + "\n"
                mixins.register(
                    project,
                    Neo2612GeneratedMixins.Mixin(
                        name = "LegacyRecipeMapAccessMixin",
                        source = mapMixinSource,
                        target = RECIPE_MAP,
                        targetSource = "net/minecraft/world/item/crafting/RecipeMap.java",
                        targetSourceSha256 = RECIPE_MAP_SHA256,
                        family = "recipe-manager-accessor"
                    )
                )
                mixins.register(
                    project,
                    Neo2612GeneratedMixins.Mixin(
                        name = "LegacyRecipeManagerAccessMixin",
                        source = managerMixinSource,
                        target = RECIPE_MANAGER,
                        targetSource = "net/minecraft/world/item/crafting/RecipeManager.java",
                        targetSourceSha256 = RECIPE_MANAGER_SHA256,
                        family = "recipe-manager-accessor",
                        loaderOnly = isLoaderOnlyUnit(unit)
                    )
                )
                detachInterfaceMixin(unit, type, mixinAnn)
                used += "Replaced `@Mixin(RecipeManager.class)` `byType`/`byName` accessors on `$ifaceFqn` with zero-reflection `RecipeMap` bridges (`LegacyRecipeManagerAccess`, 26.1.2 `RecipeManager.java:59`, sha256 `$RECIPE_MANAGER_SHA256`)."
            }
        }
    }

    private fun planSmithingTransformAccessors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.size != 1 || targets.single().second != SMITHING_TRANSFORM_RECIPE) continue
                if (type.fields.any { f -> f.annotations.any { isMixinMemberAnnotation(it) } }) continue

                val matched = mutableListOf<Pair<MethodDeclaration, String>>()
                var hasOther = false
                for (method in type.methods) {
                    val acc = findAnnotation(method, ACCESSOR)
                    val inv = findAnnotation(method, INVOKER)
                    val field = acc?.let { accessorFieldName(it, method) }
                    if (field in setOf("template", "base", "addition") &&
                        !method.isStatic && method.parameters.isEmpty() && resolvedFqn(method.type) == INGREDIENT
                    ) {
                        matched += method to field!!
                    } else if (acc != null || inv != null) {
                        hasOther = true
                    }
                }
                if (matched.none { it.second in setOf("template", "addition") }) continue
                require(!hasOther && matched.size == type.methods.size) {
                    "@Mixin(SmithingTransformRecipe.class) ${type.nameAsString} mixes unsupported members with template/base/addition accessors"
                }

                val ifaceFqn = detachedMixins.register(unit, type)
                emptyIngredientUsed = true
                val legacyEmptyFqn = "com.modporter.generated.$modId.v2612.recipes.LegacyEmptyIngredient"
                val methodsSource = matched.joinToString("\n\n") { (method, field) ->
                    val expr = when (field) {
                        "template" -> "(($SMITHING_TRANSFORM_RECIPE) (Object) this).templateIngredient().orElseGet($legacyEmptyFqn::empty)"
                        "addition" -> "(($SMITHING_TRANSFORM_RECIPE) (Object) this).additionIngredient().orElseGet($legacyEmptyFqn::empty)"
                        else -> "(($SMITHING_TRANSFORM_RECIPE) (Object) this).baseIngredient()"
                    }
                    """
                    @Override
                    public $INGREDIENT ${method.nameAsString}() {
                        return $expr;
                    }
                    """.trimIndent().prependIndent("    ")
                }
                val mixinSource = """
                    // SPDX-License-Identifier: Apache-2.0
                    package @PACKAGE@;

                    import org.spongepowered.asm.mixin.Mixin;

                    @Mixin($SMITHING_TRANSFORM_RECIPE.class)
                    public abstract class LegacySmithingTransformAccessMixin implements $ifaceFqn {
                    $methodsSource
                    }
                """.trimIndent() + "\n"
                mixins.register(
                    project,
                    Neo2612GeneratedMixins.Mixin(
                        name = "LegacySmithingTransformAccessMixin",
                        source = mixinSource,
                        target = SMITHING_TRANSFORM_RECIPE,
                        targetSource = "net/minecraft/world/item/crafting/SmithingTransformRecipe.java",
                        targetSourceSha256 = SMITHING_TRANSFORM_SHA256,
                        family = "smithing-transform-accessor",
                        loaderOnly = isLoaderOnlyUnit(unit)
                    )
                )
                detachInterfaceMixin(unit, type, mixinAnn)
                used += "Replaced `@Mixin(SmithingTransformRecipe.class)` `Optional<Ingredient>` field accessors on `$ifaceFqn` with `LegacySmithingTransformAccessMixin` delegating to public `*Ingredient()` methods (26.1.2 `SmithingTransformRecipe.java:61-72`, sha256 `$SMITHING_TRANSFORM_SHA256`)."
            }
        }
    }

    private fun planSmithingTrimInvokers() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.size != 1 || targets.single().second != SMITHING_TRIM_RECIPE) continue
                if (type.fields.any { f -> f.annotations.any { isMixinMemberAnnotation(it) } }) continue

                val invokers = mutableListOf<MethodDeclaration>()
                val accessors = mutableListOf<Pair<MethodDeclaration, String>>()
                var hasOther = false
                for (method in type.methods) {
                    val inv = findAnnotation(method, INVOKER)
                    val acc = findAnnotation(method, ACCESSOR)
                    when {
                        inv != null && invokerTargetName(inv, method) == "<init>" -> {
                            val paramTypes = method.parameters.map { resolvedFqn(it.type) }
                            if (method.isStatic && paramTypes == listOf(INGREDIENT, INGREDIENT, INGREDIENT) &&
                                resolvedFqn(method.type) == SMITHING_TRIM_RECIPE
                            ) {
                                invokers += method
                            } else {
                                hasOther = true
                            }
                        }
                        acc != null -> {
                            val field = accessorFieldName(acc, method)
                            if (field in setOf("template", "base", "addition") &&
                                !method.isStatic && method.parameters.isEmpty() && resolvedFqn(method.type) == INGREDIENT
                            ) {
                                accessors += method to field!!
                            } else {
                                hasOther = true
                            }
                        }
                        inv != null -> hasOther = true
                    }
                }
                if (invokers.isEmpty()) continue
                require(!hasOther && invokers.size + accessors.size == type.methods.size) {
                    "@Mixin(SmithingTrimRecipe.class) ${type.nameAsString} mixes unsupported members with legacy 3-arg <init> invoker"
                }

                val ifaceFqn = detachedMixins.register(unit, type)
                val trimHelperFqn = writeHelper("recipes", "LegacySmithingTrimAccess", "LegacySmithingTrimAccess.java.template")
                if (accessors.isNotEmpty()) {
                    val methodsSource = accessors.joinToString("\n\n") { (method, field) ->
                        val expr = when (field) {
                            "template" -> "(($SMITHING_TRIM_RECIPE) (Object) this).templateIngredient().orElseThrow()"
                            "addition" -> "(($SMITHING_TRIM_RECIPE) (Object) this).additionIngredient().orElseThrow()"
                            else -> "(($SMITHING_TRIM_RECIPE) (Object) this).baseIngredient()"
                        }
                        """
                        @Override
                        public $INGREDIENT ${method.nameAsString}() {
                            return $expr;
                        }
                        """.trimIndent().prependIndent("    ")
                    }
                    val mixinSource = """
                        // SPDX-License-Identifier: Apache-2.0
                        package @PACKAGE@;

                        import org.spongepowered.asm.mixin.Mixin;

                        @Mixin($SMITHING_TRIM_RECIPE.class)
                        public abstract class LegacySmithingTrimAccessMixin implements $ifaceFqn {
                        $methodsSource
                        }
                    """.trimIndent() + "\n"
                    mixins.register(
                        project,
                        Neo2612GeneratedMixins.Mixin(
                            name = "LegacySmithingTrimAccessMixin",
                            source = mixinSource,
                            target = SMITHING_TRIM_RECIPE,
                            targetSource = "net/minecraft/world/item/crafting/SmithingTrimRecipe.java",
                            targetSourceSha256 = SMITHING_TRIM_SHA256,
                            family = "smithing-trim-accessor",
                            loaderOnly = isLoaderOnlyUnit(unit)
                        )
                    )
                }
                detachInterfaceMixin(unit, type, mixinAnn)
                add(unit) {
                    for (method in invokers) {
                        val p0 = method.getParameter(0).nameAsString
                        val p1 = method.getParameter(1).nameAsString
                        val p2 = method.getParameter(2).nameAsString
                        method.setBody(StaticJavaParser.parseBlock("{ return $trimHelperFqn.create($p0, $p1, $p2); }") as BlockStmt)
                    }
                }
                used += "Replaced legacy 3-arg `@Invoker(\"<init>\")` on `@Mixin(SmithingTrimRecipe.class)` `$ifaceFqn` with `LegacySmithingTrimAccess.create` supplying `CommonInfo` and resolved `TrimPattern` (26.1.2 `SmithingTrimRecipe.java:51`, sha256 `$SMITHING_TRIM_SHA256`)."
            }
        }
    }

    private fun planIngredientGetItemsInjectors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.none { it.second == INGREDIENT }) continue

                for (method in type.methods) {
                    val injectAnn = findAnnotation(method, INJECT) ?: continue
                    val methods = annotationStringList(injectAnn, "method")
                    if (methods.size != 1 || methods.single() !in setOf("getItems", "getItems()[Lnet/minecraft/world/item/ItemStack;")) continue
                    val cirParam = method.parameters.lastOrNull()
                        ?: throw IllegalArgumentException("@Inject on Ingredient#getItems missing CallbackInfoReturnable parameter: ${method.declarationAsString}")
                    val cirType = cirParam.type as? com.github.javaparser.ast.type.ClassOrInterfaceType
                    val cirArg = cirType?.typeArguments?.orElse(null)?.singleOrNull()
                    require(resolvedFqn(cirParam.type) == CALLBACK_INFO_RETURNABLE &&
                        cirArg != null && cirArg.isArrayType && resolvedFqn(cirArg.asArrayType().componentType) == ITEM_STACK) {
                        "@Inject on Ingredient#getItems has unexpected return callback parameter: ${method.declarationAsString}"
                    }
                    val cirName = cirParam.nameAsString
                    val body = method.body.orElseThrow {
                        IllegalArgumentException("@Inject on Ingredient#getItems has no body: ${method.declarationAsString}")
                    }
                    require(body.findAll(SimpleName::class.java).none { it.identifier == cirName }) {
                        "@Inject on Ingredient#getItems references $cirName in body; cannot safely retarget return type to Stream<Holder<Item>>"
                    }

                    add(unit) {
                        annotationPair(injectAnn, "method")!!.setValue(StringLiteralExpr("items"))
                        cirParam.setType(StaticJavaParser.parseType("$CALLBACK_INFO_RETURNABLE<java.util.stream.Stream<net.minecraft.core.Holder<net.minecraft.world.item.Item>>>"))
                    }
                    canonicalUnits[unit] = true
                    used += "Retargeted `@Mixin(Ingredient.class)` `@Inject(method = \"getItems\")` to `items()` returning `Stream<Holder<Item>>` (26.1.2 `Ingredient.java:61`, sha256 `$INGREDIENT_SHA256`)."
                }
            }
        }
    }

    private fun planLootModifierManagerAccessors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.size != 1 || targets.single().second != LOOT_MODIFIER_MANAGER) continue
                if (type.fields.any { f -> f.annotations.any { isMixinMemberAnnotation(it) } }) continue

                val getters = mutableListOf<MethodDeclaration>()
                val setters = mutableListOf<MethodDeclaration>()
                var hasOther = false
                for (method in type.methods) {
                    val acc = findAnnotation(method, ACCESSOR)
                    val inv = findAnnotation(method, INVOKER)
                    if (acc != null && accessorFieldName(acc, method) == "registeredLootModifiers") {
                        when {
                            !method.isStatic && method.parameters.isEmpty() && resolvedFqn(method.type) == JAVA_MAP -> getters += method
                            !method.isStatic && method.type.isVoidType && method.parameters.size == 1 &&
                                resolvedFqn(method.getParameter(0).type) == JAVA_MAP -> setters += method
                            else -> hasOther = true
                        }
                    } else if (acc != null || inv != null) {
                        hasOther = true
                    }
                }
                if (getters.isEmpty() && setters.isEmpty()) continue
                require(!hasOther && getters.size + setters.size == type.methods.size) {
                    "@Mixin(LootModifierManager.class) ${type.nameAsString} mixes unsupported members with registeredLootModifiers Map accessors"
                }

                val ifaceFqn = detachedMixins.register(unit, type)
                val helperFqn = writeHelper("loot", "LegacyLootModifierAccess", "LegacyLootModifierAccess.java.template")
                val implMethods = buildString {
                    for (m in getters) {
                        appendLine(
                            """
                            @Override
                            public Map<Identifier, IGlobalLootModifier> ${m.nameAsString}() {
                                return $helperFqn.getModifiers(($LOOT_MODIFIER_MANAGER) (Object) this);
                            }
                            """.trimIndent().prependIndent("    ")
                        )
                    }
                    for (m in setters) {
                        val p = m.getParameter(0).nameAsString
                        appendLine(
                            """
                            @Override
                            public void ${m.nameAsString}(Map<Identifier, IGlobalLootModifier> $p) {
                                $helperFqn.setModifiers(($LOOT_MODIFIER_MANAGER) (Object) this, $p);
                            }
                            """.trimIndent().prependIndent("    ")
                        )
                    }
                }.trimEnd()
                val mixinSource = """
                    // SPDX-License-Identifier: Apache-2.0
                    package @PACKAGE@;

                    import $GUAVA_BIMAP;
                    import java.util.List;
                    import java.util.Map;
                    import net.minecraft.resources.Identifier;
                    import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
                    import net.neoforged.neoforge.common.loot.LootModifierManager;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;

                    @Mixin(value = $LOOT_MODIFIER_MANAGER.class, remap = false)
                    public abstract class LegacyLootModifierManagerAccessMixin implements $helperFqn.LootModifierManagerBridge, $ifaceFqn {
                        @Shadow
                        private BiMap<Identifier, IGlobalLootModifier> registeredLootModifiers;

                        @Shadow
                        private List<IGlobalLootModifier> sortedModifiers;

                        @Override
                        public BiMap<Identifier, IGlobalLootModifier> modporter${'$'}getRegisteredLootModifiers() {
                            return this.registeredLootModifiers;
                        }

                        @Override
                        public void modporter${'$'}setRegisteredLootModifiers(BiMap<Identifier, IGlobalLootModifier> map) {
                            this.registeredLootModifiers = map;
                        }

                        @Override
                        public void modporter${'$'}setSortedModifiers(List<IGlobalLootModifier> sorted) {
                            this.sortedModifiers = sorted;
                        }

                    $implMethods
                    }
                """.trimIndent() + "\n"
                mixins.register(
                    project,
                    Neo2612GeneratedMixins.Mixin(
                        name = "LegacyLootModifierManagerAccessMixin",
                        source = mixinSource,
                        target = LOOT_MODIFIER_MANAGER,
                        targetSource = "net/neoforged/neoforge/common/loot/LootModifierManager.java",
                        targetSourceSha256 = LOOT_MODIFIER_MANAGER_SHA256,
                        family = "loot-modifier-manager-accessor",
                        loaderOnly = isLoaderOnlyUnit(unit)
                    )
                )
                detachInterfaceMixin(unit, type, mixinAnn)
                used += "Replaced `@Mixin(LootModifierManager.class)` `Map`-typed `registeredLootModifiers` accessors on `$ifaceFqn` with `LegacyLootModifierAccess` keeping 26.1.2 `BiMap` and `sortedModifiers` live-synced (26.1.2 `LootModifierManager.java:28`, sha256 `$LOOT_MODIFIER_MANAGER_SHA256`)."
            }
        }
    }

    private fun planNeoForgeEventHandlerAccessors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!type.isInterface) continue
                val mixinAnn = findAnnotation(type, MIXIN) ?: continue
                val targets = mixinTargets(mixinAnn)
                if (targets.size != 1 || targets.single().second !in setOf(NEOFORGE_INTERNAL_HANDLER, NEOFORGE_EVENT_HANDLER)) continue
                if (type.fields.any { f -> f.annotations.any { isMixinMemberAnnotation(it) } }) continue

                val dataMaps = mutableListOf<MethodDeclaration>()
                val lootManagers = mutableListOf<MethodDeclaration>()
                var hasOther = false
                for (method in type.methods) {
                    val acc = findAnnotation(method, ACCESSOR)
                    val inv = findAnnotation(method, INVOKER)
                    when {
                        acc != null && accessorFieldName(acc, method) == "DATA_MAPS" &&
                            method.isStatic && method.parameters.isEmpty() && resolvedFqn(method.type) == DATA_MAP_LOADER -> dataMaps += method
                        inv != null && invokerTargetName(inv, method) == "getLootModifierManager" &&
                            method.isStatic && method.parameters.isEmpty() && resolvedFqn(method.type) == LOOT_MODIFIER_MANAGER -> lootManagers += method
                        acc != null || inv != null -> hasOther = true
                    }
                }
                if (dataMaps.isEmpty() && lootManagers.isEmpty()) continue
                require(!hasOther && dataMaps.size + lootManagers.size == type.methods.size) {
                    "@Mixin(NeoForgeEventHandler.class) ${type.nameAsString} mixes unsupported members with DATA_MAPS/getLootModifierManager"
                }

                val ifaceFqn = detachedMixins.register(unit, type)
                val helperFqn = writeHelper("events", "LegacyNeoForgeReloadAccess", "LegacyNeoForgeReloadAccess.java.template")
                val captureMixinSource = """
                    // SPDX-License-Identifier: Apache-2.0
                    package @PACKAGE@;

                    import net.neoforged.neoforge.common.NeoForgeEventHandler;
                    import net.neoforged.neoforge.event.AddServerReloadListenersEvent;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                    @Mixin(value = $NEOFORGE_EVENT_HANDLER.class, remap = false)
                    public abstract class LegacyNeoForgeReloadListenersMixin {
                        @Inject(method = "onResourceReload", at = @At("TAIL"))
                        private void modporter${'$'}captureServerResources(AddServerReloadListenersEvent event, CallbackInfo ci) {
                            $helperFqn.capture(event.getServerResources());
                        }
                    }
                """.trimIndent() + "\n"
                mixins.register(
                    project,
                    Neo2612GeneratedMixins.Mixin(
                        name = "LegacyNeoForgeReloadListenersMixin",
                        source = captureMixinSource,
                        target = NEOFORGE_EVENT_HANDLER,
                        targetSource = "net/neoforged/neoforge/common/NeoForgeEventHandler.java",
                        targetSourceSha256 = NEOFORGE_EVENT_HANDLER_SHA256,
                        family = "neoforge-reload-listener-access",
                        loaderOnly = isLoaderOnlyUnit(unit)
                    )
                )
                detachInterfaceMixin(unit, type, mixinAnn)
                add(unit) {
                    dataMaps.forEach { method ->
                        method.setBody(StaticJavaParser.parseBlock("{ return $helperFqn.getDataMapLoader(); }") as BlockStmt)
                    }
                    lootManagers.forEach { method ->
                        method.setBody(StaticJavaParser.parseBlock("{ return $helperFqn.getLootModifierManager(); }") as BlockStmt)
                    }
                }
                used += "Replaced removed `NeoForgeEventHandler.DATA_MAPS` / `getLootModifierManager()` static mixin hooks on `$ifaceFqn` with `LegacyNeoForgeReloadAccess` backed by `ReloadableServerResources#getListener` (26.1.2 `NeoForgeEventHandler.java:153-159`, sha256 `$NEOFORGE_EVENT_HANDLER_SHA256`)."
            }
        }
    }

    private fun detachInterfaceMixin(
        unit: CompilationUnit,
        type: ClassOrInterfaceDeclaration,
        mixinAnn: AnnotationExpr
    ) {
        add(unit) {
            mixinAnn.remove()
            for (method in type.methods) {
                findAnnotation(method, ACCESSOR)?.remove()
                findAnnotation(method, INVOKER)?.remove()
                findAnnotation(method, MUTABLE)?.remove()
            }
            val removable = setOf(MIXIN, ACCESSOR, INVOKER, MUTABLE)
            unit.imports.removeIf { imp ->
                !imp.isStatic && !imp.isAsterisk && imp.nameAsString in removable &&
                    findAllRemainingAnnotations(unit, imp.nameAsString.substringAfterLast('.'))
            }
        }
        canonicalUnits[unit] = true
    }

    private fun findAllRemainingAnnotations(unit: CompilationUnit, simpleName: String): Boolean =
        unit.findAll(AnnotationExpr::class.java).none { it.nameAsString == simpleName || it.nameAsString.endsWith(".$simpleName") }

    private fun writeHelper(pkgSuffix: String, className: String, templateName: String): String {
        val pkg = "com.modporter.generated.$modId.v2612.$pkgSuffix"
        val fqn = "$pkg.$className"
        val path = project.resolve("src/main/java/${fqn.replace('.', '/')}.java")
        if (path !in generatedFiles) {
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$templateName")) {
                "Missing template resource /rules/neoforge1211to2612/$templateName"
            }.bufferedReader().use { it.readText() }
            generatedFiles[path] = template.replace("@PACKAGE@", pkg)
        }
        return fqn
    }

    private fun resolvedFqn(type: com.github.javaparser.ast.type.Type): String? {
        runCatching {
            val resolved = type.resolve()
            return if (resolved.isReferenceType) resolved.asReferenceType().qualifiedName
            else resolved.erasure().describe()
        }
        val cit = type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: return null
        val raw = cit.clone().also { it.removeTypeArguments() }.asString()
        if ('.' in raw) {
            runCatching { types.tryToSolveType(raw) }.getOrNull()?.takeIf { it.isSolved }
                ?.correspondingDeclaration?.qualifiedName?.let { return it }
            return raw
        }
        val cu = type.findCompilationUnit().orElse(null) ?: return null
        cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$raw") }
            ?.let { return it.nameAsString }
        val wild = cu.imports.filter { !it.isStatic && it.isAsterisk }.firstNotNullOfOrNull { imp ->
            runCatching { types.tryToSolveType("${imp.nameAsString}.$raw") }.getOrNull()
                ?.takeIf { it.isSolved }?.correspondingDeclaration?.qualifiedName
        }
        if (wild != null) return wild
        return cu.packageDeclaration.orElse(null)?.nameAsString?.let { pkg ->
            runCatching { types.tryToSolveType("$pkg.$raw") }.getOrNull()?.takeIf { it.isSolved }?.correspondingDeclaration?.qualifiedName
        } ?: runCatching { types.tryToSolveType("java.lang.$raw") }.getOrNull()?.takeIf { it.isSolved }?.correspondingDeclaration?.qualifiedName
    }

    private fun findAnnotation(node: com.github.javaparser.ast.nodeTypes.NodeWithAnnotations<*>, qualifiedName: String): AnnotationExpr? {
        val simple = qualifiedName.substringAfterLast('.')
        return node.annotations.firstOrNull { ann ->
            val raw = ann.nameAsString
            if (raw == qualifiedName) true
            else if (raw == simple) {
                val resolved = runCatching { ann.resolve().qualifiedName }.getOrNull()
                if (resolved != null) resolved == qualifiedName
                else hasImportFor(ann, qualifiedName)
            } else false
        }
    }

    private fun hasImportFor(node: Node, qualifiedName: String): Boolean {
        val cu = node.findCompilationUnit().orElse(null) ?: return false
        val pkg = qualifiedName.substringBeforeLast('.')
        return cu.imports.any { !it.isStatic && (it.nameAsString == qualifiedName || (it.isAsterisk && it.nameAsString == pkg)) }
    }

    private fun isMixinMemberAnnotation(ann: AnnotationExpr): Boolean {
        val qualified = runCatching { ann.resolve().qualifiedName }.getOrNull() ?: ann.nameAsString
        val simple = qualified.substringAfterLast('.')
        return qualified.startsWith("org.spongepowered.asm.mixin.") && simple != "Unique" ||
            simple in setOf("Shadow", "Inject", "Redirect", "ModifyVariable", "ModifyArg", "ModifyArgs", "ModifyConstant", "Overwrite", "Accessor", "Invoker")
    }

    private fun mixinTargets(mixinAnn: AnnotationExpr): List<Pair<ClassExpr, String>> {
        val exprs = when (mixinAnn) {
            is SingleMemberAnnotationExpr -> listOf(mixinAnn.memberValue)
            is NormalAnnotationExpr -> listOfNotNull(annotationPair(mixinAnn, "value")?.value)
            else -> emptyList()
        }.flatMap { expr ->
            when (expr) {
                is ArrayInitializerExpr -> expr.values
                else -> listOf(expr)
            }
        }
        return exprs.mapNotNull { expr ->
            val cls = expr as? ClassExpr ?: return@mapNotNull null
            val fqn = resolveTypeFqn(cls) ?: return@mapNotNull null
            cls to fqn
        }
    }

    private fun resolveTypeFqn(cls: ClassExpr): String? {
        runCatching { cls.type.resolve().erasure().describe() }.getOrNull()?.let { return it }
        val raw = cls.typeAsString
        if ('.' in raw) return raw
        val cu = cls.findCompilationUnit().orElse(null) ?: return null
        cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$raw") }
            ?.let { return it.nameAsString }
        return null
    }

    private fun isSubtypeOrEqual(fqn: String, ancestor: String): Boolean {
        if (fqn == ancestor) return true
        val resolved = runCatching { types.tryToSolveType(fqn) }.getOrNull()?.takeIf { it.isSolved }?.correspondingDeclaration
        return resolved is ResolvedReferenceTypeDeclaration &&
            runCatching { resolved.allAncestors.any { it.qualifiedName == ancestor } }.getOrDefault(false)
    }

    private fun accessorFieldName(acc: AnnotationExpr, method: MethodDeclaration): String? {
        val explicit = annotationString(acc, "value")
        if (!explicit.isNullOrBlank()) return explicit
        val name = method.nameAsString
        val stripped = when {
            name.startsWith("get") && name.length > 3 -> name.removePrefix("get")
            name.startsWith("set") && name.length > 3 -> name.removePrefix("set")
            name.startsWith("is") && name.length > 2 -> name.removePrefix("is")
            else -> return null
        }
        return stripped.replaceFirstChar { it.lowercaseChar() }
    }

    private fun invokerTargetName(inv: AnnotationExpr, method: MethodDeclaration): String? {
        val explicit = annotationString(inv, "value")
        if (!explicit.isNullOrBlank()) return explicit
        val name = method.nameAsString
        val stripped = when {
            name.startsWith("invoke") && name.length > 6 -> name.removePrefix("invoke")
            name.startsWith("call") && name.length > 4 -> name.removePrefix("call")
            else -> return null
        }
        return stripped.replaceFirstChar { it.lowercaseChar() }
    }

    private fun annotationPair(ann: AnnotationExpr, key: String): MemberValuePair? =
        (ann as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == key }

    private fun annotationString(ann: AnnotationExpr, key: String): String? = when (ann) {
        is SingleMemberAnnotationExpr -> if (key == "value") (ann.memberValue as? StringLiteralExpr)?.asString() else null
        is NormalAnnotationExpr -> (annotationPair(ann, key)?.value as? StringLiteralExpr)?.asString()
        else -> null
    }

    private fun annotationInt(ann: AnnotationExpr, key: String): Int? =
        (annotationPair(ann, key)?.value as? IntegerLiteralExpr)?.asNumber()?.toInt()

    private fun annotationBoolean(ann: AnnotationExpr, key: String): Boolean? =
        (annotationPair(ann, key)?.value as? com.github.javaparser.ast.expr.BooleanLiteralExpr)?.value

    private fun annotationStringList(ann: AnnotationExpr, key: String): List<String> {
        val value: Expression = when (ann) {
            is SingleMemberAnnotationExpr -> if (key == "value") ann.memberValue else return emptyList()
            is NormalAnnotationExpr -> annotationPair(ann, key)?.value ?: return emptyList()
            else -> return emptyList()
        }
        return when (value) {
            is StringLiteralExpr -> listOf(value.asString())
            is ArrayInitializerExpr -> value.values.mapNotNull { (it as? StringLiteralExpr)?.asString() }
            else -> emptyList()
        }
    }

    private fun extractSingleAt(ann: AnnotationExpr): AnnotationExpr? {
        val expr = annotationPair(ann, "at")?.value ?: return null
        return when (expr) {
            is AnnotationExpr -> expr
            is ArrayInitializerExpr -> expr.values.singleOrNull() as? AnnotationExpr
            else -> null
        }
    }

    private companion object {
        const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
        const val ACCESSOR = "org.spongepowered.asm.mixin.gen.Accessor"
        const val INVOKER = "org.spongepowered.asm.mixin.gen.Invoker"
        const val MUTABLE = "org.spongepowered.asm.mixin.Mutable"
        const val UNIQUE = "org.spongepowered.asm.mixin.Unique"
        const val INJECT = "org.spongepowered.asm.mixin.injection.Inject"
        const val MODIFY_ARG = "org.spongepowered.asm.mixin.injection.ModifyArg"
        const val MODIFY_VARIABLE = "org.spongepowered.asm.mixin.injection.ModifyVariable"

        const val BLOCK = "net.minecraft.world.level.block.Block"
        const val BLOCK_BEHAVIOUR = "net.minecraft.world.level.block.state.BlockBehaviour"
        const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"
        const val BLOCK_GETTER = "net.minecraft.world.level.BlockGetter"
        const val BLOCK_POS = "net.minecraft.core.BlockPos"
        const val ITEM = "net.minecraft.world.item.Item"
        const val REGISTRY_DATA_LOADER = "net.minecraft.resources.RegistryDataLoader"
        const val REGISTRY_LOAD_TASK = "net.minecraft.resources.RegistryLoadTask"
        const val RESOURCE_MANAGER_REGISTRY_LOAD_TASK = "net.minecraft.resources.ResourceManagerRegistryLoadTask"
        const val RESOURCE_MANAGER = "net.minecraft.server.packs.resources.ResourceManager"
        const val REGISTRY_INFO_LOOKUP = "net.minecraft.resources.RegistryOps.RegistryInfoLookup"
        const val WRITABLE_REGISTRY = "net.minecraft.core.WritableRegistry"
        const val DECODER = "com.mojang.serialization.Decoder"
        const val JAVA_MAP = "java.util.Map"
        const val CALLBACK_INFO = "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
        const val GAME_RENDERER = "net.minecraft.client.renderer.GameRenderer"
        const val STRUCTURE_TEMPLATE = "net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate"
        const val DATA_COMPONENT_MAP = "net.minecraft.core.component.DataComponentMap"
        const val EXPLOSION = "net.minecraft.world.level.Explosion"
        const val SERVER_EXPLOSION = "net.minecraft.world.level.ServerExplosion"
        const val DAMAGE_SOURCE = "net.minecraft.world.damagesource.DamageSource"
        const val RECIPE_MANAGER = "net.minecraft.world.item.crafting.RecipeManager"
        const val RECIPE_MAP = "net.minecraft.world.item.crafting.RecipeMap"
        val GUAVA_MULTIMAP = Neo2612Resolution.guavaOwner("collect.Multimap")
        val GUAVA_BIMAP = Neo2612Resolution.guavaOwner("collect.BiMap")
        const val SMITHING_TRANSFORM_RECIPE = "net.minecraft.world.item.crafting.SmithingTransformRecipe"
        const val SMITHING_TRIM_RECIPE = "net.minecraft.world.item.crafting.SmithingTrimRecipe"
        const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val CALLBACK_INFO_RETURNABLE = "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"
        const val LOOT_MODIFIER_MANAGER = "net.neoforged.neoforge.common.loot.LootModifierManager"
        const val DATA_MAP_LOADER = "net.neoforged.neoforge.registries.DataMapLoader"
        const val NEOFORGE_INTERNAL_HANDLER = "net.neoforged.neoforge.common.NeoForgeInternalHandler"
        const val NEOFORGE_EVENT_HANDLER = "net.neoforged.neoforge.common.NeoForgeEventHandler"

        const val PROFILER_POP_PUSH = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V"
        const val PROFILER_PUSH = "Lnet/minecraft/util/profiling/ProfilerFiller;push(Ljava/lang/String;)V"
        const val BLOCK_RENDER_DISPATCHER = "net.minecraft.client.renderer.block.BlockRenderDispatcher"
        const val LEVEL_RENDERER = "net.minecraft.client.renderer.LevelRenderer"
        const val BLOCK_AND_TINT_GETTER = "net.minecraft.world.level.BlockAndTintGetter"
        const val POSE_STACK = "com.mojang.blaze3d.vertex.PoseStack"
        const val VERTEX_CONSUMER = "com.mojang.blaze3d.vertex.VertexConsumer"
        const val MODEL_DATA = "net.neoforged.neoforge.client.model.data.ModelData"
        const val EXTRACT_BLOCK_DESTROY = "extractBlockDestroyAnimation(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V"
        const val TRUNK_PLACER = "net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer"
        const val LEVEL_SIMULATED_READER = "net.minecraft.world.level.LevelSimulatedReader"
        const val WORLD_GEN_LEVEL = "net.minecraft.world.level.WorldGenLevel"
        const val SET_DIRT_AT_1211_DESC = "setDirtAt(Lnet/minecraft/world/level/LevelSimulatedReader;Ljava/util/function/BiConsumer;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/feature/configurations/TreeConfiguration;)V"
        const val PLACE_BELOW_TRUNK_BLOCK_2612_DESC = "placeBelowTrunkBlock(Lnet/minecraft/world/level/WorldGenLevel;Ljava/util/function/BiConsumer;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/feature/configurations/TreeConfiguration;)V"
        const val V3818_3 = "net.minecraft.util.datafix.schemas.V3818_3"
        const val DSL_OPTIONAL_FIELDS_1211 = "Lcom/mojang/datafixers/DSL;optionalFields([Lcom/mojang/datafixers/util/Pair;)Lcom/mojang/datafixers/types/templates/TypeTemplate;"
        const val DSL_OPTIONAL_FIELDS_LAZY_2612 = "Lcom/mojang/datafixers/DSL;optionalFieldsLazy(Ljava/util/Map;)Lcom/mojang/datafixers/types/templates/TypeTemplate;"
        const val V3818_3_MAP_TYPE = "java.util.Map<java.lang.String, java.util.function.Supplier<com.mojang.datafixers.types.templates.TypeTemplate>>"
        const val V3818_3_PAIR_TYPE = "com.mojang.datafixers.util.Pair<java.lang.String, com.mojang.datafixers.types.templates.TypeTemplate>"
        const val STRUCTURE_BLOCK_INFO_NBT = "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate\$StructureBlockInfo;nbt:Lnet/minecraft/nbt/CompoundTag;"

        const val BLOCK_BEHAVIOUR_SHA256 = "d737175c80c05a80276f994249b7a494c129d8c2e8cbd41317a7a640e422a663"
        const val ITEM_SHA256 = "ef86298f06ad1b1db649e668d1eedaa7a703a07f2cab154994f3df76086f6885"
        const val REGISTRY_LOAD_TASK_SHA256 = "1bbd4ff6c596c1c2cee2aeca06e2db2d70330eeddb56b15a40427e9937fee30b"
        const val RESOURCE_MANAGER_REGISTRY_LOAD_TASK_SHA256 = "35b3df673209d8d80a1f5f944dd6ad775697f780bdf0b4773ed600e2aa44340b"
        const val GAME_RENDERER_SHA256 = "6cb17cf3b06d934ca82943dbcf4d5bddbdb9310de01a5689721b50549c898610"
        const val STRUCTURE_TEMPLATE_SHA256 = "41098e80678b33b4f5e4539085d44aef3c2ad2d0a764d9d98cd7b8f4bc104fba"
        const val SERVER_EXPLOSION_SHA256 = "bfc313c4d1f452260513994bf87ae1a740c517b505779373ca675c1efc73e2bf"
        const val RECIPE_MANAGER_SHA256 = "b8b3839a478025b73d59303c1433eaae0e3b84db2d08d165632ce418af51ffda"
        const val RECIPE_MAP_SHA256 = "ce7bd0a7bdae3dba76e61c0476e40b2b8cbc3f62a6d5c6dfd277c29524d1388f"
        const val SMITHING_TRANSFORM_SHA256 = "179d9ac000a75e938ca04cec7bab7663fb568bd9d1e234d6b2687cbd6f245a17"
        const val SMITHING_TRIM_SHA256 = "dfa2727d0eb550e495f752ade49bc56f2bbca4b1f56977ca469f00bd5b2e875e"
        const val INGREDIENT_SHA256 = "fa74858cfefdf2dfa13408f9017bc5a5323e5505f29fb2349e0d40a1feb3e9c5"
        const val LOOT_MODIFIER_MANAGER_SHA256 = "62cc710b00e763d6b958669f4d6f7736588d57d195e5495fc50742f4a72d0a0f"
        const val NEOFORGE_EVENT_HANDLER_SHA256 = "93fa80621f7577d7298e5884531520d516512ed2ab22fa7bbcf76c61e77bf12a"

        val REGISTRY_LOAD_TASK_ACCESSOR_SOURCE = """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;

            import java.util.Map;
            import net.minecraft.core.WritableRegistry;
            import net.minecraft.resources.RegistryDataLoader;
            import net.minecraft.resources.RegistryLoadTask;
            import net.minecraft.resources.ResourceKey;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;

            @Mixin(RegistryLoadTask.class)
            public interface LegacyRegistryLoadTaskAccessor<T> {
                @Accessor("data")
                RegistryDataLoader.RegistryData<T> modporter${'$'}data();

                @Accessor("registry")
                WritableRegistry<T> modporter${'$'}registry();

                @Accessor("loadingErrors")
                Map<ResourceKey<?>, Exception> modporter${'$'}loadingErrors();
            }
        """.trimIndent() + "\n"

        val RESOURCE_MANAGER_REGISTRY_LOAD_TASK_ACCESSOR_SOURCE = """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;

            import net.minecraft.resources.ResourceManagerRegistryLoadTask;
            import net.minecraft.server.packs.resources.ResourceManager;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;

            @Mixin(ResourceManagerRegistryLoadTask.class)
            public interface LegacyResourceManagerRegistryLoadTaskAccessor {
                @Accessor("resourceManager")
                ResourceManager modporter${'$'}resourceManager();
            }
        """.trimIndent() + "\n"
    }
}
