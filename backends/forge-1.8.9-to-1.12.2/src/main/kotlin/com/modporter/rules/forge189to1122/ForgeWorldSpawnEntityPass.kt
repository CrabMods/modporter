package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Recognize the existing stock formal-receiver scope, without replacing its unproved virtual dispatch. */
internal class ForgeWorldSpawnEntityPass : Pass {
    override val name = "Forge World spawnEntity signature"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = run(projectDir)
    override fun apply(projectDir: Path): PassResult = run(projectDir)

    private data class Source(val file: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val lines = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun offset(range: Range): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != old.length) return null
            val start = lines.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(old, it) }
        }
    }
    private fun run(project: Path): PassResult {
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val held = mutableListOf<RuleRefusal>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        try {
            Files.walk(project).use { stream ->
                stream.filter { p ->
                    Files.isRegularFile(p, NOFOLLOW_LINKS) && p.fileName.toString().endsWith(".java") &&
                        project.relativize(p).none { it.toString() in ignored }
                }.sorted().forEach { p ->
                    val text = Files.readString(p)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(p, text, unit)
                    else skipped += "Unparsed Java prevents safe World method binding: $p"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)
        val packageTypes = sources.groupBy { it.pkg }.mapValues { (_, group) ->
            group.flatMap { s -> s.unit.types.map { it.nameAsString } }.toSet()
        }
        if ("World" in packageTypes["net.minecraft.world"].orEmpty()) return PassResult(name, emptyList(),
            skipped = listOf("Project declares a competing native World owner"))
        // Scope is call-site only. Do not alter possible user-owned override dispatch independently.
        if (sources.any { s -> s.unit.findAll(MethodDeclaration::class.java).any {
                it.nameAsString in setOf(old, target) && it.parameters.size == 1
            } }) return PassResult(name, emptyList(),
            skipped = listOf("Project declares a possible legacy or target World spawn override; kept source unchanged"))

        for (source in sources) {
            val unit = source.unit
            val shadowed = packageTypes.getValue(source.pkg) +
                unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                unit.findAll(TypeParameter::class.java).map { it.nameAsString }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != old || call.arguments.size != 1 || call.typeArguments.isPresent) continue
                val receiver = call.scope.orElse(null) as? NameExpr ?: continue
                val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                val host = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                if (host.parentNode.orElse(null) !== unit ||
                    call.findAncestor(TypeDeclaration::class.java).orElse(null) !== host ||
                    generateSequence<Node>(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) continue
                val name = receiver.nameAsString
                val parameter = method.parameters.singleOrNull { it.nameAsString == name } ?: continue
                if (parameter.isVarArgs || !parameter.type.isClassOrInterfaceType ||
                    method.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
                    method.findAll(Parameter::class.java).any { it !== parameter && it.nameAsString == name } ||
                    method.findAll(NameExpr::class.java).any { it.nameAsString == name && isAssigned(it) }) continue
                val type = parameter.type.asClassOrInterfaceType()
                if (type.typeArguments.isPresent || !exactWorld(type.nameWithScope, unit, shadowed)) continue

                val range = call.name.range.orElse(null) ?: continue
                if (source.offset(range) == null) continue
                held += RuleRefusal(ruleId, source.file, range.begin.line,
                    "Legacy World.spawnEntityInWorld was kept: target WorldServer.spawnEntity can reject removed or " +
                        "duplicate-UUID entities before the Forge join event; open World dispatch needs a behavior-preserving migration")
            }
        }
        return PassResult(name, emptyList(), refusals = held, registeredRuleIds = setOf(ruleId))
    }

    private fun isAssigned(node: NameExpr): Boolean {
        var expression: Node = node
        var parent = node.parentNode.orElse(null)
        while (parent is EnclosedExpr) {
            expression = parent
            parent = expression.parentNode.orElse(null)
        }
        return parent is AssignExpr && parent.target === expression
    }

    private fun exactWorld(name: String, unit: CompilationUnit, shadowed: Set<String>): Boolean {
        if (name == owner) return "net" !in shadowed && unit.imports.none { !it.isAsterisk && it.name.identifier == "net" }
        if (name != "World" || name in shadowed) return false
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == name }
        return imports.size == 1 && imports.single().nameAsString == owner
    }

    private companion object {
        const val ruleId = "forge189-world-spawn-entity"
        const val owner = "net.minecraft.world.World"
        const val old = "spawnEntityInWorld"
        const val target = "spawnEntity"
        val ignored = setOf(".git", ".gradle", "build")
    }
}
