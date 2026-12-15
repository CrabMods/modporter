package com.modporter.rules.backport

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter

/**
 * A PackOutput records a root at the getter call. Re-reading the generator at registration
 * is equivalent only if it is the same local, not a field, reassignment or delayed capture.
 * Caller-specific constructor, helper/lookup provenance and registration checks still apply.
 */
internal object Forge1192DatagenOutputBinding {
    fun refuse(pass: String, id: String, file: Path, use: Node) = PassResult(pass, emptyList(),
        registeredRuleIds = setOf(id), refusals = listOf(RuleRefusal(id, file, use.begin.orElseThrow().line,
            "Unstable or out-of-order datagen launcher binding. PackOutput captures the original root; " +
                "re-reading a different DataGenerator at registration can redirect output.")))

    // Introducing a single-type import can silently retarget an existing simple
    // name from this package. Check the provider, not the already imported launcher.
    fun introducesGeneratorSafely(unit: CompilationUnit, text: String): Boolean {
        val simple = "DataGenerator"
        if ("\\u" in text || text.any(Character::isIdentifierIgnorable) ||
            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simple } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == simple } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple && it.scope.isEmpty } ||
            unit.findAll(AnnotationExpr::class.java).any { it.nameAsString.substringBefore('.') == simple }) return false
        return unit.findAll(NameExpr::class.java).none { expr ->
            expr.nameAsString == simple && when (val parent = expr.parentNode.orElse(null)) {
                is FieldAccessExpr -> parent.scope === expr
                is MethodCallExpr -> parent.scope.orElse(null) === expr
                is MethodReferenceExpr -> parent.scope === expr
                else -> false
            }
        }
    }

    // JavaParser also parses a value receiver in local::method as a TypeExpr.
    // NameExpr alone misses this read. Keep the declaration for any remaining
    // receiver and let the next provider or the residual graph check see it.
    fun onlyPlainReads(scope: Node, name: String, expected: Int): Boolean =
        scope.findAll(NameExpr::class.java).count { it.nameAsString == name } == expected &&
            scope.findAll(MethodReferenceExpr::class.java).none { ref ->
                val type = (ref.scope as? TypeExpr)?.type as? ClassOrInterfaceType
                ref.identifier != "new" && type?.nameWithScope?.substringBefore('.') == name
            }

    // The census only covers src. Do not authorize the new route on an unexamined
    // source set, including one under build/ that an ordinary copy would omit.
    fun defaultLauncher(root: Path): Boolean = defaultLayout(root, includeTests = false)

    fun defaultLauncher(root: Path, plans: List<PassResult>): Boolean =
        defaultLayout(root, includeTests = false, plans = plans)

    private fun defaultLayout(root: Path, includeTests: Boolean, plans: List<PassResult> = emptyList()): Boolean {
        val build = root.resolve("build.gradle")
        if (!Files.isRegularFile(build, NOFOLLOW_LINKS) || Files.exists(root.resolve("build.gradle.kts"), NOFOLLOW_LINKS) ||
            !Forge1192GroovyLayout.singleProject(root) ||
            (!includeTests && !Forge1192JavaSources.closedRoot(root))) return false
        val layout = try {
            // Inferred and conditional arms require this stricter shape, not
            // just the standard roots check used by typed dispatch.
            val script = Forge1192GradlePins.projectedBuild(root, plans) ?: Files.readString(build)
            Forge1192GroovyLayout.validated(script, 0)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (layout.children.map { it.head }.toSet() != setOf("plugins", "minecraft", "dependencies")) return false
        val mc = layout.one("minecraft")
        val mapping = mc.lines.singleOrNull()?.text ?: return false
        return mc.children.isEmpty() && mapping in setOf(
            "mappings channel: mapping_channel, version: mapping_version",
            "mappings channel: project.mapping_channel, version: project.mapping_version") &&
            layout.one("dependencies").lines.singleOrNull()?.text?.replace("\${project.", "\${") ==
            "minecraft \"net.minecraftforge:forge:\${minecraft_version}-\${forge_version}\""
    }

    fun stable(
        method: MethodDeclaration, use: Node, generator: VariableDeclarator?, output: VariableDeclarator?,
        vararg companions: VariableDeclarator?
    ): Boolean = output?.typeAsString == "PackOutput" && stableInputs(method, use, generator, output, companions)

    // In a closed inferred-output launcher the generator and helper may
    // themselves use var. Keep both declarations; callers still prove the
    // exact event getter and the order and stability of all three locals.
    fun launcherLocal(
        unit: CompilationUnit, locals: List<VariableDeclarator>, use: NameExpr, owner: String, inferredOutput: Boolean
    ): VariableDeclarator? {
        val input = locals.singleOrNull { it.nameAsString == use.nameAsString } ?: return null
        if (input.type.isVarType) {
            if (!inferredOutput) return null
            val call = input.initializer.orElse(null) as? MethodCallExpr ?: return null
            if (call.scope.orElse(null) !is NameExpr || call.arguments.isNotEmpty() || call.typeArguments.isPresent)
                return null
        } else if (input.typeAsString != owner.substringAfterLast('.') ||
            unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == owner } == null) return null
        return input
    }

    // Without a PackOutput import the residual provider pass cannot see this launcher.
    // The caller proves the exact provider API, constructor and registration first.
    fun closedInferredLauncher(
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr, sdk: Set<String>,
        plans: List<PassResult> = emptyList()
    ): Boolean = closedInferredLauncher(root, provider, launcher, creation, sdk, allowServerGate = false, plans = plans)

    fun closedInferredTagLauncher(
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr, sdk: Set<String>,
        pair: Boolean, plans: List<PassResult>
    ): Boolean = closedInferredLauncher(root, provider, launcher, creation, sdk, allowServerGate = true,
        includeTests = true, tagPair = pair, plans = plans)

    // A primitive decision preceding the output read stays in its original
    // slot on either side of getGenerator(). It is the actual argument, not
    // a conditional registration: never resample it or skip the false call.
    fun sampledArgument(
        body: BlockStmt, generator: VariableDeclarator, output: VariableDeclarator, event: String, source: String
    ): NameExpr? {
        val statements = body.statements
        val register = (statements.lastOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
        if (register.nameAsString != "addProvider" || register.arguments.size != 2) return null
        val use = register.arguments[0] as? NameExpr ?: return null
        // Both inputs are subsequently checked by the normal stable binding
        // and dispatch proofs. Do not admit a later or nested observation.
        fun localStatement(local: VariableDeclarator) = local.parentNode.orElse(null)?.parentNode?.orElse(null)
        if (statements.size < 4 || statements[2] !== localStatement(output)) return null
        val initial = localStatement(generator) ?: return null
        val at = when {
            statements[0] === initial -> 1
            statements[1] === initial -> 0
            else -> return null
        }
        val statement = statements[at] as? ExpressionStmt ?: return null
        val declaration = statement.expression as? VariableDeclarationExpr ?: return null
        val sample = declaration.variables.singleOrNull() ?: return null
        if ((!sample.type.isVarType && sample.typeAsString != "boolean") ||
            sample.nameAsString != use.nameAsString || sample.nameAsString == event) return null
        val names = body.findAll(SimpleName::class.java).filter { it.identifier == sample.nameAsString }
        if (names.size != 2 || names.any { it !== sample.name && it !== use.name }) return null
        val gate = sample.initializer.orElse(null) as? MethodCallExpr ?: return null
        if ((gate.scope.orElse(null) as? NameExpr)?.nameAsString != event ||
            gate.nameAsString !in setOf("includeClient", "includeServer") ||
            gate.arguments.isNotEmpty() || gate.typeArguments.isPresent) return null
        val modifier = if (declaration.isFinal) "final " else ""
        val text = "$modifier${sample.typeAsString} ${sample.nameAsString} = $event.${gate.nameAsString}();"
        val line = statement.range.orElseThrow().begin.line
        if (statement.tokenRange.orElseThrow().toString() != text || source.lines()[line - 1].trim() != text)
            return null
        return use
    }

    // A stored argument stays in the outer block. With a real server
    // branch both getters and the sole true registration stay inside it.
    // Prove the exact output consumer even on the explicitly typed route.
    fun closedSingleOutput(
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr,
        sdk: Set<String>, body: BlockStmt, output: VariableDeclarator, argument: NameExpr,
        plans: List<PassResult>
    ): Boolean {
        val host = launcher.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val serverArm = body.parentNode.orElse(null) is IfStmt
        if (host.members.size != 1 || body.statements.size != (if (serverArm) 3 else 4) ||
            !onlyTagOutputReads(launcher, output, listOf(argument))) return false
        return closedInferredLauncher(root, provider, launcher, creation, sdk,
            allowServerGate = serverArm, typedArm = !output.type.isVarType, capturedBody = body, plans = plans)
    }

    // Preserve the original call and construction under the very same guard.
    // This must be the immediate then statement, not a nested or delayed use.
    private fun registrationArm(statement: ExpressionStmt): Node =
        (statement.parentNode.orElse(null) as? BlockStmt)?.takeIf {
            it.statements.singleOrNull() === statement
        } ?: statement

    // Keep a sampled decision at its original site. Only a client group
    // may interleave it with outer getters. For tags, the four input
    // declarations must all remain inside the original server arm.
    private data class ClientDecision(val line: ExpressionStmt, val gate: MethodCallExpr)

    private fun savedIncludeCondition(
        body: BlockStmt, branch: IfStmt, operand: Expression = branch.condition
    ): ClientDecision? {
        val use = operand as? NameExpr ?: return null
        if (body.statements.lastOrNull() !== branch ||
            (branch.thenStmt !is BlockStmt && branch.thenStmt !is ExpressionStmt)) return null
        val prefix = body.statements.dropLast(1)
        if (prefix.size != 1 && prefix.size !in 3..4) return null
        if (prefix.any { (it as? ExpressionStmt)?.expression !is VariableDeclarationExpr }) return null
        val line = prefix.singleOrNull { stmt ->
            val decl = (stmt as? ExpressionStmt)?.expression as? VariableDeclarationExpr
            decl?.variables?.singleOrNull()?.nameAsString == use.nameAsString
        } as? ExpressionStmt ?: return null
        val declaration = line.expression as? VariableDeclarationExpr ?: return null
        if (declaration.annotations.isNotEmpty() || declaration.modifiers.any {
                it.keyword != com.github.javaparser.ast.Modifier.Keyword.FINAL
            }) return null
        val local = declaration.variables.singleOrNull() ?: return null
        if ((!local.type.isVarType && local.typeAsString != "boolean") || local.nameAsString != use.nameAsString)
            return null
        val names = body.findAll(SimpleName::class.java).filter { it.identifier == local.nameAsString }
        if (names.size != 2 || names.any { it !== local.name && it !== use.name }) return null
        val gate = local.initializer.orElse(null) as? MethodCallExpr ?: return null
        return ClientDecision(line, gate)
    }

    // Recognize only the positive edge of a whole include arm. Never simplify
    // the actual predicate: grouping, comments and evaluation stay in place.
    private fun positiveIncludeSubject(condition: Expression): Expression? {
        fun inner(expression: Expression): Expression {
            var value = expression
            while (value.isEnclosedExpr) value = value.asEnclosedExpr().inner
            return value
        }
        val binary = inner(condition)
        if (binary !is BinaryExpr) return binary
        val truth = when {
            binary.operator == BinaryExpr.Operator.EQUALS -> true
            binary.operator == BinaryExpr.Operator.NOT_EQUALS -> false
            else -> return null
        }
        val left = inner(binary.left)
        val right = inner(binary.right)
        return when {
            left.isBooleanLiteralExpr && left.asBooleanLiteralExpr().value == truth -> right
            right.isBooleanLiteralExpr && right.asBooleanLiteralExpr().value == truth -> left
            else -> null
        }
    }

    private fun exactIncludeArm(
        method: MethodDeclaration, arm: Node, call: MethodCallExpr, selector: String,
        allowSaved: Boolean = selector == "includeClient", wholeServer: Boolean = false
    ): Boolean {
        val body = method.body.orElse(null) ?: return false
        val event = method.parameters.singleOrNull()?.takeIf { it.typeAsString == "GatherDataEvent" } ?: return false
        val branch = arm.parentNode.orElse(null) as? IfStmt ?: return false
        // Only a complete local prefix followed by this one registration
        // can opt in on the client side. A saved flag, outer acquisition or
        // shared writer block keeps its own selector contract. Each planner
        // must still authenticate the writer, getter roots and consumed reads.
        val singleClient = selector == "includeClient" && body.statements.singleOrNull() === branch &&
            arm is BlockStmt && arm.statements.size in 3..4 &&
            arm.statements.dropLast(1).all { (it as? ExpressionStmt)?.expression is VariableDeclarationExpr } &&
            (arm.statements.last() as? ExpressionStmt)?.expression === call
        val operand = if (wholeServer || singleClient) {
            positiveIncludeSubject(branch.condition) ?: return false
        } else branch.condition
        val gate = operand as? MethodCallExpr
            ?: (if (allowSaved) savedIncludeCondition(body, branch, operand)?.gate else null)
            ?: return false
        val flag = call.arguments.firstOrNull() ?: return false
        return branch.parentNode.orElse(null) === body && branch.thenStmt === arm && !branch.elseStmt.isPresent &&
            gate.nameAsString == selector && gate.arguments.isEmpty() && !gate.typeArguments.isPresent &&
            (gate.scope.orElse(null) as? NameExpr)?.nameAsString == event.nameAsString &&
            flag.isBooleanLiteralExpr && flag.asBooleanLiteralExpr().value
    }

    // In this form none of the getters is evaluated on the false edge.
    // Select the original declaration block, without flattening or hoisting it.
    fun wholeClientArm(method: MethodDeclaration, creation: ObjectCreationExpr): BlockStmt? {
        val body = method.body.orElse(null) ?: return null
        val branch = body.statements.lastOrNull() as? IfStmt ?: return null
        if (body.statements.size != 1 && (body.statements.size != 2 || branch.condition !is NameExpr))
            return null
        val arm = branch.thenStmt as? BlockStmt ?: return null
        val call = creation.parentNode.orElse(null) as? MethodCallExpr ?: return null
        val count = creation.arguments.size
        if (count !in 1..2 || !exactIncludeArm(method, arm, call, "includeClient")) return null
        val tail = when {
            arm.statements.size == count + 2 -> 1
            else -> scopedWriterCount(arm).takeIf { it > 0 } ?: return null
        }
        return arm.takeIf { block ->
            block.statements.takeLast(tail).any { (it as? ExpressionStmt)?.expression === call }
        }
    }

    // Shared scoped registrations follow exactly three local declarations.
    // This is only a shape check: each writer still needs its own native proof.
    private fun scopedWriterCount(arm: BlockStmt): Int =
        (arm.statements.size - 3).takeIf { it in 2..3 } ?: 0

    fun clientGroup(call: MethodCallExpr, clientBlock: BlockStmt?): Pair<BlockStmt, Int>? {
        val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return null
        if (block.parentNode.orElse(null) !is IfStmt) return null
        val count = if (clientBlock === block) scopedWriterCount(block) else block.statements.size
        return if (count in 2..3) block to count else null
    }

    fun stableClientArm(
        method: MethodDeclaration, creation: ObjectCreationExpr, generator: VariableDeclarator?,
        output: VariableDeclarator?, helper: VariableDeclarator?, arm: BlockStmt
    ): Boolean {
        val companions: Array<VariableDeclarator?> = when (creation.arguments.size) {
            1 -> emptyArray()
            2 -> arrayOf(helper)
            else -> return false
        }
        return arm === wholeClientArm(method, creation) &&
            stableInputs(method, creation, generator, output, companions, arm)
    }

    // A helper argument is shared by two SDK families. Resolve the superclass
    // selected by the dedicated writer, never the family by its arity alone.
    private fun clientSdkOwner(owner: String): String? = when (owner) {
        "LanguageProvider", "SoundDefinitionsProvider" -> "net.minecraftforge.common.data.$owner"
        "ItemModelProvider", "BlockStateProvider" -> "net.minecraftforge.client.model.generators.$owner"
        else -> null
    }

    // The typed and inferred variants authorize exactly the same local reads.
    // Pass-specific constructor and getter checks are still required by each caller.
    fun closedClientArm(
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr,
        output: VariableDeclarator, arm: BlockStmt, projection: ((String) -> CompilationUnit?)? = null,
        plans: List<PassResult> = emptyList()
    ): Boolean {
        val writer = provider.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val owner = writer.extendedTypes.singleOrNull()?.asString() ?: return false
        val sdk = mutableSetOf("net.minecraft.data.DataGenerator", "net.minecraft.data.PackOutput",
            "net.minecraftforge.data.event.GatherDataEvent", clientSdkOwner(owner) ?: return false)
        val helper = owner != "LanguageProvider"
        if (creation.arguments.size != (if (helper) 2 else 1)) return false
        if (helper) sdk += "net.minecraftforge.common.data.ExistingFileHelper"
        val argument = creation.arguments.first() as? NameExpr ?: return false
        if (scopedWriterCount(arm) == 0 && !onlyTagOutputReads(launcher, output, listOf(argument))) return false
        return closedInferredLauncher(root, provider, launcher, creation, sdk,
            allowServerGate = false, typedArm = !output.type.isVarType,
            projection = projection, clientBlock = arm, plans = plans)
    }

    // Keep the getter prefix on its original side of the client condition.
    // Neither planner may hoist a call or construct a writer eagerly.
    private fun guardedClientArm(
        root: Path, sdk: Set<String>, writer: ClassOrInterfaceDeclaration, method: MethodDeclaration,
        statement: ExpressionStmt, call: MethodCallExpr, projection: ((String) -> CompilationUnit?)?,
        clientBlock: BlockStmt? = null
    ): Boolean {
        val owner = writer.extendedTypes.singleOrNull()?.asString() ?: return false
        val group = clientGroup(call, clientBlock)
        val count = when (owner) {
            "LanguageProvider" -> if (group == null) 2 else 3
            "SoundDefinitionsProvider" -> 3
            "ItemModelProvider", "BlockStateProvider" -> {
                // Model groups require all certified bindings in this same arm;
                // a helper argument alone is not evidence for either API.
                val host = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
                if (host.members.size != 1 || Forge1192ItemModelNames.defaultNamespace(writer) == null) return false
                3
            }
            else -> return false
        }
        val native = clientSdkOwner(owner) ?: return false
        if (native !in sdk || !writer.isFinal || writer.members.size != 2)
            return false
        val arm = clientBlock ?: group?.first ?: registrationArm(statement)
        if (!exactIncludeArm(method, arm, call, "includeClient")) return false
        val declarations = clientBlock ?: method.body.orElse(null) ?: return false
        val last = if (clientBlock != null) statement else arm.parentNode.orElse(null)
        // Count only the getter declarations. The saved flag is a separate
        // statement whose identity, value, and sole read were proved above.
        val decision = if (last is IfStmt && last.condition is NameExpr)
            savedIncludeCondition(declarations, last) ?: return false
        else null
        val statements = declarations.statements.filterNot { it === decision?.line }
        val tail = if (clientBlock != null && group != null) group.second else 1
        if (statements.size != count + tail || statements.takeLast(tail).none { it === last }) return false
        // A final local does not move the getter into the guarded arm.
        // Each grouped call must still prove its own reader and SDK owner.
        val locals = statements.take(count).map { line ->
            val local = (line as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return false
            if (local.annotations.isNotEmpty() ||
                (local.modifiers.isNotEmpty() && !plainFinalInput(local))) return false
            local.variables.singleOrNull() ?: return false
        }
        if (group != null && !clientCalls(root, owner, method, group, call, locals, projection)) return false
        // The old getter could have a custom implementation on the true
        // edge, and for outer declarations even on the false edge.
        return nativeOutputGetters(root)
    }

    // Only a certified branch or saved decision can opt in to final
    // locals. No annotation, extra declaration or additional keyword is retired.
    private fun plainFinalInput(local: VariableDeclarationExpr): Boolean =
        local.modifiers.singleOrNull()?.keyword == com.github.javaparser.ast.Modifier.Keyword.FINAL &&
            local.annotations.isEmpty() && local.variables.singleOrNull()?.type?.annotations?.isEmpty() == true

    // Both writers edit a full statement and compare its source tokens. Do
    // not infer the 'final' prefix for ordinary or unproven launcher shapes.
    fun inferredClientDeclaration(
        output: VariableDeclarator, generator: NameExpr, argument: NameExpr, captured: NameExpr?
    ): String? {
        val expected = "var ${output.nameAsString} = ${generator.nameAsString}.getPackOutput();"
        val local = output.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        if (local.modifiers.isEmpty()) return expected
        if (!plainFinalInput(local)) return null
        val creation = argument.parentNode.orElse(null) as? ObjectCreationExpr ?: return null
        val method = creation.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val arm = if (captured == null) {
            wholeClientArm(method, creation) ?: run {
                // For outer getters the selected constructor is conditional;
                // the declaration belongs to the method, not the then arm.
                val call = creation.parentNode.orElse(null) as? MethodCallExpr ?: return null
                val line = call.parentNode.orElse(null) as? ExpressionStmt ?: return null
                // Keep a multi-writer block intact. With no braces, only the
                // registration expression itself may be the complete true arm.
                val selected = line.parentNode.orElse(null) as? BlockStmt ?: line
                if (selected.parentNode.orElse(null) !is IfStmt) return null
                if (!exactIncludeArm(method, selected, call, "includeClient"))
                    return null
                method.body.orElse(null) ?: return null
            }
        } else {
            // Both planners have already proved this value and all its readers.
            // Keep the original eager constructor, even on the false edge.
            val call = creation.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if (call.arguments.firstOrNull() !== captured || call.arguments.getOrNull(1) !== creation)
                return null
            val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return null
            val body = method.body.orElse(null) ?: return null
            if (statement.parentNode.orElse(null) !== body) return null
            body
        }
        if (local.parentNode.orElse(null)?.parentNode?.orElse(null) !== arm) return null
        return "final $expected"
    }

    private fun nativeOutputGetters(root: Path): Boolean = generatorDispatch(root, true) == null

    // A direct addProvider call evaluates its arguments before checking a
    // nullable receiver. Losing the earlier getPackOutput dereference can
    // therefore expose a selector, helper getter or constructor effect.
    private fun generatorDispatch(root: Path, mainOnly: Boolean): String? {
        return Forge1192NativeOwnerCensus.conflict(root, setOf("net.minecraft.data.DataGenerator"),
            virtualRoots = setOf("DataGenerator"), virtualMembers = setOf("getPackOutput"),
            closedJavaTree = mainOnly)
            ?: Forge1192NativeOwnerCensus.conflict(root, setOf("net.minecraftforge.data.event.GatherDataEvent"),
                virtualRoots = setOf("GatherDataEvent"), virtualMembers = setOf("getGenerator"),
                closedJavaTree = mainOnly)
    }

    // Scanning src is not proof about a custom source set. A standalone
    // Java tree can be checked directly; a project must prove its layout.
    private fun knownSourceRoots(root: Path, plans: List<PassResult>): Boolean {
        val build = root.resolve("build.gradle")
        if (Files.notExists(build, NOFOLLOW_LINKS))
            return Files.list(root).use { files -> files.allMatch { it == root.resolve("src") } }
        return Files.isRegularFile(build, NOFOLLOW_LINKS) &&
            Files.notExists(root.resolve("build.gradle.kts"), NOFOLLOW_LINKS) &&
            Forge1192GroovyLayout.singleProject(root) &&
            (Forge1192GroovyLayout.standardJavaRoots(Files.readString(build)) ||
                Forge1192GradlePins.projectedJavaRoots(root, plans))
    }

    // A test source is not a rewrite target, but it can override the getter
    // or use the old constructor. Keep the strict graph for shared roots.
    // A single writer may prove closure with read-only Java test witnesses.
    fun outputConflict(root: Path, writer: String? = null, launcher: CompilationUnit? = null,
        plans: List<PassResult> = emptyList()): String? {
        if (!knownSourceRoots(root, plans)) return "unproved Java source roots"
        val strict = generatorDispatch(root, true) ?: return null
        if (writer == null || launcher == null ||
            launcher.findAll(ObjectCreationExpr::class.java).size != 1 ||
            launcher.findAll(MethodCallExpr::class.java).count { it.nameAsString == "addProvider" } != 1)
            return strict
        val graph = Forge1192JavaSources.snapshotWithPeers(root) ?: return strict
        val peers = graph.filterKeys { !it.startsWith(root.resolve("src/main/java")) }
        if (peers.isEmpty() || peers.keys.any { !it.startsWith(root.resolve("src/test/java")) })
            return strict
        generatorDispatch(root, false)?.let { return it }
        val parser = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration()
            .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true))
        val changed = setOf(writer, "PackOutput", "HolderLookup")
        for ((path, text) in peers) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return "unparsed Java witness in $path"
            val unit = parsed.result.get()
            if (unit.findAll(SimpleName::class.java).any { it.identifier in changed } ||
                unit.findAll(com.github.javaparser.ast.expr.Name::class.java).any { it.identifier in changed })
                return "possible use of a changed provider contract in $path"
        }
        if (Forge1192JavaSources.snapshotWithPeers(root) != graph) return "changed source witnesses"
        return null
    }

    // The helper depends on the event, not on the output. Identify each
    // original getter by its receiver. Never move a declaration or a read
    // across another getter, the client's saved decision or its true arm.
    private fun clientInputs(
        locals: List<VariableDeclarator>, event: String
    ): Triple<VariableDeclarator, VariableDeclarator, VariableDeclarator?>? {
        if (locals.size !in 2..3) return null
        fun getter(receiver: String, member: String) = locals.singleOrNull { local ->
            val call = local.initializer.orElse(null) as? MethodCallExpr ?: return@singleOrNull false
            (call.scope.orElse(null) as? NameExpr)?.nameAsString == receiver &&
                call.nameAsString == member && call.arguments.isEmpty() && !call.typeArguments.isPresent &&
                call.toString() == "$receiver.$member()"
        }
        val generator = getter(event, "getGenerator") ?: return null
        val output = getter(generator.nameAsString, "getPackOutput") ?: return null
        if (locals.indexOfFirst { it === generator } >= locals.indexOfFirst { it === output }) return null
        val helper = if (locals.size == 3) getter(event, "getExistingFileHelper") ?: return null else null
        return Triple(generator, output, helper)
    }

    // A client flag already saved by the author is a value, not an if arm.
    // Keep the initializer exactly where it was and preserve eager constructor
    // calls even when the value is false. Admit only direct, complete groups.
    fun capturedClientFlag(
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr,
        flag: NameExpr, writerNames: Set<String>, handoff: Boolean = false,
        projection: ((String) -> CompilationUnit?)? = null, plans: List<PassResult> = emptyList()
    ): Boolean {
        val writer = provider.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val host = launcher.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val method = host.members.singleOrNull() as? MethodDeclaration ?: return false
        val body = method.body.orElse(null) ?: return false
        val event = method.parameters.singleOrNull()?.nameAsString ?: return false
        val owner = writer.extendedTypes.singleOrNull()?.asString() ?: return false
        if (handoff && (writerNames.singleOrNull() != writer.nameAsString ||
                owner !in setOf("LanguageProvider", "SoundDefinitionsProvider"))) return false
        val size = if (handoff) 2 else writerNames.size
        // The planner has established one distinct native role per writer.
        // All registrations below must consume this very same captured value.
        // A translator alone has no helper argument. Every other approved
        // writer set must still prove the generator, output and helper.
        val inputCount = if (size == 1 && owner == "LanguageProvider") 2 else 3
        if (size !in 1..3 || body.statements.size != inputCount + 1 + size || writer.members.size != 2 ||
            !writer.isFinal || Forge1192ItemModelNames.defaultNamespace(writer) == null) return false
        val declarations = body.statements.take(inputCount + 1).map {
            val expression = (it as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return false
            if (expression.annotations.isNotEmpty() || expression.modifiers.any { m ->
                    m.keyword != com.github.javaparser.ast.Modifier.Keyword.FINAL
                }) return false
            expression.variables.singleOrNull() ?: return false
        }
        // The flag can be interleaved with the other locals. Exclude it only
        // from the getter proof, never from the source: the value is sampled
        // in place and every addProvider argument stays eager.
        val capture = declarations.singleOrNull { it.nameAsString == flag.nameAsString } ?: return false
        val init = capture.initializer.orElse(null) as? MethodCallExpr ?: return false
        if ((!capture.type.isVarType && capture.typeAsString != "boolean") ||
            (init.scope.orElse(null) as? NameExpr)?.nameAsString != event ||
            init.nameAsString != "includeClient" || init.arguments.isNotEmpty() || init.typeArguments.isPresent)
            return false
        val (generator, output, helper) = clientInputs(declarations.filterNot { it === capture }, event)
            ?: return false

        val calls = body.statements.takeLast(size).map {
            val call = (it as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
            if (call.typeArguments.isPresent || call.nameAsString != "addProvider" ||
                (call.scope.orElse(null) as? NameExpr)?.nameAsString != generator.nameAsString ||
                call.arguments.size != 2) return false
            val read = call.arguments[0] as? NameExpr ?: return false
            val ctor = call.arguments[1] as? ObjectCreationExpr ?: return false
            if (read.nameAsString != flag.nameAsString || ctor.arguments.size !in 1..2 ||
                (ctor.arguments.size == 2 && (helper == null ||
                    (ctor.arguments[1] as? NameExpr)?.nameAsString != helper.nameAsString)))
                return false
            if (handoff && (ctor.anonymousClassBody.isPresent || ctor.scope.isPresent || ctor.type.scope.isPresent ||
                    ctor.typeArguments.isPresent || ctor.type.typeArguments.isPresent)) return false
            call to ctor
        }
        val selected = calls.singleOrNull { (call, ctor) -> call.arguments[0] === flag && ctor === creation }?.first
            ?: return false
        val flags = listOf(capture.name) + calls.map { (it.first.arguments[0] as? NameExpr)?.name ?: return false }
        val names = launcher.findAll(SimpleName::class.java).filter { it.identifier == capture.nameAsString }
        if (names.size != flags.size || names.any { n -> flags.none { it === n } }) return false
        if (handoff) {
            if (helper == null || !clientPair(root, owner, method, selected, generator, output, helper,
                    calls, closedReads = true, projection = projection)) return false
        } else {
            if (calls.map { it.second.type.nameWithScope }.toSet() != writerNames) return false
            val reads = calls.map { it.second.arguments[0] as? NameExpr ?: return false }
            if (!onlyTagOutputReads(launcher, output, reads)) return false
        }
        val sdk = setOf("net.minecraft.data.DataGenerator", "net.minecraft.data.PackOutput",
            "net.minecraftforge.common.data.ExistingFileHelper", "net.minecraftforge.data.event.GatherDataEvent",
            clientSdkOwner(owner) ?: return false)
        return nativeOutputGetters(root) &&
            closedInferredLauncher(root, provider, launcher, creation, sdk,
                allowServerGate = false, typedArm = !output.type.isVarType, capturedBody = body, plans = plans)
    }

    // One-stage writers consume the same output. Only a sound pair can see
    // a projected language writer through the existing cross-pass handoff.
    private fun clientCalls(
        root: Path, owner: String, method: MethodDeclaration, group: Pair<BlockStmt, Int>, selected: MethodCallExpr,
        locals: List<VariableDeclarator>, projection: ((String) -> CompilationUnit?)?
    ): Boolean {
        val event = method.parameters.single().nameAsString
        val (generator, output, assets) = clientInputs(locals, event) ?: return false
        val helper = assets ?: return false
        val (arm, count) = group
        val scoped = arm.statements.size != count
        if (!scoped && !output.type.isVarType) return false
        val calls = arm.statements.takeLast(count).map { node ->
            val call = (node as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
            if (call.nameAsString != "addProvider" || call.typeArguments.isPresent || call.arguments.size != 2 ||
                (call.scope.orElse(null) as? NameExpr)?.nameAsString != generator.nameAsString ||
                !exactIncludeArm(method, arm, call, "includeClient")) return false
            val ctor = call.arguments[1] as? ObjectCreationExpr ?: return false
            if (ctor.anonymousClassBody.isPresent || ctor.scope.isPresent || ctor.type.scope.isPresent ||
                ctor.typeArguments.isPresent || ctor.type.typeArguments.isPresent) return false
            call to ctor
        }
        // Two helper users must be distinct, authenticated model writers.
        // The model planner must bind every call here to a distinct SDK role.
        if (count == 3 || calls.all { it.second.arguments.size == 2 }) {
            if (owner == "SoundDefinitionsProvider" || calls.count { it.second.arguments.size == 2 } != 2 ||
                calls.map { it.second.type.nameAsString }.toSet().size != count) return false
            val reads = calls.map { (registration, ctor) ->
                val args = ctor.arguments
                if (args.size !in 1..2 || (args.size == 2 &&
                        (args[1] as? NameExpr)?.nameAsString != helper.nameAsString)) return false
                if ((registration === selected) && (args.size == 1) != (owner == "LanguageProvider")) return false
                val read = args[0] as? NameExpr ?: return false
                if (read.nameAsString != output.nameAsString) return false
                read
            }
            val host = method.findCompilationUnit().orElse(null) ?: return false
            return calls.any { it.first === selected } && onlyTagOutputReads(host, output, reads)
        }
        val saved = (arm.parentNode.orElse(null) as? IfStmt)?.condition is NameExpr
        // For immutable inputs require the same complete read set on a
        // direct event condition as on a saved one, including after handoff.
        val immutable = locals.any { input ->
            val declaration = input.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
            declaration.modifiers.isNotEmpty()
        }
        return clientPair(root, owner, method, selected, generator, output, helper, calls,
            scoped || saved || immutable, projection)
    }

    // Share the same ownership proof for a gated block and a saved flag.
    // Only the projected translator has switched to the original generator.
    private fun clientPair(
        root: Path, owner: String, method: MethodDeclaration, selected: MethodCallExpr,
        generator: VariableDeclarator, output: VariableDeclarator, helper: VariableDeclarator,
        calls: List<Pair<MethodCallExpr, ObjectCreationExpr>>, closedReads: Boolean,
        projection: ((String) -> CompilationUnit?)?
    ): Boolean {
        val (translation, first) = calls.singleOrNull { it.second.arguments.size == 1 } ?: return false
        val (partner, second) = calls.singleOrNull { it.second.arguments.size == 2 } ?: return false
        val secondInput = second.arguments[0] as? NameExpr ?: return false
        if (first.type.nameAsString == second.type.nameAsString || secondInput.nameAsString != output.nameAsString ||
            (second.arguments[1] as? NameExpr)?.nameAsString != helper.nameAsString) return false
        val input = first.arguments.single() as? NameExpr ?: return false
        val unit = method.findCompilationUnit().orElse(null) ?: return false
        val model = owner == "BlockStateProvider" || owner == "ItemModelProvider"
        if (closedReads || model) {
            val reads = if (owner == "SoundDefinitionsProvider") listOf(secondInput) else listOf(input, secondInput)
            if (!onlyTagOutputReads(unit, output, reads)) return false
        }
        if (owner == "LanguageProvider") return selected === translation && input.nameAsString == output.nameAsString
        if (selected !== partner) return false
        if (model) return input.nameAsString == output.nameAsString
        if (owner != "SoundDefinitionsProvider" || input.nameAsString != generator.nameAsString) return false
        val name = first.type.nameAsString
        if (unit.imports.any { it.name.identifier == name }) return false
        val peer = projection?.invoke(name) ?: return false
        return projectedLanguage(root, peer, name)
    }

    // The supplied parser has already checked the source's package and path
    // in this very snapshot. Do not accept a same-named project type or trust
    // that a stale/partial model plan was actually applied.
    private fun projectedLanguage(root: Path, unit: CompilationUnit, name: String): Boolean {
        val writer = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val sdk = setOf("net.minecraft.data.DataGenerator", "net.minecraftforge.common.data.LanguageProvider")
        if (writer.nameAsString != name || !writer.isFinal || writer.members.size != 2 ||
            writer.implementedTypes.isNotEmpty() || writer.extendedTypes.singleOrNull()?.asString() != "LanguageProvider" ||
            unit.findAll(TypeDeclaration::class.java).size != 1 || unit.findAll(TypeParameter::class.java).isNotEmpty() ||
            unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier in setOf("DataGenerator", "LanguageProvider") &&
                it.nameAsString !in sdk } || sdk.any { owner -> unit.imports.count { it.nameAsString == owner } != 1 })
            return false
        val ctor = writer.constructors.singleOrNull() ?: return false
        val parameter = ctor.parameters.singleOrNull() ?: return false
        val stmt = ctor.body.statements.singleOrNull() ?: return false
        if (parameter.typeAsString != "DataGenerator" || parameter.isVarArgs ||
            !stmt.isExplicitConstructorInvocationStmt) return false
        val call = stmt.asExplicitConstructorInvocationStmt()
        val callback = writer.methods.singleOrNull() ?: return false
        return !call.isThis && !call.expression.isPresent && call.arguments.size == 3 &&
            (call.arguments[0] as? NameExpr)?.nameAsString == parameter.nameAsString &&
            call.arguments[1].isStringLiteralExpr && call.arguments[2].isStringLiteralExpr &&
            callback.nameAsString == "addTranslations" && callback.type.isVoidType && callback.body.isPresent &&
            !callback.isStatic && callback.parameters.isEmpty() && callback.annotations.any { it.nameAsString == "Override" } &&
            Forge1192NativeOwnerCensus.conflict(root, sdk, closedJavaTree = true) == null
    }

    fun closedInferredSoundLauncher(
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr,
        sdk: Set<String>, projection: (String) -> CompilationUnit?, plans: List<PassResult> = emptyList()
    ): Boolean = closedInferredLauncher(root, provider, launcher, creation, sdk, allowServerGate = false,
        projection = projection, includeTests = true, plans = plans)

    fun wholeTagArm(method: MethodDeclaration, creation: ObjectCreationExpr, pair: Boolean): BlockStmt? =
        wholeServerArm(method, creation, 4, registrations = if (pair) 2 else 1, singleTag = !pair)

    fun wholeSingleOutputArm(method: MethodDeclaration, creation: ObjectCreationExpr): BlockStmt? =
        wholeServerArm(method, creation, 2, registrations = 1, singleTag = false)

    // The separate tag writer census still requires a proven pair.
    fun serverInput(local: VariableDeclarationExpr, pairedTagArm: Boolean): Boolean =
        checkedServerInput(local, allowFinal = pairedTagArm)

    // Only inputs on one closed edge may opt in. A final modifier never
    // proves the branch or the API.
    private fun checkedServerInput(local: VariableDeclarationExpr, allowFinal: Boolean): Boolean =
        local.variables.size == 1 && local.annotations.isEmpty() &&
            (local.modifiers.isEmpty() || allowFinal && plainFinalInput(local) &&
                local.findAll(AnnotationExpr::class.java).isEmpty())

    // The generator and helper survive. A single writer can retire its
    // two other locals under the same explicit or inferred slot contract
    // as the provider. That pass still proves imports, reads and dispatch
    // and compares the whole declaration (including final) before editing.
    private fun finalTagInput(
        registration: MethodCallExpr, creation: ObjectCreationExpr,
        declaration: VariableDeclarationExpr, locals: List<VariableDeclarationExpr>
    ): Boolean {
        val input = declaration.variables.singleOrNull()?.nameAsString ?: return false
        val generator = registration.scope.orElse(null) as? NameExpr ?: return false
        if (creation.arguments.size != 3) return false
        val (output, lookup, helper) = creation.arguments.map { (it as? NameExpr)?.nameAsString ?: return false }
        if (input != output && input != lookup) return input == generator.nameAsString || input == helper
        val slots = locals.map { it.variables.singleOrNull() ?: return false }
        val pack = slots.singleOrNull { it.nameAsString == output }?.type ?: return false
        val future = slots.singleOrNull { it.nameAsString == lookup }?.type ?: return false
        if (!pack.isVarType && pack.asString() != "PackOutput") return false
        return future.asString() == "CompletableFuture<HolderLookup.Provider>" ||
            (pack.isVarType && future.isVarType)
    }

    // Select actual AST nodes, never unwrap or hoist code. Tag writers
    // still require both companion declarations in addition to the root.
    private fun wholeServerArm(
        method: MethodDeclaration, creation: ObjectCreationExpr, inputs: Int, registrations: Int, singleTag: Boolean
    ): BlockStmt? {
        val body = method.body.orElse(null) ?: return null
        val branch = body.statements.lastOrNull() as? IfStmt ?: return null
        // The only extra statement can be the condition's own primitive
        // sample. Do not admit an outer getter, a second use or an else.
        // Match the actual operand node; the original decision still has
        // to own the one primitive sample and its sole reference.
        val saved = positiveIncludeSubject(branch.condition) is NameExpr
        if (body.statements.size != (if (saved) 2 else 1)) return null
        val arm = branch.thenStmt as? BlockStmt ?: return null
        val call = creation.parentNode.orElse(null) as? MethodCallExpr ?: return null
        val statements = arm.statements
        if (statements.size != inputs + registrations) return null
        // Select the actual calls, not two structurally equal expressions.
        // Each constructor must be eager on this same edge, with no re-sample.
        var selected = false
        for (statement in statements.drop(inputs)) {
            val registration = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
            if (registration.nameAsString != "addProvider" || registration.arguments.size != 2 ||
                !exactIncludeArm(method, arm, registration, "includeServer", allowSaved = saved, wholeServer = true))
                return null
            if (registration === call) selected = true
        }
        if (!selected) return null
        val locals = statements.take(inputs).map {
            (it as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return null
        }
        for (declaration in locals) {
            val allowFinal = !singleTag || declaration.modifiers.isEmpty() ||
                finalTagInput(call, creation, declaration, locals)
            if (!checkedServerInput(declaration, allowFinal)) return null
        }
        return arm
    }

    fun closedTypedTagArm(
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr, sdk: Set<String>,
        pair: Boolean, plans: List<PassResult>
    ): Boolean = closedInferredLauncher(root, provider, launcher, creation, sdk,
        allowServerGate = true, typedArm = true, tagPair = pair, plans = plans)

    private fun closedInferredLauncher(
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr,
        sdk: Set<String>, allowServerGate: Boolean, typedArm: Boolean = false,
        projection: ((String) -> CompilationUnit?)? = null, clientBlock: BlockStmt? = null,
        capturedBody: BlockStmt? = null, includeTests: Boolean = false, tagPair: Boolean = false,
        plans: List<PassResult> = emptyList()
    ): Boolean {
        val writer = provider.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val owner = launcher.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val pkg = provider.packageDeclaration.orElse(null)?.nameAsString ?: return false
        if (launcher.packageDeclaration.orElse(null)?.nameAsString != pkg || creation.type.nameWithScope != writer.nameAsString ||
            creation.scope.isPresent || creation.typeArguments.isPresent || creation.type.typeArguments.isPresent ||
            owner.isInterface || owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty() ||
            writer.implementedTypes.isNotEmpty()) return false
        val call = creation.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val body = statement.parentNode.orElse(null) ?: return false
        if (call.typeArguments.isPresent || owner.methods.none { method ->
                when {
                    !method.isStatic || method.parameters.singleOrNull()?.isVarArgs != false -> false
                    capturedBody != null -> body === capturedBody &&
                        (if (allowServerGate) wholeSingleOutputArm(method, creation) === capturedBody
                        else method.body.orElse(null) === capturedBody)
                    clientBlock != null -> body === clientBlock && owner.members.size == 1 &&
                        wholeClientArm(method, creation) === body &&
                        guardedClientArm(root, sdk, writer, method, statement, call, projection, clientBlock)
                    method.body.orElse(null) === body -> !typedArm
                    !allowServerGate -> !typedArm &&
                        guardedClientArm(root, sdk, writer, method, statement, call, projection)
                    wholeTagArm(method, creation, tagPair) === body -> true
                    else -> !typedArm && exactIncludeArm(method, registrationArm(statement), call, "includeServer")
                }
            }) return false
        val reserved = sdk.map { it.substringAfterLast('.') }.toSet()
        if (writer.nameAsString in reserved || owner.nameAsString in reserved) return false
        for (unit in listOf(provider, launcher)) {
            if (unit.findAll(TypeDeclaration::class.java).size != 1 ||
                unit.findAll(TypeParameter::class.java).isNotEmpty() ||
                unit.imports.any { it.isAsterisk || it.isStatic || it.name.identifier == writer.nameAsString ||
                    it.name.identifier in reserved && it.nameAsString !in sdk }) return false
        }
        val declarations = if (typedArm) 1 else 0
        if (launcher.imports.count { it.nameAsString == "net.minecraft.data.PackOutput" } != declarations ||
            launcher.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "PackOutput" } != declarations)
            return false
        if (defaultLayout(root, includeTests = false, plans = plans))
            return Forge1192NativeOwnerCensus.conflict(root, sdk, closedJavaTree = true) == null

        // Only the dedicated single sound / static tag callers also prove the
        // writer and both virtual edges again, after grouping all registrations.
        // Keep the same Gradle shape; scan SDK ownership across all witnesses.
        if (!includeTests || !defaultLayout(root, includeTests = true, plans = plans)) return false
        val graph = Forge1192JavaSources.snapshotWithPeers(root) ?: return false
        if (graph.keys.none { it.startsWith(root.resolve("src/test/java")) } ||
            Forge1192NativeOwnerCensus.conflict(root, sdk) != null ||
            outputConflict(root, writer.nameAsString, launcher, plans) != null) return false
        return Forge1192JavaSources.snapshotWithPeers(root) == graph
    }

    // Another call on the typed event returns a DataGenerator, not necessarily
    // the same instance. Only use this fact to diagnose the missing member:
    // never substitute the first generator or elide the second event read.
    private fun eventGenerator(
        root: Path, method: MethodDeclaration, receiver: Expression, allowChoice: Boolean = true
    ): Boolean {
        val call = receiver as? MethodCallExpr ?: return false
        if (call.nameAsString != "getGenerator" || call.arguments.isNotEmpty() || call.typeArguments.isPresent)
            return false
        val scope = receiverSource(root, method, call.scope.orElse(null) ?: return false)
        val event = method.parameters.singleOrNull() ?: return false
        if (event.isVarArgs || event.typeAsString != "GatherDataEvent") return false
        val sdk = "net.minecraftforge.data.event.GatherDataEvent"
        if (scope is NameExpr || scope is ConditionalExpr) {
            val unit = method.findCompilationUnit().orElse(null) ?: return false
            if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == sdk }) return false
            // Spend the same single choice on the event or on the generator.
            // Selecting an event does not establish which generator it returns.
            if (scope is ConditionalExpr)
                return allowChoice && selectedReceiverApi(root, method, event.name, scope)
            return usesReceiverApi(root, method, event.name, scope.asNameExpr().nameAsString, call, allowChoice)
        }
        // An inline cast selects the event API, not the identity of the event.
        // A nested owner may inherit its own type with the same simple name.
        return typedReceiver(root, method, scope, sdk) && sameReceiverOwner(method, call)
    }

    // A lexical block (also a lambda body) does not introduce a member type.
    // Prove the owner of the declaration too: a local inside an anonymous
    // initializer may bind a member inherited by that initializer.
    private fun sameReceiverOwner(method: MethodDeclaration, node: Node): Boolean {
        var child = node
        while (true) {
            val parent = child.parentNode.orElse(null) ?: return false
            if (parent === method) return true
            if (receiverBoundary(parent, child)) return false
            child = parent
        }
    }

    // The launcher census rules out local types and type parameters named
    // DataGenerator or GatherDataEvent. Inherited types could hide the import.
    private fun receiverHost(method: MethodDeclaration): CompilationUnit? {
        val host = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty()) return null
        return host.parentNode.orElse(null) as? CompilationUnit
    }

    // A qualified type selects the API independently of any short-name
    // import. Don't infer it from the last segment: a project can expose
    // its own DataGenerator or GatherDataEvent. The project census checks
    // top-level owners; here exclude a locally hidden package root too.
    private fun qualifiedReceiver(
        method: MethodDeclaration, type: ClassOrInterfaceType, sdk: String
    ): Boolean {
        if (type.nameWithScope != sdk || type.typeArguments.isPresent) return false
        val unit = receiverHost(method) ?: return false
        val root = sdk.substringBefore('.')
        return unit.imports.none { it.isAsterisk || it.name.identifier == root } &&
            unit.findAll(TypeDeclaration::class.java).none { it.nameAsString == root } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString == root }
    }

    // The final lookup check needs the receiver API, not the value or
    // identity of the event. The caller has proved a unique event import
    // and one static handler parameter. Keep lambdas in scope but not
    // anonymous members, even when they have an event-shaped local.
    fun retainedEventReceiver(
        root: Path, method: MethodDeclaration, event: SimpleName, scope: Expression
    ): Boolean {
        if (method.parameters.singleOrNull()?.name !== event || !sameReceiverOwner(method, scope)) return false
        val ref = scope.parentNode.orElse(null) as? MethodReferenceExpr
        if (ref?.scope === scope && unboundEventType(root, method, scope)) return true
        // Reuse the same owner proof and preceding-declaration walk as
        // getGenerator(). A checked value can be stored in an inferred
        // local or used directly. No argument or message is evaluated.
        val value = receiverSource(root, method, scope)
        if (value is ConditionalExpr) return selectedReceiverApi(root, method, event, value)
        val name = when (value) {
            is NameExpr -> value.nameAsString
            // JavaParser may represent a bare reference receiver as a type.
            is TypeExpr -> (value.type as? ClassOrInterfaceType)?.takeIf {
                !it.scope.isPresent && !it.typeArguments.isPresent && it.annotations.isEmpty()
            }?.nameAsString
            else -> null
        }
        return if (name != null) usesReceiverApi(root, method, event, name, value)
        else typedReceiver(root, method, value, "net.minecraftforge.data.event.GatherDataEvent")
    }

    // A reference can name the API itself rather than a particular event.
    // JavaParser may also present an expression name as a TypeExpr. A value
    // hiding the first component would bind a different reference instead.
    private fun unboundEventType(root: Path, method: MethodDeclaration, scope: Expression): Boolean {
        val unit = receiverHost(method) ?: return false
        val sdk = "net.minecraftforge.data.event.GatherDataEvent"
        val name = when (scope) {
            is NameExpr -> scope.nameAsString
            is TypeExpr -> {
                val type = scope.type as? ClassOrInterfaceType ?: return false
                if (type.typeArguments.isPresent || type.annotations.isNotEmpty()) return false
                type.nameWithScope
            }
            else -> return false
        }
        if (name != sdk && name != sdk.substringAfterLast('.')) return false
        if (name != sdk) {
            val direct = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == name }
            if (direct?.nameAsString != sdk) return false
        }
        return visibleReceiverType(root, unit, name.substringBefore('.'), sdk)
    }

    // A cast or an explicit JDK requireNonNull<T> fixes the receiver API.
    // Check the witness, not the operand: its own type may be narrower.
    // Do not remove a check or infer the result type of a project helper.
    private fun typedReceiver(root: Path, method: MethodDeclaration, value: Expression, sdk: String): Boolean {
        val type = when (value) {
            is CastExpr -> value.type
            is MethodCallExpr -> {
                val witness = value.typeArguments.orElse(null)?.singleOrNull() ?: return false
                if (!jdkCheck(root, method, value) || Forge1192NativeOwnerCensus.conflict(root, setOf(sdk)) != null)
                    return false
                witness
            }
            else -> return false
        } as? ClassOrInterfaceType ?: return false
        if (qualifiedReceiver(method, type, sdk)) return true
        val simple = sdk.substringAfterLast('.')
        if (type.nameWithScope != simple || type.typeArguments.isPresent) return false
        val owner = receiverHost(method)?.imports?.singleOrNull {
            !it.isAsterisk && it.name.identifier == simple
        } ?: return false
        return !owner.isStatic && owner.nameAsString == sdk
    }

    // The three JDK overloads return T. Keep the null check, eager message
    // and lazy supplier intact. A namesake project method may return anything.
    private fun jdkCheck(root: Path, method: MethodDeclaration, call: MethodCallExpr): Boolean {
        if (call.nameAsString != "requireNonNull" ||
            call.arguments.size !in 1..2 || !sameReceiverOwner(method, call)) return false
        val unit = receiverHost(method) ?: return false
        val owner = "java.util.Objects"
        // A bare invocation can bind a single static import, but a method
        // in the enclosing class is searched first. receiverHost excludes
        // inherited members; sameReceiverOwner excludes nested type bodies.
        if (!call.scope.isPresent) {
            if (call.typeArguments.isPresent || unit.imports.any { it.isStatic && it.isAsterisk }) return false
            val member = call.nameAsString
            fun sameMember(name: String) = name.filterNot(Character::isIdentifierIgnorable) == member
            val direct = unit.imports.singleOrNull { it.isStatic && sameMember(it.name.identifier) } ?: return false
            if (direct.nameAsString != "$owner.$member") return false
            val launcher = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
            if (launcher.methods.any { sameMember(it.nameAsString) }) return false
            return Forge1192NativeOwnerCensus.conflict(root, setOf(owner)) == null
        }
        val receiver = when (val scope = call.scope.orElse(null)) {
            is NameExpr -> {
                if (scope.nameAsString != "Objects") return false
                val direct = unit.imports.singleOrNull { !it.isAsterisk && it.name.identifier == "Objects" }
                    ?: return false
                if (direct.isStatic || direct.nameAsString != owner) return false
                "Objects"
            }
            is FieldAccessExpr -> {
                val util = scope.scope as? FieldAccessExpr ?: return false
                val head = util.scope as? NameExpr ?: return false
                if (scope.nameAsString != "Objects" || util.nameAsString != "util" || head.nameAsString != "java" ||
                    scope.typeArguments.isPresent || util.typeArguments.isPresent) return false
                "java"
            }
            else -> return false
        }
        return visibleReceiverType(root, unit, receiver, owner)
    }

    private fun visibleReceiverType(root: Path, unit: CompilationUnit, receiver: String, owner: String): Boolean {
        // A name before a dot or :: can be a value even in the presence of a
        // single-type import. Check both namespaces, including flow variables.
        fun hides(name: String) = name.filterNot(Character::isIdentifierIgnorable) == receiver
        if (unit.imports.any { it.isAsterisk || hides(it.name.identifier) && (it.isStatic || it.nameAsString != owner) } ||
            unit.findAll(VariableDeclarator::class.java).any { hides(it.nameAsString) } ||
            unit.findAll(Parameter::class.java).any { hides(it.nameAsString) } ||
            unit.findAll(TypePatternExpr::class.java).any { hides(it.nameAsString) } ||
            unit.findAll(TypeDeclaration::class.java).any { hides(it.nameAsString) } ||
            unit.findAll(TypeParameter::class.java).any { hides(it.nameAsString) } ||
            Forge1192NativeOwnerCensus.conflict(root, setOf(owner)) != null) return false
        return true
    }

    private fun receiverSource(root: Path, method: MethodDeclaration, initial: Expression): Expression {
        var value = initial
        while (true) {
            while (value.isEnclosedExpr) value = value.asEnclosedExpr().inner
            // Only a check without an explicit T can propagate the operand's
            // API through a var or an immediate receiver. Stop at a witness.
            val call = value as? MethodCallExpr ?: return value
            if (call.typeArguments.isPresent || !jdkCheck(root, method, call)) return value
            value = call.arguments[0]
        }
    }

    // The condition selects a value, not an API. For a standalone
    // reference conditional the literal null type contributes no members:
    // the other operand supplies its type. Two typed operands still need
    // both proofs. Never evaluate the condition or replace the receiver.
    private fun selectedReceiverApi(
        root: Path, method: MethodDeclaration, origin: SimpleName, choice: ConditionalExpr
    ): Boolean {
        if (receiverHost(method) == null || !sameReceiverOwner(method, choice)) return false
        val event = method.parameters.singleOrNull()?.name === origin
        val sdk = if (event) "net.minecraftforge.data.event.GatherDataEvent" else "net.minecraft.data.DataGenerator"
        fun stock(arm: Expression): Boolean {
            val input = receiverSource(root, method, arm)
            if (input is NameExpr)
                return usesReceiverApi(root, method, origin, input.nameAsString, input, allowChoice = false)
            return typedReceiver(root, method, input, sdk) ||
                (!event && eventGenerator(root, method, input, allowChoice = false))
        }
        fun nullLiteral(arm: Expression): Boolean {
            var value = arm
            while (value.isEnclosedExpr) value = value.asEnclosedExpr().inner
            // A cast, field or invocation has its own type even if it
            // always returns null. Do not strip checks or trust its name.
            return value.isNullLiteralExpr
        }
        return when {
            nullLiteral(choice.thenExpr) -> stock(choice.elseExpr)
            nullLiteral(choice.elseExpr) -> stock(choice.thenExpr)
            else -> stock(choice.thenExpr) && stock(choice.elseExpr)
        }
    }

    // A value passed to a check is never an unbound class reference.
    // Resolve a simple name at the check itself, including declaration order.
    private fun checkedGeneratorApi(
        root: Path, method: MethodDeclaration, origin: SimpleName, receiver: Expression
    ): Boolean {
        if (receiver is ConditionalExpr) return selectedReceiverApi(root, method, origin, receiver)
        if (receiver !is MethodCallExpr) return false
        val sdk = "net.minecraft.data.DataGenerator"
        val source = receiverSource(root, method, receiver)
        if (source === receiver) return typedReceiver(root, method, source, sdk)
        return when (source) {
            is NameExpr -> usesReceiverApi(root, method, origin, source.nameAsString, receiver)
            is ConditionalExpr -> selectedReceiverApi(root, method, origin, source)
            else -> typedReceiver(root, method, source, sdk) || eventGenerator(root, method, source)
        }
    }

    private fun receiverBoundary(parent: Node, child: Node): Boolean =
        parent is MethodDeclaration || parent is TypeDeclaration<*> ||
            (parent is ObjectCreationExpr && parent.anonymousClassBody.orElse(null)?.any { it === child } == true)

    // Follow preceding copies by declaration identity. For an unconsumed
    // getter it also suffices to prove the static API of an outer local.
    // Do not assume two events or the generators they return are identical.
    private fun usesReceiverApi(
        root: Path, method: MethodDeclaration, origin: SimpleName, name: String, site: Node,
        allowChoice: Boolean = true
    ): Boolean {
        val event = method.parameters.singleOrNull()?.name === origin
        val sdk = if (event) "net.minecraftforge.data.event.GatherDataEvent" else "net.minecraft.data.DataGenerator"
        var sought = name
        var child = site
        while (true) {
            val parent = child.parentNode.orElse(null) ?: return false
            if (parent === method) return event && sought == origin.identifier
            if (receiverBoundary(parent, child)) return false
            if (parent is BlockStmt) {
                val at = parent.statements.indexOfFirst { it === child }
                if (at < 0) return false
                for (i in at - 1 downTo 0) {
                    val statement = parent.statements[i] as? ExpressionStmt ?: continue
                    val declaration = statement.expression as? VariableDeclarationExpr ?: continue
                    for (variable in declaration.variables.asReversed()) {
                        if (variable.name === origin && sought == origin.identifier) return true
                        if (variable.nameAsString != sought) continue
                        if (!variable.type.isVarType) {
                            val type = variable.type as? ClassOrInterfaceType ?: return false
                            if (qualifiedReceiver(method, type, sdk) && sameReceiverOwner(method, parent)) return true
                            val owner = type.nameWithScope
                            if (owner != sdk &&
                                (owner != sdk.substringAfterLast('.') || variable.findCompilationUnit().orElse(null)?.imports?.any {
                                    !it.isStatic && !it.isAsterisk && it.nameAsString == sdk
                                } != true)) return false
                            // stableInputs excluded local types and type parameters with
                            // this name. A single SDK import and no inherited member type
                            // prove the explicit receiver's API, not its value or origin.
                            // This only holds a surviving getter; never replace the factory.
                            if (owner == sdk.substringAfterLast('.') && receiverHost(method) != null &&
                                (!event || sameReceiverOwner(method, parent))) return true
                        }
                        var source = variable.initializer.orElse(null) ?: return false
                        while (source.isEnclosedExpr) source = source.asEnclosedExpr().inner
                        if (variable.type.isVarType) source = receiverSource(root, method, source)
                        // Follow copies through one inferred selection, not an
                        // expanding graph of choices. Reacquiring a generator
                        // from an event does not get a second selection budget.
                        if (allowChoice && variable.type.isVarType && source is ConditionalExpr)
                            return selectedReceiverApi(root, method, origin, source)
                        if (variable.type.isVarType && typedReceiver(root, method, source, sdk) &&
                            sameReceiverOwner(method, parent)) return true
                        if (!event && eventGenerator(root, method, source, allowChoice)) return true
                        sought = (source as? NameExpr)?.nameAsString ?: return false
                    }
                }
            }
            child = parent
        }
    }

    // A method-reference identifier is not a SimpleName. It can survive
    // removal of the last PackOutput declaration. Only consider the same
    // gathering method, not a namesake local in another handler.
    fun referencesOutputGetter(
        root: Path, method: MethodDeclaration, generator: NameExpr, importedGenerator: Boolean
    ): Boolean {
        fun nativeOwner(name: String?) = name == "net.minecraft.data.DataGenerator" ||
            (importedGenerator && name == "DataGenerator")

        return method.findAll(MethodReferenceExpr::class.java).any { ref ->
            if (ref.identifier != "getPackOutput" ||
                ref.findAncestor(MethodDeclaration::class.java).orElse(null) !== method) return@any false
            var receiver: Expression = ref.scope
            while (receiver.isEnclosedExpr) receiver = receiver.asEnclosedExpr().inner
            if (eventGenerator(root, method, receiver)) return@any true
            // A cast selects the receiver type, even if its operand would
            // have a different member. Never peel a cast to an unrelated type.
            if (receiver.isCastExpr)
                return@any nativeOwner((receiver.asCastExpr().type as? ClassOrInterfaceType)?.nameWithScope)
            val name = when (val scope = receiver) {
                is NameExpr -> scope.nameAsString
                is TypeExpr -> (scope.type as? ClassOrInterfaceType)?.nameWithScope
                else -> null
            }
            if (name == generator.nameAsString || nativeOwner(name)) return@any true
            val declaration = method.findAll(VariableDeclarator::class.java)
                .singleOrNull { it.nameAsString == generator.nameAsString } ?: return@any false
            if (name == null) checkedGeneratorApi(root, method, declaration.name, receiver)
            else usesReceiverApi(root, method, declaration.name, name, ref)
        }
    }

    // The typed launcher may use PackOutput exactly once and still read the
    // source-only getter elsewhere. Exempt the initializer by node identity,
    // never a second, structurally equal call. The caller has proved the
    // generator's single SDK import and its stable top-level declaration.
    fun extraOutputInvocation(
        root: Path, method: MethodDeclaration, generator: VariableDeclarator, output: VariableDeclarator,
        // A server writer may supply the exact declaration block selected by its shape proof.
        body: BlockStmt? = method.body.orElse(null)
    ): Boolean {
        val init = output.initializer.orElse(null) ?: return true
        if (body == null) return true
        val declaration = generator.findAncestor(ExpressionStmt::class.java).orElse(null)
        val start = body.statements.indexOfFirst { it === declaration }
        if (start < 0) return true
        return method.findAll(MethodCallExpr::class.java).any { call ->
            if (call === init || call.nameAsString != "getPackOutput" || call.arguments.isNotEmpty()) return@any false
            var receiver = call.scope.orElse(null) ?: return@any false
            while (receiver.isEnclosedExpr) receiver = receiver.asEnclosedExpr().inner
            if (eventGenerator(root, method, receiver) || checkedGeneratorApi(root, method, generator.name, receiver))
                return@any true
            val cast = (receiver as? CastExpr)?.type as? ClassOrInterfaceType
            val sdkCast = cast?.nameWithScope == "DataGenerator" || cast?.nameWithScope == "net.minecraft.data.DataGenerator"
            if (!sdkCast) {
                if (receiver !is NameExpr) return@any false
                if (receiver.nameAsString != generator.nameAsString)
                    return@any usesReceiverApi(root, method, generator.name, receiver.nameAsString, call)
            }

            var child: Node = call
            while (true) {
                val parent = child.parentNode.orElse(null) ?: return@any false
                if (parent === body) break
                if (parent is MethodDeclaration || parent is TypeDeclaration<*> ||
                    (parent is ObjectCreationExpr && parent.anonymousClassBody.orElse(null)?.any { it === child } == true))
                    return@any false
                child = parent
            }
            // A plain name before this local can denote a field instead.
            sdkCast || body.statements.indexOfFirst { it === child } > start
        }
    }

    // Count exact nodes, not spellings: a receiver in a method reference
    // is a read even when the parser represents it as a type.
    fun onlyInferredReads(unit: CompilationUnit, output: VariableDeclarator, arguments: List<NameExpr>): Boolean {
        return output.type.isVarType && onlyTagOutputReads(unit, output, arguments)
    }

    fun onlyTagOutputReads(unit: CompilationUnit, output: VariableDeclarator, arguments: List<NameExpr>): Boolean {
        if ((!output.type.isVarType && output.typeAsString != "PackOutput") || arguments.isEmpty()) return false
        val names = unit.findAll(SimpleName::class.java)
        val occurrences = names.filter { it.identifier == output.nameAsString }
        val allowed = listOf(output.name) + arguments.map { it.name }
        return names.count { it.identifier == "getPackOutput" } == 1 &&
            occurrences.size == allowed.size && occurrences.all { node -> allowed.any { it === node } }
    }

    // Opt in only for a native constructor with an actual ExistingFileHelper.
    // Each planner must separately close its SDK owners and every inferred read.
    fun stableInferredModel(
        method: MethodDeclaration, use: ObjectCreationExpr, generator: VariableDeclarator?,
        output: VariableDeclarator?, helper: VariableDeclarator?
    ): Boolean = output?.type?.isVarType == true && stableInputs(method, use, generator, output, arrayOf(helper))

    // The tag constructor additionally captures a lookup future. Prove both
    // companion declarations instead of reusing the helper-only contract.
    fun stableInferredTags(
        method: MethodDeclaration, use: ObjectCreationExpr, generator: VariableDeclarator?,
        output: VariableDeclarator?, lookup: VariableDeclarator?, helper: VariableDeclarator?
    ): Boolean = use.arguments.size == 3 && output?.type?.isVarType == true &&
        stableInputs(method, use, generator, output, arrayOf(lookup, helper))

    // LanguageProvider takes just the output. Keep the helper proof mandatory
    // for the model constructors rather than treating an absent helper as safe.
    fun stableInferredLanguage(
        method: MethodDeclaration, use: ObjectCreationExpr, generator: VariableDeclarator?, output: VariableDeclarator?
    ): Boolean = use.arguments.size == 1 && output?.type?.isVarType == true &&
        stableInputs(method, use, generator, output, emptyArray())

    // A metadata provider can also take a typed output from an inferred
    // event generator. Keep that combination opt-in, not part of stable().
    fun stableMetadataFactory(
        method: MethodDeclaration, use: ObjectCreationExpr, generator: VariableDeclarator, output: VariableDeclarator
    ): Boolean = use.type.asString() == "PackMetadataGenerator" && use.arguments.size == 1 &&
        output.typeAsString == "PackOutput" && generator.type.isVarType &&
        stableInputs(method, use, generator, output, emptyArray(), metadataFactory = true)

    // Keep declarations in their real arm. Never flatten a gated getter into the method body.
    fun stableSingleOutputArm(
        method: MethodDeclaration, use: ObjectCreationExpr, generator: VariableDeclarator?,
        output: VariableDeclarator?, arm: BlockStmt
    ): Boolean = use.arguments.size == 1 && arm === wholeSingleOutputArm(method, use) &&
        stableInputs(method, use, generator, output, emptyArray(), arm)

    fun stableTagArm(
        method: MethodDeclaration, use: ObjectCreationExpr, generator: VariableDeclarator?,
        output: VariableDeclarator?, lookup: VariableDeclarator?, helper: VariableDeclarator?, pair: Boolean
    ): Boolean = use.arguments.size == 3 && (output?.typeAsString == "PackOutput" || output?.type?.isVarType == true) &&
        stableInputs(method, use, generator, output, arrayOf(lookup, helper), wholeTagArm(method, use, pair))

    private fun stableInputs(
        method: MethodDeclaration, use: Node, generator: VariableDeclarator?, output: VariableDeclarator?,
        companions: Array<out VariableDeclarator?>, body: BlockStmt? = method.body.orElse(null),
        metadataFactory: Boolean = false
    ): Boolean {
        if (body == null) return false
        val event = method.parameters.singleOrNull()?.takeIf { it.typeAsString == "GatherDataEvent" } ?: return false
        if (generator == null || output == null || companions.any { it == null }) return false
        val inferredGenerator = (output.type.isVarType || metadataFactory) && generator.type.isVarType
        if ((!inferredGenerator && generator.typeAsString != "DataGenerator") ||
            generator.initializer.orElse(null)?.toString() != event.nameAsString + ".getGenerator()" ||
            output.initializer.orElse(null)?.toString() != generator.nameAsString + ".getPackOutput()") return false
        val unit = method.findCompilationUnit().orElse(null) ?: return false
        val owners = setOf("DataGenerator", "PackOutput", "GatherDataEvent", "ExistingFileHelper", "HolderLookup")
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in owners } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in owners } ||
            "\\u" in (method.tokenRange.orElse(null)?.toString() ?: return false)) return false

        // Compare node identity, not JavaParser structural equality (two equal statements
        // need not be in the same scope). Every declaration must be directly in
        // the selected block; the registration may be inside a branch of it.
        fun declarationIndex(v: VariableDeclarator): Int {
            val expression = v.parentNode.orElse(null) as? VariableDeclarationExpr ?: return -1
            if (expression.variables.singleOrNull() !== v) return -1
            val statement = expression.parentNode.orElse(null) as? ExpressionStmt ?: return -1
            return body.statements.indexOfFirst { it === statement }
        }
        var top = use
        while (top.parentNode.orElse(null) !== body) {
            if (top is LambdaExpr || top is TypeDeclaration<*> || top is MethodDeclaration ||
                (top is ObjectCreationExpr && top.anonymousClassBody.isPresent)) return false
            top = top.parentNode.orElse(null) ?: return false
        }
        val at = body.statements.indexOfFirst { it === top }
        val genAt = declarationIndex(generator)
        val outAt = declarationIndex(output)
        if (genAt < 0 || outAt <= genAt || outAt >= at ||
            companions.filterNotNull().any { declarationIndex(it) !in 0 until at }) return false

        val inputs = listOf(generator, output) + companions.filterNotNull()
        val names = inputs.map { it.nameAsString }.toSet() + event.nameAsString
        if (names.size != inputs.size + 1) return false
        val declarations = method.findAll(VariableDeclarator::class.java)
        if (inputs.any { v -> declarations.singleOrNull { it.nameAsString == v.nameAsString } !== v }) return false
        return method.findAll(AssignExpr::class.java).none {
            var target: Expression = it.target
            while (target.isEnclosedExpr) target = target.asEnclosedExpr().inner
            target is NameExpr && target.nameAsString in names
        }
    }
}
