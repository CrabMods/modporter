package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt
import kotlinx.serialization.json.*
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Custom 1.21.1 tiers as 26.1.2 ToolMaterial records with a repair tag.
 *
 * 1.21.1: NeoForge SimpleTier(incorrectBlocksForDrops, uses, speed, attackDamageBonus, enchantmentValue,
 * Supplier<Ingredient> repairIngredient), or a class implementing Tier through getIncorrectBlocksForDrops/getUses/
 * getSpeed/getAttackDamageBonus/getEnchantmentValue/getRepairIngredient; TieredItem#isValidRepairItem tests the
 * repair ingredient. 26.1.2: ToolMaterial(incorrectBlocksForDrops, durability, speed, attackDamageBonus,
 * enchantmentValue, TagKey<Item> repairItems), applied as Item.Properties#repairable(tag). A tag ingredient is reused;
 * an item ingredient becomes a generated item tag holding exactly those items; the empty ingredient (which matched no
 * repair stack) becomes an empty tag. Item ids come from source registrations or the pinned vanilla table
 * (vanilla-item-ids.json, 1.21.1 and 26.1.2 Items/Blocks registrations).
 */
internal class Neo2612ToolMaterials(private val project: Path, private val units: List<CompilationUnit>) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val tags = linkedMapOf<String, List<String>>()
    private val modId by lazy { Neo2612Datagen().modId(project) }
    private val ABSTRACT_REGISTRATE = "com.tterrag.registrate.AbstractRegistrate"
    private val vanilla: Map<String, String> by lazy {
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-item-ids.json")).bufferedReader().use { it.readText() }
        Json.parseToJsonElement(text).jsonObject.getValue("items").jsonObject.mapValues { it.value.jsonPrimitive.content }
    }
    /** vanilla-block-items.json: Blocks field -> the block item id both versions register for it. */
    private val vanillaBlocks: Map<String, String> by lazy {
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-block-items.json")).bufferedReader().use { it.readText() }
        Json.parseToJsonElement(text).jsonObject.getValue("blocks").jsonObject.mapValues { it.value.jsonPrimitive.content }
    }
    /** Source tier classes whose instances become one shared material constant. */
    val statelessTiers = linkedMapOf<String, ClassOrInterfaceDeclaration>()
    /** Source enum types implementing Tier whose instances expose a native 26.1.2 ToolMaterial. */
    private val enumTiers = linkedMapOf<String, com.github.javaparser.ast.body.EnumDeclaration>()
    private val handledEnums = mutableSetOf<String>()
    /** Each project material's 1.21.1 operands: incorrect-blocks tag, uses, speed, attack damage bonus, enchantment value. */
    private val materialOperands = linkedMapOf<String, List<Expression>>()

    /**
     * 1.21.1 compared tiers by reference (Tiers enum constants, NeoForge SimpleTier and source Tier classes keep Object
     * equality); 26.1.2 ToolMaterial is a record compared by value (ToolMaterial 20). A project that compares tiers keeps
     * its 1.21.1 answers only when every in-scope material came from exactly one 1.21.1 object and no two in-scope materials
     * (the project's and the 26.1.2 vanilla constants, ToolMaterial 23-31) can be equal by value; materials are told apart
     * by a differing numeric operand, which the record compares.
     */
    fun requireInjective() {
        for (unit in units) for (type in unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
            val implementsTier = when (type) {
                is ClassOrInterfaceDeclaration -> type.implementedTypes
                is com.github.javaparser.ast.body.EnumDeclaration -> type.implementedTypes
                else -> continue
            }.any { it.nameAsString == "Tier" && runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == "net.minecraft.world.item.Tier" }
            val name = type.fullyQualifiedName.orElse(null) ?: continue
            require(!implementsTier || name in statelessTiers || name in enumTiers) { "1.21.1 Tier type $name has no proven one-object ToolMaterial identity, and the project compares tiers" }
        }
        for (name in statelessTiers.keys) {
            val sites = units.flatMap { it.findAll(ObjectCreationExpr::class.java) }
                .filter { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() == name }
            val field = (sites.singleOrNull()?.parentNode?.orElse(null) as? VariableDeclarator)?.parentNode?.orElse(null) as? FieldDeclaration
            require(sites.size == 1 && field != null && field.isStatic && field.isFinal) {
                "1.21.1 Tier class $name is constructed ${sites.size} time(s) outside one static final field: each 1.21.1 instance compared by " +
                    "reference, the shared 26.1.2 ToolMaterial constant compares equal"
            }
        }
        val project = materialOperands.map { (name, operands) -> name to operands.drop(1).map(::number) }
        val all = project + VANILLA_MATERIALS.map { (name, values) -> "vanilla ToolMaterial.$name" to values.map<Double, Double?> { it } }
        for (i in project.indices) for (j in i + 1 until all.size) {
            val (a, first) = all[i]
            val (b, second) = all[j]
            require(first.indices.any { first[it] != null && second[it] != null && first[it] != second[it] }) {
                "Materials $a and $b may be equal by value: 1.21.1 compared the tiers by reference, the 26.1.2 ToolMaterial records by value"
            }
        }
    }

    /** A registered holder; [block] names the block holder an item registration wraps in `new BlockItem(block.get(), ...)`. */
    private data class Holder(val registry: String, val id: String, val factory: Expression?, val block: String? = null, val builder: Boolean = false)
    private val holders = linkedMapOf<String, Holder>()
    /** Builder-registered items ([builderRegistrations]) a repair tag names: field -> id, checked when the game sets up. */
    private val builderChecks = sortedMapOf<String, String>()

    /** Each project material's uses outside its own declaration, by the [materialOperands] key. */
    private val materialUses = linkedMapOf<String, () -> Boolean>()

    init {
        registrations()
        builderRegistrations()
        simpleTiers()
        tierClasses()
        tierEnums()
        anonymousTiers()
        enchantable()
    }

    /**
     * 26.1.2 ToolMaterial gives every tool built from it its enchantment value (ToolMaterial.java:34, applyCommonProperties:
     * Item.Properties#enchantable, reached by sword(), axe(), pickaxe(), shovel(), hoe(), spear(), tool() and the AxeItem,
     * HoeItem and ShovelItem constructors), and Enchantable rejects a value that is not positive (Enchantable.java:16-18). A
     * 1.21.1 tool of a tier valued 0 was only not enchantable. A material the project uses is exact only with a proven
     * positive literal value; an unused one is never applied.
     */
    private fun enchantable() {
        for ((name, operands) in materialOperands) {
            val value = number(operands[4])
            if (value != null && value > 0) continue
            if (materialUses[name]?.invoke() == false) continue
            throw IllegalArgumentException("1.21.1 tier $name has enchantment value ${operands[4]}, which is not a proven positive literal: every " +
                "26.1.2 tool built from its ToolMaterial applies Item.Properties#enchantable (ToolMaterial.java:34), and Enchantable rejects a " +
                "value that is not positive (Enchantable.java:16-18), while a 1.21.1 tool of that tier was only not enchantable")
        }
    }

    private fun number(expression: Expression): Double? = when (expression) {
        is IntegerLiteralExpr -> expression.asNumber().toDouble()
        is DoubleLiteralExpr -> expression.value.trimEnd('f', 'F', 'd', 'D').toDoubleOrNull()
        is UnaryExpr -> if (expression.operator == UnaryExpr.Operator.MINUS) number(expression.expression)?.let { -it } else null
        is EnclosedExpr -> number(expression.inner)
        else -> null
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    /** A tier operand that becomes a constant field read once this contract applies. */
    fun materialCreation(expression: Expression): Boolean = expression is ObjectCreationExpr && expression.arguments.isEmpty() &&
        expression.anonymousClassBody.isEmpty && runCatching { expression.type.resolve().asReferenceType().qualifiedName }.getOrNull() in statelessTiers

    fun generated(): Map<Path, String> = tags.entries.associate { (path, ids) ->
        project.resolve("src/main/resources/data/$modId/tags/item/$path.json") to
            Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), buildJsonObject { putJsonArray("values") { ids.forEach { add(it) } } }) + "\n"
    } + emiRepairExclusions() + builderCheck()

    /** Synthetic internal repair tags have no player-facing translation key and must stay excluded from EMI tag displays. */
    private fun emiRepairExclusions(): Map<Path, String> {
        if (tags.isEmpty()) return emptyMap()
        val entries = tags.keys.sorted().map { "$modId:$it" }
        val json = Json { prettyPrint = true }.encodeToString(
            JsonObject.serializer(),
            buildJsonObject { putJsonArray("item") { entries.forEach { add(it) } } }
        ) + "\n"
        return mapOf(project.resolve("src/main/resources/assets/emi/tag/exclusions/modporter_repair_$modId.json") to json)
    }

    /** The generated registration check of the builder-registered ids that repair tags name. */
    private fun builderCheck(): Map<Path, String> {
        if (builderChecks.isEmpty()) return emptyMap()
        val pkg = "com.modporter.generated.$modId.v2612.items"
        val checks = builderChecks.entries.joinToString("\n") { (field, id) -> "        check(BuiltInRegistries.ITEM.getKey($field.get()), \"$id\");" }
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyRegisteredIds.java.template")) { "Missing LegacyRegisteredIds template" }
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg).replace("@MODID@", modId).replace("@CHECKS@", checks)
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyRegisteredIds.java") to source)
    }

    /**
     * An `accept` override that registers exactly what AbstractRegistrate#accept registers: it returns the result of
     * `super.accept(...)` called with its own parameters in order, and assigns none of them.
     */
    private fun delegatingAccept(method: MethodDeclaration): Boolean {
        val parameters = method.parameters.map { it.nameAsString }
        val calls = method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "accept" && it.scope.orElse(null) is SuperExpr }
        val call = calls.singleOrNull() ?: return false
        if (call.arguments.map { (it as? NameExpr)?.nameAsString } != parameters) return false
        if (method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString in parameters }) return false
        val returns = method.findAll(ReturnStmt::class.java).mapNotNull { it.expression.orElse(null) }
        val local = (call.parentNode.orElse(null) as? VariableDeclarator)?.nameAsString
        return returns.isNotEmpty() && returns.all { it === call || (local != null && (it as? NameExpr)?.nameAsString == local) } &&
            (local == null || method.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == local })
    }

    /**
     * Items registered through a Registrate builder: a `static final` field initialized by `R.item("name", factory)...
     * .register()`, R a `static final` field of an AbstractRegistrate subclass initialized by a chain starting at
     * `X.create(namespace)`. Registrate MC1.21-1.3.0+67 (the build the accepted 1.21.1 run resolved) registers such an entry
     * under fromNamespaceAndPath(modid, name) (AbstractRegistrate 254-255 modid, 932-933 Registration id, 1044-1046 item;
     * AbstractBuilder 66-67 register) and ItemEntry#asItem is #get. The namespace is the `create` argument when X is a
     * project class whose `create(String)` returns `new X(modid)` whose constructors pass it to `super(modid)`, and whose `accept`
     * override, if any, returns `super.accept` of its own arguments (it may add callbacks). The
     * library is not project source, so the generated LegacyRegisteredIds also checks each id the port relies on once the
     * game is set up, and stops the game otherwise.
     */
    private fun builderRegistrations() {
        fun root(call: MethodCallExpr): MethodCallExpr {
            var current = call
            while (true) current = current.scope.orElse(null) as? MethodCallExpr ?: return current
        }
        val registrates = linkedMapOf<String, String>()
        for (unit in units) for (variable in unit.findAll(VariableDeclarator::class.java)) {
            val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: continue
            if (!field.isStatic || !field.isFinal) continue
            val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            val start = root(call)
            if (start.nameAsString != "create" || start.arguments.size != 1) continue
            val factory = runCatching { start.resolve() }.getOrNull() ?: continue
            if (!factory.isStatic || runCatching { factory.declaringType().asClass().allAncestors.none { it.qualifiedName == ABSTRACT_REGISTRATE } }.getOrDefault(true)) continue
            val declaration = factory.toAst().orElse(null) as? MethodDeclaration ?: continue
            val type = declaration.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val parameter = declaration.parameters.singleOrNull()?.nameAsString ?: continue
            // `create(modid)` builds `new X(modid)`; every X constructor passes its parameter to `super(modid)`.
            val creations = declaration.findAll(ObjectCreationExpr::class.java)
            if (creations.size != 1 || creations.single().type.nameAsString != type.nameAsString ||
                (creations.single().arguments.singleOrNull() as? NameExpr)?.nameAsString != parameter) continue
            if (type.constructors.isEmpty() || type.constructors.any { constructor ->
                    val invocation = constructor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    invocation == null || invocation.isThis || (invocation.arguments.singleOrNull() as? NameExpr)?.nameAsString != constructor.parameters.singleOrNull()?.nameAsString
                }) continue
            if (type.methods.any { it.nameAsString in setOf("getModid", "item") } || type.getMethodsByName("accept").any { !delegatingAccept(it) }) continue
            val namespace = stringValue(start.getArgument(0)) ?: continue
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: continue
            registrates["$owner.${variable.nameAsString}"] = namespace
        }
        // `F = getter()`: a static project method that only guards (`if (...) throw ...;`) and returns a registrate field.
        for (unit in units) for (variable in unit.findAll(VariableDeclarator::class.java)) {
            val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: continue
            if (!field.isStatic || !field.isFinal) continue
            val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (call.arguments.isNotEmpty() || call.scope.map { it !is NameExpr && it !is FieldAccessExpr }.orElse(false)) continue
            val getter = runCatching { call.resolve().toAst().orElse(null) as? MethodDeclaration }.getOrNull() ?: continue
            val statements = getter.body.orElse(null)?.statements ?: continue
            if (!getter.isStatic || statements.isEmpty()) continue
            val guards = statements.take(statements.size - 1).all { statement ->
                statement is com.github.javaparser.ast.stmt.IfStmt && statement.elseStmt.isEmpty && statement.condition.findAll(AssignExpr::class.java).isEmpty() &&
                    (statement.thenStmt is com.github.javaparser.ast.stmt.ThrowStmt || (statement.thenStmt as? com.github.javaparser.ast.stmt.BlockStmt)?.statements?.singleOrNull() is com.github.javaparser.ast.stmt.ThrowStmt)
            }
            val returned = (statements.last() as? ReturnStmt)?.expression?.orElse(null)?.let(::qualifiedField) ?: continue
            val namespace = registrates[returned]?.takeIf { guards } ?: continue
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: continue
            registrates["$owner.${variable.nameAsString}"] = namespace
        }
        if (registrates.isEmpty()) return
        for (unit in units) for (variable in unit.findAll(VariableDeclarator::class.java)) {
            val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: continue
            if (!field.isStatic || !field.isFinal) continue
            val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (call.nameAsString != "register" || call.arguments.isNotEmpty()) continue
            val start = root(call)
            if (start.nameAsString != "item" || start.arguments.size != 2) continue
            val namespace = start.scope.orElse(null)?.let(::qualifiedField)?.let { registrates[it] } ?: continue
            val name = stringValue(start.getArgument(0)) ?: continue
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: continue
            val lambda = start.getArgument(1) as? LambdaExpr
            val factory = lambda?.takeIf { it.parameters.size == 1 }?.expressionBody?.orElse(null) as? ObjectCreationExpr
            holders["$owner.${variable.nameAsString}"] = Holder("ITEM", "$namespace:$name", factory, builder = true)
        }
    }

    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }

    /** A compile-time string from literals and `static final` source constants. */
    private fun stringValue(expression: Expression): String? = when (expression) {
        is StringLiteralExpr -> expression.asString()
        is EnclosedExpr -> stringValue(expression.inner)
        is BinaryExpr -> if (expression.operator == BinaryExpr.Operator.PLUS) stringValue(expression.left)?.let { left -> stringValue(expression.right)?.let { left + it } } else null
        is NameExpr, is FieldAccessExpr -> runCatching {
            val field = if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve()
            val declarator = when (val node = field.toAst().orElse(null)) {
                is VariableDeclarator -> node
                is FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == field.name }
                else -> null
            }
            val declaration = declarator?.parentNode?.orElse(null) as? FieldDeclaration
            if (declaration != null && declaration.isStatic && declaration.isFinal) declarator.initializer.flatMap { java.util.Optional.ofNullable(stringValue(it)) }.orElse(null) else null
        }.getOrNull()
        else -> null
    }

    private fun qualifiedField(expression: Expression): String? = runCatching {
        val resolved = when (expression) {
            is NameExpr -> expression.resolve()
            is FieldAccessExpr -> expression.resolve()
            else -> return null
        }
        if (!resolved.isField) null else "${resolved.asField().declaringType().qualifiedName}.${resolved.name}"
    }.getOrNull()

    /** DeferredRegister fields with a constant namespace, and the holders registered on them with literal names. */
    private fun registrations() {
        val registers = linkedMapOf<String, Pair<String, String>>()
        for (unit in units) for (variable in unit.findAll(VariableDeclarator::class.java)) {
            val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (call.nameAsString !in setOf("create", "createItems", "createBlocks") || call.scope.map { it.toString().substringAfterLast('.') != "DeferredRegister" }.orElse(true)) continue
            val registry = when (call.nameAsString) {
                "createItems" -> "ITEM"
                "createBlocks" -> "BLOCK"
                else -> call.arguments.firstOrNull()?.toString()?.substringAfterLast('.')?.takeIf { it in setOf("ITEM", "BLOCK") }
            } ?: continue
            val namespace = stringValue(call.arguments.last()) ?: continue
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: continue
            registers["$owner.${variable.nameAsString}"] = registry to namespace
        }
        for (unit in units) for (variable in unit.findAll(VariableDeclarator::class.java)) {
            val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (call.nameAsString !in setOf("register", "registerItem", "registerBlock") || call.arguments.isEmpty()) continue
            val register = call.scope.orElse(null)?.let(::qualifiedField) ?: continue
            val (registry, namespace) = registers[register] ?: continue
            val name = stringValue(call.getArgument(0)) ?: continue
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: continue
            val factory = (call.arguments.getOrNull(1) as? LambdaExpr)?.let { lambda ->
                (lambda.body as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression
            }
            holders["$owner.${variable.nameAsString}"] = Holder(registry, "$namespace:$name", factory,
                blockItemOperand(factory)?.let { it.scope.orElse(null)?.let(::qualifiedField) })
        }
        // Block items registered through a static helper `REG.register(block.getId().getPath(), () -> new BlockItem(block.get(), ...))`:
        // NeoForge DeferredHolder#getId is the block's registered id, so the item takes the block's path in REG's namespace.
        for (unit in units) for (variable in unit.findAll(VariableDeclarator::class.java)) {
            val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (call.arguments.size != 1 || call.nameAsString in setOf("register", "registerItem", "registerBlock")) continue
            val block = qualifiedField(call.getArgument(0))?.let { field -> holders[field]?.takeIf { it.registry == "BLOCK" }?.let { field to it } } ?: continue
            val helper = runCatching { call.resolve().toAst().orElse(null) as? MethodDeclaration }.getOrNull() ?: continue
            if (!helper.isStatic || helper.parameters.size != 1) continue
            val parameter = helper.getParameter(0).nameAsString
            val registration = (helper.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: continue
            if (registration.nameAsString != "register" || registration.arguments.size != 2) continue
            val (registry, namespace) = registration.scope.orElse(null)?.let(::qualifiedField)?.let { registers[it] } ?: continue
            val name = registration.getArgument(0)
            val path = name is MethodCallExpr && name.nameAsString == "getPath" && name.arguments.isEmpty() &&
                (name.scope.orElse(null) as? MethodCallExpr)?.let { id -> id.nameAsString == "getId" && id.arguments.isEmpty() &&
                    (id.scope.orElse(null) as? NameExpr)?.nameAsString == parameter } == true
            if (!path || registry != "ITEM") continue
            val factory = ((registration.getArgument(1) as? LambdaExpr)?.body as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression
            val wraps = blockItemOperand(factory)?.let { (it.scope.orElse(null) as? NameExpr)?.nameAsString == parameter } == true
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: continue
            holders["$owner.${variable.nameAsString}"] = Holder("ITEM", "$namespace:${block.second.id.substringAfter(':')}", factory,
                if (wraps) block.first else null)
        }
        // Block helpers `static .. h(String name, Supplier<..> s, ...) { var ret = BLOCKS.register(name, s);
        // ITEMS.register(name, () -> new BlockItem(ret.get(), ...)); return ret; }` called as `X = h("literal", ...)`:
        // the block is BLOCKS' namespace:name and its block item ITEMS' namespace:name.
        for (unit in units) for (variable in unit.findAll(VariableDeclarator::class.java)) {
            val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            // A direct `REGISTER.register(...)` was bound above; a helper may carry the same name.
            if (call.arguments.size < 2 || call.scope.orElse(null)?.let(::qualifiedField)?.let { it in registers } == true) continue
            val name = stringValue(call.getArgument(0)) ?: continue
            // A constructor reference argument often defeats overload resolution; an unqualified call then binds
            // the enclosing class's unique static method of that name and arity.
            val helper = runCatching { call.resolve().toAst().orElse(null) as? MethodDeclaration }.getOrNull()
                ?: call.takeIf { it.scope.isEmpty }?.let { _ ->
                    variable.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.getMethodsByName(call.nameAsString)
                        ?.singleOrNull { it.isStatic && it.parameters.size == call.arguments.size }
                } ?: continue
            if (!helper.isStatic || helper.parameters.size != call.arguments.size) continue
            val nameParameter = helper.getParameter(0).nameAsString
            val statements = helper.body.orElse(null)?.statements ?: continue
            val declared = ((statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? VariableDeclarationExpr)
                ?.variables?.singleOrNull() ?: continue
            val blockRegistration = declared.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (blockRegistration.nameAsString != "register" || blockRegistration.arguments.size != 2 ||
                (blockRegistration.getArgument(0) as? NameExpr)?.nameAsString != nameParameter) continue
            val (blockRegistry, blockNamespace) = blockRegistration.scope.orElse(null)?.let(::qualifiedField)?.let { registers[it] } ?: continue
            val returned = (statements.lastOrNull() as? ReturnStmt)?.expression?.orElse(null) as? NameExpr
            if (blockRegistry != "BLOCK" || returned?.nameAsString != declared.nameAsString) continue
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: continue
            val field = "$owner.${variable.nameAsString}"
            holders[field] = Holder("BLOCK", "$blockNamespace:$name", null)
            for (statement in statements.drop(1).dropLast(1)) {
                val itemRegistration = (statement as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr ?: continue
                if (itemRegistration.nameAsString != "register" || itemRegistration.arguments.size != 2 ||
                    (itemRegistration.getArgument(0) as? NameExpr)?.nameAsString != nameParameter) continue
                val (itemRegistry, itemNamespace) = itemRegistration.scope.orElse(null)?.let(::qualifiedField)?.let { registers[it] } ?: continue
                if (itemRegistry != "ITEM") continue
                val factory = ((itemRegistration.getArgument(1) as? LambdaExpr)?.body as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression
                val wraps = blockItemOperand(factory)?.let { (it.scope.orElse(null) as? NameExpr)?.nameAsString == declared.nameAsString } == true
                if (wraps) holders["$field#item"] = Holder("ITEM", "$itemNamespace:$name", factory, field)
            }
        }
    }

    /** The `block.get()` operand of `new BlockItem(block.get(), ...)` / `new ItemNameBlockItem(...)`. */
    private fun blockItemOperand(factory: Expression?): MethodCallExpr? {
        val creation = factory as? ObjectCreationExpr ?: return null
        if (creation.arguments.isEmpty() || runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() !in
            setOf("net.minecraft.world.item.BlockItem", "net.minecraft.world.item.ItemNameBlockItem")) return null
        return (creation.getArgument(0) as? MethodCallExpr)?.takeIf { it.nameAsString == "get" && it.arguments.isEmpty() }
    }

    /** The registry id of an ItemLike operand of the 1.21.1 repair ingredient. */
    private fun itemId(expression: Expression, where: Any): String {
        if (expression is FieldAccessExpr || expression is NameExpr) {
            val field = qualifiedField(expression)
            if (field != null && field.startsWith("net.minecraft.world.item.Items.")) {
                return vanilla[field.substringAfterLast('.')] ?: throw IllegalArgumentException("Vanilla repair item has no pinned 1.21.1/26.1.2 id: $expression ($where)")
            }
            // Ingredient.of(ItemLike) reads Block#asItem: the one block item both versions' Items register for it.
            if (field != null && field.startsWith("net.minecraft.world.level.block.Blocks.")) {
                return vanillaBlocks[field.substringAfterLast('.')] ?: throw IllegalArgumentException("Vanilla repair block has no pinned block item: $expression ($where)")
            }
        }
        // A builder-registered entry used as an ItemLike or through `asItem()` (Registrate ItemEntry#asItem is #get).
        val entry = when {
            expression is FieldAccessExpr || expression is NameExpr -> qualifiedField(expression)
            expression is MethodCallExpr && expression.nameAsString == "asItem" && expression.arguments.isEmpty() -> expression.scope.orElse(null)?.let(::qualifiedField)
            else -> null
        }?.let { field -> holders[field]?.takeIf { it.builder }?.let { field to it } }
        if (entry != null) {
            builderChecks[entry.first] = entry.second.id
            return entry.second.id
        }
        val call = expression as? MethodCallExpr
        if (call != null && call.nameAsString == "get" && call.arguments.isEmpty()) {
            val holder = call.scope.orElse(null)?.let(::qualifiedField)?.let { holders[it] }
                ?: throw IllegalArgumentException("Repair item holder has no literal source registration: $expression ($where)")
            if (holder.registry == "ITEM") return holder.id.also { if (holder.builder) builderChecks[call.scope.orElse(null)?.let(::qualifiedField)!!] = it }
            // A block's item is the BlockItem registered for it (Block#asItem); require exactly one such registration.
            val blockField = call.scope.orElse(null)?.let(::qualifiedField)
            val blockItems = holders.values.filter { it.registry == "ITEM" && it.block != null && it.block == blockField }
            require(blockItems.size == 1) { "Repair block has no unique source block item registration: $expression ($where)" }
            return blockItems.single().id
        }
        throw IllegalArgumentException("Repair item has no statically known registry id: $expression ($where)")
    }

    /**
     * The registry id of the item [creation] builds, when [creation] is the whole factory body of exactly one literal item
     * registration (`ITEMS.register` or a proven `REGISTRATE.item` factory). Builder-owned assets also bind the id at runtime.
     */
    internal fun registeredItemId(creation: Expression): String? {
        val entry = holders.entries.singleOrNull { it.value.registry == "ITEM" && it.value.factory === creation } ?: return null
        if (entry.value.builder) builderChecks[entry.key] = entry.value.id
        return entry.value.id
    }

    /** The 26.1.2 repair tag expression for a 1.21.1 repair ingredient expression (also used by Neo2612ArmorMaterials). */
    internal fun repairTag(ingredient: Expression, name: String, where: Any): String {
        val value = if (ingredient is EnclosedExpr) ingredient.inner else ingredient
        val path = "modporter/repair/$name"
        fun generated(ids: List<String>): String {
            require(tags.put(path, ids) == null) { "Repair tag name collides: $path" }
            return "net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.Identifier.fromNamespaceAndPath(\"$modId\", \"$path\"))"
        }
        if (value is FieldAccessExpr && value.nameAsString == "EMPTY" && qualifiedField(value) == "net.minecraft.world.item.crafting.Ingredient.EMPTY") {
            // Ingredient.EMPTY#test(stack) is stack.isEmpty(): no repair stack ever matched.
            return generated(emptyList())
        }
        val call = value as? MethodCallExpr
        require(call != null && call.nameAsString == "of" && call.arguments.isNotEmpty() &&
            runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.world.item.crafting.Ingredient") {
            "Repair ingredient is neither a tag, an item set nor empty: $ingredient ($where)"
        }
        val single = call.arguments.singleOrNull()
        val type = single?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
        if (type != null && type.startsWith("net.minecraft.tags.TagKey<")) {
            require(single is FieldAccessExpr || single is NameExpr) { "Repair tag needs a constant tag key: $ingredient ($where)" }
            return single.toString()
        }
        return generated(call.arguments.map { itemId(it, where) }.distinct())
    }

    private fun repairExpression(supplier: Expression, where: Any): Expression {
        val lambda = supplier as? LambdaExpr
        require(lambda != null && lambda.parameters.isEmpty()) { "Repair ingredient supplier needs an explicit lambda: $supplier ($where)" }
        return when (val body = lambda.body) {
            is com.github.javaparser.ast.stmt.ExpressionStmt -> body.expression
            is com.github.javaparser.ast.stmt.BlockStmt -> ((body.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null))
                ?: throw IllegalArgumentException("Repair ingredient supplier needs a single return: $supplier ($where)")
            else -> throw IllegalArgumentException("Repair ingredient supplier needs a single return: $supplier ($where)")
        }
    }

    private fun simpleTiers() {

        for (unit in units) for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "SimpleTier" }) {
            if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != "net.neoforged.neoforge.common.SimpleTier") continue
            require(creation.arguments.size == 6 && creation.anonymousClassBody.isEmpty) { "SimpleTier construction shape has no ToolMaterial contract: $creation" }
            val variable = creation.parentNode.orElse(null) as? VariableDeclarator
            val field = variable?.parentNode?.orElse(null) as? FieldDeclaration
            require(variable != null && field != null && field.isStatic && field.isFinal) {
                "SimpleTier needs a static final field to name its repair tag: $creation"
            }
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().nameAsString
            materialOperands["$owner.${variable.nameAsString}"] = creation.arguments.take(5).map { it.clone() }
            // A read of the field anywhere (another variable of the same name is not one).
            materialUses["$owner.${variable.nameAsString}"] = {
                units.any { other -> (other.findAll(NameExpr::class.java) + other.findAll(FieldAccessExpr::class.java)).any { use ->
                    (if (use is NameExpr) use.nameAsString else (use as FieldAccessExpr).nameAsString) == variable.nameAsString &&
                        runCatching { (if (use is NameExpr) use.resolve() else (use as FieldAccessExpr).resolve()).takeIf { it.isField }?.asField()?.toAst()?.orElse(null) }
                            .getOrDefault(variable).let { it == null || it === variable || it === field }
                } }
            }
            val tag = repairTag(repairExpression(creation.getArgument(5), creation), "${owner.lowercase()}/${variable.nameAsString.lowercase()}", creation)

            add(unit) {
                val material = ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.item.ToolMaterial"),
                    com.github.javaparser.ast.NodeList(creation.arguments.take(5).map { it.clone() } + StaticJavaParser.parseExpression<Expression>(tag)))
                creation.replace(material)
            }
        }
        for (unit in units) for (type in unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).filter { it.nameAsString == "SimpleTier" }) {
            if (type.parentNode.orElse(null) is ObjectCreationExpr) continue
            require(runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() != "net.neoforged.neoforge.common.SimpleTier") {
                "SimpleTier type has no 26.1.2 class: ${type.parentNode.orElse(type)}"
            }
        }
        for (unit in units) {
            val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.neoforged.neoforge.common.SimpleTier" }.toList()
            require(imports.size <= 1) { "SimpleTier import is ambiguous: $imports" }
            imports.forEach { imported -> add(unit) { imported.remove() } }
        }
    }

    /**
     * `private [static] StatelessTier cache;` that only ever holds `new StatelessTier()` and is only null-tested or
     * returned as a 1.21.1 Tier: every value it yields carries the same constant material, so the field can hold the
     * 26.1.2 ToolMaterial constant without any observable difference (no identity or class test reaches it).
     */
    private fun cachedMaterialField(reference: com.github.javaparser.ast.type.ClassOrInterfaceType, tier: String): Boolean {
        val variable = reference.parentNode.orElse(null) as? VariableDeclarator ?: return false
        val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: return false
        if (!field.isPrivate || field.variables.size != 1) return false
        fun creation(value: Expression?) = value is ObjectCreationExpr && materialCreation(value) &&
            runCatching { value.type.resolve().asReferenceType().qualifiedName }.getOrNull() == tier
        if (variable.initializer.isPresent && !creation(variable.initializer.get())) return false
        val owner = field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val root = generateSequence(owner as com.github.javaparser.ast.Node) { it.parentNode.orElse(null) }.last()
        val name = variable.nameAsString
        val uses = root.findAll(NameExpr::class.java).filter { it.nameAsString == name } +
            root.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == name }
        return uses.all { use ->
            val declaration = runCatching { if (use is NameExpr) use.resolve() else (use as FieldAccessExpr).resolve() }.getOrNull() ?: return@all false
            val ast = if (declaration.isField) declaration.asField().toAst().orElse(null) else null
            // Another variable of the same name is not a use of this field.
            if (ast !== field && ast !== variable) return@all true
            when (val parent = use.parentNode.orElse(null)) {
                is AssignExpr -> parent.target === use && parent.operator == AssignExpr.Operator.ASSIGN && creation(parent.value)
                is BinaryExpr -> parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
                    (parent.left is NullLiteralExpr || parent.right is NullLiteralExpr)
                is ReturnStmt -> parent.findAncestor(MethodDeclaration::class.java).map { method ->
                    runCatching { method.type.resolve().describe() }.getOrNull() == "net.minecraft.world.item.Tier" }.orElse(false)
                else -> false
            }
        }
    }

    /** Anonymous `new Tier() { ... }` constants holding the 6 pure getters become 26.1.2 `new ToolMaterial(...)`. */
    private fun anonymousTiers() {
        val getterOrder = listOf(
            "getIncorrectBlocksForDrops",
            "getUses",
            "getSpeed",
            "getAttackDamageBonus",
            "getEnchantmentValue",
            "getRepairIngredient"
        )
        val getterSet = getterOrder.toSet()
        for (unit in units) for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val bodyMembers = creation.anonymousClassBody.orElse(null) ?: continue
            val typeName = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (typeName != "net.minecraft.world.item.Tier") continue
            require(creation.arguments.isEmpty()) { "Anonymous Tier construction cannot take arguments: $creation" }
            val variable = creation.parentNode.orElse(null) as? VariableDeclarator
            val field = variable?.parentNode?.orElse(null) as? FieldDeclaration
            require(variable != null && field != null && field.isStatic && field.isFinal) {
                "Anonymous Tier needs a static final field to name its repair tag: $creation"
            }
            val methods = bodyMembers.filterIsInstance<MethodDeclaration>()
            require(methods.size == bodyMembers.size && bodyMembers.size == getterOrder.size &&
                methods.all { it.parameters.isEmpty() && it.nameAsString in getterSet }) {
                "Anonymous Tier must declare only the six 0-arg Tier getters: $creation"
            }
            val byName = methods.associateBy { it.nameAsString }
            require(byName.size == getterOrder.size) { "Anonymous Tier has duplicate getter declarations: $creation" }
            fun returnExpr(name: String): Expression {
                val method = byName.getValue(name)
                val body = method.body.orElse(null)
                    ?: throw IllegalArgumentException("Anonymous Tier getter $name has no body: $creation")
                var expr = (body.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                    ?: throw IllegalArgumentException("Anonymous Tier getter $name must be a single return statement: $creation")
                while (expr is EnclosedExpr) expr = expr.inner
                require(expr.findAll(ThisExpr::class.java).isEmpty() && expr.findAll(SuperExpr::class.java).isEmpty()) {
                    "Anonymous Tier getter $name references this or super: $creation"
                }
                return expr
            }
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().nameAsString
            val operands = getterOrder.dropLast(1).map { returnExpr(it).clone() }
            materialOperands["$owner.${variable.nameAsString}"] = operands
            materialUses["$owner.${variable.nameAsString}"] = {
                units.any { other -> (other.findAll(NameExpr::class.java) + other.findAll(FieldAccessExpr::class.java)).any { use ->
                    (if (use is NameExpr) use.nameAsString else (use as FieldAccessExpr).nameAsString) == variable.nameAsString &&
                        runCatching { (if (use is NameExpr) use.resolve() else (use as FieldAccessExpr).resolve()).takeIf { it.isField }?.asField()?.toAst()?.orElse(null) }
                            .getOrDefault(variable).let { it == null || it === variable || it === field }
                } }
            }
            val tag = repairTag(returnExpr("getRepairIngredient"), "${owner.lowercase()}/${variable.nameAsString.lowercase()}", creation)
            add(unit) {
                val material = ObjectCreationExpr(
                    null,
                    StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.item.ToolMaterial"),
                    com.github.javaparser.ast.NodeList(operands.map { it.clone() } + StaticJavaParser.parseExpression<Expression>(tag))
                )
                creation.replace(material)
            }
        }
    }

    /**
     * Source classes implementing Tier:
     * - Stateless classes (every getter returns an instance-independent expression) become a shared `MODPORTER_MATERIAL`.
     * - Standalone stateful value classes (no superclass/subclass, implementing all 6 Tier getters, and never used where
     *   a 1.21.1 Tier is expected) drop `implements Tier` and expose `asToolMaterial(TagKey<Item> repairItems)`.
     */
    private fun tierClasses() {
        val tierQname = "net.minecraft.world.item.Tier"
        val getters = listOf("getIncorrectBlocksForDrops", "getUses", "getSpeed", "getAttackDamageBonus", "getEnchantmentValue", "getRepairIngredient")
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val tier = type.implementedTypes.singleOrNull { it.nameAsString == "Tier" && runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == tierQname } ?: continue
            val isStateless = !type.isInterface && !type.isAbstract && type.extendedTypes.isEmpty() && type.implementedTypes.size == 1 && type.fields.isEmpty() &&
                type.constructors.all { it.parameters.isEmpty() && it.body.statements.isEmpty() } && (type.isStatic || type.isTopLevelType)
            if (!isStateless) {
                val qualified = type.fullyQualifiedName.orElse(null)
                val otherImplementsTier = type.implementedTypes.any { other ->
                    other !== tier && runCatching {
                        val ref = other.resolve().asReferenceType()
                        ref.qualifiedName == tierQname || ref.allAncestors.any { it.qualifiedName == tierQname }
                    }.getOrDefault(true)
                }
                val getterMethods = getters.mapNotNull { name ->
                    type.methods.singleOrNull { it.nameAsString == name && it.parameters.isEmpty() && it.body.isPresent && !it.isStatic }
                }
                val canStandalone = qualified != null && !type.isInterface && !type.isAbstract &&
                    type.extendedTypes.isEmpty() && (type.isStatic || type.isTopLevelType) &&
                    !otherImplementsTier && getterMethods.size == getters.size &&
                    !hasSubclassOrTierConsumer(qualified, type.nameAsString, tierQname)
                require(canStandalone) {
                    "Tier implementation has state or inheritance without a ToolMaterial contract: ${type.nameAsString}"
                }
                add(unit) {
                    type.implementedTypes.removeIf { it === tier || it.nameAsString in setOf("Tier", "ToolMaterial") }
                    getterMethods.forEach { method ->
                        method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                    }
                    if (type.methods.none { it.nameAsString == "asToolMaterial" && it.parameters.size == 1 }) {
                        type.addMember(StaticJavaParser.parseBodyDeclaration(
                            "public net.minecraft.world.item.ToolMaterial asToolMaterial(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> repairItems) { " +
                                "return new net.minecraft.world.item.ToolMaterial(this.getIncorrectBlocksForDrops(), this.getUses(), this.getSpeed(), this.getAttackDamageBonus(), this.getEnchantmentValue(), repairItems); }"
                        ))
                    }
                    for ((fqn, simple) in listOf(tierQname to "Tier", "net.minecraft.world.item.ToolMaterial" to "ToolMaterial")) {
                        val stillUsed = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { it.nameAsString == simple && it.scope.isEmpty } ||
                            unit.findAll(NameExpr::class.java).any { it.nameAsString == simple } ||
                            unit.findAll(FieldAccessExpr::class.java).any { it.nameAsString == simple }
                        if (!stillUsed) {
                            unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
                        }
                    }
                }
                continue
            }
            val bodies = getters.associateWith { name ->
                val method = type.methods.singleOrNull { it.nameAsString == name && it.parameters.isEmpty() }
                    ?: throw IllegalArgumentException("Tier implementation lacks $name: ${type.nameAsString}")
                val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                require(returned != null && returned.findAll(ThisExpr::class.java).isEmpty() && returned.findAll(SuperExpr::class.java).isEmpty() &&
                    returned.findAll(MethodCallExpr::class.java).none { it.scope.isEmpty }) {
                    "Tier getter depends on instance state: ${type.nameAsString}#$name"
                }
                returned
            }
            require(type.methods.all { it.nameAsString in getters || it.isStatic }) { "Tier implementation has behaviour beyond its material: ${type.nameAsString}" }
            val qualified = type.fullyQualifiedName.orElseThrow()
            statelessTiers[qualified] = type
            materialOperands[qualified] = getters.take(5).map { bodies.getValue(it).clone() }
            materialUses[qualified] = { units.any { other -> other.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString == type.nameAsString &&
                runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull().let { name -> name == null || name == qualified } } } }
            val tag = repairTag(bodies.getValue("getRepairIngredient"), type.nameAsString.lowercase(), type)
            add(unit) {
                type.implementedTypes.clear()
                type.methods.forEach { method -> method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") } }
                val operands = listOf("getIncorrectBlocksForDrops", "getUses", "getSpeed", "getAttackDamageBonus", "getEnchantmentValue")
                    .joinToString(", ") { bodies.getValue(it).toString() }
                type.addMember(StaticJavaParser.parseBodyDeclaration(
                    "static final net.minecraft.world.item.ToolMaterial MODPORTER_MATERIAL = new net.minecraft.world.item.ToolMaterial($operands, $tag);"))
            }
        }
        if (statelessTiers.isEmpty()) return
        val names = statelessTiers.values.map { it.nameAsString }.toSet()
        for (unit in units) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString in names }) {
                val qualified = creation.type.resolve().asReferenceType().qualifiedName
                val type = statelessTiers[qualified] ?: continue
                require(creation.arguments.isEmpty() && creation.anonymousClassBody.isEmpty) { "Tier construction needs explicit material transport: $creation" }
                add(unit) { creation.replace(FieldAccessExpr(StaticJavaParser.parseExpression(type.nameAsString), "MODPORTER_MATERIAL")) }
            }
            for (reference in unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).filter { it.nameAsString in names }) {
                if (reference.parentNode.orElse(null) is ObjectCreationExpr) continue
                val qualified = runCatching { reference.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (qualified !in statelessTiers) continue
                require(cachedMaterialField(reference, qualified!!)) {
                    "Tier implementation type escapes its material constant: ${reference.parentNode.orElse(reference)}"
                }
                add(unit) { reference.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.item.ToolMaterial")) }
            }
        }
    }

    /** True if [qualified] has any project subclass, anonymous subclass, or expression used where [tierQname] is expected. */
    private fun hasSubclassOrTierConsumer(qualified: String, simpleName: String, tierQname: String): Boolean {
        for (other in units) {
            if (other.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
                    cls.extendedTypes.any { ext -> runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull() == qualified }
                }) return true
            for (creation in other.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == simpleName }) {
                val created = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return true
                if (created != qualified) continue
                if (creation.anonymousClassBody.isPresent) return true
                if (expectsTierContext(creation, tierQname, includeContained = true)) return true
            }
            val exprs = other.findAll(NameExpr::class.java) +
                other.findAll(FieldAccessExpr::class.java) +
                other.findAll(MethodCallExpr::class.java) +
                other.findAll(CastExpr::class.java) +
                other.findAll(ArrayAccessExpr::class.java) +
                other.findAll(ThisExpr::class.java)
            for (expr in exprs) {
                val p = expr.parentNode.orElse(null)
                if (p is FieldAccessExpr && p.scope === expr) {
                    val parentStatic = runCatching { p.resolve().let { (it.isField && it.asField().isStatic) || it.isEnumConstant } }.getOrDefault(false)
                    if (parentStatic) continue
                }
                val desc = runCatching { expr.calculateResolvedType().describe() }.getOrNull() ?: continue
                if (desc != qualified) continue
                if (expectsTierContext(expr, tierQname, includeContained = true)) return true
            }
        }
        return false
    }

    private fun expectsTierContext(node: Expression, tierQname: String, includeContained: Boolean = false): Boolean {
        fun matchesTier(desc: String?): Boolean = desc != null && (desc == tierQname || (includeContained && tierQname in desc))
        var current: com.github.javaparser.ast.Node = node
        while (true) {
            val p = current.parentNode.orElse(null) ?: return false
            when {
                p is EnclosedExpr -> current = p
                p is ConditionalExpr && (p.thenExpr === current || p.elseExpr === current) -> current = p
                p is MethodCallExpr -> {
                    val idx = p.arguments.indexOfFirst { it === current }
                    if (idx < 0) return false
                    val resolved = runCatching { p.resolve() }.getOrNull() ?: return includeContained
                    val paramIdx = if (resolved.numberOfParams > 0 && idx >= resolved.numberOfParams && resolved.getParam(resolved.numberOfParams - 1).isVariadic)
                        resolved.numberOfParams - 1 else idx
                    if (paramIdx >= resolved.numberOfParams) return false
                    val type = resolved.getParam(paramIdx).type
                    val desc = if (resolved.getParam(paramIdx).isVariadic && idx >= resolved.numberOfParams - 1 && type.isArray)
                        runCatching { type.asArrayType().componentType.describe() }.getOrNull()
                    else runCatching { type.describe() }.getOrNull()
                    return matchesTier(desc)
                }
                p is ObjectCreationExpr -> {
                    val idx = p.arguments.indexOfFirst { it === current }
                    if (idx < 0) return false
                    val resolved = runCatching { p.resolve() }.getOrNull() ?: return includeContained
                    val paramIdx = if (resolved.numberOfParams > 0 && idx >= resolved.numberOfParams && resolved.getParam(resolved.numberOfParams - 1).isVariadic)
                        resolved.numberOfParams - 1 else idx
                    if (paramIdx >= resolved.numberOfParams) return false
                    val type = resolved.getParam(paramIdx).type
                    val desc = if (resolved.getParam(paramIdx).isVariadic && idx >= resolved.numberOfParams - 1 && type.isArray)
                        runCatching { type.asArrayType().componentType.describe() }.getOrNull()
                    else runCatching { type.describe() }.getOrNull()
                    return matchesTier(desc)
                }
                p is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt -> {
                    val idx = p.arguments.indexOfFirst { it === current }
                    if (idx < 0) return false
                    val resolved = runCatching { p.resolve() }.getOrNull() ?: return includeContained
                    val paramIdx = if (resolved.numberOfParams > 0 && idx >= resolved.numberOfParams && resolved.getParam(resolved.numberOfParams - 1).isVariadic)
                        resolved.numberOfParams - 1 else idx
                    if (paramIdx >= resolved.numberOfParams) return false
                    val type = resolved.getParam(paramIdx).type
                    val desc = if (resolved.getParam(paramIdx).isVariadic && idx >= resolved.numberOfParams - 1 && type.isArray)
                        runCatching { type.asArrayType().componentType.describe() }.getOrNull()
                    else runCatching { type.describe() }.getOrNull()
                    return matchesTier(desc)
                }
                p is VariableDeclarator -> {
                    if (p.initializer.orElse(null) !== current || "Tier" !in p.type.toString()) return false
                    return matchesTier(runCatching { p.type.resolve().describe() }.getOrNull())
                }
                p is AssignExpr -> {
                    if (p.value !== current) return false
                    return matchesTier(runCatching { p.target.calculateResolvedType().describe() }.getOrNull())
                }
                p is CastExpr -> {
                    if ("Tier" !in p.type.toString()) return false
                    return matchesTier(runCatching { p.type.resolve().describe() }.getOrNull())
                }
                p is InstanceOfExpr -> {
                    return "Tier" in p.type.toString() && matchesTier(runCatching { p.type.resolve().describe() }.getOrNull())
                }
                p is ArrayInitializerExpr -> {
                    val grand = p.parentNode.orElse(null)
                    val arrayType = when (grand) {
                        is ArrayCreationExpr -> runCatching { grand.elementType.resolve().describe() }.getOrNull()
                        is VariableDeclarator -> runCatching { grand.type.resolve().takeIf { it.isArray }?.asArrayType()?.componentType?.describe() }.getOrNull()
                        else -> null
                    }
                    return matchesTier(arrayType)
                }
                p is LambdaExpr -> {
                    val type = runCatching { p.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
                    val sam = type.typeDeclaration.orElse(null)?.declaredMethods?.singleOrNull { it.isAbstract } ?: return false
                    return matchesTier(runCatching { sam.returnType.describe() }.getOrNull())
                }
                p is ReturnStmt -> {
                    if (p.expression.orElse(null) !== current) return false
                    val ownerLambda = p.findAncestor(LambdaExpr::class.java).orElse(null)
                    val ownerMethod = p.findAncestor(MethodDeclaration::class.java).orElse(null)
                    return if (ownerLambda != null && (ownerMethod == null || ownerLambda.isAncestorOf(ownerMethod).not() && ownerMethod.isAncestorOf(ownerLambda))) {
                        val type = runCatching { ownerLambda.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
                        val sam = type.typeDeclaration.orElse(null)?.declaredMethods?.singleOrNull { it.isAbstract } ?: return false
                        matchesTier(runCatching { sam.returnType.describe() }.getOrNull())
                    } else if (ownerMethod != null) {
                        if ("Tier" !in ownerMethod.type.toString()) return false
                        matchesTier(runCatching { ownerMethod.type.resolve().describe() }.getOrNull())
                    } else false
                }
                else -> return false
            }
        }
    }

    /** Source enums implementing Tier: each constant builds its 26.1.2 ToolMaterial exposed via asToolMaterial(). */
    private fun tierEnums() {
        val tierQname = "net.minecraft.world.item.Tier"
        val supplierQname = "java.util.function.Supplier"
        val ingredientQname = "net.minecraft.world.item.crafting.Ingredient"
        val getterNames = listOf("getIncorrectBlocksForDrops", "getUses", "getSpeed", "getAttackDamageBonus", "getEnchantmentValue", "getRepairIngredient")
        fun unwrap(expr: Expression): Expression = if (expr is EnclosedExpr) unwrap(expr.inner) else expr
        fun isIndependent(expr: Expression): Boolean =
            expr.findAll(ThisExpr::class.java).isEmpty() && expr.findAll(SuperExpr::class.java).isEmpty() &&
                expr.findAll(MethodCallExpr::class.java).none { it.scope.isEmpty }
        fun fieldReadName(expr: Expression): String? = when (val e = unwrap(expr)) {
            is NameExpr -> e.nameAsString
            is FieldAccessExpr -> if (e.scope is ThisExpr) e.nameAsString else null
            else -> null
        }

        for (unit in units) for (type in unit.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java)) {
            val tierType = type.implementedTypes.singleOrNull {
                it.nameAsString == "Tier" && runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == tierQname
            } ?: continue
            val qualified = type.fullyQualifiedName.orElse(null) ?: continue
            if (qualified in handledEnums) continue
            require(type.entries.isNotEmpty() && type.entries.all { it.classBody.isEmpty() }) {
                "Enum Tier with empty constants or per-constant overrides has no ToolMaterial contract: $qualified"
            }

            // Fail closed if any code invokes getRepairIngredient() on this enum or takes Enum::getRepairIngredient.
            for (other in units) {
                for (call in other.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getRepairIngredient" && it.arguments.isEmpty() }) {
                    val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                    val receiverType = call.scope.orElse(null)?.let { s -> runCatching { s.calculateResolvedType().describe() }.getOrNull() }
                    require(owner != qualified && receiverType != qualified) {
                        "Enum Tier call to removed getRepairIngredient() has no 26.1.2 Ingredient: $call"
                    }
                }
                for (ref in other.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "getRepairIngredient" }) {
                    val owner = runCatching { ref.resolve().declaringType().qualifiedName }.getOrNull()
                    val scopeName = (ref.scope as? TypeExpr)?.type?.let { t -> runCatching { t.resolve().describe() }.getOrNull() }
                        ?: runCatching { ref.scope.calculateResolvedType().describe() }.getOrNull()
                    require(owner != qualified && scopeName != qualified) {
                        "Enum Tier reference to removed getRepairIngredient() has no 26.1.2 Ingredient: $ref"
                    }
                }
            }

            val getters = getterNames.associateWith { name ->
                type.methods.singleOrNull { it.nameAsString == name && it.parameters.isEmpty() }
                    ?: throw IllegalArgumentException("Enum Tier implementation lacks $name: $qualified")
            }
            val returns = getters.mapValues { (name, method) ->
                (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                    ?: throw IllegalArgumentException("Enum Tier getter needs a single return: $qualified#$name")
            }

            // Map each constructor's top-level `this.f = param` / `f = param` assignments.
            data class CtorInfo(
                val ctor: com.github.javaparser.ast.body.ConstructorDeclaration,
                val fieldToParam: Map<String, Int>,
                val fieldToAssignStmt: Map<String, com.github.javaparser.ast.stmt.Statement>
            )
            val ctorInfos = type.constructors.map { ctor ->
                val stmts = ctor.body.statements
                val first = stmts.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                require(first == null || !first.isThis) {
                    "Delegating enum Tier constructor is not supported: $qualified($ctor)"
                }
                val paramNames = ctor.parameters.map { it.nameAsString }
                val fieldToParam = linkedMapOf<String, Int>()
                val fieldToAssignStmt = linkedMapOf<String, com.github.javaparser.ast.stmt.Statement>()
                for (stmt in stmts) {
                    val assign = (stmt as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? AssignExpr ?: continue
                    if (assign.operator != AssignExpr.Operator.ASSIGN) continue
                    val targetField = fieldReadName(assign.target) ?: continue
                    val paramName = when (val rhs = unwrap(assign.value)) {
                        is NameExpr -> rhs.nameAsString
                        is MethodCallExpr -> if (rhs.nameAsString == "memoize" && rhs.arguments.size == 1) {
                            when (val arg = rhs.getArgument(0)) {
                                is MethodReferenceExpr -> if (arg.identifier == "get") (arg.scope as? NameExpr)?.nameAsString else null
                                is LambdaExpr -> (arg.body as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression?.let { ex ->
                                    (ex as? MethodCallExpr)?.takeIf { it.nameAsString == "get" }?.scope?.orElse(null)?.let { s -> (s as? NameExpr)?.nameAsString }
                                }
                                else -> null
                            }
                        } else null
                        else -> null
                    } ?: continue
                    val idx = paramNames.indexOf(paramName)
                    if (idx >= 0) {
                        fieldToParam[targetField] = idx
                        fieldToAssignStmt[targetField] = stmt
                    }
                }
                CtorInfo(ctor, fieldToParam, fieldToAssignStmt)
            }
            fun ctorForEntry(entry: com.github.javaparser.ast.body.EnumConstantDeclaration): CtorInfo {
                val matching = ctorInfos.filter { it.ctor.parameters.size == entry.arguments.size }
                return matching.singleOrNull()
                    ?: throw IllegalArgumentException("Enum Tier entry cannot bind constructor unambiguously: $qualified.${entry.nameAsString}")
            }

            // Resolve repair strategy: Mode A (Supplier<Ingredient> field), Mode B (Ingredient field), or Mode C (constant).
            val repairReturn = unwrap(returns.getValue("getRepairIngredient"))
            var repairMode = "CONSTANT"
            var repairFieldName: String? = null
            if (repairReturn is MethodCallExpr && repairReturn.nameAsString == "get" && repairReturn.arguments.isEmpty()) {
                val rf = repairReturn.scope.orElse(null)?.let(::fieldReadName)
                if (rf != null && ctorInfos.isNotEmpty() && ctorInfos.all { rf in it.fieldToParam }) {
                    val paramTypesOk = ctorInfos.all { info ->
                        val pType = runCatching { info.ctor.getParameter(info.fieldToParam.getValue(rf)).type.resolve().describe() }.getOrNull()
                        pType != null && (pType == supplierQname || pType.startsWith("$supplierQname<"))
                    }
                    if (paramTypesOk) {
                        repairMode = "SUPPLIER"
                        repairFieldName = rf
                    }
                }
            } else {
                val rf = fieldReadName(repairReturn)
                if (rf != null && ctorInfos.isNotEmpty() && ctorInfos.all { rf in it.fieldToParam }) {
                    val paramTypesOk = ctorInfos.all { info ->
                        val pType = runCatching { info.ctor.getParameter(info.fieldToParam.getValue(rf)).type.resolve().describe() }.getOrNull()
                        pType == ingredientQname
                    }
                    if (paramTypesOk) {
                        repairMode = "INGREDIENT"
                        repairFieldName = rf
                    }
                }
            }
            if (repairMode == "CONSTANT") {
                require(isIndependent(repairReturn)) {
                    "Enum Tier repair getter depends on state without a direct parameter field: $qualified#getRepairIngredient"
                }
            } else {
                val rf = repairFieldName!!
                val allowedNodes = ctorInfos.mapNotNull { it.fieldToAssignStmt[rf] }.toSet() + getters.getValue("getRepairIngredient")
                val extraRef = type.findAll(NameExpr::class.java).any { n ->
                    n.nameAsString == rf && allowedNodes.none { node -> n.findAncestor(node.javaClass).orElse(null) === node || n === node } &&
                        runCatching { n.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName }.getOrNull().let { it == null || it == qualified }
                } || type.findAll(FieldAccessExpr::class.java).any { f ->
                    f.nameAsString == rf && allowedNodes.none { node -> f.findAncestor(node.javaClass).orElse(null) === node } &&
                        runCatching { f.resolve().takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName }.getOrNull().let { it == null || it == qualified }
                }
                require(!extraRef) { "Enum Tier repair field $rf is used outside constructor and getRepairIngredient: $qualified" }
            }

            // Record material operands, uses, and repair tags for all enum constants.
            val constantRepairTag = if (repairMode == "CONSTANT") {
                repairTag(repairReturn, type.nameAsString.lowercase(), type)
            } else null
            val entryRepairTags = linkedMapOf<com.github.javaparser.ast.body.EnumConstantDeclaration, String>()
            val entryCtorInfos = linkedMapOf<com.github.javaparser.ast.body.EnumConstantDeclaration, CtorInfo>()

            for (entry in type.entries) {
                val info = ctorInfos.takeIf { it.isNotEmpty() }?.let { ctorForEntry(entry) }
                if (info != null) entryCtorInfos[entry] = info
                val operands5 = getterNames.take(5).map { gName ->
                    val ret = unwrap(returns.getValue(gName))
                    val fName = fieldReadName(ret)
                    if (fName != null && info != null && fName in info.fieldToParam) {
                        entry.getArgument(info.fieldToParam.getValue(fName)).clone()
                    } else {
                        require(isIndependent(ret)) {
                            "Enum Tier getter $gName depends on state without a direct parameter field: $qualified"
                        }
                        ret.clone()
                    }
                }
                val key = "$qualified.${entry.nameAsString}"
                materialOperands[key] = operands5
                materialUses[key] = {
                    units.any { other ->
                        other.findAll(FieldAccessExpr::class.java).any { use ->
                            use.nameAsString == entry.nameAsString &&
                                runCatching { use.resolve().let { it.isEnumConstant && it.type.describe() == qualified } }.getOrDefault(false)
                        } || (other === unit && unit.findAll(NameExpr::class.java).any { use ->
                            use.nameAsString == entry.nameAsString &&
                                runCatching { use.resolve().let { it.isEnumConstant && it.type.describe() == qualified } }.getOrDefault(false)
                        })
                    }
                }
                if (repairMode != "CONSTANT") {
                    val paramIdx = info!!.fieldToParam.getValue(repairFieldName!!)
                    val rawArg = entry.getArgument(paramIdx)
                    val ingredientExpr = if (repairMode == "SUPPLIER") repairExpression(rawArg, entry) else rawArg
                    entryRepairTags[entry] = repairTag(ingredientExpr, "${type.nameAsString.lowercase()}/${entry.nameAsString.lowercase()}", entry)
                }
            }

            enumTiers[qualified] = type
            val materialType = "net.minecraft.world.item.ToolMaterial"
            val tagKeyType = "net.minecraft.tags.TagKey<net.minecraft.world.item.Item>"

            add(unit) {
                type.implementedTypes.removeIf { it === tierType || it.nameAsString in setOf("Tier", "ToolMaterial") }
                for (gName in getterNames) {
                    getters.getValue(gName).annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                }
                if (repairMode != "CONSTANT") {
                    val rf = repairFieldName!!
                    for (entry in type.entries) {
                        val idx = entryCtorInfos.getValue(entry).fieldToParam.getValue(rf)
                        entry.setArgument(idx, StaticJavaParser.parseExpression(entryRepairTags.getValue(entry)))
                    }
                    for (info in ctorInfos) {
                        val idx = info.fieldToParam.getValue(rf)
                        info.ctor.getParameter(idx).setType(StaticJavaParser.parseType(tagKeyType))
                        info.fieldToAssignStmt.getValue(rf).remove()
                    }
                    for (field in type.fields.toList()) {
                        val varDecl = field.variables.singleOrNull { it.nameAsString == rf }
                        if (varDecl != null) {
                            field.remove()
                        } else {
                            field.variables.removeIf { it.nameAsString == rf }
                        }
                    }
                }
                getters.getValue("getRepairIngredient").remove()

                val firstCtorIdx = type.constructors.firstOrNull()?.let { type.members.indexOf(it) } ?: type.members.size
                type.members.add(firstCtorIdx, StaticJavaParser.parseBodyDeclaration("private final $materialType modporterMaterial;"))

                for (info in ctorInfos) {
                    val ctor = info.ctor
                    val ctorArgs5 = getterNames.take(5).map { gName ->
                        val ret = unwrap(returns.getValue(gName))
                        val fName = fieldReadName(ret)
                        if (fName != null && fName in info.fieldToParam) {
                            "this.$fName"
                        } else {
                            ret.toString()
                        }
                    }
                    val repairArgStr = if (repairMode == "CONSTANT") constantRepairTag!!
                    else ctor.getParameter(info.fieldToParam.getValue(repairFieldName!!)).nameAsString
                    ctor.body.addStatement(StaticJavaParser.parseStatement(
                        "this.modporterMaterial = new $materialType(${(ctorArgs5 + repairArgStr).joinToString(", ")});"))
                }
                if (ctorInfos.isEmpty()) {
                    val constantArgs5 = getterNames.take(5).map { unwrap(returns.getValue(it)).toString() }
                    val fieldDecl = StaticJavaParser.parseBodyDeclaration("private final $materialType modporterMaterial;")
                        .asFieldDeclaration()
                    fieldDecl.variables.single().setInitializer(
                        StaticJavaParser.parseExpression("new $materialType(${(constantArgs5 + constantRepairTag!!).joinToString(", ")})"))
                    type.members[firstCtorIdx] = fieldDecl
                }
                type.addMember(StaticJavaParser.parseBodyDeclaration("public $materialType asToolMaterial() { return this.modporterMaterial; }"))

                // Remove now-unused Tier / Supplier / Ingredient imports in this compilation unit.
                val removableImports = mapOf(
                    tierQname to "Tier",
                    ingredientQname to "Ingredient",
                    supplierQname to "Supplier"
                )
                for ((fqn, simple) in removableImports) {
                    val stillUsed = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
                        unit.findAll(NameExpr::class.java).any { it.nameAsString == simple } ||
                        unit.findAll(FieldAccessExpr::class.java).any { it.nameAsString == simple }
                    if (!stillUsed) {
                        unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
                    }
                }
            }
        }

        if (enumTiers.isEmpty()) return

        val enumSimpleNames = enumTiers.values.map { it.nameAsString }.toSet()
        val enumConstNames = enumTiers.values.flatMap { enumDecl -> enumDecl.entries.map { it.nameAsString } }.toSet()
        val enumFieldNames = units.flatMap { u ->
            u.findAll(FieldDeclaration::class.java).flatMap { field ->
                val typeStr = field.elementType.toString()
                if (enumSimpleNames.any { typeStr.contains(it) }) field.variables.map { it.nameAsString } else emptyList()
            }
        }.toSet()
        val enumMethodNames = units.flatMap { u ->
            u.findAll(MethodDeclaration::class.java).mapNotNull { method ->
                val typeStr = method.type.toString()
                if (enumSimpleNames.any { typeStr.contains(it) }) method.nameAsString else null
            }
        }.toSet() + setOf("valueOf", "values")
        val hasParameterizedEnumCarrier = units.any { u ->
            u.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { ct ->
                ct.typeArguments.isPresent && ct.typeArguments.get().any { arg ->
                    val s = arg.toString()
                    enumSimpleNames.any { s.contains(it) }
                }
            }
        }
        val unitsMentioningEnum = java.util.Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
        for (u in units) {
            val mentions = u.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { ct -> ct.nameAsString in enumSimpleNames } ||
                u.findAll(NameExpr::class.java).any { it.nameAsString in enumSimpleNames } ||
                u.findAll(FieldAccessExpr::class.java).any { it.nameAsString in enumSimpleNames } ||
                u.findAll(com.github.javaparser.ast.type.VarType::class.java).isNotEmpty() ||
                (enumFieldNames.isNotEmpty() && u.findAll(ClassOrInterfaceDeclaration::class.java).any { it.extendedTypes.isNonEmpty })
            if (mentions) unitsMentioningEnum.add(u)
        }

        fun mayExpectTierSyntactic(node: Expression): Boolean {
            var current: com.github.javaparser.ast.Node = node
            while (true) {
                val p = current.parentNode.orElse(null) ?: return false
                when {
                    p is EnclosedExpr -> current = p
                    p is ConditionalExpr && (p.thenExpr === current || p.elseExpr === current) -> current = p
                    p is MethodCallExpr -> return p.arguments.any { it === current }
                    p is ObjectCreationExpr -> return p.arguments.any { it === current }
                    p is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt -> return p.arguments.any { it === current }
                    p is VariableDeclarator -> return p.initializer.orElse(null) === current && "Tier" in p.type.toString()
                    p is AssignExpr -> return p.value === current
                    p is CastExpr -> return "Tier" in p.type.toString()
                    p is ArrayInitializerExpr -> return true
                    p is LambdaExpr -> return true
                    p is ReturnStmt -> {
                        if (p.expression.orElse(null) !== current) return false
                        val ownerLambda = p.findAncestor(LambdaExpr::class.java).orElse(null)
                        val ownerMethod = p.findAncestor(MethodDeclaration::class.java).orElse(null)
                        return if (ownerLambda != null && (ownerMethod == null || ownerMethod.isAncestorOf(ownerLambda))) {
                            true
                        } else ownerMethod != null && "Tier" in ownerMethod.type.toString()
                    }
                    else -> return false
                }
            }
        }

        fun expectsTier(node: Expression): Boolean {
            var current: com.github.javaparser.ast.Node = node
            while (true) {
                val p = current.parentNode.orElse(null) ?: return false
                when {
                    p is EnclosedExpr -> current = p
                    p is ConditionalExpr && (p.thenExpr === current || p.elseExpr === current) -> current = p
                    p is MethodCallExpr -> {
                        val idx = p.arguments.indexOfFirst { it === current }
                        if (idx < 0) return false
                        val resolved = runCatching { p.resolve() }.getOrNull() ?: return false
                        val paramIdx = if (resolved.numberOfParams > 0 && idx >= resolved.numberOfParams && resolved.getParam(resolved.numberOfParams - 1).isVariadic)
                            resolved.numberOfParams - 1 else idx
                        if (paramIdx >= resolved.numberOfParams) return false
                        val type = resolved.getParam(paramIdx).type
                        val desc = if (resolved.getParam(paramIdx).isVariadic && idx >= resolved.numberOfParams - 1 && type.isArray)
                            runCatching { type.asArrayType().componentType.describe() }.getOrNull()
                        else runCatching { type.describe() }.getOrNull()
                        return desc == tierQname
                    }
                    p is ObjectCreationExpr -> {
                        val idx = p.arguments.indexOfFirst { it === current }
                        if (idx < 0) return false
                        val resolved = runCatching { p.resolve() }.getOrNull() ?: return false
                        val paramIdx = if (resolved.numberOfParams > 0 && idx >= resolved.numberOfParams && resolved.getParam(resolved.numberOfParams - 1).isVariadic)
                            resolved.numberOfParams - 1 else idx
                        if (paramIdx >= resolved.numberOfParams) return false
                        val type = resolved.getParam(paramIdx).type
                        val desc = if (resolved.getParam(paramIdx).isVariadic && idx >= resolved.numberOfParams - 1 && type.isArray)
                            runCatching { type.asArrayType().componentType.describe() }.getOrNull()
                        else runCatching { type.describe() }.getOrNull()
                        return desc == tierQname
                    }
                    p is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt -> {
                        val idx = p.arguments.indexOfFirst { it === current }
                        if (idx < 0) return false
                        val resolved = runCatching { p.resolve() }.getOrNull() ?: return false
                        val paramIdx = if (resolved.numberOfParams > 0 && idx >= resolved.numberOfParams && resolved.getParam(resolved.numberOfParams - 1).isVariadic)
                            resolved.numberOfParams - 1 else idx
                        if (paramIdx >= resolved.numberOfParams) return false
                        val type = resolved.getParam(paramIdx).type
                        val desc = if (resolved.getParam(paramIdx).isVariadic && idx >= resolved.numberOfParams - 1 && type.isArray)
                            runCatching { type.asArrayType().componentType.describe() }.getOrNull()
                        else runCatching { type.describe() }.getOrNull()
                        return desc == tierQname
                    }
                    p is VariableDeclarator -> {
                        if (p.initializer.orElse(null) !== current || "Tier" !in p.type.toString()) return false
                        return runCatching { p.type.resolve().describe() }.getOrNull() == tierQname
                    }
                    p is AssignExpr -> {
                        if (p.value !== current) return false
                        return runCatching { p.target.calculateResolvedType().describe() }.getOrNull() == tierQname
                    }
                    p is CastExpr -> {
                        if ("Tier" !in p.type.toString()) return false
                        return runCatching { p.type.resolve().describe() }.getOrNull() == tierQname
                    }
                    p is ArrayInitializerExpr -> {
                        val grand = p.parentNode.orElse(null)
                        val arrayType = when (grand) {
                            is ArrayCreationExpr -> runCatching { grand.elementType.resolve().describe() }.getOrNull()
                            is VariableDeclarator -> runCatching { grand.type.resolve().takeIf { it.isArray }?.asArrayType()?.componentType?.describe() }.getOrNull()
                            else -> null
                        }
                        return arrayType == tierQname
                    }
                    p is LambdaExpr -> {
                        // Functional interface single abstract method return type via resolved lambda type.
                        val type = runCatching { p.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
                        val sam = type.typeDeclaration.orElse(null)?.declaredMethods?.singleOrNull { it.isAbstract } ?: return false
                        return runCatching { sam.returnType.describe() }.getOrNull() == tierQname
                    }
                    p is ReturnStmt -> {
                        if (p.expression.orElse(null) !== current) return false
                        val ownerLambda = p.findAncestor(LambdaExpr::class.java).orElse(null)
                        val ownerMethod = p.findAncestor(MethodDeclaration::class.java).orElse(null)
                        return if (ownerLambda != null && (ownerMethod == null || ownerLambda.isAncestorOf(ownerMethod).not() && ownerMethod.isAncestorOf(ownerLambda))) {
                            val type = runCatching { ownerLambda.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
                            val sam = type.typeDeclaration.orElse(null)?.declaredMethods?.singleOrNull { it.isAbstract } ?: return false
                            runCatching { sam.returnType.describe() }.getOrNull() == tierQname
                        } else if (ownerMethod != null) {
                            if ("Tier" !in ownerMethod.type.toString()) return false
                            runCatching { ownerMethod.type.resolve().describe() }.getOrNull() == tierQname
                        } else false
                    }
                    else -> return false
                }
            }
        }

        for (unit in units) {
            val candidates = (unit.findAll(FieldAccessExpr::class.java) +
                unit.findAll(NameExpr::class.java) +
                unit.findAll(MethodCallExpr::class.java) +
                unit.findAll(ArrayAccessExpr::class.java) +
                unit.findAll(CastExpr::class.java)).sortedByDescending { node ->
                    generateSequence<com.github.javaparser.ast.Node>(node) { it.parentNode.orElse(null) }.count()
                }
            for (expr in candidates) {
                when (expr) {
                    is FieldAccessExpr -> if (expr.nameAsString !in enumConstNames && expr.nameAsString !in enumFieldNames) continue
                    is NameExpr -> if (expr.nameAsString !in enumConstNames && expr.nameAsString !in enumFieldNames && unit !in unitsMentioningEnum) continue
                    is MethodCallExpr -> if (!hasParameterizedEnumCarrier && expr.nameAsString !in enumMethodNames) continue
                    is CastExpr -> if (enumSimpleNames.none { expr.type.toString().contains(it) }) continue
                }
                if (!mayExpectTierSyntactic(expr)) continue
                val p = expr.parentNode.orElse(null)
                if (p is FieldAccessExpr && p.scope === expr) {
                    val parentStaticOrConst = runCatching { p.resolve().let { (it.isField && it.asField().isStatic) || it.isEnumConstant } }.getOrDefault(false)
                    if (parentStaticOrConst) continue
                }
                val typeDesc = runCatching { expr.calculateResolvedType().describe() }.getOrNull() ?: continue
                if (typeDesc !in enumTiers) continue
                if (!expectsTier(expr)) continue
                add(unit) {
                    val receiver = if (expr is CastExpr || expr is ConditionalExpr) EnclosedExpr(expr.clone()) else expr.clone()
                    expr.replace(MethodCallExpr(receiver, "asToolMaterial"))
                }
            }
        }
    }

    private companion object {
        /** 26.1.2 ToolMaterial constants (ToolMaterial 23-31): durability, speed, attack damage bonus, enchantment value. */
        val VANILLA_MATERIALS = mapOf(
            "WOOD" to listOf(59.0, 2.0, 0.0, 15.0), "STONE" to listOf(131.0, 4.0, 1.0, 5.0), "COPPER" to listOf(190.0, 5.0, 1.0, 13.0),
            "IRON" to listOf(250.0, 6.0, 2.0, 14.0), "DIAMOND" to listOf(1561.0, 8.0, 3.0, 10.0), "GOLD" to listOf(32.0, 12.0, 0.0, 22.0),
            "NETHERITE" to listOf(2031.0, 9.0, 4.0, 15.0))
    }
}
