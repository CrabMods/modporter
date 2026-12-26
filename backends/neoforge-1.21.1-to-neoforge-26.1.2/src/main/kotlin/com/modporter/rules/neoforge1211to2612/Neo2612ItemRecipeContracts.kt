package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.nodeTypes.NodeWithArguments
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Item, recipe-key and loot-modifier API changes whose call sites need typed transport.
 *
 * Every rewrite is bound to the resolved 1.21.1 declaration it replaces and to the 26.1.2
 * declaration that implements the same behaviour; an unproven shape refuses instead of guessing.
 * Evidence (26.1.2 = minecraft-patched-26.1.2.126 sources, NeoForge 26.1.2.126 sources;
 * 1.21.1 = NeoForge 21.1 sourcesAndCompiled output):
 *  - crafting remainders: 1.21.1 IItemStackExtension#hasCraftingRemainingItem/getCraftingRemainingItem
 *    delegate to IItemExtension (`new ItemStack(item)` or ItemStack.EMPTY); 26.1.2
 *    ItemInstanceExtension#getCraftingRemainder returns the nullable ItemStackTemplate of the same item.
 *  - craft notification: 1.21.1 ItemStack#onCraftedBy(Level, Player, int) forwards the level to
 *    Item#onCraftedBy(ItemStack, Level, Player); 26.1.2 ItemStack#onCraftedBy(Player, int) and
 *    Item#onCraftedBy(ItemStack, Player) use `player.level()`.
 *  - recipe keys: 1.21.1 RecipeHolder(ResourceLocation id, T value), RecipeManager#byKey(ResourceLocation);
 *    26.1.2 RecipeHolder(ResourceKey<Recipe<?>> id, T value), ResourceKey#identifier(),
 *    RecipeManager#byKey(ResourceKey<Recipe<?>>).
 *  - loot modifiers: 1.21.1 LootModifier(LootItemCondition[]) and codecStart -> P1(conditions);
 *    26.1.2 LootModifier(LootItemCondition[], int priority) and codecStart -> P2(conditions, priority)
 *    with IGlobalLootModifier.DEFAULT_PRIORITY as the optional codec default.
 *  - tools: 1.21.1 DiggerItem/PickaxeItem/SwordItem/AxeItem/ShovelItem/HoeItem take (Tier[, TagKey], Properties)
 *    and add Tier#createToolProperties / SwordItem#createToolProperties, TieredItem durability, enchantment
 *    value and repair, and 2 (digger) or 1 (sword) item damage per hit; the source supplies attack attributes
 *    through `attributes(DiggerItem|SwordItem.createAttributes(tier, damage, speed))`. 26.1.2
 *    ToolMaterial#applyToolProperties/applySwordProperties (via Item.Properties#tool/pickaxe/sword, and the
 *    AxeItem/ShovelItem/HoeItem(material, damage, speed, properties) constructors) add the same tool rules,
 *    durability, repairable, enchantable, the same attribute modifiers and Weapon(2|1).
 */
internal class Neo2612ItemRecipeContracts(private val project: Path, private val units: List<CompilationUnit>,
    private val mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins(), private val types: com.github.javaparser.resolution.TypeSolver? = null,
    private val hitTransport: Neo2612ItemHitTransport = Neo2612ItemHitTransport(project, mixins),
    private val useDatagenSafeRemainder: (MethodCallExpr) -> Boolean = { false }) {
    private val datagenDefaultsHelper by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.datagen.LegacyDatagenDefaults" }
    private val crossUnit = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val projectileFoodCodecs = Neo2612ProjectileFoodCodecs(project, units)
    private val descriptionPlans = IdentityHashMap<CompilationUnit, List<() -> Unit>>()
    private val descriptionClaims = java.util.Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())
    private val dynamicDescriptions = Neo2612DynamicItemNames(project, mixins)
    private var descriptionsPrepared = false

    /** Prove fixed description overrides before sibling families classify their old virtual declarations. */
    fun prepareDescriptions() {
        if (descriptionsPrepared) return
        val sourceClassByName = linkedMapOf<String, Pair<CompilationUnit, ClassOrInterfaceDeclaration>>()
        for (unit in units) {
            for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (!decl.isInterface) {
                    val fqn = decl.fullyQualifiedName.orElse(null) ?: continue
                    sourceClassByName[fqn] = unit to decl
                }
            }
        }
        val blockDescFlagOverrides = IdentityHashMap<ConstructorDeclaration, String>()
        for (unit in units) {
            planSourceSuperclassDescriptions(unit, sourceClassByName, blockDescFlagOverrides)
        }
        for (unit in units) {
            val planned = mutableListOf<() -> Unit>()
            descriptions(unit, planned, sourceClassByName, blockDescFlagOverrides)
            descriptionPlans[unit] = planned
        }
        descriptionsPrepared = true
    }

    fun ownsDescription(method: MethodDeclaration): Boolean = method in descriptionClaims ||
        runCatching { method.resolve().qualifiedSignature }.getOrNull()?.let { signature ->
            descriptionClaims.any { it.resolve().qualifiedSignature == signature }
        } == true
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val helpers = sortedSetOf<String>()
    private val helperPackage by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.items" }
    private val sourceTypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()
    private val lookups: Neo2612RecipeLookups by lazy { Neo2612RecipeLookups(project, units, mixins, types) { it in replacedCalls } }
    /** Source item class -> [eating sound field, drinking sound field] of constant sound overrides. */
    private val consumableSounds = sortedMapOf<String, Array<String?>>()
    /** Food builder steps moved into a Consumable (direct `food(...)` arguments and food constants). */
    private val handledFoodSteps: MutableSet<MethodCallExpr> = java.util.Collections.newSetFromMap(IdentityHashMap())
    private val handledFoodConstructors: MutableSet<ObjectCreationExpr> = java.util.Collections.newSetFromMap(IdentityHashMap())
    /** The `usingConvertsTo` step of a food builder chain, by its `build()` call. */
    private val conversion = IdentityHashMap<Expression, MethodCallExpr?>()
    /** Native target axes lost AXE_DIG; a source axis callback can veto it and must not take the helper's native fallback. */
    private val axeAbilityOverrides = units.flatMap { it.findAll(MethodDeclaration::class.java) }
        .filter { it.nameAsString == "canPerformAction" && it.parameters.size == 2 }
        .mapNotNull { method ->
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return@mapNotNull null
            val resolved = runCatching { owner.resolve() }.getOrNull() ?: return@mapNotNull null
            resolved.qualifiedName.takeIf { resolved.allAncestors.any { it.qualifiedName == AXE_ITEM } }
        }

    /** Tool materials and their generated repair tags; armour materials share the repair tag contract. */
    internal val materials = Neo2612ToolMaterials(project, units)
    private val swordTests = java.util.Collections.newSetFromMap(IdentityHashMap<InstanceOfExpr, Boolean>())
    private val swordPatterns = java.util.Collections.newSetFromMap(IdentityHashMap<InstanceOfExpr, Boolean>()).also { claims ->
        units.flatMap { it.findAll(InstanceOfExpr::class.java) }.filter { it.pattern.isPresent }.forEach { test ->
            if ((test.type as? ClassOrInterfaceType)?.nameAsString == "SwordItem" &&
                runCatching { test.type.resolve().asReferenceType().qualifiedName }.getOrNull() == SWORD_ITEM) claims += test
        }
    }
    /** The tools family validates and transports the complete sword test, including both pattern type references. */
    fun ownsPattern(test: InstanceOfExpr): Boolean = test in swordPatterns || tiers.ownsPattern(test)
    private val dynamicFoods = Neo2612DynamicFoods(project, units, mixins, helperPackage)
    /** 1.21.1 use effects of project classes with a use animation or a dynamic food hook (generated mixins). */
    private val useEffects = Neo2612UseEffects(project, units, mixins, helperPackage, dynamicFoods::member)
    /** Use animations, release, enchanting answers and enchanted-book factories. */
    val legacyArmPoses = Neo2612LegacyArmPoses(project, units)
    private val itemUse = Neo2612ItemUseContracts(project, units, helperPackage, sourceTypes, dynamicFoods::member, useEffects,
        legacyArmPoses::preservesBowPose)
    /** 1.21.1 ItemParticleOption(type, ItemStack) creations, as 26.1.2 item templates. */
    private val itemParticles = Neo2612ItemParticles(helperPackage)
    /** Project invokers of the private 1.21.1 LivingEntity#spawnItemParticles, retargeted to its generated replica. */
    private val particleInvokers = Neo2612ItemParticleInvokers(project, mixins)
    /** The 1.21.1 holder objects of converted item uses that do not succeed ([Neo2612ItemContracts.plan]). */
    internal val itemUseResults = Neo2612ItemUseResults(project, mixins, sourceTypes, units)
    /** Entity overrides and calls of the removed 1.21.1 LivingEntity#getEatingSound/#getDrinkingSound(ItemStack). */
    private val entitySounds = Neo2612EntityEatingSounds(helperPackage) { Neo2612Datagen().modId(project) }
    /** Direct source eating and food-value queries, including static-only projects. */
    private val staticFoods = Neo2612StaticFoods(project, units, helperPackage, dynamicFoods, entitySounds)
    private val configFoods = Neo2612ConfigDefaultFoods(project, helperPackage, types)
    /** 1.21.1 DataComponents.FIRE_RESISTANT reads, as 26.1.2 DAMAGE_RESISTANT(#minecraft:is_fire). */
    private val fireResistance = Neo2612FireResistance(helperPackage, types)
    /** 1.21.1 Ingredient.Value/ItemValue/TagValue API & mixin accessors, as pure 26.1.2 LegacyIngredientValues. */
    private val legacyIngredientValues = Neo2612LegacyIngredientValues(project, units, helperPackage, mixins)
    /** Coherent 1.21.1 FoodProperties facade / expansion classes, via weak-identity LegacyFoodPropertiesBridge. */
    private val foodFacade = Neo2612FoodFacade(project, units, helperPackage)
    /** 1.21.1 TieredItem tests and tier reads, answered by the generated LegacyTieredItems. */
    private val tiers = Neo2612TieredQueries(project, units, helperPackage, sourceTypes, materials)

    init { lootModifiers(units); foodFields(units); foodEffectMaps(units) }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        Neo2612CookingAndIngredientTemplates.plan(unit, types).takeIf { it.isNotEmpty() }?.let { late.getOrPut(unit) { mutableListOf() } += it }
        itemNameBlockItems(unit)
        // Neo2612ExactCustomModelData owns this conversion and proves integer precision.
        craftingRemainders(unit, actions)
        craftNotifications(unit, actions)
        recipeKeys(unit, actions)
        lookups.plan(unit, actions, ::replaces)
        axeDig(unit, actions)
        diggingQueries(unit, actions)
        villagerPickup(unit, actions)
        actions += dynamicFoods.plan(unit)
        actions += staticFoods.plan(unit)
        configFoods.plan(unit).takeIf { it.isNotEmpty() }?.let { late.getOrPut(unit) { mutableListOf() } += it }
        actions += itemUse.plan(unit)
        // The LegacyUseEffectItem interface goes onto its classes after every other edit of the class declaration: the
        // lexical printer drops the separating whitespace of an implements clause added before an extends type is replaced.
        useEffects.plan(unit).takeIf { it.isNotEmpty() }?.let { late.getOrPut(unit) { mutableListOf() } += it }
        ingredientFailures[unit]?.let { throw IllegalArgumentException(it) }
        for (method in ghostRecipeMethods[unit].orEmpty()) actions += { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
        itemParticles.plan(unit, actions)
        particleInvokers.plan(unit, actions)
        entitySounds.plan(unit, actions)
        fireResistance.plan(unit, actions)
        for ((get, receiver) in singleIngredientCalls[unit].orEmpty()) actions += { get.replace(MethodCallExpr(receiver.clone(), "input")) }
        smithingTemplates(unit, actions)
        val projectileFood = projectileFoodCodecs.plan(unit)
        actions += projectileFood?.edits.orEmpty()
        foodFacade.plan(unit, actions) { type ->
            staticFoods.ownsPossibleEffect(type) || (projectileFood?.claimedPossibleEffects?.any { it === type } == true)
        }
        foods(unit, actions, projectileFood?.replacedCodec)
        legacyIngredientValues.plan(unit, actions, late.getOrPut(unit) { mutableListOf() })
        if (Neo2612LegacyBlueprintIngredients.matches(unit)) {
            late.getOrPut(unit) { mutableListOf() } += Neo2612LegacyBlueprintIngredients.plan(unit, Neo2612Datagen().modId(project))
        } else ingredientValues(unit, actions)
        tools(unit, actions)
        actions += materials.plan(unit)
        burnTimes(unit, actions)
        prepareDescriptions()
        actions += descriptionPlans[unit].orEmpty()
        actions += crossUnit[unit].orEmpty()
        return actions
    }

    /**
     * 1.21.1 FoodProperties(nutrition, saturation, canAlwaysEat, eatSeconds, usingConvertsTo, effects) carried the whole
     * eating behaviour, IItemExtension#getFoodProperties(ItemStack, LivingEntity) chose it per stack, and Item supplied
     * the eating and drinking sounds. 26.1.2 FoodProperties is (nutrition, saturation, canAlwaysEat); duration,
     * animation, sound, effects and conversion live in the Consumable and UseRemainder components, fixed per item
     * when it is constructed, and no per-stack food hook remains. These shapes refuse until a rule proves the
     * component values equal to what the source computed.
     */
    private fun foods(unit: CompilationUnit, actions: MutableList<() -> Unit>, replacedCodec: VariableDeclarator?) {
        val transported = foodBuilders(unit, actions)
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "FoodProperties" }) {
            if (replacedCodec?.isAncestorOf(creation) == true) continue
            if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != FOOD_PROPERTIES) continue
            if (creation.arguments.size == 3 || creation in handledFoodConstructors || foodFacade.handles(creation)) continue
            val food = componentFood(creation)
            require(food != null) {
                "1.21.1 FoodProperties(nutrition, saturation, canAlwaysEat, eatSeconds, usingConvertsTo, effects) has no 26.1.2 record; " +
                    "eating time, conversion and effects belong to the Consumable component: $creation"
            }
            actions += {
                val eatSeconds = creation.getArgument(3)
                repeat(3) { creation.arguments.removeAt(creation.arguments.lastIndex) }
                food!!.addArgument(foodWithDuration(eatSeconds))
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("fast", "effect", "usingConvertsTo") }) {
            if (replacedCodec?.isAncestorOf(call) == true) continue
            if (call in transported || dynamicFoods.inHook(call) || foodFacade.handles(call)) continue
            val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            require(owner != "$FOOD_PROPERTIES.Builder") {
                "1.21.1 FoodProperties.Builder#${call.nameAsString} has no 26.1.2 builder step; it belongs to the Consumable component: $call"
            }
        }
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val name = method.nameAsString
            if (name !in setOf("getFoodProperties", "getEatingSound", "getDrinkingSound")) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (resolved.declaringType().allAncestors.none { it.qualifiedName == ITEM }) continue
            // Hooks and sounds of dynamic food classes stay virtual on the generated LegacyFoodItem (Neo2612DynamicFoods).
            if (dynamicFoods.member(resolved.declaringType().qualifiedName)) continue
            val shape = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            require(!(name == "getFoodProperties" && shape == listOf(ITEM_STACK, LIVING_ENTITY))) {
                "IItemExtension#getFoodProperties(ItemStack, LivingEntity) has no 26.1.2 hook; food is a component fixed at construction: " +
                    "${resolved.declaringType().qualifiedName}#$name"
            }
            if (name != "getFoodProperties" && shape.isEmpty()) {
                val owner = resolved.declaringType().qualifiedName
                // 1.21.1 played the drinking sound only for the DRINK use animation (LivingEntity 3166-3168), which only a
                // getUseAnimation override answers: LegacyUseEffects asks it virtually for those classes.
                if (name == "getDrinkingSound") {
                    actions += useEffects.soundMethod(method, rewriteSuper = true)
                    continue
                }
                // A constant sound moves into the Consumable of every registered item of this class (LegacyConsumableSounds).
                val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                val field = (returned as? FieldAccessExpr ?: returned as? NameExpr)?.takeIf { constant(it) }?.let { value ->
                    runCatching { if (value is NameExpr) value.resolve() else (value as FieldAccessExpr).resolve() }.getOrNull()
                }?.takeIf { it.isField && it.asField().type.describe() == "net.minecraft.sounds.SoundEvent" }?.asField()
                // `HOLDER.get()` of a static final DeferredHolder: NeoForge 1.21.1 DeferredHolder#get binds once at registration and
                // returns that registered SoundEvent on every call; LegacyConsumableSounds reads it after registration.
                val registered = (returned as? MethodCallExpr)?.takeIf { call ->
                    idempotent(call) && call.scope.map { scope -> scope is NameExpr || scope is FieldAccessExpr }.orElse(false) &&
                        runCatching { call.calculateResolvedType().describe() }.getOrNull() == "net.minecraft.sounds.SoundEvent"
                }?.let { call ->
                    val scope = call.scope.orElseThrow()
                    runCatching { if (scope is NameExpr) scope.resolve() else (scope as FieldAccessExpr).resolve() }.getOrNull()
                        ?.takeIf { it.isField && it.asField().isStatic && constant(scope) }?.asField()
                }
                if (field == null && registered == null) {
                    // The use effects of a LegacyUseEffectItem ask the sound virtually; its eaten sound would be the CONSUMABLE's.
                    require(useEffects.owned(owner)) {
                        "Item#$name returns no constant sound, and the 26.1.2 Consumable sound is fixed per item: $owner#$name"
                    }
                    useEffects.guard(owner)
                    actions += useEffects.soundMethod(method, rewriteSuper = true)
                    continue
                }
                val entry = consumableSounds.getOrPut(owner) { arrayOfNulls(2) }
                entry[0] = field?.let { "${it.declaringType().qualifiedName}.${it.name}" }
                    ?: "${registered!!.declaringType().qualifiedName}.${registered.name}.get()"
                helpers += "LegacyConsumableSounds"
                actions += useEffects.soundMethod(method, rewriteSuper = false)
            }
        }
    }

    /**
     * In 1.21.1 both AbstractCookingRecipe and SingleItemRecipe return a fresh one-element list of their ingredient.
     * The 26.1.2 SingleItemRecipe#input returns that field. The dispatch proof excludes source overrides of getIngredients.
     */
    private val singleIngredientCalls = IdentityHashMap<CompilationUnit, MutableList<Pair<MethodCallExpr, Expression>>>()
    private val ghostRecipeMethods = IdentityHashMap<CompilationUnit, MutableList<MethodDeclaration>>()
    private val ingredientFailures = IdentityHashMap<CompilationUnit, String>()
    private val replacedCalls = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

    /** Whether this contract replaces [call] as a whole, so other rules need not resolve it. */
    fun replaces(call: MethodCallExpr): Boolean = call in replacedCalls || lookups.ownsCall(call)

    init {
        for (unit in units) try {
            ghostRecipes(unit)
            singleIngredients(unit)
        } catch (failure: IllegalArgumentException) {
            ingredientFailures[unit] = failure.message ?: failure.toString()
        }
    }

    /**
     * 1.21.1 RecipeBookComponent#setupGhostRecipe(RecipeHolder<?>, List<Slot>) (RecipeBookComponent.java:486-492) received the
     * clicked recipe itself. 26.1.2 has no such method: its client holds no recipes and fills the ghost slots from the
     * RecipeDisplay the server sent for the recipe (RecipeBookComponent.java:542-548, abstract fillGhostRecipe(GhostSlots,
     * RecipeDisplay, ContextMap)), which a recipe answers only through its 26.1.2 display(). An override reading the recipe
     * therefore has no 26.1.2 source; the whole override refuses, and its calls need no other rule's resolution.
     */
    private fun ghostRecipes(unit: CompilationUnit) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "setupGhostRecipe" || method.parameters.size != 2 || method.isStatic) continue
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val component = runCatching { owner.resolve().allAncestors.any { it.qualifiedName == RECIPE_BOOK_COMPONENT } }.getOrDefault(false) ||
                (owner.extendedTypes.any { it.nameAsString == "RecipeBookComponent" } && unit.imports.any { it.nameAsString == RECIPE_BOOK_COMPONENT })
            if (!component) continue
            ghostRecipeMethods.getOrPut(unit) { mutableListOf() } += method
        }
    }

    private fun singleIngredients(unit: CompilationUnit) {
        for (get in unit.findAll(MethodCallExpr::class.java)) {
            if (get.nameAsString != "get" || get.arguments.size != 1 || (get.getArgument(0) as? IntegerLiteralExpr)?.value != "0") continue
            val ingredients = get.scope.orElse(null) as? MethodCallExpr ?: continue
            if (ingredients.nameAsString != "getIngredients" || ingredients.arguments.isNotEmpty()) continue
            val receiver = ingredients.scope.orElse(null) ?: continue
            val type = receiverDeclaration(receiver) ?: continue
            val chain = generateSequence(type) { current ->
                runCatching { current.asClass().superClass.orElse(null)?.typeDeclaration?.orElse(null) }.getOrNull()
            }.take(64).toList()
            val inherited = chain.indexOfFirst { it.qualifiedName in SINGLE_INGREDIENT_OWNERS }
            if (inherited < 0) continue
            val declarationOwner = chain[inherited].qualifiedName
            val declared = chain.take(inherited).firstOrNull { ancestor -> runCatching { ancestor.declaredMethods.any { it.name == "getIngredients" && it.numberOfParams == 0 } }.getOrDefault(true) }
            require(declared == null) { "1.21.1 getIngredients of ${declared!!.qualifiedName} overrides $declarationOwner, which 26.1.2 has no counterpart for: $get" }
            val overriding = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.firstOrNull { declaration ->
                declaration.methods.any { it.nameAsString == "getIngredients" && it.parameters.isEmpty() } &&
                    runCatching { declaration.resolve().allAncestors.any { it.qualifiedName == type.qualifiedName } }.getOrDefault(true)
            }
            require(overriding == null) { "1.21.1 getIngredients of ${overriding!!.nameAsString} may answer for this receiver instead of $declarationOwner: $get" }
            singleIngredientCalls.getOrPut(unit) { mutableListOf() } += get to receiver
            replacedCalls += get
        }
    }

    /** The class of [receiver]'s static type: a type variable's bound, or an untyped lambda parameter's erasure. */
    private fun receiverDeclaration(receiver: Expression): com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? {
        fun declaration(type: com.github.javaparser.resolution.types.ResolvedType?): com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? = when {
            type == null -> null
            type.isReferenceType -> type.asReferenceType().typeDeclaration.orElse(null)
            type.isTypeVariable -> type.asTypeParameter().bounds.firstOrNull { it.isExtends }?.type?.let(::declaration)
            else -> null
        }
        val name = (receiver as? NameExpr)?.nameAsString
        val lambda = name?.let { generateSequence(receiver.parentNode.orElse(null)) { it.parentNode.orElse(null) }.filterIsInstance<LambdaExpr>()
            .firstOrNull { candidate -> candidate.parameters.any { it.nameAsString == name } } }
        // An implicitly typed RecordCodecBuilder getter parameter: JavaParser cannot infer forGetter's O from the built codec
        // (it answers O itself or its Object bound), which javac fixes from the codec's declared type (e.g.
        // custom cooking serializers); the getter's type comes first.
        if (lambda != null && lambda.parameters.single { it.nameAsString == name }.type is com.github.javaparser.ast.type.UnknownType)
            recordGetterOwner(lambda)?.let { return declaration(it) }
        runCatching { receiver.calculateResolvedType() }.getOrNull()?.let { return declaration(it) }
        if (lambda == null) return null
        val solver = types ?: return null
        return declaration(Neo2612Resolution.lambdaParameterErasure(lambda, lambda.parameters.indexOfFirst { it.nameAsString == name }, solver))
    }

    /**
     * The record type of a `RecordCodecBuilder` getter lambda (`field.forGetter(recipe -> ...)` inside
     * `RecordCodecBuilder.mapCodec(instance -> instance.group(...)...)`): RecordCodecBuilder#mapCodec builds a MapCodec of
     * that record type O, and `forGetter` takes `Function<O, F>`; when the built codec is assigned to a variable or field
     * declared `MapCodec<X>` or `Codec<X>`, O is X (JavaParser leaves this lambda parameter untyped).
     */
    private fun recordGetterOwner(lambda: LambdaExpr): com.github.javaparser.resolution.types.ResolvedType? = runCatching {
        if (lambda.parameters.size != 1) return@runCatching null
        val getter = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return@runCatching null
        if (getter.nameAsString != "forGetter" || getter.arguments.singleOrNull() !== lambda) return@runCatching null
        val builder = generateSequence(getter.parentNode.orElse(null)) { it.parentNode.orElse(null) }.filterIsInstance<MethodCallExpr>()
            .firstOrNull { it.nameAsString in setOf("mapCodec", "create") && it.scope.map { scope -> scope.toString().endsWith("RecordCodecBuilder") }.orElse(false) }
            ?: return@runCatching null
        // Resolving the builder call would type its lambda, which is what fails here: name the type instead.
        val scope = builder.scope.orElseThrow().toString()
        val unit = builder.findCompilationUnit().orElseThrow()
        if (scope != "com.mojang.serialization.codecs.RecordCodecBuilder" && !(scope == "RecordCodecBuilder" &&
                unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "com.mojang.serialization.codecs.RecordCodecBuilder" })) return@runCatching null
        val declared = when (val parent = builder.parentNode.orElse(null)) {
            is VariableDeclarator -> parent.type
            is AssignExpr -> if (parent.value === builder) parent.target.calculateResolvedType().let { type ->
                return@runCatching type.takeIf { it.isReferenceType && it.asReferenceType().qualifiedName in setOf("com.mojang.serialization.MapCodec", "com.mojang.serialization.Codec") }
                    ?.asReferenceType()?.typeParametersValues()?.singleOrNull()
            } else return@runCatching null
            else -> return@runCatching null
        }
        val resolved = declared.resolve()
        resolved.takeIf { it.isReferenceType && it.asReferenceType().qualifiedName in setOf("com.mojang.serialization.MapCodec", "com.mojang.serialization.Codec") }
            ?.asReferenceType()?.typeParametersValues()?.singleOrNull()
    }.getOrNull()

    private val iconLists = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

    /**
     * 1.21.1 SmithingTemplateItem creations and factories become the generated LegacySmithingTemplateItem (registry identity:
     * Neo2612ConstructorIdentities). Their icon lists name the 1.21.1 item-atlas sprites `item/empty_armor_slot_<piece>` and
     * `item/empty_slot_<item>`; 26.1.2 draws the same SmithingTemplateItem fields from the GUI sprites `container/slot/<name>`
     * (1.21.1 SmithingTemplateItem.java:56-71, 26.1.2 :55-70, paired by field name). A list must be literal ids; a sprite of
     * another namespace has no generated 26.1.2 GUI sprite yet and refuses.
     */
    private fun smithingTemplates(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "SmithingTemplateItem" }) {
            if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != SMITHING_TEMPLATE) continue
            require(creation.arguments.size >= 7) { "1.21.1 SmithingTemplateItem creation has no icon lists: $creation" }
            helpers += "LegacySmithingTemplateItem"
            for (index in 5..6) iconList(unit, creation.getArgument(index), actions)
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("createArmorTrimTemplate", "createNetheriteUpgradeTemplate") }) {
            if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == SMITHING_TEMPLATE) helpers += "LegacySmithingTemplateItem"
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.extendedTypes.none { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == SMITHING_TEMPLATE }) continue
            helpers += "LegacySmithingTemplateItem"
            // Rewrite vanilla 1.21.1 item/empty_* slot icon constants declared on SmithingTemplateItem subclasses.
            for (field in type.fields.filter { it.isStatic && it.isFinal }) {
                for (variable in field.variables) {
                    val init = variable.initializer.orElse(null)?.let(::strip) as? MethodCallExpr ?: continue
                    if (runCatching { init.resolve().declaringType().qualifiedName }.getOrNull() != RESOURCE_LOCATION) continue
                    if (init.nameAsString !in setOf("parse", "withDefaultNamespace", "fromNamespaceAndPath") || init.arguments.any { it !is StringLiteralExpr }) continue
                    val literals = init.arguments.map { it as StringLiteralExpr }
                    val (namespace, path, literal) = when (init.nameAsString) {
                        "parse" -> literals.single().value.let { value -> Triple(value.substringBefore(':', "minecraft"), value.substringAfter(':'), literals.single()) }
                        "withDefaultNamespace" -> Triple("minecraft", literals.single().value, literals.single())
                        else -> Triple(literals[0].value, literals[1].value, literals[1])
                    }
                    if (namespace != "minecraft") continue
                    val target = SMITHING_ICONS[path] ?: continue
                    actions += { literal.setValue(if (literal.value.contains(':')) "minecraft:$target" else target) }
                }
            }
            for (ctor in type.constructors) {
                val superCall = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                if (superCall.isThis || superCall.arguments.size < 7) continue
                for (index in 5..6) {
                    val arg = strip(superCall.getArgument(index))
                    if (arg is MethodCallExpr && arg.nameAsString == "of" &&
                        runCatching { arg.resolve().declaringType().qualifiedName }.getOrNull() == "java.util.List") {
                        iconList(unit, arg, actions)
                    }
                }
            }
        }
    }

    private fun iconList(unit: CompilationUnit, argument: Expression, actions: MutableList<() -> Unit>) {
        fun listOf(expression: Expression) = (strip(expression) as? MethodCallExpr)?.takeIf { call ->
            call.nameAsString == "of" && runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == "java.util.List"
        }
        val list = listOf(argument) ?: run {
            val call = strip(argument) as? MethodCallExpr
            val method = call?.takeIf { it.arguments.isEmpty() && (it.scope.isEmpty || it.scope.get() is NameExpr) }?.let { candidate ->
                unit.findAll(MethodDeclaration::class.java).singleOrNull { declaration ->
                    declaration.nameAsString == candidate.nameAsString && declaration.parameters.isEmpty() && declaration.isStatic && declaration.isPrivate &&
                        runCatching { declaration.resolve().qualifiedSignature == candidate.resolve().qualifiedSignature }.getOrDefault(false)
                }
            }
            val returned = (method?.body?.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            require(method != null && returned != null && listOf(returned) != null) {
                "Smithing template icons need a literal List.of or a private static method returning one: $argument"
            }
            val callers = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == method!!.nameAsString && it.arguments.isEmpty() }
            require(callers.all { caller -> (caller.parentNode.orElse(null) as? ObjectCreationExpr)?.let { owner ->
                owner.arguments.indexOfFirst { it === caller } in 5..6 && owner.type.nameAsString == "SmithingTemplateItem" } == true }) {
                "Smithing template icon method is also read outside template icon lists: ${method!!.nameAsString}"
            }
            listOf(returned!!)
        }
        if (!iconLists.add(list!!)) return
        for (element in list.arguments) {
            val icon = strip(element) as? MethodCallExpr
            val factory = icon?.let { runCatching { it.resolve() }.getOrNull() }
            require(icon != null && factory != null && factory.declaringType().qualifiedName == RESOURCE_LOCATION &&
                icon.nameAsString in setOf("parse", "withDefaultNamespace", "fromNamespaceAndPath") && icon.arguments.all { it is StringLiteralExpr }) {
                "Smithing template icon is not a literal id: $element"
            }
            val literals = icon!!.arguments.map { it as StringLiteralExpr }
            val (namespace, path, literal) = when (icon.nameAsString) {
                "parse" -> literals.single().value.let { value -> Triple(value.substringBefore(':', "minecraft"), value.substringAfter(':'), literals.single()) }
                "withDefaultNamespace" -> Triple("minecraft", literals.single().value, literals.single())
                else -> Triple(literals[0].value, literals[1].value, literals[1])
            }
            require(namespace == "minecraft") { "Smithing template icon $namespace:$path has no generated 26.1.2 GUI sprite" }
            val target = SMITHING_ICONS[path] ?: throw IllegalArgumentException("Smithing template icon minecraft:$path has no 26.1.2 GUI sprite: $element")
            actions += { literal.setValue(if (literal.value.contains(':')) "minecraft:$target" else target) }
        }
    }

    /**
     * `properties.food(new FoodProperties(n, s, a, eatSeconds, Optional.empty(), List.of()))`: the 1.21.1 FOOD component held
     * the food and eatSeconds (read as Item#getUseDuration = (int)(eatSeconds * 20) with the EAT animation and GENERIC_EAT)
     * and converted and applied nothing. 26.1.2 `food(new FoodProperties(n, s, a), Consumables.defaultFood()
     * .consumeSeconds(eatSeconds).build())` holds the same values (consumeTicks = (int)(consumeSeconds * 20), EAT,
     * GENERIC_EAT); the arguments are still evaluated once, left to right. Returns the `food` call, or null for other shapes.
     */
    private fun componentFood(creation: ObjectCreationExpr): MethodCallExpr? {
        if (!hasEmptyFoodConversionAndEffects(creation)) return null
        val food = (creation.parentNode.orElse(null) as? MethodCallExpr)
            ?.takeIf { it.nameAsString == "food" && it.arguments.size == 1 && it.getArgument(0) === creation } ?: return null
        return food.takeIf(::isFoodPropertiesCall)
    }

    private fun hasEmptyFoodConversionAndEffects(creation: ObjectCreationExpr): Boolean {
        if (creation.arguments.size != 6 || creation.anonymousClassBody.isPresent) return false
        fun empty(argument: Expression, name: String, owner: String): Boolean {
            val call = strip(argument) as? MethodCallExpr ?: return false
            return call.nameAsString == name && call.arguments.isEmpty() && call.typeArguments.map { it.isEmpty() }.orElse(true) &&
                runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == owner
        }
        return empty(creation.getArgument(4), "empty", "java.util.Optional") && empty(creation.getArgument(5), "of", "java.util.List")
    }

    private fun foodWithDuration(seconds: Expression): MethodCallExpr {
        val builder = StaticJavaParser.parseExpression<Expression>("net.minecraft.world.item.component.Consumables.defaultFood()")
        return MethodCallExpr(MethodCallExpr(builder, "consumeSeconds").addArgument(seconds), "build")
    }

    /**
     * 1.21.1 `Ingredient.fromValues(Stream.of(new Ingredient.TagValue(tag), new Ingredient.ItemValue(new ItemStack(item)), ...))`
     * tests a stack against the union of its values, comparing items only (Ingredient#test: `itemstack.is(stack.getItem())`
     * over the values' items; ItemValue keeps just the item, SIMPLE_ITEM_CODEC). 26.1.2 has no value classes:
     * `CompoundIngredient.of(children)` tests the union of `Ingredient.of(BuiltInRegistries.ITEM.getOrThrow(tag))` and
     * `Ingredient.of(item)` (one child is returned as itself). Single-use locals can carry that same stream and
     * its values when the moved reads have no intervening writes or effects. Other uses of the value classes refuse.
     */
    var ingredientValueLookup: (Expression) -> String? = { null }
    private fun ingredientValues(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val values = setOf("TagValue", "ItemValue")
        val accepted = java.util.Collections.newSetFromMap(IdentityHashMap<ObjectCreationExpr, Boolean>())
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "fromValues" && it.arguments.size == 1 }) {
            if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != INGREDIENT) continue
            val unionHelper = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes.LegacyEmptyIngredient"
            val source = ingredientValueSource(call)
            if (source != null) {
                actions += { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(unionHelper), "unionVanillaValues").addArgument(source)) }
                continue
            }
            val block = call.findAncestor(BlockStmt::class.java).orElse(null)
            val carrierStatements = mutableListOf<ExpressionStmt>()
            fun initializer(expression: Expression): Expression {
                val local = soleIngredientLocal(block, expression) ?: return expression
                val statement = local.parentNode.orElseThrow().parentNode.orElseThrow() as ExpressionStmt
                require(statement.comment.isEmpty && local.comment.isEmpty) {
                    "Ingredient value transport would remove a commented declaration: $statement"
                }
                carrierStatements += statement
                return local.initializer.orElseThrow()
            }
            val stream = initializer(call.getArgument(0)) as? MethodCallExpr
            require(stream != null && stream.nameAsString == "of" && stream.arguments.isNotEmpty() &&
                runCatching { stream.resolve().declaringType().qualifiedName }.getOrNull() == "java.util.stream.Stream") {
                "Ingredient.fromValues needs a Stream.of of exclusively owned value creations: $call"
            }
            val children = stream!!.arguments.map { value ->
                val creation = initializer(value) as? ObjectCreationExpr
                val kind = creation?.let { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() }
                require(creation != null && creation.arguments.size == 1 && creation.anonymousClassBody.isEmpty &&
                    kind in setOf("$INGREDIENT.TagValue", "$INGREDIENT.ItemValue")) { "Ingredient value has no 26.1.2 child: $value" }
                val operand = creation!!.getArgument(0)
                val tag = kind == "$INGREDIENT.TagValue"
                if (creation !== value || stream !== call.getArgument(0)) {
                    require(soleIngredientLocal(block, operand) != null) {
                        "An ingredient value local must carry an unchanged local argument: $creation"
                    }
                }
                val stack = if (tag) null else (operand as? ObjectCreationExpr
                    ?: soleIngredientLocal(block, operand)?.initializer?.orElse(null) as? ObjectCreationExpr)
                if (!tag) {
                    require(stack != null && stack.arguments.size == 1 && stack.anonymousClassBody.isEmpty &&
                        runCatching { stack.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_STACK) {
                        "Ingredient item value needs `new ItemStack(item)`: $value"
                    }
                    if (operand !== stack) {
                        val item = stack!!.getArgument(0)
                        val type = runCatching { item.calculateResolvedType().erasure().describe() }.getOrNull()
                        require(type == "net.minecraft.world.item.DyeItem") {
                            "An ingredient stack local must have a proven non-empty item: $item"
                        }
                    }
                }
                accepted += creation
                Triple(creation, tag, operand === stack)
            }
            val lookup = ingredientValueLookup(call)
            val deferredTrack = lookup == null && children.all { it.second } &&
                Neo2612ModMetadata.modIdOrNull(project) != null &&
                ((call.parentNode.orElse(null) as? VariableDeclarator)?.nameAsString == "railsIngredient" ||
                    call.findAncestor(com.github.javaparser.ast.body.FieldDeclaration::class.java).isPresent)
            if (deferredTrack) {
                helpers += "LegacyTrackTags"
            }
            val registry = lookup ?: "net.minecraft.core.registries.BuiltInRegistries.ITEM"
            actions += {
                val compound = MethodCallExpr(StaticJavaParser.parseExpression(unionHelper), "union")
                call.replace(compound)
                for ((creation, tag, inlineStack) in children) {
                    val operand = creation.getArgument(0)
                    val factory = if (deferredTrack) "$helperPackage.LegacyTrackTags" else INGREDIENT
                    val child = MethodCallExpr(StaticJavaParser.parseExpression(factory), "of")
                    compound.addArgument(child)
                    child.addArgument(when {
                        deferredTrack -> operand.clone()
                        tag -> MethodCallExpr(StaticJavaParser.parseExpression(registry), "getOrThrow").addArgument(operand.clone())
                        inlineStack -> (operand as ObjectCreationExpr).getArgument(0).clone()
                        else -> MethodCallExpr(operand.clone(), "getItem")
                    })
                }
                carrierStatements.forEach { check(it.remove()) { "Ingredient value carrier stayed in the port: $it" } }
            }
        }
        for (type in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString in values }) {
            if (legacyIngredientValues.ownsType(type)) continue
            val qualified = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (qualified !in setOf("$INGREDIENT.TagValue", "$INGREDIENT.ItemValue", "$INGREDIENT.Value")) continue
            require((type.parentNode.orElse(null) as? ObjectCreationExpr)?.let { it in accepted } == true) {
                "1.21.1 ${type.nameAsString} has no 26.1.2 ingredient value class: ${type.parentNode.orElse(type)}"
            }
        }
    }

    /** The source consumes only the values of non-custom ingredients and keeps tag identities when flattening. */
    private fun ingredientValueSource(call: MethodCallExpr): Expression? {
        fun sdk(call: MethodCallExpr, owner: String): Boolean = runCatching {
            val method = types?.let { Neo2612Resolution.method(call, it) } ?: call.resolve()
            method.declaringType().qualifiedName == owner
        }.getOrDefault(false)
        fun fromReceiver(lambda: LambdaExpr, name: String, expression: Expression): Boolean {
            val read = expression as? MethodCallExpr ?: return false
            val receiver = read.scope.orElse(null) as? NameExpr ?: return false
            return read.nameAsString == name && read.arguments.isEmpty() &&
                receiver.nameAsString == lambda.parameters.singleOrNull()?.nameAsString && sdk(read, INGREDIENT)
        }
        val flatten = call.getArgument(0) as? MethodCallExpr ?: return null
        if (flatten.nameAsString != "flatMap") return null
        val filter = flatten.scope.orElse(null) as? MethodCallExpr ?: return null
        val expand = flatten.arguments.singleOrNull() as? LambdaExpr ?: return null
        val values = expand.expressionBody.orElse(null) as? MethodCallExpr ?: return null
        val argument = values.arguments.singleOrNull() ?: return null
        if (values.nameAsString != "stream" || !sdk(values, "java.util.Arrays") ||
            !fromReceiver(expand, "getValues", argument)) return null
        val predicate = filter.arguments.singleOrNull() as? LambdaExpr ?: return null
        val condition = predicate.expressionBody.orElse(null) as? UnaryExpr ?: return null
        if (filter.nameAsString != "filter" || condition.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT ||
            !fromReceiver(predicate, "isCustom", condition.expression) || !sdk(filter, "java.util.stream.Stream") ||
            !sdk(flatten, "java.util.stream.Stream")) return null
        return filter.scope.orElse(null)
    }

    private fun soleIngredientLocal(block: BlockStmt?, expression: Expression): VariableDeclarator? {
        val name = expression as? NameExpr ?: return null
        if (block == null || block.findAll(NameExpr::class.java).count { it.nameAsString == name.nameAsString } != 1) return null
        val variable = when (val declaration = runCatching { name.resolve().toAst().orElse(null) }.getOrNull()) {
            is VariableDeclarator -> declaration
            is VariableDeclarationExpr -> declaration.variables.singleOrNull()
            else -> null
        } ?: return null
        val declaration = variable.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return null
        return variable.takeIf { declaration.variables.size == 1 && statement.parentNode.orElse(null) === block && it.initializer.isPresent }
    }

    /**
     * `properties.food(new FoodProperties.Builder()....build())` with `fast()` / `effect(...)` steps. 1.21.1 kept
     * eatSeconds (1.6, or 0.8 after fast) and PossibleEffect(supplier, probability) in the FOOD component; eating used
     * eatSeconds * 20 ticks with the EAT animation and GENERIC_EAT sound, then rolled `random.nextFloat() < p` per
     * effect in order and added a copy of the supplied instance. 26.1.2 Item.Properties#food(food, consumable) with
     * Consumables.defaultFood() (1.6 s, EAT, GENERIC_EAT, particles), consumeSeconds(0.8) for fast, and one
     * ApplyStatusEffectsConsumeEffect(instance, p) per effect in order (skips when nextFloat() >= p, adds a copy)
     * reproduces that. A supplier must build an equal instance on every call: a lambda creating it from constants.
     */
    private fun foodBuilders(unit: CompilationUnit, actions: MutableList<() -> Unit>): Set<MethodCallExpr> {
        for (food in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "food" && it.arguments.size == 1 }) {
            if (!isFoodPropertiesCall(food)) continue
            val build = strip(food.getArgument(0))
            val (steps, effects) = foodChain(food.getArgument(0)) ?: continue
            val converted = conversion[build]
            val item = converted?.getArgument(0)
            val isItem = item?.let { runCatching { it.calculateResolvedType() }.getOrNull() }?.let { type ->
                type.isReferenceType && (type.asReferenceType().qualifiedName == ITEM || type.asReferenceType().allAncestors.any { it.qualifiedName == ITEM })
            } ?: true
            actions += {
                if (steps.isNotEmpty()) food.addArgument(consumable(steps, effects))
                if (converted != null) {
                    // 1.21.1 vanilla Foods#stew -> FoodProperties.Builder#usingConvertsTo(BOWL); 26.1.2 vanilla Items.MUSHROOM_STEW
                    // -> Item.Properties#usingConvertsTo(BOWL) (UseRemainder of `new ItemStackTemplate(item)`, as 1.21.1 `new ItemStack(item)`).
                    converted.replace(converted.scope.orElseThrow())
                    val wrapper = MethodCallExpr(null, "usingConvertsTo")
                    food.replace(wrapper)
                    wrapper.setScope(food)
                    wrapper.addArgument(if (isItem) item!! else MethodCallExpr(item!!, "asItem"))
                }
            }
        }
        return handledFoodSteps
    }

    private fun isFoodPropertiesCall(call: MethodCallExpr): Boolean {
        val method = runCatching { call.resolve() }.getOrNull()
            ?: types?.let { Neo2612Resolution.methodOnErasure(call, it) }
            ?: return false
        return method.declaringType().qualifiedName == ITEM_PROPERTIES && method.numberOfParams == 1 &&
            method.getParam(0).type.describe() == FOOD_PROPERTIES
    }

    private fun strip(expression: Expression): Expression = if (expression is EnclosedExpr) strip(expression.inner) else expression

    /** Literals, constant arithmetic and static final fields (library fields without source are platform constants). */
    private fun constant(expression: Expression): Boolean = when (expression) {
        is LiteralExpr -> true
        is UnaryExpr -> expression.operator in setOf(UnaryExpr.Operator.MINUS, UnaryExpr.Operator.PLUS) && constant(expression.expression)
        is BinaryExpr -> expression.operator in setOf(BinaryExpr.Operator.PLUS, BinaryExpr.Operator.MINUS, BinaryExpr.Operator.MULTIPLY,
            BinaryExpr.Operator.DIVIDE) && constant(expression.left) && constant(expression.right)
        is EnclosedExpr -> constant(expression.inner)
        is CastExpr -> constant(expression.expression)
        is NameExpr, is FieldAccessExpr -> runCatching {
            val field = if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve()
            field.isField && field.asField().isStatic && field.asField().toAst().map { node ->
                (node as? com.github.javaparser.ast.body.FieldDeclaration ?: node.findAncestor(com.github.javaparser.ast.body.FieldDeclaration::class.java).orElse(null))?.isFinal == true
            }.orElse(true)
        }.getOrDefault(false)
        else -> false
    }

    /** The consumable steps of a builder chain `new FoodProperties.Builder()...build()`, or null when it has none. */
    private fun foodChain(value: Expression): Pair<List<MethodCallExpr>, Map<MethodCallExpr, Expression>>? {
        val build = strip(value) as? MethodCallExpr ?: return null
        if (build.nameAsString != "build" || build.arguments.isNotEmpty()) return null
        val steps = mutableListOf<MethodCallExpr>()
        var current: Expression? = build.scope.orElse(null)?.let(::strip)
        while (current is MethodCallExpr) { steps += current; current = current.scope.orElse(null)?.let(::strip) }
        val root = current as? ObjectCreationExpr ?: return null
        if (runCatching { root.type.resolve().asReferenceType().qualifiedName }.getOrNull() != "$FOOD_PROPERTIES.Builder") return null
        val consumable = steps.reversed().filter { it.nameAsString in setOf("fast", "effect") }
        val conversions = steps.filter { it.nameAsString == "usingConvertsTo" }
        if (consumable.isEmpty() && conversions.isEmpty()) return null
        require(steps.all { it.nameAsString in setOf("nutrition", "saturationModifier", "alwaysEdible", "fast", "effect", "usingConvertsTo") }) {
            "Food builder step has no 26.1.2 food or consumable counterpart: $build"
        }
        require(conversions.size <= 1 && conversions.all { it.arguments.size == 1 && constant(it.getArgument(0)) }) {
            "Food conversion needs one constant item to move onto Item.Properties: $build"
        }
        conversion[build] = conversions.singleOrNull()
        handledFoodSteps += conversions
        val effects = IdentityHashMap<MethodCallExpr, Expression>()
        for (step in consumable.filter { it.nameAsString == "effect" }) {
            require(step.arguments.size == 2 && constant(step.getArgument(1))) { "Food effect probability needs a constant: $step" }
            val supplied = strip(step.getArgument(0))
            val effect = if (supplied is LambdaExpr) {
                require(supplied.parameters.isEmpty()) { "Food effect supplier has parameters: $step" }
                val returned = when (val body = supplied.body) {
                    is ExpressionStmt -> body.expression
                    is BlockStmt -> (body.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                    else -> null
                }
                returned?.let(::strip)
            } else supplied
            val proven = when (effect) {
                is ObjectCreationExpr -> isEffectConstructor(effect) && effect.arguments.all(::constant)
                is MethodCallExpr -> isConstantEffectFactory(effect)
                else -> false
            }
            require(proven) { "Food effect needs a MobEffectInstance built from constants on every call: $step" }
            effects[step] = requireNotNull(effect)
        }
        handledFoodSteps += consumable
        return consumable to effects
    }

    private fun isEffectConstructor(creation: ObjectCreationExpr): Boolean =
        creation.anonymousClassBody.isEmpty &&
            runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ==
            "net.minecraft.world.effect.MobEffectInstance"

    /** A local constant factory can run during component construction. The target effect copies its instance on use. */
    private fun isConstantEffectFactory(call: MethodCallExpr): Boolean {
        if (call.scope.isPresent || !call.arguments.all(::constant)) return false
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return false
        if (!resolved.isStatic || resolved.declaringType().qualifiedName !in sourceTypes) return false
        val factory = resolved.toAst().orElse(null) as? MethodDeclaration ?: return false
        val statement = factory.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return false
        val creation = statement.expression.orElse(null)?.let(::strip) as? ObjectCreationExpr ?: return false
        if (!isEffectConstructor(creation)) return false
        val parameters = factory.parameters.map { it.nameAsString }.toSet()
        return creation.arguments.all { argument ->
            val value = strip(argument)
            constant(value) || (value is NameExpr && value.nameAsString in parameters)
        }
    }

    /** Remove the consumable steps from their chain and return the equivalent 26.1.2 Consumable expression. */
    private fun consumable(steps: List<MethodCallExpr>, effects: Map<MethodCallExpr, Expression>): Expression {
        var chain = StaticJavaParser.parseExpression<Expression>("net.minecraft.world.item.component.Consumables.defaultFood()")
        for (step in steps) {
            chain = if (step.nameAsString == "fast") MethodCallExpr(chain, "consumeSeconds").addArgument(StaticJavaParser.parseExpression("0.8F"))
            else {
                val effect = ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType(
                    "net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect"), NodeList())
                MethodCallExpr(chain, "onConsume").addArgument(effect).also {
                    effect.addArgument(effects.getValue(step)); effect.addArgument(step.getArgument(1))
                }
            }
            step.replace(step.scope.orElseThrow())
        }
        return MethodCallExpr(chain, "build")
    }

    /**
     * `static final FoodProperties F = builder...build();` read only as `properties.food(F)`: the field keeps the food values
     * and a sibling `F_MODPORTER_CONSUMABLE` constant, initialized right after it, holds the consumable; every read becomes
     * `food(F, F_MODPORTER_CONSUMABLE)`. Bound across units before planning.
     */
    private fun foodFields(units: List<CompilationUnit>) {
        val helperVariants = IdentityHashMap<MethodDeclaration, String>()
        val owners = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
            .mapNotNull { owner -> owner.fullyQualifiedName.orElse(null)?.let { it to owner } }.toMap()
        for (unit in units) for (field in unit.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)) {
            if (!field.isStatic || !field.isFinal || field.variables.size != 1) continue
            val variable = field.variables.single()
            val initializer = variable.initializer.orElse(null) ?: continue
            if (runCatching { variable.type.resolve().describe() }.getOrNull() != FOOD_PROPERTIES) continue
            val sourceConstructor = (strip(initializer) as? ObjectCreationExpr)?.takeIf(::hasEmptyFoodConversionAndEffects)
            val explicitDuration = sourceConstructor?.getArgument(3)?.takeIf {
                strip(it) is DoubleLiteralExpr || strip(it) is IntegerLiteralExpr
            }
            val (steps, effects) = if (explicitDuration != null) {
                handledFoodConstructors += requireNotNull(sourceConstructor)
                emptyList<MethodCallExpr>() to emptyMap<MethodCallExpr, Expression>()
            } else foodChain(initializer) ?: continue
            val conversionStep = conversion[strip(initializer)]
            val owner = field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            val qualified = owner.fullyQualifiedName.orElseThrow()
            val sibling = "${variable.nameAsString}_MODPORTER_CONSUMABLE"
            val remainder = "${variable.nameAsString}_MODPORTER_REMAINDER"
            require(owner.getFieldByName(sibling).isEmpty) { "Food consumable constant collides with a source field: $qualified.$sibling" }
            require(conversionStep == null || owner.getFieldByName(remainder).isEmpty) {
                "Food remainder constant collides with a source field: $qualified.$remainder"
            }
            val uses = foodFieldUses(qualified, variable.nameAsString)
            require(conversionStep == null || uses.isNotEmpty()) { "Food remainder has no bound receiver: $variable" }
            for ((other, use) in uses) {
                val patch = defaultFoodComponentPatch(use)
                if (patch != null) {
                    helpers += "LegacyDefaultFoodComponents"
                    val builder = patch.scope.orElseThrow()
                    val replaceDuration = explicitDuration != null || steps.any { it.nameAsString == "fast" }
                    val useRemainder = if (conversionStep == null) "null" else "$qualified.$remainder"
                    add(other) {
                        val install = MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyDefaultFoodComponents"), "set")
                        install.addArgument(builder.clone())
                        install.addArgument(use.clone())
                        install.addArgument(StaticJavaParser.parseExpression("$qualified.$sibling"))
                        install.addArgument(BooleanLiteralExpr(replaceDuration))
                        install.addArgument(StaticJavaParser.parseExpression(useRemainder))
                        check(patch.replace(install))
                    }
                    continue
                }
                require(conversionStep == null) {
                    "Food properties constant with a conversion has no proven default-component patch: ${use.parentNode.orElse(use)}"
                }
                val call = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.arguments.size == 1 && it.getArgument(0) === use }
                val direct = call != null && call.nameAsString == "food" && isFoodPropertiesCall(call)
                val helper = if (direct || call == null) null else planFoodPropertiesHelper(call, owners, helperVariants)
                require(call != null && (direct || helper != null)) {
                    "Food properties field with consumable steps is read outside Item.Properties#food: ${use.parentNode.orElse(use)}"
                }
                add(other) {
                    if (helper != null) {
                        val (helperOwner, targetName) = helper
                        if (call.scope.isEmpty) call.setScope(StaticJavaParser.parseExpression(helperOwner))
                        call.setName(targetName)
                    }
                    call.addArgument(StaticJavaParser.parseExpression("$qualified.$sibling"))
                }
            }
            val mods = field.modifiers.joinToString(" ") { it.keyword.asString() }
            val remainderItem = conversionStep?.getArgument(0)
            val remainderType = remainderItem?.let { runCatching { it.calculateResolvedType() }.getOrNull() }
            val needsAsItem = remainderType?.let { type ->
                type.isReferenceType && type.asReferenceType().qualifiedName != ITEM &&
                    type.asReferenceType().allAncestors.none { it.qualifiedName == ITEM }
            } == true
            add(unit) {
                val declaration = StaticJavaParser.parseBodyDeclaration(
                    "$mods net.minecraft.world.item.component.Consumable $sibling = null;")
                    .asFieldDeclaration()
                val consumableValue = if (explicitDuration == null) consumable(steps, effects) else {
                    val duration = explicitDuration.clone()
                    val arguments = requireNotNull(sourceConstructor).arguments
                    repeat(3) { arguments.removeAt(arguments.lastIndex) }
                    foodWithDuration(duration)
                }
                declaration.variables.single().setInitializer(consumableValue)
                owner.members.addAfter(declaration, field)
                if (conversionStep != null && remainderItem != null) {
                    val item = remainderItem.clone()
                    check(conversionStep.replace(conversionStep.scope.orElseThrow()))
                    val template = ObjectCreationExpr(null,
                        StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.item.ItemStackTemplate"), NodeList())
                    template.addArgument(if (needsAsItem) MethodCallExpr(item, "asItem") else item)
                    val value = ObjectCreationExpr(null,
                        StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.item.component.UseRemainder"), NodeList(template))
                    val member = StaticJavaParser.parseBodyDeclaration(
                        "$mods net.minecraft.world.item.component.UseRemainder $remainder = null;").asFieldDeclaration()
                    member.variables.single().setInitializer(value)
                    owner.members.addAfter(member, declaration)
                }
            }
        }
    }

    private fun foodFieldUses(qualified: String, name: String): List<Pair<CompilationUnit, Expression>> =
        units.flatMap { unit ->
            val names = unit.findAll(NameExpr::class.java).filter { it.nameAsString == name }
            val fields = unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == name }
            (names + fields).filter { use ->
                val field = runCatching { if (use is NameExpr) use.resolve() else (use as FieldAccessExpr).resolve() }.getOrNull()
                field != null && field.isField && field.asField().declaringType().qualifiedName == qualified
            }.map { unit to it }
        }

    /** Preserve separately queried effects and their suppliers when an immutable food map is used by event callbacks. */
    private fun foodEffectMaps(units: List<CompilationUnit>) {
        // The shaded CLI relocates its own Guava. Resolve and emit the source project's Guava type.
        val immutableMapBuilder = listOf("com", "google", "common", "collect", "ImmutableMap", "Builder").joinToString(".")
        for (unit in units) for (field in unit.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)) {
            if (!field.isStatic || !field.isFinal || field.variables.size != 1) continue
            val variable = field.variables.single()
            val type = runCatching { variable.type.resolve().asReferenceType() }.getOrNull() ?: continue
            if (type.qualifiedName != "java.util.Map" || type.typeParametersValues().map { it.describe() } !=
                listOf(ITEM, FOOD_PROPERTIES)) continue
            val build = variable.initializer.orElse(null)?.let(::strip) as? MethodCallExpr ?: continue
            if (build.nameAsString != "build" || build.arguments.isNotEmpty()) continue
            val puts = mutableListOf<MethodCallExpr>()
            var root = build.scope.orElse(null)?.let(::strip)
            while (root is MethodCallExpr && root.nameAsString == "put" && root.arguments.size == 2) {
                puts.add(root)
                root = root.scope.orElse(null)?.let(::strip)
            }
            val builder = root as? ObjectCreationExpr ?: continue
            if (puts.isEmpty() || builder.arguments.isNotEmpty() ||
                runCatching { builder.type.resolve().asReferenceType().qualifiedName }.getOrNull() !=
                immutableMapBuilder) continue
            val entries = puts.asReversed().map { put -> put to foodChain(put.getArgument(1))?.first.orEmpty() }
            if (entries.all { (_, effects) -> effects.isEmpty() }) continue
            require(entries.all { (put, effects) ->
                constant(put.getArgument(0)) && conversion[strip(put.getArgument(1))] == null &&
                    effects.isNotEmpty() && effects.all { it.nameAsString == "effect" }
            }) { "A food-effect map needs constant item keys and status-effect-only entries: $variable" }
            val owner = field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            val qualified = owner.fullyQualifiedName.orElseThrow()
            val sibling = "${variable.nameAsString}_MODPORTER_EFFECTS"
            require(owner.getFieldByName(sibling).isEmpty) { "Food-effect map collides with a source field: $qualified.$sibling" }
            val uses = foodFieldUses(qualified, variable.nameAsString)
            require(uses.isNotEmpty()) { "A food-effect map needs proven project readers: $variable" }
            val possibleEffect = "$helperPackage.LegacyPossibleFoodEffect"
            for ((other, use) in uses) planFoodEffectMapReader(other, use, "$qualified.$sibling", possibleEffect)
            helpers += "LegacyPossibleFoodEffect"
            add(unit) {
                val effectList = "java.util.List<$possibleEffect>"
                var map: Expression = StaticJavaParser.parseExpression(
                    "new $immutableMapBuilder<$ITEM, $effectList>()")
                for ((put, effects) in entries) {
                    val values = MethodCallExpr(StaticJavaParser.parseExpression("java.util.List"), "of")
                    for (step in effects) {
                        val entry = ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType(possibleEffect),
                            NodeList(step.getArgument(0).clone(), step.getArgument(1).clone()))
                        values.addArgument(entry)
                        check(step.replace(step.scope.orElseThrow()))
                    }
                    map = MethodCallExpr(map, "put").addArgument(put.getArgument(0).clone()).addArgument(values)
                }
                val mods = field.modifiers.joinToString(" ") { it.keyword.asString() }
                val declaration = StaticJavaParser.parseBodyDeclaration(
                    "$mods java.util.Map<$ITEM, $effectList> $sibling = null;").asFieldDeclaration()
                declaration.variables.single().setInitializer(MethodCallExpr(map, "build"))
                owner.members.addAfter(declaration, field)
            }
        }
    }

    private fun planFoodEffectMapReader(unit: CompilationUnit, use: Expression, effectsMap: String, possibleEffect: String) {
        val get = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf {
            it.scope.orElse(null) === use && it.nameAsString == "get" && it.arguments.size == 1
        }
        val local = get?.parentNode?.orElse(null) as? VariableDeclarator
        val enclosing = local?.findAncestor(MethodDeclaration::class.java)?.orElse(null)
        require(get != null && local != null && enclosing != null &&
            runCatching { local.type.resolve().describe() }.getOrNull() == FOOD_PROPERTIES) {
            "A food-effect map read needs a local food value with known consumers: ${use.parentNode.orElse(use)}"
        }
        val name = local.nameAsString
        require(enclosing.findAll(VariableDeclarator::class.java).count { it.nameAsString == name } == 1) {
            "Food-effect map local has multiple bindings: $name"
        }
        val loops = mutableListOf<Pair<MethodCallExpr, ForEachStmt>>()
        for (read in enclosing.findAll(NameExpr::class.java).filter { it.nameAsString == name }) {
            val parent = read.parentNode.orElse(null)
            if (parent is BinaryExpr && parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
                (parent.left.isNullLiteralExpr || parent.right.isNullLiteralExpr)) continue
            val effects = (parent as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === read && it.nameAsString == "effects" && it.arguments.isEmpty() }
            val loop = effects?.parentNode?.orElse(null) as? ForEachStmt
            require(effects != null && loop != null && loop.iterable === effects && loop.variable.variables.size == 1 &&
                runCatching { loop.variable.variables.single().type.resolve().describe() }.getOrNull() == "$FOOD_PROPERTIES.PossibleEffect") {
                "Food-effect map value is used outside its effect iteration: $parent"
            }
            loops += effects to loop
        }
        require(loops.isNotEmpty()) { "Food-effect map local has no bound effect iteration: $name" }
        add(unit) {
            get.setScope(StaticJavaParser.parseExpression(effectsMap))
            local.setType("java.util.List<$possibleEffect>")
            for ((effects, loop) in loops) {
                loop.variable.variables.single().setType(possibleEffect)
                check(effects.replace(NameExpr(name)))
            }
        }
    }

    private fun defaultFoodComponentPatch(use: Expression): MethodCallExpr? {
        val set = use.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (set.nameAsString != "set" || set.arguments.size != 2 || set.getArgument(1) !== use) return null
        val component = set.getArgument(0)
        val resolved = runCatching {
            when (component) {
                is NameExpr -> component.resolve()
                is FieldAccessExpr -> component.resolve()
                else -> null
            }
        }.getOrNull() ?: return null
        if (!resolved.isField || resolved.name != "FOOD" ||
            resolved.asField().declaringType().qualifiedName != "net.minecraft.core.component.DataComponents") return null
        val statement = set.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val lambda = statement.parentNode.orElse(null) as? LambdaExpr ?: return null
        val receiver = set.scope.orElse(null) as? NameExpr ?: return null
        if (lambda.parameters.singleOrNull()?.nameAsString != receiver.nameAsString) return null
        val modify = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (modify.nameAsString != "modify" || modify.arguments.size != 2 || modify.getArgument(1) !== lambda) return null
        val native = runCatching { modify.resolve() }.getOrNull()
            ?: types?.let { Neo2612Resolution.methodOnErasure(modify, it) } ?: return null
        return set.takeIf { native.declaringType().qualifiedName == "net.neoforged.neoforge.event.ModifyDefaultComponentsEvent" }
    }

    /** Retain the original factory for plain foods and give bound consumable fields a separate typed call. */
    private fun planFoodPropertiesHelper(
        call: MethodCallExpr,
        owners: Map<String, ClassOrInterfaceDeclaration>,
        variants: MutableMap<MethodDeclaration, String>
    ): Pair<String, String>? {
        val method = runCatching { call.resolve() }.getOrNull()
            ?: types?.let { Neo2612Resolution.methodOnErasure(call, it) } ?: return null
        if (!method.isStatic || method.numberOfParams != 1 || method.getParam(0).type.describe() != FOOD_PROPERTIES ||
            method.returnType.describe() != ITEM_PROPERTIES) return null
        val qualified = method.declaringType().qualifiedName
        val owner = owners[qualified] ?: return null
        val helper = owner.getMethodsByName(method.name).singleOrNull() ?: return null
        val parameter = helper.parameters.singleOrNull()?.takeUnless { it.isVarArgs } ?: return null
        val parameterName = parameter.nameAsString
        val returned = (helper.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) ?: return null
        val read = returned.findAll(NameExpr::class.java).singleOrNull { it.nameAsString == parameterName } ?: return null
        val food = read.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (food.nameAsString != "food" || food.arguments.singleOrNull() !== read || !isFoodPropertiesCall(food)) return null

        val target = variants.getOrPut(helper) {
            val targetName = "${helper.nameAsString}ModporterConsumable"
            require(owner.getMethodsByName(targetName).isEmpty()) { "Food factory variant collides with a source method: $qualified.$targetName" }
            val unit = owner.findCompilationUnit().orElseThrow()
            late.getOrPut(unit) { mutableListOf() } += {
                val variant = StaticJavaParser.parseBodyDeclaration(helper.toString()).asMethodDeclaration()
                val parameterUse = variant.findAll(NameExpr::class.java).single { it.nameAsString == parameterName }
                val variantFood = parameterUse.parentNode.orElseThrow() as MethodCallExpr
                val component = generateSequence("modporterConsumable") { it + "_" }
                    .first { name -> variant.findAll(SimpleName::class.java).none { it.asString() == name } }
                variant.setName(targetName)
                variant.addParameter("net.minecraft.world.item.component.Consumable", component)
                variantFood.addArgument(NameExpr(component))
                owner.members.addAfter(variant, helper)
            }
            targetName
        }
        return qualified to target
    }

    /**
     * 1.21.1 `stack.canPerformAction(ItemAbilities.AXE_DIG)` asked the item: AxeItem answered from
     * DEFAULT_AXE_ACTIONS (which held AXE_DIG), IItemExtension's default answered false, and an override answered
     * for itself. 26.1.2 ItemAbilities has no AXE_DIG and DEFAULT_AXE_ACTIONS no longer holds it, but AxeItem is
     * still the vanilla axe class and ItemAbility#get still interns the name `axe_dig`, so overrides that test the
     * ability by identity or name answer the same. Overrides that inherit or name the axe ability set refuse.
     */
    private fun axeDig(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val references = unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "AXE_DIG" } +
            unit.findAll(NameExpr::class.java).filter { it.nameAsString == "AXE_DIG" }
        for (reference in references) {
            val field = runCatching { if (reference is FieldAccessExpr) reference.resolve() else (reference as NameExpr).resolve() }.getOrNull() ?: continue
            if (!field.isField || field.asField().declaringType().qualifiedName != ITEM_ABILITIES) continue
            val call = (reference.parentNode.orElse(null) as? MethodCallExpr)?.takeIf {
                it.nameAsString == "canPerformAction" && it.arguments.size == 1 && it.getArgument(0) === reference && it.scope.isPresent
            }
            val owner = call?.let { runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() }
            if (call == null && typedAbilityArgument(reference)) {
                helpers += "LegacyItemAbilities"
                actions += { reference.replace(StaticJavaParser.parseExpression<Expression>("$helperPackage.LegacyItemAbilities.AXE_DIG")) }
                continue
            }
            require(call != null && owner in setOf(ITEM_STACK, STACK_EXTENSION)) {
                "ItemAbilities.AXE_DIG has no 26.1.2 ability outside an ItemStack#canPerformAction query: ${reference.parentNode.orElse(reference)}"
            }
            require(axeAbilityOverrides.isEmpty()) {
                "AXE_DIG fallback would bypass a veto in custom AxeItem canPerformAction overrides: ${axeAbilityOverrides.joinToString()}"
            }
            helpers += "LegacyItemAbilities"
            actions += {
                val stack = call!!.scope.orElseThrow()
                val query = MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyItemAbilities"), "axeDig")
                call.replace(query)
                query.addArgument(stack)
            }
        }
    }

    /** The platform replaced the wanted set by a data pack tag. Preserve the
     * timing of a source union without replacing or snapshotting that tag. */
    private fun villagerPickup(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val refs = unit.findAll(FieldAccessExpr::class.java).filter { node ->
            node.nameAsString == "WANTED_ITEMS" &&
                runCatching { node.resolve().asField().declaringType().qualifiedName }.getOrNull() == "net.minecraft.world.entity.npc.Villager"
        }
        if (refs.isEmpty()) return
        val failure = { "Villager.WANTED_ITEMS requires an additive, non-escaping set union" }
        require(refs.size == 2 && refs.all { it.scope.toString() in setOf("Villager", "net.minecraft.world.entity.npc.Villager") }) { failure() }
        val append = refs[0].parentNode.orElse(null) as? MethodCallExpr
        val assignment = refs[1].parentNode.orElse(null) as? AssignExpr
        require(append != null && assignment != null && append.nameAsString == "addAll" &&
            append.arguments.singleOrNull() === refs[0] && assignment.operator == AssignExpr.Operator.ASSIGN &&
            assignment.target === refs[1]) { failure() }
        val local = append.scope.orElse(null) as? NameExpr
        val copy = assignment.value as? MethodCallExpr
        require(local != null && copy != null && copy.nameAsString == "copyOf" && copy.arguments.singleOrNull() == local &&
            runCatching { copy.resolve().declaringType().qualifiedName }.getOrNull() ==
                Neo2612Resolution.guavaOwner("collect.ImmutableSet")) { "${failure()}: the assignment must copy the same set" }
        val block = append.findAncestor(BlockStmt::class.java).orElseThrow()
        val index = block.statements.indexOfFirst { (it as? ExpressionStmt)?.expression === append }
        val variable = (block.statements.getOrNull(index - 1) as? ExpressionStmt)?.expression as? VariableDeclarationExpr
        val values = variable?.variables?.singleOrNull()
        val make = values?.initializer?.orElse(null) as? MethodCallExpr
        require(index > 0 && (block.statements.getOrNull(index + 1) as? ExpressionStmt)?.expression === assignment &&
            values != null && values.nameAsString == local.nameAsString && make != null && make.nameAsString == "newHashSet" &&
            runCatching { make.resolve().declaringType().qualifiedName }.getOrNull() == Neo2612Resolution.guavaOwner("collect.Sets") &&
            block.findAll(NameExpr::class.java).count { it.nameAsString == local.nameAsString } == 2) {
            "${failure()}: expected a new hash set with only the append and copy uses"
        }
        val mixin = "LegacyVillagerPickupMixin"
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$mixin.java.template"))
            .bufferedReader().use { it.readText() }.replace("@ITEM_PACKAGE@", helperPackage)
        mixins.register(project, Neo2612GeneratedMixins.Mixin(mixin, source, "net.minecraft.world.entity.npc.villager.Villager",
            "net/minecraft/world/entity/npc/villager/Villager.java", "ca25ad43659e4e967e1c3b93e0afcae828f8e1f22468d0d0675793b6acd2dd0e",
            family = "additive villager pickup items"))
        helpers += "LegacyVillagerPickup"
        actions += {
            for (ref in refs) check(ref.replace(StaticJavaParser.parseExpression<Expression>("$helperPackage.LegacyVillagerPickup.additions")))
        }
    }

    private fun typedAbilityArgument(reference: Expression): Boolean {
        val call = reference.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val index = call.arguments.indexOfFirst { it === reference }
        if (index < 0 || call.nameAsString == "canPerformAction") return false
        return runCatching {
            val method = call.resolve()
            method.isStatic && method.declaringType().qualifiedName in sourceTypes &&
                method.getParam(index).type.describe() == "net.neoforged.neoforge.common.ItemAbility"
        }.getOrDefault(false)
    }

    /** A recipe can store the ability by its interned name and query it later.
     * Replacing only the constant leaves vanilla 26.1.2 stacks answering false. */
    private fun diggingQueries(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "canPerformAction" || call.arguments.size != 1 || call.scope.isEmpty) continue
            val action = call.getArgument(0)
            if (action !is NameExpr && action !is FieldAccessExpr) continue
            val declared = runCatching {
                if (action is NameExpr) action.resolve() else action.asFieldAccessExpr().resolve()
            }.getOrNull() ?: continue
            if (runCatching { declared.type.describe() }.getOrNull() != "net.neoforged.neoforge.common.ItemAbility") continue
            if (declared.isField && declared.asField().declaringType().qualifiedName == ITEM_ABILITIES &&
                declared.name !in setOf("HOE_DIG", "PICKAXE_DIG", "SWORD_DIG", "SHOVEL_DIG")) continue
            if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() !in setOf(ITEM_STACK, STACK_EXTENSION) ||
                runCatching { call.scope.orElseThrow().calculateResolvedType().describe() }.getOrNull() != ITEM_STACK) continue
            helpers += listOf("LegacyDigActions", "LegacyItemAbilities", "LegacyTieredItem", "LegacySwordItem", "LegacyDiggerItem", "LegacyPickaxeItem")
            late.getOrPut(unit) { mutableListOf() } += {
                val query = MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyDigActions"), "canPerform")
                val receiver = call.scope.orElseThrow()
                val argument = call.getArgument(0)
                check(call.replace(query)) { "Another migration replaced the item ability query: $call" }
                query.addArgument(receiver).addArgument(argument)
            }
        }
    }

    /**
     * NeoForge 1.21.1 DeferredHolder#get binds once and then returns the same registered value, so a pure
     * holder read may be repeated; any other block operand would be evaluated twice.
     */
    private fun idempotent(expression: Expression): Boolean {
        if (pure(expression)) return true
        val call = expression as? MethodCallExpr ?: return false
        if (call.nameAsString != "get" || call.arguments.isNotEmpty() || !call.scope.map { pure(it) }.orElse(false)) return false
        val holder = runCatching { call.scope.orElseThrow().calculateResolvedType() }.getOrNull() ?: return false
        return holder.isReferenceType && (holder.asReferenceType().qualifiedName == DEFERRED_HOLDER ||
            holder.asReferenceType().allAncestors.any { it.qualifiedName == DEFERRED_HOLDER })
    }

    /** A compile-time string: literals, `static final` source constants and their concatenation. */
    private fun constantString(expression: Expression): Boolean = when (expression) {
        is StringLiteralExpr -> true
        is EnclosedExpr -> constantString(expression.inner)
        is BinaryExpr -> expression.operator == BinaryExpr.Operator.PLUS && constantString(expression.left) && constantString(expression.right)
        is NameExpr, is FieldAccessExpr -> runCatching {
            val field = (if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve())
            // Source fields resolve to their FieldDeclaration; pick the declarator of this name.
            val declarator = when (val node = field.toAst().orElse(null)) {
                is VariableDeclarator -> node
                is com.github.javaparser.ast.body.FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == field.name }
                else -> null
            }
            val declaration = declarator?.parentNode?.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration
            field.isField && declaration != null && declaration.isStatic && declaration.isFinal &&
                declarator.initializer.map { constantString(it) }.orElse(false)
        }.getOrDefault(false)
        else -> false
    }

    private fun isNullBlockExpression(expression: Expression): Boolean {
        var current = expression
        while (true) {
            current = when (current) {
                is EnclosedExpr -> current.inner
                is com.github.javaparser.ast.expr.CastExpr -> current.expression
                else -> break
            }
        }
        return current is com.github.javaparser.ast.expr.NullLiteralExpr
    }

    private fun resolveSourceConstructor(
        parentDecl: ClassOrInterfaceDeclaration,
        invocation: ExplicitConstructorInvocationStmt
    ): ConstructorDeclaration? {
        val target = runCatching { Neo2612Resolution.constructor(invocation) }.getOrNull() ?: return null
        val targetParams = (0 until target.numberOfParams).map { target.getParam(it).type.erasure().describe() }
        return parentDecl.constructors.singleOrNull { ctor ->
            ctor.parameters.size == targetParams.size &&
                runCatching { ctor.parameters.map { it.type.resolve().erasure().describe() } }.getOrNull() == targetParams
        }
    }

    private fun validateSourceSuperclassConstructor(
        parentDecl: ClassOrInterfaceDeclaration,
        parentCtor: ConstructorDeclaration,
        propsIndex: Int
    ): Boolean {
        if (parentCtor.typeParameters.isNotEmpty() || parentCtor.thrownExceptions.isNotEmpty()) return false
        if (parentDecl.methods.any { it.nameAsString == "getDescriptionId" && it.parameters.isEmpty() }) return false
        val grandType = parentDecl.extendedTypes.singleOrNull() ?: return false
        val grand = runCatching { grandType.resolve().asReferenceType() }.getOrNull() ?: return false
        if (grand.qualifiedName in sourceTypes) return false
        if (grand.qualifiedName != ITEM && runCatching { grand.allAncestors.none { it.qualifiedName == ITEM } }.getOrDefault(true)) return false
        val superCall = parentCtor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return false
        if (superCall.isThis || superCall.expression.isPresent) return false
        val grandCtor = runCatching { Neo2612Resolution.constructor(superCall) }.getOrNull() ?: return false
        val grandParams = (0 until grandCtor.numberOfParams).map { grandCtor.getParam(it).type.describe() }
        val grandPropsIndex = grandParams.indexOf(ITEM_PROPERTIES)
        if (grandPropsIndex < 0 || grandParams.count { it == ITEM_PROPERTIES } != 1) return false
        val propsParamName = parentCtor.getParameter(propsIndex).nameAsString
        val forwarded = superCall.getArgument(grandPropsIndex) as? NameExpr ?: return false
        if (forwarded.nameAsString != propsParamName) return false
        if (grand.qualifiedName == BLOCK_ITEM) {
            if (grandCtor.declaringType().qualifiedName != BLOCK_ITEM || grandParams != listOf(BLOCK, ITEM_PROPERTIES)) return false
            val parentParamTypes = runCatching { parentCtor.parameters.map { it.type.resolve().erasure().describe() } }.getOrNull() ?: return false
            val colliding = parentDecl.constructors.any { existing ->
                existing.parameters.size == parentParamTypes.size + 1 &&
                    runCatching { existing.parameters.map { it.type.resolve().erasure().describe() } }.getOrNull() == parentParamTypes + "boolean"
            }
            if (colliding) return false
        }
        return true
    }

    private fun planSourceSuperclassDescriptions(
        unit: CompilationUnit,
        sourceClassByName: Map<String, Pair<CompilationUnit, ClassOrInterfaceDeclaration>>,
        blockDescFlagOverrides: MutableMap<ConstructorDeclaration, String>
    ) {
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { !it.isInterface }) {
            val override = type.methods.singleOrNull { it.nameAsString == "getDescriptionId" && it.parameters.isEmpty() } ?: continue
            val parentType = type.extendedTypes.singleOrNull() ?: continue
            val parent = runCatching { parentType.resolve().asReferenceType() }.getOrNull() ?: continue
            if (parent.qualifiedName !in sourceTypes) continue
            if (parent.qualifiedName != ITEM && runCatching { parent.allAncestors.none { it.qualifiedName == ITEM } }.getOrDefault(true)) continue
            val (parentUnit, parentDecl) = sourceClassByName[parent.qualifiedName] ?: continue
            val grandType = parentDecl.extendedTypes.singleOrNull() ?: continue
            val grand = runCatching { grandType.resolve().asReferenceType() }.getOrNull() ?: continue
            if (grand.qualifiedName != BLOCK_ITEM) continue
            for (constructor in type.constructors) {
                val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                if (invocation.isThis || invocation.expression.isPresent) continue
                val target = runCatching { Neo2612Resolution.constructor(invocation) }.getOrNull() ?: continue
                val parameters = (0 until target.numberOfParams).map { target.getParam(it).type.describe() }
                val index = parameters.indexOf(ITEM_PROPERTIES)
                if (index < 0 || parameters.count { it == ITEM_PROPERTIES } != 1) continue
                val parentCtor = resolveSourceConstructor(parentDecl, invocation) ?: continue
                if (!validateSourceSuperclassConstructor(parentDecl, parentCtor, index)) continue
                blockDescFlagOverrides.putIfAbsent(parentCtor, fresh(parentUnit, "modporterApplyBlockDescription"))
            }
        }
    }

    /**
     * 1.21.1 BlockItem#getDescriptionId() returned getBlock().getDescriptionId(), and an Item subclass could
     * override getDescriptionId(). 26.1.2 Item#getDescriptionId() is final and returns the id fixed by
     * Item.Properties (default ITEM_DESCRIPTION_ID); Item.Properties#overrideDescription(String) fixes the
     * string the source returned, and 26.1.2 BlockBehaviour#getDescriptionId() is set at block construction.
     */
    private fun descriptions(
        unit: CompilationUnit,
        actions: MutableList<() -> Unit>,
        sourceClassByName: Map<String, Pair<CompilationUnit, ClassOrInterfaceDeclaration>>,
        blockDescFlagOverrides: Map<ConstructorDeclaration, String>
    ) {
        fun described(properties: Expression, description: Expression): Expression =
            MethodCallExpr(properties.clone(), "overrideDescription").addArgument(description)
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "BlockItem" && it.arguments.size == 2 }) {
            if (creation.type.resolve().asReferenceType().qualifiedName != BLOCK_ITEM) continue
            // An anonymous subclass keeps BlockItem's description unless its body declares getDescriptionId.
            require(creation.anonymousClassBody.map { body -> body.none { it is MethodDeclaration && it.nameAsString == "getDescriptionId" } }.orElse(true)) {
                "Anonymous BlockItem needs explicit description transport: $creation"
            }
            if (isNullBlockExpression(creation.getArgument(0))) {
                actions += {
                    creation.setArgument(1, MethodCallExpr(creation.getArgument(1).clone(), "useBlockDescriptionPrefix"))
                }
            } else if (!idempotent(creation.getArgument(0))) {
                val lateActions = late.getOrPut(unit) { mutableListOf() }
                if (creation.anonymousClassBody.isPresent) {
                    val body = creation.parentNode.orElse(null) as? ExpressionStmt
                    val lambda = body?.parentNode?.orElse(null) as? LambdaExpr
                    require(lambda != null && lambda.body === body) {
                        "Anonymous BlockItem description would evaluate its block operand twice: $creation"
                    }
                    val name = fresh(unit, "modporterBlock")
                    lateActions += {
                        check(lambda.expressionBody.orElse(null) === creation) {
                            "Anonymous BlockItem construction left its source lambda: $creation"
                        }
                        val block = VariableDeclarationExpr(
                            VariableDeclarator(StaticJavaParser.parseType(BLOCK), name, creation.getArgument(0).clone())
                        ).setFinal(true)
                        val item = creation.clone()
                        item.setArgument(0, NameExpr(name))
                        item.setArgument(1, described(item.getArgument(1), MethodCallExpr(NameExpr(name), "getDescriptionId")))
                        lambda.setBody(BlockStmt().addStatement(ExpressionStmt(block)).addStatement(ReturnStmt(item)))
                    }
                } else {
                    helpers += "LegacyBlockItemDescriptions"
                    lateActions += {
                        // The constructor identity must be installed on the original properties operand first.
                        val factory = MethodCallExpr(
                            StaticJavaParser.parseExpression("$helperPackage.LegacyBlockItemDescriptions"), "create"
                        )
                        creation.arguments.forEach { factory.addArgument(it.clone()) }
                        check(creation.replace(factory)) { "BlockItem construction left its source site: $creation" }
                    }
                }
            } else {
                actions += {
                    creation.setArgument(1, described(creation.getArgument(1), MethodCallExpr(creation.getArgument(0).clone(), "getDescriptionId")))
                }
            }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { !it.isInterface }) {
            val override = type.methods.singleOrNull { it.nameAsString == "getDescriptionId" && it.parameters.isEmpty() }
            val parentType = type.extendedTypes.singleOrNull() ?: continue
            if (override == null && parentType.nameAsString != "BlockItem") continue
            // A superclass outside the source classpath cannot be an Item the target compiler accepts either.
            val parent = runCatching { parentType.resolve().asReferenceType() }.getOrNull() ?: continue
            if (parent.qualifiedName != ITEM && runCatching { parent.allAncestors.none { it.qualifiedName == ITEM } }.getOrDefault(true)) continue
            val blockItem = parent.qualifiedName == BLOCK_ITEM
            if (override == null && !blockItem) continue
            val returned = override?.let { (it.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) }
            val ownId = returned?.let(::ownItemDescription) == true
            val dynamic = if (override != null && returned != null && !ownId) dynamicDescriptions.bind(unit, type, override, returned) else null
            require(override == null || returned != null && (ownId || dynamic != null || constantString(returned))) {
                "Item description override is final in 26.1.2 and does not have a proven translation-key transport: ${type.nameAsString}#getDescriptionId"
            }
            val sourceParent = if (parent.qualifiedName in sourceTypes) sourceClassByName[parent.qualifiedName]?.second else null
            require(parent.qualifiedName !in sourceTypes || (override != null && sourceParent != null)) {
                "Item description needs transport through a source superclass constructor: ${type.nameAsString}"
            }
            require(type.constructors.isNotEmpty()) { "Item description needs an explicit constructor: ${type.nameAsString}" }
            for (constructor in type.constructors) {
                val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                if (invocation != null && invocation.isThis) continue
                require(invocation != null && invocation.expression.isEmpty) { "Item description needs a direct super call: $constructor" }
                val target = Neo2612Resolution.constructor(invocation)
                val parameters = (0 until target.numberOfParams).map { target.getParam(it).type.describe() }
                val index = parameters.indexOf(ITEM_PROPERTIES)
                require(index >= 0 && parameters.count { it == ITEM_PROPERTIES } == 1) { "Item description has no properties operand: $invocation" }
                val sourceParentCtor = if (sourceParent != null) {
                    val resolved = resolveSourceConstructor(sourceParent, invocation)
                    require(resolved != null && validateSourceSuperclassConstructor(sourceParent, resolved, index)) {
                        "Item description needs transport through a source superclass constructor: ${type.nameAsString}"
                    }
                    resolved
                } else null
                val passFalseToParent = sourceParentCtor != null && sourceParentCtor in blockDescFlagOverrides
                if (ownId) {
                    actions += {
                        invocation.setArgument(index, MethodCallExpr(invocation.getArgument(index).clone(), "useItemDescriptionPrefix"))
                        if (passFalseToParent) invocation.addArgument(BooleanLiteralExpr(false))
                    }
                    continue
                }
                val flagName = if (override == null && blockItem) blockDescFlagOverrides[constructor] else null
                if (flagName != null) {
                    require(target.declaringType().qualifiedName == BLOCK_ITEM && parameters == listOf(BLOCK, ITEM_PROPERTIES)) {
                        "BlockItem description needs the vanilla block and properties operands: $invocation"
                    }
                    val nullBlock = isNullBlockExpression(invocation.getArgument(0))
                    val blockVar = if (!nullBlock && !idempotent(invocation.getArgument(0))) fresh(unit, "modporterBlock") else null
                    actions += {
                        val overloadBody = constructor.body.clone()
                        val overloadSuper = overloadBody.statements.first() as ExplicitConstructorInvocationStmt
                        if (blockVar != null) {
                            val declaration = VariableDeclarationExpr(
                                VariableDeclarator(StaticJavaParser.parseType(BLOCK), blockVar, overloadSuper.getArgument(0).clone())
                            ).setFinal(true)
                            overloadBody.addStatement(0, ExpressionStmt(declaration))
                            overloadSuper.setArgument(0, NameExpr(blockVar))
                        }
                        val origProps = overloadSuper.getArgument(index).clone()
                        val appliedProps: Expression = if (nullBlock) {
                            MethodCallExpr(origProps.clone(), "useBlockDescriptionPrefix")
                        } else {
                            described(origProps, MethodCallExpr(overloadSuper.getArgument(0).clone(), "getDescriptionId"))
                        }
                        overloadSuper.setArgument(
                            index,
                            com.github.javaparser.ast.expr.ConditionalExpr(NameExpr(flagName), appliedProps, origProps)
                        )
                        val overloadParams = (constructor.parameters.map { it.toString() } + "boolean $flagName").joinToString(", ")
                        val overloadDecl = StaticJavaParser.parseBodyDeclaration(
                            "protected ${type.nameAsString}($overloadParams) $overloadBody"
                        )
                        val delegateArgs = (constructor.parameters.map { it.nameAsString } + "true").joinToString(", ")
                        constructor.setBody(StaticJavaParser.parseBlock("{ this($delegateArgs); }"))
                        val at = type.members.indexOf(constructor)
                        if (at >= 0) type.members.add(at + 1, overloadDecl) else type.addMember(overloadDecl)
                    }
                    continue
                }
                if (override == null && isNullBlockExpression(invocation.getArgument(0))) {
                    require(target.declaringType().qualifiedName == BLOCK_ITEM && parameters == listOf(BLOCK, ITEM_PROPERTIES)) {
                        "BlockItem description needs the vanilla block and properties operands: $invocation"
                    }
                    actions += {
                        invocation.setArgument(index, MethodCallExpr(invocation.getArgument(index).clone(), "useBlockDescriptionPrefix"))
                    }
                    continue
                }
                val description: () -> Expression = if (dynamic != null) ({ dynamic.initial(invocation, index) }) else if (returned != null) ({ returned.clone() }) else {
                    require(target.declaringType().qualifiedName == BLOCK_ITEM && parameters == listOf(BLOCK, ITEM_PROPERTIES)) {
                        "BlockItem description needs the vanilla block and properties operands: $invocation"
                    }
                    if (!idempotent(invocation.getArgument(0))) {
                        val name = fresh(unit, "modporterBlock")
                        actions += {
                            // Java 25 allows argument preparation before super without touching the new instance.
                            // The source evaluates the block before the properties, including any exceptions.
                            val declaration = VariableDeclarationExpr(
                                VariableDeclarator(StaticJavaParser.parseType(BLOCK), name, invocation.getArgument(0).clone())
                            ).setFinal(true)
                            val position = constructor.body.statements.indexOf(invocation)
                            check(position >= 0) { "BlockItem super call left its constructor" }
                            constructor.body.addStatement(position, com.github.javaparser.ast.stmt.ExpressionStmt(declaration))
                            invocation.setArgument(0, NameExpr(name))
                        }
                    }
                    ({ MethodCallExpr(invocation.getArgument(0).clone(), "getDescriptionId") })
                }
                actions += {
                    invocation.setArgument(index, described(invocation.getArgument(index), description()))
                    if (passFalseToParent) invocation.addArgument(BooleanLiteralExpr(false))
                }
            }
            if (override != null) {
                descriptionClaims += override
                if (dynamic != null) actions.add(dynamic.rewrite) else actions.add { override.remove() }
            }
        }
    }

    private fun ownItemDescription(expression: Expression): Boolean {
        val call = expression as? MethodCallExpr ?: return false
        if (call.nameAsString != "getOrCreateDescriptionId" || call.arguments.isNotEmpty() ||
            call.scope.map { it !is ThisExpr || it.typeName.isPresent }.orElse(false)) return false
        val declaration = runCatching { call.resolve() }.getOrNull() ?: return false
        return declaration.declaringType().qualifiedName == ITEM && declaration.returnType.describe() == "java.lang.String"
    }

    /** Runs after registry constructor identities have wrapped tool properties. */
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty() + dynamicDescriptions.lateActions(unit) + lookups.lateActions(unit)

    fun printed(unit: CompilationUnit, text: String): String = lookups.printed(unit, dynamicDescriptions.printed(unit, text))

    private val craftNotes = mutableListOf<com.modporter.core.pipeline.ReportNote>()
    fun notes(): List<com.modporter.core.pipeline.ReportNote> = lookups.notes() + itemUse.notes() + tiers.notes() + itemParticles.notes() +
        particleInvokers.notes() + entitySounds.notes() + staticFoods.notes() + configFoods.notes() + itemUseResults.notes() + craftNotes

    private fun add(unit: CompilationUnit, action: () -> Unit) { crossUnit.getOrPut(unit) { mutableListOf() } += action }

    /** A receiver whose repeated evaluation reads the same value without side effects. */
    private fun pure(expression: Expression): Boolean = when (expression) {
        is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> pure(expression.scope)
        is EnclosedExpr -> pure(expression.inner)
        else -> false
    }

    /** An operand whose evaluation may move relative to its neighbours. */
    private fun movable(expression: Expression): Boolean = pure(expression) || expression is LiteralExpr ||
        (expression is UnaryExpr && expression.operator in setOf(UnaryExpr.Operator.MINUS, UnaryExpr.Operator.PLUS) && movable(expression.expression)) ||
        (expression is CastExpr && movable(expression.expression)) ||
        // Addition, subtraction and multiplication of movable operands neither throw nor have effects.
        (expression is BinaryExpr && expression.operator in setOf(BinaryExpr.Operator.PLUS, BinaryExpr.Operator.MINUS, BinaryExpr.Operator.MULTIPLY) &&
            movable(expression.left) && movable(expression.right)) ||
        stableTierRead(expression)

    private fun fresh(unit: CompilationUnit, base: String): String {
        val used = unit.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        var name = base
        var suffix = 0
        while (name in used) name = base + ++suffix
        return name
    }

    /**
     * api-types.json renames ItemNameBlockItem to BlockItem: 1.21.1 ItemNameBlockItem only overrides
     * getDescriptionId() with the item's own id, and a 26.1.2 BlockItem keeps Item.Properties' default
     * ITEM_DESCRIPTION_ID (vanilla Items#createBlockItemWithCustomItemName). The rename cannot preserve
     * a runtime type test, so that shape refuses; subclass description overrides move with [descriptions].
     */
    private fun itemNameBlockItems(unit: CompilationUnit) {
        for (type in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "ItemNameBlockItem" }) {
            if (type.resolve().asReferenceType().qualifiedName != ITEM_NAME_BLOCK_ITEM) continue
            require(!identityContext(type)) { "ItemNameBlockItem runtime identity has no 26.1.2 class: ${type.parentNode.orElse(type)}" }
        }
    }

    private fun craftingRemainders(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val names = setOf("hasCraftingRemainingItem", "getCraftingRemainingItem")
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in names }) {
            val owner = runCatching { reference.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            require(owner !in setOf(ITEM_STACK, STACK_EXTENSION, ITEM, ITEM_EXTENSION)) {
                "Crafting remainder method reference needs an explicit ItemStackTemplate adapter: $reference"
            }
        }
        // 1.21.1 IItemExtension#hasCraftingRemainingItem(ItemStack)/getCraftingRemainingItem(ItemStack) answered the
        // stack-sensitive remainder (consumers read the getter only when the predicate holds). 26.1.2 asks one
        // IItemExtension#getCraftingRemainder(ItemInstance) for a nullable ItemStackTemplate; ItemStack and
        // ItemStackTemplate are its instances. A class overriding both keeps them as helpers behind that bridge.
        val overrides = unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString in names && it.parameters.size == 1 }
            .filter { method -> method.resolve().let { it.declaringType().allAncestors.any { a -> a.qualifiedName == ITEM } && it.getParam(0).type.describe() == ITEM_STACK } }
        for ((owner, methods) in overrides.groupBy { it.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow() }) {
            require(methods.map { it.nameAsString }.toSet() == names && methods.size == 2 && methods.all { it.body.isPresent } &&
                methods.none { method -> method.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null) is SuperExpr && it.nameAsString in names } }) {
                "Item crafting remainder override needs both stack-sensitive methods for a getCraftingRemainder(ItemInstance) bridge: ${owner.nameAsString}"
            }
            require(owner.methods.none { it.nameAsString == "getCraftingRemainder" }) {
                "Item crafting remainder bridge collides with a source method: ${owner.nameAsString}"
            }
            actions += {
                methods.forEach { method -> method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") } }
                owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                    @Override
                    public $ITEM_STACK_TEMPLATE getCraftingRemainder(net.minecraft.world.item.ItemInstance modporterInstance) {
                        $ITEM_STACK modporterStack = modporterInstance instanceof $ITEM_STACK ? ($ITEM_STACK) modporterInstance
                            : (($ITEM_STACK_TEMPLATE) modporterInstance).create();
                        if (!hasCraftingRemainingItem(modporterStack)) return null;
                        $ITEM_STACK modporterRemainder = getCraftingRemainingItem(modporterStack);
                        return modporterRemainder.isEmpty() ? null : $ITEM_STACK_TEMPLATE.fromNonEmptyStack(modporterRemainder);
                    }
                """.trimIndent()))
            }
        }
        // 1.21.1 IItemExtension#hasCraftingRemainingItem(ItemStack) / #getCraftingRemainingItem(ItemStack) default to the
        // item's own remainder (`craftingRemainingItem != null`, `new ItemStack(craftingRemainingItem)`); 26.1.2
        // IItemExtension#getCraftingRemainder(ItemInstance) defaults to the same item's ItemStackTemplate. Source
        // overrides keep their own declarations and are bridged above.
        for (call in unit.findAll(MethodCallExpr::class.java).asReversed()) {
            if (call.nameAsString !in names || call.arguments.size != 1) continue
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != ITEM_EXTENSION || resolved.getParam(0).type.describe() != ITEM_STACK) continue
            val has = call.nameAsString == "hasCraftingRemainingItem"
            val datagenSafe = !has && useDatagenSafeRemainder(call)
            actions += {
                val receiver = call.scope.orElse(null)
                val argument = call.getArgument(0)
                val template = MethodCallExpr(null, "getCraftingRemainder")
                val replacement: Expression = when {
                    has -> EnclosedExpr(BinaryExpr(template, NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS))
                    datagenSafe -> MethodCallExpr(StaticJavaParser.parseExpression(datagenDefaultsHelper), "createTemplate").addArgument(template)
                    else -> MethodCallExpr(MethodCallExpr(MethodCallExpr(StaticJavaParser.parseExpression("java.util.Optional"), "ofNullable").addArgument(template), "map")
                        .addArgument(StaticJavaParser.parseExpression("$ITEM_STACK_TEMPLATE::create")), "orElse")
                        .addArgument(StaticJavaParser.parseExpression("$ITEM_STACK.EMPTY"))
                }
                call.replace(replacement)
                receiver?.let { template.setScope(it) }
                template.addArgument(argument)
            }
        }
        // Reverse pre-order: a nested remainder call is rewritten before the call that contains it.
        for (call in unit.findAll(MethodCallExpr::class.java).asReversed()) {
            if (call.nameAsString !in names || call.arguments.isNotEmpty()) continue
            // An unresolvable receiver keeps the source call, which the target compiler then rejects.
            val owner = runCatching {
                types?.let { Neo2612Resolution.method(call, it) } ?: call.resolve()
            }.getOrNull()?.declaringType()?.qualifiedName ?: continue
            if (owner !in setOf(ITEM_STACK, STACK_EXTENSION)) continue
            require(call.scope.isPresent) { "Crafting remainder call needs an explicit stack receiver: $call" }
            val has = call.nameAsString == "hasCraftingRemainingItem"
            val datagenSafe = !has && useDatagenSafeRemainder(call)
            actions += {
                val template: Expression = MethodCallExpr(call.scope.orElseThrow().clone(), "getCraftingRemainder")
                val replacement: Expression = when {
                    has -> EnclosedExpr(BinaryExpr(template, NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS))
                    datagenSafe -> MethodCallExpr(StaticJavaParser.parseExpression(datagenDefaultsHelper), "createTemplate").addArgument(template)
                    else -> {
                        val optional: Expression = StaticJavaParser.parseExpression("java.util.Optional")
                        val create: Expression = StaticJavaParser.parseExpression("$ITEM_STACK_TEMPLATE::create")
                        val empty: Expression = StaticJavaParser.parseExpression("$ITEM_STACK.EMPTY")
                        MethodCallExpr(MethodCallExpr(MethodCallExpr(optional, "ofNullable").addArgument(template), "map").addArgument(create),
                            "orElse").addArgument(empty)
                    }
                }
                call.replace(replacement)
            }
        }
    }

    private fun craftNotifications(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        // Overrides lose the level parameter; a body that reads it receives the crafting player's level.
        val converted = IdentityHashMap<MethodDeclaration, Pair<String, String>>()
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == "onCraftedBy" && it.parameters.size == 3 }) {
            val resolved = method.resolve()
            if (resolved.declaringType().allAncestors.none { it.qualifiedName == ITEM }) continue
            if ((0 until 3).map { resolved.getParam(it).type.describe() } != listOf(ITEM_STACK, LEVEL, PLAYER)) continue
            val body = method.body.orElseThrow { IllegalArgumentException("Crafted-item notification has no source body: $method") }
            val level = method.getParameter(1).nameAsString
            val player = method.getParameter(2).nameAsString
            require(method.findAll(AssignExpr::class.java).none { it.target.isNameExpr && it.target.asNameExpr().nameAsString in setOf(level, player) } &&
                method.findAll(UnaryExpr::class.java).none { it.expression.isNameExpr && it.expression.asNameExpr().nameAsString in setOf(level, player) } &&
                method.findAll(VariableDeclarator::class.java).none { it.nameAsString in setOf(level, player) } &&
                method.findAll(Parameter::class.java).count { it.nameAsString in setOf(level, player) } == 2) {
                "Crafted-item notification rebinds its level or player parameter: $method"
            }
            converted[method] = level to player
            val readsLevel = method.findAll(NameExpr::class.java).any { it.nameAsString == level }
            actions += {
                method.parameters.removeAt(1)
                if (readsLevel) body.statements.addFirst(StaticJavaParser.parseStatement("$LEVEL $level = $player.level();"))
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "onCraftedBy" && it.arguments.size == 3 }) {
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            val declaring = resolved.declaringType()
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            val indices = when {
                declaring.qualifiedName == ITEM_STACK && parameters == listOf(LEVEL, PLAYER, "int") -> 0 to 1
                parameters == listOf(ITEM_STACK, LEVEL, PLAYER) && (declaring.qualifiedName == ITEM ||
                    declaring.allAncestors.any { it.qualifiedName == ITEM }) -> 1 to 2
                else -> continue
            }
            val level = call.getArgument(indices.first)
            val player = call.getArgument(indices.second)
            val playerLevel = level is MethodCallExpr && level.nameAsString == "level" && level.arguments.isEmpty() &&
                level.scope.orElse(null) == player && pure(player) &&
                level.resolve().declaringType().qualifiedName == ENTITY
            val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            // Inside a converted override the level name becomes `player.level()` for unreassigned parameters.
            val overrideLevel = enclosing != null && converted[enclosing]?.let { (levelName, playerName) ->
                level is NameExpr && level.nameAsString == levelName && player is NameExpr && player.nameAsString == playerName
            } == true
            // `access.execute((level, pos) -> item.onCraftedBy(stack, level, player))`: the level a ContainerLevelAccess hands its
            // callback. 1.21.1 vanilla CraftingMenu#quickMoveStack (146) passed exactly that one; 26.1.2 CraftingMenu (116)
            // passes the crafting player's level instead (Item#onCraftedBy(ItemStack, Player), Item.java:310-311).
            val lambda = call.findAncestor(LambdaExpr::class.java).orElse(null)
            val accessLevel = !playerLevel && !overrideLevel && level is NameExpr && pure(player) && lambda != null && lambda.parameters.size == 2 &&
                lambda.getParameter(0).nameAsString == level.nameAsString &&
                lambda.findAll(AssignExpr::class.java).none { it.target.isNameExpr && it.target.asNameExpr().nameAsString == level.nameAsString } &&
                lambda.findAll(com.github.javaparser.ast.body.Parameter::class.java).count { it.nameAsString == level.nameAsString } == 1 &&
                (lambda.parentNode.orElse(null) as? MethodCallExpr)?.let { execute -> execute.nameAsString == "execute" && execute.arguments.singleOrNull() === lambda &&
                    runCatching { execute.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.world.inventory.ContainerLevelAccess" } == true
            if (accessLevel) craftNotes += com.modporter.core.pipeline.ReportNote("Platform semantics", "${unit.primaryTypeName.orElse("?")}:" +
                "${call.range.map { it.begin.line }.orElse(0)} `$call`: the container's level becomes the crafting player's level, as in vanilla " +
                "CraftingMenu#quickMoveStack (1.21.1:146 passed the ContainerLevelAccess level, 26.1.2:116 the player's)")
            require(playerLevel || overrideLevel || accessLevel) {
                "Crafted-item notification passes a level other than the crafting player's level: $call"
            }
            actions += { call.arguments.removeAt(indices.first) }
        }
    }

    /** Wrap argument [index] of [call] in a recipe key, moving the source node so later contracts still reach it. */
    private fun recipeKey(call: NodeWithArguments<*>, index: Int) {
        val owner: Expression = StaticJavaParser.parseExpression("net.minecraft.resources.ResourceKey")
        val registry: Expression = StaticJavaParser.parseExpression("net.minecraft.core.registries.Registries.RECIPE")
        val id = call.getArgument(index)
        val key = MethodCallExpr(owner, "create").addArgument(registry)
        call.setArgument(index, key)
        key.addArgument(id)
    }

    private fun recipeKeys(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (call in unit.findAll(MethodCallExpr::class.java).asReversed()) {
            when {
                call.nameAsString == "id" && call.arguments.isEmpty() && call.scope.isPresent -> {
                    // `id()` is a common accessor name; only a resolvable RecipeHolder accessor changes.
                    // In 26.1.2 ServerRecipeBook#contains takes ResourceKey<Recipe<?>>, which recipe.id() already returns.
                    val parentCall = call.parentNode.orElse(null) as? MethodCallExpr
                    val inRecipeBookContains = parentCall != null && parentCall.nameAsString == "contains" &&
                        parentCall.arguments.size == 1 && parentCall.getArgument(0) === call &&
                        runCatching { parentCall.resolve().declaringType().qualifiedName }.getOrNull() in setOf(
                            "net.minecraft.stats.RecipeBook", "net.minecraft.stats.ServerRecipeBook"
                        )
                    if (inRecipeBookContains) continue
                    val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != RECIPE_HOLDER) continue
                    actions += { call.replace(MethodCallExpr(call.clone(), "identifier")) }
                }
                call.nameAsString == "byKey" && call.arguments.size == 1 -> {
                    // Bind the receiver rather than the argument: lambda and fastutil entry arguments are often
                    // not inferable, while 1.21.1 RecipeManager declares exactly one byKey(ResourceLocation).
                    val receiver = call.scope.map { runCatching { it.calculateResolvedType() }.getOrNull() }.orElse(null) ?: continue
                    if (!receiver.isReferenceType || receiver.asReferenceType().qualifiedName != RECIPE_MANAGER) continue
                    val declared = receiver.asReferenceType().typeDeclaration.orElseThrow().declaredMethods.filter { it.name == "byKey" }
                    require(declared.size == 1 && declared.single().numberOfParams == 1 && declared.single().getParam(0).type.describe() == RESOURCE_LOCATION) {
                        "Recipe lookup has no single source byKey(ResourceLocation) contract: $call"
                    }
                    actions += { recipeKey(call, 0) }
                }
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "id" }) {
            val resolved = runCatching { reference.resolve() }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != RECIPE_HOLDER) continue
            require(reference.scope is TypeExpr) { "Bound recipe holder id reference needs explicit receiver transport: $reference" }
            val name = fresh(unit, "modporterRecipe")
            actions += {
                reference.replace(LambdaExpr(NodeList(Parameter(UnknownType(), name)),
                    MethodCallExpr(MethodCallExpr(NameExpr(name), "id"), "identifier")).setEnclosingParameters(false))
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "RecipeHolder" && it.arguments.size == 2 }) {
            if (creation.type.resolve().asReferenceType().qualifiedName != RECIPE_HOLDER) continue
            actions += { recipeKey(creation, 0) }
        }
    }

    /** Loot codec results are parsed before modded Item prototype components are available on reload. */
    private fun lootStackTemplate(unit: CompilationUnit, type: ClassOrInterfaceDeclaration) {
        val entries = type.findAll(MethodCallExpr::class.java).filter { fieldOf ->
            if (fieldOf.nameAsString != "fieldOf" || fieldOf.arguments.size != 1 || !fieldOf.getArgument(0).isStringLiteralExpr)
                return@filter false
            val codec = fieldOf.scope.orElse(null) as? FieldAccessExpr ?: return@filter false
            codec.nameAsString == "CODEC" && codec.scope.toString() in setOf("ItemStack", ITEM_STACK) &&
                runCatching { codec.resolve().asField().declaringType().qualifiedName }.getOrNull() == ITEM_STACK
        }
        if (entries.isEmpty()) return
        require(entries.size == 1) { "Multiple item-stack codec fields require an explicit loot template contract: $type" }
        val codecField = entries.single()
        val getter = codecField.parentNode.orElse(null) as? MethodCallExpr
        val callback = getter?.arguments?.singleOrNull() as? LambdaExpr
        val read = callback?.expressionBody?.orElse(null) as? FieldAccessExpr
        val group = getter?.parentNode?.orElse(null) as? MethodCallExpr
        require(getter?.nameAsString == "forGetter" && getter.scope.orElse(null) === codecField && read != null &&
            read.scope.toString() == callback?.parameters?.singleOrNull()?.nameAsString &&
            group?.nameAsString == "and" && group.arguments.singleOrNull() === getter && codecStart(group.scope.orElse(null))) {
            "Cannot bind the loot stack codec to an immutable modifier field: $codecField"
        }
        val fieldName = read.nameAsString
        val field = type.fields.filter { it.isFinal && !it.isStatic && it.variables.size == 1 }.flatMap { it.variables }
            .singleOrNull { it.nameAsString == fieldName && it.initializer.isEmpty && it.type.resolve().describe() == ITEM_STACK }
            ?: throw IllegalArgumentException("Loot stack codec must bind a final ItemStack field: $codecField")
        val constructor = type.constructors.singleOrNull()
            ?: throw IllegalArgumentException("Loot stack field $fieldName needs one source constructor")
        val assignment = constructor.body.findAll(AssignExpr::class.java).singleOrNull { assign ->
            val lhs = assign.target as? FieldAccessExpr
            assign.operator == AssignExpr.Operator.ASSIGN && lhs?.scope?.isThisExpr == true && lhs.nameAsString == fieldName
        } ?: throw IllegalArgumentException("Loot stack field $fieldName is not directly assigned")
        val parameter = constructor.parameters.singleOrNull {
            it.nameAsString == (assignment.value as? NameExpr)?.nameAsString && it.type.resolve().describe() == ITEM_STACK
        } ?: throw IllegalArgumentException("Loot stack field $fieldName does not take a constructor ItemStack")
        require(constructor.body.findAll(NameExpr::class.java).none { it !== assignment.value && it.nameAsString == parameter.nameAsString }) {
            "Loot stack parameter has another use: $parameter"
        }
        val itemReads = type.findAll(FieldAccessExpr::class.java).filter { ref ->
            ref.scope.isThisExpr && ref.nameAsString == fieldName && ref !== assignment.target
        }.map { ref ->
            val call = ref.parentNode.orElse(null) as? MethodCallExpr
            require(call != null && call.scope.orElse(null) === ref && call.arguments.isEmpty() && call.nameAsString in setOf("copy", "getItem")) {
                "Loot stack template is read outside materialization or item identity: $ref"
            }
            call
        }

        val owner = type.resolve().qualifiedName
        fun fieldOfOwner(expr: Expression): Boolean = runCatching {
            val resolved = when (expr) {
                is FieldAccessExpr -> expr.resolve()
                is NameExpr -> expr.resolve()
                else -> return@runCatching false
            }
            resolved.isField && resolved.asField().declaringType().qualifiedName == owner
        }.getOrDefault(false)
        val readScopes = itemReads.map { it.scope.orElseThrow() }
        require(units.none { source ->
            source.findAll(FieldAccessExpr::class.java).any { ref ->
                ref.nameAsString == fieldName && ref !== read && ref !== assignment.target &&
                    readScopes.none { it === ref } && fieldOfOwner(ref)
            } || source.findAll(NameExpr::class.java).any { it.nameAsString == fieldName && fieldOfOwner(it) }
        }) { "Loot stack field $fieldName has a source consumer outside the proven codec and loot uses" }

        // Copy the already migrated constructor so its other parameters match their target types.
        // Providers keep their ItemStack constructor; only the loot callback materializes the decoded template.
        late.getOrPut(unit) { mutableListOf() } += {
            val bridge = constructor.clone()
            bridge.removeComment()
            val forwarding = ExplicitConstructorInvocationStmt().setThis(true)
            for (part in constructor.parameters) {
                val arg = NameExpr(part.nameAsString)
                forwarding.addArgument(if (part === parameter)
                    MethodCallExpr(StaticJavaParser.parseExpression(ITEM_STACK_TEMPLATE), "fromNonEmptyStack").addArgument(arg)
                else arg)
            }
            bridge.setBody(BlockStmt().addStatement(forwarding))
            field.setType(ITEM_STACK_TEMPLATE)
            parameter.setType(ITEM_STACK_TEMPLATE)
            codecField.setScope(StaticJavaParser.parseExpression("$ITEM_STACK_TEMPLATE.CODEC"))
            itemReads.forEach { call ->
                if (call.nameAsString == "copy") call.setName("create")
                else {
                    call.setScope(MethodCallExpr(call.scope.orElseThrow().clone(), "item"))
                    call.setName("value")
                }
            }
            type.addMember(bridge)
        }
    }

    private fun lootModifiers(units: List<CompilationUnit>) {
        val declarations = units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).map { unit to it } }
        val modifierSpecs = declarations.mapNotNull { (unit, type) ->
            val directSuper = type.extendedTypes.singleOrNull()?.let { ext ->
                runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull()
            }
            when (directSuper) {
                LOOT_MODIFIER -> Triple(unit, type, 1)
                ADD_TABLE_LOOT_MODIFIER -> Triple(unit, type, 2)
                else -> null
            }
        }
        val modifiers = modifierSpecs.map { it.first to it.second }
        for ((unit, type) in declarations) {
            if (type.isInterface || type.isAbstract) continue
            val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
            val ancestors = runCatching { resolved.allAncestors.map { it.qualifiedName }.toSet() }.getOrNull() ?: continue
            if (GLOBAL_LOOT_MODIFIER !in ancestors || LOOT_MODIFIER in ancestors) continue
            val hasPriority = type.methods.any { it.nameAsString == "priority" && it.parameters.isEmpty() } ||
                runCatching {
                    resolved.allMethods.any { m ->
                        m.name == "priority" && m.declaration.numberOfParams == 0 && !m.declaration.isAbstract
                    }
                }.getOrDefault(false)
            if (!hasPriority) {
                add(unit) {
                    type.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            "@Override public int priority() { return $GLOBAL_LOOT_MODIFIER.DEFAULT_PRIORITY; }"
                        )
                    )
                }
            }
        }
        val owned = modifiers.associate { (_, type) -> type.resolve().qualifiedName to type }
        val simple = owned.values.map { it.nameAsString }.toSet()
        fun ownedType(type: ClassOrInterfaceType) = type.nameAsString in simple &&
            runCatching { type.resolve().asReferenceType().qualifiedName in owned }.getOrDefault(false)
        fun isDirectAddTable(type: ClassOrInterfaceType) = type.nameAsString == "AddTableLootModifier" &&
            runCatching { type.resolve().asReferenceType().qualifiedName == ADD_TABLE_LOOT_MODIFIER }.getOrDefault(false)
        fun takesInsertedPriority(type: ClassOrInterfaceType) = ownedType(type) || isDirectAddTable(type)
        if (modifiers.isEmpty() && units.none { u -> u.findAll(ObjectCreationExpr::class.java).any { isDirectAddTable(it.type) } }) return
        for ((_, type) in declarations) require(type.extendedTypes.none { ownedType(it) }) {
            "Loot modifier subclass needs priority constructor transport: ${type.nameAsString}"
        }
        for ((unit, type, expectedSuperArgs) in modifierSpecs) {
            require(type.constructors.isNotEmpty()) { "Loot modifier has no source constructor to receive its codec priority: ${type.nameAsString}" }
            for (constructor in type.constructors) {
                val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                require(invocation != null && !invocation.isThis && invocation.expression.isEmpty && invocation.arguments.size == expectedSuperArgs &&
                    constructor.parameters.isNotEmpty() && constructor.parameters.none { it.isVarArgs } &&
                    constructor.getParameter(0).type.resolve().describe() == "$LOOT_CONDITION[]") {
                    "Loot modifier constructor needs a leading conditions parameter and a direct super call: $constructor"
                }
                val names = constructor.findAll(SimpleName::class.java).map { it.identifier }.toSet()
                var priority = "modporterPriority"
                var suffix = 0
                while (priority in names) priority = "modporterPriority${++suffix}"
                val parameter = priority
                add(unit) {
                    constructor.parameters.add(1, Parameter(PrimitiveType.intType(), parameter))
                    invocation.arguments.add(1, NameExpr(parameter))
                }
            }
            lootStackTemplate(unit, type)
        }
        val glmPriorities = Neo2612GlobalLootResources.selectionPriorities(project)
        val modId = Neo2612ModMetadata.modIdOrNull(project)
        val directCreationPriority = IdentityHashMap<ObjectCreationExpr, Int>()
        val helperCreationParam = IdentityHashMap<ObjectCreationExpr, String>()
        if (glmPriorities != null && modId != null) {
            fun ownReturns(method: MethodDeclaration): List<ReturnStmt> =
                method.findAll(ReturnStmt::class.java).filter {
                    it.findAncestor(MethodDeclaration::class.java).orElse(null) === method &&
                        !it.findAncestor(LambdaExpr::class.java).isPresent
                }
            val providerFqn = "net.neoforged.neoforge.common.data.GlobalLootModifierProvider"
            val providers = declarations.filter { (_, type) ->
                !type.isInterface && runCatching {
                    type.resolve().allAncestors.any { it.qualifiedName == providerFqn }
                }.getOrDefault(false)
            }
            val addHelperCalls = linkedMapOf<MethodCallExpr, Pair<Int, String>>()
            val delegatingHelperCalls = linkedMapOf<MethodCallExpr, Pair<MethodDeclaration, String>>()
            val helperUnits = linkedMapOf<String, Pair<CompilationUnit, MethodDeclaration>>()
            val neededHelpers = linkedSetOf<String>()
            val allUnitResolvedCalls by lazy {
                units.flatMap { u ->
                    u.findAll(MethodCallExpr::class.java).mapNotNull { call ->
                        runCatching { (types?.let { Neo2612Resolution.method(call, it) } ?: call.resolve()).qualifiedSignature }.getOrNull()?.let { call to it }
                    }
                }
            }
            val providerSelfCalls = linkedMapOf<String, MutableList<MethodCallExpr>>()
            val allUnitMethodRefs by lazy {
                units.flatMap { u ->
                    u.findAll(MethodReferenceExpr::class.java).mapNotNull { ref ->
                        runCatching { ref.resolve().qualifiedSignature }.getOrNull()
                    }
                }.toSet()
            }
            for ((provUnit, provType) in providers) {
                val methods = provType.methods.filter { it.nameAsString != "start" }
                    .mapNotNull { m -> runCatching { m.resolve().qualifiedSignature }.getOrNull()?.let { it to m } }
                    .toMap()
                methods.forEach { (sig, m) -> helperUnits[sig] = provUnit to m }
                val eligible = linkedSetOf<String>()
                fun isProviderSelfCall(call: MethodCallExpr): Boolean =
                    call.scope.map { it.isThisExpr || it.toString() == provType.nameAsString }.orElse(true)
                fun insideDirectProvider(call: MethodCallExpr): Boolean {
                    var node = call.parentNode.orElse(null)
                    while (node != null) {
                        if (node === provType) return true
                        if (node is ObjectCreationExpr && node.anonymousClassBody.isPresent ||
                            node is com.github.javaparser.ast.stmt.LocalClassDeclarationStmt ||
                            node is ClassOrInterfaceDeclaration) return false
                        node = node.parentNode.orElse(null)
                    }
                    return false
                }
                fun resolveProviderCall(call: MethodCallExpr): String? {
                    runCatching { (types?.let { Neo2612Resolution.method(call, it) } ?: call.resolve()).qualifiedSignature }.getOrNull()
                        ?.takeIf { it in methods }?.let { return it }
                    if (!isProviderSelfCall(call) || !insideDirectProvider(call)) return null
                    val named = methods.entries.filter { it.value.nameAsString == call.nameAsString }
                    if (named.isEmpty() || named.any { it.value.parameters.any { p -> p.isVarArgs } }) return null
                    return named.singleOrNull { it.value.parameters.size == call.arguments.size }?.key
                }
                for (c in provType.findAll(MethodCallExpr::class.java)) {
                    resolveProviderCall(c)?.let { sig -> providerSelfCalls.getOrPut(sig) { mutableListOf() } += c }
                }
                var changed: Boolean
                do {
                    changed = false
                    for ((sig, method) in methods) {
                        if (sig in eligible || method.body.isEmpty) continue
                        val rets = ownReturns(method)
                        if (rets.isEmpty()) continue
                        val ok = rets.all { ret ->
                            val expr = ret.expression.orElse(null)
                            when (expr) {
                                is ObjectCreationExpr -> takesInsertedPriority(expr.type) && expr.anonymousClassBody.isEmpty && expr.arguments.isNotEmpty()
                                is MethodCallExpr -> isProviderSelfCall(expr) && resolveProviderCall(expr) in eligible
                                else -> false
                            }
                        }
                        if (ok) { eligible += sig; changed = true }
                    }
                } while (changed)

                for (call in provType.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString == "add" && it.arguments.size >= 2 && it.scope.map { s -> s.isThisExpr || s.isSuperExpr }.orElse(true)
                }) {
                    val id = (call.getArgument(0) as? StringLiteralExpr)?.asString() ?: continue
                    val priority = glmPriorities["$modId:$id"] ?: continue
                    val arg1 = call.getArgument(1)
                    when (arg1) {
                        is ObjectCreationExpr -> if (takesInsertedPriority(arg1.type)) directCreationPriority[arg1] = priority
                        is MethodCallExpr -> if (isProviderSelfCall(arg1)) {
                            val targetSig = resolveProviderCall(arg1)
                            if (targetSig != null && targetSig in eligible) {
                                addHelperCalls[arg1] = priority to targetSig
                                neededHelpers += targetSig
                            }
                        }
                    }
                }
                val queue = ArrayDeque(neededHelpers.filter { it in methods })
                while (queue.isNotEmpty()) {
                    val sig = queue.removeFirst()
                    val method = methods[sig] ?: continue
                    for (ret in ownReturns(method)) {
                        val delegateCall = ret.expression.orElse(null) as? MethodCallExpr ?: continue
                        val targetSig = resolveProviderCall(delegateCall) ?: continue
                        if (targetSig in eligible) {
                            delegatingHelperCalls[delegateCall] = method to targetSig
                            if (neededHelpers.add(targetSig)) queue.addLast(targetSig)
                        }
                    }
                }
            }
            if (neededHelpers.isNotEmpty()) {
                val allowedHelperCalls = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
                allowedHelperCalls.addAll(addHelperCalls.keys)
                allowedHelperCalls.addAll(delegatingHelperCalls.keys)
                val disallowed = neededHelpers.filterTo(mutableSetOf()) { sig ->
                    sig in allUnitMethodRefs ||
                        allUnitResolvedCalls.any { (c, target) -> target == sig && c !in allowedHelperCalls } ||
                        providerSelfCalls[sig].orEmpty().any { c -> c !in allowedHelperCalls }
                }
                var pruned: Boolean
                do {
                    pruned = false
                    for ((call, pair) in delegatingHelperCalls) {
                        val callerSig = runCatching { pair.first.resolve().qualifiedSignature }.getOrNull()
                        if (pair.second in disallowed && callerSig != null && disallowed.add(callerSig)) pruned = true
                    }
                } while (pruned)
                neededHelpers.removeAll(disallowed)
            }
            val helperParamNames = IdentityHashMap<MethodDeclaration, String>()
            for (sig in neededHelpers) {
                val (hUnit, method) = helperUnits[sig] ?: continue
                val names = method.findAll(SimpleName::class.java).map { it.identifier }.toSet()
                var pName = "modporterPriority"
                var suffix = 0
                while (pName in names) pName = "modporterPriority${++suffix}"
                helperParamNames[method] = pName
                add(hUnit) {
                    method.parameters.add(0, Parameter(PrimitiveType.intType(), pName))
                }
                for (ret in ownReturns(method)) {
                    val creation = ret.expression.orElse(null) as? ObjectCreationExpr ?: continue
                    if (takesInsertedPriority(creation.type)) helperCreationParam[creation] = pName
                }
            }
            for ((call, pair) in addHelperCalls) {
                val (priority, targetSig) = pair
                if (targetSig !in neededHelpers) continue
                val callUnit = call.findCompilationUnit().orElse(null) ?: continue
                add(callUnit) {
                    call.arguments.add(0, StaticJavaParser.parseExpression(priority.toString()))
                }
            }
            for ((call, pair) in delegatingHelperCalls) {
                val (caller, targetSig) = pair
                if (targetSig !in neededHelpers) continue
                val callerParam = helperParamNames[caller] ?: continue
                val callUnit = call.findCompilationUnit().orElse(null) ?: continue
                add(callUnit) {
                    call.arguments.add(0, NameExpr(callerParam))
                }
            }
        }
        for (unit in units) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { takesInsertedPriority(it.type) }) {
                require(creation.anonymousClassBody.isEmpty && creation.arguments.isNotEmpty()) {
                    "Loot modifier construction needs explicit priority transport: $creation"
                }
                val priorityExpr = directCreationPriority[creation]?.toString()
                    ?: helperCreationParam[creation]
                    ?: "$GLOBAL_LOOT_MODIFIER.DEFAULT_PRIORITY"
                add(unit) {
                    creation.arguments.add(1, StaticJavaParser.parseExpression(priorityExpr))
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "new" }) {
                val type = (reference.scope as? TypeExpr)?.type as? ClassOrInterfaceType ?: continue
                if (!ownedType(type)) continue
                // Either codecStart(...)[.and(...)].apply(instance, Type::new) or an inline
                // instance.group(IGlobalLootModifier.LOOT_CONDITIONS_CODEC.fieldOf("conditions").forGetter(m -> m.conditions), ...).apply(instance, Type::new)
                // widens with the codec's priority field.
                val apply = reference.parentNode.orElse(null) as? MethodCallExpr
                val applyScope = apply?.scope?.orElse(null)
                val bound = apply != null && apply.nameAsString == "apply" && apply.arguments.size == 2 && apply.getArgument(1) === reference &&
                    (codecStart(applyScope) || rewriteInlineConditionsGroup(unit, apply, applyScope))
                require(bound) {
                    "Loot modifier constructor reference is not bound to the base codec fields: $reference"
                }
            }
        }
    }

    private enum class ToolKind(val source: String, val arity: Int, val target: String?) {
        DIGGER("net.minecraft.world.item.DiggerItem", 3, "LegacyDiggerItem"),
        PICKAXE("net.minecraft.world.item.PickaxeItem", 2, "LegacyPickaxeItem"),
        SWORD("net.minecraft.world.item.SwordItem", 2, "LegacySwordItem"),
        AXE("net.minecraft.world.item.AxeItem", 2, null),
        SHOVEL("net.minecraft.world.item.ShovelItem", 2, null),
        HOE("net.minecraft.world.item.HoeItem", 2, null),
        TIERED("net.minecraft.world.item.TieredItem", 2, "LegacyTieredItem")
    }

    private fun identityContext(type: ClassOrInterfaceType): Boolean {
        var owner: com.github.javaparser.ast.Node? = type.parentNode.orElse(null)
        while (owner is com.github.javaparser.ast.type.Type) owner = owner.parentNode.orElse(null)
        if (owner is ClassExpr) {
            val annotation = owner.findAncestor(com.github.javaparser.ast.expr.AnnotationExpr::class.java).orElse(null)
            val nonMixinAnnotation = annotation != null && runCatching { annotation.resolve().qualifiedName }.getOrNull()
                ?.let { !it.startsWith("org.spongepowered.asm.mixin.") && !it.startsWith("com.llamalad7.mixinextras.") } == true
            if (nonMixinAnnotation) return false
        }
        return owner is InstanceOfExpr || owner is CastExpr || owner is ClassExpr || owner is TypePatternExpr
    }

    private fun tools(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val kinds = ToolKind.entries.associateBy { it.source }
        val simpleNames = kinds.keys.map { it.substringAfterLast('.') }.toSet()
        tiers.plan(unit, actions)
        if (tiers.used) helpers += listOf("LegacyTieredItem", "LegacySwordItem", "LegacyDiggerItem", "LegacyPickaxeItem")
        // api-types.json renames DiggerItem/PickaxeItem/SwordItem to generated helpers; vanilla 26.1.2 tools
        // are plain Items, so a runtime type test against the old class cannot be preserved.
        for (type in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString in simpleNames }) {
            if (tiers.handled(type)) continue
            val kind = kinds[type.resolve().asReferenceType().qualifiedName] ?: continue
            val target = kind.target ?: continue
            helpers += target; helpers += "LegacyTieredItem"
            if (kind == ToolKind.PICKAXE) helpers += "LegacyDiggerItem"
            if (kind == ToolKind.SWORD && swordTest(type, actions)) continue
            require(!identityContext(type)) { "${type.nameAsString} runtime identity has no 26.1.2 class: ${type.parentNode.orElse(type)}" }
        }
        val accepted = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString in simpleNames }) {
            val kind = kinds[creation.type.resolve().asReferenceType().qualifiedName] ?: continue
            require(creation.anonymousClassBody.isEmpty) { "Anonymous ${kind.source} subclass needs explicit tool transport: $creation" }
            if (kind == ToolKind.TIERED) tieredSite(unit, creation.arguments, creation) { creation.arguments }
            else accepted += toolSite(unit, creation.arguments, kind, creation) { creation.arguments }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val parent = type.extendedTypes.singleOrNull()?.takeIf { it.nameAsString in simpleNames } ?: continue
            val kind = kinds[parent.resolve().asReferenceType().qualifiedName] ?: continue
            require(type.constructors.isNotEmpty()) { "Implicit ${kind.source} super constructor has no tool contract: ${type.nameAsString}" }
            for (constructor in type.constructors) {
                val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    ?: throw IllegalArgumentException("Tool constructor needs an explicit super call: $constructor")
                if (invocation.isThis) continue
                require(invocation.expression.isEmpty) { "Qualified tool super call needs enclosing-instance transport: $invocation" }
                if (kind == ToolKind.TIERED) tieredSite(unit, invocation.arguments, invocation) { invocation.arguments }
                else if (kind == ToolKind.DIGGER && invocation.arguments.size == 3 &&
                    invocation.getArgument(2) is NameExpr && constructor.parameters.any { parameter ->
                        parameter.nameAsString == invocation.getArgument(2).asNameExpr().nameAsString &&
                            parameter.type.resolve().describe() == ITEM_PROPERTIES
                    }) {
                    // Preserve all three operands in source order. The overload sets
                    // mining properties without replacing caller-owned attributes.
                    helpers += "LegacyDiggerItem"
                    helpers += "LegacyTieredItem"
                }
                else if (kind in setOf(ToolKind.PICKAXE, ToolKind.SWORD) && invocation.arguments.size == 2 &&
                    callerSuppliedToolProperties(unit, constructor, invocation.getArgument(0), invocation.getArgument(1), kind)) {
                    // Preserve caller-owned Properties or custom attributes while applying the
                    // 1.21.1 tool components (durability, repairable, enchantable, mining/sword rules).
                    helpers += kind.target!!
                    helpers += "LegacyTieredItem"
                    if (kind == ToolKind.PICKAXE) {
                        helpers += "LegacyDiggerItem"
                        late.getOrPut(unit) { mutableListOf() } += {
                            invocation.arguments.add(StaticJavaParser.parseExpression("$helperPackage.LegacyTieredItem.TieredProperties.APPLY"))
                        }
                    } else {
                        helpers += "LegacySwordProperties"
                        late.getOrPut(unit) { mutableListOf() } += {
                            val current = invocation.arguments
                            val tierClone = current[0].clone()
                            val propsArg = current[1].clone()
                            current[1] = MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacySwordProperties"), "apply")
                                .addArgument(tierClone).addArgument(propsArg)
                        }
                    }
                }
                else accepted += toolSite(unit, invocation.arguments, kind, invocation) { invocation.arguments }
            }
            // A 1.21.1 TieredItem keeps Item#hurtEnemy; only diggers and swords reported every hit.
            if (kind != ToolKind.TIERED) hurtEnemy(type, actions)
        }
        // Entity classes commonly declare their own createAttributes(); only the 3-operand tool factories matter.
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "createAttributes" && it.arguments.size == 3 && it !in accepted }) {
            val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            if (owner !in setOf(DIGGER_ITEM, SWORD_ITEM)) continue
            val setter = call.parentNode.orElse(null) as? MethodCallExpr
            if (owner == DIGGER_ITEM && setter?.nameAsString == "attributes" &&
                setter.arguments.singleOrNull() === call &&
                runCatching { setter.resolve().declaringType().qualifiedName }.getOrNull() == ITEM_PROPERTIES &&
                call.scope.map { scope ->
                    if (types == null || scope !is NameExpr && scope !is FieldAccessExpr && scope !is TypeExpr) false
                    else runCatching {
                        val context = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(scope, types)
                        val name = scope.toString()
                        !context.solveSymbol(name.substringBefore('.')).isSolved && context.solveType(name).isSolved
                    }.getOrDefault(false)
                }.orElse(true)) {
                helpers += "LegacyToolAttributes"
                late.getOrPut(unit) { mutableListOf() } += {
                    call.setScope(StaticJavaParser.parseExpression("$helperPackage.LegacyToolAttributes"))
                    call.arguments.toList().forEach { argument -> renameTierReads(argument).takeIf { it !== argument }?.let { argument.replace(it) } }
                }
                continue
            }
            require(call in accepted) { "Tool attribute modifiers outside a tool constructor have no 26.1.2 factory: $call" }
        }
        canAttackBlock(unit, actions)
    }

    /**
     * 1.21.1 `TieredItem(tier, properties)` = `Item(properties.durability(tier.getUses()))` with the tier's enchantment
     * value and repair ingredient. The tier operand is evaluated once in both versions; LegacyTieredItem's marked
     * constructor applies the material's durability, repairable and enchantable components after the source
     * properties, where 1.21.1 applied durability.
     */
    private fun tieredSite(unit: CompilationUnit, arguments: NodeList<Expression>, site: com.github.javaparser.ast.Node,
                           live: () -> NodeList<Expression>) {
        require(arguments.size == 2) { "TieredItem constructor shape has no 26.1.2 tier contract: $site" }
        helpers += "LegacyTieredItem"
        late.getOrPut(unit) { mutableListOf() } += {
            live().add(StaticJavaParser.parseExpression("$helperPackage.LegacyTieredItem.TieredProperties.APPLY"))
        }
    }

    /**
     * Whether a PickaxeItem/SwordItem subclass super(...) properties argument is either a caller-owned
     * Item.Properties constructor parameter or an Item.Properties#attributes(customModifiers) chain that does
     * not invoke DiggerItem/SwordItem#createAttributes (so tool components must be applied without overwriting
     * caller attributes).
     */
    private fun callerSuppliedToolProperties(
        unit: CompilationUnit,
        constructor: com.github.javaparser.ast.body.ConstructorDeclaration,
        tier: Expression,
        argument: Expression,
        kind: ToolKind
    ): Boolean {
        if (kind == ToolKind.SWORD && !pure(tier)) return false
        if (argument is NameExpr && constructor.parameters.any { parameter ->
                parameter.nameAsString == argument.nameAsString &&
                    runCatching { parameter.type.resolve().describe() }.getOrNull() == ITEM_PROPERTIES
            }) return true
        val call = argument as? MethodCallExpr ?: return false
        if (call.nameAsString != "attributes" || call.arguments.size != 1) return false
        if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != ITEM_PROPERTIES) return false
        fun unwrap(expr: Expression): Expression = if (expr is EnclosedExpr) unwrap(expr.inner) else expr
        val attrArg = call.getArgument(0)
        val visibility = (attrArg as? MethodCallExpr)?.takeIf { c ->
            c.nameAsString == "withTooltip" && c.arguments.singleOrNull() is BooleanLiteralExpr &&
                runCatching { c.resolve().declaringType().qualifiedName }.getOrNull() == ITEM_ATTRIBUTE_MODIFIERS
        }
        val unwrapped = visibility?.scope?.orElse(null)?.let(::unwrap) ?: unwrap(attrArg)
        if (attributeShape(unit, unwrapped) != null) return false
        return argument.findAll(MethodCallExpr::class.java).none { inner ->
            inner.nameAsString == "createAttributes" &&
                runCatching { inner.resolve().declaringType().qualifiedName }.getOrNull() in setOf(DIGGER_ITEM, SWORD_ITEM)
        }
    }

    /**
     * The attributes operand of a tool constructor: `DiggerItem|SwordItem.createAttributes(tier, damage, speed)`, that
     * call extended by `withModifierAdded` steps, or a call of a static method of this unit whose single return is
     * such an expression over its own (never reassigned) parameters in order. [factory] is the createAttributes call;
     * [tier] and [operands] are the tier, damage and speed the constructor's tool properties receive.
     */
    private class AttributeShape(val factory: MethodCallExpr, val tier: Expression, val operands: List<Expression>, val extended: Boolean,
                                 val wrapper: MethodDeclaration? = null)

    private fun attributeShape(unit: CompilationUnit, expression: Expression): AttributeShape? {
        val call = expression as? MethodCallExpr ?: return null
        fun factory(candidate: MethodCallExpr) = candidate.nameAsString == "createAttributes" && candidate.arguments.size == 3 &&
            runCatching { candidate.resolve().declaringType().qualifiedName }.getOrNull() in setOf(DIGGER_ITEM, SWORD_ITEM)
        if (factory(call)) return AttributeShape(call, call.getArgument(0), call.arguments.drop(1), extended = false)
        var inner: Expression = call
        var steps = 0
        while (true) {
            val step = inner as? MethodCallExpr ?: break
            if (step.nameAsString != "withModifierAdded" || step.arguments.size != 3 ||
                runCatching { step.resolve().declaringType().qualifiedName }.getOrNull() != ITEM_ATTRIBUTE_MODIFIERS) break
            inner = step.scope.orElse(null) ?: return null
            steps++
        }
        if (steps > 0) return (inner as? MethodCallExpr)?.takeIf { factory(it) }?.let { AttributeShape(it, it.getArgument(0), it.arguments.drop(1), extended = true) }
        val method = runCatching { call.resolve().toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: return null
        if (!method.isStatic || method.findCompilationUnit().orElse(null) !== unit || method.parameters.size != 3 || call.arguments.size != 3) return null
        val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) ?: return null
        val body = attributeShape(unit, returned)?.takeIf { it.wrapper == null } ?: return null
        val names = method.parameters.map { it.nameAsString }
        if ((listOf(body.tier) + body.operands).map { (it as? NameExpr)?.nameAsString } != names) return null
        val reassigned = method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString in names } ||
            method.findAll(UnaryExpr::class.java).any { it.operator.name.contains("CREMENT") && (it.expression as? NameExpr)?.nameAsString in names }
        if (reassigned) return null
        return AttributeShape(body.factory, call.getArgument(0), call.arguments.drop(1), extended = true, wrapper = method)
    }

    /**
     * Accept `(tier[, mineable], base.attributes(A))` where A is an [AttributeShape] over the constructor's own tier.
     * The attributes call must be the whole properties argument, so every source property is applied before the tool
     * properties in both versions; the late action then moves the operands into the 26.1.2 factory. An extended shape
     * keeps its expression after the 26.1.2 tool properties, its createAttributes reading LegacyToolAttributes (the
     * 1.21.1 factory, equal to the private 26.1.2 ToolMaterial#createToolAttributes), so the final ATTRIBUTE_MODIFIERS
     * are the 1.21.1 list; the 26.1.2 axe, shovel and hoe constructors apply their tool attributes after the given
     * properties, so an extended shape cannot reach them.
     */
    private fun toolSite(unit: CompilationUnit, arguments: NodeList<Expression>, kind: ToolKind, site: com.github.javaparser.ast.Node,
                         live: () -> NodeList<Expression>): MethodCallExpr {
        require(arguments.size == kind.arity) { "${kind.source} constructor shape has no 26.1.2 tool contract: $site" }
        val propertiesIndex = kind.arity - 1
        val tier = arguments[0]
        val link = arguments[propertiesIndex] as? MethodCallExpr
        val attributes = link?.arguments?.singleOrNull()
        val visibility = (attributes as? MethodCallExpr)?.takeIf { call ->
            call.nameAsString == "withTooltip" && call.arguments.singleOrNull() is BooleanLiteralExpr &&
                runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == ITEM_ATTRIBUTE_MODIFIERS
        }
        fun unwrap(expression: Expression): Expression = if (expression is EnclosedExpr) unwrap(expression.inner) else expression
        val attributeFactory = visibility?.scope?.orElse(null)?.let(::unwrap) ?: attributes
        val shape = attributeFactory?.let { attributeShape(unit, it) }
        require(link != null && link.nameAsString == "attributes" && link.scope.isPresent && shape != null &&
            link.resolve().declaringType().qualifiedName == ITEM_PROPERTIES && shape.tier == tier &&
            (pure(tier) || materials.materialCreation(tier)) &&
            arguments.take(propertiesIndex).all { movable(it) || materials.materialCreation(it) } && shape.operands.all { movable(it) }) {
            "Tool properties are not the tier's own createAttributes contract: $site"
        }
        require(visibility == null || kind.target != null && !shape.extended) {
            "Tooltip visibility needs a direct tool attribute factory applied to item properties: $site"
        }
        if (visibility != null) {
            val name = "LegacyAttributeTooltip"
            val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }
            mixins.register(project, Neo2612GeneratedMixins.Mixin(name, source, "net.minecraft.world.item.Item\$Properties",
                "net/minecraft/world/item/Item.java", "ef86298f06ad1b1db649e668d1eedaa7a703a07f2cab154994f3df76086f6885",
                family = "tool attribute visibility"))
            helpers += "LegacyToolTooltip"
        }
        // A 26.1.2 axe, shovel or hoe constructor sets its tool attributes itself, so the 1.21.1 list follows it as an
        // initializer appended after the item's own; its expression then runs after the constructor instead of before.
        val appended = shape.extended && kind.target == null
        require(!appended || pureConstruction(shape.wrapper?.let { wrapper ->
            (wrapper.body.orElseThrow().statements.single() as ReturnStmt).expression.orElseThrow() } ?: link.arguments.single()) &&
            shape.wrapper.let { it == null || link.arguments.single().let { call -> call is MethodCallExpr && call.arguments.all { argument -> movable(argument) } } }) {
            "Tool attribute modifiers beyond createAttributes on the 26.1.2 ${kind.source.substringAfterLast('.')} constructor need an " +
                "effect-free modifier expression to follow the constructor: $site"
        }
        if (appended) helpers += "LegacyToolAttributes"
        kind.target?.let { helpers += it; helpers += "LegacyTieredItem" }
        if (shape.extended) {
            helpers += "LegacyToolAttributes"
            // The wrapper keeps its body for every caller; createAttributes reads the 1.21.1 factory either way.
            late.getOrPut(unit) { mutableListOf() } += {
                shape.factory.setScope(StaticJavaParser.parseExpression("$helperPackage.LegacyToolAttributes"))
                shape.factory.arguments.toList().forEach { argument -> renameTierReads(argument).takeIf { it !== argument }?.let { argument.replace(it) } }
            }
        }
        late.getOrPut(unit) { mutableListOf() } += {
            val current = live()
            var properties = current[propertiesIndex]
            var key: Expression? = null
            // Leave the registry identity and description prefix attached while editing the inner attributes.
            while (properties is MethodCallExpr) {
                when {
                    properties.nameAsString == "setId" && properties.arguments.size == 1 -> key = properties.getArgument(0)
                    properties.nameAsString == "useItemDescriptionPrefix" && properties.arguments.isEmpty() -> Unit
                    else -> break
                }
                properties = properties.scope.orElseThrow()
            }
            val bound = properties as? MethodCallExpr
            val outer = bound?.arguments?.singleOrNull() as? MethodCallExpr
            val modifiers = if (visibility == null) outer else outer?.scope?.orElse(null)?.let(::unwrap) as? MethodCallExpr
            check(bound != null && bound.nameAsString == "attributes" && modifiers != null &&
                (if (shape.extended) modifiers === attributes else modifiers.nameAsString == "createAttributes")) {
                "Another contract replaced the tool attribute properties: $site"
            }
            val material = current[0].clone()
            val operands = if (shape.extended) shape.operands else modifiers.arguments.drop(1)
            val damage = renameTierReads(operands[0].clone())
            val speed = renameTierReads(operands[1].clone())
            val base = bound.scope.orElseThrow().clone()
            fun withTool(tool: MethodCallExpr): Expression = when {
                visibility != null -> MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyToolTooltip"), "apply")
                    .addArgument(tool).addArgument(requireNotNull(outer).getArgument(0).clone())
                shape.extended -> MethodCallExpr(tool, "attributes").addArgument(modifiers)
                else -> tool
            }
            when (kind) {
                ToolKind.SWORD -> bound.replace(withTool(MethodCallExpr(base, "sword").addArgument(material).addArgument(damage).addArgument(speed)))
                ToolKind.PICKAXE -> bound.replace(withTool(MethodCallExpr(base, "pickaxe").addArgument(material).addArgument(damage).addArgument(speed)))
                ToolKind.DIGGER -> {
                    bound.replace(withTool(MethodCallExpr(base, "tool").addArgument(material).addArgument(current[1].clone())
                        .addArgument(damage).addArgument(speed).addArgument(DoubleLiteralExpr("0.0F"))))
                    current.removeAt(1)
                }
                else -> {
                    bound.replace(base)
                    current.add(1, damage)
                    current.add(2, speed)
                    if (appended) {
                        check(key != null) { "Appended tool attributes need the item's registry key from its constructor identity: $site" }
                        val helper = "$helperPackage.LegacyToolAttributes"
                        when (site) {
                            is ExplicitConstructorInvocationStmt -> {
                                val body = site.parentNode.orElseThrow() as com.github.javaparser.ast.stmt.BlockStmt
                                body.statements.add(body.statements.indexOf(site) + 1, ExpressionStmt(MethodCallExpr(StaticJavaParser.parseExpression(helper), "append")
                                    .addArgument(key.clone()).addArgument(modifiers)))
                            }
                            is ObjectCreationExpr -> {
                                val call = MethodCallExpr(StaticJavaParser.parseExpression(helper), "append")
                                site.replace(call)
                                call.addArgument(site).addArgument(key.clone()).addArgument(modifiers)
                            }
                            else -> error("Appended tool attributes have no statement position: $site")
                        }
                    }
                    // 26.1.2 AxeItem/ShovelItem/HoeItem keep no material; 1.21.1 tier queries read the one captured here,
                    // from the same pure or constant operand the constructor received.
                    if (tiers.used) when (site) {
                        is ExplicitConstructorInvocationStmt -> {
                            val body = site.parentNode.orElseThrow() as com.github.javaparser.ast.stmt.BlockStmt
                            body.statements.add(body.statements.indexOf(site) + 1, ExpressionStmt(tiers.capture(ThisExpr(), material.clone())))
                        }
                        is ObjectCreationExpr -> {
                            val outer = (site.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { appended && it.arguments.firstOrNull() === site } ?: site
                            val call = tiers.capture(NameExpr("modporterCaptured"), material.clone())
                            outer.replace(call)
                            call.setArgument(0, outer)
                        }
                        else -> error("Captured tool material has no statement position: $site")
                    }
                }
            }
        }
        return shape.factory
    }

    /**
     * `tier.getSpeed()` on a pure receiver that every 1.21.1 Tier implementation answers from a final field or a
     * constant: vanilla Tiers (Tiers 21, 41-43) and NeoForge SimpleTier (SimpleTier 20, 41-43) return their final
     * `speed`, and a source Tier class becomes a ToolMaterial constant here only when its getSpeed returns a literal or
     * a static final constant. 26.1.2 ToolMaterial is a record whose `speed()` returns that same value, so the read
     * can move and repeat.
     */
    private fun stableTierRead(expression: Expression): Boolean {
        val call = expression as? MethodCallExpr ?: return false
        if (call.nameAsString != "getSpeed" || call.arguments.isNotEmpty() || !call.scope.map { pure(it) }.orElse(false)) return false
        val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ?: return false
        if (owner !in setOf(TIER, "net.minecraft.world.item.Tiers", "net.neoforged.neoforge.common.SimpleTier") && owner !in materials.statelessTiers) return false
        return materials.statelessTiers.values.all { type ->
            val returned = (type.methods.single { it.nameAsString == "getSpeed" && it.parameters.isEmpty() }.body.orElse(null)
                ?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            returned != null && (returned is LiteralExpr || (returned is UnaryExpr && returned.expression is LiteralExpr) || constantField(returned))
        }
    }

    /**
     * An expression whose evaluation has no effect and reads no mutable state, so it may run after the constructor:
     * literals, variables, field reads, arithmetic of [movable] operands, `new AttributeModifier(...)`, the
     * ResourceLocation factories, the 1.21.1 tool attribute factories and ItemAttributeModifiers#withModifierAdded.
     */
    private fun pureConstruction(expression: Expression): Boolean = when (expression) {
        is LiteralExpr, is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> pureConstruction(expression.scope)
        is EnclosedExpr -> pureConstruction(expression.inner)
        is UnaryExpr -> expression.operator in setOf(UnaryExpr.Operator.MINUS, UnaryExpr.Operator.PLUS) && pureConstruction(expression.expression)
        is CastExpr -> pureConstruction(expression.expression)
        is BinaryExpr -> movable(expression)
        is ObjectCreationExpr -> expression.anonymousClassBody.isEmpty && expression.scope.isEmpty &&
            runCatching { expression.type.resolve().asReferenceType().qualifiedName }.getOrNull() == "net.minecraft.world.entity.ai.attributes.AttributeModifier" &&
            expression.arguments.all { pureConstruction(it) }
        is MethodCallExpr -> stableTierRead(expression) || runCatching { expression.resolve() }.getOrNull()?.let { method ->
            "${method.declaringType().qualifiedName}#${method.name}" in PURE_FACTORIES
        } == true && expression.scope.map { pureConstruction(it) }.orElse(true) && expression.arguments.all { pureConstruction(it) }
        else -> false
    }

    private fun constantField(expression: Expression): Boolean = runCatching {
        val field = when (expression) { is NameExpr -> expression.resolve(); is FieldAccessExpr -> expression.resolve(); else -> null }
        field != null && field.isField && field.asField().isStatic && Neo2612SerializerContracts.isFinal(field.asField())
    }.getOrDefault(false)

    /**
     * The 26.1.2 record accessor of every [stableTierRead] in [expression] (the operands [movable] accepted), as a fresh
     * expression the printer renders from its tree; [expression] itself when it reads no tier getter.
     */
    private fun renameTierReads(expression: Expression): Expression {
        if (expression.findAll(MethodCallExpr::class.java).none { it.nameAsString == "getSpeed" && it.arguments.isEmpty() }) return expression
        val fresh = StaticJavaParser.parseExpression<Expression>(expression.toString())
        fresh.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getSpeed" && it.arguments.isEmpty() }.forEach { it.setName("speed") }
        return fresh
    }

    /**
     * 1.21.1 awards ITEM_USED and runs postHurtEnemy only when hurtEnemy returns true; 26.1.2 hurtEnemy is
     * void and derives the result from WEAPON after the callback. A proved true callback activates the shared
     * identity-bound frame so breaking the last item cannot discard its source result/stat. Post-hit keeps Player's
     * existing nonempty-stack guard and the converted tool's ordinary Weapon damage.
     */
    private fun hurtEnemy(type: ClassOrInterfaceDeclaration, actions: MutableList<() -> Unit>) {
        for (method in type.methods.filter { it.nameAsString == "hurtEnemy" && it.parameters.size == 3 }) {
            val resolved = method.resolve()
            if ((0 until 3).map { resolved.getParam(it).type.describe() } != listOf(ITEM_STACK, LIVING_ENTITY, LIVING_ENTITY)) continue
            val returns = method.findAll(ReturnStmt::class.java).filter {
                it.findAncestor(MethodDeclaration::class.java).orElse(null) === method && it.findAncestor(LambdaExpr::class.java).isEmpty
            }
            fun platformHit(expression: Expression?): MethodCallExpr? = (expression as? MethodCallExpr)?.takeIf {
                it.scope.orElse(null) is SuperExpr && it.nameAsString == "hurtEnemy" && it.resolve().declaringType().qualifiedName in setOf(DIGGER_ITEM, SWORD_ITEM)
            }
            // 1.21.1 DiggerItem/SwordItem#hurtEnemy return the constant true: an unreassigned local holding that
            // result is true wherever it is read.
            val hitLocals = method.findAll(VariableDeclarator::class.java).filter { variable ->
                platformHit(variable.initializer.orElse(null)) != null &&
                    variable.parentNode.flatMap { it.parentNode }.map { it is ExpressionStmt && it.parentNode.map { block -> block is BlockStmt }.orElse(false) }.orElse(false) &&
                    (variable.parentNode.orElse(null) as? VariableDeclarationExpr)?.variables?.size == 1 &&
                    method.findAll(AssignExpr::class.java).none { it.target.isNameExpr && it.target.asNameExpr().nameAsString == variable.nameAsString } &&
                    method.findAll(VariableDeclarator::class.java).count { it.nameAsString == variable.nameAsString } == 1
            }
            for (variable in hitLocals) {
                val statement = variable.findAncestor(ExpressionStmt::class.java).orElseThrow()
                actions += {
                    val block = statement.parentNode.orElseThrow() as BlockStmt
                    val call = variable.initializer.orElseThrow().clone()
                    block.statements.addBefore(ExpressionStmt(call), statement)
                    variable.setInitializer(BooleanLiteralExpr(true))
                }
            }
            for (statement in returns) {
                val value = statement.expression.orElse(null)
                val superCall = platformHit(value)
                val trueLocal = value is NameExpr && hitLocals.any { it.nameAsString == value.nameAsString }
                require((value is BooleanLiteralExpr && value.value) || superCall != null || trueLocal) {
                    "Tool hit callback can skip the post-hit damage that 26.1.2 always applies: ${type.nameAsString}#hurtEnemy"
                }
                actions += {
                    if (superCall != null) statement.replace(BlockStmt(NodeList(ExpressionStmt(superCall.clone()), ReturnStmt())))
                    else statement.replace(ReturnStmt())
                }
            }
            val activation = hitTransport.activation(method.getParameter(0).nameAsString)
            actions += {
                method.body.orElseThrow().statements.addFirst(activation)
                method.setType(com.github.javaparser.ast.type.VoidType())
            }
        }
    }

    /**
     * 1.21.1 Item#canAttackBlock(BlockState, Level, BlockPos, Player) is asked only for players; 26.1.2
     * Item#canDestroyBlock(ItemStack, BlockState, Level, BlockPos, LivingEntity) is reached only through
     * ItemStack#canDestroyBlock(..., Player) (CommonHooks), so the player branch carries the source body.
     */
    private fun canAttackBlock(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val converted = IdentityHashMap<MethodDeclaration, String>()
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == "canAttackBlock" && it.parameters.size == 4 }) {
            val resolved = method.resolve()
            if (resolved.declaringType().allAncestors.none { it.qualifiedName == ITEM }) continue
            if ((0 until 4).map { resolved.getParam(it).type.describe() } != listOf(BLOCK_STATE, LEVEL, BLOCK_POS, PLAYER)) continue
            val body = method.body.orElseThrow { IllegalArgumentException("Block attack predicate has no source body: $method") }
            val names = method.findAll(SimpleName::class.java).map { it.identifier }.toSet()
            fun free(base: String): String { var name = base; var suffix = 0; while (name in names) name = base + ++suffix; return name }
            val stack = free("modporterStack")
            val user = free("modporterUser")
            val (state, level, pos, player) = method.parameters.map { it.nameAsString }
            converted[method] = stack
            actions += {
                method.setName("canDestroyBlock")
                method.parameters.add(0, Parameter(StaticJavaParser.parseType(ITEM_STACK), stack))
                method.getParameter(4).setType(StaticJavaParser.parseType(LIVING_ENTITY)).setName(user)
                // The lexical printer drops type-pattern bindings; bind the player with a checked cast instead.
                body.statements.addFirst(StaticJavaParser.parseStatement("$PLAYER $player = ($PLAYER) $user;"))
                body.statements.addFirst(StaticJavaParser.parseStatement(
                    "if (!($user instanceof $PLAYER)) return super.canDestroyBlock($stack, $state, $level, $pos, $user);"))
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "canAttackBlock" && it.arguments.size == 4 }) {
            val resolved = call.resolve()
            val declaring = resolved.declaringType()
            if (declaring.qualifiedName != ITEM && declaring.allAncestors.none { it.qualifiedName == ITEM }) continue
            val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val stack = enclosing?.let { converted[it] }
            require(call.scope.orElse(null) is SuperExpr && stack != null) {
                "Block attack query needs an ItemStack receiver in 26.1.2: $call"
            }
            actions += {
                call.setName("canDestroyBlock")
                call.arguments.add(0, NameExpr(stack))
            }
        }
    }

    fun generated(): Map<Path, String> = helpers.associate { name ->
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) { "Missing tool helper template: $name" }
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helperPackage)
            .replace("@MIXIN_PACKAGE@", mixins.packageName(project))
            .replace("@MODID@", Neo2612Datagen().modId(project))
            .replace("@SOUNDS@", consumableSounds.entries.joinToString(",\n        ") { (owner, sounds) ->
                fun supplier(field: String?) = field?.let { "() -> holder($it)" } ?: "null"
                "new Sounds($owner.class, ${supplier(sounds[0])}, ${supplier(sounds[1])})"
            })
        project.resolve("src/main/java/${helperPackage.replace('.', '/')}/$name.java") to template
    } + materials.generated() + lookups.generated() + dynamicFoods.generated() + staticFoods.generated() + configFoods.generated() + itemUse.generated() +
        useEffects.also { it.dynamicFoods = dynamicFoods.used }.generated() + tiers.generated("LegacyDigActions" in helpers) + itemParticles.generated(project) + fireResistance.generated(project) +
        legacyIngredientValues.generated() + foodFacade.generated() +
        entitySounds.generated(project) + itemUseResults.generated() + dynamicDescriptions.generated()

    /**
     * `x instanceof SwordItem [s]`. 1.21.1 SwordItem instances are vanilla's six swords (Items) and source or
     * third-party subclasses. 26.1.2 replaced that class test with the `#minecraft:swords` tag in the same vanilla
     * paths (Player sweep, NeoForge IItemExtension#canPerformAction(SWORD_SWEEP)); this project's converted swords
     * stay LegacySwordItem. LegacySwordItem#isSword tests exactly those two identities. A binding keeps the Item type,
     * so it is only accepted where every use needs nothing beyond Item.
     */
    private fun swordTest(type: ClassOrInterfaceType, actions: MutableList<() -> Unit>): Boolean {
        var owner: com.github.javaparser.ast.Node? = type.parentNode.orElse(null)
        if (owner is TypePatternExpr) owner = owner.parentNode.orElse(null)
        val test = owner as? InstanceOfExpr ?: return false
        if (test.type !== type && (test.pattern.orElse(null) as? TypePatternExpr)?.type !== type) return false
        // A pattern test reaches here through both its own type and its pattern's type.
        if (!swordTests.add(test)) return true
        val pattern = test.pattern.orElse(null)
        require(pattern == null || pattern is TypePatternExpr) { "Record pattern on a sword test has no 26.1.2 contract: $test" }
        val binding = (pattern as? TypePatternExpr)?.nameAsString
        val helper = "$helperPackage.LegacySwordItem"
        val item = type.resolve().asReferenceType().allAncestors.first { it.qualifiedName == ITEM }.typeDeclaration.orElseThrow()
        fun onItem(declaring: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration, name: String, arity: Int) =
            declaring.qualifiedName == ITEM || item.allAncestors.any { it.qualifiedName == declaring.qualifiedName } ||
                // A SwordItem/TieredItem override of an Item method dispatches through the Item declaration.
                item.declaredMethods.any { it.name == name && it.numberOfParams == arity }
        val uses = mutableListOf<NameExpr>()
        if (binding != null) {
            val scope = test.findAncestor(MethodDeclaration::class.java).map { it as com.github.javaparser.ast.Node }
                .or { test.findAncestor(com.github.javaparser.ast.body.FieldDeclaration::class.java).map { it as com.github.javaparser.ast.Node } }.orElseThrow()
            require(scope.findAll(TypePatternExpr::class.java).count { it.nameAsString == binding } == 1 &&
                scope.findAll(VariableDeclarator::class.java).none { it.nameAsString == binding } &&
                scope.findAll(com.github.javaparser.ast.body.Parameter::class.java).none { it.nameAsString == binding }) {
                "Sword binding name is reused in its method: $test"
            }
            for (use in scope.findAll(NameExpr::class.java).filter { it.nameAsString == binding }) {
                uses += use
                val parent = use.parentNode.orElse(null)
                val itemOnly = when {
                    parent is BinaryExpr && parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) -> true
                    parent is MethodCallExpr && parent.scope.orElse(null) === use -> runCatching { parent.resolve().declaringType() }.getOrNull()
                        ?.let { declaring -> onItem(declaring, parent.nameAsString, parent.arguments.size) } == true
                    parent is MethodCallExpr || parent is ObjectCreationExpr -> {
                        val call = parent as com.github.javaparser.resolution.Resolvable<*>
                        val arguments = if (parent is MethodCallExpr) parent.arguments else (parent as ObjectCreationExpr).arguments
                        val index = arguments.indexOfFirst { it === use }
                        val declaration = runCatching { call.resolve() as com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration }.getOrNull()
                        index >= 0 && declaration != null && index < declaration.numberOfParams &&
                            declaration.getParam(index).type.describe() in setOf(ITEM, "net.minecraft.world.level.ItemLike", "java.lang.Object")
                    }
                    else -> false
                }
                require(itemOnly) { "Sword binding is used beyond its 26.1.2 Item type: $use in $parent" }
            }
        }
        fun isSword(value: Expression) = MethodCallExpr(StaticJavaParser.parseExpression(helper), "isSword").addArgument(value)
        if (binding == null) {
            actions += { test.replace(isSword(test.expression.clone())) }
            return true
        }
        // The lexical printer cannot rewrite type patterns, so the binding becomes an unpatterned stable value:
        // the tested name itself when it is never reassigned, or a fresh local holding the operand, declared
        // where the condition already evaluated it first.
        val operand = test.expression
        val callable = test.findAncestor(LambdaExpr::class.java).map { it as com.github.javaparser.ast.Node }
            .or { test.findAncestor(MethodDeclaration::class.java).map { it as com.github.javaparser.ast.Node } }.orElseThrow()
        val stableName = operand is NameExpr && callable.findAll(AssignExpr::class.java).none {
            it.target is NameExpr && (it.target as NameExpr).nameAsString == operand.nameAsString
        } && callable.findAll(UnaryExpr::class.java).none { it.expression is NameExpr && (it.expression as NameExpr).nameAsString == operand.nameAsString }
        val operandIsItem = runCatching { operand.calculateResolvedType().describe() }.getOrNull() == ITEM
        if (stableName) {
            actions += {
                val name = (test.expression as NameExpr).nameAsString
                uses.forEach { use ->
                    use.replace(if (operandIsItem) NameExpr(name) else EnclosedExpr(CastExpr(StaticJavaParser.parseClassOrInterfaceType(ITEM), NameExpr(name))))
                }
                test.replace(isSword(test.expression.clone()))
            }
            return true
        }
        var condition: com.github.javaparser.ast.Node = test
        while (condition.parentNode.orElse(null).let { it is BinaryExpr && it.operator == BinaryExpr.Operator.AND && it.left === condition }) {
            condition = condition.parentNode.orElseThrow()
        }
        val statement = condition.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.IfStmt
        require(statement != null && statement.condition === condition &&
            (statement.parentNode.orElse(null) is BlockStmt || (statement.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.IfStmt)?.elseStmt?.orElse(null) === statement)) {
            "Sword binding of a computed operand needs a leading if condition: $test"
        }
        val names = callable.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        var fresh = "modporterSword"
        var suffix = 0
        while (fresh in names) fresh = "modporterSword${++suffix}"
        val local = fresh
        actions += {
            val value = test.expression.clone()
            // A non-Item operand keeps its static type; the binding's uses only run where isSword held.
            val declaration = StaticJavaParser.parseStatement("${if (operandIsItem) ITEM else "java.lang.Object"} $local = null;") as ExpressionStmt
            (declaration.expression as VariableDeclarationExpr).variables.single().setInitializer(value)
            uses.forEach { it.replace(if (operandIsItem) NameExpr(local) else EnclosedExpr(CastExpr(StaticJavaParser.parseClassOrInterfaceType(ITEM), NameExpr(local)))) }
            test.replace(isSword(NameExpr(local)))
            when (val parent = statement.parentNode.orElseThrow()) {
                is BlockStmt -> parent.statements.addBefore(declaration, statement)
                else -> {
                    val block = BlockStmt()
                    statement.replace(block)
                    block.addStatement(declaration)
                    block.addStatement(statement)
                }
            }
        }
        return true
    }

    /**
     * 1.21.1 IItemExtension#getBurnTime(ItemStack, RecipeType) became getBurnTime(ItemStack, RecipeType, FuelValues);
     * an unchanged source override would silently stop overriding. The override keeps its body and ignores the new
     * FuelValues operand, which only the default implementation reads.
     */
    private fun burnTimes(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == "getBurnTime" && it.parameters.size == 2 }) {
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (resolved.declaringType().allAncestors.none { it.qualifiedName == ITEM }) continue
            if ((0 until 2).map { resolved.getParam(it).type.describe() }.let { it[0] != ITEM_STACK || !it[1].startsWith("net.minecraft.world.item.crafting.RecipeType") }) continue
            val names = method.findAll(SimpleName::class.java).map { it.identifier }.toSet()
            var fuel = "modporterFuelValues"
            var suffix = 0
            while (fuel in names) fuel = "modporterFuelValues${++suffix}"
            val name = fuel
            actions += { method.addParameter(Parameter(StaticJavaParser.parseType("net.minecraft.world.level.block.entity.FuelValues"), name)) }
        }
    }

    private fun rewriteInlineConditionsGroup(unit: CompilationUnit, apply: MethodCallExpr, scope: Expression?): Boolean {
        val group = scope as? MethodCallExpr ?: return false
        if (group.nameAsString != "group" || group.arguments.isEmpty()) return false
        val instName = (apply.getArgument(0) as? NameExpr)?.nameAsString ?: return false
        if ((group.scope.orElse(null) as? NameExpr)?.nameAsString != instName) return false
        val owner = group.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val ancestors = runCatching { owner.resolve().allAncestors }.getOrNull() ?: return false
        val canCallCodecStart = owner.methods.none { it.nameAsString == "codecStart" } &&
            ancestors.any { it.qualifiedName == LOOT_MODIFIER } &&
            ancestors.filter { it.qualifiedName != LOOT_MODIFIER }.none { ancestor -> ancestor.declaredMethods.any { it.name == "codecStart" } }
        if (!canCallCodecStart) return false
        val forGetter = group.getArgument(0) as? MethodCallExpr ?: return false
        if (forGetter.nameAsString != "forGetter" || forGetter.arguments.size != 1) return false
        val getterLambda = forGetter.getArgument(0) as? LambdaExpr ?: return false
        val paramName = getterLambda.parameters.singleOrNull()?.nameAsString ?: return false
        val getterField = getterLambda.expressionBody.orElse(null) as? FieldAccessExpr ?: return false
        if (getterField.nameAsString != "conditions" || (getterField.scope as? NameExpr)?.nameAsString != paramName) return false
        val fieldOf = forGetter.scope.orElse(null) as? MethodCallExpr ?: return false
        if (fieldOf.nameAsString != "fieldOf" || fieldOf.arguments.size != 1) return false
        if ((fieldOf.getArgument(0) as? StringLiteralExpr)?.asString() != "conditions") return false
        val codecRef = fieldOf.scope.orElse(null) ?: return false
        val isConditionsCodec = when (codecRef) {
            is FieldAccessExpr -> codecRef.nameAsString == "LOOT_CONDITIONS_CODEC" && (
                runCatching { codecRef.resolve().asField().declaringType().qualifiedName }.getOrNull() in setOf(GLOBAL_LOOT_MODIFIER, LOOT_MODIFIER) ||
                    codecRef.scope.toString() in setOf("IGlobalLootModifier", GLOBAL_LOOT_MODIFIER, "LootModifier", LOOT_MODIFIER)
                )
            is NameExpr -> codecRef.nameAsString == "LOOT_CONDITIONS_CODEC" &&
                runCatching { codecRef.resolve().asField().declaringType().qualifiedName }.getOrNull() in setOf(GLOBAL_LOOT_MODIFIER, LOOT_MODIFIER)
            else -> false
        }
        if (!isConditionsCodec) return false
        add(unit) {
            val instExpr = apply.getArgument(0).clone()
            val rest = group.arguments.drop(1).toList()
            rest.forEach { it.remove() }
            var chain: Expression = MethodCallExpr("codecStart").addArgument(instExpr)
            for (arg in rest) {
                chain = MethodCallExpr(chain, "and").addArgument(arg)
            }
            group.replace(chain)
        }
        return true
    }

    private fun codecStart(scope: Expression?): Boolean {
        var current = scope
        while (current is MethodCallExpr) {
            if (current.nameAsString == "codecStart") {
                if (current.scope.isPresent) return current.resolve().declaringType().qualifiedName == LOOT_MODIFIER
                // The codec lambda's parameter type is not inferable here; bind the unqualified inherited member instead.
                val owner = current.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
                val ancestors = owner.resolve().allAncestors
                return owner.methods.none { it.nameAsString == "codecStart" } && ancestors.any { it.qualifiedName == LOOT_MODIFIER } &&
                    ancestors.filter { it.qualifiedName != LOOT_MODIFIER }.none { ancestor -> ancestor.declaredMethods.any { it.name == "codecStart" } }
            }
            if (current.nameAsString != "and") return false
            current = current.scope.orElse(null)
        }
        return false
    }

    private companion object {
        val SINGLE_INGREDIENT_OWNERS = setOf(
            "net.minecraft.world.item.crafting.AbstractCookingRecipe", "net.minecraft.world.item.crafting.SingleItemRecipe"
        )
        const val RECIPE_BOOK_COMPONENT = "net.minecraft.client.gui.screens.recipebook.RecipeBookComponent"
        const val ITEM = "net.minecraft.world.item.Item"
        const val ITEM_NAME_BLOCK_ITEM = "net.minecraft.world.item.ItemNameBlockItem"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val ITEM_STACK_TEMPLATE = "net.minecraft.world.item.ItemStackTemplate"
        const val STACK_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemStackExtension"
        const val ITEM_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemExtension"
        const val LEVEL = "net.minecraft.world.level.Level"
        const val PLAYER = "net.minecraft.world.entity.player.Player"
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"
        const val BLOCK_POS = "net.minecraft.core.BlockPos"
        const val ITEM_PROPERTIES = "net.minecraft.world.item.Item.Properties"
        const val BLOCK_ITEM = "net.minecraft.world.item.BlockItem"
        const val BLOCK = "net.minecraft.world.level.block.Block"
        const val DEFERRED_HOLDER = "net.neoforged.neoforge.registries.DeferredHolder"
        const val DIGGER_ITEM = "net.minecraft.world.item.DiggerItem"
        const val AXE_ITEM = "net.minecraft.world.item.AxeItem"
        const val FOOD_PROPERTIES = "net.minecraft.world.food.FoodProperties"
        const val SMITHING_TEMPLATE = "net.minecraft.world.item.SmithingTemplateItem"
        /** 1.21.1 SmithingTemplateItem EMPTY_SLOT_* sprite paths (:56-71) to the 26.1.2 field of the same name (:55-70). */
        val SMITHING_ICONS = mapOf(
            "item/empty_armor_slot_helmet" to "container/slot/helmet", "item/empty_armor_slot_chestplate" to "container/slot/chestplate",
            "item/empty_armor_slot_leggings" to "container/slot/leggings", "item/empty_armor_slot_boots" to "container/slot/boots",
            "item/empty_slot_hoe" to "container/slot/hoe", "item/empty_slot_axe" to "container/slot/axe", "item/empty_slot_sword" to "container/slot/sword",
            "item/empty_slot_shovel" to "container/slot/shovel", "item/empty_slot_pickaxe" to "container/slot/pickaxe",
            "item/empty_slot_ingot" to "container/slot/ingot", "item/empty_slot_redstone_dust" to "container/slot/redstone_dust",
            "item/empty_slot_quartz" to "container/slot/quartz", "item/empty_slot_emerald" to "container/slot/emerald",
            "item/empty_slot_diamond" to "container/slot/diamond", "item/empty_slot_lapis_lazuli" to "container/slot/lapis_lazuli",
            "item/empty_slot_amethyst_shard" to "container/slot/amethyst_shard")
        const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"
        const val ITEM_ABILITIES = "net.neoforged.neoforge.common.ItemAbilities"
        const val SWORD_ITEM = "net.minecraft.world.item.SwordItem"
        const val TIER = "net.minecraft.world.item.Tier"
        val PURE_FACTORIES = setOf("net.minecraft.resources.ResourceLocation#fromNamespaceAndPath", "net.minecraft.resources.ResourceLocation#withDefaultNamespace",
            "net.minecraft.world.item.DiggerItem#createAttributes", "net.minecraft.world.item.SwordItem#createAttributes",
            "net.minecraft.world.item.component.ItemAttributeModifiers#withModifierAdded")
        const val ITEM_ATTRIBUTE_MODIFIERS = "net.minecraft.world.item.component.ItemAttributeModifiers"
        const val ENTITY = "net.minecraft.world.entity.Entity"
        const val RECIPE_HOLDER = "net.minecraft.world.item.crafting.RecipeHolder"
        const val RECIPE_MANAGER = "net.minecraft.world.item.crafting.RecipeManager"
        const val RESOURCE_LOCATION = "net.minecraft.resources.ResourceLocation"
        const val LOOT_MODIFIER = "net.neoforged.neoforge.common.loot.LootModifier"
        const val ADD_TABLE_LOOT_MODIFIER = "net.neoforged.neoforge.common.loot.AddTableLootModifier"
        const val GLOBAL_LOOT_MODIFIER = "net.neoforged.neoforge.common.loot.IGlobalLootModifier"
        const val LOOT_CONDITION = "net.minecraft.world.level.storage.loot.predicates.LootItemCondition"
    }
}
