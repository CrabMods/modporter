package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Item use and enchanting members whose 1.21.1 shape has no same-named 26.1.2 counterpart.
 *
 * Evidence (1.21.1 = NeoForge 21.1 sourcesAndCompiled output, 26.1.2 = minecraft-patched-26.1.2.126 sources; NeoForge
 * 26.1.2.126 sources name neither enum outside the patched game classes):
 *  - use animations. 1.21.1 UseAnim {NONE, EAT, DRINK, BLOCK, BOW, SPEAR, CROSSBOW, SPYGLASS, TOOT_HORN, BRUSH, CUSTOM}
 *    is read by PlayerRenderer#getArmPose (117-142: BLOCK, BOW, SPEAR->THROW_SPEAR, CROSSBOW, SPYGLASS, TOOT_HORN, BRUSH),
 *    ItemInHandRenderer#renderArmWithItem (463-519: arm transform for NONE, EAT/DRINK, BLOCK, BOW, SPEAR; brush transform
 *    with arm transform, BrushTransform 284-285; nothing for CROSSBOW, SPYGLASS, TOOT_HORN, CUSTOM) and
 *    LivingEntity#triggerItemUseEffects (3164-3180: drinking sound for DRINK, particles and eating sound for EAT).
 *    26.1.2 ItemUseAnimation {NONE, EAT, DRINK, BLOCK, BOW, TRIDENT, CROSSBOW, SPYGLASS, TOOT_HORN, BRUSH, BUNDLE, SPEAR}
 *    (ItemUseAnimation 15-26; EAT, DRINK and the new kinetic SPEAR have customArmTransform) is read by AvatarRenderer
 *    #getArmPose (108-139: TRIDENT->THROW_TRIDENT, same poses otherwise; HumanoidModel 1.21.1:279-308 = 26.1.2:359-389),
 *    ItemInHandRenderer (493-565: the arm transform first unless customArmTransform, then BOW and TRIDENT add the 1.21.1
 *    BOW and SPEAR transforms, BRUSH the brush transform, BLOCK adds a rotation unless the item is a ShieldItem) and
 *    Consumable (90, 109-110): use effects belong to the CONSUMABLE component (ItemStack#onUseTick, Consumable#onConsume),
 *    whatever getUseAnimation answers. Every class with a mapped override runs the 1.21.1 effects of its answer instead
 *    (Neo2612UseEffects: generated mixins, any CONSUMABLE kept silent), and a non-shield BLOCK is drawn without the
 *    26.1.2 rotation; so NONE, EAT, DRINK, BLOCK, BOW, BRUSH and SPEAR (as TRIDENT) are exact, and CROSSBOW, SPYGLASS,
 *    TOOT_HORN and NeoForge CUSTOM refuse.
 *  - release. 1.21.1 Item#releaseUsing is void and ItemStack#releaseUsing (680-682) only forwards; 26.1.2 Item#releaseUsing
 *    (337) returns boolean and ItemStack#releaseUsing (798-806) applies the USE_REMAINDER/USE_COOLDOWN side effects only
 *    for `true`; `false` leaves the stack exactly as the 1.21.1 call did (its stack copy has no effect).
 *  - enchanting. 1.21.1 Item#isEnchantable(ItemStack) (307) and Item#getEnchantmentValue() / IItemExtension
 *    #getEnchantmentValue(ItemStack) (Item 319, IItemExtension 431) feed EnchantmentMenu (101 via ItemStack#isEnchantable
 *    915) and EnchantmentHelper#getEnchantmentCost/#selectEnchantment (515, 560: nothing for a value <= 0); 26.1.2 reads one
 *    ENCHANTABLE component (ItemStack 1052, EnchantmentHelper 525, 568; Enchantable requires a positive value).
 *  - EnchantedBookItem#createForEnchantment (1.21.1 EnchantedBookItem 15-19) is 26.1.2 EnchantmentHelper#createBook
 *    (133-137): the same enchanted-book stack enchanted through ItemStack#enchant.
 */
internal class Neo2612ItemUseContracts(private val project: Path, units: List<CompilationUnit>, private val helperPackage: String,
    private val sourceTypes: Set<String>, private val dynamicFood: (String) -> Boolean, private val useEffects: Neo2612UseEffects,
    private val preservesBowPose: (String) -> Boolean) {
    private val helpers = sortedSetOf<String>()
    private val notes = mutableListOf<ReportNote>()
    /** Enchantability entries by class: generated Java constructor arguments. */
    private val enchantability = sortedMapOf<String, String>()

    /** Whether a project IClientItemExtensions#getArmPose is registered outside an item's own initializeClient. */
    private val looseArmPose: Boolean = units.any { unit ->
        unit.findAll(MethodDeclaration::class.java).any { method -> method.nameAsString == "getArmPose" && method.parameters.size == 3 &&
            method.findAncestor(MethodDeclaration::class.java).map { it.nameAsString != "initializeClient" }.orElse(true) }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        useAnimations(unit, actions)
        releases(unit, actions)
        enchantedBooks(unit, actions)
        enchanting(unit, actions)
        return actions
    }

    fun notes(): List<ReportNote> = notes.toList()

    fun generated(): Map<Path, String> = helpers.associate { name ->
        val entries = enchantability.values.joinToString(",\n        ")
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) { "Missing item use template: $name" }
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helperPackage).replace("@MODID@", Neo2612Datagen().modId(project))
            .replace("@ENTRIES@", entries)
        project.resolve("src/main/java/${helperPackage.replace('.', '/')}/$name.java") to template
    }

    private fun itemMethod(method: MethodDeclaration, name: String, parameters: List<String>): Boolean {
        if (method.nameAsString != name || method.parameters.size != parameters.size || method.isStatic) return false
        val resolved = runCatching { method.resolve() }.getOrNull() ?: return false
        return (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() } == parameters &&
            runCatching { resolved.declaringType().allAncestors.any { it.qualifiedName == ITEM } }.getOrDefault(false)
    }

    private fun owner(method: MethodDeclaration): ClassOrInterfaceDeclaration? = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration

    private fun dropOverride(method: MethodDeclaration) { method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") } }

    private fun useAnimConstant(node: Expression): String? {
        if (node is NameExpr && node.parentNode.orElse(null) is FieldAccessExpr) return null
        val field = runCatching { if (node is NameExpr) node.resolve() else (node as FieldAccessExpr).resolve() }.getOrNull() ?: return null
        if (!field.isEnumConstant && !field.isField) return null
        return runCatching { field.type.describe() }.getOrNull()?.takeIf { it == USE_ANIM }?.let { field.name }
    }

    /** Every 1.21.1 UseAnim constant of a getUseAnimation override becomes the 26.1.2 constant with the same consumers. */
    private fun useAnimations(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val handled = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (!itemMethod(method, "getUseAnimation", listOf(ITEM_STACK))) continue
            val returnType = method.type as? ClassOrInterfaceType ?: continue
            if (runCatching { returnType.resolve().asReferenceType().qualifiedName }.getOrNull() != USE_ANIM) continue
            val type = owner(method)
            val owner = type?.let { runCatching { it.resolve().qualifiedName }.getOrNull() }
            // Neo2612DynamicFoods carries these, with their import.
            if (owner != null && dynamicFood(owner)) { handled += method; continue }
            require(type != null && owner != null && owner in sourceTypes && (type.parentNode.orElse(null) is CompilationUnit || type.isStatic)) {
                "1.21.1 getUseAnimation of an anonymous or inner item class has no named class to carry its 1.21.1 use effects: ${method.declarationAsString}"
            }
            val constants = (method.findAll(FieldAccessExpr::class.java) + method.findAll(NameExpr::class.java)).filter { useAnimConstant(it) != null }
            val names = constants.map { useAnimConstant(it)!! }
            val others = method.findAll(ClassOrInterfaceType::class.java).filter { it !== returnType && it.nameAsString == "UseAnim" &&
                it.parentNode.orElse(null) !is FieldAccessExpr }
            require(others.isEmpty()) { "1.21.1 UseAnim value of $owner is not a constant: ${others.first().parentNode.orElse(others.first())}" }
            val returns = method.findAll(ReturnStmt::class.java).filter { ownReturn(it, method) }
            require(returns.isNotEmpty() && returns.all { statement -> statement.expression.map { valueOnlyConstants(it) }.orElse(false) }) {
                "1.21.1 getUseAnimation of $owner returns a UseAnim that is not a constant choice, e.g. super.getUseAnimation, which 26.1.2 answers from components: ${method.declarationAsString}"
            }
            val shield = runCatching { type.resolve().allAncestors.any { it.qualifiedName == SHIELD_ITEM } }.getOrDefault(false)
            val armPose = looseArmPose || clientArmPose(type)
            for (name in names) {
                when (name) {
                    // Use effects of every answer are the 1.21.1 ones (Neo2612UseEffects owns this class).
                    "NONE", "BOW", "BRUSH", "SPEAR", "EAT", "DRINK" -> Unit
                    // 1.21.1 drew BLOCK with the arm transform only (ItemInHandRenderer 472-474); 26.1.2 adds a rotation for
                    // non-shields (507-513), which the generated LegacyBlockUseTransformMixin leaves out for this class.
                    "BLOCK" -> if (!shield) useEffects.block(owner)
                    "CROSSBOW", "SPYGLASS", "TOOT_HORN" -> throw IllegalArgumentException("1.21.1 UseAnim.$name of $owner applied no first-person " +
                        "arm transform (ItemInHandRenderer 463-519); 26.1.2 applies it to every animation without customArmTransform (493-496)")
                    else -> throw IllegalArgumentException("1.21.1 UseAnim.$name of $owner has no 26.1.2 ItemUseAnimation")
                }
                require(name !in POSES || !armPose || name == "BOW" && preservesBowPose(owner)) {
                    "1.21.1 PlayerRenderer chose the use pose of UseAnim.$name before IClientItemExtensions#getArmPose (117-148); 26.1.2 " +
                        "AvatarRenderer asks the extension first (96-100), and $owner or the project declares an arm pose hook"
                }
            }
            handled += method
            actions += {
                returnType.replace(StaticJavaParser.parseClassOrInterfaceType(ITEM_USE_ANIMATION))
                for (constant in constants) {
                    val name = useAnimConstant(constant)!!.let { if (it == "SPEAR") "TRIDENT" else it }
                    constant.replace(StaticJavaParser.parseExpression("$ITEM_USE_ANIMATION.$name"))
                }
            }
        }
        // Any other UseAnim reference would read 1.21.1 values that 26.1.2 code no longer produces.
        val loose = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "UseAnim" && it.findAncestor(MethodDeclaration::class.java)
            .map { it !in handled }.orElse(true) && runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == USE_ANIM } +
            unit.findAll(NameExpr::class.java).filter { it.nameAsString == "UseAnim" && it.findAncestor(MethodDeclaration::class.java).map { it !in handled }.orElse(true) }
        require(loose.isEmpty()) { "1.21.1 UseAnim outside a getUseAnimation override has no 26.1.2 value contract: ${loose.first().parentNode.orElse(loose.first())}" }
        if (handled.isNotEmpty()) actions += { unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == USE_ANIM } }
    }

    /** A return value built only from UseAnim constants (through conditionals). */
    private fun valueOnlyConstants(expression: Expression): Boolean = when (expression) {
        is EnclosedExpr -> valueOnlyConstants(expression.inner)
        is ConditionalExpr -> valueOnlyConstants(expression.thenExpr) && valueOnlyConstants(expression.elseExpr)
        is FieldAccessExpr, is NameExpr -> useAnimConstant(expression) != null
        else -> false
    }

    /** An IClientItemExtensions#getArmPose created in the initializeClient of [type] or of a source superclass. */
    private fun clientArmPose(type: ClassOrInterfaceDeclaration): Boolean {
        var current: ClassOrInterfaceDeclaration? = type
        val seen = mutableSetOf<String>()
        while (current != null) {
            val declaration: ClassOrInterfaceDeclaration = current
            val name = runCatching { declaration.resolve().qualifiedName }.getOrNull() ?: return true
            if (!seen.add(name)) return true
            if (declaration.methods.any { method -> method.nameAsString == "initializeClient" &&
                    method.findAll(MethodDeclaration::class.java).any { it.nameAsString == "getArmPose" && it.parameters.size == 3 } }) return true
            val parent = declaration.extendedTypes.singleOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
            current = parent?.takeIf { it in sourceTypes }?.let { declarations[it] }
        }
        return false
    }

    private val declarations: Map<String, ClassOrInterfaceDeclaration> = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { declaration -> declaration.fullyQualifiedName.orElse(null)?.let { it to declaration } }.toMap()

    /** 1.21.1 `void releaseUsing(...)` becomes the 26.1.2 boolean hook answering `false`: no after-use component side effects. */
    private fun releases(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (!itemMethod(method, "releaseUsing", listOf(ITEM_STACK, LEVEL, LIVING_ENTITY, "int"))) continue
            if (!method.type.isVoidType) continue
            val body = method.body.orElse(null)
            val returns = body?.findAll(ReturnStmt::class.java)?.filter { ownReturn(it, method) }.orEmpty()
            actions += {
                method.setType(PrimitiveType.booleanType())
                returns.forEach { it.setExpression(BooleanLiteralExpr(false)) }
                if (body != null && completesNormally(body)) body.addStatement(ReturnStmt(BooleanLiteralExpr(false)))
            }
        }
    }

    /** A return statement of [method] itself, not of a nested lambda or class body. */
    private fun ownReturn(statement: ReturnStmt, method: MethodDeclaration): Boolean {
        var current = statement.parentNode.orElse(null)
        while (current != null && current !== method) {
            if (current is LambdaExpr || current is MethodDeclaration || current is ObjectCreationExpr ||
                current is ClassOrInterfaceDeclaration) return false
            current = current.parentNode.orElse(null)
        }
        return current === method
    }

    /** Conservative JLS 14.22 completion: a statement list completes normally unless its last statement provably does not. */
    private fun completesNormally(statement: Statement): Boolean = when (statement) {
        is ReturnStmt, is ThrowStmt -> false
        is BlockStmt -> statement.statements.lastOrNull()?.let { completesNormally(it) } ?: true
        is IfStmt -> statement.elseStmt.map { completesNormally(statement.thenStmt) || completesNormally(it) }.orElse(true)
        is TryStmt -> statement.finallyBlock.map { completesNormally(it) }.orElse(true).let { finallyCompletes ->
            finallyCompletes && (completesNormally(statement.tryBlock) || statement.catchClauses.any { completesNormally(it.body) })
        }
        is SynchronizedStmt -> completesNormally(statement.body)
        is LabeledStmt -> true
        is WhileStmt -> !(statement.condition is BooleanLiteralExpr && (statement.condition as BooleanLiteralExpr).value) ||
            statement.findAll(BreakStmt::class.java).isNotEmpty()
        is ForStmt -> statement.compare.isPresent || statement.findAll(BreakStmt::class.java).isNotEmpty()
        else -> true
    }

    /** `EnchantedBookItem.createForEnchantment(instance)` is 26.1.2 `EnchantmentHelper.createBook(instance)`; other uses refuse. */
    private fun enchantedBooks(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val calls = unit.findAll(MethodCallExpr::class.java).filter { call -> call.nameAsString == "createForEnchantment" && call.arguments.size == 1 &&
            runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == ENCHANTED_BOOK }
        val types = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "EnchantedBookItem" &&
            runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == ENCHANTED_BOOK }
        val names = unit.findAll(NameExpr::class.java).filter { it.nameAsString == "EnchantedBookItem" }
        val owned = calls.mapNotNull { it.scope.orElse(null) }.toSet()
        val loose = (types.filter { type -> calls.none { call -> type.isDescendantOf(call) } } + names.filter { it !in owned })
        require(loose.isEmpty()) { "1.21.1 EnchantedBookItem has no 26.1.2 class: ${loose.first().parentNode.orElse(loose.first())}" }
        for (call in calls) actions += {
            call.setScope(StaticJavaParser.parseExpression(ENCHANTMENT_HELPER))
            call.setName("createBook")
        }
        if (calls.isNotEmpty()) actions += { unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == ENCHANTED_BOOK } }
    }

    private data class Declared(val method: MethodDeclaration, val value: Int?)

    /**
     * 1.21.1 enchantability answers of a source item class become its 26.1.2 ENCHANTABLE component, set by the generated
     * LegacyEnchantability for every registered item of the class and its subclasses: ENCHANTABLE(value) when the item
     * was enchantable with a positive value, none otherwise. Each answer must be constant per item (a literal, a static
     * final constant, a final primitive field of the item or a vanilla Tiers value); the value is read once, from the item.
     */
    private fun enchanting(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val body = creation.anonymousClassBody.orElse(null) ?: continue
            val answer = body.filterIsInstance<MethodDeclaration>().firstOrNull { method ->
                itemMethod(method, "isEnchantable", listOf(ITEM_STACK)) || itemMethod(method, "getEnchantmentValue", listOf(ITEM_STACK)) ||
                    itemMethod(method, "getEnchantmentValue", emptyList())
            }
            require(answer == null) { "1.21.1 enchantability answer of an anonymous item class has no 26.1.2 component owner: ${answer!!.declarationAsString}" }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
            if (runCatching { resolved.allAncestors.none { it.qualifiedName == ITEM } }.getOrDefault(true)) continue
            val owner = resolved.qualifiedName
            val enchantable = type.methods.filter { itemMethod(it, "isEnchantable", listOf(ITEM_STACK)) }.singleOrNull()
            val stackValue = type.methods.filter { itemMethod(it, "getEnchantmentValue", listOf(ITEM_STACK)) }.singleOrNull()
            val value = type.methods.filter { itemMethod(it, "getEnchantmentValue", emptyList()) }.singleOrNull()
            val base = vanillaBase(resolved, owner)
            if (enchantable == null && stackValue == null && value == null && base.inert) continue
            require(type.parentNode.orElse(null) is CompilationUnit || type.isStatic) {
                "1.21.1 enchantability of the inner item class $owner has no 26.1.2 component owner"
            }
            val e = enchantable?.let { Declared(it, booleanAnswer(it, owner)) }
            val vs = stackValue?.let { Declared(it, intAnswer(it, owner)) }
            val v = value?.let { Declared(it, intAnswer(it, owner)) }
            val known = if (vs != null) vs.value else if (v != null) v.value else base.value
            if (e == null) require(chain(type).none { source -> source.methods.any { itemMethod(it, "getMaxStackSize", listOf(ITEM_STACK)) } }) {
                "1.21.1 default isEnchantable of $owner read a per-stack getMaxStackSize override (Item 307); the 26.1.2 ENCHANTABLE component is fixed per item"
            }
            val knownEnchantable = e?.value ?: base.enchantable
            if (knownEnchantable == 0 && (known == null || known > 0)) notes += ReportNote("Platform semantics",
                "$owner: 1.21.1 not enchantable at the table (isEnchantable false) with enchantment value ${known ?: "read from the item"}; it gets no " +
                    "ENCHANTABLE, exact for the enchanting table (EnchantmentMenu, ItemStack#isEnchantable). 1.21.1 EnchantmentHelper#enchantItem " +
                    "(enchant_with_levels loot, EnchantmentHelper 560) still used a positive value; 26.1.2 reads ENCHANTABLE there too (568), as for " +
                    "every vanilla item without it")
            if (knownEnchantable == 1 && known != null && known <= 0) notes += ReportNote("Platform semantics",
                "$owner: 1.21.1 enchantable with no enchantment value; like 26.1.2 vanilla flint and steel or shield it has no ENCHANTABLE, " +
                    "so ItemStack#isEnchantable answers false where 1.21.1 answered true (the table offered nothing in both)")
            for (declared in listOfNotNull(e, vs, v)) actions += { dropOverride(declared.method) }
            fun call(declared: Declared?, cast: String, invocation: String) = declared?.let { "item -> (($owner) item).$invocation" } ?: cast
            val enchantableArg = when {
                e != null -> call(e, "null", "isEnchantable(net.minecraft.world.item.ItemStack.EMPTY)")
                base.enchantable != null -> "item -> ${base.enchantable == 1}"
                else -> "null"
            }
            val stackArg = call(vs, "null", "getEnchantmentValue(net.minecraft.world.item.ItemStack.EMPTY)")
            val valueArg = when {
                v != null -> call(v, "null", "getEnchantmentValue()")
                base.value != null && base.component.not() -> "item -> ${base.value}"
                else -> "null"
            }
            enchantability[owner] = "new Entry($owner.class, $enchantableArg, $stackArg, $valueArg, ${base.component})"
            helpers += "LegacyEnchantability"
        }
    }

    /** [type] and its source superclasses. */
    private fun chain(type: ClassOrInterfaceDeclaration): List<ClassOrInterfaceDeclaration> = generateSequence(type) { current ->
        current.extendedTypes.singleOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }?.let { declarations[it] }
    }.take(64).toList()

    /** The 1.21.1 answers a source class inherits from its nearest non-source superclasses. */
    private data class Base(val enchantable: Int?, val value: Int?, val component: Boolean) {
        val inert get() = enchantable == null && value == null
    }

    private fun vanillaBase(resolved: ResolvedReferenceTypeDeclaration, owner: String): Base {
        var parent = runCatching { resolved.asClass().superClass.orElse(null)?.typeDeclaration?.orElse(null) }.getOrNull()
        while (parent != null && parent.qualifiedName in sourceTypes) {
            parent = runCatching { parent!!.asClass().superClass.orElse(null)?.typeDeclaration?.orElse(null) }.getOrNull()
        }
        // Only the topmost source class inherits non-source answers; deeper classes inherit them through it.
        val direct = runCatching { resolved.asClass().superClass.orElse(null)?.typeDeclaration?.orElse(null)?.qualifiedName }.getOrNull()
        if (direct != null && direct in sourceTypes) return Base(null, null, false)
        var enchantable: Int? = null
        var value: Int? = null
        var component = false
        while (parent != null && parent.qualifiedName != ITEM) {
            val name = parent.qualifiedName
            when (name) {
                "net.minecraft.world.item.ProjectileWeaponItem", "net.minecraft.world.item.FishingRodItem", "net.minecraft.world.item.TridentItem" ->
                    if (value == null && !component) value = 1
                "net.minecraft.world.item.MaceItem" -> if (value == null && !component) value = 15
                TIERED_ITEM, ARMOR_ITEM -> if (value == null) component = true
                "net.minecraft.world.item.BookItem", "net.minecraft.world.item.AnimalArmorItem", ENCHANTED_BOOK ->
                    throw IllegalArgumentException("$owner inherits the 1.21.1 enchantability of $name, which has no 26.1.2 class or answers per stack")
                else -> require(runCatching { parent!!.declaredMethods.none { it.name in setOf("isEnchantable", "getEnchantmentValue") } }.getOrDefault(false)) {
                    "$owner inherits a 1.21.1 enchantability answer from $name without a 26.1.2 proof"
                }
            }
            parent = runCatching { parent!!.asClass().superClass.orElse(null)?.typeDeclaration?.orElse(null) }.getOrNull()
        }
        return Base(enchantable, value, component)
    }

    private fun answer(method: MethodDeclaration, owner: String): Expression {
        val statement = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
        return statement?.expression?.orElse(null)
            ?: throw IllegalArgumentException("1.21.1 ${method.nameAsString} of $owner is not a single answer; the 26.1.2 ENCHANTABLE component is fixed per item")
    }

    /** 1 for `true`, 0 for `false`. */
    private fun booleanAnswer(method: MethodDeclaration, owner: String): Int {
        val value = answer(method, owner) as? BooleanLiteralExpr
            ?: throw IllegalArgumentException("1.21.1 isEnchantable of $owner is not a constant answer; the 26.1.2 ENCHANTABLE component is fixed per item")
        return if (value.value) 1 else 0
    }

    private fun isFinalInstanceOrStaticField(expression: Expression, expectedTypes: Set<String>, requiredDescribe: String? = null): Boolean {
        val validShape = expression is NameExpr || (expression is FieldAccessExpr &&
            (expression.scope is ThisExpr || runCatching { expression.resolve().asField().isStatic }.getOrDefault(false)))
        if (!validShape) return false
        val resolved = runCatching {
            when (expression) {
                is NameExpr -> expression.resolve()
                is FieldAccessExpr -> expression.resolve()
                else -> null
            }
        }.getOrNull() ?: return false
        if (!resolved.isField) return false
        return runCatching {
            val declaration = resolved.asField()
            val ast = declaration.toAst().orElse(null)?.let { it as? FieldDeclaration ?: it.findAncestor(FieldDeclaration::class.java).orElse(null) }
            val isFinal = ast?.isFinal ?: Neo2612SerializerContracts.isFinal(declaration)
            val erasure = declaration.type.erasure().describe()
            isFinal && erasure in expectedTypes && (requiredDescribe == null || declaration.type.describe() == requiredDescribe) &&
                (expression !is FieldAccessExpr || expression.scope is ThisExpr || declaration.isStatic)
        }.getOrDefault(false)
    }

    /** The literal value when known; null for a final field or vanilla tier constant read from the item at component time. */
    private fun intAnswer(method: MethodDeclaration, owner: String): Int? {
        val expression = answer(method, owner).let { if (it is EnclosedExpr) it.inner else it }
        if (expression is IntegerLiteralExpr) return expression.asNumber().toInt()
        if (expression is UnaryExpr && expression.operator == UnaryExpr.Operator.MINUS && expression.expression is IntegerLiteralExpr) {
            return -(expression.expression as IntegerLiteralExpr).asNumber().toInt()
        }
        val field = runCatching { when (expression) { is NameExpr -> expression.resolve(); is FieldAccessExpr -> expression.resolve(); else -> null } }.getOrNull()
        val stableField = field != null && field.isField && runCatching {
            val declaration = field.asField()
            val ast = declaration.toAst().orElse(null)?.let { it as? FieldDeclaration ?: it.findAncestor(FieldDeclaration::class.java).orElse(null) }
            declaration.type.describe() == "int" && (ast?.isFinal ?: Neo2612SerializerContracts.isFinal(declaration)) &&
                (expression !is FieldAccessExpr || expression.scope is ThisExpr || declaration.isStatic)
        }.getOrDefault(false)
        val tierValue = expression is MethodCallExpr && expression.nameAsString == "getEnchantmentValue" && expression.arguments.isEmpty() &&
            expression.scope.map { scope -> runCatching { (scope as FieldAccessExpr).resolve().let { it.isEnumConstant && it.type.describe() == TIERS } }.getOrDefault(false) }.orElse(false)
        val materialOrTierField = expression is MethodCallExpr && expression.arguments.isEmpty() && (
            (expression.nameAsString == "getEnchantmentValue" && expression.scope.map {
                isFinalInstanceOrStaticField(it, setOf("net.minecraft.world.item.Tier", TIERS))
            }.orElse(false)) ||
                (expression.nameAsString == "enchantmentValue" && expression.scope.map { scope ->
                    isFinalInstanceOrStaticField(scope, setOf("net.minecraft.world.item.ArmorMaterial")) ||
                        (scope is MethodCallExpr && scope.nameAsString == "value" && scope.arguments.isEmpty() && scope.scope.map {
                            isFinalInstanceOrStaticField(it, setOf("net.minecraft.core.Holder"), "net.minecraft.core.Holder<net.minecraft.world.item.ArmorMaterial>")
                        }.orElse(false))
                }.orElse(false))
            )
        require(stableField || tierValue || materialOrTierField) {
            "1.21.1 ${method.nameAsString} of $owner does not answer a constant; the 26.1.2 ENCHANTABLE component is fixed per item: $expression"
        }
        return null
    }

    companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val ITEM_PROPERTIES = "net.minecraft.world.item.Item.Properties"
        const val LEVEL = "net.minecraft.world.level.Level"
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val USE_ANIM = "net.minecraft.world.item.UseAnim"
        const val ITEM_USE_ANIMATION = "net.minecraft.world.item.ItemUseAnimation"
        const val SHIELD_ITEM = "net.minecraft.world.item.ShieldItem"
        const val ENCHANTED_BOOK = "net.minecraft.world.item.EnchantedBookItem"
        const val ENCHANTMENT_HELPER = "net.minecraft.world.item.enchantment.EnchantmentHelper"
        const val TIERED_ITEM = "net.minecraft.world.item.TieredItem"
        const val ARMOR_ITEM = "net.minecraft.world.item.ArmorItem"
        const val TIERS = "net.minecraft.world.item.Tiers"
        /** Animations with a 1.21.1 PlayerRenderer use pose. */
        val POSES = setOf("BLOCK", "BOW", "SPEAR", "CROSSBOW", "SPYGLASS", "TOOT_HORN", "BRUSH")
    }
}
