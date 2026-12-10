package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserEnumConstantDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserParameterDeclaration
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.exists

/**
 * Item predicates that 1.21.1 built while a class initialized, deferred into the data run.
 *
 * 26.1.2 `ItemPredicate.Builder#of` needs an item lookup, which exists only in the data run; at class or object
 * initialization the BuiltInRegistries tags are not even bound. A predicate is deferred only when ModPorter proves,
 * from the project source and the platform:
 *
 * 1. Data flow. The criterion expression built from the predicate consists only of pure advancement value factories
 *    (`net.minecraft.advancements..` and `java.util` List/Optional/Set) over constants and never-assigned parameters or
 *    locals, and flows (directly, or through never-reassigned parameters of non-public, non-overridable project methods
 *    used exactly once) into `Advancement.Builder#addCriterion` of a non-public builder field. Every reference to that
 *    field is its initialization with `Advancement.Builder.advancement()`, a builder call whose result is discarded
 *    (parent, display, rewards, addCriterion, requirements, sendsTelemetryEvent), or `save`; every `save` sits in a
 *    non-public, non-overridable project method reached only from `DataProvider#run` (directly or through such methods),
 *    where the item lookup comes from a `HolderLookup.Provider` the provider's registries future completed with.
 * 2. Side effect. 1.21.1 `of(TagKey)` also created that tag in BuiltInRegistries.ITEM (MappedRegistry#getOrCreateTag).
 *    That is equivalent only when the project's own data defines the tag, so every tag the site can receive is
 *    evaluated from the source (constants, enum constructors, project methods, and library string functions read from
 *    their class files) and must have a `data/<ns>/tags/item/<path>.json` in the project's resources.
 * 3. Form. The builder field becomes a generated LegacyAdvancementRecorder that records every call in source order and
 *    replays it onto a real Advancement.Builder when saved; the deferred criterion is built there with the data run's
 *    item lookup, every other criterion argument is evaluated where the source evaluated it.
 *
 * Anything not proven leaves the site to the ordinary lookup threading, which fails closed at initializers.
 */
internal class Neo2612DeferredAdvancements(private val project: Path, private val units: List<CompilationUnit>, private val types: TypeSolver) {
    /** A node by position: chained calls share their begin, so the end and kind are part of it. */
    data class Key(val unit: String, val line: Int, val column: Int, val endLine: Int, val endColumn: Int, val kind: String)

    private class NotApplicable : RuntimeException()
    private class Unproven(message: String) : RuntimeException(message)

    /** Deferred `ItemPredicate.Builder#of` calls. */
    private val deferred = HashSet<Key>()
    /** Criterion expressions built inside the deferred function, by the `of` call that needs the lookup. */
    private val criteria = LinkedHashMap<Key, Key>()
    /** Criterion arguments evaluated as before and wrapped as already-built deferred criteria. */
    private val wrapped = HashSet<Key>()
    /** Parameters that carry a deferred criterion. */
    private val deferredParameters = HashSet<Key>()
    /** Builder field declarators that become recorders, and their `Advancement.Builder.advancement()` initializations. */
    private val recorderFields = HashSet<Key>()
    private val recorderInitializations = HashSet<Key>()
    /** `save` calls that receive the item lookup, and the methods that receive it as a parameter. */
    private val saves = HashSet<Key>()
    private val threaded = HashSet<Key>()
    /** Call sites that pass a lookup expression as a new first argument. */
    private val lookupArguments = LinkedHashMap<Key, String>()
    val failures = mutableListOf<String>()
    val any: Boolean get() = deferred.isNotEmpty()

    fun covers(call: MethodCallExpr) = key(call) in deferred

    /** Whether [call] is made on a builder field that becomes a LegacyAdvancementRecorder (its steps replay with the registries). */
    fun recorded(call: MethodCallExpr): Boolean {
        val scope = call.scope.orElse(null) ?: return false
        val field = runCatching { (if (scope is NameExpr) scope.resolve() else (scope as? FieldAccessExpr)?.resolve()) as? JavaParserFieldDeclaration }
            .getOrNull() ?: return false
        return runCatching { key(field.variableDeclarator) in recorderFields }.getOrDefault(false)
    }

    private fun unitKey(node: Node): String = node.findCompilationUnit().map { cu ->
        cu.packageDeclaration.map { it.nameAsString }.orElse("") + ":" + (cu.primaryTypeName.orElse(null) ?: cu.types.firstOrNull()?.nameAsString ?: "")
    }.orElse("")

    private fun key(node: Node, unit: String = unitKey(node)) = node.range.get().let {
        Key(unit, it.begin.line, it.begin.column, it.end.line, it.end.column, node.javaClass.simpleName)
    }

    private fun where(node: Node) = "${unitKey(node).replace(':', '.').trimStart('.')}:${node.begin.map { it.line }.orElse(0)}"

    // ---- Analysis ------------------------------------------------------------------------------

    fun analyze() {
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "of") continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != ITEM_PREDICATE_BUILDER) continue
            try {
                prove(call, method)
            } catch (_: NotApplicable) {
            } catch (failure: Unproven) {
                failures += "${where(call)}: ${failure.message}"
            }
        }
    }

    private class Proof(val criterion: Expression) {
        val wrapped = mutableListOf<Expression>()
        val parameters = mutableListOf<Parameter>()
        val fields = mutableListOf<VariableDeclarator>()
        val initializations = mutableListOf<Expression>()
        val saves = mutableListOf<MethodCallExpr>()
        val threaded = mutableListOf<MethodDeclaration>()
        val lookups = mutableListOf<Pair<MethodCallExpr, String>>()
    }

    private fun prove(of: MethodCallExpr, method: ResolvedMethodDeclaration) {
        val criterion = criterion(of)
        val proof = Proof(criterion)
        val field = flow(criterion, proof, 0)
        // From here on the site writes into an advancement builder field: every unmet obligation is reported.
        try {
            pure(criterion)
            builderField(field, proof)
            tags(of, method)
        } catch (failure: NotApplicable) {
            throw Unproven("the criterion reaches an advancement builder, but its flow is not proven")
        }
        deferred += key(of)
        criteria[key(criterion)] = key(of)
        proof.wrapped.forEach { wrapped += key(it) }
        proof.parameters.forEach { deferredParameters += key(it) }
        proof.fields.forEach { recorderFields += key(it) }
        proof.initializations.forEach { recorderInitializations += key(it) }
        proof.saves.forEach { saves += key(it) }
        proof.threaded.forEach { threaded += key(it) }
        proof.lookups.forEach { (call, lookup) -> lookupArguments[key(call)] = lookup }
    }

    private fun returnType(call: Expression): String? = when (call) {
        is MethodCallExpr -> runCatching { Neo2612Resolution.method(call, types).returnType }.getOrNull()
        is ObjectCreationExpr -> runCatching { call.type.resolve() }.getOrNull()
        else -> runCatching { Neo2612Resolution.type(call, types) }.getOrNull()
    }?.let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null }

    /** The smallest expression around [of] whose type is a Criterion, built only from the predicate chain. */
    private fun criterion(of: MethodCallExpr): Expression {
        var node: Expression = of
        repeat(16) {
            if (returnType(node) == CRITERION) return node
            val parent = node.parentNode.orElse(null)
            node = when {
                parent is EnclosedExpr -> parent
                parent is MethodCallExpr && (parent.scope.orElse(null) === node || parent.arguments.any { it === node }) -> parent
                parent is ObjectCreationExpr && parent.arguments.any { it === node } -> parent
                else -> throw NotApplicable()
            }
        }
        throw NotApplicable()
    }

    /** Pure value construction over constants and never-assigned parameters or locals. */
    private fun pure(criterion: Expression) {
        for (node in criterion.findAll(Node::class.java)) when (node) {
            is LambdaExpr, is MethodReferenceExpr, is AssignExpr, is ArrayCreationExpr ->
                throw Unproven("the criterion expression `$criterion` is not a pure value construction")
            is UnaryExpr -> if (node.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
                    UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)) throw Unproven("the criterion expression `$criterion` has side effects")
            is MethodCallExpr -> {
                val owner = runCatching { Neo2612Resolution.method(node, types).declaringType().qualifiedName }.getOrNull()
                    ?: throw Unproven("cannot resolve `$node` in the criterion")
                if (!pureOwner(owner)) throw Unproven("`$node` in the criterion is not a pure advancement value factory")
            }
            is ObjectCreationExpr -> {
                val owner = runCatching { node.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (owner == null || !pureOwner(owner) || node.anonymousClassBody.isPresent) throw Unproven("`$node` in the criterion is not a pure advancement value")
            }
            is NameExpr -> if (!typeName(node) && !partOfAccess(node)) {
                val declaration = runCatching { node.resolve() }.getOrNull() ?: throw Unproven("cannot resolve `$node` in the criterion")
                when (declaration) {
                    is JavaParserParameterDeclaration -> if (assigned(declaration.wrappedNode)) throw Unproven("parameter `$node` is reassigned")
                    is JavaParserFieldDeclaration -> if (!declaration.isStatic || !declaration.wrappedNode.isFinal) throw Unproven("field `$node` is not a constant")
                    else -> throw Unproven("`$node` in the criterion is not a parameter or constant")
                }
            }
            is FieldAccessExpr -> if (!typeName(node) && !partOfAccess(node)) {
                val declaration = runCatching { node.resolve() }.getOrNull()
                if (declaration == null || !declaration.isField || !declaration.asField().isStatic ||
                    declaration is JavaParserFieldDeclaration && !declaration.wrappedNode.isFinal) throw Unproven("`$node` in the criterion is not a constant")
            }
        }
    }

    /** The scope of a qualified name: the whole access is checked instead. */
    private fun partOfAccess(node: Expression) = (node.parentNode.orElse(null) as? FieldAccessExpr)?.scope === node

    private val incrementing = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
        UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)

    private fun pureOwner(owner: String) = owner.startsWith("net.minecraft.advancements.") ||
        owner in setOf("java.util.List", "java.util.Optional", "java.util.Set")

    /** A (possibly qualified) type name rather than a value. */
    private fun typeName(expression: Expression): Boolean = runCatching {
        if (expression !is NameExpr && expression !is FieldAccessExpr) return@runCatching false
        val context = JavaParserFactory.getContext(expression, types)
        val root = expression.toString().substringBefore('.')
        !context.solveSymbol(root).isSolved && context.solveType(expression.toString()).isSolved
    }.getOrDefault(false)

    private fun assigned(parameter: Parameter): Boolean {
        val callable = parameter.parentNode.orElse(null) ?: return true
        return callable.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == parameter.nameAsString } ||
            callable.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString == parameter.nameAsString && it.operator in incrementing }
    }

    /** Where [value] goes: into `addCriterion` of a builder field, directly or through single-use parameters. */
    private fun flow(value: Expression, proof: Proof, depth: Int): VariableDeclarator {
        if (depth > 4) throw NotApplicable()
        val parent = value.parentNode.orElse(null) as? MethodCallExpr ?: throw NotApplicable()
        val index = parent.arguments.indexOfFirst { it === value }.takeIf { it >= 0 } ?: throw NotApplicable()
        val method = runCatching { Neo2612Resolution.method(parent, types) }.getOrNull() ?: throw NotApplicable()
        if (method.declaringType().qualifiedName == ADVANCEMENT_BUILDER) {
            if (parent.nameAsString != "addCriterion" || index != 1) throw NotApplicable()
            val receiver = parent.scope.orElse(null) ?: throw NotApplicable()
            return fieldOf(receiver) ?: throw NotApplicable()
        }
        val declaration = (method as? JavaParserMethodDeclaration)?.wrappedNode ?: throw NotApplicable()
        if (index >= declaration.parameters.size || declaration.getParameter(index).isVarArgs) throw NotApplicable()
        val parameter = declaration.getParameter(index)
        val uses = declaration.body.map { body -> body.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString } }.orElse(emptyList())
        if (uses.size != 1 || assigned(parameter)) throw NotApplicable()
        val field = flow(uses.single(), proof, depth + 1)
        // The parameter now carries a deferred criterion: its method is ours alone and every other caller's argument is
        // evaluated as before.
        if (!local(declaration)) throw Unproven("`${declaration.declarationAsString}` carries the criterion but is public, protected or overridable")
        if (parameter.type.toString().substringBefore('<').substringAfterLast('.') != "Criterion") {
            throw Unproven("parameter `${parameter.nameAsString}` of `${declaration.nameAsString}` is not typed as a Criterion")
        }
        proof.parameters += parameter
        for (call in callSites(declaration)) {
            if (call.arguments.size != declaration.parameters.size) throw Unproven("call `$call` does not pass every parameter")
            val argument = call.getArgument(index)
            if (argument === value || key(argument) == key(value)) continue
            proof.wrapped += argument
        }
        return field
    }

    /** The builder field a receiver expression names (`f`, `this.f`, `Outer.this.f`). */
    private fun fieldOf(receiver: Expression): VariableDeclarator? {
        if (receiver !is NameExpr && !(receiver is FieldAccessExpr && receiver.scope is ThisExpr)) return null
        val declaration = runCatching { (receiver as com.github.javaparser.resolution.Resolvable<*>).resolve() }.getOrNull() as? JavaParserFieldDeclaration ?: return null
        return declaration.variableDeclarator
    }

    /** Non-public and not overridable: every caller is project code the analysis sees. */
    private fun local(method: MethodDeclaration): Boolean {
        if (method.isPublic || method.isProtected || method.isAbstract || method.isAnnotationPresent("Override")) return false
        if (method.isPrivate || method.isStatic || method.isFinal) return true
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (owner.isInterface) return false
        return units.none { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).any { type ->
            type.extendedTypes.any { it.nameAsString == owner.nameAsString } } }
    }

    /** Every call of [method] in the project; any call that might be it but cannot be resolved fails closed. */
    private fun callSites(method: MethodDeclaration): List<MethodCallExpr> {
        val owner = (method.parentNode.orElse(null) as? TypeDeclaration<*>)?.fullyQualifiedName?.orElse(null)
            ?: throw Unproven("`${method.nameAsString}` has no named owner")
        val target = key(method)
        val sites = mutableListOf<MethodCallExpr>()
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != method.nameAsString || call.arguments.size != method.parameters.size) continue
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                if (resolved == null) {
                    if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(owner), types) || incompatible(call, method)) continue
                    throw Unproven("cannot prove whether `$call` (${where(call)}) calls `${method.nameAsString}`")
                }
                val node = (resolved as? JavaParserMethodDeclaration)?.wrappedNode ?: continue
                if (key(node) == target) sites += call
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != method.nameAsString) continue
                val resolved = runCatching { reference.resolve() }.getOrNull()
                if (resolved == null || (resolved as? JavaParserMethodDeclaration)?.wrappedNode?.let { key(it) == target } == true) {
                    throw Unproven("method reference `$reference` (${where(reference)}) may name `${method.nameAsString}`")
                }
            }
        }
        return sites
    }

    /** An argument whose class is known and is neither the parameter's class nor a subtype of it: another overload. */
    private fun incompatible(call: MethodCallExpr, method: MethodDeclaration): Boolean = call.arguments.withIndex().any { (index, argument) ->
        val parameter = runCatching { method.getParameter(index).type.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
            ?: return@any false
        val type = (runCatching { Neo2612Resolution.type(argument, types) }.getOrNull()
            ?: runCatching { argument as? MethodCallExpr }.getOrNull()?.let { returnTypeOf(it) })?.takeIf { it.isReferenceType }?.asReferenceType()
            ?: return@any false
        val declaration = type.typeDeclaration.orElse(null) ?: return@any false
        declaration.qualifiedName != parameter.qualifiedName && runCatching { declaration.allAncestors.none { it.qualifiedName == parameter.qualifiedName } }.getOrDefault(false)
    }

    private fun returnTypeOf(call: MethodCallExpr) = runCatching { Neo2612Resolution.method(call, types).returnType }.getOrNull()

    // ---- The builder field -----------------------------------------------------------------------

    private fun builderField(variable: VariableDeclarator, proof: Proof) {
        val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: throw Unproven("the builder is not a field")
        if (field.isPublic || field.isProtected) throw Unproven("builder field `${variable.nameAsString}` is visible outside its package")
        val type = runCatching { variable.type.resolve().describe() }.getOrNull()
        if (type != ADVANCEMENT_BUILDER) throw Unproven("builder field `${variable.nameAsString}` is not an Advancement.Builder")
        proof.fields += variable
        variable.initializer.ifPresent { initializer ->
            if (!advancementFactory(initializer)) throw Unproven("builder field `${variable.nameAsString}` starts as `$initializer`")
            proof.initializations += initializer
        }
        val target = key(variable)
        val packageName = variable.findCompilationUnit().flatMap { it.packageDeclaration }.map { it.nameAsString }.orElse("")
        for (unit in units) {
            if (unit.packageDeclaration.map { it.nameAsString }.orElse("") != packageName) continue
            val references = unit.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString } +
                unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == variable.nameAsString }
            for (reference in references) {
                if (reference.parentNode.orElse(null) is FieldAccessExpr && (reference.parentNode.get() as FieldAccessExpr).scope === reference) continue
                val resolved = runCatching { (reference as com.github.javaparser.resolution.Resolvable<*>).resolve() }.getOrNull()
                if (resolved == null) throw Unproven("cannot resolve `$reference` (${where(reference)}) next to builder field `${variable.nameAsString}`")
                if ((resolved as? JavaParserFieldDeclaration)?.variableDeclarator?.let { key(it) == target } != true) continue
                use(reference as Expression, variable, proof)
            }
        }
        if (proof.saves.isEmpty()) throw Unproven("builder field `${variable.nameAsString}` is never saved")
    }

    private fun advancementFactory(expression: Expression): Boolean = expression is MethodCallExpr && expression.nameAsString == "advancement" &&
        expression.arguments.isEmpty() && runCatching { Neo2612Resolution.method(expression, types).declaringType().qualifiedName }.getOrNull() == ADVANCEMENT_BUILDER

    private fun use(reference: Expression, variable: VariableDeclarator, proof: Proof) {
        val parent = reference.parentNode.orElse(null)
        if (parent is AssignExpr && parent.target === reference) {
            if (parent.operator != AssignExpr.Operator.ASSIGN || !advancementFactory(parent.value) || parent.parentNode.orElse(null) !is ExpressionStmt) {
                throw Unproven("builder field `${variable.nameAsString}` is assigned `${parent.value}` (${where(parent)})")
            }
            proof.initializations += parent.value
            return
        }
        val call = parent as? MethodCallExpr
        if (call == null || call.scope.orElse(null) !== reference) throw Unproven("builder field `${variable.nameAsString}` escapes at `$parent` (${where(reference)})")
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: throw Unproven("cannot resolve `$call` (${where(call)})")
        val parameters = (0 until method.numberOfParams).map { method.getParam(it).type.describe() }
        when {
            call.nameAsString == "save" && parameters.size == 2 && parameters[0].startsWith("java.util.function.Consumer") &&
                parameters[1] in setOf("java.lang.String", "net.minecraft.resources.ResourceLocation") -> save(call, proof)
            call.nameAsString in MUTATORS && call.parentNode.orElse(null) is ExpressionStmt && supported(call.nameAsString, parameters) -> Unit
            else -> throw Unproven("builder field `${variable.nameAsString}` is read by `$call` (${where(call)})")
        }
    }

    private fun supported(name: String, parameters: List<String>): Boolean = when (name) {
        "display" -> parameters == listOf("net.minecraft.advancements.DisplayInfo") || parameters.size == 8 &&
            parameters[0] in setOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.level.ItemLike") &&
            parameters.subList(1, 8) == listOf("net.minecraft.network.chat.Component", "net.minecraft.network.chat.Component",
                "net.minecraft.resources.ResourceLocation", "net.minecraft.advancements.AdvancementType", "boolean", "boolean", "boolean")
        "parent" -> parameters == listOf("net.minecraft.advancements.AdvancementHolder") || parameters == listOf("net.minecraft.resources.ResourceLocation")
        "rewards" -> parameters == listOf("net.minecraft.advancements.AdvancementRewards.Builder") || parameters == listOf("net.minecraft.advancements.AdvancementRewards")
        "addCriterion" -> parameters.size == 2 && parameters[0] == "java.lang.String" && parameters[1].startsWith("net.minecraft.advancements.Criterion")
        "requirements" -> parameters == listOf("net.minecraft.advancements.AdvancementRequirements.Strategy") || parameters == listOf("net.minecraft.advancements.AdvancementRequirements")
        "sendsTelemetryEvent" -> parameters.isEmpty()
        else -> false
    }

    /** A save reached only from a data provider's run, with that run's item lookup. */
    private fun save(call: MethodCallExpr, proof: Proof) {
        val method = enclosing(call) ?: throw Unproven("save `$call` (${where(call)}) is not directly in a method")
        proof.saves += call
        reach(method, proof, 0)
    }

    /** The method whose body directly holds [node] (no lambda or anonymous class in between). */
    private fun enclosing(node: Node): MethodDeclaration? {
        var current = node.parentNode.orElse(null)
        while (current != null) {
            when (current) {
                is MethodDeclaration -> return current
                is LambdaExpr, is ObjectCreationExpr, is TypeDeclaration<*>, is ConstructorDeclaration, is InitializerDeclaration -> return null
            }
            current = current.parentNode.orElse(null)
        }
        return null
    }

    private fun reach(method: MethodDeclaration, proof: Proof, depth: Int) {
        if (depth > 4) throw Unproven("`${method.nameAsString}` is not reached from a data provider within four calls")
        if (proof.threaded.any { key(it) == key(method) }) return
        if (!local(method)) throw Unproven("`${method.declarationAsString}` saves the builder but is public, protected or overridable")
        if (method.parameters.any { it.nameAsString == REGISTRIES } || method.findAll(NameExpr::class.java).any { it.nameAsString == REGISTRIES }) {
            throw Unproven("`${method.nameAsString}` already names `$REGISTRIES`")
        }
        proof.threaded += method
        val sites = callSites(method)
        if (sites.isEmpty()) throw Unproven("`${method.nameAsString}` is never called, so no data run supplies its lookup")
        for (site in sites) {
            val caller = callerMethod(site) ?: throw Unproven("`$site` (${where(site)}) is not in a method")
            if (dataProviderRun(caller)) {
                proof.lookups += site to (registriesInScope(site, caller)
                    ?: throw Unproven("`$site` (${where(site)}) has no HolderLookup.Provider from the provider's registries in scope"))
            } else {
                if (site.findAncestor(LambdaExpr::class.java).map { lambda -> generateSequence<Node>(lambda) { it.parentNode.orElse(null) }.any { it === caller } }.orElse(false)) {
                    throw Unproven("`$site` (${where(site)}) runs inside a lambda of `${caller.nameAsString}`")
                }
                proof.lookups += site to REGISTRIES
                reach(caller, proof, depth + 1)
            }
        }
    }

    private fun callerMethod(site: Node): MethodDeclaration? = site.findAncestor(MethodDeclaration::class.java).orElse(null)
        ?.takeIf { method -> generateSequence<Node>(site) { it.parentNode.orElse(null) }.takeWhile { it !== method }
            .none { it is ObjectCreationExpr && it.anonymousClassBody.isPresent || it is TypeDeclaration<*> } }

    private fun dataProviderRun(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "run" || method.parameters.size != 1 || method.isStatic) return false
        if (runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() != "net.minecraft.data.CachedOutput") return false
        return runCatching { method.resolve().declaringType().allAncestors.any { it.qualifiedName == "net.minecraft.data.DataProvider" } }.getOrDefault(false)
    }

    /** A lambda parameter of a `CompletableFuture<HolderLookup.Provider>` stage between [site] and [run]. */
    private fun registriesInScope(site: Node, run: MethodDeclaration): String? {
        var node: Node? = site.parentNode.orElse(null)
        while (node != null && node !== run) {
            val lambda = node as? LambdaExpr
            if (lambda != null && lambda.parameters.size == 1) {
                val stage = lambda.parentNode.orElse(null) as? MethodCallExpr
                val future = stage?.scope?.orElse(null)?.let { scope -> runCatching { Neo2612Resolution.type(scope, types).describe() }.getOrNull() }
                val declared = lambda.getParameter(0).type
                val parameter = if (declared is UnknownType) runCatching { Neo2612Resolution.lambdaParameterErasure(lambda, 0, types) }.getOrNull()
                    else runCatching { declared.resolve() }.getOrNull()
                if (future == "java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider>" &&
                    parameter?.isReferenceType == true && parameter.asReferenceType().qualifiedName == "net.minecraft.core.HolderLookup.Provider") {
                    // The recorder replays with the registries themselves (item lookup and data component defaults).
                    return lambda.getParameter(0).nameAsString
                }
            }
            node = node.parentNode.orElse(null)
        }
        return null
    }

    // ---- Obligation 2: tags the project's data defines ------------------------------------------

    private fun tags(of: MethodCallExpr, method: ResolvedMethodDeclaration) {
        for (index in 0 until method.numberOfParams) {
            if (!method.getParam(index).type.describe().startsWith("net.minecraft.tags.TagKey")) continue
            val argument = of.getArgument(index)
            for (tag in values(argument, 0)) definedItemTag(argument, tag, "so 1.21.1 created it when the class initialized")
        }
    }

    private fun definedItemTag(argument: Expression, tag: Value, consequence: String): String {
        if (tag !is Tag || tag.registry != "minecraft:item") throw Unproven("`$argument` is not an item tag key")
        val path = "data/${tag.namespace}/tags/item/${tag.path}.json"
        if (listOf("src/main/resources", "src/generated/resources").none { project.resolve(it).resolve(path).exists() }) {
            throw Unproven("tag #${tag.namespace}:${tag.path} is not defined by the project's data ($path), $consequence")
        }
        return "${tag.namespace}:${tag.path}"
    }

    /**
     * The item tag a constant [expression] denotes (evaluated as in obligation 2, without following parameters), which
     * the project's own data must define: the mod's data is part of every server data load, so the tag is present in
     * every bound tag set and a lookup of it never fails where 1.21.1 resolved an absent tag lazily to nothing.
     */
    fun constantItemTag(expression: Expression): String = try {
        definedItemTag(expression, Evaluator().evaluate(expression, Frame(emptyMap(), null)),
            "so a 26.1.2 lookup of it fails where 1.21.1 resolved it lazily")
    } catch (failure: Unproven) {
        throw IllegalArgumentException(failure.message)
    }

    /** Every value [expression] can take: a constant, or a never-assigned parameter's argument at every call site. */
    private fun values(expression: Expression, depth: Int): List<Value> {
        if (depth > 4) throw Unproven("`$expression` passes through more than four parameters")
        if (expression is NameExpr) {
            val declaration = runCatching { expression.resolve() }.getOrNull()
            if (declaration is JavaParserParameterDeclaration) {
                val parameter = declaration.wrappedNode
                val method = parameter.parentNode.orElse(null) as? MethodDeclaration ?: throw Unproven("`$expression` is not a method parameter")
                if (assigned(parameter)) throw Unproven("parameter `$expression` is reassigned")
                if (!local(method)) throw Unproven("`${method.declarationAsString}` receives the tag but is public, protected or overridable")
                val index = method.parameters.indexOfFirst { key(it) == key(parameter) }
                val sites = callSites(method)
                if (sites.isEmpty()) return emptyList()
                return sites.flatMap { values(it.getArgument(index), depth + 1) }
            }
        }
        return listOf(Evaluator().evaluate(expression, Frame(emptyMap(), null)))
    }

    // ---- Constant evaluation ----------------------------------------------------------------------

    sealed interface Value
    private data class Str(val value: String) : Value
    private object Null : Value
    private data class Bool(val value: Boolean) : Value
    private data class Enum(val type: EnumDeclaration, val constant: EnumConstantDeclaration) : Value {
        override fun equals(other: Any?) = other is Enum && other.type.fullyQualifiedName == type.fullyQualifiedName && other.constant.nameAsString == constant.nameAsString
        override fun hashCode() = constant.nameAsString.hashCode()
    }
    private data class Location(val namespace: String, val path: String) : Value
    private data class Tag(val registry: String, val namespace: String, val path: String) : Value
    private data class Registry(val id: String) : Value
    private object RootLocale : Value

    private class Frame(val locals: Map<String, Value>, val self: Enum?)

    /** Evaluates the source of a constant expression; anything outside its small language is unproven. */
    private inner class Evaluator {
        private val objects = HashMap<Enum, MutableMap<String, Value>>()
        private var steps = 0

        fun evaluate(expression: Expression, frame: Frame): Value {
            if (++steps > 10_000) throw Unproven("constant evaluation of `$expression` does not terminate")
            return when (expression) {
                is StringLiteralExpr -> Str(expression.asString())
                is NullLiteralExpr -> Null
                is BooleanLiteralExpr -> Bool(expression.value)
                is EnclosedExpr -> evaluate(expression.inner, frame)
                is CastExpr -> evaluate(expression.expression, frame)
                is ThisExpr -> frame.self ?: unproven(expression)
                is BinaryExpr -> binary(expression, frame)
                is ConditionalExpr -> when (val condition = evaluate(expression.condition, frame)) {
                    Bool(true) -> evaluate(expression.thenExpr, frame)
                    Bool(false) -> evaluate(expression.elseExpr, frame)
                    else -> unproven(expression, "condition $condition")
                }
                is NameExpr -> frame.locals[expression.nameAsString] ?: declared(expression, frame)
                is FieldAccessExpr -> access(expression, frame)
                is MethodCallExpr -> call(expression, frame)
                else -> unproven(expression)
            }
        }

        private fun unproven(expression: Node, detail: String = ""): Nothing =
            throw Unproven("cannot evaluate `$expression`${if (detail.isEmpty()) "" else " ($detail)"} at ${where(expression)}")

        private fun binary(expression: BinaryExpr, frame: Frame): Value {
            val left = evaluate(expression.left, frame)
            val right = evaluate(expression.right, frame)
            return when (expression.operator) {
                BinaryExpr.Operator.PLUS -> if (left is Str && right is Str) Str(left.value + right.value) else unproven(expression)
                BinaryExpr.Operator.EQUALS -> Bool(left == right)
                BinaryExpr.Operator.NOT_EQUALS -> Bool(left != right)
                else -> unproven(expression)
            }
        }

        private fun declared(name: NameExpr, frame: Frame): Value {
            val declaration = runCatching { name.resolve() }.getOrNull() ?: unproven(name)
            if (declaration.isField) {
                val owner = runCatching { declaration.asField().declaringType().qualifiedName }.getOrNull()
                if (owner == "net.minecraft.core.registries.Registries" && name.nameAsString == "ITEM") return Registry("minecraft:item")
                if (owner == "java.util.Locale" && name.nameAsString == "ROOT") return RootLocale
            }
            return when (declaration) {
                is JavaParserEnumConstantDeclaration -> enumValue(declaration.wrappedNode)
                is JavaParserFieldDeclaration -> fieldValue(declaration, frame.self, name)
                else -> unproven(name)
            }
        }

        private fun enumValue(constant: EnumConstantDeclaration): Enum =
            Enum(constant.parentNode.orElse(null) as? EnumDeclaration ?: unproven(constant), constant)

        private fun fieldValue(field: JavaParserFieldDeclaration, self: Enum?, at: Node): Value {
            val declarator = field.variableDeclarator
            if (field.isStatic) {
                if (!field.wrappedNode.isFinal) unproven(at, "static field is not final")
                return evaluate(declarator.initializer.orElse(null) ?: unproven(at, "static field has no initializer"), Frame(emptyMap(), null))
            }
            val owner = self ?: unproven(at, "instance field outside its object")
            return instance(owner)[declarator.nameAsString] ?: unproven(at, "field not assigned by the constructor")
        }

        private fun access(access: FieldAccessExpr, frame: Frame): Value {
            if (access.scope is ThisExpr) {
                val self = frame.self ?: unproven(access)
                return instance(self)[access.nameAsString] ?: unproven(access)
            }
            val resolved = runCatching { access.resolve() }.getOrNull()
            // Platform constants by identity: the item registry key and the root locale.
            if (resolved != null && resolved.isField) {
                val owner = runCatching { resolved.asField().declaringType().qualifiedName }.getOrNull()
                if (owner == "net.minecraft.core.registries.Registries" && access.nameAsString == "ITEM") return Registry("minecraft:item")
                if (owner == "java.util.Locale" && access.nameAsString == "ROOT") return RootLocale
            }
            when (resolved) {
                is JavaParserEnumConstantDeclaration -> return enumValue(resolved.wrappedNode)
                is JavaParserFieldDeclaration -> if (resolved.isStatic) return fieldValue(resolved, null, access)
            }
            val scope = evaluate(access.scope, frame)
            if (scope is Enum) return instance(scope)[access.nameAsString] ?: unproven(access)
            unproven(access)
        }

        private fun call(call: MethodCallExpr, frame: Frame): Value {
            val scope = call.scope.orElse(null)
            val receiver = scope?.takeUnless { typeName(it) }?.let { evaluate(it, frame) }
            if (receiver is Enum && call.nameAsString == "name" && call.arguments.isEmpty()) return Str(receiver.constant.nameAsString)
            val arguments = call.arguments.map { evaluate(it, frame) }
            if (receiver is Str) return string(call, receiver.value, arguments)
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: unproven(call)
            val owner = method.declaringType().qualifiedName
            platform(owner, call.nameAsString, arguments)?.let { return it }
            val declaration = (method as? JavaParserMethodDeclaration)?.wrappedNode
            if (declaration != null) {
                val self = if (method.isStatic) null else (receiver as? Enum ?: if (scope == null) frame.self else null) ?: unproven(call, "receiver")
                val body = declaration.body.orElse(null)?.statements ?: unproven(call)
                val returned = (body.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) ?: unproven(call, "body is not one return")
                val locals = declaration.parameters.mapIndexed { index, parameter -> parameter.nameAsString to arguments[index] }.toMap()
                if (locals.size != arguments.size) unproven(call)
                return evaluate(returned, Frame(locals, self))
            }
            if (method.isStatic && arguments.all { it is Str || it is Null }) {
                val result = Bytecode.evaluate(method, arguments.map { (it as? Str)?.value })
                if (result != null) return Str(result)
            }
            unproven(call, "$owner#${call.nameAsString} has no proven value")
        }

        private fun string(call: MethodCallExpr, value: String, arguments: List<Value>): Value = when {
            call.nameAsString == "toLowerCase" && arguments == listOf(RootLocale) -> Str(value.lowercase(Locale.ROOT))
            call.nameAsString == "toUpperCase" && arguments == listOf(RootLocale) -> Str(value.uppercase(Locale.ROOT))
            call.nameAsString == "concat" && arguments.size == 1 && arguments[0] is Str -> Str(value + (arguments[0] as Str).value)
            call.nameAsString == "trim" && arguments.isEmpty() -> Str(value.trim())
            else -> unproven(call)
        }

        private fun platform(owner: String, name: String, arguments: List<Value>): Value? {
            fun location(value: String): Location = if (':' in value) Location(value.substringBefore(':'), value.substringAfter(':')) else Location("minecraft", value)
            return when {
                owner == "net.minecraft.resources.ResourceLocation" && name == "fromNamespaceAndPath" && arguments.size == 2 && arguments.all { it is Str } ->
                    Location((arguments[0] as Str).value, (arguments[1] as Str).value)
                owner == "net.minecraft.resources.ResourceLocation" && name == "parse" && arguments.singleOrNull() is Str -> location((arguments[0] as Str).value)
                owner == "net.minecraft.resources.ResourceLocation" && name == "withDefaultNamespace" && arguments.singleOrNull() is Str ->
                    Location("minecraft", (arguments[0] as Str).value)
                owner == "net.minecraft.tags.TagKey" && name == "create" && arguments.size == 2 && arguments[0] is Registry && arguments[1] is Location ->
                    (arguments[1] as Location).let { Tag((arguments[0] as Registry).id, it.namespace, it.path) }
                owner == "net.minecraft.tags.ItemTags" && name == "create" && arguments.singleOrNull() is Location ->
                    (arguments[0] as Location).let { Tag("minecraft:item", it.namespace, it.path) }
                else -> null
            }
        }

        /** The fields an enum constant's constructors assign: `this(...)` delegation, then `this.f = ...`. */
        private fun instance(value: Enum): Map<String, Value> = objects[value] ?: run {
            if (value.constant.classBody.isNonEmpty) unproven(value.constant, "constant has a body")
            val fields = mutableMapOf<String, Value>()
            objects[value] = fields
            val arguments = value.constant.arguments.map { evaluate(it, Frame(emptyMap(), null)) }
            construct(value, constructor(value.type, value.constant.arguments.size, value.constant), arguments, fields)
            fields
        }

        private fun constructor(type: EnumDeclaration, arity: Int, at: Node): ConstructorDeclaration =
            type.constructors.filter { it.parameters.size == arity && it.parameters.none { p -> p.isVarArgs } }.singleOrNull()
                ?: unproven(at, "no single constructor of arity $arity")

        private fun construct(value: Enum, constructor: ConstructorDeclaration, arguments: List<Value>, fields: MutableMap<String, Value>) {
            val frame = Frame(constructor.parameters.mapIndexed { index, parameter -> parameter.nameAsString to arguments[index] }.toMap(), value)
            val statements = constructor.body.statements
            val delegation = statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            if (delegation != null) {
                if (!delegation.isThis) unproven(delegation)
                val next = constructor(value.type, delegation.arguments.size, delegation)
                construct(value, next, delegation.arguments.map { evaluate(it, frame) }, fields)
            } else {
                // Instance field initializers run before the body of a constructor that does not delegate.
                for (field in value.type.fields.filter { !it.isStatic }) for (variable in field.variables) {
                    variable.initializer.ifPresent { fields[variable.nameAsString] = evaluate(it, Frame(emptyMap(), value)) }
                }
            }
            for (statement in statements.drop(if (delegation != null) 1 else 0)) {
                val assignment = (statement as? ExpressionStmt)?.expression as? AssignExpr ?: unproven(statement)
                if (assignment.operator != AssignExpr.Operator.ASSIGN) unproven(statement)
                val name = when (val target = assignment.target) {
                    is FieldAccessExpr -> if (target.scope is ThisExpr) target.nameAsString else unproven(statement)
                    is NameExpr -> if (target.nameAsString !in frame.locals) target.nameAsString else unproven(statement)
                    else -> unproven(statement)
                }
                fields[name] = evaluate(assignment.value, frame)
            }
        }
    }

    /**
     * A library static method over strings, read from its class file: it may only load its String arguments and
     * string constants, `Locale.ROOT`, call `String#toLowerCase/toUpperCase(Locale)`, `trim()`, `concat(String)`, or
     * another such static method of the same class, cast to String and return. Anything else has no proven value.
     */
    private object Bytecode {
        fun evaluate(method: ResolvedMethodDeclaration, arguments: List<String?>): String? = runCatching {
            val field = generateSequence<Class<*>>(method.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }
                .firstOrNull { it.type.simpleName == "CtMethod" } ?: return null
            field.isAccessible = true
            val ctMethod = field.get(method)
            val descriptor = call(ctMethod, "getSignature") as String
            val declaring = call(ctMethod, "getDeclaringClass")!!
            val classFile = call(declaring, "getClassFile2")!!
            val bytes = ByteArrayOutputStream().also { out ->
                DataOutputStream(out).use { call(classFile, "write", it) }
            }.toByteArray()
            val parsed = ClassBytes(bytes)
            parsed.run(method.name, descriptor, arguments, 0)
        }.getOrNull()

        /** A public method of [target], called through the public type that declares it (implementations may be hidden). */
        private fun call(target: Any, name: String, vararg arguments: Any): Any? {
            val method = generateSequence<Class<*>>(target.javaClass) { it.superclass }
                .filter { java.lang.reflect.Modifier.isPublic(it.modifiers) }
                .flatMap { type -> type.methods.asSequence().filter { it.declaringClass == type || java.lang.reflect.Modifier.isPublic(it.declaringClass.modifiers) } }
                .firstOrNull { it.name == name && it.parameterCount == arguments.size } ?: throw NoSuchMethodException(name)
            return method.invoke(target, *arguments)
        }
    }

    private class ClassBytes(bytes: ByteArray) {
        private val pool = arrayOfNulls<Any>(0x10000)
        private val methods = HashMap<String, ByteArray>()
        private lateinit var self: String

        private class Ref(val owner: Int, val nameAndType: Int)
        private class NameAndType(val name: Int, val descriptor: Int)
        private class ClassRef(val name: Int)
        private class StringRef(val value: Int)

        init {
            val input = DataInputStream(bytes.inputStream())
            require(input.readInt() == 0xCAFEBABE.toInt())
            input.readUnsignedShort(); input.readUnsignedShort()
            val count = input.readUnsignedShort()
            var index = 1
            while (index < count) {
                when (val tag = input.readUnsignedByte()) {
                    1 -> pool[index] = input.readUTF()
                    3 -> pool[index] = input.readInt()
                    4 -> pool[index] = input.readFloat()
                    5 -> { pool[index] = input.readLong(); index++ }
                    6 -> { pool[index] = input.readDouble(); index++ }
                    7 -> pool[index] = ClassRef(input.readUnsignedShort())
                    8 -> pool[index] = StringRef(input.readUnsignedShort())
                    9, 10, 11 -> pool[index] = Ref(input.readUnsignedShort(), input.readUnsignedShort())
                    12 -> pool[index] = NameAndType(input.readUnsignedShort(), input.readUnsignedShort())
                    15 -> { input.readUnsignedByte(); input.readUnsignedShort() }
                    16, 19, 20 -> input.readUnsignedShort()
                    17, 18 -> input.readInt()
                    else -> throw IllegalArgumentException("constant pool tag $tag")
                }
                index++
            }
            input.readUnsignedShort()
            self = className(input.readUnsignedShort())
            input.readUnsignedShort()
            repeat(input.readUnsignedShort()) { input.readUnsignedShort() }
            repeat(input.readUnsignedShort()) { skipMember(input) }
            repeat(input.readUnsignedShort()) {
                input.readUnsignedShort()
                val name = pool[input.readUnsignedShort()] as String
                val descriptor = pool[input.readUnsignedShort()] as String
                repeat(input.readUnsignedShort()) {
                    val attribute = pool[input.readUnsignedShort()] as String
                    val length = input.readInt()
                    if (attribute == "Code") {
                        input.readUnsignedShort(); input.readUnsignedShort()
                        val code = ByteArray(input.readInt()).also { input.readFully(it) }
                        methods[name + descriptor] = code
                        input.skipBytes(length - 8 - code.size)
                    } else input.skipBytes(length)
                }
            }
        }

        private fun skipMember(input: DataInputStream) {
            input.readUnsignedShort(); input.readUnsignedShort(); input.readUnsignedShort()
            repeat(input.readUnsignedShort()) { input.readUnsignedShort(); input.skipBytes(input.readInt()) }
        }

        private fun className(index: Int) = pool[(pool[index] as ClassRef).name] as String
        private fun member(index: Int): Triple<String, String, String> {
            val ref = pool[index] as Ref
            val nat = pool[ref.nameAndType] as NameAndType
            return Triple(className(ref.owner), pool[nat.name] as String, pool[nat.descriptor] as String)
        }

        fun run(name: String, descriptor: String, arguments: List<String?>, depth: Int): String? {
            if (depth > 8 || !descriptor.endsWith(")Ljava/lang/String;")) return null
            val parameters = descriptor.substringAfter('(').substringBefore(')')
            if (parameters != "Ljava/lang/String;".repeat(arguments.size)) return null
            val code = methods[name + descriptor] ?: return null
            val stack = ArrayDeque<Any?>()
            var pc = 0
            fun u1() = code[pc++].toInt() and 0xFF
            fun u2() = (u1() shl 8) or u1()
            while (pc < code.size) {
                when (val opcode = u1()) {
                    0x2a, 0x2b, 0x2c, 0x2d -> stack.addLast(arguments.getOrNull(opcode - 0x2a) ?: return null)
                    0x19 -> stack.addLast(arguments.getOrNull(u1()) ?: return null)
                    0x12, 0x13 -> {
                        val constant = pool[if (opcode == 0x12) u1() else u2()] as? StringRef ?: return null
                        stack.addLast(pool[constant.value] as String)
                    }
                    0xb2 -> {
                        val (owner, field, _) = member(u2())
                        if (owner != "java/util/Locale" || field != "ROOT") return null
                        stack.addLast(Locale.ROOT)
                    }
                    0xb6 -> {
                        val (owner, method, type) = member(u2())
                        if (owner != "java/lang/String") return null
                        when (method + type) {
                            "toLowerCase(Ljava/util/Locale;)Ljava/lang/String;" -> { val locale = stack.removeLast(); val value = stack.removeLast() as? String ?: return null
                                if (locale != Locale.ROOT) return null; stack.addLast(value.lowercase(Locale.ROOT)) }
                            "toUpperCase(Ljava/util/Locale;)Ljava/lang/String;" -> { val locale = stack.removeLast(); val value = stack.removeLast() as? String ?: return null
                                if (locale != Locale.ROOT) return null; stack.addLast(value.uppercase(Locale.ROOT)) }
                            "trim()Ljava/lang/String;" -> stack.addLast((stack.removeLast() as? String ?: return null).trim())
                            "concat(Ljava/lang/String;)Ljava/lang/String;" -> { val tail = stack.removeLast() as? String ?: return null
                                val head = stack.removeLast() as? String ?: return null; stack.addLast(head + tail) }
                            else -> return null
                        }
                    }
                    0xb8 -> {
                        val (owner, method, type) = member(u2())
                        if (owner != self) return null
                        val count = type.substringAfter('(').substringBefore(')').split(';').count { it.isNotEmpty() }
                        val values = (0 until count).map { stack.removeLast() as? String ?: return null }.reversed()
                        stack.addLast(run(method, type, values, depth + 1) ?: return null)
                    }
                    0xc0 -> if (className(u2()) != "java/lang/String") return null
                    0xb0 -> return stack.removeLastOrNull() as? String
                    else -> return null
                }
            }
            return null
        }
    }

    // ---- Rewrites --------------------------------------------------------------------------------

    fun plan(unit: CompilationUnit, recorder: String, reprints: MutableList<Expression>): List<() -> Unit> {
        if (deferred.isEmpty()) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        val prefix = unitKey(unit)
        val keys = listOf(deferred, criteria.keys, wrapped, deferredParameters, recorderFields, recorderInitializations, saves, threaded, lookupArguments.keys)
        if (keys.none { set -> set.any { it.unit == prefix } }) return emptyList()
        val ofCalls = HashMap<Key, MethodCallExpr>()
        unit.findAll(MethodCallExpr::class.java).forEach { ofCalls[key(it, prefix)] = it }
        for (node in unit.findAll(Node::class.java)) {
            if (!node.range.isPresent) continue
            val key = key(node, prefix)
            when {
                node is VariableDeclarator && key in recorderFields -> actions += { node.setType(StaticJavaParser.parseClassOrInterfaceType(recorder)) }
                node is MethodCallExpr && key in recorderInitializations ->
                    actions += { node.setScope(StaticJavaParser.parseExpression(recorder)) }
                node is Parameter && key in deferredParameters ->
                    actions += { node.setType(StaticJavaParser.parseClassOrInterfaceType("$recorder.Deferred")) }
                node is Expression && key in wrapped -> {
                    val wrapper = MethodCallExpr(StaticJavaParser.parseExpression("$recorder.Deferred"), "of")
                    actions += {
                        val placeholder = NullLiteralExpr()
                        node.replace(placeholder)
                        wrapper.addArgument(node)
                        placeholder.replace(wrapper)
                    }
                    reprints += wrapper
                }
                node is Expression && key in criteria -> {
                    val of = ofCalls[criteria.getValue(key)] ?: throw IllegalStateException("Deferred predicate moved: ${where(node)}")
                    // A typed parameter: the lexical printer spaces an untyped one as `( name)`.
                    val lambda = LambdaExpr(NodeList(Parameter(StaticJavaParser.parseType(ITEM_LOOKUP), LOOKUP)), NullLiteralExpr())
                        .setEnclosingParameters(true)
                    actions += {
                        of.arguments.addFirst(NameExpr(LOOKUP))
                        val placeholder = NullLiteralExpr()
                        node.replace(placeholder)
                        lambda.setBody(ExpressionStmt(node))
                        placeholder.replace(lambda)
                    }
                    reprints += lambda
                }
                node is MethodCallExpr && key in saves -> actions += { node.arguments.addFirst(NameExpr(REGISTRIES)) }
                node is MethodDeclaration && key in threaded -> actions += {
                    node.parameters.addFirst(Parameter(StaticJavaParser.parseType(REGISTRIES_TYPE), REGISTRIES))
                    // As in the datagen threading: reattach the planned return type so renames inside it are printed.
                    val planned = StaticJavaParser.parseType(node.type.toString())
                    node.setType(com.github.javaparser.ast.type.VoidType())
                    node.setType(planned)
                }
            }
            if (node is MethodCallExpr && key in lookupArguments) {
                val lookup = lookupArguments.getValue(key)
                actions += { node.arguments.addFirst(StaticJavaParser.parseExpression(lookup)) }
            }
        }
        return actions
    }

    companion object {
        const val ITEM_PREDICATE_BUILDER = "net.minecraft.advancements.critereon.ItemPredicate.Builder"
        const val ADVANCEMENT_BUILDER = "net.minecraft.advancements.Advancement.Builder"
        const val CRITERION = "net.minecraft.advancements.Criterion"
        const val LOOKUP = "modporterItems"
        /** The data run's registries a recorder save replays with, threaded from the provider's registries future. */
        const val REGISTRIES = "modporterRegistries"
        private const val REGISTRIES_TYPE = "net.minecraft.core.HolderLookup.Provider"
        private const val ITEM_LOOKUP = "net.minecraft.core.HolderGetter<net.minecraft.world.item.Item>"
        private val MUTATORS = setOf("addCriterion", "display", "parent", "rewards", "requirements", "sendsTelemetryEvent")
    }
}
