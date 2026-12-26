package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.Resolvable
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/**
 * Server, player and command members that 26.1.2 removed. Evidence is the NeoForge-patched sources of both versions.
 *
 * Exact transports:
 * - `Entity#getServer()` (1.21.1 Entity.java:2917, `level().getServer()`; overridden only by NeoForge `FakePlayer`,
 *   FakePlayer.java:136, with `ServerLifecycleHooks.getCurrentServer()`) is gone in 26.1.2. `LegacyServerApis.getServer`
 *   runs that dispatch on 26.1.2 `Level#getServer()` (Level.java:168, ServerLevel.java:1321) and NeoForge 26.1.2
 *   `ServerLifecycleHooks.getCurrentServer()` (:130); `super.getServer()` takes the body of the overridden method.
 * - `Player#displayClientMessage(Component, boolean)` on a `ServerPlayer` receiver: 1.21.1 ServerPlayer.java:1383 calls
 *   `sendSystemMessage(component, overlay)` (FakePlayer.java:97 does nothing); 26.1.2 keeps
 *   `ServerPlayer#sendSystemMessage(Component, boolean)` (:1917, FakePlayer.java:96 does nothing). Other receivers
 *   (`LocalPlayer`, `Player`) dispatch to client code and stay with that family.
 * - Permission levels. 1.21.1 compared integers (`CommandSourceStack#hasPermission`, :390 `permissionLevel >= n`;
 *   `Entity#hasPermissions`, :3110 `getPermissionLevel() >= n`, ServerPlayer.java:1669 the profile's op level);
 *   26.1.2 checks `Permission.HasCommandLevel` against level-based permission sets (LevelBasedPermissionSet.java,
 *   `level >= n` for levels 0..4; `MinecraftServer#getProfilePermissions` returns the op level's set). A constant level
 *   1..4 becomes `permissions().hasPermission(Permissions.COMMANDS_*)`; `withPermission(n)` with a constant 0..4 takes
 *   `LevelBasedPermissionSet.forLevel(PermissionLevel.*)`. A player's level is read through a `Player` receiver (the only
 *   1.21.1 `getPermissionLevel` overrides are ServerPlayer's and LocalPlayer's, whose 26.1.2 `permissions()` hold the same
 *   level). Dynamic player thresholds use the same checks with explicit legacy bounds. Non-player receivers and
 *   project `getPermissionLevel()` overrides still fail closed.
 * - `new ServerBossEvent(name, color, overlay)` drew its id from Mth's private, process-wide, thread-safe, unseeded
 *   source (1.21.1 ServerBossEvent.java:20, Mth.java:37, :297); 26.1.2 takes the id (ServerBossEvent.java:20) and keeps only
 *   `Mth#createInsecureUUID(RandomSource)` (:320): `LegacyServerApis.createInsecureUUID()` draws it the same way.
 * - `PlayerList#op(GameProfile)` (1.21.1 PlayerList.java:601-608) is 26.1.2 `op(NameAndId)` (:554-570) over the profile;
 *   `deop(GameProfile)` (:610-617) resent the permission level even when nothing was removed, which 26.1.2 `deop(NameAndId)`
 *   (:572-580) no longer does: `LegacyServerApis.deop` runs the 1.21.1 body. The ops.json write policy and the event payload
 *   are 26.1.2 platform changes vanilla /op and /deop share, listed per site.
 * - A project class extending `Entity` itself gains the 1.21.1 inherited `hurt` body as `hurtServer`/`hurtClient`
 *   ([Neo2612EntityHurtDefaults]).
 *
 * Accepted 26.1.2 platform changes, listed per site in the report notes (round 4 lead decisions 1 and 3):
 * - `Level#getSharedSpawnPos()` becomes `getRespawnData().pos()`; the note states the world-border clamp difference.
 * - `NaturalSpawner#spawnForChunk(level, chunk, state, friendlies, enemies, passives)` becomes
 *   `spawnForChunk(level, chunk, state, getFilteredSpawningCategories(state, friendlies, enemies, passives))`; the state
 *   must be a variable because the 26.1.2 form reads it twice.
 *
 * Every other member below changed its meaning and fails closed with its evidence ([GATES], [REMOVED_TYPES]).
 * Day time, weather, dragon fights, chunk tickets, paletted containers, border delegates, carvers and structure starts are
 * transported by [Neo2612LevelInternals]; the shapes it transports are exempt from the removed-type scans here.
 */
internal class Neo2612ServerApis(
    private val units: List<CompilationUnit>,
    private val serverPackage: (Path) -> String,
    private val template: (String, Path) -> String,
    private val widenings: Neo2612AccessWidenings = Neo2612AccessWidenings(),
    /** Registers a generated mixin for the project ([Neo2612GeneratedMixins.register]). */
    private val mixin: (Path, Neo2612GeneratedMixins.Mixin) -> Unit = { _, _ -> }
) {
    private val used = mutableSetOf<Path>()
    private val derivedChecked = mutableSetOf<Path>()
    private var projectChecked = false
    private val notes = mutableMapOf<Path, MutableSet<com.modporter.core.pipeline.ReportNote>>()
    private val levels = Neo2612LevelInternals(units, widenings)
    private val mirror = Neo2612MirrorEffects(units)
    private val moonPhases = Neo2612MoonPhases(units)

    /** Nodes the project level data contracts transport as a whole, which the game rule gates skip ([Neo2612LegacyLevelData.transported]). */
    fun gameRulesTransported(node: Node): Boolean = levels.legacyData.transported(node) || levels.legacyClock.transported(node)
    internal val legacyLevelData: Neo2612LegacyLevelData get() = levels.legacyData
    internal val legacyClock: Neo2612LegacyClock get() = levels.legacyClock

    /**
     * The helper class replacing a server level data `getGameRules()` call proven to read the world rules
     * ([Neo2612LegacyLevelData.serverDataRules]) with `levelDataRules(data)`, or null.
     */
    fun dataRules(project: Path, call: MethodCallExpr, types: TypeSolver): String? {
        if (!levels.legacyData.serverDataRules(call, types)) return null
        used.add(key(project))
        return "${serverPackage(project)}.LegacyServerApis"
    }

    /** Whether [unit] is part of a proven mirror-effects flow owned by [Neo2612MirrorEffects]. */
    fun ownsMirrorEffects(unit: CompilationUnit, types: TypeSolver): Boolean = mirror.ownsUnit(unit, types)

    /** Report notes of the accepted 26.1.2 platform changes, one per site. */
    fun notes(project: Path): List<com.modporter.core.pipeline.ReportNote> = notes[key(project)].orEmpty().toList() + mirror.notes(project)

    private fun note(project: Path, unit: CompilationUnit, node: Node, section: String, text: String) {
        // Units are parsed from text: a site is named by its top-level type, as the recipe lookup notes do.
        val file = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElseGet {
            unit.types.firstOrNull { it.isAncestorOf(node) }?.fullyQualifiedName?.orElse(null) ?: "?"
        }
        val line = node.begin.map { it.line }.orElse(0)
        notes.getOrPut(key(project)) { linkedSetOf() } += com.modporter.core.pipeline.ReportNote(section,
            "`$file:$line` `${node.toString().replace(Regex("\\s+"), " ")}`: $text")
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val helper = { "${serverPackage(project)}.LegacyServerApis" }
        fun use() { used.add(key(project)) }
        if (!projectChecked) { projectChecked = true; overrides() }
        levels.project = project
        if (derivedChecked.add(key(project))) {
            levels.generatedMixins(project) { template(it, project) }.forEach { mixin(project, it) }
            // Round 14 design D: the legacy day time clocks' mixins.
            levels.legacyClock.mixins(project, serverPackage(project)) { template(it, project) }.forEach { mixin(project, it) }
        }
        levels.plan(unit, types, actions, helper, { use() }, { node, section, text -> note(project, unit, node, section, text) }) {
            mixin(project, Neo2612LevelInternals.naturalSyncMixin { template(it, project) })
        }
        moonPhases.plan(project, unit, types, levels, actions, helper, { use() }) { node, section, text -> note(project, unit, node, section, text) }
        levels.legacyClock.plan(project, unit, types, actions, helper, { use() }) { node, section, text -> note(project, unit, node, section, text) }
        mirror.plan(project, unit, types, actions, helper, { use() }, { template(it, project) }) { mixin(project, it) }
        for (import in unit.imports) {
            val name = import.nameAsString
            REMOVED_TYPES.entries.firstOrNull { (type, _) -> name == type || name.startsWith("$type.") }?.let { (_, message) ->
                throw IllegalArgumentException("$message: import $name")
            }
        }
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            val name = type.nameAsString
            if (name !in TYPE_NAMES || levels.transported(type)) continue
            val qualified = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            removed(qualified)?.let { throw IllegalArgumentException("$it: $type") }
            require(!(qualified == TICKET_TYPE && type.typeArguments.isPresent)) {
                "1.21.1 TicketType<T> (TicketType.java:21-25) keyed region tickets by a comparator over T with an optional timeout; 26.1.2 TicketType " +
                    "(TicketType.java:10) is a registered record (timeout, flags, forceNaturalSpawning) whose tickets carry no key: $type"
            }
        }
        for (expression in unit.findAll(FieldAccessExpr::class.java)) {
            if (expression.nameAsString !in FIELD_NAMES && expression.scope.toString().substringAfterLast('.') !in TYPE_NAMES) continue
            if (levels.transported(expression)) continue
            val field = runCatching { expression.resolve() }.getOrNull() ?: continue
            val owner = runCatching { field.asField().declaringType().qualifiedName }.getOrNull() ?: continue
            removed(owner)?.let { throw IllegalArgumentException("$it: $expression") }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString == "CommandSourceStack" && creation.arguments.size in setOf(9, 14)) {
                val constructor = runCatching { creation.resolve() }.getOrNull()
                val isCommandSourceStack = constructor?.declaringType()?.qualifiedName == COMMAND_SOURCE_STACK ||
                    (constructor == null && unit.imports.any { !it.isStatic && it.nameAsString == COMMAND_SOURCE_STACK })
                val param4IsInt = constructor?.let { it.numberOfParams == creation.arguments.size && it.getParam(4).type.describe() == "int" } ?: false
                if (isCommandSourceStack && param4IsInt) {
                    val permExpr = creation.getArgument(4)
                    val permLevel = constant(permExpr)
                    val arg0 = creation.getArgument(0)
                    val arg0IsEntity = runCatching {
                        val t = Neo2612Resolution.type(arg0, types)
                        t.isReferenceType && isA(t.asReferenceType().typeDeclaration.orElseThrow(), ENTITY)
                    }.getOrDefault(false)
                    if (permLevel == null || arg0IsEntity) use()
                    actions += creation to {
                        val newPerm = if (permLevel != null && permLevel in 0..4) {
                            StaticJavaParser.parseExpression<Expression>(
                                "net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(net.minecraft.server.permissions.PermissionLevel.${LEVELS[permLevel]})"
                            )
                        } else {
                            MethodCallExpr(StaticJavaParser.parseExpression(helper()), "permissionSet", NodeList(permExpr.clone()))
                        }
                        creation.setArgument(4, newPerm)
                        if (arg0IsEntity) {
                            creation.setArgument(0, MethodCallExpr(StaticJavaParser.parseExpression(helper()), "commandSource", NodeList(arg0.clone())))
                        }
                    }
                    continue
                }
            }
            if (creation.type.nameAsString !in TYPE_NAMES || levels.transported(creation)) continue
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: continue
            val owner = constructor.declaringType().qualifiedName
            removed(owner)?.let { throw IllegalArgumentException("$it: $creation") }
            if (owner == BOSS_EVENT && parameters(constructor) == BOSS_PARAMETERS) {
                use()
                actions += creation to { creation.arguments.add(0, StaticJavaParser.parseExpression("${helper()}.createInsecureUUID()")) }
            }
        }
        for (call in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) {
            if (call.isThis || call.arguments.size != 3) continue
            val constructor = runCatching { call.resolve() }.getOrNull() ?: continue
            if (constructor.declaringType().qualifiedName != BOSS_EVENT || parameters(constructor) != BOSS_PARAMETERS) continue
            use()
            actions += call to { call.arguments.add(0, StaticJavaParser.parseExpression("${helper()}.createInsecureUUID()")) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (name !in CALL_NAMES) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            val params = parameters(resolved)
            removed(owner.qualifiedName)?.let { throw IllegalArgumentException("$it: $call") }
            // An effects id carried into a client level effects override passes the dimension type key (Neo2612MirrorEffects).
            // A comparison with a constant effects id is the legacy clock's (round 14 design D), checked before the mirror's carrier proof.
            if (name == "effectsLocation" && (levels.legacyClock.effectsEntry(project, call) || mirror.entry(call, types))) continue
            GATES.firstOrNull { it.name == name && (it.parameters == null || it.parameters == params) && platform(owner.qualifiedName) && isA(owner, it.owner) }
                ?.let { throw IllegalArgumentException("${it.message}: $call") }
            when (name) {
                "getServer" -> if (params.isEmpty() && owner.qualifiedName in SERVER_OWNERS) { use(); getServer(call, owner.qualifiedName, helper, actions) }
                // Neo2612PlayerContracts handles calls bound to Player itself; a ServerPlayer receiver binds to its override.
                "displayClientMessage" -> if (params == listOf(COMPONENT, "boolean") && owner.qualifiedName != PLAYER && isA(owner, PLAYER) && platform(owner.qualifiedName) &&
                    receiverIs(call, SERVER_PLAYER, types)) actions += call to { call.setName("sendSystemMessage") }
                // A member declared by CommandSourceStack (or a subclass) is only found on such a receiver (JLS 15.12.1); JavaParser types an
                // implicit Brigadier requirement lambda parameter as `? super CommandSourceStack`, which is no reference type.
                "hasPermission" -> if (params == listOf("int") && (isA(owner, COMMAND_SOURCE_STACK) || receiverIs(call, COMMAND_SOURCE_STACK, types))) {
                    val level = constant(call.getArgument(0))
                    val publicLevel = level == 0 && publicCommandRequirement(call, types)
                    require(publicLevel || level != null && level in 1..4) { "1.21.1 CommandSourceStack#hasPermission(int) compared levels (CommandSourceStack.java:390); 26.1.2 checks " +
                        "Permission.HasCommandLevel against permission sets (PermissionLevel.byId clamps to 0..4, NO_PERMISSIONS refuses level 0): " +
                        "only a constant level 1..4 has an exact Permissions.COMMANDS_* check: $call" }
                    if (publicLevel) note(project, unit, call, "Public command requirements",
                        "checks the 26.1.2 ALL level for ordinary command sources and rejects the target's NO_PERMISSIONS set")
                    actions += call to { permissionCheck(call, level!!) }
                }
                "hasPermissions" -> if (params == listOf("int") && owner.qualifiedName == ENTITY) {
                    val level = constant(call.getArgument(0))
                    val receiver = call.scope.orElse(null)
                    require(receiverIs(call, PLAYER, types) && (receiver !is SuperExpr || receiver.typeName.isEmpty)) {
                        "1.21.1 Entity#hasPermissions(int) compared getPermissionLevel(); only a Player receiver has " +
                            "an equivalent permissions() check in 26.1.2: $call"
                    }
                    if (level != null && level in 1..4) {
                        actions += call to { permissionCheck(call, level) }
                    } else {
                        use()
                        note(project, unit, call, "Player permission thresholds",
                            "preserves the legacy comparison for dynamic levels, including zero and values outside 0..4")
                        actions += call to {
                            val scope = call.scope.orElse(null)
                            call.setScope(StaticJavaParser.parseExpression(helper()))
                            call.arguments.add(0, if (scope == null || scope is SuperExpr) ThisExpr() else scope)
                        }
                    }
                }
                "getSharedSpawnPos" -> if (params.isEmpty() && isA(owner, LEVEL) && platform(owner.qualifiedName)) {
                    note(project, unit, call, SPAWN, "reads 26.1.2 Level#getRespawnData().pos() (ServerLevel.java:1512: the server's effective respawn " +
                        "data, its position clamped to the respawn dimension's world border, MinecraftServer.java:1192-1194); 1.21.1 Level#getSharedSpawnPos " +
                        "(Level.java:827) clamped the spawn to this level's own world border, so the two differ only when the spawn lies outside this " +
                        "level's border but not the respawn dimension's, or the other way round (round 4 lead decision 1)")
                    actions += call to {
                        call.setName("getRespawnData")
                        val placeholder = NullLiteralExpr()
                        call.replace(placeholder)
                        placeholder.replace(MethodCallExpr(call, "pos"))
                    }
                }
                "spawnForChunk" -> if (owner.qualifiedName == NATURAL_SPAWNER && params.size == 6) {
                    val state = call.getArgument(2)
                    require(state is NameExpr) { "NaturalSpawner#spawnForChunk's spawn state is read twice by the 26.1.2 form " +
                        "(spawnForChunk(level, chunk, state, getFilteredSpawningCategories(state, ...))); it must be a variable: $call" }
                    note(project, unit, call, SPAWNING, "spawns the categories 26.1.2 NaturalSpawner#getFilteredSpawningCategories (NaturalSpawner.java:101) " +
                        "selects before spawning (the same flags and global mob cap as 1.21.1 NaturalSpawner.java:103, which tested each category's cap " +
                        "just before spawning it) (round 4 lead decision 3)")
                    actions += call to {
                        val flags = (3..5).map { call.getArgument(it) }
                        val filtered = MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.world.level.NaturalSpawner"), "getFilteredSpawningCategories",
                            com.github.javaparser.ast.NodeList<Expression>(state.clone(), flags[0], flags[1], flags[2]))
                        while (call.arguments.size > 3) call.arguments.removeAt(3)
                        call.addArgument(filtered)
                    }
                }
                "op", "deop" -> if (params == listOf(GAME_PROFILE) && owner.qualifiedName == PLAYER_LIST) {
                    note(project, unit, call, OPERATORS, OPERATOR_NOTE)
                    if (name == "op") actions += call to {
                        // 1.21.1 op(GameProfile) (PlayerList.java:601-608) is 26.1.2 op(NameAndId) (:554-570) over the profile's id and name.
                        call.setArgument(0, ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType("net.minecraft.server.players.NameAndId"),
                            com.github.javaparser.ast.NodeList<Expression>(call.getArgument(0))))
                    } else {
                        val scope = call.scope.orElse(null)
                        require(scope != null && scope !is SuperExpr) { "An implicit or super PlayerList#deop(GameProfile) receiver needs explicit transport: $call" }
                        use()
                        actions += call to { call.setScope(StaticJavaParser.parseExpression(helper())); call.arguments.add(0, scope) }
                    }
                }
                "withPermission" -> if (params == listOf("int") && owner.qualifiedName == COMMAND_SOURCE_STACK) {
                    val level = constant(call.getArgument(0))
                    require(level != null && level in 0..4) { "1.21.1 CommandSourceStack#withPermission(int) (CommandSourceStack.java:257) took any level; 26.1.2 takes a " +
                        "PermissionSet (:261): only a constant level 0..4 has its level-based set: $call" }
                    actions += call to {
                        call.setArgument(0, StaticJavaParser.parseExpression(
                            "net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(net.minecraft.server.permissions.PermissionLevel.${LEVELS[level!!]})"))
                    }
                }
                "getOffspringColor" -> if (params == listOf(ANIMAL, ANIMAL) && isA(owner, SHEEP) && platform(owner.qualifiedName)) {
                    val scope = call.scope.orElse(null)
                    require(scope == null || scope !is SuperExpr || scope.typeName.isEmpty) {
                        "A qualified super.getOffspringColor() needs explicit transport: $call"
                    }
                    use()
                    actions += call to {
                        val first = call.getArgument(0).clone()
                        val second = call.getArgument(1).clone()
                        call.setScope(StaticJavaParser.parseExpression(helper()))
                        call.setName("offspringColor")
                        call.arguments.clear()
                        if (scope != null && scope !is ThisExpr && scope !is SuperExpr) {
                            call.addArgument(scope)
                        }
                        call.addArgument(first)
                        call.addArgument(second)
                    }
                }
                "isDamageSourceBlocked" -> if (params == listOf(DAMAGE_SOURCE) && isA(owner, LIVING_ENTITY) && platform(owner.qualifiedName)) {
                    val scope = call.scope.orElse(null)
                    if (scope == null) {
                        require(enclosingClass(call) != null) { "An implicit isDamageSourceBlocked() receiver outside its own class needs explicit transport: $call" }
                    } else if (scope is SuperExpr) {
                        require(scope.typeName.isEmpty) { "A qualified super.isDamageSourceBlocked() needs explicit transport: $call" }
                    }
                    use()
                    actions += call to {
                        val source = call.getArgument(0).clone()
                        val target = if (scope == null || scope is ThisExpr || scope is SuperExpr) ThisExpr() else scope
                        call.setScope(StaticJavaParser.parseExpression(helper()))
                        call.setName("damageSourceBlocked")
                        call.arguments.clear()
                        call.addArgument(target)
                        call.addArgument(source)
                    }
                }
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in REFERENCE_NAMES }) {
            val resolved = runCatching { reference.resolve() }.getOrNull()
            val ownerDecl = resolved?.declaringType()
                ?: (reference.scope as? TypeExpr)?.let { runCatching { it.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() }
                ?: runCatching { reference.scope.calculateResolvedType().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
                ?: continue
            val owner = ownerDecl.qualifiedName
            require(!(platform(owner) && when (reference.identifier) {
                "getServer" -> owner in SERVER_OWNERS && resolved?.numberOfParams == 0
                "displayClientMessage" -> isA(ownerDecl, PLAYER)
                "getDayTime", "setDayTime", "setWeatherParameters" -> owner == LEVEL || owner == SERVER_LEVEL
                "op", "deop" -> owner == PLAYER_LIST
                "effectsLocation" -> owner == "net.minecraft.world.level.dimension.DimensionType"
                "getOffspringColor" -> isA(ownerDecl, SHEEP)
                "isDamageSourceBlocked" -> isA(ownerDecl, LIVING_ENTITY)
                else -> owner == COMMAND_SOURCE_STACK || owner == ENTITY
            })) { "A method reference to the removed ${owner.substringAfterLast('.')}#${reference.identifier} needs explicit transport: $reference" }
        }
    }

    fun generated(project: Path): Map<Path, String> {
        // The data generator bootstrap of the fixed-time dimension types' generated timelines (Neo2612DimensionTypes.fixedTimeline).
        val pkg = serverPackage(project)
        // Round 14 design D: the legacy day time clocks' classes and data.
        val timelines = levels.generatedTimelines().mapKeys { project.resolve("src/main/java/${it.key}") } + mirror.generated(project) { template(it, project) } +
            levels.legacyClock.generated(project, pkg, levels.timelineSets) { template(it, project) }
        if (key(project) !in used) return timelines
        // The project's own 1.21.1 natural flags for LegacyServerApis.natural (Neo2612LevelInternals.naturalReads).
        val flags = Neo2612LevelInternals.declaredNaturalFlags(project)
        fun ids(natural: Boolean) = flags.filterValues { it == natural }.keys.joinToString(", ") { "Identifier.parse(\"$it\")" }
        // The project level data classes' weather overrides and rules (Neo2612LegacyLevelData, round 14 task 3).
        val source = (levels.legacyData.apiPlaceholders() + levels.legacyClock.apiPlaceholders(project, pkg)).entries
            .fold(template("LegacyServerApis", project)) { text, (key, value) -> text.replace(key, value) }
        return timelines + mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyServerApis.java") to
            source.replace("@PACKAGE@", pkg).replace("@NATURAL_TYPES@", ids(true)).replace("@UNNATURAL_TYPES@", ids(false)))
    }

    /** Project overrides of removed members that the 26.1.2 replacements no longer reach. */
    private fun overrides() {
        for (method in units.flatMap { it.findAll(MethodDeclaration::class.java) }) {
            val signature = OVERRIDES[method.nameAsString] ?: continue
            if (method.isStatic || method.parameters.size != signature.second.size) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (parameters(resolved) != signature.second) continue
            val holder = runCatching { resolved.declaringType() }.getOrNull() ?: continue
            require(!isA(holder, signature.first)) {
                "${holder.qualifiedName} overrides 1.21.1 ${signature.first.substringAfterLast('.')}#${method.nameAsString}, which 26.1.2 removed; " +
                    "the transported callers would no longer reach it: ${method.declarationAsString}"
            }
        }
    }

    private fun getServer(call: MethodCallExpr, owner: String, helper: () -> String, actions: MutableList<Pair<Node, () -> Unit>>) {
        val scope = call.scope.orElse(null)
        when {
            // super.getServer() runs the overridden 1.21.1 body itself.
            scope is SuperExpr -> {
                require(scope.typeName.isEmpty) { "A qualified super.getServer() needs explicit transport: $call" }
                actions += call to {
                    if (owner == FAKE_PLAYER) {
                        call.setScope(StaticJavaParser.parseExpression("net.neoforged.neoforge.server.ServerLifecycleHooks"))
                        call.setName("getCurrentServer")
                    } else {
                        call.setScope(MethodCallExpr(ThisExpr(), "level"))
                    }
                }
            }
            scope == null -> {
                require(enclosingClass(call) != null) { "An implicit getServer() receiver outside its own entity class needs explicit transport: $call" }
                actions += call to { call.setScope(StaticJavaParser.parseExpression(helper())); call.addArgument(ThisExpr()) }
            }
            else -> actions += call to { call.setScope(StaticJavaParser.parseExpression(helper())); call.addArgument(scope) }
        }
    }

    private fun publicCommandRequirement(call: MethodCallExpr, types: TypeSolver): Boolean {
        val lambda = call.findAncestor(LambdaExpr::class.java).orElse(null) ?: return false
        if (lambda.expressionBody.orElse(null) !== call ||
            (call.scope.orElse(null) as? NameExpr)?.nameAsString != lambda.parameters.singleOrNull()?.nameAsString) return false
        val requires = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val literal = requires.scope.orElse(null) as? MethodCallExpr ?: return false
        if (requires.nameAsString != "requires" || requires.arguments.singleOrNull() !== lambda ||
            literal.nameAsString != "literal" || literal.arguments.size != 1) return false
        return runCatching { Neo2612Resolution.method(literal, types).declaringType().qualifiedName == "net.minecraft.commands.Commands" }
            .getOrDefault(false)
    }

    private fun permissionCheck(call: MethodCallExpr, level: Int) {
        val scope = call.scope.orElse(null)
        call.setScope(MethodCallExpr(scope, "permissions"))
        call.setName("hasPermission")
        val permission = if (level == 0) {
            "new net.minecraft.server.permissions.Permission.HasCommandLevel(net.minecraft.server.permissions.PermissionLevel.ALL)"
        } else "net.minecraft.server.permissions.Permissions.${PERMISSIONS[level]}"
        call.setArgument(0, StaticJavaParser.parseExpression(permission))
    }

    /** Whether the receiver's static type (or, without a receiver, the enclosing class) is [type] or a subtype. */
    private fun receiverIs(call: MethodCallExpr, type: String, types: TypeSolver): Boolean {
        val scope = call.scope.orElse(null)
        val receiver = if (scope != null) {
            if (scope is SuperExpr) enclosingClass(call)?.let { runCatching { it.resolve() }.getOrNull() }
            else runCatching { Neo2612Resolution.type(scope, types) }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
        } else enclosingClass(call)?.let { runCatching { it.resolve() }.getOrNull() }
        return receiver != null && isA(receiver, type)
    }

    /** The value of an int literal, or of a project `static final int` field initialised with one. */
    private fun constant(expression: Expression): Int? = when (expression) {
        is IntegerLiteralExpr -> runCatching { expression.asNumber().toInt() }.getOrNull()
        is EnclosedExpr -> constant(expression.inner)
        is UnaryExpr -> if (expression.operator == UnaryExpr.Operator.MINUS) constant(expression.expression)?.let { -it } else null
        is NameExpr, is FieldAccessExpr -> runCatching {
            val declaration = (expression as Resolvable<*>).resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
            // A field resolves to its whole declaration; select the named variable.
            val variable = when (val node = declaration.toAst().orElse(null)) {
                is FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == declaration.name }
                is VariableDeclarator -> node
                else -> null
            }
            val field = variable?.parentNode?.orElse(null) as? FieldDeclaration
            if (field != null && field.isStatic && field.isFinal && variable.type.asString() == "int") variable.initializer.orElse(null)?.let { constant(it) } else null
        }.getOrNull()
        else -> null
    }

    private fun removed(type: String): String? = REMOVED_TYPES.entries.firstOrNull { (name, _) -> type == name || type.startsWith("$name.") }?.value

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

    private fun parameters(method: ResolvedMethodLikeDeclaration): List<String> =
        (0 until method.numberOfParams).map { runCatching { method.getParam(it).type.erasure().describe() }.getOrDefault("?") }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    private fun platform(name: String) = name.startsWith("net.minecraft.") || name.startsWith("net.neoforged.")

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    private class Gate(val owner: String, val name: String, val parameters: List<String>?, val message: String)

    companion object {
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
        private const val DAMAGE_SOURCE = "net.minecraft.world.damagesource.DamageSource"
        private const val ANIMAL = "net.minecraft.world.entity.animal.Animal"
        private const val SHEEP = "net.minecraft.world.entity.animal.Sheep"
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        private const val SERVER_PLAYER = "net.minecraft.server.level.ServerPlayer"
        private const val FAKE_PLAYER = "net.neoforged.neoforge.common.util.FakePlayer"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val COMPONENT = "net.minecraft.network.chat.Component"
        private const val COMMAND_SOURCE_STACK = "net.minecraft.commands.CommandSourceStack"
        private const val BOSS_EVENT = "net.minecraft.server.level.ServerBossEvent"
        private const val TICKET_TYPE = "net.minecraft.server.level.TicketType"
        private const val NATURAL_SPAWNER = "net.minecraft.world.level.NaturalSpawner"
        private const val SPAWN = "26.1.2 shared spawn positions"
        private const val SPAWNING = "26.1.2 natural spawning"
        private const val PLAYER_LIST = "net.minecraft.server.players.PlayerList"
        private const val GAME_PROFILE = "com.mojang.authlib.GameProfile"
        private const val OPERATORS = "26.1.2 operator lists"
        private const val OPERATOR_NOTE = "changes the operator list as 1.21.1 PlayerList#op/deop did (PlayerList.java:601-617; deop through " +
            "LegacyServerApis.deop, which keeps the 1.21.1 resend for a profile that was no operator), with two 26.1.2 platform changes that " +
            "vanilla /op and /deop share: ops.json is written only when the list changes (26.1.2 StoredUserList.java:43-79, ServerOpList " +
            "add/remove) where 1.21.1 wrote it on every op/deop and DedicatedPlayerList wrote it again (1.21.1 StoredUserList.java:39-63, " +
            "DedicatedPlayerList.java:40-49), and NeoForge's PermissionsChangedEvent carries permission sets (26.1.2 EventHooks.java:902-909)"
        private val BOSS_PARAMETERS = listOf(COMPONENT, "net.minecraft.world.BossEvent.BossBarColor", "net.minecraft.world.BossEvent.BossBarOverlay")
        private val SERVER_OWNERS = setOf(ENTITY, FAKE_PLAYER)
        private val PERMISSIONS = mapOf(1 to "COMMANDS_MODERATOR", 2 to "COMMANDS_GAMEMASTER", 3 to "COMMANDS_ADMIN", 4 to "COMMANDS_OWNER")
        private val LEVELS = mapOf(0 to "ALL", 1 to "MODERATORS", 2 to "GAMEMASTERS", 3 to "ADMINS", 4 to "OWNERS")

        /** Removed members a project may override: name to (declaring type, erased parameters). */
        private val OVERRIDES = mapOf(
            "getServer" to (ENTITY to emptyList()),
            "displayClientMessage" to (PLAYER to listOf(COMPONENT, "boolean")),
            "getPermissionLevel" to (ENTITY to emptyList<String>()),
            "hasPermissions" to (ENTITY to listOf("int")),
            "hasPermission" to ("net.minecraft.commands.SharedSuggestionProvider" to listOf("int")),
            "getDayTime" to (LEVEL to emptyList()),
            "setDayTime" to (SERVER_LEVEL to listOf("long")),
            "setWeatherParameters" to (SERVER_LEVEL to listOf("int", "int", "boolean", "boolean")),
            "op" to (PLAYER_LIST to listOf(GAME_PROFILE)),
            "deop" to (PLAYER_LIST to listOf(GAME_PROFILE)),
            "getOffspringColor" to (SHEEP to listOf(ANIMAL, ANIMAL)),
            "isDamageSourceBlocked" to (LIVING_ENTITY to listOf(DAMAGE_SOURCE)))

        /** 1.21.1 types that 26.1.2 removed or replaced with a different contract. */
        private val REMOVED_TYPES = linkedMapOf(
            "net.minecraft.world.level.dimension.end.EndDragonFight.Data" to "1.21.1 EndDragonFight.Data (EndDragonFight.java:560-590) was the record " +
                "ServerLevel#saveLevelData wrote into the world data; 26.1.2 EnderDragonFight is saved data with its own CODEC (EnderDragonFight.java:105-125), " +
                "and only Data.DEFAULT (its createDefault() state) has an exact transport",
            "net.minecraft.world.level.border.BorderChangeListener.DelegateBorderChangeListener" to "1.21.1 " +
                "BorderChangeListener.DelegateBorderChangeListener (BorderChangeListener.java:18) mirrored one world border into another; 26.1.2 " +
                "BorderChangeListener has no delegate (each level keeps its own border data)",
            "net.minecraft.world.level.chunk.PalettedContainer.Strategy" to "1.21.1 PalettedContainer.Strategy (SECTION_STATES, SECTION_BIOMES) became " +
                "the 26.1.2 top-level net.minecraft.world.level.chunk.Strategy built from its id map",
            "net.minecraft.world.level.levelgen.GenerationStep.Carving" to "1.21.1 ChunkGenerator#applyCarvers took a GenerationStep.Carving " +
                "(ChunkGenerator.java:126); 26.1.2 applyCarvers has no carving step (ChunkGenerator.java:128)")
        private val TYPE_NAMES = REMOVED_TYPES.keys.map { it.substringAfterLast('.') }.toSet() + setOf("ServerBossEvent", "TicketType")

        /** Removed or re-signed platform members whose 26.1.2 counterpart differs in effect. */
        private val GATES = listOf(
            Gate("net.minecraft.world.level.dimension.DimensionType", "effectsLocation", emptyList(), "1.21.1 DimensionType#effectsLocation() " +
                "(DimensionType.java:41, :67: the type's `effects` id, which only the client's DimensionSpecialEffects lookup read) has no 26.1.2 " +
                "counterpart: a 26.1.2 dimension type describes its look by skybox, cardinal light, environment attributes and timelines " +
                "(DimensionType.java:30-46), so no id names the effects of a dimension type ported or defined natively for 26.1.2"))
        private val CALL_NAMES = GATES.map { it.name }.toSet() + setOf("getSharedSpawnPos", "spawnForChunk", "getServer", "displayClientMessage", "hasPermission", "hasPermissions",
            "withPermission", "getRule", "getBoolean", "getInt", "computeIfAbsent", "addPlayer", "getDragonFight", "op", "deop", "getOffspringColor", "isDamageSourceBlocked")
        private val FIELD_NAMES = setOf("DEFAULT", "SECTION_BIOMES", "SECTION_STATES", "AIR", "LIQUID")
        private val REFERENCE_NAMES = setOf("getServer", "displayClientMessage", "hasPermission", "hasPermissions", "withPermission",
            "getDayTime", "setDayTime", "setWeatherParameters", "op", "deop", "effectsLocation", "getOffspringColor", "isDamageSourceBlocked")

        /** Source APIs these contracts migrate, for the per-file symbol gate. */
        val names = listOf(ENTITY, LIVING_ENTITY, SHEEP, PLAYER, SERVER_PLAYER, COMMAND_SOURCE_STACK, BOSS_EVENT, TICKET_TYPE, LEVEL, SERVER_LEVEL,
            "net.minecraft.world.level.NaturalSpawner", PLAYER_LIST, "net.minecraft.world.level.dimension.DimensionType") + REMOVED_TYPES.keys.map { it.substringBefore(".DelegateBorderChangeListener")
            .substringBefore(".Strategy").substringBefore(".Carving").substringBefore(".Factory") } + Neo2612LevelInternals.names + Neo2612MoonPhases.names
    }
}
