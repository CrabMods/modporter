package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/**
 * Entity, inventory, effect and block entity data whose 1.21.1 compound form became a 26.1.2 value input/output form
 * (1.21.1 / 26.1.2 Entity.java, EntityType.java, Inventory.java, PlayerEnderChestContainer.java, MobEffectInstance.java,
 * FoodData.java, BlockEntity.java). Each member keeps its 1.21.1 compound keys through the generated `LegacyEntityNbt`:
 *
 * - `readAdditionalSaveData(CompoundTag)` / `addAdditionalSaveData(CompoundTag)` overrides (1.21.1 Entity.java:1841-1843)
 *   become the 26.1.2 ValueInput/ValueOutput overrides (Entity.java:2119-2121). A reader sees the complete entity compound
 *   (26.1.2 Entity#load passes its input over the entity compound, as 1.21.1 passed the compound); a writer writes a fresh
 *   compound that is stored into the output when it ends. Entity#saveWithoutId wrote the base entity keys before
 *   calling the 1.21.1 writer into the same compound. Discards reach both layers. Reads still need the base keys.
 *   Super calls run at their position against the compound (a reader passing its own unchanged compound reads the
 *   26.1.2 input directly).
 * - `Entity#save(CompoundTag)` / `#load(CompoundTag)` (1.21.1 Entity.java:1657, :1748) run 26.1.2 `save(ValueOutput)` /
 *   `load(ValueInput)` (Entity.java:1965, :2048) with a context-bound TagValueOutput/TagValueInput, as vanilla does.
 * - `EntityType#create(Level)` (1.21.1 EntityType.java:1096) becomes `create(level, EntitySpawnReason.LOAD)`: the reason
 *   only reaches the 26.1.2 body, which ignores it (EntityType.java:1492-1494).
 * - `Inventory#save(ListTag)` / `#load(ListTag)` (1.21.1 Inventory.java:379-425), `PlayerEnderChestContainer#createTag` /
 *   `#fromTag` (1.21.1 :29-57), `MobEffectInstance#save()` / `load(CompoundTag)` (1.21.1 :317-324) and
 *   `BlockEntity#loadWithComponents(CompoundTag, Provider)` (1.21.1 BlockEntity.java:81-87) run their 1.21.1 bodies on the
 *   26.1.2 containers, codecs and value input.
 * - `FoodData#getExhaustionLevel()` / `#setExhaustion(float)` (1.21.1 FoodData.java:107-125, removed in 26.1.2) read and
 *   write the same private field through a generated accessor mixin.
 * - `EntityType.Builder#build(String)` (1.21.1 EntityType.java:1383, the name only looked up the data fixer type) becomes
 *   `build(ResourceKey)` (26.1.2 EntityType.java:1834, which derives the description id and loot table from the key, as
 *   1.21.1 derived them from the registry key): a builder returned by a supplier registered with
 *   `DeferredRegister#register(name, supplier)` receives the registration id through the `register(name, id -> ...)` form.
 *
 * - `MobSpawnType` is the 26.1.2 `EntitySpawnReason` (api-types.json) with the same constants in the same order (1.21.1
 *   MobSpawnType.java:4-20, 26.1.2 EntitySpawnReason.java:4-22), except that `SPAWN_EGG` (:16) is `SPAWN_ITEM_USE` (:16): the
 *   reason SpawnEggItem passes in both versions (1.21.1 SpawnEggItem.java:87, :115; 26.1.2 :91, :148) and ArmorStandItem
 *   (:41 in both). 26.1.2 also passes it from BoatItem.java:79, for boats (not mobs, so no finalizeSpawn); vanilla 26.1.2
 *   adds LOAD and DIMENSION_TRAVEL, which only reach EntityType#create(Level, reason) and no 1.21.1 source names.
 *
 * Receivers and arguments keep their source evaluation order; method references and other shapes fail closed.
 */
internal class Neo2612EntityNbt(private val mixins: Neo2612GeneratedMixins, private val units: List<CompilationUnit>) {
    private val users = mutableSetOf<Path>()
    private val checked = mutableSetOf<Path>()
    private val keyUsers = mutableSetOf<Path>()
    private val flyingMobUsers = mutableSetOf<Path>()
    private val simpleContainerUsers = mutableSetOf<Path>()
    private val notes = mutableMapOf<Path, MutableSet<com.modporter.core.pipeline.ReportNote>>()

    fun notes(project: Path): List<com.modporter.core.pipeline.ReportNote> = notes[key(project)].orEmpty().toList() + provenance.notes(project)

    /** Per-site item data provenance of the slot list reads (lead decision: unmarked = 1.21.1 only where proven). */
    private val provenance = Neo2612ItemProvenance(units)

    /** Whether the slot list [call] reads was just written by 26.1.2 vanilla code (no 1.21.1 fixer); fails closed when unproven. */
    private fun current(project: Path, unit: CompilationUnit, call: MethodCallExpr, types: TypeSolver): Boolean =
        provenance.prove(project, unit, call, call.getArgument(0), null, Neo2612ItemProvenance.Shape.ITEM_LIST, types).mode.also {
            require(it != Neo2612ItemProvenance.Mode.RUNTIME) { "A 1.21.1 slot list read from block entity data has no generated run-time form: $call" }
        } == Neo2612ItemProvenance.Mode.CURRENT

    /** Lead decision 5: the accepted platform differences are listed per site. */
    private fun note(project: Path, unit: CompilationUnit, node: Node, text: String) {
        val file = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElseGet {
            unit.types.firstOrNull { it.isAncestorOf(node) }?.fullyQualifiedName?.orElse(null) ?: "?"
        }
        notes.getOrPut(key(project)) { linkedSetOf() } += com.modporter.core.pipeline.ReportNote("26.1.2 entity data platform changes",
            "`$file:${node.begin.map { it.line }.orElse(0)}` `${node.toString().replace(Regex("\\s+"), " ")}`: $text")
    }
    private val registeredBuilders = Neo2612RegisteredBuilders(units)

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        // The generated NBT helpers mark the item stacks the port writes with this key (lead decision 3); project data may not name it.
        require(unit.packageDeclaration.map { it.nameAsString.startsWith("com.modporter.generated.") }.orElse(false) || !unit.toString().contains(ITEM_DATA_VERSION)) {
            "The project names the key $ITEM_DATA_VERSION, which the port writes into every item stack compound it saves to tell them from 1.21.1 stacks: " +
                unit.storage.map { it.path.fileName.toString() }.orElse("?")
        }
        overrides(unit)
        if (!Neo2612EntityRendering.isMixinUnit(unit) && (
                unit.imports.any {
                    !it.isStatic && (it.nameAsString == FLYING_MOB || (it.isAsterisk && it.nameAsString == "net.minecraft.world.entity" &&
                        unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { t -> t.nameAsString == "FlyingMob" }))
                } ||
                unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any {
                    (it.nameAsString == "FlyingMob" || it.toString().endsWith("FlyingMob")) &&
                        runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == FLYING_MOB
                }
            )) {
            flyingMobUsers.add(key(project))
        }
        val helper = lazy { use(project); "${packageName(project)}.LegacyEntityNbt" }
        val handledSaveCalls = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val write = dataMethod(method)
            if (write != null) {
                convert(method, write, helper, actions)
                continue
            }
            if (saveOverrideMethod(method)) {
                convertSaveOverride(method, helper, handledSaveCalls, types, actions)
            }
        }
        val text = unit.toString()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in handledSaveCalls) continue
            val name = call.nameAsString
            if (name !in CALL_NAMES) continue
            // Cheap source gates: every migrated compound member is named with a tag type, an entity type or its builder.
            if (name == "build" && !text.contains("EntityType")) continue
            if (name == "create" && call.arguments.size != 1 && !text.contains("EntityType")) continue
            if (name in setOf("save", "load", "createTag", "fromTag") && !text.contains("Tag")) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            val params = parameters(resolved)
            when {
                name in DATA_METHODS && params == listOf(COMPOUND) && isA(owner, ENTITY) ->
                    dataCall(project, call, owner.qualifiedName, helper, actions)
                owner.qualifiedName == NEUTRAL_MOB && (
                    name == "addPersistentAngerSaveData" && params == listOf(COMPOUND) ||
                    name == "readPersistentAngerSaveData" && params == listOf(LEVEL, COMPOUND)
                ) -> {
                    val scope = call.scope.orElse(null)
                    require(scope !is SuperExpr) { "Qualified super anger data needs separate dispatch: $call" }
                    actions += call to {
                        val arguments = NodeList<Expression>(call.scope.orElse(null)?.clone() ?: ThisExpr())
                        call.arguments.forEach { arguments.add(it.clone()) }
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper.value), name, arguments))
                    }
                }
                name in setOf("save", "load", "saveAsPassenger") && params == listOf(COMPOUND) && owner.qualifiedName == ENTITY ->
                    instance(call, ENTITY, when (name) {
                        "save" -> "saveEntity"
                        "saveAsPassenger" -> "saveAsPassengerEntity"
                        else -> "loadEntity"
                    }, helper, types, actions)
                name == "serializeNBT" && params == listOf(PROVIDER) && owner.qualifiedName == ENTITY_EXTENSION ->
                    instance(call, ENTITY, "serializeEntity", helper, types, actions)
                name == "deserializeNBT" && params == listOf(PROVIDER, COMPOUND) && owner.qualifiedName == ENTITY_EXTENSION ->
                    instance(call, ENTITY, "deserializeEntity", helper, types, actions)
                name == "create" && params == listOf(LEVEL) && owner.qualifiedName == ENTITY_TYPE -> actions += call to {
                    call.addArgument(StaticJavaParser.parseExpression("net.minecraft.world.entity.EntitySpawnReason.LOAD"))
                }
                name in setOf("save", "load") && params == listOf(LIST) && owner.qualifiedName == INVENTORY ->
                    instance(call, INVENTORY, if (name == "save") "saveInventory" else if (current(project, unit, call, types)) "loadCurrentInventory" else "loadInventory",
                        helper, types, actions)
                name == "createTag" && params == listOf(PROVIDER) && owner.qualifiedName == ENDER_CHEST -> instance(call, ENDER_CHEST, "createTag", helper, types, actions)
                name == "fromTag" && params == listOf(LIST, PROVIDER) && owner.qualifiedName == ENDER_CHEST ->
                    instance(call, ENDER_CHEST, if (current(project, unit, call, types)) "fromCurrentTag" else "fromTag", helper, types, actions)
                owner.qualifiedName == SIMPLE_CONTAINER && (name == "createTag" && params == listOf(PROVIDER) ||
                    name == "fromTag" && params == listOf(LIST, PROVIDER)) -> {
                    val adapter = when {
                        name == "createTag" -> "saveContainer"
                        current(project, unit, call, types) -> "loadCurrentContainer"
                        else -> "loadContainer"
                    }
                    instance(call, SIMPLE_CONTAINER, adapter, helper, types, actions)
                    simpleContainerUsers.add(key(project))
                }
                name == "save" && params.isEmpty() && owner.qualifiedName == EFFECT -> instance(call, EFFECT, "saveEffect", helper, types, actions)
                name == "load" && params == listOf(COMPOUND) && owner.qualifiedName == EFFECT -> {
                    val scope = call.scope.orElse(null)
                    require(scope != null && scope.toString() in setOf(EFFECT, "MobEffectInstance")) { "Static MobEffectInstance#load needs a type receiver: $call" }
                    actions += call to { call.setScope(StaticJavaParser.parseExpression(helper.value)); call.setName("loadEffect") }
                }
                name == "loadWithComponents" && params == listOf(COMPOUND, PROVIDER) && isA(owner, BLOCK_ENTITY) -> {
                    note(project, unit, call, "26.1.2 BlockEntity#loadWithComponents (BlockEntity.java:106-109) sets the components to EMPTY when the " +
                        "stored components do not parse, where 1.21.1 (BlockEntity.java:82-88) warned and kept the parsed part (platform change, lead decision 5)")
                    instance(call, BLOCK_ENTITY, "loadWithComponents", helper, types, actions)
                }
                name in setOf("getExhaustionLevel", "setExhaustion") && owner.qualifiedName == FOOD_DATA -> instance(call, FOOD_DATA, name, helper, types, actions)
                name in setOf("newDoubleList", "newFloatList") && owner.qualifiedName == ENTITY -> {
                    val encMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val handledByEntityCallbacks = name == "newDoubleList" && call.scope.isEmpty &&
                        encMethod?.nameAsString == "writeAdditional" &&
                        call.arguments.map(Any::toString) == listOf("motionBeforeStall.x", "motionBeforeStall.y", "motionBeforeStall.z")
                    if (!handledByEntityCallbacks) {
                        val scope = call.scope.orElse(null)
                        require(scope == null || scope is ThisExpr || scope is SuperExpr) {
                            "Non-trivial receiver for Entity#$name requires explicit transport: $call"
                        }
                        actions += call to {
                            call.setScope(StaticJavaParser.parseExpression(helper.value))
                        }
                    }
                }
                name == "build" && params == listOf("java.lang.String") && owner.qualifiedName == ENTITY_TYPE_BUILDER -> build(project, call, types, actions)
            }
        }
        // MobSpawnType.SPAWN_EGG is the renamed EntitySpawnReason.SPAWN_ITEM_USE (api-types.json moves the type); an enum
        // constant is not a field to the API field deltas, so its qualified and unqualified (switch label) reads are renamed here.
        for (expression in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "SPAWN_EGG" } +
            unit.findAll(NameExpr::class.java).filter { it.nameAsString == "SPAWN_EGG" }) {
            val constant = runCatching { (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() }.getOrNull()
                as? com.github.javaparser.resolution.declarations.ResolvedEnumConstantDeclaration ?: continue
            if (runCatching { constant.type.asReferenceType().qualifiedName }.getOrNull() != MOB_SPAWN_TYPE) continue
            note(project, unit, expression, "1.21.1 MobSpawnType.SPAWN_EGG is 26.1.2 EntitySpawnReason.SPAWN_ITEM_USE, which 26.1.2 BoatItem " +
                "(BoatItem.java:79) also passes when it places a boat (platform change, lead decision 5)")
            actions += expression to {
                when (expression) {
                    is FieldAccessExpr -> expression.setName("SPAWN_ITEM_USE")
                    is NameExpr -> expression.setName("SPAWN_ITEM_USE")
                }
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier !in CALL_NAMES) continue
            val resolved = runCatching { reference.resolve() }.getOrNull() ?: continue
            val owner = resolved.declaringType().qualifiedName
            require(owner !in setOf(ENTITY_TYPE, INVENTORY, ENDER_CHEST, SIMPLE_CONTAINER, EFFECT, FOOD_DATA, ENTITY_TYPE_BUILDER) &&
                owner != NEUTRAL_MOB &&
                !(owner == ENTITY && reference.identifier in setOf("save", "saveAsPassenger", "load") + DATA_METHODS) &&
                !(owner == ENTITY_EXTENSION && reference.identifier in setOf("serializeNBT", "deserializeNBT")) &&
                !(owner == BLOCK_ENTITY && reference.identifier == "loadWithComponents")) {
                "A method reference to the 1.21.1 compound form of $owner#${reference.identifier} needs explicit transport: $reference"
            }
        }
    }

    fun generated(project: Path): Map<Path, String> {
        val pkg = packageName(project)
        val output = linkedMapOf<Path, String>()
        if (key(project) in flyingMobUsers) {
            output[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyFlyingMob.java")] = template("LegacyFlyingMob").replace("@PACKAGE@", pkg)
        }
        if (key(project) in keyUsers) {
            output[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyEntityTypeKeys.java")] = template("LegacyEntityTypeKeys").replace("@PACKAGE@", pkg)
        }
        if (key(project) !in users) return output
        val source = template("LegacyEntityNbt").replace("@PACKAGE@", pkg)
            .replace("@ACCESSOR@", "${mixins.packageName(project)}.LegacyFoodDataAccessor")
            .let { text ->
                if (key(project) !in simpleContainerUsers) text
                else text.substringBeforeLast('}') + "\n" + template("LegacySimpleContainerTags") + "\n}\n"
            }
        output[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyEntityNbt.java")] = source
        return output
    }

    private fun use(project: Path) {
        if (!users.add(key(project))) return
        mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyFoodDataAccessor", template("LegacyFoodDataAccessor"),
            FOOD_DATA, "net/minecraft/world/food/FoodData.java", FOOD_DATA_SHA256, family = "1.21.1 entity data"))
    }

    /** Whether [method] is a 1.21.1 entity data override with a compound parameter: true for the writer. */
    private fun dataMethod(method: MethodDeclaration): Boolean? {
        if (method.nameAsString !in DATA_METHODS || method.parameters.size != 1 || method.isStatic) return null
        if (runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() != COMPOUND) return null
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        if (runCatching { owner.resolve().allAncestors.none { it.qualifiedName == ENTITY } }.getOrDefault(true)) return null
        require(method.body.isPresent) { "An abstract 1.21.1 entity data method needs its 26.1.2 value input/output form declared explicitly: ${method.declarationAsString}" }
        return method.nameAsString == "addAdditionalSaveData"
    }

    /** Whether [method] is a 1.21.1 `Entity#save(CompoundTag)` or `Entity#saveAsPassenger(CompoundTag)` override. */
    private fun saveOverrideMethod(method: MethodDeclaration): Boolean {
        if (method.nameAsString !in setOf("save", "saveAsPassenger") || method.parameters.size != 1 || method.isStatic) return false
        if (runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() != COMPOUND) return false
        if (runCatching { method.type.resolve().describe() }.getOrNull() != "boolean") return false
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        if (runCatching { owner.resolve().allAncestors.none { it.qualifiedName == ENTITY } }.getOrDefault(true)) return false
        require(method.body.isPresent) {
            "An abstract 1.21.1 Entity#${method.nameAsString}(CompoundTag) needs its 26.1.2 ValueOutput form declared explicitly: ${method.declarationAsString}"
        }
        return true
    }

    private fun convertSaveOverride(
        method: MethodDeclaration,
        helper: Lazy<String>,
        handledSaveCalls: MutableSet<MethodCallExpr>,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val tag = method.getParameter(0)
        val body = method.body.orElseThrow()
        require(!reassigned(method, tag.nameAsString)) { "Entity ${method.nameAsString} replaces its compound: ${method.declarationAsString}" }
        val name = freshName(method, "output")
        for (use in body.findAll(NameExpr::class.java).filter { it.nameAsString == tag.nameAsString }) {
            val parent = use.parentNode.orElse(null) as? MethodCallExpr
                ?: throw IllegalArgumentException("1.21.1 Entity#${method.nameAsString}(CompoundTag) passes its compound outside supported save calls: ${use.parentNode.orElse(use)}")
            if (parent.scope.orElse(null) === use) {
                if (parent.nameAsString == "remove" && parent.arguments.size == 1 &&
                    parent.parentNode.orElse(null) is ExpressionStmt &&
                    parent.findAncestor(MethodDeclaration::class.java).orElse(null) === method) {
                    actions += parent to {
                        parent.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper.value), "discard",
                            NodeList(NameExpr(name), use.clone(), parent.getArgument(0).clone())))
                    }
                    continue
                }
                require(parent.nameAsString.startsWith("put") || parent.nameAsString == "merge") {
                    "1.21.1 Entity#${method.nameAsString}(CompoundTag) reads its caller compound, which has no exact 26.1.2 ValueOutput transport: $parent"
                }
                continue
            }
            val scope = parent.scope.orElse(null)
            if (scope is SuperExpr && scope.typeName.isEmpty &&
                parent.nameAsString in setOf("save", "saveAsPassenger") &&
                parent.arguments.size == 1 && parent.getArgument(0) === use) {
                handledSaveCalls += parent
                val targetName = parent.nameAsString
                actions += parent to {
                    parent.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper.value), "writeParentReturn",
                        NodeList(use.clone(), NameExpr(name), MethodReferenceExpr(SuperExpr(), null, targetName))))
                }
                continue
            }
            val isOwnSaveWithoutId = (scope == null || scope is ThisExpr) &&
                parent.nameAsString == "saveWithoutId" &&
                parent.arguments.size == 1 && parent.getArgument(0) === use &&
                runCatching { Neo2612Resolution.method(parent, types).declaringType() }.getOrNull()?.let { isA(it, ENTITY) } == true
            if (isOwnSaveWithoutId) continue
            throw IllegalArgumentException(
                "1.21.1 Entity#${method.nameAsString}(CompoundTag) passes its compound to an unproven call: $parent"
            )
        }
        actions += method to {
            val modifiers = if (tag.isFinal) "final " else ""
            val header = StaticJavaParser.parseStatement("$modifiers${tag.type} ${tag.nameAsString} = new ${tag.type}();")
            method.setParameters(NodeList(Parameter(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.level.storage.ValueOutput"), name)))
            val store = StaticJavaParser.parseStatement("$name.store(${tag.nameAsString});")
            body.setStatements(NodeList(header, TryStmt(BlockStmt(NodeList(body.statements.toList())), NodeList(), BlockStmt(NodeList(store)))))
        }
    }

    private fun convert(method: MethodDeclaration, write: Boolean, helper: Lazy<String>, actions: MutableList<Pair<Node, () -> Unit>>) {
        val tag = method.getParameter(0)
        val body = method.body.orElseThrow()
        require(!reassigned(method, tag.nameAsString)) { "Entity data ${method.nameAsString} replaces its compound: ${method.declarationAsString}" }
        val name = freshName(method, if (write) "output" else "input")
        if (write) {
            val callsSuperAdd = body.findAll(MethodCallExpr::class.java).any { call ->
                call.scope.orElse(null) is SuperExpr && call.nameAsString == "addAdditionalSaveData" && call.arguments.size == 1
            }
            for (use in body.findAll(NameExpr::class.java).filter { it.nameAsString == tag.nameAsString }) {
                val parent = use.parentNode.orElse(null) as? MethodCallExpr ?: continue
                if (parent.scope.orElse(null) === use && parent.nameAsString == "remove" &&
                    parent.arguments.size == 1 && parent.parentNode.orElse(null) is ExpressionStmt &&
                    parent.findAncestor(MethodDeclaration::class.java).orElse(null) === method) {
                    actions += parent to {
                        // Preserve the condition and evaluate a computed key only once.
                        parent.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper.value), "discard",
                            NodeList(NameExpr(name), use.clone(), parent.getArgument(0).clone())))
                    }
                    continue
                }
                val safeNonBaseRead = !callsSuperAdd && parent.scope.orElse(null) === use &&
                    parent.arguments.isNotEmpty() &&
                    (parent.nameAsString.startsWith("get") || parent.nameAsString == "contains" || parent.nameAsString == "hasUUID") &&
                    (parent.getArgument(0) as? StringLiteralExpr)?.asString()?.let { it !in ENTITY_BASE_KEYS } == true
                require(parent.scope.orElse(null) !== use || parent.nameAsString.startsWith("put") || parent.nameAsString == "merge" || safeNonBaseRead) {
                    "1.21.1 Entity#saveWithoutId wrote the base entity keys into the compound before ${method.nameAsString}; a writer that " +
                        "reads or removes its compound has no exact 26.1.2 transport: $parent"
                }
            }
        }
        val returns = body.findAll(ReturnStmt::class.java).any { statement ->
            statement.findAncestor(LambdaExpr::class.java).map { !body.isAncestorOf(it) }.orElse(true) &&
                statement.findAncestor(ObjectCreationExpr::class.java).map { !body.isAncestorOf(it) }.orElse(true)
        }
        actions += method to {
            val modifiers = if (tag.isFinal) "final " else ""
            val header = StaticJavaParser.parseStatement("$modifiers${tag.type} ${tag.nameAsString} = " +
                (if (write) "new ${tag.type}();" else "${helper.value}.tag($name);"))
            method.setParameters(NodeList(Parameter(StaticJavaParser.parseClassOrInterfaceType(
                if (write) "net.minecraft.world.level.storage.ValueOutput" else "net.minecraft.world.level.storage.ValueInput"), name)))
            val chestMethod = if (write) "addChestVehicleSaveData" else "readChestVehicleSaveData"
            for (chestCall in body.findAll(MethodCallExpr::class.java)) {
                if (chestCall.nameAsString == chestMethod && chestCall.arguments.size == 2 &&
                    chestCall.getArgument(0).let { it is NameExpr && it.nameAsString == tag.nameAsString }
                ) {
                    chestCall.setArguments(NodeList(NameExpr(name)))
                }
            }
            if (write) {
                val store = StaticJavaParser.parseStatement("$name.store(${tag.nameAsString});")
                if (returns) body.setStatements(NodeList(header, TryStmt(BlockStmt(NodeList(body.statements.toList())), NodeList(), BlockStmt(NodeList(store)))))
                else { body.statements.addFirst(header); body.statements.addLast(store) }
            } else body.statements.addFirst(header)
        }
    }

    /**
     * A call of a 1.21.1 entity data method (vanilla or a converted project override) runs against its compound through a
     * value input/output over it, at its source position.
     */
    private fun dataCall(project: Path, call: MethodCallExpr, owner: String, helper: Lazy<String>,
                         actions: MutableList<Pair<Node, () -> Unit>>) {
        val scope = call.scope.orElse(null)
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
        val write = call.nameAsString == "addAdditionalSaveData"
        val own = method != null && dataMethod(method) != null && method.nameAsString == call.nameAsString
        val sharedOutput = if (write && own && scope is SuperExpr &&
            (call.getArgument(0) as? NameExpr)?.nameAsString == method!!.getParameter(0).nameAsString
        ) freshName(method, "output") else null
        val capture = if ((scope is ArrayAccessExpr || scope is MethodCallExpr || scope is CastExpr || scope is EnclosedExpr) && method != null) {
            val statement = call.parentNode.orElse(null) as? ExpressionStmt
            val block = statement?.parentNode?.orElse(null) as? BlockStmt
            require(statement != null && block != null && statement.expression === call) {
                "An evaluated entity receiver needs its own expression statement: $call"
            }
            val pos = call.begin.orElseThrow()
            Triple(block, statement, freshName(method, "modporterEntity${pos.line}_${pos.column}"))
        } else null
        val receiver: Expression = when (scope) {
            is SuperExpr -> { require(scope.typeName.isEmpty && own) { "A super entity data call outside its own override needs explicit transport: $call" }; SuperExpr() }
            null, is ThisExpr -> { require(enclosingClass(call) != null) { "An implicit entity data receiver outside its own class body needs explicit transport: $call" }; ThisExpr() }
            // A receiver named twice (the entity and the bound method reference) must be free of evaluation effects.
            is NameExpr -> scope.clone()
            is ArrayAccessExpr, is MethodCallExpr, is CastExpr, is EnclosedExpr -> NameExpr(requireNotNull(capture) { "Cannot capture entity receiver: $call" }.third)
            is FieldAccessExpr -> { require(scope.scope is ThisExpr || scope.scope is NameExpr) { "An entity data receiver with evaluation effects needs explicit transport: $call" }; scope.clone() }
            else -> throw IllegalArgumentException("An entity data receiver with evaluation effects needs explicit transport: $call")
        }
        val itemEntitySave = write && owner == "net.minecraft.world.entity.item.ItemEntity" &&
            scope != null && scope !is SuperExpr && scope !is ThisExpr
        val externalAccess = !itemEntitySave && scope != null && scope !is SuperExpr && scope !is ThisExpr
        val invoker = when {
            itemEntitySave -> mixins.register(project, Neo2612GeneratedMixins.Mixin(
                "LegacyItemEntitySaveMixin", template("LegacyItemEntitySaveMixin"), owner,
                "net/minecraft/world/entity/item/ItemEntity.java",
                "f7bf28cd189136b340f65f6c7be26da1c586a0aa858d8f753eb1e7687ab2aa50",
                family = "legacy item entity additional save data"
            ))
            externalAccess -> mixins.register(project, Neo2612GeneratedMixins.Mixin(
                "LegacyEntityDataAccess", template("LegacyEntityDataAccess"), ENTITY,
                "net/minecraft/world/entity/Entity.java",
                "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd",
                family = "External entity additional save data access"
            ))
            else -> null
        }
        actions += call to {
            // Evaluate the receiver once, before any compound argument or bound callback.
            val entity: Expression = if (capture != null) {
                val (block, statement, name) = capture
                val index = block.statements.indexOfFirst { it === statement }
                check(index >= 0)
                val snapshot = StaticJavaParser.parseStatement("final var $name = ${call.scope.orElseThrow()};")
                block.addStatement(index, snapshot)
                NameExpr(name)
            } else when (val current = call.scope.orElse(null)) {
                null, is SuperExpr -> ThisExpr()
                else -> current
            }
            val methodName = when {
                itemEntitySave -> "modporter${'$'}saveAdditional"
                externalAccess -> if (write) "modporter${'$'}saveAdditional" else "modporter${'$'}readAdditional"
                else -> call.nameAsString
            }
            val target = if (invoker == null) MethodReferenceExpr(receiver, null, methodName) else
                MethodReferenceExpr(EnclosedExpr(CastExpr(StaticJavaParser.parseType(invoker), receiver)), null, methodName)
            if (sharedOutput != null) {
                call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper.value), "writeParent",
                    NodeList(call.getArgument(0), NameExpr(sharedOutput), target)))
            } else {
                call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper.value), if (write) "save" else "load",
                    NodeList(call.getArgument(0), entity, target)))
            }
        }
    }

    /** `x.m(args)` becomes `Helper.target(x, args)`; an implicit receiver in its own class body becomes `this`. */
    private fun instance(call: MethodCallExpr, type: String, target: String, helper: Lazy<String>, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val scope = call.scope.orElse(null)
        require(scope !is SuperExpr) { "A super call of a 1.21.1 compound member needs explicit transport: $call" }
        if (scope == null) {
            val owner = enclosingClass(call)
            require(owner != null && runCatching { owner.resolve().let { it.qualifiedName == type || it.allAncestors.any { a -> a.qualifiedName == type } } }.getOrDefault(false)) {
                "An implicit receiver outside its own class body needs explicit transport: $call"
            }
        }
        actions += call to {
            val arguments = NodeList<Expression>(call.scope.orElse(null) ?: ThisExpr())
            call.arguments.toList().forEach { arguments.add(it) }
            call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper.value), target, arguments))
        }
    }

    /**
     * `EntityType.Builder#build(String)` returned by a supplier passed to `DeferredRegister<EntityType<?>>#register(name, supplier)`:
     * the supplier takes the registration id and the builder builds with its ResourceKey. The dropped name must be free of
     * evaluation effects (1.21.1 used it only for the data fixer type lookup).
     */
    private fun build(project: Path, call: MethodCallExpr, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        var node: Node = call
        while (node.parentNode.orElse(null) is EnclosedExpr) node = node.parentNode.get()
        val parent = node.parentNode.orElse(null)
        // RegisterEvent#register(key, id, supplier) already supplies its identifier.
        // Only forward a captured name that is also the exact build(id.toString()) input.
        val eventSupplier = node.findAncestor(LambdaExpr::class.java).orElse(null)
        val registration = eventSupplier?.parentNode?.orElse(null) as? MethodCallExpr
        if (eventSupplier != null && eventSupplier.parameters.isEmpty() && registration?.nameAsString == "register" &&
            registration.arguments.size == 3 && registration.getArgument(2) === eventSupplier &&
            runCatching { registration.scope.orElseThrow().calculateResolvedType().describe() }.getOrNull() ==
                "net.neoforged.neoforge.registries.RegisterEvent") {
            val keyField = registration.getArgument(0) as? FieldAccessExpr
            val id = registration.getArgument(1) as? NameExpr
            val string = call.arguments.singleOrNull() as? MethodCallExpr
            val assignment = parent as? AssignExpr
            val statements = (eventSupplier.body as? BlockStmt)?.statements
            val returned = (statements?.lastOrNull() as? ReturnStmt)?.expression?.orElse(null)
            val direct = eventSupplier.expressionBody.orElse(null) === node || parent is ReturnStmt &&
                statements?.size == 1 && returned === node
            val throughField = assignment != null && assignment.operator == AssignExpr.Operator.ASSIGN &&
                assignment.value === node && assignment.target is FieldAccessExpr && statements?.size == 2 &&
                statements.first() === assignment.parentNode.orElse(null) && returned?.toString() == assignment.target.toString()
            if ((direct || throughField) && keyField?.nameAsString == "ENTITY_TYPE" &&
                runCatching { keyField.resolve().asField().declaringType().qualifiedName }.getOrNull() == "net.minecraft.core.registries.Registries" &&
                id != null && string?.nameAsString == "toString" && string.arguments.isEmpty() &&
                string.scope.orElse(null)?.toString() == id.nameAsString) {
                actions += call to {
                    call.setArgument(0, StaticJavaParser.parseExpression(
                        "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE, $id)"))
                }
                return
            }
        }
        val lambda = when (parent) {
            is LambdaExpr -> parent
            // An expression lambda body is an ExpressionStmt holding the expression.
            is ExpressionStmt -> (parent.parentNode.orElse(null) as? LambdaExpr)?.takeIf { it.body === parent }
            is ReturnStmt -> parent.findAncestor(LambdaExpr::class.java).orElse(null)?.takeIf { lambda ->
                lambda.body.findAll(ReturnStmt::class.java).filter { it.findAncestor(LambdaExpr::class.java).orElse(null) === lambda }.size == 1 }
            else -> null
        }
        val register = lambda?.parentNode?.orElse(null) as? MethodCallExpr
        val registry = register?.takeIf { it.nameAsString == "register" && it.arguments.size == 2 && it.getArgument(1) === lambda && lambda!!.parameters.isEmpty() }
            ?.scope?.orElse(null)?.let { runCatching { Neo2612Resolution.type(it, types) }.getOrNull() }
        val entityRegistry = registry != null && registry.isReferenceType && registry.asReferenceType().qualifiedName == DEFERRED_REGISTER &&
            registry.asReferenceType().typeParametersValues().singleOrNull()?.let { it.isReferenceType && it.asReferenceType().qualifiedName == ENTITY_TYPE } == true
        if (!entityRegistry && call.parentNode.orElse(null) is ReturnStmt && lambda == null) {
            if (registeredHelperBuild(call, types, actions)) return
            // A builder library's createEntry(): the key is proven from its registration flow and checked at registration.
            val proven = registeredBuilders.prove(call)
            keyUsers.add(key(project))
            actions += call to {
                val builder = call.scope.orElseThrow { IllegalArgumentException("An implicit EntityType.Builder receiver needs explicit transport: $call") }
                call.replace(MethodCallExpr(StaticJavaParser.parseExpression("${packageName(project)}.LegacyEntityTypeKeys"), "build", NodeList(builder,
                    StaticJavaParser.parseExpression("net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE, " +
                        "net.minecraft.resources.Identifier.fromNamespaceAndPath(${proven.namespace}, ${proven.path}))"))))
            }
            return
        }
        // Same-block dynamic registration pattern: `target = EntityType.Builder...build(path); ...register(target, path, Registries.ENTITY_TYPE);`
        if (!entityRegistry && lambda == null) {
            val dynamicModId = Neo2612ModMetadata.modIdOrNull(project)
            val dynamicTargetName = when (parent) {
                is AssignExpr -> if (parent.value === call) (parent.target as? NameExpr)?.nameAsString else null
                is com.github.javaparser.ast.body.VariableDeclarator -> if (parent.initializer.orElse(null) === call) parent.nameAsString else null
                else -> null
            }
            val enclosingStmt = call.findAncestor(com.github.javaparser.ast.stmt.Statement::class.java).orElse(null)
            val enclosingBlock = enclosingStmt?.parentNode?.orElse(null) as? BlockStmt
            val stmtIdx = enclosingBlock?.statements?.indexOfFirst { it === enclosingStmt } ?: -1
            if (dynamicModId != null && dynamicTargetName != null && enclosingBlock != null && stmtIdx >= 0 && effectFree(call.getArgument(0))) {
                val buildArg = call.getArgument(0).toString().trim()
                val registeredPath = enclosingBlock.statements.drop(stmtIdx + 1).firstNotNullOfOrNull { stmt ->
                    stmt.findAll(MethodCallExpr::class.java).firstOrNull { reg ->
                        reg.nameAsString == "register" && reg.arguments.size == 3 &&
                            (reg.getArgument(0) as? NameExpr)?.nameAsString == dynamicTargetName &&
                            reg.getArgument(1).toString().trim() == buildArg &&
                            runCatching {
                                val r2 = reg.getArgument(2)
                                val resolved = when (r2) {
                                    is FieldAccessExpr -> r2.resolve()
                                    is NameExpr -> r2.resolve()
                                    else -> null
                                }
                                resolved != null && resolved.isField && resolved.name == "ENTITY_TYPE" &&
                                    resolved.asField().declaringType().qualifiedName == "net.minecraft.core.registries.Registries"
                            }.getOrDefault(false)
                    }?.getArgument(1)
                }
                if (registeredPath != null) {
                    actions += call to {
                        val pathClone = registeredPath.clone()
                        call.setArgument(0, StaticJavaParser.parseExpression(
                            "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE, " +
                                "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"$dynamicModId\", $pathClone))"))
                    }
                    return
                }
            }
        }
        require(entityRegistry) {
            "26.1.2 EntityType.Builder#build takes the registry key the type is registered under (EntityType.java:1834, its description id " +
                "and loot table); only a builder returned by a supplier registered with DeferredRegister<EntityType<?>>#register(name, supplier) " +
                "has a proven key: $call"
        }
        require(effectFree(call.getArgument(0))) { "The dropped 1.21.1 entity type name has evaluation effects: $call" }
        val id = freshName(lambda!!, "modporterEntityTypeId")
        actions += call to {
            call.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE, $id)"))
        }
        actions += lambda to {
            lambda.setParameters(NodeList(Parameter(UnknownType(), id)))
            lambda.setEnclosingParameters(false)
        }
    }

    /**
     * A `private static` wrapper whose sole statement is `return builder.build(nameParam);` and whose every call site
     * across the project is a 0-arg supplier passed to `DeferredRegister<EntityType<?>>#register(name, supplier)`:
     * retype the dropped String parameter to `Identifier` and forward each registration lambda's `Identifier` argument.
     */
    private fun registeredHelperBuild(
        call: MethodCallExpr,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ): Boolean {
        val ret = call.parentNode.orElse(null) as? ReturnStmt ?: return false
        val helperMethod = ret.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (!helperMethod.isPrivate || !helperMethod.isStatic) return false
        if (helperMethod.body.orElse(null)?.statements?.singleOrNull() !== ret) return false
        val nameArg = call.getArgument(0) as? NameExpr ?: return false
        val paramIdx = helperMethod.parameters.indexOfFirst { it.nameAsString == nameArg.nameAsString }
        if (paramIdx < 0) return false
        val param = helperMethod.getParameter(paramIdx)
        if (runCatching { param.type.resolve().describe() }.getOrNull() != "java.lang.String") return false
        if (call.scope.map { s -> s.findAll(NameExpr::class.java).any { it.nameAsString == param.nameAsString } }.orElse(false)) return false
        val helperSig = runCatching { helperMethod.resolve().qualifiedSignature }.getOrNull() ?: return false
        val callSites = mutableListOf<Pair<MethodCallExpr, LambdaExpr>>()
        for (unit in units) {
            if (unit.findAll(MethodReferenceExpr::class.java).any { ref ->
                    ref.identifier == helperMethod.nameAsString &&
                        runCatching { ref.resolve().qualifiedSignature }.getOrNull() == helperSig
                }) return false
            for (site in unit.findAll(MethodCallExpr::class.java)) {
                if (site.nameAsString != helperMethod.nameAsString || site.arguments.size != helperMethod.parameters.size) continue
                if (runCatching { Neo2612Resolution.method(site, types).qualifiedSignature }.getOrNull() != helperSig) continue
                if (!effectFree(site.getArgument(paramIdx))) return false
                var siteNode: Node = site
                while (siteNode.parentNode.orElse(null) is EnclosedExpr) siteNode = siteNode.parentNode.get()
                val siteParent = siteNode.parentNode.orElse(null)
                val siteLambda = when (siteParent) {
                    is LambdaExpr -> siteParent.takeIf { it.expressionBody.orElse(null) === siteNode }
                    is ExpressionStmt -> (siteParent.parentNode.orElse(null) as? LambdaExpr)?.takeIf { it.body === siteParent }
                    is ReturnStmt -> siteParent.findAncestor(LambdaExpr::class.java).orElse(null)?.takeIf { lam ->
                        lam.body.findAll(ReturnStmt::class.java).filter { it.findAncestor(LambdaExpr::class.java).orElse(null) === lam }.size == 1
                    }
                    else -> null
                } ?: return false
                val register = siteLambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
                val registry = register.takeIf { it.nameAsString == "register" && it.arguments.size == 2 && it.getArgument(1) === siteLambda && siteLambda.parameters.isEmpty() }
                    ?.scope?.orElse(null)?.let { runCatching { Neo2612Resolution.type(it, types) }.getOrNull() } ?: return false
                val isEntityRegistry = registry.isReferenceType && registry.asReferenceType().qualifiedName == DEFERRED_REGISTER &&
                    registry.asReferenceType().typeParametersValues().singleOrNull()?.let {
                        it.isReferenceType && it.asReferenceType().qualifiedName == ENTITY_TYPE
                    } == true
                if (!isEntityRegistry) return false
                callSites += site to siteLambda
            }
        }
        if (callSites.isEmpty()) return false
        actions += helperMethod to {
            helperMethod.getParameter(paramIdx).setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.resources.Identifier"))
        }
        actions += call to {
            call.setArgument(0, StaticJavaParser.parseExpression(
                "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE, ${param.nameAsString})"
            ))
        }
        for ((site, siteLambda) in callSites) {
            val id = freshName(siteLambda, "modporterEntityTypeId")
            actions += site to { site.setArgument(paramIdx, NameExpr(id)) }
            actions += siteLambda to {
                siteLambda.setParameters(NodeList(Parameter(UnknownType(), id)))
                siteLambda.setEnclosingParameters(false)
            }
        }
        return true
    }

    private fun effectFree(expression: Expression): Boolean = when (expression) {
        is StringLiteralExpr, is TextBlockLiteralExpr -> true
        is EnclosedExpr -> effectFree(expression.inner)
        is BinaryExpr -> expression.operator == BinaryExpr.Operator.PLUS && effectFree(expression.left) && effectFree(expression.right)
        is NameExpr, is FieldAccessExpr -> runCatching {
            val value = (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
            value.isField && value.asField().isStatic || expression is NameExpr && !value.isField
        }.getOrDefault(false)
        // 1.21.1 ResourceLocation#toString / fromNamespaceAndPath / parse only join namespace and path.
        is MethodCallExpr -> when {
            expression.nameAsString == "toString" && expression.arguments.isEmpty() && expression.scope.isPresent -> {
                val recv = expression.scope.get()
                effectFree(recv) && runCatching { recv.calculateResolvedType().describe() }.getOrNull() == "net.minecraft.resources.ResourceLocation"
            }
            expression.nameAsString in setOf("fromNamespaceAndPath", "tryBuild", "parse") &&
                expression.arguments.all(::effectFree) ->
                runCatching { expression.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.resources.ResourceLocation"
            else -> false
        }
        else -> false
    }

    /** Project declarations of the removed 1.21.1 compound members that the transported callers would no longer reach. */
    private fun overrides(unit: CompilationUnit) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.isStatic || method.nameAsString != "load" || method.parameters.size != 1) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (parameters(resolved) != listOf(COMPOUND)) continue
            require(!isA(resolved.declaringType(), ENTITY)) {
                "${resolved.declaringType().qualifiedName} overrides the 1.21.1 Entity#${method.nameAsString}(CompoundTag), which 26.1.2 replaced with a value " +
                    "input/output form that no longer reaches it: ${method.declarationAsString}"
            }
        }
    }

    private fun freshName(scope: Node, base: String): String {
        val used = scope.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() + scope.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
            scope.findAll(Parameter::class.java).map { it.nameAsString }
        var candidate = base
        var index = 0
        while (candidate in used) candidate = base + ++index
        return candidate
    }

    private fun reassigned(method: MethodDeclaration, name: String) = method.findAll(AssignExpr::class.java).any {
        it.target is NameExpr && (it.target as NameExpr).nameAsString == name
    } || method.findAll(UnaryExpr::class.java).any { it.expression is NameExpr && (it.expression as NameExpr).nameAsString == name }

    private fun enclosingClass(node: Node): ClassOrInterfaceDeclaration? {
        var current = node.parentNode.orElse(null)
        while (current != null) {
            if (current is ObjectCreationExpr && current.anonymousClassBody.isPresent) return null
            if (current is ClassOrInterfaceDeclaration) return current.takeUnless { it.isLocalClassDeclaration }
            if (current is TypeDeclaration<*>) return null
            current = current.parentNode.orElse(null)
        }
        return null
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
        "Missing entity data template $name"
    }.bufferedReader().use { it.readText() }

    private fun parameters(method: ResolvedMethodDeclaration): List<String> =
        (0 until method.numberOfParams).map { runCatching { method.getParam(it).type.erasure().describe() }.getOrDefault("?") }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    private fun platform(name: String) = name.startsWith("net.minecraft.") || name.startsWith("net.neoforged.")

    private fun packageName(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity"

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    companion object {
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val NEUTRAL_MOB = "net.minecraft.world.entity.NeutralMob"
        private const val ENTITY_EXTENSION = "net.neoforged.neoforge.common.extensions.IEntityExtension"
        private const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
        private const val ENTITY_TYPE_BUILDER = "net.minecraft.world.entity.EntityType.Builder"
        private const val INVENTORY = "net.minecraft.world.entity.player.Inventory"
        private const val ENDER_CHEST = "net.minecraft.world.inventory.PlayerEnderChestContainer"
        private const val SIMPLE_CONTAINER = "net.minecraft.world.SimpleContainer"
        private const val EFFECT = "net.minecraft.world.effect.MobEffectInstance"
        private const val FOOD_DATA = "net.minecraft.world.food.FoodData"
        private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
        private const val COMPOUND = "net.minecraft.nbt.CompoundTag"
        private const val LIST = "net.minecraft.nbt.ListTag"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        private const val DEFERRED_REGISTER = "net.neoforged.neoforge.registries.DeferredRegister"
        private const val MOB_SPAWN_TYPE = "net.minecraft.world.entity.MobSpawnType"
        private const val FLYING_MOB = "net.minecraft.world.entity.FlyingMob"
        /** The item stack version key of LegacyNbt / LegacyEntityNbt (their templates declare it as DATA_VERSION). */
        const val ITEM_DATA_VERSION = "modporter:data_version"
        /** minecraft-patched-26.1.2.126-sources.jar net/minecraft/world/food/FoodData.java */
        private const val FOOD_DATA_SHA256 = "52250faaab1c36779b0db329394f38320c798c98540b98a1b888770537aea96f"
        private val DATA_METHODS = setOf("readAdditionalSaveData", "addAdditionalSaveData")
        private val ENTITY_BASE_KEYS = setOf(
            "Pos", "Motion", "Rotation", "FallDistance", "Fire", "Air", "OnGround", "Invulnerable", "PortalCooldown",
            "UUID", "CustomName", "CustomNameVisible", "Silent", "NoGravity", "Glowing", "TicksFrozen", "HasVisualFire",
            "Tags", "Passengers", "NeoForgeData", "neoforge:attachments", "id"
        )
        private val CALL_NAMES = DATA_METHODS + setOf("save", "saveAsPassenger", "load", "serializeNBT", "deserializeNBT", "create", "createTag", "fromTag",
            "loadWithComponents", "getExhaustionLevel", "setExhaustion", "build", "addPersistentAngerSaveData", "readPersistentAngerSaveData",
            "newDoubleList", "newFloatList")

        /** Source APIs this family migrates, for the per-file symbol gate. */
        val names = listOf(ENTITY, ENTITY_TYPE, INVENTORY, ENDER_CHEST, SIMPLE_CONTAINER, EFFECT, FOOD_DATA, BLOCK_ENTITY, FLYING_MOB, NEUTRAL_MOB)
    }
}
