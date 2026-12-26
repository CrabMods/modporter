package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Source item interfaces removed or changed between NeoForge 21.1 and 26.1.2.
 *
 * This family binds every migration to the resolved 1.21.1 declaration before another rule changes the
 * class hierarchy. It transports only source shapes whose 26.1.2 behaviour is complete:
 *  - a direct Equipable implementation with one constant slot becomes the existing one-argument
 *    IItemExtension callback and an EQUIPPABLE component whose dispenser, right-click swap and armour-hit
 *    damage flags are disabled, as they were for an arbitrary 1.21.1 Equipable item;
 *  - IItemExtension#canPerformAction keeps its source body with ItemInstance and the exact 1.21.1 tool
 *    action sets, including the five removed *_dig abilities;
 *  - source elytra callbacks with the exact static chest-item predicate remain virtual callbacks on a
 *    marker interface. Generated Player/LivingEntity mixins reproduce the 1.21.1 start and tick paths,
 *    so 26.1.2's GLIDER durability gate and random twenty-tick damage do not change source behaviour.
 *
 * Project flight mixins run at the normal (or a proven higher) priority. The generated priority-900
 * mixins observe cancellation first, preserving a source Curios/alternate-slot path and ensuring exactly
 * one callback when both that path and a legacy chest item are present.
 */
internal class Neo2612ItemInterfaces(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()
) {
    companion object {
        const val EQUIPABLE = "net.minecraft.world.item.Equipable"
        const val EQUIPPABLE_COMPONENT = "net.minecraft.world.item.equipment.Equippable"
        const val ITEM = "net.minecraft.world.item.Item"
        const val ARMOR_ITEM = "net.minecraft.world.item.ArmorItem"
        const val ELYTRA_ITEM = "net.minecraft.world.item.ElytraItem"
        const val ITEM_PROPERTIES = "net.minecraft.world.item.Item.Properties"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val ITEM_INSTANCE = "net.minecraft.world.item.ItemInstance"
        private const val ITEM_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemExtension"
        private const val ENCHANTMENT_HOLDER = "net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment>"
        const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        const val PLAYER = "net.minecraft.world.entity.player.Player"
        const val LOCAL_PLAYER = "net.minecraft.client.player.LocalPlayer"
        const val EQUIPMENT_SLOT = "net.minecraft.world.entity.EquipmentSlot"
        private const val SOUND_EVENTS = "net.minecraft.sounds.SoundEvents"
        private const val SOUND_EVENT_HOLDER = "net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent>"
        const val ITEM_ABILITY = "net.neoforged.neoforge.common.ItemAbility"
        const val ITEM_ABILITIES = "net.neoforged.neoforge.common.ItemAbilities"
        const val ITEM_STACK_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemStackExtension"
        const val LIVING_SOURCE = "net/minecraft/world/entity/LivingEntity.java"
        const val LIVING_SHA256 = "5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357"
        const val PLAYER_SOURCE = "net/minecraft/world/entity/player/Player.java"
        const val PLAYER_SHA256 = "b8a46f24e18ecd1e83ec553881732ed8a44f5768f38d749e46733676b3d128ef"
        const val OLD_LOCAL_FLIGHT_TARGET =
            "Lnet/minecraft/world/item/ItemStack;canElytraFly(Lnet/minecraft/world/entity/LivingEntity;)Z"
        const val NEW_LOCAL_FLIGHT_TARGET =
            "Lnet/minecraft/client/player/LocalPlayer;tryToStartFallFlying()Z"
        private const val GENERATED_PRIORITY = 900
        private val LEGACY_ACTION_SETS = setOf(
            "DEFAULT_AXE_ACTIONS", "DEFAULT_HOE_ACTIONS", "DEFAULT_SHOVEL_ACTIONS",
            "DEFAULT_PICKAXE_ACTIONS", "DEFAULT_SWORD_ACTIONS", "DEFAULT_SHIELD_ACTIONS"
        )
        private val LEGACY_ABILITIES = setOf(
            "SHIELD_BLOCK", "HOE_DIG", "SHOVEL_DIG", "PICKAXE_DIG", "SWORD_DIG"
        )
    }

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val helpers = sortedSetOf<String>()
    private val helperPackage by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.items" }
    private var equipableUsed = false
    private var slotLookups = 0
    private var abilityUsed = false
    private var flight = false
    private var flightDefaults = false

    init {
        equipables()
        abilities()
        elytraItems()
        if (flight) flightCallSites()
        validateGeneratedTypeCollisions()
        if (flight) registerFlightMixins()
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()

    /** Generated item helpers. Generated mixin sources are registered in [Neo2612GeneratedMixins]. */
    fun generated(): Map<Path, String> = helpers.associate { name ->
        val text = template(name).replace("@PACKAGE@", helperPackage)
        project.resolve("src/main/java/${helperPackage.replace('.', '/')}/$name.java") to text
    }

    fun notes(): List<ReportNote> = buildList {
        if (equipableUsed) add(ReportNote(
            "Legacy Equipable items",
            "Direct source Equipable items receive an EQUIPPABLE component with dispenser use, right-click swapping and armour-hit damage disabled. " +
                "Their constant source getEquipmentSlot body remains and is adapted to the 26.1.2 ItemStack callback."
        ))
        if (slotLookups > 0) add(ReportNote("Legacy equipment slot lookup",
            "$slotLookups source Equipable lookups read the target EQUIPPABLE slot with the original nullable fallback. " +
                "An explicit NeoForge stack slot supplied before that fallback retains priority."))
        if (abilityUsed) add(ReportNote(
            "Legacy item abilities",
            "Source canPerformAction bodies remain, with their stack parameter transported from ItemStack to ItemInstance. The 1.21.1 identity-backed " +
                "axe, hoe, shovel, pickaxe and sword sets remain, including AXE_DIG, HOE_DIG, SHOVEL_DIG, PICKAXE_DIG and SWORD_DIG; shears keep the native target set."
        ))
        if (flightDefaults) add(ReportNote(
            "Item extension flight",
            "Keep default item extension predicates virtual. When only the eligibility callback is overridden, " +
                "the inherited NeoForge 21.1 flight tick returns false. Native items use the target chest glider query."
        ))
        if (flight) add(ReportNote(
            "Legacy chest-slot flight",
            "The exact chest-item canElytraFly and elytraFlightTick source callbacks remain virtual callbacks. Generated priority-900 start/tick fallbacks check " +
                "cancellation first, so higher-priority source or Curios alternate-slot injectors take precedence without dispatching the chest callback twice; target random glider damage is not imported."
        ))
    }

    private fun template(name: String): String = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")
    ) { "Missing $name.java.template" }.bufferedReader().use { it.readText() }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    private fun addLate(unit: CompilationUnit, action: () -> Unit) {
        late.getOrPut(unit) { mutableListOf() } += action
    }

    private fun qualified(type: ClassOrInterfaceType): String? = runCatching {
        val resolved = type.resolve()
        if (resolved.isReferenceType) resolved.asReferenceType().qualifiedName else null
    }.getOrNull()

    private fun methodSignature(method: MethodDeclaration): Pair<String, List<String>>? = runCatching {
        val resolved = method.resolve()
        resolved.returnType.describe() to (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
    }.getOrNull()

    private fun ancestry(type: ClassOrInterfaceDeclaration): Set<String> = runCatching {
        type.resolve().allAncestors.map { it.qualifiedName }.toSet()
    }.getOrElse { throw IllegalArgumentException("Cannot resolve item source class ${type.fullyQualifiedName.orElse(type.nameAsString)}", it) }

    private fun unit(node: Node): CompilationUnit = node.findCompilationUnit().orElseThrow()

    /** Direct, arbitrary 1.21.1 Equipable implementations did not opt into swap, dispenser or armour-hit damage hooks. */
    private fun equipables() {
        val handled: MutableSet<ClassOrInterfaceType> = java.util.Collections.newSetFromMap(IdentityHashMap())
        val callbackOwners: MutableSet<ClassOrInterfaceDeclaration> = java.util.Collections.newSetFromMap(IdentityHashMap())
        val callbackSignatures = linkedSetOf<String>()
        for (declaration in units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }) {
            val contracts = declaration.implementedTypes.filter { qualified(it) == EQUIPABLE }
            if (contracts.isEmpty()) continue
            require(!declaration.isInterface && contracts.size == 1) {
                "Equipable source type needs one direct class contract: ${declaration.fullyQualifiedName.orElse(declaration.nameAsString)}"
            }
            require(ITEM in ancestry(declaration)) { "Equipable source type is not an Item: ${declaration.nameAsString}" }
            val callbacks = declaration.methods.filter { it.nameAsString == "getEquipmentSlot" &&
                methodSignature(it) == ("net.minecraft.world.entity.EquipmentSlot" to emptyList<String>()) }
            require(callbacks.size == 1) { "Equipable source type needs one constant getEquipmentSlot callback: ${declaration.nameAsString}" }
            require(declaration.methods.none { it.nameAsString == "swapWithEquipmentSlot" }) {
                "Equipable source type has custom swap behaviour that needs an explicit component transport: ${declaration.nameAsString}"
            }
            val soundCallbacks = declaration.methods.filter { it.nameAsString == "getEquipSound" }
            require(soundCallbacks.size <= 1) {
                "Equipable source type has ambiguous getEquipSound callbacks: ${declaration.nameAsString}"
            }
            val soundCallback = soundCallbacks.singleOrNull()
            val equipSound = soundCallback?.let { method ->
                require(methodSignature(method) == (SOUND_EVENT_HOLDER to emptyList<String>())) {
                    "Equipable source type has custom getEquipSound signature that needs an explicit component transport: ${declaration.nameAsString}"
                }
                constantEquipSound(method)
            }
            val callback = callbacks.single()
            callbackSignatures += runCatching { callback.resolve().qualifiedSignature }.getOrElse {
                throw IllegalArgumentException("Cannot bind Equipable#getEquipmentSlot source callback: $callback", it)
            }
            val slot = constantSlot(callback)
            val existingStackSlotMethods = declaration.methods.filter { method ->
                method !== callback && method.nameAsString == "getEquipmentSlot" && method.parameters.size == 1 &&
                    runCatching { method.getParameter(0).type.resolve().describe() == ITEM_STACK }.getOrDefault(false)
            }
            require(existingStackSlotMethods.size <= 1) {
                "Equipable source type has ambiguous getEquipmentSlot(ItemStack) callbacks: ${declaration.nameAsString}"
            }
            val existingStackSlot = existingStackSlotMethods.singleOrNull()
            if (existingStackSlot != null) {
                require(constantSlot(existingStackSlot) == slot) {
                    "Equipable source type declares a conflicting or dynamic 26.1.2 getEquipmentSlot(ItemStack) callback: ${declaration.nameAsString}"
                }
            }
            val properties = declaration.constructors.map { constructorPropertyUse(it) }
            require(properties.isNotEmpty()) { "Equipable source type has no source constructor to carry its component: ${declaration.nameAsString}" }
            val callbackName = free(callback, "modporterStack")
            val sourceUnit = unit(declaration)
            helpers += "LegacyItemInterfaces"
            handled += contracts.single()
            callbackOwners += declaration
            add(sourceUnit) {
                contracts.single().remove()
                if (existingStackSlot != null) {
                    callback.remove()
                } else {
                    callback.parameters.add(Parameter(StaticJavaParser.parseType(ITEM_STACK), callbackName))
                }
                if (soundCallback != null) {
                    soundCallback.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                }
                for (reference in properties) reference.replace(StaticJavaParser.parseExpression<Expression>(
                    if (equipSound != null) {
                        "$helperPackage.LegacyItemInterfaces.equipable(${reference}, $EQUIPMENT_SLOT.$slot, $SOUND_EVENTS.$equipSound)"
                    } else {
                        "$helperPackage.LegacyItemInterfaces.equipable(${reference}, $EQUIPMENT_SLOT.$slot)"
                    }
                ))
            }
        }
        for (sourceUnit in units) for (local in sourceUnit.findAll(VariableDeclarator::class.java)) {
            val type = local.type as? ClassOrInterfaceType ?: continue
            if (type.nameAsString == "Equipable" && qualified(type) == EQUIPABLE && bindSlotLookup(sourceUnit, local)) handled += type
        }
        for (sourceUnit in units) for (test in sourceUnit.findAll(InstanceOfExpr::class.java)) {
            val pattern = test.pattern.orElse(null)
            val type = (pattern as? TypePatternExpr)?.type as? ClassOrInterfaceType
                ?: test.type as? ClassOrInterfaceType
                ?: continue
            if (type in handled) continue
            if (qualified(type) != EQUIPABLE && !(type.nameAsString == "Equipable" &&
                    sourceUnit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == EQUIPABLE })) continue
            if (bindEquipableInstanceOf(sourceUnit, test, pattern, type)) {
                handled += type
                (test.type as? ClassOrInterfaceType)?.let { handled += it }
            }
        }
        for (sourceUnit in units) for (cast in sourceUnit.findAll(CastExpr::class.java)) {
            val type = cast.type as? ClassOrInterfaceType ?: continue
            if (type in handled) continue
            if (qualified(type) != EQUIPABLE && !(type.nameAsString == "Equipable" &&
                    sourceUnit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == EQUIPABLE })) continue
            if (bindEquipableSlotCast(sourceUnit, cast)) handled += type
        }
        // Non-Mixin metadata annotations referencing Equipable.class (e.g. scripting/API type registrations) map cleanly
        // to the 26.1.2 Equippable component class; Mixin targets and executable ClassExpr uses still fail closed below.
        for (sourceUnit in units) for (classExpr in sourceUnit.findAll(ClassExpr::class.java)) {
            val type = classExpr.type as? ClassOrInterfaceType ?: continue
            if (type in handled) continue
            if (qualified(type) != EQUIPABLE && !(type.nameAsString == "Equipable" &&
                    sourceUnit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == EQUIPABLE })) continue
            val annotation = classExpr.findAncestor(AnnotationExpr::class.java).orElse(null) ?: continue
            val isMixin = annotation.name.identifier == "Mixin" ||
                runCatching { annotation.resolve().qualifiedName }.getOrNull() == "org.spongepowered.asm.mixin.Mixin"
            if (isMixin) continue
            handled += type
            add(sourceUnit) { classExpr.replace(ClassExpr(StaticJavaParser.parseClassOrInterfaceType(EQUIPPABLE_COMPONENT))) }
        }
        val residual = units.flatMap { it.findAll(ClassOrInterfaceType::class.java) }
            .filter { type ->
                type !in handled && (qualified(type) == EQUIPABLE || type.nameAsString == "Equipable" &&
                    unit(type).imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == EQUIPABLE })
            }
        require(residual.isEmpty()) { "Equipable reference has no bounded item-interface transport: ${residual.first()}" }
        for (call in units.flatMap { it.findAll(MethodCallExpr::class.java) }
            .filter { it.nameAsString == "getEquipmentSlot" && it.arguments.isEmpty() }) {
            val signature = runCatching { call.resolve().qualifiedSignature }.getOrNull()
            val lexicalOwner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val directLocal = lexicalOwner in callbackOwners && (call.scope.isEmpty || call.scope.get() is ThisExpr)
            require(signature !in callbackSignatures && !directLocal) {
                "A direct call to the removed Equipable#getEquipmentSlot callback needs an ItemStack transport: $call"
            }
        }
        for (reference in units.flatMap { it.findAll(MethodReferenceExpr::class.java) }
            .filter { it.identifier == "getEquipmentSlot" }) {
            val signature = runCatching { reference.resolve().qualifiedSignature }.getOrNull()
            val lexicalOwner = reference.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val directLocal = lexicalOwner in callbackOwners && reference.scope is ThisExpr
            require(signature !in callbackSignatures && !directLocal) {
                "A reference to the removed Equipable#getEquipmentSlot callback needs an ItemStack transport: $reference"
            }
        }
        if (callbackOwners.isNotEmpty()) equipableUsed = true
        for (sourceUnit in units) {
            val imports = sourceUnit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == EQUIPABLE }.toList()
            require(imports.size <= 1) { "Equipable import is ambiguous: $imports" }
            imports.forEach { imported -> add(sourceUnit) { imported.remove() } }
        }
    }

    private fun bindSlotLookup(unit: CompilationUnit, local: VariableDeclarator): Boolean {
        val lookup = local.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (lookup.nameAsString != "get" || lookup.arguments.size != 1 || lookup.scope.isEmpty) return false
        val source = runCatching { lookup.resolve() }.getOrNull() ?: return false
        if (!source.isStatic || source.declaringType().qualifiedName != EQUIPABLE || source.getParam(0).type.describe() != ITEM_STACK) return false
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
        if (declaration.variables.size != 1) return false
        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return false
        val position = block.statements.indexOfFirst { it === statement }
        val next = block.statements.getOrNull(position + 1) ?: return false
        val method = local.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val (tester, slot) = when (next) {
            is ReturnStmt -> {
                val result = next.expression.orElse(null) as? ConditionalExpr ?: return false
                val condition = result.condition as? BinaryExpr ?: return false
                val left = condition.left as? NameExpr ?: return false
                val call = result.thenExpr as? MethodCallExpr ?: return false
                if (condition.operator != BinaryExpr.Operator.NOT_EQUALS || !condition.right.isNullLiteralExpr) return false
                left to call
            }
            is com.github.javaparser.ast.stmt.IfStmt -> {
                if (next.elseStmt.isPresent && next.elseStmt.get().findAll(NameExpr::class.java).any { it.nameAsString == local.nameAsString }) return false
                val condition = next.condition as? BinaryExpr ?: return false
                if (condition.operator != BinaryExpr.Operator.NOT_EQUALS) return false
                val left = when {
                    condition.left is NameExpr && condition.right.isNullLiteralExpr -> condition.left as NameExpr
                    condition.right is NameExpr && condition.left.isNullLiteralExpr -> condition.right as NameExpr
                    else -> return false
                }
                val calls = next.thenStmt.findAll(MethodCallExpr::class.java).filter {
                    (it.scope.orElse(null) as? NameExpr)?.nameAsString == local.nameAsString
                }
                if (calls.size != 1) return false
                left to calls.single()
            }
            else -> return false
        }
        val receiver = slot.scope.orElse(null) as? NameExpr ?: return false
        if (tester.nameAsString != local.nameAsString || receiver.nameAsString != local.nameAsString ||
            slot.nameAsString != "getEquipmentSlot" || slot.arguments.isNotEmpty() ||
            runCatching { slot.resolve().declaringType().qualifiedName }.getOrNull() != EQUIPABLE) return false
        val reads = method.findAll(NameExpr::class.java).filter { it.nameAsString == local.nameAsString }
        if (reads.size != 2 || reads.any { it !== receiver && it !== tester }) return false
        if (method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == local.nameAsString }) return false
        slotLookups++
        add(unit) {
            val stack = lookup.getArgument(0)
            lookup.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.core.component.DataComponents.EQUIPPABLE"))
            lookup.setScope(stack)
            local.setType("net.minecraft.world.item.equipment.Equippable")
            slot.setName("slot")
        }
        return true
    }

    private fun isItemExpression(expression: Expression): Boolean {
        val resolved = runCatching { expression.calculateResolvedType() }.getOrNull() ?: return false
        if (!resolved.isReferenceType) return false
        val ref = resolved.asReferenceType()
        return ref.qualifiedName == ITEM || runCatching { ref.allAncestors.any { it.qualifiedName == ITEM } }.getOrDefault(false)
    }

    private fun bindEquipableInstanceOf(
        unit: CompilationUnit,
        test: InstanceOfExpr,
        pattern: PatternExpr?,
        type: ClassOrInterfaceType
    ): Boolean {
        if (!isItemExpression(test.expression)) return false
        if (pattern == null) {
            helpers += "LegacyEquipableQueries"
            slotLookups++
            add(unit) {
                val operand = test.expression.clone()
                test.replace(
                    MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyEquipableQueries"), "isEquipable")
                        .addArgument(operand)
                )
            }
            return true
        }
        if (pattern !is TypePatternExpr) return false
        val binding = pattern.nameAsString
        val scope: Node = test.findAncestor(MethodDeclaration::class.java).orElse(null)
            ?: test.findAncestor(com.github.javaparser.ast.body.BodyDeclaration::class.java).orElse(null)
            ?: return false
        if (scope.findAll(TypePatternExpr::class.java).count { it.nameAsString == binding } != 1 ||
            scope.findAll(VariableDeclarator::class.java).any { it.nameAsString == binding } ||
            scope.findAll(Parameter::class.java).any { it.nameAsString == binding } ||
            scope.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == binding }) return false
        val slotCalls = mutableListOf<MethodCallExpr>()
        for (use in scope.findAll(NameExpr::class.java).filter { it.nameAsString == binding }) {
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return false
            if (call.scope.orElse(null) !== use || call.nameAsString != "getEquipmentSlot" || call.arguments.isNotEmpty()) return false
            slotCalls += call
        }
        helpers += "LegacyEquipableQueries"
        slotLookups++
        add(unit) {
            val operand = com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.print(test.expression)
            val text = "$helperPackage.LegacyEquipableQueries.equipableOf($operand) instanceof $EQUIPPABLE_COMPONENT $binding"
            val parsed = com.github.javaparser.JavaParser(
                com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
            ).parse("class ModporterEquipableView { boolean view() { return $text; } }")
            check(parsed.isSuccessful) { "Cannot parse Equipable pattern view `$text`: ${parsed.problems}" }
            val snippet = parsed.result.orElseThrow()
            com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(snippet)
            test.replace(snippet.findFirst(ReturnStmt::class.java).orElseThrow().expression.orElseThrow())
            slotCalls.forEach { it.setName("slot") }
        }
        return true
    }

    private fun bindEquipableSlotCast(unit: CompilationUnit, cast: CastExpr): Boolean {
        if (!isItemExpression(cast.expression)) return false
        var wrapped: Expression = cast
        while (wrapped.parentNode.orElse(null) is EnclosedExpr) {
            wrapped = wrapped.parentNode.get() as EnclosedExpr
        }
        val call = wrapped.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.scope.orElse(null) !== wrapped || call.nameAsString != "getEquipmentSlot" || call.arguments.isNotEmpty()) return false
        helpers += "LegacyEquipableQueries"
        slotLookups++
        add(unit) {
            val operand = cast.expression.clone()
            call.replace(
                MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyEquipableQueries"), "equipmentSlotOrThrow")
                    .addArgument(operand)
            )
        }
        return true
    }

    private fun constantSlot(method: MethodDeclaration): String {
        val statement = method.body.orElseThrow { IllegalArgumentException("Equipment slot callback has no source body: $method") }
            .statements.singleOrNull() as? ReturnStmt
            ?: throw IllegalArgumentException("Equipment slot callback needs one constant return: $method")
        val expression = statement.expression.orElse(null)
            ?: throw IllegalArgumentException("Equipment slot callback has no return value: $method")
        val name = when (expression) {
            is FieldAccessExpr -> expression.nameAsString
            is NameExpr -> expression.nameAsString
            else -> null
        }
        val resolved = runCatching {
            when (expression) {
                is FieldAccessExpr -> expression.resolve()
                is NameExpr -> expression.resolve()
                else -> null
            }
        }.getOrNull()
        require(name != null && resolved != null && resolved.isEnumConstant &&
            resolved.asEnumConstant().type.describe() == EQUIPMENT_SLOT && resolved.name == name) {
            "Equipment slot callback needs one native EquipmentSlot enum constant: $method"
        }
        return name
    }

    private fun constantEquipSound(method: MethodDeclaration): String {
        val statement = method.body.orElseThrow { IllegalArgumentException("Equip sound callback has no source body: $method") }
            .statements.singleOrNull() as? ReturnStmt
            ?: throw IllegalArgumentException("Equip sound callback needs one constant return: $method")
        val expression = statement.expression.orElse(null)
            ?: throw IllegalArgumentException("Equip sound callback has no return value: $method")
        val name = when (expression) {
            is FieldAccessExpr -> expression.nameAsString
            is NameExpr -> expression.nameAsString
            else -> null
        }
        val resolved = runCatching {
            when (expression) {
                is FieldAccessExpr -> expression.resolve()
                is NameExpr -> expression.resolve()
                else -> null
            }
        }.getOrNull()
        require(name != null && resolved != null && resolved.isField && resolved.asField().isStatic &&
            resolved.asField().declaringType().qualifiedName == SOUND_EVENTS &&
            resolved.asField().type.describe() == SOUND_EVENT_HOLDER &&
            resolved.name == name) {
            "Equip sound callback needs one native SoundEvents Holder<SoundEvent> constant: $method"
        }
        return name
    }

    /** The one source Properties value consumed by a superclass constructor, retained as one evaluation. */
    private fun constructorPropertyUse(constructor: ConstructorDeclaration): NameExpr {
        val properties = constructor.parameters.filter {
            runCatching { it.type.resolve().describe() == ITEM_PROPERTIES }.getOrDefault(false)
        }
        require(properties.size == 1) { "Item constructor needs one resolved Item.Properties parameter: $constructor" }
        val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            ?: throw IllegalArgumentException("Item constructor needs an explicit super call for component transport: $constructor")
        require(!invocation.isThis) { "Delegating item constructor needs its terminal super constructor transported: $constructor" }
        val parameter = properties.single()
        val uses = invocation.findAll(NameExpr::class.java).filter { reference ->
            reference.nameAsString == parameter.nameAsString &&
                runCatching { reference.resolve().toAst().orElse(null) === parameter }.getOrDefault(false)
        }
        require(uses.size == 1) { "Item constructor Properties must reach super exactly once: $constructor" }
        return uses.single()
    }

    // Keep the source stack for delegates written against ItemStack. An actual
    // stack must retain identity and mutation semantics. A template is materialized
    // once with its count and component patch, even when referenced more than once.
    private fun adaptItemParameter(method: MethodDeclaration) {
        val parameter = method.getParameter(0)
        val body = method.body.orElse(null)
        val name = parameter.nameAsString
        val uses = body?.findAll(NameExpr::class.java).orEmpty().filter { it.nameAsString == name }
        val forwardsOnly = uses.all { use ->
            val parent = use.parentNode.orElse(null) as? MethodCallExpr
            parent != null && parent.nameAsString == method.nameAsString &&
                parent.scope.orElse(null) is SuperExpr && parent.arguments.firstOrNull() === use
        }
        parameter.setType(StaticJavaParser.parseType(ITEM_INSTANCE))
        if (body == null || forwardsOnly) return
        val occupied = method.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
        val input = generateSequence("modporterInput") { it + "_" }.first { it !in occupied }
        parameter.setName(input)
        body.statements.addFirst(StaticJavaParser.parseStatement("""
            if ($input != null && !($input instanceof $ITEM_STACK) && !($input instanceof net.minecraft.world.item.ItemStackTemplate))
                throw new IllegalArgumentException("Unsupported item instance for a legacy stack callback: " + $input.getClass());
        """.trimIndent()))
        body.statements.add(1, StaticJavaParser.parseStatement(
            "$ITEM_STACK $name = $input instanceof net.minecraft.world.item.ItemStackTemplate ? " +
                "((net.minecraft.world.item.ItemStackTemplate) $input).create() : ($ITEM_STACK) $input;"))
    }

    /** 1.21.1 ItemAbility callbacks keep their bodies and exact identity-backed action sets. */
    private fun abilities() {
        for (method in units.flatMap { it.findAll(MethodDeclaration::class.java) }.filter {
            it.nameAsString in setOf("canPerformAction", "getEnchantmentLevel") && it.parameters.size == 2 && !it.isStatic
        }) {
            val signature = methodSignature(method)
            if (method.nameAsString == "getEnchantmentLevel") {
                if (signature != ("int" to listOf(ITEM_STACK, ENCHANTMENT_HOLDER))) continue
                val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                val parents = ancestry(owner)
                if (ITEM in parents || ITEM_EXTENSION in parents) add(unit(method)) { adaptItemParameter(method) }
                continue
            }
            val looksLegacy = method.getParameter(0).type.asString().substringAfterLast('.') == "ItemStack" &&
                method.getParameter(1).type.asString().substringAfterLast('.') == "ItemAbility"
            if (signature == null) {
                require(!looksLegacy) { "Cannot bind canPerformAction to the 1.21.1 item interface: $method" }
                continue
            }
            if (signature.second != listOf(ITEM_STACK, ITEM_ABILITY) || signature.first != "boolean") continue
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            val parents = ancestry(owner)
            require(ITEM in parents || ITEM_EXTENSION in parents) {
                "canPerformAction source callback is not owned by an Item or IItemExtension: $method"
            }
            val replacements = abilitySets(method) + abilityConstants(method)
            val sourceUnit = unit(method)
            helpers += "LegacyItemAbilities"
            abilityUsed = true
            add(sourceUnit) {
                adaptItemParameter(method)
                for ((reference, field) in replacements) reference.replace(
                    StaticJavaParser.parseExpression<Expression>("$helperPackage.LegacyItemAbilities.$field")
                )
            }
        }
        // Standalone non-callback references to removed ItemAbilities.DEFAULT_SHIELD_ACTIONS / SHIELD_BLOCK / *_DIG (except AXE_DIG handled by Neo2612ItemRecipeContracts)
        for (sourceUnit in units) {
            val standalones = abilityConstants(sourceUnit) + abilitySets(sourceUnit)
            for ((reference, field) in standalones) {
                val enclosingCanPerform = reference.findAncestor(MethodDeclaration::class.java).orElse(null)?.let {
                    it.nameAsString == "canPerformAction" && it.parameters.size == 2
                } ?: false
                if (enclosingCanPerform) continue
                helpers += "LegacyItemAbilities"
                abilityUsed = true
                add(sourceUnit) {
                    reference.replace(StaticJavaParser.parseExpression<Expression>("$helperPackage.LegacyItemAbilities.$field"))
                }
            }
        }
    }

    private fun abilitySets(scope: com.github.javaparser.ast.Node): List<Pair<Expression, String>> {
        val found = mutableListOf<Pair<Expression, String>>()
        for (field in scope.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in LEGACY_ACTION_SETS }) {
            val owner = runCatching { field.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName }.getOrNull() ?: continue
            if (owner == ITEM_ABILITIES) found += field to field.nameAsString
        }
        for (name in scope.findAll(NameExpr::class.java).filter { it.nameAsString in LEGACY_ACTION_SETS }) {
            val owner = runCatching { name.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName }.getOrNull()
            if (owner == ITEM_ABILITIES) found += name to name.nameAsString
        }
        return found
    }

    private fun abilityConstants(scope: com.github.javaparser.ast.Node): List<Pair<Expression, String>> {
        val found = mutableListOf<Pair<Expression, String>>()
        for (field in scope.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in LEGACY_ABILITIES }) {
            val owner = runCatching { field.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName }.getOrNull() ?: continue
            if (owner == ITEM_ABILITIES) found += field to field.nameAsString
        }
        for (name in scope.findAll(NameExpr::class.java).filter { it.nameAsString in LEGACY_ABILITIES }) {
            val owner = runCatching { name.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName }.getOrNull()
            if (owner == ITEM_ABILITIES) found += name to name.nameAsString
        }
        return found
    }

    /** Source-owned static chest elytra callbacks, retained without 26.1.2's durability changes. */
    private fun elytraItems() {
        data class Pairing(val owner: ClassOrInterfaceDeclaration, val canFly: MethodDeclaration, val tick: MethodDeclaration)
        val byOwner = linkedMapOf<ClassOrInterfaceDeclaration, MutableMap<String, MethodDeclaration>>()
        for (method in units.flatMap { it.findAll(MethodDeclaration::class.java) }
            .filter { it.nameAsString in setOf("canElytraFly", "elytraFlightTick") }) {
            val signature = methodSignature(method) ?: continue
            val expected = when (method.nameAsString) {
                "canElytraFly" -> "boolean" to listOf(ITEM_STACK, LIVING_ENTITY)
                else -> "boolean" to listOf(ITEM_STACK, LIVING_ENTITY, "int")
            }
            if (signature != expected) continue
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            require(byOwner.getOrPut(owner) { linkedMapOf() }.put(method.nameAsString, method) == null) {
                "Duplicate source elytra callback in ${owner.nameAsString}: ${method.nameAsString}"
            }
        }
        val pairs = byOwner.mapNotNull { (owner, methods) ->
            if (owner.isInterface && ITEM_EXTENSION in ancestry(owner)) {
                val predicate = methods["canElytraFly"]
                require(predicate != null && predicate.isDefault && predicate.body.isPresent &&
                    methods.values.all { it.isDefault && it.body.isPresent }) {
                    "Item extension flight requires a concrete default eligibility callback: ${owner.nameAsString}"
                }
                val missingTick = "elytraFlightTick" !in methods
                if (missingTick) {
                    val sources = owner.resolve().allAncestors.filter { type ->
                        type.typeDeclaration.orElseThrow().declaredMethods.any { it.name == "elytraFlightTick" &&
                            it.numberOfParams == 3 && it.getParam(0).type.describe() == ITEM_STACK &&
                            it.getParam(1).type.describe() == LIVING_ENTITY && it.getParam(2).type.describe() == "int" }
                    }.map { it.qualifiedName }.toSet()
                    require(sources == setOf(ITEM_EXTENSION)) { "Ambiguous inherited flight tick: $sources" }
                }
                helpers += setOf("LegacyElytraItem", "LegacyElytraFlight")
                addLate(unit(owner)) {
                    val marker = "$helperPackage.LegacyElytraItem" + if (missingTick) ".InheritedTick" else ""
                    if (owner.extendedTypes.none { it.toString() == marker }) owner.addExtendedType(marker)
                }
                flightDefaults = true
                flight = true
                return@mapNotNull null
            }
            require(methods.keys == setOf("canElytraFly", "elytraFlightTick")) {
                "Source elytra item needs both 1.21.1 callbacks: ${owner.fullyQualifiedName.orElse(owner.nameAsString)}"
            }
            Pairing(owner, methods.getValue("canElytraFly"), methods.getValue("elytraFlightTick"))
        }
        if (pairs.isEmpty()) return
        for ((owner, canFly, _) in pairs) {
            require(ARMOR_ITEM in ancestry(owner)) {
                "Source elytra callback needs an ArmorItem chest component or an explicit start transport: ${owner.nameAsString}"
            }
            val flyEnabledCall = proveElytraPredicate(canFly)
            val properties = owner.constructors.map { constructorPropertyUse(it) }
            require(properties.isNotEmpty()) { "Source elytra item has no constructor to carry GLIDER: ${owner.nameAsString}" }
            val sourceUnit = unit(owner)
            helpers += setOf("LegacyItemInterfaces", "LegacyElytraItem", "LegacyElytraFlight")
            add(sourceUnit) {
                for (reference in properties) reference.replace(StaticJavaParser.parseExpression<Expression>(
                    "$helperPackage.LegacyItemInterfaces.glider(${reference})"
                ))
                if (flyEnabledCall != null) {
                    val stackParam = canFly.getParameter(0).nameAsString
                    check(flyEnabledCall.replace(StaticJavaParser.parseExpression<Expression>(
                        "$stackParam.getDamageValue() < $stackParam.getMaxDamage() - 1")))
                }
            }
            addLate(sourceUnit) {
                val marker = "$helperPackage.LegacyElytraItem"
                if (owner.implementedTypes.none { it.toString() == marker }) owner.addImplementedType(marker)
                if (flyEnabledCall != null &&
                    sourceUnit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "ElytraItem" } &&
                    sourceUnit.findAll(NameExpr::class.java).none { it.nameAsString == "ElytraItem" }) {
                    sourceUnit.imports.removeIf { it.nameAsString == ELYTRA_ITEM }
                }
            }
        }
        flight = true
    }

    /**
     * Accepts either the static chest-slot identity predicate or 1.21.1 `ElytraItem.isFlyEnabled(stack)` (whose exact
     * body was `stack.getDamageValue() < stack.getMaxDamage() - 1` before `ElytraItem` was removed in 26.1.2).
     */
    private fun proveElytraPredicate(method: MethodDeclaration): MethodCallExpr? {
        val statement = method.body.orElseThrow { IllegalArgumentException("canElytraFly has no source body: $method") }
            .statements.singleOrNull() as? ReturnStmt
            ?: throw IllegalArgumentException("canElytraFly needs one source chest-identity return: $method")
        val call = statement.expression.orElse(null) as? MethodCallExpr
        if (call != null && call.nameAsString == "isFlyEnabled" && call.arguments.size == 1) {
            val stackParam = method.getParameter(0).nameAsString
            val arg = call.getArgument(0) as? NameExpr
            val resolved = runCatching { call.resolve() }.getOrNull()
            if (arg != null && arg.nameAsString == stackParam &&
                resolved != null && resolved.declaringType().qualifiedName == ELYTRA_ITEM &&
                resolved.numberOfParams == 1 && resolved.getParam(0).type.describe() == ITEM_STACK) {
                return call
            }
        }
        proveStaticChest(method)
        return null
    }

    private fun proveStaticChest(method: MethodDeclaration) {
        val statement = method.body.orElseThrow { IllegalArgumentException("canElytraFly has no source body: $method") }
            .statements.singleOrNull() as? ReturnStmt
            ?: throw IllegalArgumentException("canElytraFly needs one source chest-identity return: $method")
        val outer = statement.expression.orElse(null) as? MethodCallExpr
        val inner = outer?.scope?.orElse(null) as? MethodCallExpr
        val entity = method.getParameter(1).nameAsString
        val slot = inner?.arguments?.singleOrNull()
        val slotName = when (slot) {
            is FieldAccessExpr -> slot.nameAsString
            is NameExpr -> slot.nameAsString
            else -> null
        }
        val slotDeclaration = runCatching {
            when (slot) {
                is FieldAccessExpr -> slot.resolve()
                is NameExpr -> slot.resolve()
                else -> null
            }
        }.getOrNull()
        val outerMethod = runCatching { outer?.resolve() }.getOrNull()
        val innerMethod = runCatching { inner?.resolve() }.getOrNull()
        require(outer != null && outer.nameAsString == "is" && outer.arguments.singleOrNull() is ThisExpr &&
            outerMethod != null && outerMethod.declaringType().qualifiedName == ITEM_STACK && outerMethod.numberOfParams == 1 &&
            inner != null && inner.nameAsString == "getItemBySlot" && inner.scope.orElse(null)?.toString() == entity &&
            innerMethod != null && innerMethod.declaringType().qualifiedName == LIVING_ENTITY && innerMethod.numberOfParams == 1 &&
            slotName == "CHEST" && slotDeclaration != null && slotDeclaration.isEnumConstant &&
            slotDeclaration.asEnumConstant().type.describe() == EQUIPMENT_SLOT) {
            "canElytraFly needs the exact native static chest identity predicate: $method"
        }
    }

    private fun registerFlightMixins() {
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyElytraFlightMixin", template("LegacyElytraFlightMixin").replace("@MODID@", Neo2612Datagen().modId(project)), LIVING_ENTITY,
            LIVING_SOURCE, LIVING_SHA256, family = "1.21.1 source elytra tick callbacks"
        ))
        mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyElytraStartMixin", template("LegacyElytraStartMixin").replace("@MODID@", Neo2612Datagen().modId(project)), PLAYER,
            PLAYER_SOURCE, PLAYER_SHA256, family = "1.21.1 source elytra start callbacks"
        ))
    }

    /** Existing source flight mixins: bind their removed call/descriptor and prove ordering with generated fallbacks. */
    private fun flightCallSites() {
        for (source in units) {
            val calls = source.findAll(MethodCallExpr::class.java)
            for (call in calls) {
                if (call.nameAsString != "canElytraFly" || call.arguments.size != 1) continue
                val receiver = call.scope.orElse(null) ?: continue
                if (runCatching { receiver.calculateResolvedType().describe() }.getOrNull() != ITEM_STACK ||
                    runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != ITEM_STACK_EXTENSION) continue
                helpers += "LegacyGliderQuery"
                add(source) {
                    val original = call.scope.orElseThrow()
                    call.setScope(StaticJavaParser.parseExpression("$helperPackage.LegacyGliderQuery"))
                    call.arguments.addFirst(original)
                }
            }
            // Preserve the source short circuit and exact last-durability test.
            for (call in calls) {
                if (call.nameAsString != "isFlyEnabled" || call.arguments.size != 1) continue
                val stack = call.getArgument(0) as? NameExpr ?: continue
                val predicate = call.parentNode.orElse(null) as? BinaryExpr ?: continue
                if (predicate.operator != BinaryExpr.Operator.AND || predicate.right !== call) continue
                val test = predicate.left as? InstanceOfExpr ?: continue
                val item = test.expression as? MethodCallExpr ?: continue
                val elytra = "net.minecraft.world.item.ElytraItem"
                if (test.pattern.isPresent || item.nameAsString != "getItem" || !item.arguments.isEmpty() ||
                    item.scope.orElse(null)?.toString() != stack.nameAsString ||
                    runCatching { test.type.resolve().describe() }.getOrNull() != elytra ||
                    runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != elytra ||
                    runCatching { stack.calculateResolvedType().describe() }.getOrNull() != ITEM_STACK) continue
                add(source) {
                    check(predicate.replace(StaticJavaParser.parseExpression<Expression>(
                        "$stack.has(net.minecraft.core.component.DataComponents.GLIDER) && " +
                            "$stack.getDamageValue() < $stack.getMaxDamage() - 1")))
                }
                addLate(source) {
                    if (source.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "ElytraItem" } &&
                        source.findAll(NameExpr::class.java).none { it.nameAsString == "ElytraItem" })
                        source.imports.removeIf { it.nameAsString == elytra }
                }
            }
        }
        val oldTargets = units.flatMap { it.findAll(StringLiteralExpr::class.java) }.filter { it.value == OLD_LOCAL_FLIGHT_TARGET }
        for (literal in oldTargets) {
            val method = literal.findAncestor(MethodDeclaration::class.java).orElseThrow()
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            require(mixinTarget(owner) == LOCAL_PLAYER && method.annotations.any { annotation ->
                annotation.nameAsString == "ModifyExpressionValue" &&
                    annotation.findAll(StringLiteralExpr::class.java).any { it.value == "aiStep" } &&
                    annotation.findAll(StringLiteralExpr::class.java).any { it.value == "INVOKE" }
            }) { "Local flight descriptor is not the 1.21.1 LocalPlayer#aiStep invocation expression: $literal" }
            add(unit(literal)) { literal.setValue(NEW_LOCAL_FLIGHT_TARGET) }
        }

        val legacyCalls = units.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { call ->
            if (call.nameAsString != "elytraFlightTick" || call.arguments.size != 2 || call.scope.isEmpty) false
            else {
                val declared = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                declared == ITEM_STACK_EXTENSION || runCatching { call.scope.get().calculateResolvedType().describe() == ITEM_STACK }.getOrDefault(false)
            }
        }
        for (call in legacyCalls) {
            val method = call.findAncestor(MethodDeclaration::class.java).orElseThrow()
            requireHeadInjector(method, "updateFallFlying", LIVING_ENTITY)
            val scope = call.scope.get()
            val replacement = MethodCallExpr(
                StaticJavaParser.parseExpression<Expression>("$helperPackage.LegacyElytraFlight"),
                "elytraFlightTick",
                NodeList(scope.clone(), call.getArgument(0).clone(), call.getArgument(1).clone())
            )
            add(unit(call)) { call.replace(replacement) }
        }

        // Every project injection into the generated target methods must run before priority 900 and use a cancellable HEAD.
        for (method in units.flatMap { it.findAll(MethodDeclaration::class.java) }) {
            val targets = method.annotations.flatMap { it.findAll(StringLiteralExpr::class.java) }.map { it.value }.toSet()
            when {
                "updateFallFlying" in targets -> requireHeadInjector(method, "updateFallFlying", LIVING_ENTITY)
                "tryToStartFallFlying" in targets -> requireHeadInjector(method, "tryToStartFallFlying", PLAYER)
            }
        }
    }

    private fun validateGeneratedTypeCollisions() {
        val generatedTypes = helpers.mapTo(linkedSetOf()) { "$helperPackage.$it" }
        if (flight) {
            val mixinPackage = mixins.packageName(project)
            generatedTypes += "$mixinPackage.LegacyElytraFlightMixin"
            generatedTypes += "$mixinPackage.LegacyElytraStartMixin"
        }
        val collision = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.firstOrNull { declaration ->
            declaration.fullyQualifiedName.orElse(null) in generatedTypes
        }
        require(collision == null) {
            "Generated item-interface type collides with source type ${collision!!.fullyQualifiedName.orElse(collision.nameAsString)}"
        }
    }

    private fun requireHeadInjector(method: MethodDeclaration, target: String, mixedType: String) {
        val injection = method.annotations.singleOrNull { annotation ->
            annotation.nameAsString == "Inject" && annotation.findAll(StringLiteralExpr::class.java).any { it.value == target }
        } ?: throw IllegalArgumentException("Flight target $target needs one @Inject source callback: $method")
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
        require(mixinTarget(owner) == mixedType && injection.findAll(StringLiteralExpr::class.java).any { it.value == "HEAD" } &&
            (injection as? NormalAnnotationExpr)?.pairs?.any { it.nameAsString == "cancellable" && it.value.isBooleanLiteralExpr && it.value.asBooleanLiteralExpr().value } == true) {
            "Flight target $target needs a cancellable HEAD injector on $mixedType: $method"
        }
        require(mixinPriority(owner) > GENERATED_PRIORITY) {
            "Flight target $target mixin must run before generated priority $GENERATED_PRIORITY: ${owner.nameAsString}"
        }
    }

    private fun mixinTarget(owner: ClassOrInterfaceDeclaration): String? {
        val mixin = owner.getAnnotationByName("Mixin").orElse(null) ?: return null
        return mixin.findAll(ClassExpr::class.java).singleOrNull()?.let { expression ->
            runCatching { expression.type.resolve().asReferenceType().qualifiedName }.getOrNull()
        } ?: mixin.findAll(StringLiteralExpr::class.java).singleOrNull()?.value
    }

    private fun mixinPriority(owner: ClassOrInterfaceDeclaration): Int {
        val mixin = owner.getAnnotationByName("Mixin").orElse(null) as? NormalAnnotationExpr ?: return 1000
        val value = mixin.pairs.singleOrNull { it.nameAsString == "priority" }?.value ?: return 1000
        return (value as? IntegerLiteralExpr)?.asInt()
            ?: throw IllegalArgumentException("Mixin priority is not an integer literal: $mixin")
    }

    private fun free(method: MethodDeclaration, base: String): String {
        val names = method.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        var name = base
        var suffix = 0
        while (name in names) name = base + ++suffix
        return name
    }
}
