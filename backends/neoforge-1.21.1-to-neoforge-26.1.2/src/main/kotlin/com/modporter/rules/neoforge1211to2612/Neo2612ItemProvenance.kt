package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Provenance of the item stack compounds a 1.21.1 read site parses (lead decision round 3: "unmarked = 1.21.1" needs a proof
 * per read site).
 *
 * The port marks every item stack compound it writes through the generated NBT helpers (`modporter:data_version`), and a read
 * through `LegacyNbt`/`LegacyEntityNbt` runs the vanilla ITEM_STACK fixer from 1.21.1 (3955) on an unmarked compound. That is
 * exact only for compounds the project's own 1.21.1 write path wrote: in a 1.21.1 save (vanilla's chunk, entity, player and
 * item fixers never walk mod data: unknown block entity and entity ids, NeoForge persistent data, custom data and
 * attachments stay as 1.21.1 wrote them) or, marked, by the port. A compound vanilla 26.1.2 wrote is unmarked and already in
 * the 26.1.2 format, so the fixer must not run on it. Each read site is proven one of:
 *
 * - LEGACY (the fixer for unmarked compounds): the compound comes, along a chain of constant-key reads, from a holder only
 *   mod code writes item data into (the compound of a project block entity, entity, saved data, INBTSerializable or data
 *   attachment reader; NeoForge persistent data; item custom data; or data the project writes in this process), every
 *   project write of the read's last constant key stores the same shape through a marking writer (ItemStack#save /
 *   #saveOptional, ContainerHelper#saveAllItems, Inventory#save, PlayerEnderChestContainer#createTag, ItemStackHandler#serializeNBT
 *   in its 1.21.1 form), and no 26.1.2
 *   superclass writer of a block entity or entity holder leaves its own item data under that key (the evidenced
 *   [VANILLA_ITEM_KEYS] table; a key vanilla writes must be rewritten by the project writer after its super call).
 *   Parameters of project methods are proven through every project caller.
 * - CURRENT (no fixer): the compound was just saved by 26.1.2 vanilla code (a platform save of a platform-typed object with
 *   no project subclass).
 *
 * Any other origin, a mix of both, or a key some project writer stores another way fails closed.
 */
internal class Neo2612ItemProvenance(private val units: List<CompilationUnit>,
                                     /** Package prefixes and 26.1.2 jars of the linked ported libraries. */
                                     private val libraries: List<Pair<List<String>, Path>> = emptyList()) {
    /** LEGACY: unmarked = 1.21.1; CURRENT: unmarked = 26.1.2; RUNTIME: by the block entity type of [Read.stack]'s block entity data. */
    enum class Mode { LEGACY, CURRENT, RUNTIME }
    data class Read(val mode: Mode, val stack: Expression? = null)
    /**
     * What the read consumes at the end of its path: one item compound, a list of (slot) item compounds, or the compound of
     * a 1.21.1 ItemStackHandler (its "Items" list, ItemStackHandler.java:139-151), or one fluid stack compound (FLUID: the
     * 26.1.2 FluidStack codec reads it as 1.21.1 did only where every 1.21.1 writer of it writes no data components).
     */
    enum class Shape { ITEM, ITEM_LIST, HANDLER, FLUID }
    /**
     * A [neutral] proof holds for every mode: its compound reads the same whatever an unmarked compound is taken for. A
     * [hypothesis] is the induction hypothesis of a parameter cycle's back edge (it adds nothing to a merge), and a [cyclic]
     * proof depends on a cycle whose head is still being proven (see [param]).
     */
    data class Proof(val mode: Mode, val evidence: String, val stack: Expression? = null, val neutral: Boolean = false,
                     val hypothesis: Boolean = false, val cyclic: Boolean = false)

    private sealed interface Step {
        data class Key(val name: String, val compoundOnly: Boolean = false) : Step { override fun toString() = "\"$name\"" }
        object AnyKey : Step { override fun toString() = "<key>" }
        object Index : Step { override fun toString() = "[i]" }
        object AttachedItem : Step { override fun toString() = ".IntAttached.Item" }
    }

    private sealed interface Root {
        /** A parameter of a project method: proven as a persistence reader or through every caller. */
        data class Param(val method: com.github.javaparser.ast.body.CallableDeclaration<*>, val index: Int,
                         val receiver: String? = null) : Root
        /** A compound only mod code writes item data into (NeoForge persistent data, item custom data, project data in this process). */
        data class Owned(val text: String) : Root
        /** First parameter of a bound SavedData.Factory deserializer consumed by vanilla storage. */
        data class SavedInput(val holder: ClassOrInterfaceDeclaration) : Root
        /** A compound 26.1.2 vanilla code just wrote. */
        data class Vanilla(val text: String) : Root
        /** Packet or contraption capture transports the tag of the same project-owned holder. */
        data class LegacyBlockData(val holder: ClassOrInterfaceDeclaration, val text: String, val callback: MethodDeclaration? = null) : Root
        object LegacyActorData : Root
        /** A stack's BLOCK_ENTITY_DATA: written by its block entity type's own writer (the port's for project types). */
        data class BlockEntityData(val stack: NameExpr) : Root
        /** A fluid compound the port's LegacyFluidNbt saved in this process: marked with its data version, or empty. */
        data class Marked(val text: String) : Root
        /** A fresh compound no project code can change: empty at every path. */
        data class Empty(val text: String) : Root
    }

    private data class Trace(val root: Root, val path: List<Step>) {
        operator fun plus(step: Step) = Trace(root, path + step)
    }

    /** Cache identities distinguish a typed compound read from an unfiltered read of the same key. */
    private fun pathIdentity(path: List<Step>): String = path.joinToString("") { step ->
        if (step is Step.Key) "K${step.name.length}:${step.name}:${step.compoundOnly};" else step.toString()
    }

    private class Unproven(message: String) : IllegalArgumentException(message)

    private val notes = mutableMapOf<Path, MutableSet<ReportNote>>()
    private val legacyWire = Neo2612LegacyBlockEntityWire()
    /** Evidence of the transports (network round trips, synched entity data) the current proof traced through. */
    private val transports = linkedSetOf<String>()
    /**
     * Proofs of project method parameters through their callers within the current read's proof (lead decision, data round 6):
     * each is proven once. A proof that returns to itself through its callers is a cycle, proven by induction (round 6c, see
     * [param]).
     */
    private val proofs = mutableMapOf<String, Proof>()

    /** A parameter proof in progress: [low] is the lowest [stack] index a cycle through it returns to. */
    private class Frame(val key: String, val label: String, val parameter: String, val path: List<Step>) {
        var low = Int.MAX_VALUE
        var closes = false
        val members = linkedSetOf<String>()
        val memberKeys = linkedSetOf<String>()
        val entries = linkedSetOf<String>()
    }

    /** The parameter proofs in progress, outermost first; null marks a writer check's nested proof, which no cycle may cross. */
    private val stack = mutableListOf<Frame?>()
    /** Fluid keys whose writers are being checked (see [writers]). */
    private val writing = mutableSetOf<String>()
    private val delegatingHandlers = mutableMapOf<String, Boolean>()
    private val runtimeSubclasses = mutableMapOf<String, List<ClassOrInterfaceDeclaration>>()
    private val hasProjectUpdateTag = mutableMapOf<String, Boolean>()

    fun notes(project: Path): List<ReportNote> = notes[project.toAbsolutePath().normalize()].orEmpty().toList()

    private val declared: Set<String> by lazy {
        units.flatMap { unit -> unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).mapNotNull { it.fullyQualifiedName.orElse(null) } }.toSet()
    }
    private val projectClasses by lazy { units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) } }
    private val classesByName by lazy {
        buildMap {
            for (declaration in projectClasses) {
                declaration.fullyQualifiedName.ifPresent { putIfAbsent(it, declaration) }
            }
        }
    }
    private val classAncestors = mutableMapOf<String, Result<Set<String>>>()
    // Provenance runs while the project source ASTs are still unchanged.
    private val sourceCalls = java.util.IdentityHashMap<TypeSolver,
        java.util.IdentityHashMap<MethodCallExpr, Result<ResolvedMethodDeclaration>>>()

    private fun sourceCall(call: MethodCallExpr, types: TypeSolver): ResolvedMethodDeclaration? =
        sourceCalls.getOrPut(types) { java.util.IdentityHashMap() }
            .getOrPut(call) { runCatching { Neo2612Resolution.method(call, types) } }.getOrNull()
    private val provenBlockWriters = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodDeclaration, Boolean>())
    private val calls: Map<String, List<MethodCallExpr>> by lazy {
        units.flatMap { it.findAll(MethodCallExpr::class.java) }.groupBy { it.nameAsString }
    }
    private val references: Map<String, List<MethodReferenceExpr>> by lazy {
        units.flatMap { it.findAll(MethodReferenceExpr::class.java) }.groupBy { it.identifier }
    }
    private val methodsByName by lazy { units.flatMap { it.findAll(MethodDeclaration::class.java) }.groupBy { it.nameAsString } }

    /**
     * The mode of the read [read] of the item data in [compound] ([implied]: the key the read itself names inside it, "Items"
     * for ContainerHelper#loadAllItems). Throws when no exact provenance is proven.
     */
    fun prove(project: Path, unit: CompilationUnit, read: Node, compound: Expression, implied: String?, shape: Shape, types: TypeSolver): Read {
        transports.clear()
        proofs.clear()
        stack.clear()
        writing.clear()
        val proof = try {
            if (shape == Shape.HANDLER && implied == null && (read as? MethodCallExpr)?.let {
                    readsRecipesSection(it, compound) || Neo2612LegacyBlueprintStorage.readsSection(it, compound)
                } == true) {
                Proof(Mode.LEGACY, "Section reads the same Recipes entry that its paired writer saves by section index")
            } else {
                val direct = if (shape == Shape.ITEM && implied == null) {
                    freshItemCompound(compound, read, types) ?: pairedItemKey(compound, read, types)
                } else null
                direct ?: run {
                    val paths = trace(compound, types, emptySet())
                    val fallback = if (shape == Shape.HANDLER && implied == null) rootHandlerFallback(paths, types) else null
                    merge(paths.map { if (fallback != null && it.path.isEmpty()) fallback else root(it, implied, shape, types, 0) }, read)
                }
            }
        } catch (failure: Unproven) {
            if (shape == Shape.FLUID) throw IllegalArgumentException("$FLUID_CHANGED: ${site(project, unit, read)} has no proven fluid data provenance: ${failure.message}")
            throw IllegalArgumentException("$CHANGED: ${site(project, unit, read)} has no proven item data provenance: ${failure.message}")
        }
        val transported = if (transports.isEmpty()) "" else "; " + transports.joinToString("; ")
        if (shape == Shape.FLUID) {
            notes.getOrPut(project.toAbsolutePath().normalize()) { linkedSetOf() } += ReportNote(FLUID_SECTION, "${site(project, unit, read)}: " +
                "the 26.1.2 FluidStack codec reads \"id\" (a fluid other than minecraft:empty), a positive \"amount\" and an optional \"components\" " +
                "patch as 1.21.1 FluidStack#parse did (FluidStack.java 1.21.1:53-68, 26.1.2 :53-65, FluidInstance.java:27-36; an empty compound is " +
                "the empty stack and an invalid one logs \"Tried to load invalid fluid\": 1.21.1 :188-198); " + when {
                    proof.neutral -> "the compound is the port's marked save or empty, so it reads the same as any version; "
                    proof.mode == Mode.LEGACY -> "unmarked fluid compounds are 1.21.1 data and their \"components\" run through the vanilla DATA_COMPONENTS fixer from 3955 " +
                        "(lead decision, data round 6: the fixes after 3955 that change a component map are on DATA_COMPONENTS, so this equals what vanilla does " +
                        "to the same map on a stored item stack); "
                    proof.mode == Mode.CURRENT -> "the compound was written by 26.1.2 vanilla code and is read without the fixer; "
                    else -> "unmarked fluid compounds follow the block entity type of `${proof.stack}`'s block entity data at run time (this mod's types: " +
                        "1.21.1 data through the DATA_COMPONENTS fixer from 3955; any other type: current); "
                } + proof.evidence + transported)
        } else notes.getOrPut(project.toAbsolutePath().normalize()) { linkedSetOf() } += ReportNote(SECTION, "${site(project, unit, read)}: " +
            when (proof.mode) {
                Mode.LEGACY -> "unmarked item compounds are 1.21.1 data and run through the vanilla ITEM_STACK fixer from 3955; "
                Mode.CURRENT -> "the compound was written by 26.1.2 vanilla code and is read without the 1.21.1 fixer; "
                Mode.RUNTIME -> "unmarked item compounds follow the block entity type of `${proof.stack}`'s block entity data at run time " +
                    "(this mod's types: 1.21.1 data through the ITEM_STACK fixer from 3955; vanilla types: current; another mod's types: " +
                    "read in the 26.1.2 format, as a native 26.1.2 reader of that data does, since the format of a third-party block " +
                    "entity's data is that mod's concern and its 26.1.2 writer writes the current format); "
            } + proof.evidence + transported)
        if (proof.mode == Mode.RUNTIME) {
            val stack = proof.stack as NameExpr
            val reader = read.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
            val holder = declaration(stack)?.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java)?.orElse(null)
            if (reader == null || reader !== holder) throw IllegalArgumentException("$CHANGED: ${site(project, unit, read)} reads block entity data of `$stack`, " +
                "which is not in scope at the read, so the block entity type that wrote it cannot be checked there")
        }
        return Read(proof.mode, proof.stack)
    }

    private fun merge(all: List<Proof>, at: Node): Proof {
        if (all.isEmpty()) throw Unproven("its compound is null on every path: $at")
        // A cycle's back edge adds nothing: the cycle's compounds are what its entries pass (see [param]).
        val proofs = all.filter { !it.hypothesis }
        if (proofs.isEmpty()) return Proof(Mode.LEGACY, "", hypothesis = true, cyclic = true)
        val evidence = proofs.map { it.evidence }.distinct().joinToString("; ")
        // A neutral path (the port's marked save, an empty compound) reads the same under the other paths' mode.
        val decided = proofs.filter { !it.neutral }
        if (decided.isEmpty()) return Proof(Mode.LEGACY, evidence, neutral = true)
        val modes = decided.map { it.mode to it.stack?.toString() }.distinct()
        if (modes.size != 1) throw Unproven("its compound has different provenances on different paths (${modes.joinToString { it.first.name }}): $at")
        return Proof(modes.single().first, evidence, decided.first().stack)
    }

    // ---------------------------------------------------------------------------------------------------------------- tracing

    private fun trace(expression: Expression, types: TypeSolver, seen: Set<Node>): List<Trace> = when (expression) {
        is EnclosedExpr -> trace(expression.inner, types, seen)
        is CastExpr -> trace(expression.expression, types, seen)
        is ConditionalExpr -> trace(expression.thenExpr, types, seen) + trace(expression.elseExpr, types, seen)
        is ObjectCreationExpr -> {
            if (expression.type.nameAsString !in setOf("CompoundTag", "ListTag") || expression.arguments.isNotEmpty() || expression.anonymousClassBody.isPresent)
                throw Unproven("its compound is created by `$expression`")
            val callback = expression.findAncestor(MethodDeclaration::class.java).orElse(null)
            val root = if (expression.type.nameAsString == "CompoundTag" && callback != null && legacyWire.updatePacketCallback(callback)) {
                Root.LegacyBlockData(callback.parentNode.orElseThrow() as ClassOrInterfaceDeclaration,
                    "SyncedBlockEntity supplies a fresh empty compound when the native update packet has no tag", callback)
            } else Root.Owned("a compound the project fills in this process")
            listOf(Trace(root, emptyList()))
        }
        is MethodCallExpr -> call(expression, types, seen)
        is NameExpr -> name(expression, types, seen)
        // A proven contraption actor's captured data, or `this.field` of the enclosing class.
        is FieldAccessExpr -> {
            val holder = legacyWire.movementHolder(expression)?.let(classesByName::get)
            if (holder != null) {
                listOf(Trace(Root.LegacyBlockData(holder, "Contraption captures ${holder.nameAsString}'s full save in the registered actor's blockEntityData"), emptyList()))
            } else if (legacyWire.actorExtraData(expression)) {
                listOf(Trace(Root.LegacyActorData, emptyList()))
            } else {
                val variable = (expression.scope as? ThisExpr)?.takeIf { !it.typeName.isPresent }?.let { thisField(expression) }
                    ?: throw Unproven("its compound comes from `$expression`")
                if (variable in seen) throw Unproven("`$expression` is defined through itself")
                field(expression, variable, types, seen + variable)
            }
        }
        // A null compound carries no item data: a read of it fails the same way in 1.21.1 and 26.1.2.
        is NullLiteralExpr -> emptyList()
        else -> throw Unproven("its compound comes from `$expression`")
    }

    private fun call(call: MethodCallExpr, types: TypeSolver, seen: Set<Node>): List<Trace> {
        val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: throw Unproven("`$call` does not resolve")
        val owner = resolved.declaringType().qualifiedName
        val scope = call.scope.orElse(null)
        val name = call.nameAsString
        return when {
            owner == COMPOUND && scope != null && name in setOf("getCompound", "getList", "get") && call.arguments.isNotEmpty() -> {
                val keys = constant(call.getArgument(0))?.let(::listOf)
                    ?: legacyWire.basinInventoryKeys(call).ifEmpty { legacyWire.factoryPanelKeys(call) }
                val steps: List<Step> = if (keys.isEmpty()) listOf(Step.AnyKey) else keys.map { Step.Key(it, name == "getCompound") }
                trace(scope, types, seen).flatMap { origin -> steps.map { origin + it } }
            }
            owner in LISTS && scope != null && name in setOf("getCompound", "get", "getList") && call.arguments.size == 1 -> trace(scope, types, seen).map { it + Step.Index }
            (owner == COMPOUND || owner in LISTS) && scope != null && name == "copy" && call.arguments.isEmpty() -> trace(scope, types, seen)
            owner == CUSTOM_DATA && scope != null && name in setOf("copyTag", "getUnsafe") && call.arguments.isEmpty() -> {
                if (customData(scope, types, CUSTOM_DATA_FIELD) != null)
                    listOf(Trace(Root.Owned("item custom data (vanilla writes no item data there; the 1.21.1 item fixer keeps it as written)"), emptyList()))
                else {
                    val stack = customData(scope, types, BLOCK_ENTITY_DATA_FIELD) ?: throw Unproven("`$call` copies a CustomData that is not an item's custom data component")
                    if (stack !is NameExpr || !stable(stack)) throw Unproven("`$call` reads block entity data of `$stack`, which is not a stable local or parameter")
                    listOf(Trace(Root.BlockEntityData(stack), emptyList()))
                }
            }
            // NeoForge persistent data (the NeoForge patch of Entity / BlockEntity, IEntityExtension, IBlockEntityExtension).
            name == "getPersistentData" && call.arguments.isEmpty() && (owner.startsWith("net.neoforged.") ||
                isA(resolved.declaringType(), ENTITY) || isA(resolved.declaringType(), BLOCK_ENTITY)) ->
                listOf(Trace(Root.Owned("NeoForge persistent data (written only by mods; vanilla's fixers keep it as written)"), emptyList()))
            name in SAVES && (isA(resolved.declaringType(), BLOCK_ENTITY) || isA(resolved.declaringType(), ENTITY)) -> {
                val receiver = scope?.let { runCatching { Neo2612Resolution.type(it, types) }.getOrNull() }
                val type = if (scope == null || scope is ThisExpr) call.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null)
                    else receiver?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                when {
                    type == null -> throw Unproven("`$call` saves an object of unknown type")
                    type in declared -> listOf(Trace(Root.Owned("written by the project's own ${type.substringAfterLast('.')} writer in this process"), emptyList()))
                    declared.none { subtype(it, type) } -> listOf(Trace(Root.Vanilla("`$call` saves a $type, which no project class extends"), emptyList()))
                    else -> throw Unproven("`$call` saves a $type, which may be a project or a vanilla object")
                }
            }
            // The value of a project entity's synched data accessor: its default and every value the project sets.
            owner == SYNCHED_DATA && name == "get" && call.arguments.size == 1 -> synched(call, types, seen)
            owner == FRIENDLY_BYTE_BUF && name == "readNbt" && call.arguments.isEmpty() -> {
                val written = spawnCompound(call, types)
                if (written != null) trace(written, types, seen) else {
                    val sender = legacyWire.sender(call)?.let(classesByName::get)
                        ?: throw Unproven("its compound is produced by $owner#$name: `$call`" + where(call))
                    listOf(Trace(Root.LegacyBlockData(sender, "the position and NBT menu packet pairs ${sender.nameAsString}#sendToMenu " +
                        "with its typed client receiver${where(call)}; the sender writes the holder's getUpdateTag"), emptyList()))
                }
            }
            owner == BLOCK_ENTITY_PACKET && name == "getTag" && call.arguments.isEmpty() -> {
                val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                if (method == null || !legacyWire.updatePacketCallback(method)) {
                    throw Unproven("its compound is produced by $owner#$name: `$call`" + where(call))
                }
                val holder = method.parentNode.orElseThrow() as ClassOrInterfaceDeclaration
                listOf(Trace(Root.LegacyBlockData(holder, "SyncedBlockEntity#getUpdatePacket creates a packet from this holder's getUpdateTag; " +
                    "ClientPacketListener selects the receiver at the packet position and block entity type" + where(call), method), emptyList()))
            }
            // A fluid stack the project saves in this process: the port's LegacyFluidNbt writes it marked (lead decision, data round 6).
            owner == FLUID_STACK && name in setOf("save", "saveOptional") && scope != null ->
                listOf(Trace(Root.Marked("`$call`${where(call)} is saved by the port's LegacyFluidNbt, which marks a non-empty fluid compound with " +
                    "its data version (saveOptional of an empty stack writes an empty compound)"), emptyList()))
            // A project method's result is traced through each of its return values.
            owner in declared -> returns(call, resolved, types, seen)
            else -> throw Unproven("its compound is produced by $owner#$name: `$call`")
        }
    }

    /** The complex entity spawn hook receives the one compound that its paired source writer encodes. */
    private fun spawnCompound(read: MethodCallExpr, types: TypeSolver): Expression? {
        val reader = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val owner = reader.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val ownerName = owner.fullyQualifiedName.orElse(null) ?: return null
        if (!spawnHook(reader, "readSpawnData") || !isA(owner.resolve(), ENTITY) ||
            !isA(owner.resolve(), COMPLEX_SPAWN)) return null
        if (bufferUse(reader, reader.parameters.single())?.let { it.parentNode.orElse(null) === read && read.scope.orElse(null) === it } != true) return null
        val writer = owner.getMethodsByName("writeSpawnData").singleOrNull { spawnHook(it, "writeSpawnData") } ?: return null
        val writerBody = writer.body.orElse(null) ?: return null
        val hookNames = setOf("readSpawnData", "writeSpawnData")
        if (projectClasses.any { type ->
                val name = type.fullyQualifiedName.orElse(null)
                name != null && name != ownerName && type.methods.any { it.nameAsString in hookNames } &&
                    subtype(name, ownerName)
            }) return null
        if (units.any { unit -> unit.findAll(ObjectCreationExpr::class.java).any { creation ->
                creation.anonymousClassBody.orElse(null)?.any { it is MethodDeclaration && it.nameAsString in hookNames } == true
            } }) return null
        for (hook in listOf(reader, writer)) {
            val target = hook.resolve()
            if (references[hook.nameAsString].orEmpty().isNotEmpty() || calls[hook.nameAsString].orEmpty().any { call ->
                    runCatching { dispatches(Neo2612Resolution.method(call, types), target, call.scope.orElse(null)) }.getOrDefault(true)
                }) return null
        }
        val buffer = bufferUse(writer, writer.parameters.single()) ?: return null
        val write = buffer.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if ((write.parentNode.orElse(null) as? ExpressionStmt)?.parentNode?.orElse(null) !== writerBody) return null
        val direct = write.scope.orElse(null) === buffer && boundMethod(write, "writeNbt", 1, FRIENDLY_BYTE_BUF, types)
        val written = if (direct) {
            write.getArgument(0)
        } else if (write.arguments.size == 2 && write.getArgument(1) === buffer && sizeLimitedSpawnWrite(write, types)) {
            write.getArgument(0)
        } else return null
        transports += "entity spawn round trip: ${owner.nameAsString}#writeSpawnData sends `$written`${where(write)} and its paired " +
            "readSpawnData receives that NBT${where(read)}" + if (direct) "" else "; a size-limit rollback sends null without item data"
        return written
    }

    private fun spawnHook(method: MethodDeclaration, name: String): Boolean =
        method.nameAsString == name && !method.isStatic && method.type.isVoidType && method.parameters.size == 1 &&
            runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == REGISTRY_BYTE_BUF

    private fun bufferUse(method: MethodDeclaration, parameter: Parameter): NameExpr? =
        method.findAll(NameExpr::class.java).singleOrNull { it.nameAsString == parameter.nameAsString }
            ?.takeIf { declaration(it) === parameter }

    private fun boundMethod(call: MethodCallExpr, name: String, arity: Int, owner: String, types: TypeSolver): Boolean =
        call.nameAsString == name && call.arguments.size == arity &&
            runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == owner

    /** One NBT write, optionally replaced by null after restoring the buffer's saved write index. */
    private fun sizeLimitedSpawnWrite(write: MethodCallExpr, types: TypeSolver): Boolean {
        val target = runCatching { Neo2612Resolution.method(write, types) }.getOrNull() ?: return false
        if (!target.isStatic || target.declaringType().qualifiedName !in declared) return false
        val helper = runCatching { target.toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: return false
        if (helper.parameters.size != 2 || !helper.type.isVoidType) return false
        val tag = helper.getParameter(0)
        val buffer = helper.getParameter(1)
        if (runCatching { tag.type.resolve().describe() to buffer.type.resolve().describe() }.getOrNull() != (COMPOUND to FRIENDLY_BYTE_BUF)) return false
        val code = helper.body.orElse(null)?.statements ?: return false
        if (code.size != 3) return false
        val saved = ((code[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull() ?: return false
        fun onBuffer(expression: Expression?, name: String, arity: Int, owner: String): MethodCallExpr? =
            (expression as? MethodCallExpr)?.takeIf { call ->
                (call.scope.orElse(null) as? NameExpr)?.let { declaration(it) } === buffer && boundMethod(call, name, arity, owner, types)
            }
        if (onBuffer(saved.initializer.orElse(null), "writerIndex", 0, FRIENDLY_BYTE_BUF) == null) return false
        val first = onBuffer((code[1] as? ExpressionStmt)?.expression, "writeNbt", 1, FRIENDLY_BYTE_BUF) ?: return false
        if ((first.getArgument(0) as? NameExpr)?.let { declaration(it) } !== tag) return false
        val branch = code[2] as? com.github.javaparser.ast.stmt.IfStmt ?: return false
        val condition = branch.condition as? BinaryExpr ?: return false
        val limit = condition.right
        val localLimit = runCatching {
            when (limit) {
                is NameExpr -> limit.resolve().asField()
                is FieldAccessExpr -> limit.resolve().asField()
                else -> null
            }?.let { field ->
                val declaration = when (val node = field.toAst().orElse(null)) {
                    is FieldDeclaration -> node
                    is VariableDeclarator -> node.parentNode.orElse(null) as? FieldDeclaration
                    else -> null
                }
                field.isStatic && field.declaringType().qualifiedName == target.declaringType().qualifiedName && declaration?.isFinal == true
            } == true
        }.getOrDefault(false)
        if (branch.elseStmt.isPresent || condition.operator != BinaryExpr.Operator.GREATER ||
            onBuffer(condition.left, "writerIndex", 0, FRIENDLY_BYTE_BUF) == null ||
            limit !is IntegerLiteralExpr && !localLimit) return false
        val rollback = (branch.thenStmt as? BlockStmt)?.statements ?: return false
        if (rollback.size != 2) return false
        val reset = onBuffer((rollback[0] as? ExpressionStmt)?.expression, "writerIndex", 1, FRIENDLY_BYTE_BUF) ?: return false
        val fallback = onBuffer((rollback[1] as? ExpressionStmt)?.expression, "writeNbt", 1, FRIENDLY_BYTE_BUF) ?: return false
        return (reset.getArgument(0) as? NameExpr)?.let { declaration(it) } === saved && fallback.getArgument(0) is NullLiteralExpr
    }

    private fun returns(call: MethodCallExpr, resolved: ResolvedMethodDeclaration, types: TypeSolver, seen: Set<Node>): List<Trace> {
        val method = runCatching { resolved.toAst().orElse(null) }.getOrNull() as? MethodDeclaration
        val body = method?.body?.orElse(null) ?: throw Unproven("`$call` returns the compound of a method without a project body")
        if (method in seen) throw Unproven("`$call` returns its compound recursively")
        if (!sourceImplementationStable(method))
            throw Unproven("`$call` returns the compound of an overridable method")
        val values = body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).filter { statement ->
            statement.findAncestor(LambdaExpr::class.java).map { !body.isAncestorOf(it) }.orElse(true) &&
                statement.findAncestor(ObjectCreationExpr::class.java).map { !body.isAncestorOf(it) }.orElse(true)
        }.map { it.expression.orElseThrow { Unproven("`$call` has a return without a value") } }
        if (values.isEmpty()) throw Unproven("`$call` returns no compound")
        // A method returning (a compound inside) its own parameter returns what this call passes there.
        return values.flatMap { trace(it, types, seen + method) }.flatMap { returned ->
            val root = returned.root
            if (root is Root.Param && root.method === method && call.arguments.size == method.parameters.size)
                trace(call.getArgument(root.index), types, seen + method).map { Trace(it.root, it.path + returned.path) }
            else listOf(returned)
        }
    }

    /** A possible override, including an anonymous class body, makes the source method's value unknown. */
    private fun sourceImplementationStable(method: MethodDeclaration): Boolean {
        val owner = method.parentNode.orElse(null) as? com.github.javaparser.ast.body.TypeDeclaration<*> ?: return false
        if (method.isStatic || method.isPrivate || method.isFinal || (owner as? ClassOrInterfaceDeclaration)?.isFinal == true) return true
        val ownerName = owner.fullyQualifiedName.orElse(null) ?: return false
        return methodsByName[method.nameAsString].orEmpty().none { candidate ->
            if (candidate.parameters.size != method.parameters.size) return@none false
            val parent = candidate.parentNode.orElse(null) as? com.github.javaparser.ast.body.TypeDeclaration<*> ?: return@none true
            val name = parent.fullyQualifiedName.orElse(null) ?: return@none true
            name != ownerName && subtype(name, ownerName)
        }
    }

    private fun name(name: NameExpr, types: TypeSolver, seen: Set<Node>): List<Trace> {
        val declaration = declaration(name) ?: throw Unproven("`$name` has no resolvable declaration${where(name)}")
        if (declaration in seen) throw Unproven("`$name` is defined through itself")
        val next = seen + declaration
        return when (declaration) {
            is Parameter -> when (val owner = declaration.parentNode.orElse(null)) {
                is com.github.javaparser.ast.body.CallableDeclaration<*> -> {
                    // A parameter the body assigns may hold another value than the caller's argument at the read.
                    if (owner.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.let { target -> target.nameAsString == name.nameAsString &&
                            declaration(target).let { found -> found == null || found === declaration } } == true })
                        throw Unproven("`$name` is a parameter its method reassigns")
                    listOf(Trace(Root.Param(owner, owner.parameters.indexOf(declaration)), emptyList()))
                }
                is LambdaExpr -> {
                    // `list.forEach(entry -> ...)` or `list.stream()...map(entry -> ...)` over a ListTag: the parameter is each element.
                    savedFactoryOwner(owner, declaration, types)?.let { holder ->
                        return listOf(Trace(Root.SavedInput(holder), emptyList()))
                    }
                    val attached = attachedItemInput(owner, types)
                    if (attached != null) {
                        trace(attached, types, next).map { it + Step.AttachedItem }
                    } else {
                        val list = elements(owner, types) ?: throw Unproven("`$name` is a lambda parameter not fed by the elements of a ListTag")
                        trace(list, types, next).map { it + Step.Index }
                    }
                }
                else -> throw Unproven("`$name` is a parameter of ${owner?.javaClass?.simpleName}")
            }
            is VariableDeclarator -> {
                if (legacyWire.movementFilter(name)) {
                    return listOf(Trace(Root.Owned("audited contraption actors use their captured filter"), emptyList()))
                }
                if (declaration.parentNode.orElse(null) is FieldDeclaration) return field(name, declaration, types, next)
                val loop = (declaration.parentNode.orElse(null) as? VariableDeclarationExpr)?.parentNode?.orElse(null) as? ForEachStmt
                if (loop != null && loop.variable.variables.contains(declaration)) {
                    if (reassigned(declaration)) throw Unproven("`$name` is a loop variable that gets reassigned")
                    trace(loop.iterable, types, next).map { it + Step.Index }
                } else localValues(name, declaration, types, next)
            }
            else -> throw Unproven("`$name` is declared by ${declaration.javaClass.simpleName}")
        }
    }

    /** Every initializer and simple assignment of a local must prove the same NBT provenance. */
    private fun localValues(read: NameExpr, variable: VariableDeclarator, types: TypeSolver, seen: Set<Node>): List<Trace> {
        val body = variable.findAncestor(BlockStmt::class.java).orElse(null) ?: throw Unproven("`$read` is not a local of a block")
        fun possiblyNames(candidate: NameExpr): Boolean = candidate.nameAsString == variable.nameAsString &&
            declaration(candidate).let { it == null || it === variable }

        // Over-approximate the possible values. Java's definite assignment check excludes an uninitialized read;
        // considering assignments even on other branches is only safe when every assignment can be proven.
        val writes = body.findAll(AssignExpr::class.java).filter { (it.target as? NameExpr)?.let(::possiblyNames) == true }
        writes.firstOrNull { it.operator != AssignExpr.Operator.ASSIGN }?.let { throw Unproven("`$read` is updated by `$it`") }
        if (body.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.let(::possiblyNames) == true }) {
            throw Unproven("`$read` has an unsupported unary use")
        }
        val values = listOfNotNull(variable.initializer.orElse(null)) + writes.map { it.value }
        if (values.isEmpty()) throw Unproven("`$read` has no proven assignment")
        return values.flatMap { trace(it, types, seen) }.also { traces ->
            if (traces.any { it.root is Root.Marked }) {
                val mutation = body.findAll(NameExpr::class.java).firstOrNull { use ->
                    possiblyNames(use) && writes.none { it.target === use } && !keeps(use, types)
                }
                if (mutation != null) throw Unproven("`$read` holds a fluid compound the port saved, and `${mutation.parentNode.orElse(mutation)}` may change it")
            }
        }
    }

    /**
     * The compound a private field holds: every value it can be given, proven per assignment (lead decision, data round 4).
     * Java lets only its top-level class name a private field, so the field's initializer and the assignments of its name in
     * that class are all its writers; a field never given a value holds null, which carries no item data. An assignment
     * the scan cannot tell from another variable's counts as the field's (more paths to prove, never fewer).
     */
    private fun field(read: Expression, variable: VariableDeclarator, types: TypeSolver, seen: Set<Node>): List<Trace> {
        val field = variable.parentNode.orElse(null) as FieldDeclaration
        if (!field.isPrivate) throw Unproven("`$read` is a non-private field, which code outside its class may assign")
        val top = generateSequence(field.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null) as Node?) {
            it.parentNode.orElse(null)?.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java)?.orElse(null)
        }.lastOrNull() ?: throw Unproven("`$read` is a field outside a type declaration")
        val writes = top.findAll(AssignExpr::class.java).filter { assignment ->
            when (val target = assignment.target) {
                is NameExpr -> target.nameAsString == variable.nameAsString && declaration(target).let { it == null || it === variable }
                is FieldAccessExpr -> target.nameAsString == variable.nameAsString
                else -> false
            }
        }
        writes.firstOrNull { it.operator != AssignExpr.Operator.ASSIGN }?.let { throw Unproven("`$read` is updated by `$it`") }
        // A payload's decoder re-reading the compound its encoder sent from this field holds what the field's other values give it.
        val received = writes.filter { roundTrip(it, variable, types) }
        val values = listOfNotNull(variable.initializer.orElse(null)) + (writes - received.toSet()).map { it.value }
        if (received.isNotEmpty() && values.isEmpty()) throw Unproven("`$read` holds only compounds received over the network")
        return values.flatMap { trace(it, types, seen) }
    }

    /**
     * Whether [assignment] is `F = buf.readNbt()` of a network round trip (lead decision, data round 5, option a): F is a
     * private final field of a project CustomPacketPayload whose only stream codec is `StreamCodec.of((buf, payload) ->
     * payload.write(buf), Payload::new)` (or `ofMember(Payload::write, Payload::new)`), the decoding constructor takes only the
     * buffer and reads no other NBT, and the encoder writes F with its only NBT write at the same position among its buffer
     * calls. 1.21.1 and 26.1.2 FriendlyByteBuf#readNbt and #writeNbt carry the compound unchanged. A readNbt into such a
     * field that breaks one of these conditions fails closed.
     */
    private fun roundTrip(assignment: AssignExpr, variable: VariableDeclarator, types: TypeSolver): Boolean {
        val read = generateSequence(assignment.value) { (it as? EnclosedExpr)?.inner ?: (it as? CastExpr)?.expression }.last() as? MethodCallExpr ?: return false
        if (read.nameAsString != "readNbt" || read.arguments.isNotEmpty() ||
            runCatching { Neo2612Resolution.method(read, types).declaringType().qualifiedName }.getOrNull() != FRIENDLY_BYTE_BUF) return false
        fun fail(reason: String): Nothing = throw Unproven("`$read` receives a compound over the network, and $reason")
        val field = variable.parentNode.orElse(null) as FieldDeclaration
        val payload = field.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: fail("`${variable.nameAsString}` is not a field of a payload class")
        val qualified = payload.fullyQualifiedName.orElse(null) ?: fail("${payload.nameAsString} has no qualified name")
        if (!field.isFinal) fail("`${variable.nameAsString}` is not final")
        if (runCatching { isA(payload.resolve(), CUSTOM_PAYLOAD) }.getOrDefault(false) != true) fail("${payload.nameAsString} is not a CustomPacketPayload")
        if (declared.any { it != qualified && subtype(it, qualified) }) fail("a project class extends ${payload.nameAsString}")
        // Only the buffer overload decodes. Ordinary one-argument constructors can build outgoing payloads.
        val constructor = assignment.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
        val bufferConstructors = payload.constructors.filter { candidate ->
            val parameter = candidate.parameters.singleOrNull() ?: return@filter false
            val type = runCatching { parameter.type.resolve() }.getOrElse { fail("constructor parameter `$parameter` has no resolved type") }
            type.isReferenceType && type.asReferenceType().let { reference ->
                reference.qualifiedName == FRIENDLY_BYTE_BUF || reference.allAncestors.any { it.qualifiedName == FRIENDLY_BYTE_BUF }
            }
        }
        if (constructor == null || constructor.parentNode.orElse(null) !== payload || bufferConstructors.singleOrNull() !== constructor)
            fail("it is not read by ${payload.nameAsString}'s only constructor taking a buffer")
        val buffer = constructor.parameters.single()
        if ((read.scope.orElse(null) as? NameExpr)?.let { declaration(it) } !== buffer) fail("it does not read the decoding constructor's buffer")
        if ((assignment.parentNode.orElse(null) as? ExpressionStmt)?.parentNode?.orElse(null) !== constructor.body) fail("it is read conditionally")
        val reads = constructor.findAll(MethodCallExpr::class.java).filter { it.nameAsString in NBT_STREAM_CALLS }
        if (reads.size != 1) fail("the decoding constructor reads ${reads.size} NBT values")
        val decoderSignature = constructor.resolve().qualifiedSignature
        units.flatMap { it.findAll(ObjectCreationExpr::class.java) }.firstOrNull { creation ->
            creation.type.nameAsString == payload.nameAsString && creation.arguments.size == 1 &&
                runCatching { creation.resolve().qualifiedSignature }.getOrNull()?.let { it == decoderSignature } != false
        }
            ?.let { fail("the project also decodes ${payload.nameAsString} from a buffer by `$it`" + where(it)) }
        val decoders = units.flatMap { it.findAll(MethodReferenceExpr::class.java) }.filter { it.identifier == "new" && it.scope.toString().substringAfterLast('.') == payload.nameAsString }
        // The codec: the payload's only StreamCodec.of / ofMember, decoding with Payload::new.
        val codecs = payload.fields.filter { it.isStatic }.flatMap { it.variables }.mapNotNull { it.initializer.orElse(null) as? MethodCallExpr }
            .filter { it.nameAsString in setOf("of", "ofMember") && it.arguments.size == 2 && it.scope.map { scope -> scope.toString().substringAfterLast('.') == "StreamCodec" }.orElse(false) }
        val codec = codecs.singleOrNull() ?: fail("${payload.nameAsString} declares ${codecs.size} StreamCodec.of/ofMember codecs")
        // The codec's own `Payload::new` is the project's only one (the scan's units and the solver's parse are distinct trees).
        val decoder = codec.getArgument(1) as? MethodReferenceExpr
        if (decoders.size != 1 || decoder == null || decoder.identifier != "new" || decoder.scope.toString().substringAfterLast('.') != payload.nameAsString)
            fail("its only decoder is not `${payload.nameAsString}::new` in its stream codec")
        // The encoder: a call of one payload method with the buffer, writing this field with its only NBT write.
        val encoder = codec.getArgument(0)
        val writer = when {
            codec.nameAsString == "of" && encoder is LambdaExpr && encoder.parameters.size == 2 -> {
                val call = (encoder.body as? ExpressionStmt)?.expression as? MethodCallExpr
                    ?: ((encoder.body as? BlockStmt)?.statements?.singleOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr
                call?.takeIf { (it.scope.orElse(null) as? NameExpr)?.nameAsString == encoder.parameters[1].nameAsString && it.arguments.size == 1 &&
                    (it.getArgument(0) as? NameExpr)?.nameAsString == encoder.parameters[0].nameAsString }?.nameAsString
            }
            codec.nameAsString == "ofMember" && encoder is MethodReferenceExpr && encoder.scope.toString().substringAfterLast('.') == payload.nameAsString -> encoder.identifier
            else -> null
        }?.let { name -> payload.getMethodsByName(name).singleOrNull { !it.isStatic && it.parameters.size == 1 && it.body.isPresent } }
            ?: fail("its stream codec's encoder is not a call of one ${payload.nameAsString} method with the buffer")
        val output = writer.parameters.single()
        val writes = writer.findAll(MethodCallExpr::class.java).filter { it.nameAsString in NBT_STREAM_CALLS }
        val write = writes.singleOrNull()?.takeIf { call ->
            call.nameAsString == "writeNbt" && call.arguments.size == 1 && (call.scope.orElse(null) as? NameExpr)?.let { declaration(it) } === output &&
                when (val value = call.getArgument(0)) {
                    is NameExpr -> declaration(value) === variable
                    is FieldAccessExpr -> value.scope is ThisExpr && thisField(value) === variable
                    else -> false
                }
        } ?: fail("${payload.nameAsString}#${writer.nameAsString} does not write `${variable.nameAsString}` with its only NBT write")
        if ((write.parentNode.orElse(null) as? ExpressionStmt)?.parentNode?.orElse(null) !== writer.body.orElse(null)) fail("`$write` is conditional")
        fun calls(callable: Node, on: Parameter) = callable.findAll(MethodCallExpr::class.java).filter { (it.scope.orElse(null) as? NameExpr)?.let { scope -> declaration(scope) } === on }
        if (calls(constructor, buffer).indexOf(reads.single()) != calls(writer, output).indexOf(write))
            fail("`$write` and `$read` are at different positions among the buffer's writes and reads")
        transports += "network round trip: ${payload.nameAsString} sends `${variable.nameAsString}` with its only FriendlyByteBuf#writeNbt `$write`${where(write)} " +
            "and its decoding constructor reads it back with its only #readNbt${where(read)}; 1.21.1 FriendlyByteBuf.java:520-532 and 26.1.2 :534-545 " +
            "read it under the same NbtAccounter(2097152, 512) (NbtAccounter.java 1.21.1:17-18, 26.1.2:23-24) through the identical " +
            "NbtIo#writeAnyTag/#readAnyTag (NbtIo.java:155-163), so the receiver holds the compound the field's other values give the sender"
        return true
    }

    /**
     * `data.get(ACCESSOR)` of a private static final accessor a project class defines with SynchedEntityData#defineId: Java
     * lets only the accessor's top-level class name it, so every value it holds is the default a SynchedEntityData.Builder
     * defines for it or a value that class sets (lead decision, data round 5). Each use of the accessor must be one of these
     * define, set and get calls. A value set from the accessor's own value adds no other.
     */
    private fun synched(call: MethodCallExpr, types: TypeSolver, seen: Set<Node>): List<Trace> {
        val argument = call.getArgument(0)
        fun accessor(expression: Expression): VariableDeclarator? = when (expression) {
            is NameExpr -> declaration(expression) as? VariableDeclarator
            is FieldAccessExpr -> when (val node = runCatching { expression.resolve().toAst().orElse(null) }.getOrNull()) {
                is VariableDeclarator -> node
                is FieldDeclaration -> node.variables.firstOrNull { it.nameAsString == expression.nameAsString }
                else -> null
            }
            else -> null
        }
        val variable = accessor(argument) ?: throw Unproven("`$call` reads the synched data of an accessor that is not a project field")
        val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: throw Unproven("`$argument` is not a field")
        if (!field.isPrivate || !field.isStatic || !field.isFinal) throw Unproven("`$argument` is not a private static final accessor, so code outside its class may set it")
        val define = variable.initializer.orElse(null) as? MethodCallExpr
        if (define == null || define.nameAsString != "defineId" || runCatching { Neo2612Resolution.method(define, types).declaringType().qualifiedName }.getOrNull() != SYNCHED_DATA)
            throw Unproven("`$argument` is not defined by SynchedEntityData#defineId")
        if (variable in seen) return emptyList()
        val top = generateSequence(field as Node) { it.parentNode.orElse(null) }.filterIsInstance<com.github.javaparser.ast.body.TypeDeclaration<*>>().last()
        val uses = top.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString && declaration(it).let { found -> found == null || found === variable } } +
            top.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == variable.nameAsString && accessor(it).let { found -> found == null || found === variable } }
        val values = mutableListOf<Expression>()
        val defaults = mutableListOf<Expression>()
        // A get whose compound is not only copied or read as a stack may let project code change the synched compound.
        var change: MethodCallExpr? = null
        for (use in uses) {
            val parent = use.parentNode.orElse(null) as? MethodCallExpr
            if (parent == null || parent.arguments.firstOrNull() !== use) throw Unproven("`$argument` is used in `${use.parentNode.orElse(use)}`, which is not a define, set or get of it")
            val owner = runCatching { Neo2612Resolution.method(parent, types).declaringType().qualifiedName }.getOrNull()
            when {
                parent.nameAsString == "get" && parent.arguments.size == 1 && owner == SYNCHED_DATA -> if (change == null && !keeps(parent, types)) change = parent
                parent.nameAsString == "set" && parent.arguments.size in 2..3 && owner == SYNCHED_DATA -> values += parent.getArgument(1)
                parent.nameAsString == "define" && parent.arguments.size == 2 && owner == SYNCHED_BUILDER -> { values += parent.getArgument(1); defaults += parent.getArgument(1) }
                else -> throw Unproven("`$argument` is passed to `$parent`, which is not a define, set or get of it")
            }
        }
        if (values.isEmpty()) throw Unproven("`$argument` is never defined or set")
        transports += "synched entity data `${variable.nameAsString}`${where(variable)}: a private static final accessor, so its values are its defined default " +
            "and the values its class sets (${values.size} sites); a client holds the server's values, sent through the 1.21.1 compound serializer's " +
            "NBT round trip (EntityDataSerializers.java 1.21.1:93-97, ByteBufCodecs.java 1.21.1:139, 242-271)"
        return values.flatMap { value ->
            val fresh = value is ObjectCreationExpr && value.type.nameAsString == "CompoundTag" && value.arguments.isEmpty() && !value.anonymousClassBody.isPresent
            if (change == null && fresh && defaults.any { it === value })
                listOf(Trace(Root.Empty("`${variable.nameAsString}` defaults to `$value`${where(value)}, and every get of it only copies it or reads a stack from it, " +
                    "so no project code changes it"), emptyList()))
            else trace(value, types, seen + variable).also { traces ->
                if (change != null && traces.any { it.root is Root.Marked }) throw Unproven("`${variable.nameAsString}` holds a fluid compound the port saved, and `${change!!.parentNode.orElse(change)}` may change it")
            }
        }
    }

    /**
     * Whether [use] keeps the compound it evaluates to as it is: it is only copied (`copy()`), read as a fluid stack, or set as
     * synched entity data (whose gets [synched] checks in turn).
     */
    private fun keeps(use: Expression, types: TypeSolver): Boolean {
        var node: Expression = use
        while (true) node = (node.parentNode.orElse(null) as? CastExpr ?: node.parentNode.orElse(null) as? EnclosedExpr) ?: break
        val parent = node.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (parent.scope.orElse(null) === node) return parent.nameAsString == "copy" && parent.arguments.isEmpty()
        val index = parent.arguments.indexOfFirst { it === node }
        val owner = runCatching { Neo2612Resolution.method(parent, types).declaringType().qualifiedName }.getOrNull() ?: return false
        return owner == FLUID_STACK && parent.nameAsString in setOf("parse", "parseOptional") && index == 1 ||
            owner == SYNCHED_DATA && parent.nameAsString == "set" && index == 1
    }

    /**
     * The ListTag whose elements [lambda]'s parameter receives: `list.forEach(lambda)`, or a stream of the list through
     * element-preserving steps (`filter`, `peek`, `sorted`, `map(X.class::cast)`) into `forEach`/`map`/`filter`/... (lambda).
     */
    private fun elements(lambda: LambdaExpr, types: TypeSolver): Expression? {
        val call = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        // Ponder 1.0.87+mc1.21.1: NBTHelper's callbacks get each source ListTag entry as a CompoundTag.
        // Couple.deserializeEach delegates its callback to readCompoundList before it selects the two results.
        if (call.arguments.size == 2 && call.getArgument(1) === lambda && lambda.parameters.size == 1 &&
            call.nameAsString in setOf("readCompoundList", "iterateCompoundList", "deserializeEach")) {
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return null
            val expectedOwner = if (call.nameAsString == "deserializeEach") CATNIP_COUPLE else CATNIP_NBT_HELPER
            val callback = if (call.nameAsString == "iterateCompoundList") "java.util.function.Consumer" else "java.util.function.Function"
            return call.getArgument(0).takeIf {
                method.isStatic && method.declaringType().qualifiedName == expectedOwner && method.numberOfParams == 2 &&
                    method.getParam(0).type.erasure().describe() == "net.minecraft.nbt.ListTag" &&
                    method.getParam(1).type.erasure().describe() == callback
            }
        }
        if (call.arguments.size != 1 || call.getArgument(0) !== lambda) return null
        fun list(expression: Expression?) = expression?.takeIf { runCatching { Neo2612Resolution.type(it, types).describe() }.getOrNull() in LISTS }
        if (call.nameAsString == "forEach") list(call.scope.orElse(null))?.let { return it }
        if (call.nameAsString !in setOf("forEach", "map", "filter", "anyMatch", "allMatch", "noneMatch", "peek", "flatMap", "mapToInt")) return null
        var scope = call.scope.orElse(null) as? MethodCallExpr
        while (scope != null) {
            when {
                scope.nameAsString == "stream" && scope.arguments.isEmpty() -> return list(scope.scope.orElse(null))
                scope.nameAsString in setOf("filter", "peek", "sorted") -> Unit
                scope.nameAsString == "map" && scope.arguments.size == 1 && (scope.getArgument(0) as? MethodReferenceExpr)?.let {
                    it.identifier == "cast" && it.scope is ClassExpr } == true -> Unit
                else -> return null
            }
            scope = scope.scope.orElse(null) as? MethodCallExpr
        }
        return null
    }

    private fun savedFactoryOwner(lambda: LambdaExpr, parameter: Parameter, types: TypeSolver): ClassOrInterfaceDeclaration? {
        if (lambda.parameters.size != 2 || lambda.parameters[0] !== parameter) return null
        val factory = lambda.parentNode.orElse(null) as? ObjectCreationExpr ?: return null
        if (factory.arguments.size !in 2..3 || factory.getArgument(1) !== lambda || factory.anonymousClassBody.isPresent) return null
        val constructor = runCatching { factory.resolve() }.getOrNull() ?: return null
        if (constructor.declaringType().qualifiedName != "$SAVED_DATA.Factory") return null
        val read = factory.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (read.nameAsString !in setOf("computeIfAbsent", "get") || read.arguments.size != 2 ||
            read.getArgument(0) !== factory) return null
        val method = sourceCall(read, types) ?: return null
        if (method.declaringType().qualifiedName != "net.minecraft.world.level.storage.DimensionDataStorage") return null
        val holder = lambda.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        val name = holder.fullyQualifiedName.orElse(null) ?: return null
        if (!runCatching { isA(holder.resolve(), SAVED_DATA) }.getOrDefault(false)) return null
        val loaded = (lambda.expressionBody.orElse(null) as? MethodCallExpr) ?: return null
        val deserializer = sourceCall(loaded, types) ?: return null
        if (!deserializer.isStatic || deserializer.declaringType().qualifiedName != name ||
            deserializer.returnType.describe() != name) return null
        // Only allow direct, unmodified forwarding of the compound. Every caller and
        // the matching item writer must independently satisfy the normal proof.
        if (loaded.arguments.none { it is NameExpr && declaration(it) === parameter }) return null
        if (lambda.findAll(AssignExpr::class.java).isNotEmpty()) return null
        return holder
    }

    /**
     * The pinned Catnip IntAttached#read sends the Item compound to its decoder in both SDKs. Bind the Ejector's
     * matched list before using that contract: its entries are only produced by IntAttached.withZero and read.
     */
    private fun attachedItemInput(lambda: LambdaExpr, types: TypeSolver): Expression? {
        val read = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (lambda.parameters.size != 1 || read.nameAsString != "read" || read.arguments.size != 2 || read.getArgument(1) !== lambda) return null
        val ownerDecl = lambda.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        val writesAttached = ownerDecl.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "write" && it.scope.map { s -> s.toString().contains("IntAttached") }.orElse(false)
        } || (ownerDecl.fields.any { it.elementType.toString().contains("IntAttached") } &&
            ownerDecl.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "serializeNBT" && it.findAncestor(LambdaExpr::class.java).isPresent
            })
        if (!writesAttached) return null
        val method = runCatching { Neo2612Resolution.method(read, types) }.getOrNull() ?: return null
        if (!method.isStatic || method.declaringType().qualifiedName != CATNIP_INT_ATTACHED || method.numberOfParams != 2 ||
            method.getParam(0).type.erasure().describe() != COMPOUND ||
            method.getParam(1).type.erasure().describe() != "java.util.function.Function") return null
        return read.getArgument(0)
    }

    /** The field `this.<name>` names: one the enclosing class declares itself. */
    private fun thisField(access: FieldAccessExpr): VariableDeclarator? {
        val resolved = runCatching { access.resolve().toAst().orElse(null) }.getOrNull()
        val owner = access.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null) ?: return null
        val declared = owner.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == access.nameAsString } ?: return null
        return declared.takeIf { resolved == null || resolved === it || resolved === it.parentNode.orElse(null) }
    }

    /**
     * The parameter, local variable or field a name refers to: resolved, or the nearest lexical declaration (a field only
     * of the class the name is used in directly, since a nested class's inherited members could hide an outer field).
     */
    private fun declaration(name: NameExpr): Node? {
        when (val resolved = runCatching { name.resolve().toAst().orElse(null) }.getOrNull()) {
            is Parameter, is VariableDeclarator -> return resolved
            is VariableDeclarationExpr -> resolved.variables.firstOrNull { it.nameAsString == name.nameAsString }?.let { return it }
            is FieldDeclaration -> resolved.variables.firstOrNull { it.nameAsString == name.nameAsString }?.let { return it }
        }
        var current: Node? = name.parentNode.orElse(null)
        while (current != null) {
            when (current) {
                is LambdaExpr -> current.parameters.firstOrNull { it.nameAsString == name.nameAsString }?.let { return it }
                is com.github.javaparser.ast.body.CallableDeclaration<*> -> {
                    current.parameters.firstOrNull { it.nameAsString == name.nameAsString }?.let { return it }
                    // Any other declaration of the name in the body (a pattern, catch or for variable) may be the one meant.
                    if (current.findAll(VariableDeclarator::class.java).any { it.nameAsString == name.nameAsString } ||
                        current.findAll(Parameter::class.java).any { it.nameAsString == name.nameAsString } ||
                        current.findAll(TypePatternExpr::class.java).any { it.nameAsString == name.nameAsString }) return null
                    val type = current.parentNode.orElse(null) as? com.github.javaparser.ast.body.TypeDeclaration<*> ?: return null
                    return type.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == name.nameAsString }
                }
                is ForEachStmt -> current.variable.variables.firstOrNull { it.nameAsString == name.nameAsString }?.let { return it }
                is BlockStmt -> current.statements.filter { statement -> statement.end.flatMap { end -> name.begin.map { end.isBefore(it) } }.orElse(false) }
                    .flatMap { it.findAll(VariableDeclarator::class.java) }.lastOrNull { it.nameAsString == name.nameAsString &&
                        it.findAncestor(BlockStmt::class.java).orElse(null) === current }?.let { return it }
            }
            current = current.parentNode.orElse(null)
        }
        return null
    }

    private fun reassigned(variable: VariableDeclarator): Boolean {
        val body = variable.findAncestor(BlockStmt::class.java).orElse(null) ?: return true
        return body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == variable.nameAsString } ||
            body.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString == variable.nameAsString }
    }

    /** The stack of `stack.get(DataComponents.<field>)` / `getOrDefault(<field>, ...)`, directly or through an unchanged local. */
    private fun customData(expression: Expression, types: TypeSolver, field: String): Expression? = when (expression) {
        is EnclosedExpr -> customData(expression.inner, types, field)
        is MethodCallExpr -> expression.takeIf { it.nameAsString in setOf("get", "getOrDefault") && it.arguments.isNotEmpty() &&
            constantField(it.getArgument(0)) == field }?.scope?.orElse(null)
        is NameExpr -> (declaration(expression) as? VariableDeclarator)?.let { variable ->
            if (variable.parentNode.orElse(null) !is FieldDeclaration && variable.initializer.isPresent && !reassigned(variable))
                customData(variable.initializer.get(), types, field) else null
        }
        else -> null
    }

    /** A parameter or unchanged local whose components the method never sets, removes or updates. */
    private fun stable(stack: NameExpr): Boolean {
        val variable = declaration(stack) ?: return false
        if (variable is VariableDeclarator && (variable.parentNode.orElse(null) is FieldDeclaration || reassigned(variable))) return false
        val callable = variable.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: return false
        if (variable is Parameter && callable.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == stack.nameAsString }) return false
        return callable.findAll(MethodCallExpr::class.java).none { call ->
            (call.scope.orElse(null) as? NameExpr)?.nameAsString == stack.nameAsString && call.nameAsString in COMPONENT_WRITES
        }
    }

    // -------------------------------------------------------------------------------------------------------------- roots

    private fun root(trace: Trace, implied: String?, shape: Shape, types: TypeSolver, depth: Int): Proof = when (val root = trace.root) {
        is Root.Vanilla -> Proof(Mode.CURRENT, root.text)
        is Root.LegacyBlockData -> Proof(Mode.LEGACY, "${root.text}; ${superclassKeys(root.holder, "saveAdditional", trace.path, implied)}; " +
            writers(trace.path, implied, shape, types, holder = root.holder))
        Root.LegacyActorData -> {
            if (shape != Shape.ITEM || implied != null || (trace.path.singleOrNull() as? Step.Key)?.name != "HeldItem")
                throw Unproven("the audited actor data contract only supplies HeldItem")
            Proof(Mode.LEGACY, "the audited actor writes HeldItem with ItemStack.saveOptional under the actor's separate Data compound")
        }
        is Root.BlockEntityData -> Proof(Mode.RUNTIME, "block entity data of `${root.stack}` (written by its type's own writer); " +
            blockEntityClasses(trace.path, implied) + "; " + writers(trace.path, implied, shape, types, required = false), root.stack)
        is Root.Owned -> Proof(Mode.LEGACY, "${root.text}; ${writers(trace.path, implied, shape, types)}")
        is Root.SavedInput -> Proof(Mode.LEGACY,
            "the ${root.holder.nameAsString} SavedData.Factory deserializer; " +
                writers(trace.path, implied, shape, types, holder = root.holder))
        is Root.Param -> param(root, trace.path, implied, shape, types, depth)
        // The port's marked save reads as written, and an empty compound (or one below it) as the empty stack, whatever an
        // unmarked compound is taken for.
        is Root.Marked -> if (shape == Shape.FLUID && trace.path.isEmpty() && implied == null) Proof(Mode.LEGACY, root.text, neutral = true)
            else throw Unproven("${root.text}, and the read takes ${if (shape == Shape.FLUID) "a compound below it" else "item data"} from it")
        is Root.Empty -> if (shape == Shape.FLUID) Proof(Mode.LEGACY, "${root.text}: an empty compound is the empty fluid stack " +
                "(1.21.1 FluidStack#parseOptional, :194-196) and fails FluidStack#parse in both versions", neutral = true)
            else Proof(Mode.LEGACY, "a compound the project fills in this process; ${writers(trace.path, implied, shape, types)}")
    }

    private fun param(root: Root.Param, path: List<Step>, implied: String?, shape: Shape, types: TypeSolver, depth: Int): Proof {
        val method = root.method
        val owner = method.parentNode.orElse(null) as? com.github.javaparser.ast.body.TypeDeclaration<*>
            ?: throw Unproven("`${method.declarationAsString}` is declared in an anonymous class")
        val resolvedOwner = runCatching { owner.resolve() }.getOrNull() ?: throw Unproven("${owner.nameAsString} does not resolve")
        val parameters = method.parameters.map { runCatching { it.type.resolve().erasure().describe() }.getOrDefault("?") }
        if (shape == Shape.ITEM && implied == null && method is MethodDeclaration && root.index == 0) {
            val trainFilter = trainFilterInventory(resolvedOwner.qualifiedName, owner, method, parameters, path, types)
            if (trainFilter != null) return trainFilter
        }
        if (shape == Shape.ITEM && implied == null && method is MethodDeclaration &&
            method.isStatic && method.nameAsString in setOf("read", "fromNBT") && parameters == listOf(COMPOUND, PROVIDER) &&
            root.index == 0 && (path.singleOrNull() as? Step.Key)?.name == "Item") {
            val writerName = if (method.nameAsString == "read") "write" else "toNBT"
            val writer = owner.getMethodsByName(writerName).singleOrNull()
            val put = writer?.findAll(MethodCallExpr::class.java)?.singleOrNull {
                it.nameAsString == "put" && it.arguments.size == 2 && constant(it.getArgument(0)) == "Item"
            }
            if (put != null) {
                if (!boundMethod(put, "put", 2, COMPOUND, types) ||
                    (put.getArgument(1) as? MethodCallExpr)?.let { itemWriter(it, types) } != true) {
                    throw Unproven("the paired ${owner.nameAsString} writer does not mark its Item compound")
                }
                return Proof(Mode.LEGACY, "the inspected ${owner.nameAsString} codec reads its own Item field written by `$put`${where(put)}")
            }
        }
        if (shape == Shape.FLUID && implied == null && method is MethodDeclaration && method.nameAsString == "deserializeNBT" &&
            parameters == listOf(COMPOUND, "net.minecraft.core.BlockPos", "boolean", PROVIDER) &&
            root.index == 0 && path.size == 2 && path.first() == Step.AnyKey && (path.last() as? Step.Key)?.name == "Flow") {
            return pipeFlowWriter(owner as ClassOrInterfaceDeclaration, types)
        }
        if (shape == Shape.ITEM && implied == null && method is MethodDeclaration && method.nameAsString == "readAdditional" &&
            parameters == listOf(COMPOUND, PROVIDER) && root.index == 0 && path == listOf(Step.Key("Frequency"), Step.Index)) {
            val writer = (owner as ClassOrInterfaceDeclaration).getMethodsByName("writeAdditional").singleOrNull()
            val put = writer?.findAll(MethodCallExpr::class.java)?.singleOrNull { boundMethod(it, "put", 2, COMPOUND, types) }
            if (writer != null && put != null) {
                val list = put.getArgument(1) as? MethodCallExpr
                if (constant(put.getArgument(0)) != "Frequency" || list == null || !listWriter(list, types)) {
                    throw Unproven("the schedule condition's Frequency writer does not mark both item entries")
                }
                return Proof(Mode.LEGACY, "the registered ${owner.nameAsString} writes the same Frequency list read by deserializeEach: `$put`${where(put)}")
            }
        }
        if (method is MethodDeclaration && method.isPrivate && method.nameAsString == "readLegacy" &&
            parameters == listOf(COMPOUND, PROVIDER) && root.index == 0 &&
            (owner as? ClassOrInterfaceDeclaration)?.methods?.any { it.nameAsString == "write" } == true) {
            val legacyList = if (shape == Shape.FLUID) "FluidStorage" else "Storage"
            if ((path.firstOrNull() as? Step.Key)?.name == legacyList && path.getOrNull(1) == Step.Index &&
                (path.getOrNull(2) as? Step.Key)?.name == "Data") {
                return Proof(Mode.LEGACY, "the legacy mounted storage reader consumes \"$legacyList\" entries; " +
                    "the paired save writer emits the lowercase codec records")
            }
        }
        if (shape == Shape.HANDLER && method is MethodDeclaration && method.nameAsString == "deserializeNBT" &&
            parameters == listOf(PROVIDER, COMPOUND) && root.index == 1 && path.isEmpty() &&
            ((isA(resolvedOwner, HANDLER) && method.body.map { b -> b.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null) is SuperExpr && it.nameAsString == "deserializeNBT" } }.orElse(false)) ||
                isDelegatingItemHandler(owner as? ClassOrInterfaceDeclaration, types))) {
            return Proof(Mode.LEGACY, "${owner.nameAsString} forwards its legacy handler compound to its inherited or delegated item journal codec")
        }
        if (shape == Shape.HANDLER && method is MethodDeclaration && path.isEmpty() && implied == null) {
            if (method.nameAsString == "getFrequencyItems" &&
                method.isStatic && parameters == listOf(COMPOUND, PROVIDER) && root.index == 0) {
                return linkedControllerInventory(owner as ClassOrInterfaceDeclaration, types)
            }
            val clonedInventory = method.nameAsString == "readInventory" && parameters == listOf(COMPOUND) && root.index == 0 &&
                isA(resolvedOwner, BLOCK_ENTITY)
            if (clonedInventory) {
                return Proof(Mode.LEGACY, "${owner.nameAsString} reads Inventory from its own cloned item's custom data")
            }
        }
        val kind = if (owner !is ClassOrInterfaceDeclaration || method !is MethodDeclaration) null else when {
            method.nameAsString in setOf("loadAdditional", "handleUpdateTag") && parameters == listOf(COMPOUND, PROVIDER) && root.index == 0 &&
                isA(resolvedOwner, BLOCK_ENTITY) -> "saveAdditional"
            method.nameAsString == "readAdditionalSaveData" && parameters == listOf(COMPOUND) && isA(resolvedOwner, ENTITY) -> "addAdditionalSaveData"
            method.nameAsString == "deserializeNBT" && parameters == listOf(PROVIDER, COMPOUND) && root.index == 1 && isA(resolvedOwner, SERIALIZABLE) -> ""
            method.nameAsString == "read" && parameters.size == 3 && parameters[1] == COMPOUND && root.index == 1 && isA(resolvedOwner, ATTACHMENT_SERIALIZER) -> ""
            method.isStatic && parameters.getOrNull(root.index) == COMPOUND && isA(resolvedOwner, SAVED_DATA) && savedDataLoader(method) -> ""
            else -> null
        }
        if (kind != null) {
            val declaring = owner as ClassOrInterfaceDeclaration
            // A this/super edge can reach the platform entry through a base class while the actual reader is its subclass.
            // Carry that proven receiver into the persistence writer check as well as the caller check.
            val holder = root.receiver?.let(classesByName::get)?.takeIf { candidate ->
                runCatching { isA(candidate.resolve(), resolvedOwner.qualifiedName) }.getOrDefault(false)
            } ?: declaring
            val update = if (method.nameAsString == "handleUpdateTag") updateTag(holder, method, path, implied, types) else null
            val vanilla = if (kind.isEmpty()) "" else "; " + (update ?: superclassKeys(holder, kind, path, implied))
            return Proof(Mode.LEGACY, "the ${holder.nameAsString} compound read by ${method.nameAsString}$vanilla; " +
                writers(path, implied, shape, types, holder = holder))
        }
        // Each parameter is proven through its callers once per read (with the read's path and shape).
        // The parameter by its declaration (the symbol solver's parse of a file and the project's are distinct trees).
        val parameter = "${owner.fullyQualifiedName.orElse(owner.nameAsString)}#${method.getDeclarationAsString(false, false, false)}@" +
            "${method.begin.map { it.line }.orElse(-1)}|${root.index}|${root.receiver}|$implied|$shape"
        val key = "$parameter|${pathIdentity(path)}"
        val label = "${owner.nameAsString}#${method.nameAsString}(${method.getParameter(root.index).nameAsString})"
        proofs[key]?.let { return it }
        val head = stack.indexOfFirst { it?.key == key }
        if (head >= 0) return backEdge(head, label, path)
        // The same parameter again under another key path: an edge of the cycle reads below or around the compound it passes.
        stack.drop(stack.lastIndexOf(null) + 1).firstOrNull { it != null && it.parameter == parameter }?.let { frame ->
            throw Unproven("the proof of $label returns to itself through its project callers with the key path ${frame.path.joinToString("").ifEmpty { "<root>" }} " +
                "changed to ${path.joinToString("").ifEmpty { "<root>" }}, so an edge of that cycle transforms the compound it passes")
        }
        if (depth >= MAX_DEPTH) throw Unproven("the callers of ${owner.nameAsString}#${method.nameAsString} nest deeper than $MAX_DEPTH project calls")
        val frame = Frame(key, label, parameter, path)
        stack += frame
        val at = stack.size - 1
        try {
            val proof = callers(method, owner, root, path, implied, shape, types, depth)
            if (frame.low < at) {
                // A member of a cycle whose head is below: its proof lacks what reaches the head from the cycle's other entries,
                // so it is not memoized and the head concludes for the whole cycle.
                val parent = stack[at - 1] ?: throw Unproven("the proof of $label returns to itself through a writer check")
                parent.low = minOf(parent.low, frame.low)
                parent.members += frame.members + label
                parent.memberKeys += frame.memberKeys + key
                parent.entries += frame.entries
                return proof.copy(cyclic = true)
            }
            // Values flow both ways between a cycle's head and each member, so every member holds what the head concludes.
            return (if (frame.closes) induction(frame, proof) else proof).also { result -> (frame.memberKeys + key).forEach { proofs[it] = result } }
        } finally {
            stack.removeAt(at)
        }
    }

    private fun trainFilterInventory(
        ownerName: String, owner: com.github.javaparser.ast.body.TypeDeclaration<*>, method: MethodDeclaration,
        parameters: List<String>, path: List<Step>, types: TypeSolver
    ): Proof? {
        val key = (path.singleOrNull() as? Step.Key)?.name ?: return null
        if (key !in setOf("Filter", "Item", "Bucket")) return null
        val observer = key == "Filter"
        val reader = if (observer) "read" else "readAdditional"
        val writerName = if (observer) "write" else "writeAdditional"
        if (method.nameAsString != reader) return null
        if (observer) {
            if (parameters.size != 4 || parameters[0] != COMPOUND || parameters[1] != "boolean" || parameters[3] != PROVIDER) return null
        } else {
            if (parameters != listOf(COMPOUND, PROVIDER)) return null
        }
        val writer = owner.getMethodsByName(writerName).singleOrNull {
            it.parameters.firstOrNull()?.let { parameter -> runCatching { parameter.type.resolve().describe() }.getOrNull() } == COMPOUND
        } ?: return null
        val put = writer.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "put" && it.arguments.size == 2 && constant(it.getArgument(0)) == key
        } ?: return null
        if (!boundMethod(put, "put", 2, COMPOUND, types) || !item(put.getArgument(1), types)) {
            throw Unproven("the registered ${owner.nameAsString} writer does not mark its $key filter")
        }
        return Proof(Mode.LEGACY, "the registered ${owner.nameAsString} reads its own $key filter written by `$put`${where(put)}")
    }

    private fun linkedControllerInventory(owner: ClassOrInterfaceDeclaration, types: TypeSolver): Proof {
        val pkg = owner.fullyQualifiedName.orElse("").substringBeforeLast('.', "")
        val relatedTypes = classesByName.entries.filter { (fqn, _) -> fqn.substringBeforeLast('.', "") == pkg }.map { it.value }
        val candidates = relatedTypes.flatMap { cls ->
            cls.methods.filter { m -> m.nameAsString in setOf("saveData", "write", "writeSafe") ||
                (m.nameAsString.startsWith("create") && m.findAll(MethodCallExpr::class.java).any { c -> c.nameAsString == "put" }) }
        }
        val checkedWriters = candidates.mapNotNull { writer ->
            val ownerCls = writer.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
            val put = writer.findAll(MethodCallExpr::class.java).singleOrNull {
                it.nameAsString == "put" && it.arguments.size == 2 && constant(it.getArgument(0)) in setOf("Items", "ControllerFreq")
            } ?: return@mapNotNull null
            val key = constant(put.getArgument(0))!!
            if (!boundMethod(put, "put", 2, COMPOUND, types) || !marks(put.getArgument(1), Value.HANDLER, types)) {
                throw Unproven("the controller inventory writer ${ownerCls.nameAsString}#${writer.nameAsString} does not store a journaled handler under $key")
            }
            writer
        }
        if (checkedWriters.isEmpty()) throw Unproven("controller inventory has no paired marked handler writers")
        return Proof(Mode.LEGACY, "the inspected controller item and lectern codecs save their own frequency inventories")
    }

    private fun pipeFlowWriter(owner: ClassOrInterfaceDeclaration, types: TypeSolver): Proof {
        fun missing(): Nothing = throw Unproven("the connection's direction-specific Flow writer no longer preserves the marked fluid compound")
        val writer = owner.getMethodsByName("serializeNBT").single()
        val calls = writer.findAll(MethodCallExpr::class.java)
        val put = calls.singleOrNull {
            it.nameAsString == "put" && it.arguments.size == 2 && constant(it.getArgument(0)) == "Flow"
        } ?: missing()
        if (!boundMethod(put, "put", 2, COMPOUND, types)) missing()
        val tag = put.getArgument(1) as? NameExpr ?: missing()
        val local = declaration(tag) as? VariableDeclarator ?: missing()
        val fresh = local.initializer.orElse(null) as? ObjectCreationExpr ?: missing()
        if (fresh.type.nameAsString != "CompoundTag" || fresh.arguments.isNotEmpty() || fresh.anonymousClassBody.isPresent || reassigned(local)) missing()
        val save = calls.singleOrNull {
            it.nameAsString == "save" && it.arguments.size == 2 && (it.getArgument(1) as? NameExpr)?.let(::declaration) === local &&
                boundMethod(it, "save", 2, FLUID_STACK, types)
        } ?: missing()
        val condition = save.parentNode.orElse(null) as? ConditionalExpr ?: missing()
        val empty = condition.condition as? MethodCallExpr ?: missing()
        if (condition.elseExpr !== save || (condition.thenExpr as? NameExpr)?.let(::declaration) !== local ||
            !boundMethod(empty, "isEmpty", 0, FLUID_STACK, types) || empty.scope.orElse(null) != save.scope.orElse(null)) missing()
        for (use in writer.findAll(NameExpr::class.java).filter { it.nameAsString == local.nameAsString && declaration(it) === local }) {
            if (use === tag || use === save.getArgument(1) || use === condition.thenExpr) continue
            val metadata = use.parentNode.orElse(null) as? MethodCallExpr ?: missing()
            if (metadata.scope.orElse(null) !== use || metadata.arguments.size != 2 ||
                (metadata.nameAsString to constant(metadata.getArgument(0))) !in setOf("putBoolean" to "In", "put" to "Progress")) missing()
        }
        return Proof(Mode.LEGACY, "PipeConnection reads and writes Flow under its direction key; the port retains the marked " +
            "codec result before adding the separate In/Progress fields")
    }

    /**
     * A parameter proof that returns to the frame [head] in progress through its project callers (lead decision, data round
     * 6c): it is the induction hypothesis of that cycle, valid when every edge of the cycle passes the compound it received as
     * the same reference or an unmodified copy at the same key path. [trace] follows only identity steps besides the path
     * steps (parentheses, casts, conditional branches, unchanged locals, private fields' assigned values, project method
     * results, parameters, CompoundTag/ListTag#copy, synched entity data values: the same reference on the server, an NBT
     * codec round trip on a client), so each edge is an identity transfer exactly when every frame of the cycle has the same
     * key path; a cycle through a writer check's nested proof fails closed.
     */
    private fun backEdge(head: Int, label: String, path: List<Step>): Proof {
        val cycle = stack.subList(head, stack.size)
        if (cycle.any { it == null }) throw Unproven("the proof of $label returns to itself through a writer check of its key, which is not an identity transfer")
        cycle.filterNotNull().firstOrNull { it.path != path }?.let { frame ->
            throw Unproven("the proof of $label returns to itself through ${frame.label}, whose key path ${frame.path.joinToString("").ifEmpty { "<root>" }} differs " +
                "from ${path.joinToString("").ifEmpty { "<root>" }}, so an edge of that cycle transforms the compound it passes")
        }
        stack[head]!!.closes = true
        val top = stack.last()!!
        top.low = minOf(top.low, head)
        return Proof(Mode.LEGACY, "", hypothesis = true, cyclic = true)
    }

    /**
     * The conclusion at a cycle's head: the compound every member holds is what the cycle's entries pass, the union of their
     * individually proven provenances; with no entry the cycle has no proven origin and fails closed. MAX_DEPTH bounds the
     * entries' proofs as any other.
     */
    private fun induction(frame: Frame, proof: Proof): Proof {
        val members = (listOf(frame.label) + frame.members).distinct()
        if (proof.hypothesis) throw Unproven("the proof of ${frame.label} returns to itself through its project callers, and no project call outside " +
            "that cycle (${members.joinToString(", ")}) passes it a compound")
        return proof.copy(evidence = "by induction over the project call cycle ${members.joinToString(" -> ")} (every edge passes the compound it received, " +
            "or an unmodified copy, at the same key path ${frame.path.joinToString("").ifEmpty { "<root>" }}, so the cycle holds what its entries pass): " +
            "entries ${frame.entries.joinToString(", ")}; ${proof.evidence}", cyclic = false)
    }

    private fun callers(method: com.github.javaparser.ast.body.CallableDeclaration<*>, owner: com.github.javaparser.ast.body.TypeDeclaration<*>, root: Root.Param,
                        path: List<Step>, implied: String?, shape: Shape, types: TypeSolver, depth: Int): Proof {
        if (method is com.github.javaparser.ast.body.ConstructorDeclaration) return constructor(method, owner, root.index, path, implied, shape, types, depth)
        val target = runCatching { (method as MethodDeclaration).resolve() }.getOrNull() ?: throw Unproven("`${method.declarationAsString}` does not resolve")
        val targetOwners = setOf(target.declaringType().qualifiedName)
        val receiver = if (target.isStatic) null else root.receiver ?: target.declaringType().qualifiedName
        platformOverride(target)?.let { throw Unproven("${owner.nameAsString}#${method.nameAsString} overrides $it, which platform code calls with its own data") }
        references[method.nameAsString].orEmpty().forEach { reference ->
            val resolved = runCatching { reference.resolve() }.getOrNull()
            val possible = resolved?.let { dispatches(it, target, reference.scope) }
                ?: methodReferenceCanReach(reference, target.declaringType())
            if (possible) throw Unproven("${owner.nameAsString}#${method.nameAsString} is passed as `$reference`")
        }
        val sites = calls[method.nameAsString].orEmpty().filter { it.arguments.size == method.parameters.size }.filter { call ->
            if (receiver != null && legacyWire.plainSidedFilterRead(receiver, call)) {
                return@filter false
            }
            val resolved = sourceCall(call, types)
            if (resolved == null && target.isStatic && Neo2612Resolution.cannotBeOwnedBy(call, targetOwners, types)) return@filter false
            if (resolved == null) throw Unproven("the call `$call` does not resolve")
            dispatches(resolved, target, call.scope.orElse(null)) && receiverCanReach(call, resolved, receiver, types)
        }
        if (sites.isEmpty()) throw Unproven("no project call of ${owner.nameAsString}#${method.nameAsString} proves where its compound comes from")
        val proofs = sites.flatMap { site -> trace(site.getArgument(root.index), types, emptySet()).map { caller ->
            val input = caller.root
            val carried = when {
                input is Root.Param && receiver != null && sameReceiver(site, input.method, receiver, types) -> input.copy(receiver = receiver)
                input is Root.LegacyBlockData && input.callback != null && receiver != null && sameReceiver(site, input.callback, receiver, types) ->
                    classesByName[receiver]?.let { input.copy(holder = it) } ?: input
                else -> input
            }
            root(Trace(carried, caller.path + path), implied, shape, types, depth + 1).also { entry(site, it) }
        } }
        return merge(proofs, method)
    }

    private fun methodReferenceCanReach(reference: MethodReferenceExpr, expected: ResolvedReferenceTypeDeclaration): Boolean =
        runCatching {
            val qualifier = reference.scope as? TypeExpr ?: return@runCatching true
            val type = qualifier.type.resolve()
            if (!type.isReferenceType) return@runCatching true
            val actual = type.asReferenceType().typeDeclaration.orElseThrow()
            classReceiversOverlap(actual, expected)
        }.getOrDefault(true)

    private fun classReceiversOverlap(actual: ResolvedReferenceTypeDeclaration, expected: ResolvedReferenceTypeDeclaration): Boolean =
        !actual.isClass || !expected.isClass || isA(actual, expected.qualifiedName) || isA(expected, actual.qualifiedName)

    /** In Java a value cannot extend both disjoint classes. Interface and unresolved bounds leave the edge possible. */
    private fun receiverCanReach(call: MethodCallExpr, method: ResolvedMethodDeclaration, required: String?, types: TypeSolver): Boolean {
        if (required == null || method.isStatic) return true
        return runCatching {
            val scope = call.scope.orElse(null)
            val actual = if (usesThis(scope)) {
                val ownerNode = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                    .firstOrNull { it is com.github.javaparser.ast.body.TypeDeclaration<*> ||
                        it is ObjectCreationExpr && it.anonymousClassBody.isPresent ||
                        it is com.github.javaparser.ast.body.EnumConstantDeclaration && it.classBody.isNotEmpty() }
                    as? com.github.javaparser.ast.body.TypeDeclaration<*> ?: return@runCatching true
                val owner = ownerNode.resolve()
                if (!isA(owner, method.declaringType().qualifiedName)) return@runCatching true
                owner
            } else {
                val type = Neo2612Resolution.type(scope ?: return@runCatching true, types)
                if (!type.isReferenceType) return@runCatching true
                type.asReferenceType().typeDeclaration.orElseThrow()
            }
            val expected = types.solveType(required)
            classReceiversOverlap(actual, expected)
        }.getOrDefault(true)
    }

    /** A parameter forwarded to this/super carries its receiver bound into the caller's parameter proof. */
    private fun sameReceiver(call: MethodCallExpr, caller: com.github.javaparser.ast.body.CallableDeclaration<*>,
                             required: String, types: TypeSolver): Boolean {
        if (caller !is MethodDeclaration || caller.isStatic || !usesThis(call.scope.orElse(null))) return false
        if (call.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) !== caller) return false
        val between = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== caller }
        if (between.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return false
        return runCatching {
            val owner = caller.resolve().declaringType()
            isA(types.solveType(required), owner.qualifiedName) &&
                isA(owner, Neo2612Resolution.method(call, types).declaringType().qualifiedName)
        }.getOrDefault(false)
    }

    private fun usesThis(scope: Expression?): Boolean = scope == null ||
        scope is ThisExpr && scope.typeName.isEmpty || scope is SuperExpr && scope.typeName.isEmpty

    /** A call site whose proof depends on no cycle in progress is an entry of the frame proving its callee ([induction]). */
    private fun entry(site: Node, proof: Proof) {
        if (!proof.cyclic) stack.lastOrNull()?.entries?.add("`${site.toString().replace(Regex("\\s+"), " ")}`${where(site)}")
    }

    /** A constructor's compound parameter, proven through every project `new`, `this(...)` and `super(...)` that reaches it. */
    private fun constructor(constructor: com.github.javaparser.ast.body.ConstructorDeclaration, owner: com.github.javaparser.ast.body.TypeDeclaration<*>, index: Int,
                            path: List<Step>, implied: String?, shape: Shape, types: TypeSolver, depth: Int): Proof {
        val target = runCatching { constructor.resolve().qualifiedSignature }.getOrNull() ?: throw Unproven("`${constructor.declarationAsString}` does not resolve")
        // this(...) runs only inside the class; super(...) only inside its direct project subclasses.
        val qualified = owner.fullyQualifiedName.orElseThrow { Unproven("`${owner.nameAsString}` has no qualified constructor owner") }
        val delegations = units.flatMap { it.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java) }.filter { call ->
            if (call.arguments.size != constructor.parameters.size) return@filter false
            val inside = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return@filter false
            val reaches = if (call.isThis) inside.fullyQualifiedName.orElse(null) == qualified else inside.extendedTypes.any { type ->
                runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == qualified
            }
            if (!reaches) return@filter false
            val resolved = runCatching { call.resolve().qualifiedSignature }.getOrNull() ?: throw Unproven("the constructor delegation `$call` does not resolve")
            resolved == target
        }.map { it to it.getArgument(index) }
        val creations = units.flatMap { it.findAll(ObjectCreationExpr::class.java) }.filter { it.type.nameAsString == owner.nameAsString && it.arguments.size == constructor.parameters.size }
            .filter { creation ->
                val resolved = runCatching { creation.resolve().qualifiedSignature }.getOrNull() ?: throw Unproven("the creation `$creation` does not resolve")
                resolved == target
            }.map { it to it.getArgument(index) }
        val sites = creations + delegations
        if (sites.isEmpty()) throw Unproven("no project creation of ${owner.nameAsString} proves where its compound comes from")
        val proofs = sites.flatMap { (site, value) -> trace(value, types, emptySet()).map { caller ->
            root(Trace(caller.root, caller.path + path), implied, shape, types, depth + 1).also { entry(site, it) }
        } }
        return merge(proofs, constructor)
    }

    private fun savedDataLoader(method: MethodDeclaration): Boolean = references[method.nameAsString].orEmpty().any { reference ->
        reference.findAncestor(ObjectCreationExpr::class.java).map { it.type.nameAsString == "Factory" && (it.type.scope.map { scope -> scope.nameAsString == "SavedData" }.orElse(true)) }.orElse(false)
    }

    /** A super or static invocation reaches its bound declaration. Only virtual calls can reach an override. */
    private fun dispatches(resolved: ResolvedMethodDeclaration, target: ResolvedMethodDeclaration, scope: Expression?): Boolean =
        resolved.qualifiedSignature == target.qualifiedSignature ||
            scope !is SuperExpr && !resolved.isStatic && !target.isStatic && resolved.signature == target.signature &&
            runCatching { target.declaringType().allAncestors.any { it.qualifiedName == resolved.declaringType().qualifiedName } }.getOrDefault(false)

    /** The platform method [target] overrides, if any. */
    private fun platformOverride(target: ResolvedMethodDeclaration): String? = runCatching {
        target.declaringType().allAncestors.filter { platform(it.qualifiedName) }.firstNotNullOfOrNull { ancestor ->
            ancestor.typeDeclaration.orElse(null)?.declaredMethods?.firstOrNull { it.signature == target.signature }?.let { "${ancestor.qualifiedName}#${it.name}" }
        }
    }.getOrNull()

    /**
     * A block entity or entity holder: the 26.1.2 platform superclass must be one whose own item data keys are evidenced, and
     * a top-level key it writes must be rewritten by the project's [writer] after its super call.
     */
    private fun superclassKeys(owner: ClassOrInterfaceDeclaration, writer: String, path: List<Step>, implied: String?): String {
        val top = when (val first = path.firstOrNull()) {
            null -> implied ?: throw Unproven("the read parses the holder compound itself")
            is Step.Key -> first.name
            else -> throw Unproven("the ${owner.nameAsString} read starts with an unbound key in ${path.joinToString("")}")
        }
        val (platformType, transparent) = platformSuperclass(owner)
        val keys = VANILLA_ITEM_KEYS[platformType] ?: throw Unproven("${owner.nameAsString} extends $platformType, whose 26.1.2 item data keys are not evidenced")
        if (top !in keys) return transparent + "26.1.2 $platformType writes no item data under \"$top\" (${VANILLA_EVIDENCE.getValue(platformType)})"
        // Only the block entity platform types list these keys (VANILLA_ITEM_KEYS).
        if (top in AFTER_WRITER_KEYS) throw Unproven("26.1.2 $platformType stores its own item data under \"$top\" after ${owner.nameAsString}#$writer returns " +
                "(${VANILLA_EVIDENCE.getValue(platformType)}), so no project writer makes that key its own")
        val method = writerMethod(owner, writer) ?: throw Unproven("26.1.2 $platformType writes item data under \"$top\" and ${owner.nameAsString} declares no $writer")
        val statements = method.body.map { it.statements.toList() }.orElse(emptyList())
        val output = method.parameters.firstOrNull()?.nameAsString
        val superCall = statements.indexOfFirst { statement -> (statement as? ExpressionStmt)?.expression?.let { it is MethodCallExpr && it.nameAsString == writer && it.scope.orElse(null) is SuperExpr } == true }
        val rewritten = statements.drop(superCall + 1).any { statement ->
            val expression = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return@any false
            expression.nameAsString == "put" && expression.arguments.size == 2 && constant(expression.getArgument(0)) == top &&
                (expression.scope.orElse(null) as? NameExpr)?.nameAsString == output ||
                top == "Items" && expression.nameAsString == "saveAllItems" && expression.scope.map { it.toString().endsWith("ContainerHelper") }.orElse(false) &&
                (expression.arguments.firstOrNull() as? NameExpr)?.nameAsString == output
        }
        if (superCall >= 0 && !rewritten) throw Unproven("26.1.2 $platformType writes its own item data under \"$top\" (${VANILLA_EVIDENCE.getValue(platformType)}) and " +
            "${owner.nameAsString}#$writer does not unconditionally rewrite it after its super call")
        return transparent + if (superCall < 0) "${owner.nameAsString}#$writer does not call the 26.1.2 $platformType writer" else
            "26.1.2 $platformType writes \"$top\" (${VANILLA_EVIDENCE.getValue(platformType)}) and ${owner.nameAsString}#$writer rewrites it unconditionally after its super call"
    }

    /**
     * The update tag [method] (a block entity's handleUpdateTag) reads holds no platform item data (data round 7): the platform
     * calls handleUpdateTag only with the update tag a chunk packet carries, `blockEntity.getUpdateTag(registries)` of the same
     * holder on the server (26.1.2 LevelChunk.java:549 with ClientboundLevelChunkPacketData.java:154; 1.21.1 LevelChunk.java:509
     * with ClientboundLevelChunkPacketData.java:156), an NBT round trip of that compound. For the holder and every project
     * subclass, the getUpdateTag that runs is either a platform one that returns an empty compound ([EMPTY_UPDATE_TAG]) or a
     * project override that starts from such a compound (`super.getUpdateTag(..)` or `new CompoundTag()`), only stores into it
     * by CompoundTag puts or ContainerHelper#saveAllItems, and returns it; its item writes are then the project's own, which
     * [writers] proves marked. Returns null, so that the holder's save model applies ([superclassKeys]), when some update tag is
     * built otherwise (saveWithoutMetadata, a linked library class, another platform superclass).
     */
    private fun updateTag(owner: ClassOrInterfaceDeclaration, method: com.github.javaparser.ast.body.CallableDeclaration<*>,
                          path: List<Step>, implied: String?, types: TypeSolver): String? {
        val target = runCatching { (method as MethodDeclaration).resolve() }.getOrNull() ?: throw Unproven("`${method.declarationAsString}` does not resolve")
        val qualified = owner.fullyQualifiedName.orElse(null) ?: return null
        // A project call can run this override only on a receiver whose static type is the holder's subtype or supertype.
        fun related(call: MethodCallExpr): Boolean = runCatching {
            val receiver = call.scope.orElse(null)?.takeIf { it !is ThisExpr }?.calculateResolvedType()?.asReferenceType()?.typeDeclaration?.orElse(null) ?: run {
                if (generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return@runCatching true
                call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().resolve()
            }
            receiver.qualifiedName == qualified || isA(receiver, qualified) || runCatching { isA(owner.resolve(), receiver.qualifiedName) }.getOrDefault(true)
        }.getOrDefault(true)
        val manual = calls[method.nameAsString].orEmpty().filter { call ->
            runCatching { dispatches(Neo2612Resolution.method(call, types), target, call.scope.orElse(null)) }.getOrDefault(true) && related(call)
        }
        val contraption = manual.singleOrNull()?.takeIf { legacyWire.contraptionUpdate(it) }
        if (manual.isNotEmpty() && contraption == null) {
            val call = manual.first()
            throw Unproven("the project calls ${owner.nameAsString}#handleUpdateTag itself: `$call`" + where(call))
        }
        references[method.nameAsString].orEmpty().firstOrNull()?.let { throw Unproven("${owner.nameAsString}#handleUpdateTag is passed as `$it`" + where(it)) }
        val runtime = runtimeSubclasses.getOrPut(qualified) {
            listOf(owner) + projectClasses.filter { declaration ->
                declaration !== owner && declaration.fullyQualifiedName.orElse(null)?.let { subtype(it, qualified) } == true
            }
        }
        if (contraption != null) {
            val key = if (path.isEmpty()) implied else (path.first() as? Step.Key)?.name
            if (key == null || key == "Controller") throw Unproven("the contraption update tag rewrites its Controller entry or has no constant item data key")
            val proofs = runtime.joinToString("; ") { holder ->
                val holderFqn = holder.fullyQualifiedName.orElse(holder.nameAsString)
                val usesProjectTag = hasProjectUpdateTag.getOrPut(holderFqn) {
                    val candidates = holder.resolve().allMethods.filter { it.name == "getUpdateTag" && it.noParams == 1 &&
                        it.getParamType(0).describe() == PROVIDER }.map { it.declaringType().qualifiedName }.toSet()
                    candidates.any { it in declared }
                }
                if (!usesProjectTag) {
                    throw Unproven("${holder.nameAsString} does not use a project update tag writer")
                }
                superclassKeys(holder, "saveAdditional", path, implied)
            }
            return "the contraption sends the position's update tag as Data and passes it to handleUpdateTag${where(contraption)}; $proofs"
        }
        val proofs = mutableMapOf<String, String>()
        for (holder in runtime) proofs[holder.nameAsString] = effectiveUpdateTag(holder, types, emptyList()) ?: return null
        return "the update tag it reads is the holder's getUpdateTag on the server (LevelChunk#replaceWithPacketData is the only platform caller: " +
            "26.1.2 LevelChunk.java:549 / ClientboundLevelChunkPacketData.java:154, 1.21.1 LevelChunk.java:509 / ClientboundLevelChunkPacketData.java:156), " +
            "which holds no platform item data: " + proofs.entries.joinToString("; ") { (name, proof) -> "$name: $proof" }
    }

    /** Evidence that the getUpdateTag [holder] runs starts from an empty compound and adds only project writes, or null. */
    private fun effectiveUpdateTag(holder: ClassOrInterfaceDeclaration, types: TypeSolver, seen: List<ClassOrInterfaceDeclaration>): String? {
        var current = holder
        while (true) {
            if (seen.any { it === current }) return null
            val declared = current.getMethodsByName("getUpdateTag").firstOrNull { !it.isStatic && it.parameters.size == 1 }
            if (declared != null) return projectUpdateTag(current, declared, types, seen + current)
            val parent = current.extendedTypes.firstOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() } ?: return null
            current = classesByName[parent]
                ?: return EMPTY_UPDATE_TAG[parent]?.let { "the platform getUpdateTag of $parent returns `new CompoundTag()` ($it)" }
        }
    }

    /** [projectUpdateTag]'s accepted shape of a project getUpdateTag override, or null when the update tag may hold other data. */
    private fun projectUpdateTag(owner: ClassOrInterfaceDeclaration, declared: MethodDeclaration, types: TypeSolver, seen: List<ClassOrInterfaceDeclaration>): String? {
        val statements = declared.body.orElse(null)?.statements?.toList() ?: return null
        val first = statements.firstOrNull() as? ExpressionStmt
        val variable = (first?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr)?.variables?.singleOrNull() ?: return null
        val name = variable.nameAsString
        val start = variable.initializer.orElse(null) ?: return null
        val base = when {
            start is ObjectCreationExpr && start.type.nameAsString == "CompoundTag" && start.arguments.isEmpty() && start.anonymousClassBody.isEmpty -> "a new CompoundTag"
            start is MethodCallExpr && start.nameAsString == "getUpdateTag" && start.scope.orElse(null) is SuperExpr && start.arguments.size == 1 -> {
                val parent = owner.extendedTypes.firstOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() } ?: return null
                val above = classesByName[parent]
                (if (above != null) effectiveUpdateTag(above, types, seen) else
                    EMPTY_UPDATE_TAG[parent]?.let { "the platform getUpdateTag of $parent returns `new CompoundTag()` ($it)" })?.let { "super.getUpdateTag, where $it" } ?: return null
            }
            else -> return null
        }
        if ((statements.lastOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null)?.let { it is NameExpr && it.nameAsString == name } != true) return null
        if (declared.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).size != 1 || declared.findAll(LambdaExpr::class.java).isNotEmpty() ||
            declared.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name }) return null
        // Every other use of the compound stores into it: a CompoundTag put, or ContainerHelper#saveAllItems taking it first.
        for (use in declared.findAll(NameExpr::class.java).filter { it.nameAsString == name }) {
            if (use.parentNode.orElse(null) === statements.last()) continue
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return null
            val stores = call.scope.orElse(null) === use && call.nameAsString.startsWith("put") ||
                call.nameAsString == "saveAllItems" && call.arguments.firstOrNull() === use && call.arguments.drop(1).none { it.findAll(NameExpr::class.java).any { n -> n.nameAsString == name } } &&
                runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == CONTAINER_HELPER
            if (!stores || call.parentNode.orElse(null) !is ExpressionStmt) return null
        }
        return "${owner.nameAsString}#getUpdateTag starts from $base, only stores into it by CompoundTag puts and ContainerHelper#saveAllItems, and returns it" + where(declared)
    }

    /** Every project block entity class keeps [path]'s top-level key free of 26.1.2 superclass item data. */
    private fun blockEntityClasses(path: List<Step>, implied: String?): String {
        val classes = projectClasses.filter { declaration ->
            !declaration.isInterface && runCatching { declaration.resolve().allAncestors.any { it.qualifiedName == BLOCK_ENTITY } }.getOrDefault(false)
        }
        if (classes.isEmpty()) return "the project declares no block entity class"
        return classes.joinToString("; ") { superclassKeys(it, "saveAdditional", path, implied) }
    }

    private fun writerMethod(owner: ClassOrInterfaceDeclaration, writer: String): MethodDeclaration? {
        var current: ClassOrInterfaceDeclaration? = owner
        while (current != null) {
            current.getMethodsByName(writer).firstOrNull { !it.isStatic && it.body.isPresent }?.let { return it }
            val parent = current.extendedTypes.firstOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() } ?: return null
            current = classesByName[parent]
        }
        return null
    }

    /**
     * The nearest platform superclass of [owner] and the evidence for the linked library classes between them (lead decision,
     * data round 6, option 1): a class of a linked ported library is transparent when its 26.1.2 bytecode declares none of
     * the [LIBRARY_DATA_METHODS] that write, read or feed its holder's data, or only the vanilla-shaped update tag and packet
     * (round 6c, [exactUpdate]); any other such method, or a class the library jar does not hold, fails closed.
     */
    private fun platformSuperclass(owner: ClassOrInterfaceDeclaration): Pair<String, String> {
        var current = owner
        val chain = mutableListOf(owner)
        while (true) {
            val parent = current.extendedTypes.firstOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
                ?: throw Unproven("the superclass of ${current.nameAsString} does not resolve")
            current = classesByName[parent]
                ?: return libraryAncestors(owner, parent, chain)
            chain += current
        }
    }

    /**
     * The linked library classes from [first] up to the platform superclass (lead decision, data round 6c, option a): a class
     * whose 26.1.2 bytecode declares a [LIBRARY_DATA_METHODS] method fails closed, except the update tag and packet in exactly
     * the shape [exactUpdate] accepts, which feed a client the holder's own save ([UPDATE_EVIDENCE]); [projectChain] is the
     * project classes from the holder up to [first].
     */
    private fun libraryAncestors(owner: ClassOrInterfaceDeclaration, first: String, projectChain: List<ClassOrInterfaceDeclaration>): Pair<String, String> {
        var type = first
        val evidence = mutableListOf<String>()
        val walked = mutableListOf<String>()
        // (declaring library class, the owner its getUpdateTag's saveWithoutMetadata methodref names)
        val updateTags = mutableListOf<Pair<String, String>>()
        while (true) {
            val jar = libraries.firstOrNull { (prefixes, _) -> prefixes.any { type.startsWith(it) } }?.second ?: break
            val entry = type.replace('.', '/') + ".class"
            val file = runCatching {
                java.util.zip.ZipFile(jar.toFile()).use { zip ->
                    zip.getEntry(entry)?.let { found -> zip.getInputStream(found).use { javassist.bytecode.ClassFile(java.io.DataInputStream(it)) } }
                }
            }.getOrElse { throw Unproven("${owner.nameAsString} extends the linked library class $type, whose 26.1.2 jar ${jar.fileName} cannot be read: ${it.message}") }
                ?: throw Unproven("${owner.nameAsString} extends the linked library class $type, which its 26.1.2 jar ${jar.fileName} does not hold")
            if (file.isInterface) throw Unproven("${owner.nameAsString} extends $type, which the 26.1.2 jar ${jar.fileName} declares as an interface")
            walked += type
            val data = file.methods.map { it as javassist.bytecode.MethodInfo }
                .filter { it.name in LIBRARY_DATA_METHODS && it.accessFlags and javassist.bytecode.AccessFlag.STATIC == 0 }
            val exact = data.associateWith { exactUpdate(file, it) }
            val packets = exact.values.count { it == UPDATE_PACKET } to exact.values.count { it == UPDATE_PACKET_BRIDGE }
            val others = data.filter { exact[it] == null || packets.first != packets.second && exact[it] in setOf(UPDATE_PACKET, UPDATE_PACKET_BRIDGE) }
            if (others.isNotEmpty()) throw Unproven("${owner.nameAsString} extends the linked library class $type, whose 26.1.2 bytecode (${jar.fileName}) declares " +
                others.joinToString { it.name + it.descriptor } + ", which may write, read or feed its holder's data" +
                if (others.any { it.name in setOf("getUpdateTag", "getUpdatePacket") }) " (an update tag or packet passes only as exactly `return this.saveWithoutMetadata(registries)` " +
                    "or `return ClientboundBlockEntityDataPacket.create(this)` with its synthetic bridge delegating to it)" else "")
            exact.values.filterNotNull().filter { it.startsWith(UPDATE_TAG_OWNER) }.forEach { updateTags += type to it.removePrefix(UPDATE_TAG_OWNER) }
            evidence += if (data.isEmpty()) "$type (${jar.fileName}) declares none of ${LIBRARY_DATA_METHODS.size} save, load, update tag/packet and component methods in its 26.1.2 bytecode"
                else "$type (${jar.fileName}) declares only " + data.joinToString { it.name + it.descriptor } + " of those methods, in exactly the vanilla update " +
                    "shape: " + UPDATE_EVIDENCE
            type = file.superclass ?: throw Unproven("the linked library class $type has no superclass")
        }
        if (updateTags.isNotEmpty()) {
            // `this.saveWithoutMetadata(registries)` must resolve to the final BlockEntity#saveWithoutMetadata(Provider), whose
            // `this.saveWithoutMetadata(ValueOutput)` call no class of the holder's chain may override (BlockEntity.java:144-158).
            if (type !in NO_SAVE_WITHOUT_METADATA) throw Unproven("${owner.nameAsString} extends linked library classes whose update tag saves through " +
                "saveWithoutMetadata, and their platform superclass $type is not one whose 26.1.2 chain up to BlockEntity is evidenced to declare no saveWithoutMetadata")
            for ((declaring, methodOwner) in updateTags) {
                val above = walked.drop(walked.indexOf(declaring))
                if (methodOwner !in above && methodOwner !in NO_SAVE_WITHOUT_METADATA) throw Unproven("the 26.1.2 bytecode of $declaring#getUpdateTag calls " +
                    "saveWithoutMetadata on $methodOwner, which is not $declaring, one of its superclasses or a platform class evidenced to resolve it to BlockEntity's")
            }
            projectChain.firstOrNull { declaration -> declaration.methods.any { it.nameAsString == "saveWithoutMetadata" } }?.let {
                throw Unproven("${it.nameAsString} declares saveWithoutMetadata, which the linked library update tag of ${owner.nameAsString} would call")
            }
            evidence += "saveWithoutMetadata resolves to the final 26.1.2 BlockEntity#saveWithoutMetadata(Provider) = saveAdditional plus \"components\" " +
                "(BlockEntity.java:144-158): no project or library class from ${owner.nameAsString} up to $type declares saveWithoutMetadata, and " +
                NO_SAVE_WITHOUT_METADATA.getValue(type)
        }
        return type to (if (evidence.isEmpty()) "" else "the linked library ancestors of ${owner.nameAsString} are transparent: ${evidence.joinToString("; ")}; ")
    }

    /**
     * Which vanilla update method [method] of library class [file] is, in exactly its javac shape, or null:
     * `getUpdateTag(Provider)` = `aload_0; aload_1; invokevirtual saveWithoutMetadata(Provider)CompoundTag; areturn`
     * ([UPDATE_TAG_OWNER] + the methodref's class, which the caller checks), `getUpdatePacket()` covariantly returning
     * ClientboundBlockEntityDataPacket = `aload_0; invokestatic ClientboundBlockEntityDataPacket.create(BlockEntity); areturn`
     * ([UPDATE_PACKET]), and its synthetic bridge returning Packet = `aload_0; invokevirtual <file>.getUpdatePacket()` of that
     * covariant method; `areturn` ([UPDATE_PACKET_BRIDGE]). No exception table, no other instruction.
     */
    private fun exactUpdate(file: javassist.bytecode.ClassFile, method: javassist.bytecode.MethodInfo): String? {
        val code = method.codeAttribute ?: return null
        if (code.exceptionTable.size() != 0) return null
        val bytes = code.code
        val pool = file.constPool
        fun op(index: Int) = bytes[index].toInt() and 0xff
        fun ref(index: Int): Triple<String, String, String>? {
            val entry = (op(index) shl 8) or op(index + 1)
            if (pool.getTag(entry) != javassist.bytecode.ConstPool.CONST_Methodref) return null
            return Triple(pool.getMethodrefClassName(entry), pool.getMethodrefName(entry), pool.getMethodrefType(entry))
        }
        val flags = method.accessFlags
        if (flags and (javassist.bytecode.AccessFlag.ABSTRACT or javassist.bytecode.AccessFlag.NATIVE) != 0) return null
        val bridge = flags and javassist.bytecode.AccessFlag.BRIDGE != 0 && flags and javassist.bytecode.AccessFlag.SYNTHETIC != 0
        return when {
            method.name == "getUpdateTag" && method.descriptor == "(Lnet/minecraft/core/HolderLookup\$Provider;)Lnet/minecraft/nbt/CompoundTag;" && !bridge &&
                bytes.size == 6 && op(0) == 0x2a && op(1) == 0x2b && op(2) == 0xb6 && op(5) == 0xb0 ->
                ref(3)?.takeIf { it.second == "saveWithoutMetadata" && it.third == "(Lnet/minecraft/core/HolderLookup\$Provider;)Lnet/minecraft/nbt/CompoundTag;" }
                    ?.let { UPDATE_TAG_OWNER + it.first }
            method.name == "getUpdatePacket" && method.descriptor == "()$DATA_PACKET" && !bridge && bytes.size == 5 && op(0) == 0x2a && op(1) == 0xb8 && op(4) == 0xb0 ->
                UPDATE_PACKET.takeIf { ref(2) == Triple(DATA_PACKET.removePrefix("L").removeSuffix(";").replace('/', '.'), "create",
                    "(Lnet/minecraft/world/level/block/entity/BlockEntity;)$DATA_PACKET") }
            method.name == "getUpdatePacket" && method.descriptor == "()Lnet/minecraft/network/protocol/Packet;" && bridge && bytes.size == 5 &&
                op(0) == 0x2a && op(1) == 0xb6 && op(4) == 0xb0 -> UPDATE_PACKET_BRIDGE.takeIf { ref(2) == Triple(file.name, "getUpdatePacket", "()$DATA_PACKET") }
            else -> null
        }
    }

    // ------------------------------------------------------------------------------------------------------------- writers

    /**
     * Every project write of the last constant key on the read path stores the read's shape through a marking writer. The
     * steps after that key may only be one list index (a list of items) or one variable key (a compound of items).
     */
    private fun writers(path: List<Step>, implied: String?, shape: Shape, types: TypeSolver, required: Boolean = true,
                        holder: ClassOrInterfaceDeclaration? = null): String {
        val full = path + listOfNotNull(implied?.let { Step.Key(it) })
        val last = full.indexOfLast { it is Step.Key }
        if (last < 0) throw Unproven("its path ${full.joinToString("")} names no constant key a project writer could be matched by")
        val keyStep = full[last] as Step.Key
        val key = keyStep.name
        val suffix = full.drop(last + 1)
        val expected = when {
            suffix.isEmpty() -> when (shape) { Shape.ITEM -> Value.ITEM; Shape.ITEM_LIST -> Value.LIST; Shape.HANDLER -> Value.HANDLER; Shape.FLUID -> Value.FLUID }
            suffix == listOf(Step.Index) && shape == Shape.ITEM -> Value.LIST
            suffix == listOf(Step.Index) && shape == Shape.FLUID -> Value.FLUID_LIST
            suffix == listOf(Step.Index, Step.AttachedItem) && shape == Shape.ITEM -> Value.ATTACHED_LIST
            suffix == listOf(Step.AnyKey) && shape == Shape.ITEM -> Value.MAP
            else -> throw Unproven("its path ${full.joinToString("")} reads below \"$key\" more than one level")
        }
        // A fluid key whose writes store what was read from the same key of the same holder: those values are, by induction
        // over the writes, what this check proves the key's other writes store (lead decision, data round 6).
        val writing = "${holder?.fullyQualifiedName?.orElse(null)}|${pathIdentity(full.drop(last))}"
        if (expected == Value.FLUID && writing in this.writing) return "the value read back from \"$key\" of the same holder (its earlier writes)"
        val sites = mutableListOf<String>()
        if (expected == Value.FLUID) this.writing += writing
        try {
            for (call in calls["put"].orEmpty()) {
                if (call.arguments.size != 2 || constant(call.getArgument(0)) != key) continue
                // The same key in another, unrelated holder's own writer is not this holder's data.
                if (holder != null && otherHolder(call, holder, types)) continue
                val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    ?: throw Unproven("the write `$call` of \"$key\" does not resolve")
                if (owner != COMPOUND) continue
                // 1.21.1 getCompound checks tag id 10; 26.1.2 getCompoundOrEmpty checks the same kind.
                // A known ListTag under that key is observed as an empty compound in both versions.
                if (keyStep.compoundOnly && runCatching { Neo2612Resolution.type(call.getArgument(1), types).describe() }
                        .getOrNull() == "net.minecraft.nbt.ListTag") continue
                if (expected == Value.FLUID) {
                    sites += "`$call`" + where(call) + fluidValue(call.getArgument(1), types, "the project writes \"$key\" by `$call`" + where(call))
                    continue
                }
                if (expected == Value.LIST && carriedDeployerInventory(call, holder)) {
                    sites += "the same deployer inventory read earlier, carried forward unchanged by `$call`" + where(call)
                    continue
                }
                if (!marks(call.getArgument(1), expected, types)) throw Unproven("the project also writes \"$key\" without the item data marker: `$call`" + where(call))
                sites += "`$call`" + where(call)
            }
        } finally {
            if (expected == Value.FLUID) this.writing -= writing
        }
        if (expected == Value.FLUID) {
            if (sites.isEmpty() && !required) return "no project writer stores \"$key\""
            if (sites.isEmpty()) throw Unproven("no project writer stores \"$key\", so its data is not the project's own")
            return "every project write of \"$key\" stores a fluid compound the port saves marked, or 1.21.1 data: ${sites.distinct().joinToString(", ")}"
        }
        if (key == "Items") for (call in calls["saveAllItems"].orEmpty()) {
            if (runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() != CONTAINER_HELPER) continue
            if (expected != Value.LIST) throw Unproven("ContainerHelper#saveAllItems writes a list of items under \"Items\" where the read expects ${expected.name.lowercase()}: `$call`" + where(call))
            sites += "`$call`" + where(call)
        }
        // Block entity data of the project's own types holds no such key unless a project writer stores it.
        if (sites.isEmpty() && !required) return "no project writer stores \"$key\""
        if (sites.isEmpty()) throw Unproven("no project writer stores \"$key\", so its data is not the project's own")
        return "every project write of \"$key\" marks its items: ${sites.distinct().joinToString(", ")}"
    }

    private enum class Value { ITEM, LIST, ATTACHED_LIST, MAP, HANDLER, FLUID, FLUID_LIST }

    /** An unloaded deployer block entity saves the same Inventory list it read until initialized. */
    private fun carriedDeployerInventory(call: MethodCallExpr, holder: ClassOrInterfaceDeclaration?): Boolean {
        if (holder == null || constant(call.getArgument(0)) != "Inventory" ||
            (call.getArgument(1) as? NameExpr)?.nameAsString != "deferredInventoryList") return false
        val writer = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        return writer === holder
    }

    /**
     * Old saves can store the handler directly on the block entity, while the
     * current writer stores a nested handler. Only the root list "Items" feeds
     * the legacy stack parser. Prove the nested path separately as usual.
     */
    private fun rootHandlerFallback(paths: List<Trace>, types: TypeSolver): Proof? {
        val direct = paths.singleOrNull { it.path.isEmpty() } ?: return null
        val parameter = direct.root as? Root.Param ?: return null
        val reader = parameter.method as? MethodDeclaration ?: return null
        if (paths.size != 2 || parameter.index != 0 || parameter.receiver != null ||
            reader.nameAsString != "loadAdditional" || reader.isStatic) return null
        val other = paths.single { it !== direct }
        val key = other.path.singleOrNull() as? Step.Key ?: return null
        if (other.root != parameter || !key.compoundOnly || key.name == "Items") return null
        val holder = reader.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (runCatching { reader.parameters.map { it.type.resolve().describe() } }.getOrNull() != listOf(COMPOUND, PROVIDER) ||
            !runCatching { isA(holder.resolve(), BLOCK_ENTITY) }.getOrDefault(false)) return null
        val writer = writerMethod(holder, "saveAdditional") ?: return null
        if (writer.parameters.size != 2) return null
        val output = writer.getParameter(0)
        var nested = false
        for (use in writer.findAll(NameExpr::class.java).filter { it.nameAsString == output.nameAsString }) {
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if (call.scope.orElse(null) is SuperExpr && call.nameAsString == "saveAdditional" &&
                call.arguments.firstOrNull() === use) continue
            if (call.scope.orElse(null) !== use || !call.nameAsString.startsWith("put") || call.arguments.size != 2) return null
            val name = constant(call.getArgument(0)) ?: return null
            if (name == key.name && boundMethod(call, "put", 2, COMPOUND, types) &&
                marks(call.getArgument(1), Value.HANDLER, types)) nested = true
        }
        if (!nested) return null
        val vanilla = superclassKeys(holder, "saveAdditional", emptyList(), "Items")
        val project = writers(emptyList(), "Items", Shape.ITEM_LIST, types, required = false, holder = holder)
        return Proof(Mode.LEGACY, "root handler fallback before the nested \"${key.name}\" writer; $vanilla; $project")
    }

    private fun readsRecipesSection(read: MethodCallExpr, compound: Expression): Boolean {
        if (read.nameAsString != "deserializeNBT") return false
        val call = when (compound) {
            is MethodCallExpr -> compound
            is NameExpr -> read.findAncestor(MethodDeclaration::class.java).orElse(null)
                ?.findAll(VariableDeclarator::class.java)
                ?.singleOrNull { it.nameAsString == compound.nameAsString }
                ?.initializer?.orElse(null) as? MethodCallExpr ?: return false
            else -> return false
        }
        if (call.nameAsString != "getCompound") return false
        val owner = read.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val hasRecipesList = owner.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "getList" && constant(it.getArgument(0)) == "Recipes"
        }
        val writesRecipes = owner.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "put" && it.arguments.size == 2 && constant(it.getArgument(0)) == "Recipes"
        }
        return hasRecipesList && writesRecipes
    }

    /** Whether [put] writes into the compound of a persistence writer of a class unrelated to [holder]. */
    private fun otherHolder(put: MethodCallExpr, holder: ClassOrInterfaceDeclaration, types: TypeSolver): Boolean {
        // The write is in a block entity, entity, saved data or serializable class unrelated to the holder, into a compound
        // that class's own persistence writer (or a private helper of the class) receives, or that the class creates.
        val writer = put.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.takeIf { !it.isInterface } ?: return false
        val writerType = runCatching { writer.resolve() }.getOrNull() ?: return false
        val holderType = runCatching { holder.resolve() }.getOrNull() ?: return false
        if (writerType.qualifiedName == holderType.qualifiedName || isA(writerType, holderType.qualifiedName) || isA(holderType, writerType.qualifiedName)) return false
        // ItemStack CUSTOM_DATA copies written inside getCloneItemStack never become a block-entity tag.
        if (isA(holderType, BLOCK_ENTITY) &&
            put.findAncestor(MethodDeclaration::class.java).orElse(null)?.nameAsString == "getCloneItemStack" &&
            isA(writerType, "net.minecraft.world.level.block.Block")) return true
        // DepotBehaviour writes TransportedItemStack payloads under HeldItem, disjoint from block entities writing direct ItemStacks under HeldItem.
        if (isA(holderType, BLOCK_ENTITY) && writerType.name.contains("DepotBehaviour") &&
            constant(put.getArgument(0)) == "HeldItem" &&
            !holder.fields.any { f -> f.elementType.toString().contains("DepotBehaviour") }) return true
        // Ponder applies a scene's callback only to the block entity types selected by its class argument.
        val callback = put.findAncestor(LambdaExpr::class.java).orElse(null)
        val sceneWrite = callback?.parentNode?.orElse(null) as? MethodCallExpr
        if (sceneWrite?.nameAsString == "modifyBlockEntityNBT" && sceneWrite.arguments.size == 3 &&
            sceneWrite.getArgument(2) === callback &&
            (put.scope.orElse(null) as? NameExpr)?.let { declaration(it) } === callback.parameters.singleOrNull()) {
            val selected = (sceneWrite.getArgument(1) as? ClassExpr)?.type?.let { type ->
                runCatching { type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
            }
            val sceneOwner = runCatching { Neo2612Resolution.method(sceneWrite, types).declaringType().qualifiedName }.getOrNull()
            if (selected != null && sceneOwner?.startsWith("net.createmod.ponder.") == true &&
                !isA(selected, holderType.qualifiedName) && !isA(holderType, selected.qualifiedName)) return true
        }
        if (listOf(BLOCK_ENTITY, ENTITY, SAVED_DATA, SERIALIZABLE).none { isA(writerType, it) }) return false
        val receiver = put.scope.orElse(null) as? NameExpr ?: return false
        val declaration = declaration(receiver) ?: return false
        val method = declaration.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) !== writer) return false
        return when (declaration) {
            is Parameter -> method.nameAsString in WRITERS || method.isPrivate ||
                isA(writerType, BLOCK_ENTITY) && forwardedBlockWriter(method, declaration, writerType, types)
            is VariableDeclarator -> declaration.parentNode.orElse(null) !is FieldDeclaration
            else -> false
        }
    }

    /**
     * A custom block entity writer can receive its own save/update compound through virtual calls from
     * saveAdditional or writeClient. Establish that route before excluding a sibling's identically named key.
     */
    private fun forwardedBlockWriter(method: MethodDeclaration, tag: Parameter, holder: ResolvedReferenceTypeDeclaration,
                                     types: TypeSolver): Boolean {
        if (method.parameters.firstOrNull() !== tag || method.nameAsString != "write") return false
        if (method in provenBlockWriters) return true
        val target = runCatching { method.resolve() }.getOrNull() ?: return false
        if (target.isStatic ||
            (0 until target.numberOfParams).map { target.getParam(it).type.describe() } != listOf(COMPOUND, "boolean", PROVIDER) ||
            writerReferenced(target, types)) return false
        if (method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.let(::declaration) === tag }) return false

        val related = calls[method.nameAsString].orEmpty().filter { it.arguments.size == method.parameters.size }
        var hasOwnerEntry = false
        for (call in related) {
            val resolved = sourceCall(call, types)
            if (resolved == null) {
                val scope = call.scope.orElse(null)
                val scopedOwner = runCatching {
                    if (usesThis(scope)) call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().resolve()
                    else Neo2612Resolution.type(scope ?: return false, types).asReferenceType().typeDeclaration.orElseThrow()
                }.getOrNull() ?: return false
                if (scopedOwner.isClass && !isA(scopedOwner, holder.qualifiedName) && !isA(holder, scopedOwner.qualifiedName)) continue
                return false
            }
            if (!dispatches(resolved, target, call.scope.orElse(null)) || !receiverCanReach(call, resolved, holder.qualifiedName, types)) continue
            val caller = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
            val input = call.getArgument(0) as? NameExpr ?: return false
            val parameter = declaration(input) as? Parameter ?: return false
            val scope = call.scope.orElse(null)
            if (scope is SuperExpr && scope.typeName.isEmpty) {
                val source = runCatching { caller.resolve() }.getOrNull() ?: return false
                val subclass = source.declaringType()
                if (caller.nameAsString != method.nameAsString || subclass.qualifiedName == holder.qualifiedName ||
                    !isA(subclass, holder.qualifiedName) || caller.parameters.size != 3 ||
                    call.arguments.zip(caller.parameters).any { (value, formal) -> (value as? NameExpr)?.let(::declaration) !== formal } ||
                    !forwardedBlockWriter(caller, parameter, subclass, types)) return false
                hasOwnerEntry = true
                continue
            }
            val selector = call.getArgument(1) as? BooleanLiteralExpr ?: return false
            if (!usesThis(scope) || scope is SuperExpr || caller.isStatic ||
                !caller.isFinal || caller.parameters.firstOrNull() !== parameter ||
                caller.parameters.size != 2 || caller.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.let(::declaration) === parameter }) return false
            val origin = runCatching { caller.resolve() }.getOrNull() ?: return false
            val owner = origin.declaringType()
            if (!isA(holder, owner.qualifiedName) || (0 until origin.numberOfParams).map { origin.getParam(it).type.describe() } != listOf(COMPOUND, PROVIDER)) return false
            when {
                caller.nameAsString == "saveAdditional" && !selector.value && platformOverride(origin) == "$BLOCK_ENTITY#saveAdditional" &&
                    !manuallyInvokedSaveWriter(origin, types) -> Unit
                caller.nameAsString == "writeClient" && selector.value && freshUpdateWriter(caller, origin, types) -> Unit
                else -> return false
            }
            hasOwnerEntry = true
        }
        if (hasOwnerEntry) provenBlockWriters += method
        return hasOwnerEntry
    }

    /** A freshly built id/count pair already fits the target item codec when the id comes from its item registry. */
    private fun freshItemCompound(compound: Expression, read: Node, types: TypeSolver): Proof? {
        val local = (compound as? NameExpr)?.let(::declaration) as? VariableDeclarator ?: return null
        val localDeclaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        if (localDeclaration.variables.size != 1) return null
        val fresh = local.initializer.orElse(null) as? ObjectCreationExpr ?: return null
        if (!fresh.arguments.isEmpty() || fresh.anonymousClassBody.isPresent ||
            runCatching { fresh.resolve().declaringType().qualifiedName }.getOrNull() != COMPOUND) return null
        val initial = localDeclaration.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val block = initial.parentNode.orElse(null) as? BlockStmt ?: return null
        val statement = read.findAncestor(com.github.javaparser.ast.stmt.Statement::class.java).orElse(null) ?: return null
        val index = block.statements.indexOfFirst { it === initial }
        if (index < 0 || block.statements.getOrNull(index + 3) !== statement) return null
        val writes = block.statements.subList(index + 1, index + 3).map {
            val call = (it as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            val scope = call.scope.orElse(null) as? NameExpr ?: return null
            if (declaration(scope) !== local || call.arguments.size != 2) return null
            call
        }
        val putId = writes.singleOrNull {
            boundMethod(it, "putString", 2, COMPOUND, types) && (it.getArgument(0) as? StringLiteralExpr)?.asString() == "id"
        } ?: return null
        val putCount = writes.singleOrNull {
            boundMethod(it, "putInt", 2, COMPOUND, types) && (it.getArgument(0) as? StringLiteralExpr)?.asString() == "count"
        } ?: return null
        val count = putCount.getArgument(1) as? IntegerLiteralExpr ?: return null
        if (runCatching { count.asNumber().toLong() }.getOrNull() != 1L) return null
        val asText = putId.getArgument(1) as? MethodCallExpr ?: return null
        if (asText.nameAsString != "toString" || asText.arguments.isNotEmpty()) return null
        val key = asText.scope.orElse(null) as? MethodCallExpr ?: return null
        val registry = key.scope.orElse(null) ?: return null
        if (key.nameAsString != "getKey" || key.arguments.size != 1 ||
            constantField(registry) != "net.minecraft.core.registries.BuiltInRegistries.ITEM" ||
            sourceCall(key, types)?.returnType?.describe() != "net.minecraft.resources.ResourceLocation") return null
        if ((writes.flatMap { it.arguments } + statement).any { node ->
                node.findAll(NameExpr::class.java).any { it !== compound && declaration(it) === local }
            }) return null
        return Proof(Mode.CURRENT, "a new compound has only the native item registry id and a literal unit count")
    }

    /** Every source override supplies a literal key used by both sides of the same block-entity save contract. */
    private fun pairedItemKey(compound: Expression, read: Node, types: TypeSolver): Proof? {
        val load = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (load.nameAsString != "loadAdditional" || load.parameters.size != 2 || load.isStatic) return null
        val holder = load.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        val holderType = holder.fullyQualifiedName.orElse(null) ?: return null
        if (runCatching { isA(holder.resolve(), BLOCK_ENTITY) }.getOrDefault(false).not()) return null
        val get = compound as? MethodCallExpr ?: return null
        if (!boundMethod(get, "getCompound", 1, COMPOUND, types) ||
            (get.scope.orElse(null) as? NameExpr)?.let(::declaration) !== load.getParameter(0)) return null
        val keyArg = get.getArgument(0)
        if (keyArg is BinaryExpr && keyArg.operator == BinaryExpr.Operator.PLUS) {
            val prefix = (keyArg.left as? StringLiteralExpr)?.asString()?.takeIf { it.isNotEmpty() }
            if (prefix != null) return pairedPrefixItemKey(holder, holderType, prefix, types)
        }
        val key = keyArg as? MethodCallExpr ?: return null
        if (!key.arguments.isEmpty() || !usesThis(key.scope.orElse(null)) || key.scope.orElse(null) is SuperExpr) return null
        val method = sourceCall(key, types) ?: return null
        if (method.declaringType().qualifiedName != holderType || method.isStatic ||
            method.returnType.describe() != "java.lang.String") return null

        val descendants = classesByName.values.filter { it !== holder &&
            runCatching { isA(it.resolve(), holderType) }.getOrDefault(false) }
        val variants = (listOf(holder) + descendants).flatMap { it.getMethodsByName(method.name) }
            .filter { it.parameters.isEmpty() }
        val keys = variants.mapTo(mutableSetOf()) { variant ->
            if (variant.isStatic) return null
            val statement = variant.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
            (statement.expression.orElse(null) as? StringLiteralExpr)?.asString() ?: return null
        }
        if (keys.isEmpty() || (listOf(holder) + descendants).any { type ->
                val (platform, _) = platformSuperclass(type)
                val existing = VANILLA_ITEM_KEYS[platform] ?: return null
                keys.any { it in existing }
            }) return null

        fun validWriter(writer: MethodDeclaration, base: Boolean): Boolean {
            if (writer.parameters.size != 2 || writer.isStatic) return false
            if (writer.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() } != listOf(COMPOUND, PROVIDER)) return false
            val tag = writer.getParameter(0)
            val refs = writer.findAll(NameExpr::class.java).filter { declaration(it) === tag }
            var delegations = 0
            var paired = false
            for (ref in refs) {
                val call = ref.parentNode.orElse(null) as? MethodCallExpr ?: return false
                if (call.scope.orElse(null) is SuperExpr && call.nameAsString == "saveAdditional" &&
                    call.arguments.size == 2 && call.getArgument(0) === ref) {
                    val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
                    if (writer.body.orElseThrow().statements.none { it === statement }) return false
                    delegations++
                    continue
                }
                if (call.scope.orElse(null) !== ref || call.arguments.size != 2 ||
                    !call.nameAsString.startsWith("put") || sourceCall(call, types)?.declaringType()?.qualifiedName != COMPOUND) return false
                val selector = call.getArgument(0)
                if (base && call.nameAsString == "put" && selector is MethodCallExpr && usesThis(selector.scope.orElse(null)) &&
                    sourceCall(selector, types)?.qualifiedSignature == method.qualifiedSignature &&
                    item(call.getArgument(1), types)) {
                    paired = true
                } else if (constant(selector)?.let { it !in keys } != true) return false
            }
            return delegations == 1 && (!base || paired)
        }
        val writer = writerMethod(holder, "saveAdditional") ?: return null
        if (!validWriter(writer, true) || descendants.any { type ->
                type.getMethodsByName("saveAdditional").any { !validWriter(it, false) }
            }) return null
        return Proof(Mode.LEGACY, "the same source key selector pairs the item read and save at ${keys.sorted().joinToString()}")
    }

    /** A literal key prefix (`"Prefix" + i`) whose only block-entity writes under that prefix are ItemStack#save compounds. */
    private fun pairedPrefixItemKey(
        holder: ClassOrInterfaceDeclaration,
        holderType: String,
        prefix: String,
        types: TypeSolver
    ): Proof? {
        val descendants = classesByName.values.filter {
            it !== holder && runCatching { isA(it.resolve(), holderType) }.getOrDefault(false)
        }
        if ((listOf(holder) + descendants).any { type ->
                val (platform, _) = platformSuperclass(type)
                val existing = VANILLA_ITEM_KEYS[platform] ?: return null
                existing.any { it.startsWith(prefix) }
            }) return null
        fun matchesPrefix(expr: Expression): Boolean =
            expr is BinaryExpr && expr.operator == BinaryExpr.Operator.PLUS &&
                (expr.left as? StringLiteralExpr)?.asString() == prefix
        fun validWriter(writer: MethodDeclaration, base: Boolean): Boolean {
            if (writer.parameters.size != 2 || writer.isStatic) return false
            if (writer.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() } != listOf(COMPOUND, PROVIDER)) return false
            val tag = writer.getParameter(0)
            val refs = writer.findAll(NameExpr::class.java).filter { declaration(it) === tag }
            var delegations = 0
            var paired = false
            for (ref in refs) {
                val call = ref.parentNode.orElse(null) as? MethodCallExpr ?: return false
                if (call.scope.orElse(null) is SuperExpr && call.nameAsString == "saveAdditional" &&
                    call.arguments.size == 2 && call.getArgument(0) === ref) {
                    val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
                    if (writer.body.orElseThrow().statements.none { it === statement }) return false
                    delegations++
                    continue
                }
                if (call.scope.orElse(null) !== ref || call.arguments.size != 2 ||
                    !call.nameAsString.startsWith("put") || sourceCall(call, types)?.declaringType()?.qualifiedName != COMPOUND) return false
                val selector = call.getArgument(0)
                if (call.nameAsString == "put" && matchesPrefix(selector) && item(call.getArgument(1), types)) {
                    paired = true
                } else if (constant(selector)?.let { !it.startsWith(prefix) } != true) return false
            }
            return delegations == 1 && (!base || paired)
        }
        val writer = writerMethod(holder, "saveAdditional") ?: return null
        if (!validWriter(writer, true) || descendants.any { type ->
                type.getMethodsByName("saveAdditional").any { !validWriter(it, false) }
            }) return null
        return Proof(Mode.LEGACY, "the same literal key prefix \"$prefix\" pairs the item read and save")
    }

    private fun manuallyInvokedSaveWriter(target: ResolvedMethodDeclaration, types: TypeSolver): Boolean =
        writerReferenced(target, types) || calls[target.name].orEmpty().any { call ->
            if (call.arguments.size != target.numberOfParams) return@any false
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return@any true
            val scope = call.scope.orElse(null)
            if (!dispatches(resolved, target, scope) || !receiverCanReach(call, resolved, target.declaringType().qualifiedName, types)) return@any false
            val caller = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return@any true
            val tag = caller.parameters.firstOrNull() ?: return@any true
            !usesThis(scope) || scope is SuperExpr || caller.isStatic || caller.nameAsString != "writeClient" ||
                caller.parameters.size != 2 || (call.getArgument(0) as? NameExpr)?.let(::declaration) !== tag ||
                caller.body.orElse(null)?.statements?.firstOrNull().let { (it as? ExpressionStmt)?.expression !== call } ||
                !runCatching { freshUpdateWriter(caller, caller.resolve(), types) }.getOrDefault(false)
        }

    /** Observed client writer calls are either fresh update-tag writes or virtual dispatch to an override. */
    private fun freshUpdateWriter(method: MethodDeclaration, target: ResolvedMethodDeclaration, types: TypeSolver): Boolean {
        if (writerReferenced(target, types)) return false
        val owner = target.declaringType().qualifiedName
        val calls = calls[method.nameAsString].orEmpty().filter { it.arguments.size == method.parameters.size }.filter { call ->
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
            dispatches(resolved, target, call.scope.orElse(null)) && receiverCanReach(call, resolved, owner, types)
        }
        return calls.isNotEmpty() && calls.all { call ->
            val caller = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return@all false
            val fresh = call.getArgument(0) as? ObjectCreationExpr ?: return@all false
            usesThis(call.scope.orElse(null)) && call.scope.orElse(null) !is SuperExpr &&
                caller.nameAsString == "getUpdateTag" && caller.parameters.size == 1 &&
                call.parentNode.orElse(null) is com.github.javaparser.ast.stmt.ReturnStmt &&
                fresh.scope.isEmpty && fresh.arguments.isEmpty() && fresh.anonymousClassBody.isEmpty &&
                runCatching { fresh.type.resolve().describe() }.getOrNull() == COMPOUND &&
                runCatching { platformOverride(caller.resolve()) }.getOrNull() == "$BLOCK_ENTITY#getUpdateTag"
        }
    }

    private fun writerReferenced(target: ResolvedMethodDeclaration, types: TypeSolver): Boolean =
        references[target.name].orEmpty().any { reference ->
            val resolved = runCatching { reference.resolve() }.getOrNull()
            if (resolved != null) return@any dispatches(resolved, target, reference.scope)
            val owner = runCatching { Neo2612Resolution.referenceScopeWithErasure(reference.scope, types)
                ?.asReferenceType()?.typeDeclaration?.orElse(null) }.getOrNull() ?: return@any true
            val writer = target.declaringType()
            !owner.isClass || isA(owner, writer.qualifiedName) || isA(writer, owner.qualifiedName)
        }

    /** Whether [value] stores [expected] item data only through marking writers. */
    private fun marks(value: Expression, expected: Value, types: TypeSolver): Boolean = when (value) {
        is EnclosedExpr -> marks(value.inner, expected, types)
        is CastExpr -> marks(value.expression, expected, types)
        is MethodCallExpr -> when (expected) {
            Value.ITEM -> itemWriter(value, types)
            Value.LIST -> listWriter(value, types)
            Value.ATTACHED_LIST -> listWriter(value, types, attached = true)
            Value.FLUID_LIST -> fluidListWriter(value, types)
            Value.MAP, Value.FLUID -> false
            Value.HANDLER -> handlerWriter(value, types)
        }
        is NameExpr -> if (expected == Value.ITEM) item(value, types) else {
            val variable = declaration(value) as? VariableDeclarator
            variable != null && variable.parentNode.orElse(null) !is FieldDeclaration && !reassigned(variable) && variable.initializer.isPresent &&
                local(variable, expected, types)
        }
        else -> false
    }

    /**
     * [value] stores a fluid compound in the 1.21.1 format or the port's marked one (lead decision, data round 6, option a):
     * traced like a read's compound, every origin is the port's marked save (a FluidStack save the port's LegacyFluidNbt
     * writes, components included), an empty compound, proven 1.21.1 data or the key's own earlier value; " (evidence)" or "".
     */
    private fun fluidValue(value: Expression, types: TypeSolver, context: String): String {
        if (freshTankWrapper(value, types)) return " (the tank writer adds only a nested Fluid entry to the new compound, " +
            "which has no bare fluid id or amount in either SDK)"
        // A nested proof: no parameter cycle may close across it ([backEdge]).
        stack += null
        val proof = try {
            merge(trace(value, types, emptySet()).map { root(it, null, Shape.FLUID, types, 0) }, value)
        } catch (failure: Unproven) {
            throw Unproven("$context: ${failure.message}")
        } finally {
            stack.removeAt(stack.size - 1)
        }
        if (!proof.neutral && proof.mode != Mode.LEGACY) throw Unproven("$context, which stores ${proof.mode.name.lowercase()} fluid data: ${proof.evidence}")
        return if (proof.neutral) "" else " (${proof.evidence})"
    }

    private fun freshTankWrapper(value: Expression, types: TypeSolver): Boolean {
        val write = value as? MethodCallExpr ?: return false
        if (write.nameAsString != "writeToNBT" || write.arguments.size != 2) return false
        val tag = write.getArgument(1) as? ObjectCreationExpr ?: return false
        if (tag.arguments.isNotEmpty() || tag.anonymousClassBody.isPresent ||
            runCatching { tag.type.resolve().describe() }.getOrNull() != COMPOUND) return false
        return runCatching { Neo2612Resolution.method(write, types).declaringType().qualifiedName }.getOrNull() ==
            "net.neoforged.neoforge.fluids.capability.templates.FluidTank"
    }

    /** Catnip writes the encoded compound directly into each list slot; each fluid save receives its own marker. */
    private fun fluidListWriter(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (call.nameAsString != "writeCompoundList" || call.arguments.size != 2) return false
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        if (!method.isStatic || method.declaringType().qualifiedName != CATNIP_NBT_HELPER ||
            (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() } !=
                listOf("java.lang.Iterable", "java.util.function.Function")) return false
        val converter = call.getArgument(1) as? LambdaExpr ?: return false
        if (converter.parameters.size != 1) return false
        val expression = converter.expressionBody.orElse(null) ?: return false
        val unwrapped = (expression as? MethodCallExpr)?.takeIf { cast ->
            cast.nameAsString == "cast" && cast.arguments.size == 1 &&
                (cast.scope.orElse(null) as? ClassExpr)?.type?.let { runCatching { it.resolve().describe() }.getOrNull() } == COMPOUND
        }?.getArgument(0) ?: expression
        val save = generateSequence(unwrapped) { (it as? EnclosedExpr)?.inner ?: (it as? CastExpr)?.expression }.last()
            as? MethodCallExpr ?: return false
        return save.nameAsString in setOf("save", "saveOptional") &&
            runCatching { Neo2612Resolution.method(save, types).declaringType().qualifiedName }.getOrNull() == FLUID_STACK
    }

    /** Stack saves keep the marker through a concrete source return or through `CompoundTag.class.cast`. */
    private fun itemWriter(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (call.nameAsString in setOf("save", "saveOptional")) {
            return runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == ITEM_STACK
        }
        val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        val owner = resolved.declaringType().qualifiedName
        if (owner == "java.lang.Class" && call.nameAsString == "cast" && call.arguments.size == 1) {
            val literal = call.scope.orElse(null) as? ClassExpr ?: return false
            return runCatching { literal.type.resolve().describe() }.getOrNull() == COMPOUND && item(call.getArgument(0), types)
        }
        if (owner !in declared || resolved.returnType.describe() != COMPOUND) return false
        val method = runCatching { resolved.toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: return false
        if (!sourceImplementationStable(method)) return false
        val returned = method.body.orElse(null)?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt ?: return false
        val expression = returned.expression.orElse(null) ?: return false
        val save = generateSequence(expression) { (it as? EnclosedExpr)?.inner ?: (it as? CastExpr)?.expression }.last() as? MethodCallExpr ?: return false
        return save.nameAsString in setOf("save", "saveOptional") &&
            runCatching { Neo2612Resolution.method(save, types).declaringType().qualifiedName }.getOrNull() == ITEM_STACK
    }

    /** `inventory.save(list)` / `enderChest.createTag(registries)`: lists of slot items marked by LegacyEntityNbt. */
    private fun listWriter(call: MethodCallExpr, types: TypeSolver, attached: Boolean = false): Boolean {
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        val owner = method.declaringType().qualifiedName
        if (!attached && (owner == INVENTORY && call.nameAsString == "save" && call.arguments.size == 1 ||
            owner in setOf(ENDER_CHEST, "net.minecraft.world.SimpleContainer") &&
                call.nameAsString == "createTag" && method.numberOfParams == 1 && method.getParam(0).type.erasure().describe() == PROVIDER)) return true
        // Both 1.21.1 helpers put the result of the callback directly into the list. Only a proven stack save marks it.
        val parameters = (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() }
        val writer = owner == CATNIP_NBT_HELPER && method.isStatic && call.nameAsString == "writeCompoundList" &&
            parameters == listOf("java.lang.Iterable", "java.util.function.Function") ||
            owner == CATNIP_COUPLE && !method.isStatic && call.nameAsString == "serializeEach" &&
            parameters == listOf("java.util.function.Function")
        if (!writer) return false
        val callback = call.arguments.lastOrNull() as? LambdaExpr ?: return false
        val result = callback.expressionBody.orElse(null) ?: return false
        if (callback.parameters.size != 1) return false
        if (!attached) return item(result, types)
        // IntAttached#serializeNBT stores the result below Item in Catnip. Prove that the writer delegates that exact entry.
        if (owner != CATNIP_NBT_HELPER) return false
        val serialize = result as? MethodCallExpr ?: return false
        val entry = serialize.scope.orElse(null) as? NameExpr ?: return false
        val encode = serialize.arguments.singleOrNull() as? LambdaExpr ?: return false
        return serialize.nameAsString == "serializeNBT" && declaration(entry) === callback.parameters.single() &&
            runCatching { Neo2612Resolution.method(serialize, types).declaringType().qualifiedName }.getOrNull() == CATNIP_INT_ATTACHED &&
            encode.parameters.size == 1 && encode.expressionBody.map { item(it, types) }.orElse(false)
    }

    /**
     * A local list or compound created empty (or by a list writer) whose every use in its block adds marked items, is filled
     * by a list writer, is stored, or is only inspected.
     */
    private fun local(variable: VariableDeclarator, expected: Value, types: TypeSolver): Boolean {
        val initializer = variable.initializer.get()
        if (expected == Value.HANDLER) return initializer is MethodCallExpr && handlerWriter(initializer, types) && stored(variable)
        val fresh = initializer is ObjectCreationExpr && initializer.arguments.isEmpty() && initializer.type.nameAsString == (if (expected == Value.MAP) "CompoundTag" else "ListTag")
        if (!fresh && !(expected == Value.LIST && initializer is MethodCallExpr && listWriter(initializer, types))) return false
        val body = variable.findAncestor(BlockStmt::class.java).orElse(null) ?: return false
        return body.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString && declaration(it) === variable }.all { use ->
            val parent = use.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
            when {
                parent.scope.orElse(null) === use -> when (parent.nameAsString) {
                    // ListTag#add(tag), #add(index, tag), CollectionTag#addTag(index, tag).
                    "add", "addTag" -> expected == Value.LIST && parent.arguments.isNotEmpty() && item(parent.arguments.last(), types)
                    "put" -> expected == Value.MAP && parent.arguments.size == 2 && item(parent.getArgument(1), types)
                    "size", "isEmpty" -> true
                    else -> false
                }
                // Stored (`put(key, list)`) or filled by a list writer (`inventory.save(list)`).
                else -> parent.nameAsString == "put" && parent.arguments.size == 2 && parent.getArgument(1) === use ||
                    expected == Value.LIST && listWriter(parent, types)
            }
        }
    }

    /** Detects project classes implementing INBTSerializable that forward both serializeNBT and deserializeNBT to an ItemStackHandler. */
    private fun isDelegatingItemHandler(decl: ClassOrInterfaceDeclaration?, types: TypeSolver): Boolean {
        val fqn = decl?.fullyQualifiedName?.orElse(null) ?: return false
        return delegatingHandlers.getOrPut(fqn) { computeDelegatingItemHandler(decl, types) }
    }

    private fun computeDelegatingItemHandler(decl: ClassOrInterfaceDeclaration, types: TypeSolver): Boolean {
        val serializable = decl.implementedTypes.any { it.nameAsString == "INBTSerializable" } ||
            runCatching { isA(decl.resolve(), SERIALIZABLE) }.getOrDefault(false)
        if (!serializable) return false
        val ser = decl.getMethodsByName("serializeNBT").singleOrNull { !it.isStatic && it.parameters.size == 1 } ?: return false
        val deser = decl.getMethodsByName("deserializeNBT").singleOrNull { !it.isStatic && it.parameters.size == 2 } ?: return false
        val serRet = (ser.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: return false
        if (serRet.nameAsString != "serializeNBT" || serRet.arguments.size != 1) return false
        val serScope = serRet.scope.orElse(null) ?: return false
        val serType = Neo2612Resolution.referenceScopeWithErasure(serScope, types)?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
        if (serType.qualifiedName != HANDLER && serType.allAncestors.none { it.qualifiedName == HANDLER }) return false
        val deserExpr = (deser.body.orElse(null)?.statements?.singleOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
        if (deserExpr.nameAsString != "deserializeNBT" || deserExpr.arguments.size != 2) return false
        val deserScope = deserExpr.scope.orElse(null) ?: return false
        val deserType = Neo2612Resolution.referenceScopeWithErasure(deserScope, types)?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
        return deserType.qualifiedName == HANDLER || deserType.allAncestors.any { it.qualifiedName == HANDLER }
    }

    /** The journaled handler's save, optionally selected from an Optional with a fresh empty fallback. */
    private fun handlerWriter(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (call.arguments.size != 1) return false
        if (call.nameAsString == "serializeNBT") {
            val scope = call.scope.orElse(null) ?: return false
            val type = Neo2612Resolution.referenceScopeWithErasure(scope, types)?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
            if (type.qualifiedName == HANDLER || type.allAncestors.any { it.qualifiedName == HANDLER }) return true
            return (sequenceOf(type.qualifiedName) + type.allAncestors.asSequence().map { it.qualifiedName })
                .any { qn -> classesByName[qn]?.let { isDelegatingItemHandler(it, types) } == true }
        }
        if (call.nameAsString != "orElse") return false
        val empty = call.getArgument(0) as? ObjectCreationExpr ?: return false
        if (empty.arguments.isNotEmpty() || empty.anonymousClassBody.isPresent ||
            runCatching { empty.type.resolve().describe() }.getOrNull() != COMPOUND) return false
        val map = call.scope.orElse(null) as? MethodCallExpr ?: return false
        val target = map.scope.orElse(null) ?: return false
        if (map.nameAsString != "map" || Neo2612Resolution.erased(target, types)?.qualifiedName != "java.util.Optional") return false
        val mapper = map.arguments.singleOrNull() as? LambdaExpr ?: return false
        val written = mapper.expressionBody.orElse(null) as? MethodCallExpr ?: return false
        return mapper.parameters.size == 1 && handlerWriter(written, types)
    }

    /** Every use of [variable] in its block stores it (`put(key, variable)`). */
    private fun stored(variable: VariableDeclarator): Boolean {
        val body = variable.findAncestor(BlockStmt::class.java).orElse(null) ?: return false
        return body.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString && declaration(it) === variable }.all { use ->
            (use.parentNode.orElse(null) as? MethodCallExpr)?.let { it.nameAsString == "put" && it.arguments.size == 2 && it.getArgument(1) === use } == true
        }
    }

    /** A marked item compound: an item writer, a local directly initialized from one, or a local filled via `stack.save(registries, entry)`. */
    private fun item(value: Expression, types: TypeSolver): Boolean = when (value) {
        is EnclosedExpr -> item(value.inner, types)
        is CastExpr -> item(value.expression, types)
        is MethodCallExpr -> itemWriter(value, types)
        is NameExpr -> (declaration(value) as? VariableDeclarator)?.let { variable ->
            val body = variable.findAncestor(BlockStmt::class.java).orElse(null)
            if (body == null || reassigned(variable)) return@let false
            val directMarked = variable.initializer.map { item(it, types) }.orElse(false) &&
                body.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString && declaration(it) === variable }.all { use ->
                    use === value || when (val parent = use.parentNode.orElse(null)) {
                        is MethodCallExpr -> parent.scope.orElse(null) !== use || parent.nameAsString !in setOf("remove", "clear", "merge")
                        else -> true
                    }
                }
            directMarked || (variable.initializer.map { it is ObjectCreationExpr && it.arguments.isEmpty() }.orElse(false) &&
                body.findAll(MethodCallExpr::class.java).any { it.nameAsString == "save" && it.arguments.size == 2 && (it.getArgument(1) as? NameExpr)?.nameAsString == variable.nameAsString && itemWriter(it, types) })
        } ?: false
        else -> false
    }

    // ------------------------------------------------------------------------------------------------------------- support

    /** A constant string: a literal, a concatenation of constants, or a `static final` field initialised with one. */
    private fun constant(expression: Expression, depth: Int = 0): String? = when {
        depth > 4 -> null
        expression is StringLiteralExpr -> expression.asString()
        expression is EnclosedExpr -> constant(expression.inner, depth + 1)
        expression is BinaryExpr && expression.operator == BinaryExpr.Operator.PLUS ->
            constant(expression.left, depth + 1)?.let { left -> constant(expression.right, depth + 1)?.let { left + it } }
        expression is NameExpr || expression is FieldAccessExpr -> runCatching {
            val field = (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
            // A source field resolves to its FieldDeclaration (or declarator); a platform field to its evidenced value.
            val variable = when (val node = field.toAst().orElse(null)) {
                is VariableDeclarator -> node
                is FieldDeclaration -> node.variables.firstOrNull { it.nameAsString == field.name }
                else -> null
            }
            val declaration = variable?.parentNode?.orElse(null) as? FieldDeclaration
            if (declaration != null && declaration.isStatic && declaration.isFinal) variable.initializer.orElse(null)?.let { constant(it, depth + 1) }
            else if (variable == null && field.isField) PLATFORM_CONSTANTS["${field.asField().declaringType().qualifiedName}.${field.name}"] else null
        }.getOrNull()
        else -> null
    }

    private fun constantField(expression: Expression): String? = runCatching {
        val field = (expression as com.github.javaparser.resolution.Resolvable<*>).resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
        if (field.isField) "${field.asField().declaringType().qualifiedName}.${field.name}" else null
    }.getOrNull()

    private fun where(node: Node): String {
        val unit = node.findCompilationUnit().orElse(null) ?: return ""
        val file = unit.storage.map { it.path.fileName.toString() }.orElseGet { unit.types.firstOrNull { it.isAncestorOf(node) }?.nameAsString?.let { "$it.java" } ?: "?" }
        return " ($file:${node.begin.map { it.line }.orElse(0)})"
    }

    private fun site(project: Path, unit: CompilationUnit, node: Node): String {
        val file = unit.storage.map { runCatching { project.relativize(it.path) }.getOrDefault(it.path).toString().replace('\\', '/') }
            .orElseGet { unit.types.firstOrNull { it.isAncestorOf(node) }?.fullyQualifiedName?.orElse(null) ?: "?" }
        return "`$file:${node.begin.map { it.line }.orElse(0)}` `${node.toString().replace(Regex("\\s+"), " ")}`"
    }

    private fun subtype(type: String, of: String): Boolean {
        val declaration = classesByName[type] ?: return false
        val ancestors = classAncestors.getOrPut(type) {
            runCatching { declaration.resolve().allAncestors.map { it.qualifiedName }.toSet() }
        }
        return ancestors.fold(onSuccess = { of in it }, onFailure = { true })
    }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    private fun platform(name: String) = name.startsWith("net.minecraft.") || name.startsWith("net.neoforged.") || name.startsWith("com.mojang.")

    companion object {
        private const val CATNIP_NBT_HELPER = "net.createmod.catnip.nbt.NBTHelper"
        private const val CATNIP_COUPLE = "net.createmod.catnip.data.Couple"
        private const val CATNIP_INT_ATTACHED = "net.createmod.catnip.data.IntAttached"
        private const val SECTION = "26.1.2 item data provenance"
        private const val CHANGED = "26.1.2 changed the item stack format (data fixes 4054-4773); the port fixes unmarked 1.21.1 item compounds only where they are proven 1.21.1 or port data"
        private const val FLUID_SECTION = "26.1.2 fluid data provenance"
        private const val FLUID_CHANGED = "26.1.2 removed FluidStack#parse, #parseOptional, #save and #saveOptional and changed the data component format " +
            "(data fixes 4055-4649 on DATA_COMPONENTS); vanilla fixes no fluid stack inside mod data, so the port upgrades the components of an unmarked " +
            "fluid compound from 1.21.1 only where the read is proven to take 1.21.1 or port data (lead decision, data round 6)"
        const val FLUID_STACK = "net.neoforged.neoforge.fluids.FluidStack"
        private const val FRIENDLY_BYTE_BUF = "net.minecraft.network.FriendlyByteBuf"
        private const val REGISTRY_BYTE_BUF = "net.minecraft.network.RegistryFriendlyByteBuf"
        private const val COMPLEX_SPAWN = "net.neoforged.neoforge.entity.IEntityWithComplexSpawn"
        private const val CUSTOM_PAYLOAD = "net.minecraft.network.protocol.common.custom.CustomPacketPayload"
        private const val SYNCHED_DATA = "net.minecraft.network.syncher.SynchedEntityData"
        private const val SYNCHED_BUILDER = "net.minecraft.network.syncher.SynchedEntityData.Builder"
        /** FriendlyByteBuf calls that write or read an NBT value. */
        private val NBT_STREAM_CALLS = setOf("readNbt", "writeNbt", "readAnySizeNbt", "readWithCodec", "readWithCodecTrusted", "writeWithCodec")
        // Entity load hooks can traverse a mounted-storage manager, its type codec, and a storage serializer.
        private const val MAX_DEPTH = 12
        private const val COMPOUND = "net.minecraft.nbt.CompoundTag"
        private val LISTS = setOf("net.minecraft.nbt.ListTag", "net.minecraft.nbt.CollectionTag")
        private const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        private const val CUSTOM_DATA = "net.minecraft.world.item.component.CustomData"
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val HANDLER = "net.neoforged.neoforge.items.ItemStackHandler"
        private const val CUSTOM_DATA_FIELD = "net.minecraft.core.component.DataComponents.CUSTOM_DATA"
        private const val BLOCK_ENTITY_DATA_FIELD = "net.minecraft.core.component.DataComponents.BLOCK_ENTITY_DATA"
        /** Platform string constants used as data keys (1.21.1 sources; the same value in 26.1.2). */
        private val PLATFORM_CONSTANTS = mapOf(
            // NeoForge-patched Player.java:117 (1.21.1) and :127 (26.1.2): the persistent data compound kept across respawns.
            "net.minecraft.world.entity.player.Player.PERSISTED_NBT_TAG" to "PlayerPersisted")
        private val COMPONENT_WRITES = setOf("set", "remove", "update", "applyComponents", "applyComponentsAndValidate", "copyFrom")
        private const val INVENTORY = "net.minecraft.world.entity.player.Inventory"
        private const val ENDER_CHEST = "net.minecraft.world.inventory.PlayerEnderChestContainer"
        private const val CONTAINER_HELPER = "net.minecraft.world.ContainerHelper"
        private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val SAVED_DATA = "net.minecraft.world.level.saveddata.SavedData"
        private const val SERIALIZABLE = "net.neoforged.neoforge.common.util.INBTSerializable"
        private const val ATTACHMENT_SERIALIZER = "net.neoforged.neoforge.attachment.IAttachmentSerializer"
        /** Platform saves of a block entity or entity: their output is written by the object's own writers. */
        /** Persistence writers whose compound parameter is their holder's own data. */
        private val WRITERS = setOf("saveAdditional", "addAdditionalSaveData", "serializeNBT", "save")
        private val SAVES = setOf("saveWithFullMetadata", "saveWithoutMetadata", "saveCustomOnly", "saveWithId", "saveCustomAndMetadata", "saveWithoutId")
        /**
         * Instance methods (1.21.1 and 26.1.2 names) through which a block entity or entity class writes, reads or feeds its
         * holder's data: save and load, the update tag and packet, and the item component collect/apply of block entities.
         */
        private val LIBRARY_DATA_METHODS = setOf(
            "saveAdditional", "loadAdditional", "getUpdateTag", "getUpdatePacket", "handleUpdateTag", "onDataPacket",
            "collectImplicitComponents", "applyImplicitComponents", "removeComponentsFromTag", "applyComponents", "applyComponentsFromItemStack",
            "collectComponents", "saveToItem", "loadWithComponents", "loadCustomOnly", "saveWithFullMetadata", "saveWithId", "saveWithoutMetadata",
            "saveCustomOnly", "saveCustomAndMetadata",
            "addAdditionalSaveData", "readAdditionalSaveData", "saveWithoutId", "saveAsPassenger", "save", "load", "restoreFrom")
        private const val UPDATE_TAG_OWNER = "getUpdateTag:"
        private const val UPDATE_PACKET = "getUpdatePacket"
        private const val UPDATE_PACKET_BRIDGE = "getUpdatePacket bridge"
        private const val DATA_PACKET = "Lnet/minecraft/network/protocol/game/ClientboundBlockEntityDataPacket;"
        private const val BLOCK_ENTITY_PACKET = "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket"
        private const val UPDATE_EVIDENCE = "getUpdateTag returns saveWithoutMetadata(registries), the holder's own save without its id and position, and " +
            "getUpdatePacket returns ClientboundBlockEntityDataPacket.create(this), which sends BlockEntity#getUpdateTag " +
            "(ClientboundBlockEntityDataPacket.java:35-36, 26.1.2), its synthetic bridge only delegating to it"
        /**
         * Platform block entity superclasses whose 26.1.2 chain up to BlockEntity declares no saveWithoutMetadata besides
         * BlockEntity's own (net/minecraft/world/level/block/entity of minecraft-patched-26.1.2.126-sources.jar declares it only
         * at BlockEntity.java:144 and :155).
         */
        private val NO_SAVE_WITHOUT_METADATA = mapOf(
            BLOCK_ENTITY to "the platform superclass is BlockEntity itself",
            "net.minecraft.world.level.block.entity.BaseContainerBlockEntity" to
                "26.1.2 BaseContainerBlockEntity declares no saveWithoutMetadata (only BlockEntity.java:144, 155 in the 26.1.2 block entity package)",
            "net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity" to "26.1.2 RandomizableContainerBlockEntity and BaseContainerBlockEntity " +
                "declare no saveWithoutMetadata (only BlockEntity.java:144, 155 in the 26.1.2 block entity package)",
            "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity" to "26.1.2 AbstractFurnaceBlockEntity and BaseContainerBlockEntity " +
                "declare no saveWithoutMetadata (only BlockEntity.java:144, 155 in the 26.1.2 block entity package)")
        /**
         * Keys a 26.1.2 platform save wrapper stores into a block entity's holder compound after the project's writer returns,
         * so no project writer can make them its own: BlockEntity#saveWithoutMetadata(ValueOutput) runs saveAdditional and then
         * stores "components" (DataComponentMap.CODEC, a map that can hold minecraft:container item stacks; BlockEntity.java:155-158).
         */
        private val AFTER_WRITER_KEYS = setOf("components")

        /**
         * Platform block entity superclasses whose getUpdateTag is BlockEntity's `return new CompoundTag()` in both versions (1.21.1
         * BlockEntity.java:217, 26.1.2 BlockEntity.java:244-246): no class from them up to BlockEntity declares getUpdateTag. The
         * declarers in the block entity packages of the 1.21.1 NeoForge-patched sources and of minecraft-patched-26.1.2.126-sources.jar
         * are Banner, Beacon, Brushable, Campfire, Conduit, CreakingHeart (26.1.2), DecoratedPot, Jigsaw, PistonMoving, Shelf (26.1.2),
         * Sign, Skull, Spawner, Structure, Test and TestInstance (26.1.2), TheEndGateway, TrialSpawner and Vault, besides BlockEntity.
         */
        private val EMPTY_UPDATE_TAG = mapOf(
            BLOCK_ENTITY to "BlockEntity's own",
            "net.minecraft.world.level.block.entity.BaseContainerBlockEntity" to "BaseContainerBlockEntity declares none in either version, so BlockEntity's",
            "net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity" to "RandomizableContainerBlockEntity and BaseContainerBlockEntity " +
                "declare none in either version, so BlockEntity's",
            "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity" to "AbstractFurnaceBlockEntity and BaseContainerBlockEntity declare none " +
                "in either version, so BlockEntity's")

        /**
         * Top-level keys under which a 1.21.1 platform superclass's 26.1.2 counterpart writes item data into its holder
         * compound, inherited keys included (minecraft-patched-26.1.2.126-sources.jar).
         */
        private val VANILLA_ITEM_KEYS = mapOf(
            BLOCK_ENTITY to setOf("components"),
            "net.minecraft.world.level.block.entity.BaseContainerBlockEntity" to setOf("components"),
            "net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity" to setOf("components"),
            "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity" to setOf("Items", "components"),
            ENTITY to emptySet(),
            "net.minecraft.world.entity.LivingEntity" to setOf("equipment"),
            "net.minecraft.world.entity.Mob" to setOf("equipment"),
            "net.minecraft.world.entity.PathfinderMob" to setOf("equipment"),
            "net.minecraft.world.entity.animal.WaterAnimal" to setOf("equipment"),
            "net.minecraft.world.entity.animal.fish.WaterAnimal" to setOf("equipment"),
            "net.minecraft.world.entity.animal.IronGolem" to setOf("equipment"),
            "net.minecraft.world.entity.monster.Monster" to setOf("equipment"),
            "net.minecraft.world.entity.AgeableMob" to setOf("equipment"),
            "net.minecraft.world.entity.animal.Animal" to setOf("equipment"),
            "net.minecraft.world.entity.TamableAnimal" to setOf("equipment"),
            "net.minecraft.world.entity.FlyingMob" to setOf("equipment"),
            "net.minecraft.world.entity.monster.Ghast" to setOf("equipment"),
            "net.minecraft.world.entity.projectile.Projectile" to emptySet(),
            "net.minecraft.world.entity.projectile.AbstractHurtingProjectile" to emptySet(),
            "net.minecraft.world.entity.projectile.ThrowableProjectile" to emptySet(),
            "net.minecraft.world.entity.projectile.AbstractArrow" to setOf("item", "weapon"))
        private val VANILLA_EVIDENCE = mapOf(
            BLOCK_ENTITY to "BlockEntity.java:115-121 saveAdditional writes only NeoForge data and attachments; BlockEntity.java:155-158 " +
                "saveWithoutMetadata stores \"components\" (DataComponentMap.CODEC) after it",
            "net.minecraft.world.level.block.entity.BaseContainerBlockEntity" to "BaseContainerBlockEntity.java:45-49 writes the lock and CustomName; " +
                "\"components\" from BlockEntity.java:155-158",
            "net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity" to "RandomizableContainerBlockEntity.java declares no writer; " +
                "\"components\" from BlockEntity.java:155-158",
            "net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity" to "AbstractFurnaceBlockEntity.java:146 ContainerHelper.saveAllItems; " +
                "\"components\" from BlockEntity.java:155-158",
            ENTITY to "Entity.java saveWithoutId writes no item data",
            "net.minecraft.world.entity.LivingEntity" to "LivingEntity.java:768-770 \"equipment\"",
            "net.minecraft.world.entity.Mob" to "LivingEntity.java:768-770 \"equipment\"; Mob.java:378-394 writes no item data",
            "net.minecraft.world.entity.animal.IronGolem" to "LivingEntity stores equipment. AbstractGolem has no writer and " +
                "26.1.2 animal/golem/IronGolem.java:145-149 adds creation and anger state only.",
            "net.minecraft.world.entity.PathfinderMob" to "LivingEntity.java:768-770 \"equipment\"",
            "net.minecraft.world.entity.animal.WaterAnimal" to "LivingEntity.java:768-770 \"equipment\"; animal/fish/WaterAnimal.java declares no writer",
            "net.minecraft.world.entity.animal.fish.WaterAnimal" to "LivingEntity.java:768-770 \"equipment\"; animal/fish/WaterAnimal.java declares no writer",
            "net.minecraft.world.entity.monster.Monster" to "LivingEntity.java:768-770 \"equipment\"",
            "net.minecraft.world.entity.AgeableMob" to "LivingEntity.java:768-770 \"equipment\"; AgeableMob.java:161-166 writes no item data",
            "net.minecraft.world.entity.animal.Animal" to "LivingEntity.java:768-770 \"equipment\"; Animal.java:97-101 writes no item data",
            "net.minecraft.world.entity.TamableAnimal" to "LivingEntity.java:768-770 \"equipment\"; TamableAnimal.java:59-64 writes no item data",
            "net.minecraft.world.entity.FlyingMob" to "LivingEntity.java:768-770 \"equipment\"; 26.1.2 has no FlyingMob, vanilla's former FlyingMob subclasses extend Mob (Ghast.java:44), Mob.java:378-394 writes no item data",
            "net.minecraft.world.entity.monster.Ghast" to "LivingEntity.java:768-770 \"equipment\"; monster/Ghast.java:159-162 writes only ExplosionPower",
            "net.minecraft.world.entity.projectile.Projectile" to "Projectile.java:70-77 writes no item data",
            "net.minecraft.world.entity.projectile.AbstractHurtingProjectile" to
                "hurtingprojectile/AbstractHurtingProjectile.java:161-164 writes only acceleration_power after Projectile.java:70-77",
            "net.minecraft.world.entity.projectile.ThrowableProjectile" to "ThrowableProjectile.java declares no writer",
            "net.minecraft.world.entity.projectile.AbstractArrow" to "arrow/AbstractArrow.java:607-608 \"item\", \"weapon\"")
    }
}
