package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

@Serializable
private data class OutlineContracts(val from: String, val to: String, val source: String, val sourceSha256: String,
    val renderShape: String, val targetSource: String, val targetSha256: String)

/**
 * Extract immutable outline geometry on the game thread and submit it through the target outline
 * callback. 1.21.1 RenderHighlightEvent.Block drew into the frame's line buffer while the event
 * ran; 26.1.2 extracts the outline first and renders it later, so the handler records each draw
 * into a generated collector and seals it once on every exit path. The pose and line buffer may
 * flow through private helpers of the same class; a helper whose body is the 1.21.1
 * LevelRenderer.renderShape edge loop records that shape, which 26.1.2 ShapeRenderer.renderShape
 * draws with the same edges, normals and colour.
 */
class Neo2612BlockOutlines {
    private var used = false
    private var eventUsed = false
    private val data = Json.decodeFromString<OutlineContracts>(requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/outline-contracts.json")).bufferedReader().use { it.readText() }).also {
        require(it.from == "neoforge@1.21.1" && it.to == "neoforge@26.1.2" && it.sourceSha256.matches(Regex("[0-9a-f]{64}")) &&
            it.targetSha256.matches(Regex("[0-9a-f]{64}")))
    }
    /**
     * The vanilla edge loop lambda with its free names as holes: C the line buffer, P the pose, X Y Z
     * the offsets and R G B A the colour of 1.21.1 renderShape(pose, consumer, shape, x, y, z, r, g, b, a).
     */
    private val vanillaLoop: LambdaExpr by lazy {
        val method = StaticJavaParser.parseMethodDeclaration(data.renderShape)
        val p = method.parameters.map { it.nameAsString }
        val pose = (method.body.orElseThrow().statements.first() as ExpressionStmt).expression.asVariableDeclarationExpr().variables.single().nameAsString
        val holes = mapOf(p[1] to "C", pose to "P", p[3] to "X", p[4] to "Y", p[5] to "Z", p[6] to "R", p[7] to "G", p[8] to "B", p[9] to "A")
        val lambda = normalizedLambda(method.findAll(LambdaExpr::class.java).single())
        lambda.findAll(NameExpr::class.java).forEach { name -> holes[name.nameAsString]?.let { name.setName("__hole_$it") } }
        lambda
    }

    private companion object {
        const val POSE = "com.mojang.blaze3d.vertex.PoseStack"
        const val CONSUMER = "com.mojang.blaze3d.vertex.VertexConsumer"
        const val SHAPE = "net.minecraft.world.phys.shapes.VoxelShape"
        const val EVENT = "net.neoforged.neoforge.client.event.RenderHighlightEvent.Block"
        const val EXTRACT_EVENT = "net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent"
    }

    /** A lambda with its parameters and locals renamed by declaration order and `pose.pose()` vertex poses unwrapped. */
    private fun normalizedLambda(source: LambdaExpr): LambdaExpr {
        val copy = source.clone()
        val names = linkedMapOf<String, String>()
        copy.walk(Node.TreeTraversal.PREORDER) { node ->
            when (node) {
                is VariableDeclarator -> names.putIfAbsent(node.nameAsString, "l${names.size}")
                is Parameter -> names.putIfAbsent(node.nameAsString, "l${names.size}")
            }
        }
        // 1.21.1 VertexConsumer.addVertex(PoseStack.Pose, x, y, z) is the default method that calls
        // addVertex(pose.pose(), x, y, z); no 1.21.1 consumer overrides it.
        for (call in copy.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "addVertex" && it.arguments.size == 4 }) {
            val first = call.getArgument(0) as? MethodCallExpr ?: continue
            if (first.nameAsString == "pose" && first.arguments.isEmpty() && first.scope.orElse(null) is NameExpr) call.setArgument(0, first.scope.get().clone())
        }
        copy.findAll(NameExpr::class.java).forEach { expression -> names[expression.nameAsString]?.let { expression.setName(it) } }
        copy.findAll(VariableDeclarator::class.java).forEach { variable -> names[variable.nameAsString]?.let { variable.setName(it) } }
        copy.findAll(Parameter::class.java).forEach { parameter -> names[parameter.nameAsString]?.let { parameter.setName(it) } }
        return copy
    }

    /**
     * A helper body `PoseStack.Pose p = pose.last(); <pure locals>; SHAPE.forAllEdges(<vanilla loop>);`
     * whose loop is the 1.21.1 renderShape lambda with its offsets and colour bound to names or
     * literals. 26.1.2 ShapeRenderer.renderShape iterates the same edges, writes the same two
     * vertices per edge at `(float) (edge + offset)` with the normalised edge as normal, and packs
     * the float colour as 1.21.1 did; a float offset widens to the same double the source added.
     */
    private fun edgeLoop(method: MethodDeclaration, poseIndex: Int, consumerIndex: Int): EdgeLoop? {
        val statements = method.body.orElse(null)?.statements ?: return null
        val pose = method.getParameter(poseIndex).nameAsString
        val consumer = method.getParameter(consumerIndex).nameAsString
        val loopStatement = statements.lastOrNull() as? ExpressionStmt ?: return null
        val loop = loopStatement.expression as? MethodCallExpr ?: return null
        if (loop.nameAsString != "forAllEdges" || loop.arguments.size != 1) return null
        val lambda = loop.getArgument(0) as? LambdaExpr ?: return null
        val shape = loop.scope.orElse(null) ?: return null
        if (shape !is NameExpr && !(shape is FieldAccessExpr && shape.scope.isNameExpr)) return null
        if (runCatching { shape.calculateResolvedType().describe() }.getOrNull() != "net.minecraft.world.phys.shapes.VoxelShape") return null
        val prelude = statements.subList(0, statements.size - 1)
        // Exactly one pose local from pose.last(); every other prelude statement is a local of pure reads.
        val declarations = prelude.map { statement ->
            val declaration = (statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return null
            declaration.variables.singleOrNull() ?: return null
        }
        val poseLocals = declarations.filter { variable ->
            (variable.initializer.orElse(null) as? MethodCallExpr)?.let { it.nameAsString == "last" && it.arguments.isEmpty() && (it.scope.orElse(null) as? NameExpr)?.nameAsString == pose } == true
        }
        val poseLocal = poseLocals.singleOrNull() ?: return null
        val uses = { name: String -> method.findAll(NameExpr::class.java).filter { it.nameAsString == name } }
        if (uses(pose).size != 1 || uses(consumer).any { use -> !isInside(use, lambda) }) return null
        if (uses(poseLocal.nameAsString).any { use -> !isInside(use, lambda) }) return null
        for (variable in declarations) {
            if (variable === poseLocal) continue
            val initializer = variable.initializer.orElse(null) ?: return null
            if (initializer.findAll(AssignExpr::class.java).isNotEmpty() || initializer.findAll(ObjectCreationExpr::class.java).isNotEmpty() ||
                initializer.findAll(UnaryExpr::class.java).any { it.operator.name.contains("CREMENT") } || initializer.findAll(LambdaExpr::class.java).isNotEmpty()) return null
        }
        if (method.findAll(AssignExpr::class.java).any { assignment -> !isInside(assignment, lambda) }) return null
        // Bind the holes by walking the template and the candidate in step, then verify by substitution.
        // A clone lists every node's children in constructor order, whatever renames happened before.
        val candidate = normalizedLambda(lambda).clone()
        val template = vanillaLoop.clone()
        val templateNodes = mutableListOf<Node>().also { list -> template.walk(Node.TreeTraversal.PREORDER) { list += it } }
        val candidateNodes = mutableListOf<Node>().also { list -> candidate.walk(Node.TreeTraversal.PREORDER) { list += it } }
        fun size(node: Node): Int { var count = 0; node.walk { count++ }; return count }
        val bindings = linkedMapOf<String, Expression>()
        var i = 0; var j = 0
        while (i < templateNodes.size) {
            if (j >= candidateNodes.size) return null
            val t = templateNodes[i]; val c = candidateNodes[j]
            if (t is NameExpr && t.nameAsString.startsWith("__hole_")) {
                val expression = c as? Expression ?: return null
                val hole = t.nameAsString.removePrefix("__hole_")
                val bound = bindings[hole]
                if (bound != null && bound.toString() != expression.toString()) return null
                bindings[hole] = expression
                i += size(t); j += size(c)
            } else {
                if (t.javaClass != c.javaClass) return null
                i++; j++
            }
        }
        if (j != candidateNodes.size || bindings.keys != setOf("C", "P", "X", "Y", "Z", "R", "G", "B", "A")) return null
        val original = lambda.findAll(NameExpr::class.java)
        fun sourceName(normalized: Expression) = (normalized as? NameExpr)?.nameAsString
        if (sourceName(bindings.getValue("C")) != consumer || sourceName(bindings.getValue("P")) != poseLocal.nameAsString) return null
        val substituted = template.clone()
        substituted.findAll(NameExpr::class.java).filter { it.nameAsString.startsWith("__hole_") }.forEach { hole ->
            hole.replace(bindings.getValue(hole.nameAsString.removePrefix("__hole_")).clone())
        }
        if (substituted.toString() != candidate.toString()) return null
        // Offsets and colour: names of effectively final prelude locals or parameters, or literals.
        val locals = declarations.map { it.nameAsString }.toSet() - poseLocal.nameAsString
        val parameters = method.parameters.map { it.nameAsString }.toSet() - setOf(pose, consumer)
        fun pure(expression: Expression): Boolean = when (expression) {
            is NameExpr -> expression.nameAsString in locals || expression.nameAsString in parameters
            is DoubleLiteralExpr, is IntegerLiteralExpr, is LongLiteralExpr -> true
            is UnaryExpr -> expression.operator == UnaryExpr.Operator.MINUS && pure(expression.expression)
            is CastExpr -> expression.type.isPrimitiveType && pure(expression.expression)
            is EnclosedExpr -> pure(expression.inner)
            else -> false
        }
        val values = listOf("X", "Y", "Z", "R", "G", "B", "A").associateWith { bindings.getValue(it) }
        if (!values.values.all(::pure)) return null
        // Lambda-local names cannot reach the outer call; the binding must be an outer name or literal.
        if (values.values.any { value -> value.findAll(NameExpr::class.java).any { name -> name.nameAsString.matches(Regex("l\\d+")) && original.none { it.nameAsString == name.nameAsString } } }) return null
        return EdgeLoop(shape, values, poseLocal.findAncestor(ExpressionStmt::class.java).orElseThrow(), loopStatement)
    }

    private fun isInside(node: Node, root: Node): Boolean = generateSequence(node) { it.parentNode.orElse(null) }.any { it === root }

    private fun typeOf(parameter: Parameter): String? = runCatching { parameter.type.resolve().describe() }.getOrNull()

    /** How a method receives the drawing state: which expressions are the pose and the line buffer. */
    private class Scope(val method: MethodDeclaration, val pose: (Expression) -> Boolean, val consumer: (Expression) -> Boolean)

    /** A private helper of this class that receives the pose and line buffer. */
    private class Helper(val method: MethodDeclaration, val pose: Int, val consumer: Int, val terminal: EdgeLoop?)

    /** A helper that ends in the 1.21.1 renderShape edge loop over [shape] with these offsets and colour. */
    private class EdgeLoop(val shape: Expression, val bindings: Map<String, Expression>, val poseLocal: ExpressionStmt, val loop: ExpressionStmt)

    private sealed interface Sink
    private class LineBox(val call: MethodCallExpr) : Sink
    private class Forward(val call: MethodCallExpr, val helper: Helper) : Sink

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        planWorldStageLines(unit)?.let(actions::add)
        planDirectOutlineRenderer(unit, "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.render.LegacyBlockOutline")?.let {
            actions += it
            used = true
        }
        val handlers = unit.findAll(MethodDeclaration::class.java).filter { method ->
            method.parameters.size == 1 && method.getParameter(0).type.let { it.isClassOrInterfaceType && it.asClassOrInterfaceType().nameAsString == "Block" } &&
                typeOf(method.getParameter(0)) == EVENT
        }
        if (handlers.isEmpty()) {
            // Non-listener wrapper classes / records holding RenderHighlightEvent.Block bridge through LegacyBlockOutlineEvent.
            val wrapperTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { type ->
                type.nameAsString == "Block" && runCatching { type.resolve().describe() }.getOrNull() == EVENT
            }
            if (wrapperTypes.isNotEmpty()) {
                val eventType = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.render.LegacyBlockOutlineEvent"
                eventUsed = true
                actions += {
                    for (type in wrapperTypes) {
                        type.replace(StaticJavaParser.parseClassOrInterfaceType(eventType))
                    }
                    unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString in setOf(
                        "net.neoforged.neoforge.client.event.RenderHighlightEvent",
                        EVENT
                    ) }
                }
            }
            return actions
        }
        val collectorType = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.render.LegacyBlockOutline"
        val helpers = IdentityHashMap<MethodDeclaration, Helper>()
        val visiting = Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())
        val sinks = IdentityHashMap<MethodCallExpr, Sink>()

        fun sinksOf(scope: Scope): List<Sink> {
            val method = scope.method
            val references = method.findAll(Expression::class.java).filter { scope.pose(it) || scope.consumer(it) }
            val seen = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
            val calls = references.map { reference ->
                val call = reference.parentNode.orElse(null) as? MethodCallExpr
                require(call != null && call.arguments.any { it === reference }) { "Block outline drawing state is mutated or escapes: $reference in ${method.nameAsString}" }
                // A draw inside a lambda could run after the handler returned.
                require(insideOnly(call, method)) { "Block outline drawing escapes its handler: $call" }
                call
            }.filter { seen.add(it) }
            return calls.map { call ->
                val poses = call.arguments.withIndex().filter { scope.pose(it.value) }
                val consumers = call.arguments.withIndex().filter { scope.consumer(it.value) }
                require(poses.size == 1 && consumers.size == 1) { "Block outline drawing needs explicit pose/buffer transport: $call" }
                val resolved = runCatching { call.resolve() }.getOrNull()
                    ?: throw IllegalArgumentException("Block outline drawing needs explicit pose/buffer transport: $call")
                if (call.nameAsString == "renderLineBox" && resolved.declaringType().qualifiedName == "net.minecraft.client.renderer.LevelRenderer") {
                    require(call.arguments.size == 7 && poses[0].index == 0 && consumers[0].index == 1) { "Block outline drawing needs explicit pose/buffer transport: $call" }
                    require(call.scope.orElse(null)?.toString() in setOf("LevelRenderer", "net.minecraft.client.renderer.LevelRenderer")) {
                        "Block outline draw receiver has evaluation effects: $call"
                    }
                    LineBox(call)
                } else {
                    // Solver-parsed declarations are other node instances: bind by signature within this unit.
                    val signature = resolved.qualifiedSignature
                    val target = unit.findAll(MethodDeclaration::class.java).singleOrNull { runCatching { it.resolve().qualifiedSignature }.getOrNull() == signature }
                    require(target != null && target.isPrivate && target.body.isPresent &&
                        (call.scope.isEmpty || call.scope.get().isThisExpr || call.scope.get().isNameExpr)) {
                        "Block outline drawing needs explicit pose/buffer transport: $call"
                    }
                    val helper = helpers[target] ?: run {
                        require(visiting.add(target)) { "Block outline helper recursion has no extraction bound: ${target.nameAsString}" }
                        val types = target.parameters.map { typeOf(it) }
                        require(types.count { it == POSE } == 1 && types.count { it == CONSUMER } == 1) {
                            "Block outline helper needs one pose and one line buffer parameter: ${target.nameAsString}"
                        }
                        val pose = types.indexOf(POSE); val consumer = types.indexOf(CONSUMER)
                        val terminal = edgeLoop(target, pose, consumer)
                        if (terminal == null) {
                            val names = setOf(target.getParameter(pose).nameAsString, target.getParameter(consumer).nameAsString)
                            require(target.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString in names }) {
                                "Block outline drawing state is mutated or escapes: ${target.nameAsString}"
                            }
                            val inner = Scope(target, { it is NameExpr && it.nameAsString == names.first() && it.resolveOrNull()?.isParameter == true },
                                { it is NameExpr && it.nameAsString == names.last() && it.resolveOrNull()?.isParameter == true })
                            sinksOf(inner)
                        }
                        Helper(target, pose, consumer, terminal).also { helpers[target] = it; visiting.remove(target) }
                    }
                    require(poses[0].index == helper.pose && consumers[0].index == helper.consumer) { "Block outline drawing needs explicit pose/buffer transport: $call" }
                    Forward(call, helper)
                }
            }.onEach { sinks[it.let { sink -> if (sink is LineBox) sink.call else (sink as Forward).call }] = it }
        }

        val rewrites = mutableListOf<() -> Unit>()
        for (method in handlers) {
            val legacyOutline = planLegacyOutlineHandler(method, collectorType)
            if (legacyOutline != null) {
                rewrites += legacyOutline
                used = true
                continue
            }
            val parameter = method.getParameter(0)
            val event = parameter.nameAsString
            val body = method.body.orElseThrow()
            fun fromEvent(call: MethodCallExpr) = call.scope.orElse(null)?.let { it.isNameExpr && it.asNameExpr().nameAsString == event } == true
            val eventCalls = method.findAll(MethodCallExpr::class.java).filter(::fromEvent)
            val deadLevelRendererVars = method.findAll(VariableDeclarator::class.java).filter { v ->
                val init = v.initializer.orElse(null) as? MethodCallExpr ?: return@filter false
                val declExpr = v.parentNode.orElse(null) as? VariableDeclarationExpr ?: return@filter false
                val stmt = declExpr.parentNode.orElse(null) as? ExpressionStmt ?: return@filter false
                declExpr.variables.size == 1 && stmt.parentNode.orElse(null) is BlockStmt &&
                    init.nameAsString == "getLevelRenderer" && init.arguments.isEmpty() && fromEvent(init) &&
                    method.findAll(NameExpr::class.java).none { it.nameAsString == v.nameAsString }
            }
            val deadLevelRendererCalls = deadLevelRendererVars.mapNotNull { it.initializer.orElse(null) as? MethodCallExpr }.toSet()
            require(eventCalls.all {
                it.nameAsString in setOf("getTarget", "getCamera", "getDeltaTracker", "getPoseStack", "getMultiBufferSource", "setCanceled") ||
                    it in deadLevelRendererCalls
            }) {
                "Block outline event escapes its extraction contract: $method"
            }
            require(method.findAll(NameExpr::class.java).filter { it.nameAsString == event }.all { use -> eventCalls.any { it.scope.orElse(null) === use } }) {
                "Block outline event is passed outside its extraction handler: $method"
            }
            require(method.findAll(LambdaExpr::class.java).none { lambda -> lambda.findAll(NameExpr::class.java).any { it.nameAsString == event } } &&
                method.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent }) {
                "Block outline event is passed outside its extraction handler: $method"
            }
            fun local(initializer: (Expression?) -> Boolean): VariableDeclarator? {
                val found = method.findAll(VariableDeclarator::class.java).filter { initializer(it.initializer.orElse(null)) }
                require(found.size <= 1) { "Block outline drawing needs explicit pose/buffer transport: $method" }
                return found.singleOrNull()?.also {
                    require((it.parentNode.orElseThrow() as? VariableDeclarationExpr)?.variables?.size == 1 &&
                        it.parentNode.orElseThrow().parentNode.orElse(null) is ExpressionStmt) { "Block outline drawing needs explicit pose/buffer transport: $method" }
                }
            }
            fun eventGetter(expression: Expression?, name: String) = (expression as? MethodCallExpr)?.let { it.nameAsString == name && fromEvent(it) && it.arguments.isEmpty() } == true
            val poseLocal = local { eventGetter(it, "getPoseStack") }
            val bufferLocal = local { eventGetter(it, "getMultiBufferSource") }
            fun lines(expression: Expression?): Boolean {
                val call = expression as? MethodCallExpr ?: return false
                if (call.nameAsString != "getBuffer" || call.arguments.size != 1) return false
                val source = call.scope.orElse(null)
                if (!(eventGetter(source, "getMultiBufferSource") || (bufferLocal != null && source is NameExpr && source.nameAsString == bufferLocal.nameAsString))) return false
                val type = call.getArgument(0)
                val owner = when (type) {
                    is FieldAccessExpr -> type.nameAsString == "LINES" && runCatching { type.resolve().asField().declaringType().qualifiedName }.getOrNull() == "net.minecraft.client.renderer.RenderType"
                    is MethodCallExpr -> type.nameAsString == "lines" && type.arguments.isEmpty() &&
                        runCatching { type.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.client.renderer.RenderType"
                    else -> false
                }
                return owner && runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.client.renderer.MultiBufferSource"
            }
            // The line buffer is a local or an argument written in place.
            val vertex = local(::lines)
            val inlineLines = method.findAll(MethodCallExpr::class.java).filter { lines(it) && it !== vertex?.initializer?.orElse(null) }
            val lineSources = (listOfNotNull(vertex?.initializer?.orElse(null)) + inlineLines).map { it as MethodCallExpr }
            require(lineSources.isNotEmpty()) { "Block outline drawing needs explicit pose/buffer transport: $method" }
            val poseCalls = eventCalls.filter { it.nameAsString == "getPoseStack" && it !== poseLocal?.initializer?.orElse(null) }
            val bufferCalls = eventCalls.filter { it.nameAsString == "getMultiBufferSource" && it !== bufferLocal?.initializer?.orElse(null) }
            require(bufferCalls.all { call -> lineSources.any { it.scope.orElse(null) === call } }) {
                "Block outline drawing state is mutated or escapes: getMultiBufferSource in ${method.nameAsString}"
            }
            for (variable in listOfNotNull(poseLocal, bufferLocal, vertex)) {
                require(method.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == variable.nameAsString }) {
                    "Block outline drawing state is mutated or escapes: ${variable.nameAsString}"
                }
            }
            if (bufferLocal != null) require(method.findAll(NameExpr::class.java).filter { it.nameAsString == bufferLocal.nameAsString }
                    .all { use -> lineSources.any { it.scope.orElse(null) === use } }) {
                "Block outline drawing state is mutated or escapes: ${bufferLocal.nameAsString}"
            }
            val handlerScope = Scope(method,
                { expression -> (poseLocal != null && expression is NameExpr && expression.nameAsString == poseLocal.nameAsString) || poseCalls.any { it === expression } },
                { expression -> (vertex != null && expression is NameExpr && expression.nameAsString == vertex.nameAsString) || inlineLines.any { it === expression } })
            val drawn = sinksOf(handlerScope)
            require(drawn.isNotEmpty()) { "Block outline drawing needs explicit pose/buffer transport: $method" }
            val cancels = eventCalls.filter { it.nameAsString == "setCanceled" }
            require(cancels.all { it.arguments.size == 1 && it.getArgument(0).isBooleanLiteralExpr && it.parentNode.orElse(null) is ExpressionStmt }) {
                "Block outline cancellation must be a source literal statement: $method"
            }
            val names = method.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() + method.findAll(VariableDeclarator::class.java).map { it.nameAsString }
            var collector = "modporterOutline"
            while (collector in names) collector += "_"
            val returns = body.findAll(ReturnStmt::class.java).filter { insideOnly(it, method) }
            used = true
            rewrites += {
                parameter.setType(StaticJavaParser.parseClassOrInterfaceType("net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent"))
                for (statement in (listOfNotNull(poseLocal, bufferLocal, vertex) + deadLevelRendererVars).map { it.findAncestor(ExpressionStmt::class.java).orElseThrow() }) statement.remove()
                for (cancel in cancels) { cancel.setScope(NameExpr(collector)); cancel.setName("cancel") }
                // Seal the snapshot on every exit path, as 1.21.1 had drawn everything up to that point.
                for (exit in returns) {
                    val seal = StaticJavaParser.parseStatement("$collector.submit();")
                    val block = exit.parentNode.orElse(null) as? BlockStmt
                    if (block != null) block.statements.add(block.statements.indexOfFirst { it === exit }, seal)
                    else exit.replace(BlockStmt(NodeList(seal, ReturnStmt())))
                }
                val last = body.statements.lastOrNull()
                if (last !is ReturnStmt && last !is com.github.javaparser.ast.stmt.ThrowStmt) body.addStatement("$collector.submit();")
                body.statements.addFirst(StaticJavaParser.parseStatement("$collectorType $collector = new $collectorType($event);"))
            }
            for (call in eventCalls) when (call.nameAsString) {
                "getTarget" -> rewrites += { call.setName("getHitResult") }
                "getDeltaTracker" -> rewrites += { call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getDeltaTracker()")) }
            }
            for (sink in drawn) rewrites += rewriteSink(sink, handlerScope, NameExpr(collector))
        }
        // Every call of a rewritten helper is one of the recorded transports.
        for (helper in helpers.values) {
            val signature = helper.method.resolve().qualifiedSignature
            val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == helper.method.nameAsString &&
                runCatching { it.resolve().qualifiedSignature == signature }.getOrDefault(true) }
            require(calls.all { sinks[it] != null }) { "Block outline helper is also used outside its outline transport: ${helper.method.nameAsString}" }
            require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == helper.method.nameAsString }) {
                "Block outline helper is also used outside its outline transport: ${helper.method.nameAsString}"
            }
            val method = helper.method
            val pose = method.getParameter(helper.pose)
            val consumer = method.getParameter(helper.consumer)
            val terminal = helper.terminal
            if (terminal != null) {
                val arguments = (listOf(terminal.shape) + listOf("X", "Y", "Z", "R", "G", "B", "A").map { terminal.bindings.getValue(it) }).joinToString(", ")
                val record = StaticJavaParser.parseStatement("${pose.nameAsString}.shape($arguments);")
                rewrites += {
                    terminal.loop.replace(record)
                    terminal.poseLocal.remove()
                }
            } else {
                val scope = Scope(method, { it is NameExpr && it.nameAsString == pose.nameAsString }, { it is NameExpr && it.nameAsString == consumer.nameAsString })
                for (sink in sinks.values.filter { sink -> (if (sink is LineBox) sink.call else (sink as Forward).call).findAncestor(MethodDeclaration::class.java).orElse(null) === method }) {
                    rewrites += rewriteSink(sink, scope, NameExpr(pose.nameAsString))
                }
            }
            rewrites += {
                pose.setType(StaticJavaParser.parseClassOrInterfaceType(collectorType))
                consumer.remove()
            }
        }
        actions += rewrites
        actions += {
            val removed = setOf("com.mojang.blaze3d.vertex.PoseStack", "com.mojang.blaze3d.vertex.VertexConsumer", "net.minecraft.client.renderer.MultiBufferSource",
                "net.minecraft.client.renderer.LevelRenderer", "net.minecraft.client.renderer.RenderType", "net.neoforged.neoforge.client.event.RenderHighlightEvent")
            for (imported in unit.imports.filter { it.nameAsString in removed }.toList()) {
                val simple = imported.nameAsString.substringAfterLast('.')
                if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple } && unit.findAll(NameExpr::class.java).none { it.nameAsString == simple }) imported.remove()
            }
        }
        return actions
    }

    private fun Expression.resolveOrNull() = (this as? NameExpr)?.let { runCatching { it.resolve() }.getOrNull() }

    /** No lambda lies between the node and the method that declares it. */
    private fun insideOnly(node: Node, method: MethodDeclaration): Boolean =
        generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== method }.none { it is LambdaExpr }

    /** The collector replaces the pose; the line buffer argument disappears; a line box is recorded directly. */
    private fun rewriteSink(sink: Sink, scope: Scope, collector: NameExpr): () -> Unit {
        if (sink is LineBox) {
            val call = sink.call
            val action: () -> Unit = {
                val replacement = MethodCallExpr(collector.clone(), "lineBox")
                call.arguments.drop(2).forEach { replacement.addArgument(it.clone()) }
                call.replace(replacement)
            }
            return action
        }
        val forward = sink as Forward
        val pose = forward.call.getArgument(forward.helper.pose)
        val consumer = forward.call.getArgument(forward.helper.consumer)
        check(scope.pose(pose) && scope.consumer(consumer))
        val action: () -> Unit = {
            pose.replace(collector.clone())
            consumer.remove()
        }
        return action
    }

    fun generated(project: Path, lineHelper: String? = null): Map<Path, String> {
        if (!used && !eventUsed) return emptyMap()
        val modId = Neo2612Datagen().modId(project)
        val pkg = "com.modporter.generated.$modId.v2612.render"
        val out = linkedMapOf<Path, String>()
        if (used) {
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockOutline.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
                .replace("@SHAPE_TARGET@", lineHelper?.let { "$it.nativeSegments(vertices)" } ?: "vertices")
            out[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyBlockOutline.java")] = template
        }
        if (eventUsed) {
            val eventTemplate = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockOutlineEvent.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@PACKAGE@", pkg)
                .replace("@MODID@", modId)
            out[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyBlockOutlineEvent.java")] = eventTemplate
        }
        return out
    }

    private fun planWorldStageLines(unit: CompilationUnit): (() -> Unit)? {
        val calls = unit.findAll(MethodCallExpr::class.java).filter { line ->
            if (line.toString() != "RenderType.lines()") return@filter false
            val enclosing = line.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return@filter false
            if (enclosing.parameters.size == 1 && typeOf(enclosing.getParameter(0)) == EVENT) return@filter false
            val acquisition = line.parentNode.orElse(null) as? MethodCallExpr ?: return@filter false
            acquisition.nameAsString == "getBuffer" && acquisition.arguments.singleOrNull() === line &&
                runCatching { acquisition.resolve().declaringType().qualifiedName }.getOrNull() in setOf(
                    "net.minecraft.client.renderer.MultiBufferSource",
                    "net.minecraft.client.renderer.MultiBufferSource.BufferSource"
                )
        }
        if (calls.isEmpty()) return null
        return {
            calls.forEach { it.setScope(StaticJavaParser.parseExpression("net.minecraft.client.renderer.rendertype.RenderTypes")) }
        }
    }

    private fun planDirectOutlineRenderer(unit: CompilationUnit, collectorType: String): (() -> Unit)? {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val directRenderer = owner.getMethodsByName("renderShape").singleOrNull { m ->
            m.isStatic && m.parameters.size == 4 &&
                runCatching { m.getParameter(0).type.resolve().describe() }.getOrNull() == SHAPE &&
                runCatching { m.getParameter(1).type.resolve().describe() }.getOrNull() == POSE &&
                runCatching { m.getParameter(2).type.resolve().describe() }.getOrNull() == CONSUMER
        } ?: return null
        val (shapeArg, poseArg, bufferArg, validArg) = directRenderer.parameters.map { it.nameAsString }
        return {
            directRenderer.setBody(StaticJavaParser.parseBlock(
                "{ $collectorType.drawShape($poseArg, $bufferArg, $shapeArg, modporterOutlineColor($validArg)); }"
            ))
            owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                public static int modporterOutlineColor(Boolean valid) {
                    if (valid == null) return net.minecraft.util.ARGB.colorFromFloat(.4F, 0F, 0F, 0F);
                    if (valid) return net.minecraft.util.ARGB.colorFromFloat(.4F, 1F, 1F, 1F);
                    return net.minecraft.util.ARGB.colorFromFloat(.4F, 1F, .25F, .125F);
                }
            """.trimIndent()))
        }
    }

    private fun planLegacyOutlineHandler(method: MethodDeclaration, collectorType: String): (() -> Unit)? {
        val parameter = method.getParameter(0)
        val event = parameter.nameAsString
        val body = method.body.orElse(null) ?: return null
        val cancellations = method.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "setCanceled" && it.arguments.size == 1 && it.getArgument(0).toString() == "true"
        }
        if (cancellations.size != 1) return null
        val cancellation = cancellations.single()
        val cancelStatement = cancellation.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val collector = "modporterOutline"
        val declaration = "$collectorType $collector = new $collectorType($event);"
        val suppressed = "if ($collectorType.hasSuppressedVanilla($event)) return;"
        val getters = method.findAll(MethodCallExpr::class.java).filter { it !== cancellation && it.scope.orElse(null)?.toString() == event }
        if (getters.isEmpty() && cancelStatement === body.statements.lastOrNull() &&
            cancellation.scope.orElse(null)?.toString() == event) {
            return {
                parameter.setType(EXTRACT_EVENT)
                body.addStatement(0, StaticJavaParser.parseStatement(suppressed))
                body.addStatement(body.statements.indexOf(cancelStatement), StaticJavaParser.parseStatement(declaration))
                cancellation.setScope(NameExpr(collector))
                cancellation.setName("cancel")
                body.addStatement("$collector.submit();")
            }
        }
        val target = getters.singleOrNull { it.nameAsString == "getTarget" && it.arguments.isEmpty() } ?: return null
        val pose = getters.singleOrNull { it.nameAsString == "getPoseStack" && it.arguments.isEmpty() } ?: return null
        val buffer = getters.singleOrNull { it.nameAsString == "getMultiBufferSource" && it.arguments.isEmpty() } ?: return null
        val poseName = pose.findAncestor(VariableDeclarator::class.java).orElse(null)?.nameAsString ?: return null
        val bufferVariable = buffer.findAncestor(VariableDeclarator::class.java).orElse(null) ?: return null
        val bufferStatement = bufferVariable.findAncestor(ExpressionStmt::class.java).orElse(null) ?: return null
        val render = method.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "renderShape" && it.arguments.size == 4 && it.getArgument(1).toString() == poseName &&
                it.getArgument(2).toString() == bufferVariable.nameAsString
        } ?: return null
        val renderOwner = runCatching { render.resolve().declaringType().qualifiedName }.getOrNull() ?: return null
        val guard = cancelStatement.parentNode.orElse(null) as? IfStmt
        val clipboardGuard = if (guard != null && (guard.condition as? InstanceOfExpr)?.let {
                it.expression.toString() == event && it.type.toString() == "net.neoforged.bus.api.ICancellableEvent"
            } == true && guard.thenStmt === cancelStatement && guard.elseStmt.isEmpty) {
            guard
        } else {
            val walk = (render.findAncestor(LambdaExpr::class.java).orElse(null)?.parentNode?.orElse(null) as? MethodCallExpr)
                ?: return null
            if (walk.nameAsString != "walkShapes" ||
                cancellation.findAncestor(LambdaExpr::class.java).orElse(null) !== walk.getArgument(2) ||
                cancellation.scope.orElse(null)?.toString() != event) return null
            null
        }
        return {
            parameter.setType(EXTRACT_EVENT)
            target.setName("getHitResult")
            check(pose.replace(StaticJavaParser.parseExpression("new com.mojang.blaze3d.vertex.PoseStack()")))
            check(bufferStatement.replace(StaticJavaParser.parseStatement(declaration)))
            body.addStatement(0, StaticJavaParser.parseStatement(suppressed))
            val shape = render.getArgument(0).toString()
            val valid = render.getArgument(3).toString()
            check(render.replace(StaticJavaParser.parseExpression(
                "$collector.transformedShape($poseName, $shape, $renderOwner.modporterOutlineColor($valid))"
            )))
            if (clipboardGuard != null) {
                check(clipboardGuard.replace(StaticJavaParser.parseStatement("$collector.cancel(true);")))
            } else {
                cancellation.setScope(NameExpr(collector))
                cancellation.setName("cancel")
            }
            body.addStatement("$collector.submit();")
        }
    }
}
