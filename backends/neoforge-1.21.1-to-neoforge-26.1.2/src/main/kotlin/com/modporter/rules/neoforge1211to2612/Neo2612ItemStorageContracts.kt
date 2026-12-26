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

    private fun forwardingGetSlots(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "getSlots" || method.isStatic || method.parameters.isNotEmpty() ||
            !method.type.isPrimitiveType || method.type.asString() != "int") return false
        val ret = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            as? MethodCallExpr ?: return false
        return ret.scope.orElse(null) is SuperExpr && ret.nameAsString == "getSlots" && ret.arguments.isEmpty() &&
            runCatching { ret.resolve().declaringType().qualifiedName }.getOrNull() == storage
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
        if (direct != null && Neo2612LegacyToolboxStorage.isToolboxStorage(type)) {
            return listOf(Neo2612LegacyToolboxStorage.plan(type, direct, helper))
        }
        if (direct != null && Neo2612LegacyProcessingStorage.isProcessingStorage(type)) {
            return listOf(Neo2612LegacyProcessingStorage.plan(type, direct, helper))
        }
        if (direct != null && isReadOnlySupplierHandler(type)) {
            return listOf({ direct.replace(StaticJavaParser.parseClassOrInterfaceType(helper)) })
        }
        val smartDelegate = direct != null && isSyncedStackHandler(type)
        val depotObserver = direct != null && isMountedObserverHandler(type)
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
            require(slotCodecFactory(reference, types)) {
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
                val baseDecl = runCatching {
                    creation.type.resolve().asReferenceType().typeDeclaration.orElse(null)
                        ?.toAst()?.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
                }.getOrNull()
                val override = creation.anonymousClassBody.orElseThrow().singleOrNull() as? MethodDeclaration
                require(baseDecl != null && Neo2612LegacyProcessingStorage.isProcessingStorage(baseDecl) &&
                    override?.nameAsString == "isItemValid" && stackLimit(override)) {
                    "An anonymous subclass of a named item storage subclass needs explicit journal transport: $creation"
                }
                // This instance only filters slots. Its writes and callback timing are inherited from its processing storage base.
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
                if (stackLimit(method) || forwardingGetSlots(method)) continue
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
            val ownerDecl = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
            val owner = ownerDecl?.fullyQualifiedName?.orElse(null)
            val methodDeclType = runCatching {
                method.declaringType().toAst().orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
            }.getOrNull()
            if (isVirtualExtensionStorage(methodDeclType) || (scope is SuperExpr && isVirtualExtensionStorage(ownerDecl))) {
                // These overrides surround the inherited journaled codec with their own metadata.
                actions += { require(call.arguments.size == arity) { "Virtual storage NBT requires its legacy unmarked data format: $call" } }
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
            val origins = mapValues(call, scope, types) ?: listOf(optionalElement(call, scope, types) ?: scope)
            val createdHere = origins.all { created(it, emptySet(), 0, project) } ||
                packageContentsWriter(call, scope) ||
                stationBufferWriter(call, scope, types) ||
                Neo2612LegacyBlueprintStorage.writesSection(call) ||
                Neo2612LegacyBlueprintStorage.writesFilter(call)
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

    /** A slot-map codec factory passes the serialized inventory size to exactly one fresh handler. */
    private fun slotCodecFactory(reference: MethodReferenceExpr, types: TypeSolver): Boolean {
        val call = reference.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.nameAsString != "toHandler" || call.scope.orElse(null) !is NameExpr ||
            call.arguments.singleOrNull() !== reference) return false
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        if (method.numberOfParams != 1 || method.getParam(0).type.describe() != "java.util.function.IntFunction<T>") return false
        val decl = runCatching { method.toAst().orElse(null) as? MethodDeclaration }.getOrNull() ?: return false
        val paramName = decl.getParameter(0).nameAsString
        val body = decl.body.orElse(null) ?: return false
        val local = body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).singleOrNull { v ->
            val init = v.initializer.orElse(null) as? MethodCallExpr
            init != null && init.nameAsString == "apply" && (init.scope.orElse(null) as? NameExpr)?.nameAsString == paramName
        } ?: return false
        return body.findAll(ReturnStmt::class.java).singleOrNull()?.expression?.orElse(null)?.toString() == local.nameAsString
    }

    /** A static helper writing its passed-in ItemStackHandler under "Items" in item custom data. */
    private fun packageContentsWriter(call: MethodCallExpr, scope: Expression): Boolean {
        if (call.nameAsString != "serializeNBT" || scope !is NameExpr) return false
        val writer = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (!writer.isStatic || writer.parameters.size != 2) return false
        if (runCatching {
                writer.type.resolve().describe() == "net.minecraft.world.item.ItemStack" &&
                    writer.getParameter(0).type.resolve().describe() == storage &&
                    writer.getParameter(1).type.resolve().describe() == "net.minecraft.core.HolderLookup.Provider"
            }.getOrDefault(false).not()) return false
        if (writer.getParameter(0).nameAsString != scope.nameAsString || !runCatching { scope.resolve().isParameter }.getOrDefault(false)) {
            return false
        }
        val put = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
        return put.nameAsString == "put" && put.arguments.size == 2 &&
            put.getArgument(0).toString() == "\"Items\"" && put.getArgument(1) === call &&
            (call.arguments.singleOrNull() as? NameExpr)?.nameAsString == writer.getParameter(1).nameAsString
    }

    /** Iterating entrySet of a map whose value class owns an unmodified ItemStackHandler field initialized inline. */
    private fun stationBufferWriter(call: MethodCallExpr, scope: Expression, types: TypeSolver): Boolean {
        if (call.nameAsString != "serializeNBT") return false
        val buffer = scope as? FieldAccessExpr ?: return false
        val entry = buffer.scope as? MethodCallExpr ?: return false
        val lambda = call.findAncestor(LambdaExpr::class.java).orElse(null) ?: return false
        val listWriter = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val entrySet = listWriter.arguments.firstOrNull() as? MethodCallExpr ?: return false
        val parameter = lambda.parameters.singleOrNull()?.nameAsString ?: return false
        if (entry.nameAsString != "getValue" || entry.arguments.isNotEmpty() ||
            (entry.scope.orElse(null) as? NameExpr)?.nameAsString != parameter ||
            listWriter.nameAsString != "writeCompoundList" || listWriter.arguments.getOrNull(1) !== lambda ||
            entrySet.nameAsString != "entrySet" || entrySet.arguments.isNotEmpty()) return false
        var resolvedField = runCatching { buffer.resolve().toAst().orElse(null) }.getOrNull() as? com.github.javaparser.ast.body.FieldDeclaration
        if (resolvedField == null) {
            val mapType = entrySet.scope.orElse(null)?.let { runCatching { Neo2612Resolution.type(it, types) }.getOrNull() }
                ?.takeIf { it.isReferenceType }?.asReferenceType()
            val mapAncestor = mapType?.allAncestors?.firstOrNull { it.qualifiedName == "java.util.Map" }
                ?: mapType?.takeIf { it.qualifiedName == "java.util.Map" }
            val valueAst = mapAncestor?.typeParametersValues()?.getOrNull(1)
                ?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                ?.let { runCatching { it.toAst().orElse(null) }.getOrNull() as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration }
            resolvedField = valueAst?.getFieldByName(buffer.nameAsString)?.orElse(null)
        }
        if (resolvedField == null) return false
        val variable = resolvedField.variables.singleOrNull { it.nameAsString == buffer.nameAsString } ?: return false
        val init = variable.initializer.orElse(null) as? ObjectCreationExpr ?: return false
        val declaringUnit = resolvedField.findCompilationUnit().orElse(null) ?: return false
        val noWrites = declaringUnit.findAll(AssignExpr::class.java).none { assign ->
            val target = assign.target
            (target as? NameExpr)?.nameAsString == variable.nameAsString ||
                (target as? FieldAccessExpr)?.nameAsString == variable.nameAsString
        }
        return noWrites && runCatching { init.type.resolve().asReferenceType().qualifiedName == storage }.getOrDefault(false)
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
    private fun mapValues(call: MethodCallExpr, scope: Expression, types: TypeSolver): List<Expression>? {
        val value = scope as? NameExpr ?: return null
        val lambda = call.findAncestor(LambdaExpr::class.java).orElse(null) ?: return null
        if (lambda.parameters.size != 2 || lambda.getParameter(1).nameAsString != value.nameAsString) return null
        val iteration = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (iteration.nameAsString != "forEach" || iteration.arguments.singleOrNull() !== lambda) return null
        val owner = call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
        val inventoryFactory = iteration.scope.orElse(null) as? MethodCallExpr
        if (call.nameAsString == "serializeNBT" && inventoryFactory != null && owner != null &&
            (inventoryFactory.scope.isEmpty || inventoryFactory.scope.orElse(null) is ThisExpr)) {
            val factory = owner.getMethodsByName(inventoryFactory.nameAsString).singleOrNull {
                it.parameters.size == inventoryFactory.arguments.size
            }
            if (factory != null) {
                val mapBody = factory.body.orElse(null)
                val mapDecls = mapBody?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                    ?.filter { v ->
                        val init = v.initializer.orElse(null) as? ObjectCreationExpr
                        init != null && runCatching { init.type.resolve().asReferenceType().qualifiedName == "java.util.HashMap" }.getOrDefault(false)
                    }.orEmpty()
                if (mapDecls.size == 1) {
                    val mapName = mapDecls.single().nameAsString
                    val puts = mapBody!!.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "put" && it.arguments.size == 2 &&
                            (it.scope.orElse(null) as? NameExpr)?.nameAsString == mapName
                    }
                    if (puts.isNotEmpty()) return puts.map { it.getArgument(1) }
                }
            }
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
                val declaringClass = field?.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)?.orElse(null)
                val callerClass = expression.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)?.orElse(null)
                val inlineBufferOwned = field != null && variable.initializer.isPresent &&
                    runCatching { variable.type.resolve().asReferenceType().qualifiedName }.getOrNull() == storage &&
                    created(variable.initializer.get(), seen + variable, depth + 1, project) &&
                    declaringClass?.findCompilationUnit()?.orElse(null)?.findAll(AssignExpr::class.java)?.none { assign ->
                        val t = assign.target
                        (t as? NameExpr)?.nameAsString == name || (t as? FieldAccessExpr)?.nameAsString == name
                    } == true
                if (expression is FieldAccessExpr && expression.scope !is ThisExpr && !inlineBufferOwned) return false
                if (field != null && declaringClass != null && callerClass != null &&
                    isAbstractFactoryMenuField(declaringClass, callerClass, name)) return true
                val scope: com.github.javaparser.ast.Node = if (field != null) {
                    if (!field.isPrivate && !field.isFinal) {
                        val constructorAssigned = declaringClass != null && callerClass === declaringClass &&
                            variable.initializer.isEmpty &&
                            declaringClass.findAll(AssignExpr::class.java).let { allWrites ->
                                val ownWrites = allWrites.filter { assign ->
                                    val t = assign.target
                                    (t as? NameExpr)?.nameAsString == name || (t as? FieldAccessExpr)?.nameAsString == name
                                }
                                ownWrites.isNotEmpty() && ownWrites.all { w ->
                                    w.operator == AssignExpr.Operator.ASSIGN &&
                                        w.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java)
                                            .map { it.parentNode.orElse(null) === declaringClass }.orElse(false)
                                }
                            }
                        if (!inlineBufferOwned && !constructorAssigned) return false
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

    private fun isVirtualExtensionStorage(decl: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration?): Boolean =
        decl != null && (Neo2612LegacyToolboxStorage.isToolboxStorage(decl) || Neo2612LegacyProcessingStorage.isProcessingStorage(decl))

    private fun isSyncedStackHandler(type: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration): Boolean {
        val outer = type.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration ?: return false
        return type.getMethodsByName("whenContentsChange").size == 1 &&
            type.getMethodsByName("onContentsChanged").size == 1 &&
            outer.extendedTypes.singleOrNull()?.let {
                runCatching { it.resolve().asReferenceType().qualifiedName == RECIPE_WRAPPER }.getOrDefault(false)
            } == true
    }

    private fun isMountedObserverHandler(type: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration): Boolean {
        val outer = type.parentNode.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration ?: return false
        val onChange = type.getFieldByName("onChange").orElse(null) ?: return false
        if (!onChange.isPrivate || onChange.isFinal) return false
        if (runCatching { onChange.getVariable(0).type.resolve().describe() == "java.lang.Runnable" }.getOrDefault(false).not()) {
            return false
        }
        val base = outer.extendedTypes.singleOrNull()?.let {
            runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration }.getOrNull()
        } ?: return false
        return base.isAbstract && base.getFieldByName("wrapped").map { !it.isStatic && it.isFinal }.orElse(false)
    }

    private fun isAbstractFactoryMenuField(
        declaringClass: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration,
        callerClass: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration,
        fieldName: String
    ): Boolean {
        if (!declaringClass.isAbstract) return false
        val declFqn = declaringClass.fullyQualifiedName.orElse(null) ?: return false
        val isSubtype = callerClass === declaringClass || runCatching {
            callerClass.resolve().allAncestors.any { it.qualifiedName == declFqn }
        }.getOrDefault(false)
        if (!isSubtype) return false
        val writes = declaringClass.findAll(AssignExpr::class.java).filter { assign ->
            val t = assign.target
            (t as? NameExpr)?.nameAsString == fieldName || (t as? FieldAccessExpr)?.nameAsString == fieldName
        }
        if (writes.size != 1) return false
        val factoryCall = writes.single().value as? MethodCallExpr ?: return false
        val factoryMethod = declaringClass.getMethodsByName(factoryCall.nameAsString).singleOrNull {
            it.isAbstract && it.parameters.isEmpty() &&
                runCatching { it.type.resolve().describe() == STORAGE }.getOrDefault(false)
        }
        return factoryMethod != null && callerClass.getMethodsByName("saveData").isNotEmpty()
    }

    companion object {
        private const val STORAGE = "net.neoforged.neoforge.items.ItemStackHandler"
        private const val STACK = "net.minecraft.world.item.ItemStack"
        private const val RECIPE_WRAPPER = "net.neoforged.neoforge.items.wrapper.RecipeWrapper"

        fun isReadOnlySupplierHandler(type: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration): Boolean {
            val direct = type.extendedTypes.singleOrNull()?.let {
                runCatching { it.resolve().asReferenceType().qualifiedName == STORAGE }.getOrDefault(false)
            } ?: false
            if (!direct || type.fields.size != 1) return false
            val field = type.fields.single()
            if (field.isStatic || field.variables.size != 1) return false
            if (runCatching { field.getVariable(0).type.resolve().describe() == "java.util.function.Supplier<$STACK>" }.getOrDefault(false).not()) {
                return false
            }
            val setSlot = type.getMethodsByName("setStackInSlot").singleOrNull()
            val insert = type.getMethodsByName("insertItem").singleOrNull()
            return setSlot?.body?.orElse(null)?.statements?.isEmpty() == true &&
                (insert?.body?.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.toString() == "ItemStack.EMPTY"
        }

        fun isSmartDelegatingInventory(type: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration): Boolean {
            if (type.isInterface) return false
            val extendsRecipe = type.extendedTypes.singleOrNull()?.let {
                runCatching { it.resolve().asReferenceType().qualifiedName == RECIPE_WRAPPER }.getOrDefault(false)
            } ?: false
            if (!extendsRecipe) return false
            val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }.toSet()
            if (!impls.containsAll(setOf("net.minecraft.world.Container", "net.neoforged.neoforge.items.IItemHandlerModifiable",
                    "net.neoforged.neoforge.common.util.INBTSerializable"))) return false
            val wrappedField = type.getFieldByName("wrapped").orElse(null) ?: return false
            val delegateDecl = runCatching {
                wrappedField.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                    ?.toAst()?.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
            }.getOrNull() ?: return false
            return delegateDecl.getMethodsByName("whenContentsChange").size == 1 &&
                delegateDecl.extendedTypes.singleOrNull()?.let {
                    runCatching { it.resolve().asReferenceType().qualifiedName == STORAGE }.getOrDefault(false)
                } == true
        }

        fun isSmartDelegatingInventoryType(type: com.github.javaparser.resolution.types.ResolvedReferenceType): Boolean {
            val decl = runCatching {
                type.typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
            }.getOrNull()
            if (decl != null && isSmartDelegatingInventory(decl)) return true
            return type.allAncestors.any { anc ->
                val ancDecl = runCatching {
                    anc.typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
                }.getOrNull()
                ancDecl != null && isSmartDelegatingInventory(ancDecl)
            }
        }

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
