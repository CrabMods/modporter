package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/**
 * 1.21.1 use effects of project item classes that chose them through getUseAnimation.
 *
 * 1.21.1 LivingEntity#updateUsingItem (3075-3086) and #completeUsingItem (3195-3212) ran #triggerItemUseEffects
 * (3164-3179) for every used stack: timed by the stack's getUseDuration (#shouldTriggerItemUseEffects 3089-3094), the
 * drinking sound for DRINK, particles and the eating sound for EAT and nothing otherwise, by the stack's getUseAnimation,
 * with the sounds of LivingEntity#getEatingSound/#getDrinkingSound(ItemStack) (1561-1567, vanilla entity overrides) and
 * the item. 26.1.2 dropped those calls: ItemStack#onUseTick (1184-1188) and Consumable#onConsume play the effects of the
 * CONSUMABLE component, whatever getUseAnimation answers. Every source item class declaring a getUseAnimation override
 * (and every dynamic food class, Neo2612DynamicFoods) is a generated `LegacyUseEffectItem`: generated mixins run the 1.21.1
 * effects for its items at the 1.21.1 points (LegacyUseEffectsMixin on LivingEntity) and keep the component's effects
 * from playing for them (LegacyUseEffectsStackMixin, LegacyUseEffectsConsumeMixin), so DRINK, and EAT with or without
 * food, are exact. The game event of a consumed food stays the CONSUMABLE's: the port gives every food a
 * Consumables.defaultFood() component (EAT), and 1.21.1 LivingEntity#eat emitted EAT. A first-person BLOCK use of such an
 * item is drawn as 1.21.1 drew it (ItemInHandRenderer 1.21.1:472-474, 26.1.2:507-513; LegacyBlockUseTransformMixin).
 * An eating sound that is not a proven constant stays virtual for the use effects; such an item is exact only without a
 * CONSUMABLE (its eaten sound is the component's), which the generated LegacyUseAnimations checks when the project
 * produces foods at all.
 */
internal class Neo2612UseEffects(private val project: Path, units: List<CompilationUnit>, private val mixins: Neo2612GeneratedMixins,
    private val helperPackage: String, private val dynamicFood: (String) -> Boolean) {
    val effectItem get() = "$helperPackage.LegacyUseEffectItem"
    private val effects get() = "$helperPackage.LegacyUseEffects"
    /** Source item classes declaring a 1.21.1 getUseAnimation(ItemStack) override. */
    private val owners = sortedSetOf<String>()
    /** Source class -> its source superclasses, nearest first. */
    private val superclasses = mutableMapOf<String, List<String>>()
    private val blocks = sortedSetOf<String>()
    private val guards = sortedSetOf<String>()
    private var wrapped = false
    /** Whether the project has dynamic food classes (`LegacyFoodItem` extends `LegacyUseEffectItem`). */
    var dynamicFoods = false

    /**
     * A 1.21.1 item can carry FOOD (26.1.2 FOOD plus CONSUMABLE) only from Item.Properties#food, a DataComponents.FOOD
     * component or a default-component event; a project without any of them registers no consumable item of its own.
     */
    private val foodProducers: Boolean = units.any { unit ->
        unit.findAll(MethodCallExpr::class.java).any { call -> call.nameAsString == "food" &&
            runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == ITEM_PROPERTIES } ||
            unit.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "FOOD" && it.scope.toString().endsWith("DataComponents") } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ModifyDefaultComponentsEvent" }
    }

    init {
        val sources = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { !it.isInterface }
            .mapNotNull { type -> runCatching { type.resolve() }.getOrNull()?.let { type to it } }
        val names = sources.map { it.second.qualifiedName }.toSet()
        for ((type, resolved) in sources) {
            val chain = mutableListOf<String>()
            var parent = runCatching { resolved.asClass().superClass.orElse(null)?.typeDeclaration?.orElse(null) }.getOrNull()
            while (parent != null && parent.qualifiedName in names && chain.size < 64) {
                chain += parent.qualifiedName
                parent = runCatching { parent!!.asClass().superClass.orElse(null)?.typeDeclaration?.orElse(null) }.getOrNull()
            }
            superclasses[resolved.qualifiedName] = chain
            if (type.methods.any { useAnimation(it) }) owners += resolved.qualifiedName
        }
    }

    /**
     * Project mixin handlers injected into the 1.21.1 LivingEntity#shouldTriggerItemUseEffects (3089-3094) and
     * #triggerItemUseEffects (3164-3179), which 26.1.2 removed and LegacyUseEffects replicates line by line. The replica
     * calls each handler at its 1.21.1 injection point with the 1.21.1 arguments and a callback of the 1.21.1 method name
     * and cancellability, and returns as the 1.21.1 callback did when it is cancelled; the handler keeps its body and stays
     * merged into LivingEntity, which it reaches through the generated LegacyUseEffectHooks interface instead of an
     * injector. 1.21.1 ran these methods for every used stack, the replica only for LegacyUseEffectItems, so a handler must
     * be proven a no-op for every other stack: its effects sit under `item instanceof T` of the used stack's item, and every
     * T is a LegacyUseEffectItem (a project interface T is made to extend it; a project class must already be one).
     */
    private enum class Point(val method: String, val descriptor: String) {
        SHOULD_TRIGGER_HEAD("shouldTriggerItemUseEffects", "()Z"),
        TRIGGER_HEAD("triggerItemUseEffects", "(Lnet/minecraft/world/item/ItemStack;I)V"),
        TRIGGER_DRINK("triggerItemUseEffects", "(Lnet/minecraft/world/item/ItemStack;I)V"),
        TRIGGER_EAT("triggerItemUseEffects", "(Lnet/minecraft/world/item/ItemStack;I)V")
    }
    private class Hook(val mixin: ClassOrInterfaceDeclaration, val handler: MethodDeclaration, val inject: AnnotationExpr, val points: List<Point>,
        val cancellable: Boolean, val parameters: List<String>)
    private val hooks = mutableListOf<Hook>()
    private val hookFailures = java.util.IdentityHashMap<CompilationUnit, String>()
    /** Project interfaces that a retargeted handler tests the used item against; they extend LegacyUseEffectItem. */
    private val hookTypes = sortedSetOf<String>()

    private fun hooks(unit: CompilationUnit) {
        for (mixin in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val annotation = mixin.getAnnotationByName("Mixin").orElse(null) ?: continue
            val sponge = runCatching { annotation.resolve().qualifiedName }.getOrNull() == MIXIN ||
                unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == MIXIN } || annotation.nameAsString == MIXIN
            if (!sponge) continue
            val targets = mixinTargets(annotation)
            for (handler in mixin.methods) {
                val inject = handler.getAnnotationByName("Inject").orElse(null) ?: continue
                val methods = injectMembers(inject)["method"]?.let(::strings)
                val named = methods.orEmpty().filter { it.substringBefore('(') in setOf("shouldTriggerItemUseEffects", "triggerItemUseEffects") }
                val where = "${mixin.nameAsString}.${handler.nameAsString}"
                // On a LivingEntity mixin, a method selector that is not a literal could name a removed method too.
                if (methods == null) {
                    require(targets == null || LIVING_ENTITY !in targets) { "Mixin handler target methods of a LivingEntity mixin are not literal strings: $where" }
                    continue
                }
                if (named.isEmpty()) continue
                require(targets == listOf(LIVING_ENTITY)) {
                    "Mixin handler of a 1.21.1 use-effects method needs LivingEntity as its only target: $where"
                }
                hooks += hook(mixin, handler, inject, named)
            }
        }
        for (point in Point.values()) require(hooks.count { point in it.points } <= 1) {
            "More than one mixin handler injects into the 1.21.1 ${point.method} point ${point.name}; their order has no 26.1.2 proof"
        }
        require(hooks.map { it.handler.nameAsString }.distinct().size == hooks.size) { "Mixin use-effects handlers share a name" }
    }

    private fun hook(mixin: ClassOrInterfaceDeclaration, handler: MethodDeclaration, inject: AnnotationExpr, methods: List<String>): Hook {
        val where = "${mixin.nameAsString}.${handler.nameAsString}"
        val members = injectMembers(inject)
        require(members.keys.all { it in setOf("method", "at", "cancellable") } && methods.size == 1) {
            "Mixin handler of a 1.21.1 use-effects method has injector options the 26.1.2 replica does not reproduce: $where"
        }
        val name = methods.single().substringBefore('(')
        val descriptor = methods.single().removePrefix(name)
        val cancellable = when (val value = members["cancellable"]) { null -> false; is BooleanLiteralExpr -> value.value; else -> null }
        require(cancellable != null) { "Mixin handler cancellability is not a literal: $where" }
        val at = (members["at"] as? ArrayInitializerExpr)?.values?.singleOrNull() ?: members["at"]
        val atMembers = (at as? AnnotationExpr)?.takeIf { it.nameAsString == "At" }?.let(::injectMembers)
        require(atMembers != null && atMembers.keys.all { it in setOf("value", "target", "ordinal") }) {
            "Mixin handler injection point has options the 26.1.2 replica does not reproduce: $where"
        }
        val value = (atMembers["value"] as? StringLiteralExpr)?.value
        val target = (atMembers["target"] as? StringLiteralExpr)?.value
        val ordinal = atMembers["ordinal"]?.let { (it as? IntegerLiteralExpr)?.asNumber()?.toInt() ?: -2 }
        // 1.21.1 triggerItemUseEffects calls ItemStack#getUseAnimation twice: before the DRINK check (ordinal 0) and before
        // the EAT check (ordinal 1); the replica keeps both calls in the same order.
        val points = when {
            name == "shouldTriggerItemUseEffects" && value == "HEAD" && target == null && ordinal == null -> listOf(Point.SHOULD_TRIGGER_HEAD)
            name == "triggerItemUseEffects" && value == "HEAD" && target == null && ordinal == null -> listOf(Point.TRIGGER_HEAD)
            name == "triggerItemUseEffects" && value == "INVOKE" && target == "Lnet/minecraft/world/item/ItemStack;getUseAnimation()Lnet/minecraft/world/item/UseAnim;" ->
                when (ordinal) { null -> listOf(Point.TRIGGER_DRINK, Point.TRIGGER_EAT); 0 -> listOf(Point.TRIGGER_DRINK); 1 -> listOf(Point.TRIGGER_EAT); else -> emptyList() }
            else -> emptyList()
        }
        require(points.isNotEmpty() && (descriptor.isEmpty() || descriptor == points.first().descriptor)) {
            "Mixin handler injection point of 1.21.1 LivingEntity#$name has no line in the 26.1.2 replica: $where"
        }
        require(!handler.isStatic && handler.type.isVoidType && handler.typeParameters.isEmpty() &&
            handler.annotations.all { it === inject } && handler.parameters.all { it.annotations.isEmpty() && !it.isVarArgs }) {
            "Mixin handler shape is not a plain injector: $where"
        }
        val parameters = handler.parameters.map { parameter -> runCatching { parameter.type.resolve().describe() }.getOrNull()
            ?: throw IllegalArgumentException("Mixin handler parameter type cannot be resolved: $where") }
        val expected = if (name == "shouldTriggerItemUseEffects") listOf("$CALLBACK_INFO_RETURNABLE<java.lang.Boolean>")
            else listOf(ITEM_STACK, "int", CALLBACK_INFO)
        require(parameters == expected) { "Mixin handler of 1.21.1 LivingEntity#$name does not take the target arguments and callback: $where" }
        guard(handler, name, where)
        commonMixin(mixin, where)
        return Hook(mixin, handler, inject, points, cancellable, parameters)
    }

    /**
     * Proves the handler a no-op for a stack whose item is not a LegacyUseEffectItem: local declarations reading the used
     * stack (`getUseItem()` of the @Shadow LivingEntity getter, or the stack argument) and its item (ItemStack#getItem), then
     * one `if (item instanceof T ...)` without else holding every other statement.
     */
    private fun guard(handler: MethodDeclaration, name: String, where: String) {
        val statements = handler.body.orElse(null)?.statements ?: throw IllegalArgumentException("Mixin handler has no body: $where")
        val stacks = mutableSetOf<String>()
        val items = mutableSetOf<String>()
        if (name == "triggerItemUseEffects") stacks += handler.getParameter(0).nameAsString
        fun stack(expression: Expression): Boolean = when (expression) {
            is NameExpr -> expression.nameAsString in stacks
            is MethodCallExpr -> expression.nameAsString == "getUseItem" && expression.arguments.isEmpty() && name == "shouldTriggerItemUseEffects" &&
                (expression.scope.isEmpty || (expression.scope.get() as? ThisExpr)?.typeName?.isEmpty == true) &&
                handler.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.getMethodsBySignature("getUseItem")
                    ?.singleOrNull()?.let { it.isAbstract && it.getAnnotationByName("Shadow").isPresent } == true
            else -> false
        }
        fun item(expression: Expression): Boolean = when (expression) {
            is NameExpr -> expression.nameAsString in items
            is MethodCallExpr -> expression.nameAsString == "getItem" && expression.arguments.isEmpty() && expression.scope.map(::stack).orElse(false) &&
                runCatching { expression.resolve().declaringType().qualifiedName }.getOrNull() == ITEM_STACK
            else -> false
        }
        for ((index, statement) in statements.withIndex()) {
            val declaration = ((statement as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull()
            if (declaration != null && index < statements.size - 1) {
                val initializer = declaration.initializer.orElse(null)
                require(initializer != null && (stack(initializer) || item(initializer))) { "Mixin handler reads more than the used stack before its item guard: $where" }
                (if (stack(initializer)) stacks else items) += declaration.nameAsString
                continue
            }
            val guard = statement as? com.github.javaparser.ast.stmt.IfStmt
            val test = guard?.condition as? InstanceOfExpr
            require(index == statements.size - 1 && guard != null && guard.elseStmt.isEmpty && test != null && item(test.expression)) {
                "Mixin handler effects are not guarded by the used item's type: $where"
            }
            val type = runCatching { test.type.resolve().describe() }.getOrNull()
            val tested = type?.let { projectTypes[it] }
            require(type != null && tested != null) { "Mixin handler guard type is not a project type: $where" }
            if (tested.isInterface) hookTypes += type else require(owned(type)) {
                "Mixin handler guard class $type is not a 1.21.1 use-effects item class: $where"
            }
        }
    }

    private val projectTypes: Map<String, ClassOrInterfaceDeclaration> = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { type -> type.fullyQualifiedName.orElse(null)?.let { it to type } }.toMap()

    init { for (unit in units) try { hooks(unit) } catch (failure: IllegalArgumentException) { hookFailures[unit] = failure.message ?: failure.toString() } }

    private fun mixinTargets(annotation: AnnotationExpr): List<String>? {
        val members = injectMembers(annotation)
        if (members.keys.any { it !in setOf("value", "targets", "priority", "remap") }) return null
        val classes = members["value"]?.let { value -> (value as? ArrayInitializerExpr)?.values?.toList() ?: listOf(value) }.orEmpty()
            .map { (it as? ClassExpr)?.let { expression -> runCatching { expression.type.resolve().describe() }.getOrNull() } ?: return null }
        val named = members["targets"]?.let(::strings)?.map { it.replace('/', '.') } ?: emptyList()
        return (classes + named).takeIf { it.isNotEmpty() }
    }

    private fun injectMembers(annotation: AnnotationExpr): Map<String, Expression> = when (annotation) {
        is SingleMemberAnnotationExpr -> mapOf("value" to annotation.memberValue)
        is NormalAnnotationExpr -> annotation.pairs.associate { it.nameAsString to it.value }
        else -> emptyMap()
    }

    private fun strings(value: Expression): List<String>? = ((value as? ArrayInitializerExpr)?.values?.toList() ?: listOf(value))
        .map { (it as? StringLiteralExpr)?.value ?: return null }

    /** A 1.21.1 Item#getUseAnimation(ItemStack) override. */
    private fun useAnimation(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "getUseAnimation" || method.parameters.size != 1 || method.isStatic) return false
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return false
        return resolved.getParam(0).type.describe() == ITEM_STACK &&
            runCatching { resolved.declaringType().allAncestors.any { it.qualifiedName == ITEM } }.getOrDefault(false)
    }

    /** Whether items of the source class [name] run the 1.21.1 use effects. */
    fun owned(name: String): Boolean = name in owners || superclasses[name].orEmpty().any { it in owners } || dynamicFood(name) ||
        (hookTypes.isNotEmpty() && runCatching { projectTypes[name]?.resolve()?.allAncestors?.any { it.qualifiedName in hookTypes } }.getOrNull() == true)

    /** A class whose 1.21.1 getUseAnimation answers BLOCK without being a ShieldItem. */
    fun block(owner: String) { blocks += owner }

    /**
     * The 1.21.1 eating sound of [owner] is asked virtually; its items are exact only without a CONSUMABLE. Without any
     * food producer in the project no item has one, so no runtime check is generated.
     */
    fun guard(owner: String) { if (foodProducers) guards += owner }

    /** Owner classes of [unit] become `LegacyUseEffectItem`s unless a source superclass already is one. */
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        hookFailures[unit]?.let { throw IllegalArgumentException(it) }
        val actions = mutableListOf<() -> Unit>()
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val name = runCatching { type.resolve().qualifiedName }.getOrNull() ?: continue
            // A project interface a retargeted mixin handler tests the used item against: its items run the 1.21.1 effects.
            if (type.isInterface && name in hookTypes) {
                actions += { if (type.extendedTypes.none { it.toString() == effectItem }) type.addExtendedType(effectItem) }
                continue
            }
            if (name !in owners || dynamicFood(name) || superclasses[name].orEmpty().any { it in owners }) continue
            actions += { if (type.implementedTypes.none { it.toString() == effectItem }) type.addImplementedType(effectItem) }
        }
        for (hook in hooks.filter { it.mixin.findCompilationUnit().orElse(null) === unit }) actions += {
            // The handler stays merged into LivingEntity with its body; the replica calls it through LegacyUseEffectHooks,
            // which the generated LegacyUseEffectsMixin adds to LivingEntity.
            hook.handler.setPrivate(false).setProtected(false).setPublic(true)
            check(hook.handler.annotations.remove(hook.inject)) { "Mixin handler injector left its handler before the retarget: ${hook.handler.nameAsString}" }
        }
        return actions
    }

    /**
     * The project mixin of a retargeted handler applies on both sides, as the generated LegacyUseEffectsMixin does: it is
     * listed in the common `mixins` array of exactly one mixin configuration, and in no `client` or `server` array.
     */
    private fun commonMixin(mixin: ClassOrInterfaceDeclaration, where: String) {
        val name = mixin.fullyQualifiedName.orElse(null) ?: throw IllegalArgumentException("Mixin class has no qualified name: $where")
        val resources = project.resolve("src/main/resources")
        val configs = if (!java.nio.file.Files.isDirectory(resources)) emptyList() else java.nio.file.Files.walk(resources).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".json") }.toList() }.mapNotNull { file ->
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(java.nio.file.Files.readString(file)) as? kotlinx.serialization.json.JsonObject }.getOrNull()
        }
        fun lists(side: String) = configs.count { config ->
            val prefix = (config["package"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@count false
            (config[side] as? kotlinx.serialization.json.JsonArray)?.any { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { entry -> "$prefix.$entry" } == name } == true
        }
        require(lists("mixins") == 1 && lists("client") == 0 && lists("server") == 0) {
            "Mixin handler of a 1.21.1 use-effects method needs its mixin in exactly one common mixins list: $where"
        }
    }

    private val hooksType get() = "$helperPackage.LegacyUseEffectHooks"

    /** The replica's call of the handler at [point], as the 1.21.1 callback injector ran it (CallbackInjector). */
    private fun call(point: Point): String {
        val hook = hooks.singleOrNull { point in it.points } ?: return ""
        val variable = "modporterHook${point.ordinal}"
        return if (point == Point.SHOULD_TRIGGER_HEAD) buildString {
            append("        $CALLBACK_INFO_RETURNABLE<Boolean> $variable = new $CALLBACK_INFO_RETURNABLE<>(\"${point.method}\", ${hook.cancellable});\n")
            append("        (($hooksType) user).${hook.handler.nameAsString}($variable);\n")
            if (hook.cancellable) append("        if ($variable.isCancelled()) {\n            return $variable.getReturnValue();\n        }\n")
        } else buildString {
            val indent = if (point == Point.TRIGGER_HEAD) "        " else "            "
            append("$indent$CALLBACK_INFO $variable = new $CALLBACK_INFO(\"${point.method}\", ${hook.cancellable});\n")
            append("$indent(($hooksType) user).${hook.handler.nameAsString}(stack, count, $variable);\n")
            if (hook.cancellable) append("${indent}if ($variable.isCancelled()) {\n$indent    return;\n$indent}\n")
        }
    }

    private fun hooksInterface(): String = buildString {
        append("// SPDX-License-Identifier: Apache-2.0\npackage $helperPackage;\n\n")
        append("/**\n * Project mixin handlers of the 1.21.1 LivingEntity#shouldTriggerItemUseEffects and #triggerItemUseEffects, which 26.1.2\n")
        append(" * removed. The handlers stay merged into LivingEntity; LegacyUseEffects calls them at their 1.21.1 injection points.\n */\n")
        append("public interface LegacyUseEffectHooks {\n")
        for (hook in hooks) {
            val names = if (hook.parameters.size == 1) listOf("callback") else listOf("stack", "count", "callback")
            append("    void ${hook.handler.nameAsString}(${hook.parameters.zip(names).joinToString(", ") { (type, name) -> "$type $name" }});\n")
        }
        append("}\n")
    }

    /**
     * 1.21.1 Item#getEatingSound()/#getDrinkingSound() override bodies: a returned vanilla SoundEvents constant (some are
     * 26.1.2 Holders of the same registered SoundEvent) is read through LegacyUseEffectItem#sound, and `super` of the
     * 1.21.1 Item answers its 1.21.1 default (Item 350-356). [method] keeps its name without @Override.
     */
    fun soundMethod(method: MethodDeclaration, rewriteSuper: Boolean): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        actions += { method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") } }
        for (statement in method.findAll(ReturnStmt::class.java)) {
            val value = statement.expression.orElse(null) ?: continue
            if (value !is FieldAccessExpr && value !is NameExpr) continue
            val field = runCatching { if (value is NameExpr) value.resolve() else (value as FieldAccessExpr).resolve() }.getOrNull() ?: continue
            if (!field.isField || runCatching { field.asField().declaringType().qualifiedName }.getOrNull() != SOUND_EVENTS) continue
            wrapped = true
            actions += { value.replace(MethodCallExpr(StaticJavaParser.parseExpression(effectItem), "sound", NodeList(value.clone()))) }
        }
        if (rewriteSuper) for (call in method.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in SOUNDS || call.arguments.isNotEmpty()) continue
            val scope = call.scope.orElse(null) as? SuperExpr ?: continue
            if (scope.typeName.isPresent) continue
            val declaring = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
            require(declaring == ITEM || isSource(declaring)) {
                "1.21.1 ${call.nameAsString} of ${declaring ?: "an unresolved class"} has no 26.1.2 counterpart to call: $call"
            }
            if (declaring == ITEM) actions += {
                val constant = if (call.nameAsString == "getEatingSound") "GENERIC_EAT" else "GENERIC_DRINK"
                call.replace(StaticJavaParser.parseExpression("$SOUND_EVENTS.$constant.value()"))
            }
        }
        return actions
    }

    private fun isSource(name: String?) = name != null && name in superclasses

    fun generated(): Map<Path, String> {
        val used = owners.isNotEmpty() || dynamicFoods || hooks.isNotEmpty()
        val out = linkedMapOf<Path, String>()
        fun put(name: String, text: String) { out[project.resolve("src/main/java/${helperPackage.replace('.', '/')}/$name.java")] = text }
        if (used || wrapped) put("LegacyUseEffectItem", template("LegacyUseEffectItem"))
        if (!used) return out
        put("LegacyUseEffects", Point.values().fold(template("LegacyUseEffects")) { text, point -> text.replace("@${point.name}@", call(point)) })
        if (hooks.isNotEmpty()) put("LegacyUseEffectHooks", hooksInterface())
        if (guards.isNotEmpty()) put("LegacyUseAnimations", template("LegacyUseAnimations")
            .replace("@MODID@", Neo2612Datagen().modId(project)).replace("@ENTRIES@", guards.joinToString(",\n        ") { "$it.class" }))
        fun mixin(name: String, target: String, source: String, sha256: String, side: Neo2612GeneratedMixins.Side = Neo2612GeneratedMixins.Side.COMMON) {
            // `@PACKAGE@` stays for the mixin package; the mixin calls the helpers by their qualified names.
            var text = raw(name).replace("@EFFECTS@", effects).replace("@BLOCK_ITEMS@", "item instanceof $effectItem")
            // LivingEntity gains LegacyUseEffectHooks here; the project mixin's merged handlers implement it.
            if (name == "LegacyUseEffectsMixin" && hooks.isNotEmpty()) text = text.replace("public abstract class LegacyUseEffectsMixin {",
                "public abstract class LegacyUseEffectsMixin implements $hooksType {").also { check(it != text) { "LegacyUseEffectsMixin template lost its class header" } }
            mixins.register(project, Neo2612GeneratedMixins.Mixin(name, text, target, source, sha256, side, family = "use effects"))
        }
        mixin("LegacyUseEffectsMixin", "net.minecraft.world.entity.LivingEntity", "net/minecraft/world/entity/LivingEntity.java", LIVING_ENTITY_SHA256)
        mixin("LegacyUseEffectsStackMixin", "net.minecraft.world.item.ItemStack", "net/minecraft/world/item/ItemStack.java", ITEM_STACK_SHA256)
        mixin("LegacyUseEffectsConsumeMixin", "net.minecraft.world.item.component.Consumable", "net/minecraft/world/item/component/Consumable.java", CONSUMABLE_SHA256)
        if (blocks.isNotEmpty()) mixin("LegacyBlockUseTransformMixin", "net.minecraft.client.renderer.ItemInHandRenderer",
            "net/minecraft/client/renderer/ItemInHandRenderer.java", ITEM_IN_HAND_RENDERER_SHA256, Neo2612GeneratedMixins.Side.CLIENT)
        return out
    }

    private fun raw(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
        "Missing use effects template: $name"
    }.bufferedReader().use { it.readText() }

    private fun template(name: String) = raw(name).replace("@PACKAGE@", helperPackage)

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val ITEM_PROPERTIES = "net.minecraft.world.item.Item.Properties"
        const val SOUND_EVENTS = "net.minecraft.sounds.SoundEvents"
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
        const val CALLBACK_INFO = "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
        const val CALLBACK_INFO_RETURNABLE = "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"
        val SOUNDS = setOf("getEatingSound", "getDrinkingSound")
        // minecraft-patched-26.1.2.126-sources.jar
        const val LIVING_ENTITY_SHA256 = "5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357"
        const val ITEM_STACK_SHA256 = "15d4b428b48d6a84f0b14683a23f23c5c0adc2dee4638cd1d857c05e7a38c98c"
        const val CONSUMABLE_SHA256 = "991f53c353bcd2b0d91932d108a1519bed80ad87e43a99a70f57080b792b409c"
        const val ITEM_IN_HAND_RENDERER_SHA256 = "34c8bd36eb6daadea1f30707b60a777341654851fb2ac6ed7f50c25afef07a8c"
    }
}
