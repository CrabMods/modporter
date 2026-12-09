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
    units: List<CompilationUnit>,
    private val mixins: Neo2612GeneratedMixins,
    private val skipSkyhook: Boolean = false
) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val notes = linkedSetOf<ReportNote>()
    private var fluidUsed = false
    private var baseTickLavaUsed = false
    private var setupAnimUsed = false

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
        val ownerDesc = "L${owner.replace('.', '/')};"
        val legacyDescriptor = Regex("""setupAnim\(L[^;]+;FFFFF\)V""")
        fun legacyTarget(selector: String): Boolean {
            val target = selector.removePrefix(ownerDesc)
            return target == "setupAnim" || target == "setupAnim*" || legacyDescriptor.matches(target)
        }
        val matches = mutableListOf<Triple<MethodDeclaration, AnnotationExpr, String>>()
        for (method in type.methods) {
            for (annotation in method.annotations) {
                if (qualified(annotation) != INJECT) continue
                val targets = injectTargets(annotation)
                if (targets.none(::legacyTarget)) continue
                val where = "${type.nameAsString}#${method.nameAsString}"
                require(targets.all(::legacyTarget)) { "@Inject $where mixes setupAnim with another target" }
                require((annotation as? NormalAnnotationExpr)?.pairs.orEmpty().all { pair ->
                    pair.nameAsString in setOf("method", "value", "at", "cancellable", "require", "expect", "allow", "remap", "id", "order")
                }) { "@Inject $where has options that require separate setupAnim transport" }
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
            val retainedOptions = (annotation as? NormalAnnotationExpr)?.pairs.orEmpty()
                .filterNot { it.nameAsString in setOf("method", "value", "at") }
                .joinToString("") { ", $it" }
            add(unit) {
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
                        "at = @org.spongepowered.asm.mixin.injection.At(\"$point\")$retainedOptions)" +
                        "private void $bridgeName(" +
                        "$targetStateType modporterState, " +
                        "org.spongepowered.asm.mixin.injection.callback.CallbackInfo modporterCi) { " +
                        "net.minecraft.world.entity.LivingEntity modporterLiving = modporterState.getRenderData($helperExpr.ENTITY_KEY); " +
                        "if (!(modporterLiving instanceof $rawEntityType)) return; " +
                        "this.${method.nameAsString}(($castEntityType) modporterLiving, " +
                        "modporterState.walkAnimationPos, modporterState.walkAnimationSpeed, " +
                        "modporterState.ageInTicks, modporterState.yRot, modporterState.xRot, modporterCi); }"
                ))
            }
        }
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

        val matches = mutableListOf<Triple<MethodDeclaration, AnnotationExpr, String>>()
        for (method in type.methods) {
            for (annotation in method.annotations) {
                if (qualified(annotation) != INJECT) continue
                val targets = injectTargets(annotation)
                if (targets.none { t ->
                        t == "setupRotations" || t == "setupRotations*" || Regex("""setupRotations\(L[^;]+;Lcom/mojang/blaze3d/vertex/PoseStack;FFF+F?\)V""").matches(t)
                    }
                ) continue
                val where = "${type.nameAsString}#${method.nameAsString}"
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
        require(supportOwner != null && modId != null) {
            "PlayerRenderer#setupRotations mixin transport needs a mod id and support package: $whereType"
        }
        setupAnimUsed = true
        val helperExpr = setupAnimHelper
        val methodUsesSuper = type.methods.any { m -> m.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java).isNotEmpty() }
        val dropExtendsAndCtor = !methodUsesSuper &&
            type.extendedTypes.any { it.nameAsString == "LivingEntityRenderer" } &&
            type.constructors.all { c -> c.body.statements.all { it is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt } }

        for ((method, annotation, point) in matches) {
            val where = "${type.nameAsString}#${method.nameAsString}"
            val rawEntityType = method.getParameter(0).type.resolve().erasure().describe()
            val castEntityType = method.getParameter(0).type.asString()
            val hasScale = method.parameters.size == 7
            notes += ReportNote(
                "PlayerRenderer setupRotations retargeted",
                "$where: 1.21.1 PlayerRenderer#setupRotations migrates to AvatarRenderer#setupRotations(AvatarRenderState, PoseStack, float, float)V."
            )
            add(unit) {
                if (dropExtendsAndCtor) {
                    type.constructors.toList().forEach { it.remove() }
                    type.extendedTypes.removeIf { it.nameAsString == "LivingEntityRenderer" }
                }
                type.annotations.firstOrNull {
                    it.nameAsString.substringAfterLast('.') == "Mixin" && qualified(it) == MIXIN
                }?.let { mixinAnn ->
                    values(member(mixinAnn, "value")).filterIsInstance<ClassExpr>().forEach { cls ->
                        if (cls.type.asString().substringAfterLast('.') == "PlayerRenderer") {
                            cls.setType(StaticJavaParser.parseClassOrInterfaceType(AVATAR_RENDERER))
                        }
                    }
                }
                annotation.remove()
                method.addMarkerAnnotation("org.spongepowered.asm.mixin.Unique")
                val bridgeName = freshMethodName(type, "modporter\$setupRotations_${method.nameAsString}")
                val scaleArg = if (hasScale) ", modporterScale" else ""
                type.addMember(StaticJavaParser.parseBodyDeclaration(
                    "@org.spongepowered.asm.mixin.injection.Inject(" +
                        "method = \"setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V\", " +
                        "at = @org.spongepowered.asm.mixin.injection.At(\"$point\"))" +
                        "private void $bridgeName(" +
                        "$AVATAR_RENDER_STATE modporterState, " +
                        "$POSE_STACK modporterPose, " +
                        "float modporterBodyRot, " +
                        "float modporterScale, " +
                        "org.spongepowered.asm.mixin.injection.callback.CallbackInfo modporterCi) { " +
                        "net.minecraft.world.entity.LivingEntity modporterLiving = modporterState.getRenderData($helperExpr.ENTITY_KEY); " +
                        "if (!(modporterLiving instanceof $rawEntityType)) return; " +
                        "this.${method.nameAsString}(($castEntityType) modporterLiving, modporterPose, modporterState.ageInTicks, modporterBodyRot, " +
                        "net.minecraft.client.Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false)$scaleArg, modporterCi); }"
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

    private fun freshMethodName(type: ClassOrInterfaceDeclaration, base: String): String {
        val existing = type.methods.map { it.nameAsString }.toSet()
        if (base !in existing) return base
        var i = 1
        while ("${base}_$i" in existing) i++
        return "${base}_$i"
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun generated(): Map<Path, String> = buildMap {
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
        private const val AVATAR_RENDERER = "net.minecraft.client.renderer.entity.player.AvatarRenderer"
        private const val AVATAR_RENDER_STATE = "net.minecraft.client.renderer.entity.state.AvatarRenderState"
        private const val POSE_STACK = "com.mojang.blaze3d.vertex.PoseStack"
        private const val ENTITY_RENDERER_PROVIDER = "net.minecraft.client.renderer.entity.EntityRendererProvider"
        private const val ENTITY_FLUID_INTERACTION = "net.minecraft.world.entity.EntityFluidInteraction"
        private const val LIVING_ENTITY_RENDERER = "net.minecraft.client.renderer.entity.LivingEntityRenderer"
        /** sha256 of net/minecraft/world/entity/EntityFluidInteraction.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val ENTITY_FLUID_INTERACTION_SHA256 = "374c7f5a789a17e8e2a14577c51c3836678626984b917c1f10c97eeabfed2e76"
        /** sha256 of net/minecraft/world/entity/Entity.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val ENTITY_SHA256 = "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd"
        /** sha256 of net/minecraft/world/level/material/LavaFluid.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val LAVA_FLUID_SHA256 = "7715476314b064e524bb1eba1199cc938736a85d8adbb89a099881bbeddaebf4"
        /** sha256 of net/minecraft/world/level/block/LavaCauldronBlock.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val LAVA_CAULDRON_BLOCK_SHA256 = "92d0582aac275ca500024cee80754ba6d1b900d11ba4f026918101cfb8349fa4"
        /** sha256 of net/minecraft/client/renderer/entity/LivingEntityRenderer.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val LIVING_ENTITY_RENDERER_SHA256 = "6a289c0a2fd141aeb726b3f0d8b2d5601eae7b9d9ed302cc0bbd28eb722feedc"
    }
}
