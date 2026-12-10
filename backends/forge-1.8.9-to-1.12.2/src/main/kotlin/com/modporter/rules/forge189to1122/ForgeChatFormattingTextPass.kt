package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Text-only transit for visibly bound 1.8.9 formatting syntax; never move enum identity. */
internal class ForgeChatFormattingTextPass : Pass {
    override val name = "Forge chat formatting text-only uses"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = process(projectDir, false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()

        fun offset(range: Range, token: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length) return null
            val start = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(token, it) }
        }
    }
    private data class TypeScope(val source: Source, val type: ClassOrInterfaceDeclaration)
    private data class Edit(val offset: Int, val change: Change)

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { path ->
                    Files.isRegularFile(path, NOFOLLOW_LINKS) && path.fileName.toString().endsWith(".java") &&
                        project.relativize(path).none { it.toString() in ignored }
                }.sorted().forEach { path ->
                    val text = Files.readString(path)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(path, text, unit)
                    else skipped += "Unparsed Java prevents safe formatting owner resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { TypeScope(s, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        if (owner in classes || target in classes || sources.any { s ->
                s.unit.types.any { qualify(s.pkg, it.nameAsString) in setOf(owner, target) }
            }) return PassResult(name, emptyList(), skipped = listOf("Project declares a competing formatting owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner) continue
            if (unit.imports.any { (it.isStatic && (it.isAsterisk || it.name.identifier == ownerSimple ||
                        it.name.identifier == targetSimple)) || (!it.isAsterisk && it.name.identifier == targetSimple) } ||
                hasCompetingName(unit)) continue
            val uses = unit.findAll(NameExpr::class.java).filter { it.nameAsString == ownerSimple }
            if (uses.isEmpty() || !uses.all { use ->
                val decl = use.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
                decl != null && decl.parentNode.orElse(null) === unit &&
                    generateSequence<Node>(use.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .none { it is ObjectCreationExpr && it.anonymousClassBody.isPresent } &&
                    safeHierarchy(TypeScope(source, decl), classes, mutableSetOf()) && textOnly(use)
            }) continue

            val edits = mutableListOf<Edit>()
            val importRange = imports.single().name.range.orElse(null) ?: continue
            val importOffset = source.offset(importRange, owner) ?: continue
            edits += Edit(importOffset, Change(source.path, importRange.begin.line,
                "Migrate exclusively text-observed formatting import", owner, target, Confidence.HIGH, rule))
            for (use in uses) {
                val range = use.name.range.orElse(null) ?: break
                val offset = source.offset(range, ownerSimple) ?: break
                edits += Edit(offset, Change(source.path, range.begin.line,
                    "Preserve observed vanilla formatting text", ownerSimple, targetSimple, Confidence.HIGH, rule))
            }
            if (edits.size != uses.size + 1) continue
            if (write && edits.isNotEmpty()) {
                try {
                    var result = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        result = result.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.path, result)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.path}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun textOnly(use: NameExpr): Boolean {
        val parent = use.parentNode.orElse(null)
        if (parent is MethodCallExpr) {
            return parent.scope.orElse(null) === use && parent.nameAsString == "getTextWithoutFormattingCodes" &&
                parent.arguments.size == 1 && !parent.typeArguments.isPresent
        }
        val constant = parent as? FieldAccessExpr ?: return false
        if (constant.scope !== use || constant.nameAsString !in constants) return false
        return when (val consumer = constant.parentNode.orElse(null)) {
            is MethodCallExpr -> consumer.scope.orElse(null) === constant && consumer.nameAsString == "toString" &&
                consumer.arguments.isEmpty() && !consumer.typeArguments.isPresent
            is BinaryExpr -> consumer.operator == BinaryExpr.Operator.PLUS &&
                ((consumer.left === constant && consumer.right is StringLiteralExpr) ||
                 (consumer.right === constant && consumer.left is StringLiteralExpr))
            else -> false
        }
    }

    private fun hasCompetingName(node: Node): Boolean =
        node.findAll(SimpleName::class.java).any {
            it.identifier == targetSimple || (it.identifier == ownerSimple && it.parentNode.orElse(null) !is NameExpr)
        }

    private fun safeHierarchy(scope: TypeScope, classes: Map<String, List<TypeScope>>, chain: MutableSet<String>): Boolean {
        val fq = qualify(scope.source.pkg, scope.type.nameAsString)
        if (!chain.add(fq)) return false
        val result = !hasCompetingName(scope.type) && scope.type.findAll(SimpleName::class.java).none {
            it.identifier == ownerSimple && it.parentNode.orElse(null) !is NameExpr
        } && (scope.type.extendedTypes + scope.type.implementedTypes).all { parent ->
            val resolved = boundParent(scope.source, parent, classes) ?: return@all false
            val local = classes[resolved]
            if (local != null) local.size == 1 && safeHierarchy(local.single(), classes, chain)
            else resolved in knownPlatformRoots
        }
        chain.remove(fq)
        return result
    }

    private fun boundParent(source: Source, type: ClassOrInterfaceType, classes: Map<String, List<TypeScope>>): String? {
        val name = type.nameWithScope
        if (name.contains('.')) {
            val first = name.substringBefore('.')
            if (source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == first } ||
                source.unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString == first } ||
                qualify(source.pkg, first) in classes ||
                source.unit.imports.any { !it.isAsterisk && it.name.identifier == first }) return null
            return name.takeIf { it in classes || it in knownPlatformRoots }
        }
        if (source.unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString == name && it.parentNode.orElse(null) !== source.unit
            }) return null
        val imports = source.unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == name }
        if (imports.size == 1) return imports.single().nameAsString
        if (imports.isNotEmpty()) return null
        if (source.unit.imports.any { it.isAsterisk && !it.isStatic }) return null
        val local = qualify(source.pkg, name)
        return when {
            local in classes -> local
            name == "Object" -> "java.lang.Object"
            else -> null
        }
    }

    private fun qualify(pkg: String, simple: String) = if (pkg.isEmpty()) simple else "$pkg.$simple"

    private companion object {
        const val owner = "net.minecraft.util.EnumChatFormatting"
        const val target = "net.minecraft.util.text.TextFormatting"
        const val ownerSimple = "EnumChatFormatting"
        const val targetSimple = "TextFormatting"
        const val rule = "forge189-formatting-text-only"
        val ignored = setOf(".git", ".gradle", "build")
        val knownPlatformRoots = setOf("java.lang.Object", "net.minecraft.item.Item", "net.minecraft.item.ItemFood")
        val constants = ("BLACK DARK_BLUE DARK_GREEN DARK_AQUA DARK_RED DARK_PURPLE GOLD GRAY DARK_GRAY BLUE " +
            "GREEN AQUA RED LIGHT_PURPLE YELLOW WHITE OBFUSCATED BOLD STRIKETHROUGH UNDERLINE ITALIC RESET").split(' ').toSet()
    }
}
