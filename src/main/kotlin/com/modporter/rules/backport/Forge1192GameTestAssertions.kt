package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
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

    internal fun verifyFlow(holder: ClassOrInterfaceDeclaration, calls: List<MethodCallExpr>): Set<String> {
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
                require(test.singleOrNull()?.nameAsString == "GameTest")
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

    private fun plan(file: Path, source: String, unit: CompilationUnit): UnitPlan? {
        val calls = unit.findAll(MethodCallExpr::class.java)
        val assertions = calls.filter { it.nameAsString in names }
        if (assertions.isEmpty() && unit.findAll(MethodReferenceExpr::class.java).none { it.identifier in names }) return null
        require("\\u" !in source && '\u0000' !in source && CHECK !in source)
        require(unit.imports.none { it.isAsterisk || it.isStatic })
        require(imports.all { fqn -> unit.imports.count { it.nameAsString == fqn } == 1 })
        require(unit.imports.none { it.nameAsString !in imports && it.name.identifier in protectedNames })
        val type = requireNotNull(unit.types.singleOrNull() as? ClassOrInterfaceDeclaration)
        require(type.isPublic && type.isFinal && !type.isInterface && type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty())
        require(type.annotations.filter { it.name.identifier == "GameTestHolder" }.singleOrNull()?.nameAsString == "GameTestHolder")
        require(unit.findAll(TypeDeclaration::class.java).size == 1)
        require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        require(unit.findAll(TypeParameter::class.java).none { it.nameAsString in protectedNames })
        val roots = verifyFlow(type, calls)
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
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        var current = candidates.keys.first()
        fun held(reason: String) = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(CALL, current, 1, reason)))
        if (!Forge1192JavaSources.closedRoot(root)) return held("GameTest helper scope must have one unlinked Java root")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val plans = linkedMapOf<Path, UnitPlan>()
        val units = mutableMapOf<Path, CompilationUnit>()
        fun parse(path: Path): CompilationUnit = units.getOrPut(path) {
            val result = parser.parse(files.getValue(path))
            require(result.isSuccessful && result.result.isPresent)
            result.result.get()
        }
        try {
            for ((file, text) in candidates) {
                current = file
                val result = plan(file, text, parse(file)) ?: continue
                plans[file] = result
            }
            if (plans.isEmpty()) return PassResult(name, emptyList())
            val entries = plans.values.flatMap { it.entries }.toSet()
            for ((file, text) in files) {
                if ("\\u" !in text && "GameTest" !in text && !qualifiedShadow.containsMatchIn(text) && entries.none { it in text }) continue
                current = file
                val u = parse(file)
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
        if (write && !Forge1192JavaSources.publish(root, files, output))
            return held("GameTest source graph changed before publication")
        return PassResult(name, plans.values.flatMap { p -> p.edits.map { it.change } })
    }
}
