package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Transports general 1.21.1 Mixin hooks on Entity fluid tracking and HumanoidModel#setupAnim to their 26.1.2
 * replacements (`EntityFluidInteraction` and `HumanoidRenderState` render-data capture via `LivingEntityRenderer`).
 */
internal class Neo2612EntityMixinContracts(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val mixins: Neo2612GeneratedMixins,
    private val skipSkyhook: Boolean = false,
    internal val avatarModelFlow: Neo2612AvatarModelFlow? = null
) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val notes = linkedSetOf<ReportNote>()
    private var fluidUsed = false
    private var baseTickLavaUsed = false
    private var setupAnimUsed = false
    private var playerJumpPlanned = false
    private var livingNameVisibilityPlanned = false
    private val extractedHelpers = linkedMapOf<Path, String>()

    private val supportOwner by lazy { Neo2612ModMetadata.supportOwner(project) }
    private val modId by lazy { Neo2612ModMetadata.modIdOrNull(project) ?: supportOwner }
    private val fluidPkg get() = "com.modporter.generated.${requireNotNull(supportOwner)}.v2612.entityfluid"
    private val fluidHelper get() = "$fluidPkg.LegacyEntityFluidInteraction"
    private val fluidAccess get() = "$fluidPkg.LegacyEntityFluidInteractionAccess"
    private val baseTickLavaAccess get() = "$fluidPkg.LegacyEntityBaseTickLavaAccess"
    private val setupAnimPkg get() = "com.modporter.generated.${requireNotNull(supportOwner)}.v2612.client.entity"
    private val setupAnimHelper get() = "$setupAnimPkg.LegacyHumanoidSetupAnim"

    private fun resource(name: String) = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name")
    ).bufferedReader().use { it.readText() }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    private fun qualified(annotation: AnnotationExpr): String? = runCatching { annotation.resolve().qualifiedName }.getOrNull()

    private fun member(annotation: AnnotationExpr, name: String): Expression? = when (annotation) {
        is SingleMemberAnnotationExpr -> if (name == "value") annotation.memberValue else null
        is NormalAnnotationExpr -> annotation.pairs.firstOrNull { it.nameAsString == name }?.value
        else -> null
    }

    private fun values(expression: Expression?): List<Expression> = when (expression) {
        null -> emptyList()
        is ArrayInitializerExpr -> expression.values.toList()
        else -> listOf(expression)
    }

    private fun atPoint(annotation: AnnotationExpr, where: String): String {
        val at = member(annotation, "at")
        val value = when (at) {
            is SingleMemberAnnotationExpr -> (at.memberValue as? StringLiteralExpr)?.asString()
            is NormalAnnotationExpr -> at.pairs.singleOrNull { it.nameAsString == "value" }?.value
                ?.let { (it as? StringLiteralExpr)?.asString() }
                ?.takeIf { at.pairs.size == 1 }
            else -> null
        }
        require(value in setOf("HEAD", "RETURN", "TAIL")) {
            "@Inject $where needs a single @At(\"HEAD\"|\"RETURN\"|\"TAIL\") for 26.1.2 transport"
        }
        return value!!
    }

    private fun injectTargets(annotation: AnnotationExpr): List<String> =
        (values(member(annotation, "method")) + values(member(annotation, "value")))
            .mapNotNull { (it as? StringLiteralExpr)?.asString() }

    /** Normalize only a selector owned by the observed vanilla target; another explicit owner stays foreign. */
    private fun memberSelector(owner: String, selector: String): String =
        selector.removePrefix("L${owner.replace('.', '/')};")

    /** The bridge passes the same CallbackInfo to the original method; its injection options must survive. */
    private fun retainedInjectionOptions(annotation: AnnotationExpr, where: String): String {
        val pairs = (annotation as? NormalAnnotationExpr)?.pairs.orEmpty()
        require(pairs.all { it.nameAsString in setOf(
            "method", "value", "at", "cancellable", "require", "expect", "allow", "remap", "id", "order"
        ) }) { "@Inject $where has options that require separate target transport" }
        return pairs.filterNot { it.nameAsString in setOf("method", "value", "at") }.joinToString("") { ", $it" }
    }

    private fun isUnqualifiedThis(expression: Expression): Boolean = expression is ThisExpr && expression.typeName.isEmpty

    init {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mixin = type.annotations.firstOrNull {
                    it.nameAsString.substringAfterLast('.') == "Mixin" && qualified(it) == MIXIN
                } ?: continue
                val targets = values(member(mixin, "value")).mapNotNull {
                    (it as? ClassExpr)?.type?.let { t -> runCatching { t.resolve().describe() }.getOrNull() }
                } + values(member(mixin, "targets")).mapNotNull {
                    (it as? StringLiteralExpr)?.asString()?.replace('/', '.')?.replace('$', '.')
                }
                if (ENTITY in targets) planEntityFluid(unit, type)
                if (HUMANOID_MODEL in targets) planHumanoidSetupAnim(unit, type, avatarState = false)
                if (PLAYER_MODEL in targets) planHumanoidSetupAnim(unit, type, avatarState = true)
                if (PLAYER_RENDERER in targets) planPlayerSetupRotations(unit, type)
                if (LIVING_ENTITY_RENDERER in targets) planLivingNameVisibility(unit, type, mixin)
                if (PLAYER in targets) planPlayerJump(unit, type)
                if (PLAYER in targets) Neo2612PlayerAttackSprint().plan(unit, type, mixin)?.let { plan ->
                    add(unit, plan.apply)
                    notes += plan.note
                }
            }
            if (!baseTickLavaUsed && overridesEntityLavaHurt(unit)) {
                baseTickLavaUsed = true
            }
        }
        if (fluidUsed) {
            baseTickLavaUsed = true
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyEntityFluidInteractionMixin",
                source = resource("LegacyEntityFluidInteractionMixin.java.template")
                    .replace("@ACCESS@", fluidAccess)
                    .replace("@HELPER@", fluidHelper),
                target = ENTITY_FLUID_INTERACTION,
                targetSource = "net/minecraft/world/entity/EntityFluidInteraction.java",
                targetSourceSha256 = ENTITY_FLUID_INTERACTION_SHA256,
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy Entity fluid height and eye state"
            ))
        }
        if (baseTickLavaUsed) {
            require(supportOwner != null) { "Entity baseTick lava dispatch transport needs an owning support package: $project" }
            notes += ReportNote(
                "Entity baseTick lava dispatch",
                "Restored 1.21.1 Entity#baseTick lava ignition and lavaHurt dispatch with per-tick LavaFluid/LavaCauldronBlock deduplication."
            )
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyEntityBaseTickLavaMixin",
                source = resource("LegacyEntityBaseTickLavaMixin.java.template")
                    .replace("@ACCESS@", baseTickLavaAccess),
                target = ENTITY,
                targetSource = "net/minecraft/world/entity/Entity.java",
                targetSourceSha256 = ENTITY_SHA256,
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy Entity baseTick lava dispatch"
            ))
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyLavaFluidBaseTickDedupeMixin",
                source = resource("LegacyLavaFluidBaseTickDedupeMixin.java.template")
                    .replace("@ACCESS@", baseTickLavaAccess),
                target = LAVA_FLUID,
                targetSource = "net/minecraft/world/level/material/LavaFluid.java",
                targetSourceSha256 = LAVA_FLUID_SHA256,
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy Entity baseTick lava dispatch"
            ))
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyLavaCauldronBaseTickDedupeMixin",
                source = resource("LegacyLavaCauldronBaseTickDedupeMixin.java.template")
                    .replace("@ACCESS@", baseTickLavaAccess),
                target = LAVA_CAULDRON_BLOCK,
                targetSource = "net/minecraft/world/level/block/LavaCauldronBlock.java",
                targetSourceSha256 = LAVA_CAULDRON_BLOCK_SHA256,
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy Entity baseTick lava dispatch"
            ))
        }
        if (setupAnimUsed) {
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyHumanoidRenderEntityMixin",
                source = resource("LegacyHumanoidRenderEntityMixin.java.template")
                    .replace("@HELPER@", setupAnimHelper),
                target = LIVING_ENTITY_RENDERER,
                targetSource = "net/minecraft/client/renderer/entity/LivingEntityRenderer.java",
                targetSourceSha256 = LIVING_ENTITY_RENDERER_SHA256,
                side = Neo2612GeneratedMixins.Side.CLIENT,
                family = "legacy HumanoidModel 6-argument setupAnim"
            ))
        }
    }

    private fun planEntityFluid(unit: CompilationUnit, type: ClassOrInterfaceDeclaration) {
        val whereType = type.fullyQualifiedName.orElse(type.nameAsString)
        val shadowMethods = type.methods.filter { method ->
            method.nameAsString == "setFluidTypeHeight" &&
                method.parameters.size == 2 &&
                method.annotations.any { qualified(it) == SHADOW }
        }
        val shadowFields = type.fields.filter { field ->
            field.variables.any { it.nameAsString == "forgeFluidTypeOnEyes" } &&
                field.annotations.any { qualified(it) == SHADOW }
        }
        val heightInjects = mutableListOf<Pair<MethodDeclaration, AnnotationExpr>>()
        val eyeInjects = mutableListOf<Pair<MethodDeclaration, AnnotationExpr>>()
        for (method in type.methods) {
            for (annotation in method.annotations) {
                if (qualified(annotation) != INJECT) continue
                val targets = injectTargets(annotation)
                when {
                    targets.any { it == "updateFluidHeightAndDoFluidPushing" || it == "updateFluidHeightAndDoFluidPushing()V" } ->
                        heightInjects += method to annotation
                    targets.any { it == "updateFluidOnEyes" || it == "updateFluidOnEyes()V" } ->
                        eyeInjects += method to annotation
                }
            }
        }
        if (shadowMethods.isEmpty() && shadowFields.isEmpty() && heightInjects.isEmpty() && eyeInjects.isEmpty()) return

        require(supportOwner != null) { "Entity fluid mixin transport needs an owning support package: $whereType" }
        for (shadowMethod in shadowMethods) {
            val paramTypes = shadowMethod.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
            require(!shadowMethod.isStatic && shadowMethod.type.isVoidType && paramTypes == listOf(FLUID_TYPE, "double")) {
                "Unsupported @Shadow Entity#setFluidTypeHeight signature in $whereType"
            }
        }
        for (shadowField in shadowFields) {
            require(shadowField.variables.size == 1 &&
                runCatching { shadowField.elementType.resolve().describe() }.getOrNull() == FLUID_TYPE) {
                "Unsupported @Shadow Entity#forgeFluidTypeOnEyes declaration in $whereType"
            }
        }
        for ((method, annotation) in heightInjects + eyeInjects) {
            val where = "${type.nameAsString}#${method.nameAsString}"
            val point = atPoint(annotation, where)
            require(point in setOf("RETURN", "TAIL")) {
                "@Inject $where on removed Entity fluid method must target @At(\"RETURN\") or @At(\"TAIL\")"
            }
            val paramTypes = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
            require(!method.isStatic && method.type.isVoidType && method.body.isPresent &&
                method.parameters.size == 1 && paramTypes[0] == CALLBACK_INFO) {
                "@Inject $where on removed Entity fluid method must be a non-static void (CallbackInfo) hook"
            }
            val ciName = method.parameters[0].nameAsString
            require(method.body.get().findAll(MethodCallExpr::class.java).none { call ->
                call.nameAsString == "cancel" && call.scope.map { it is NameExpr && it.nameAsString == ciName }.orElse(false)
            }) {
                "@Inject $where cancels removed Entity fluid method, which has no 26.1.2 counterpart"
            }
        }

        val setCalls = type.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "setFluidTypeHeight" &&
                call.arguments.size == 2 &&
                (call.scope.isEmpty || isUnqualifiedThis(call.scope.get())) &&
                runCatching { call.resolve().declaringType().qualifiedName }.getOrElse { whereType } in setOf(whereType, ENTITY)
        }
        val eyeWrites = type.findAll(AssignExpr::class.java).filter { assign ->
            isShadowEyeAccess(assign.target, type)
        }
        for (assign in eyeWrites) {
            require(assign.operator == AssignExpr.Operator.ASSIGN) {
                "Compound assignment to forgeFluidTypeOnEyes is unsupported in $whereType: $assign"
            }
        }
        require(type.findAll(UnaryExpr::class.java).none { isShadowEyeAccess(it.expression, type) }) {
            "Unary operation on forgeFluidTypeOnEyes is unsupported in $whereType"
        }
        val writeTargets = Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())
        eyeWrites.forEach { writeTargets += it.target }
        val eyeReads = (type.findAll(NameExpr::class.java).filter { it !in writeTargets && it.nameAsString == "forgeFluidTypeOnEyes" && isShadowEyeAccess(it, type) } +
            type.findAll(FieldAccessExpr::class.java).filter { it !in writeTargets && it.nameAsString == "forgeFluidTypeOnEyes" && isShadowEyeAccess(it, type) })

        fluidUsed = true
        notes += ReportNote(
            "Entity fluid interaction mixin retargeted",
            "$whereType: 1.21.1 Entity#setFluidTypeHeight / #forgeFluidTypeOnEyes and updateFluidHeightAndDoFluidPushing / " +
                "updateFluidOnEyes migrated to 26.1.2 Entity#updateFluidInteraction()Z and EntityFluidInteraction tracker access."
        )

        val helperExpr = fluidHelper
        add(unit) {
            for (read in eyeReads) {
                check(read.replace(StaticJavaParser.parseExpression("$helperExpr.getEyeFluidType((net.minecraft.world.entity.Entity) (Object) this)")))
            }
            for (assign in eyeWrites) {
                val rhs = assign.value
                val placeholder = StaticJavaParser.parseExpression<MethodCallExpr>(
                    "$helperExpr.setEyeFluidType((net.minecraft.world.entity.Entity) (Object) this, null)"
                )
                check(assign.replace(placeholder))
                placeholder.getArgument(1).replace(rhs)
            }
            for (call in setCalls) {
                call.setScope(StaticJavaParser.parseExpression(helperExpr))
                call.arguments.addFirst(StaticJavaParser.parseExpression("(net.minecraft.world.entity.Entity) (Object) this"))
            }
            for ((method, annotation) in heightInjects) {
                annotation.remove()
                method.addMarkerAnnotation("org.spongepowered.asm.mixin.Unique")
                val bridgeName = freshMethodName(type, "modporter\$fluidHeight_${method.nameAsString}")
                type.addMember(StaticJavaParser.parseBodyDeclaration(
                    "@org.spongepowered.asm.mixin.injection.Inject(" +
                        "method = \"updateFluidInteraction()Z\", " +
                        "at = @org.spongepowered.asm.mixin.injection.At(" +
                        "value = \"INVOKE\", " +
                        "target = \"Lnet/minecraft/world/entity/EntityFluidInteraction;update(Lnet/minecraft/world/entity/Entity;Ljava/util/function/Predicate;)V\", " +
                        "shift = org.spongepowered.asm.mixin.injection.At.Shift.AFTER))" +
                        "private void $bridgeName(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.lang.Boolean> modporterCir) { " +
                        "this.${method.nameAsString}(modporterCir); }"
                ))
            }
            for ((method, annotation) in eyeInjects) {
                annotation.remove()
                method.addMarkerAnnotation("org.spongepowered.asm.mixin.Unique")
                val bridgeName = freshMethodName(type, "modporter\$fluidEyes_${method.nameAsString}")
                type.addMember(StaticJavaParser.parseBodyDeclaration(
                    "@org.spongepowered.asm.mixin.injection.Inject(" +
                        "method = \"updateFluidInteraction()Z\", " +
                        "at = @org.spongepowered.asm.mixin.injection.At(\"RETURN\"))" +
                        "private void $bridgeName(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<java.lang.Boolean> modporterCir) { " +
                        "this.${method.nameAsString}(modporterCir); }"
                ))
            }
            for (shadowMethod in shadowMethods) shadowMethod.remove()
            for (shadowField in shadowFields) shadowField.remove()
        }
    }

    private fun isShadowEyeAccess(expr: Expression, owner: ClassOrInterfaceDeclaration): Boolean = when (expr) {
        is NameExpr -> expr.nameAsString == "forgeFluidTypeOnEyes" &&
            runCatching { expr.resolve() }.map { !it.isField || it.asField().declaringType().qualifiedName == owner.fullyQualifiedName.orElse(owner.nameAsString) }
                .getOrDefault(true)
        is FieldAccessExpr -> expr.nameAsString == "forgeFluidTypeOnEyes" && isUnqualifiedThis(expr.scope)
        else -> false
    }

    private fun isSkyhookHumanoidMixin(type: ClassOrInterfaceDeclaration): Boolean {
        val isHumanoidMixin = type.annotations.any { annotation ->
            qualified(annotation) == "org.spongepowered.asm.mixin.Mixin" &&
                annotation.findAll(ClassExpr::class.java).any {
                    runCatching { it.type.resolve().describe() == HUMANOID_MODEL }.getOrDefault(false)
                }
        }
        if (!isHumanoidMixin) return false
        return type.methods.any { method ->
            method.annotations.any { qualified(it) == INJECT && injectTargets(it).any { t -> t.startsWith("setupAnim") } } &&
                method.body.map { body ->
                    body.findAll(MethodCallExpr::class.java).any { c -> c.nameAsString in setOf("beforeSetupAnim", "afterSetupAnim") }
                }.orElse(false)
        }
    }

    private fun planHumanoidSetupAnim(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, avatarState: Boolean = false) {
        if (skipSkyhook && isSkyhookHumanoidMixin(type)) return
        val owner = if (avatarState) PLAYER_MODEL else HUMANOID_MODEL
        val legacyDescriptor = Regex("""setupAnim\(L[^;]+;FFFFF\)V""")
        fun sourceHook(selector: String): Boolean {
            val normalized = memberSelector(owner, selector)
            return normalized == "setupAnim" || normalized == "setupAnim*" || legacyDescriptor.matches(normalized)
        }

        val matches = mutableListOf<Triple<MethodDeclaration, AnnotationExpr, String>>()
        for (method in type.methods) {
            for (annotation in method.annotations) {
                if (qualified(annotation) != INJECT) continue
                val targets = injectTargets(annotation)
                if (targets.none(::sourceHook)) continue
                val where = "${type.nameAsString}#${method.nameAsString}"
                require(targets.all(::sourceHook)) { "@Inject $where mixes setupAnim with another target" }
                retainedInjectionOptions(annotation, where)
                val point = atPoint(annotation, where)
                val paramTypes = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
                require(!method.isStatic && method.type.isVoidType && method.body.isPresent &&
                    method.parameters.size == 7 &&
                    paramTypes.subList(1, 6) == listOf("float", "float", "float", "float", "float") &&
                    paramTypes[6] == CALLBACK_INFO &&
                    paramTypes[0] != null) {
                    "@Inject $where on 1.21.1 HumanoidModel#setupAnim needs 6 animation parameters plus CallbackInfo"
                }
                val firstParamType = method.getParameter(0).type
                val resolvedFirst = runCatching { firstParamType.resolve() }.getOrNull()
                val isLiving = resolvedFirst != null && when {
                    resolvedFirst.isReferenceType -> resolvedFirst.asReferenceType().let { ref ->
                        ref.qualifiedName == LIVING_ENTITY || ref.allAncestors.any { it.qualifiedName == LIVING_ENTITY }
                    }
                    resolvedFirst.isTypeVariable -> resolvedFirst.asTypeVariable().asTypeParameter().bounds.any { bound ->
                        val bType = bound.type
                        bType.isReferenceType && bType.asReferenceType().let { ref ->
                            ref.qualifiedName == LIVING_ENTITY || ref.allAncestors.any { it.qualifiedName == LIVING_ENTITY }
                        }
                    }
                    else -> false
                }
                require(isLiving) {
                    "@Inject $where on 1.21.1 HumanoidModel#setupAnim requires a LivingEntity-assignable first parameter: ${firstParamType.asString()}"
                }
                matches += Triple(method, annotation, point)
            }
        }
        if (matches.isEmpty()) return

        if (avatarState) {
            planRemovedPlayerModelEar(unit, type)
            val head = matches.filter { it.third == "HEAD" }
            if (head.size == 1) avatarModelFlow?.bind(unit, type, head.single().first)
        }
        require(supportOwner != null && modId != null) {
            "HumanoidModel#setupAnim mixin transport needs a mod id and support package: ${type.nameAsString}"
        }
        setupAnimUsed = true
        for ((method, annotation, point) in matches) {
            val where = "${type.nameAsString}#${method.nameAsString}"
            val rawEntityType = method.getParameter(0).type.resolve().erasure().describe()
            val castEntityType = method.getParameter(0).type.asString()
            notes += ReportNote(
                "HumanoidModel setupAnim retargeted",
                "$where: 1.21.1 6-arg HumanoidModel#setupAnim migrates to setupAnim(HumanoidRenderState)V reading " +
                    "LivingEntity captured in LivingEntityRenderer#extractRenderState."
            )
            val helperExpr = setupAnimHelper
            val targetStateType = if (avatarState) "net.minecraft.client.renderer.entity.state.AvatarRenderState"
                else "net.minecraft.client.renderer.entity.state.HumanoidRenderState"
            val targetStateDesc = if (avatarState) "Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;"
                else "Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;"
            val options = retainedInjectionOptions(annotation, where)
            val takesFrame = avatarState && avatarModelFlow?.takesState(method) == true
            val frameArgument = if (takesFrame) ", modporterState" else ""
            add(unit) {
                if (takesFrame) method.addParameter(
                    StaticJavaParser.parseType(Neo2612AvatarModelFlow.AVATAR_STATE), Neo2612AvatarModelFlow.STATE_NAME)
                if (avatarState) {
                    type.annotations.firstOrNull {
                        it.nameAsString.substringAfterLast('.') == "Mixin" && qualified(it) == MIXIN
                    }?.let { mixinAnn ->
                        values(member(mixinAnn, "value")).filterIsInstance<ClassExpr>().forEach { cls ->
                            if (cls.type.asString().substringAfterLast('.') == "PlayerModel") {
                                cls.setType(StaticJavaParser.parseClassOrInterfaceType("PlayerModel"))
                            }
                        }
                    }
                    unit.imports.filter { !it.isStatic && it.nameAsString == PLAYER_MODEL }.forEach {
                        it.setName(TARGET_PLAYER_MODEL)
                    }
                    if (type.extendedTypes.any { it.nameAsString == "AgeableListModel" } &&
                        type.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java).isEmpty()
                    ) {
                        type.extendedTypes.removeIf { it.nameAsString == "AgeableListModel" }
                        unit.imports.removeIf { !it.isStatic && it.nameAsString == "net.minecraft.client.model.AgeableListModel" }
                    }
                }
                annotation.remove()
                method.addMarkerAnnotation("org.spongepowered.asm.mixin.Unique")
                val bridgeName = freshMethodName(type, "modporter\$setupAnim_${method.nameAsString}")
                type.addMember(StaticJavaParser.parseBodyDeclaration(
                    "@org.spongepowered.asm.mixin.injection.Inject(" +
                        "method = \"setupAnim($targetStateDesc)V\", " +
                        "at = @org.spongepowered.asm.mixin.injection.At(\"$point\")$options)" +
                        "private void $bridgeName(" +
                        "$targetStateType modporterState, " +
                        "org.spongepowered.asm.mixin.injection.callback.CallbackInfo modporterCi) { " +
                        "net.minecraft.world.entity.LivingEntity modporterLiving = modporterState.getRenderData($helperExpr.ENTITY_KEY); " +
                        "if (!(modporterLiving instanceof $rawEntityType)) return; " +
                        "this.${method.nameAsString}(($castEntityType) modporterLiving, " +
                        "modporterState.walkAnimationPos, modporterState.walkAnimationSpeed, " +
                        "modporterState.ageInTicks, modporterState.yRot, modporterState.xRot, modporterCi$frameArgument); }"
                ))
            }
        }
    }

    /** The old vanilla model declared a private ear part; the native 26.1.2 player-model hierarchy has no such slot. */
    private fun planRemovedPlayerModelEar(unit: CompilationUnit, type: ClassOrInterfaceDeclaration) {
        val candidates = type.fields.filter { field ->
            field.variables.any { it.nameAsString == "ear" } && field.annotations.any { qualified(it) == SHADOW }
        }
        if (candidates.isEmpty()) return

        val where = type.fullyQualifiedName.orElse(type.nameAsString)
        val targetHierarchy = Neo2612AccessTransformers.targetHierarchy(TARGET_PLAYER_MODEL)
        // If the pinned SDK provides the slot, this rule must not drop it.
        if (targetHierarchy.any { Neo2612AccessTransformers.targetMembers('F', it, "ear").isNotEmpty() }) return
        val field = candidates.singleOrNull()
        require(field != null && field.variables.size == 1 && field.variables.single().initializer.isEmpty &&
            field.isPrivate && !field.isStatic && field.annotations.size == 2 &&
            field.annotations.all { it.isMarkerAnnotationExpr } &&
            field.annotations.map(::qualified).toSet() == setOf(SHADOW, FINAL_MIXIN) &&
            runCatching { field.elementType.resolve().describe() }.getOrNull() == MODEL_PART &&
            unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { sourceType ->
                sourceType.nameAsString == "PlayerModel" && runCatching {
                    val owner = sourceType.resolve().asReferenceType().typeDeclaration.orElseThrow()
                    owner.qualifiedName == PLAYER_MODEL && owner.allFields.any {
                        it.name == "ear" && it.declaringType().qualifiedName == PLAYER_MODEL &&
                            !it.isStatic && it.type.describe() == MODEL_PART
                    }
                }.getOrDefault(false)
            }) {
            "Cannot discard unfamiliar @Shadow $where#ear without a 26.1.2 player-model slot"
        }
        // Fail closed on even an ambiguous identifier or reflection string anywhere in the project's Java.
        val earWord = Regex("""(?<![\p{javaJavaIdentifierPart}])ear(?![\p{javaJavaIdentifierPart}])""")
        require(units.none { source ->
            source.findAll(NameExpr::class.java).any { it.nameAsString == "ear" } ||
                source.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "ear" } ||
                source.findAll(StringLiteralExpr::class.java).any { earWord.containsMatchIn(it.asString()) } ||
                source.imports.any { it.isStatic && it.nameAsString.endsWith(".ear") } ||
                source.findAll(MethodCallExpr::class.java).any { it.nameAsString in FIELD_REFLECTION_METHODS } ||
                source.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java)
                    .any { it.identifier in FIELD_REFLECTION_METHODS }
        }) { "Cannot discard referenced @Shadow $where#ear without a 26.1.2 player-model slot" }

        notes += ReportNote("Unused player model ear shadow retired",
            "$where#ear names no field in the 26.1.2 player-model hierarchy and has no project Java references.")
        add(unit) { field.remove() }
    }

    private fun planPlayerSetupRotations(unit: CompilationUnit, type: ClassOrInterfaceDeclaration) {
        val hasHandInjectors = type.methods.any { m ->
            m.annotations.any { ann ->
                qualified(ann) == INJECT && injectTargets(ann).any { t ->
                    t.substringBefore('(') in setOf("renderRightHand", "renderLeftHand", "renderHand")
                }
            }
        }
        if (hasHandInjectors) return
        val legacyDescriptor = Regex("""setupRotations\(L[^;]+;Lcom/mojang/blaze3d/vertex/PoseStack;FFF+F?\)V""")
        fun sourceHook(selector: String): Boolean {
            val normalized = memberSelector(PLAYER_RENDERER, selector)
            return normalized == "setupRotations" || normalized == "setupRotations*" || legacyDescriptor.matches(normalized)
        }

        val matches = mutableListOf<Triple<MethodDeclaration, AnnotationExpr, String>>()
        for (method in type.methods) {
            for (annotation in method.annotations) {
                if (qualified(annotation) != INJECT) continue
                val targets = injectTargets(annotation)
                if (targets.none(::sourceHook)) continue
                val where = "${type.nameAsString}#${method.nameAsString}"
                require(targets.all(::sourceHook)) { "@Inject $where mixes setupRotations with another target" }
                retainedInjectionOptions(annotation, where)
                val point = atPoint(annotation, where)
                val paramTypes = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
                val validArity6 = method.parameters.size == 6 &&
                    paramTypes.subList(1, 5) == listOf(POSE_STACK, "float", "float", "float") &&
                    paramTypes[5] == CALLBACK_INFO
                val validArity7 = method.parameters.size == 7 &&
                    paramTypes.subList(1, 6) == listOf(POSE_STACK, "float", "float", "float", "float") &&
                    paramTypes[6] == CALLBACK_INFO
                require(!method.isStatic && method.type.isVoidType && method.body.isPresent &&
                    (validArity6 || validArity7) && paramTypes[0] != null) {
                    "@Inject $where on 1.21.1 PlayerRenderer#setupRotations needs (entity, PoseStack, float, float, float[, float], CallbackInfo)"
                }
                val firstParamType = method.getParameter(0).type
                val resolvedFirst = runCatching { firstParamType.resolve() }.getOrNull()
                val isLiving = resolvedFirst != null && resolvedFirst.isReferenceType && resolvedFirst.asReferenceType().let { ref ->
                    ref.qualifiedName == LIVING_ENTITY || ref.allAncestors.any { it.qualifiedName == LIVING_ENTITY }
                }
                require(isLiving) {
                    "@Inject $where on 1.21.1 PlayerRenderer#setupRotations requires a LivingEntity-assignable entity parameter: ${firstParamType.asString()}"
                }
                matches += Triple(method, annotation, point)
            }
        }
        if (matches.isEmpty()) return

        val whereType = type.fullyQualifiedName.orElse(type.nameAsString)
        val framePartialTick = Neo2612AccessTransformers.targetHierarchy(AVATAR_RENDER_STATE)
            .flatMap { owner -> Neo2612AccessTransformers.targetMembers('F', owner, "partialTick").map { owner to it } }
            .singleOrNull()
        require(framePartialTick != null && framePartialTick.first == ENTITY_RENDER_STATE &&
            framePartialTick.second.let { it.descriptor == "F" && it.access == "public" }) {
            "@Inject $whereType#setupRotations requires the 26.1.2 public float EntityRenderState.partialTick"
        }
        require(supportOwner != null && modId != null) {
            "PlayerRenderer#setupRotations mixin transport needs a mod id and support package: $whereType"
        }
        setupAnimUsed = true
        val helperExpr = setupAnimHelper
        val mixinAnnotation = type.annotations.single { qualified(it) == MIXIN }
        val sourceTarget = values(member(mixinAnnotation, "value")).singleOrNull() as? ClassExpr
        require(sourceTarget != null && runCatching { sourceTarget.type.resolve().describe() }.getOrNull() == PLAYER_RENDERER &&
            values(member(mixinAnnotation, "targets")).isEmpty()) {
            "$whereType#setupRotations needs one literal source PlayerRenderer mixin target"
        }
        val retargeted = mixinAnnotation.clone()
        val targetLiteral = values(member(retargeted, "value")).single() as ClassExpr
        targetLiteral.setType(StaticJavaParser.parseClassOrInterfaceType(AVATAR_RENDERER))
        val printedTarget = retargeted.toString()
        val methodUsesSuper = type.methods.any { m -> m.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java).isNotEmpty() }
        val dropExtendsAndCtor = !methodUsesSuper &&
            type.extendedTypes.any { it.nameAsString == "LivingEntityRenderer" } &&
            type.constructors.all { c -> c.body.statements.all { it is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt } }

        add(unit) {
            // A change within the class literal does not update the 3.28.2 lexical printer; replace the full annotation.
            check(mixinAnnotation.replace(StaticJavaParser.parseAnnotation(printedTarget))) {
                "Cannot reprint the validated AvatarRenderer mixin target: $whereType"
            }
            if (dropExtendsAndCtor) {
                type.constructors.toList().forEach { it.remove() }
                type.extendedTypes.removeIf { it.nameAsString == "LivingEntityRenderer" }
            }
        }

        for ((method, annotation, point) in matches) {
            val where = "${type.nameAsString}#${method.nameAsString}"
            val rawEntityType = method.getParameter(0).type.resolve().erasure().describe()
            val castEntityType = method.getParameter(0).type.asString()
            val hasScale = method.parameters.size == 7
            notes += ReportNote(
                "PlayerRenderer setupRotations retargeted",
                "$where: 1.21.1 PlayerRenderer#setupRotations migrates to AvatarRenderer#setupRotations(AvatarRenderState, PoseStack, float, float)V."
            )
            val options = retainedInjectionOptions(annotation, where)
            add(unit) {
                annotation.remove()
                method.addMarkerAnnotation("org.spongepowered.asm.mixin.Unique")
                val bridgeName = freshMethodName(type, "modporter\$setupRotations_${method.nameAsString}")
                val scaleArg = if (hasScale) ", modporterScale" else ""
                type.addMember(StaticJavaParser.parseBodyDeclaration(
                    "@org.spongepowered.asm.mixin.injection.Inject(" +
                        "method = \"setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V\", " +
                        "at = @org.spongepowered.asm.mixin.injection.At(\"$point\")$options)" +
                        "private void $bridgeName(" +
                        "$AVATAR_RENDER_STATE modporterState, " +
                        "$POSE_STACK modporterPose, " +
                        "float modporterBodyRot, " +
                        "float modporterScale, " +
                        "org.spongepowered.asm.mixin.injection.callback.CallbackInfo modporterCi) { " +
                        "net.minecraft.world.entity.LivingEntity modporterLiving = modporterState.getRenderData($helperExpr.ENTITY_KEY); " +
                        "if (!(modporterLiving instanceof $rawEntityType)) return; " +
                        "this.${method.nameAsString}(($castEntityType) modporterLiving, modporterPose, modporterState.ageInTicks, modporterBodyRot, " +
                        "modporterState.partialTick$scaleArg, modporterCi); }"
                ))
                unit.imports.removeIf { imp ->
                    !imp.isStatic && imp.nameAsString in setOf(
                        PLAYER_RENDERER, PLAYER_MODEL, LIVING_ENTITY_RENDERER, ENTITY_RENDERER_PROVIDER
                    ) && unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { cit ->
                        cit.nameAsString == imp.nameAsString.substringAfterLast('.')
                    } && unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).none { ne ->
                        ne.nameAsString == imp.nameAsString.substringAfterLast('.')
                    }
                }
            }
        }
    }

    /** A default-priority, deny-only source hook independent of its legacy renderer receiver. */
    private fun planLivingNameVisibility(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, mixin: AnnotationExpr) {
        val sourceDesc = "shouldShowName(Lnet/minecraft/world/entity/LivingEntity;)Z"
        val candidates = type.methods.flatMap { method -> method.annotations.filter { annotation ->
            qualified(annotation) == INJECT && injectTargets(annotation).map { memberSelector(LIVING_ENTITY_RENDERER, it) }
                .any { it in setOf("shouldShowName", "shouldShowName*", sourceDesc) }
        }.map { method to it } }
        if (candidates.isEmpty()) return
        val fqn = type.fullyQualifiedName.orElseThrow()
        fun demand(ok: Boolean, message: String) = require(ok) { "$fqn#shouldShowName: $message" }
        demand(type.isPublic && type.isAbstract && !type.isInterface && candidates.size == 1 &&
            unit.types.singleOrNull() === type && type.annotations.singleOrNull() === mixin &&
            type.methods.size == 1 && type.constructors.size == 1 && type.members.size == 2,
            "the old mixin has other responsibilities")
        val sourceOwner = (values(member(mixin, "value")).singleOrNull() as? ClassExpr)?.type
        demand(runCatching { sourceOwner?.resolve()?.describe() }.getOrNull() == LIVING_ENTITY_RENDERER &&
            values(member(mixin, "targets")).isEmpty() &&
            ((mixin as? NormalAnnotationExpr)?.pairs?.all { it.nameAsString == "value" } ?: true),
            "the source must target a single default-priority LivingEntityRenderer")
        val ctor = type.constructors.single()
        val ctx = ctor.parameters.singleOrNull()
        val forwarding = ctor.body.statements.singleOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
        val argument = forwarding?.arguments?.singleOrNull() as? NameExpr
        demand(type.extendedTypes.singleOrNull()?.nameAsString == "EntityRenderer" &&
            type.implementedTypes.singleOrNull()?.nameAsString == "RenderLayerParent" &&
            ctx?.type?.asString() == "EntityRendererProvider.Context" && forwarding != null && !forwarding.isThis &&
            argument != null && runCatching { argument.resolve().toAst().orElse(null) === ctx }.getOrDefault(false) &&
            ctor.annotations.isEmpty() && ctor.thrownExceptions.isEmpty(), "constructor is not a pure legacy renderer forwarding shell")
        val (original, inject) = candidates.single()
        val options = (inject as? NormalAnnotationExpr)?.pairs.orEmpty()
        demand(original.annotations.singleOrNull() === inject && original.parameters.size == 2 && !original.isStatic &&
            original.type.isVoidType && original.body.isPresent && original.thrownExceptions.isEmpty() &&
            original.typeParameters.isEmpty() && original.parameters.all { it.annotations.isEmpty() && !it.isVarArgs } &&
            options.map { it.nameAsString }.toSet() == setOf("method", "at", "cancellable") &&
            (member(inject, "cancellable") as? com.github.javaparser.ast.expr.BooleanLiteralExpr)?.value == true &&
            injectTargets(inject).map { memberSelector(LIVING_ENTITY_RENDERER, it) }.singleOrNull() == sourceDesc &&
            atPoint(inject, fqn) == "HEAD", "only the exact, default cancellable HEAD is supported")
        val entity = original.getParameter(0)
        val callback = original.getParameter(1)
        val entityType = runCatching { entity.type.resolve().erasure().describe() }.getOrNull()
        val callbackType = runCatching { callback.type.resolve().describe() }.getOrNull()
        demand(entityType == LIVING_ENTITY && callbackType == "$CALLBACK_INFO_RETURNABLE<java.lang.Boolean>",
            "source callback signature does not bind LivingEntity and CallbackInfoReturnable<Boolean>")
        val body = original.body.orElseThrow()
        demand(body.findAll(ThisExpr::class.java).isEmpty() &&
            body.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java).isEmpty() &&
            body.findAll(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty() &&
            body.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).isEmpty() &&
            body.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).isEmpty() &&
            body.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                .none { bound -> type.typeParameters.any { it.nameAsString == bound.nameAsString } } &&
            body.findAll(MethodCallExpr::class.java).all { it.scope.isPresent },
            "the veto body depends on a receiver, captures, or erased generic")
        val locals = body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString }.toSet()
        demand(body.findAll(NameExpr::class.java).all { name ->
            if (name.nameAsString in locals || name.nameAsString in setOf(entity.nameAsString, callback.nameAsString)) {
                val declaration = runCatching { name.resolve().toAst().orElse(null) }.getOrNull()
                declaration === entity || declaration === callback ||
                    declaration is com.github.javaparser.ast.expr.VariableDeclarationExpr && body.isAncestorOf(declaration)
            } else {
                val call = name.parentNode.orElse(null) as? MethodCallExpr
                val import = unit.imports.singleOrNull { imp ->
                    !imp.isStatic && !imp.isAsterisk && imp.nameAsString.substringAfterLast('.') == name.nameAsString
                }
                import != null && call != null && call.scope.orElse(null) === name && runCatching {
                    val method = call.resolve()
                    method.isStatic && method.declaringType().qualifiedName == import.nameAsString
                }.getOrDefault(false)
            }
        }, "the veto would read a legacy instance member or an unbound receiver")
        val callbackUses = body.findAll(NameExpr::class.java).filter { it.nameAsString == callback.nameAsString }
        demand(callbackUses.isNotEmpty() && callbackUses.all { use ->
            val call = use.parentNode.orElse(null) as? MethodCallExpr
            val literal = call?.arguments?.singleOrNull() as? com.github.javaparser.ast.expr.BooleanLiteralExpr
            call != null && call.scope.orElse(null) === use && call.nameAsString == "setReturnValue" &&
                literal?.value == false && runCatching { use.resolve().toAst().orElse(null) === callback }.getOrDefault(false)
        }, "the callback may only set the literal false and cannot escape")
        val simpleName = type.nameAsString
        demand(units.none { candidate ->
            candidate.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { it.nameAsString == simpleName } ||
                candidate.findAll(NameExpr::class.java).any { it.nameAsString == simpleName } ||
                candidate.findAll(StringLiteralExpr::class.java).any { it.asString() in setOf(fqn, simpleName) } ||
                candidate.imports.any { it.nameAsString == fqn || it.nameAsString.startsWith("$fqn.") }
        }, "the former mixin has an outside source reference")
        fun bound(owner: String, argument: String) = Neo2612AccessTransformers.targetMembers('M', owner, "shouldShowName")
            .any { it.descriptor == "(L${argument.replace('.', '/')};D)Z" && it.access == "protected" }
        demand(bound(LIVING_ENTITY_RENDERER, LIVING_ENTITY) && bound(AVATAR_RENDERER, AVATAR),
            "exact target renderer signatures could not be verified")
        demand(mixins.retireMainRegistration(project, fqn), "the old mixin is not registered in the main project")
        demand(supportOwner != null && modId != null, "a generated support owner is required")
        demand(!livingNameVisibilityPlanned, "multiple LivingEntityRenderer nameplate mixins require an exact inter-handler ordering proof")
        demand(units.none { it.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { decl -> decl.nameAsString == "LegacyLivingNameVisibilityVeto" } },
            "generated helper name is already present")
        val samePackageImports = linkedSetOf<String>()
        val unitPkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        for (ref in body.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)) {
            if (ref.scope.isPresent) continue
            val resolved = runCatching { ref.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            if (resolved.packageName == unitPkg && resolved.packageName.isNotEmpty() && resolved.qualifiedName != fqn) {
                demand(resolved is com.github.javaparser.resolution.declarations.ResolvedClassDeclaration && resolved.accessSpecifier() == com.github.javaparser.ast.AccessSpecifier.PUBLIC ||
                    resolved is com.github.javaparser.resolution.declarations.ResolvedInterfaceDeclaration && resolved.accessSpecifier() == com.github.javaparser.ast.AccessSpecifier.PUBLIC,
                    "the veto references a non-public type in the mixin package: ${resolved.qualifiedName}")
                samePackageImports += "import ${resolved.qualifiedName};"
            }
        }
        livingNameVisibilityPlanned = true

        val supportPkg = setupAnimPkg
        val helperOwner = "$supportPkg.LegacyLivingNameVisibilityVeto"
        val helper = "$helperOwner.${original.nameAsString}"
        fun addBridge(owner: String, bridge: String, argument: String, sourceSha: String, inner: Boolean) {
            val guard = if (inner) "if ((Object) this instanceof $AVATAR_RENDERER<?>) return;" else ""
            val target = "shouldShowName(L${argument.replace('.', '/')};D)Z"
            val source = """
                // SPDX-License-Identifier: Apache-2.0
                package @PACKAGE@;

                @org.spongepowered.asm.mixin.Mixin($owner.class)
                public abstract class $bridge {
                    @org.spongepowered.asm.mixin.injection.Inject(method = "$target",
                        at = @org.spongepowered.asm.mixin.injection.At("HEAD"), cancellable = true, require = 1)
                    private void modporter${'$'}vetoName($argument entity, double distance,
                        $CALLBACK_INFO_RETURNABLE<Boolean> callback) {
                        $guard
                        $helper(entity, callback);
                    }
                }
            """.trimIndent()
            mixins.register(project, Neo2612GeneratedMixins.Mixin(bridge, source, owner, owner.replace('.', '/') + ".java",
                sourceSha, Neo2612GeneratedMixins.Side.CLIENT, family = "legacy LivingEntityRenderer nameplate veto"))
        }
        addBridge(LIVING_ENTITY_RENDERER, "LegacyLivingNameVisibilityMixin", LIVING_ENTITY, LIVING_ENTITY_RENDERER_SHA256, true)
        addBridge(AVATAR_RENDERER, "LegacyAvatarNameVisibilityMixin", AVATAR, AVATAR_RENDERER_SHA256, false)
        notes += ReportNote("Living renderer nameplate veto retargeted",
            "$fqn: original literal-false veto runs once at the avatar or non-avatar living name decision. " +
                "An explicit NeoForge CanRender value still bypasses the decision.")
        add(unit) {
            val latestBody = body.toString()
            val usedNames = body.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).map { it.identifier }.toSet()
            val retiredImports = setOf(MIXIN, INJECT, "org.spongepowered.asm.mixin.injection.At", LIVING_ENTITY_RENDERER,
                "net.minecraft.client.renderer.entity.EntityRenderer", "net.minecraft.client.renderer.entity.EntityRendererProvider",
                "net.minecraft.client.renderer.entity.RenderLayerParent", "net.minecraft.client.model.EntityModel", LIVING_ENTITY)
            val helperImports = (unit.imports.filter { imp ->
                !imp.isAsterisk && imp.nameAsString !in retiredImports &&
                    imp.nameAsString.substringAfterLast('.') in usedNames
            }.map { it.toString().trim() } + samePackageImports).distinct()
            val helperSource = buildString {
                appendLine("// SPDX-License-Identifier: Apache-2.0")
                appendLine("package $supportPkg;")
                helperImports.forEach { appendLine(it) }
                appendLine("public final class LegacyLivingNameVisibilityVeto {")
                appendLine("    private LegacyLivingNameVisibilityVeto() {}")
                appendLine("    public static void ${original.nameAsString}($LIVING_ENTITY ${entity.nameAsString}, $CALLBACK_INFO_RETURNABLE<Boolean> ${callback.nameAsString}) $latestBody")
                appendLine("}")
            }
            extractedHelpers[project.resolve("src/main/java/${supportPkg.replace('.', '/')}/LegacyLivingNameVisibilityVeto.java")] = helperSource
            check(mixin.remove())
            check(inject.remove())
            check(ctor.remove())
            check(original.remove())
            type.extendedTypes.clear()
            type.implementedTypes.clear()
            type.typeParameters.clear()
            type.setModifiers(com.github.javaparser.ast.Modifier.Keyword.PUBLIC, com.github.javaparser.ast.Modifier.Keyword.FINAL)
            type.addMember(StaticJavaParser.parseBodyDeclaration("private $simpleName() {}"))
            unit.imports.clear()
        }
    }

    /**
     * 1.21.1 Player#jumpFromGround called LivingEntity then awarded the jump statistic and exhausted food.
     * In .126 the equivalent outer work belongs to ServerPlayer; all other Player receivers enter LivingEntity.
     * Thus a cancellation must happen before the new outer server method and only once on either route.
     */
    private fun planPlayerJump(unit: CompilationUnit, type: ClassOrInterfaceDeclaration) {
        fun legacyJump(s: String) = memberSelector(PLAYER, s) in setOf("jumpFromGround", "jumpFromGround()V")
        val hooks = type.methods.flatMap { method ->
            method.annotations.filter { qualified(it) == INJECT && injectTargets(it).any(::legacyJump) }.map { method to it }
        }
        if (hooks.isEmpty()) return
        val fqn = type.fullyQualifiedName.orElseThrow()
        fun demand(ok: Boolean, why: String) = require(ok) { "$fqn#jumpFromGround: $why" }
        demand(hooks.size == 1 && unit.types.singleOrNull() === type && type.isPublic && type.isAbstract &&
            type.annotations.size == 1 && type.fields.isEmpty() && type.extendedTypes.size == 1 &&
            type.implementedTypes.isEmpty() && type.typeParameters.isEmpty(), "expected a single unrelated-hook-compatible Player mixin")
        val mixin = type.annotations.single()
        val target = (values(member(mixin, "value")).singleOrNull() as? ClassExpr)?.type
        demand(qualified(mixin) == MIXIN && runCatching { target?.resolve()?.describe() }.getOrNull() == PLAYER &&
            values(member(mixin, "targets")).isEmpty() && ((mixin as? NormalAnnotationExpr)?.pairs?.all { it.nameAsString == "value" } ?: true),
            "mixed or overridden-priority mixin targets need separate transport")
        // Keep the original Player mixin and its other handlers. Update only its constructor shell.
        val superType = type.extendedTypes.single()
        val ctor = type.constructors.singleOrNull()
        val forward = ctor?.body?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
        demand(runCatching { superType.resolve().describe() }.getOrNull() == LIVING_ENTITY &&
            ctor != null && ctor.parameters.size == 2 && forward != null && !forward.isThis &&
            forward.arguments.size == 2 && forward.arguments.zip(ctor.parameters).all { (arg, param) ->
                arg is NameExpr && runCatching { arg.resolve().toAst().orElse(null) === param }.getOrDefault(false)
            } && type.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java).isEmpty(),
            "legacy superclass needs more than a pure constructor rebind")
        val modelConstructor = "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/Level;)V"
        demand(Neo2612AccessTransformers.targetHierarchy(PLAYER).contains(AVATAR) &&
            Neo2612AccessTransformers.targetMembers('M', AVATAR, "<init>").any { it.descriptor == modelConstructor &&
                it.access in setOf("public", "protected") }, "target Player superclass constructor could not be proved")
        val (method, injection) = hooks.single()
        val options = (injection as? NormalAnnotationExpr)?.pairs.orEmpty()
        val callback = method.parameters.singleOrNull()
        demand(!method.isStatic && method.type.isVoidType && method.body.isPresent && method.typeParameters.isEmpty() &&
            method.annotations.singleOrNull() === injection && method.thrownExceptions.isEmpty() &&
            callback != null && runCatching { callback.type.resolve().describe() }.getOrNull() == CALLBACK_INFO &&
            options.map { it.nameAsString }.toSet() == setOf("method", "at", "cancellable") &&
            (member(injection, "cancellable") as? com.github.javaparser.ast.expr.BooleanLiteralExpr)?.value == true &&
            injectTargets(injection).singleOrNull()?.let(::legacyJump) == true && atPoint(injection, fqn) == "HEAD",
            "only the default-priority cancellable source HEAD is supported")
        val ci = requireNotNull(callback)
        val body = method.body.orElseThrow()
        val self = body.findAll(ThisExpr::class.java).singleOrNull()
        val upcast = self?.parentNode?.orElse(null) as? com.github.javaparser.ast.expr.CastExpr
        val downcast = upcast?.parentNode?.orElse(null) as? com.github.javaparser.ast.expr.CastExpr
        demand(self != null && self.typeName.isEmpty && upcast != null && downcast != null &&
            runCatching { upcast.type.resolve().describe() }.getOrNull() == "java.lang.Object" &&
            runCatching { downcast.type.resolve().describe() }.getOrNull() == PLAYER &&
            body.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java).isEmpty() &&
            body.findAll(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty() &&
            body.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).isEmpty() &&
            body.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).isEmpty(),
            "the only legacy receiver escape may be the native Player self-cast")
        val selfCast = requireNotNull(downcast)
        val receiverName = "modporterJumpPlayer"
        demand(body.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).none { it.identifier == receiverName },
            "the transported Player receiver name is already used")
        val locals = body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString }.toSet()
        demand(body.findAll(NameExpr::class.java).all { name ->
            if (name.nameAsString in locals + ci.nameAsString) {
                val declaration = runCatching { name.resolve().toAst().orElse(null) }.getOrNull()
                declaration === ci || declaration is com.github.javaparser.ast.expr.VariableDeclarationExpr && body.isAncestorOf(declaration)
            } else {
                val call = name.parentNode.orElse(null) as? MethodCallExpr
                val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == name.nameAsString }
                call != null && call.scope.orElse(null) === name && imported != null && runCatching {
                    val bound = call.resolve()
                    bound.isStatic && bound.declaringType().qualifiedName == imported.nameAsString
                }.getOrDefault(false)
            }
        } && body.findAll(MethodCallExpr::class.java).all { it.scope.isPresent }, "veto reads a legacy receiver or unresolved declaration")
        val callbacks = body.findAll(NameExpr::class.java).filter { it.nameAsString == ci.nameAsString }
        demand(callbacks.isNotEmpty() && callbacks.all { use ->
            val candidate = use.parentNode.orElse(null) as? MethodCallExpr
            candidate != null && candidate.scope.orElse(null) === use && candidate.nameAsString == "cancel" && candidate.arguments.isEmpty() &&
                runCatching { use.resolve().toAst().orElse(null) === ci }.getOrDefault(false)
        }, "the callback may only execute cancel(), never otherwise escape or observe it")
        val helper = "modporter${'$'}legacyJumpVeto"
        demand(units.none { it.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { decl -> decl.nameAsString == "LegacyPlayerJumpVeto" } },
            "generated helper name is already present")
        demand(supportOwner != null && modId != null, "a generated support owner is required")
        val supportPkg = "com.modporter.generated.${requireNotNull(supportOwner)}.v2612.entity"
        val helperOwner = "$supportPkg.LegacyPlayerJumpVeto"
        val matchingMethod = "jumpFromGround()V"
        fun present(owner: String) = Neo2612AccessTransformers.targetMembers('M', owner, "jumpFromGround")
            .any { it.descriptor == "()V" && it.access == "public" }
        demand(!present(PLAYER) && !present(AVATAR) && present(LIVING_ENTITY) && present(SERVER_PLAYER),
            "exact target jump split not bound")
        demand(!playerJumpPlanned, "multiple Player jump mixins require an exact inter-handler ordering proof")
        playerJumpPlanned = true
        fun register(owner: String, mixinName: String, guard: String, sha: String) {
            val source = """
                // SPDX-License-Identifier: Apache-2.0
                package @PACKAGE@;
                @org.spongepowered.asm.mixin.Mixin($owner.class)
                public abstract class $mixinName {
                    @org.spongepowered.asm.mixin.injection.Inject(method = "$matchingMethod",
                        at = @org.spongepowered.asm.mixin.injection.At("HEAD"), cancellable = true, require = 1)
                    private void modporter${'$'}playerJump($CALLBACK_INFO callback) {
                        $guard
                        $helperOwner.$helper(player, callback);
                    }
                }
            """.trimIndent()
            mixins.register(project, Neo2612GeneratedMixins.Mixin(mixinName, source, owner, owner.replace('.', '/') + ".java",
                sha, Neo2612GeneratedMixins.Side.COMMON, family = "legacy Player jump cancellation"))
        }
        register(LIVING_ENTITY, "LegacyLivingPlayerJumpMixin",
            "if (!((Object) this instanceof $PLAYER player) || player instanceof $SERVER_PLAYER) return;", LIVING_ENTITY_SHA256)
        register(SERVER_PLAYER, "LegacyServerPlayerJumpMixin", "$PLAYER player = ($PLAYER) (Object) this;", SERVER_PLAYER_SHA256)
        notes += ReportNote("Legacy Player jump retargeted",
            "$fqn: original hook runs before motion on the inherited route, and before motion, stat and exhaustion on ServerPlayer. " +
                "The inner Living hook is skipped for ServerPlayer.")
        add(unit) {
            check(superType.replace(StaticJavaParser.parseClassOrInterfaceType(AVATAR)))
            check(selfCast.replace(NameExpr(receiverName)))
            val latest = body.toString()
            val imports = unit.imports.filter {
                !it.isAsterisk && !it.isStatic && body.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
                    .any { use -> use.identifier == it.nameAsString.substringAfterLast('.') }
            }.map { it.toString().trim() }
            val helperSource = buildString {
                appendLine("// SPDX-License-Identifier: Apache-2.0")
                appendLine("package $supportPkg;")
                imports.forEach { appendLine(it) }
                appendLine("public final class LegacyPlayerJumpVeto {")
                appendLine("    private LegacyPlayerJumpVeto() {}")
                appendLine("    public static void $helper($PLAYER $receiverName, $CALLBACK_INFO ${ci.nameAsString}) $latest")
                appendLine("}")
            }
            extractedHelpers[project.resolve("src/main/java/${supportPkg.replace('.', '/')}/LegacyPlayerJumpVeto.java")] = helperSource
            check(method.remove())
        }
    }

    private fun freshMethodName(type: ClassOrInterfaceDeclaration, base: String): String {
        val existing = type.methods.map { it.nameAsString }.toSet()
        if (base !in existing) return base
        var i = 1
        while ("${base}_$i" in existing) i++
        return "${base}_$i"
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun generated(): Map<Path, String> = buildMap {
        putAll(extractedHelpers)
        if (fluidUsed) {
            put(
                project.resolve("src/main/java/${fluidPkg.replace('.', '/')}/LegacyEntityFluidInteractionAccess.java"),
                resource("LegacyEntityFluidInteractionAccess.java.template").replace("@PACKAGE@", fluidPkg)
            )
            put(
                project.resolve("src/main/java/${fluidPkg.replace('.', '/')}/LegacyEntityFluidInteraction.java"),
                resource("LegacyEntityFluidInteraction.java.template").replace("@PACKAGE@", fluidPkg)
            )
        }
        if (baseTickLavaUsed) {
            put(
                project.resolve("src/main/java/${fluidPkg.replace('.', '/')}/LegacyEntityBaseTickLavaAccess.java"),
                resource("LegacyEntityBaseTickLavaAccess.java.template").replace("@PACKAGE@", fluidPkg)
            )
        }
        if (setupAnimUsed) {
            put(
                project.resolve("src/main/java/${setupAnimPkg.replace('.', '/')}/LegacyHumanoidSetupAnim.java"),
                resource("LegacyHumanoidSetupAnim.java.template")
                    .replace("@PACKAGE@", setupAnimPkg)
                    .replace("@MODID@", requireNotNull(modId))
            )
        }
    }

    private fun overridesEntityLavaHurt(unit: CompilationUnit): Boolean =
        unit.findAll(ClassOrInterfaceDeclaration::class.java).any { type ->
            !type.isInterface &&
                type.annotations.none { it.nameAsString.substringAfterLast('.') == "Mixin" && qualified(it) == MIXIN } &&
                type.methods.any { !it.isStatic && it.nameAsString == "lavaHurt" && it.parameters.isEmpty() } &&
                runCatching { type.resolve().allAncestors.any { it.qualifiedName == ENTITY } }.getOrDefault(false)
        }

    fun notes(): List<ReportNote> = notes.toList()

    companion object {
        private const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
        private const val INJECT = "org.spongepowered.asm.mixin.injection.Inject"
        private const val SHADOW = "org.spongepowered.asm.mixin.Shadow"
        private const val FINAL_MIXIN = "org.spongepowered.asm.mixin.Final"
        private const val MODEL_PART = "net.minecraft.client.model.geom.ModelPart"
        private val FIELD_REFLECTION_METHODS = setOf("getDeclaredField", "getDeclaredFields", "getField", "getFields",
            "findVarHandle", "findStaticVarHandle", "findGetter", "findSetter", "findStaticGetter", "findStaticSetter")
        private const val CALLBACK_INFO_RETURNABLE = "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        private const val SERVER_PLAYER = "net.minecraft.server.level.ServerPlayer"
        /** SHA-256 of the .126 patched ServerPlayer.java, also pinned by Neo2612LegacyClock. */
        private const val SERVER_PLAYER_SHA256 = "844e9db374d792e6a832204419f25c92040a32ad62aa0b979b6c5568ea605955"
        private const val AVATAR = "net.minecraft.world.entity.Avatar"
        private const val CALLBACK_INFO = "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val LAVA_FLUID = "net.minecraft.world.level.material.LavaFluid"
        private const val LAVA_CAULDRON_BLOCK = "net.minecraft.world.level.block.LavaCauldronBlock"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val FLUID_TYPE = "net.neoforged.neoforge.fluids.FluidType"
        private const val HUMANOID_MODEL = "net.minecraft.client.model.HumanoidModel"
        private const val PLAYER_MODEL = "net.minecraft.client.model.PlayerModel"
        private const val TARGET_PLAYER_MODEL = "net.minecraft.client.model.player.PlayerModel"
        private const val PLAYER_RENDERER = "net.minecraft.client.renderer.entity.player.PlayerRenderer"
        /** sha256 of net/minecraft/client/renderer/entity/player/AvatarRenderer.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val AVATAR_RENDERER_SHA256 = "2cb94bed47c1d4ee83e4213e0adebab20eb0b61de031f91317f7183eaf66f7ee"
        private const val AVATAR_RENDERER = "net.minecraft.client.renderer.entity.player.AvatarRenderer"
        private const val AVATAR_RENDER_STATE = "net.minecraft.client.renderer.entity.state.AvatarRenderState"
        private const val ENTITY_RENDER_STATE = "net.minecraft.client.renderer.entity.state.EntityRenderState"
        private const val POSE_STACK = "com.mojang.blaze3d.vertex.PoseStack"
        private const val ENTITY_RENDERER_PROVIDER = "net.minecraft.client.renderer.entity.EntityRendererProvider"
        private const val ENTITY_FLUID_INTERACTION = "net.minecraft.world.entity.EntityFluidInteraction"
        private const val LIVING_ENTITY_RENDERER = "net.minecraft.client.renderer.entity.LivingEntityRenderer"
        /** sha256 of net/minecraft/world/entity/EntityFluidInteraction.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val ENTITY_FLUID_INTERACTION_SHA256 = "374c7f5a789a17e8e2a14577c51c3836678626984b917c1f10c97eeabfed2e76"
        /** sha256 of net/minecraft/world/entity/Entity.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val ENTITY_SHA256 = "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd"
        private const val LIVING_ENTITY_SHA256 = "5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357"
        /** sha256 of net/minecraft/world/level/material/LavaFluid.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val LAVA_FLUID_SHA256 = "7715476314b064e524bb1eba1199cc938736a85d8adbb89a099881bbeddaebf4"
        /** sha256 of net/minecraft/world/level/block/LavaCauldronBlock.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val LAVA_CAULDRON_BLOCK_SHA256 = "92d0582aac275ca500024cee80754ba6d1b900d11ba4f026918101cfb8349fa4"
        /** sha256 of net/minecraft/client/renderer/entity/LivingEntityRenderer.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val LIVING_ENTITY_RENDERER_SHA256 = "6a289c0a2fd141aeb726b3f0d8b2d5601eae7b9d9ed302cc0bbd28eb722feedc"
    }
}
