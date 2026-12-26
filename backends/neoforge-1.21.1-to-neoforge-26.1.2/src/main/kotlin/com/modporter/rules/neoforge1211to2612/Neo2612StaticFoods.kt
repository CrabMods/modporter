package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Static 1.21.1 food consumers and LivingEntity#eat(Level, ItemStack).
 *
 * Each old getFoodProperties call remains a separate generated helper call. A lightweight caller receives the target
 * three-value FoodProperties; callers that need eat time or effects receive LegacyFoodProperties. Project dynamic-food
 * items dispatch through LegacyFoodItem first, while ordinary items read the stack components. The two-argument eat path
 * uses a separate source-order helper: Player nutrition/stat/burp/criterion, the virtual eating sound, server effects in
 * source order with the entity RNG, consumption and EAT event. It deliberately does not reuse LegacyFoods, whose
 * finishUsingItem path follows the target Consumable listener order.
 */
internal class Neo2612StaticFoods(private val project: Path, private val units: List<CompilationUnit>,
    private val helperPackage: String, private val dynamicFoods: Neo2612DynamicFoods,
    private val entitySounds: Neo2612EntityEatingSounds) {
    private enum class ValueKind { FOOD, FULL }
    private enum class FoodCallKind { ITEM, STACK }

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val claimedPossibleEffects = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
    private val failures = IdentityHashMap<CompilationUnit, String>()

    fun ownsPossibleEffect(type: ClassOrInterfaceType): Boolean = type in claimedPossibleEffects
    private val notes = linkedSetOf<ReportNote>()
    private val declarations = linkedMapOf<String, Pair<CompilationUnit, ClassOrInterfaceDeclaration>>()
    private var valuesUsed = false
    private var eatsUsed = false
    private var generalEatsUsed = false
    private val values get() = "$helperPackage.LegacyFoodValues"
    private val eater get() = "$helperPackage.LegacyEntityEats"

    init {
        require(helperPackage.isNotEmpty()) { "Static food migration needs a generated helper package" }
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!type.isInterface) runCatching { type.resolve().qualifiedName }.getOrNull()?.let { declarations[it] = unit to type }
        }

        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            val source = foodCall(call) ?: continue
            if (dynamicFoods.inHook(call)) continue
            try {
                val kind = valueKind(unit, call)
                val local = call.parentNode.orElse(null) as? VariableDeclarator
                if (kind == ValueKind.FULL && local != null && !local.type.isVarType) {
                    require((local.type as? ClassOrInterfaceType)?.let(::qualified) == FOOD_PROPERTIES) {
                        "A full 1.21.1 food value is not stored as FoodProperties or var: $local"
                    }
                    add(unit) { local.setType(StaticJavaParser.parseClassOrInterfaceType("$helperPackage.LegacyFoodProperties")) }
                }
                add(unit) { replaceFoodCall(call, kind, source) }
                valuesUsed = true
            } catch (failure: Exception) {
                failures.putIfAbsent(unit, failure.message ?: failure.toString())
            }
        }

        val direct = linkedMapOf<String, MutableList<Pair<CompilationUnit, MethodCallExpr>>>()
        val generalEats = mutableListOf<Pair<CompilationUnit, MethodCallExpr>>()
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (!entityEat(call)) continue
            try {
                if (isGeneralEntityEat(call)) {
                    generalEats += unit to call
                } else {
                    val owner = directOwner(call)
                    direct.getOrPut(owner) { mutableListOf() } += unit to call
                }
            } catch (failure: Exception) {
                failures.putIfAbsent(unit, failure.message ?: failure.toString())
            }
        }
        val projectOverrides = if (direct.isNotEmpty() || generalEats.isNotEmpty()) {
            units.flatMap { it.findAll(MethodDeclaration::class.java) }.filter(::threeArgumentEat)
        } else emptyList()
        if (direct.isNotEmpty()) {
            for ((owner, calls) in direct) {
                try {
                    require(projectOverrides.isEmpty()) {
                        "A project LivingEntity#eat(Level, ItemStack, FoodProperties) override cannot be dispatched by the 26.1.2 static food helper: ${projectOverrides.first()}"
                    }
                    proveRegistrations(owner)
                    for ((unit, call) in calls) add(unit) { replaceEntityEat(call, "eat") }
                } catch (failure: Exception) {
                    for ((unit, _) in calls) failures.putIfAbsent(unit, failure.message ?: failure.toString())
                }
            }
            if (direct.values.flatten().none { (unit, _) -> failures.containsKey(unit) }) {
                eatsUsed = true
                valuesUsed = true
                entitySounds.requireHelper()
                notes += ReportNote("Platform semantics", "1.21.1 LivingEntity#eat(Level, ItemStack) calls use generated source-order eating. " +
                    "A linked entity subclass's unavailable three-argument eat override cannot be dispatched because 26.1.2 removed that method; " +
                    "the generated helper keeps LivingEntity and Player behavior and project source overrides are refused.")
            }
        }
        if (generalEats.isNotEmpty()) {
            if (projectOverrides.isNotEmpty()) {
                val message = "A project LivingEntity#eat(Level, ItemStack, FoodProperties) override cannot be dispatched by the 26.1.2 static food helper: ${projectOverrides.first()}"
                for ((unit, _) in generalEats) failures.putIfAbsent(unit, message)
            } else {
                for ((unit, call) in generalEats) add(unit) { replaceEntityEat(call, "eatGeneral") }
                if (generalEats.none { (unit, _) -> failures.containsKey(unit) }) {
                    eatsUsed = true
                    generalEatsUsed = true
                    valuesUsed = true
                    entitySounds.requireHelper()
                    notes += ReportNote("Platform semantics", "1.21.1 LivingEntity#eat(Level, ItemStack) calls outside Item#finishUsingItem " +
                        "delegate through 26.1.2 Consumable#onConsume and UseRemainder when food and consumable components are present, " +
                        "and fall back to generated source-order eating otherwise.")
                }
            }
        }
        if (valuesUsed) notes += ReportNote("Platform semantics", "1.21.1 Item#getFoodProperties(ItemStack, LivingEntity) and " +
            "ItemStack#getFoodProperties(LivingEntity) calls keep each project dynamic-food query; ordinary and linked items read their " +
            "26.1.2 FOOD component. A linked item's unavailable 1.21.1 " +
            "override must be migrated with that linked source to remain virtual.")
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    fun generated(): Map<Path, String> {
        if (!valuesUsed) return emptyMap()
        val generated = linkedMapOf<Path, String>()
        generated[path("LegacyFoodValues")] = template("LegacyFoodValues").replace("@PACKAGE@", helperPackage)
            .replace("@DYNAMIC_FOOD@", if (dynamicFoods.used) """
        if (item instanceof LegacyFoodItem dynamic) {
            LegacyFoodProperties value = dynamic.getFoodProperties(stack, entity);
            return value != null ? value.asFoodProperties() : null;
        }
""" else "")
            .replace("@DYNAMIC_FULL@", if (dynamicFoods.used) """
        if (item instanceof LegacyFoodItem dynamic) {
            return dynamic.getFoodProperties(stack, entity);
        }
""" else "")
        // LegacyFoodValues declares both light and full transports; a static-only output therefore owns the value class
        // even when this particular project currently uses only the light method.
        if (!dynamicFoods.used) generated[path("LegacyFoodProperties")] = template("LegacyFoodProperties").replace("@PACKAGE@", helperPackage)
        if (eatsUsed) generated[path("LegacyEntityEats")] = template("LegacyEntityEats").replace("@PACKAGE@", helperPackage)
            .replace("@EATING_SOUNDS@", entitySounds.helper)
            .replace("@GENERAL_EAT_IMPORTS@", if (generalEatsUsed) """
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.component.Consumables;
import net.minecraft.world.item.component.UseRemainder;
""" else "")
            .replace("@GENERAL_EAT@", if (generalEatsUsed) """

    public static ItemStack eatGeneral(LivingEntity entity, Level level, ItemStack stack) {
        Objects.requireNonNull(entity);
        FoodProperties food = LegacyFoodValues.food(stack, entity);
        if (food == null) {
            return stack;
        }
        Consumable consumable = stack.get(DataComponents.CONSUMABLE);
        if (consumable == null) {
            consumable = Consumables.DEFAULT_FOOD;
        }
        int originalCount = stack.getCount();
        UseRemainder remainder = stack.get(DataComponents.USE_REMAINDER);
        ItemStack consumed = consumable.onConsume(level, entity, stack);
        if (remainder != null) {
            return remainder.convertIntoRemainder(consumed, originalCount, entity.hasInfiniteMaterials(), entity::handleExtraItemsCreatedOnUse);
        }
        return consumed;
    }
""" else "")
        return generated
    }

    fun notes(): List<ReportNote> = notes.toList()

    private fun path(name: String) = project.resolve("src/main/java/${helperPackage.replace('.', '/')}/$name.java")
    private fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
        "Missing static food template: $name"
    }.bufferedReader().use { it.readText() }
    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }
    private fun qualified(type: ClassOrInterfaceType) = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()

    private fun foodCall(call: MethodCallExpr): FoodCallKind? {
        if (call.nameAsString != "getFoodProperties") return null
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return null
        return when {
            call.arguments.size == 2 && resolved.numberOfParams == 2 &&
                resolved.getParam(0).type.describe() == ITEM_STACK && resolved.getParam(1).type.describe() == LIVING_ENTITY &&
                receiverTypes(call)?.let { ITEM in it } == true -> FoodCallKind.ITEM
            call.arguments.size == 1 && resolved.numberOfParams == 1 && resolved.getParam(0).type.describe() == LIVING_ENTITY &&
                resolved.declaringType().qualifiedName == ITEM_STACK_EXTENSION &&
                receiverTypes(call)?.let { ITEM_STACK in it } == true -> FoodCallKind.STACK
            else -> null
        }
    }

    private fun receiverTypes(call: MethodCallExpr): Set<String>? {
        val scope = call.scope.orElse(null)
        if (scope is SuperExpr) return null
        if (scope != null) return runCatching { scope.calculateResolvedType().asReferenceType() }.getOrNull()?.let { type ->
            (type.allAncestors.map { it.qualifiedName } + type.qualifiedName).toSet()
        }
        val owner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        return runCatching { owner.resolve() }.getOrNull()?.let { type ->
            (type.allAncestors.map { it.qualifiedName } + type.qualifiedName).toSet()
        }
    }

    private fun valueKind(unit: CompilationUnit, call: MethodCallExpr): ValueKind = when (val parent = call.parentNode.orElse(null)) {
        is MethodCallExpr -> if (parent.scope.orElse(null) === call && parent.arguments.isEmpty()) accessor(unit, parent)
            else throw IllegalArgumentException("A 1.21.1 food query is used outside a preserved value accessor: $call")
        is BinaryExpr -> if (nullTest(parent, call)) ValueKind.FOOD
            else throw IllegalArgumentException("A 1.21.1 food query is used outside a null test: $call")
        is VariableDeclarator -> localKind(unit, parent, call)
        is ExpressionStmt -> ValueKind.FOOD
        else -> throw IllegalArgumentException("A 1.21.1 food query has no bounded 26.1.2 value transport: $call")
    }

    private fun localKind(unit: CompilationUnit, local: VariableDeclarator, call: MethodCallExpr): ValueKind {
        require(local.initializer.orElse(null) === call) { "A 1.21.1 food query is not the whole local initializer: $call" }
        require(local.type.isVarType || (local.type as? ClassOrInterfaceType)?.let(::qualified) == FOOD_PROPERTIES) {
            "A 1.21.1 food query local is not FoodProperties or var: $local"
        }
        val method = local.findAncestor(MethodDeclaration::class.java).orElse(null)
            ?: throw IllegalArgumentException("A 1.21.1 food query local is outside a method: $local")
        require(method.findAll(VariableDeclarator::class.java).count { it.nameAsString == local.nameAsString } == 1) {
            "A 1.21.1 food query local is shadowed: ${local.nameAsString}"
        }
        var kind = ValueKind.FOOD
        for (use in method.findAll(NameExpr::class.java).filter { it.nameAsString == local.nameAsString }) {
            val parent = use.parentNode.orElse(null)
            val useKind = when (parent) {
                is BinaryExpr -> if (nullTest(parent, use)) ValueKind.FOOD else null
                is MethodCallExpr -> when {
                    parent.scope.orElse(null) === use && parent.arguments.isEmpty() -> accessor(unit, parent)
                    foodDataEat(parent, use) -> {
                        add(unit) { adaptFoodDataEat(parent, use) }
                        ValueKind.FULL
                    }
                    else -> null
                }
                else -> null
            } ?: throw IllegalArgumentException("A 1.21.1 food local has no bounded value use: $use")
            if (useKind == ValueKind.FULL) kind = ValueKind.FULL
        }
        return kind
    }

    private fun accessor(unit: CompilationUnit, call: MethodCallExpr): ValueKind = when (call.nameAsString) {
        "nutrition", "saturation", "canAlwaysEat" -> ValueKind.FOOD
        "eatSeconds", "eatDurationTicks" -> ValueKind.FULL
        "effects" -> {
            val iterator = call.parentNode.orElse(null) as? MethodCallExpr
            require(iterator == null || iterator.scope.orElse(null) !== call || iterator.nameAsString != "iterator") {
                "A raw 1.21.1 FoodProperties effects Pair iterator survived the first-hop migration; regenerate the 1.21.1 input before the 26.1.2 full-value transport: $iterator"
            }
            planPossibleEffectTypes(unit, call)
            ValueKind.FULL
        }
        else -> throw IllegalArgumentException("1.21.1 FoodProperties#${call.nameAsString} has no static food value transport")
    }

    private fun planPossibleEffectTypes(unit: CompilationUnit, effectsCall: MethodCallExpr) {
        val effectTypeNodes = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceType, Boolean>())
        fun collectPossibleEffects(node: Node) {
            node.findAll(ClassOrInterfaceType::class.java).filterTo(effectTypeNodes) {
                qualified(it) == FOOD_POSSIBLE_EFFECT
            }
        }
        when (val holder = effectsCall.parentNode.orElse(null)) {
            is com.github.javaparser.ast.stmt.ForEachStmt -> {
                if (holder.iterable === effectsCall) collectPossibleEffects(holder.variable)
            }
            is VariableDeclarator -> {
                collectPossibleEffects(holder.type)
                val enclosing = holder.findAncestor(MethodDeclaration::class.java).orElse(null)
                if (enclosing != null) {
                    for (name in enclosing.findAll(NameExpr::class.java).filter { it.nameAsString == holder.nameAsString }) {
                        val parent = name.parentNode.orElse(null)
                        if (parent is com.github.javaparser.ast.stmt.ForEachStmt && parent.iterable === name) {
                            collectPossibleEffects(parent.variable)
                        } else if (parent is MethodCallExpr && parent.scope.orElse(null) === name && parent.nameAsString == "get") {
                            (parent.parentNode.orElse(null) as? VariableDeclarator)?.let { collectPossibleEffects(it.type) }
                        }
                    }
                }
            }
        }
        claimedPossibleEffects.addAll(effectTypeNodes)
        for (typeNode in effectTypeNodes) {
            add(unit) {
                typeNode.replace(StaticJavaParser.parseClassOrInterfaceType("$helperPackage.LegacyFoodProperties.PossibleEffect"))
            }
        }
    }

    private fun nullTest(binary: BinaryExpr, value: Node): Boolean =
        binary.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
            ((binary.left === value && binary.right is NullLiteralExpr) || (binary.right === value && binary.left is NullLiteralExpr))

    private fun foodDataEat(call: MethodCallExpr, value: NameExpr): Boolean {
        if (call.nameAsString != "eat" || call.arguments.size != 1 || call.getArgument(0) !== value) return false
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return false
        return resolved.declaringType().qualifiedName == FOOD_DATA && resolved.numberOfParams == 1 &&
            resolved.getParam(0).type.describe() == FOOD_PROPERTIES
    }

    private fun adaptFoodDataEat(call: MethodCallExpr, value: NameExpr) {
        val index = call.arguments.indexOfFirst { it === value }
        require(index >= 0) { "The planned FoodData#eat value moved before migration: $call" }
        call.setArgument(index, MethodCallExpr(value.clone(), "asFoodProperties"))
    }

    private fun replaceFoodCall(call: MethodCallExpr, kind: ValueKind, source: FoodCallKind) {
        val receiver = call.scope.orElse(null)
        require(receiver !is SuperExpr) { "A super getFoodProperties call belongs to its dynamic hook: $call" }
        require(source != FoodCallKind.STACK || receiver != null) { "An ItemStack food query has no receiver: $call" }
        call.setScope(StaticJavaParser.parseExpression(values))
        call.setName(if (kind == ValueKind.FULL) "full" else "food")
        call.arguments.add(0, receiver ?: ThisExpr())
    }

    private fun entityEat(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "eat" || call.arguments.size != 2) return false
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return false
        return resolved.declaringType().qualifiedName == LIVING_ENTITY && resolved.numberOfParams == 2 &&
            resolved.getParam(0).type.describe() == LEVEL && resolved.getParam(1).type.describe() == ITEM_STACK
    }

    private fun isGeneralEntityEat(call: MethodCallExpr): Boolean {
        if (call.scope.orElse(null) is SuperExpr) return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (finishUsingItem(method)) return false
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return true
        val resolved = runCatching { owner.resolve() }.getOrNull() ?: return true
        return resolved.allAncestors.none { it.qualifiedName == ITEM }
    }

    private fun directOwner(call: MethodCallExpr): String {
        require(call.scope.orElse(null) !is SuperExpr) { "A super LivingEntity#eat call cannot be transported: $call" }
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            ?: throw IllegalArgumentException("A LivingEntity#eat call is outside Item#finishUsingItem: $call")
        require(finishUsingItem(method)) { "A direct LivingEntity#eat call is outside the source Item#finishUsingItem hook: $call" }
        val stack = method.parameters[0].nameAsString
        require(method.findAll(VariableDeclarator::class.java).none { it.nameAsString == stack } &&
            method.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == stack }) {
            "The source Item#finishUsingItem stack parameter is shadowed or reassigned: $method"
        }
        require(hookStack(call.getArgument(1), stack)) {
            "LivingEntity#eat must consume the source finishUsingItem stack parameter or its single copy(): ${call.getArgument(1)}"
        }
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            ?: throw IllegalArgumentException("A LivingEntity#eat call is outside a source item class: $call")
        val resolved = runCatching { owner.resolve() }.getOrNull()
            ?: throw IllegalArgumentException("Cannot resolve the item class owning LivingEntity#eat: $owner")
        require(resolved.allAncestors.any { it.qualifiedName == ITEM }) {
            "LivingEntity#eat is called outside a registered item class: $call"
        }
        return resolved.qualifiedName
    }

    private fun finishUsingItem(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "finishUsingItem" || method.parameters.size != 3 || method.isStatic) return false
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return false
        return resolved.getParam(0).type.describe() == ITEM_STACK && resolved.getParam(1).type.describe() == LEVEL &&
            resolved.getParam(2).type.describe() == LIVING_ENTITY && resolved.returnType.describe() == ITEM_STACK
    }

    private fun hookStack(expression: Expression, name: String): Boolean {
        val value = if (expression is EnclosedExpr) expression.inner else expression
        if (value is NameExpr) return value.nameAsString == name
        if (value !is MethodCallExpr || value.nameAsString != "copy" || value.arguments.isNotEmpty()) return false
        val scope = value.scope.orElse(null) as? NameExpr ?: return false
        val resolved = runCatching { value.resolve() }.getOrNull() ?: return false
        return scope.nameAsString == name && resolved.declaringType().qualifiedName == ITEM_STACK
    }

    private fun threeArgumentEat(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "eat" || method.parameters.size != 3 || method.isStatic) return false
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return false
        return resolved.getParam(0).type.describe() == LEVEL && resolved.getParam(1).type.describe() == ITEM_STACK &&
            resolved.getParam(2).type.describe() == FOOD_PROPERTIES &&
            runCatching { resolved.declaringType().allAncestors.any { it.qualifiedName == LIVING_ENTITY } }.getOrDefault(false)
    }

    private fun proveRegistrations(owner: String) {
        val descendants = declarations.filter { (name, value) -> name != owner &&
            runCatching { value.second.resolve().allAncestors.any { it.qualifiedName == owner } }.getOrDefault(false) }
        require(descendants.isEmpty()) {
            "The item class $owner owning LivingEntity#eat has source subclasses whose registrations need a separate proof: ${descendants.keys.joinToString()}"
        }
        val creations = units.flatMap { it.findAll(ObjectCreationExpr::class.java) }.filter {
            runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() == owner
        }
        val references = units.flatMap { it.findAll(MethodReferenceExpr::class.java) }.filter { ref ->
            ref.identifier == "new" && ((ref.scope as? com.github.javaparser.ast.expr.TypeExpr)?.type)?.let { t ->
                runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
            } == owner
        }
        require(creations.isNotEmpty() || references.isNotEmpty()) { "The item class $owner owning LivingEntity#eat has no visible registration construction" }
        for (creation in creations) {
            val registration = ancestorCalls(creation).firstOrNull { it.nameAsString == "register" && it.arguments.size >= 2 }
            require(registration != null) { "The item class $owner is constructed outside a visible register call: $creation" }
            val foodCalls = constructionFoods(owner, creation)
            require(foodCalls.size == 1) { "The registered item $owner must have exactly one source-bound Item.Properties#food value: $creation" }
            val food = foodCalls.single()
            require(safeFood(food, linkedSetOf())) {
                "The registered direct-eat item $owner has no conversion-free food proof: $food"
            }
        }
        for (reference in references) {
            val registration = ancestorCalls(reference).firstOrNull { it.nameAsString == "register" && it.arguments.size >= 2 }
            require(registration != null) { "The item class $owner is constructed outside a visible register call: $reference" }
            val foodCalls = referenceFoods(owner, reference)
            require(foodCalls.size == 1) { "The registered item $owner must have exactly one source-bound Item.Properties#food value: $reference" }
            val food = foodCalls.single()
            require(safeFood(food, linkedSetOf())) {
                "The registered direct-eat item $owner has no conversion-free food proof: $food"
            }
        }
    }

    private fun referenceFoods(owner: String, reference: MethodReferenceExpr): List<Expression> {
        val declaration = declarations[owner]?.second ?: return emptyList()
        val constructors = declaration.constructors.filter { it.parameters.isEmpty() }
        require(constructors.size == 1) {
            "The registered item $owner has no uniquely bound source constructor for its food proof: $reference"
        }
        val constructor = constructors.single()
        return constructor.findAll(MethodCallExpr::class.java).filter(::itemPropertiesFood).filter { call ->
            val invocation = call.findAncestor(ExplicitConstructorInvocationStmt::class.java).orElse(null)
            invocation != null && !invocation.isThis && invocation.arguments.any { argument -> argument === call || argument.isAncestorOf(call) }
        }.map { call -> call.getArgument(0) }
    }


    private fun constructionFoods(owner: String, creation: ObjectCreationExpr): List<Expression> {
        val direct = creation.arguments.flatMap { argument -> argument.findAll(MethodCallExpr::class.java) }
            .filter(::itemPropertiesFood).map { it.getArgument(0) }
        if (direct.isNotEmpty()) return direct
        val declaration = declarations[owner]?.second ?: return emptyList()
        val constructors = declaration.constructors.filter { it.parameters.size == creation.arguments.size }
        require(constructors.size == 1) {
            "The registered item $owner has no uniquely bound source constructor for its food proof: $creation"
        }
        val constructor = constructors.single()
        return constructor.findAll(MethodCallExpr::class.java).filter(::itemPropertiesFood).filter { call ->
            val invocation = call.findAncestor(ExplicitConstructorInvocationStmt::class.java).orElse(null)
            invocation != null && !invocation.isThis && invocation.arguments.any { argument -> argument === call || argument.isAncestorOf(call) }
        }.map { call ->
            val value = call.getArgument(0)
            val parameter = value as? NameExpr
            val index = parameter?.let { name -> constructor.parameters.indexOfFirst { it.nameAsString == name.nameAsString } } ?: -1
            if (index >= 0) creation.getArgument(index) else value
        }
    }

    private fun itemPropertiesFood(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "food" || call.arguments.size != 1) return false
        return runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == ITEM_PROPERTIES
    }

    private fun safeFood(expression: Expression, seen: MutableSet<String>): Boolean {
        val value = if (expression is EnclosedExpr) expression.inner else expression
        if (builderFood(value) || vanillaFood(value)) return true
        val field = sourceFoodField(value) ?: return false
        val key = field.first
        if (!seen.add(key)) return false
        return safeFood(field.second, seen)
    }

    private fun sourceFoodField(expression: Expression): Pair<String, Expression>? {
        val resolved = when (expression) {
            is FieldAccessExpr -> runCatching { expression.resolve() }.getOrNull()
            is NameExpr -> runCatching { expression.resolve() }.getOrNull()
            else -> null
        } ?: return null
        if (!resolved.isField) return null
        val field = resolved.asField()
        val owner = field.declaringType().qualifiedName
        val declaration = declarations[owner]?.second ?: return null
        val variable = declaration.fields.asSequence().flatMap { it.variables.asSequence() }
            .singleOrNull { it.nameAsString == resolved.name } ?: return null
        val source = variable.parentNode.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration ?: return null
        if (!source.isStatic || !source.isFinal || runCatching { variable.type.resolve().describe() }.getOrNull() != FOOD_PROPERTIES) return null
        return "$owner.${variable.nameAsString}" to (variable.initializer.orElse(null) ?: return null)
    }

    private fun ancestorCalls(node: Node): Sequence<MethodCallExpr> = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
        .filterIsInstance<MethodCallExpr>()

    private fun builderFood(expression: Expression): Boolean {
        val value = if (expression is EnclosedExpr) expression.inner else expression
        return when (value) {
            is ObjectCreationExpr -> (value.type as ClassOrInterfaceType).let(::qualified) == BUILDER
            is MethodCallExpr -> value.nameAsString in BUILDER_STEPS && value.scope.map { builderFood(it) }.orElse(false)
            else -> false
        }
    }

    private fun vanillaFood(expression: Expression): Boolean {
        val value = if (expression is EnclosedExpr) expression.inner else expression
        val field = when (value) {
            is FieldAccessExpr -> runCatching { value.resolve() }.getOrNull()
            is NameExpr -> runCatching { value.resolve() }.getOrNull()
            else -> null
        } ?: return false
        return field.isField && runCatching { field.asField().declaringType().qualifiedName }.getOrNull() == FOODS &&
            (if (value is FieldAccessExpr) value.nameAsString else (value as NameExpr).nameAsString) in SAFE_VANILLA_FOODS
    }

    private fun replaceEntityEat(call: MethodCallExpr, helperMethod: String) {
        val entity = call.scope.orElse(null)
        call.setScope(StaticJavaParser.parseExpression(eater))
        call.setName(helperMethod)
        call.arguments.add(0, entity ?: ThisExpr())
    }

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val ITEM_STACK_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemStackExtension"
        const val ITEM_PROPERTIES = "net.minecraft.world.item.Item.Properties"
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val LEVEL = "net.minecraft.world.level.Level"
        const val FOOD_PROPERTIES = "net.minecraft.world.food.FoodProperties"
        const val FOOD_POSSIBLE_EFFECT = "net.minecraft.world.food.FoodProperties.PossibleEffect"
        const val FOOD_DATA = "net.minecraft.world.food.FoodData"
        const val BUILDER = "net.minecraft.world.food.FoodProperties.Builder"
        const val FOODS = "net.minecraft.world.food.Foods"
        val BUILDER_STEPS = setOf("nutrition", "saturationModifier", "alwaysEdible", "fast", "effect", "build")
        val SAFE_VANILLA_FOODS = setOf("BEEF", "COOKED_BEEF")
    }
}
