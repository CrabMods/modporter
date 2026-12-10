package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.io.path.*

/**
 * Annotation types that 1.21.1 declared and 26.1.2 removed, used only as annotations: the JSR-305 nullness defaults
 * `net.minecraft.MethodsReturnNonnullByDefault` and `net.minecraft.FieldsAreNonnullByDefault` (26.1.2 vanilla packages
 * use JSpecify `@NullMarked` instead). In 1.21.1 each is `@Nonnull @TypeQualifierDefault({ElementType.METHOD|FIELD})
 * @Retention(RUNTIME) public @interface X {}` without members (NeoForm 1.21.1-20240808.144430 sources,
 * net/minecraft/MethodsReturnNonnullByDefault.java and FieldsAreNonnullByDefault.java); minecraft-patched-26.1.2.126.jar
 * has neither class, and `target-members-26.1.2.tsv.gz` has no record for them (an annotation type always records its
 * `java.lang.annotation.Annotation` supertype).
 *
 * The port generates the same declaration (same meta-annotations, retention and empty body) in the project's generated
 * package and points every annotation use and its single-type import at it, so nullness tools read the same default
 * and the runtime annotation stays present. Any other kind of reference to a removed type (class literal, type use)
 * fails closed.
 */
class Neo2612RemovedAnnotationsPass : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 removed annotation types"
    override val order = 1
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private class Removed(val type: String, val target: String) {
        val simple get() = type.substringAfterLast('.')
        val pkg get() = type.substringBeforeLast('.')
    }

    private val removed = listOf(Removed("net.minecraft.MethodsReturnNonnullByDefault", "METHOD"), Removed("net.minecraft.FieldsAreNonnullByDefault", "FIELD"))

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val roots = Neo2612SourceSets.conventionalJavaRoots(project)
        val files = roots.flatMap { Neo2612SourceSets.javaFiles(it) }
        val errors = mutableListOf<String>()
        val changes = mutableListOf<Change>()
        val edits = linkedMapOf<Path, String>()
        val used = linkedSetOf<Removed>()
        // Same-package types shadow an on-demand import (JLS 6.4.1), from any source root.
        val declared = files.map { file -> roots.first { file.startsWith(it) }.relativize(file).toString().replace('\\', '/').removeSuffix(".java") }.toSet()
        for (file in files) {
            val text = file.readText()
            if (removed.none { text.contains(it.simple) }) continue
            val unit = parser.parse(text).result.orElse(null) ?: continue
            val replacements = mutableListOf<Pair<Node, String>>()
            for (type in removed) {
                val generatedName = "@GENERATED@." + type.simple
                fun resolves(name: String): Boolean = when {
                    name == type.type -> true
                    name != type.simple -> false
                    else -> resolvesSimple(unit, type, declared)
                }
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == type.type }.forEach { replacements += it.name to generatedName }
                unit.findAll(AnnotationExpr::class.java).filter { resolves(it.nameAsString) }.forEach { annotation ->
                    // An annotation named through its single-type import keeps its simple name; the import changes.
                    if (annotation.nameAsString == type.type || unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == type.type }) {
                        replacements += annotation.name to generatedName
                    }
                }
                unit.findAll(ClassOrInterfaceType::class.java).filter { resolves(it.nameWithScope) }.forEach { reference ->
                    errors += "$file:${reference.range.map { it.begin.line }.orElse(0)}: ${type.type} was removed in 26.1.2 and is used as a type " +
                        "(`${reference.parentNode.map { it.toString() }.orElse(reference.toString())}`); only annotation uses are transported"
                }
                if (replacements.any { it.second == generatedName }) used += type
            }
            if (replacements.isEmpty()) continue
            edits[file] = splice(text, replacements)
        }
        if (used.isEmpty()) return PassResult(name, emptyList(), errors)
        val notes = mutableListOf<ReportNote>()
        try {
            val absent = absentFromTarget(used.map { it.type })
            require(absent.size == used.size) { "26.1.2 declares ${used.map { it.type } - absent.toSet()}; the removal table is stale" }
            val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "No mod id or root project name names the generated support package" }
            val pkg = "com.modporter.generated.$owner.v2612.annotations"
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyNullnessDefault.java.template")).use { it.readBytes().decodeToString() }
            for (type in used) {
                val generated = project.resolve("src/main/java/${pkg.replace('.', '/')}/${type.simple}.java")
                val content = template.replace("@PACKAGE@", pkg).replace("@TYPE@", type.type).replace("@TARGET@", type.target).replace("@NAME@", type.simple)
                require(!generated.exists() || generated.readText() == content) { "$generated exists with other content" }
                if (!generated.exists()) {
                    edits[generated] = content
                    changes += Change(generated, 1, "Generate the 1.21.1 nullness default ${type.type} removed in 26.1.2", "", content, Confidence.HIGH, "neo2612-removed-annotation-type")
                }
                notes += ReportNote("Removed annotation types", "${type.type} (1.21.1: @Nonnull @TypeQualifierDefault(ElementType.${type.target}) @Retention(RUNTIME), " +
                    "no members; absent from 26.1.2) -> $pkg.${type.simple} with the same declaration; annotation uses and imports retargeted")
            }
            for ((file, text) in edits.toList()) {
                if (!text.contains("@GENERATED@")) continue
                val after = text.replace("@GENERATED@", pkg)
                edits[file] = after
                changes += Change(file, 1, "Retarget uses of nullness defaults removed in 26.1.2 to their generated 1.21.1 declarations", file.readText(), after,
                    Confidence.HIGH, "neo2612-removed-annotation-type")
            }
        } catch (failure: Exception) {
            errors += "Cannot transport removed annotation types: ${failure.message}"
        }
        if (errors.isNotEmpty()) return PassResult(name, emptyList(), errors)
        if (write) edits.forEach { (path, text) -> path.parent.createDirectories(); path.writeText(text) }
        return PassResult(name, changes, notes = notes)
    }

    /** Java's simple type name resolution for [type] in [unit] (JLS 6.4.1, 7.5): single-type import, then own package and unit, then on-demand. */
    private fun resolvesSimple(unit: CompilationUnit, type: Removed, declared: Set<String>): Boolean {
        val single = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == type.simple }
        if (single.isNotEmpty()) return single.any { it.nameAsString == type.type }
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == type.simple }) return false
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        if (pkg == type.pkg) return true
        if ((if (pkg.isEmpty()) type.simple else "${pkg.replace('.', '/')}/${type.simple}") in declared) return false
        return unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == type.pkg }
    }

    /** Replaces each node's source range in [text] (JavaParser lines and 1-based columns, a tab counting one column). */
    private fun splice(text: String, replacements: List<Pair<Node, String>>): String {
        val lineStarts = mutableListOf(0)
        text.forEachIndexed { index, c -> if (c == '\n') lineStarts += index + 1 }
        fun offset(line: Int, column: Int) = lineStarts[line - 1] + column - 1
        val builder = StringBuilder(text)
        replacements.distinctBy { System.identityHashCode(it.first) }.map { (node, value) ->
            val range = node.range.orElseThrow()
            Triple(offset(range.begin.line, range.begin.column), offset(range.end.line, range.end.column) + 1, value)
        }.sortedByDescending { it.first }.forEach { (start, end, value) -> builder.replace(start, end, value) }
        return builder.toString()
    }

    /** The [types] without any record in `target-members-26.1.2.tsv.gz`. */
    private fun absentFromTarget(types: List<String>): List<String> {
        val present = mutableSetOf<String>()
        GZIPInputStream(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/target-members-26.1.2.tsv.gz"))).bufferedReader().useLines { lines ->
            lines.filter { !it.startsWith("#") }.forEach { line ->
                val owner = line.split('\t').getOrNull(1) ?: return@forEach
                if (owner in types) present += owner
            }
        }
        return types.filter { it !in present }
    }
}
