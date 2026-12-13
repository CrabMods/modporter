package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Moves the native signature without replacing or changing the static type of the old in-place list view. */
internal class ForgeLootListAbi : Pass {
    override val name = "Forge in-place loot list signature"
    override val order = 18
    private var ordinaryOutput: ProjectCopy.PortOutput? = null

    @JvmSynthetic
    internal fun forOutput(output: ProjectCopy.PortOutput): ForgeLootListAbi {
        ordinaryOutput = output
        return this
    }

    private val legacy = "List<ItemStack>"
    private val native = "it.unimi.dsi.fastutil.objects.ObjectArrayList<ItemStack>"
    private val newName = "modporterNativeLoot"
    private val names = mapOf(
        "LootModifier" to "net.minecraftforge.common.loot.LootModifier",
        "LootContext" to "net.minecraft.world.level.storage.loot.LootContext",
        "ItemStack" to "net.minecraft.world.item.ItemStack",
        "List" to "java.util.List",
    )
    private data class Edit(val start: Int, val end: Int, val value: String)
    private class Refusal : IllegalArgumentException()
    private fun requireShape(ok: Boolean) { if (!ok) throw Refusal() }

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parents = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = parents.last()
        if (parents.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (names.getValue("LootModifier") !in text || "doApply" !in text) continue
                try {
                    val (edits, receipts) = plan(text, file, parser)
                    if (apply && edits.isNotEmpty()) {
                        val rewritten = edits.sortedByDescending(Edit::start).fold(text) { source, edit ->
                            source.replaceRange(edit.start, edit.end, edit.value)
                        }
                        val sink = ordinaryOutput
                        if (sink == null) Files.writeString(file, rewritten) else sink.writeString(file, rewritten)
                    }
                    changes.addAll(receipts)
                } catch (_: Refusal) {
                    skipped += "${project.relativize(file)}: unsupported in-place loot list shape"
                }
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }

    private fun plan(text: String, file: Path, parser: JavaParser): Pair<List<Edit>, List<Change>> {
        requireShape(!Regex("\\r(?!\\n)").containsMatchIn(text))
        val parsed = parser.parse(text)
        requireShape(parsed.isSuccessful)
        val unit = parsed.result.orElseThrow()
        val methods = unit.findAll(MethodDeclaration::class.java)
        val candidates = methods.filter { it.nameAsString == "doApply" && it.typeAsString == legacy &&
            it.parameters.map { p -> p.typeAsString } == listOf(legacy, "LootContext") }
        if (candidates.isEmpty()) return emptyList<Edit>() to emptyList()
        // Do not split an unresolved legacy serializer migration into a list-only edit.
        if (unit.findAll(SimpleName::class.java).any { it.identifier == "GlobalLootModifierSerializer" })
            throw Refusal()
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
        val typeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        requireShape("it" !in typeNames && unit.findAll(SimpleName::class.java).none { it.identifier == newName } &&
            names.all { (simple, qualified) -> simple !in typeNames && imports[simple]?.singleOrNull()?.nameAsString == qualified })
        fun lineStart(p: Position): Int {
            var start = 0
            repeat(p.line - 1) { start = text.indexOf('\n', start) + 1 }
            return start
        }
        fun offset(p: Position) = lineStart(p) + p.column - 1
        fun edit(node: Node, value: String): Edit {
            val range = node.range.orElseThrow()
            val from = offset(range.begin)
            val until = offset(range.end) + 1
            val token = text.substring(from, until)
            requireShape("/*" !in token && "//" !in token)
            return Edit(from, until, value)
        }
        val edits = mutableListOf<Edit>()
        val receipts = mutableListOf<Change>()
        for (method in candidates) {
            val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: throw Refusal()
            val parent = owner.extendedTypes.singleOrNull() ?: throw Refusal()
            requireShape(parent.nameWithScope == "LootModifier" &&
                method.annotations.any { it.nameAsString == "Override" } &&
                (method.isPublic || method.isProtected) && !method.isStatic &&
                owner.methods.count { it.nameAsString == "doApply" } == 1)
            val original = method.parameters.first()
            val oldName = original.nameAsString
            val body = method.body.orElse(null) ?: throw Refusal()
            requireShape(!original.isVarArgs && original.annotations.isEmpty() &&
                body.findAll(VariableDeclarator::class.java).none { it.nameAsString == oldName } &&
                body.findAll(Parameter::class.java).none { it.nameAsString == oldName })
            for (use in body.findAll(NameExpr::class.java).filter { it.nameAsString == oldName }) {
                var expr: Node = use
                while (expr.parentNode.orElse(null) is EnclosedExpr) expr = expr.parentNode.get()
                val scope = expr.parentNode.orElse(null)
                requireShape(!(scope is AssignExpr && scope.target === expr) &&
                    scope !is CastExpr && scope !is InstanceOfExpr &&
                    !(scope is MethodCallExpr && scope.nameAsString == "getClass") &&
                    !(scope is MethodReferenceExpr && scope.identifier == "getClass"))
            }
            val returnedNames = body.findAll(ReturnStmt::class.java).filter {
                it.findAncestor(MethodDeclaration::class.java).orElse(null) === method &&
                    it.findAncestor(LambdaExpr::class.java).isEmpty
            }.map { ret ->
                // Parentheses do not change identity. Edit the name alone to retain comments and grouping.
                var value = ret.expression.orElse(null) ?: throw Refusal()
                while (value is EnclosedExpr) value = value.inner
                requireShape((value as? NameExpr)?.nameAsString == oldName)
                value
            }
            requireShape(returnedNames.isNotEmpty())
            val open = body.begin.orElseThrow()
            val at = offset(open) + 1
            val start = body.statements.firstOrNull()?.begin?.orElse(null)
            requireShape(text.getOrNull(at - 1) == '{')
            val separator = if (start != null && start.line > open.line) {
                val indent = text.substring(lineStart(start), offset(start))
                requireShape(indent.all { it == ' ' || it == '\t' })
                (if ("\r\n" in text) "\r\n" else "\n") + indent
            } else " "
            edits += edit(method.type, native)
            edits += edit(original.type, native)
            edits += edit(original.name, newName)
            edits += Edit(at, at, "${separator}final $legacy $oldName = $newName;")
            for (value in returnedNames) edits += edit(value, newName)
            receipts += Change(file, method.begin.orElseThrow().line, "Keep old List overloads and return the native object unchanged",
                "doApply($legacy, LootContext)", "doApply($native, LootContext)", Confidence.MEDIUM, "forge-loot-list-abi")
        }
        return edits to receipts
    }
}
