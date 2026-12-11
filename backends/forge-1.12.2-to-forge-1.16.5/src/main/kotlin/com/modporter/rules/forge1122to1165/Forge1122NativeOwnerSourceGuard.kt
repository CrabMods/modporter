
package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Protected binary owners must not be silently hidden by jar-first source attribution. */
internal object Forge1122NativeOwnerSourceGuard {
    // Intentionally conservative: even apparent escaped text in comments is inspected with Java's lexical rules.
    private val unicodeEscape = Regex("""\\u+[0-9a-fA-F]{4}""")
    fun hasUnicodeEscape(source: String) = unicodeEscape.containsMatchIn(source)

    private fun syntax() = JavaParser(ParserConfiguration()
        .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        .setPreprocessUnicodeEscapes(true))

    fun referencesPackage(source: String, packageName: String): Boolean {
        val result = syntax().parse(source)
        if (!result.isSuccessful || result.result.isEmpty) return true
        return packageName in result.result.get().toString()
    }

    fun check(root: Path, owners: Map<String, Set<String>>) {
        require(root.isAbsolute && root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS))
        val names = owners.values.flatten()
        val parser = syntax()
        Files.walk(root).use { paths ->
            paths.sorted().forEach { path ->
                require(!Files.isSymbolicLink(path)) { "Noncanonical Java source while proving native owner: $path" }
                if (!path.fileName.toString().endsWith(".java") || Files.isDirectory(path, NOFOLLOW_LINKS)) return@forEach
                require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) {
                    "Noncanonical Java source while proving native owner: $path"
                }
                val source = Files.readString(path)
                if (!hasUnicodeEscape(source) && names.none { it in source }) return@forEach
                val result = parser.parse(source)
                val unit = result.result.orElse(null)
                val pkg = unit?.packageDeclaration?.orElse(null)?.nameAsString
                if (!result.isSuccessful && (pkg == null || pkg in owners)) {
                    error("Cannot establish a native-owner-free Java source: $path")
                }
                if (pkg != null && pkg in owners) require(unit!!.types.none { it.nameAsString in owners.getValue(pkg) }) {
                    "An authored source declares a protected native owner: $path"
                }
            }
        }
    }
}

