package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Part of the registry-owner transaction, never a project-wide constructor rename.
 * Forge 43.5 marks the two-string constructor for removal. tryBuild already exists
 * in the 1.19.2 API, including versions without Forge's newer factory. It returns
 * null on invalid input and a blank namespace acquires "minecraft" on the older
 * engine. Only non-empty, statically valid Java string constants may cross here.
 *
 * For one argument, only a direct literal with an explicit, valid namespace and
 * path is eligible. tryParse invokes the same constructor and cannot take its
 * invalid-ID null branch here. At the same static field, new and invokestatic
 * actively initialize the same class. Only loading the literal may precede
 * that use, not a caller expression, field access or other class initializer.
 * This is not a claim about allocation failures or identical instruction order.
 *
 * Fully qualified creations keep the same one-argument contract; two-argument
 * creations require two direct literals. No user code precedes initialization
 * of the same class at this field. Both factories call the original constructors;
 * invalid IDs are excluded. Their expression receiver needs a free package root
 * and the source census must cover the declared Java layout.
 */
internal object Forge1192RegistryIdentifiers {
    const val ID = "forge1192-registry-constant-identifier"
    const val OWNER = "net.minecraft.resources.ResourceLocation"
    private const val TYPE = "ResourceLocation"
    private val alphabet = listOf(Regex("[a-z0-9_.-]+"), Regex("[a-z0-9/_.-]+"))
    private val prefix = Regex("""new[ \t\r\n]+ResourceLocation""")
    private val qualifiedPrefix = Regex("""new[ \t\r\n]+net\.minecraft\.resources\.ResourceLocation""")

    // The namespace census is rooted at src. A user-declared source tree can
    // contribute a type called net from elsewhere, even from build/ (which
    // ProjectCopy intentionally omits). Restrict this spelling to a closed
    // default Java layout. Only inspect Groovy text; never execute it.
    private fun defaultJavaLayout(java: Path): Boolean {
        val source = java.toAbsolutePath().normalize()
        val root = source.parent?.parent?.parent ?: return false
        val build = root.resolve("build.gradle")
        if (source != root.resolve("src/main/java") || Files.isSymbolicLink(root) ||
            !Files.isRegularFile(build, NOFOLLOW_LINKS) ||
            !Files.isRegularFile(root.resolve("settings.gradle"), NOFOLLOW_LINKS) ||
            Files.exists(root.resolve("build.gradle.kts"), NOFOLLOW_LINKS) ||
            !Forge1192GroovyLayout.singleProject(root) || !Forge1192JavaSources.closedRoot(root)) return false
        val script = Files.readString(build)
        val tree = try {
            Forge1192GroovyLayout.validated(script, 0)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (tree.children.map { it.head }.toSet() != setOf("plugins", "minecraft", "dependencies")) return false
        val mc = tree.one("minecraft")
        if (mc.children.isNotEmpty()) return false
        val mappings = mc.lines.singleOrNull()?.text ?: return false
        if (mappings != "mappings channel: mapping_channel, version: mapping_version" &&
            mappings != "mappings channel: project.mapping_channel, version: project.mapping_version") return false
        val dependency = tree.one("dependencies").lines.singleOrNull()?.text ?: return false
        return dependency.replace("\${project.", "\${") ==
            "minecraft \"net.minecraftforge:forge:\${minecraft_version}-\${forge_version}\""
    }

    private fun validPair(init: ObjectCreationExpr): Boolean =
        init.arguments.size == 2 && init.arguments.indices.all { i ->
            val token = init.arguments[i] as? StringLiteralExpr ?: return@all false
            val value = token.value
            token.tokenRange.orElse(null)?.toString() == "\"$value\"" && alphabet[i].matches(value)
        }

    private data class Edit(val start: Int, val end: Int, val change: Change)

    private fun declaredLiteral(type: ClassOrInterfaceDeclaration, name: String, external: Boolean): String? {
        val field = type.fields.singleOrNull { it.variables.any { v -> v.nameAsString == name } } ?: return null
        val variable = field.variables.singleOrNull() ?: return null
        if (!field.isStatic || !field.isFinal || (external && !field.isPublic) ||
            variable.type.asString() !in setOf("String", "java.lang.String")) return null
        return (variable.initializer.orElse(null) as? StringLiteralExpr)?.value
    }

    private fun unbound(type: ClassOrInterfaceDeclaration, name: String) =
        type.nameAsString != name && type.typeParameters.none { it.nameAsString == name } &&
            type.fields.none { it.variables.any { v -> v.nameAsString == name } } &&
            type.members.filterIsInstance<TypeDeclaration<*>>().none { it.nameAsString == name }

    fun stage(
        java: Path, originals: MutableMap<Path, String>, pending: MutableMap<Path, String>, changes: MutableList<Change>,
    ): RuleRefusal? {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1))
        fun parse(text: String): CompilationUnit? {
            val result = parser.parse(text)
            return if (result.isSuccessful) result.result.orElse(null) else null
        }
        var verifiedLayout = false
        for ((file, projected) in pending.toMap()) {
            if (OWNER !in projected || "new" !in projected) continue
            fun hold(line: Int, reason: String) = RuleRefusal(ID, file, line, reason)
            val unit = parse(projected) ?: return hold(1, "Cannot inspect projected registry identifiers")
            val importedOwner = unit.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == OWNER } == 1
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString
            val edits = mutableListOf<Edit>()
            val lines = listOf(0) + projected.indices.filter { projected[it] == '\n' }.map { it + 1 }
            for (type in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                fun constant(arg: Expression): String? {
                    if (arg is StringLiteralExpr) return arg.value
                    if (arg is NameExpr) return declaredLiteral(type, arg.nameAsString, false)
                    if (arg !is FieldAccessExpr) return null
                    val simple = (arg.scope as? NameExpr)?.nameAsString ?: return null
                    if (simple == type.nameAsString) {
                        if (type.fields.any { it.variables.any { v -> v.nameAsString == simple } }) return null
                        return declaredLiteral(type, arg.nameAsString, false)
                    }
                    if (!unbound(type, simple)) return null
                    val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == simple }
                        ?: return null
                    val path = java.resolve(imported.nameAsString.replace('.', '/') + ".java")
                    if (!path.startsWith(java) || !Files.isRegularFile(path, NOFOLLOW_LINKS)) return null
                    val text = originals.getOrPut(path) { Files.readString(path) }
                    if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) return null
                    val source = parse(text) ?: return null
                    val owner = source.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
                    if (!owner.isPublic || owner.isInterface || owner.nameAsString != simple ||
                        source.packageDeclaration.orElse(null)?.nameAsString != imported.nameAsString.substringBeforeLast('.'))
                        return null
                    return declaredLiteral(owner, arg.nameAsString, true)
                }
                for (field in type.fields) {
                    if (!field.isStatic || !field.isFinal) continue
                    for (variable in field.variables) {
                        val init = variable.initializer.orElse(null) as? ObjectCreationExpr ?: continue
                        val declared = variable.type.tokenRange.orElse(null)?.toString()
                        // A single explicit import can shorten the field, not the factory receiver.
                        // The mixed spelling is proved only for the direct two-literal form.
                        val importedPair = importedOwner && declared == TYPE && init.arguments.size == 2
                        val qualified = (declared == OWNER || importedPair) &&
                            init.type.tokenRange.orElse(null)?.toString() == OWNER
                        val serialized = init.arguments.size == 1
                        if (qualified) {
                            if (!unbound(type, "net") || (!serialized && !validPair(init)) || unit.imports.any {
                                    it.name.identifier == "net" || it.name.identifier == TYPE && it.nameAsString != OWNER
                                }) continue
                        } else if (!importedOwner || variable.type.asString() != TYPE || init.type.asString() != TYPE) continue
                        if (serialized) {
                            val token = init.arguments[0] as? StringLiteralExpr ?: continue
                            val id = token.value
                            if (token.tokenRange.orElse(null)?.toString() != "\"$id\"") continue
                            val split = id.indexOf(':')
                            if (split <= 0 || !alphabet[0].matches(id.substring(0, split)) ||
                                !alphabet[1].matches(id.substring(split + 1))) continue
                        } else if (init.arguments.size != 2) continue
                        val range = init.range.orElse(null) ?: return hold(1, "Missing resource identifier span")
                        val line = range.begin.line
                        if (pkg == null || file != java.resolve(pkg.replace('.', '/')).resolve(type.nameAsString + ".java") ||
                            type.isInterface || type.extendedTypes.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
                            !unbound(type, TYPE) || init.scope.isPresent || init.typeArguments.isPresent ||
                            init.anonymousClassBody.isPresent || unit.imports.any { it.isStatic || it.isAsterisk } ||
                            "\\u" in projected || projected.any(Character::isIdentifierIgnorable)) {
                            if (serialized || qualified) continue
                            return hold(line, "Cannot prove the native registry ID constructor or its static factory receiver")
                        }
                        if (!serialized && !qualified && !init.arguments.indices.all { i ->
                                val literal = constant(init.arguments[i])
                                literal != null && alphabet[i].matches(literal)
                            }) return hold(line, "Registry ID needs non-empty valid string constants; tryBuild would hide failure")
                        val start = lines.getOrNull(line - 1)?.plus(range.begin.column - 1)
                            ?: return hold(line, "Invalid identifier start")
                        val last = init.type.end.orElse(null) ?: return hold(line, "Missing identifier end")
                        val end = lines.getOrNull(last.line - 1)?.plus(last.column)
                            ?: return hold(line, "Invalid identifier end")
                        val expected = if (qualified) qualifiedPrefix else prefix
                        if (start !in 0 until end || end > projected.length || !expected.matches(projected.substring(start, end))) {
                            if (serialized || qualified) continue
                            return hold(line, "Keep non-trivial constructor spelling and comments intact")
                        }
                        if (qualified && !verifiedLayout) {
                            if (!defaultJavaLayout(java)) return hold(line,
                                "Cannot establish a default Java layout for the qualified registry ID owner")
                            verifiedLayout = true
                        }
                        val receiver = if (qualified) OWNER else TYPE
                        val factory = if (serialized) "$receiver.tryParse" else "$receiver.tryBuild"
                        val change = Change(file, line, "Preserve a proved constant registry ID without a removal-marked constructor",
                            projected.substring(start, end), factory,
                            Confidence.HIGH, ID)
                        edits += Edit(start, end, change)
                    }
                }
            }
            if (edits.isEmpty()) continue
            val result = StringBuilder(projected)
            for (edit in edits.sortedByDescending { it.start }) result.replace(edit.start, edit.end, edit.change.after)
            pending[file] = result.toString()
            changes.addAll(edits.map { it.change })
        }
        return null
    }
}
