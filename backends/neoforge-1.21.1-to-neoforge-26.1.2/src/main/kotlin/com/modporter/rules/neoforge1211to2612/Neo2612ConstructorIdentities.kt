package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration
import com.modporter.core.pipeline.ReportNote
import java.util.Collections
import java.util.IdentityHashMap

/** Carry each actual registry ID to source-owned constructor property allocation. */
internal class Neo2612ConstructorIdentities(private val units: Collection<CompilationUnit>, private val itemHelpers: String? = null,
    /** Plain 1.21.1 -> 26.1.2 method renames of the API delta, by (owner, name, argument count): a builder call's 26.1.2 name. */
    private val renames: Map<Triple<String, String, Int>, Set<String>> = emptyMap(),
    /** Package prefixes and 26.1.2 jars of the linked ported libraries, whose constructors a registered block or item may call. */
    private val libraries: List<Pair<List<String>, java.nio.file.Path>> = emptyList()) {
    private data class BoundConstructor(val source: ConstructorDeclaration,
        val registry: String, val id: String, var terminal: Boolean = false,
        var delegate: BoundConstructor? = null)
    private val classes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { declaration -> declaration.fullyQualifiedName.orElse(null)?.let { it to declaration } }.toMap()
    private val transported = IdentityHashMap<ConstructorDeclaration, BoundConstructor>()
    private val sites = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
    private val extraActions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val names = IdentityHashMap<CompilationUnit, MutableSet<String>>()

    fun actions(unit: CompilationUnit): List<() -> Unit> = extraActions[unit].orEmpty()

    private fun add(owner: Node, action: () -> Unit) {
        extraActions.getOrPut(owner.findCompilationUnit().orElseThrow()) { mutableListOf() } += action
    }

    private fun fresh(owner: Node): String {
        val unit = owner.findCompilationUnit().orElseThrow()
        val used = names.getOrPut(unit) { unit.findAll(SimpleName::class.java).map { it.identifier }.toMutableSet() }
        var id = "modporterConstructionId"
        var suffix = 0
        while (id in used) id = "modporterConstructionId${++suffix}"
        used += id
        return id
    }

    private fun properties(registry: String) = if (registry == "ITEM")
        "net.minecraft.world.item.Item.Properties" else "net.minecraft.world.level.block.state.BlockBehaviour.Properties"

    private fun sourceClass(creation: ObjectCreationExpr): ClassOrInterfaceDeclaration? =
        classes[creation.type.resolve().asReferenceType().qualifiedName]

    private fun bind(owner: ClassOrInterfaceDeclaration, count: Int,
                     fallback: () -> ResolvedConstructorDeclaration): ConstructorDeclaration {
        val candidates = owner.constructors.filter { it.parameters.size == count && it.parameters.none { p -> p.isVarArgs } }
        if (candidates.size == 1) return candidates.single()
        val signature = fallback().qualifiedSignature
        return owner.constructors.singleOrNull { it.resolve().qualifiedSignature == signature }
            ?: throw IllegalArgumentException("Constructor has no explicit source implementation: $signature")
    }

    private fun propertyIndex(constructor: ResolvedConstructorDeclaration, registry: String) =
        (0 until constructor.numberOfParams).singleOrNull { constructor.getParam(it).type.describe() == properties(registry) }

    /** The Properties parameter of a project constructor, its simple type name bound as javac binds it ([parameterType]). */
    private fun sourcePropertyIndex(source: ConstructorDeclaration, registry: String): Int? {
        val owner = source.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        return source.parameters.indices.singleOrNull { parameterType(source.getParameter(it), owner) == properties(registry) }
    }

    /** Same-object evidence of the project constructors whose Properties parameter the registration site identifies. */
    private val sameObjects = IdentityHashMap<ConstructorDeclaration, String>()

    /**
     * The Properties object project constructor [source] receives as parameter [index] reaches a platform constructor as the
     * same object (lead decisions, data rounds 6c and 7: every registered constructor, not only a codec's), so an id set on it at
     * the registration site is the id the platform constructor reads, as with vanilla 26.1.2 Blocks#register / Items#register,
     * which call `factory.apply(properties.setId(id))` (Blocks.java:7200-7203). The constructor's first statement passes it, as
     * the only argument naming it, to the next constructor as a value [same] proves is that object; a project constructor
     * reached that way is proven in turn, and a platform constructor taking it as its Properties parameter ends the chain. Any
     * other step fails closed (BlockBehaviour.Properties#ofFullCopy and #ofLegacyCopy, for instance, copy no id:
     * BlockBehaviour.java:1018-1060). Returns the evidence.
     */
    private fun sameObject(source: ConstructorDeclaration, index: Int, registry: String, seen: List<ConstructorDeclaration> = emptyList()): String {
        if (seen.isEmpty()) sameObjects[source]?.let { return it }
        val owner = source.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
        val parameter = source.getParameter(index)
        val label = "${owner.nameAsString}(${source.parameters.joinToString { it.type.toString() }})"
        val type = properties(registry).split('.').takeLast(2).joinToString(".")
        fun fail(reason: String): Nothing = throw IllegalArgumentException("Registered constructor properties are not proven to reach the 26.1.2 platform " +
            "constructor as the same object, so the id set on them at the registration site may not be the one it reads: $label $reason")
        if (seen.any { it === source }) fail("delegates back to itself")
        val invocation = source.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            ?: fail("passes `${parameter.nameAsString}` to no explicit super(...) or this(...) call")
        if (invocation.expression.isPresent) fail("passes it to the qualified superclass construction `$invocation`")
        fun mentions(node: Node) = node.findAll(NameExpr::class.java).any { it.nameAsString == parameter.nameAsString }
        val carriers = invocation.arguments.withIndex().filter { mentions(it.value) }
        val carrier = carriers.singleOrNull() ?: fail(if (carriers.isEmpty()) "does not pass `${parameter.nameAsString}` to `$invocation`"
            else "names `${parameter.nameAsString}` in several arguments of `$invocation`")
        val steps = same(carrier.value, parameter.nameAsString, registry, emptyList(), false) { reason -> fail("passes `${carrier.value}`, $reason") }
        val passed = (if (seen.isEmpty()) label else "$label, which") + " passes `${parameter.nameAsString}`" + through(steps)
        val next = if (invocation.isThis) owner else parent(owner)
        val evidence = if (next != null) {
            val target = bind(next, invocation.arguments.size) { Neo2612Resolution.constructor(invocation) }
            if (sourcePropertyIndex(target, registry) != carrier.index) fail("passes it to `$invocation`, whose argument ${carrier.index + 1} is not its $type parameter")
            "$passed to " + sameObject(target, carrier.index, registry, seen + source)
        } else {
            val resolved = runCatching { Neo2612Resolution.constructor(invocation) }.getOrNull() ?: fail("passes it to `$invocation`, which does not resolve")
            val declaring = resolved.declaringType().qualifiedName
            if (carrier.index >= resolved.numberOfParams || resolved.getParam(carrier.index).type.describe() != properties(registry))
                fail("passes it to `$invocation`, whose argument ${carrier.index + 1} is not its $type parameter")
            if (libraries.any { (prefixes, _) -> prefixes.any { declaring.startsWith(it) } })
                "$passed to " + libraryChain(declaring, resolved.numberOfParams, carrier.index, registry, ::fail)
            else {
                if (!declaring.startsWith("net.minecraft.") && !declaring.startsWith("net.neoforged."))
                    fail("passes it to the constructor of $declaring, which is neither a project, a linked library nor a 26.1.2 platform class")
                "$passed to the platform constructor ${declaring.substringAfterLast('.')} (as the 1.21.1 source names it)"
            }
        }
        if (seen.isEmpty()) sameObjects[source] = evidence
        return evidence
    }

    /** One step of a same-object proof: a [SELF_RETURNING] builder call, a project helper or an Optional/conditional choice. */
    private class Step(val text: String, val builder: Boolean = false)

    private fun through(steps: List<Step>): String = if (steps.isEmpty()) "" else " through " + steps.joinToString(", ") { it.text } + when {
        steps.all { it.builder } -> " (each returns `this`: javap of minecraft-patched-26.1.2.126.jar)"
        steps.any { it.builder } -> " (the builder calls return `this`: javap of minecraft-patched-26.1.2.126.jar)"
        else -> ""
    }

    /** Proven `map(...).orElse(...)` calls on a java.util.Optional and their callees, re-read by [recheck] after the port's edits. */
    private val optionals = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
    private val helperCalls = IdentityHashMap<MethodCallExpr, MethodDeclaration>()

    /**
     * Steps proving that [value] evaluates to the object variable [name] holds, innermost first, or [fail] with the reason:
     * - [name] itself (a parameter, never assigned where it is read: a constructor's first statement or [helperReturns]);
     * - a call of a [SELF_RETURNING] builder method on such a value whose arguments do not name [name];
     * - a static project method given such a value as its only argument naming [name], whose every return gives that
     *   parameter back ([helperReturns]); a static method has no override that could run instead;
     * - `o.map(x -> V).orElse(W)` on a java.util.Optional `o` with V and W proven: Optional is a final class whose map returns
     *   `empty()` or `Optional.ofNullable(mapper.apply(value))` and whose orElse returns the present value or its argument
     *   ([OPTIONAL_EVIDENCE]), so the result is the mapper's result or W;
     * - `c ? V : W` with V and W proven.
     * With [ported], [value] is a 26.1.2 expression another rule wrote: builder names are read as written, and only the
     * Optional and helper calls proven before the port's edits ([optionals], [helperCalls]) are followed.
     */
    private fun same(value: Expression, name: String, registry: String, helpers: List<MethodDeclaration>, ported: Boolean,
                     fail: (String) -> Nothing): List<Step> {
        fun mentions(node: Node) = node.findAll(NameExpr::class.java).any { it.nameAsString == name }
        fun other(part: Expression): Nothing = fail("and `$part` is not `$name`, a builder chain on it, a static project helper returning it, " +
            "or an Optional map/orElse or conditional choice of these")
        return when (value) {
            is NameExpr -> if (value.nameAsString == name) emptyList() else other(value)
            is EnclosedExpr -> same(value.inner, name, registry, helpers, ported, fail)
            is ConditionalExpr -> {
                val chosen = listOf(value.thenExpr, value.elseExpr).map { same(it, name, registry, helpers, ported, fail) }
                listOf(Step("`?:` whose branches both give `$name` back (${chosen.joinToString("; ") { "`$name`" + through(it) }})"))
            }
            is MethodCallExpr -> {
                val call: MethodCallExpr = value
                val map = (call.scope.orElse(null) as? MethodCallExpr)?.takeIf { call.nameAsString == "orElse" && call.arguments.size == 1 &&
                    it.nameAsString == "map" && it.arguments.size == 1 && it.scope.isPresent }
                when {
                    map != null && (if (ported) call in optionals else optional(map.scope.get(), fail)) -> {
                        val mapper = map.getArgument(0) as? LambdaExpr
                        val results = mapper?.takeIf { it.parameters.size == 1 }?.let { lambdaResults(it) }
                            ?: fail("and the mapper of `$map` is not a one-parameter lambda")
                        val mapped = results.map { same(it, name, registry, helpers, ported, fail) }
                        val other = same(call.getArgument(0), name, registry, helpers, ported, fail)
                        if (!ported) optionals += call
                        listOf(Step("Optional#map(...)#orElse(...), which give back the mapper's result or the orElse argument ($OPTIONAL_EVIDENCE): the " +
                            "mapper returns `$name`${mapped.joinToString(";") { through(it) }} and the orElse argument is `$name`${through(other)}"))
                    }
                    call.scope.map { mentions(it) }.orElse(false) -> {
                        val steps = same(call.scope.get(), name, registry, helpers, ported, fail)
                        val count = call.arguments.size
                        val type = properties(registry).split('.').takeLast(2).joinToString(".")
                        // The 26.1.2 name the port gives the call (the API delta's plain renames, noCollission -> noCollision for one).
                        val targets = renames[Triple(properties(registry), call.nameAsString, count)] ?: setOf(call.nameAsString)
                        val table = SELF_RETURNING.getValue(properties(registry))
                        fun proven(target: String) = table[target].let { it != null && (count in it || VARARGS in it) }
                        if (!(targets.all(::proven) || ported && proven(call.nameAsString)))
                            fail("and `${call.nameAsString}` with $count argument(s) is not a $type method the 26.1.2 bytecode proves returns the same object")
                        if (call.arguments.any { mentions(it) }) fail("and `${call.nameAsString}` names `$name` in its arguments")
                        propertySubclasses(registry).firstOrNull { (_, methods) -> targets.any { it in methods } || call.nameAsString in methods }?.let { (subclass, _) ->
                            fail("and the project subclass $subclass of $type declares `${call.nameAsString}`, so the javap evidence of the platform method may not bind")
                        }
                        steps + Step("${call.nameAsString}(...)" + (targets.singleOrNull()?.takeIf { it != call.nameAsString }?.let { " (26.1.2 $it)" } ?: ""), builder = true)
                    }
                    else -> {
                        val arguments = call.arguments.withIndex().filter { mentions(it.value) }
                        val argument = arguments.singleOrNull() ?: if (arguments.isEmpty()) other(call) else fail("and `$call` names `$name` in several arguments")
                        val method = if (ported) helperCalls[call]?.takeIf { it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size }
                            ?: fail("and `$call` is not a project helper call proven before the port's edits")
                        else projectMethod(call) ?: fail("and `$call` does not resolve to a static project method with a body")
                        val inner = same(argument.value, name, registry, helpers, ported, fail)
                        val evidence = helperReturns(method, argument.index, registry, helpers, fail)
                        if (!ported) helperCalls[call] = method
                        inner + Step("the static project helper $evidence")
                    }
                }
            }
            else -> other(value)
        }
    }

    /** Whether [receiver] is a java.util.Optional; a `map(...).orElse(...)` on anything else fails closed. */
    private fun optional(receiver: Expression, fail: (String) -> Nothing): Boolean {
        val type = runCatching { receiver.calculateResolvedType() }.getOrNull()
        if (type == null || !type.isReferenceType || type.asReferenceType().qualifiedName != "java.util.Optional")
            fail("and `$receiver`, whose map(...).orElse(...) it calls, does not resolve to a java.util.Optional")
        return true
    }

    /** The values a lambda's body gives back: its expression, or the expression of each of its own returns. */
    private fun lambdaResults(lambda: LambdaExpr): List<Expression>? = when (val body = lambda.body) {
        is com.github.javaparser.ast.stmt.ExpressionStmt -> listOf(body.expression)
        is com.github.javaparser.ast.stmt.BlockStmt -> ownReturns(body).map { it.expression.orElse(null) ?: return null }
        else -> null
    }

    /** The return statements of [body] itself, not of a lambda or class declared inside it. */
    private fun ownReturns(body: com.github.javaparser.ast.stmt.BlockStmt): List<com.github.javaparser.ast.stmt.ReturnStmt> =
        body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).filter { statement ->
            generateSequence(statement.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== body }
                .none { it is LambdaExpr || it is ObjectCreationExpr || it is com.github.javaparser.ast.body.TypeDeclaration<*> }
        }

    private fun assigns(method: MethodDeclaration, name: String) = method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name }

    /** The static project method [call] invokes, as JavaParser binds it, or null. */
    private fun projectMethod(call: MethodCallExpr): MethodDeclaration? {
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return null
        val owner = runCatching { resolved.declaringType().qualifiedName }.getOrNull()?.let { classes[it] } ?: return null
        val candidates = owner.methods.filter { it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size && it.parameters.none { p -> p.isVarArgs } }
        val method = candidates.singleOrNull() ?: candidates.singleOrNull { runCatching { it.resolve().qualifiedSignature }.getOrNull() == resolved.qualifiedSignature }
        return method?.takeIf { it.isStatic && it.body.isPresent }
    }

    private val helperEvidence = IdentityHashMap<MethodDeclaration, MutableMap<Int, String>>()

    /**
     * Evidence that every return of static project method [method] gives back its parameter [index] as the same object ([same]
     * on each return expression; the parameter is never assigned). The port's other rules may rewrite the body (the armour
     * family's withDurability, for one), so the rewritten returns are proven again after those edits ([recheck]).
     */
    private fun helperReturns(method: MethodDeclaration, index: Int, registry: String, helpers: List<MethodDeclaration>, fail: (String) -> Nothing): String {
        helperEvidence[method]?.get(index)?.let { return it }
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).map { it.nameAsString }.orElse("?")
        val label = "$owner.${method.nameAsString}(${method.parameters.joinToString { it.type.toString() }})"
        if (helpers.any { it === method }) fail("and the project helper $label calls itself")
        val parameter = method.getParameter(index).nameAsString
        if (assigns(method, parameter)) fail("and the project helper $label assigns its parameter `$parameter`")
        val returns = ownReturns(method.body.orElseThrow())
        val proofs = returns.map { statement ->
            val result = statement.expression.orElse(null) ?: fail("and the project helper $label returns no value")
            same(result, parameter, registry, helpers + method, false) { reason -> fail("and the project helper $label returns `$result`, $reason") }
        }
        val evidence = "$label, whose every return gives back its parameter `$parameter`" +
            (if (proofs.all { it.isEmpty() }) "" else " (" + proofs.joinToString("; ") { "`$parameter`" + through(it) } + ")")
        helperEvidence.getOrPut(method) { mutableMapOf() }[index] = evidence
        val planned = returns.map { it to it.toString() }
        add(method) { recheck(method, index, parameter, registry, planned, label) }
        return evidence
    }

    /**
     * After every other rule's edits: a return of [method] the port rewrote or added (the armour family's 26.1.2 withDurability
     * body, for one) is proven again as 26.1.2 code ([same] with ported), the others stand as proven. Fails closed.
     */
    private fun recheck(method: MethodDeclaration, index: Int, parameter: String, registry: String,
                        planned: List<Pair<com.github.javaparser.ast.stmt.ReturnStmt, String>>, label: String) {
        fun fail(reason: String): Nothing = throw IllegalStateException("Registered constructor properties are no longer proven to reach the 26.1.2 " +
            "platform constructor as the same object after the port's edits of the project helper $label: $reason")
        if (!method.isStatic || method.parameters.size <= index || method.getParameter(index).nameAsString != parameter || assigns(method, parameter))
            fail("its signature, static modifier or parameter `$parameter` changed")
        val body = method.body.orElse(null) ?: fail("it has no body")
        for (statement in ownReturns(body)) {
            if (planned.any { (node, text) -> node === statement && text == statement.toString() }) continue
            val result = statement.expression.orElse(null) ?: fail("it returns no value")
            same(result, parameter, registry, listOf(method), true) { reason -> fail("it returns `$result`, $reason") }
        }
    }

    /** Project subclasses of the registry's Properties class and the methods each declares; a builder call they declare is unproven. */
    private val subclassesOf = mutableMapOf<String, List<Pair<String, Set<String>>>>()

    private fun propertySubclasses(registry: String): List<Pair<String, Set<String>>> = subclassesOf.getOrPut(registry) {
        val found = linkedMapOf<String, ClassOrInterfaceDeclaration>()
        var names = setOf("Properties")
        var targets = setOf(properties(registry))
        while (true) {
            val next = classes.filter { (name, declaration) -> name !in found && declaration.extendedTypes.any { extended ->
                extended.nameAsString in names && runCatching { extended.resolve().asReferenceType().qualifiedName }.getOrNull() in targets } }
            if (next.isEmpty()) break
            found += next
            names = next.values.map { it.nameAsString }.toSet()
            targets = next.keys
        }
        found.map { (name, declaration) -> name to declaration.methods.map { it.nameAsString }.toSet() }
    }

    /**
     * The constructors of linked library class [first] and its library superclasses pass their Properties parameter on as the
     * same object, proven from the 26.1.2 library jar's bytecode: the one constructor with [count] parameters and the
     * Properties at [index] begins exactly `aload_0; aload <that parameter>; invokespecial <its superclass>.<init>(Properties)V`
     * (MMLib BaseHorizonBlock, for one). The first non-library superclass must be a platform class, whose constructor takes the
     * Properties as that methodref's descriptor says. Any other shape fails closed.
     */
    private fun libraryChain(first: String, count: Int, index: Int, registry: String, fail: (String) -> Nothing): String {
        val props = "L" + properties(registry).removeSuffix(".Properties").replace('.', '/') + "\$Properties;"
        var type = first
        var parameters = count
        var position = index
        val steps = mutableListOf<String>()
        while (true) {
            val jar = libraries.firstOrNull { (prefixes, _) -> prefixes.any { type.startsWith(it) } }?.second ?: break
            val file = runCatching {
                java.util.zip.ZipFile(jar.toFile()).use { zip ->
                    zip.getEntry(type.replace('.', '/') + ".class")?.let { entry -> zip.getInputStream(entry).use { javassist.bytecode.ClassFile(java.io.DataInputStream(it)) } }
                }
            }.getOrNull() ?: fail("passes it to the linked library class $type, which its 26.1.2 jar ${jar.fileName} does not hold readably")
            val constructors = file.methods.map { it as javassist.bytecode.MethodInfo }.filter { method ->
                method.name == "<init>" && descriptorParameters(method.descriptor).let { it.size == parameters && it[position] == props }
            }
            val constructor = constructors.singleOrNull() ?: fail("passes it to $type, whose 26.1.2 bytecode (${jar.fileName}) declares ${constructors.size} " +
                "constructors with $parameters parameters taking the Properties at ${position + 1}")
            val slot: Int = 1 + descriptorParameters(constructor.descriptor).take(position).count() +
                descriptorParameters(constructor.descriptor).take(position).count { it == "J" || it == "D" }
            val code = constructor.codeAttribute?.code ?: fail("passes it to $type, whose 26.1.2 constructor has no code")
            fun op(at: Int) = if (at < code.size) code[at].toInt() and 0xff else -1
            val load = when {
                slot in 1..3 && op(1) == 0x2a + slot -> 1
                op(1) == 0x19 && op(2) == slot -> 2
                else -> 0
            }
            val call = 1 + load
            val reference = ((op(call + 1) shl 8) or op(call + 2)).takeIf { op(0) == 0x2a && load > 0 && op(call) == 0xb7 }
            val pool = file.constPool
            if (reference == null || pool.getTag(reference) != javassist.bytecode.ConstPool.CONST_Methodref || pool.getMethodrefName(reference) != "<init>" ||
                pool.getMethodrefClassName(reference) != file.superclass || pool.getMethodrefType(reference) != "($props)V")
                fail("passes it to $type, whose 26.1.2 constructor (${jar.fileName}) does not begin by passing its Properties parameter unchanged to " +
                    "its superclass constructor taking only it")
            steps += "$type (${jar.fileName}: aload_0, aload $slot, invokespecial ${file.superclass}.<init>($props)V)"
            type = file.superclass
            parameters = 1
            position = 0
        }
        if (!type.startsWith("net.minecraft.") && !type.startsWith("net.neoforged."))
            fail("passes it through linked library constructors to $type, which is neither a linked library nor a 26.1.2 platform class")
        return "the linked library constructors " + steps.joinToString(", then ") + ", which pass it unchanged to the 26.1.2 platform constructor " +
            type.substringAfterLast('.')
    }

    /** The parameter descriptors of a method descriptor. */
    private fun descriptorParameters(descriptor: String): List<String> {
        val result = mutableListOf<String>()
        var at = 1
        while (at < descriptor.length && descriptor[at] != ')') {
            val start = at
            while (descriptor[at] == '[') at++
            at = if (descriptor[at] == 'L') descriptor.indexOf(';', at) + 1 else at + 1
            result += descriptor.substring(start, at)
        }
        return result
    }

    private fun identified(value: Expression, registry: String, id: String): Expression =
        MethodCallExpr(value.clone(), "setId").addArgument(StaticJavaParser.parseExpression(
            "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.$registry, $id)"))

    /**
     * Wraps argument [index] of [call] in `.setId(...)` keeping the argument node itself in the tree: other planned edits
     * inside it (a food builder moved into its Consumable, say) still apply to the printed target. A clone would leave
     * them on a detached copy whose lexical text the printer still reads, so the printed and planned targets differ.
     */
    private fun isFreshItemProperties(expr: Expression): Boolean = when (expr) {
        is ObjectCreationExpr -> expr.type.asString().endsWith("Properties") && expr.arguments.isEmpty()
        is EnclosedExpr -> isFreshItemProperties(expr.inner)
        is MethodCallExpr -> expr.scope.map(::isFreshItemProperties).orElse(false)
        else -> false
    }

    private fun hasExplicitItemDescription(expr: Expression): Boolean = when (expr) {
        is EnclosedExpr -> hasExplicitItemDescription(expr.inner)
        is MethodCallExpr -> expr.nameAsString in setOf(
            "overrideDescription", "useBlockDescriptionPrefix", "useItemDescriptionPrefix"
        ) || expr.scope.map(::hasExplicitItemDescription).orElse(false)
        else -> false
    }

    private fun identify(
        call: com.github.javaparser.ast.nodeTypes.NodeWithArguments<*>,
        index: Int,
        registry: String,
        id: String,
        targetArg: Expression? = null
    ) {
        val actualIndex = if (targetArg != null) {
            call.arguments.indexOfFirst { it === targetArg }.takeIf { it >= 0 }
                ?: call.arguments.indexOfFirst { it.findAll(Expression::class.java).any { n -> n === targetArg } }.takeIf { it >= 0 }
                ?: index.coerceAtMost(call.arguments.size - 1)
        } else index
        val value = call.getArgument(actualIndex)
        val resetDescription = registry == "ITEM" && !isFreshItemProperties(value) && !hasExplicitItemDescription(value)
        val wrapper = MethodCallExpr(NameExpr("modporterIdentified"), "setId").addArgument(StaticJavaParser.parseExpression(
            "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.$registry, $id)"))
        val outer = if (resetDescription) MethodCallExpr(wrapper, "useItemDescriptionPrefix") else wrapper
        call.setArgument(actualIndex, outer)
        wrapper.setScope(value)
    }

    /**
     * 1.21.1 platform item constructors and factories without an Item.Properties parameter built their own:
     * SmithingTemplateItem(appliesTo, ingredients, upgradeDescription, baseSlotDescription, additionsSlotDescription,
     * baseSlotEmptyIcons, additionalSlotEmptyIcons, FeatureFlag...) called `super(new Item.Properties().requiredFeatures(flags))`
     * (1.21.1 SmithingTemplateItem.java:90), and its createArmorTrimTemplate / createNetheriteUpgradeTemplate factories
     * (:100-127) pass their flags (none for the upgrade) to it. The generated LegacySmithingTemplateItem takes that
     * Properties as its last argument, identified with the registry key like every other registered item.
     */
    private fun platformProperties(flags: List<Expression>, id: String): Expression = identified(
        MethodCallExpr(StaticJavaParser.parseExpression("new net.minecraft.world.item.Item.Properties()"), "requiredFeatures", NodeList(flags.map { it.clone() })),
        "ITEM", id)

    private val platformSites = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
    private val reprints = IdentityHashMap<CompilationUnit, MutableList<Expression>>()

    /** The lexical printer does not always observe a creation's type or a call's new scope; the API pass reattaches these. */
    fun reprints(unit: CompilationUnit): List<Expression> = reprints[unit].orEmpty()

    private fun reprint(expression: Expression) { reprints.getOrPut(expression.findCompilationUnit().orElseThrow()) { mutableListOf() } += expression }

    private fun platformCreation(creation: ObjectCreationExpr, registry: String, id: String): (() -> Unit)? {
        if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != SMITHING_TEMPLATE) return null
        require(registry == "ITEM" && itemHelpers != null && creation.anonymousClassBody.isEmpty && creation.arguments.size >= 7) {
            "1.21.1 SmithingTemplateItem construction has no 26.1.2 registered template transport: $creation"
        }
        platformSites += creation
        return {
            val flags = creation.arguments.drop(7).toList()
            flags.forEach { creation.arguments.remove(it) }
            creation.setType(StaticJavaParser.parseClassOrInterfaceType("$itemHelpers.LegacySmithingTemplateItem"))
            creation.addArgument(platformProperties(flags, id))
            Unit
        }.also { reprint(creation) }
    }

    /**
     * The generated first-hop RecordItem bridge, proven against its exact source template. Its Item.Properties argument is
     * identified at each registration call site, so the public five-argument helper keeps its data-analysis ABI and shared
     * calls receive their own registry keys without baking one key into the helper.
     */
    private fun legacyRecordFactory(call: MethodCallExpr): MethodDeclaration? {
        if (call.nameAsString != "create") return null
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return null
        val qualified = runCatching { resolved.declaringType().qualifiedName }.getOrNull() ?: return null
        if (!qualified.matches(LEGACY_RECORD_HELPER)) return null
        val owner = classes[qualified]
            ?: throw IllegalArgumentException("Generated LegacyRecordItems helper is not source-owned: $qualified")
        val signature = resolved.qualifiedSignature
        val method = owner.methods.singleOrNull { candidate ->
            runCatching { candidate.resolve().qualifiedSignature }.getOrNull() == signature
        } ?: throw IllegalArgumentException("Generated LegacyRecordItems#create has no exact source implementation: $signature")
        require(owner.parentNode.orElse(null) is CompilationUnit && owner.isPublic && owner.isFinal && !owner.isInterface &&
            owner.fields.isEmpty() && owner.typeParameters.isEmpty() && owner.extendedTypes.isEmpty() && owner.implementedTypes.isEmpty()) {
            "Generated LegacyRecordItems helper no longer has its reviewed public final source shape: $qualified"
        }
        val constructor = owner.constructors.singleOrNull()
        require(constructor != null && constructor.isPrivate && constructor.parameters.isEmpty() && constructor.body.statements.isEmpty()) {
            "Generated LegacyRecordItems helper no longer has its reviewed private empty constructor: $qualified"
        }
        require(owner.methods.size == 1 && method.nameAsString == "create" && method.isPublic && method.isStatic &&
            method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty() && method.parameters.none { it.isVarArgs } &&
            runCatching { method.type.resolve().describe() }.getOrNull() == ITEM &&
            method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() } == LEGACY_RECORD_PARAMETERS) {
            "Generated LegacyRecordItems#create no longer has the reviewed five-argument signature: $method"
        }
        val statement = method.body.orElseThrow().statements.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt
            ?: throw IllegalArgumentException("Generated LegacyRecordItems#create no longer has one return statement: $method")
        val creation = statement.expression.orElse(null) as? ObjectCreationExpr
            ?: throw IllegalArgumentException("Generated LegacyRecordItems#create no longer returns an Item construction: $method")
        require(creation.anonymousClassBody.isEmpty && creation.arguments.size == 1 &&
            runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM) {
            "Generated LegacyRecordItems#create no longer returns one plain Item: $creation"
        }
        val playable = creation.getArgument(0) as? MethodCallExpr
            ?: throw IllegalArgumentException("Generated LegacyRecordItems#create no longer passes jukeboxPlayable Properties: $creation")
        require(playable.nameAsString == "jukeboxPlayable" && playable.arguments.size == 1 &&
            runCatching { playable.resolve().declaringType().qualifiedName }.getOrNull() == properties("ITEM")) {
            "Generated LegacyRecordItems#create no longer calls Item.Properties#jukeboxPlayable: $playable"
        }
        val propertiesParameter = method.getParameter(2)
        val keyParameter = method.getParameter(4)
        val propertiesUse = playable.scope.orElse(null) as? NameExpr
        val keyUse = playable.getArgument(0) as? NameExpr
        require(propertiesUse != null && keyUse != null &&
            runCatching { propertiesUse.resolve().toAst().orElse(null) }.getOrNull() === propertiesParameter &&
            runCatching { keyUse.resolve().toAst().orElse(null) }.getOrNull() === keyParameter) {
            "Generated LegacyRecordItems#create no longer transports its Properties and jukebox key parameters exactly: $playable"
        }
        val uses = method.body.orElseThrow().findAll(NameExpr::class.java).groupingBy { use ->
            method.parameters.indexOfFirst { parameter ->
                runCatching { use.resolve().toAst().orElse(null) }.getOrNull() === parameter
            }
        }.eachCount()
        require((0 until method.parameters.size).all { index -> uses[index] == when (index) { 2, 4 -> 1; else -> null } }) {
            "Generated LegacyRecordItems#create no longer evaluates legacy metadata only at its call site: $method"
        }
        return method
    }

    /** Whether [call] is a reviewed source-generated factory or a 1.21.1 SmithingTemplateItem factory. */
    fun platformFactory(call: MethodCallExpr): Boolean = legacyRecordFactory(call) != null ||
        call.nameAsString in SMITHING_FACTORIES &&
        runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == SMITHING_TEMPLATE

    fun factory(call: MethodCallExpr, registry: String, id: String): () -> Unit {
        if (legacyRecordFactory(call) != null) {
            require(registry == "ITEM") { "Generated LegacyRecordItems helper is used outside the item registry: $call" }
            platformSites += call
            return { identify(call, 2, registry, id) }
        }
        require(registry == "ITEM" && itemHelpers != null) { "1.21.1 SmithingTemplateItem factory has no 26.1.2 registered template transport: $call" }
        val fixed = if (call.nameAsString == "createNetheriteUpgradeTemplate") 0 else 1
        require(call.arguments.size >= fixed) { "1.21.1 SmithingTemplateItem factory has no bound pattern: $call" }
        platformSites += call
        return {
            val flags = call.arguments.drop(fixed).toList()
            flags.forEach { call.arguments.remove(it) }
            call.setScope(StaticJavaParser.parseExpression("$itemHelpers.LegacySmithingTemplateItem"))
            call.addArgument(platformProperties(flags, id))
            Unit
        }.also { reprint(call) }
    }

    fun creation(creation: ObjectCreationExpr, registry: String, id: String): () -> Unit {
        val owner = sourceClass(creation)
        val source = owner?.let { bind(it, creation.arguments.size) { Neo2612Resolution.constructor(creation) } }
        val index = if (source != null) sourcePropertyIndex(source, registry) else propertyIndex(Neo2612Resolution.constructor(creation), registry)
        if (index != null) {
            // The vanilla shape: the id goes on the Properties at the registration site and the constructor stays as it is.
            if (source != null) sameObject(source, index, registry)
            val targetArg = creation.getArgument(index)
            return { identify(creation, index, registry, id, targetArg) }
        }
        if (source == null) platformCreation(creation, registry, id)?.let { return it }
        require(source != null) { "Constructor properties need source ownership: $creation" }
        transport(source, registry)
        sites += creation
        return { creation.arguments.add(0, NameExpr(id)) }
    }

    fun reference(reference: MethodReferenceExpr, registry: String, id: String): () -> Unit {
        require(reference.identifier == "new" && reference.scope.isTypeExpr) {
            "Registry constructor reference needs an explicit source type: $reference"
        }
        val type = reference.scope.asTypeExpr().type
        val owner = classes[type.resolve().asReferenceType().qualifiedName]
            ?: throw IllegalArgumentException("Registry constructor reference lacks source ownership: $reference")
        // A zero-arg source factory is distinct from property-taking codec constructors.
        val constructor = owner.constructors.singleOrNull { it.parameters.isEmpty() }
            ?: throw IllegalArgumentException("Registry constructor reference needs a unique zero-argument source factory: $reference")
        require(owner.constructors.none { other -> other.parameters.size == 1 &&
            other.getParameter(0).type.resolve().describe() in setOf("net.minecraft.resources.ResourceLocation", "java.lang.Object") }) {
            "Registry constructor reference has ambiguous supplier/function overloads: $reference"
        }
        transport(constructor, registry)
        sites += reference
        return {
            val creation = ObjectCreationExpr().setType(StaticJavaParser.parseClassOrInterfaceType(type.toString()))
                .addArgument(NameExpr(id))
            reference.replace(LambdaExpr(NodeList(Parameter(UnknownType(), id)), creation)
                .setEnclosingParameters(false))
        }
    }

    private fun parent(owner: ClassOrInterfaceDeclaration): ClassOrInterfaceDeclaration? =
        owner.extendedTypes.singleOrNull()?.resolve()?.asReferenceType()?.qualifiedName?.let { classes[it] }

    private fun transport(source: ConstructorDeclaration, registry: String): BoundConstructor {
        transported[source]?.let { require(it.registry == registry); return it }
        val owner = source.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
        require(owner.parentNode.orElse(null) is CompilationUnit || owner.isStatic) {
            "Registry constructor has an untransported enclosing instance: ${owner.nameAsString}"
        }
        val expectedBase = if (registry == "ITEM") "net.minecraft.world.item.Item" else "net.minecraft.world.level.block.Block"
        require(owner.resolve().allAncestors.any { it.qualifiedName == expectedBase }) {
            "Source constructor is outside the bound $registry hierarchy: ${owner.nameAsString}"
        }
        require(source.parameters.none { it.isVarArgs }) { "Registry constructor varargs need explicit identity transport: $source" }
        val projected = listOf("net.minecraft.resources.Identifier") + source.parameters.map {
            it.type.resolve().describe().replace("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier")
        }
        require(owner.constructors.none { it !== source && it.parameters.map { p ->
            p.type.resolve().describe().replace("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier")
        } == projected }) { "Registry constructor identity would collide with an existing overload: ${owner.nameAsString}" }
        val info = BoundConstructor(source, registry, fresh(source))
        transported[source] = info
        add(source) { source.parameters.add(0, Parameter(StaticJavaParser.parseType("net.minecraft.resources.Identifier"), info.id)) }
        val invocation = source.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
        if (invocation == null) {
            val base = parent(owner)
                ?: throw IllegalArgumentException("Implicit superclass constructor lacks source identity transport: ${owner.nameAsString}")
            val target = base.constructors.singleOrNull { it.parameters.isEmpty() }
                ?: throw IllegalArgumentException("Implicit superclass constructor has no unique source factory: ${owner.nameAsString}")
            info.delegate = transport(target, registry)
            sites += source
            add(source) { source.body.statements.addFirst(StaticJavaParser.parseStatement("super(${info.id});")) }
        } else {
            require(invocation.expression.isEmpty) { "Qualified superclass construction needs enclosing-instance transport: $invocation" }
            val targetOwner = if (invocation.isThis) owner else parent(owner)
            val target = targetOwner?.let { bind(it, invocation.arguments.size) { Neo2612Resolution.constructor(invocation) } }
            val index = if (target != null) sourcePropertyIndex(target, registry) else propertyIndex(Neo2612Resolution.constructor(invocation), registry)
            if (index != null) {
                if (target != null) sameObject(target, index, registry)
                info.terminal = true
                val targetArg = invocation.getArgument(index)
                add(source) {
                    require(invocation.findCompilationUnit().orElse(null) === source.findCompilationUnit().orElseThrow()) {
                        "Another API contract replaced the constructor property invocation"
                    }
                    identify(invocation, index, registry, info.id, targetArg)
                }
            } else if (target == null && registry == "ITEM" && itemHelpers != null && invocation.arguments.size >= 7 &&
                owner.extendedTypes.singleOrNull()?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() } == SMITHING_TEMPLATE) {
                info.terminal = true
                sites += invocation
                add(source) {
                    val flags = invocation.arguments.drop(7).toList()
                    flags.forEach { invocation.arguments.remove(it) }
                    invocation.addArgument(platformProperties(flags, info.id))
                    Unit
                }
            } else {
                require(target != null) { "Superclass properties lack source identity transport: $invocation" }
                info.delegate = transport(target, registry)
                sites += invocation
                add(source) { invocation.arguments.add(0, NameExpr(info.id)) }
            }
        }
        return info
    }

    /** Native BlockBehaviour.simpleCodec passes an already identified Properties object: the Properties-only constructor it calls, or null. */
    private fun propertyCodec(reference: MethodReferenceExpr, owner: ClassOrInterfaceDeclaration): ConstructorDeclaration? {
        val call = reference.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.scope.isPresent || call.nameAsString != "simpleCodec" || call.arguments.size != 1 || call.getArgument(0) !== reference) return null
        val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        val ancestors = enclosing.resolve().allAncestors.mapNotNull { it.typeDeclaration.orElse(null) }
        if (enclosing.methods.any { it.nameAsString == "simpleCodec" } || ancestors.any {
                it.qualifiedName != "net.minecraft.world.level.block.state.BlockBehaviour" && it.declaredMethods.any { m -> m.name == "simpleCodec" }
            }) return null
        val native = ancestors.singleOrNull { it.qualifiedName == "net.minecraft.world.level.block.state.BlockBehaviour" } ?: return null
        val function = native.declaredMethods.singleOrNull { it.name == "simpleCodec" && it.numberOfParams == 1 }?.getParam(0)?.type ?: return null
        if (!function.isReferenceType || function.asReferenceType().qualifiedName != "java.util.function.Function" ||
            function.asReferenceType().typeParametersValues().firstOrNull()?.describe() != properties("BLOCK")) return null
        return owner.constructors.filter { it.parameters.size == 1 && parameterType(it.getParameter(0), owner) == properties("BLOCK") }.singleOrNull()
    }

    /**
     * `simpleCodec(p -> new Block(args...))` where the targeted constructor calls `super(BlockBehaviour.Properties)`
     * optionally followed solely by `registerDefaultState(...)` statements that do not reference constructor parameters,
     * and any lambda constructor arguments are side-effect-free literals: returns the lambda's Properties parameter name
     * so the codec can forward `p` to a private `(Properties)` constructor instead of colliding with the transported
     * registered constructor.
     */
    private fun simpleCodecZeroArgLambda(
        creation: ObjectCreationExpr,
        owner: ClassOrInterfaceDeclaration,
        source: ConstructorDeclaration
    ): String? {
        if (creation.anonymousClassBody.isPresent) return null
        if (source.parameters.any { parameterType(it, owner) == properties("BLOCK") }) return null
        if (creation.arguments.any { it !is LiteralExpr }) return null
        val superCall = source.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return null
        if (superCall.isThis || superCall.arguments.size != 1) return null
        if (runCatching { superCall.getArgument(0).calculateResolvedType().describe() }.getOrNull() != properties("BLOCK")) return null
        val paramNames = source.parameters.map { it.nameAsString }.toSet()
        val trailingOk = source.body.statements.drop(1).all { stmt ->
            val expr = (stmt as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr ?: return@all false
            expr.nameAsString == "registerDefaultState" && expr.arguments.size == 1 &&
                (expr.scope.isEmpty || expr.scope.get() is ThisExpr) &&
                expr.findAll(NameExpr::class.java).none { it.nameAsString in paramNames }
        }
        if (!trailingOk) return null
        var node: Node = creation
        while (node.parentNode.orElse(null) is EnclosedExpr) node = node.parentNode.get()
        val parent = node.parentNode.orElse(null)
        val lambda = when (parent) {
            is LambdaExpr -> parent.takeIf { it.expressionBody.orElse(null) === node }
            is com.github.javaparser.ast.stmt.ExpressionStmt -> (parent.parentNode.orElse(null) as? LambdaExpr)?.takeIf { it.body === parent }
            is com.github.javaparser.ast.stmt.ReturnStmt -> (parent.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt)
                ?.takeIf { it.statements.size == 1 }
                ?.let { it.parentNode.orElse(null) as? LambdaExpr }
            else -> null
        } ?: return null
        val param = lambda.parameters.singleOrNull() ?: return null
        val call = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.scope.isPresent || call.nameAsString != "simpleCodec" || call.arguments.size != 1 || call.getArgument(0) !== lambda) return null
        val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        val ancestors = runCatching { enclosing.resolve().allAncestors.mapNotNull { it.typeDeclaration.orElse(null) } }.getOrNull() ?: return null
        if (enclosing.methods.any { it.nameAsString == "simpleCodec" } || ancestors.any {
                it.qualifiedName != "net.minecraft.world.level.block.state.BlockBehaviour" && it.declaredMethods.any { m -> m.name == "simpleCodec" }
            }) return null
        val native = ancestors.singleOrNull { it.qualifiedName == "net.minecraft.world.level.block.state.BlockBehaviour" } ?: return null
        val function = native.declaredMethods.singleOrNull { it.name == "simpleCodec" && it.numberOfParams == 1 }?.getParam(0)?.type ?: return null
        if (!function.isReferenceType || function.asReferenceType().qualifiedName != "java.util.function.Function" ||
            function.asReferenceType().typeParametersValues().firstOrNull()?.describe() != properties("BLOCK")) return null
        return param.nameAsString
    }

    /**
     * The type a constructor parameter names, as javac binds it. A simple type name that a member type of the class or of an
     * enclosing class has (declared or inherited, JLS 8.5) shadows every imported type of that name (JLS 6.4.1), but
     * JavaParser binds a type imported on demand first: TwilightForest SortLogCoreBlock(Properties) with `import java.util.*`
     * names BlockBehaviour.Properties, which it inherits, not java.util.Properties. Member types of different qualified names
     * (an ambiguity javac rejects) or a type variable of that name leave JavaParser's binding.
     */
    private fun parameterType(parameter: Parameter, owner: ClassOrInterfaceDeclaration): String? {
        val type = parameter.type as? com.github.javaparser.ast.type.ClassOrInterfaceType
        val constructor = parameter.parentNode.orElse(null) as? ConstructorDeclaration
        if (type != null && !type.scope.isPresent && !type.typeArguments.isPresent &&
            constructor?.typeParameters?.none { it.nameAsString == type.nameAsString } != false) {
            var next: ClassOrInterfaceDeclaration? = owner
            while (next != null) {
                val scope: ClassOrInterfaceDeclaration = next
                if (scope.typeParameters.any { it.nameAsString == type.nameAsString }) break
                val resolved = runCatching { scope.resolve() }.getOrNull() ?: break
                val members = (listOf(resolved) + runCatching { resolved.allAncestors.mapNotNull { it.typeDeclaration.orElse(null) } }.getOrDefault(emptyList()))
                    .flatMap { declaration -> runCatching { declaration.internalTypes().toList() }.getOrDefault(emptyList()).filter { member ->
                        member.name == type.nameAsString && (declaration === resolved ||
                            (member as? com.github.javaparser.resolution.declarations.HasAccessSpecifier)?.accessSpecifier() != com.github.javaparser.ast.AccessSpecifier.PRIVATE)
                    } }.map { it.qualifiedName }.distinct()
                if (members.size == 1) return members.single()
                if (members.size > 1) break
                next = scope.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            }
        }
        return runCatching { parameter.type.resolve().describe() }.getOrNull()
    }

    private data class SelfRegistration(val idExpression: Expression, val guardCondition: Expression?)

    /**
     * Proves a construct-then-register constructor body that registers `this` into `Registries.ITEM` or
     * `Registries.BLOCK` using an id expression computable purely from constructor parameters (optionally guarded by a
     * leading `if (param == null) return;` / `throw`). Returns the pure id expression and optional non-null guard so
     * 26.1.2 `Properties#setId` can run inside `super(...)` before `Item`/`Block` reads its id.
     */
    private fun selfRegistration(ctor: ConstructorDeclaration, registry: String): SelfRegistration? {
        val statements = ctor.body.statements
        if (statements.size < 2) return null
        val paramNames = ctor.parameters.map { it.nameAsString }.toSet()
        val reassigned = ctor.body.findAll(AssignExpr::class.java).mapNotNull { (it.target as? NameExpr)?.nameAsString }.toSet()
        val pureLocals = linkedMapOf<String, Expression>()
        val fieldAliases = linkedMapOf<String, Expression>()
        var guard: Expression? = null

        fun substitute(expr: Expression, depth: Int = 0): Expression? {
            if (depth > 8) return null
            val copy = expr.clone()
            fun walk(node: Expression): Expression? {
                return when (node) {
                    is ThisExpr -> null
                    is SuperExpr -> null
                    is NameExpr -> {
                        val name = node.nameAsString
                        when {
                            name in paramNames -> node.clone()
                            name in pureLocals -> substitute(pureLocals.getValue(name), depth + 1)
                            name in fieldAliases -> substitute(fieldAliases.getValue(name), depth + 1)
                            else -> {
                                val resolved = runCatching { node.resolve() }.getOrNull()
                                if (resolved == null || (resolved.isField && resolved.asField().isStatic)) node.clone() else null
                            }
                        }
                    }
                    is FieldAccessExpr -> {
                        if (node.scope is ThisExpr && (node.scope as ThisExpr).typeName.isEmpty) {
                            fieldAliases[node.nameAsString]?.let { substitute(it, depth + 1) }
                        } else {
                            val scope = walk(node.scope) ?: return null
                            FieldAccessExpr(scope, node.nameAsString)
                        }
                    }
                    is MethodCallExpr -> {
                        val scope = if (node.scope.isPresent) walk(node.scope.get()) ?: return null else null
                        val args = node.arguments.map { walk(it) ?: return null }
                        MethodCallExpr(scope, node.nameAsString).apply { args.forEach(::addArgument) }
                    }
                    is BinaryExpr -> {
                        val left = walk(node.left) ?: return null
                        val right = walk(node.right) ?: return null
                        BinaryExpr(left, right, node.operator)
                    }
                    is EnclosedExpr -> walk(node.inner)?.let(::EnclosedExpr)
                    is CastExpr -> walk(node.expression)?.let { CastExpr(node.type.clone(), it) }
                    is ConditionalExpr -> {
                        val c = walk(node.condition) ?: return null
                        val t = walk(node.thenExpr) ?: return null
                        val e = walk(node.elseExpr) ?: return null
                        ConditionalExpr(c, t, e)
                    }
                    is LiteralExpr -> node.clone()
                    else -> null
                }
            }
            return walk(copy)
        }

        fun extractRegistryId(call: MethodCallExpr, targetArg: Expression, depth: Int = 0): Expression? {
            if (depth > 4) return null
            val resolved = runCatching { call.resolve() }.getOrNull() ?: return null
            val ownerClass = classes[resolved.declaringType().qualifiedName] ?: return null
            val callee = ownerClass.methods.singleOrNull { candidate ->
                candidate.nameAsString == call.nameAsString && candidate.parameters.size == call.arguments.size &&
                    runCatching { candidate.resolve().qualifiedSignature == resolved.qualifiedSignature }.getOrDefault(false)
            } ?: return null
            val receiver = call.scope.orElse(null)
            fun bindCalleeExpr(expr: Expression): Expression? {
                val map = callee.parameters.mapIndexed { idx, p -> p.nameAsString to call.getArgument(idx) }.toMap()
                fun rewrite(n: Expression): Expression? {
                    return when (n) {
                        is ThisExpr -> receiver?.clone()
                        is NameExpr -> map[n.nameAsString]?.clone() ?: run {
                            val r = runCatching { n.resolve() }.getOrNull()
                            when {
                                r?.isField == true && !r.asField().isStatic -> receiver?.let { FieldAccessExpr(it.clone(), n.nameAsString) }
                                else -> n.clone()
                            }
                        }
                        is FieldAccessExpr -> {
                            val s = rewrite(n.scope) ?: return null
                            FieldAccessExpr(s, n.nameAsString)
                        }
                        is MethodCallExpr -> {
                            val s = if (n.scope.isPresent) rewrite(n.scope.get()) ?: return null else receiver?.clone()
                            val a = n.arguments.map { rewrite(it) ?: return null }
                            MethodCallExpr(s, n.nameAsString).apply { a.forEach(::addArgument) }
                        }
                        is BinaryExpr -> {
                            val l = rewrite(n.left) ?: return null
                            val r = rewrite(n.right) ?: return null
                            BinaryExpr(l, r, n.operator)
                        }
                        is EnclosedExpr -> rewrite(n.inner)?.let(::EnclosedExpr)
                        is LiteralExpr -> n.clone()
                        else -> null
                    }
                }
                return rewrite(expr)
            }
            val objParamIndex = call.arguments.indexOfFirst { it === targetArg }
            if (objParamIndex < 0) return null
            val objParamName = callee.getParameter(objParamIndex).nameAsString
            // Direct root registration signature: (T obj, ResourceLocation id, ResourceKey<Registry<T>> registry)
            if (callee.parameters.size == 3 && objParamIndex == 0) {
                val idParamType = runCatching { callee.getParameter(1).type.resolve().describe() }.getOrNull()
                val regParamType = runCatching { callee.getParameter(2).type.resolve().describe() }.getOrNull()
                if (idParamType in setOf("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier") &&
                    regParamType?.startsWith("net.minecraft.resources.ResourceKey<") == true) {
                    val regArg = call.getArgument(2)
                    val regName = (regArg as? FieldAccessExpr)?.nameAsString
                    val regOwner = (regArg as? FieldAccessExpr)?.let { runCatching { it.resolve().asField().declaringType().qualifiedName }.getOrNull() }
                    if (regName == registry && regOwner == "net.minecraft.core.registries.Registries") {
                        return call.getArgument(1).clone()
                    }
                }
            }
            val body = callee.body.orElse(null) ?: return null
            val forwarding = body.statements.mapNotNull { (it as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr }
                .filter { inner -> inner.arguments.any { (it as? NameExpr)?.nameAsString == objParamName } }
                .singleOrNull() ?: return null
            val innerTarget = forwarding.arguments.first { (it as? NameExpr)?.nameAsString == objParamName }
            val innerId = extractRegistryId(forwarding, innerTarget, depth + 1) ?: return null
            return bindCalleeExpr(innerId)
        }

        val matches = mutableListOf<SelfRegistration>()
        for (stmt in statements.drop(1)) {
            when (stmt) {
                is com.github.javaparser.ast.stmt.ExpressionStmt -> {
                    val expr = stmt.expression
                    when (expr) {
                        is VariableDeclarationExpr -> {
                            for (v in expr.variables) {
                                if (v.nameAsString in reassigned) continue
                                val init = v.initializer.orElse(null) ?: continue
                                substitute(init)?.let { pureLocals[v.nameAsString] = it }
                            }
                        }
                        is AssignExpr -> {
                            if (expr.operator == AssignExpr.Operator.ASSIGN && expr.target is FieldAccessExpr &&
                                (expr.target as FieldAccessExpr).scope is ThisExpr) {
                                val fieldName = (expr.target as FieldAccessExpr).nameAsString
                                substitute(expr.value)?.let { fieldAliases[fieldName] = it }
                            }
                        }
                        is MethodCallExpr -> {
                            val thisArg = expr.arguments.singleOrNull { it is ThisExpr && it.typeName.isEmpty }
                            if (thisArg != null) {
                                val rawId = extractRegistryId(expr, thisArg)
                                val pureId = rawId?.let { substitute(it) }
                                if (pureId != null) matches += SelfRegistration(pureId, guard?.clone())
                            }
                        }
                    }
                }
                is com.github.javaparser.ast.stmt.IfStmt -> {
                    if (stmt.elseStmt.isEmpty && guard == null) {
                        val exits = stmt.thenStmt is com.github.javaparser.ast.stmt.ReturnStmt ||
                            stmt.thenStmt is com.github.javaparser.ast.stmt.ThrowStmt ||
                            (stmt.thenStmt is com.github.javaparser.ast.stmt.BlockStmt &&
                                (stmt.thenStmt as com.github.javaparser.ast.stmt.BlockStmt).statements.lastOrNull()
                                    ?.let { it is com.github.javaparser.ast.stmt.ReturnStmt || it is com.github.javaparser.ast.stmt.ThrowStmt } == true)
                        val cond = stmt.condition.let { if (it is EnclosedExpr) it.inner else it } as? BinaryExpr
                        if (exits && cond != null && cond.operator == BinaryExpr.Operator.EQUALS) {
                            val checked = when {
                                cond.right is NullLiteralExpr -> cond.left
                                cond.left is NullLiteralExpr -> cond.right
                                else -> null
                            }
                            checked?.let { substitute(it) }?.let { pureChecked ->
                                guard = BinaryExpr(pureChecked, NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS)
                            }
                        }
                    }
                }
            }
        }
        return matches.singleOrNull()
    }

    private fun selfIdentified(propertiesExpr: Expression, registry: String, self: SelfRegistration): Expression {
        val withId = MethodCallExpr(propertiesExpr.clone(), "setId").addArgument(
            MethodCallExpr(StaticJavaParser.parseExpression("net.minecraft.resources.ResourceKey"), "create")
                .addArgument(StaticJavaParser.parseExpression("net.minecraft.core.registries.Registries.$registry"))
                .addArgument(self.idExpression.clone())
        )
        return if (self.guardCondition != null) {
            EnclosedExpr(ConditionalExpr(self.guardCondition.clone(), withId, propertiesExpr.clone()))
        } else withId
    }

    private fun transportSelfRegisteringConstructors() {
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (type.isInterface) continue
                val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
                val ancestors = runCatching { resolved.allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
                val registry = when {
                    SMITHING_TEMPLATE in ancestors -> "ITEM"
                    "net.minecraft.world.item.Item" in ancestors -> "ITEM"
                    "net.minecraft.world.level.block.Block" in ancestors -> "BLOCK"
                    else -> continue
                }
                val directSmithing = type.extendedTypes.any { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == SMITHING_TEMPLATE }
                for (ctor in type.constructors) {
                    if (ctor in transported) continue
                    val invocation = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                    if (invocation.isThis) continue
                    val self = selfRegistration(ctor, registry) ?: continue
                    if (directSmithing) continue // handled together with SmithingTemplateItem subclass rewrite in validate()
                    val propsType = properties(registry)
                    val propIdx = invocation.arguments.indices.singleOrNull { idx ->
                        runCatching { invocation.getArgument(idx).calculateResolvedType().describe() }.getOrNull() == propsType ||
                            ((invocation.getArgument(idx) as? NameExpr)?.let { n ->
                                ctor.parameters.singleOrNull { it.nameAsString == n.nameAsString }?.let { parameterType(it, type) == propsType }
                            } == true)
                    } ?: continue
                    val targetArg = invocation.getArgument(propIdx)
                    add(ctor) {
                        val actualIdx = invocation.arguments.indexOfFirst { it === targetArg }.takeIf { it >= 0 } ?: propIdx
                        val current = invocation.getArgument(actualIdx)
                        val identified = selfIdentified(current, registry, self)
                        invocation.setArgument(actualIdx, identified)
                    }
                }
            }
        }
    }

    fun validate() {
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (legacyRecordFactory(call) == null) continue
                require(call in platformSites) {
                    "Generated LegacyRecordItems#create outside a registry factory has no 26.1.2 item identity: $call"
                }
            }
            for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "SmithingTemplateItem" }) {
                if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != SMITHING_TEMPLATE) continue
                require(creation in platformSites) { "1.21.1 SmithingTemplateItem built outside a registry factory has no 26.1.2 item identity: $creation" }
            }
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in SMITHING_FACTORIES }) {
                require(!platformFactory(call) || call in platformSites) {
                    "1.21.1 SmithingTemplateItem factory outside a registry factory has no 26.1.2 item identity: $call"
                }
            }
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val smithingSuper = type.extendedTypes.singleOrNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == SMITHING_TEMPLATE } ?: continue
                require(itemHelpers != null && type.constructors.isNotEmpty()) {
                    "Source subclass of the 1.21.1 SmithingTemplateItem needs explicit constructor transport: ${type.nameAsString}"
                }
                for (ctor in type.constructors) {
                    val invocation = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    if (invocation != null && invocation.isThis) continue
                    if (ctor in transported) continue
                    val self = selfRegistration(ctor, "ITEM")
                    require(invocation != null && invocation.arguments.size >= 7 && self != null) {
                        "Source subclass of the 1.21.1 SmithingTemplateItem needs explicit constructor transport: ${type.nameAsString}"
                    }
                    add(ctor) {
                        val flags = invocation.arguments.drop(7).toList()
                        flags.forEach { invocation.arguments.remove(it) }
                        val baseProps = MethodCallExpr(StaticJavaParser.parseExpression("new net.minecraft.world.item.Item.Properties()"), "requiredFeatures", NodeList(flags.map { it.clone() }))
                        invocation.addArgument(selfIdentified(baseProps, "ITEM", self))
                        Unit
                    }
                }
                add(type) {
                    smithingSuper.replace(StaticJavaParser.parseClassOrInterfaceType("$itemHelpers.LegacySmithingTemplateItem"))
                }
            }
        }
        transportSelfRegisteringConstructors()
        codecNotes()
        if (transported.isEmpty()) return
        for (info in transported.values) {
            val visited = Collections.newSetFromMap(IdentityHashMap<BoundConstructor, Boolean>())
            var current = info
            while (!current.terminal) {
                require(visited.add(current)) { "Registry constructor identity cycle has no property allocation" }
                current = requireNotNull(current.delegate) { "Registry constructor identity has no property allocation" }
            }
        }
        val owners = transported.keys.map { it.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().fullyQualifiedName.orElseThrow() }.toSet()
        val syntheticCodecConstructors = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        for (unit in units) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                val owner = sourceClass(creation) ?: continue
                if (owner.fullyQualifiedName.orElseThrow() !in owners) continue
                val source = bind(owner, creation.arguments.size) { Neo2612Resolution.constructor(creation) }
                if (transported.containsKey(source) && creation !in sites) {
                    val codecParam = simpleCodecZeroArgLambda(creation, owner, source)
                    if (codecParam != null) {
                        val existing = owner.constructors.singleOrNull {
                            it.parameters.size == 1 && parameterType(it.getParameter(0), owner) == properties("BLOCK")
                        }
                        require(existing == null || !transported.containsKey(existing)) {
                            "Property codec constructor is also a registered constructor, which the identity transport rewrites: $creation"
                        }
                        if (existing == null && syntheticCodecConstructors.add(owner)) {
                            val trailing = source.body.statements.drop(1).map { it.clone() }
                            add(owner) {
                                val ctor = owner.addConstructor(com.github.javaparser.ast.Modifier.Keyword.PRIVATE)
                                ctor.addParameter(
                                    StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.level.block.state.BlockBehaviour.Properties"),
                                    "modporterCodecProperties"
                                )
                                val body = StaticJavaParser.parseBlock("{ super(modporterCodecProperties); }")
                                trailing.forEach { body.addStatement(it) }
                                ctor.setBody(body)
                            }
                        }
                        add(creation) {
                            creation.arguments.clear()
                            creation.addArgument(NameExpr(codecParam))
                        }
                        val siteExpr = creation.findAncestor(MethodCallExpr::class.java).orElse(null) ?: creation
                        notes += ReportNote(SECTION, "${where(siteExpr)} `$siteExpr`: 26.1.2 BlockBehaviour#simpleCodec decodes " +
                            "BlockBehaviour.Properties.CODEC = `MapCodec.unitCodec(() -> of())` (BlockBehaviour.java:123-128, 969), which carries no id, so the " +
                            "${owner.nameAsString}(Properties) constructor of a decoded block throws \"Block id not set\" (BlockBehaviour.java:104-105, 1147-1148, " +
                            "1281-1282) where 1.21.1 constructed it; every vanilla 26.1.2 block's simpleCodec does the same, so this is a platform-wide " +
                            "difference, and the codec forwards its decoded Properties to a private (Properties) constructor.")
                        continue
                    }
                }
                require(!transported.containsKey(source) || creation in sites) {
                    "Source constructor escapes registration identity transport: $creation"
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "new" && it.scope.isTypeExpr }) {
                val type = reference.scope.asTypeExpr().type.resolve()
                if (!type.isReferenceType) continue // Array constructors cannot construct a registered Item or Block.
                val owner = classes[type.asReferenceType().qualifiedName] ?: continue
                if (owner.fullyQualifiedName.orElseThrow() !in owners || reference in sites) continue
                val codec = propertyCodec(reference, owner)
                require(codec != null) {
                    "Source constructor reference escapes registration identity transport: $reference"
                }
                // The identity transport rewrites a registered constructor in place; the native codec still calls it with
                // Properties alone.
                require(!transported.containsKey(codec)) {
                    "Property codec constructor is also a registered constructor, which the identity transport rewrites: $reference"
                }
            }
            for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val base = parent(owner) ?: continue
                if (base.fullyQualifiedName.orElseThrow() !in owners) continue
                require(owner.constructors.isNotEmpty()) { "Implicit subclass constructor needs explicit source identity transport: ${owner.nameAsString}" }
                for (source in owner.constructors) {
                    val invocation = source.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    if (invocation == null) {
                        val target = base.constructors.singleOrNull { it.parameters.isEmpty() }
                        require(target == null || !transported.containsKey(target) || source in sites) {
                            "Implicit super call escapes registration identity transport: ${owner.nameAsString}"
                        }
                    }
                }
            }
            for (invocation in unit.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                // The nearest type: a delegation inside an enum or record constructor never constructs a registered
                // Item or Block (neither can extend a class), and must not bind to an outer class.
                val enclosing = invocation.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null)
                    as? ClassOrInterfaceDeclaration ?: continue
                val owner = if (invocation.isThis) enclosing else parent(enclosing) ?: continue
                if (owner.fullyQualifiedName.orElseThrow() !in owners) continue
                val source = bind(owner, invocation.arguments.size) { Neo2612Resolution.constructor(invocation) }
                require(!transported.containsKey(source) || invocation in sites) {
                    "Source constructor delegation escapes registration identity transport: $invocation"
                }
            }
        }
    }

    private val notes = mutableListOf<ReportNote>()

    /** Report notes of the platform-wide differences this transport leaves (filled by [validate]). */
    fun notes(): List<ReportNote> = notes.toList()

    /**
     * Every project `simpleCodec(X::new)` keeps the plain (Properties) constructor, as every vanilla 26.1.2 block's simpleCodec
     * does (lead decision, data round 6c): the Properties it decodes carry no id, so decoding throws in 26.1.2 where 1.21.1
     * constructed the block, for vanilla blocks too (a platform-wide difference, noted per site).
     */
    private fun codecNotes() {
        notes.clear()
        for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier != "new" || !reference.scope.isTypeExpr) continue
            val type = runCatching { reference.scope.asTypeExpr().type.resolve() }.getOrNull()?.takeIf { it.isReferenceType } ?: continue
            val owner = classes[type.asReferenceType().qualifiedName] ?: continue
            val codec = runCatching { propertyCodec(reference, owner) }.getOrNull() ?: continue
            val registered = sameObjects[codec]?.let { evidence -> " This constructor is also the registered one: its registrations set the id on the " +
                "Properties at the registration site, as vanilla Blocks#register does (Blocks.java:7200-7203), and the id is read only while the " +
                "BlockBehaviour constructor runs (effectiveDrops and effectiveDescriptionId at BlockBehaviour.java:104-105 are the only reads of " +
                "Properties#id, :1147-1148 and :1281-1282), so a Properties object several registrations share gives each block the id set just " +
                "before its construction, and its builder calls mutate it as in 1.21.1; $evidence." }.orEmpty()
            notes += ReportNote(SECTION, "${where(reference)} `${reference.parentNode.orElse(reference)}`: 26.1.2 BlockBehaviour#simpleCodec decodes " +
                "BlockBehaviour.Properties.CODEC = `MapCodec.unitCodec(() -> of())` (BlockBehaviour.java:123-128, 969), which carries no id, so the " +
                "${owner.nameAsString}(Properties) constructor of a decoded block throws \"Block id not set\" (BlockBehaviour.java:104-105, 1147-1148, " +
                "1281-1282) where 1.21.1 constructed it; every vanilla 26.1.2 block's simpleCodec does the same, so this is a platform-wide " +
                "difference, and the codec keeps the plain (Properties) constructor.$registered")
        }
    }

    private fun where(node: Node): String {
        val unit = node.findCompilationUnit().orElse(null) ?: return "?"
        val file = unit.storage.map { it.path.fileName.toString() }.orElseGet { unit.types.firstOrNull { it.isAncestorOf(node) }?.nameAsString?.let { "$it.java" } ?: "?" }
        return "`$file:${node.begin.map { it.line }.orElse(0)}`"
    }

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val SMITHING_TEMPLATE = "net.minecraft.world.item.SmithingTemplateItem"
        val SMITHING_FACTORIES = setOf("createArmorTrimTemplate", "createNetheriteUpgradeTemplate")
        val LEGACY_RECORD_HELPER = Regex("""com\.modporter\.generated\.[a-z][a-z0-9_]{1,63}\.compat\.LegacyRecordItems""")
        val LEGACY_RECORD_PARAMETERS = listOf(
            "int", "java.lang.Object", "net.minecraft.world.item.Item.Properties", "int",
            "net.minecraft.resources.ResourceKey<net.minecraft.world.item.JukeboxSong>"
        )
        const val SECTION = "26.1.2 registry constructor identities"
        const val VARARGS = -1

        /**
         * java.util.Optional of the Java 25 runtime the port targets (Temurin 25.0.5+8 lib/src.zip, sha256 726ad631...3840, and
         * javap of its lib/modules): a final class (Optional.java:62) whose map returns `empty()` when no value is present and
         * otherwise `Optional.ofNullable(mapper.apply(value))` (:255-262; bytecode: isEmpty, invokestatic empty / Function.apply,
         * invokestatic ofNullable, areturn), and whose orElse returns the present value, else its argument (:349-351; bytecode:
         * getfield value, ifnull, aload_1, areturn).
         */
        const val OPTIONAL_EVIDENCE = "JDK 25 java.util.Optional, a final class: map returns empty() or Optional.ofNullable(mapper.apply(value)), " +
            "orElse the present value or its argument, Optional.java:62, 255-262, 349-351"

        /**
         * Instance builder methods of the 26.1.2 Properties classes that return `this`, by name and argument count ([VARARGS]:
         * any count), from `javap -c -p -s` of minecraft-patched-26.1.2.126.jar (sha256 96d5f1a8b046e1ae80d59ee6e5c2b63c267e10e12e4517d09a49d94c5baceddd),
         * proven as a fixpoint over (name, descriptor): local 0 is never stored and every `areturn` either directly follows
         * `aload_0`, or, in straight-line code, returns the result of an `invokevirtual` of an already proven method of the
         * same class on `this` (BlockBehaviour.Properties#strength(FF) = destroyTime then explosionResistance, #instabreak =
         * strength(0); Item.Properties#stacksTo, #rarity, #fireResistant, #food, ... = component / delayedComponent, which
         * store into a field and return `aload_0`). A name and count with any unproven overload is absent: Item.Properties
         * #repairable (the Item overload), #tool, #sword, #pickaxe, #axe, #shovel, #hoe, #spear and #wolfArmor; the static
         * factories (#of, #ofFullCopy, #ofLegacyCopy) return other objects.
         */
        val SELF_RETURNING: Map<String, Map<String, Set<Int>>> = mapOf(
            "net.minecraft.world.level.block.state.BlockBehaviour.Properties" to arities("air/0 destroyTime/1 dynamicShape/0 emissiveRendering/1 " +
                "explosionResistance/1 forceSolidOff/0 forceSolidOn/0 friction/1 ignitedByLava/0 instabreak/0 instrument/1 isRedstoneConductor/1 " +
                "isSuffocating/1 isValidSpawn/1 isViewBlocking/1 jumpFactor/1 lightLevel/1 liquid/0 mapColor/1 noCollision/0 noLootTable/0 " +
                "noOcclusion/0 noTerrainParticles/0 offsetType/1 overrideDescription/1 overrideLootTable/1 postProcess/1 pushReaction/1 randomTicks/0 " +
                "replaceable/0 requiredFeatures/* requiresCorrectToolForDrops/0 setId/1 sound/1 speedFactor/1 strength/1 strength/2"),
            "net.minecraft.world.item.Item.Properties" to arities("attributes/1 component/2 craftRemainder/1 delayedComponent/2 delayedHolderComponent/2 " +
                "durability/1 enchantable/1 equippable/1 equippableUnswappable/1 fireResistant/0 food/1 food/2 horseArmor/1 humanoidArmor/2 " +
                "jukeboxPlayable/1 nautilusArmor/1 overrideDescription/1 rarity/1 requiredFeatures/* setId/1 setNoCombineRepair/0 spawnEgg/1 stacksTo/1 " +
                "trimMaterial/1 useBlockDescriptionPrefix/0 useCooldown/1 useItemDescriptionPrefix/0 usingConvertsTo/1"))

        private fun arities(entries: String): Map<String, Set<Int>> = entries.split(' ').filter { it.isNotBlank() }
            .groupBy({ it.substringBefore('/') }, { it.substringAfter('/').let { count -> if (count == "*") VARARGS else count.toInt() } })
            .mapValues { it.value.toSet() }
    }
}
