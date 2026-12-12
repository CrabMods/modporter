package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** A direct import is not proof that the declaration came from the SDK.
 * Inspect the actual package and top-level declaration (not the filename).
 * A source type may also replace an enclosing type of a nested SDK member.
 * Scope: the project's src tree. No claim about arbitrary external classpaths.
 */
internal object Forge1192NativeOwnerCensus {
    private val nonJava = setOf("kt", "groovy", "scala")

    private val packageRoot = Regex("""\A\s*package\s+([A-Za-z_$][A-Za-z0-9_$]*)\b""")
    private data class Edge(val base: String, val child: String?, val overridden: String?, val path: Path)

    /** Closed over locally authored subclasses. Names without a resolver are
     * possible edges, never proof that a call is safe. An anonymous subclass
     * has no reusable name but can itself override either dispatch slot. */
    fun conflict(
        project: Path, owners: Set<String>, virtualRoots: Set<String> = emptySet(),
        virtualMembers: Set<String> = emptySet(), closedJavaTree: Boolean = false,
    ): String? = conflict(project, owners, virtualRoots, virtualMembers, closedJavaTree, false)

    // An open native family such as Entity includes SDK descendants which
    // are not declared in the project. The local graph alone cannot disprove
    // that an unknown superclass (e.g. Cow) reaches that family.
    fun conflict(
        project: Path, owners: Set<String>, virtualRoots: Set<String>,
        virtualMembers: Set<String>, closedJavaTree: Boolean, openNativeFamily: Boolean,
    ): String? {
        val hierarchy = mutableListOf<Edge>()
        fun overriddenMember(methods: List<MethodDeclaration>): String? =
            methods.firstOrNull { it.parameters.isEmpty() && !it.isStatic && it.nameAsString in virtualMembers }
                ?.nameAsString
        val roots = owners.mapTo(linkedSetOf()) { it.substringBefore('.') }
        val bareRoot = Regex("""\b(?:${roots.joinToString("|") { Regex.escape(it) }})\b(?!\s*\.)""")
        val src = project.resolve("src")
        val main = src.resolve("main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true))
        Files.walk(src).use { entries ->
            for (file in entries.sorted().toList()) {
                if (Files.isSymbolicLink(file)) return "linked source entry: $file"
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val language = file.fileName.toString().substringAfterLast('.', "")
                if (language != "java" && language !in nonJava) continue
                if (closedJavaTree && (language != "java" || !file.startsWith(main)))
                    return "open source root in $file"
                val text = Files.readString(file)
                // Java expands Unicode escapes
                // before lexing, and a source can live outside its package path.
                val virtual = virtualRoots.isNotEmpty() &&
                    ("extends" in text || ("new" in text && virtualMembers.any { it in text }))
                val encoded = "\\u" in text || text.any(Character::isIdentifierIgnorable)
                if (!encoded && !virtual) {
                    if (roots.none { it in text }) continue
                    val root = packageRoot.find(text)?.groupValues?.get(1)
                    if (root != null && root !in roots && !bareRoot.containsMatchIn(text)) continue
                }
                if (language != "java") return "unresolved $language owner in $file"
                val scan = parser.parse(text)
                if (!scan.isSuccessful || scan.result.isEmpty) return "unparsed Java owner in $file"
                val unit = scan.result.get()
                if (encoded && (unit.findAll(SimpleName::class.java)
                        .any { it.identifier.any(Character::isIdentifierIgnorable) } ||
                        unit.findAll(Name::class.java).any { it.identifier.any(Character::isIdentifierIgnorable) }))
                    return "ignorable identifier characters in $file"
                val pkg = unit.packageDeclaration.orElse(null)?.nameAsString
                for (type in unit.types) {
                    val name = type.nameAsString
                    val qualified = if (pkg == null) name else "$pkg.$name"
                    if (name in roots || owners.any { it == qualified || it.startsWith("$qualified.") })
                        return "project declaration $qualified in $file"
                }
                if (virtualRoots.isEmpty()) continue
                for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    for (base in type.extendedTypes)
                        hierarchy += Edge(base.nameAsString, type.nameAsString, overriddenMember(type.methods), file)
                }
                for (expr in unit.findAll(ObjectCreationExpr::class.java)) {
                    val members = expr.anonymousClassBody.orElse(null) ?: continue
                    val member = overriddenMember(members.filterIsInstance<MethodDeclaration>()) ?: continue
                    hierarchy += Edge(expr.type.nameAsString, null, member, file)
                }
            }
        }
        val possible = virtualRoots.toMutableSet()
        do {
            var changed = false
            for ((base, child, member, path) in hierarchy) {
                if (base !in possible) {
                    if (openNativeFamily && member != null)
                        return "unresolved superclass $base may override $member() in $path"
                    continue
                }
                if (member != null) return "project subclass of $base can override $member() in $path"
                if (child != null && possible.add(child)) changed = true
            }
        } while (changed)
        return null
    }
}
