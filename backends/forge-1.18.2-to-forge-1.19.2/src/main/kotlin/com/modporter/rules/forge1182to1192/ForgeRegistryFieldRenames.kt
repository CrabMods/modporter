package com.modporter.rules.forge1182to1192

import com.github.javaparser.ast.Node
import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Renamed typed handles for the same Forge registry keys. */
internal class ForgeRegistryFieldRenames(private val supported: Set<String>? = null) : Pass {
    override val name = "Forge registry handle renames"
    override val order = 13
    private val registry = "net.minecraftforge.registries.ForgeRegistries"
    private val renames = mapOf("ENTITIES" to "ENTITY_TYPES", "BLOCK_ENTITIES" to "BLOCK_ENTITY_TYPES")
        .filterKeys { supported == null || it in supported }

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parents = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = parents.last()
        if (parents.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val edits = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (registry !in text || renames.keys.none { it in text }) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    skipped += "${project.relativize(file)}: invalid or unsupported Java"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                val imports = unit.imports.filter { !it.isAsterisk && it.name.identifier == "ForgeRegistries" }
                if (imports.singleOrNull()?.let { !it.isStatic && it.nameAsString == registry } != true) continue
                if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == "ForgeRegistries" } ||
                    unit.findAll(TypeParameter::class.java).any { it.nameAsString == "ForgeRegistries" } ||
                    unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == "ForgeRegistries" } ||
                    unit.findAll(Parameter::class.java).any { it.nameAsString == "ForgeRegistries" }) {
                    skipped += "${project.relativize(file)}: ForgeRegistries is locally shadowed"
                    continue
                }
                val changes = mutableListOf<Triple<Int, Int, String>>()
                for (field in unit.findAll(FieldAccessExpr::class.java)) {
                    val receiver = field.scope as? NameExpr ?: continue
                    if (receiver.nameAsString != "ForgeRegistries") continue
                    val previous = field.nameAsString
                    val next = renames[previous] ?: continue
                    // A member type/value inherited from a superclass/interface wins over a
                    // single-type import. The no-SDK fallback cannot prove that lookup.
                    if (hasUnprovedInheritedQualifier(field)) {
                        skipped += "${project.relativize(file)}:${field.begin.orElseThrow().line}: " +
                            "ForgeRegistries may resolve to an inherited member; attributed registry evidence is required"
                        continue
                    }
                    val start = field.name.begin.orElseThrow()
                    var lineStart = 0
                    repeat(start.line - 1) { lineStart = text.indexOf('\n', lineStart) + 1 }
                    val absolute = lineStart + start.column - 1
                    if (!text.startsWith(previous, absolute)) continue
                    changes += Triple(absolute, absolute + previous.length, next)
                    edits += Change(file, start.line, "Rename the handle for the same typed Forge registry",
                        previous, next, Confidence.HIGH, "forge-typed-registry-handle-rename")
                }
                if (apply && changes.isNotEmpty()) Files.writeString(file, changes.sortedByDescending { it.first }.fold(text) {
                    source, (from, until, next) -> source.replaceRange(from, until, next)
                })
            }
        }
        return PassResult(name, edits, skipped = skipped)
    }

}

/** An inherited value/type may shadow a qualified name used in expression position. */
internal fun hasUnprovedInheritedQualifier(site: Node): Boolean {
    var enclosing: Node? = site.parentNode.orElse(null)
    while (enclosing != null) {
        when (enclosing) {
            is ClassOrInterfaceDeclaration ->
                if (enclosing.extendedTypes.isNotEmpty() || enclosing.implementedTypes.isNotEmpty()) return true
            is EnumDeclaration -> if (enclosing.implementedTypes.isNotEmpty()) return true
            is RecordDeclaration -> if (enclosing.implementedTypes.isNotEmpty()) return true
            is ObjectCreationExpr -> if (enclosing.anonymousClassBody.isPresent) return true
            is EnumConstantDeclaration -> if (enclosing.classBody.isNotEmpty()) return true
        }
        enclosing = enclosing.parentNode.orElse(null)
    }
    return false
}
