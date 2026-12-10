package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Port exact Java Identifier type/owners, not similarly named user types or string literals. */
internal class BackportIdentifierPass : Pass {
    override val name = "Backport net.minecraft.resources.Identifier"
    override val order = 5
    override val migratesBuildRoot = true
    private val pkg = "net.minecraft.resources"
    private val old = "$pkg.Identifier"
    private val replacement = "$pkg.ResourceLocation"
    private val parser = JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val edits = mutableListOf<Triple<Path, String, String>>()
        val errors = mutableListOf<String>()
        Files.walk(project).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".java") }.sorted().forEach { file ->
                val parts = project.relativize(file).map { it.toString() }
                val src = parts.indices.firstOrNull { parts[it] == "src" && parts.getOrNull(it + 2) == "java" }
                if (src == null || parts.take(src).any { it in setOf(".git", ".gradle", "build", "out", "run") }) return@forEach
                try {
                    require(!Files.isSymbolicLink(file)) { "Linked Java input" }
                    val before = file.readText()
                    if (pkg !in before || "Identifier" !in before) return@forEach
                    val result = parser.parse(before)
                    require(result.isSuccessful) { "Java parser could not certify the source shape: ${result.problems}" }
                    val unit = result.result.orElseThrow()
                    val direct = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == old }
                    val wildcard = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == pkg }
                    val allTypes = unit.findAll(ClassOrInterfaceType::class.java)
                    val allCalls = unit.findAll(MethodCallExpr::class.java)
                    val allFields = unit.findAll(FieldAccessExpr::class.java)
                    val allRefs = unit.findAll(MethodReferenceExpr::class.java)
                    if (wildcard && direct == null) require(allTypes.none { it.nameWithScope == "Identifier" } &&
                        allCalls.none { it.scope.map { s -> s.toString() == "Identifier" }.orElse(false) } &&
                        allFields.none { it.scope.toString() == "Identifier" } && allRefs.none { it.scope.toString() == "Identifier" }) {
                        "Wildcard Identifier binding requires the resolved source classpath"
                    }
                    val nameCollision = unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf("Identifier", "ResourceLocation") } ||
                        unit.findAll(TypeParameter::class.java).any { it.nameAsString in setOf("Identifier", "ResourceLocation") } ||
                        unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "ResourceLocation" && it.nameAsString != replacement }
                    if (direct != null) require(!nameCollision) { "Conflicting Identifier/ResourceLocation type binding" }
                    val valueShadow = direct != null && unit.findAll(SimpleName::class.java).any {
                        it.asString() in setOf("Identifier", "ResourceLocation") && it.parentNode.orElse(null).let { p ->
                            p is com.github.javaparser.ast.body.VariableDeclarator || p is com.github.javaparser.ast.body.Parameter ||
                                p is com.github.javaparser.ast.body.EnumConstantDeclaration
                        }
                    }
                    val lineStarts = mutableListOf(0)
                    // Keep original CRLF and infer offsets in UTF-16 code units as the Java reader does.
                    for (i in before.indices) if (before[i] == '\n' ||
                        (before[i] == '\r' && before.getOrNull(i + 1) != '\n')) lineStarts += i + 1
                    val offsets = sortedSetOf<Int>()
                    fun appendIdentifierToken(node: Node) {
                        val end = node.range.orElseThrow().end
                        val finish = lineStarts[end.line - 1] + end.column
                        val start = finish - "Identifier".length
                        require(start >= 0 && finish <= before.length && before.substring(start, finish) == "Identifier") {
                            "Identifier token did not match its source position"
                        }
                        offsets += start
                    }
                    fun recordOwner(expr: Expression) {
                        when (expr.toString()) {
                            old -> appendIdentifierToken(expr)
                            "Identifier" -> if (direct != null) {
                                require(!valueShadow) { "Identifier/ResourceLocation can be value names" }
                                appendIdentifierToken(expr)
                            }
                        }
                    }
                    for (type in allTypes) if (type.nameWithScope == old || (direct != null && type.nameWithScope == "Identifier")) appendIdentifierToken(type.name)
                    for (call in allCalls) call.scope.orElse(null)?.let(::recordOwner)
                    for (field in allFields) recordOwner(field.scope)
                    for (ref in allRefs) recordOwner(ref.scope)
                    direct?.name?.let(::appendIdentifierToken)
                    for (declaration in unit.imports.filter { it.isStatic }) {
                        var at: Name? = declaration.name
                        while (at != null) {
                            if (at.asString() == old) { appendIdentifierToken(at); break }
                            at = at.qualifier.orElse(null)
                        }
                    }
                    val after = StringBuilder(before).also { b ->
                        for (offset in offsets.reversed()) b.replace(offset, offset + "Identifier".length, "ResourceLocation")
                    }.toString()
                    if (before != after) edits += Triple(file, before, after)
                } catch (err: RuntimeException) { errors += "${project.relativize(file)}: ${err.message}" }
            }
        }
        if (apply && errors.isEmpty()) edits.forEach { (file, _, after) -> file.writeText(after) }
        return PassResult(name, edits.map { (file, before, after) -> Change(file, 1, name, before, after, Confidence.HIGH, "backport-identifier") }, errors)
    }
}
