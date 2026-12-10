package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserConstructorDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserParameterDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserVariableDeclaration
import com.modporter.core.pipeline.ReportNote
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Advancement icons that 1.21.1 built as ItemStacks while a class initialized (lead decision, datagen round 5).
 *
 * 26.1.2 `DisplayInfo` holds an `ItemStackTemplate` (DisplayInfo.java:16,32; Advancement.Builder#display(ItemStackTemplate, ..),
 * Advancement.java:141), which names an item holder, a count and a component patch and needs no bound components, while
 * every non-empty ItemStack does. An icon is rewritten from the source when its whole flow is proven:
 * - the value reaching `Advancement.Builder#display` arg 0 flows only through project fields, locals, parameters (every
 *   call site of a non-overridable project method) and returns (of a project method with that single caller), each read
 *   only to pass the value on, as `getItem()` (-> `item().value()`), or, for a local, as statement `set`/`remove` component
 *   edits (a patch-only helper);
 * - every leaf is `new ItemStack(item[, count])`, Registrate `ItemProviderEntry#asStack([count])` (`new ItemStack(this[,
 *   count])`), or a call of a static project method whose only statement returns such a creation (inlined at the call);
 * - every leaf item is proven a real item, never minecraft:air (ItemStackTemplate refuses AIR; 1.21.1 could not save an
 *   empty icon either): a Registrate ItemEntry, a project Item subclass static type, a vanilla `Items` constant other than
 *   AIR, a vanilla block that is the primary block of a same-named `Items` block item in both versions, a Registrate
 *   BlockEntry whose builder chain (or a project transformer it applies) calls `item`/`simpleItem`, an entry of a
 *   colour-indexed project list filled by such a chain, or `getBucket()` of a Registrate FluidEntry whose chain calls
 *   `bucket()`; every parameter is followed to all its arguments.
 * A patch-only helper becomes the generated LegacyIconStack; the recorder replays its template through
 * `normalize`, which drops each patch entry equal to the item's default as `ItemStack#set/remove` did
 * (PatchedDataComponentMap.java:67-93), with defaults from `BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(registries)`.
 * Anything not proven is left to the early-stack analysis, which fails closed.
 */
internal class Neo2612AdvancementIcons(private val units: List<CompilationUnit>, private val types: TypeSolver,
                                       private val recorded: (MethodCallExpr) -> Boolean) {
    data class Key(val unit: String, val line: Int, val column: Int, val endLine: Int, val endColumn: Int, val kind: String)

    private class Unproven(message: String) : RuntimeException(message)

    private val exempted: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())

    /** A leaf this rule turns into a template: no ItemStack is built there any more. */
    fun exempt(node: Node): Boolean = node in exempted

    val failures = mutableListOf<String>()
    private val proofs = mutableListOf<String>()
    fun notes(): List<ReportNote> = proofs.map { ReportNote("Advancement icon templates", it) }

    private val templateTypes = HashSet<Key>()
    private val patchTypes = HashSet<Key>()
    private val leaves = HashMap<Key, Boolean>()
    private val itemReads = HashSet<Key>()
    private val patchOutputs = HashSet<Key>()
    private val inlines = HashMap<Key, String>()

    /** Whether a converted icon uses the generated LegacyIconStack. */
    var patches = false
        private set

    private fun unitKey(node: Node): String = node.findCompilationUnit().map { cu ->
        cu.packageDeclaration.map { it.nameAsString }.orElse("") + ":" + (cu.primaryTypeName.orElse(null) ?: cu.types.firstOrNull()?.nameAsString ?: "")
    }.orElse("")

    private fun key(node: Node, unit: String = unitKey(node)) = node.range.get().let {
        Key(unit, it.begin.line, it.begin.column, it.end.line, it.end.column, node.javaClass.simpleName)
    }

    private fun where(node: Node) = "${unitKey(node).replace(':', '.').trimStart('.')}:${node.begin.map { it.line }.orElse(0)}"

    private fun unwrap(expression: Expression): Expression = when (expression) {
        is EnclosedExpr -> unwrap(expression.inner)
        is CastExpr -> unwrap(expression.expression)
        else -> expression
    }

    private val calls by lazy { units.flatMap { it.findAll(MethodCallExpr::class.java) }.groupBy { it.nameAsString } }
    private val references by lazy { units.flatMap { it.findAll(MethodReferenceExpr::class.java) }.groupBy { it.identifier } }
    private val creations by lazy { units.flatMap { it.findAll(ObjectCreationExpr::class.java) } }
    private val assignments by lazy { units.flatMap { it.findAll(AssignExpr::class.java) } }
    private val names: Map<String, List<Expression>> by lazy {
        units.flatMap { unit -> unit.findAll(Expression::class.java).filter { it is NameExpr || it is FieldAccessExpr } }.groupBy { nameOf(it) }
    }
    private val typeIndex: Map<String, TypeDeclaration<*>> by lazy {
        units.flatMap { it.findAll(TypeDeclaration::class.java) }.mapNotNull { type -> type.fullyQualifiedName.orElse(null)?.let { it to type } }.toMap()
    }
    /** vanilla-block-items.json (shared with Neo2612ToolMaterials): Blocks field -> the block item id both versions register for it. */
    private val vanillaBlocks: Set<String> by lazy {
        val data = Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-block-items.json"))
            .bufferedReader().use { it.readText() }).jsonObject
        data.getValue("blocks").jsonObject.filterValues { it.jsonPrimitive.content != "minecraft:air" }.keys
    }

    private fun nameOf(expression: Expression): String = when (expression) {
        is NameExpr -> expression.nameAsString
        is FieldAccessExpr -> expression.nameAsString
        else -> ""
    }

    private fun resolve(call: MethodCallExpr): ResolvedMethodDeclaration? = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()

    private fun owner(method: ResolvedMethodDeclaration): String = runCatching { method.declaringType().qualifiedName }.getOrDefault("?")

    /**
     * This analysis's own node for a declaration the solver returned: the type solver parses other files into compilation units
     * of its own, so a declaration reached across files is mapped back by unit and position.
     */
    private val ownNodes: Map<Key, Node> by lazy {
        units.flatMap { unit -> unit.findAll(CallableDeclaration::class.java) + unit.findAll(VariableDeclarator::class.java) + unit.findAll(Parameter::class.java) }
            .associateBy { key(it) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Node> own(node: T?): T? = node?.let { runCatching { ownNodes[key(it)] as? T }.getOrNull() }

    private fun declaration(method: ResolvedMethodDeclaration?): MethodDeclaration? = own((method as? JavaParserMethodDeclaration)?.wrappedNode)

    /** The project declaration a name or field access denotes: a field or local VariableDeclarator, or a Parameter. */
    private fun declared(expression: Expression): Node? = runCatching {
        when (val resolved = if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve()) {
            is JavaParserFieldDeclaration -> own(resolved.variableDeclarator)
            is JavaParserParameterDeclaration -> own(resolved.wrappedNode)
            // A local variable: its wrapped node is the declaration expression, the declarator is the variable itself.
            is JavaParserVariableDeclaration -> own(resolved.variableDeclarator)
            else -> null
        }
    }.getOrNull()

    private fun staticFieldKey(expression: Expression): String? {
        val held = unwrap(expression)
        if (held !is NameExpr && held !is FieldAccessExpr) return null
        val field = runCatching { if (held is NameExpr) held.resolve() else (held as FieldAccessExpr).resolve() }.getOrNull() ?: return null
        if (!field.isField || !field.asField().isStatic) return null
        return "${field.asField().declaringType().qualifiedName}.${field.name}"
    }

    private fun typeName(expression: Expression): String? = runCatching { Neo2612Resolution.type(expression, types).erasure().describe() }.getOrNull()

    // ---- Analysis --------------------------------------------------------------------------------------------------------

    /** `new ItemStack(item).getItem()` / `entry.asStack().getItem()` sites that read only the item: `(item).asItem()`. */
    private val transientReads = HashSet<Key>()

    /**
     * A stack built only to read its item. 1.21.1 `new ItemStack(ItemLike)` stores `item.asItem()` with count 1, and getItem()
     * returns it, or AIR when it is AIR (an empty stack's item; ItemStack.java isEmpty/getItem), which `asItem()` is then too;
     * Registrate `ItemProviderEntry#asStack()` is `new ItemStack(this)`. So the read is `(item).asItem()` exactly, and no
     * ItemStack is built (26.1.2 builds none before item components are bound).
     */
    private fun transientItems() {
        for (read in calls["getItem"].orEmpty()) {
            if (read.arguments.isNotEmpty()) continue
            val scope = read.scope.orElse(null)?.let { unwrap(it) } ?: continue
            val item = when (scope) {
                is ObjectCreationExpr -> runCatching { creationItem(scope) }.getOrNull()?.takeIf { scope.arguments.size == 1 } ?: continue
                is MethodCallExpr -> {
                    if (scope.nameAsString != "asStack" || scope.arguments.isNotEmpty() || !scope.scope.isPresent) continue
                    val method = resolve(scope) ?: continue
                    if (!owner(method).startsWith(REGISTRATE_ENTRIES)) continue
                    scope.scope.get()
                }
                else -> continue
            }
            val itemType = typeName(item) ?: continue
            if (!runCatching { Neo2612Resolution.type(item, types).asReferenceType().typeDeclaration.get().getAllAncestors()
                    .any { it.qualifiedName == "net.minecraft.world.level.ItemLike" } || itemType == "net.minecraft.world.level.ItemLike" }.getOrDefault(false)) continue
            transientReads += key(read)
            exempted += scope
            proofs += "`$read` (${where(read)}) reads only the item of a stack it builds; it becomes `$item.asItem()` (1.21.1 `new ItemStack(ItemLike)` " +
                "keeps `asItem()` at count 1 and getItem() returns it, AIR included), and no ItemStack is built"
        }
    }

    fun analyze() {
        transientItems()
        for (call in calls["display"].orEmpty()) {
            if (call.arguments.size != 8) continue
            val method = resolve(call) ?: continue
            if (owner(method) != ADVANCEMENT_BUILDER || runCatching { method.getParam(0).type.describe() }.getOrNull() != ITEM_STACK) continue
            try {
                val flow = Flow()
                flow.produce(call.getArgument(0))
                if (flow.leaves.isEmpty() && flow.inlined.isEmpty()) continue
                flow.validate(call)
                commit(call, flow)
            } catch (failure: Unproven) {
                failures += "the icon of `display` at ${where(call)} stays an ItemStack: ${failure.message}"
            } catch (failure: RuntimeException) {
                failures += "the icon of `display` at ${where(call)} stays an ItemStack: ${failure.javaClass.simpleName}: ${failure.message}"
            }
        }
    }

    private inner class Flow {
        val vars: MutableSet<Node> = Collections.newSetFromMap(IdentityHashMap())
        val returns: MutableSet<MethodDeclaration> = Collections.newSetFromMap(IdentityHashMap())
        val producers: MutableSet<Expression> = Collections.newSetFromMap(IdentityHashMap())
        /** Leaf -> its item expression. */
        val leaves = IdentityHashMap<Expression, Expression>()
        /** Inlined call -> the creation the callee returns. */
        val inlined = IdentityHashMap<MethodCallExpr, ObjectCreationExpr>()
        val patched: MutableSet<VariableDeclarator> = Collections.newSetFromMap(IdentityHashMap())
        val getItems = mutableListOf<MethodCallExpr>()
        val outputs = mutableListOf<Expression>()
        val items = mutableListOf<String>()

        fun produce(expression: Expression) {
            val value = unwrap(expression)
            if (!producers.add(value)) return
            when (value) {
                is ObjectCreationExpr -> leaves[value] = creationItem(value)
                is MethodCallExpr -> {
                    val method = resolve(value) ?: throw Unproven("`$value` (${where(value)}) does not resolve")
                    if (method.name == "asStack" && owner(method).startsWith(REGISTRATE_ENTRIES) && value.arguments.size <= 1 && value.scope.isPresent) {
                        leaves[value] = value.scope.get()
                        return
                    }
                    val callee = declaration(method) ?: throw Unproven("the library call `$value` (${where(value)}) returns the icon stack")
                    val sites = callSites(callee)
                    if (sites.size == 1 && sites.single().first === value) returnsOf(callee)
                    else inlined[value] = inlinable(callee) ?: throw Unproven("`$value` (${where(value)}) calls ${callee.nameAsString}, which has other " +
                        "callers and is no static method returning a single `new ItemStack(..)`")
                }
                is NameExpr, is FieldAccessExpr -> when (val declaration = declared(value)) {
                    is VariableDeclarator -> variable(declaration)
                    is Parameter -> parameter(declaration)
                    else -> throw Unproven("`$value` (${where(value)}) is no project field, local or parameter")
                }
                else -> throw Unproven("`$value` (${where(value)}) is no icon value form this rule converts")
            }
        }

        private fun variable(variable: VariableDeclarator) {
            if (!vars.add(variable)) return
            variable.initializer.ifPresent { produce(it) }
            for (assignment in writes(variable)) {
                if (assignment.operator != AssignExpr.Operator.ASSIGN) throw Unproven("`$assignment` (${where(assignment)}) is a compound assignment")
                produce(assignment.value)
            }
        }

        private fun parameter(parameter: Parameter) {
            val callable = parameter.parentNode.orElse(null) as? CallableDeclaration<*>
                ?: throw Unproven("`${parameter.nameAsString}` (${where(parameter)}) is a lambda parameter")
            if (!vars.add(parameter)) return
            val index = callable.parameters.indexOfFirst { it === parameter }
            for (site in callSites(callable)) produce(site.second[index])
        }

        private fun returnsOf(method: MethodDeclaration) {
            if (!returns.add(method)) return
            overridable(method)?.let { throw Unproven(it) }
            val statements = topReturns(method)
            if (statements.isEmpty()) throw Unproven("${method.nameAsString} (${where(method)}) returns no value")
            for (statement in statements) produce(statement.expression.orElseThrow { Unproven("${method.nameAsString} returns no value") })
        }

        fun validate(sink: MethodCallExpr) {
            for (variable in vars) {
                val name = (variable as? VariableDeclarator)?.nameAsString ?: (variable as Parameter).nameAsString
                for (read in names[name].orEmpty()) {
                    if (declared(read) !== variable) continue
                    val parent = read.parentNode.orElse(null)
                    if (parent is AssignExpr && parent.target === read) continue
                    if (read in producers) {
                        if (variable is VariableDeclarator && variable in patched) outputs += read
                        continue
                    }
                    if (parent is MethodCallExpr && parent.scope.orElse(null) === read && parent.nameAsString == "getItem" && parent.arguments.isEmpty()) {
                        getItems += parent
                        continue
                    }
                    val local = variable is VariableDeclarator && variable.parentNode.orElse(null) !is FieldDeclaration
                    if (local && parent is MethodCallExpr && parent.scope.orElse(null) === read && parent.parentNode.orElse(null) is ExpressionStmt &&
                        (parent.nameAsString == "set" && parent.arguments.size == 2 || parent.nameAsString == "remove" && parent.arguments.size == 1)) {
                        patched += variable as VariableDeclarator
                        continue
                    }
                    throw Unproven("`${parent ?: read}` (${where(read)}) uses the icon stack beyond the template flow")
                }
            }
            // A patched local's reads that flow on were seen before it was known patched: collect them again.
            outputs.clear()
            for (variable in patched) {
                if (writes(variable).isNotEmpty()) throw Unproven("the patched icon `${variable.nameAsString}` (${where(variable)}) is reassigned")
                val initializer = variable.initializer.map { unwrap(it) }.orElse(null)
                if (initializer == null || initializer !in leaves) throw Unproven("the patched icon `${variable.nameAsString}` (${where(variable)}) is not built from an item")
                for (read in names[variable.nameAsString].orEmpty()) if (declared(read) === variable && read in producers) outputs += read
            }
            for (method in returns) for ((call, _) in callSites(method)) {
                if (call !in producers) throw Unproven("${method.nameAsString} (${where(method)}) is also called at ${where(call)} outside the icon flow")
            }
            if (patched.isNotEmpty() && !recorded(sink)) {
                throw Unproven("its component edits need the data run's registries to drop default-equal values, which only a deferred advancement recorder replays with")
            }
            for ((_, item) in leaves) items += itemProof(item, 0)
            for ((_, creation) in inlined) items += itemProof(creationItem(creation), 0)
        }
    }

    private fun creationItem(creation: ObjectCreationExpr): Expression {
        val created = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()
        if (created != ITEM_STACK || creation.anonymousClassBody.isPresent || creation.arguments.size !in 1..2) {
            throw Unproven("`$creation` (${where(creation)}) is no plain `new ItemStack(item[, count])`")
        }
        val item = creation.getArgument(0)
        val itemType = typeName(item) ?: throw Unproven("`$item` (${where(item)}) has no resolvable type")
        if (itemType.startsWith("net.minecraft.core.Holder")) throw Unproven("`$creation` (${where(creation)}) builds from a holder")
        return item
    }

    private fun writes(variable: VariableDeclarator): List<AssignExpr> = assignments.filter { assignment ->
        val target = assignment.target
        (target is NameExpr || target is FieldAccessExpr) && nameOf(target) == variable.nameAsString && declared(target) === variable
    }

    private fun topReturns(method: MethodDeclaration): List<ReturnStmt> = method.findAll(ReturnStmt::class.java).filter { statement ->
        generateSequence<Node>(statement) { it.parentNode.orElse(null) }.takeWhile { it !== method }
            .none { it is LambdaExpr || it is ObjectCreationExpr && it.anonymousClassBody.isPresent || it is TypeDeclaration<*> }
    }

    /** Why a call of [method] may run another body (an override), or null. */
    private fun overridable(method: MethodDeclaration): String? {
        if (method.isPrivate || method.isStatic || method.isFinal) return null
        val owner = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: return "${method.nameAsString} (${where(method)}) is in no type"
        val resolvedOwner = runCatching { owner.resolve() }.getOrNull() ?: return "${owner.nameAsString} does not resolve"
        val overridesLibrary = runCatching {
            resolvedOwner.getAllAncestors().any { ancestor -> ancestor.typeDeclaration.map { type ->
                type.qualifiedName !in typeIndex && type.declaredMethods.any { it.name == method.nameAsString && it.numberOfParams == method.parameters.size }
            }.orElse(false) }
        }.getOrDefault(true)
        if (overridesLibrary) return "${method.nameAsString} (${where(method)}) may override a library method"
        val name = resolvedOwner.qualifiedName
        val overriders = typeIndex.values.filterIsInstance<ClassOrInterfaceDeclaration>().filter { type ->
            type !== owner && runCatching { type.resolve().getAllAncestors().any { it.qualifiedName == name } }.getOrDefault(false)
        }.flatMap { it.getMethodsByName(method.nameAsString) }.filter { it.parameters.size == method.parameters.size }
        return if (overriders.isEmpty()) null else "${method.nameAsString} (${where(method)}) is overridden at ${where(overriders.first())}"
    }

    /** Every call of [callable] in the project, with its arguments; fails when a call may target it unresolved or by reference. */
    private fun callSites(callable: CallableDeclaration<*>): List<Pair<Node, List<Expression>>> {
        if (callable.parameters.any { it.isVarArgs }) throw Unproven("${callable.nameAsString} (${where(callable)}) takes variable arguments")
        val arity = callable.parameters.size
        val out = mutableListOf<Pair<Node, List<Expression>>>()
        when (callable) {
            is MethodDeclaration -> {
                overridable(callable)?.let { throw Unproven(it) }
                if (references[callable.nameAsString].orEmpty().isNotEmpty()) throw Unproven("${callable.nameAsString} (${where(callable)}) is named by a method reference")
                for (call in calls[callable.nameAsString].orEmpty()) {
                    if (call.arguments.size != arity) continue
                    val target = resolve(call)
                    if (target == null) {
                        if (mayTarget(call, callable)) throw Unproven("`$call` (${where(call)}) may call ${callable.nameAsString} unresolved")
                        continue
                    }
                    if (declaration(target) === callable) out += call to call.arguments.toList()
                    else if (declaration(target)?.parentNode?.orElse(null) === callable.parentNode.orElse(null) &&
                        call.arguments.indices.any { index -> typeName(call.getArgument(index)) == ITEM_STACK &&
                            runCatching { callable.getParameter(index).type.resolve().describe() }.getOrNull() == ITEM_STACK }) {
                        // A stack argument bound to a sibling overload: the binding is not trusted.
                        throw Unproven("`$call` (${where(call)}) passes a stack but binds to another ${callable.nameAsString} overload")
                    }
                }
            }
            is ConstructorDeclaration -> {
                val owner = callable.parentNode.orElse(null) as? TypeDeclaration<*> ?: throw Unproven("constructor outside a type")
                for (creation in creations) {
                    if (creation.type.nameAsString != owner.nameAsString || creation.arguments.size != arity) continue
                    val target = runCatching { creation.resolve() }.getOrNull() ?: throw Unproven("`$creation` (${where(creation)}) does not resolve")
                    if (own((target as? JavaParserConstructorDeclaration<*>)?.wrappedNode) === callable) out += creation to creation.arguments.toList()
                }
                for (invocation in units.flatMap { it.findAll(ExplicitConstructorInvocationStmt::class.java) }) {
                    val target = runCatching { invocation.resolve() }.getOrNull()
                    if (own((target as? JavaParserConstructorDeclaration<*>)?.wrappedNode) === callable) out += invocation to invocation.arguments.toList()
                }
                if (references["new"].orEmpty().any { reference -> reference.scope.toString().substringBefore('<').substringAfterLast('.') == owner.nameAsString }) {
                    throw Unproven("${owner.nameAsString} is constructed by a constructor reference")
                }
            }
            else -> throw Unproven("${callable.nameAsString} is no method or constructor")
        }
        return out
    }

    /** Whether an unresolved [call] could dispatch to [method]: its receiver (or enclosing) type is unknown, or related to the method's owner. */
    private fun mayTarget(call: MethodCallExpr, method: MethodDeclaration): Boolean {
        val owner = (method.parentNode.orElse(null) as? TypeDeclaration<*>)?.let { runCatching { it.resolve() }.getOrNull() } ?: return true
        fun related(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Boolean = runCatching {
            type.qualifiedName == owner.qualifiedName || type.getAllAncestors().any { it.qualifiedName == owner.qualifiedName } ||
                owner.getAllAncestors().any { it.qualifiedName == type.qualifiedName }
        }.getOrDefault(true)
        val scope = call.scope.orElse(null)
        if (scope == null) {
            // An unqualified call names a method of an enclosing type (or a static import).
            val enclosing = generateSequence<Node>(call) { it.parentNode.orElse(null) }.filterIsInstance<TypeDeclaration<*>>().toList()
            if (enclosing.isEmpty()) return true
            val imported = call.findCompilationUnit().map { unit -> unit.imports.any { it.isStatic &&
                (it.isAsterisk && it.nameAsString == owner.qualifiedName || !it.isAsterisk && it.nameAsString == "${owner.qualifiedName}.${method.nameAsString}") } }.orElse(true)
            if (method.isStatic && imported) return true
            return enclosing.any { type -> runCatching { type.resolve() }.getOrNull()?.let { related(it) } ?: true }
        }
        val type = runCatching { Neo2612Resolution.type(scope, types).asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: return true
        return related(type)
    }

    /** The `new ItemStack(..)` a static project method returns as its only statement, or null. */
    private fun inlinable(method: MethodDeclaration): ObjectCreationExpr? {
        if (!method.isStatic || method.parameters.isNotEmpty()) return null
        val statement = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        val creation = statement.expression.map { unwrap(it) }.orElse(null) as? ObjectCreationExpr ?: return null
        creationItem(creation)
        // Every name it reads must be a public static field (qualified at the call site) or a type.
        for (name in creation.findAll(NameExpr::class.java)) {
            val resolved = runCatching { name.resolve() }.getOrNull()
            if (resolved == null || !resolved.isField || !resolved.asField().isStatic) return null
            val field = (resolved as? JavaParserFieldDeclaration)?.wrappedNode
            if (field != null && !field.isPublic) return null
        }
        if (creation.findAll(MethodCallExpr::class.java).any { !it.scope.isPresent }) return null
        return creation
    }

    /** The inlined creation's text, its free static fields qualified by their declaring type. */
    private fun inlineText(creation: ObjectCreationExpr): String {
        val copy = creation.clone()
        val originals = creation.findAll(NameExpr::class.java)
        val copies = copy.findAll(NameExpr::class.java)
        for ((original, clone) in originals.zip(copies)) {
            val owner = runCatching { original.resolve().asField().declaringType().qualifiedName }.getOrNull() ?: continue
            clone.replace(StaticJavaParser.parseExpression("$owner.${original.nameAsString}"))
        }
        return template(copy.getArgument(0).toString(), copy.arguments.getOrNull(1)?.toString())
    }

    private fun template(item: String, count: String?): String =
        "new $ITEM_STACK_TEMPLATE(($item).asItem()${count?.let { ", $it" } ?: ""})"

    // ---- Item proofs -----------------------------------------------------------------------------------------------------

    private fun itemProof(expression: Expression, depth: Int): List<String> {
        if (depth > 8) throw Unproven("`$expression` (${where(expression)}) is passed through too many parameters")
        val value = unwrap(expression)
        if (value is NameExpr) (declared(value) as? Parameter)?.let { parameter ->
            val callable = parameter.parentNode.orElse(null) as? CallableDeclaration<*>
                ?: throw Unproven("`$value` (${where(value)}) is a lambda parameter")
            val index = callable.parameters.indexOfFirst { it === parameter }
            return callSites(callable).flatMap { itemProof(it.second[index], depth + 1) }
        }
        val type = typeName(value) ?: throw Unproven("`$value` (${where(value)}) has no resolvable type")
        if (type == ITEM_ENTRY) return listOf("`$value` (${where(value)}): a Registrate ItemEntry, whose ItemBuilder registers the item it builds")
        typeIndex[type]?.let { declaration ->
            val item = runCatching { declaration.resolve().getAllAncestors().any { it.qualifiedName == ITEM } }.getOrDefault(false)
            if (item) return listOf("`$value` (${where(value)}): static type ${declaration.nameAsString}, a project Item subclass (never the AirItem instance)")
        }
        staticFieldKey(value)?.let { key ->
            val field = key.substringAfterLast('.')
            if (key.startsWith("$ITEMS.")) {
                if (field == "AIR") throw Unproven("`$value` (${where(value)}) is Items.AIR")
                return listOf("`$value`: vanilla Items.$field")
            }
            if (key.startsWith("$BLOCKS.")) {
                if (field !in vanillaBlocks) throw Unproven("`$value` (${where(value)}) is a vanilla block with no same-named Items block item in both versions")
                return listOf("`$value`: vanilla block whose Items.$field block item exists in 1.21.1 and 26.1.2 (vanilla-block-items.json)")
            }
            if (type == BLOCK_ENTRY) {
                val variable = staticDeclarator(key) ?: throw Unproven("`$value` (${where(value)}) is no project field")
                val how = itemChain(variable.initializer.orElse(null) ?: throw Unproven("$key has no initializer"), 0)
                    ?: throw Unproven("`$value` (${where(value)}): its BlockEntry chain registers no item that this rule can see")
                return listOf("`$value`: BlockEntry whose builder chain registers its item ($how)")
            }
        }
        if (value is MethodCallExpr && value.nameAsString == "get" && value.arguments.size == 1) colourList(value)?.let { return listOf(it) }
        if (value is MethodCallExpr && value.nameAsString == "getBucket" && value.arguments.isEmpty()) bucket(value)?.let { return listOf(it) }
        throw Unproven("`$value` (${where(value)}) is an icon item this rule cannot prove other than minecraft:air")
    }

    private fun staticDeclarator(key: String): VariableDeclarator? {
        val type = typeIndex[key.substringBeforeLast('.')] ?: return null
        return type.fields.filter { it.isStatic }.flatMap { it.variables }.firstOrNull { it.nameAsString == key.substringAfterLast('.') }
    }

    /** How a Registrate block builder chain registers an item (`item`/`simpleItem`, directly or in a project transformer), or null. */
    private fun itemChain(expression: Expression, depth: Int): String? {
        if (depth > 4) return null
        var current: Expression? = unwrap(expression)
        val root = current as? MethodCallExpr
        if (root != null && !root.scope.isPresent) {
            // A project helper that returns the chain.
            val helper = declaration(resolve(root)) ?: return null
            val returns = topReturns(helper).map { it.expression.orElse(null) ?: return null }
            if (returns.isEmpty()) return null
            return returns.map { itemChain(it, depth + 1) ?: return null }.distinct().joinToString("; ")
        }
        while (current is MethodCallExpr) {
            when (current.nameAsString) {
                "item", "simpleItem" -> return "`.${current.nameAsString}(..)` at ${where(current)}"
                "transform" -> if (current.arguments.size == 1) transformer(current.getArgument(0), depth)?.let { return it }
            }
            current = current.scope.orElse(null)?.let { unwrap(it) }
        }
        return null
    }

    private fun transformer(argument: Expression, depth: Int): String? {
        val call = unwrap(argument) as? MethodCallExpr ?: return null
        val method = declaration(resolve(call)) ?: return null
        val returns = topReturns(method)
        if (returns.isEmpty()) return null
        val found = returns.map { statement ->
            val lambda = statement.expression.map { unwrap(it) }.orElse(null) as? LambdaExpr ?: return null
            if (lambda.parameters.size != 1) return null
            val body = when (val block = lambda.body) {
                is ExpressionStmt -> block.expression
                is BlockStmt -> block.findAll(ReturnStmt::class.java).filter { it.findAncestor(LambdaExpr::class.java).orElse(null) === lambda }
                    .singleOrNull()?.expression?.orElse(null) ?: return null
                else -> return null
            }
            // The chain must start at the transformer's builder parameter, through locals of the function that hold it.
            val calls = mutableListOf<MethodCallExpr>()
            var root: Expression? = unwrap(body)
            val seen = HashSet<String>()
            while (true) {
                while (root is MethodCallExpr) { calls += root; root = root.scope.orElse(null)?.let { unwrap(it) } }
                val name = (root as? NameExpr)?.nameAsString ?: return null
                if (name == lambda.getParameter(0).nameAsString) break
                val local = lambda.body.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == name } ?: return null
                if (!seen.add(name) || assignments.any { nameOf(it.target) == name && it.findAncestor(LambdaExpr::class.java).orElse(null) === lambda }) return null
                root = local.initializer.map { unwrap(it) }.orElse(null) ?: return null
            }
            calls.firstOrNull { it.nameAsString == "item" || it.nameAsString == "simpleItem" }?.let { "`.${it.nameAsString}(..)` at ${where(it)}" }
                ?: calls.firstNotNullOfOrNull { call -> if (call.nameAsString == "transform" && call.arguments.size == 1) transformer(call.getArgument(0), depth + 1) else null }
                ?: return null
        }
        return "`.transform(${call.nameAsString}(..))` (${where(call)}), whose builder function calls ${found.distinct().joinToString("; ")}"
    }

    /** `list.get(colour)` of a project list whose constructor stores its filler's entry per DyeColor, the filler's chain an item chain. */
    private fun colourList(call: MethodCallExpr): String? {
        val key = call.scope.orElse(null)?.let { staticFieldKey(it) } ?: return null
        val variable = staticDeclarator(key) ?: return null
        val creation = variable.initializer.map { unwrap(it) }.orElse(null) as? ObjectCreationExpr ?: return null
        val listType = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return null
        val list = typeIndex[listType] as? ClassOrInterfaceDeclaration ?: return null
        val get = declaration(resolve(call)) ?: return null
        if (get.parentNode.orElse(null) !== list || get.parameters.size != 1 || get.getParameter(0).type.asString() != "DyeColor") return null
        val read = (get.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.map { unwrap(it) }?.orElse(null) as? ArrayAccessExpr ?: return null
        val array = (read.name as? NameExpr)?.nameAsString ?: (read.name as? FieldAccessExpr)?.nameAsString ?: return null
        if (read.index.toString() != "${get.getParameter(0).nameAsString}.ordinal()") return null
        val constructor = list.constructors.singleOrNull()?.takeIf { it.parameters.size == 1 } ?: return null
        val filler = constructor.getParameter(0).nameAsString
        val loop = constructor.body.statements.singleOrNull() as? ForEachStmt ?: return null
        if (loop.iterable.toString() != "DyeColor.values()") return null
        val colour = loop.variable.variables.single().nameAsString
        val store = ((loop.body as? BlockStmt)?.statements?.singleOrNull() ?: loop.body) as? ExpressionStmt ?: return null
        val assignment = store.expression as? AssignExpr ?: return null
        if (assignment.target.toString() != "$array[$colour.ordinal()]" || assignment.value.toString() != "$filler.apply($colour)") return null
        // No other write of the array in the list.
        val writes = list.findAll(AssignExpr::class.java).filter { (it.target as? ArrayAccessExpr)?.name?.let { name -> nameOf(name) == array } == true }
        if (writes.size != 1) return null
        val lambda = creation.arguments.singleOrNull()?.let { unwrap(it) } as? LambdaExpr ?: return null
        val produced = when (val body = lambda.body) {
            is ExpressionStmt -> listOf(body.expression)
            is BlockStmt -> body.findAll(ReturnStmt::class.java).filter { it.findAncestor(LambdaExpr::class.java).orElse(null) === lambda }
                .map { it.expression.orElse(null) ?: return null }
            else -> return null
        }
        if (produced.isEmpty()) return null
        val how = produced.map { itemChain(it, 0) ?: return null }.distinct().joinToString("; ")
        return "`$call` (${where(call)}): ${list.nameAsString} stores per DyeColor the BlockEntry its filler builds, whose chain registers its item ($how)"
    }

    /** `fluid.get().getBucket()` of a Registrate FluidEntry whose chain calls `bucket()` and not `noBucket()`, or null. */
    private fun bucket(call: MethodCallExpr): String? {
        val get = call.scope.orElse(null)?.let { unwrap(it) } as? MethodCallExpr ?: return null
        if (get.nameAsString != "get" || get.arguments.isNotEmpty()) return null
        val key = get.scope.orElse(null)?.let { staticFieldKey(it) } ?: return null
        if (typeName(get.scope.get()) != FLUID_ENTRY) return null
        val chain = staticDeclarator(key)?.initializer?.orElse(null) ?: return null
        var current: Expression? = unwrap(chain)
        var bucket: MethodCallExpr? = null
        while (current is MethodCallExpr) {
            if (current.nameAsString == "noBucket") return null
            if (current.nameAsString == "bucket" && current.arguments.isEmpty()) bucket = current
            current = current.scope.orElse(null)?.let { unwrap(it) }
        }
        bucket ?: return null
        return "`$call` (${where(call)}): the bucket item the FluidEntry chain registers with `.bucket()` (${where(bucket)}), which BaseFlowingFluid#getBucket returns"
    }

    // ---- Commit and rewrite ----------------------------------------------------------------------------------------------

    private fun commit(sink: MethodCallExpr, flow: Flow) {
        for (variable in flow.vars) {
            if (variable is VariableDeclarator && variable in flow.patched) patchTypes += key(variable) else templateTypes += key(variable)
        }
        flow.returns.forEach { templateTypes += key(it) }
        val patchedInitializers = flow.patched.mapNotNull { it.initializer.map { init -> unwrap(init) }.orElse(null) }
        for ((leaf, _) in flow.leaves) {
            leaves[key(leaf)] = patchedInitializers.any { it === leaf }
            exempted += leaf
        }
        for ((call, creation) in flow.inlined) {
            inlines[key(call)] = inlineText(creation)
            exempted += call
        }
        flow.getItems.forEach { itemReads += key(it) }
        flow.outputs.forEach { patchOutputs += key(it) }
        if (flow.patched.isNotEmpty()) patches = true
        val counted = flow.leaves.keys.filter { leaf ->
            when (leaf) {
                is ObjectCreationExpr -> leaf.arguments.size == 2 && (unwrap(leaf.getArgument(1)) as? IntegerLiteralExpr)?.asNumber()?.toInt() != 1
                is MethodCallExpr -> leaf.arguments.size == 1 && (unwrap(leaf.getArgument(0)) as? IntegerLiteralExpr)?.asNumber()?.toInt() != 1
                else -> false
            }
        }
        proofs += "The icon of `display` at ${where(sink)} becomes a 26.1.2 ItemStackTemplate built from the source: leaves " +
            (flow.leaves.keys.map { "`$it` (${where(it)})" } + flow.inlined.keys.map { "`$it` (${where(it)}, inlined)" }).joinToString(", ") +
            "; every icon item is proven a real item: ${flow.items.distinct().joinToString("; ")}" +
            (if (flow.patched.isNotEmpty()) "; the component edits of ${flow.patched.joinToString { "`${it.nameAsString}`" }} replay as a patch normalized " +
                "against the item's 26.1.2 defaults (DATA_COMPONENT_INITIALIZERS) as ItemStack#set/remove did" else "")
        proofs += "Platform-wide 26.1.2 difference accepted: the icon of `display` at ${where(sink)} is written by ItemStackTemplate.MAP_CODEC, which omits " +
            "\"count\": 1 (DisplayInfo.java:16 ItemStackTemplate.CODEC, `optionalFieldOf(\"count\", 1)` at ItemStackTemplate.java:24) where 1.21.1 wrote it " +
            "(DisplayInfo.java:17 ItemStack.STRICT_CODEC, `fieldOf(\"count\").orElse(1)` at ItemStack.java:107); vanilla 26.1.2 advancement icons omit it alike" + (if (counted.isNotEmpty()) "; leaves with another count keep it: ${counted.joinToString { "`$it`" }}" else "")
    }

    fun plan(unit: CompilationUnit, iconStack: String, reprints: MutableList<Expression>): List<() -> Unit> {
        val prefix = unitKey(unit)
        val all = listOf(templateTypes, patchTypes, leaves.keys, itemReads, patchOutputs, inlines.keys, transientReads)
        if (all.none { set -> set.any { it.unit == prefix } }) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (node in unit.findAll(Node::class.java)) {
            if (!node.range.isPresent) continue
            val key = key(node, prefix)
            when {
                node is VariableDeclarator && key in templateTypes -> actions += { node.setType(StaticJavaParser.parseClassOrInterfaceType(ITEM_STACK_TEMPLATE)) }
                node is VariableDeclarator && key in patchTypes -> actions += { node.setType(StaticJavaParser.parseClassOrInterfaceType(iconStack)) }
                node is Parameter && key in templateTypes -> actions += { node.setType(StaticJavaParser.parseClassOrInterfaceType(ITEM_STACK_TEMPLATE)) }
                node is MethodDeclaration && key in templateTypes -> actions += { node.setType(StaticJavaParser.parseClassOrInterfaceType(ITEM_STACK_TEMPLATE)) }
                node is ObjectCreationExpr && key in leaves -> {
                    val patch = leaves.getValue(key)
                    val item = node.getArgument(0)
                    val count = node.arguments.getOrNull(1)
                    val replacement = StaticJavaParser.parseExpression<Expression>(
                        if (patch) "$iconStack.of((ITEM).asItem()${if (count != null) ", COUNT" else ""})" else template("ITEM", count?.let { "COUNT" }))
                    reprints += replacement
                    actions += { swap(node, replacement, item, count) }
                }
                node is MethodCallExpr && key in leaves -> {
                    val patch = leaves.getValue(key)
                    val entry = node.scope.get()
                    val count = node.arguments.getOrNull(0)
                    val replacement = StaticJavaParser.parseExpression<Expression>(
                        if (patch) "$iconStack.of((ITEM).asItem()${if (count != null) ", COUNT" else ""})" else template("ITEM", count?.let { "COUNT" }))
                    reprints += replacement
                    actions += { swap(node, replacement, entry, count) }
                }
                node is MethodCallExpr && key in transientReads -> {
                    val stack = node.scope.map { unwrap(it) }.get()
                    val item = if (stack is ObjectCreationExpr) stack.getArgument(0) else (stack as MethodCallExpr).scope.get()
                    val replacement = StaticJavaParser.parseExpression<MethodCallExpr>("(ITEM).asItem()")
                    reprints += replacement
                    actions += { swap(node, replacement, item, null) }
                }
                node is MethodCallExpr && key in inlines -> {
                    val replacement = StaticJavaParser.parseExpression<Expression>(inlines.getValue(key))
                    reprints += replacement
                    actions += { node.replace(replacement) }
                }
                node is MethodCallExpr && key in itemReads -> {
                    val scope = node.scope.get()
                    val replacement = StaticJavaParser.parseExpression<MethodCallExpr>("ITEM.item().value()")
                    reprints += replacement
                    actions += {
                        val placeholder = com.github.javaparser.ast.expr.NullLiteralExpr()
                        node.replace(placeholder)
                        (replacement.scope.get() as MethodCallExpr).setScope(scope)
                        placeholder.replace(replacement)
                    }
                }
                node is NameExpr && key in patchOutputs -> {
                    val replacement = MethodCallExpr(null, "template")
                    reprints += replacement
                    actions += {
                        val placeholder = com.github.javaparser.ast.expr.NullLiteralExpr()
                        node.replace(placeholder)
                        replacement.setScope(node)
                        placeholder.replace(replacement)
                    }
                }
            }
        }
        return actions
    }

    /** Replaces [node] by [replacement], moving the original [item] (and [count]) nodes into its ITEM/COUNT placeholders. */
    private fun swap(node: Expression, replacement: Expression, item: Expression, count: Expression?) {
        val placeholder = com.github.javaparser.ast.expr.NullLiteralExpr()
        node.replace(placeholder)
        replacement.findAll(NameExpr::class.java).firstOrNull { it.nameAsString == "ITEM" }?.replace(item)
        if (count != null) replacement.findAll(NameExpr::class.java).firstOrNull { it.nameAsString == "COUNT" }?.replace(count)
        placeholder.replace(replacement)
    }

    companion object {
        const val ADVANCEMENT_BUILDER = "net.minecraft.advancements.Advancement.Builder"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val ITEM_STACK_TEMPLATE = "net.minecraft.world.item.ItemStackTemplate"
        const val ITEM = "net.minecraft.world.item.Item"
        const val ITEMS = "net.minecraft.world.item.Items"
        const val BLOCKS = "net.minecraft.world.level.block.Blocks"
        const val REGISTRATE_ENTRIES = "com.tterrag.registrate.util.entry."
        const val ITEM_ENTRY = "com.tterrag.registrate.util.entry.ItemEntry"
        const val BLOCK_ENTRY = "com.tterrag.registrate.util.entry.BlockEntry"
        const val FLUID_ENTRY = "com.tterrag.registrate.util.entry.FluidEntry"
    }
}
