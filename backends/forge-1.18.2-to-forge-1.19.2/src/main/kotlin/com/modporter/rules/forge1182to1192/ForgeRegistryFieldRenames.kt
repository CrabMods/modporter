package com.modporter.rules.forge1182to1192

import com.github.javaparser.ast.Node
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.TypePatternExpr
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
internal class ForgeRegistryFieldRenames private constructor(
    private val supported: Set<String>?, entityOwned: Boolean
) : Pass {
    @JvmOverloads constructor(supported: Set<String>? = null) : this(supported, false)

    // Subtract one independently attributed role, not the 1.18.1 common subset.
    // In particular keep fully-qualified owners and the ordinary rule reports.
    internal constructor(owner: ForgeNamedResourceContracts) : this(null, true) {
        require(owner.registeredEntityNames)
    }

    override val name = "Forge registry handle renames"
    override val order = 13
    private val rule = "forge-typed-registry-handle-rename"
    override val registeredRuleIds = if (supported == null) setOf(rule) else emptySet()
    private val registry = "net.minecraftforge.registries.ForgeRegistries"
    private val renames = mapOf("ENTITIES" to "ENTITY_TYPES", "BLOCK_ENTITIES" to "BLOCK_ENTITY_TYPES")
        .filterKeys { (supported == null || it in supported) && (!entityOwned || it != "ENTITIES") }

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
        // A declared type or package may bind even when its source spelling differs.
        val owners by lazy {
            sourceDeclaredOwners(project, java)?.mapTo(mutableSetOf()) { it.javaLookupKey() }
        }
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
                val imported = unit.imports.filter { !it.isAsterisk && it.name.identifier == "ForgeRegistries" }
                    .singleOrNull()?.let { !it.isStatic && it.nameAsString == registry } == true
                val checkedRoots = mutableMapOf<String, Boolean>()
                val changes = mutableListOf<Triple<Int, Int, String>>()
                for (field in unit.findAll(FieldAccessExpr::class.java)) {
                    val previous = field.nameAsString
                    val next = renames[previous] ?: continue
                    val simple = imported && (field.scope as? NameExpr)?.nameAsString == "ForgeRegistries"
                    val qualified = supported == null && qualifiedName(field.scope) == registry
                    if (!simple && !qualified) continue
                    val census = owners
                    val root = if (qualified) "net" else "ForgeRegistries"
                    val reason = when {
                        census == null || sourceOwnsQualifiedType(census, registry) ->
                            "historical or target Forge registry owner is not proved stock"
                        hasUnprovedInheritedQualifier(field) ->
                            "ForgeRegistries may resolve to an inherited member; attributed registry evidence is required"
                        !checkedRoots.getOrPut(root) { unambiguousRoot(unit, text, census, root, qualified) } ->
                            "ForgeRegistries is locally shadowed or the package root is ambiguous"
                        else -> null
                    }
                    if (reason != null) {
                        skipped += "${project.relativize(file)}:${field.begin.orElseThrow().line}: $reason"
                        continue
                    }
                    val start = field.name.begin.orElseThrow()
                    var lineStart = 0
                    repeat(start.line - 1) { lineStart = text.indexOf('\n', lineStart) + 1 }
                    val absolute = lineStart + start.column - 1
                    if (!text.startsWith(previous, absolute)) continue
                    changes += Triple(absolute, absolute + previous.length, next)
                    edits += Change(file, start.line, "Rename the handle for the same typed Forge registry",
                        previous, next, Confidence.HIGH, rule)
                }
                if (apply && changes.isNotEmpty()) Files.writeString(file, changes.sortedByDescending { it.first }.fold(text) {
                    source, (from, until, next) -> source.replaceRange(from, until, next)
                })
            }
        }
        return PassResult(name, edits, skipped = skipped,
            acceptedMatches = if (supported == null) edits.map { rule } else emptyList())
    }

    /** Only name segments, never evaluated receivers, participate in a fully qualified type use. */
    private fun qualifiedName(expression: Expression): String? {
        var part = expression
        val segments = mutableListOf<String>()
        while (part is FieldAccessExpr) {
            if (part.typeArguments.isPresent || segments.size >= 4) return null
            segments.add(part.nameAsString)
            part = part.scope
        }
        if (part !is NameExpr) return null
        segments.add(part.nameAsString)
        return segments.asReversed().joinToString(".")
    }
}

/** JLS 3.8 compares identifiers after discarding ignorable code points, not after
 * case folding or Unicode normalization. Use this for shadow tests only. Never
 * change an input spelling, authorize an owner or locate a source span with it.
 */
internal fun String.javaLookupKey(): String {
    if (all { !Character.isSurrogate(it) && !Character.isIdentifierIgnorable(it) }) return this
    val source = this
    return buildString(length) {
        var offset = 0
        while (offset < source.length) {
            val cp = source.codePointAt(offset)
            if (!Character.isIdentifierIgnorable(cp)) appendCodePoint(cp)
            offset += Character.charCount(cp)
        }
    }
}

/** A source may declare a nested owner from an enclosing type with a package-like name. */
internal fun sourceOwnsQualifiedType(owners: Set<String>, name: String): Boolean {
    var prefix = name
    while (prefix.isNotEmpty()) {
        if (prefix in owners) return true
        prefix = prefix.substringBeforeLast('.', "")
    }
    return false
}

/** A spelled package prefix is not binding evidence if it can be a type or expression name. */
internal fun unambiguousRoot(unit: CompilationUnit, text: String, owners: Set<String>,
                             root: String, qualified: Boolean): Boolean {
    if (Regex("""\\u+[a-fA-F0-9]{4}""").containsMatchIn(text)) return false
    if (unit.imports.any { (it.isAsterisk && (qualified || it.isStatic)) ||
            (!it.isAsterisk && it.name.identifier.javaLookupKey() == root && (qualified || it.isStatic)) }) return false
    if (qualified) {
        val namespace = unit.packageDeclaration.orElse(null)?.nameAsString
        val local = if (namespace == null) root else "$namespace.$root"
        if (local in owners || local.javaLookupKey() in owners) return false
    }
    return unit.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(EnumConstantDeclaration::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(TypePatternExpr::class.java).none { it.nameAsString.javaLookupKey() == root }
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
