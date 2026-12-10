package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.types.ResolvedType
import java.nio.file.Path

/**
 * Server internals that moved between 1.21.1 and 26.1.2. Evidence: 1.21.1 `PrimaryLevelData` (`worldOptions`,
 * `worldGenOptions()`, `overworldData()` returns itself), `ServerLevel` (`getSeed()` reads the server's world
 * options, `getServer()` returns a final field, the 12-parameter constructor) and `MinecraftServer#createLevels`
 * (secondary levels receive the overworld's `RandomSequences`); 26.1.2 `MinecraftServer#getWorldGenSettings`,
 * `WorldGenSettings#options`, `MinecraftServer#getRandomSequences`, NeoForge's `LevelStem#seedOverride` (read by
 * `ServerLevel#getSeed`, its chunk cache, random state and structure check) and the 10-parameter constructor.
 *
 * 1. `WorldData#worldGenOptions()` becomes `<server>.getWorldGenSettings().options()` when the level data provably
 *    is `<server>.getWorldData()` (optionally `.overworldData()`) and `<server>` can be evaluated again (an
 *    effectively final variable, or its `ServerLevel#getServer()`).
 * 2. A temporary level that took another seed by writing `PrimaryLevelData#worldOptions` before its construction
 *    and restoring the original in `finally` gets that seed through `LevelStem#seedOverride` instead, when the
 *    written options differ from the restored original only by `withSeed`. The level reads exactly that seed;
 *    the server-wide options are no longer swapped for the duration (the restore shows no lasting effect was meant).
 * 3. `new ServerLevel(...)` drops the removed `ChunkProgressListener` argument when it is `new C()` of a project
 *    class with no state whose methods are all empty and that is used nowhere else (C stops implementing the
 *    removed interface), and keeps its removed `RandomSequences` argument through 4.
 * 4. Level-held random sequences. A 1.21.1 `ServerLevel` (:297-299) owned fresh sequences for `null`, created or loaded
 *    in its own data storage and seeded with the world seed in effect during construction (:275), or shared another
 *    level's (`level.getRandomSequences()`; vanilla levels all shared the overworld's, seeded with the world seed); it
 *    read them in `ServerLevel#getRandomSequence(s)`, `LootContext.Builder#create` and `/random`. 26.1.2 reads one
 *    server-wide `RandomSequences` there (MinecraftServer:342, :1813-1818), seeded per call with the world seed, or with
 *    `ServerLevel#getSeed` (a NeoForge seed override first) for `/random reset`. A project that builds levels keeps the
 *    1.21.1 semantics through a generated holder and generated mixins (user decision: generated mixins are approved
 *    where no API gives the exact effect): each construction runs as `construct(() -> new ServerLevel(..., own(last)))`
 *    or `share(last, source)` with its other arguments in their 1.21.1 order, the ServerLevel mixin registers the level
 *    where 1.21.1 assigned its sequences, project calls read the holder, and the loot and `/random` mixins read a
 *    registered level's sequences and seed. An owning level without its 26.1.2 `data/minecraft/random_sequences.dat` reads
 *    its 1.21.1 `data/random_sequences.dat` as SavedDataStorage reads a file, which DimensionStorageFileFix moves only for
 *    the world's own data folder; the 1.21.1 file stays in place. A project that builds no level reads the server's sequences. A 1.21.1
 *    `RandomSequences` call or construction that relied on its removed stored world seed fails closed.
 */
internal class Neo2612ServerInternals(private val units: List<CompilationUnit>, private val project: Path,
    private val mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()) {
    private val worldData = setOf("net.minecraft.world.level.storage.WorldData", "net.minecraft.world.level.storage.PrimaryLevelData")
    private val serverLevel = "net.minecraft.server.level.ServerLevel"
    private val listener = "net.minecraft.server.level.progress.ChunkProgressListener"
    /** A progress listener argument proven to have no observable effect on the level it was given to. */
    private sealed interface Inert
    /** `new C()` of a stateless project class with only empty methods, used nowhere else; C stops implementing the interface. */
    private data class InertClass(val declaration: ClassOrInterfaceDeclaration) : Inert
    /** A private static final field holding a stateless anonymous listener with only empty methods, read only here; the field goes. */
    private data class InertField(val field: FieldDeclaration) : Inert
    /** Vanilla `LoggerChunkProgressListener.create*(...)` built inline: only `ChunkMap` reaches it, through `onStatusChange`,
     *  which logs only after `updateSpawnPos` (never called on this instance) and otherwise counts into an unread field. */
    private object InertLogger : Inert
    private var listeners: Map<ObjectCreationExpr, Result<Inert>>? = null
    private val logger = "net.minecraft.server.level.progress.LoggerChunkProgressListener"

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val inert = listeners ?: units.flatMap { serverLevels(it, types) }
            .associateWith { runCatching { inertListener(it.getArgument(6), types) } }.also { listeners = it }
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "worldGenOptions" || call.arguments.isNotEmpty() || !call.scope.isPresent) continue
            if (Neo2612Resolution.method(call, types).declaringType().qualifiedName !in worldData) continue
            val server = requireNotNull(serverOf(call.scope.get(), types)) {
                "World generation options moved to the server's WorldGenSettings; cannot prove the server of $call"
            }
            actions += { call.replace(MethodCallExpr(MethodCallExpr(server.clone(), "getWorldGenSettings"), "options")) }
        }
        val writes = worldOptionsWrites(unit)
        val claimed = mutableSetOf<AssignExpr>()
        val overridden = mutableListOf<ObjectCreationExpr>()
        for (write in writes) {
            if (write in claimed || write.findAncestor(TryStmt::class.java).map { it.finallyBlock.map { block -> write.isDescendantOf(block) }.orElse(false) }.orElse(false)) continue
            val swap = seedSwap(write, types)
            actions += swap.action
            claimed += write
            claimed += swap.restore
            overridden += swap.level
        }
        require(writes.all { it in claimed }) { "World options written outside a provable temporary-level seed swap: ${writes.first { it !in claimed }}" }
        val created = serverLevels(unit, types)
        for (creation in created) {
            inert.getValue(creation).getOrThrow()
            val sequences = creation.getArgument(11)
            val owned = unwrap(sequences) is NullLiteralExpr
            val shared = (sequences as? MethodCallExpr)?.takeIf {
                it.nameAsString == "getRandomSequences" && it.arguments.isEmpty() && it.scope.isPresent &&
                    Neo2612Resolution.method(it, types).declaringType().qualifiedName == serverLevel
            }
            require(owned || shared != null) { "ServerLevel random sequences other than its own (null) or a level's shared sequences have no 26.1.2 counterpart: $sequences" }
            val source = shared?.scope?.get()
            // 1.21.1 seeded owned sequences with the world seed in effect during construction: the swapped seed, which the
            // level now reads as its seed override, or else the world seed (a seed override from a 26.1.2 dimension is not it).
            val own = if (overridden.any { it === creation }) "ownWithSeedOverride" else "own"
            movableIntoSupplier(creation, creation.arguments.filterIndexed { index, _ -> index != 6 && index != 11 } + listOfNotNull(source), types)
            creation.anonymousClassBody.orElse(null)?.forEach { member ->
                require(member.findAll(MethodCallExpr::class.java).none { it.nameAsString in sequenceAccessors }) {
                    "An anonymous ServerLevel reads its random sequences, whose 1.21.1 construction-time state has no exact 26.1.2 counterpart: $creation"
                }
            }
            actions += {
                creation.arguments.removeAt(11)
                creation.arguments.removeAt(6)
                // The last remaining argument (tickTime) records the 1.21.1 choice; it was the last but one argument before.
                // It is replaced in place: removing and re-adding it would drop a comment trailing the argument before it.
                val last = creation.arguments[9]
                val slot = NullLiteralExpr()
                last.replace(slot)
                val choice = if (source == null) MethodCallExpr(holderExpression(), own, NodeList<Expression>(last))
                else {
                    // The source level is evaluated last, where 1.21.1 evaluated `source.getRandomSequences()`.
                    shared!!.removeScope()
                    MethodCallExpr(holderExpression(), "share", NodeList<Expression>(last, source))
                }
                slot.replace(choice)
                val placeholder = NullLiteralExpr()
                creation.replace(placeholder)
                placeholder.replace(MethodCallExpr(holderExpression(), "construct",
                    NodeList<Expression>(LambdaExpr(NodeList(), creation).setEnclosingParameters(true))))
            }
        }
        actions += sequenceCalls(unit, created, types)
        val successes = inert.values.mapNotNull { it.getOrNull() }
        val classes = successes.filterIsInstance<InertClass>().map { it.declaration }
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { candidate -> classes.any { it === candidate } }) {
            actions += {
                declaration.implementedTypes.clear()
                declaration.methods.forEach { method -> method.annotations.removeIf { it.nameAsString == "Override" } }
            }
        }
        val fields = successes.filterIsInstance<InertField>().map { it.field }
        for (field in unit.findAll(FieldDeclaration::class.java).filter { candidate -> fields.any { it === candidate } }) actions += { field.remove() }
        if (created.isNotEmpty() || unit.findAll(ClassOrInterfaceDeclaration::class.java).any { candidate -> classes.any { it === candidate } }) {
            // The removed listener types are no longer named by what remains of this unit.
            actions += { unit.imports.removeIf { it.nameAsString == listener || it.nameAsString == logger } }
        }
        return actions
    }

    /** The 1.21.1 12-parameter `ServerLevel` constructions of [unit], including anonymous subclasses. */
    private fun serverLevels(unit: CompilationUnit, types: TypeSolver): List<ObjectCreationExpr> =
        unit.findAll(ObjectCreationExpr::class.java).filter { creation ->
            if (creation.arguments.size != 12 || creation.type.nameAsString != "ServerLevel") return@filter false
            val constructor = creation.resolve()
            constructor.declaringType().qualifiedName == serverLevel &&
                (0 until constructor.numberOfParams).map { constructor.getParam(it).type.describe() }.let { it[6] == listener && it[11] == SEQUENCES }
        }

    private fun worldOptionsWrites(unit: CompilationUnit) = unit.findAll(AssignExpr::class.java).filter { assign ->
        (assign.target as? FieldAccessExpr)?.takeIf { it.nameAsString == "worldOptions" }?.resolve()
            ?.let { it.isField && it.asField().declaringType().qualifiedName == "net.minecraft.world.level.storage.PrimaryLevelData" } == true
    }

    private val holder by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.level.LegacyLevelRandomSequences" }
    private val sequenceAccessors = setOf("getRandomSequence", "getRandomSequences")
    private var legacy: Result<Boolean>? = null

    private fun holderExpression(): Expression = StaticJavaParser.parseExpression(holder)

    /**
     * Whether the project builds levels, whose 1.21.1 level-held random sequences (4.) it keeps through the generated
     * holder; the generated mixins are registered when it does.
     */
    private fun legacySequences(types: TypeSolver): Boolean = (legacy ?: runCatching {
        units.any { serverLevels(it, types).isNotEmpty() }.also { if (it) registerMixins() }
    }.also { legacy = it }).getOrThrow()

    private fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
        "Missing generated source template $name"
    }.bufferedReader().use { it.readText() }

    private fun registerMixins() {
        fun mixin(name: String, target: String, source: String, sha256: String) = mixins.register(project,
            Neo2612GeneratedMixins.Mixin(name, template(name).replace("@HOLDER@", holder), target, source, sha256, family = "level random sequences"))
        mixin("LegacyLevelRandomSequencesMixin", serverLevel, "net/minecraft/server/level/ServerLevel.java", SERVER_LEVEL_SHA256)
        mixin("LegacyLootRandomSequenceMixin", "net.minecraft.world.level.storage.loot.LootContext\$Builder",
            "net/minecraft/world/level/storage/loot/LootContext.java", LOOT_CONTEXT_SHA256)
        mixin("LegacyRandomCommandMixin", "net.minecraft.server.commands.RandomCommand", "net/minecraft/server/commands/RandomCommand.java", RANDOM_COMMAND_SHA256)
        // An owning level's 1.21.1 random_sequences.dat sits in its SavedDataStorage folder (private field).
        mixin("LegacySavedDataStorageAccessor", "net.minecraft.world.level.storage.SavedDataStorage",
            "net/minecraft/world/level/storage/SavedDataStorage.java", SAVED_DATA_STORAGE_SHA256)
    }

    /** The generated level random sequence holder, when the project keeps 1.21.1 level-held sequences. */
    fun generated(): Map<Path, String> {
        if (legacy?.getOrNull() != true) return emptyMap()
        val source = template("LegacyLevelRandomSequences").replace("@PACKAGE@", holder.substringBeforeLast('.'))
            .replace("@ACCESSOR@", "${mixins.packageName(project)}.LegacySavedDataStorageAccessor")
        return mapOf(project.resolve("src/main/java/${holder.replace('.', '/')}.java") to source)
    }

    /**
     * The arguments [expressions] of [creation] can be evaluated inside a `Supplier` lambda unchanged, in the same order:
     * every local or parameter they read is never assigned (effectively final), and no constructor or method they call,
     * nor the construction itself, declares a checked exception. Nested lambdas and anonymous classes already capture only
     * effectively final locals and handle their own exceptions.
     */
    private fun movableIntoSupplier(creation: ObjectCreationExpr, expressions: List<Expression>, types: TypeSolver) {
        fun fail(reason: String): Nothing = throw IllegalArgumentException("Cannot keep the 1.21.1 random sequences of $creation: $reason")
        val member = creation.findAncestor(BodyDeclaration::class.java).orElse(null) ?: fail("it has no enclosing declaration")
        fun nested(node: Node) = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .takeWhile { it !== creation }.any { it is LambdaExpr || (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) }
        val locals = member.findAll(VariableDeclarator::class.java).map { it.nameAsString } + member.findAll(Parameter::class.java).map { it.nameAsString }
        for (expression in expressions) {
            for (name in expression.findAll(NameExpr::class.java)) {
                if (nested(name) || name.nameAsString !in locals) continue
                if (assignments(name.nameAsString, member) != 0) fail("`$name` is assigned, so a lambda cannot read it")
            }
            for (call in expression.findAll(Expression::class.java)) {
                if (call !is MethodCallExpr && call !is ObjectCreationExpr || nested(call)) continue
                val thrown = runCatching {
                    if (call is MethodCallExpr) Neo2612Resolution.method(call, types).specifiedExceptions
                    else (call as ObjectCreationExpr).resolve().specifiedExceptions
                }.getOrElse { fail("cannot resolve `$call` to prove that it declares no checked exception") }
                if (thrown.any(::checked)) fail("`$call` declares a checked exception")
            }
        }
        val constructed = runCatching { creation.resolve().specifiedExceptions }.getOrElse { fail("cannot resolve its constructor") }
        if (constructed.any(::checked)) fail("its constructor declares a checked exception")
    }

    private fun checked(type: ResolvedType): Boolean {
        if (!type.isReferenceType) return true
        val reference = type.asReferenceType()
        val names = listOf(reference.qualifiedName) + reference.allAncestors.map { it.qualifiedName }
        return "java.lang.RuntimeException" !in names && "java.lang.Error" !in names
    }

    /**
     * Project reads of 1.21.1 level-held random sequences outside the constructions [created] rewrites: through the
     * holder when the project builds levels, else the server's (every level it can reach shared the overworld's 1.21.1
     * sequences, seeded with the world seed, which 26.1.2 keeps on the server).
     * `RandomSequences` calls and constructions that used its removed stored world seed, method references to the
     * accessors and ServerLevel subclass constructors passing the removed arguments fail closed.
     */
    private fun sequenceCalls(unit: CompilationUnit, created: List<ObjectCreationExpr>, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val legacy = legacySequences(types)
        val arguments = created.map { it.getArgument(11) }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val accessor = call.nameAsString
            if (accessor in sequenceAccessors) {
                if (arguments.any { it === call } || !call.scope.isPresent || call.arguments.size != (if (accessor == "getRandomSequence") 1 else 0)) continue
                if (Neo2612Resolution.method(call, types).declaringType().qualifiedName != serverLevel) continue
                actions += {
                    val scope = call.scope.get()
                    val replacement = if (legacy) MethodCallExpr(holderExpression(), if (accessor == "getRandomSequence") "random" else "sequences",
                        NodeList<Expression>(listOf(scope) + call.arguments.toList()))
                    else MethodCallExpr(MethodCallExpr(scope, "getServer"), accessor, NodeList(call.arguments.toList()))
                    call.replace(replacement)
                }
            } else if (accessor in setOf("get", "reset", "factory", "load")) {
                val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                require(method.declaringType().qualifiedName != SEQUENCES) {
                    "RandomSequences#$accessor read the sequences' stored world seed, which 26.1.2 removed (the seed is passed per call); cannot prove the seed of $call"
                }
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "RandomSequences") continue
            require(runCatching { creation.resolve().declaringType().qualifiedName }.getOrNull() != SEQUENCES) {
                "RandomSequences no longer stores a world seed in 26.1.2; cannot prove the seed of $creation"
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier !in sequenceAccessors) continue
            val scope = runCatching { Neo2612Resolution.referenceScope(reference.scope, types) }.getOrNull()
            val levelScope = scope == null || scope.isReferenceType &&
                (listOf(scope.asReferenceType().qualifiedName) + scope.asReferenceType().allAncestors.map { it.qualifiedName }).contains(serverLevel)
            require(!levelScope) { "A method reference to the removed level random sequence accessor has no exact 26.1.2 rewrite: $reference" }
        }
        for (call in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) {
            if (call.isThis || call.arguments.size != 12) continue
            require(runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != serverLevel) {
                "A ServerLevel subclass passes the removed progress listener and random sequences to its 1.21.1 super constructor: $call"
            }
        }
        return actions
    }

    private class Swap(val action: () -> Unit, val restore: AssignExpr, val level: ObjectCreationExpr)

    /** `X.worldOptions = NEW` ... `try (...) { new ServerLevel(..., new LevelStem(a, b), ...) } finally { X.worldOptions = ORIG; }` */
    private fun seedSwap(write: AssignExpr, types: TypeSolver): Swap {
        fun fail(): Nothing = throw IllegalArgumentException("World options written outside a provable temporary-level seed swap: $write")
        val statement = write.parentNode.orElse(null) as? ExpressionStmt ?: fail()
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: fail()
        val receiver = (write.target as FieldAccessExpr).scope.toString()
        val written = write.value as? NameExpr ?: fail()
        val trial = block.statements.drop(block.statements.indexOf(statement) + 1).filterIsInstance<TryStmt>().firstOrNull() ?: fail()
        val restore = trial.finallyBlock.orElse(null)?.statements?.mapNotNull { (it as? ExpressionStmt)?.expression as? AssignExpr }
            ?.singleOrNull { (it.target as? FieldAccessExpr)?.let { field -> field.nameAsString == "worldOptions" && field.scope.toString() == receiver } == true } ?: fail()
        val original = restore.value as? NameExpr ?: fail()
        val callable = write.findAncestor(CallableDeclaration::class.java).orElse(null) ?: fail()
        val originalInit = effectivelyFinalInitializer(original, callable) as? MethodCallExpr ?: fail()
        if (originalInit.nameAsString != "worldGenOptions" || originalInit.scope.map { it.toString() }.orElse(null) != receiver) fail()
        if (!differsOnlyBySeed(effectivelyFinalInitializer(written, callable) ?: fail(), original.nameAsString)) fail()
        val level = trial.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "ServerLevel" }.singleOrNull() ?: fail()
        if (level.resolve().declaringType().qualifiedName != serverLevel) fail()
        val stem = level.arguments.filterIsInstance<ObjectCreationExpr>().singleOrNull { it.type.nameAsString == "LevelStem" } ?: fail()
        if (stem.arguments.size != 2 || stem.resolve().declaringType().qualifiedName != "net.minecraft.world.level.dimension.LevelStem") fail()
        return Swap({
            stem.addArgument(MethodCallExpr(StaticJavaParser.parseExpression("java.util.OptionalLong"), "of",
                NodeList<Expression>(MethodCallExpr(written.clone(), "seed"))))
            statement.remove()
            (restore.parentNode.get() as Statement).remove()
        }, restore, level)
    }

    private fun differsOnlyBySeed(value: Expression, original: String): Boolean = when (val inner = if (value is EnclosedExpr) value.inner else value) {
        is NameExpr -> inner.nameAsString == original
        is MethodCallExpr -> inner.nameAsString == "withSeed" && inner.arguments.size == 1 && inner.scope.map { it.toString() == original }.orElse(false)
        is ConditionalExpr -> differsOnlyBySeed(inner.thenExpr, original) && differsOnlyBySeed(inner.elseExpr, original)
        else -> false
    }

    /** The server whose `getWorldData()` [expression] is, as an expression that can be evaluated again. */
    private fun serverOf(expression: Expression, types: TypeSolver): Expression? = when (val inner = unwrap(expression)) {
        is NameExpr -> inner.findAncestor(CallableDeclaration::class.java).orElse(null)
            ?.let { effectivelyFinalInitializer(inner, it) }?.let { serverOf(it, types) }
        is MethodCallExpr -> when {
            inner.arguments.isNotEmpty() || !inner.scope.isPresent -> null
            inner.nameAsString == "overworldData" && Neo2612Resolution.method(inner, types).declaringType().qualifiedName in worldData -> serverOf(inner.scope.get(), types)
            inner.nameAsString == "getWorldData" && Neo2612Resolution.method(inner, types).declaringType().qualifiedName == "net.minecraft.server.MinecraftServer" ->
                inner.scope.get().takeIf { reevaluable(it, types) }
            else -> null
        }
        else -> null
    }

    private fun unwrap(expression: Expression): Expression = when (expression) {
        is EnclosedExpr -> unwrap(expression.inner)
        is CastExpr -> unwrap(expression.expression)
        else -> expression
    }

    /** An effectively final local or parameter, or `ServerLevel#getServer()` (a final field) of one. */
    private fun reevaluable(expression: Expression, types: TypeSolver): Boolean = when (expression) {
        is NameExpr -> expression.findAncestor(CallableDeclaration::class.java).orElse(null)?.let { callable ->
            declared(expression.nameAsString, callable) && assignments(expression.nameAsString, callable) == 0
        } == true
        is MethodCallExpr -> expression.nameAsString == "getServer" && expression.arguments.isEmpty() && expression.scope.isPresent &&
            Neo2612Resolution.method(expression, types).declaringType().qualifiedName == serverLevel && reevaluable(expression.scope.get(), types)
        else -> false
    }

    private fun declared(name: String, callable: CallableDeclaration<*>) =
        callable.parameters.any { it.nameAsString == name } || callable.findAll(VariableDeclarator::class.java).count { it.nameAsString == name } == 1

    private val increments = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
        UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)

    private fun assignments(name: String, callable: Node) =
        callable.findAll(AssignExpr::class.java).count { (it.target as? NameExpr)?.nameAsString == name } +
            callable.findAll(UnaryExpr::class.java).count { (it.expression as? NameExpr)?.nameAsString == name && it.operator in increments }

    private fun effectivelyFinalInitializer(name: NameExpr, callable: CallableDeclaration<*>): Expression? {
        val variable = callable.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == name.nameAsString } ?: return null
        if (callable.parameters.any { it.nameAsString == name.nameAsString } || assignments(name.nameAsString, callable) != 0) return null
        return variable.initializer.orElse(null)
    }

    private fun emptyMethodsOnly(members: List<BodyDeclaration<*>>) =
        members.all { member -> member is MethodDeclaration && member.body.map { it.statements.isEmpty() }.orElse(false) }

    /** The progress listener [argument] of a `ServerLevel` construction, proven to have no observable effect there. */
    private fun inertListener(argument: Expression, types: TypeSolver): Inert {
        fun fail(): Nothing = throw IllegalArgumentException("ServerLevel progress listener has behavior that 26.1.2 cannot receive: $argument")
        when (argument) {
            is MethodCallExpr -> {
                // Built inline, so no other code holds it to call updateSpawnPos/start/stop.
                if (argument.nameAsString !in setOf("create", "createCompleted", "createFromGameruleRadius")) fail()
                if (!argument.arguments.all { it.isLiteralExpr || it is NameExpr }) fail()
                if (Neo2612Resolution.method(argument, types).declaringType().qualifiedName != logger) fail()
                return InertLogger
            }
            is NameExpr -> {
                val owner = argument.findCompilationUnit().orElse(null) ?: fail()
                val field = owner.findAll(FieldDeclaration::class.java).singleOrNull { candidate ->
                    candidate.variables.any { it.nameAsString == argument.nameAsString }
                } ?: fail()
                val variable = field.variables.singleOrNull() ?: fail()
                val value = variable.initializer.orElse(null) as? ObjectCreationExpr ?: fail()
                val body = value.anonymousClassBody.orElse(null) ?: fail()
                if (!field.isPrivate || !field.isStatic || !field.isFinal || value.arguments.isNotEmpty() ||
                    value.type.nameAsString != listener.substringAfterLast('.') || !emptyMethodsOnly(body)) fail()
                val reads = owner.findAll(NameExpr::class.java).count { it.nameAsString == variable.nameAsString } +
                    owner.findAll(FieldAccessExpr::class.java).count { it.nameAsString == variable.nameAsString }
                if (reads != 1) fail()
                return InertField(field)
            }
            is ObjectCreationExpr -> {
                if (argument.arguments.isNotEmpty() || argument.anonymousClassBody.isPresent) fail()
                val qualified = runCatching { argument.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: fail()
                val declaration = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
                    .singleOrNull { it.fullyQualifiedName.orElse(null) == qualified } ?: fail()
                val inert = !declaration.isInterface && declaration.extendedTypes.isEmpty() &&
                    declaration.implementedTypes.size == 1 && declaration.implementedTypes[0].nameAsString == listener.substringAfterLast('.') &&
                    emptyMethodsOnly(declaration.members)
                val uses = units.sumOf { owner -> owner.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == declaration.nameAsString } }
                if (!inert || uses != 1) fail()
                return InertClass(declaration)
            }
            else -> fail()
        }
    }

    private companion object {
        const val SEQUENCES = "net.minecraft.world.RandomSequences"
        /** sha256 of the generated mixins' targets in minecraft-patched-26.1.2.126-sources.jar. */
        const val SERVER_LEVEL_SHA256 = "96e00acaf9e3e25ec9077da433cfc9b225238cd7a6af50721ab56c6a46f49c9e"
        const val LOOT_CONTEXT_SHA256 = "f03371fb10a01538b543f7776221a249b0e1e6e38d7e6e4e65a6dd98e0e14ab4"
        const val RANDOM_COMMAND_SHA256 = "2c6011999236254be7881a7aea615389ba5b8f6a5f43039a5a6f254e38877c51"
        const val SAVED_DATA_STORAGE_SHA256 = "9c954a5ba6f4cfa06ced123f96b77e8d91cecd223139001479c30165714c6de1"
    }
}
