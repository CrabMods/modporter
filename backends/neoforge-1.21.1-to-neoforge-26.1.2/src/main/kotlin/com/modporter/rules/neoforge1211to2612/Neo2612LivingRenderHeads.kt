// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Keeps the body of a 1.21.1 `LivingEntityRenderer#render` HEAD injector on the source mixin that owned it.
 *
 * The source mixin receives a per-mod callback interface, so applying that mixin adds both the interface and the
 * unchanged callback body to the concrete renderer class. A generated native mixin calls the callback at the real
 * 26.1.2 `LivingEntityRenderer#submit` HEAD only when the source mixin applied. The live entity comes from the
 * render-state modifier shared with [Neo2612EntityRendering], while the submit arguments provide the original partial
 * tick and pose stack directly.
 */
class Neo2612LivingRenderHeads(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val mixins: Neo2612GeneratedMixins,
    private val entityRendering: Neo2612EntityRendering
) {
    private enum class Point {
        HEAD,
        BEFORE_MODEL_RENDER,
        BEFORE_SETUP_ANIM,
        AFTER_SETUP_ANIM,
        RETURN,
        SETUP_ROTATIONS_RETURN
    }

    private data class Hook(
        val unit: CompilationUnit,
        val owner: ClassOrInterfaceDeclaration,
        val method: MethodDeclaration,
        val injection: AnnotationExpr,
        val point: Point,
        val stripLegacyShell: Boolean,
        val retypeEntityParam: Boolean
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val headers = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()
    private val activeHooks = mutableListOf<Hook>()
    private val modId by lazy { Neo2612Datagen().modId(project) }
    private val callbackPackage by lazy { "com.modporter.generated.$modId.v2612.client.entity" }
    private val callbackInterface by lazy { "$callbackPackage.LegacyLivingRenderHead" }
    private val callbackMethod by lazy { "modporter\$${javaIdentifier(modId)}\$livingRenderHead" }
    private fun callbackMethodFor(point: Point): String = when (point) {
        Point.HEAD, Point.BEFORE_MODEL_RENDER -> callbackMethod
        Point.BEFORE_SETUP_ANIM -> "modporter\$${javaIdentifier(modId)}\$livingRenderBeforeSetupAnim"
        Point.AFTER_SETUP_ANIM -> "modporter\$${javaIdentifier(modId)}\$livingRenderAfterSetupAnim"
        Point.RETURN -> "modporter\$${javaIdentifier(modId)}\$livingRenderReturn"
        Point.SETUP_ROTATIONS_RETURN -> "modporter\$${javaIdentifier(modId)}\$livingSetupRotationsReturn"
    }
    private val isSimpleSingleHead: Boolean
        get() = activeHooks.size == 1 && activeHooks.single().point in setOf(Point.HEAD, Point.BEFORE_MODEL_RENDER)
    val used: Boolean get() = actions.isNotEmpty()

    init {
        val hooks = mutableListOf<Hook>()
        for (unit in units) for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!livingRendererMixin(owner)) continue
            for (method in owner.methods) {
                val injections = method.annotations.filter { simpleName(it) == "Inject" }
                if (injections.isEmpty()) continue
                for (injection in injections) {
                    val selector = member(injection, "method")
                    val selectorNames = stringValues(selector)
                    val looksLikeLegacyRender = selectorNames?.any(::renderSelector) == true || legacyShape(method)
                    val looksLikeSetupRotations = selectorNames?.any(::setupRotationsSelector) == true && legacySetupRotationsShape(method)
                    if (!looksLikeLegacyRender && !looksLikeSetupRotations) continue
                    hooks += if (looksLikeSetupRotations && !looksLikeLegacyRender) {
                        validateSetupRotations(unit, owner, method, injection, selector)
                    } else {
                        validate(unit, owner, method, injection, selector)
                    }
                }
            }
        }
        val duplicatePoint = hooks.groupBy { it.point }.values.firstOrNull { it.size > 1 }
        require(duplicatePoint == null) {
            "Several LivingEntityRenderer render HEAD injectors need an explicit source order"
        }
        if (hooks.isNotEmpty()) {
            val headOrBeforeModel = hooks.filter { it.point in setOf(Point.HEAD, Point.BEFORE_MODEL_RENDER) }
            require(headOrBeforeModel.size <= 1) {
                "Several LivingEntityRenderer render HEAD injectors need an explicit source order"
            }
            prepareAll(hooks)
        }
    }

    private fun prepareAll(hooks: List<Hook>) {
        val generatedTypes = setOf(callbackInterface, "${mixins.packageName(project)}.$MIXIN_NAME")
        val collision = units.asSequence().flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java).asSequence() }
            .firstOrNull { it.fullyQualifiedName.orElse(null) in generatedTypes }
        require(collision == null) {
            "Generated living render HEAD type collides with source type ${collision!!.fullyQualifiedName.orElse(collision.nameAsString)}"
        }
        val seenOwners = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        for (hook in hooks) {
            val (unit, owner, method, _, point, _, _) = hook
            val methodName = callbackMethodFor(point)
            require(owner.methods.none { it !== method && it.nameAsString == methodName }) {
                "Living render HEAD callback method collides in ${owner.nameAsString}: $methodName"
            }
            if (seenOwners.add(owner)) {
                require(owner.implementedTypes.none { qualified(it) == callbackInterface }) {
                    "Living render HEAD callback interface is already implemented by ${owner.nameAsString}: $callbackInterface"
                }
            }
            rejectSourceCalls(unit, method)
        }
        activeHooks += hooks
        val simpleSingle = hooks.size == 1 && hooks.single().point in setOf(Point.HEAD, Point.BEFORE_MODEL_RENDER)
        if (simpleSingle) {
            val point = hooks.single().point
            if (point == Point.HEAD) {
                entityRendering.livingRenderHead(callbackInterface, callbackMethod)
            } else {
                entityRendering.livingRenderBeforeModel(callbackInterface, callbackMethod)
            }
        } else {
            entityRendering.armorWearer()
            hooks.singleOrNull { it.point == Point.HEAD }?.let {
                entityRendering.livingRenderHead(callbackInterface, callbackMethodFor(Point.HEAD))
            }
            hooks.singleOrNull { it.point == Point.BEFORE_MODEL_RENDER }?.let {
                entityRendering.livingRenderBeforeModel(callbackInterface, callbackMethodFor(Point.BEFORE_MODEL_RENDER))
            }
        }
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            MIXIN_NAME,
            if (simpleSingle) nativeMixin(hooks.single().point) else multiPointNativeMixin(hooks),
            LIVING_RENDERER,
            TARGET_SOURCE,
            TARGET_SOURCE_SHA256,
            side = Neo2612GeneratedMixins.Side.CLIENT,
            family = "1.21.1 LivingEntityRenderer render HEAD"
        ))
        val addedHeaderOwners = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        for (hook in hooks) {
            val (unit, owner, method, injection, point, stripLegacyShell, retypeEntityParam) = hook
            val targetName = callbackMethodFor(point)
            val addInterface = addedHeaderOwners.add(owner)
            if (addInterface) {
                headers.getOrPut(unit) { mutableListOf() } += owner
            }
            actions.getOrPut(unit) { mutableListOf() } += {
                if (stripLegacyShell && simpleSingle) {
                    owner.extendedTypes.clear()
                    owner.implementedTypes.clear()
                    owner.typeParameters.clear()
                    owner.constructors.toList().forEach { it.remove() }
                    val bodyText = method.body.orElseThrow().toString()
                    val otherTypeText = unit.types.filter { it !== owner }.joinToString("\n") { it.toString() }
                    val remainingText = bodyText + "\n" + otherTypeText
                    unit.imports.filter { imp ->
                        !imp.isStatic && !imp.isAsterisk && imp.nameAsString in setOf(
                            "net.minecraft.client.renderer.entity.EntityRenderer",
                            "net.minecraft.client.renderer.entity.EntityRendererProvider",
                            "net.minecraft.client.renderer.entity.RenderLayerParent",
                            "net.minecraft.client.model.EntityModel"
                        ) && !Regex("\\b${Regex.escape(imp.name.identifier)}\\b").containsMatchIn(remainingText)
                    }.forEach { it.remove() }
                }
                if (addInterface) {
                    owner.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(callbackInterface))
                }
                method.annotations.remove(injection)
                if (method.annotations.none { simpleName(it) == "Override" }) method.addMarkerAnnotation("Override")
                method.setName(targetName)
                method.setPrivate(false)
                method.setProtected(false)
                method.setPublic(true)
                if (retypeEntityParam) {
                    method.getParameter(0).setType(StaticJavaParser.parseType("net.minecraft.world.entity.LivingEntity"))
                }
                when (point) {
                    Point.HEAD, Point.BEFORE_MODEL_RENDER -> {
                        // Remove only the four proven-unused legacy injection arguments. The retained parameter and body nodes stay
                        // attached to the original method for the other migration families that have already planned against them.
                        listOf(6, 5, 4, 1).forEach { method.parameters.removeAt(it) }
                    }
                    Point.BEFORE_SETUP_ANIM, Point.AFTER_SETUP_ANIM, Point.RETURN, Point.SETUP_ROTATIONS_RETURN -> {
                        // Remove only the proven-unused CallbackInfo parameter.
                        method.parameters.removeAt(6)
                    }
                }
                val shadowModels = owner.fields.filter { f ->
                    f.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" } &&
                        f.elementType.asString().substringBefore('<').substringAfterLast('.') == "EntityModel"
                }.flatMap { it.variables }.map { it.nameAsString }.toSet()
                if (shadowModels.isNotEmpty()) {
                    method.body.ifPresent { body ->
                        for (nameExpr in body.findAll(NameExpr::class.java).toList()) {
                            if (nameExpr.nameAsString !in shadowModels) continue
                            val parent = nameExpr.parentNode.orElse(null)
                            val isArg = (parent is ObjectCreationExpr && parent.arguments.any { it === nameExpr }) ||
                                (parent is MethodCallExpr && parent.arguments.any { it === nameExpr })
                            if (!isArg) continue
                            val wrapped = StaticJavaParser.parseExpression<Expression>(
                                "$callbackPackage.LegacyEntityModel.fromRenderer(this, ${nameExpr.nameAsString})"
                            )
                            nameExpr.replace(wrapped)
                        }
                    }
                }
            }
        }
    }

    private fun validate(
        unit: CompilationUnit,
        owner: ClassOrInterfaceDeclaration,
        method: MethodDeclaration,
        injection: AnnotationExpr,
        selector: Expression?
    ): Hook {
        require(annotationType(injection) == INJECT) {
            "Living render HEAD callback needs Sponge @Inject, not a wrapper: $method"
        }
        val selectorValues = stringValues(selector)
        val exactRenderSelector = selectorValues != null && selectorValues.size == 1 &&
            (selectorValues.single() == LEGACY_RENDER || selectorValues.single() == LEGACY_RENDER_QUALIFIED)
        require(exactRenderSelector) {
            "Living render HEAD callback needs exact 1.21.1 render descriptor $LEGACY_RENDER: $method"
        }
        require(!method.isStatic && !method.isAbstract && method.type.isVoidType && method.body.isPresent &&
            method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty()) {
            "Living render HEAD callback needs one concrete non-static void source body: $method"
        }
        val parameterTypes = method.parameters.mapIndexed { index, parameter ->
            runCatching {
                val resolved = parameter.type.resolve()
                if (index == 0) resolved.erasure().describe() else resolved.describe()
            }.getOrNull()
                ?: throw IllegalArgumentException("Living render HEAD callback parameter type does not resolve: $parameter")
        }
        require(parameterTypes == LEGACY_PARAMETERS && method.parameters.none { it.isVarArgs || it.annotations.isNotEmpty() }) {
            "Living render HEAD callback needs exact 1.21.1 parameters ${LEGACY_PARAMETERS.joinToString()}: $method"
        }
        val firstParamType = runCatching { method.getParameter(0).type.resolve() }.getOrNull()
        val retypeEntityParam = firstParamType != null && firstParamType.isTypeVariable
        if (retypeEntityParam) {
            val typeParamNames = owner.typeParameters.map { it.nameAsString }.toSet()
            require(method.body.orElseThrow().findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                .none { it.nameAsString in typeParamNames }) {
                "Living render HEAD callback body references mixin type parameter directly: $method"
            }
        }
        val normal = injection as? NormalAnnotationExpr
            ?: throw IllegalArgumentException("Living render HEAD callback needs named @Inject method and at members: $method")
        val injectionMembers = normal.pairs.map { it.nameAsString }
        require(injectionMembers.size == injectionMembers.toSet().size &&
            injectionMembers.all { it in setOf("method", "at", "cancellable", "remap") }) {
            "Living render HEAD callback cannot preserve extra @Inject members: $method"
        }
        val cancellable = normal.pairs.singleOrNull { it.nameAsString == "cancellable" }?.value
        require(cancellable == null || cancellable is BooleanLiteralExpr && !cancellable.value) {
            "Living render HEAD callback must be non-cancellable: $method"
        }
        val at = normal.pairs.singleOrNull { it.nameAsString == "at" }?.value as? AnnotationExpr
            ?: throw IllegalArgumentException("Living render HEAD callback needs one literal @At(\"HEAD\"): $method")
        require(annotationType(at) == AT) {
            "Living render HEAD callback needs Sponge @At, not a wrapper: $method"
        }
        val atValue = member(at, "value")
        val plainAt = at is SingleMemberAnnotationExpr ||
            at is NormalAnnotationExpr && at.pairs.size == 1 && at.pairs.single().nameAsString == "value"
        val point = when {
            plainAt && atValue is com.github.javaparser.ast.expr.StringLiteralExpr && atValue.value == "HEAD" -> Point.HEAD
            plainAt && atValue is com.github.javaparser.ast.expr.StringLiteralExpr && atValue.value == "RETURN" -> Point.RETURN
            at is NormalAnnotationExpr && isBeforeModelRenderAt(at) -> Point.BEFORE_MODEL_RENDER
            at is NormalAnnotationExpr && isSetupAnimAt(at, before = true) -> Point.BEFORE_SETUP_ANIM
            at is NormalAnnotationExpr && isSetupAnimAt(at, before = false) -> Point.AFTER_SETUP_ANIM
            else -> throw IllegalArgumentException("Living render HEAD callback needs an unshifted plain @At(\"HEAD\"): $method")
        }
        requireDefaultMixinPriority(owner, method)
        val unusedParams = when (point) {
            Point.HEAD, Point.BEFORE_MODEL_RENDER -> UNUSED_PARAMETERS
            else -> listOf(6)
        }
        for (index in unusedParams) {
            val parameter = method.getParameter(index)
            require(method.body.orElseThrow().findAll(NameExpr::class.java).none { it.nameAsString == parameter.nameAsString }) {
                "Living render HEAD callback reads legacy-only parameter ${parameter.nameAsString}: $method"
            }
        }
        val stripLegacyShell = canStripLegacyRendererShell(owner, method)
        return Hook(unit, owner, method, injection, point, stripLegacyShell, retypeEntityParam)
    }

    private fun validateSetupRotations(
        unit: CompilationUnit,
        owner: ClassOrInterfaceDeclaration,
        method: MethodDeclaration,
        injection: AnnotationExpr,
        selector: Expression?
    ): Hook {
        require(annotationType(injection) == INJECT) {
            "Living setupRotations callback needs Sponge @Inject, not a wrapper: $method"
        }
        val selectorValues = stringValues(selector)
        require(selectorValues != null && selectorValues.size == 1 && setupRotationsSelector(selectorValues.single())) {
            "Living setupRotations callback needs exact setupRotations selector: $method"
        }
        require(!method.isStatic && !method.isAbstract && method.type.isVoidType && method.body.isPresent &&
            method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty() &&
            method.parameters.none { it.isVarArgs || it.annotations.isNotEmpty() }) {
            "Living setupRotations callback needs one concrete non-static void source body: $method"
        }
        val firstParamType = runCatching { method.getParameter(0).type.resolve() }.getOrNull()
        val retypeEntityParam = firstParamType != null && firstParamType.isTypeVariable
        if (retypeEntityParam) {
            val typeParamNames = owner.typeParameters.map { it.nameAsString }.toSet()
            require(method.body.orElseThrow().findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                .none { it.nameAsString in typeParamNames }) {
                "Living setupRotations callback body references mixin type parameter directly: $method"
            }
        }
        val normal = injection as? NormalAnnotationExpr
            ?: throw IllegalArgumentException("Living setupRotations callback needs named @Inject members: $method")
        val injectionMembers = normal.pairs.map { it.nameAsString }
        require(injectionMembers.size == injectionMembers.toSet().size &&
            injectionMembers.all { it in setOf("method", "at", "cancellable", "remap") }) {
            "Living setupRotations callback cannot preserve extra @Inject members: $method"
        }
        val cancellable = normal.pairs.singleOrNull { it.nameAsString == "cancellable" }?.value
        require(cancellable == null || cancellable is BooleanLiteralExpr && !cancellable.value) {
            "Living setupRotations callback must be non-cancellable: $method"
        }
        val at = normal.pairs.singleOrNull { it.nameAsString == "at" }?.value as? AnnotationExpr
            ?: throw IllegalArgumentException("Living setupRotations callback needs literal @At(\"RETURN\"): $method")
        require(annotationType(at) == AT) {
            "Living setupRotations callback needs Sponge @At, not a wrapper: $method"
        }
        val atValue = member(at, "value")
        val plainAt = at is SingleMemberAnnotationExpr ||
            at is NormalAnnotationExpr && at.pairs.size == 1 && at.pairs.single().nameAsString == "value"
        require(plainAt && atValue is com.github.javaparser.ast.expr.StringLiteralExpr && atValue.value == "RETURN") {
            "Living setupRotations callback needs an unshifted plain @At(\"RETURN\"): $method"
        }
        requireDefaultMixinPriority(owner, method)
        val callbackParam = method.getParameter(6)
        require(method.body.orElseThrow().findAll(NameExpr::class.java).none { it.nameAsString == callbackParam.nameAsString }) {
            "Living setupRotations callback reads CallbackInfo parameter ${callbackParam.nameAsString}: $method"
        }
        return Hook(unit, owner, method, injection, Point.SETUP_ROTATIONS_RETURN, stripLegacyShell = false, retypeEntityParam = retypeEntityParam)
    }

    private fun isSetupAnimAt(at: NormalAnnotationExpr, before: Boolean): Boolean {
        val pairs = at.pairs.associate { it.nameAsString to it.value }
        if (!pairs.keys.all { it in setOf("value", "target", "shift") }) return false
        val value = (pairs["value"] as? com.github.javaparser.ast.expr.StringLiteralExpr)?.value ?: return false
        val target = (pairs["target"] as? com.github.javaparser.ast.expr.StringLiteralExpr)?.value ?: return false
        if (value != "INVOKE" || target != LEGACY_SETUP_ANIM_TARGET) return false
        val shift = pairs["shift"]
        val shiftText = shift?.toString()?.replace(" ", "")
        return if (before) {
            shiftText == null || shiftText == "At.Shift.BEFORE" || shiftText == "Shift.BEFORE" || shiftText == "BEFORE"
        } else {
            shiftText == "At.Shift.AFTER" || shiftText == "Shift.AFTER" || shiftText == "AFTER"
        }
    }

    private fun isBeforeModelRenderAt(at: NormalAnnotationExpr): Boolean {
        val pairs = at.pairs.associate { it.nameAsString to it.value }
        if (!pairs.keys.all { it in setOf("value", "target", "shift") }) return false
        val value = (pairs["value"] as? com.github.javaparser.ast.expr.StringLiteralExpr)?.value ?: return false
        val target = (pairs["target"] as? com.github.javaparser.ast.expr.StringLiteralExpr)?.value ?: return false
        if (value != "INVOKE" || target != LEGACY_MODEL_RENDER_TARGET) return false
        val shift = pairs["shift"] ?: return true
        val shiftText = shift.toString().replace(" ", "")
        return shiftText == "At.Shift.BEFORE" || shiftText == "Shift.BEFORE" || shiftText == "BEFORE"
    }

    private fun canStripLegacyRendererShell(owner: ClassOrInterfaceDeclaration, method: MethodDeclaration): Boolean {
        if (owner.extendedTypes.singleOrNull()?.nameAsString != "EntityRenderer") return false
        if (owner.implementedTypes.isNotEmpty() && owner.implementedTypes.singleOrNull()?.nameAsString != "RenderLayerParent") return false
        if (owner.methods.size != 1 || owner.fields.isNotEmpty() || owner.constructors.size > 1) return false
        owner.constructors.singleOrNull()?.let { ctor ->
            val fwd = ctor.body.statements.singleOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: return false
            if (fwd.isThis || ctor.parameters.size != 1 || fwd.arguments.size != 1) return false
        }
        val body = method.body.orElse(null) ?: return false
        if (body.findAll(com.github.javaparser.ast.expr.ThisExpr::class.java).isNotEmpty() ||
            body.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java).isNotEmpty() ||
            body.findAll(MethodCallExpr::class.java).any { it.scope.isEmpty }) return false
        return true
    }

    private fun rejectSourceCalls(unit: CompilationUnit, method: MethodDeclaration) {
        val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull()
        fun same(candidate: Node, resolved: () -> String?): Boolean {
            val target = runCatching(resolved).getOrNull()
            if (signature != null && target == signature) return true
            return target == null && candidate.findCompilationUnit().orElse(null) === unit
        }
        val call = units.asSequence().flatMap { it.findAll(MethodCallExpr::class.java).asSequence() }
            .firstOrNull { it.nameAsString == method.nameAsString && same(it) { it.resolve().qualifiedSignature } }
        require(call == null) { "Direct source call of living render HEAD callback cannot be transported: $call" }
        val reference = units.asSequence().flatMap { it.findAll(MethodReferenceExpr::class.java).asSequence() }
            .firstOrNull { it.identifier == method.nameAsString && same(it) { it.resolve().qualifiedSignature } }
        require(reference == null) { "Method reference to living render HEAD callback cannot be transported: $reference" }
    }

    private fun livingRendererMixin(owner: ClassOrInterfaceDeclaration): Boolean {
        val candidates = owner.annotations.filter { simpleName(it) == "Mixin" }
        for (annotation in candidates) {
            val target = member(annotation, "value")
            val type = when (target) {
                is ClassExpr -> resolvedClass(target)
                is ArrayInitializerExpr -> target.values.singleOrNull()?.let { (it as? ClassExpr)?.let(::resolvedClass) }
                else -> null
            }
            val namedLikeTarget = when (target) {
                is ClassExpr -> target.type.isClassOrInterfaceType && target.type.asClassOrInterfaceType().nameAsString == LIVING_RENDERER.substringAfterLast('.')
                is ArrayInitializerExpr -> target.values.any { it is ClassExpr && it.type.isClassOrInterfaceType &&
                    it.type.asClassOrInterfaceType().nameAsString == LIVING_RENDERER.substringAfterLast('.') }
                else -> false
            }
            if (type != null && type != LIVING_RENDERER) continue
            if (type == null && !namedLikeTarget) continue
            require(annotationType(annotation) == MIXIN) {
                "LivingEntityRenderer source callback needs Sponge @Mixin, not a wrapper: ${owner.nameAsString}"
            }
            require(!owner.isInterface && type == LIVING_RENDERER) {
                "LivingEntityRenderer source callback needs one resolved concrete @Mixin target: ${owner.nameAsString}"
            }
            return true
        }
        return false
    }

    private fun legacyShape(method: MethodDeclaration): Boolean =
        method.parameters.size == LEGACY_PARAMETERS.size && method.type.isVoidType &&
            method.parameters.mapIndexed { index, parameter ->
                runCatching {
                    val resolved = parameter.type.resolve()
                    if (index == 0) resolved.erasure().describe() else resolved.describe()
                }.getOrNull()
            } == LEGACY_PARAMETERS

    private fun requireDefaultMixinPriority(owner: ClassOrInterfaceDeclaration, method: MethodDeclaration) {
        val mixin = owner.annotations.singleOrNull { annotationType(it) == MIXIN }
            ?: throw IllegalArgumentException("Living render HEAD callback needs one resolved Sponge @Mixin owner: $method")
        val priority = member(mixin, "priority")
        require(priority == null || (priority as? IntegerLiteralExpr)?.let { runCatching { it.asInt() }.getOrNull() } == 1000) {
            "Living render HEAD callback needs default source @Mixin priority 1000: $method"
        }
    }

    private fun legacySetupRotationsShape(method: MethodDeclaration): Boolean =
        method.parameters.size == LEGACY_SETUP_ROTATIONS_PARAMETERS.size && method.type.isVoidType &&
            method.parameters.mapIndexed { index, parameter ->
                runCatching {
                    val resolved = parameter.type.resolve()
                    if (index == 0) resolved.erasure().describe() else resolved.describe()
                }.getOrNull()
            } == LEGACY_SETUP_ROTATIONS_PARAMETERS

    private fun setupRotationsSelector(value: String): Boolean {
        val normalized = value.replace('/', '.')
        return normalized == "setupRotations" || normalized.startsWith("setupRotations(") || normalized.contains(";setupRotations(")
    }

    private fun renderSelector(value: String): Boolean {
        val normalized = value.replace('/', '.')
        return normalized == "render" || normalized.startsWith("render(") || normalized.contains(";render(")
    }

    private fun member(annotation: AnnotationExpr, name: String): Expression? = when (annotation) {
        is SingleMemberAnnotationExpr -> if (name == "value") annotation.memberValue else null
        is NormalAnnotationExpr -> annotation.pairs.singleOrNull { it.nameAsString == name }?.value
        else -> null
    }

    private fun stringValues(expression: Expression?): List<String>? = when (expression) {
        is com.github.javaparser.ast.expr.StringLiteralExpr -> listOf(expression.value)
        is ArrayInitializerExpr -> expression.values.map { (it as? com.github.javaparser.ast.expr.StringLiteralExpr)?.value ?: return null }
        else -> null
    }

    private fun simpleName(annotation: AnnotationExpr) = annotation.nameAsString.substringAfterLast('.')
    private fun annotationType(annotation: AnnotationExpr) = runCatching { annotation.resolve().qualifiedName }.getOrNull()
    private fun resolvedClass(expression: ClassExpr) = runCatching { expression.type.resolve().asReferenceType().qualifiedName }.getOrNull()
    private fun qualified(type: com.github.javaparser.ast.type.ClassOrInterfaceType) =
        runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    /** Reprint only the new implements header; the lexical printer can otherwise join its keyword and type tokens. */
    fun printed(unit: CompilationUnit, source: String): String = headers[unit].orEmpty()
        .fold(source) { text, owner -> Neo2612PrintedSource.classHeader(owner, text) }

    fun generated(): Map<Path, String> = if (!used) emptyMap() else mapOf(
        project.resolve("src/main/java/${callbackInterface.replace('.', '/')}.java") to if (isSimpleSingleHead) {
            """
                // SPDX-License-Identifier: Apache-2.0
                package $callbackPackage;

                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.world.entity.LivingEntity;

                /** A source-owned 1.21.1 LivingEntityRenderer.render HEAD body. */
                public interface LegacyLivingRenderHead {
                    void $callbackMethod(LivingEntity entity, float partialTick, PoseStack poseStack);
                }
            """.trimIndent() + "\n"
        } else {
            val methods = activeHooks.map { hook ->
                val name = callbackMethodFor(hook.point)
                when (hook.point) {
                    Point.HEAD, Point.BEFORE_MODEL_RENDER ->
                        "    default void $name(LivingEntity entity, float partialTick, PoseStack poseStack) {}"
                    Point.BEFORE_SETUP_ANIM, Point.AFTER_SETUP_ANIM, Point.RETURN ->
                        "    default void $name(LivingEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource bufferSource, int packedLight) {}"
                    Point.SETUP_ROTATIONS_RETURN ->
                        "    default void $name(LivingEntity entity, PoseStack poseStack, float bob, float yBodyRot, float partialTick, float scale) {}"
                }
            }.joinToString("\n")
            """
                // SPDX-License-Identifier: Apache-2.0
                package $callbackPackage;

                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.world.entity.LivingEntity;

                /** Source-owned 1.21.1 LivingEntityRenderer render/setupRotations callbacks. */
                public interface LegacyLivingRenderHead {
                $methods
                }
            """.trimIndent() + "\n"
        }
    )

    private fun nativeMixin(point: Point): String {
        val atExpr = when (point) {
            Point.HEAD -> "@At(\"HEAD\")"
            Point.BEFORE_MODEL_RENDER -> "@At(value = \"INVOKE\", target = \"$TARGET_SUBMIT_MODEL\", shift = At.Shift.BEFORE)"
            else -> error("Single-hook template only supports HEAD and BEFORE_MODEL_RENDER")
        }
        return requireNotNull(
            javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyLivingRenderHeadMixin.java.template")
        ) { "no template $MIXIN_NAME" }.bufferedReader().use { it.readText() }
            .replace("@AT@", atExpr)
            .replace("@CALLBACK@", callbackInterface)
            .replace("@METHOD@", callbackMethod)
            .replace("@WEARER@", "$callbackPackage.LegacyArmorWearer")
    }

    private fun multiPointNativeMixin(hooks: List<Hook>): String {
        val wearer = "$callbackPackage.LegacyArmorWearer"
        val injectors = hooks.map { hook ->
            val targetName = callbackMethodFor(hook.point)
            when (hook.point) {
                Point.HEAD, Point.BEFORE_MODEL_RENDER -> {
                    val atExpr = if (hook.point == Point.HEAD) "@At(\"HEAD\")"
                    else "@At(value = \"INVOKE\", target = \"$TARGET_SUBMIT_MODEL\", shift = At.Shift.BEFORE)"
                    """
                        @Inject(
                            method = "$TARGET_SUBMIT_METHOD",
                            at = $atExpr
                        )
                        private void ${targetName}_dispatch(
                            LivingEntityRenderState state,
                            PoseStack poseStack,
                            SubmitNodeCollector submitNodeCollector,
                            CameraRenderState camera,
                            CallbackInfo callbackInfo
                        ) {
                            if ((Object) this instanceof $callbackInterface callback) {
                                LivingEntity entity = state.getRenderData($wearer.WEARER);
                                if (entity != null) {
                                    callback.$targetName(entity, state.partialTick, poseStack);
                                }
                            }
                        }
                    """.trimIndent()
                }
                Point.BEFORE_SETUP_ANIM, Point.AFTER_SETUP_ANIM, Point.RETURN -> {
                    val atExpr = when (hook.point) {
                        Point.BEFORE_SETUP_ANIM -> "@At(value = \"INVOKE\", target = \"$TARGET_SETUP_ANIM\", shift = At.Shift.BEFORE)"
                        Point.AFTER_SETUP_ANIM -> "@At(value = \"INVOKE\", target = \"$TARGET_SETUP_ANIM\", shift = At.Shift.AFTER)"
                        else -> "@At(\"RETURN\")"
                    }
                    """
                        @Inject(
                            method = "$TARGET_SUBMIT_METHOD",
                            at = $atExpr
                        )
                        private void ${targetName}_dispatch(
                            LivingEntityRenderState state,
                            PoseStack poseStack,
                            SubmitNodeCollector submitNodeCollector,
                            CameraRenderState camera,
                            CallbackInfo callbackInfo
                        ) {
                            if ((Object) this instanceof $callbackInterface callback) {
                                LivingEntity entity = state.getRenderData($wearer.WEARER);
                                if (entity != null) {
                                    MultiBufferSource buffers = Minecraft.getInstance().renderBuffers().bufferSource();
                                    callback.$targetName(entity, state.bodyRot, state.partialTick, poseStack, buffers, state.lightCoords);
                                }
                            }
                        }
                    """.trimIndent()
                }
                Point.SETUP_ROTATIONS_RETURN -> {
                    """
                        @Inject(
                            method = "$TARGET_SETUP_ROTATIONS_METHOD",
                            at = @At("RETURN")
                        )
                        private void ${targetName}_dispatch(
                            LivingEntityRenderState state,
                            PoseStack poseStack,
                            float bodyRot,
                            float scale,
                            CallbackInfo callbackInfo
                        ) {
                            if ((Object) this instanceof $callbackInterface callback) {
                                LivingEntity entity = state.getRenderData($wearer.WEARER);
                                if (entity != null) {
                                    callback.$targetName(entity, poseStack, state.ageInTicks, bodyRot, state.partialTick, scale);
                                }
                            }
                        }
                    """.trimIndent()
                }
            }
        }.joinToString("\n\n").prependIndent("    ")
        return """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;

            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.SubmitNodeCollector;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
            import net.minecraft.client.renderer.state.level.CameraRenderState;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            /** Dispatches source-owned 1.21.1 LivingEntityRenderer callbacks at 26.1.2 submit/setupRotations points. */
            @Mixin(LivingEntityRenderer.class)
            public abstract class $MIXIN_NAME {
            $injectors
            }
        """.trimIndent() + "\n"
    }

    private fun javaIdentifier(value: String): String = buildString {
        value.forEach { character -> append(if (character.isLetterOrDigit() || character == '_' || character == '$') character else '_') }
    }

    private companion object {
        const val LIVING_RENDERER = "net.minecraft.client.renderer.entity.LivingEntityRenderer"
        const val INJECT = "org.spongepowered.asm.mixin.injection.Inject"
        const val AT = "org.spongepowered.asm.mixin.injection.At"
        const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
        const val MIXIN_NAME = "LegacyLivingRenderHeadMixin"
        const val LEGACY_RENDER = "render(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"
        const val LEGACY_RENDER_QUALIFIED = "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;$LEGACY_RENDER"
        const val LEGACY_MODEL_RENDER_TARGET = "Lnet/minecraft/client/model/EntityModel;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"
        const val LEGACY_SETUP_ANIM_TARGET = "Lnet/minecraft/client/model/EntityModel;setupAnim(Lnet/minecraft/world/entity/Entity;FFFFF)V"
        const val TARGET_SUBMIT_METHOD = "submit(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"
        const val TARGET_SETUP_ROTATIONS_METHOD = "setupRotations(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V"
        const val TARGET_SUBMIT_MODEL = "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitModel(Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/rendertype/RenderType;IIILnet/minecraft/client/renderer/texture/TextureAtlasSprite;ILnet/minecraft/client/renderer/feature/ModelFeatureRenderer\$CrumblingOverlay;)V"
        const val TARGET_SETUP_ANIM = "Lnet/minecraft/client/model/EntityModel;setupAnim(Ljava/lang/Object;)V"
        const val TARGET_SOURCE = "net/minecraft/client/renderer/entity/LivingEntityRenderer.java"
        const val TARGET_SOURCE_SHA256 = "6a289c0a2fd141aeb726b3f0d8b2d5601eae7b9d9ed302cc0bbd28eb722feedc"
        val LEGACY_PARAMETERS = listOf(
            "net.minecraft.world.entity.LivingEntity",
            "float",
            "float",
            "com.mojang.blaze3d.vertex.PoseStack",
            "net.minecraft.client.renderer.MultiBufferSource",
            "int",
            "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
        )
        val LEGACY_SETUP_ROTATIONS_PARAMETERS = listOf(
            "net.minecraft.world.entity.LivingEntity",
            "com.mojang.blaze3d.vertex.PoseStack",
            "float",
            "float",
            "float",
            "float",
            "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
        )
        val UNUSED_PARAMETERS = listOf(1, 4, 5, 6)
    }
}
