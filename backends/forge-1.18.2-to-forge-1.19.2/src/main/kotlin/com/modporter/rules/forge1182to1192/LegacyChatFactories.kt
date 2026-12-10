package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The exact Minecraft chat constructors removed between the source and target profiles. */
internal class LegacyChatFactories(private val supported: Set<String>? = null) : Pass {
    override val name = "Forge chat constructor factories"
    override val order = 10

    private data class Api(val simpleName: String, val factory: String, val rule: String) {
        val sourceType get() = "net.minecraft.network.chat.$simpleName"
    }

    private val apis = listOf(
        Api("TextComponent", "literal", "forge-chat-literal-factory"),
        Api("TranslatableComponent", "translatable", "forge-chat-translatable-factory"),
    ).filter { supported == null || it.simpleName in supported }
    private val component = "net.minecraft.network.chat.Component"
    private val stableReceivers = setOf("append", "setStyle", "withStyle")

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private data class Edit(val start: Int, val end: Int, val text: String)
    private data class Result(val source: String, val changes: List<Change>)
    private class Refusal(message: String) : IllegalArgumentException(message)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parts = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val sourceRoot = parts.last()
        if (parts.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(sourceRoot, NOFOLLOW_LINKS)) return PassResult(name, emptyList())

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val skipped = mutableListOf<String>()
        val changes = mutableListOf<Change>()
        Files.walk(sourceRoot).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val source = Files.readString(file)
                if (apis.none { it.sourceType in source }) continue
                try {
                    val migration = plan(file, source, parser) ?: continue
                    if (apply) Files.writeString(file, migration.source)
                    changes.addAll(migration.changes)
                } catch (e: Refusal) {
                    skipped += "${project.relativize(file)}: ${e.message}"
                }
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }

    private fun plan(file: Path, source: String, parser: JavaParser): Result? {
        if (Regex("\r(?!\n)").containsMatchIn(source)) refuse("unsupported line ending")
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) refuse("cannot resolve constructors in invalid Java")
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports
        val byImport = apis.mapNotNull { api ->
            val matching = imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == api.sourceType }
            if (matching.size > 1) refuse("duplicate legacy chat import")
            matching.singleOrNull()?.let { api to it }
        }.toMap()
        // An explicit old import is the producer identity proof. Wildcard-only and
        // fully-qualified-only cases are left for a symbol-resolved rule.
        if (byImport.isEmpty()) return null
        if (imports.any { imp -> imp.isStatic && byImport.keys.any { imp.nameAsString.startsWith(it.sourceType + ".") } })
            refuse("legacy chat static member")

        val allNames = unit.findAll(SimpleName::class.java).filter { it.findAncestor(ImportDeclaration::class.java).isEmpty }
        val componentImports = imports.filter { !it.isAsterisk && it.name.identifier == "Component" }
        val canonical = componentImports.singleOrNull()?.takeIf { !it.isStatic && it.nameAsString == component }
        if (componentImports.size != (if (canonical == null) 0 else 1))
            refuse("ambiguous Component import")
        val componentNames = allNames.filter { it.identifier == "Component" }
        if (canonical == null && componentNames.isNotEmpty()) refuse("unresolved existing Component name")
        if (componentNames.any { node ->
                val parent = node.parentNode.orElse(null)
                parent is VariableDeclarator || parent is Parameter || parent is TypeDeclaration<*> || parent is TypeParameter
            }) refuse("Component name is locally shadowed")

        val factories = mutableListOf<Edit>()
        val receipts = mutableListOf<Change>()
        for (api in byImport.keys) {
            val calls = unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == api.simpleName }
            val acceptedNames = calls.map { it.type.name }
            if (calls.isEmpty() || allNames.any { n ->
                    n.identifier == api.simpleName && acceptedNames.none { it === n }
                }) refuse("legacy chat concrete type is used outside a constructor")
            for (call in calls) {
                if ((call.type.nameWithScope != api.simpleName && call.type.nameWithScope != api.sourceType) ||
                    call.scope.isPresent || call.anonymousClassBody.isPresent ||
                    call.typeArguments.isPresent || call.type.typeArguments.isPresent ||
                    (if (api.factory == "literal") call.arguments.size != 1 else call.arguments.isEmpty())
                ) refuse("unsupported legacy chat construction")
                var expression: Node = call
                while (expression.parentNode.orElse(null) is EnclosedExpr) expression = expression.parentNode.get()
                val parent = expression.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === expression && parent.nameAsString !in stableReceivers)
                    refuse("constructor chains into an unverified concrete member")
                if (parent is VariableDeclarator && parent.type.isVarType)
                    refuse("var would change the inferred concrete type")
                val range = call.range.orElseThrow()
                val start = source.offset(range.begin)
                val end = source.offset(call.type.range.orElseThrow().end) + 1
                val previous = source.substring(start, end)
                val matchingPrefix = Regex("""new[ \t\r\n]+${Regex.escape(call.type.nameWithScope)}""")
                if (!matchingPrefix.matches(previous)) refuse("comments or unusual tokens in constructor prefix")
                val next = "Component.${api.factory}"
                factories += Edit(start, end, next)
                receipts += Change(file, range.begin.line, "Use the target Component factory", previous, next,
                    Confidence.MEDIUM, api.rule)
            }
        }
        val importEdits = byImport.values.sortedBy { it.range.orElseThrow().begin }.mapIndexed { i, node ->
            val range = node.range.orElseThrow()
            val start = source.offset(range.begin)
            val end = source.offset(range.end) + 1
            val previous = source.substring(start, end)
            // Dropping comments attached inside an import would sever user metadata.
            if (previous.contains("/*") || previous.contains("//")) refuse("comment inside legacy chat import")
            Edit(start, end, if (i == 0 && canonical == null) "import $component;" else "")
        }
        val result = (factories + importEdits).sortedByDescending(Edit::start)
            .fold(source) { body, edit -> body.replaceRange(edit.start, edit.end, edit.text) }
        return Result(result, receipts)
    }

    private fun String.offset(position: Position): Int {
        var start = 0
        repeat(position.line - 1) {
            val next = indexOf('\n', start)
            if (next < 0) refuse("ambiguous Java token position")
            start = next + 1
        }
        return start + position.column - 1
    }

    private fun refuse(reason: String): Nothing = throw Refusal(reason)
}
