package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * GameTestInfo creates the native helper, never a caller-selected subclass.
 * Only static Forge test entries and their closed, direct forwarding graph
 * have that provenance. Vanilla's two methods construct the assertion error
 * directly; calling a potentially overridden fail(String) is not equivalent.
 */
internal object Forge1192GameTestAssertions : Pass {
    override val name = "Forge 1.19.2 native GameTest boolean assertions"
    override val order = 49
    private const val CALL = "forge1192-game-test-boolean-assertion"
    private const val BRIDGE = "forge1192-game-test-boolean-owner"
    override val registeredRuleIds = setOf(CALL, BRIDGE)
    private const val HELPER = "net.minecraft.gametest.framework.GameTestHelper"
    private const val TEST = "net.minecraft.gametest.framework.GameTest"
    private const val HOLDER = "net.minecraftforge.gametest.GameTestHolder"
    private const val CHECK = "modporter\$checkGameTest"
    private val imports = setOf(HELPER, TEST, HOLDER)
    private val protectedNames = setOf("GameTestHelper", "GameTest", "GameTestHolder", "GameTestAssertException", "net", "java")
    private val names = setOf("assertTrue", "assertFalse")
    private val qualifiedShadow = Regex("""\b(?:net|java)\b(?!\.)""")
    private val candidate = Regex("""\b(?:assertTrue|assertFalse)\b""")

    // Keep both arguments in an invocation context. Even a successful check
    // must eagerly evaluate a throwing or stateful message. No assertion flag.
    private val bridge = """

    private static void $CHECK(net.minecraft.gametest.framework.GameTestHelper receiver,
            boolean expected, boolean actual, java.lang.String message) {
        if (receiver == null) throw new java.lang.NullPointerException();
        if (actual != expected)
            throw new net.minecraft.gametest.framework.GameTestAssertException(message);
    }
""".trimEnd() + "\n"

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private data class Edit(val at: Int, val change: Change)
    private data class UnitPlan(val entries: Set<String>, val edits: List<Edit>)

    private fun owner(node: Node) = requireNotNull(node.findAncestor(MethodDeclaration::class.java).orElse(null))
    private fun nativeParameter(method: MethodDeclaration): Parameter {
        val p = requireNotNull(method.parameters.firstOrNull())
        require(!p.isVarArgs && p.type.toString() == "GameTestHelper")
        return p
    }

    // Preserve the original caller contract (also used by the player rule).
    internal fun verifyFlow(holder: ClassOrInterfaceDeclaration, calls: List<MethodCallExpr>): Set<String> =
        verifyFlow(holder, calls, "GameTest")

    internal fun verifyQualifiedFlow(holder: ClassOrInterfaceDeclaration, calls: List<MethodCallExpr>): Set<String> =
        verifyFlow(holder, calls, TEST)

    private fun verifyFlow(
        holder: ClassOrInterfaceDeclaration, calls: List<MethodCallExpr>, annotation: String,
    ): Set<String> {
        val helpers = holder.methods.filter { m -> m.parameters.any { it.type.toString() == "GameTestHelper" } }
        require(helpers.isNotEmpty())
        val roots = mutableSetOf<String>()
        val functions = helpers.associateBy { it.nameAsString }
        require(functions.size == helpers.size)
        for (method in helpers) {
            val id = method.nameAsString
            require(holder.methods.count { it.nameAsString == id } == 1)
            require(method.isStatic && method.body.isPresent && method.typeParameters.isEmpty())
            val arg = nativeParameter(method)
            val param = arg.nameAsString
            require(method.parameters.drop(1).none { "GameTestHelper" in it.type.toString() })
            require(method.findAll(Parameter::class.java).none { it !== arg && it.nameAsString == param })
            require(method.findAll(VariableDeclarator::class.java).none { it.nameAsString == param })
            require(method.findAll(TypePatternExpr::class.java).none { it.nameAsString == param })
            require(method.findAll(AssignExpr::class.java).none { a ->
                a.target.findAll(NameExpr::class.java).any { it.nameAsString == param }
            })
            val test = method.annotations.filter { it.name.identifier == "GameTest" }
            if (test.isNotEmpty()) {
                require(test.singleOrNull()?.nameAsString == annotation)
                require(method.isPublic && method.type.isVoidType && method.parameters.size == 1)
                roots += id
            } else require(method.isPrivate)
        }
        require(roots.isNotEmpty())
        val incoming = mutableMapOf<String, MutableSet<String>>()
        for (call in calls) {
            val target = functions[call.nameAsString] ?: continue
            require(target.nameAsString !in roots && call.scope.isEmpty && call.arguments.size == target.parameters.size)
            val caller = owner(call)
            require(functions[caller.nameAsString] === caller)
            val passed = call.arguments.first()
            require(passed is NameExpr && passed.nameAsString == nativeParameter(caller).nameAsString)
            incoming.getOrPut(target.nameAsString) { mutableSetOf() } += caller.nameAsString
        }
        // Reject orphan helpers, method-reference escapes and cycles without
        // a closed proof of all incoming values. No assumed call-site defaults.
        require(holder.findAll(MethodReferenceExpr::class.java).none { it.identifier in functions || it.identifier in names })
        val proved = roots.toMutableSet()
        while (proved.size < functions.size) {
            val more = incoming.filter { (target, parents) -> target !in proved && proved.containsAll(parents) }
            require(more.isNotEmpty())
            proved += more.keys
        }
        return roots
    }

    // A name in an on-demand import is not authority to rewrite. If a direct
    // suite proceeds beside such a site, keep an explicit unresolved edge.
    private fun unresolvedPeer(u: CompilationUnit): Boolean {
        if (u.imports.none { it.isAsterisk && !it.isStatic && it.nameAsString == HELPER.substringBeforeLast('.') } ||
            u.imports.any { !it.isAsterisk && it.name.identifier == "GameTestHelper" }) return false
        if (u.imports.none { !it.isStatic && (it.nameAsString == HOLDER ||
                    (it.isAsterisk && it.nameAsString == HOLDER.substringBeforeLast('.'))) }) return false
        if (u.findAll(AnnotationExpr::class.java).none { it.name.identifier == "GameTestHolder" }) return false
        return u.findAll(MethodDeclaration::class.java).any { method ->
            val possible = method.parameters.filter { it.type.toString() == "GameTestHelper" }.map { it.nameAsString }
            possible.isNotEmpty() && method.findAll(MethodCallExpr::class.java).any {
                it.nameAsString in names && (it.scope.orElse(null) as? NameExpr)?.nameAsString in possible
            }
        }
    }

    // A distinct, statically bound local assertion is not a helper call.
    // Exclude only an entire unit of such calls; leave it in the peer graph
    // so it can still invalidate a suite via references or helper escapes.
    private fun localChecks(unit: CompilationUnit, assertions: List<MethodCallExpr>): Boolean {
        if (assertions.isEmpty() ||
            unit.findAll(MethodReferenceExpr::class.java).any { it.identifier in names }) return false
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (!type.isPublic || !type.isFinal || type.isInterface || type.typeParameters.isNotEmpty() ||
            type.extendedTypes.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1) return false
        if (unit.imports.count { it.nameAsString == HELPER } != 1) return false
        val declared = unit.findAll(MethodDeclaration::class.java).groupBy { it.nameAsString }
        return assertions.all { call ->
            if (call.scope.isPresent || call.typeArguments.isPresent || call.arguments.size != 2) return@all false
            val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return@all false
            if (statement.expression !== call) return@all false
            val caller = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return@all false
            if (caller.parentNode.orElse(null) !== type || !caller.isStatic) return@all false
            // Anonymous field initializers may otherwise have an enclosing
            // method which belongs to the outer class.
            if (generateSequence<Node>(call) { it.parentNode.orElse(null) }
                    .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return@all false
            val local = declared[call.nameAsString]?.singleOrNull() ?: return@all false
            local.parentNode.orElse(null) === type && local.isPrivate && local.isStatic &&
                local.type.isVoidType && local.typeParameters.isEmpty() && local.body.isPresent &&
                local.parameters.size == 2 && local.parameters.none { it.isVarArgs } &&
                local.parameters[0].type.toString() == "boolean" &&
                local.parameters[1].type.toString() in setOf("String", "java.lang.String")
        }
    }

    // A nested source inventory can prove ownership of both on-demand
    // imports, but cannot turn every other wildcard into a known SDK package.
    // Extra project imports need a real public source in a sibling package.
    private fun nativeStars(
        project: Path, source: Path, unit: CompilationUnit, graph: Map<Path, String>,
        parser: JavaParser,
    ): Boolean {
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        val parent = pkg.substringBeforeLast('.', "")
        val reviewed = setOf(
            "net.minecraft.core", "net.minecraft.world", "net.minecraft.world.item",
            "net.minecraft.world.level", "net.minecraft.world.level.block", "net.minecraft.world.phys",
            "net.minecraft.gametest.framework", "net.minecraftforge.gametest", "java.util",
        )
        val reserved = protectedNames + "PrefixGameTestTemplate"
        val stars = mutableSetOf<String>()
        for (imp in unit.imports) {
            if (imp.isStatic) return false
            if (!imp.isAsterisk) {
                if (imp.name.identifier in reserved) return false
                continue
            }
            val imported = imp.nameAsString
            if (!stars.add(imported)) return false
            if (imported in reviewed) continue
            if (parent.isEmpty() || imported == pkg || imported.substringBeforeLast('.', "") != parent)
                return false
            val dir = source.resolve(imported.replace('.', '/'))
            if (graph.none { (path, text) ->
                    if (path.parent != dir || "\\u" in text || text.any(Character::isIdentifierIgnorable))
                        return@none false
                    val result = parser.parse(text)
                    if (!result.isSuccessful || result.result.isEmpty) return@none false
                    val member = result.result.get()
                    member.packageDeclaration.orElse(null)?.nameAsString == imported &&
                        member.types.any { it.isPublic && it.nameAsString + ".java" == path.fileName.toString() }
                }) return false
        }
        if (HELPER.substringBeforeLast('.') !in stars || HOLDER.substringBeforeLast('.') !in stars)
            return false
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (host.typeParameters.isNotEmpty() ||
            host.annotations.any { it.nameAsString !in setOf("GameTestHolder", "PrefixGameTestTemplate") } ||
            host.methods.any { method -> method.annotations.any { it.nameAsString != "GameTest" } })
            return false
        val owners = mutableSetOf("java.lang.String", "java.lang.NullPointerException")
        for (area in stars + pkg + "java.lang") {
            for (name in reserved) owners.add("$area.$name")
        }
        return Forge1192NativeOwnerCensus.conflict(project, owners) == null
    }

    // These member declarations have their own static scope. Their methods
    // are never new test entries or helper consumers. The enclosing graph
    // still inspects all their calls and method references.
    private fun isolatedMember(t: TypeDeclaration<*>, host: ClassOrInterfaceDeclaration): Boolean {
        if (t !is ClassOrInterfaceDeclaration || t.parentNode.orElse(null) !== host ||
            t.annotations.isNotEmpty() || t.typeParameters.isNotEmpty() ||
            t.implementedTypes.isNotEmpty() || t.findAll(TypeDeclaration::class.java).size != 1) return false
        val roles = setOf("GameTest", "GameTestHelper", "GameTestHolder", "GameTestGenerator",
            "GameTestAssertException", "PrefixGameTestTemplate")
        if (t.findAll(SimpleName::class.java).any { it.identifier in roles } ||
            t.findAll(AnnotationExpr::class.java).any { it.nameAsString !in setOf("Override", "java.lang.Override") } ||
            t.findAll(MethodCallExpr::class.java).any { it.nameAsString in names }) return false
        if (!t.isInterface) return t.isPrivate && t.isStatic && t.isFinal
        return t.extendedTypes.isEmpty() && t.members.all { member ->
            member is MethodDeclaration && member.body.isEmpty && !member.isStatic &&
                member.typeParameters.isEmpty()
        }
    }

    // A qualified call cannot target a fixed-arity private helper with a
    // different number of arguments. Keep every unqualified edge, every
    // vararg, all entry names and every method reference in the proof.
    // verifyFlow still requires one declaration per helper name.
    private fun possibleTransfers(
        host: ClassOrInterfaceDeclaration, calls: List<MethodCallExpr>,
    ): List<MethodCallExpr> {
        val fixed = host.methods.filter { method ->
            method.isPrivate && method.isStatic && method.parameters.none { it.isVarArgs } &&
                method.parameters.firstOrNull()?.type?.toString() == "GameTestHelper"
        }.associateBy { it.nameAsString }
        return calls.filterNot { call ->
            val target = fixed[call.nameAsString] ?: return@filterNot false
            call.scope.isPresent && call.arguments.size != target.parameters.size
        }
    }

    private fun plan(
        file: Path, source: String, unit: CompilationUnit, witnessed: Boolean, onDemand: Boolean,
    ): UnitPlan? {
        val calls = unit.findAll(MethodCallExpr::class.java)
        val assertions = calls.filter { it.nameAsString in names }
        if (assertions.isEmpty() && unit.findAll(MethodReferenceExpr::class.java).none { it.identifier in names }) return null
        require("\\u" !in source && '\u0000' !in source && CHECK !in source)
        require(unit.imports.none { it.isStatic || (it.isAsterisk && !onDemand) })
        if (witnessed) require(unit.findAll(AnnotationExpr::class.java).none { it.name.identifier == "Mixin" })
        if (witnessed && localChecks(unit, assertions)) return null
        val qualified = !onDemand && witnessed && unit.imports.none { it.name.identifier == "GameTest" }
        if (!onDemand) {
            val required = if (qualified) imports - TEST else imports
            require(required.all { fqn -> unit.imports.count { it.nameAsString == fqn } == 1 })
            require(unit.imports.none { it.nameAsString !in required && it.name.identifier in protectedNames })
        }
        if (qualified) require(unit.findAll(AnnotationExpr::class.java)
            .filter { it.name.identifier == "GameTest" }.all { it.nameAsString == TEST })
        val type = requireNotNull(unit.types.singleOrNull() as? ClassOrInterfaceDeclaration)
        require(type.isPublic && type.isFinal && !type.isInterface && type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty())
        require(type.annotations.filter { it.name.identifier == "GameTestHolder" }.singleOrNull()?.nameAsString == "GameTestHolder")
        // A record directly owned by this suite is implicitly static. Never
        // rewrite it, use it as an entry, or accept an assertion from within it.
        for (t in unit.findAll(TypeDeclaration::class.java)) {
            if (t === type) continue
            if (onDemand) {
                require(isolatedMember(t, type))
                continue
            }
            require(witnessed && t is RecordDeclaration && t.parentNode.orElse(null) === type && t.isPrivate)
            require(t.implementedTypes.isEmpty() && t.typeParameters.isEmpty())
            require(t.findAll(AnnotationExpr::class.java).none { it.name.identifier in protectedNames })
            require(t.findAll(MethodCallExpr::class.java).none { it.nameAsString in names })
        }
        require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        require(unit.findAll(TypeParameter::class.java).none { it.nameAsString in protectedNames })
        val edges = if (onDemand) possibleTransfers(type, calls) else calls
        val roots = verifyFlow(type, edges, if (qualified) TEST else "GameTest")
        require(assertions.isNotEmpty())
        val starts = listOf(0) + source.indices.filter { source[it] == '\n' }.map { it + 1 }
        fun offset(line: Int, column: Int) = requireNotNull(starts.getOrNull(line - 1)) + column - 1
        val edits = mutableListOf<Edit>()
        for (call in assertions) {
            val parent = call.parentNode.orElse(null)
            require(parent is ExpressionStmt && parent.expression === call && call.arguments.size == 2 && call.typeArguments.isEmpty)
            val local = owner(call)
            require(local.parentNode.orElse(null) === type)
            val param = nativeParameter(local)
            val receiver = call.scope.orElse(null)
            require(receiver is NameExpr && receiver.nameAsString == param.nameAsString)
            val pos = requireNotNull(call.range.orElse(null)).begin
            val at = offset(pos.line, pos.column)
            val before = receiver.nameAsString + "." + call.nameAsString + "("
            require(source.startsWith(before, at))
            val after = "$CHECK(${receiver.nameAsString}, ${call.nameAsString == "assertTrue"}, "
            edits += Edit(at, Change(file, pos.line, "Preserve eager native GameTest assertion", before, after, Confidence.HIGH, CALL))
        }
        val end = requireNotNull(type.range.orElse(null)).end
        val at = offset(end.line, end.column)
        require(source.getOrNull(at) == '}')
        val code = if ("\r\n" in source) bridge.replace("\n", "\r\n") else bridge
        edits += Edit(at, Change(file, end.line, "Bind exact GameTest assertion exception", "", code, Confidence.HIGH, BRIDGE))
        return UnitPlan(roots, edits)
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val files = Forge1192JavaSources.readSources(root)
        val candidates = files.filterValues { HELPER in it && candidate.containsMatchIn(it) }
        val hints = files.filterValues {
            "GameTestHolder" in it && HELPER.substringBeforeLast('.') in it && candidate.containsMatchIn(it)
        }
        var current = candidates.keys.firstOrNull() ?: hints.keys.firstOrNull() ?: return PassResult(name, emptyList())
        fun held(reason: String) = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(CALL, current, 1, reason)))
        val sourceRoot = root.resolve("src/main/java")
        // The nested-build snapshot proves only the inventory. It does not
        // prove helper ownership. Re-check *all* entry, call, reference and
        // inheritance edges against it; write only plans under the main root.
        val single = Forge1192JavaSources.closedRoot(root)
        val nested = if (single) null else Forge1192JavaSources.coordinateWitness(root)
        if (candidates.isEmpty() && nested == null) return PassResult(name, emptyList())
        val graph = nested?.java ?: if (single) files else
            return held("GameTest helper scope must have a closed Java source graph")
        if (graph.filterKeys { it.startsWith(sourceRoot) } != files)
            return held("GameTest main set changed during inspection")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val plans = linkedMapOf<Path, UnitPlan>()
        val units = mutableMapOf<Path, CompilationUnit>()
        fun parse(path: Path): CompilationUnit = units.getOrPut(path) {
            val result = parser.parse(graph.getValue(path))
            require(result.isSuccessful && result.result.isPresent)
            result.result.get()
        }
        var unresolved: Path? = null
        try {
            if (nested != null) for ((file, text) in hints) {
                current = file
                val unit = parse(file)
                if (!unresolvedPeer(unit)) continue
                val result = if (file in candidates || !nativeStars(root, sourceRoot, unit, graph, parser)) {
                    null
                } else try {
                    plan(file, text, unit, witnessed = true, onDemand = true)
                } catch (_: IllegalArgumentException) {
                    null
                }
                // An ordinary Java caller can supply a different subclass.
                // Keep this site unresolved without cancelling a disjoint,
                // previously proved explicit suite in the same project.
                if (result == null || graph.keys.any { path ->
                        val peer = parse(path)
                        peer.findAll(MethodCallExpr::class.java).any { it.nameAsString in result.entries } ||
                            peer.findAll(MethodReferenceExpr::class.java).any { it.identifier in result.entries }
                    }) {
                    if (unresolved == null) unresolved = file
                } else plans[file] = result
            }
            for ((file, text) in candidates) {
                current = file
                val result = plan(file, text, parse(file), nested != null, onDemand = false) ?: continue
                plans[file] = result
            }
            if (plans.isEmpty() && unresolved == null) return PassResult(name, emptyList())
            val entries = plans.values.flatMap { it.entries }.toSet()
            for ((file, text) in graph) {
                if (nested == null && "\\u" !in text && "GameTest" !in text && !qualifiedShadow.containsMatchIn(text) && entries.none { it in text }) continue
                current = file
                val u = parse(file)
                if (nested != null) {
                    require(u.findAll(SimpleName::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) })
                    require(u.findAll(Name::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) })
                }
                require(u.findAll(TypeDeclaration::class.java).none { it.nameAsString in protectedNames })
                require(u.findAll(ClassOrInterfaceDeclaration::class.java).none { t ->
                    t.extendedTypes.any { it.nameAsString == "GameTestHelper" }
                })
                require(u.findAll(MethodCallExpr::class.java).none { it.nameAsString in entries })
                require(u.findAll(MethodReferenceExpr::class.java).none { it.identifier in entries })
            }
        } catch (_: IllegalArgumentException) {
            return held("Cannot establish native GameTest owner, immutable argument and all direct helper edges")
        }
        val output = plans.mapValues { (path, p) ->
            val code = StringBuilder(files.getValue(path))
            for ((start, change) in p.edits.sortedByDescending { it.at }) {
                code.replace(start, start + change.before.length, change.after)
            }
            code.toString()
        }
        if (write && output.isNotEmpty()) {
            val published = if (nested == null) Forge1192JavaSources.publish(root, files, output)
                else Forge1192JavaSources.publishCoordinates(root, nested, output)
            if (!published) return held("GameTest source graph changed before publication")
        }
        val pending = unresolved?.let { listOf(RuleRefusal(CALL, it, 1,
            "Unresolved on-demand GameTest helper owner; no wildcard rewrite")) }.orEmpty()
        return PassResult(name, plans.values.flatMap { p -> p.edits.map { it.change } }, refusals = pending)
    }
}
