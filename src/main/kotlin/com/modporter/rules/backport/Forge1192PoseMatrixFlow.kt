package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Forward a stack's own pose to the matching native vertex overload. No
 * construction, component access, matrix operations or public matrix ABI.
 * Neither helper calls nor the order of their float arguments are rewritten. */
internal object Forge1192PoseMatrixFlow : Pass {
    override val name = "Forge 1.19.2 pose matrix forwarding"
    override val order = 103
    private const val ID = "forge1192-pose-matrix-forwarding"
    private const val FROM = "org.joml.Matrix4f"
    private const val TO = "com.mojang.math.Matrix4f"
    private const val STACK = "com.mojang.blaze3d.vertex.PoseStack"
    private const val SINK = "com.mojang.blaze3d.vertex.VertexConsumer"
    private val imports = setOf(FROM, STACK, SINK)
    private val owners = imports + setOf(TO, "$STACK.Pose")
    override val registeredRuleIds = setOf(ID)

    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private fun process(root: Path, write: Boolean): PassResult {
        val none = PassResult(name, emptyList())
        val ordinary = Forge1192JavaSources.snapshotWithPeers(root)
        val witness = if (ordinary == null) Forge1192JavaSources.coordinateWitness(root) else null
        // Nested relays and overrides participate in the same dispatch audit,
        // never in the set of primary sources eligible for an import change.
        val graph = ordinary ?: witness?.java ?: return none
        val main = root.resolve("src/main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        fun parse(text: String): CompilationUnit? {
            val result = parser.parse(text)
            return if (result.isSuccessful) result.result.orElse(null) else null
        }
        // Do not claim unrelated JOML code or matches inside comments.
        val routes = linkedMapOf<Path, CompilationUnit>()
        for ((file, text) in graph) {
            if (!file.startsWith(main) || FROM !in text || "vertex" !in text || "pose" !in text) continue
            val unit = parse(text) ?: continue
            val explicit = unit.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }
            if (!explicit.containsAll(imports)) continue
            val directEntry = unit.findAll(MethodDeclaration::class.java).any { method ->
                method.isPublic && method.isStatic && entry(method) &&
                    method.findAll(VariableDeclarationExpr::class.java).any { declaration ->
                        val local = declaration.variables.singleOrNull()
                        local != null && local.type.asString() == "Matrix4f" &&
                            nativePose(local.initializer.orElse(null), method.parameters.first().nameAsString)
                    }
            }
            if (directEntry && unit.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString == "vertex" && it.scope.isPresent && it.arguments.size == 4
                }) routes[file] = unit
        }
        if (routes.isEmpty()) return none
        val first = routes.keys.first()
        fun hold(reason: String, file: Path = first) =
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, file, 1, reason)))

        Forge1192NativeOwnerCensus.conflict(root, owners)?.let { return hold(it) }
        val declared = mutableSetOf<String>()
        for ((file, text) in graph) {
            if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) return hold("Encoded matrix source graph")
            val unit = routes[file] ?: parse(text) ?: return hold("Unparsed pose consumer")
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString.orEmpty()
            if (unit.types.any { !declared.add("$pkg." + it.nameAsString) }) return hold("Duplicate pose owner")
            if (unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" } ||
                unit.findAll(MethodDeclaration::class.java).any { !it.isStatic && when (it.nameAsString) {
                    "pose", "last" -> it.parameters.isEmpty()
                    "vertex" -> it.parameters.size == 4
                    else -> false
                } }) return hold("Open native pose dispatch")
        }

        val changed = linkedMapOf<Path, String>()
        val edits = mutableListOf<Change>()
        for ((file, unit) in routes) {
            val source = graph.getValue(file)
            val origin = unit.imports.singleOrNull { it.nameAsString == FROM }?.name
            if (origin == null || origin.tokenRange.orElse(null)?.toString() != FROM ||
                source.indexOf(FROM) != source.lastIndexOf(FROM) || !closedFlow(unit))
                return hold("Unproved pose matrix ownership or forwarding", file)
            val after = source.replaceFirst(FROM, TO)
            if (parse(after) == null) return hold("Invalid pose matrix output", file)
            changed[file] = after
            edits += Change(file, origin.begin.get().line, "Use the native matrix shared by pose and vertex",
                FROM, TO, Confidence.HIGH, ID)
        }
        if (write) {
            val published = if (witness == null) Forge1192JavaSources.publishMainWithPeers(root, graph, changed)
                else Forge1192JavaSources.publishCoordinates(root, witness, changed)
            if (!published) return hold("Pose matrix graph changed during publication")
        }
        return PassResult(name, edits)
    }

    private fun entry(method: MethodDeclaration) =
        method.parameters.take(2).map { it.type.asString() } == listOf("PoseStack", "VertexConsumer")

    private fun closedFlow(unit: CompilationUnit): Boolean {
        if (unit.imports.size != imports.size || unit.findAll(AnnotationExpr::class.java).isNotEmpty()) return false
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (host.isInterface || !host.isFinal || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            host.typeParameters.isNotEmpty() || host.nameAsString in setOf("Matrix4f", "PoseStack", "VertexConsumer")) return false
        val methods = host.methods.associateBy { it.nameAsString }
        if (methods.size != host.members.size) return false
        val start = methods.values.singleOrNull { it.isPublic && entry(it) } ?: return false
        val edges = mutableMapOf<String, Set<String>>()
        for ((key, method) in methods) {
            val initial = method === start
            if (!method.isStatic || !method.type.isVoidType || method.typeParameters.isNotEmpty() ||
                method.thrownExceptions.isNotEmpty() || method.receiverParameter.isPresent) return false
            val args = method.parameters
            if (!initial && (!method.isPrivate ||
                args.take(2).map { it.type.asString() } != listOf("VertexConsumer", "Matrix4f"))) return false
            if (args.any { it.isVarArgs } || args.drop(2).any { it.type.asString() != "float" }) return false
            val names = args.map { it.nameAsString }
            if (names.toSet().size != args.size) return false
            val body = method.body.orElse(null)?.statements ?: return false
            val outlet = names[if (initial) 1 else 0]
            val frame = if (initial) {
                val expr = (body.firstOrNull() as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return false
                val local = expr.variables.singleOrNull() ?: return false
                if (local.nameAsString in names || local.type.asString() != "Matrix4f" ||
                    !nativePose(local.initializer.orElse(null), names.first())) return false
                local.nameAsString
            } else names[1]
            val calls = body.drop(if (initial) 1 else 0)
            if (calls.isEmpty()) return false
            val next = mutableSetOf<String>()
            for (statement in calls) {
                val call = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
                if (call.typeArguments.isPresent) return false
                if (call.scope.isPresent) {
                    if (!nativeVertex(call, outlet, frame, names.drop(2))) return false
                } else {
                    val target = methods[call.nameAsString] ?: return false
                    val values = call.arguments.map { direct(it) ?: return false }
                    if (target === start || values.size != target.parameters.size ||
                        values.take(2) != listOf(outlet, frame) || !names.drop(2).containsAll(values.drop(2))) return false
                    next += target.nameAsString
                }
            }
            edges[key] = next
        }
        // Each body has at least one call. Requiring a closed acyclic graph
        // ensures every path ends in a typed vertex and no helper is orphaned.
        val seen = mutableSetOf(start.nameAsString)
        val queue = ArrayDeque(seen)
        while (queue.isNotEmpty()) {
            for (target in edges.getValue(queue.removeFirst())) if (seen.add(target)) queue.addLast(target)
        }
        if (seen != methods.keys) return false
        while (edges.isNotEmpty()) {
            val leaves = edges.filterValues { calls -> calls.none { it in edges } }.keys
            if (leaves.isEmpty()) return false
            edges.keys.removeAll(leaves)
        }
        return true
    }

    private fun direct(expr: Expression?) = (expr as? NameExpr)?.nameAsString

    private fun nativePose(expr: Expression?, stack: String): Boolean {
        val pose = expr as? MethodCallExpr ?: return false
        val top = pose.scope.orElse(null) as? MethodCallExpr ?: return false
        return pose.nameAsString == "pose" && top.nameAsString == "last" &&
            listOf(pose, top).all { it.arguments.isEmpty() && !it.typeArguments.isPresent } &&
            direct(top.scope.orElse(null)) == stack
    }

    private fun nativeVertex(call: MethodCallExpr, consumer: String, matrix: String, coordinates: List<String>): Boolean {
        if (call.nameAsString != "endVertex" || call.arguments.isNotEmpty()) return false
        val vertex = call.scope.orElse(null) as? MethodCallExpr ?: return false
        if (vertex.nameAsString != "vertex" || vertex.typeArguments.isPresent ||
            direct(vertex.scope.orElse(null)) != consumer || vertex.arguments.size != 4) return false
        return direct(vertex.arguments.first()) == matrix && vertex.arguments.drop(1).all { direct(it) in coordinates }
    }
}
