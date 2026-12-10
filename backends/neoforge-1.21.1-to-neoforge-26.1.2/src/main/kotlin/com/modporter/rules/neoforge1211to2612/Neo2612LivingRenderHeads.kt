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
    private data class Hook(
        val unit: CompilationUnit,
        val owner: ClassOrInterfaceDeclaration,
        val method: MethodDeclaration,
        val injection: AnnotationExpr
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val headers = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()
    private val modId by lazy { Neo2612Datagen().modId(project) }
    private val callbackPackage by lazy { "com.modporter.generated.$modId.v2612.client.entity" }
    private val callbackInterface by lazy { "$callbackPackage.LegacyLivingRenderHead" }
    private val callbackMethod by lazy { "modporter\$${javaIdentifier(modId)}\$livingRenderHead" }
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
                    if (!looksLikeLegacyRender) continue
                    hooks += validate(unit, owner, method, injection, selector)
                }
            }
        }
        require(hooks.size <= 1) {
            "Several LivingEntityRenderer render HEAD injectors need an explicit source order"
        }
        hooks.singleOrNull()?.let(::prepare)
    }

    private fun prepare(hook: Hook) {
        val (unit, owner, method, injection) = hook
        require(owner.methods.none { it !== method && it.nameAsString == callbackMethod }) {
            "Living render HEAD callback method collides in ${owner.nameAsString}: $callbackMethod"
        }
        require(owner.implementedTypes.none { qualified(it) == callbackInterface }) {
            "Living render HEAD callback interface is already implemented by ${owner.nameAsString}: $callbackInterface"
        }
        val generatedTypes = setOf(callbackInterface, "${mixins.packageName(project)}.$MIXIN_NAME")
        val collision = units.asSequence().flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java).asSequence() }
            .firstOrNull { it.fullyQualifiedName.orElse(null) in generatedTypes }
        require(collision == null) {
            "Generated living render HEAD type collides with source type ${collision!!.fullyQualifiedName.orElse(collision.nameAsString)}"
        }
        rejectSourceCalls(unit, method)
        headers.getOrPut(unit) { mutableListOf() } += owner

        entityRendering.livingRenderHead(callbackInterface, callbackMethod)
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            MIXIN_NAME,
            nativeMixin(),
            LIVING_RENDERER,
            TARGET_SOURCE,
            TARGET_SOURCE_SHA256,
            side = Neo2612GeneratedMixins.Side.CLIENT,
            family = "1.21.1 LivingEntityRenderer render HEAD"
        ))
        actions.getOrPut(unit) { mutableListOf() } += {
            owner.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(callbackInterface))
            method.annotations.remove(injection)
            if (method.annotations.none { simpleName(it) == "Override" }) method.addMarkerAnnotation("Override")
            method.setName(callbackMethod)
            method.setPrivate(false)
            method.setProtected(false)
            method.setPublic(true)
            // Remove only the four proven-unused legacy injection arguments. The retained parameter and body nodes stay
            // attached to the original method for the other migration families that have already planned against them.
            listOf(6, 5, 4, 1).forEach { method.parameters.removeAt(it) }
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
        require(selector is com.github.javaparser.ast.expr.StringLiteralExpr && selector.value == LEGACY_RENDER) {
            "Living render HEAD callback needs exact 1.21.1 render descriptor $LEGACY_RENDER: $method"
        }
        require(!method.isStatic && !method.isAbstract && method.type.isVoidType && method.body.isPresent &&
            method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty()) {
            "Living render HEAD callback needs one concrete non-static void source body: $method"
        }
        val parameterTypes = method.parameters.map { parameter ->
            runCatching { parameter.type.resolve().describe() }.getOrNull()
                ?: throw IllegalArgumentException("Living render HEAD callback parameter type does not resolve: $parameter")
        }
        require(parameterTypes == LEGACY_PARAMETERS && method.parameters.none { it.isVarArgs || it.annotations.isNotEmpty() }) {
            "Living render HEAD callback needs exact 1.21.1 parameters ${LEGACY_PARAMETERS.joinToString()}: $method"
        }
        val normal = injection as? NormalAnnotationExpr
            ?: throw IllegalArgumentException("Living render HEAD callback needs named @Inject method and at members: $method")
        val injectionMembers = normal.pairs.map { it.nameAsString }
        require(injectionMembers.size == injectionMembers.toSet().size &&
            injectionMembers.all { it in setOf("method", "at", "cancellable") }) {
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
        require(plainAt && atValue is com.github.javaparser.ast.expr.StringLiteralExpr && atValue.value == "HEAD") {
            "Living render HEAD callback needs an unshifted plain @At(\"HEAD\"): $method"
        }
        requireDefaultMixinPriority(owner, method)
        for (index in UNUSED_PARAMETERS) {
            val parameter = method.getParameter(index)
            require(method.body.orElseThrow().findAll(NameExpr::class.java).none { it.nameAsString == parameter.nameAsString }) {
                "Living render HEAD callback reads legacy-only parameter ${parameter.nameAsString}: $method"
            }
        }
        return Hook(unit, owner, method, injection)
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
            method.parameters.map { parameter -> runCatching { parameter.type.resolve().describe() }.getOrNull() } == LEGACY_PARAMETERS

    private fun requireDefaultMixinPriority(owner: ClassOrInterfaceDeclaration, method: MethodDeclaration) {
        val mixin = owner.annotations.singleOrNull { annotationType(it) == MIXIN }
            ?: throw IllegalArgumentException("Living render HEAD callback needs one resolved Sponge @Mixin owner: $method")
        val priority = member(mixin, "priority")
        require(priority == null || (priority as? IntegerLiteralExpr)?.let { runCatching { it.asInt() }.getOrNull() } == 1000) {
            "Living render HEAD callback needs default source @Mixin priority 1000: $method"
        }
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
        project.resolve("src/main/java/${callbackInterface.replace('.', '/')}.java") to """
            // SPDX-License-Identifier: Apache-2.0
            package $callbackPackage;

            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.world.entity.LivingEntity;

            /** A source-owned 1.21.1 LivingEntityRenderer.render HEAD body. */
            public interface LegacyLivingRenderHead {
                void $callbackMethod(LivingEntity entity, float partialTick, PoseStack poseStack);
            }
        """.trimIndent() + "\n"
    )

    private fun nativeMixin(): String = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyLivingRenderHeadMixin.java.template")
    ) { "no template $MIXIN_NAME" }.bufferedReader().use { it.readText() }
        .replace("@CALLBACK@", callbackInterface)
        .replace("@METHOD@", callbackMethod)
        .replace("@WEARER@", "$callbackPackage.LegacyArmorWearer")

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
        val UNUSED_PARAMETERS = listOf(1, 4, 5, 6)
    }
}
