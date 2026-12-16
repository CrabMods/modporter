package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.TypeParameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

    data class Census(val units: List<CompilationUnit>, val owners: Set<String>, val namespace: String,
        val modOwner: String? = null, val namespaceField: String? = null)

    fun inspect(project: Path, src: Path, main: Path, parser: JavaParser, roles: Set<String>, highlight: Boolean = false): Census? {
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
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 262_144) return null
            val lines = Files.readString(file).lineSequence().map { it.trim() }.toList()
            if (lines.indices.any { ix ->
                    val line = lines[ix]
                    val emptyMixinBlock = highlight && file.fileName.toString() == "build.gradle" &&
                        lines.getOrNull(ix - 1) == "mixin {" && lines.getOrNull(ix + 1) == "}" &&
                        lines.count { it == "mixin {" } == 1 &&
                        lines.count { it == "apply plugin: 'org.spongepowered.mixin'" } == 1 &&
                        buildSyntax.containsMatchIn(line) && emptyMixinResource(project, line)
                    !line.startsWith("//") && buildSyntax.containsMatchIn(line) &&
                        !stockRun.matches(line) && !resourcesOnly.matches(line) && !emptyMixinBlock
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
        val literal = value.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString()
        if (literal != null) {
            if (!modId.matches(literal) || value.toString() != "\"$literal\"") return null
            return Census(units, owners, literal)
        }
        if (!highlight || t !is ClassOrInterfaceDeclaration || t.isInterface ||
            t.extendedTypes.isNotEmpty() || t.implementedTypes.isNotEmpty()) return null
        val field = value as? FieldAccessExpr ?: return null
        if (field.scope.toString() != t.nameAsString || !ident.matches(field.nameAsString) ||
            shadowsQualifier(u, t.nameAsString) || units.any { v ->
                v.findAll(TypeDeclaration::class.java).any { it.nameAsString == "String" }
            } || u.imports.any { imp ->
                imp.isStatic || imp.name.identifier == "String" ||
                    imp.isAsterisk && !exactOwnNamespacePackage(main, parser, u, units, imp.nameAsString)
            }) return null
        val name = field.nameAsString
        val matches = t.fields.flatMap { f -> f.variables.filter { it.nameAsString == name }.map { f to it } }
        val (declaration, variable) = matches.singleOrNull() ?: return null
        if (!declaration.isPublic || !declaration.isStatic || !declaration.isFinal || variable.type.toString() != "String")
            return null
        val init = variable.initializer.orElse(null)?.toString() ?: return null
        val namespace = variable.initializer.orElse(null)?.toStringLiteralExpr()?.orElse(null)?.asString() ?: return null
        if (!modId.matches(namespace) || init != "\"$namespace\"") return null
        return Census(units, owners, namespace, full, name)
    }

    // The symbolic @Mod constant may coexist with a wildcard for an authored,
    // direct child package only. A foreign wildcard stays unproved. The caller
    // already rejects any project-declared String which could shadow java.lang.String.
    private fun exactOwnNamespacePackage(main: Path, parser: JavaParser, owner: CompilationUnit,
        units: List<CompilationUnit>, name: String): Boolean {
        val own = owner.packageDeclaration.orElse(null)?.nameAsString ?: return false
        if (!name.startsWith("$own.") || !ident.matches(name.substringAfter("$own.")) ||
            !name.split('.').all(ident::matches)) return false
        val packageUnits = units.filter { it.packageDeclaration.orElse(null)?.nameAsString == name }
        if (packageUnits.isEmpty()) return false
        val pkg = name.split('.').fold(main) { path, segment -> path.resolve(segment) }
        var part = main
        for (segment in name.split('.')) {
            part = part.resolve(segment)
            if (Files.isSymbolicLink(part)) return false
        }
        return packageUnits.all { unit ->
            val type = unit.types.singleOrNull() ?: return@all false
            if (!ident.matches(type.nameAsString)) return@all false
            val file = pkg.resolve(type.nameAsString + ".java")
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.isSymbolicLink(file)) return@all false
            val parsed = parser.parse(Files.readString(file))
            parsed.isSuccessful && parsed.result.orElse(null)?.toString() == unit.toString()
        } && packageUnits.map { it.types.single().nameAsString }.distinct().size == packageUnits.size
    }

    // Opt-in only: one exact ForgeGradle resource declaration is not a Java source-root change.
    private fun emptyMixinResource(project: Path, line: String): Boolean {
        val match = Regex("""add[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*,[ \t]*['"]([a-zA-Z0-9_.-]+\.json)['"][ \t]*;?""")
            .matchEntire(line) ?: return false
        val root = project.resolve("src/main/resources")
        val f = root.resolve(match.groupValues[1])
        if (listOf(root.parent.parent, root.parent, root, f).any(Files::isSymbolicLink) ||
            !Files.isRegularFile(f, NOFOLLOW_LINKS) || Files.size(f) > 16384) return false
        val text = Files.readString(f)
        if ('\\' in text) return false
        val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return false
        val allowed = setOf("required", "package", "compatibilityLevel", "mixins", "injectors", "refmap")
        if (parsed.keys != allowed || allowed.any { key ->
                Regex("\"" + key + "\"\\s*:").findAll(text).count() != 1
            }) return false
        val injectors = parsed["injectors"] as? JsonObject ?: return false
        return injectors.keys == setOf("defaultRequire") && injectors["defaultRequire"]?.toString() == "1" &&
            Regex("\"defaultRequire\"\\s*:").findAll(text).count() == 1 &&
            (parsed["mixins"] as? JsonArray)?.isEmpty() == true &&
            parsed["required"]?.toString() == "true" &&
            (parsed["compatibilityLevel"] as? JsonPrimitive)?.content == "JAVA_17"
    }

    fun shadowsQualifier(u: CompilationUnit, simple: String): Boolean =
        u.findAll(VariableDeclarator::class.java).any { it.nameAsString.javaLookupKey() == simple } ||
            u.findAll(Parameter::class.java).any { it.nameAsString.javaLookupKey() == simple } ||
            u.findAll(TypeParameter::class.java).any { it.nameAsString.javaLookupKey() == simple }

    fun topLevelFromQualifier(c: Census, u: CompilationUnit, qualifier: NameExpr): Pair<CompilationUnit, ClassOrInterfaceDeclaration>? {
        val name = qualifier.nameAsString
        if (!ident.matches(name) || shadowsQualifier(u, name) ||
            u.imports.any { it.isAsterisk || it.isStatic } ||
            u.findAll(TypeDeclaration::class.java).count { it.nameAsString.javaLookupKey() == name } >
              u.types.count { it.nameAsString.javaLookupKey() == name }) return null
        val imports = u.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == name }
        if (imports.size > 1) return null
        val path = imports.singleOrNull()?.nameAsString ?:
            (u.packageDeclaration.orElse(null)?.nameAsString ?: return null) + "." + name
        return c.units.flatMap { v -> v.types.filterIsInstance<ClassOrInterfaceDeclaration>()
            .filter { fqn(v, it) == path }.map { v to it } }.singleOrNull()
    }

    fun matchesNamespace(c: Census, u: CompilationUnit, value: com.github.javaparser.ast.expr.Expression): Boolean {
        if (value.toString() == "\"${c.namespace}\"") return true
        val f = value as? FieldAccessExpr ?: return false
        val q = f.scope as? NameExpr ?: return false
        if (f.nameAsString != c.namespaceField) return false
        val (v, owner) = topLevelFromQualifier(c, u, q) ?: return false
        return fqn(v, owner) == c.modOwner
    }

    private fun fqn(u: CompilationUnit, d: TypeDeclaration<*>): String =
        (u.packageDeclaration.orElse(null)?.nameAsString?.let { "$it." } ?: "") + d.nameAsString

}
