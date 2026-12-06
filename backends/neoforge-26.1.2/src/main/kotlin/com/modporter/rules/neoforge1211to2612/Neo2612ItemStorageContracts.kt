package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Keep the SDK storage ABI; add journaling only to source-owned construction. */
class Neo2612ItemStorageContracts {
    private var used = false
    private val storage = "net.neoforged.neoforge.items.ItemStackHandler"
    private val createSnapshot = Neo2612CreateSourceSnapshot()

    /**
     * A `getStackLimit(int, ItemStack)` override. NeoForge ItemStackHandler#getStackLimit is `Math.min(getSlotLimit(slot),
     * stack.getMaxStackSize())` and is called only by insertItem, identically in 21.1.133 and 26.1.2.126 (bytecode), so the
     * override keeps its call site and its super call. It answers a limit and needs no journal when it writes no state: the
     * generated LegacyItemStackHandler journals every public mutation (beforeAccess) and the commit-time notifications, so
     * only a write of a field (the anonymous class's own, or `stacks`, refused for the whole creation) could escape a
     * rollback. Its body may therefore assign only its own locals and parameters.
     */
    private fun stackLimit(method: MethodDeclaration): Boolean {
        // isItemValid(int, ItemStack) is the same kind of query: `return true` in both versions, called only by insertItem
        // within the class (21.1.133 and 26.1.2.126 bytecode), otherwise public SDK API alike in both. getSlotLimit(int)
        // too: `return Item.ABSOLUTE_MAX_STACK_SIZE` (99) in both, called by getStackLimit, public SDK API alike in both.
        val returns = mapOf("getStackLimit" to "int", "isItemValid" to "boolean", "getSlotLimit" to "int")[method.nameAsString] ?: return false
        val expected = if (method.nameAsString == "getSlotLimit") listOf("int") else listOf("int", "net.minecraft.world.item.ItemStack")
        if (method.parameters.size != expected.size || method.isStatic || method.body.isEmpty) return false
        val parameters = method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
        if (parameters != expected || method.type.toString() != returns) return false
        // A name that resolves to a parameter or local variable, never a field.
        fun local(target: Expression) = target is NameExpr && runCatching { target.resolve() }.getOrNull()?.let { !it.isField } == true
        require(method.findAll(AssignExpr::class.java).all { local(it.target) } &&
            method.findAll(UnaryExpr::class.java).none { it.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT) && !local(it.expression) } &&
            method.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr }.all { it.nameAsString == method.nameAsString }) {
            "Item storage ${method.nameAsString} writes state outside the transaction journal: $method"
        }
        return true
    }

    private fun backingList(access: Expression): Boolean = runCatching {
        val field = if (access is NameExpr) access.resolve() else (access as FieldAccessExpr).resolve()
        field.isField && field.asField().declaringType().qualifiedName == storage
    }.getOrDefault(true)

    /**
     * A read `stacks.get(i)` of the backing list in an `onContentsChanged(int)` override whose whole body is one `if` (no
     * else) holding the read, guarded by `level.isClientSide` of the enclosing block entity, after side-effect-free null
     * checks only. LegacyItemStackHandler defers a notification only while a transfer transaction is open on the calling
     * thread. Every 26.1.2 ResourceHandler caller opens one (VanillaInventoryCodeHooks for hoppers and droppers,
     * ResourceHandlerUtil, ItemUtil, other mods' pipes), and on a logical server such a notification has no effect in any
     * order or state. On a logical client no class in a client package of the 26.1.2 Minecraft or NeoForge jars opens a
     * transaction (scan of both jars), and the project's own 1.21.1 sources cannot (NeoForge 21.1 has no transfer API): a
     * client-side change notifies at once and reads the state 1.21.1 showed.
     */
    private fun clientRead(access: Expression): Boolean {
        val get = access.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (get.nameAsString != "get" || get.arguments.size != 1 || get.scope.orElse(null) !== access) return false
        val method = access.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (method.nameAsString != "onContentsChanged" || method.parameters.size != 1) return false
        val statement = method.body.orElse(null)?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.IfStmt ?: return false
        if (statement.elseStmt.isPresent || !statement.thenStmt.isAncestorOf(access)) return false
        val conjuncts = mutableListOf<Expression>()
        fun flatten(condition: Expression) {
            val inner = if (condition is EnclosedExpr) condition.inner else condition
            if (inner is BinaryExpr && inner.operator == BinaryExpr.Operator.AND) { flatten(inner.left); flatten(inner.right) } else conjuncts += inner
        }
        flatten(statement.condition)
        val client = conjuncts.indexOfFirst { clientCheck(it) }.takeIf { it >= 0 } ?: return false
        // Conjuncts evaluated before the client check run on both sides: only reference null checks.
        return conjuncts.take(client).all { conjunct ->
            conjunct is BinaryExpr && conjunct.operator == BinaryExpr.Operator.NOT_EQUALS && conjunct.right is NullLiteralExpr &&
                (conjunct.left is NameExpr || conjunct.left is FieldAccessExpr && (conjunct.left as FieldAccessExpr).scope is ThisExpr)
        }
    }

    /** `level.isClientSide` (the 1.21.1 field) or `level.isClientSide()` on the enclosing block entity's `level` field. */
    private fun clientCheck(condition: Expression): Boolean {
        val scope = when (condition) {
            is FieldAccessExpr -> condition.scope.takeIf { condition.nameAsString == "isClientSide" }
            is MethodCallExpr -> condition.scope.orElse(null)?.takeIf { condition.nameAsString == "isClientSide" && condition.arguments.isEmpty() }
            else -> null
        } ?: return false
        val level = when (scope) {
            is NameExpr -> scope.takeIf { it.nameAsString == "level" }
            is FieldAccessExpr -> scope.takeIf { it.nameAsString == "level" && it.scope is ThisExpr }
            else -> null
        } ?: return false
        return runCatching {
            val field = if (level is NameExpr) level.resolve() else (level as FieldAccessExpr).resolve()
            field.isField && field.asField().declaringType().qualifiedName == "net.minecraft.world.level.block.entity.BlockEntity"
        }.getOrDefault(false)
    }

    /**
     * A named project subclass of ItemStackHandler (lead decision 5) becomes a subclass of the generated LegacyItemStackHandler
     * (directly, or through its project superclass): every public mutation of the inherited storage is journaled and
     * every content notification runs at the root commit, as for a `new ItemStackHandler` ([plan]). Its own members must
     * keep that journal whole:
     * - instance fields are final (state that never changes after construction needs no snapshot); static fields final;
     * - constructors pass `()` or `(int)` to ItemStackHandler (LegacyItemStackHandler has both; a list argument would alias
     *   storage the journal does not own) and may fill `stacks` (the initial contents, before the handler escapes);
     * - isItemValid, getStackLimit and getSlotLimit answer without writing state ([stackLimit]);
     * - onContentsChanged becomes onCommittedContentsChanged (its super call too), and reads `stacks` only as [clientRead]
     *   allows; any other member, or another read of `stacks`, needs its own journal transport and refuses.
     */
    private fun subclass(type: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration, helper: String, project: Path): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        fun refuse(reason: String): Nothing = throw IllegalArgumentException("Named item storage subclass ${type.nameAsString} needs explicit journal transport: $reason")
        val direct = type.extendedTypes.singleOrNull()?.takeIf { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == storage }
        if (direct != null && type.fullyQualifiedName.orElse(null) == Neo2612CreateToolboxStorage.TYPE && createSnapshot.matches(project)) {
            return listOf(Neo2612CreateToolboxStorage.plan(type, direct, helper))
        }
        if (direct != null && type.fullyQualifiedName.orElse(null) == Neo2612CreateProcessingStorage.TYPE && createSnapshot.matches(project)) {
            return listOf(Neo2612CreateProcessingStorage.plan(type, direct, helper))
        }
        // The audited creative crate reads its filtering supplier without modifying it. Slot one is empty, insertion
        // discards its argument, and extraction copies the filtered stack. Those operations have no state to journal.
        if (direct != null && type.fullyQualifiedName.orElse(null) == "com.simibubi.create.content.logistics.crate.BottomlessItemHandler" &&
            createSnapshot.matches(project)) return listOf({ direct.replace(StaticJavaParser.parseClassOrInterfaceType(helper)) })
        // The audited SmartInventory delegate changes its configuration through explicit setup methods. Its transfer
        // writes only touch the inherited stacks, and its content callback moves to the journal's commit hook.
        val smartDelegate = direct != null && type.fullyQualifiedName.orElse(null) == "$CREATE_SMART_INVENTORY.SyncedStackHandler" &&
            createSnapshot.matches(project)
        val depotObserver = direct != null && type.fullyQualifiedName.orElse(null) ==
            "com.simibubi.create.content.logistics.depot.storage.DepotMountedStorage.Handler" && createSnapshot.matches(project)
        for (member in type.members) {
            when (member) {
                is com.github.javaparser.ast.body.FieldDeclaration -> {
                    // The depot sets this callback once in its enclosing constructor; its dirty bit changes on commit.
                    val configuredCallback = depotObserver && member.isPrivate && member.variables.singleOrNull()?.nameAsString == "onChange"
                    if (!member.isFinal && !smartDelegate && !configuredCallback)
                        refuse("field ${member.variables.joinToString { it.nameAsString }} is not final")
                }
                is com.github.javaparser.ast.body.ConstructorDeclaration -> {
                    val explicit = member.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    // ItemStackHandler has (), (int) and (NonNullList<ItemStack>): an argument that is not an int is the list.
                    if (explicit != null && !explicit.isThis && direct != null && !(explicit.arguments.isEmpty() || explicit.arguments.size == 1 &&
                            runCatching { explicit.getArgument(0).calculateResolvedType().describe() }.getOrNull() == "int")) {
                        refuse("`$explicit` aliases a list the journal does not own")
                    }
                }
                is MethodDeclaration -> {
                    if (smartDelegate && member.nameAsString == "whenContentsChange") continue
                    if (stackLimit(member)) continue
                    if (member.nameAsString != "onContentsChanged" || member.parameters.size != 1 || member.isStatic || member.body.isEmpty ||
                        runCatching { member.getParameter(0).type.resolve().describe() }.getOrNull() != "int" || !member.type.isVoidType) {
                        refuse("method ${member.nameAsString} writes or answers outside the journal's contract")
                    }
                    for (call in member.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr }) {
                        if (call.nameAsString != "onContentsChanged" || call.arguments.size != 1) refuse("super call `$call` bypasses the journal")
                        actions += { call.setName("onCommittedContentsChanged") }
                    }
                    actions += { member.setName("onCommittedContentsChanged") }
                }
                is com.github.javaparser.ast.body.InitializerDeclaration -> if (!member.isStatic) refuse("an instance initializer")
                else -> Unit
            }
        }
        // Protected backing-list access outside the constructors bypasses every journaled mutation; replacing the list (even
        // in a constructor) would alias storage the journal does not own.
        val accesses = type.findAll(NameExpr::class.java).filter { it.nameAsString == "stacks" && backingList(it) } +
            type.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "stacks" && backingList(it) }
        accesses.firstOrNull { (it.parentNode.orElse(null) as? AssignExpr)?.target === it }?.let { refuse("`${it.parentNode.get()}` replaces the backing list") }
        val unsafe = accesses.filter { access -> access.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).map { it.parentNode.orElse(null) !== type }.orElse(true) }
            .firstOrNull { !clientRead(it) }
        if (unsafe != null) refuse("`${unsafe.parentNode.orElse(unsafe)}` reads the backing list outside a client-side notification")
        if (direct != null) actions += { direct.replace(StaticJavaParser.parseClassOrInterfaceType(helper)) }
        return actions
    }

    fun plan(project: Path, unit: CompilationUnit, reprints: MutableList<Expression>, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val helper = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer.LegacyItemStackHandler"
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "new" }) {
            val type = (reference.scope as? TypeExpr)?.type ?: continue
            if (!type.resolve().let { it.isReferenceType && it.asReferenceType().qualifiedName == storage }) continue
            require(createCodecFactory(project, unit, reference, types)) {
                "Item storage constructor reference needs source-bound journal construction: $reference"
            }
            val factory = reference.parentNode.orElseThrow() as MethodCallExpr
            val receiver = factory.scope.orElseThrow().asNameExpr().nameAsString
            used = true
            // Preserve Codec<ItemStackHandler>: the constructed subtype must not narrow xmap's inferred result.
            val target = StaticJavaParser.parseExpression<Expression>("$receiver.<$storage>toHandler($helper::new)")
            actions += { check(factory.replace(target)) }
        }
        val componentHandlers = unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
            .mapNotNull { Neo2612ItemComponentHandlers.matchComponentHandler(it, unit, types) }
        for (type in unit.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
            if (!storageSubclass(type, project) || componentHandlers.any { it.type === type }) continue
            actions += subclass(type, helper, project)
            used = true
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent && storageCreation(creation, project)) {
                val owner = creation.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                    .flatMap { it.fullyQualifiedName }.orElse(null)
                val override = creation.anonymousClassBody.orElseThrow().singleOrNull() as? MethodDeclaration
                require(owner == Neo2612CreateProcessingStorage.CRUSHER &&
                    creation.type.resolve().asReferenceType().qualifiedName == Neo2612CreateProcessingStorage.TYPE &&
                    override?.nameAsString == "isItemValid" && stackLimit(override) && createSnapshot.matches(project)) {
                    "An anonymous subclass of a named item storage subclass needs explicit journal transport: $creation"
                }
                // This instance only filters slots. Its writes and callback timing are inherited from ProcessingInventory.
                continue
            }
            if (creation.type.nameAsString != "ItemStackHandler" || creation.type.resolve().asReferenceType().qualifiedName != storage) continue
            val constructor = creation.resolve()
            require(constructor.numberOfParams == 0 || constructor.numberOfParams == 1 && constructor.getParam(0).type.describe() == "int") {
                "Aliased item storage construction needs external-list journal ownership: $creation"
            }
            val members = creation.anonymousClassBody.orElseGet { com.github.javaparser.ast.NodeList() }
            for (member in members) {
                val method = member as? MethodDeclaration
                    ?: throw IllegalArgumentException("Item storage state needs an explicit transaction journal: $member")
                if (stackLimit(method)) continue
                require(method.nameAsString in setOf("onContentsChanged", "getSlotLimit") && method.parameters.size == 1 &&
                    method.getParameter(0).type.resolve().describe() == "int" && !method.isStatic && method.body.isPresent) {
                    "Item storage override needs explicit journal transport: $method"
                }
                if (method.nameAsString == "getSlotLimit") {
                    val value = (method.body.orElseThrow().statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                    require(value is IntegerLiteralExpr) { "Item storage slot limit needs source-bound purity: $method" }
                } else {
                    require(method.type.isVoidType) { "Item storage notification signature changed: $method" }
                    for (call in method.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr }) {
                        require(call.nameAsString == "onContentsChanged" && call.arguments.size == 1 &&
                            call.resolve().declaringType().qualifiedName == storage) { "Item storage super call needs journal transport: $call" }
                        actions += { call.setName("onCommittedContentsChanged") }
                    }
                    actions += { method.setName("onCommittedContentsChanged") }
                }
            }
            // Protected backing-list access bypasses every mutation override; only a read in a client-only notification
            // ([clientRead]) stays exact under the journal's deferral.
            val direct = creation.findAll(NameExpr::class.java).filter { it.nameAsString == "stacks" && backingList(it) } +
                creation.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "stacks" && backingList(it) }
            require(direct.all { clientRead(it) }) { "Direct item storage access needs explicit snapshot ownership: $creation" }
            actions += { creation.setType(StaticJavaParser.parseClassOrInterfaceType(helper)) }
            reprints += creation
            used = true
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("serializeNBT", "deserializeNBT")) continue
            val arity = if (call.nameAsString == "serializeNBT") 1 else 2
            if (call.arguments.size != arity) continue
            val method = Neo2612Resolution.method(call, types)
            val scope = call.scope.orElse(null) ?: continue
            val owner = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                .flatMap { it.fullyQualifiedName }.orElse(null)
            if ((method.declaringType().qualifiedName in CREATE_VIRTUAL_STORAGE_CODECS ||
                    scope is SuperExpr && owner in CREATE_VIRTUAL_STORAGE_CODECS) && createSnapshot.matches(project)) {
                // These overrides surround the inherited journaled codec with their own metadata.
                actions += { require(call.arguments.size == arity) { "Create storage NBT requires its legacy unmarked data format: $call" } }
                used = true
                continue
            }
            val receiver = Neo2612Resolution.referenceScopeWithErasure(scope, types) ?: scope.calculateResolvedType()
            if (!receiver.isReferenceType || receiver.asReferenceType().let { it.qualifiedName != storage && it.allAncestors.none { ancestor -> ancestor.qualifiedName == storage } }) continue
            require(method.declaringType().qualifiedName in setOf(storage, "net.neoforged.neoforge.common.util.INBTSerializable")) {
                "Item storage serialization override needs a source contract: $call"
            }
            // LegacyItemStackHandler keeps the 1.21.1 NBT of the handlers the project creates (each `new ItemStackHandler`
            // becomes one); any other handler would reach its run-time refusal, so the receiver must be proven project-made.
            val origins = mapValues(call, scope, types, project) ?: listOf(optionalElement(call, scope, types) ?: scope)
            val createdHere = origins.all { created(it, emptySet(), 0, project) } ||
                packageContentsWriter(call, scope, owner, project) ||
                stationBufferWriter(call, scope, owner, project) ||
                ((Neo2612CreateBlueprintStorage.writesSection(call) || Neo2612CreateBlueprintStorage.writesFilter(call)) &&
                    createSnapshot.matches(project))
            if (!createdHere && scope !is SuperExpr && receiver.asReferenceType().typeDeclaration.orElse(null)?.let {
                    storageClass(it, project)
                } == true) {
                // The declared type is rebased, so even assignments from outside the class must hold a descendant of
                // LegacyItemStackHandler. Keep the invocation virtual: a downstream subclass may override the source API.
                actions += {
                    require(call.arguments.size == arity) {
                        "Virtual item storage deserialization needs the legacy unmarked data format: $call"
                    }
                }
                used = true
                continue
            }
            require(createdHere) {
                "1.21.1 item storage NBT of a handler not proven to be created by the project (a `new ItemStackHandler`, journaled as " +
                    "LegacyItemStackHandler) has no exact 26.1.2 form: $call"
            }
            val target = call.nameAsString
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), target).addArgument(scope.clone())
                call.arguments.forEach { replacement.addArgument(it.clone()) }
                call.replace(replacement)
            }
            used = true
        }
        return actions
    }

    /** Create's slot codec passes the serialized inventory size to exactly one fresh handler. */
    private fun createCodecFactory(project: Path, unit: CompilationUnit, reference: MethodReferenceExpr, types: TypeSolver): Boolean {
        if (unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != "com.simibubi.create.foundation.utility.CreateCodecs" ||
            !createSnapshot.matches(project)) return false
        val field = reference.findAncestor(com.github.javaparser.ast.body.VariableDeclarator::class.java).orElse(null)
        val call = reference.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (field?.nameAsString != "ITEM_STACK_HANDLER" || call.nameAsString != "toHandler" || call.scope.orElse(null) !is NameExpr ||
            call.arguments.singleOrNull() !== reference) return false
        val slots = types.solveType("com.simibubi.create.foundation.item.ItemSlots")
        val factory = slots.declaredMethods.single { it.name == "toHandler" && it.numberOfParams == 1 }
        return factory.getParam(0).type.describe() == "java.util.function.IntFunction<T>"
    }

    /**
     * The pinned PackageItem overload receives its own list-to-handler allocation, PackagerBlockEntity's
     * extractedItems, or one of the three repackager calls with a locally allocated target. The repackager
     * also replaces target with a new SDK handler after each full box. Every allocation is migrated to the
     * journaled handler, and the same source helper owns the corresponding package read.
     */
    private fun packageContentsWriter(call: MethodCallExpr, scope: Expression, owner: String?, project: Path): Boolean {
        if (owner != "com.simibubi.create.content.logistics.box.PackageItem" || call.nameAsString != "serializeNBT" || scope !is NameExpr) return false
        val writer = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        return writer.isStatic && writer.nameAsString == "containing" && writer.parameters.size == 2 &&
            writer.getParameter(0).nameAsString == scope.nameAsString && scope.resolve().isParameter &&
            (call.arguments.singleOrNull() as? NameExpr)?.nameAsString == writer.getParameter(1).nameAsString &&
            createSnapshot.matches(project)
    }

    /** The pinned station writer visits its GlobalPackagePort values in the map that owns their buffers. */
    private fun stationBufferWriter(call: MethodCallExpr, scope: Expression, owner: String?, project: Path): Boolean {
        if (owner != "com.simibubi.create.content.trains.station.GlobalStation" || call.nameAsString != "serializeNBT") return false
        val buffer = scope as? FieldAccessExpr ?: return false
        val entry = buffer.scope as? MethodCallExpr ?: return false
        val lambda = call.findAncestor(LambdaExpr::class.java).orElse(null) ?: return false
        val listWriter = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val entrySet = listWriter.arguments.firstOrNull() as? MethodCallExpr ?: return false
        val parameter = lambda.parameters.singleOrNull()?.nameAsString ?: return false
        return buffer.nameAsString == "offlineBuffer" && entry.nameAsString == "getValue" && entry.arguments.isEmpty() &&
            (entry.scope.orElse(null) as? NameExpr)?.nameAsString == parameter &&
            listWriter.nameAsString == "writeCompoundList" && listWriter.arguments.getOrNull(1) === lambda &&
            entrySet.nameAsString == "entrySet" && entrySet.arguments.isEmpty() &&
            entrySet.scope.orElse(null).toString() == "connectedPorts" && createSnapshot.matches(project)
    }

    /** An inline Optional.of[Nullable](handler).map(value -> value.serializeNBT(...)) carries the same handler. */
    private fun optionalElement(call: MethodCallExpr, scope: Expression, types: TypeSolver): Expression? {
        val value = scope as? NameExpr ?: return null
        val lambda = call.findAncestor(LambdaExpr::class.java).orElse(null) ?: return null
        if (lambda.expressionBody.orElse(null) !== call || lambda.parameters.singleOrNull()?.nameAsString != value.nameAsString) return null
        val map = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (map.nameAsString != "map" || map.arguments.singleOrNull() !== lambda) return null
        val optional = map.scope.orElse(null) as? MethodCallExpr ?: return null
        if (optional.nameAsString !in setOf("of", "ofNullable") || optional.arguments.size != 1) return null
        val owner = runCatching { Neo2612Resolution.method(optional, types).declaringType().qualifiedName }.getOrNull()
        return optional.getArgument(0).takeIf { owner == "java.util.Optional" }
    }

    /** Synchronous Map.forEach over a local HashMap filled only by its direct puts before the callback. */
    private fun mapValues(call: MethodCallExpr, scope: Expression, types: TypeSolver, project: Path): List<Expression>? {
        val value = scope as? NameExpr ?: return null
        val lambda = call.findAncestor(LambdaExpr::class.java).orElse(null) ?: return null
        if (lambda.parameters.size != 2 || lambda.getParameter(1).nameAsString != value.nameAsString) return null
        val iteration = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (iteration.nameAsString != "forEach" || iteration.arguments.singleOrNull() !== lambda) return null
        val owner = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
        val inventoryFactory = iteration.scope.orElse(null) as? MethodCallExpr
        if (call.nameAsString == "serializeNBT" && inventoryFactory?.nameAsString == "getOrReadInventory" &&
            owner?.fullyQualifiedName?.orElse(null) == "com.simibubi.create.content.processing.basin.BasinMovementBehaviour" && createSnapshot.matches(project)) {
            val factory = owner.getMethodsByName("getOrReadInventory").single()
            return factory.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "put" && it.arguments.size == 2 }
                .map { it.getArgument(1) }.takeIf { it.size == 2 }
        }
        if (lambda.expressionBody.orElse(null) !== call) return null
        val map = iteration.scope.orElse(null) as? NameExpr ?: return null
        val owners = setOf("java.util.Map", "java.util.HashMap")
        fun owned(call: MethodCallExpr) = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() in owners
        if (!owned(iteration)) return null
        val statement = iteration.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return null
        val statements = block.statements.takeWhile { it !== statement }
        val index = statements.indexOfLast { entry ->
            ((entry as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull()?.nameAsString == map.nameAsString
        }
        if (index < 0) return null
        val local = (statements[index].asExpressionStmt().expression as VariableDeclarationExpr).variables.single()
        val initializer = local.initializer.orElse(null) as? ObjectCreationExpr ?: return null
        if (initializer.scope.isPresent || initializer.anonymousClassBody.isPresent || initializer.arguments.isNotEmpty() ||
            runCatching { initializer.type.resolve().asReferenceType().qualifiedName }.getOrNull() != "java.util.HashMap") return null
        val values = mutableListOf<Expression>()
        for (entry in statements.drop(index + 1)) {
            val references = entry.findAll(NameExpr::class.java).filter { it.nameAsString == map.nameAsString }
            if (references.isEmpty()) continue
            val put = (entry as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            if (put.nameAsString != "put" || put.arguments.size != 2 || references.singleOrNull() !== put.scope.orElse(null) || !owned(put)) return null
            values += put.getArgument(1)
        }
        return values.takeIf { it.isNotEmpty() }
    }

    /**
     * Whether [expression] only ever holds null or a handler the project creates with `new ItemStackHandler(...)` or `new`
     * of a project ItemStackHandler subclass ([subclass]): through casts, conditionals, locals and private or final fields
     * (every assignment in the top-level class Java lets name them) and non-overridable project methods returning such values.
     */
    private fun created(expression: Expression, seen: Set<com.github.javaparser.ast.Node>, depth: Int, project: Path): Boolean {
        if (depth > 8) return false
        return when (expression) {
            is EnclosedExpr -> created(expression.inner, seen, depth + 1, project)
            is CastExpr -> created(expression.expression, seen, depth + 1, project)
            is ConditionalExpr -> created(expression.thenExpr, seen, depth + 1, project) && created(expression.elseExpr, seen, depth + 1, project)
            is NullLiteralExpr -> true
            is ObjectCreationExpr -> expression.type.nameAsString == "ItemStackHandler" &&
                runCatching { expression.type.resolve().asReferenceType().qualifiedName }.getOrNull() == storage ||
                !expression.anonymousClassBody.isPresent && storageCreation(expression, project)
            is NameExpr, is FieldAccessExpr -> {
                val declaration = runCatching { (expression as com.github.javaparser.resolution.Resolvable<*>).resolve()
                    as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration }.getOrNull()?.let { runCatching { it.toAst().orElse(null) }.getOrNull() }
                val name = (expression as com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>).nameAsString
                val variable = when (declaration) {
                    is com.github.javaparser.ast.body.VariableDeclarator -> declaration
                    is com.github.javaparser.ast.body.FieldDeclaration -> declaration.variables.firstOrNull { it.nameAsString == name }
                    is VariableDeclarationExpr -> declaration.variables.firstOrNull { it.nameAsString == name }
                    else -> null
                } ?: return false
                if (variable in seen) return false
                val field = variable.parentNode.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration
                val declaringType = field?.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                    ?.flatMap { it.fullyQualifiedName }?.orElse(null)
                val caller = expression.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                    .flatMap { it.fullyQualifiedName }.orElse(null)
                // In the audited Create source every station buffer belongs to GlobalPackagePort's own handler. Each
                // read creates a port before deserializing it, and the ports assigned to the station retain that buffer.
                val stationBuffer = declaringType == "com.simibubi.create.content.trains.station.GlobalPackagePort" &&
                    name == "offlineBuffer" && caller == "com.simibubi.create.content.trains.station.GlobalStation" &&
                    createSnapshot.matches(project)
                if (expression is FieldAccessExpr && expression.scope !is ThisExpr && !stationBuffer) return false
                // The built-in filter and controller menus install their ghost handler through their respective factories.
                // All Create overrides that can reach these saveData methods create a project-owned handler.
                if (declaringType == "com.simibubi.create.foundation.gui.menu.GhostItemMenu" && name == "ghostInventory" &&
                    caller in CREATE_GHOST_SERIALIZERS && createSnapshot.matches(project)) return true
                val scope: com.github.javaparser.ast.Node = if (field != null) {
                    if (!field.isPrivate && !field.isFinal) {
                        // These fields are assigned to project-owned handlers during construction in the audited snapshot.
                        if (!stationBuffer && (name !in CREATE_CONSTRUCTOR_FIELDS[declaringType].orEmpty() || !createSnapshot.matches(project))) return false
                    }
                    generateSequence(field.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null) as com.github.javaparser.ast.Node?) {
                        it.parentNode.orElse(null)?.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java)?.orElse(null)
                    }.lastOrNull() ?: return false
                } else variable.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: return false
                val writes = scope.findAll(AssignExpr::class.java).filter { assignment ->
                    when (val target = assignment.target) {
                        is NameExpr -> target.nameAsString == name
                        is FieldAccessExpr -> target.nameAsString == name
                        else -> false
                    }
                }
                if (writes.any { it.operator != AssignExpr.Operator.ASSIGN }) return false
                (listOfNotNull(variable.initializer.orElse(null)) + writes.map { it.value }).all { created(it, seen + variable, depth + 1, project) }
            }
            is MethodCallExpr -> {
                val method = runCatching { expression.resolve().toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: return false
                if (method in seen || !(method.isStatic || method.isPrivate || method.isFinal ||
                        (method.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration)?.isFinal == true)) return false
                val body = method.body.orElse(null) ?: return false
                val values = body.findAll(ReturnStmt::class.java).filter { statement ->
                    statement.findAncestor(LambdaExpr::class.java).map { !body.isAncestorOf(it) }.orElse(true) &&
                        statement.findAncestor(ObjectCreationExpr::class.java).map { !body.isAncestorOf(it) }.orElse(true)
                }.map { it.expression.orElse(null) ?: return false }
                values.isNotEmpty() && values.all { created(it, seen + method, depth + 1, project) }
            }
            else -> false
        }
    }

    companion object {
        internal const val CREATE_SMART_INVENTORY = "com.simibubi.create.foundation.item.SmartInventory"
        private const val STORAGE = "net.neoforged.neoforge.items.ItemStackHandler"
        private val CREATE_VIRTUAL_STORAGE_CODECS = setOf(Neo2612CreateToolboxStorage.TYPE, Neo2612CreateProcessingStorage.TYPE)
        private val CREATE_CONSTRUCTOR_FIELDS = mapOf(
            "com.simibubi.create.content.logistics.vault.ItemVaultBlockEntity" to setOf("inventory"),
            "com.simibubi.create.content.logistics.depot.DepotBehaviour" to setOf("processingOutputBuffer"),
            "com.simibubi.create.content.kinetics.millstone.MillstoneBlockEntity" to setOf("inputInv", "outputInv")
        )
        private val CREATE_GHOST_SERIALIZERS = setOf("com.simibubi.create.content.logistics.filter.AbstractFilterMenu",
            "com.simibubi.create.content.redstone.link.controller.LinkedControllerMenu")

        /**
         * Whether [type] is a named project subclass of ItemStackHandler: its superclass chain reaches NeoForge ItemStackHandler
         * through classes of the project at [project] only ([subclass] rebases it on LegacyItemStackHandler).
         */
        fun storageSubclass(type: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration, project: Path): Boolean {
            if (type.isInterface) return false
            return storageClass(runCatching { type.resolve() }.getOrNull() ?: return false, project, self = true)
        }

        /** [storageSubclass] of a resolved class, which must itself be a project class unless it is [self]'s own declaration. */
        private fun storageClass(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration, project: Path, self: Boolean = false): Boolean {
            var current: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration = type
            if (!self && !source(current, project)) return false
            while (current is com.github.javaparser.resolution.declarations.ResolvedClassDeclaration) {
                val klass: com.github.javaparser.resolution.declarations.ResolvedClassDeclaration = current
                val parent = runCatching { klass.superClass.orElse(null)?.typeDeclaration?.orElse(null) }.getOrNull() ?: return false
                if (parent.qualifiedName == STORAGE) return true
                if (!source(parent, project)) return false
                current = parent
            }
            return false
        }

        /**
         * Whether [type] is declared in a source of the project at [project]: a unit the pass parsed in memory (no storage),
         * or a file the symbol solver parsed below [project]. Platform classes come from jars (no AST) or, in tests, from
         * stub sources outside the project.
         */
        private fun source(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration, project: Path): Boolean = runCatching {
            val unit = type.toAst().flatMap { it.findCompilationUnit() }.orElse(null) ?: return@runCatching false
            unit.storage.map { it.path.toAbsolutePath().normalize().startsWith(project.toAbsolutePath().normalize()) }.orElse(true)
        }.getOrDefault(false)

        /** Whether [creation] creates a named project ItemStackHandler subclass. */
        fun storageCreation(creation: ObjectCreationExpr, project: Path): Boolean = runCatching {
            storageClass(creation.type.resolve().asReferenceType().typeDeclaration.orElseThrow(), project)
        }.getOrDefault(false)
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer"
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemStackHandler.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemStackHandler.java") to source)
    }
}
