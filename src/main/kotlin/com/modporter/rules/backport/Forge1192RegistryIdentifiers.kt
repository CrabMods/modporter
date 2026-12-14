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
 */
internal object Forge1192RegistryIdentifiers {
    const val ID = "forge1192-registry-constant-identifier"
    const val OWNER = "net.minecraft.resources.ResourceLocation"
    private const val TYPE = "ResourceLocation"
    private val alphabet = listOf(Regex("[a-z0-9_.-]+"), Regex("[a-z0-9/_.-]+"))
    private val prefix = Regex("""new[ \t\r\n]+ResourceLocation""")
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
        for ((file, projected) in pending.toMap()) {
            if (OWNER !in projected || "new" !in projected) continue
            fun hold(line: Int, reason: String) = RuleRefusal(ID, file, line, reason)
            val unit = parse(projected) ?: return hold(1, "Cannot inspect projected registry identifiers")
            if (unit.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == OWNER } != 1) continue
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
                        if (variable.type.asString() != TYPE || init.type.asString() != TYPE) continue
                        val serialized = init.arguments.size == 1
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
                            if (serialized) continue
                            return hold(line, "Cannot prove the native registry ID constructor or its static factory receiver")
                        }
                        if (!serialized && !init.arguments.indices.all { i ->
                                val literal = constant(init.arguments[i])
                                literal != null && alphabet[i].matches(literal)
                            }) return hold(line, "Registry ID needs non-empty valid string constants; tryBuild would hide failure")
                        val start = lines.getOrNull(line - 1)?.plus(range.begin.column - 1)
                            ?: return hold(line, "Invalid identifier start")
                        val last = init.type.end.orElse(null) ?: return hold(line, "Missing identifier end")
                        val end = lines.getOrNull(last.line - 1)?.plus(last.column)
                            ?: return hold(line, "Invalid identifier end")
                        if (start !in 0 until end || end > projected.length || !prefix.matches(projected.substring(start, end))) {
                            if (serialized) continue
                            return hold(line, "Keep non-trivial constructor spelling and comments intact")
                        }
                        val change = Change(file, line, "Preserve a proved constant registry ID without a removal-marked constructor",
                            projected.substring(start, end), if (serialized) "$TYPE.tryParse" else "$TYPE.tryBuild",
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
