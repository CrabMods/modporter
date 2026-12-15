package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Shared admission census. Deliberately recomputed per pass after preceding passes may write. */
internal object ForgeStockObserverCensus {
    private val mod = "net.minecraftforge.fml.common.Mod"
    private val ident = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val modId = Regex("[a-z][a-z0-9_]{1,63}")
    private val buildSyntax = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
    private val stockRun = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
    private val resourcesOnly = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")

    data class Census(val units: List<CompilationUnit>, val owners: Set<String>, val namespace: String)

    fun inspect(project: Path, src: Path, main: Path, parser: JavaParser, roles: Set<String>): Census? {
        if (Files.exists(project.resolve("src/main/resources/META-INF/coremods.json"), NOFOLLOW_LINKS)) return null
        val generated = src.resolve("generated/java")
        val extras = try {
            Files.walk(src).use { paths -> paths.anyMatch {
                if (it.startsWith(src.resolve("main/resources")) || it.startsWith(src.resolve("generated/resources")))
                    return@anyMatch false
                Files.isSymbolicLink(it) || when (it.fileName.toString().substringAfterLast('.', "")) {
                    "java" -> !it.startsWith(main) && !it.startsWith(generated)
                    "kt", "kts", "scala", "groovy", "class" -> true
                    else -> false
                }
            } }
        } catch (_: Exception) { return null }
        if (extras) return null
        for (file in listOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts").map(project::resolve)) {
            if (Files.isSymbolicLink(file)) return null
            if (!Files.exists(file, NOFOLLOW_LINKS)) continue
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 262_144 ||
                Files.readString(file).lineSequence().map { it.trim() }.any {
                    !it.startsWith("//") && buildSyntax.containsMatchIn(it) &&
                        !stockRun.matches(it) && !resourcesOnly.matches(it)
                }) return null
        }
        val units = mutableListOf<CompilationUnit>()
        val decoded = sourceOwnersWithCallbackUses(project, main, null, mutableSetOf()) { units += it } ?: return null
        val owners = decoded.mapTo(mutableSetOf()) { it.javaLookupKey() }
        if (roles.any { sourceOwnsQualifiedType(owners, it) } ||
            units.any { u -> u.findAll(AnnotationExpr::class.java).any { it.name.identifier.javaLookupKey() == "Mixin" } }) return null
        val modClasses = units.flatMap { u -> u.types.flatMap { t -> t.annotations.filter { a ->
            a.name.identifier.javaLookupKey() == "Mod"
        }.map { a -> Triple(u, t, a) } } }
        val (u, t, annotation) = modClasses.singleOrNull() ?: return null
        val full = fqn(u, t)
        val segments = full.split('.')
        if (segments.size < 2 || !segments.all(ident::matches) ||
            !annotation.isSingleMemberAnnotationExpr || annotation.nameAsString != "Mod" ||
            u.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == mod } != 1 ||
            u.imports.count { it.name.identifier.javaLookupKey() == "Mod" } != 1 ||
            u.findAll(TypeDeclaration::class.java).any { it.nameAsString.javaLookupKey() == "Mod" } ||
            units.sumOf { v -> v.types.count { fqn(v, it) == full } } != 1) return null
        var physical = main
        for (part in segments.dropLast(1) + (segments.last() + ".java")) {
            physical = physical.resolve(part)
            if (Files.isSymbolicLink(physical)) return null
        }
        if (!Files.isRegularFile(physical, NOFOLLOW_LINKS)) return null
        val same = parser.parse(Files.readString(physical))
        if (!same.isSuccessful || same.result.orElse(null)?.toString() != u.toString()) return null
        val value = annotation.asSingleMemberAnnotationExpr().memberValue
        val namespace = value.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString() ?: return null
        if (!modId.matches(namespace) || value.toString() != "\"$namespace\"") return null
        return Census(units, owners, namespace)
    }

    private fun fqn(u: CompilationUnit, d: TypeDeclaration<*>): String =
        (u.packageDeclaration.orElse(null)?.nameAsString?.let { "$it." } ?: "") + d.nameAsString

}
