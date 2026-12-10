package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.expr.EnclosedExpr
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

/** Port an immediately delivered immutable text payload; don't infer styled or escaping component behavior. */
internal class ForgePlainPlayerChatPass : Pass {
    override val name = "Forge exact plain player chat dispatch"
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
                    else skipped += "Unparsed Java prevents safe plain chat owner resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { TypeScope(s, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        if (sources.any { s -> s.unit.types.any {
                qualify(s.pkg, it.nameAsString) in nativeTypes
            } }) return PassResult(name, emptyList(), skipped = listOf("Project declares a competing plain chat owner"))
        val customDispatch = sources.any { s ->
            s.unit.findAll(MethodDeclaration::class.java).any { it.nameAsString in methodNames }
        }
        if (customDispatch) return PassResult(name, emptyList(), skipped =
            listOf("Authored player chat dispatch might observe concrete text type"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == oldSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner ||
                unit.imports.any { (!it.isAsterisk && it.name.identifier == targetSimple) ||
                    (it.isStatic && (it.isAsterisk || it.name.identifier in protectedNames)) }) continue
            val names = unit.findAll(SimpleName::class.java)
            if (names.any { it.identifier == targetSimple }) continue
            val oldUses = names.filter { it.identifier == oldSimple }
            if (oldUses.isEmpty()) continue
            val edits = mutableListOf<Edit>()
            for (usage in oldUses) {
                val pair = eligible(unit, source, usage, classes) ?: break
                val r1 = usage.range.orElse(null) ?: break
                val r2 = pair.name.range.orElse(null) ?: break
                val o1 = source.offset(r1, oldSimple) ?: break
                val o2 = source.offset(r2, oldMethod) ?: break
                edits += Edit(o1, Change(source.path, r1.begin.line, "Use exact native plain text constructor",
                    oldSimple, targetSimple, Confidence.HIGH, rule))
                edits += Edit(o2, Change(source.path, r2.begin.line, "Preserve native player chat dispatch func_145747_a",
                    oldMethod, targetMethod, Confidence.HIGH, rule))
            }
            if (edits.size != oldUses.size * 2) continue
            val range = imports.single().name.range.orElse(null) ?: continue
            val offset = source.offset(range, owner) ?: continue
            edits += Edit(offset, Change(source.path, range.begin.line,
                "Relocate exact native plain chat component import", owner, target, Confidence.HIGH, rule))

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

    private fun lexicallyDirect(node: Node, method: MethodDeclaration): Boolean =
        generateSequence<Node>(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .takeWhile { it !== method }
            .none { it is TypeDeclaration<*> || (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) ||
                it is com.github.javaparser.ast.expr.LambdaExpr }

    private fun eligible(unit: CompilationUnit, source: Source, usage: SimpleName,
                         classes: Map<String, List<TypeScope>>): MethodCallExpr? {
        val type = usage.parentNode.orElse(null) as? ClassOrInterfaceType ?: return null
        val component = type.parentNode.orElse(null) as? ObjectCreationExpr ?: return null
        if (component.type !== type || type.scope.isPresent || type.typeArguments.isPresent ||
            component.scope.isPresent || component.typeArguments.isPresent ||
            component.anonymousClassBody.isPresent || component.arguments.size != 1 ||
            !hasStringAnchor(component.arguments.single())) return null
        val dispatch = component.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (dispatch.nameAsString != oldMethod || dispatch.typeArguments.isPresent ||
            dispatch.arguments.size != 1 || dispatch.arguments[0] !== component ||
            (dispatch.parentNode.orElse(null) as? ExpressionStmt)?.expression !== dispatch) return null
        val player = (dispatch.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        val method = dispatch.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val declaring = dispatch.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
            ?: return null
        if (method.parentNode.orElse(null) !== declaring || declaring.parentNode.orElse(null) !== unit ||
            !lexicallyDirect(dispatch, method) || !safeHierarchy(TypeScope(source, declaring), classes, mutableSetOf()))
            return null
        val formal = method.parameters.singleOrNull { it.nameAsString == player } ?: return null
        if (formal.type.asString() != "EntityPlayer" || formal.isVarArgs ||
            method.findAll(VariableDeclarator::class.java).any { it.nameAsString == player } ||
            method.findAll(Parameter::class.java).count { it.nameAsString == player } != 1) return null
        val imp = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == "EntityPlayer" }
        if (imp.size != 1 || imp.single().nameAsString != nativePlayer) return null
        return dispatch
    }

    private fun hasStringAnchor(expr: Expression): Boolean = when (expr) {
        is StringLiteralExpr -> true
        is EnclosedExpr -> hasStringAnchor(expr.inner)
        is BinaryExpr -> expr.operator == BinaryExpr.Operator.PLUS &&
            (hasStringAnchor(expr.left) || hasStringAnchor(expr.right))
        else -> false
    }

    private fun hasCompetingName(node: Node): Boolean =
        node.findAll(SimpleName::class.java).any {
            it.identifier in protectedNames && it.parentNode.orElse(null) !is ClassOrInterfaceType &&
                it.parentNode.orElse(null) !is NameExpr
        }

    private fun safeHierarchy(scope: TypeScope, classes: Map<String, List<TypeScope>>, chain: MutableSet<String>): Boolean {
        val fq = qualify(scope.source.pkg, scope.type.nameAsString)
        if (!chain.add(fq)) return false
        val result = !hasCompetingName(scope.type) && (scope.type.extendedTypes + scope.type.implementedTypes).all { parent ->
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
        const val owner = "net.minecraft.util.ChatComponentText"
        const val target = "net.minecraft.util.text.TextComponentString"
        const val oldSimple = "ChatComponentText"
        const val targetSimple = "TextComponentString"
        const val oldMethod = "addChatMessage"
        const val targetMethod = "sendMessage"
        const val nativePlayer = "net.minecraft.entity.player.EntityPlayer"
        const val rule = "forge189-native-plain-player-chat"
        val nativeTypes = setOf(owner, target, nativePlayer)
        val methodNames = setOf(oldMethod, targetMethod)
        val protectedNames = setOf(oldSimple, targetSimple, "EntityPlayer")
        val ignored = setOf(".git", ".gradle", "build")
        val knownPlatformRoots = setOf("java.lang.Object", "net.minecraft.item.Item", "net.minecraft.item.ItemFood")
    }
}
