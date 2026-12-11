package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * 1.21.1 `net.minecraft.world.level.GameRules` (GameRules.java:31: `Key<T extends Value<T>>` keys with mutable typed
 * values) became 26.1.2 `net.minecraft.world.level.gamerules.GameRules` (GameRules.java:22: registered `GameRule<T>`
 * values in a `GameRuleMap` saved as `data/minecraft/game_rules.dat`).
 *
 * Each vanilla 1.21.1 key maps to the 26.1.2 rule that GameRuleRegistryFix (sha256
 * 8e8669ace33b3072b7900e897689bae840f90090a4692a392ddf90baef72af06) renames its persisted value to, with the value type
 * and polarity the fix applies ([RULES]: 1.21.1 GameRules.java line, 26.1.2 GameRules.java line, fix line). A world saved by
 * 1.21.1 therefore reads the same value through the mapped rule. `doFireTick` (folded into the integer
 * fire_spread_radius_around_player, fix :26-41) and `spawnChunkRadius` (removed, fix :43) have no rule and fail closed.
 *
 * Exact transports:
 * - `rules.getBoolean(KEY)` / `rules.getInt(KEY)` / `rules.getRule(KEY).get()` (1.21.1 :268-273, :300, :404) read the value:
 *   `rules.get(RULE).booleanValue()` / `.intValue()` (26.1.2 :124-131), negated for the rules the fix inverts.
 * - `rules.getRule(KEY).set(value, server)` (1.21.1 :304-307, :408-411: assign, then the rule's callback when a server is
 *   given) becomes `rules.set(RULE, value, server)` (26.1.2 :133-142: assign, then MinecraftServer#onGameRuleChanged when a
 *   server is given). An integer value must be a constant inside the 26.1.2 rule's codec range (its map is saved through
 *   `Codec.intRange`, :195). Each site is listed with the 26.1.2 change notifications (management notification and
 *   NeoForge GameRuleChangedEvent, MinecraftServer.java:2186-2215) that vanilla 26.1.2 `/gamerule` sends as well.
 * - `rules.assignFrom(other, server)` (1.21.1 :259-266) becomes `rules.setAll(other, server)` (26.1.2 :148-158): the same
 *   per-rule assignment and change callbacks.
 * - `level.getGameRules()` (1.21.1 Level.java:982, the level data's rules) keeps `ServerLevel`/`MinecraftServer` receivers
 *   (the world rules, PrimaryLevelData.java:427 and DerivedLevelData.java:134, which 26.1.2 keeps on the server,
 *   ServerLevel.java:1857) and reads any other `Level` receiver through `LegacyGameRules.of(level)`: the server's rules on
 *   a server level, and on a client level a per-level rule set at the default values, as 1.21.1 ClientLevelData created
 *   it (ClientLevel.java:986). A read through a possibly client level fails closed for doDaylightCycle (the only rule the
 *   1.21.1 client wrote, ClientLevel.java:261-263) and for playersNetherPortalCreativeDelay (default 1 became 0).
 *
 * - A mod rule (`static final` key of the `@Mod` class initialised by `GameRules.register(name, Category.X,
 *   BooleanValue|IntegerValue.create(default[, callback]))`) becomes a registered 26.1.2 GameRule `<mod id>:<snake case name>`
 *   (generated LegacyModGameRules), read and written in place like a vanilla rule; its world value migrates on read
 *   (LegacyGameRuleFileMixin) and on world re-creation (LegacyGameRuleRecreateMixin), its 1.21.1 name stays a `/gamerule`
 *   literal with the 1.21.1 feedback (LegacyGameRuleCommandMixin), its 1.21.1 names label it (LegacyGameRuleLanguageMixin)
 *   and its callback runs from GameRuleChangedEvent.
 *
 * Everything else fails closed: the nested key/value types, other mod rule shapes, copies, tags, subclasses, keys used as
 * values, level data receivers and project overrides of `getGameRules()`.
 */
internal class Neo2612GameRules(private val units: List<CompilationUnit>, private val mixins: Neo2612GeneratedMixins? = null,
    /** The project's function files are migrated by the resources pass with this family's mod rules and rule readers. */
    private val functions: Neo2612GameRuleFunctions? = null,
    /** Nodes the project level data contracts transport as a whole ([Neo2612LegacyLevelData]): these gates skip them. */
    private val transported: (Node) -> Boolean = { false },
    /** For a level data `getGameRules()` proven to read the world rules on a server, the class whose `levelDataRules(data)` replaces it. */
    private val dataRules: (Path, MethodCallExpr, TypeSolver) -> String? = { _, _, _ -> null }) {
    private val users = mutableSetOf<Path>()
    private val modUsers = mutableSetOf<Path>()
    private val checked = mutableSetOf<Path>()
    private val notes = mutableMapOf<Path, MutableSet<ReportNote>>()
    private val freshWorlds = Neo2612FreshWorldRules(mixins)

    fun notes(project: Path): List<ReportNote> = notes[key(project)].orEmpty().toList()

    /**
     * A mod rule: a project field `static final GameRules.Key<...> F = GameRules.register("<name>", Category.X,
     * BooleanValue|IntegerValue.create(default[, callback]))` (1.21.1 GameRules.java:207-215), registered on 26.1.2 as
     * `<mod id>:<name in snake case>` by the generated LegacyModGameRules (lead decision: option (a)).
     */
    private class ModRule(val owner: String, val field: String, val legacyId: String, val path: String?, val integer: Boolean)

    private val modRules: Map<String, ModRule> by lazy {
        val result = linkedMapOf<String, ModRule>()
        for (unit in units) for (declaration in unit.findAll(FieldDeclaration::class.java)) for (variable in declaration.variables) {
            val register = registerCall(variable) ?: continue
            val owner = declaration.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: continue
            val legacy = (register.getArgument(0) as? StringLiteralExpr)?.asString() ?: ""
            val integer = (register.getArgument(2) as? MethodCallExpr)?.scope?.orElse(null)?.toString()?.endsWith("IntegerValue") == true
            result["$owner.${variable.nameAsString}"] = ModRule(owner, variable.nameAsString, legacy, snakeCase(legacy), integer)
        }
        result
    }

    /** `GameRules.register(name, category, type)` initialising [variable], by source shape (resolved when planned). */
    private fun registerCall(variable: VariableDeclarator): MethodCallExpr? = (variable.initializer.orElse(null) as? MethodCallExpr)?.takeIf {
        it.nameAsString == "register" && it.arguments.size == 3 && it.scope.orElse(null)?.toString() in setOf("GameRules", GAME_RULES)
    }

    /** 1.21.1 rule names are camel case; 26.1.2 GameRuleRegistryFix renamed the vanilla ones to snake case ids. */
    private fun snakeCase(name: String): String? {
        val path = buildString { name.forEachIndexed { i, c -> if (c in 'A'..'Z') { if (i > 0) append('_'); append(c.lowercaseChar()) } else append(c) } }
        return path.takeIf { name.isNotEmpty() && Regex("[a-z0-9_.\\-/]+").matches(it) }
    }

    private fun modRule(expression: Expression): ModRule? {
        if (modRules.isEmpty() || (expression !is NameExpr && expression !is FieldAccessExpr)) return null
        val field = runCatching { (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration }
            .getOrNull()?.takeIf { it.isField } ?: return null
        return modRules["${field.asField().declaringType().qualifiedName}.${field.name}"]
    }

    /** Rewrites the mod rule declarations of [unit]; returns the declaration nodes the generic gates skip. */
    private fun declarations(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>): List<Node> {
        val skipped = mutableListOf<Node>()
        for (declaration in unit.findAll(FieldDeclaration::class.java)) {
            val variable = declaration.variables.singleOrNull { registerCall(it) != null } ?: continue
            val register = registerCall(variable)!!
            if (runCatching { Neo2612Resolution.method(register, types).declaringType().qualifiedName }.getOrNull() != GAME_RULES) continue
            val owner = declaration.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val rule = owner?.fullyQualifiedName?.orElse(null)?.let { modRules["$it.${variable.nameAsString}"] }
            require(rule != null && declaration.variables.size == 1 && declaration.isStatic && declaration.isFinal) {
                "$CHANGED: a 1.21.1 mod game rule needs a single static final field holding its GameRules.register key: $declaration"
            }
            // The rule must exist before the game rule registry is filled: the @Mod class initialises when FML constructs the mod.
            require(owner!!.annotations.any { it.nameAsString in setOf("Mod", "net.neoforged.fml.common.Mod") }) {
                "$CHANGED: mod game rule ${rule!!.legacyId} is declared outside the @Mod class, so nothing proves it exists before the game rule " +
                    "registry is filled (1.21.1 registered it whenever ${owner.nameAsString} initialised): $declaration"
            }
            require(rule!!.path != null && modRules.values.count { it.path == rule.path } == 1) {
                "$CHANGED: mod game rule name \"${rule.legacyId}\" has no unique 26.1.2 id path (camel case to snake case, [a-z0-9_.-/]): $declaration"
            }
            // The 1.21.1 name stays a /gamerule literal (lead decision: command alias). Brigadier merges literals of one name
            // (CommandNode#addChild), so a name equal to a 26.1.2 vanilla rule's short id would take over that rule's command.
            require(Regex("[^\\s]+").matches(rule.legacyId) && rule.legacyId !in VANILLA_IDS) {
                "$CHANGED: mod game rule name \"${rule.legacyId}\" cannot stay a /gamerule literal: it is " +
                    (if (rule.legacyId in VANILLA_IDS) "the id of the 26.1.2 vanilla rule minecraft:${rule.legacyId} (GameRules.java:24-92)" else "not a single word") + ": $declaration"
            }
            val category = register.getArgument(1)
            require(category is FieldAccessExpr && category.nameAsString in CATEGORIES && category.scope.toString().removePrefix("$GAME_RULES.") in setOf("Category", "GameRules.Category")) {
                "$CHANGED: a mod game rule category must be a GameRules.Category constant (26.1.2 GameRuleCategory.java:12-18 keeps the seven): $register"
            }
            val create = register.getArgument(2) as? MethodCallExpr
            require(create != null && create.nameAsString == "create" && create.arguments.size in 1..2 &&
                create.scope.orElse(null)?.toString()?.substringAfterLast('.') == (if (rule.integer) "IntegerValue" else "BooleanValue")) {
                "$CHANGED: only BooleanValue/IntegerValue.create(default[, callback]) has a 26.1.2 GameRule form: $register"
            }
            val callback = if (create.arguments.size == 2) callback(create.getArgument(1), register) else null
            val helper = "${packageName(project)}.LegacyModGameRules"
            functions?.modRule(project, rule.legacyId, "${Neo2612Datagen().modId(project)}:${rule.path}")
            modUsers.add(key(project))
            useMods(project)
            note(project, unit, variable, "1.21.1 game rule \"${rule.legacyId}\" is the registered 26.1.2 GameRule `${Neo2612Datagen().modId(project)}:${rule.path}` " +
                "(LegacyModGameRules; snake case as GameRuleRegistryFix renamed the vanilla rules). `/gamerule` and the game rule screens name it by that id " +
                "and sort it by its 26.1.2 description id, as 26.1.2 does for every rule; `/gamerule ${rule.legacyId} [value]` stays a literal of the same rule " +
                "with the 1.21.1 query/set feedback (LegacyGameRuleCommandMixin), so command suggestions list both names; its 1.21.1 world value moves to the id " +
                "when game_rules.dat is read (LegacyGameRuleFileMixin) and when a world is re-created from it (LegacyGameRuleRecreateMixin), " +
                "its 1.21.1 name text labels it (LegacyGameRuleLanguageMixin)" + (if (callback != null)
                    ", and its change callback runs from GameRuleChangedEvent with the new value" else "") + ". 1.21.1 synchronised no mod rule value to " +
                "clients (only reducedDebugInfo, doLimitedCrafting and doImmediateRespawn by packets, NeoForge doDaylightCycle); 26.1.2 sends rule values " +
                "only to the in-world game rules screen (ClientPacketListener.java:2105-2110), never into a client level")
            actions += declaration to {
                callback?.invoke()
                val initializer = MethodCallExpr(StaticJavaParser.parseExpression(helper), if (rule.integer) "registerInteger" else "registerBoolean", NodeList(
                    StringLiteralExpr(rule.legacyId), StringLiteralExpr(rule.path), StaticJavaParser.parseExpression("net.minecraft.world.level.gamerules.GameRuleCategory.${category.nameAsString}"),
                    create.getArgument(0), if (create.arguments.size == 2) create.getArgument(1) else NullLiteralExpr()))
                // The printer keeps a field's type with the field, not its variable: the declaration is replaced as a whole.
                val replacement = FieldDeclaration(NodeList(declaration.modifiers.map { it.clone() }), NodeList(declaration.annotations.map { it.clone() }),
                    NodeList(VariableDeclarator(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.level.gamerules.GameRule<${if (rule.integer) "Integer" else "Boolean"}>"),
                        variable.nameAsString, initializer)))
                declaration.comment.ifPresent { replacement.setComment(it.clone()) }
                declaration.replace(replacement)
            }
            skipped += declaration
        }
        return skipped
    }

    /**
     * A 1.21.1 change callback `(server, value) -> ...` reading its value only as `value.get()` in its own body (the value the
     * rule held when the callback ran, GameRules.java:546-550) takes the 26.1.2 new value directly.
     */
    private fun callback(expression: Expression, register: MethodCallExpr): () -> Unit {
        val lambda = expression as? LambdaExpr
        require(lambda != null && lambda.parameters.size == 2 && lambda.parameters.all { it.type is com.github.javaparser.ast.type.UnknownType }) {
            "$CHANGED: a mod game rule callback must be an implicitly typed (server, value) lambda: $register"
        }
        val value = lambda!!.getParameter(1).nameAsString
        val uses = lambda.body.findAll(NameExpr::class.java).filter { it.nameAsString == value }
        val reads = uses.map { use ->
            val get = use.parentNode.orElse(null) as? MethodCallExpr
            require(get != null && get.nameAsString == "get" && get.arguments.isEmpty() && get.scope.orElse(null) === use &&
                use.findAncestor(LambdaExpr::class.java).orElse(null) === lambda &&
                use.findAncestor(ObjectCreationExpr::class.java).map { !lambda.isAncestorOf(it) || it.anonymousClassBody.isEmpty }.orElse(true)) {
                "$CHANGED: a mod game rule callback uses its 1.21.1 value other than reading it with get() when it runs: $use"
            }
            get!!
        }
        return { reads.forEach { it.replace(NameExpr(value)) } }
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        overrides(unit)
        val text = unit.toString()
        // Consumers of rules whose function commands need their readers proven absent (Neo2612GameRuleFunctions).
        functions?.scan(project, text, unit.storage.map { it.fileName }.orElse(unit.primaryTypeName.orElse("?")))
        // Every 1.21.1 game rule API is named through a `GameRules` type or a `getGameRules()` call.
        if (!text.contains("GameRules")) return
        val declarations = declarations(project, unit, types, actions)
        fun declared(node: Node) = declarations.any { it.isAncestorOf(node) } || transported(node)
        for (import in unit.imports) {
            val name = import.nameAsString
            require(!name.startsWith("$GAME_RULES.") || name == GAME_RULES) {
                "$CHANGED: the nested 1.21.1 game rule types have no 26.1.2 counterpart: import $name"
            }
        }
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString != "GameRules" && type.nameAsString !in NESTED || declared(type)) continue
            val qualified = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            require(!qualified.startsWith("$GAME_RULES.")) { "$CHANGED: the 1.21.1 game rule type ${qualified.removePrefix("net.minecraft.world.level.")} has no 26.1.2 counterpart: $type" }
            if (qualified == GAME_RULES) {
                val owner = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                require(owner == null || (owner.extendedTypes.none { it === type } && owner.implementedTypes.none { it === type })) {
                    "$CHANGED: a project subclass of 1.21.1 GameRules is not read by 26.1.2 levels (ServerLevel.java:1857 reads the server's rules): ${owner!!.nameAsString}"
                }
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "GameRules" && creation.type.nameAsString !in NESTED) continue
            val owner = runCatching { creation.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            if (owner == GAME_RULES && freshWorlds.plan(project, creation, types, actions)) continue
            require(owner != GAME_RULES && !owner.startsWith("$GAME_RULES.")) { "$CHANGED: a 1.21.1 game rule set or value built by the project has no 26.1.2 counterpart: $creation" }
        }
        val consumedKeys = Collections.newSetFromMap(IdentityHashMap<Expression, Boolean>())
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (name !in CALL_NAMES || declared(call)) continue
            // A value's get()/set() is bound with its getRule call; any other get()/set() is not a game rule member here.
            if (name in setOf("get", "set") && (call.scope.orElse(null) as? MethodCallExpr)?.nameAsString != "getRule") continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType().qualifiedName
            if (name == "getGameRules" && resolved.numberOfParams == 0) {
                levelRules(project, call, owner, types, actions)
                continue
            }
            if (owner != GAME_RULES && !owner.startsWith("$GAME_RULES.")) continue
            when {
                owner == GAME_RULES && name in setOf("getBoolean", "getInt", "getRule") && call.arguments.size == 1 -> {
                    val keyExpression = call.getArgument(0)
                    val rule = modRule(keyExpression)?.let { mod -> Rule("mod", mod.legacyId, 0, "", 0, 0, false, integer = mod.integer, mod = true) }
                        ?: rule(keyExpression, call)
                    consumedKeys += keyExpression
                    val rules = call.scope.orElseThrow { IllegalArgumentException("An implicit 1.21.1 game rule receiver needs explicit transport: $call") }
                    val maybeClient = !serverRules(project, rules, types) &&
                        !(rule.key == "RULE_DAYLIGHT" && guardedLevelRules(rules, types))
                    if (name == "getRule") {
                        val parent = call.parentNode.orElse(null) as? MethodCallExpr
                        require(parent != null && parent.scope.orElse(null) === call) {
                            "$CHANGED: a 1.21.1 game rule value that escapes its read or write has no 26.1.2 counterpart: $call"
                        }
                        when {
                            parent.nameAsString == "get" && parent.arguments.isEmpty() -> read(project, parent, call, rule, maybeClient, actions)
                            parent.nameAsString == "set" && parent.arguments.size == 2 -> write(project, unit, parent, call, rule, actions)
                            else -> throw IllegalArgumentException("$CHANGED: only get() and set(value, server) of a 1.21.1 game rule value have a 26.1.2 counterpart: $parent")
                        }
                    } else read(project, call, call, rule, maybeClient, actions)
                }
                owner == GAME_RULES && name == "assignFrom" && call.arguments.size == 2 -> {
                    note(project, unit, call, "copies the rules through 26.1.2 GameRules#setAll (GameRules.java:148-158): each rule is assigned and, with a " +
                        "server, MinecraftServer#onGameRuleChanged runs (MinecraftServer.java:2186-2215: the 1.21.1 rule callbacks of " +
                        "GameRules.java:80-88, :104-110 and :129-135, plus the management notification and NeoForge GameRuleChangedEvent " +
                        "that vanilla 26.1.2 /gamerule also sends); 1.21.1 GameRules#assignFrom (GameRules.java:259-266) ran the callbacks in " +
                        "rule id order, 26.1.2 in rule map order")
                    actions += call to { call.setName("setAll") }
                }
                // getRule(...).get()/set(...) are bound with their getRule call above.
                owner.startsWith("$GAME_RULES.") && name in setOf("get", "set") && (call.scope.orElse(null) as? MethodCallExpr)?.nameAsString == "getRule" -> Unit
                else -> throw IllegalArgumentException("$CHANGED: 1.21.1 ${owner.removePrefix("net.minecraft.world.level.")}#$name has no 26.1.2 counterpart: $call")
            }
        }
        if (modRules.isNotEmpty()) for (expression in unit.findAll(FieldAccessExpr::class.java) + unit.findAll(NameExpr::class.java)) {
            if (declared(expression) || modRules.values.none { it.field == (expression as com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>).nameAsString }) continue
            val rule = modRule(expression) ?: continue
            require(expression in consumedKeys) {
                "$CHANGED: mod game rule key ${rule.owner}.${rule.field} used as a value (not read or written in place) has no 26.1.2 GameRule<T> transport: $expression"
            }
        }
        for (expression in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString.startsWith("RULE_") } +
            unit.findAll(NameExpr::class.java).filter { it.nameAsString.startsWith("RULE_") }) {
            val field = runCatching { (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration }
                .getOrNull() ?: continue
            if (!field.isField || field.asField().declaringType().qualifiedName != GAME_RULES || transported(expression)) continue
            require(expression in consumedKeys) {
                "$CHANGED: a 1.21.1 game rule key used as a value (not read or written in place) has no 26.1.2 GameRule<T> transport: $expression"
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            val owner = runCatching { reference.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            require(owner != GAME_RULES && !owner.startsWith("$GAME_RULES.")) { "$CHANGED: a method reference to 1.21.1 game rules needs explicit transport: $reference" }
        }
    }

    fun generated(project: Path): Map<Path, String> {
        val output = freshWorlds.generated(project).toMutableMap()
        if (key(project) in modUsers) {
            val pkg = packageName(project)
            output[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyModGameRules.java")] = template("LegacyModGameRules")
                .replace("@PACKAGE@", pkg).replace("@MODID@", Neo2612Datagen().modId(project))
        }
        if (key(project) !in users) return output
        val qualified = helper(project)
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyGameRules.java.template")) {
            "Missing game rules template"
        }.bufferedReader().use { it.readText() }
        output[project.resolve("src/main/java/${qualified.replace('.', '/')}.java")] = template.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        return output
    }

    private fun helper(project: Path) = "${packageName(project)}.LegacyGameRules"

    private fun packageName(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gamerules"

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
        "Missing game rules template $name"
    }.bufferedReader().use { it.readText() }

    /** The first mod rule of [project] registers the world value and language mixins. */
    private fun useMods(project: Path) {
        val registry = requireNotNull(mixins) { "Mod game rules need the generated mixin registry" }
        val helper = "${packageName(project)}.LegacyModGameRules"
        registry.register(project, Neo2612GeneratedMixins.Mixin("LegacyGameRuleFileMixin", template("LegacyGameRuleFileMixin").replace("@HELPER@", helper),
            "net.minecraft.world.level.storage.SavedDataStorage", "net/minecraft/world/level/storage/SavedDataStorage.java", STORAGE_SHA256, family = "1.21.1 game rules"))
        registry.register(project, Neo2612GeneratedMixins.Mixin("LegacyGameRuleLanguageMixin", template("LegacyGameRuleLanguageMixin").replace("@HELPER@", helper),
            "net.minecraft.client.resources.language.ClientLanguage", "net/minecraft/client/resources/language/ClientLanguage.java", LANGUAGE_SHA256,
            side = Neo2612GeneratedMixins.Side.CLIENT, family = "1.21.1 game rules"))
        registry.register(project, Neo2612GeneratedMixins.Mixin("LegacyGameRuleCommandMixin", template("LegacyGameRuleCommandMixin").replace("@HELPER@", helper),
            "net.minecraft.server.commands.GameRuleCommand", "net/minecraft/server/commands/GameRuleCommand.java", COMMAND_SHA256, family = "1.21.1 game rules"))
        registry.register(project, Neo2612GeneratedMixins.Mixin("LegacyGameRuleRecreateMixin", template("LegacyGameRuleRecreateMixin").replace("@HELPER@", helper),
            "net.minecraft.world.level.storage.LevelStorageSource", "net/minecraft/world/level/storage/LevelStorageSource.java", LEVEL_STORAGE_SHA256,
            family = "1.21.1 game rules"))
    }

    /** The mapped 26.1.2 rule of a vanilla `GameRules.RULE_*` key read in place. */
    private fun rule(expression: Expression, call: MethodCallExpr): Rule {
        val field = runCatching { (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration }
            .getOrNull()?.takeIf { it.isField && it.asField().isStatic && it.asField().declaringType().qualifiedName == GAME_RULES }
        require(field != null && (expression is FieldAccessExpr || expression is NameExpr)) {
            "$CHANGED: only a vanilla GameRules.RULE_* key has a 26.1.2 rule (a mod rule registered with 1.21.1 GameRules#register is " +
                "persisted under its 1.21.1 id, which GameRuleRegistryFix does not carry to a registered 26.1.2 GameRule): $call"
        }
        return requireNotNull(RULES[field!!.name]) {
            when (field.name) {
                "RULE_DOFIRETICK" -> "$CHANGED: 1.21.1 doFireTick (GameRules.java:35) became the integer fire_spread_radius_around_player (26.1.2 GameRules.java:39, GameRuleRegistryFix.java:26-41): $call"
                "RULE_SPAWN_CHUNK_RADIUS" -> "$CHANGED: 1.21.1 spawnChunkRadius (GameRules.java:199) has no 26.1.2 rule (GameRuleRegistryFix.java:43 removes it): $call"
                else -> "$CHANGED: 1.21.1 GameRules.${field.name} has no evidenced 26.1.2 rule: $call"
            }
        }
    }

    private fun read(project: Path, replaced: MethodCallExpr, source: MethodCallExpr, rule: Rule, maybeClient: Boolean, actions: MutableList<Pair<Node, () -> Unit>>) {
        require(!maybeClient || rule.clientExact) {
            "$CHANGED: a possibly client-side read of ${rule.id} has no exact 26.1.2 value (" + (if (rule.key == "RULE_DAYLIGHT")
                "the 1.21.1 client synced it from the day time, ClientLevel.java:261-263" else "its default value changed") + "): $replaced"
        }
        if (!rule.mod) functions?.reader(project, rule.id, replaced.toString())
        actions += replaced to {
            val rules = source.scope.orElseThrow()
            val get = MethodCallExpr(rules, "get", NodeList(target(source, rule)))
            val value = MethodCallExpr(get, if (rule.integer) "intValue" else "booleanValue")
            replaced.replace(if (rule.inverted) EnclosedExpr(UnaryExpr(value, UnaryExpr.Operator.LOGICAL_COMPLEMENT)) else value)
        }
    }

    private fun write(project: Path, unit: CompilationUnit, set: MethodCallExpr, source: MethodCallExpr, rule: Rule, actions: MutableList<Pair<Node, () -> Unit>>) {
        if (rule.min != null && !rule.mod) {
            val value = constant(set.getArgument(0))
            require(value != null && value >= rule.min && value <= rule.max!!) {
                "$CHANGED: 26.1.2 saves ${rule.field} through Codec.intRange(${rule.min}, ${rule.max}) (GameRules.java:189-201); only a constant value " +
                    "inside that range has an exact write: $set"
            }
        }
        if (!rule.mod) note(project, unit, set, "sets 26.1.2 GameRules.${rule.field} (GameRules.java:${rule.newLine}; 1.21.1 ${rule.key} \"${rule.id}\", GameRules.java:" +
            "${rule.line}, renamed by GameRuleRegistryFix.java:${rule.fixLine}) through GameRules#set (GameRules.java:133-142); with a server, " +
            "MinecraftServer#onGameRuleChanged (MinecraftServer.java:2186-2215) also sends the management notification and NeoForge " +
            "GameRuleChangedEvent that vanilla 26.1.2 /gamerule sends")
        actions += set to {
            val rules = source.scope.orElseThrow()
            val value = set.getArgument(0)
            val server = set.getArgument(1)
            val target = if (rule.inverted) UnaryExpr(EnclosedExpr(value), UnaryExpr.Operator.LOGICAL_COMPLEMENT) else value
            set.replace(MethodCallExpr(rules, "set", NodeList(target(source, rule), target, server)))
        }
    }

    /** The 26.1.2 rule of [rule]: the mod rule field itself (now a GameRule) or the mapped vanilla constant. */
    private fun target(source: MethodCallExpr, rule: Rule): Expression =
        if (rule.mod) source.getArgument(0).clone() else StaticJavaParser.parseExpression("$TARGET.${rule.field}")

    /** `getGameRules()`: server receivers keep the 26.1.2 method; any other level reads through the generated view. */
    private fun levelRules(project: Path, call: MethodCallExpr, owner: String, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        when {
            owner == MINECRAFT_SERVER -> Unit
            owner == LEVEL -> {
                val scope = call.scope.orElseThrow { IllegalArgumentException("An implicit Level#getGameRules receiver needs explicit transport: $call") }
                if (isServerLevel(scope, types)) return
                users.add(key(project))
                actions += call to {
                    val receiver = call.scope.orElseThrow()
                    call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper(project)), "of", NodeList(receiver)))
                }
            }
            platform(owner) -> {
                val helper = dataRules(project, call, types) ?: throw IllegalArgumentException("$CHANGED: 26.1.2 level data has no game rules (1.21.1 " +
                    "${owner.substringAfterLast('.')}#getGameRules; 26.1.2 ServerLevel.java:1857 and MinecraftServer.java:2233 hold them): $call")
                actions += call to { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "levelDataRules", NodeList(call.scope.orElseThrow()))) }
            }
        }
    }

    /** Whether [rules] is the world's rule set: `getGameRules()` of a server receiver, directly or through an unchanged local. */
    private fun serverRules(project: Path, rules: Expression, types: TypeSolver): Boolean = when (rules) {
        is EnclosedExpr -> serverRules(project, rules.inner, types)
        is MethodCallExpr -> rules.nameAsString == "getGameRules" && rules.arguments.isEmpty() && runCatching {
            val owner = Neo2612Resolution.method(rules, types).declaringType().qualifiedName
            owner == MINECRAFT_SERVER || owner == LEVEL && rules.scope.isPresent && isServerLevel(rules.scope.get(), types) ||
                platform(owner) && dataRules(project, rules, types) != null
        }.getOrDefault(false)
        is NameExpr -> runCatching {
            val variable = rules.resolve().toAst().orElse(null) as? VariableDeclarator
            val method = variable?.findAncestor(MethodDeclaration::class.java)?.orElse(null)
            variable != null && method != null && variable.initializer.isPresent &&
                method.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == rules.nameAsString } &&
                serverRules(project, variable.initializer.get(), types)
        }.getOrDefault(false)
        else -> false
    }

    private fun isServerLevel(expression: Expression, types: TypeSolver): Boolean {
        val type = runCatching { Neo2612Resolution.type(expression, types) }.getOrNull()?.takeIf { it.isReferenceType } ?: return false
        val declaration = type.asReferenceType().typeDeclaration.orElse(null) ?: return false
        return isA(declaration, SERVER_LEVEL)
    }

    /** The unmodified level passed to a helper has already passed the caller's client-side early return. */
    private fun guardedLevelRules(rules: Expression, types: TypeSolver): Boolean {
        val get = rules as? MethodCallExpr ?: return false
        if (get.nameAsString != "getGameRules" || get.arguments.isNotEmpty() ||
            runCatching { Neo2612Resolution.method(get, types).declaringType().qualifiedName }.getOrNull() != LEVEL) return false
        val parameter = levelParameter(get.scope.orElse(null)) ?: return false
        val method = parameter.parentNode.orElse(null) as? MethodDeclaration ?: return false
        if (modified(method, parameter)) return false
        if (afterClientExit(method, parameter, get, types)) return true
        val holder = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (method.isPublic || method.annotations.any { it.name.identifier != "Override" }) return false
        val owner = runCatching { holder.resolve() }.getOrNull() ?: return false
        if (!method.isPrivate && !isA(owner, "net.minecraft.world.level.block.entity.BlockEntity")) return false
        val target = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return false
        val index = method.parameters.indexOf(parameter)
        var found = false
        for (unit in units) {
            if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == method.nameAsString } ||
                unit.findAll(StringLiteralExpr::class.java).any { it.asString() == method.nameAsString }) return false
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != method.nameAsString || call.arguments.size != method.parameters.size) continue
                val called = runCatching { Neo2612Resolution.method(call, types).qualifiedSignature }.getOrNull() ?: return false
                if (called != target) continue
                val forwarded = levelParameter(call.getArgument(index)) ?: return false
                val caller = forwarded.parentNode.orElse(null) as? MethodDeclaration ?: return false
                if (modified(caller, forwarded) || !afterClientExit(caller, forwarded, call, types)) return false
                found = true
            }
        }
        return found
    }

    private fun levelParameter(expression: Expression?): Parameter? = (expression as? NameExpr)?.let {
        runCatching { it.resolve().toAst().orElse(null) as? Parameter }.getOrNull()
    }

    private fun modified(method: MethodDeclaration, parameter: Parameter): Boolean =
        method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == parameter.nameAsString }

    private fun afterClientExit(method: MethodDeclaration, parameter: Parameter, site: Node, types: TypeSolver): Boolean {
        val statements = method.body.orElse(null)?.statements ?: return false
        val branch = statements.firstOrNull() as? IfStmt ?: return false
        if (branch.elseStmt.isPresent || statements.drop(1).none { it === site || it.isAncestorOf(site) }) return false
        val exit = branch.thenStmt.let { if (it.isBlockStmt) it.asBlockStmt().statements.singleOrNull() else it }
        if (exit !is ReturnStmt) return false
        return when (val condition = branch.condition) {
            is MethodCallExpr -> condition.nameAsString == "isClientSide" && condition.arguments.isEmpty() &&
                levelParameter(condition.scope.orElse(null)) === parameter &&
                runCatching { Neo2612Resolution.method(condition, types).declaringType().qualifiedName }.getOrNull() == LEVEL
            is FieldAccessExpr -> condition.nameAsString == "isClientSide" && levelParameter(condition.scope) === parameter &&
                runCatching { condition.resolve().asField().declaringType().qualifiedName }.getOrNull() == LEVEL
            else -> false
        }
    }

    /** Project `getGameRules()` overrides of a level, level data or server, which 26.1.2 no longer reads. */
    private fun overrides(unit: CompilationUnit) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "getGameRules" || method.parameters.isNotEmpty() || method.isStatic || transported(method)) continue
            val holder = runCatching { method.resolve().declaringType() }.getOrNull() ?: continue
            require(OVERRIDE_OWNERS.none { isA(holder, it) }) {
                "$CHANGED: ${holder.qualifiedName} overrides 1.21.1 getGameRules(), which 26.1.2 levels no longer read (ServerLevel.java:1857 reads the server's rules): ${method.declarationAsString}"
            }
        }
    }

    /** The value of an int or boolean-free int literal, a negated one, or a project `static final int` initialised with one. */
    private fun constant(expression: Expression): Int? = when (expression) {
        is IntegerLiteralExpr -> runCatching { expression.asNumber().toInt() }.getOrNull()
        is EnclosedExpr -> constant(expression.inner)
        is UnaryExpr -> if (expression.operator == UnaryExpr.Operator.MINUS) constant(expression.expression)?.let { -it } else null
        else -> null
    }

    private fun note(project: Path, unit: CompilationUnit, node: Node, text: String) {
        val file = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElseGet {
            unit.types.firstOrNull { it.isAncestorOf(node) }?.fullyQualifiedName?.orElse(null) ?: "?"
        }
        val line = node.begin.map { it.line }.orElse(0)
        notes.getOrPut(key(project)) { linkedSetOf() } += ReportNote(SECTION, "`$file:$line` `${node.toString().replace(Regex("\\s+"), " ")}`: $text")
    }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    private fun platform(name: String) = name.startsWith("net.minecraft.") || name.startsWith("net.neoforged.")

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    /**
     * A 1.21.1 key ([key], persisted as [id], GameRules.java:[line]) and its 26.1.2 rule ([field], GameRules.java:[newLine]),
     * renamed by GameRuleRegistryFix.java:[fixLine]; [inverted] when the fix negates the value; [min]/[max] for an integer
     * rule's 26.1.2 codec range; [clientExact] when a 1.21.1 client level held the same default value.
     */
    private class Rule(val key: String, val id: String, val line: Int, val field: String, val newLine: Int, val fixLine: Int,
        val inverted: Boolean, val min: Int? = null, val max: Int? = null, val clientExact: Boolean = true,
        val integer: Boolean = min != null, val mod: Boolean = false)

    companion object {
        private const val GAME_RULES = "net.minecraft.world.level.GameRules"
        private const val TARGET = "net.minecraft.world.level.gamerules.GameRules"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        private const val MINECRAFT_SERVER = "net.minecraft.server.MinecraftServer"
        private const val SECTION = "26.1.2 game rules"
        /** minecraft-patched-26.1.2.126-sources.jar net/minecraft/world/level/storage/SavedDataStorage.java */
        private const val STORAGE_SHA256 = "9c954a5ba6f4cfa06ced123f96b77e8d91cecd223139001479c30165714c6de1"
        /** minecraft-patched-26.1.2.126-sources.jar net/minecraft/client/resources/language/ClientLanguage.java */
        private const val LANGUAGE_SHA256 = "64a44cf9984cf35a4b5bbcf8d6b1494e1e4d3f9796dacb8835521cb77b972f4b"
        /** minecraft-patched-26.1.2.126-sources.jar net/minecraft/server/commands/GameRuleCommand.java */
        private const val COMMAND_SHA256 = "0361f2aae191e68d61df972a0b77626c55a851f9f56263ed5ded5b30d5fff9b4"
        /** minecraft-patched-26.1.2.126-sources.jar net/minecraft/world/level/storage/LevelStorageSource.java */
        private const val LEVEL_STORAGE_SHA256 = "0cbb9969e781836c206347b8a42ee00ad19de04d7c9bca20738321f6c72708bc"
        /** The short ids of the 26.1.2 vanilla rules (GameRules.java:24-92), each a `/gamerule` literal (GameRuleCommand.java:20). */
        private val VANILLA_IDS = setOf("advance_time", "advance_weather", "allow_entering_nether_using_portals", "block_drops",
            "block_explosion_drop_decay", "command_blocks_work", "command_block_output", "drowning_damage", "elytra_movement_check",
            "ender_pearls_vanish_on_death", "entity_drops", "fall_damage", "fire_damage", "fire_spread_radius_around_player",
            "forgive_dead_players", "freeze_damage", "global_sound_events", "immediate_respawn", "keep_inventory", "lava_source_conversion",
            "limited_crafting", "locator_bar", "log_admin_commands", "max_block_modifications", "max_command_forks",
            "max_command_sequence_length", "max_entity_cramming", "max_minecart_speed", "max_snow_accumulation_height", "mob_drops",
            "mob_explosion_drop_decay", "mob_griefing", "natural_health_regeneration", "player_movement_check",
            "players_nether_portal_creative_delay", "players_nether_portal_default_delay", "players_sleeping_percentage",
            "projectiles_can_break_blocks", "pvp", "raids", "random_tick_speed", "reduced_debug_info", "respawn_radius",
            "send_command_feedback", "show_advancement_messages", "show_death_messages", "spawner_blocks_work", "spawn_mobs",
            "spawn_monsters", "spawn_patrols", "spawn_phantoms", "spawn_wandering_traders", "spawn_wardens",
            "spectators_generate_chunks", "spread_vines", "tnt_explodes", "tnt_explosion_drop_decay", "universal_anger",
            "water_source_conversion")
        private val CATEGORIES = setOf("PLAYER", "MOBS", "SPAWNING", "DROPS", "UPDATES", "CHAT", "MISC")
        private const val CHANGED = "1.21.1 GameRules (keys with typed values, GameRules.java:31) became 26.1.2 registered GameRule values of " +
            "net.minecraft.world.level.gamerules.GameRules (GameRules.java:22)"
        private const val MAX = Int.MAX_VALUE
        private val NESTED = setOf("Key", "BooleanValue", "IntegerValue", "Category", "Type", "Value", "GameRuleTypeVisitor", "VisitorCaller")
        private val CALL_NAMES = setOf("getGameRules", "getBoolean", "getInt", "getRule", "get", "set", "assignFrom", "register", "createTag", "copy",
            "visitGameRuleTypes", "setFrom", "serialize", "getCommandResult", "create", "getId", "getDescriptionId", "getCategory", "setFromArgument")
        private val OVERRIDE_OWNERS = listOf("net.minecraft.world.level.storage.LevelData", "net.minecraft.world.level.storage.WorldData", LEVEL, MINECRAFT_SERVER)

        /** Derived from 1.21.1 GameRules.java, 26.1.2 gamerules/GameRules.java and GameRuleRegistryFix.java (dat_gamerules_table.py). */
        private val RULES = listOf(
            Rule("RULE_MOBGRIEFING", "mobGriefing", 38, "MOB_GRIEFING", 61, 87, false),
            Rule("RULE_KEEPINVENTORY", "keepInventory", 41, "KEEP_INVENTORY", 46, 78, false),
            Rule("RULE_DOMOBSPAWNING", "doMobSpawning", 44, "SPAWN_MOBS", 81, 64, false),
            Rule("RULE_DOMOBLOOT", "doMobLoot", 47, "MOB_DROPS", 59, 63, false),
            Rule("RULE_PROJECTILESCANBREAKBLOCKS", "projectilesCanBreakBlocks", 50, "PROJECTILES_CAN_BREAK_BLOCKS", 71, 96, false),
            Rule("RULE_DOBLOCKDROPS", "doTileDrops", 53, "BLOCK_DROPS", 29, 66, false),
            Rule("RULE_DOENTITYDROPS", "doEntityDrops", 56, "ENTITY_DROPS", 36, 59, false),
            Rule("RULE_COMMANDBLOCKOUTPUT", "commandBlockOutput", 59, "COMMAND_BLOCK_OUTPUT", 32, 51, false),
            Rule("RULE_NATURAL_REGENERATION", "naturalRegeneration", 62, "NATURAL_HEALTH_REGENERATION", 62, 88, false),
            Rule("RULE_DAYLIGHT", "doDaylightCycle", 65, "ADVANCE_TIME", 24, 58, false, clientExact = false),
            Rule("RULE_LOGADMINCOMMANDS", "logAdminCommands", 68, "LOG_ADMIN_COMMANDS", 50, 81, false),
            Rule("RULE_SHOWDEATHMESSAGES", "showDeathMessages", 71, "SHOW_DEATH_MESSAGES", 79, 101, false),
            Rule("RULE_RANDOMTICKING", "randomTickSpeed", 74, "RANDOM_TICK_SPEED", 74, 98, false, 0, MAX),
            Rule("RULE_SENDCOMMANDFEEDBACK", "sendCommandFeedback", 77, "SEND_COMMAND_FEEDBACK", 77, 100, false),
            Rule("RULE_REDUCEDDEBUGINFO", "reducedDebugInfo", 80, "REDUCED_DEBUG_INFO", 75, 99, false),
            Rule("RULE_SPECTATORSGENERATECHUNKS", "spectatorsGenerateChunks", 89, "SPECTATORS_GENERATE_CHUNKS", 87, 106, false),
            Rule("RULE_SPAWN_RADIUS", "spawnRadius", 92, "RESPAWN_RADIUS", 76, 104, false, 0, MAX),
            Rule("RULE_DISABLE_ELYTRA_MOVEMENT_CHECK", "disableElytraMovementCheck", 95, "ELYTRA_MOVEMENT_CHECK", 34, 55, true),
            Rule("RULE_MAX_ENTITY_CRAMMING", "maxEntityCramming", 98, "MAX_ENTITY_CRAMMING", 54, 84, false, 0, MAX),
            Rule("RULE_WEATHER_CYCLE", "doWeatherCycle", 101, "ADVANCE_WEATHER", 25, 70, false),
            Rule("RULE_LIMITED_CRAFTING", "doLimitedCrafting", 104, "LIMITED_CRAFTING", 48, 62, false),
            Rule("RULE_MAX_COMMAND_CHAIN_LENGTH", "maxCommandChainLength", 111, "MAX_COMMAND_SEQUENCE_LENGTH", 53, 82, false, 0, MAX),
            Rule("RULE_MAX_COMMAND_FORK_COUNT", "maxCommandForkCount", 114, "MAX_COMMAND_FORKS", 52, 83, false, 0, MAX),
            Rule("RULE_COMMAND_MODIFICATION_BLOCK_LIMIT", "commandModificationBlockLimit", 117, "MAX_BLOCK_MODIFICATIONS", 51, 54, false, 1, MAX),
            Rule("RULE_ANNOUNCE_ADVANCEMENTS", "announceAdvancements", 120, "SHOW_ADVANCEMENT_MESSAGES", 78, 49, false),
            Rule("RULE_DISABLE_RAIDS", "disableRaids", 123, "RAIDS", 73, 57, true),
            Rule("RULE_DOINSOMNIA", "doInsomnia", 126, "SPAWN_PHANTOMS", 84, 61, false),
            Rule("RULE_DO_IMMEDIATE_RESPAWN", "doImmediateRespawn", 129, "IMMEDIATE_RESPAWN", 45, 60, false),
            Rule("RULE_PLAYERS_NETHER_PORTAL_DEFAULT_DELAY", "playersNetherPortalDefaultDelay", 136, "PLAYERS_NETHER_PORTAL_DEFAULT_DELAY", 67, 92, false, 0, MAX),
            Rule("RULE_PLAYERS_NETHER_PORTAL_CREATIVE_DELAY", "playersNetherPortalCreativeDelay", 139, "PLAYERS_NETHER_PORTAL_CREATIVE_DELAY", 64, 89, false, 0, MAX,
                clientExact = false),
            Rule("RULE_DROWNING_DAMAGE", "drowningDamage", 142, "DROWNING_DAMAGE", 33, 71, false),
            Rule("RULE_FALL_DAMAGE", "fallDamage", 145, "FALL_DAMAGE", 37, 73, false),
            Rule("RULE_FIRE_DAMAGE", "fireDamage", 148, "FIRE_DAMAGE", 38, 74, false),
            Rule("RULE_FREEZE_DAMAGE", "freezeDamage", 151, "FREEZE_DAMAGE", 43, 76, false),
            Rule("RULE_DO_PATROL_SPAWNING", "doPatrolSpawning", 154, "SPAWN_PATROLS", 83, 65, false),
            Rule("RULE_DO_TRADER_SPAWNING", "doTraderSpawning", 157, "SPAWN_WANDERING_TRADERS", 85, 67, false),
            Rule("RULE_DO_WARDEN_SPAWNING", "doWardenSpawning", 160, "SPAWN_WARDENS", 86, 69, false),
            Rule("RULE_FORGIVE_DEAD_PLAYERS", "forgiveDeadPlayers", 163, "FORGIVE_DEAD_PLAYERS", 42, 75, false),
            Rule("RULE_UNIVERSAL_ANGER", "universalAnger", 166, "UNIVERSAL_ANGER", 91, 109, false),
            Rule("RULE_PLAYERS_SLEEPING_PERCENTAGE", "playersSleepingPercentage", 169, "PLAYERS_SLEEPING_PERCENTAGE", 70, 95, false, 0, MAX),
            Rule("RULE_BLOCK_EXPLOSION_DROP_DECAY", "blockExplosionDropDecay", 172, "BLOCK_EXPLOSION_DROP_DECAY", 30, 50, false),
            Rule("RULE_MOB_EXPLOSION_DROP_DECAY", "mobExplosionDropDecay", 175, "MOB_EXPLOSION_DROP_DECAY", 60, 86, false),
            Rule("RULE_TNT_EXPLOSION_DROP_DECAY", "tntExplosionDropDecay", 178, "TNT_EXPLOSION_DROP_DECAY", 90, 108, false),
            Rule("RULE_SNOW_ACCUMULATION_HEIGHT", "snowAccumulationHeight", 181, "MAX_SNOW_ACCUMULATION_HEIGHT", 58, 102, false, 0, 8),
            Rule("RULE_WATER_SOURCE_CONVERSION", "waterSourceConversion", 184, "WATER_SOURCE_CONVERSION", 92, 110, false),
            Rule("RULE_LAVA_SOURCE_CONVERSION", "lavaSourceConversion", 187, "LAVA_SOURCE_CONVERSION", 47, 79, false),
            Rule("RULE_GLOBAL_SOUND_EVENTS", "globalSoundEvents", 190, "GLOBAL_SOUND_EVENTS", 44, 77, false),
            Rule("RULE_DO_VINES_SPREAD", "doVinesSpread", 193, "SPREAD_VINES", 88, 68, false),
            Rule("RULE_ENDER_PEARLS_VANISH_ON_DEATH", "enderPearlsVanishOnDeath", 196, "ENDER_PEARLS_VANISH_ON_DEATH", 35, 72, false)
        ).associateBy { it.key }

        /** Source APIs this family migrates, for the per-file symbol gate. */
        val names = listOf(GAME_RULES)

        /**
         * A 1.21.1 vanilla rule name ([legacyId], GameRules.java:[line]) and the 26.1.2 rule `minecraft:`[id] (GameRules.java:[newLine])
         * GameRuleRegistryFix.java:[fixLine] renames its saved value to; [inverted] when the fix negates it; [min]/[max] bound an
         * integer rule's 26.1.2 value (its command argument and codec).
         */
        internal class Renamed(val legacyId: String, val id: String, val line: Int, val newLine: Int, val fixLine: Int, val inverted: Boolean,
            val integer: Boolean, val min: Int?, val max: Int?)

        /** The 26.1.2 rule of the 1.21.1 vanilla rule named [legacyId], or null when [RULES] has none (dropped, folded or not vanilla). */
        internal fun renamed(legacyId: String): Renamed? = RULES.values.firstOrNull { it.id == legacyId }?.let {
            val id = it.field.lowercase()
            check(id in VANILLA_IDS) { "26.1.2 rule id of ${it.field} is not a GameRules.java:24-92 id" }
            Renamed(it.id, id, it.line, it.newLine, it.fixLine, it.inverted, it.integer, it.min, it.max)
        }
    }
}
