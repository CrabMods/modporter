package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * 1.21.1 IItemExtension#getFoodProperties(ItemStack, LivingEntity) overrides (dynamic food).
 *
 * 1.21.1 asked the hook at Item#use:154 (can-eat test), Item#finishUsingItem:168 (the food LivingEntity/Player#eat
 * applied: nutrition, saturation, effects), Item#getUseDuration:285, Cat#mobInteract:371 and Wolf#mobInteract:422; the
 * FOOD component kept the constructor's food for its direct readers. 26.1.2 has no hook: Consumable#startConsuming,
 * Consumable#onConsume (with the FOOD listener FoodProperties#onConsume), Consumable#consumeTicks and TamableAnimal#feed:137
 * read the FOOD and CONSUMABLE components. The topmost project class declaring the hook implements the generated
 * `LegacyFoodItem`; the hook keeps its body and returns the generated `LegacyFoodProperties` (the 1.21.1 value and
 * builder). Generated mixins at those 26.1.2 counterparts ask the hook, virtually, for these classes only
 * (LegacyFoodItemMixin on Item, LegacyFoodFeedMixin on TamableAnimal). `LegacyFoodItem` is a `LegacyUseEffectItem`, so
 * the 1.21.1 use effects (LivingEntity#updateUsingItem/#completeUsingItem: timing by getUseDuration, effects by
 * getUseAnimation and the item's sounds) are those of Neo2612UseEffects.
 * The 1.21.1 sound overrides of these classes stay virtual on `LegacyFoodItem`; their getUseAnimation overrides keep
 * NONE/EAT/DRINK, whose first-person transforms are the same in both versions (ItemInHandRenderer 1.21.1:463-471,
 * 26.1.2:493-506). Every other shape refuses.
 */
internal class Neo2612DynamicFoods(private val project: Path, units: List<CompilationUnit>, private val mixins: Neo2612GeneratedMixins,
    private val helperPackage: String) {
    private val failures = IdentityHashMap<CompilationUnit, String>()
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val roots = sortedSetOf<String>()
    /** Source classes at or below a hook root: their sounds and use animation are asked through `LegacyFoodItem`. */
    private val members = sortedSetOf<String>()
    private val foodItem get() = "$helperPackage.LegacyFoodItem"
    private val foodValue get() = "$helperPackage.LegacyFoodProperties"

    val used: Boolean get() = roots.isNotEmpty() && failures.isEmpty()

    fun member(qualifiedName: String) = qualifiedName in members

    /** Whether [node] lies in the body of a dynamic food hook, whose 1.21.1 builder becomes LegacyFoodProperties.Builder. */
    fun inHook(node: Node): Boolean {
        val method = node.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return hook(method) && runCatching { owner.resolve().qualifiedName }.getOrNull() in members
    }

    init {
        val declarations = linkedMapOf<String, Pair<CompilationUnit, ClassOrInterfaceDeclaration>>()
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            runCatching { type.resolve().qualifiedName }.getOrNull()?.let { declarations[it] = unit to type }
        }
        for (unit in units) for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val body = creation.anonymousClassBody.orElse(null) ?: continue
            if (body.any { it is MethodDeclaration && hook(it) }) {
                failures.putIfAbsent(unit, "An anonymous item class cannot carry the 1.21.1 food hook getFoodProperties(ItemStack, LivingEntity): $creation")
            }
        }
        val hookOwners = declarations.filter { (_, value) -> value.second.methods.any(::hook) }
        for ((name, value) in hookOwners) {
            val (unit, type) = value
            try {
                val ancestors = type.resolve().allAncestors
                val sourceAncestors = ancestors.map { it.qualifiedName }.filter { it in declarations }
                if (sourceAncestors.any { it in hookOwners }) continue
                for (ancestor in ancestors) {
                    if (ancestor.qualifiedName in declarations || ancestor.qualifiedName == ITEM_EXTENSION) continue
                    require(ancestor.declaredMethods.none { it.name == "getFoodProperties" && it.noParams == 2 }) {
                        "${type.nameAsString} overrides the food hook of ${ancestor.qualifiedName}, whose 26.1.2 port has no visible food registry"
                    }
                    require(ancestor.qualifiedName == ITEM || ancestor.declaredMethods.none { it.name in SOUNDS && it.noParams == 0 }) {
                        "${type.nameAsString} inherits the 1.21.1 eating sounds of ${ancestor.qualifiedName}, which have no 26.1.2 virtual counterpart"
                    }
                }
                roots += name
            } catch (failure: Exception) {
                failures.putIfAbsent(unit, failure.message ?: failure.toString())
            }
        }
        for ((name, value) in declarations) {
            val ancestors = runCatching { value.second.resolve().allAncestors.map { it.qualifiedName } }.getOrNull() ?: continue
            if (name in roots || ancestors.any { it in roots }) members += name
        }
        for (name in members) {
            val (unit, type) = declarations.getValue(name)
            try {
                plan(unit, type, root = name in roots)
            } catch (failure: Exception) {
                failures.putIfAbsent(unit, failure.message ?: failure.toString())
            }
        }
        if (used) {
            fun mixin(name: String, target: String, source: String, sha256: String) {
                val template = template(name).replace("@FOOD_ITEM@", foodItem).replace("@FOODS@", "$helperPackage.LegacyFoods")
                mixins.register(project, Neo2612GeneratedMixins.Mixin(name, template, target, source, sha256, family = "dynamic food"))
            }
            mixin("LegacyFoodItemMixin", "net.minecraft.world.item.Item", "net/minecraft/world/item/Item.java", ITEM_SHA256)
            mixin("LegacyFoodFeedMixin", "net.minecraft.world.entity.TamableAnimal", "net/minecraft/world/entity/TamableAnimal.java", TAMABLE_SHA256)
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    fun generated(): Map<Path, String> = if (!used) emptyMap() else listOf("LegacyFoodProperties", "LegacyFoodItem", "LegacyFoods").associate { name ->
        project.resolve("src/main/java/${helperPackage.replace('.', '/')}/$name.java") to template(name).replace("@PACKAGE@", helperPackage)
    }

    private fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
        "Missing dynamic food template: $name"
    }.bufferedReader().use { it.readText() }

    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }

    /** A declaration of IItemExtension#getFoodProperties(ItemStack, LivingEntity) in an item class. */
    private fun hook(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "getFoodProperties" || method.parameters.size != 2 || method.isStatic) return false
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return false
        val shape = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
        return shape == listOf(ITEM_STACK, LIVING_ENTITY) &&
            runCatching { resolved.declaringType().allAncestors.any { it.qualifiedName == ITEM } }.getOrDefault(false)
    }

    private fun plan(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, root: Boolean) {
        if (root) add(unit) { if (type.implementedTypes.none { it.toString() == foodItem }) type.addImplementedType(foodItem) }
        for (method in type.methods) {
            when {
                hook(method) -> hookBody(unit, method)
                method.nameAsString in SOUNDS && method.parameters.isEmpty() -> {
                    require(method.type.asString().substringAfterLast('.') == "SoundEvent") {
                        "1.21.1 Item#${method.nameAsString} override of ${type.nameAsString} does not return a SoundEvent"
                    }
                    soundConstants(unit, method)
                }
                method.nameAsString == "getUseAnimation" && method.parameters.size == 1 -> useAnimation(unit, method)
            }
        }
        // `super.getEatingSound()` in a root named the 1.21.1 Item default, which 26.1.2 keeps on LegacyFoodItem.
        if (root) for (call in type.findAll(MethodCallExpr::class.java)) {
            val scope = call.scope.orElse(null) as? SuperExpr ?: continue
            if (call.nameAsString !in SOUNDS || call.arguments.isNotEmpty() || scope.typeName.isPresent) continue
            if (call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) !== type) continue
            add(unit) { call.replace(StaticJavaParser.parseExpression("$foodItem.super.${call.nameAsString}()")) }
        }
    }

    private fun qualified(type: ClassOrInterfaceType) = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()

    /** A returned vanilla SoundEvents constant (some are 26.1.2 Holders of the same SoundEvent) is read through LegacyUseEffectItem#sound. */
    private fun soundConstants(unit: CompilationUnit, method: MethodDeclaration) {
        for (statement in method.findAll(ReturnStmt::class.java)) {
            val value = statement.expression.orElse(null) ?: continue
            if (value !is FieldAccessExpr && value !is NameExpr) continue
            val field = runCatching { if (value is NameExpr) value.resolve() else (value as FieldAccessExpr).resolve() }.getOrNull() ?: continue
            if (!field.isField || runCatching { field.asField().declaringType().qualifiedName }.getOrNull() != "net.minecraft.sounds.SoundEvents") continue
            add(unit) { value.replace(MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyUseEffectItem"), "sound", NodeList(value.clone()))) }
        }
    }

    /** The hook's 1.21.1 FoodProperties and FoodProperties.Builder become LegacyFoodProperties and its Builder. */
    private fun hookBody(unit: CompilationUnit, method: MethodDeclaration) {
        val body = method.body.orElseThrow { IllegalArgumentException("Abstract food hook has no 26.1.2 transport: ${method.declarationAsString}") }
        val returned = (method.type as? ClassOrInterfaceType)?.let(::qualified)
        require(returned == FOOD_PROPERTIES) { "Food hook does not return FoodProperties: ${method.declarationAsString}" }
        val locals = body.findAll(VariableDeclarator::class.java).filter { variable ->
            (variable.type as? ClassOrInterfaceType)?.let(::qualified) in setOf(FOOD_PROPERTIES, BUILDER)
        }
        val localNames = locals.map { it.nameAsString }.toSet()
        require(localNames.size == locals.size) { "Food hook reuses a food local name: ${method.declarationAsString}" }
        fun builder(expression: Expression) = builderChain(expression) || (expression is NameExpr && expression.nameAsString in localNames)
        fun foodTyped(expression: Expression): Boolean = when (val value = if (expression is EnclosedExpr) expression.inner else expression) {
            is NullLiteralExpr -> true
            is NameExpr -> value.nameAsString in localNames
            is ConditionalExpr -> foodTyped(value.thenExpr) && foodTyped(value.elseExpr)
            is MethodCallExpr -> (value.nameAsString == "build" && value.arguments.isEmpty() && value.scope.map(::builder).orElse(false)) ||
                (value.nameAsString == "getFoodProperties" && value.arguments.size == 2 && (value.scope.orElse(null) as? SuperExpr)?.typeName?.isPresent == false) ||
                componentRead(value)
            else -> false
        }
        // `stack.get(DataComponents.FOOD)`: the stack's 1.21.1 FOOD value, rebuilt from its 26.1.2 FOOD and CONSUMABLE.
        val reads = body.findAll(MethodCallExpr::class.java).filter(::componentRead)
        for (read in reads) {
            var node: Node = read
            while (node.parentNode.orElse(null).let { it is EnclosedExpr || it is ConditionalExpr && it.condition !== node }) node = node.parentNode.orElseThrow()
            val parent = node.parentNode.orElse(null)
            require(parent is ReturnStmt && owner(parent) === method || parent is VariableDeclarator && parent.nameAsString in localNames) {
                "Food hook reads the 1.21.1 FOOD component outside a returned or food-local value: $read"
            }
        }
        for (call in body.findAll(MethodCallExpr::class.java)) {
            require(call.nameAsString != "usingConvertsTo") { "1.21.1 food conversion has no LegacyFoodProperties counterpart: $call" }
        }
        for (statement in body.findAll(ReturnStmt::class.java)) {
            if (owner(statement) !== method) continue
            val expression = statement.expression.orElse(null)
            require(expression != null && foodTyped(expression)) {
                "Food hook returns a value that is not a 1.21.1 builder food: ${statement}"
            }
        }
        for (call in body.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getFoodProperties") require(foodTyped(call) && call.findAncestor(ReturnStmt::class.java).isPresent) {
                "Food hook asks another food hook outside a returned super call: $call"
            }
            val receiver = call.scope.orElse(null)
            if (receiver != null && (builderChain(receiver) || (receiver is NameExpr && receiver.nameAsString in localNames))) {
                require(call.nameAsString in BUILDER_STEPS + VALUE_ACCESSORS) { "1.21.1 food member has no LegacyFoodProperties counterpart: $call" }
            }
        }
        for (local in locals) {
            local.initializer.ifPresent { require(foodTyped(it) || builder(it)) { "Food hook local is not a 1.21.1 builder food: $local" } }
        }
        add(unit) {
            for (read in reads) read.replace(MethodCallExpr(StaticJavaParser.parseExpression(foodValue), "component", NodeList(read.scope.orElseThrow().clone())))
            (method.type as ClassOrInterfaceType).replace(StaticJavaParser.parseClassOrInterfaceType(foodValue))
            for (local in locals) {
                val builder = qualified(local.type as ClassOrInterfaceType) == BUILDER
                local.setType(StaticJavaParser.parseClassOrInterfaceType(if (builder) "$foodValue.Builder" else foodValue))
            }
            for (creation in body.findAll(ObjectCreationExpr::class.java)) {
                if (qualified(creation.type) != BUILDER) continue
                creation.replace(ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType("$foodValue.Builder"), NodeList()))
            }
        }
        // Builder creations are bound before the action runs: the resolution above reads the 1.21.1 types.
        for (creation in body.findAll(ObjectCreationExpr::class.java)) {
            if (qualified(creation.type) == BUILDER) require(creation.arguments.isEmpty() && creation.anonymousClassBody.isEmpty) {
                "1.21.1 food builder creation has no LegacyFoodProperties counterpart: $creation"
            }
        }
        val others = body.findAll(ClassOrInterfaceType::class.java).filter { type ->
            type.parentNode.orElse(null) !is ClassOrInterfaceType && qualified(type) in setOf(FOOD_PROPERTIES, BUILDER) &&
                locals.none { it.type === type } && (type.parentNode.orElse(null) as? ObjectCreationExpr)?.type !== type
        }
        require(others.isEmpty()) { "Food hook names a 1.21.1 food type outside its builder locals: ${others.first().parentNode.orElse(others.first())}" }
    }

    /** `stack.get(DataComponents.FOOD)` on an ItemStack: the 1.21.1 FOOD component value. */
    private fun componentRead(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "get" || call.arguments.size != 1) return false
        val key = call.getArgument(0) as? FieldAccessExpr ?: return false
        if (key.nameAsString != "FOOD") return false
        val field = runCatching { key.resolve() }.getOrNull() ?: return false
        if (!field.isField || runCatching { field.asField().declaringType().qualifiedName }.getOrNull() != DATA_COMPONENTS) return false
        val scope = call.scope.orElse(null) ?: return false
        return runCatching { scope.calculateResolvedType().describe() }.getOrNull() == ITEM_STACK
    }

    /** `new FoodProperties.Builder()` followed by builder steps. */
    private fun builderChain(expression: Expression): Boolean = when (val value = if (expression is EnclosedExpr) expression.inner else expression) {
        is ObjectCreationExpr -> qualified(value.type) == BUILDER
        is MethodCallExpr -> value.nameAsString in BUILDER_STEPS && value.scope.map(::builderChain).orElse(false)
        else -> false
    }

    private fun owner(node: Node): Node? {
        var current = node.parentNode.orElse(null)
        while (current != null && current !is MethodDeclaration && current !is LambdaExpr && current !is ObjectCreationExpr) current = current.parentNode.orElse(null)
        return current
    }

    /** 1.21.1 UseAnim NONE/EAT/DRINK of a dynamic food class become the 26.1.2 ItemUseAnimation constants of the same name. */
    private fun useAnimation(unit: CompilationUnit, method: MethodDeclaration) {
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return
        if (resolved.getParam(0).type.describe() != ITEM_STACK) return
        val returnType = method.type as? ClassOrInterfaceType ?: return
        if (qualified(returnType) != USE_ANIM) return
        val constants = (method.findAll(FieldAccessExpr::class.java) + method.findAll(NameExpr::class.java)).filter { reference ->
            val field = runCatching { if (reference is NameExpr) reference.resolve() else (reference as FieldAccessExpr).resolve() }.getOrNull()
            field != null && runCatching { field.type.describe() }.getOrNull() == USE_ANIM && (reference !is NameExpr || reference.parentNode.orElse(null) !is FieldAccessExpr)
        }
        for (constant in constants) {
            val name = if (constant is FieldAccessExpr) constant.nameAsString else (constant as NameExpr).nameAsString
            require(name in setOf("NONE", "EAT", "DRINK")) { "1.21.1 UseAnim.$name of a dynamic food item has no proven 26.1.2 use effects: $constant" }
        }
        val names = method.findAll(ClassOrInterfaceType::class.java).filter { it !== returnType && it.parentNode.orElse(null) !is FieldAccessExpr && qualified(it) == USE_ANIM }
        require(names.isEmpty()) { "1.21.1 UseAnim value of a dynamic food item is not a constant: ${names.first().parentNode.orElse(names.first())}" }
        add(unit) {
            returnType.replace(StaticJavaParser.parseClassOrInterfaceType(ITEM_USE_ANIMATION))
            for (constant in constants) {
                val name = if (constant is FieldAccessExpr) constant.nameAsString else (constant as NameExpr).nameAsString
                constant.replace(StaticJavaParser.parseExpression("$ITEM_USE_ANIMATION.$name"))
            }
        }
        val others = unit.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "UseAnim" && qualified(it) == USE_ANIM } +
            unit.findAll(NameExpr::class.java).count { it.nameAsString == "UseAnim" }
        val owned = 1 + constants.count { it is FieldAccessExpr && (it.scope as? NameExpr)?.nameAsString == "UseAnim" }
        if (others == owned) add(unit) { unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == USE_ANIM } }
    }

    // Static and dynamic direct callers are owned by Neo2612StaticFoods. Keeping all caller rewrites in one planner
    // preserves each 1.21.1 query independently and prevents the dynamic-only target-order helper from claiming
    // LivingEntity#eat calls that require the source-order legacy implementation.

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val ITEM_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemExtension"
        const val FOOD_PROPERTIES = "net.minecraft.world.food.FoodProperties"
        const val DATA_COMPONENTS = "net.minecraft.core.component.DataComponents"
        const val BUILDER = "net.minecraft.world.food.FoodProperties.Builder"
        const val USE_ANIM = "net.minecraft.world.item.UseAnim"
        const val ITEM_USE_ANIMATION = "net.minecraft.world.item.ItemUseAnimation"
        val SOUNDS = setOf("getEatingSound", "getDrinkingSound")
        val BUILDER_STEPS = setOf("nutrition", "saturationModifier", "alwaysEdible", "fast", "effect", "build")
        val VALUE_ACCESSORS = setOf("nutrition", "saturation", "canAlwaysEat", "eatSeconds", "effects", "eatDurationTicks")
        // minecraft-patched-26.1.2.126-sources.jar
        const val ITEM_SHA256 = "ef86298f06ad1b1db649e668d1eedaa7a703a07f2cab154994f3df76086f6885"
        const val TAMABLE_SHA256 = "4fab4696aa0fd3e1418a766c783a7edb446cbb49549cc8d3168cb607174c7c76"
    }
}
