package com.modporter.rules.backport

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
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

    // Opt-in only. Other providers still require a declared PackOutput. The model
    // planner additionally closes the SDK owners and the single inferred reader.
    fun stableInferredModel(
        method: MethodDeclaration, use: ObjectCreationExpr, generator: VariableDeclarator?,
        output: VariableDeclarator?, helper: VariableDeclarator?
    ): Boolean = output?.type?.isVarType == true && stableInputs(method, use, generator, output, arrayOf(helper))

    private fun stableInputs(
        method: MethodDeclaration, use: Node, generator: VariableDeclarator?, output: VariableDeclarator?,
        companions: Array<out VariableDeclarator?>
    ): Boolean {
        val body = method.body.orElse(null) ?: return false
        val event = method.parameters.singleOrNull()?.takeIf { it.typeAsString == "GatherDataEvent" } ?: return false
        if (generator == null || output == null || companions.any { it == null }) return false
        if (generator.typeAsString != "DataGenerator" ||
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
