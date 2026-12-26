package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.nodeTypes.NodeWithSimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Level, world-generation and chunk-ticket internals that 26.1.2 re-signed or replaced. Evidence is the NeoForge-patched
 * sources of both versions (1.21.1 `sourcesAndCompiledWithNeoForge`, 26.1.2 `minecraft-patched-26.1.2.126-sources.jar`).
 *
 * - Day time and weather. 1.21.1 `Level#getDayTime` (Level.java:959), `ServerLevel#setDayTime` (ServerLevel.java:452) and
 *   `ServerLevel#setWeatherParameters` (:313) read or wrote the level's own data. `MinecraftServer#createLevels`
 *   (MinecraftServer.java:357-368, :408) gave the overworld the primary data and every other level a `DerivedLevelData` over
 *   it, which reads the overworld's day time and weather (DerivedLevelData.java:39-75) and ignores every write (:54-108).
 *   26.1.2 keeps that day time in the overworld clock (Level.java:875, ServerClockManager.java) and the weather in the
 *   server-wide weather data (MinecraftServer.java:1821-1832). The calls become `LegacyServerApis` dispatches over the
 *   level's data: the overworld clock or server weather for the primary data, nothing for a written `DerivedLevelData`, and
 *   a run-time failure for any other data. The project must not hold a day time of its own: no project `LevelData`, no
 *   `PrimaryLevelData` construction, every `DerivedLevelData` over `<server>.getWorldData().overworldData()`, and no
 *   replacement of a level's data field.
 * - The weather cycle and the sleep of a derived level. 1.21.1 `advanceWeatherCycle`/`resetWeatherCycle` (ServerLevel.java:650-746)
 *   and the sleep's `setDayTime` (:349-351) wrote the level's own data, which `DerivedLevelData` ignored; 26.1.2 writes the shared
 *   `WeatherData` from every level that can have weather (ServerLevel.java:719-761, :811-817) and moves the dimension's default
 *   clock after a sleep (:368-375). A project with dimensions of its own gets `LegacyDerivedLevelMixin`, which skips exactly those
 *   writes for its own derived levels (round 7 lead decision 1); their reads still follow the shared weather as the 1.21.1
 *   reads followed the overworld's data (DerivedLevelData.java:39-75), with the same random draws and broadcasts.
 * - `new EndDragonFight(level, seed, EndDragonFight.Data.DEFAULT[, origin])` (EndDragonFight.java:102-133) becomes
 *   `EnderDragonFight.createDefault()` + `init(level, seed, origin)` (EnderDragonFight.java:123-163); `setDragonFight` with
 *   such a fight also replaces the level's saved fight, which is what 26.1.2 persists. Other data and `saveData()` fail.
 * - A project `TicketType.create(name, comparator[, timeout])` held in a static final field and used only by
 *   `ServerChunkCache#addRegionTicket`/`removeRegionTicket` becomes a 26.1.2 `TicketType(timeout, LOADING | SIMULATION |
 *   CAN_EXPIRE_IF_UNLOADED)`: 1.21.1 region tickets loaded and simulated (DistanceManager.java:191-197) and counted down
 *   every purge regardless of the chunk (:68-80), as that flag makes 26.1.2 do (TicketStorage.java:284-305); both remove a
 *   ticket after timeout + 1 purges. 26.1.2 tickets carry no key (TicketStorage.java:150-187): tickets of one type and level
 *   that are only added cover the same ticks either way, and a removal is exact only when the key is the position itself
 *   under a chunk-position or constant comparator. Vanilla ticket types that 26.1.2 kept (DRAGON, FORCED, PORTAL, UNKNOWN)
 *   follow 26.1.2 when added, as vanilla does; each site is listed in the report.
 * - `new PalettedContainer<>(registry, value, PalettedContainer.Strategy.SECTION_BIOMES|SECTION_STATES)` becomes
 *   `new PalettedContainer<>(value, Strategy.createForBiomes|createForBlockStates(registry))` (same configurations,
 *   PalettedContainer.java:341-375 and Strategy.java:33-60).
 * - `new BorderChangeListener.DelegateBorderChangeListener(border)` becomes `LegacyServerApis.BorderDelegate`, the same
 *   forwarding over the 26.1.2 listener events (BorderChangeListener.java).
 * - The 1.21.1 platform ran carvers only for `GenerationStep.Carving.AIR` (ChunkStatusTasks.java:140); 26.1.2 has one
 *   carver list and `applyCarvers` without a step (ChunkGenerator.java:128). An override drops its step parameter when the
 *   step only passes on to `applyCarvers`; calls drop an `AIR` step or that passed-on parameter; `addCarver(AIR, c)` and
 *   `getCarvers(AIR)` drop the step. Any other step fails closed.
 * - 26.1.2 `ChunkGenerator#createStructures` gained the level key (ChunkGenerator.java:474-481): an override takes it as a
 *   new parameter and passes it on in its own `createStructures` calls; any other five-argument call fails closed.
 * - 1.21.1 `DimensionType#natural()` (removed) read on `<level>.dimensionType()` becomes `LegacyServerApis.natural(level)`:
 *   the 1.21.1 flag of the vanilla and project-declared types, otherwise the type's `gameplay/nether_portal_spawns_piglin`,
 *   the only attribute 26.1.2 derived from it, which matches `natural` on every vanilla type (round 11 lead decision 2).
 */
internal class Neo2612LevelInternals(
    private val units: List<CompilationUnit>,
    private val widenings: Neo2612AccessWidenings = Neo2612AccessWidenings()
) {
    private val transported: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())
    private var levelProofChecked = false
    private var levelProof: String? = null
    private var tickets: Map<String, TicketField>? = null
    /** `TicketType.create` calls outside a static final field of their own. */
    private val looseTickets = mutableListOf<MethodCallExpr>()
    /** createStructures overrides and the name of their added level key parameter. */
    private val structureOverrides = IdentityHashMap<MethodDeclaration, String>()

    private class TicketField(val declarator: VariableDeclarator, val field: FieldDeclaration, val create: MethodCallExpr, val failure: String?)

    /** Project level data classes over the overworld's data and their accessor mixins (round 14 task 3). */
    internal val legacyData = Neo2612LegacyLevelData(units)
    /** The dedicated clocks of the project level data classes with a day time of their own (round 14 design D). */
    internal val legacyClock = Neo2612LegacyClock(units, legacyData)
    /** The project being planned: a level data class's own day time is proven by its legacy clock, which reads the project's resources. */
    internal var project: Path? = null

    /** Whether [node] lies inside a source shape these contracts transport (its removed types are not left behind). */
    fun transported(node: Node): Boolean {
        var current: Node? = node
        while (current != null) {
            if (current in transported) return true
            current = current.parentNode.orElse(null)
        }
        return false
    }

    fun plan(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>, helper: () -> String, use: () -> Unit,
             note: (Node, String, String) -> Unit, naturalSync: () -> Unit = {}) {
        val timelines = datagenTimelines()
        val clocks = project?.let { legacyClock.clocks(it) }.orEmpty()
        Neo2612DimensionTypes.constructors(unit, actions, { levelProof() }, { naturalSite(it) }, { node, text -> note(node, Neo2612DimensionTypes.SECTION, text) }, customEffects(), clocks.associateBy { it.type }) {
            if (timelineSets) null else "is registered by no data generator RegistrySetBuilder of the project: none adds Registries.DIMENSION_TYPE"
        }
        // Round 12 lead decision 2 & round 14 design D: every registry set that builds the project's dimension types also builds their generated timelines and clocks.
        if (timelines.isNotEmpty() || clocks.isNotEmpty()) for (call in Neo2612DimensionTypes.dimensionTypeRegistrySets(unit)) {
            val serverPkg = helper().substringBeforeLast('.')
            val clockClass = "$serverPkg.LegacyClocks"
            val bootstrap = "$serverPkg.$FIXED_TIMELINES"
            if (timelines.isNotEmpty()) timelinesPackage = serverPkg
            val timelineExpr = when {
                timelines.isNotEmpty() && clocks.isNotEmpty() -> "modporterCtx -> { $bootstrap.bootstrap(modporterCtx); $clockClass.bootstrapTimelines(modporterCtx); }"
                clocks.isNotEmpty() -> "$clockClass::bootstrapTimelines"
                else -> "$bootstrap::bootstrap"
            }
            if (timelines.isNotEmpty()) note(call, Neo2612DimensionTypes.SECTION, "also registers the generated timelines of the project's fixed-time dimension types " +
                "(${timelines.joinToString { it.id }}) through $FIXED_TIMELINES.bootstrap, which the migrated data generator dimension types reference " +
                "(round 12 lead decision 2)")
            if (clocks.isNotEmpty()) note(call, Neo2612LegacyClock.SECTION, "also registers the dedicated legacy clocks (${clocks.joinToString { it.id }}) and " +
                "their timelines through LegacyClocks.bootstrapClocks and LegacyClocks.bootstrapTimelines")
            actions += call to {
                if (clocks.isNotEmpty()) {
                    Neo2612DimensionTypes.addRegistryEntries(call, "net.minecraft.core.registries.Registries.WORLD_CLOCK", "$clockClass::bootstrapClocks")
                }
                Neo2612DimensionTypes.addRegistryEntries(call, "net.minecraft.core.registries.Registries.TIMELINE", timelineExpr)
            }
        }
        naturalReads(unit, types, actions, helper, use, naturalSync, note)
        dragonFights(unit, types, actions, helper, use, note)
        containers(unit, actions)
        borders(unit, actions, helper, use)
        carvers(unit, types, actions)
        structures(unit, types, actions)
        tickets(unit, types, actions, helper, use, note)
        dayTimeAndWeather(unit, types, actions, helper, use, note)
        legacyData.plan(unit, types, actions, helper, use, note)
    }

    // ---- day time and weather ----

    private fun dayTimeAndWeather(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>, helper: () -> String,
                                  use: () -> Unit, note: (Node, String, String) -> Unit) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            val expected = LEVEL_MEMBERS[name] ?: continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != expected.first || parameters(resolved) != expected.second) continue
            val proof = levelProof()
            require(proof == null) { "${LEVEL_EVIDENCE.getValue(name)}; the project's levels cannot be proven to hold the overworld's day time and weather " +
                "($proof): $call" }
            // 1.21.1 ServerLevel#setWeatherParameters wrote the level's serverLevelData (ServerLevel.java:313-319), which a project level data
            // class may have replaced; LegacyServerApis reads only the level's levelData.
            require(name != "setWeatherParameters" || legacyData.shapes().isEmpty()) { "${LEVEL_EVIDENCE.getValue(name)}; with the project level data " +
                "${legacyData.shapes().joinToString { it.name }} the level's serverLevelData may be it, which the transport does not read: $call" }
            val scope = call.scope.orElse(null)
            require(scope !is SuperExpr) { "A super call of the removed Level#$name needs explicit transport: $call" }
            if (scope == null) {
                val owner = enclosingClass(call)?.let { runCatching { it.resolve() }.getOrNull() }
                require(owner != null && isA(owner, expected.first)) { "An implicit $name() receiver outside its own level class needs explicit transport: $call" }
            }
            use()
            note(call, DAY_TIME_SECTION, LEVEL_NOTES.getValue(name))
            actions += call to {
                val receiver = scope ?: ThisExpr()
                call.setScope(StaticJavaParser.parseExpression(helper()))
                call.arguments.add(0, receiver)
            }
        }
    }

    /** [levelProof] for the dimension type migration ([Neo2612DimensionTypes]), computed before any edit of the units. */
    fun levelDataProof(): String? = levelProof()

    private var timelineScan: List<Neo2612DimensionTypes.Companion.FixedTimeline>? = null
    internal var timelineSets = false
        private set
    private var timelinesPackage: String? = null
    private val customEffectsScan by lazy { Neo2612DimensionTypes.scanCustomEffects(units) }
    private fun customEffects() = customEffectsScan

    /**
     * The generated timelines of the project's data generator dimension types ([Neo2612DimensionTypes.datagenTimelines]) and whether
     * a registry set of the project adds dimension types, scanned over every unit before any edit.
     */
    private fun datagenTimelines(): List<Neo2612DimensionTypes.Companion.FixedTimeline> = timelineScan ?: run {
        timelineSets = units.any { Neo2612DimensionTypes.dimensionTypeRegistrySets(it).isNotEmpty() }
        units.flatMap { Neo2612DimensionTypes.datagenTimelines(it, customEffects()) }.distinctBy { it.id }.sortedBy { it.id }.also { timelineScan = it }
    }

    /** `LegacyFixedTimelines` (relative source path to text) when a registry set registers the generated timelines. */
    fun generatedTimelines(): Map<String, String> {
        val pkg = timelinesPackage ?: return emptyMap()
        return mapOf("${pkg.replace('.', '/')}/$FIXED_TIMELINES.java" to Neo2612DimensionTypes.timelineBootstrap(pkg, datagenTimelines()))
    }

    /** Null when no project level can hold a day time or weather of its own; otherwise the shape that could. */
    private fun levelProof(): String? {
        if (levelProofChecked) return levelProof
        levelProofChecked = true
        levelProof = run {
            legacyData.failure()?.let { return@run it }
            for (unit in units) {
                for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val resolved = runCatching { declaration.resolve() }.getOrNull() ?: continue
                    if (!isA(resolved, LEVEL_DATA)) continue
                    // A proven project level data over the overworld's data (Neo2612LegacyLevelData) reads the overworld's day time unless it
                    // overrides it; its weather and rules have their own transport.
                    val shape = legacyData.shapes().firstOrNull { it.name == resolved.qualifiedName } ?: return@run "${resolved.qualifiedName} is a level data of its own"
                    shape.failure?.let { return@run it }
                    if (shape.dayTime) {
                        // Round 14 design D: its day time is the dimension type's dedicated legacy clock.
                        val clocked = project?.let { p ->
                            when {
                                legacyClock.failure(p) != null -> legacyClock.failure(p)
                                legacyClock.clocks(p).none { it.data == shape.name } -> "it has no legacy clock"
                                else -> null
                            }
                        }
                        if (project == null || clocked != null) return@run "${resolved.qualifiedName} holds a day time of its own (it overrides getDayTime/setDayTime)" +
                            (clocked?.let { ", and its legacy clock is not proven: $it" } ?: "")
                    }
                }
                for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                    val owner = runCatching { creation.resolve().declaringType() }.getOrNull() ?: continue
                    if (creation.anonymousClassBody.isPresent && isA(owner, LEVEL_DATA)) return@run "an anonymous level data of its own: $creation"
                    if (owner.qualifiedName == PRIMARY_LEVEL_DATA) return@run "a separate primary level data: $creation"
                    if (owner.qualifiedName == DERIVED_LEVEL_DATA && !(creation.arguments.size == 2 && overworldData(creation.getArgument(1))))
                        return@run "a DerivedLevelData over data other than <server>.getWorldData().overworldData(): $creation"
                }
                for (assignment in unit.findAll(AssignExpr::class.java)) {
                    val target = assignment.target
                    if (target !is NameExpr && target !is FieldAccessExpr) continue
                    val name = if (target is NameExpr) target.nameAsString else (target as FieldAccessExpr).nameAsString
                    if (name != "levelData" && name != "serverLevelData") continue
                    val field = runCatching { (target as com.github.javaparser.resolution.Resolvable<*>).resolve() as ResolvedValueDeclaration }.getOrNull() ?: continue
                    val owner = runCatching { field.asField().declaringType().qualifiedName }.getOrNull() ?: continue
                    if (owner == LEVEL || owner == SERVER_LEVEL) return@run "a replaced level data field: $assignment"
                }
                for (literal in unit.findAll(StringLiteralExpr::class.java)) {
                    if ((literal.value == "levelData" || literal.value == "serverLevelData") &&
                        !legacyData.accessorLiteral(literal) && !isNonMixinAnnotationLiteral(literal))
                        return@run "a reflective level data field name: $literal"
                }
            }
            null
        }
        return levelProof
    }

    /** Non-Mixin annotation metadata strings (e.g. scripting/JSON member names) do not reflectively address Level fields. */
    private fun isNonMixinAnnotationLiteral(literal: StringLiteralExpr): Boolean {
        val annotation = literal.findAncestor(com.github.javaparser.ast.expr.AnnotationExpr::class.java).orElse(null) ?: return false
        val qname = runCatching { annotation.resolve().qualifiedName }.getOrNull() ?: return false
        return !qname.startsWith("org.spongepowered.asm.mixin.") && !qname.startsWith("com.llamalad7.mixinextras.")
    }

    /** `<server>.getWorldData().overworldData()`: the primary level data of 1.21.1 `MinecraftServer#createLevels`. */
    private fun overworldData(expression: Expression): Boolean {
        val call = expression as? MethodCallExpr ?: return false
        if (call.nameAsString != "overworldData" || call.arguments.isNonEmpty) return false
        val world = call.scope.orElse(null) as? MethodCallExpr ?: return false
        return world.nameAsString == "getWorldData" && world.arguments.isEmpty() && world.scope.isPresent
    }

    /**
     * The generated mixins of the project's own levels, per mod that owns their namespace ([Neo2612ModMetadata.namespaceOwner]:
     * the project's literal mod id, or a library's own test mod in another source set, round 10 lead decision):
     * - `LegacyDerivedLevelMixin` (weather and sleep-clock writes of the project's own derived levels, lead decision 1 of round 7)
     *   when the mod declares dimensions or dimension types in its namespace (`src/<set>/resources/data/<modid>/dimension[_type]/`),
     *   scoped to the levels in that namespace or of a dimension type it declares, and for the main mod also when the project
     *   builds a `DerivedLevelData` (a project without a literal mod id building one fails closed: the mixin could not be scoped);
     * - for the dimension types it declares with `natural: true` (lead decision of round 10: 1.21.1 clocks and spawn compasses
     *   restored by generated mixins), the client mixins `LegacyNaturalClockMixin` (1.21.1 ItemProperties.java:147-151) and
     *   `LegacyNaturalCompassMixin` (1.21.1 CompassItem.java:26), scoped to those types.
     * Data in a namespace no mod of the project owns declares none of its own levels.
     */
    fun generatedMixins(project: Path, template: (String) -> String): List<Neo2612GeneratedMixins.Mixin> {
        generated?.let { return it }
        val constructed = units.any { unit -> unit.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString == "DerivedLevelData" } }
        val mod = Neo2612ModMetadata.modIdOrNull(project)
        require(mod != null || !constructed) {
            "The project's own derived levels keep 1.21.1 weather and sleep semantics through a mixin scoped by namespace, which needs a literal mod id"
        }
        fun literals(values: Collection<String>) = values.joinToString(", ") { "\"$it\"" }
        val mixins = mutableListOf<Neo2612GeneratedMixins.Mixin>()
        val natural = linkedMapOf<String, Neo2612GeneratedMixins.Owner>()
        val owners = declaredDimensions(project).groupBy { Neo2612ModMetadata.namespaceOwner(project, it.id.substringBefore(':')) }
        val main = mod?.let { Neo2612GeneratedMixins.Owner("main", it) }
        for (owner in (owners.keys.filterNotNull() + listOfNotNull(main?.takeIf { constructed })).distinct()) {
            val declared = owners[owner].orEmpty()
            val scoped = owner.takeUnless { it.sourceSet == "main" }
            val types = declared.filter { it.kind == "dimension_type" }
            mixins += Neo2612GeneratedMixins.Mixin(DERIVED_MIXIN, template(DERIVED_MIXIN).replace("@NAMESPACES@", literals(listOf(owner.modId)))
                .replace("@DIMENSION_TYPES@", literals(types.map { it.id }.toSortedSet())), SERVER_LEVEL, "net/minecraft/server/level/ServerLevel.java",
                SERVER_LEVEL_SHA256, family = "derived level weather and sleep", owner = scoped)
            val naturalTypes = types.filter { it.natural }.map { it.id }.toSortedSet()
            if (naturalTypes.isEmpty()) continue
            naturalTypes.forEach { natural[it] = owner }
            mixins += Neo2612GeneratedMixins.Mixin(CLOCK_MIXIN, template(CLOCK_MIXIN).replace("@DIMENSION_TYPES@", literals(naturalTypes)), TIME,
                "net/minecraft/client/renderer/item/properties/numeric/Time.java", TIME_SHA256, Neo2612GeneratedMixins.Side.CLIENT,
                family = "natural dimension clock", owner = scoped)
            mixins += Neo2612GeneratedMixins.Mixin(COMPASS_MIXIN, template(COMPASS_MIXIN).replace("@DIMENSION_TYPES@", literals(naturalTypes)), COMPASS_ANGLE,
                "net/minecraft/client/renderer/item/properties/numeric/CompassAngleState.java", COMPASS_ANGLE_SHA256, Neo2612GeneratedMixins.Side.CLIENT,
                family = "natural dimension spawn compass", owner = scoped)
        }
        // The blacklisted rules of the project's level data classes (Neo2612LegacyLevelData, round 14 task 3).
        legacyData.mixin(template)?.let { mixins += it }
        naturalTypes = natural
        generated = mixins
        return mixins
    }

    private var generated: List<Neo2612GeneratedMixins.Mixin>? = null
    /** The 1.21.1 natural dimension types the generated clock and compass mixins cover, with their owning mod. */
    private var naturalTypes: Map<String, Neo2612GeneratedMixins.Owner> = emptyMap()

    private class Declared(val kind: String, val id: String, val natural: Boolean)

    /** Every dimension and dimension type JSON in the project's resource roots, with a dimension type's literal `natural` flag. */
    private fun declaredDimensions(project: Path): List<Declared> = declaredDimensionFiles(project).map { (kind, id, file) ->
        Declared(kind, id, kind == "dimension_type" && naturalFlag(file))
    }

    /** Null when the datagen natural dimension type [id] is covered by this project's generated clock and compass mixins. */
    private fun naturalSite(id: String?): String? = when {
        id == null -> "the dimension type key it is registered under is not a literal ResourceKey.create(Registries.DIMENSION_TYPE, <literal id>)"
        naturalTypes[id] == null -> "$id is not a natural dimension type the project's generated clock and compass mixins cover (its 1.21.1 " +
            "JSON must be declared with natural: true under src/<set>/resources/data of the mod owning its namespace)"
        else -> null
    }

    // ---- DimensionType#natural ----

    /**
     * 1.21.1 `DimensionType#natural()` (DimensionType.java:59), which 26.1.2 removed: `<level>.dimensionType().natural()` on a
     * Level receiver becomes `LegacyServerApis.natural(<level>)` (round 11 lead decision 2). The answer is the 1.21.1 flag of
     * the vanilla types and of the project's own declared types, and for any other type the 26.1.2 attribute that carries what
     * `natural` controlled; [naturalSync] registers the mixin that makes the attribute readable on a client.
     */
    private fun naturalReads(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>, helper: () -> String,
                             use: () -> Unit, naturalSync: () -> Unit, note: (Node, String, String) -> Unit) {
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier != "natural") continue
            val owner = runCatching { reference.resolve().declaringType().qualifiedName }.getOrNull()
            require(owner != DIMENSION_TYPE) { "$NATURAL_EVIDENCE; a method reference to it needs explicit transport: $reference" }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "natural" || call.arguments.isNonEmpty) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != DIMENSION_TYPE || resolved.numberOfParams != 0) continue
            val type = (call.scope.orElse(null) as? MethodCallExpr)?.takeIf { it.nameAsString == "dimensionType" && it.arguments.isEmpty() }
            val level = type?.scope?.orElse(null)
            // The most specific dimensionType() a receiver binds to is Level's when the receiver is a Level (1.21.1 Level.java:1110), and
            // LevelReader's (:70) for any other level view; 26.1.2 Level#dimensionTypeRegistration (Level.java:1026) holds the type's key.
            val declaring = type?.let { runCatching { Neo2612Resolution.method(it, types).declaringType() }.getOrNull() }
            require(level != null && level !is SuperExpr && declaring != null && isA(declaring, LEVEL)) {
                "$NATURAL_EVIDENCE; only `<level>.dimensionType().natural()` on a Level receiver names the dimension type holder whose key the " +
                    "transport reads: $call"
            }
            use()
            naturalSync()
            note(call, NATURAL_SECTION, NATURAL_NOTE)
            actions += call to {
                call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper()), "natural", NodeList<Expression>(level!!)))
            }
        }
    }

    // ---- EndDragonFight ----

    private fun dragonFights(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>, helper: () -> String,
                             use: () -> Unit, note: (Node, String, String) -> Unit) {
        val creations = Collections.newSetFromMap(IdentityHashMap<ObjectCreationExpr, Boolean>())
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "EndDragonFight") continue
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: continue
            if (constructor.declaringType().qualifiedName != DRAGON_FIGHT) continue
            require(creation.anonymousClassBody.isEmpty && creation.arguments.size in 3..4 && defaultData(creation.getArgument(2))) {
                "$DRAGON_EVIDENCE: only a fight built from EndDragonFight.Data.DEFAULT has the 26.1.2 createDefault() state: $creation"
            }
            creations += creation
            transported += creation
            use()
            note(creation, DRAGON_SECTION, "builds the 26.1.2 default fight with createDefault() and init(level, seed, origin) (EnderDragonFight.java:123-163): " +
                "the same state and seed-shuffled gateways as 1.21.1 EndDragonFight.Data.DEFAULT (EndDragonFight.java:102-133; LegacyRandomSource and " +
                "SingleThreadedRandomSource share the LCG, Util#shuffle is unchanged); the boss bar id is drawn from the level's unseeded random " +
                "(26.1.2 :152-153) instead of Mth's unseeded process random (1.21.1 :75, ServerBossEvent.java:20)")
            actions += creation to {
                val origin = if (creation.arguments.size == 4) creation.getArgument(3) else StaticJavaParser.parseExpression("net.minecraft.core.BlockPos.ZERO")
                creation.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper()), "newDragonFight",
                    NodeList<Expression>(creation.getArgument(0), creation.getArgument(1), origin)))
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (name != "setDragonFight" && name != "saveData") continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType().qualifiedName
            require(!(name == "saveData" && owner == DRAGON_FIGHT)) { "1.21.1 EndDragonFight#saveData (EndDragonFight.java:141) returned the record " +
                "ServerLevel#saveLevelData wrote into the world data (ServerLevel.java:833); 26.1.2 EnderDragonFight is saved data encoded by its CODEC " +
                "(EnderDragonFight.java:105-121): $call" }
            if (name != "setDragonFight" || owner != SERVER_LEVEL) continue
            val fight = call.arguments.singleOrNull()
            val scope = call.scope.orElse(null)
            require(fight is ObjectCreationExpr && fight in creations && scope != null && scope !is SuperExpr) {
                "1.21.1 ServerLevel#setDragonFight (ServerLevel.java:309) replaced the fight ServerLevel#saveLevelData persisted (:833); 26.1.2 persists " +
                    "the fight in the level's saved data (ServerLevel.java:305): only setting a new default fight on a named level is transported: $call"
            }
            actions += call to {
                call.setScope(StaticJavaParser.parseExpression(helper()))
                call.arguments.add(0, scope)
            }
        }
    }

    private fun defaultData(expression: Expression): Boolean {
        if (expression !is FieldAccessExpr || expression.nameAsString != "DEFAULT") return false
        val owner = runCatching { (expression.resolve() as ResolvedValueDeclaration).asField().declaringType().qualifiedName }.getOrNull()
        return owner == DRAGON_DATA
    }

    // ---- PalettedContainer and world border ----

    private fun containers(unit: CompilationUnit, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "PalettedContainer" || creation.arguments.size != 3) continue
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: continue
            if (constructor.declaringType().qualifiedName != PALETTED_CONTAINER || parameters(constructor).last() != STRATEGY) continue
            val strategy = creation.getArgument(2)
            val field = (strategy as? FieldAccessExpr)?.takeIf { it.nameAsString in STRATEGIES }
                ?.takeIf { runCatching { (it.resolve() as ResolvedValueDeclaration).asField().declaringType().qualifiedName }.getOrNull() == STRATEGY }
            require(field != null) { "1.21.1 PalettedContainer.Strategy (PalettedContainer.java:341) became the 26.1.2 Strategy built from its id map " +
                "(Strategy.java:33-60): only SECTION_STATES and SECTION_BIOMES have a 26.1.2 factory: $creation" }
            require(pure(creation.getArgument(0)) || pure(creation.getArgument(1))) { "The 26.1.2 PalettedContainer(value, strategy) form evaluates " +
                "the value before the registry; one of them must be free of evaluation effects: $creation" }
            transported += strategy
            actions += creation to {
                val factory = MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.world.level.chunk.Strategy"),
                    STRATEGIES.getValue(field!!.nameAsString), NodeList<Expression>(creation.getArgument(0)))
                creation.setArguments(NodeList<Expression>(creation.getArgument(1), factory))
            }
        }
    }

    private fun borders(unit: CompilationUnit, actions: MutableList<Pair<Node, () -> Unit>>, helper: () -> String, use: () -> Unit) {
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "DelegateBorderChangeListener") continue
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: continue
            if (constructor.declaringType().qualifiedName != BORDER_DELEGATE) continue
            require(creation.anonymousClassBody.isEmpty && creation.arguments.size == 1) { "A DelegateBorderChangeListener subclass needs explicit transport: $creation" }
            transported += creation
            use()
            actions += creation to {
                creation.replace(ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType("${helper()}.BorderDelegate"),
                    NodeList<Expression>(creation.getArgument(0))))
            }
        }
    }

    // ---- carvers and structures ----

    private fun carvers(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val steps = Collections.newSetFromMap(IdentityHashMap<Parameter, Boolean>())
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "applyCarvers" || method.parameters.size != 7 || method.isStatic) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (parameters(resolved).last() != CARVING || !isA(resolved.declaringType(), CHUNK_GENERATOR)) continue
            val step = method.getParameter(6)
            for (name in method.findAll(NameExpr::class.java).filter { it.nameAsString == step.nameAsString }) {
                val call = name.parentNode.orElse(null) as? MethodCallExpr
                require(call != null && call.nameAsString == "applyCarvers" && call.arguments.size == 7 && call.getArgument(6) === name) {
                    "$CARVING_EVIDENCE: an override's carving step may only pass on to applyCarvers: $name in ${method.declarationAsString}"
                }
            }
            steps += step
            transported += step
            actions += step to { step.remove() }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (name != "applyCarvers" && name != "addCarver" && name != "getCarvers") continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val params = parameters(resolved)
            val index = params.indexOf(CARVING).takeIf { it >= 0 } ?: continue
            val owner = resolved.declaringType()
            val relevant = when (name) {
                "applyCarvers" -> isA(owner, CHUNK_GENERATOR) && params.size == 7
                "addCarver" -> isA(owner, GENERATION_BUILDER) && params.size == 2
                else -> owner.qualifiedName == GENERATION_SETTINGS && params.size == 1
            }
            if (!relevant) continue
            val step = call.getArgument(index)
            val passed = step is NameExpr && name == "applyCarvers" && step.findAncestor(MethodDeclaration::class.java).map { method ->
                method.parameters.size == 7 && steps.any { it === method.getParameter(6) } && method.getParameter(6).nameAsString == step.nameAsString
            }.orElse(false)
            require(air(step) || passed) { "$CARVING_EVIDENCE: only the AIR step (or an override's own step, which only the platform's AIR call reaches) " +
                "has a 26.1.2 counterpart: $call" }
            transported += step
            actions += call to { call.arguments.remove(step) }
        }
    }

    private fun air(expression: Expression): Boolean {
        if (expression !is FieldAccessExpr && expression !is NameExpr) return false
        if ((expression as NodeWithSimpleName<*>).nameAsString != "AIR") return false
        val value = runCatching { (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() as ResolvedValueDeclaration }.getOrNull() ?: return false
        // An enum constant resolves to its constant declaration (source) or to a static field (class files).
        val owner = runCatching { if (value.isEnumConstant) value.type.describe() else value.asField().declaringType().qualifiedName }.getOrNull()
        return owner == CARVING
    }

    private fun structures(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "createStructures" || method.parameters.size != 5 || method.isStatic) continue
            val resolved = runCatching { method.resolve() }.getOrNull() ?: continue
            if (parameters(resolved) != STRUCTURE_PARAMETERS || !isA(resolved.declaringType(), CHUNK_GENERATOR)) continue
            val taken = method.findAll(NameExpr::class.java).map { it.nameAsString } + method.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
                method.findAll(Parameter::class.java).map { it.nameAsString }
            val name = if ("level" in taken) "modporterLevel" else "level"
            require(name !in taken) { "No free name for the 26.1.2 createStructures level key parameter: ${method.declarationAsString}" }
            structureOverrides[method] = name
            actions += method to {
                method.addParameter(Parameter(StaticJavaParser.parseType("net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>"), name))
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "createStructures" || call.arguments.size != 5) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (parameters(resolved) != STRUCTURE_PARAMETERS || !isA(resolved.declaringType(), CHUNK_GENERATOR)) continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val name = method?.let { structureOverrides[it] }
            require(name != null) { "26.1.2 ChunkGenerator#createStructures takes the level key (ChunkGenerator.java:474-481), which a 1.21.1 call " +
                "(ChunkGenerator.java:466) only has inside a createStructures override: $call" }
            actions += call to { call.addArgument(NameExpr(name)) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "tryGenerateStructure" || call.arguments.size != 9) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (parameters(resolved) != TRY_GENERATE_STRUCTURE_PARAMETERS || !isA(resolved.declaringType(), CHUNK_GENERATOR)) continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val name = method?.let { structureOverrides[it] }
            require(name != null) { "26.1.2 ChunkGenerator#tryGenerateStructure takes the level key (ChunkGenerator.java), which a 1.21.1 call " +
                "only has inside a createStructures override: $call" }
            project?.let {
                widenings.record(it, Neo2612AccessWidenings.Entry(TRY_GENERATE_STRUCTURE_AT,
                    "ChunkGenerator#tryGenerateStructure gained ResourceKey<Level>"))
            }
            actions += call to { call.addArgument(NameExpr(name)) }
        }
    }

    // ---- chunk tickets ----

    private fun tickets(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>,
                        helper: () -> String, use: () -> Unit, note: (Node, String, String) -> Unit) {
        val fields = ticketFields(types)
        val locals = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        for (create in looseTickets.filter { it.findCompilationUnit().orElse(null) === unit }) {
            val declarator = create.parentNode.orElse(null) as? VariableDeclarator
            val declaration = declarator?.parentNode?.orElse(null) as? VariableDeclarationExpr
            val method = declaration?.findAncestor(MethodDeclaration::class.java)?.orElse(null)
            require(declarator != null && declaration != null && declaration.variables.size == 1 && method != null &&
                declarator.initializer.orElse(null) === create && (declarator.type is ClassOrInterfaceType || declarator.type.isVarType) &&
                create.arguments.size in 2..3 && create.getArgument(0) is StringLiteralExpr && comparatorFree(create.getArgument(1))) {
                "$TICKET_EVIDENCE: expected a single project ticket field or a local used only for region tickets: $create"
            }
            val name = declarator.nameAsString
            require(method.findAll(VariableDeclarator::class.java).count { it.nameAsString == name } == 1 &&
                method.findAll(Parameter::class.java).none { it.nameAsString == name }) {
                "$TICKET_EVIDENCE: ambiguous local ticket $name"
            }
            val calls = method.findAll(NameExpr::class.java).filter { it.nameAsString == name }.map { reference ->
                val call = reference.parentNode.orElse(null) as? MethodCallExpr
                require(call != null && call.nameAsString in setOf("addRegionTicket", "removeRegionTicket") &&
                    regionCall(call) && call.getArgument(0) === reference && pure(call.getArgument(3)) &&
                    runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == CHUNK_CACHE) {
                    "$TICKET_EVIDENCE: local ticket $name escapes its region calls or drops a key with effects at $reference"
                }
                call
            }
            require(calls.isNotEmpty() && keyedByPosition(create.getArgument(1), calls)) {
                "$TICKET_EVIDENCE: local ticket $name must use its position as its key or a constant comparator"
            }
            locals.addAll(calls)
            transported += declaration
            actions += declaration to { convertTicket(declarator, create) }
        }
        for (ticket in fields.values) {
            if (ticket.field.findCompilationUnit().orElse(null) !== unit) continue
            require(ticket.failure == null) { "$TICKET_EVIDENCE: ${ticket.failure}: ${ticket.declarator}" }
            transported += ticket.field
            actions += ticket.field to { convertTicket(ticket.declarator, ticket.create) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (name != "addRegionTicket" && name != "removeRegionTicket") continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != CHUNK_CACHE) continue
            val type = call.getArgument(0)
            val field = runCatching { ((type as com.github.javaparser.resolution.Resolvable<*>).resolve() as ResolvedValueDeclaration).asField() }.getOrNull()
            val key = field?.let { "${it.declaringType().qualifiedName}.${it.name}" }
            val project = key?.let { fields[it] }
            val vanilla = field?.takeIf { it.declaringType().qualifiedName == TICKET_TYPE && it.isStatic }?.name
            val postTeleport = vanilla == "POST_TELEPORT" && name == "addRegionTicket" && pure(call.getArgument(3))
            require(regionCall(call) && (call in locals || project != null || postTeleport || (vanilla in KEPT_TICKETS && name == "addRegionTicket" && pure(call.getArgument(3))))) {
                "$TICKET_EVIDENCE: only a project ticket type held in a static final field, or an added vanilla DRAGON, FORCED, PORTAL, POST_TELEPORT or UNKNOWN " +
                    "ticket with an effect-free key, has an exact 26.1.2 form: $call"
            }
            if (postTeleport) {
                use()
                note(call, TICKET_SECTION, "adds the 1.21.1 POST_TELEPORT ticket (timeout 5, loading + simulation + expire-if-unloaded) through " +
                    "LegacyServerApis.POST_TELEPORT_TICKET, matching 1.21.1 TicketType.POST_TELEPORT (TicketType.java:18) keyless on 26.1.2")
            } else if (vanilla != null && project == null) {
                note(call, TICKET_SECTION, "adds the 26.1.2 vanilla TicketType.$vanilla (TicketType.java:21-29) as 26.1.2 vanilla does: keyless, and with " +
                    "that type's 26.1.2 flags and timeout rules (1.21.1 TicketType.java:13-19 keyed it and counted its timeout down unconditionally)")
            }
            transported += call
            actions += call to {
                if (postTeleport) {
                    call.setArgument(0, StaticJavaParser.parseExpression("${helper()}.POST_TELEPORT_TICKET"))
                }
                call.setName(if (name == "addRegionTicket") "addTicketWithRadius" else "removeTicketWithRadius")
                while (call.arguments.size > 3) call.arguments.removeAt(3)
            }
        }
    }

    private fun convertTicket(declarator: VariableDeclarator, create: MethodCallExpr) {
        // TicketStorage compares ticket types by identity. Allocate once at the original declaration,
        // including for per-invocation locals captured by a delayed removal.
        val timeout = if (create.arguments.size == 3) create.getArgument(2) else LongLiteralExpr("0L")
        if (!declarator.type.isVarType) {
            val type = declarator.type.clone() as ClassOrInterfaceType
            type.removeTypeArguments()
            declarator.setType(StaticJavaParser.parseClassOrInterfaceType(type.toString()))
        }
        declarator.setInitializer(ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType(TICKET_TYPE),
            NodeList<Expression>(timeout, StaticJavaParser.parseExpression(TICKET_FLAGS))))
    }

    /** `addRegionTicket(type, pos, distance, key)`, or NeoForge's five-argument form with forceTicks false. */
    private fun regionCall(call: MethodCallExpr) = call.arguments.size == 4 ||
        (call.arguments.size == 5 && (call.getArgument(4) as? BooleanLiteralExpr)?.value == false)

    /** Every project ticket type field, keyed `Owner.NAME`, with the reason it has no exact 26.1.2 form (null when it has one). */
    private fun ticketFields(types: TypeSolver): Map<String, TicketField> {
        tickets?.let { return it }
        val found = linkedMapOf<String, TicketField>()
        for (unit in units) for (create in unit.findAll(MethodCallExpr::class.java)) {
            if (create.nameAsString != "create") continue
            val resolved = runCatching { Neo2612Resolution.method(create, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != TICKET_TYPE) continue
            val declarator = create.parentNode.orElse(null) as? VariableDeclarator
            val field = declarator?.parentNode?.orElse(null) as? FieldDeclaration
            if (declarator == null || field == null || !field.isStatic || !field.isFinal || field.variables.size != 1) {
                looseTickets += create
                continue
            }
            val owner = (field.findAncestor(TypeDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null)) ?: continue
            found["$owner.${declarator.nameAsString}"] = TicketField(declarator, field, create, null)
        }
        val uses = found.keys.associateWith { mutableListOf<MethodCallExpr>() }
        val failures = mutableMapOf<String, String>()
        for (unit in units) for (reference in unit.findAll(Expression::class.java).filter { it is NameExpr || it is FieldAccessExpr }) {
            val simple = (reference as NodeWithSimpleName<*>).nameAsString
            if (found.keys.none { it.endsWith(".$simple") }) continue
            val field = runCatching { ((reference as com.github.javaparser.resolution.Resolvable<*>).resolve() as ResolvedValueDeclaration).asField() }.getOrNull() ?: continue
            val key = "${field.declaringType().qualifiedName}.${field.name}"
            if (key !in found) continue
            val call = reference.parentNode.orElse(null) as? MethodCallExpr
            val region = call != null && call.nameAsString in setOf("addRegionTicket", "removeRegionTicket") && call.arguments.isNonEmpty &&
                call.getArgument(0) === reference && regionCall(call) &&
                runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == CHUNK_CACHE
            if (!region) failures.putIfAbsent(key, "it is used outside ServerChunkCache#addRegionTicket/removeRegionTicket ($reference)")
            else uses.getValue(key) += call!!
        }
        tickets = found.mapValues { (key, ticket) ->
            val create = ticket.create
            val failure = failures[key] ?: when {
                create.arguments.size !in 2..3 || create.getArgument(0) !is StringLiteralExpr -> "its name must be a string literal"
                !comparatorFree(create.getArgument(1)) -> "its comparator must be a lambda, a method reference or Comparator.comparing* over them"
                uses.getValue(key).any { !pure(it.getArgument(3)) } -> "a ticket key with evaluation effects would be dropped"
                uses.getValue(key).any { it.nameAsString == "removeRegionTicket" } && !keyedByPosition(create.getArgument(1), uses.getValue(key)) ->
                    "a removal names one keyed ticket, which a keyless 26.1.2 ticket matches only when every key is its position under a chunk-position " +
                        "or constant comparator"
                else -> null
            }
            TicketField(ticket.declarator, ticket.field, create, failure)
        }
        return tickets!!
    }

    private fun comparatorFree(expression: Expression): Boolean = when (expression) {
        is LambdaExpr, is MethodReferenceExpr -> true
        is MethodCallExpr -> expression.nameAsString.startsWith("comparing") && expression.scope.map { it.toString().substringAfterLast('.') == "Comparator" }.orElse(false) &&
            expression.arguments.all { it is LambdaExpr || it is MethodReferenceExpr }
        else -> false
    }

    /** Every key is the ticket position itself under a comparator ordering chunk positions, or all keys compare equal. */
    private fun keyedByPosition(comparator: Expression, calls: List<MethodCallExpr>): Boolean {
        val constant = comparator is LambdaExpr && comparator.parameters.size == 2 &&
            comparator.expressionBody.map { it is IntegerLiteralExpr && it.asNumber().toInt() == 0 }.orElse(false)
        if (constant) return true
        val text = comparator.toString().replace(Regex("\\s+"), "")
        val chunkOrder = Regex("""(?:java\.util\.)?Comparator\.comparingLong\((?:net\.minecraft\.world\.level\.)?ChunkPos::toLong\)""").matches(text) ||
            (comparator is LambdaExpr && comparator.parameters.size == 2 && run {
                val (a, b) = comparator.parameters.map { it.nameAsString }
                text.endsWith("->Long.compare($a.toLong(),$b.toLong())")
            })
        return chunkOrder && calls.all { val position = it.getArgument(1); position is NameExpr && it.getArgument(3).toString() == position.toString() }
    }

    // ---- shared ----

    /** An expression whose evaluation has no effect: a name, a literal, `this`, a field read, or a platform position value. */
    private fun pure(expression: Expression): Boolean = when (expression) {
        is NameExpr, is LiteralExpr, is ThisExpr -> true
        is EnclosedExpr -> pure(expression.inner)
        is FieldAccessExpr -> pure(expression.scope) || expression.scope is TypeExpr
        is ObjectCreationExpr -> expression.anonymousClassBody.isEmpty && expression.type.nameAsString in VALUE_TYPES &&
            runCatching { expression.resolve().declaringType().qualifiedName }.getOrNull()?.let { it in VALUE_TYPES.values } == true &&
            expression.arguments.all { pure(it) }
        is MethodCallExpr -> expression.arguments.isEmpty() && expression.scope.map { pure(it) }.orElse(false) && run {
            val owner = runCatching { expression.resolve().declaringType().qualifiedName }.getOrNull()
            (expression.nameAsString in VALUE_GETTERS && owner in VALUE_OWNERS) ||
                (expression.nameAsString == "getId" && owner == "net.minecraft.world.entity.Entity")
        }
        is BinaryExpr -> pure(expression.left) && pure(expression.right)
        else -> false
    }

    private fun parameters(method: ResolvedMethodLikeDeclaration): List<String> =
        (0 until method.numberOfParams).map { runCatching { method.getParam(it).type.erasure().describe() }.getOrDefault("?") }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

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

    companion object {
        /** `(dimension|dimension_type, namespace:path, file)` of every dimension and dimension type JSON under `src/<set>/resources/data`. */
        internal fun declaredDimensionFiles(project: Path): List<Triple<String, String, Path>> {
            val src = project.resolve("src")
            if (!java.nio.file.Files.isDirectory(src)) return emptyList()
            val found = mutableListOf<Triple<String, String, Path>>()
            java.nio.file.Files.list(src).use { sets -> sets.toList() }.sorted().forEach { set ->
                val data = set.resolve("resources/data")
                if (!java.nio.file.Files.isDirectory(data)) return@forEach
                java.nio.file.Files.list(data).use { spaces -> spaces.toList() }.sorted().forEach { space ->
                    for (kind in listOf("dimension", "dimension_type")) {
                        val root = space.resolve(kind)
                        if (!java.nio.file.Files.isDirectory(root)) continue
                        java.nio.file.Files.walk(root).use { files -> files.filter { it.toString().endsWith(".json") && java.nio.file.Files.isRegularFile(it) }.sorted().toList() }
                            .forEach { file -> found += Triple(kind, "${space.fileName}:${root.relativize(file).toString().replace('\\', '/').removeSuffix(".json")}", file) }
                    }
                }
            }
            return found
        }

        /** Whether the 1.21.1 dimension type JSON sets the literal `natural: true`; anything else is checked by [Neo2612DimensionTypes]. */
        private fun naturalFlag(file: Path): Boolean = runCatching {
            val value = kotlinx.serialization.json.Json.parseToJsonElement(java.nio.file.Files.readString(file))
            (value as kotlinx.serialization.json.JsonObject)["natural"].let { it is kotlinx.serialization.json.JsonPrimitive && !it.isString && it.content == "true" }
        }.getOrDefault(false)

        /**
         * Null when the generated mixins registered for [project] restore the 1.21.1 clock and spawn compass of the natural
         * dimension type [id]: its namespace's owning mod declares it (`src/<set>/resources/data`) with `natural: true`, and that
         * mod's `LegacyNaturalClockMixin` and `LegacyNaturalCompassMixin` are registered with [id] in their scope; otherwise the reason.
         */
        fun naturalCoverage(project: Path, id: String, mixins: Neo2612GeneratedMixins?): String? {
            val owner = runCatching { Neo2612ModMetadata.namespaceOwner(project, id.substringBefore(':')) }.getOrNull()
                ?: return "no mod of the project owns the namespace ${id.substringBefore(':')}, so no generated mixin can be scoped to it"
            val declared = declaredDimensionFiles(project).any { it.first == "dimension_type" && it.second == id && naturalFlag(it.third) }
            if (!declared) return "it is not a natural dimension type the ${owner.modId} mod declares under src/<set>/resources/data"
            val scoped = owner.takeUnless { it.sourceSet == "main" }
            val registered = mixins?.registered(project).orEmpty().filter { it.owner == scoped && "\"$id\"" in it.source }.map { it.name }.toSet()
            return if (registered.containsAll(listOf(CLOCK_MIXIN, COMPASS_MIXIN))) null
            else "the generated $CLOCK_MIXIN and $COMPASS_MIXIN of the ${owner.modId} mod are not registered for it"
        }

        /**
         * The 1.21.1 `natural` flag of every dimension type the project declares (`src/<set>/resources/data/<ns>/dimension_type`),
         * for `LegacyServerApis.natural`: a type whose literal flag is not a boolean is left to the attribute answer.
         */
        internal fun declaredNaturalFlags(project: Path): Map<String, Boolean> = declaredDimensionFiles(project)
            .filter { it.first == "dimension_type" }
            .mapNotNull { (_, id, file) ->
                val flag = runCatching {
                    val value = kotlinx.serialization.json.Json.parseToJsonElement(java.nio.file.Files.readString(file))
                    ((value as kotlinx.serialization.json.JsonObject)["natural"] as? kotlinx.serialization.json.JsonPrimitive)
                        ?.takeUnless { it.isString }?.content?.toBooleanStrictOrNull()
                }.getOrNull()
                flag?.let { id to it }
            }.toMap(sortedMapOf())

        /**
         * `LegacyNaturalSyncMixin`: 1.21.1 synced each dimension type's `natural` flag to clients (the 1.21.1 synchronized
         * dimension type codec is DIRECT_CODEC, DimensionType.java:59); 26.1.2 filters the non-syncable
         * `gameplay/nether_portal_spawns_piglin` out of every synced attribute map (EnvironmentAttributes.java:132-134,
         * EnvironmentAttributeMap.java:23-38, RegistryDataLoader.java:151), so a client's type would always answer false.
         */
        internal fun naturalSyncMixin(template: (String) -> String) = Neo2612GeneratedMixins.Mixin(NATURAL_SYNC_MIXIN, template(NATURAL_SYNC_MIXIN),
            "net.minecraft.world.attribute.EnvironmentAttribute", "net/minecraft/world/attribute/EnvironmentAttribute.java", ENVIRONMENT_ATTRIBUTE_SHA256,
            family = "natural dimension type flag")

        private const val NATURAL_SYNC_MIXIN = "LegacyNaturalSyncMixin"
        private const val FIXED_TIMELINES = "LegacyFixedTimelines"
        /** sha256 of net/minecraft/world/attribute/EnvironmentAttribute.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val ENVIRONMENT_ATTRIBUTE_SHA256 = "a8b8bf5aa836a238d34bfb41bab50edf3f29e3511860321ef86505cac4465775"
        private const val DIMENSION_TYPE = "net.minecraft.world.level.dimension.DimensionType"
        private const val NATURAL_SECTION = "26.1.2 natural dimension types"
        private const val NATURAL_EVIDENCE = "1.21.1 DimensionType#natural() (DimensionType.java:59) was removed by 26.1.2, which moved what it controlled to " +
            "gameplay/nether_portal_spawns_piglin (NetherPortalBlock.java:70), bed_rule and the clock and compass item models"
        private const val NATURAL_NOTE = "reads the 1.21.1 `natural` flag through LegacyServerApis.natural (round 11 lead decision 2): exactly for the vanilla " +
            "types (1.21.1 overworld and overworld_caves true, the_nether and the_end false) and for the dimension types the project declares (their " +
            "1.21.1 JSON); for any other type, the type's own gameplay/nether_portal_spawns_piglin, which 26.1.2 vanilla sets on exactly its 1.21.1 " +
            "natural types (DimensionTypes.java:40; 1.21.1 NetherPortalBlock.java:72 tested natural, 26.1.2 :70 the attribute) and the port's dimension " +
            "type migration sets exactly for natural: true, so a type of another mod answers as its own 26.1.2 definition sets that attribute; the " +
            "generated LegacyNaturalSyncMixin syncs the attribute to clients, as 1.21.1 synced the flag"
        private const val DERIVED_MIXIN = "LegacyDerivedLevelMixin"
        private const val CLOCK_MIXIN = "LegacyNaturalClockMixin"
        private const val COMPASS_MIXIN = "LegacyNaturalCompassMixin"
        private const val TIME = "net.minecraft.client.renderer.item.properties.numeric.Time"
        private const val COMPASS_ANGLE = "net.minecraft.client.renderer.item.properties.numeric.CompassAngleState"
        /** sha256 of the two targets' sources in minecraft-patched-26.1.2.126-sources.jar. */
        private const val TIME_SHA256 = "54f981771f1e1dc1ed3cd501a77a68feca125736b7905e9cbf8484b851badc9f"
        private const val COMPASS_ANGLE_SHA256 = "f2100da5bdeca162b2724372075d9a96fde8d58613123ac25c0c05b0cda790b6"

        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        /** sha256 of net/minecraft/server/level/ServerLevel.java in minecraft-patched-26.1.2.126-sources.jar. */
        private const val SERVER_LEVEL_SHA256 = "96e00acaf9e3e25ec9077da433cfc9b225238cd7a6af50721ab56c6a46f49c9e"
        private const val LEVEL_DATA = "net.minecraft.world.level.storage.LevelData"
        private const val DERIVED_LEVEL_DATA = "net.minecraft.world.level.storage.DerivedLevelData"
        private const val PRIMARY_LEVEL_DATA = "net.minecraft.world.level.storage.PrimaryLevelData"
        private const val DRAGON_FIGHT = "net.minecraft.world.level.dimension.end.EndDragonFight"
        private const val DRAGON_DATA = "$DRAGON_FIGHT.Data"
        private const val TICKET_TYPE = "net.minecraft.server.level.TicketType"
        private const val CHUNK_CACHE = "net.minecraft.server.level.ServerChunkCache"
        private const val PALETTED_CONTAINER = "net.minecraft.world.level.chunk.PalettedContainer"
        private const val STRATEGY = "$PALETTED_CONTAINER.Strategy"
        private const val BORDER_DELEGATE = "net.minecraft.world.level.border.BorderChangeListener.DelegateBorderChangeListener"
        private const val CHUNK_GENERATOR = "net.minecraft.world.level.chunk.ChunkGenerator"
        private const val CARVING = "net.minecraft.world.level.levelgen.GenerationStep.Carving"
        private const val GENERATION_SETTINGS = "net.minecraft.world.level.biome.BiomeGenerationSettings"
        private const val GENERATION_BUILDER = "$GENERATION_SETTINGS.PlainBuilder"
        private const val TICKET_FLAGS = "$TICKET_TYPE.FLAG_LOADING | $TICKET_TYPE.FLAG_SIMULATION | $TICKET_TYPE.FLAG_CAN_EXPIRE_IF_UNLOADED"
        private const val DAY_TIME_SECTION = "26.1.2 day time and weather"
        private const val DRAGON_SECTION = "26.1.2 dragon fights"
        private const val TICKET_SECTION = "26.1.2 vanilla chunk tickets"
        private const val DRAGON_EVIDENCE = "1.21.1 EndDragonFight (EndDragonFight.java:102) was built from (level, seed, Data); 26.1.2 EnderDragonFight " +
            "is saved data created by createDefault() and init(level, seed, origin) (EnderDragonFight.java:123-163)"
        private const val CARVING_EVIDENCE = "1.21.1 ChunkGenerator#applyCarvers took a GenerationStep.Carving (ChunkGenerator.java:126) and the " +
            "platform only ran AIR (ChunkStatusTasks.java:140); 26.1.2 has one carver list and no step (ChunkGenerator.java:128, BiomeGenerationSettings.java:55)"
        private const val TICKET_EVIDENCE = "1.21.1 TicketType<T> (TicketType.java:21-25) keyed region tickets by a comparator over T with an " +
            "optional timeout; 26.1.2 TicketType (TicketType.java:10) is a record (timeout, flags) whose tickets carry no key"
        private val STRATEGIES = mapOf("SECTION_BIOMES" to "createForBiomes", "SECTION_STATES" to "createForBlockStates")
        private val KEPT_TICKETS = setOf("DRAGON", "FORCED", "PORTAL", "UNKNOWN")
        private val STRUCTURE_PARAMETERS = listOf("net.minecraft.core.RegistryAccess", "net.minecraft.world.level.chunk.ChunkGeneratorStructureState",
            "net.minecraft.world.level.StructureManager", "net.minecraft.world.level.chunk.ChunkAccess",
            "net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager")
        private val TRY_GENERATE_STRUCTURE_PARAMETERS = listOf(
            "net.minecraft.world.level.levelgen.structure.StructureSet.StructureSelectionEntry",
            "net.minecraft.world.level.StructureManager",
            "net.minecraft.core.RegistryAccess",
            "net.minecraft.world.level.levelgen.RandomState",
            "net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager",
            "long",
            "net.minecraft.world.level.chunk.ChunkAccess",
            "net.minecraft.world.level.ChunkPos",
            "net.minecraft.core.SectionPos"
        )
        private const val TRY_GENERATE_STRUCTURE_AT =
            "public net.minecraft.world.level.chunk.ChunkGenerator tryGenerateStructure(" +
                "Lnet/minecraft/world/level/levelgen/structure/StructureSet\$StructureSelectionEntry;" +
                "Lnet/minecraft/world/level/StructureManager;" +
                "Lnet/minecraft/core/RegistryAccess;" +
                "Lnet/minecraft/world/level/levelgen/RandomState;" +
                "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;" +
                "JLnet/minecraft/world/level/chunk/ChunkAccess;" +
                "Lnet/minecraft/world/level/ChunkPos;" +
                "Lnet/minecraft/core/SectionPos;" +
                "Lnet/minecraft/resources/ResourceKey;)Z"
        private val VALUE_TYPES = mapOf("BlockPos" to "net.minecraft.core.BlockPos", "ChunkPos" to "net.minecraft.world.level.ChunkPos")
        private val VALUE_GETTERS = setOf("getX", "getY", "getZ", "x", "z", "immutable")
        /** Immutable platform position values whose getters read a field (1.21.1 Vec3i, BlockPos, ChunkPos, ColumnPos). */
        private val VALUE_OWNERS = setOf("net.minecraft.core.Vec3i", "net.minecraft.core.BlockPos", "net.minecraft.world.level.ChunkPos",
            "net.minecraft.server.level.ColumnPos")
        private val LEVEL_MEMBERS = mapOf(
            "getDayTime" to (LEVEL to emptyList<String>()),
            "setDayTime" to (SERVER_LEVEL to listOf("long")),
            "setWeatherParameters" to (SERVER_LEVEL to listOf("int", "int", "boolean", "boolean")))
        private val LEVEL_EVIDENCE = mapOf(
            "getDayTime" to "1.21.1 Level#getDayTime (Level.java:959) read the level data's day time; 26.1.2 keeps the overworld's in the overworld clock (Level.java:875)",
            "setDayTime" to "1.21.1 ServerLevel#setDayTime (ServerLevel.java:452) wrote the level data's day time; 26.1.2 keeps the overworld's in the overworld clock",
            "setWeatherParameters" to "1.21.1 ServerLevel#setWeatherParameters (ServerLevel.java:313) wrote this level's ServerLevelData (DerivedLevelData " +
                "ignores the writes); 26.1.2 MinecraftServer#setWeatherParameters (MinecraftServer.java:1821) writes the server-wide WeatherData")
        private const val CLOCK = "the 26.1.2 overworld clock advances as the 1.21.1 overworld day time did (1 per tick, or NeoForge's day rate, while " +
            "advance_time is on and the tick rate runs normally: ServerClockManager.java:63-73, :212-218 against 1.21.1 ServerLevel.java:441-449, " +
            "Level.java:1239-1247), but in the clock phase before any level ticks (MinecraftServer.java:1128-1131) instead of inside the overworld's " +
            "tick (1.21.1 ServerLevel.java:358-360), and /time set day|noon|night|midnight moves to the next clock marker instead of an absolute time " +
            "(TimeCommand.java:181-191)"
        private val LEVEL_NOTES = mapOf(
            "getDayTime" to "reads the overworld clock through LegacyServerApis.getDayTime: 1.21.1 Level#getDayTime (Level.java:959) read the overworld's " +
                "day time for the overworld's primary data and every DerivedLevelData level (DerivedLevelData.java:39) and the synced value on a client; $CLOCK",
            "setDayTime" to "sets the overworld clock for the overworld's primary data and does nothing for a DerivedLevelData level, as 1.21.1 " +
                "(ServerLevel.java:452, DerivedLevelData.java:87); 26.1.2 ServerClockManager#setTotalTicks also resets the clock's partial tick and " +
                "sends the time at once (ServerClockManager.java:84-89, :131-141) where 1.21.1 kept NeoForge's fraction and synced every 20 ticks; $CLOCK",
            "setWeatherParameters" to "writes the server-wide weather for the overworld's primary data (MinecraftServer.java:1821-1828, the same five " +
                "writes as 1.21.1 ServerLevel.java:313-319) and does nothing for a DerivedLevelData level, as 1.21.1 (DerivedLevelData.java:54-108)")

        /** Source APIs these contracts migrate, for the per-file symbol gate. */
        val names = listOf(LEVEL, "net.minecraft.world.level.LevelReader", SERVER_LEVEL, DERIVED_LEVEL_DATA, DRAGON_FIGHT, TICKET_TYPE, CHUNK_CACHE, PALETTED_CONTAINER,
            "net.minecraft.world.level.border.BorderChangeListener", CHUNK_GENERATOR, "tryGenerateStructure", "net.minecraft.world.level.levelgen.GenerationStep", GENERATION_SETTINGS)
    }
}
