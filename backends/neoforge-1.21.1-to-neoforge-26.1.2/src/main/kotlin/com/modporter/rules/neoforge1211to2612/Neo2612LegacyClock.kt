package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Round 14 design D (user decisions 1-6, 5b): the day time of a project level data class with a day time of its own
 * ([Neo2612LegacyLevelData] with `getDayTime()`/`setDayTime(long)` overrides), installed through accessor mixins on the levels whose
 * 1.21.1 dimension type effects are one id (the installation's `<level>.dimensionType().effectsLocation().equals(<id>)` guard), becomes a
 * dedicated 26.1.2 WorldClock `<ns>:modporter_legacy/<type path>`, the default clock of each declared type with those effects.
 *
 * - The clock never advances on its own; its time is the data class's own 1.21.1 day time (its synced branch reads and writes the
 *   overworld clock through `LegacyServerApis.dataDayTime`), so every 26.1.2 clock reader and writer sees the 1.21.1 day time; writes are
 *   silent as 1.21.1's were (generated `LegacyClocks` and mixins).
 * - Its timelines: the vanilla 26.1.2 day and moon timelines (embedded `vanilla-2612-timelines.json`, sha256 of each jar entry) with
 *   every keyframe and period scaled by each 1.21.1 day length multiplier the project's `DimensionType` mixin proves (its `timeOfDay`
 *   `@ModifyVariable` and `moonPhase` `@Inject` over `Level.TICKS_PER_DAY * M()`, M's returns literal), each applying only while the
 *   multiplier has its value; the villager schedule and early game timelines unscaled (1.21.1 read `dayTime % 24000` and day counts);
 *   the DAY/NOON/NIGHT/MIDNIGHT markers period-less, so `/time set day` writes 1.21.1's raw 1000 (TimeCommand.java:19-22, :60-64).
 * - 1.21.1 client sync (user decision 5b): every 20 ticks and on join the clock in the 1.21.1 time packet encoding; the client keeps the
 *   1.21.1 client level day time and advances it per level tick ([LegacyClientClocks]).
 * - Local difficulty, villager restock days and TIME_SINCE_REST read the level's clock again (lead decision 1).
 *
 * Transports: `<level>.dimensionType().effectsLocation().equals(<id>)` becomes `LegacyServerApis.effectsIs(level, "<id>")` (the 1.21.1
 * effects of vanilla and declared types; another mod's type answers by its own 26.1.2 default clock, the authoritative definition);
 * level data `getDayTime()`/`setDayTime(long)` on server data, NeoForge 1.21.1 `SleepFinishedTimeEvent#getNewTime/setTimeAddition`,
 * `new ClientboundSetTimePacket(level.getGameTime(), level.getDayTime(), <daylight rule>)`, `ClientLevel#setDayTime` and the client
 * level data's doDaylightCycle read; the project's `DimensionType` mixin handlers are removed (their effect is the timelines').
 */
internal class Neo2612LegacyClock(private val units: List<CompilationUnit>, private val legacyData: Neo2612LegacyLevelData) {
    /** One legacy clock: the dimension type holding it, its 1.21.1 effects, data class and day length multipliers. */
    class Clock(val type: String, val effects: String, val data: String, val multipliers: Set<Int>, val multiplier: String) {
        val id = "${type.substringBefore(':')}:modporter_legacy/${type.substringAfter(':')}"
        fun timelines(): List<String> = multipliers.sorted().flatMap { listOf("$id/day_x$it", "$id/moon_x$it") } + listOf("$id/villager_schedule", "$id/early_game")
    }

    private val proofs = mutableMapOf<Path, Pair<List<Clock>, String?>>()
    /** The project `DimensionType` mixin handlers this transport removes, and nodes the game rule gates skip. */
    private val removedHandlers: MutableSet<MethodDeclaration> = Collections.newSetFromMap(IdentityHashMap())
    private val transportedNodes: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())

    fun clocks(project: Path): List<Clock> = proof(project).first
    fun failure(project: Path): String? = proof(project).second

    fun ownsLevelDataDayTimeCall(project: Path, call: MethodCallExpr, types: TypeSolver): Boolean {
        if (clocks(project).isEmpty()) return false
        if (call.nameAsString !in setOf("getDayTime", "setDayTime")) return false
        val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        if (resolved.declaringType().qualifiedName !in DATA_TYPES) return false
        val scope = call.scope.orElse(null) ?: return false
        if (scope is SuperExpr) return false
        return serverData(scope, types)
    }

    /** Whether [node] lies in a shape this transport replaces as a whole (the game rule gates skip it). */
    fun transported(node: Node): Boolean {
        var current: Node? = node
        while (current != null) {
            if (current in transportedNodes || current in removedHandlers) return true
            current = current.parentNode.orElse(null)
        }
        return false
    }

    private fun proof(project: Path): Pair<List<Clock>, String?> = proofs.getOrPut(project.toAbsolutePath().normalize()) {
        val shapes = legacyData.proven().filter { it.dayTime }
        if (shapes.isEmpty()) return@getOrPut emptyList<Clock>() to null
        runCatching { shapes.flatMap { prove(project, it) } }.fold({ it to null }, { emptyList<Clock>() to (it.message ?: it.toString()) })
    }

    private fun prove(project: Path, shape: Neo2612LegacyLevelData.Shape): List<Clock> {
        val installs = legacyData.installs().filter { it.data == shape.name }
        require(installs.isNotEmpty()) { "${shape.name} holds a day time of its own but no accessor installs it on a level" }
        // Every install is guarded by one effects id of the level it installs on, and sets levelData and serverLevelData together.
        val effects = installs.map { install -> guard(install) ?: throw IllegalArgumentException("${shape.name} is installed outside a " +
            "`<level>.dimensionType().effectsLocation().equals(<constant id>)` guard of the installed level: ${install.call}") }.toSet()
        require(effects.size == 1) { "${shape.name} is installed on levels of several 1.21.1 effects ids ${effects.sorted()}" }
        for (install in installs) {
            val block = install.call.findAncestor(BlockStmt::class.java).orElse(null)
            val argument = install.call.getArgument(0).toString()
            val other = if (install.field == "levelData") "serverLevelData" else "levelData"
            require(block != null && installs.any { it.field == other && it.call.findAncestor(BlockStmt::class.java).orElse(null) === block && it.call.getArgument(0).toString() == argument }) {
                "${shape.name} is installed on $other without the same instance on ${install.field} in the same block (1.21.1 Level#getDayTime read levelData, " +
                    "ServerLevel#setDayTime wrote serverLevelData): ${install.call}"
            }
        }
        val id = effects.single()
        require(!id.startsWith("minecraft:")) { "${shape.name} is installed on levels of the vanilla effects $id, which vanilla dimension types keep on vanilla clocks" }
        val types = Neo2612LevelInternals.declaredDimensionFiles(project).filter { it.first == "dimension_type" && effectsOf(it.third) == id }.map { it.second }.distinct()
        require(types.isNotEmpty()) { "no dimension type the project declares has the 1.21.1 effects $id that ${shape.name} is installed for" }
        val (multipliers, multiplier) = multipliers(id)
        return types.map { Clock(it, id, shape.name, multipliers, multiplier) }
    }

    /** The 1.21.1 `effects` of a dimension type JSON (default `minecraft:overworld`). */
    private fun effectsOf(file: Path): String? = runCatching {
        val value = (Json.parseToJsonElement(Files.readString(file)) as JsonObject)["effects"]
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: if (value == null) "minecraft:overworld" else return@runCatching null
        if (':' in text) text else "minecraft:$text"
    }.getOrNull()

    /** The constant effects id of an `if` guard enclosing [install] that tests the installed level's dimension type effects. */
    private fun guard(install: Neo2612LegacyLevelData.Install): String? {
        val receiver = install.call.scope.orElse(null) as? NameExpr ?: return null
        val level = castOf(receiver) ?: return null
        var current: Node = install.call
        while (true) {
            val parent = current.parentNode.orElse(null) ?: return null
            if (parent is IfStmt && parent.thenStmt === current) {
                for (equals in parent.condition.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "equals" && it.arguments.size == 1 }) {
                    val guarded = effectsLevel(equals) ?: continue
                    if (!sameLevel(guarded, level, parent.condition)) continue
                    return Neo2612DimensionTypes.locationValue(equals.getArgument(0))
                }
            }
            current = parent
        }
    }

    /** The level expression of `<level>.dimensionType().effectsLocation().equals(...)`, or null. */
    private fun effectsLevel(equals: MethodCallExpr): Expression? {
        val effects = equals.scope.orElse(null) as? MethodCallExpr ?: return null
        if (effects.nameAsString != "effectsLocation" || effects.arguments.isNonEmpty) return null
        val type = effects.scope.orElse(null) as? MethodCallExpr ?: return null
        if (type.nameAsString != "dimensionType" || type.arguments.isNonEmpty) return null
        return type.scope.orElse(null)
    }

    /** The level name a cast-initialised accessor local was cast from (`Accessor a = (Accessor) level;`). */
    private fun castOf(name: NameExpr): String? = runCatching {
        val variable = variable(name) ?: return@runCatching null
        val body = variable.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
            ?: variable.findAncestor(LambdaExpr::class.java).orElse(null) ?: return@runCatching null
        if (body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name.nameAsString }) return@runCatching null
        var initializer = variable.initializer.orElse(null)
        while (initializer is EnclosedExpr || initializer is CastExpr) initializer = if (initializer is EnclosedExpr) initializer.inner else (initializer as CastExpr).expression
        (initializer as? NameExpr)?.nameAsString
    }.getOrNull()

    /** The local variable declarator a name resolves to. */
    private fun variable(name: NameExpr): VariableDeclarator? = runCatching {
        when (val node = name.resolve().toAst().orElse(null)) {
            is VariableDeclarator -> node
            is VariableDeclarationExpr -> node.variables.singleOrNull { it.nameAsString == name.nameAsString }
            else -> null
        }
    }.getOrNull()

    /** Whether [guarded] names [level] or a pattern variable `<level> instanceof T <guarded>` of the same condition. */
    private fun sameLevel(guarded: Expression, level: String, condition: Expression): Boolean {
        val name = (guarded as? NameExpr)?.nameAsString ?: return false
        if (name == level) return true
        return condition.findAll(InstanceOfExpr::class.java).any { test ->
            val pattern = test.pattern.orElse(null) as? TypePatternExpr
            val tested = (test.expression as? NameExpr)?.nameAsString
            pattern != null && ((tested == level && pattern.nameAsString == name) || (tested == name && pattern.nameAsString == level))
        }
    }

    /**
     * The 1.21.1 day length multipliers of effects [id]: a project `@Mixin(DimensionType.class)` class whose `timeOfDay(J)F` `@ModifyVariable`
     * returns `Mth.frac(dayTime / (double) T() - 0.25)` and whose `moonPhase(J)I` `@Inject` sets `(int) (dayTime / (long) T() % 8L + 8L) % 8`,
     * both under `effectsLocation().equals(<id>)`, with `T()` returning `Level.TICKS_PER_DAY * M()`; M's values are the literals its static
     * field is assigned. Without such a mixin the multiplier is 1 (the vanilla formulas over the level's own day time).
     */
    private fun multipliers(id: String): Pair<Set<Int>, String> {
        val mixins = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { declaration ->
            declaration.getAnnotationByName("Mixin").map { mixinTarget(it) == DIMENSION_TYPE }.orElse(false)
        }
        val handlers = mixins.flatMap { it.methods }.filter { method -> method.findAll(MethodCallExpr::class.java).any { it.nameAsString == "effectsLocation" } }
        if (handlers.isEmpty()) return setOf(1) to "1"
        require(handlers.size == 2 && mixins.size == 1 && mixins.single().methods.size == 2 && mixins.single().fields.isEmpty()) {
            "the project's DimensionType mixin must hold exactly the timeOfDay and moonPhase handlers of effects $id: ${handlers.map { it.nameAsString }}"
        }
        val time = handlers.singleOrNull { target(it) == "timeOfDay(J)F" && it.getAnnotationByName("ModifyVariable").isPresent }
        val moon = handlers.singleOrNull { target(it) == "moonPhase(J)I" && it.getAnnotationByName("Inject").isPresent }
        require(time != null && moon != null) { "the project's DimensionType mixin must modify timeOfDay(J)F and inject into moonPhase(J)I" }
        for (handler in handlers) {
            val guards = handler.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "equals" && (it.scope.orElse(null) as? MethodCallExpr)?.nameAsString == "effectsLocation" }
            require(guards.size == 1 && Neo2612DimensionTypes.locationValue(guards.single().getArgument(0)) == id) {
                "the DimensionType mixin handler ${handler.nameAsString} must test effects $id once"
            }
        }
        val day = time.getParameter(1).nameAsString
        val timeText = text(time)
        val period = Regex("Mth\\.frac\\($day/\\(double\\)([A-Za-z_][\\w.]*)\\(\\)-0\\.25\\)").find(timeText)?.groupValues?.get(1)
        val moonDay = moon.getParameter(0).nameAsString
        val moonText = text(moon)
        val moonPeriod = Regex("setReturnValue\\(\\(int\\)\\($moonDay/\\(long\\)([A-Za-z_][\\w.]*)\\(\\)%8L\\+8L\\)%8\\)").find(moonText)?.groupValues?.get(1)
        require(period != null && period == moonPeriod && "return${time.getParameter(0).nameAsString};" in timeText) {
            "the DimensionType mixin must return Mth.frac(dayTime / (double) T() - 0.25) or the variable unchanged, and set (int) (dayTime / (long) T() % 8L + 8L) % 8"
        }
        val periodCall = (time.findAll(MethodCallExpr::class.java).firstOrNull { it.toString().replace(" ", "") == "$period()" })
            ?: throw IllegalArgumentException("cannot bind $period()")
        val periodMethod = declarationOf(periodCall) ?: throw IllegalArgumentException("$period() is not a project static method")
        val product = (periodMethod.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? BinaryExpr
        require(product != null && product.operator == BinaryExpr.Operator.MULTIPLY) { "$period() must return Level.TICKS_PER_DAY * M()" }
        val call = listOf(product.left to product.right, product.right to product.left).firstOrNull { (left, right) ->
            (left.toString() == "Level.TICKS_PER_DAY" || left.toString() == "net.minecraft.world.level.Level.TICKS_PER_DAY" || left.toString() == "24000") &&
                right is MethodCallExpr && right.arguments.isEmpty()
        }?.second ?: throw IllegalArgumentException("$period() must return Level.TICKS_PER_DAY * M()")
        val multiplierMethod = declarationOf(call as MethodCallExpr) ?: throw IllegalArgumentException("$call is not a project static method")
        val owner = multiplierMethod.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElseThrow()
        return values(multiplierMethod) to "$owner.${multiplierMethod.nameAsString}()"
    }

    /** The literal values a static int method `M()` returns: `[if (F < 0) { F = <literals>; }] return F;` with every write of F literal. */
    private fun values(method: MethodDeclaration): Set<Int> {
        require(method.isStatic && method.parameters.isEmpty() && method.type.asString() == "int") { "${method.nameAsString}() must be a static int method" }
        val statements = method.body.orElseThrow().statements
        val field = ((statements.lastOrNull() as? ReturnStmt)?.expression?.orElse(null) as? NameExpr)?.nameAsString
            ?: throw IllegalArgumentException("${method.nameAsString}() must return a static field")
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
        val declaration = owner.fields.singleOrNull { f -> f.variables.any { it.nameAsString == field } }
        require(declaration != null && declaration.isStatic && declaration.isPrivate && declaration.variables.size == 1) { "${method.nameAsString}() must return a private static field" }
        val initial = literals(declaration.variables[0].initializer.orElse(null)) ?: throw IllegalArgumentException("$field must start at a literal")
        require(statements.size == 1 || (statements.size == 2 && guardsNegative(statements[0], field) && initial.all { it < 0 })) {
            "${method.nameAsString}() must be `[if ($field < 0) { $field = ...; }] return $field;` over a negative initial value"
        }
        val values = mutableSetOf<Int>()
        for (assignment in owner.findAll(AssignExpr::class.java).filter { (it.target as? NameExpr)?.nameAsString == field || (it.target as? FieldAccessExpr)?.nameAsString == field }) {
            require(assignment.operator == AssignExpr.Operator.ASSIGN) { "$field is changed by $assignment" }
            values += literals(assignment.value) ?: literals(localCall(assignment.value)) ?: throw IllegalArgumentException("$field is assigned a value that is no literal: $assignment")
        }
        require(values.isNotEmpty() && values.all { it > 0 }) { "$field takes no positive literal multiplier" }
        return values
    }

    private fun guardsNegative(statement: com.github.javaparser.ast.stmt.Statement, field: String): Boolean {
        val test = statement as? IfStmt ?: return false
        return test.elseStmt.isEmpty && test.condition.toString().replace(" ", "") == "$field<0"
    }

    /** Literal ints of a literal, a parenthesised literal or a conditional of literals. */
    private fun literals(expression: Expression?): Set<Int>? = when (expression) {
        is IntegerLiteralExpr -> setOf(expression.asNumber().toInt())
        is UnaryExpr -> if (expression.operator == UnaryExpr.Operator.MINUS) literals(expression.expression)?.map { -it }?.toSet() else null
        is EnclosedExpr -> literals(expression.inner)
        is ConditionalExpr -> literals(expression.thenExpr)?.let { a -> literals(expression.elseExpr)?.let { b -> a + b } }
        else -> null
    }

    /** The single returned expression of the static no-argument project method a local holding [expression] was initialised with. */
    private fun localCall(expression: Expression): Expression? = runCatching {
        val name = expression as? NameExpr ?: return@runCatching null
        val variable = variable(name) ?: return@runCatching null
        val call = variable.initializer.orElse(null) as? MethodCallExpr ?: return@runCatching null
        val method = declarationOf(call) ?: return@runCatching null
        (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
    }.getOrNull()

    /** The project declaration of a static no-argument method call, matched by owner and name. */
    private fun declarationOf(call: MethodCallExpr): MethodDeclaration? {
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return null
        if (!resolved.isStatic || resolved.numberOfParams != 0) return null
        val owner = resolved.declaringType().qualifiedName
        return units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.firstOrNull { it.fullyQualifiedName.orElse(null) == owner }
            ?.methods?.singleOrNull { it.nameAsString == resolved.name && it.parameters.isEmpty() && it.isStatic }
    }

    private fun text(method: MethodDeclaration) = method.body.orElseThrow().toString().replace(Regex("\\s+"), "")

    private fun target(method: MethodDeclaration): String? = method.annotations.firstNotNullOfOrNull { annotation ->
        (annotation as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == "method" }?.value?.let { value ->
            (value as? StringLiteralExpr)?.value ?: ((value as? ArrayInitializerExpr)?.values?.singleOrNull() as? StringLiteralExpr)?.value
        }
    }

    private fun mixinTarget(annotation: AnnotationExpr): String? {
        val value = when (annotation) {
            is SingleMemberAnnotationExpr -> annotation.memberValue
            is NormalAnnotationExpr -> annotation.pairs.singleOrNull { it.nameAsString == "value" }?.value
            else -> null
        }
        val type = (value as? ClassExpr)?.type ?: ((value as? ArrayInitializerExpr)?.values?.singleOrNull() as? ClassExpr)?.type ?: return null
        return runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
    }

    // ---- transport ----

    /** Whether [call] (an `effectsLocation()` read) is transported here, so the removed-member gate lets it pass. */
    fun effectsEntry(project: Path, call: MethodCallExpr): Boolean {
        if (clocks(project).isEmpty()) return false
        if (removedHandlers.any { it.isAncestorOf(call) } || call.findAncestor(MethodDeclaration::class.java).map { handlerOf(project, it) }.orElse(false)) return true
        val equals = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
        return equals.nameAsString == "equals" && equals.scope.orElse(null) === call && equals.arguments.size == 1 &&
            Neo2612DimensionTypes.locationValue(equals.getArgument(0)) != null && effectsLevel(equals) != null
    }

    /** Whether [method] is a handler of the proven project DimensionType mixin. */
    private fun handlerOf(project: Path, method: MethodDeclaration): Boolean {
        if (clocks(project).isEmpty()) return false
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        return owner.getAnnotationByName("Mixin").map { mixinTarget(it) == DIMENSION_TYPE }.orElse(false) &&
            method.findAll(MethodCallExpr::class.java).any { it.nameAsString == "effectsLocation" }
    }

    /** A default moon query may not silently bypass a DimensionType moon hook outside the proved clock family. */
    fun requireMoonDispatch(project: Path) {
        failure(project)?.let { throw IllegalArgumentException("Unproven legacy moon clock: $it") }
        for (owner in units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }) {
            if (!owner.getAnnotationByName("Mixin").map { mixinTarget(it) == DIMENSION_TYPE }.orElse(false)) continue
            for (method in owner.methods) {
                val methodSelectors = method.annotations.filterIsInstance<NormalAnnotationExpr>()
                    .flatMap { it.pairs }.filter { it.nameAsString == "method" }
                require(methodSelectors.all { pair -> pair.value is StringLiteralExpr ||
                    (pair.value is ArrayInitializerExpr && pair.value.asArrayInitializerExpr().values.all { it is StringLiteralExpr }) }) {
                    "Cannot classify a DimensionType method selector while transporting moon phase: ${method.nameAsString}"
                }
                val selectors = method.annotations.flatMap { annotation ->
                    if (annotation is NormalAnnotationExpr) annotation.pairs.filter { it.nameAsString in setOf("method", "value") }
                        .flatMap { it.value.findAll(StringLiteralExpr::class.java).map(StringLiteralExpr::getValue) } else emptyList()
                }
                val directMoon = method.nameAsString == "moonPhase" && method.parameters.size == 1 &&
                    method.getParameter(0).type.toString() == "long" && method.type.toString() == "int"
                if (!directMoon && selectors.none { it == "moonPhase" || it.startsWith("moonPhase(") }) continue
                require(target(method) == "moonPhase(J)I" && handlerOf(project, method)) {
                    "DimensionType moonPhase hook is outside the proved legacy-clock formula: ${method.nameAsString}"
                }
            }
        }
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>, helper: () -> String,
             use: () -> Unit, note: (Node, String, String) -> Unit) {
        val clocks = clocks(project)
        failure(project)?.let { reason ->
            if (legacyData.proven().any { it.dayTime && it.declaration.findCompilationUnit().orElse(null) === unit }) throw IllegalArgumentException("$EVIDENCE: $reason")
            return
        }
        if (clocks.isEmpty()) return
        val client = "com.modporter.generated.${Neo2612ModMetadata.modIdOrNull(project) ?: Neo2612Datagen().modId(project)}.v2612.client.LegacyClientClocks"
        // The data classes' day time overrides stay as the methods the clock calls.
        for (shape in legacyData.proven().filter { it.dayTime && it.declaration.findCompilationUnit().orElse(null) === unit }) {
            note(shape.declaration, SECTION, "keeps its 1.21.1 getDayTime/setDayTime as the day time of the generated legacy clock${if (clocks.size == 1) "" else "s"} " +
                "${clocks.filter { it.data == shape.name }.joinToString { it.id }} (round 14 design D): every 26.1.2 reader of the clock reads it and every " +
                "writer writes it, silently as 1.21.1 did")
            for (annotation in shape.dayOverrides) actions += annotation to { annotation.remove() }
        }
        // The project's DimensionType mixin: its formulas are the generated timelines'.
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (!handlerOf(project, method)) continue
            removedHandlers += method
            note(method, SECTION, "is removed: 26.1.2 DimensionType has no timeOfDay or moonPhase (the type's timelines sample its default clock); the " +
                "generated legacy clock timelines carry this formula's day length (x${clocks.first().multipliers.sorted().joinToString("/x")}), the " +
                "1.21.1 truncating moon phase and the day timeline's keyframes, which replace the 1.21.1 cosine time of day as for every vanilla dimension")
            actions += method to { method.remove() }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (removedHandlers.any { it.isAncestorOf(call) }) continue
            when (call.nameAsString) {
                "equals" -> {
                    val level = effectsLevel(call) ?: continue
                    if (call.arguments.size != 1) continue
                    val effects = (call.scope.get() as MethodCallExpr)
                    val owner = runCatching { Neo2612Resolution.method(effects, types).declaringType().qualifiedName }.getOrNull()
                    if (owner != DIMENSION_TYPE) continue
                    val id = Neo2612DimensionTypes.locationValue(call.getArgument(0))
                        ?: throw IllegalArgumentException("$EFFECTS_EVIDENCE; the compared id is no constant: $call")
                    use()
                    note(call, SECTION, "compares the level's 1.21.1 dimension type effects through LegacyServerApis.effectsIs: vanilla and the project's declared " +
                        "types by their 1.21.1 effects" + (if (clocks.any { it.effects == id }) "; another mod's type by its own 26.1.2 definition, " +
                        "which shows this time of day exactly when its default clock is the legacy clock ${clocks.filter { it.effects == id }.joinToString { it.id }}" else
                            "; another mod's type fails at run time (its 1.21.1 effects are unknown)"))
                    actions += call to { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper()), "effectsIs", NodeList(level.clone(), StringLiteralExpr(id)))) }
                }
                "getDayTime", "setDayTime" -> {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val owner = resolved.declaringType().qualifiedName
                    val scope = call.scope.orElse(null) ?: continue
                    if (owner == CLIENT_LEVEL && call.nameAsString == "setDayTime" && call.arguments.size == 1) {
                        note(call, SECTION, "sets the 1.21.1 client level day time of a legacy clock level (ClientLevel.java:258-267: a negative time turns " +
                            "doDaylightCycle off) through LegacyClientClocks.setDayTime; any other level fails at run time")
                        actions += call to { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(client), "setDayTime", NodeList(scope.clone(), call.getArgument(0)))) }
                        continue
                    }
                    // A call bound to a project data class's own method stays: the method is kept.
                    if (owner !in DATA_TYPES) continue
                    if (scope is SuperExpr) throw IllegalArgumentException("$EVIDENCE; a super call of level data ${call.nameAsString} needs explicit transport: $call")
                    if (!serverData(scope, types)) continue
                    use()
                    val name = if (call.nameAsString == "getDayTime") "dataDayTime" else "dataSetDayTime"
                    note(call, SECTION, "reads or writes the 1.21.1 level data day time through LegacyServerApis.$name: the overworld clock for the primary " +
                        "data (a write that changes nothing is skipped, keeping the clock's partial tick), the overworld clock or nothing for a DerivedLevelData, " +
                        "and the project data class's own methods")
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression(helper()))
                        call.setName(name)
                        call.arguments.add(0, scope)
                    }
                }
                "getNewTime", "setTimeAddition" -> {
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (owner != SLEEP_EVENT) continue
                    val scope = call.scope.orElse(null) ?: throw IllegalArgumentException("An implicit SleepFinishedTimeEvent receiver needs explicit transport: $call")
                    use()
                    note(call, SECTION, "reads or sets the 1.21.1 sleep wake-up time through LegacyServerApis (NeoForge 1.21.1 SleepFinishedTimeEvent: " +
                        "newTime the next whole day after the level's day time + 24000, a time before the level's day time refused); 26.1.2 takes it as " +
                        "ClockAdjustment.Absolute on the level's default clock (SleepFinishedTimeEvent.java, ServerLevel.java:368-375)")
                    val name = if (call.nameAsString == "getNewTime") "sleepNewTime" else "sleepTimeAddition"
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression(helper()))
                        call.setName(name)
                        call.arguments.add(0, scope)
                    }
                }
                "getBoolean" -> clientDaylight(call, types, client, actions, note)
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "ClientboundSetTimePacket" || creation.arguments.size != 3) continue
            val level = timePacketLevel(creation) ?: throw IllegalArgumentException("1.21.1 ClientboundSetTimePacket(gameTime, dayTime, tickDayTime) carried one " +
                "level's day time; 26.1.2 sends clock states (ClientboundSetTimePacket.java): only `new ClientboundSetTimePacket(level.getGameTime(), " +
                "level.getDayTime(), level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT))` of one level has a transport: $creation")
            use()
            transportedNodes += creation
            note(creation, SECTION, "sends the server's clock states (ServerClockManager#createFullSyncPacket), which carry the level's default clock: a legacy " +
                "clock in the 1.21.1 encoding of this packet, any other clock as 26.1.2 sends it")
            actions += creation to { creation.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper()), "timePacket", NodeList(level.clone()))) }
        }
    }

    /** `<accessor>.<levelData getter>().getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)` of a client level: the 1.21.1 client daylight flag. */
    private fun clientDaylight(call: MethodCallExpr, types: TypeSolver, client: String, actions: MutableList<Pair<Node, () -> Unit>>, note: (Node, String, String) -> Unit) {
        if (call.arguments.size != 1 || call.getArgument(0).toString().substringAfterLast('.') != "RULE_DAYLIGHT") return
        val rules = call.scope.orElse(null) as? MethodCallExpr ?: return
        if (rules.nameAsString != "getGameRules" || rules.arguments.isNonEmpty) return
        val getter = rules.scope.orElse(null) as? MethodCallExpr ?: return
        val receiver = getter.scope.orElse(null) as? NameExpr ?: return
        if (getter.arguments.isNonEmpty || !legacyData.levelDataGetter(getter)) return
        val level = castOf(receiver) ?: return
        // The level the accessor local was cast from, typed in its own scope.
        val local = variable(receiver)?.initializer?.orElse(null)?.findFirst(NameExpr::class.java)?.orElse(null) ?: return
        val levelType = runCatching { Neo2612Resolution.type(local, types).describe() }.getOrNull() ?: return
        if (levelType != CLIENT_LEVEL) return
        transportedNodes += call
        note(call, SECTION, "reads the 1.21.1 client level's doDaylightCycle (set by the last time packet, ClientLevel.java:258-267) of a legacy clock level " +
            "through LegacyClientClocks.daylight; any other level fails at run time")
        actions += call to { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(client), "daylight", NodeList(NameExpr(level)))) }
    }

    /** The level `L` of `new ClientboundSetTimePacket(L.getGameTime(), L.getDayTime(), L.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT))`. */
    private fun timePacketLevel(creation: ObjectCreationExpr): Expression? {
        val (game, day, daylight) = creation.arguments.toList()
        fun level(expression: Expression, name: String) = (expression as? MethodCallExpr)?.takeIf { it.nameAsString == name && it.arguments.isEmpty() }?.scope?.orElse(null)
        val level = level(game, "getGameTime") as? NameExpr ?: return null
        if (level(day, "getDayTime")?.toString() != level.toString()) return null
        val read = daylight as? MethodCallExpr ?: return null
        if (read.nameAsString != "getBoolean" || read.arguments.size != 1 || read.getArgument(0).toString().substringAfterLast('.') != "RULE_DAYLIGHT") return null
        if (level(read.scope.orElse(null) ?: return null, "getGameRules")?.toString() != level.toString()) return null
        return level
    }

    /** Whether [scope] is statically a server level data: a 1.21.1 `ServerLevelData` or a proven data class. */
    private fun serverData(scope: Expression, types: TypeSolver): Boolean {
        val type = runCatching { Neo2612Resolution.type(scope, types) }.getOrNull()?.takeIf { it.isReferenceType } ?: return false
        val declaration = type.asReferenceType().typeDeclaration.orElse(null) ?: return false
        return isA(declaration, SERVER_LEVEL_DATA) || legacyData.proven().any { it.name == declaration.qualifiedName }
    }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    // ---- generated ----

    /** Generated classes and data of the project's legacy clocks, keyed by output path. */
    fun generated(project: Path, serverPackage: String, hasRegistryBootstrap: Boolean, template: (String) -> String): Map<Path, String> {
        val clocks = clocks(project)
        if (clocks.isEmpty()) return emptyMap()
        val output = linkedMapOf<Path, String>()
        val ids = clocks.joinToString(", ") { "\"${it.id}\"" }
        val gates = clocks.flatMap { clock -> clock.multipliers.sorted().flatMap { m ->
            listOf("Map.entry(\"${clock.id}/day_x$m\", new Gate(\"${clock.id}\", $m, false))", "Map.entry(\"${clock.id}/moon_x$m\", new Gate(\"${clock.id}\", $m, true))")
        } }.joinToString(",\n        ")
        val multiplier = clocks.joinToString("") { clock ->
            val ported = clock.multipliers.sorted()
            "if (\"${clock.id}\".equals(clock)) {\n            int value = ${clock.multiplier};\n            if (${ported.joinToString(" || ") { "value == $it" }}) {\n" +
                "                return value;\n            }\n            throw new IllegalStateException(\"The 1.21.1 day length multiplier of ${clock.id} is \" + value " +
                "+ \", for which no timelines were ported (${ported.joinToString("/")})\");\n        }\n        "
        }
        val data = clocks.map { it.data }.distinct()
        val get = data.joinToString("") { "if (data instanceof $it legacy) {\n            return legacy.getDayTime();\n        }\n        " }
        val set = data.joinToString("") { "if (data instanceof $it legacy) {\n            legacy.setDayTime(time);\n            return;\n        }\n        " }
        val vanilla = vanillaTimelines()
        val bootstrapClocks = clocks.map { it.id }.distinct().joinToString("\n        ") { clockId ->
            "context.register(ResourceKey.create(Registries.WORLD_CLOCK, Identifier.fromNamespaceAndPath(\"${clockId.substringBefore(':')}\", \"${clockId.substringAfter(':')}\")), new WorldClock());"
        }
        val bootstrapTimelines = buildString {
            for (clock in clocks) {
                val namespace = clock.id.substringBefore(':')
                val path = clock.id.substringAfter(':')
                val varName = "clock_${length}"
                append("        Holder<WorldClock> $varName = context.lookup(Registries.WORLD_CLOCK).getOrThrow(ResourceKey.create(Registries.WORLD_CLOCK, Identifier.fromNamespaceAndPath(\"$namespace\", \"$path\")));\n")
                for (m in clock.multipliers.sorted()) {
                    append(timelineBootstrapCall("$namespace:$path/day_x$m", varName, scaled(vanilla.getValue("minecraft:day"), clock.id, m, markers = false)))
                    append(timelineBootstrapCall("$namespace:$path/moon_x$m", varName, scaled(vanilla.getValue("minecraft:moon"), clock.id, m, markers = false)))
                }
                append(timelineBootstrapCall("$namespace:$path/villager_schedule", varName, scaled(vanilla.getValue("minecraft:villager_schedule"), clock.id, 1, markers = false)))
                val early = JsonObject(scaled(vanilla.getValue("minecraft:early_game"), clock.id, 1, markers = false) + mapOf("time_markers" to buildJsonObject {
                    for ((name, ticks) in listOf("day" to 1000, "midnight" to 18000, "night" to 13000, "noon" to 6000))
                        putJsonObject("minecraft:$name") { put("show_in_commands", true); put("ticks", ticks) }
                }))
                append(timelineBootstrapCall("$namespace:$path/early_game", varName, early))
            }
        }.trim()
        output[project.resolve("src/main/java/${serverPackage.replace('.', '/')}/LegacyClocks.java")] = template("LegacyClocks").replace("@PACKAGE@", serverPackage)
            .replace("@BOOTSTRAP_CLOCKS@", bootstrapClocks).replace("@BOOTSTRAP_TIMELINES@", bootstrapTimelines)
            .replace("@CLOCK_IDS@", ids).replace("@GATES@", gates).replace("@MULTIPLIER@", multiplier).replace("@DATA_GET@", get).replace("@DATA_SET@", set)
        val clientPackage = "com.modporter.generated.${Neo2612ModMetadata.modIdOrNull(project) ?: Neo2612Datagen().modId(project)}.v2612.client"
        output[project.resolve("src/main/java/${clientPackage.replace('.', '/')}/LegacyClientClocks.java")] = template("LegacyClientClocks")
            .replace("@PACKAGE@", clientPackage).replace("@CLOCK_IDS@", ids)
        val resourceRoot = resourceRoot(project, hasRegistryBootstrap)
        for (clock in clocks) {
            val namespace = clock.id.substringBefore(':')
            val path = clock.id.substringAfter(':')
            fun put(relative: String, json: JsonElement) { output[resourceRoot.resolve("data/$namespace/$relative.json")] = pretty.encodeToString(JsonElement.serializer(), json) + "\n" }
            put("world_clock/$path", JsonObject(emptyMap()))
            for (m in clock.multipliers.sorted()) {
                put("timeline/$path/day_x$m", scaled(vanilla.getValue("minecraft:day"), clock.id, m, markers = false))
                put("timeline/$path/moon_x$m", scaled(vanilla.getValue("minecraft:moon"), clock.id, m, markers = false))
            }
            put("timeline/$path/villager_schedule", scaled(vanilla.getValue("minecraft:villager_schedule"), clock.id, 1, markers = false))
            put("timeline/$path/early_game", JsonObject(scaled(vanilla.getValue("minecraft:early_game"), clock.id, 1, markers = false) + mapOf("time_markers" to buildJsonObject {
                // 1.21.1 /time set day|noon|night|midnight wrote these raw times (TimeCommand.java:19-22, :60-64): period-less markers resolve to them.
                for ((name, ticks) in listOf("day" to 1000, "midnight" to 18000, "night" to 13000, "noon" to 6000))
                    putJsonObject("minecraft:$name") { put("show_in_commands", true); put("ticks", ticks) }
            })))
        }
        return output
    }

    private fun resourceRoot(project: Path, hasRegistryBootstrap: Boolean): Path {
        // The Groovy run and main source set explicitly share this directory. Seed the same files the
        // registry provider writes so processResources has one copy before and after a data run.
        val build = project.resolve("build.gradle")
        if (hasRegistryBootstrap && Files.isRegularFile(build)) {
            val script = Files.readString(build)
            if ("'--output', file('src/generated/resources/').getAbsolutePath()" in script &&
                script.lineSequence().any { it.trim() == "srcDir 'src/generated/resources'" }) {
                return project.resolve("src/generated/resources")
            }
        }
        return project.resolve("src/main/resources")
    }

    /** The generated mixins of the project's legacy clocks. */
    fun mixins(project: Path, serverPackage: String, template: (String) -> String): List<Neo2612GeneratedMixins.Mixin> {
        if (clocks(project).isEmpty()) return emptyList()
        val clocks = "$serverPackage.LegacyClocks"
        val client = "com.modporter.generated.${Neo2612ModMetadata.modIdOrNull(project) ?: Neo2612Datagen().modId(project)}.v2612.client.LegacyClientClocks"
        fun mixin(name: String, target: String, source: String, side: Neo2612GeneratedMixins.Side = Neo2612GeneratedMixins.Side.COMMON) =
            Neo2612GeneratedMixins.Mixin(name, template(name).replace("@CLOCKS@", clocks).replace("@CLIENT_CLOCKS@", client), target, source,
                TARGET_SHA256.getValue(source), side, family = "legacy day time clock")
        return listOf(
            mixin("LegacyClockManagerMixin", "net.minecraft.world.clock.ServerClockManager", "net/minecraft/world/clock/ServerClockManager.java"),
            mixin("LegacyClockInstanceMixin", "net.minecraft.world.clock.ServerClockManager\$ClockInstance", "net/minecraft/world/clock/ServerClockManager.java"),
            mixin("LegacyClockServerMixin", "net.minecraft.server.MinecraftServer", "net/minecraft/server/MinecraftServer.java"),
            mixin("LegacyClockTimelineMixin", "net.minecraft.world.attribute.EnvironmentAttributeSystem\$Builder", "net/minecraft/world/attribute/EnvironmentAttributeSystem.java"),
            mixin("LegacyClockLevelMixin", "net.minecraft.server.level.ServerLevel", "net/minecraft/server/level/ServerLevel.java"),
            mixin("LegacyClockRegionMixin", "net.minecraft.server.level.WorldGenRegion", "net/minecraft/server/level/WorldGenRegion.java"),
            mixin("LegacyClockVillagerMixin", "net.minecraft.world.entity.npc.villager.Villager", "net/minecraft/world/entity/npc/villager/Villager.java"),
            mixin("LegacyClockRestMixin", "net.minecraft.server.level.ServerPlayer", "net/minecraft/server/level/ServerPlayer.java"),
            mixin("LegacyClientClockMixin", "net.minecraft.client.ClientClockManager", "net/minecraft/client/ClientClockManager.java", Neo2612GeneratedMixins.Side.CLIENT),
            mixin("LegacyClientLevelClockMixin", "net.minecraft.client.multiplayer.ClientLevel", "net/minecraft/client/multiplayer/ClientLevel.java", Neo2612GeneratedMixins.Side.CLIENT),
            mixin("LegacyClientTimePacketMixin", "net.minecraft.client.multiplayer.ClientPacketListener", "net/minecraft/client/multiplayer/ClientPacketListener.java",
                Neo2612GeneratedMixins.Side.CLIENT),
            mixin("LegacyClockDebugMixin", "net.minecraft.client.gui.components.debug.DebugEntryLocalDifficulty",
                "net/minecraft/client/gui/components/debug/DebugEntryLocalDifficulty.java", Neo2612GeneratedMixins.Side.CLIENT))
    }

    /** `LegacyServerApis` placeholders of the legacy clocks: the day time dispatches, the effects table and the cross-mod effects answers. */
    fun apiPlaceholders(project: Path, serverPackage: String): Map<String, String> {
        val clocks = clocks(project)
        val legacy = "$serverPackage.LegacyClocks"
        val data = clocks.map { it.data }.distinct()
        val declared = Neo2612LevelInternals.declaredDimensionFiles(project).filter { it.first == "dimension_type" }.mapNotNull { (_, id, file) -> effectsOf(file)?.let { id to it } }
        return mapOf(
            "@LEGACY_MOON_PHASE@" to clocks.joinToString("") { clock ->
                "if (type.defaultClock().flatMap(Holder::unwrapKey).map(key -> \"${clock.id}\".equals(key.identifier().toString())).orElse(false)) {\n" +
                    "            int multiplier = $legacy.multiplier(\"${clock.id}\");\n" +
                    "            return (int)(time / (long)(24000 * multiplier) % 8L + 8L) % 8;\n        }\n        "
            },
            "@LEGACY_GET_DAY_TIME@" to (if (clocks.isEmpty()) "" else "if ($legacy.legacy(level)) {\n            return level.getDefaultClockTime();\n        }\n        "),
            "@LEGACY_SET_DAY_TIME@" to (if (clocks.isEmpty()) "" else "if ($legacy.legacy(level)) {\n            level.getServer().clockManager().setTotalTicks(" +
                "level.dimensionType().defaultClock().orElseThrow(), time);\n            return;\n        }\n        "),
            "@DATA_GETDAYTIME@" to data.joinToString("") { "if (data instanceof $it legacy) {\n            return legacy.getDayTime();\n        }\n        " },
            "@DATA_SETDAYTIME@" to data.joinToString("") { "if (data instanceof $it legacy) {\n            legacy.setDayTime(time);\n            return;\n        }\n        " },
            "@EFFECTS_TABLE@" to declared.joinToString("") { (id, effects) -> ",\n        java.util.Map.entry(\"$id\", \"$effects\")" },
            "@EFFECTS_CLOCKS@" to clocks.groupBy { it.effects }.entries.joinToString("") { (effects, held) ->
                "if (\"$effects\".equals(effects)) {\n            return level.dimensionType().defaultClock().flatMap(Holder::unwrapKey).map(key -> " +
                    "${held.joinToString(" || ") { "\"${it.id}\".equals(key.identifier().toString())" }}).orElse(false);\n        }\n        "
            })
    }

    private fun timelineBootstrapCall(id: String, clockVar: String, json: JsonObject): String = buildString {
        val ns = id.substringBefore(':')
        val path = id.substringAfter(':')
        append("        context.register(ResourceKey.create(Registries.TIMELINE, Identifier.fromNamespaceAndPath(\"$ns\", \"$path\")),\n")
        append("            Timeline.builder($clockVar)\n")
        (json["period_ticks"] as? JsonPrimitive)?.intOrNull?.let { append("                .setPeriodTicks($it)\n") }
        (json["time_markers"] as? JsonObject)?.forEach { (markerId, raw) ->
            val key = when (markerId) {
                "minecraft:day" -> "ClockTimeMarkers.DAY"
                "minecraft:noon" -> "ClockTimeMarkers.NOON"
                "minecraft:night" -> "ClockTimeMarkers.NIGHT"
                "minecraft:midnight" -> "ClockTimeMarkers.MIDNIGHT"
                "minecraft:wake_up_from_sleep" -> "ClockTimeMarkers.WAKE_UP_FROM_SLEEP"
                "minecraft:roll_village_siege" -> "ClockTimeMarkers.ROLL_VILLAGE_SIEGE"
                else -> error("Unsupported clock time marker: $markerId")
            }
            when (raw) {
                is JsonPrimitive -> append("                .addTimeMarker($key, ${raw.int})\n")
                is JsonObject -> append("                .addTimeMarker($key, ${raw.getValue("ticks").jsonPrimitive.int}, ${raw.getValue("show_in_commands").jsonPrimitive.boolean})\n")
                else -> error("Unsupported clock time marker value: $raw")
            }
        }
        (json["tracks"] as? JsonObject)?.forEach { (attrId, rawTrack) ->
            val trackObj = rawTrack.jsonObject
            val attrConst = "EnvironmentAttributes." + attrId.substringAfter('/').uppercase()
            val modifier = (trackObj["modifier"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val modifierExpr = when (modifier) {
                null -> null
                "or" -> "net.minecraft.world.attribute.modifier.BooleanModifier.OR"
                "and" -> "net.minecraft.world.attribute.modifier.BooleanModifier.AND"
                "maximum" -> "net.minecraft.world.attribute.modifier.FloatModifier.MAXIMUM"
                "multiply" -> when {
                    attrId == "minecraft:visual/cloud_color" -> "net.minecraft.world.attribute.modifier.ColorModifier.MULTIPLY_ARGB"
                    attrId.endsWith("_color") -> "net.minecraft.world.attribute.modifier.ColorModifier.MULTIPLY_RGB"
                    else -> "net.minecraft.world.attribute.modifier.FloatModifier.MULTIPLY"
                }
                else -> error("Unsupported timeline track modifier $modifier for $attrId")
            }
            fun javaVal(v: JsonPrimitive): String = when {
                attrId == "minecraft:gameplay/eyeblossom_open" -> if (v.boolean) "net.minecraft.util.TriState.TRUE" else "net.minecraft.util.TriState.FALSE"
                attrId == "minecraft:visual/moon_phase" -> "net.minecraft.world.level.MoonPhase.${v.content.uppercase()}"
                attrId.endsWith("_activity") -> "net.minecraft.world.entity.schedule.Activity.${v.content.substringAfter(':').uppercase()}"
                v.isString && v.content.startsWith("#") -> {
                    val hex = v.content.substring(1).uppercase()
                    if (hex.length == 6) "0xFF$hex" else "0x$hex"
                }
                !v.isString && v.booleanOrNull != null -> v.boolean.toString()
                !v.isString && attrId == "minecraft:visual/cloud_color" && v.intOrNull != null -> v.int.toString()
                else -> "${v.float}F"
            }
            val easeCall = when (val ease = trackObj["ease"]) {
                null -> ""
                is JsonPrimitive -> {
                    require(ease.content == "constant") { "Unsupported timeline ease $ease" }
                    ".setEasing(net.minecraft.util.EasingType.CONSTANT)"
                }
                is JsonObject -> {
                    val cb = ease.getValue("cubic_bezier").jsonArray
                    ".setEasing(net.minecraft.util.EasingType.cubicBezier(${cb[0].jsonPrimitive.float}F, ${cb[1].jsonPrimitive.float}F, ${cb[2].jsonPrimitive.float}F, ${cb[3].jsonPrimitive.float}F))"
                }
                else -> error("Unsupported timeline ease $ease")
            }
            val kfs = trackObj.getValue("keyframes").jsonArray.joinToString("") { kf ->
                val obj = kf.jsonObject
                ".addKeyframe(${obj.getValue("ticks").jsonPrimitive.int}, ${javaVal(obj.getValue("value").jsonPrimitive)})"
            }
            if (modifierExpr == null) append("                .addTrack($attrConst, track -> track$easeCall$kfs)\n")
            else append("                .addModifierTrack($attrConst, $modifierExpr, track -> track$easeCall$kfs)\n")
        }
        append("                .build());\n")
    }

    private fun scaled(vanilla: JsonObject, clock: String, multiplier: Int, markers: Boolean): JsonObject {
        val output = linkedMapOf<String, JsonElement>()
        output["clock"] = JsonPrimitive(clock)
        (vanilla["period_ticks"] as? JsonPrimitive)?.let { output["period_ticks"] = JsonPrimitive(it.int * multiplier) }
        if (markers) vanilla["time_markers"]?.let { output["time_markers"] = it }
        vanilla["tracks"]?.let { tracks ->
            output["tracks"] = JsonObject(tracks.jsonObject.mapValues { (_, track) ->
                JsonObject(track.jsonObject.mapValues { (name, value) ->
                    if (name != "keyframes") value else JsonArray(value.jsonArray.map { frame ->
                        JsonObject(frame.jsonObject.mapValues { (field, v) -> if (field == "ticks") JsonPrimitive(v.jsonPrimitive.int * multiplier) else v })
                    })
                })
            })
        }
        return JsonObject(output)
    }

    companion object {
        const val SECTION = "26.1.2 legacy day time clocks"
        private const val DIMENSION_TYPE = "net.minecraft.world.level.dimension.DimensionType"
        private const val CLIENT_LEVEL = "net.minecraft.client.multiplayer.ClientLevel"
        private const val SERVER_LEVEL_DATA = "net.minecraft.world.level.storage.ServerLevelData"
        private const val SLEEP_EVENT = "net.neoforged.neoforge.event.level.SleepFinishedTimeEvent"
        private val DATA_TYPES = setOf("net.minecraft.world.level.storage.LevelData", SERVER_LEVEL_DATA, "net.minecraft.world.level.storage.DerivedLevelData",
            "net.minecraft.world.level.storage.PrimaryLevelData")
        private const val EVIDENCE = "1.21.1 level data day time (LevelData#getDayTime, ServerLevelData#setDayTime) is the overworld clock or a dedicated legacy clock in 26.1.2"
        private const val EFFECTS_EVIDENCE = "1.21.1 DimensionType#effectsLocation() (DimensionType.java:41, :67) has no 26.1.2 counterpart"
        private val pretty = Json { prettyPrint = true }
        /** sha256 of the mixin targets' sources in minecraft-patched-26.1.2.126-sources.jar. */
        private val TARGET_SHA256 = mapOf(
            "net/minecraft/world/clock/ServerClockManager.java" to "fbce07096a82a64fd3bb468601c0beeccd0078a68d355c6610310272a1575b4d",
            "net/minecraft/server/MinecraftServer.java" to "6965ad31e746e1cadcf3c99d3d73e60a1fd360a3a43b7547993b5e0efee1dd5e",
            "net/minecraft/world/attribute/EnvironmentAttributeSystem.java" to "ed11deab905f472aba7b17d01c8ee4272886499cf9a3c589b26983cc6b075ee9",
            "net/minecraft/server/level/ServerLevel.java" to "96e00acaf9e3e25ec9077da433cfc9b225238cd7a6af50721ab56c6a46f49c9e",
            "net/minecraft/server/level/WorldGenRegion.java" to "5c0c2d2ca939052fb8d2ddc040f7ce3ab7a508072751b8c1f2038d4d41b5377f",
            "net/minecraft/world/entity/npc/villager/Villager.java" to "ca25ad43659e4e967e1c3b93e0afcae828f8e1f22468d0d0675793b6acd2dd0e",
            "net/minecraft/server/level/ServerPlayer.java" to "844e9db374d792e6a832204419f25c92040a32ad62aa0b979b6c5568ea605955",
            "net/minecraft/client/ClientClockManager.java" to "8f4269451c722212bdad0375601bdcb41b4540b535ed01ce058a0f03fe604cd2",
            "net/minecraft/client/multiplayer/ClientLevel.java" to "be5442cc5cd9f12a34ee4a82ac5d4521b6db9660827ddabbadde154f7cd35912",
            "net/minecraft/client/multiplayer/ClientPacketListener.java" to "eeb6e949ed4a7e39c116d779469d2414b0877d49140cc048d5f62c9dbd802008",
            "net/minecraft/client/gui/components/debug/DebugEntryLocalDifficulty.java" to "fb61e79d346927f36724a85a4c6caea721ce1280289b714c0a8291a92cb92cee")

        /** The embedded vanilla 26.1.2 timelines (data/minecraft/timeline of minecraft-patched-26.1.2.126, sha256 per entry). */
        private fun vanillaTimelines(): Map<String, JsonObject> {
            val text = requireNotNull(Neo2612LegacyClock::class.java.getResourceAsStream("/rules/neoforge1211to2612/vanilla-2612-timelines.json")) {
                "Missing vanilla-2612-timelines.json"
            }.bufferedReader().use { it.readText() }
            return Json.parseToJsonElement(text).jsonObject.getValue("timelines").jsonObject.mapValues { it.value.jsonObject.getValue("json").jsonObject }
        }
    }
}
