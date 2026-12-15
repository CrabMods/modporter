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
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypeExpr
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
    fun defaultLauncher(root: Path): Boolean {
        val build = root.resolve("build.gradle")
        if (!Files.isRegularFile(build, NOFOLLOW_LINKS) || Files.exists(root.resolve("build.gradle.kts"), NOFOLLOW_LINKS) ||
            !Forge1192GroovyLayout.singleProject(root) || !Forge1192JavaSources.closedRoot(root)) return false
        val layout = try {
            Forge1192GroovyLayout.validated(Files.readString(build), 0)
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
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr, sdk: Set<String>
    ): Boolean = closedInferredLauncher(root, provider, launcher, creation, sdk, allowServerGate = false)

    fun closedInferredTagLauncher(
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr, sdk: Set<String>
    ): Boolean = closedInferredLauncher(root, provider, launcher, creation, sdk, allowServerGate = true)

    // Preserve the original call and construction under the very same guard.
    // This must be the immediate then statement, not a nested or delayed use.
    private fun serverGate(
        method: MethodDeclaration, statement: ExpressionStmt, call: MethodCallExpr
    ): Boolean {
        val body = method.body.orElse(null) ?: return false
        val event = method.parameters.singleOrNull()?.takeIf { it.typeAsString == "GatherDataEvent" } ?: return false
        val arm = (statement.parentNode.orElse(null) as? BlockStmt)?.takeIf {
            it.statements.singleOrNull() === statement
        } ?: statement
        val branch = arm.parentNode.orElse(null) as? IfStmt ?: return false
        val gate = branch.condition as? MethodCallExpr ?: return false
        val flag = call.arguments.firstOrNull() ?: return false
        return branch.parentNode.orElse(null) === body && branch.thenStmt === arm && !branch.elseStmt.isPresent &&
            gate.nameAsString == "includeServer" && gate.arguments.isEmpty() && !gate.typeArguments.isPresent &&
            (gate.scope.orElse(null) as? NameExpr)?.nameAsString == event.nameAsString &&
            flag.isBooleanLiteralExpr && flag.asBooleanLiteralExpr().value
    }

    private fun closedInferredLauncher(
        root: Path, provider: CompilationUnit, launcher: CompilationUnit, creation: ObjectCreationExpr,
        sdk: Set<String>, allowServerGate: Boolean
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
        if (call.typeArguments.isPresent || owner.methods.none {
                it.isStatic && it.parameters.singleOrNull()?.isVarArgs == false &&
                    (it.body.orElse(null) === body || allowServerGate && serverGate(it, statement, call))
            }) return false
        val reserved = sdk.map { it.substringAfterLast('.') }.toSet()
        if (writer.nameAsString in reserved || owner.nameAsString in reserved) return false
        for (unit in listOf(provider, launcher)) {
            if (unit.findAll(TypeDeclaration::class.java).size != 1 ||
                unit.findAll(TypeParameter::class.java).isNotEmpty() ||
                unit.imports.any { it.isAsterisk || it.isStatic || it.name.identifier == writer.nameAsString ||
                    it.name.identifier in reserved && it.nameAsString !in sdk }) return false
        }
        if (launcher.imports.any { it.nameAsString == "net.minecraft.data.PackOutput" } ||
            launcher.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "PackOutput" }) return false
        return defaultLauncher(root) &&
            Forge1192NativeOwnerCensus.conflict(root, sdk, closedJavaTree = true) == null
    }

    // A method-reference identifier is not a SimpleName. It can survive
    // removal of the last PackOutput declaration. Only consider the same
    // gathering method, not a namesake local in another handler.
    fun referencesOutputGetter(method: MethodDeclaration, generator: NameExpr, importedGenerator: Boolean): Boolean {
        fun nativeOwner(name: String?) = name == "net.minecraft.data.DataGenerator" ||
            (importedGenerator && name == "DataGenerator")

        return method.findAll(MethodReferenceExpr::class.java).any { ref ->
            if (ref.identifier != "getPackOutput" ||
                ref.findAncestor(MethodDeclaration::class.java).orElse(null) !== method) return@any false
            var receiver: Expression = ref.scope
            while (receiver.isEnclosedExpr) receiver = receiver.asEnclosedExpr().inner
            // A cast selects the receiver type, even if its operand would
            // have a different member. Never peel a cast to an unrelated type.
            if (receiver.isCastExpr)
                return@any nativeOwner((receiver.asCastExpr().type as? ClassOrInterfaceType)?.nameWithScope)
            val name = when (val scope = receiver) {
                is NameExpr -> scope.nameAsString
                is TypeExpr -> (scope.type as? ClassOrInterfaceType)?.nameWithScope
                else -> null
            }
            name == generator.nameAsString || nativeOwner(name)
        }
    }

    // The typed launcher may use PackOutput exactly once and still read the
    // source-only getter elsewhere. Exempt the initializer by node identity,
    // never a second, structurally equal call. The caller has proved the
    // generator's single SDK import and its stable top-level declaration.
    fun extraOutputInvocation(
        method: MethodDeclaration, generator: VariableDeclarator, output: VariableDeclarator
    ): Boolean {
        val init = output.initializer.orElse(null) ?: return true
        val body = method.body.orElse(null) ?: return true
        val declaration = generator.findAncestor(ExpressionStmt::class.java).orElse(null)
        val start = body.statements.indexOfFirst { it === declaration }
        if (start < 0) return true
        return method.findAll(MethodCallExpr::class.java).any { call ->
            if (call === init || call.nameAsString != "getPackOutput" || call.arguments.isNotEmpty()) return@any false
            var receiver = call.scope.orElse(null) ?: return@any false
            while (receiver.isEnclosedExpr) receiver = receiver.asEnclosedExpr().inner
            val cast = (receiver as? CastExpr)?.type as? ClassOrInterfaceType
            val sdkCast = cast?.nameWithScope == "DataGenerator" || cast?.nameWithScope == "net.minecraft.data.DataGenerator"
            if (!sdkCast && (receiver !is NameExpr || receiver.nameAsString != generator.nameAsString)) return@any false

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
        if (!output.type.isVarType || arguments.isEmpty()) return false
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

    private fun stableInputs(
        method: MethodDeclaration, use: Node, generator: VariableDeclarator?, output: VariableDeclarator?,
        companions: Array<out VariableDeclarator?>
    ): Boolean {
        val body = method.body.orElse(null) ?: return false
        val event = method.parameters.singleOrNull()?.takeIf { it.typeAsString == "GatherDataEvent" } ?: return false
        if (generator == null || output == null || companions.any { it == null }) return false
        val inferredGenerator = output.type.isVarType && generator.type.isVarType
        if ((!inferredGenerator && generator.typeAsString != "DataGenerator") ||
            generator.initializer.orElse(null)?.toString() != event.nameAsString + ".getGenerator()" ||
            output.initializer.orElse(null)?.toString() != generator.nameAsString + ".getPackOutput()") return false
        val unit = method.findCompilationUnit().orElse(null) ?: return false
        val owners = setOf("DataGenerator", "PackOutput", "GatherDataEvent", "ExistingFileHelper", "HolderLookup")
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in owners } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in owners } ||
            "\\u" in (method.tokenRange.orElse(null)?.toString() ?: return false)) return false

        // Compare node identity, not JavaParser structural equality (two equal statements
        // need not be in the same scope). A branch may wrap the use, never a declaration.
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
