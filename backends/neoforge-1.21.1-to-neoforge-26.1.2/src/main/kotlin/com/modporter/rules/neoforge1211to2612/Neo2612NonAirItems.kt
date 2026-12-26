package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration

/**
 * Proof that an ItemLike given to a 1.21.1 item colour registration resolves to a real item, never `minecraft:air`.
 *
 * 1.21.1 `ItemColors#register` stored `itemlike.asItem()` (ItemColors.java:120-123); `Block#asItem` of a block without a
 * registered BlockItem is `Items.AIR` (26.1.2 Item.java:131-133, Block.java:558-564), and 1.21.1 `ItemColors#getColor`
 * looked colours up by `stack.getItem()` (:113-115), which is AIR for every empty stack, so such a colour ran for empty
 * stacks. The generated LegacyItemVisuals table keeps no AIR key, so every registered ItemLike must be proven non-AIR here:
 * - a value whose static type is an Item subtype other than Item and AirItem (the AIR instance's class is exactly AirItem,
 *   26.1.2 Items.java:64 `registerBlock(Blocks.AIR, AirItem::new)`);
 * - a vanilla `Items` constant other than `Items.AIR`;
 * - the value of a project registry holder whose DeferredRegister supplier creates a fresh object (never the AIR instance);
 * - a block for which the project registers a `new BlockItem(block, ..)` (BlockItem#registerBlocks maps the block to it in
 *   `Item.BY_BLOCK`; NeoForge's item registry callback runs it for every registered BlockItem), through a DeferredRegister
 *   of items declared in the class whose static initializer performs that registration and attached to a bus with
 *   `register(IEventBus)` (reading the register field initializes that class first, JLS 12.4.1, so its entries exist before
 *   RegisterEvent).
 */
internal class Neo2612NonAirItems(private val units: List<CompilationUnit>) {
    private val allClasses by lazy { units.flatMap { it.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java) } }
    private val classesByFqn by lazy { allClasses.mapNotNull { cls -> cls.fullyQualifiedName.orElse(null)?.let { it to cls } }.toMap() }
    private val classesBySimple by lazy { allClasses.groupBy { it.nameAsString } }
    private fun ancestors(type: ResolvedReferenceTypeDeclaration?): Set<String> = if (type == null) emptySet() else
        setOf(type.qualifiedName) + runCatching { type.getAllAncestors().map { it.qualifiedName } }.getOrDefault(emptyList())

    private fun typeOf(expression: Expression): ResolvedReferenceTypeDeclaration? = runCatching {
        expression.calculateResolvedType().asReferenceType().typeDeclaration.orElse(null)
    }.getOrNull()

    private fun unwrap(expression: Expression): Expression = if (expression is EnclosedExpr) unwrap(expression.inner) else expression

    private fun where(node: Node): String = node.findCompilationUnit().map { unit ->
        unit.primaryTypeName.orElse("?") + ".java"
    }.orElse("?") + ":" + node.begin.map { it.line }.orElse(0)

    /** The static field [expression] names, as `Owner.name`, or null. */
    private fun staticField(expression: Expression): Pair<String, ResolvedValueDeclaration>? {
        val held = unwrap(expression)
        if (held !is NameExpr && held !is FieldAccessExpr) return null
        val resolved = runCatching { if (held is NameExpr) held.resolve() else (held as FieldAccessExpr).resolve() }.getOrNull() ?: return null
        if (!resolved.isField) return null
        val field = resolved.asField()
        if (!field.isStatic) return null
        return "${field.declaringType().qualifiedName}.${field.name}" to resolved
    }

    /** The project declaration of a static field, or null. */
    private fun declarator(key: String): VariableDeclarator? = fields[key]

    private val fields: Map<String, VariableDeclarator> by lazy {
        units.flatMap { it.findAll(FieldDeclaration::class.java) }.filter { it.isStatic }.flatMap { field ->
            val owner = (field.parentNode.orElse(null) as? TypeDeclaration<*>)?.fullyQualifiedName?.orElse(null) ?: return@flatMap emptyList()
            field.variables.map { "$owner.${it.nameAsString}" to it }
        }.toMap()
    }

    /** Null when [argument] is proven to resolve to an item other than AIR, else why not. */
    fun reason(argument: Expression): String? {
        if (concreteItemMapArray(argument)) return null
        val resolvedType = runCatching { argument.calculateResolvedType() }.getOrNull()
        if (resolvedType != null && resolvedType.isArray) {
            val component = resolvedType.asArrayType().componentType
            val componentDecl = component.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
            return arrayReason(argument, componentDecl)
        }
        val type = resolvedType?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
            ?: return "`$argument` (${where(argument)}) has no resolvable reference type"
        val names = ancestors(type)
        return when {
            ITEM in names -> itemReason(argument, type.qualifiedName)
            BLOCK in names || DEFERRED_BLOCK in names -> blockReason(argument)
            else -> "`$argument` (${where(argument)}) is a ${type.qualifiedName}, neither an item nor a block"
        }
    }

    /** Map.values -> Stream.map(holder -> holder.get()) -> ItemLike[].
     * Keep the array construction and registration order intact. The concrete item
     * type excludes AIR even when a stream's inferred result type is erased.
     */
    fun concreteItemMapArray(argument: Expression): Boolean {
        fun link(expr: Expression?, method: String, arity: Int): MethodCallExpr? =
            (expr as? MethodCallExpr)?.takeIf { it.nameAsString == method && it.arguments.size == arity }
        val array = link(argument, "toArray", 1) ?: return false
        val constructor = array.getArgument(0) as? MethodReferenceExpr ?: return false
        if (!isItemArrayTarget(constructor)) return false
        val mapped = link(array.scope.orElse(null), "map", 1) ?: return false
        val mapper = mapped.getArgument(0) as? LambdaExpr ?: return false
        if (mapper.parameters.size != 1 || !mapper.parameters.single().type.isUnknownType ||
            !mapper.expressionBody.isPresent || !isHolderGetMapper(mapper)) return false
        val stream = link(mapped.scope.orElse(null), "stream", 0) ?: return false
        val values = link(stream.scope.orElse(null), "values", 0) ?: return false
        return runCatching {
            val map = values.scope.orElseThrow().calculateResolvedType().asReferenceType()
            if (map.qualifiedName != "java.util.Map") return false
            val holder = map.typeParametersValues()[1].asReferenceType()
            if (holder.qualifiedName != DEFERRED_ITEM) return false
            val item = holder.typeParametersValues().single().asReferenceType().typeDeclaration.orElseThrow()
            val family = ancestors(item)
            item.qualifiedName != ITEM && ITEM in family && AIR_ITEM !in family
        }.getOrDefault(false)
    }

    private fun arrayReason(argument: Expression, component: ResolvedReferenceTypeDeclaration?): String? {
        if (component == null || (ITEM !in ancestors(component) && component.qualifiedName != ITEM_LIKE)) {
            return "`$argument` (${where(argument)}) has no resolvable item array component type"
        }
        if (component.qualifiedName !in setOf(ITEM, AIR_ITEM, ITEM_LIKE) && ITEM in ancestors(component)) return null
        return when (val held = unwrap(argument)) {
            is com.github.javaparser.ast.expr.ArrayCreationExpr -> {
                val init = held.initializer.orElse(null)
                    ?: return "`$argument` (${where(argument)}) is an uninitialized item array whose elements are not proven"
                for (elem in init.values) {
                    reason(elem)?.let { return "`$argument` (${where(argument)}): $it" }
                }
                null
            }
            is MethodCallExpr -> holderStreamToArrayReason(argument, held)
            else -> "`$argument` (${where(argument)}) is an Item array whose elements this port cannot prove non-AIR"
        }
    }

    /**
     * Proves an array expression shaped like `HolderList.stream().map(DeferredHolder::get)[.toList()].toArray(new Item[0])`
     * reads only a project `private static final` holder collection owned by a bus-attached item-register class, and every
     * mutation on that collection across the project is `.add(holder)` of a freshly-registered item holder.
     */
    private fun holderStreamToArrayReason(root: Expression, call: MethodCallExpr): String? {
        if (call.nameAsString != "toArray" || call.arguments.size > 1) {
            return "`$root` (${where(root)}) is an Item array call this port cannot prove non-AIR"
        }
        if (call.arguments.size == 1 && !isItemArrayTarget(call.getArgument(0))) {
            return "`$root` (${where(root)}) has an unproven `toArray` target"
        }
        var chain = call.scope.orElse(null)?.let(::unwrap) as? MethodCallExpr
            ?: return "`$root` (${where(root)}) has no stream receiver"
        if (chain.nameAsString == "toList" && chain.arguments.isEmpty()) {
            chain = chain.scope.orElse(null)?.let(::unwrap) as? MethodCallExpr
                ?: return "`$root` (${where(root)}) has no stream receiver before `toList()`"
        } else if (chain.nameAsString == "collect" && chain.arguments.size == 1 && isListCollector(chain.getArgument(0))) {
            chain = chain.scope.orElse(null)?.let(::unwrap) as? MethodCallExpr
                ?: return "`$root` (${where(root)}) has no stream receiver before `collect(...)`"
        }
        if (chain.nameAsString != "map" || chain.arguments.size != 1 || !isHolderGetMapper(chain.getArgument(0))) {
            return "`$root` (${where(root)}) does not map holders with `get`/`value`"
        }
        val streamCall = chain.scope.orElse(null)?.let(::unwrap) as? MethodCallExpr
            ?: return "`$root` (${where(root)}) has no `.stream()` receiver"
        if (streamCall.nameAsString != "stream" || streamCall.arguments.isNotEmpty() || streamCall.scope.isEmpty) {
            return "`$root` (${where(root)}) does not stream a holder collection"
        }
        val listKey = collectionSourceField(streamCall.scope.get(), HashSet())
            ?: return "`$root` (${where(root)}) streams a collection not traced to a read-only view of a single project holder list"
        val fieldVar = declarator(listKey) ?: return "`$root` (${where(root)}): collection `$listKey` is not a project static field"
        val fieldDecl = fieldVar.parentNode.orElse(null) as? FieldDeclaration
        if (fieldDecl == null || !fieldDecl.isPrivate || !fieldDecl.isStatic || !fieldDecl.isFinal) {
            return "`$root` (${where(root)}): holder collection `$listKey` must be private static final"
        }
        val init = fieldVar.initializer.orElse(null)?.let(::unwrap)
        val emptyInit = (init is ObjectCreationExpr && init.arguments.isEmpty()) ||
            (init is MethodCallExpr && init.nameAsString == "of" && init.arguments.isEmpty()) ||
            (init is MethodCallExpr && init.nameAsString == "newArrayList" && init.arguments.isEmpty())
        if (!emptyInit) {
            return "`$root` (${where(root)}): holder collection `$listKey` must initialize cleanly to an empty collection"
        }
        val ownerClass = listKey.substringBeforeLast('.')
        if (ownerClass !in attachedOwners && attachedOwners.none { ownerClass.startsWith("$it.") }) {
            return "`$root` (${where(root)}): owner `$ownerClass` of `$listKey` has no bus-attached DeferredRegister"
        }
        val fieldName = listKey.substringAfterLast('.')
        val matchingRefs = units.flatMap { it.findAll(NameExpr::class.java) }.filter { ref ->
            if (ref.nameAsString != fieldName) return@filter false
            val parent = ref.parentNode.orElse(null)
            val fullExpr: Expression = if (parent is FieldAccessExpr && parent.nameAsString == fieldName) parent else ref
            staticField(fullExpr)?.first == listKey
        }
        var addedAny = false
        for (ref in matchingRefs) {
            val parent = ref.parentNode.orElse(null)
            val expr: Expression = if (parent is FieldAccessExpr && parent.nameAsString == fieldName) parent else ref
            val useParent = expr.parentNode.orElse(null)
            when {
                useParent is MethodCallExpr && useParent.scope.orElse(null) === expr -> when {
                    useParent.nameAsString in setOf("stream", "size", "isEmpty", "iterator") && useParent.arguments.isEmpty() -> Unit
                    useParent.nameAsString == "add" && useParent.arguments.size == 1 -> {
                        addedAny = true
                        holderElementReason(useParent.getArgument(0))?.let {
                            return "`$root` (${where(root)}): `$listKey.add(...)` at ${where(useParent)}: $it"
                        }
                    }
                    else -> return "`$root` (${where(root)}): unverified operation `${useParent.nameAsString}` on `$listKey`"
                }
                useParent is MethodCallExpr && isImmutableCopyCall(useParent, expr) -> Unit
                else -> return "`$root` (${where(root)}): `$listKey` escapes at ${where(expr)}"
            }
        }
        if (!addedAny) return "`$root` (${where(root)}): `$listKey` has no proven added item holders"
        return null
    }

    private fun isItemArrayTarget(arg: Expression): Boolean = when (val held = unwrap(arg)) {
        is com.github.javaparser.ast.expr.ArrayCreationExpr -> held.initializer.isEmpty && runCatching {
            val t = held.calculateResolvedType().asArrayType().componentType
            t.isReferenceType && t.asReferenceType().typeDeclaration.orElse(null)?.let {
                ITEM in ancestors(it) || it.qualifiedName == ITEM_LIKE
            } == true
        }.getOrDefault(false)
        is MethodReferenceExpr -> held.identifier == "new" && runCatching {
            val t = (held.scope as? com.github.javaparser.ast.expr.TypeExpr)?.type?.resolve()
            t != null && t.isArray && t.asArrayType().componentType.let { c ->
                c.isReferenceType && c.asReferenceType().typeDeclaration.orElse(null)?.let {
                    ITEM in ancestors(it) || it.qualifiedName == ITEM_LIKE
                } == true
            }
        }.getOrDefault(false)
        else -> false
    }

    private fun isListCollector(arg: Expression): Boolean {
        val call = unwrap(arg) as? MethodCallExpr ?: return false
        return call.arguments.isEmpty() && call.nameAsString in setOf("toList", "toUnmodifiableList") &&
            call.scope.map { it.toString().endsWith("Collectors") }.orElse(false)
    }

    private fun isImmutableCopyCall(call: MethodCallExpr, targetArg: Expression): Boolean =
        call.arguments.size == 1 && call.getArgument(0) === targetArg &&
            call.nameAsString in setOf("copyOf", "unmodifiableList", "unmodifiableCollection", "unmodifiableSet") &&
            call.scope.map {
                val s = it.toString()
                s.endsWith("ImmutableList") || s.endsWith("ImmutableSet") || s == "List" || s == "java.util.List" || s.endsWith("Collections")
            }.orElse(false)

    private fun isHolderGetMapper(arg: Expression): Boolean = when (val held = unwrap(arg)) {
        is MethodReferenceExpr -> held.identifier in setOf("get", "value")
        is LambdaExpr -> held.parameters.size == 1 && produced(held).let { res ->
            res.size == 1 && (unwrap(res.single()) as? MethodCallExpr)?.let { call ->
                call.nameAsString in setOf("get", "value") && call.arguments.isEmpty() &&
                    (call.scope.orElse(null) as? NameExpr)?.nameAsString == held.parameters.single().nameAsString
            } == true
        }
        else -> false
    }

    private fun collectionSourceField(expr: Expression, seen: MutableSet<MethodDeclaration>): String? {
        val held = unwrap(expr)
        staticField(held)?.first?.let { return it }
        val call = held as? MethodCallExpr ?: return null
        if (call.arguments.size == 1 && isImmutableCopyCall(call, call.getArgument(0))) {
            return collectionSourceField(call.getArgument(0), seen)
        }
        val method = resolveProjectStaticMethod(call) ?: return null
        if (!seen.add(method)) return null
        val returns = method.body.orElse(null)?.findAll(ReturnStmt::class.java)
            ?.filter { it.findAncestor(LambdaExpr::class.java).isEmpty } ?: return null
        if (returns.isEmpty()) return null
        val targets = returns.map { stmt ->
            val retExpr = stmt.expression.orElse(null) ?: return null
            collectionSourceField(retExpr, seen) ?: return null
        }.distinct()
        return targets.singleOrNull()
    }

    private fun holderElementReason(expr: Expression): String? {
        val held = unwrap(expr)
        staticField(held)?.first?.let { key ->
            val init = declarator(key)?.initializer?.orElse(null) ?: return "holder field `$key` has no initializer"
            return freshRegistration(init, HashSet(), requireAttachedItemRegister = true)
        }
        localValue(held)?.let { init ->
            return freshRegistration(init, HashSet(), requireAttachedItemRegister = true)
        }
        return freshRegistration(held, HashSet(), requireAttachedItemRegister = true)
    }

    private fun itemReason(argument: Expression, type: String): String? {
        if (type != ITEM && type != AIR_ITEM) return null
        staticField(argument)?.let { (key, _) ->
            if (key.startsWith("$ITEMS.")) return if (key == "$ITEMS.AIR") "`$argument` (${where(argument)}) is Items.AIR" else null
            // A project static final field holding a fresh instance creation is never the AIR instance.
            val variable = declarator(key)
            val field = variable?.parentNode?.orElse(null) as? FieldDeclaration
            if (field != null && field.isFinal && variable.initializer.map { unwrap(it) is ObjectCreationExpr }.orElse(false)) return null
        }
        // A local that is never reassigned holds its initializer's value.
        localValue(argument)?.let { value -> return reason(value)?.let { "`$argument` (${where(argument)}) = $it" } }
        // `holder.get()` over the holders of a never-written static final array (ConstructionWand's WANDS loop).
        elementHolders(argument)?.let { holders ->
            for (key in holders) {
                val initializer = declarator(key)?.initializer?.orElse(null) ?: return "`$argument` (${where(argument)}): element $key is no initialized project field"
                freshRegistration(initializer, HashSet())?.let { return "`$argument` (${where(argument)}): element $key: $it" }
            }
            return null
        }
        val holder = holderField(argument) ?: return "`$argument` (${where(argument)}) is an Item value this port cannot trace to a registration"
        val variable = declarator(holder) ?: run {
            if (isExternalItemHolder(argument)) return null
            return "`$argument` (${where(argument)}) reads $holder, which is no project field"
        }
        val initializer = variable.initializer.orElse(null) ?: return "$holder has no initializer"
        return freshRegistration(initializer, HashSet())?.let { "`$argument` (${where(argument)}): $it" }
    }

    /** External non-vanilla `DeferredItem` or `DeferredHolder<Item, ...>` fields always bind a Registries.ITEM key rather than Items.AIR. */
    internal fun isExternalItemHolder(argument: Expression): Boolean {
        val call = unwrap(argument) as? MethodCallExpr ?: return false
        val scope = call.scope.orElse(null) ?: return false
        val resolved = staticField(scope)?.second ?: return false
        if (!resolved.isField) return false
        val field = resolved.asField()
        val declaring = runCatching { field.declaringType() }.getOrNull() ?: return false
        if (declaring.qualifiedName.startsWith("net.minecraft.")) return false
        if (declaring.toAst().map { ast ->
            val cu = ast.findCompilationUnit().orElse(null)
            cu != null && units.any { it === cu }
        }.orElse(false)) return false
        val fieldType = runCatching { field.type.asReferenceType() }.getOrNull() ?: return false
        return when (fieldType.qualifiedName) {
            DEFERRED_ITEM -> true
            DEFERRED_HOLDER -> fieldType.typeParametersValues().firstOrNull()?.let {
                it.isReferenceType && it.asReferenceType().qualifiedName == ITEM
            } == true
            else -> false
        }
    }

    /** The initializer of the local variable [expression] names, when the local is never reassigned, or null. */
    private fun localValue(expression: Expression): Expression? {
        val name = unwrap(expression) as? NameExpr ?: return null
        val local = runCatching { name.resolve() }.getOrNull()
            as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserVariableDeclaration ?: return null
        val declarator = local.variableDeclarator
        if (declarator.parentNode.orElse(null)?.parentNode?.orElse(null) is com.github.javaparser.ast.stmt.ForEachStmt) return null
        val initializer = declarator.initializer.orElse(null) ?: return null
        val scope = declarator.findAncestor(BlockStmt::class.java).orElse(null) ?: return null
        val written = scope.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == declarator.nameAsString } ||
            scope.findAll(com.github.javaparser.ast.expr.UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString == declarator.nameAsString }
        return if (written) null else initializer
    }

    /**
     * The holder fields `x.get()`/`x.value()` can read when `x` is the variable of an enhanced for over a static final array
     * field initialized with an array initializer of static holder fields and never written element-wise, or null.
     */
    private fun elementHolders(argument: Expression): List<String>? {
        val call = unwrap(argument) as? MethodCallExpr ?: return null
        if (call.nameAsString !in setOf("get", "value") || call.arguments.isNotEmpty()) return null
        val variable = call.scope.orElse(null)?.let { unwrap(it) } as? NameExpr ?: return null
        val local = runCatching { variable.resolve() }.getOrNull()
            as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserVariableDeclaration ?: return null
        val loop = local.variableDeclarator.parentNode.orElse(null)?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.ForEachStmt ?: return null
        if (loop.body.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == variable.nameAsString }) return null
        val array = staticField(loop.iterable)?.first ?: return null
        val declaration = declarator(array) ?: return null
        val field = declaration.parentNode.orElse(null) as? FieldDeclaration ?: return null
        if (!field.isFinal) return null
        val initializer = declaration.initializer.map { unwrap(it) }.orElse(null)
        val values = when (initializer) {
            is com.github.javaparser.ast.expr.ArrayCreationExpr -> initializer.initializer.orElse(null)?.values ?: return null
            is com.github.javaparser.ast.expr.ArrayInitializerExpr -> initializer.values
            else -> return null
        }
        val writes = units.flatMap { it.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java) }.any { assignment ->
            (assignment.target as? com.github.javaparser.ast.expr.ArrayAccessExpr)?.let { staticField(it.name)?.first == array } == true
        }
        if (writes) return null
        return values.map { staticField(it)?.first ?: return null }
    }

    /** The static holder field read by `holder.get()`/`holder.value()`, or null. */
    private fun holderField(argument: Expression): String? {
        val call = unwrap(argument) as? MethodCallExpr ?: return null
        if (call.nameAsString !in setOf("get", "value") || call.arguments.isNotEmpty()) return null
        return call.scope.flatMap { scope -> java.util.Optional.ofNullable(staticField(scope)?.first) }.orElse(null)
    }

    /** A forwarded registration must return the actual holder, never a second,
     * unrelated supplier returned by a helper that also registers something. */
    fun ownsRegisteredItem(argument: Expression): Boolean {
        val variable = holderField(argument)?.let(::declarator) ?: return false
        val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: return false
        if (!field.isFinal) return false
        val initializer = variable.initializer.orElse(null) ?: return false
        return freshRegistration(initializer, hashSetOf(), requireAttachedItemRegister = true) == null
    }

    /** Registers attached to an IEventBus in project source, proving their holders register before color/setup events. */
    private val attachedRegisters: Set<String> by lazy {
        units.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { call ->
            call.nameAsString == "register" && call.arguments.size == 1 && runCatching {
                val method = call.resolve()
                method.declaringType().qualifiedName.startsWith(DEFERRED_REGISTER) && method.getParam(0).type.describe() == EVENT_BUS
            }.getOrDefault(false)
        }.mapNotNull { call -> call.scope.orElse(null)?.let { staticField(it)?.first } }.toSet()
    }

    /** Classes owning at least one IEventBus-attached DeferredRegister (completed static init before RegisterEvent). */
    private val attachedOwners: Set<String> by lazy {
        attachedRegisters.map { it.substringBeforeLast('.') }.toSet()
    }

    /** True when [expression] is a static field initialized by a bus-attached block DeferredRegister with no BlockItem. */
    fun isBlockHolderWithoutItem(expression: Expression): Boolean {
        val held = unwrap(expression)
        val key = holderField(held) ?: staticField(held)?.first ?: return false
        if (key in blockItems) return false
        val initializer = staticFieldInitializer(key) ?: return false
        return attachedBlockRegistration(initializer, HashSet())
    }

    private fun staticFieldInitializer(key: String): Expression? {
        val ownerName = key.substringBeforeLast('.')
        val fieldName = key.substringAfterLast('.')
        val declaration = units.flatMap { it.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java) }
            .firstOrNull { it.fullyQualifiedName.orElse(null) == ownerName } ?: return null
        val field = declaration.getFieldByName(fieldName).orElse(null) ?: return null
        if (!field.isStatic || !field.isFinal) return null
        return field.variables.firstOrNull { it.nameAsString == fieldName }?.initializer?.orElse(null)
    }

    private fun attachedBlockRegistration(initializer: Expression, seen: MutableSet<String>): Boolean {
        val call = unwrap(initializer) as? MethodCallExpr ?: return false
        val register = call.scope.orElse(null)?.let { staticField(it)?.first }?.takeIf { deferredRegister(it) }
        val resolved = runCatching { call.resolve() }.getOrNull()
        val owner = resolved?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
            ?: if (register != null) DEFERRED_REGISTER else null
        if (owner != null && owner.startsWith(DEFERRED_REGISTER)) {
            if (register == null || register !in attachedRegisters || itemRegister(register)) return false
            val supplier = when {
                call.nameAsString == "register" && call.arguments.size == 2 -> call.getArgument(1)
                else -> return false
            }
            return fresh(supplier)
        }
        val declaration = resolveProjectStaticMethod(call) ?: return false
        val signature = declaration.signature.toString() + "#" +
            declaration.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                .flatMap { it.fullyQualifiedName }.orElse("")
        if (!seen.add(signature)) return false
        val returns = declaration.findAll(ReturnStmt::class.java).filter { it.findAncestor(LambdaExpr::class.java).isEmpty }
        if (returns.isEmpty()) return false
        return returns.all { stmt -> stmt.expression.map { attachedBlockRegistration(it, seen) }.orElse(false) }
    }

    /** Resolves a call to a static method in project AST even when JavaParser fails on generic helper lambdas. */
    private fun resolveProjectStaticMethod(call: MethodCallExpr): MethodDeclaration? {
        val resolved = runCatching { call.resolve() }.getOrNull()
        val fromSolver = resolved?.let {
            runCatching { (it as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration)?.wrappedNode }.getOrNull()
        }
        if (fromSolver != null && fromSolver.isStatic) return fromSolver
        val targetOwner: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration? = when (val scope = call.scope.orElse(null)) {
            null -> call.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null)
            else -> runCatching {
                call.findCompilationUnit().flatMap { cu ->
                    val wanted = scope.toString()
                    val found = classesByFqn[wanted] ?: classesBySimple[wanted].orEmpty().firstOrNull { cls ->
                        val fqn = cls.fullyQualifiedName.orElse(null)
                        cu.packageDeclaration.map { it.nameAsString }.orElse("") == fqn?.substringBeforeLast('.', "") ||
                            cu.imports.any { !it.isStatic && (it.nameAsString == fqn || (it.isAsterisk && it.nameAsString == fqn?.substringBeforeLast('.', ""))) }
                    }
                    java.util.Optional.ofNullable(found)
                }.orElse(null)
            }.getOrNull()
        }
        var current: Node? = targetOwner
        while (current is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration) {
            val candidates = current.methods.filter {
                it.isStatic && it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size
            }
            if (candidates.size == 1) return candidates.single()
            if (call.scope.isPresent) break
            current = current.parentNode.orElse(null)
        }
        return null
    }

    /** Null when [initializer] is a DeferredRegister registration whose supplier creates a fresh object, else why not. */
    private fun freshRegistration(
        initializer: Expression,
        seen: MutableSet<String>,
        params: Map<String, Expression> = emptyMap(),
        requireAttachedItemRegister: Boolean = false
    ): String? {
        val call = unwrap(initializer) as? MethodCallExpr ?: return "`$initializer` is not a registration"
        // The solver can leave a registration with a constructor reference unresolved among DeferredRegister's overloads; its
        // receiver, a project DeferredRegister field, decides the owner then.
        val register = call.scope.orElse(null)?.let { staticField(it)?.first }?.takeIf { deferredRegister(it) }
        val method = runCatching { call.resolve() }.getOrNull()
        val owner = method?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() } ?: if (register != null) DEFERRED_REGISTER else null
        if (owner != null && owner.startsWith(DEFERRED_REGISTER)) {
            if (requireAttachedItemRegister && (register == null || register !in attachedRegisters || !itemRegister(register))) {
                return "`$call` does not register on a bus-attached item DeferredRegister"
            }
            val supplier = when {
                call.nameAsString == "register" && call.arguments.size == 2 -> call.getArgument(1)
                call.nameAsString == "registerItem" && call.arguments.size in 2..3 -> call.getArgument(1)
                else -> return "`$call` is no supplier registration this port classifies"
            }
            return if (fresh(supplier, params)) null else "the supplier `$supplier` of `$call` does not create a fresh object"
        }
        val bound = (method?.let {
            runCatching { (it as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration)?.wrappedNode }.getOrNull()
        }) ?: resolveProjectStaticMethod(call)
            ?: return if (method == null) "`$call` does not resolve" else "`$call` is neither a DeferredRegister registration nor a project method"
        // A solver-owned parse need not have its own symbol resolver. Rebind a
        // unique helper to the compilation unit being migrated for the local lookup.
        val declaringClass = bound.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
            .flatMap { it.fullyQualifiedName }.orElse(null)?.let(classesByFqn::get)
        val declaration = declaringClass?.methods?.singleOrNull {
            it.nameAsString == bound.nameAsString && it.parameters.size == bound.parameters.size &&
                it.signature == bound.signature
        } ?: bound
        if (requireAttachedItemRegister && (!declaration.isStatic || declaringClass == null))
            return "`$call` has no static project registration owner"
        val signature = method?.let { runCatching { it.qualifiedSignature }.getOrNull() }
            ?: (declaration.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                .flatMap { it.fullyQualifiedName }.orElse("") + "#" + declaration.nameAsString + "/" + declaration.parameters.size)
        if (!seen.add(signature)) return "`$call` recurses"
        val nextParams = declaration.parameters.withIndex().mapNotNull { (idx, p) ->
            val arg = call.arguments.getOrNull(idx) ?: return@mapNotNull null
            val assigned = declaration.body.map { b ->
                b.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == p.nameAsString }
            }.orElse(true)
            if (assigned) return@mapNotNull null
            val forwarded = (unwrap(arg) as? NameExpr)?.let { params[it.nameAsString] } ?: arg
            p.nameAsString to forwarded
        }.toMap()
        val returns = declaration.findAll(ReturnStmt::class.java).filter { it.findAncestor(LambdaExpr::class.java).isEmpty }
        if (returns.isEmpty()) return "${declaration.nameAsString} returns nothing"
        for (statement in returns) {
            val value = statement.expression.orElse(null) ?: return "${declaration.nameAsString} returns no value"
            val origin = localValue(value) ?: value
            freshRegistration(origin, seen, nextParams, requireAttachedItemRegister)?.let { return "${declaration.nameAsString}: $it" }
        }
        return null
    }

    /** A supplier whose every result is a fresh instance creation (`X::new`, `() -> new X(..)`). */
    private fun fresh(supplier: Expression, params: Map<String, Expression> = emptyMap()): Boolean = when (val held = unwrap(supplier)) {
        is NameExpr -> params[held.nameAsString]?.let { fresh(it) } == true
        is MethodReferenceExpr -> held.identifier == "new"
        is LambdaExpr -> produced(held).let { values -> values.isNotEmpty() && values.all { unwrap(it) is ObjectCreationExpr } }
        else -> false
    }

    /** The expressions a lambda yields: its expression body, or the values of its own return statements. */
    private fun produced(lambda: LambdaExpr): List<Expression> = when (val body = lambda.body) {
        is ExpressionStmt -> listOf(body.expression)
        is BlockStmt -> body.findAll(ReturnStmt::class.java).filter { it.findAncestor(LambdaExpr::class.java).orElse(null) === lambda }
            .map { it.expression.orElse(null) ?: return emptyList() }
        else -> emptyList()
    }

    private fun blockReason(argument: Expression): String? {
        val key = holderField(argument) ?: staticField(argument)?.first
            ?: return "`$argument` (${where(argument)}) is a block this port cannot trace to a registry holder"
        if (key.startsWith("$BLOCKS.")) return "`$argument` (${where(argument)}) is a vanilla block, whose item this port does not prove"
        return if (key in blockItems) null
        else "`$argument` (${where(argument)}) is a block with no proven registered BlockItem (1.21.1 put its colour under minecraft:air, where it ran for empty stacks)"
    }

    /** Block holder keys for which the project registers a BlockItem through a bus-attached DeferredRegister of items. */
    private val blockItems: Set<String> by lazy {
        val attached = attachedRegisters
        val result = HashSet<String>()
        for (creation in units.flatMap { it.findAll(ObjectCreationExpr::class.java) }) {
            val blockIndex = blockParameter(creation) ?: continue
            val block = creation.arguments.getOrNull(blockIndex) ?: continue
            val lambda = creation.parentNode.orElse(null).let { parent ->
                when (parent) {
                    is LambdaExpr -> parent
                    is ExpressionStmt -> parent.parentNode.orElse(null) as? LambdaExpr
                    is ReturnStmt -> parent.findAncestor(LambdaExpr::class.java).orElse(null)
                    else -> null
                }
            } ?: continue
            if (produced(lambda).none { unwrap(it) === creation } || produced(lambda).size != 1) continue
            val parentCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: continue
            val register = parentCall.scope.orElse(null)?.let { staticField(it)?.first }
            val method = runCatching { parentCall.resolve() }.getOrNull()
            val owner = method?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
                ?: register?.let { DEFERRED_REGISTER.takeIf { deferredRegister(register) } }
            if (parentCall.arguments.size >= 2 && parentCall.getArgument(1) === lambda &&
                parentCall.nameAsString in setOf("register", "registerItem") &&
                register != null && owner != null && owner.startsWith(DEFERRED_REGISTER) &&
                register in attached && itemRegister(register)
            ) {
                for ((key, runs) in blockKeys(block, parentCall)) if (runs in attachedOwners) result += key
                continue
            }
            // Also accept a co-registration helper taking a Function<BlockHolder, BlockItem> lambda (`ret -> new BlockItem(ret.get(), ...)`).
            for ((key, runs) in coRegistrationKeys(lambda, block, parentCall, attached)) {
                if (runs in attachedOwners) result += key
            }
        }
        result
    }

    /** Whether the static field [key] is a DeferredRegister of items. */
    private fun itemRegister(key: String): Boolean {
        val variable = declarator(key) ?: return false
        val type = runCatching { variable.type.resolve().describe() }.getOrNull() ?: return false
        return type == "$DEFERRED_REGISTER.Items" || type == "$DEFERRED_REGISTER<$ITEM>"
    }

    /** Whether the static field [key] is a project DeferredRegister (of any registry). */
    private fun deferredRegister(key: String): Boolean {
        val variable = declarator(key) ?: return false
        val type = runCatching { variable.type.resolve().erasure().describe() }.getOrNull() ?: return false
        return type.startsWith(DEFERRED_REGISTER)
    }

    private fun vanillaBlockItemParam(owner: String, params: Int): Int? = when (owner) {
        BLOCK_ITEM,
        "net.minecraft.world.item.DoubleHighBlockItem",
        "net.minecraft.world.item.PlaceOnWaterBlockItem",
        "net.minecraft.world.item.ScaffoldingBlockItem" -> if (params == 2) 0 else null
        "net.minecraft.world.item.StandingAndWallBlockItem" -> if (params == 4) 0 else null
        else -> null
    }

    /** The argument index of [creation] that becomes the BlockItem's block: BlockItem itself, a vanilla subclass, or a project subclass chaining to it. */
    private fun blockParameter(creation: ObjectCreationExpr, depth: Int = 0): Int? {
        if (depth > 8) return null
        if (creation.anonymousClassBody.isEmpty) {
            val constructor = runCatching { creation.resolve() }.getOrNull()
            val owner = constructor?.let { runCatching { it.declaringType().qualifiedName }.getOrNull() }
            if (owner != null) {
                vanillaBlockItemParam(owner, constructor.numberOfParams)?.let { return it }
                val declaration = runCatching {
                    (constructor as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserConstructorDeclaration<*>)?.wrappedNode
                }.getOrNull()
                if (declaration != null) return superBlockParameter(declaration, depth)
            }
        }
        val superDecl = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: return null
        val superName = runCatching { superDecl.qualifiedName }.getOrNull() ?: return null
        vanillaBlockItemParam(superName, creation.arguments.size)?.let { return it }
        val ast = (superDecl as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration)?.wrappedNode ?: return null
        val matching = ast.constructors.filter { it.parameters.size == creation.arguments.size }
        return if (matching.size == 1) superBlockParameter(matching.single(), depth) else null
    }

    private fun superBlockParameter(constructor: ConstructorDeclaration, depth: Int): Int? {
        if (depth > 8) return null
        val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return null
        val target = runCatching { invocation.resolve() }.getOrNull() ?: return null
        val owner = runCatching { target.declaringType().qualifiedName }.getOrNull() ?: return null
        val index = vanillaBlockItemParam(owner, target.numberOfParams) ?: run {
            val declaration = runCatching {
                (target as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserConstructorDeclaration<*>)?.wrappedNode
            }.getOrNull() ?: return null
            superBlockParameter(declaration, depth + 1) ?: return null
        }
        val argument = invocation.arguments.getOrNull(index)?.let { unwrap(it) } as? NameExpr ?: return null
        val parameter = constructor.parameters.indexOfFirst { it.nameAsString == argument.nameAsString }
        return parameter.takeIf { it >= 0 }
    }

    /** Block keys reached via a co-registration helper `H(..., Function<Holder, BlockItem> item)`. */
    private fun coRegistrationKeys(
        lambda: LambdaExpr,
        block: Expression,
        helperCall: MethodCallExpr,
        attached: Set<String>
    ): List<Pair<String, String>> {
        val param = lambda.parameters.singleOrNull()?.nameAsString ?: return emptyList()
        val held = unwrap(block)
        val receiver = (held as? MethodCallExpr)?.takeIf { it.nameAsString in setOf("get", "value") && it.arguments.isEmpty() }?.scope?.orElse(null)
            ?: held
        if ((receiver as? NameExpr)?.nameAsString != param) return emptyList()
        val argIndex = helperCall.arguments.indexOfFirst { it === lambda }
        if (argIndex < 0) return emptyList()
        val helperMethod = resolveProjectStaticMethod(helperCall) ?: return emptyList()
        val fnParam = helperMethod.parameters.getOrNull(argIndex)?.nameAsString ?: return emptyList()
        val appliedVars = helperMethod.findAll(MethodCallExpr::class.java).mapNotNull { itemReg ->
            if (itemReg.arguments.size < 2 || itemReg.nameAsString !in setOf("register", "registerItem")) return@mapNotNull null
            val reg = itemReg.scope.orElse(null)?.let { staticField(it)?.first } ?: return@mapNotNull null
            if (reg !in attached || !itemRegister(reg)) return@mapNotNull null
            val itemLambda = itemReg.getArgument(1) as? LambdaExpr ?: return@mapNotNull null
            val sole = produced(itemLambda).singleOrNull()?.let { unwrap(it) } as? MethodCallExpr ?: return@mapNotNull null
            if (sole.nameAsString != "apply" || sole.arguments.size != 1) return@mapNotNull null
            if ((sole.scope.orElse(null) as? NameExpr)?.nameAsString != fnParam) return@mapNotNull null
            (unwrap(sole.getArgument(0)) as? NameExpr)?.nameAsString
        }.toSet()
        if (appliedVars.isEmpty()) return emptyList()
        val retVars = helperMethod.findAll(VariableDeclarator::class.java).filter { decl ->
            if (decl.nameAsString !in appliedVars) return@filter false
            val regCall = decl.initializer.orElse(null)?.let { unwrap(it) } as? MethodCallExpr ?: return@filter false
            val reg = regCall.scope.orElse(null)?.let { staticField(it)?.first } ?: return@filter false
            reg in attached && !itemRegister(reg)
        }.map { it.nameAsString }.toSet()
        if (helperMethod.findAll(ReturnStmt::class.java).none { stmt ->
                stmt.expression.map { (unwrap(it) as? NameExpr)?.nameAsString in retVars }.orElse(false)
            }
        ) return emptyList()
        return methodCallKeys(helperCall, HashSet())
    }

    /** Static field keys receiving the return value of [call] directly or through static wrapper helpers. */
    private fun methodCallKeys(call: MethodCallExpr, seen: MutableSet<MethodDeclaration>): List<Pair<String, String>> {
        staticInitializerOwner(call)?.let { ownerClass ->
            val variable = call.findAncestor(VariableDeclarator::class.java).orElse(null) ?: return@let
            return listOf("$ownerClass.${variable.nameAsString}" to ownerClass)
        }
        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return emptyList()
        if (!enclosing.isStatic || !seen.add(enclosing)) return emptyList()
        if (enclosing.findAll(ReturnStmt::class.java).none { stmt -> stmt.expression.map { unwrap(it) === call }.orElse(false) }) {
            return emptyList()
        }
        val results = ArrayList<Pair<String, String>>()
        for (caller in units.flatMap { it.findAll(MethodCallExpr::class.java) }) {
            if (caller.nameAsString != enclosing.nameAsString || caller.arguments.size != enclosing.parameters.size) continue
            if (resolveProjectStaticMethod(caller) === enclosing) {
                results += methodCallKeys(caller, seen)
            }
        }
        return results
    }

    /**
     * Block holder keys that [block] (a BlockItem's block argument inside [registration]) denotes, each with the class whose
     * static initializer performs the registration: a holder read in a static field initializer, or a parameter of the project
     * method returning [registration], mapped through that method's calls in static field initializers.
     */
    private fun blockKeys(block: Expression, registration: MethodCallExpr): List<Pair<String, String>> {
        var held = unwrap(block)
        while (true) {
            val node = held
            if (node is MethodCallExpr && node.nameAsString == "requireNonNull" && node.arguments.size == 1 &&
                runCatching { node.resolve().declaringType().qualifiedName }.getOrNull() == "java.util.Objects"
            ) {
                held = unwrap(node.getArgument(0))
            } else break
        }
        val direct = holderField(held) ?: staticField(held)?.first
        if (direct != null) return staticInitializerOwner(registration)?.let { listOf(direct to it) } ?: emptyList()
        val name = ((held as? MethodCallExpr)?.takeIf { it.nameAsString in setOf("get", "value") && it.arguments.isEmpty() }?.scope?.orElse(null) ?: held)
            as? NameExpr ?: return emptyList()
        val method = registration.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return emptyList()
        if (!method.isStatic) return emptyList()
        val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull()
        val matchingCalls = units.flatMap { it.findAll(MethodCallExpr::class.java) }
            .filter { it.nameAsString == method.nameAsString && it.arguments.size == method.parameters.size }
            .filter { call ->
                (signature != null && runCatching { call.resolve().qualifiedSignature }.getOrNull() == signature) ||
                    resolveProjectStaticMethod(call) === method
            }
        val index = method.parameters.indexOfFirst { it.nameAsString == name.nameAsString }
        if (index >= 0) {
            if (method.findAll(ReturnStmt::class.java).none { statement -> statement.expression.map { unwrap(it) === registration }.orElse(false) }) return emptyList()
            return matchingCalls.mapNotNull { call ->
                val key = staticField(call.getArgument(index))?.first ?: return@mapNotNull null
                staticInitializerOwner(call)?.let { key to it }
            }
        }
        // Co-registration helper returning a local block holder:
        // `DeferredHolder<Block, T> ret = BLOCKS.register(name, block); ITEMS.register(name, () -> new ...BlockItem(ret.get(), ...)); return ret;`
        if (registration.findAncestor(LambdaExpr::class.java).isPresent) return emptyList()
        val topStmt = (registration.parentNode.orElse(null) as? ExpressionStmt)
            ?: ((registration.parentNode.orElse(null) as? VariableDeclarator)
                ?.takeIf { it.initializer.orElse(null) === registration }
                ?.parentNode?.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr)
                ?.parentNode?.orElse(null) as? ExpressionStmt
        if (topStmt?.parentNode?.orElse(null) !== method.body.orElse(null)) return emptyList()
        val retDecl = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == name.nameAsString } ?: return emptyList()
        val reassigned = method.body.map { body ->
            body.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name.nameAsString }
        }.orElse(true)
        if (reassigned) return emptyList()
        val init = retDecl.initializer.orElse(null) ?: return emptyList()
        val regCall = unwrap(init) as? MethodCallExpr
        val reg = regCall?.scope?.orElse(null)?.let { staticField(it)?.first }
        if (!((reg != null && reg in attachedRegisters && !itemRegister(reg)) || attachedBlockRegistration(init, HashSet()))) return emptyList()
        val returns = method.findAll(ReturnStmt::class.java).filter { it.findAncestor(LambdaExpr::class.java).isEmpty }
        if (returns.isEmpty() || returns.any { stmt -> stmt.expression.map { (unwrap(it) as? NameExpr)?.nameAsString != name.nameAsString }.orElse(true) }) {
            return emptyList()
        }
        return matchingCalls.flatMap { call -> methodCallKeys(call, HashSet()) }
    }

    /** The class whose static field initializer evaluates [node] directly (not inside a lambda), or null. */
    private fun staticInitializerOwner(node: Node): String? {
        if (node.findAncestor(LambdaExpr::class.java).isPresent) return null
        val variable = node.findAncestor(VariableDeclarator::class.java).orElse(null) ?: return null
        val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: return null
        if (!field.isStatic) return null
        if (variable.initializer.map { unwrap(it) === node }.orElse(false).not()) return null
        return (field.parentNode.orElse(null) as? TypeDeclaration<*>)?.fullyQualifiedName?.orElse(null)
    }

    companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val ITEM_LIKE = "net.minecraft.world.level.ItemLike"
        const val AIR_ITEM = "net.minecraft.world.item.AirItem"
        const val ITEMS = "net.minecraft.world.item.Items"
        const val BLOCK = "net.minecraft.world.level.block.Block"
        const val BLOCKS = "net.minecraft.world.level.block.Blocks"
        const val BLOCK_ITEM = "net.minecraft.world.item.BlockItem"
        const val DEFERRED_REGISTER = "net.neoforged.neoforge.registries.DeferredRegister"
        const val DEFERRED_HOLDER = "net.neoforged.neoforge.registries.DeferredHolder"
        const val DEFERRED_BLOCK = "net.neoforged.neoforge.registries.DeferredBlock"
        const val DEFERRED_ITEM = "net.neoforged.neoforge.registries.DeferredItem"
        const val EVENT_BUS = "net.neoforged.bus.api.IEventBus"
    }
}
