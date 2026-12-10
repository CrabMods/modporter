package com.modporter.rules.backport
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ReturnStmt
/** Caller must prove the superclass has the corresponding modern and legacy native provider ABI. */
internal object Forge1192SynchronousDatagenEnvelope {
    private val type = Regex("""CompletableFuture\s*<\s*\?\s*>""")
    private val id = """[a-zA-Z_$][a-zA-Z0-9_$]*"""
    private val callback = Regex("""\{\s*CompletableFuture\s*<\s*\?\s*>\s+($id)\s*=\s*super\.run\(\s*($id)\s*\)\s*;\s*(?:(//[ \t]*)?\1[ \t]*=[ \t]*($id)\(\s*\1\s*,\s*\2\s*\)\s*;\s*)?return\s+\1\s*;\s*\}""")
    private val accumulation = Regex("""ImmutableList\.Builder\s*<\s*CompletableFuture\s*<\s*\?\s*>\s*>\s+($id)\s*=\s*new\s+ImmutableList\.Builder\s*<>\s*\(\s*\)\s*;""")
    private val direct = Regex("""\{\s*return\s+super\.run\(\s*($id)\s*\)\s*;\s*\}""")
    fun rewrite(source: String, verifiedProviderOwner: String): String? {
        val ast = runCatching { StaticJavaParser.parse(source) }.getOrNull() ?: return null
        val imports = ast.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }
        if (!imports.containsAll(listOf("net.minecraft.data.CachedOutput", "java.util.concurrent.CompletableFuture"))) return null
        val owner = ast.types.singleOrNull()?.takeIf { it.isClassOrInterfaceDeclaration }?.asClassOrInterfaceDeclaration() ?: return null
        val supertype = owner.extendedTypes.singleOrNull() ?: return null
        val parent = supertype.nameWithScope
        val simpleParent = verifiedProviderOwner.substringAfterLast('.')
        if (parent != verifiedProviderOwner && (parent != simpleParent ||
            imports.count { it.substringAfterLast('.') == simpleParent } != 1 || verifiedProviderOwner !in imports)) return null
        if (ast.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { it.nameAsString == simpleParent } ||
            ast.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString == simpleParent }) return null
        val shadow = setOf("DataProvider", "CompletableFuture", "ImmutableList", "CachedOutput")
        if (ast.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).any { it.nameAsString in shadow } ||
            ast.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString in shadow } ||
            ast.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString in shadow } ||
            ast.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString in shadow }) return null
        val run = owner.getMethodsByName("run").singleOrNull()?.takeIf {
            it.isPublic && !it.isStatic && it.annotations.any { a -> a.nameAsString == "Override" } &&
            it.thrownExceptions.isEmpty() && type.matches(it.typeAsString) && it.parameters.size == 1 &&
            it.getParameter(0).typeAsString == "CachedOutput" && !it.getParameter(0).isVarArgs && it.body.isPresent
        } ?: return null
        val lines = listOf(0) + source.indices.filter { source[it] == '\n' }.map { it + 1 }
        fun span(n: Node): IntRange {
            val r = n.range.orElseThrow()
            return (lines[r.begin.line - 1] + r.begin.column - 1)..(lines[r.end.line - 1] + r.end.column - 1)
        }
        fun raw(n: Node) = source.substring(span(n))
        val rb = run.body.orElseThrow()
        val m = callback.matchEntire(raw(rb))
        val cache = m?.groupValues?.get(2) ?: direct.matchEntire(raw(rb))?.groupValues?.get(1) ?: return null
        if (run.getParameter(0).nameAsString != cache) return null
        val dormant = m?.groupValues?.get(3).orEmpty()
        val name = m?.groupValues?.get(4).orEmpty()
        // A live concurrent fan-out needs a distinct failure/order proof.
        if (name.isNotEmpty() && dormant.isEmpty()) return null
        val edits = mutableListOf(span(run.type) to "void")
        val call = if (name.isEmpty()) "" else "\n        " + dormant + name + "(" + cache + ");"
        edits += span(rb) to ("throws java.io.IOException {\n        super.run(" + cache + ");" + call + "\n    }")
        if (name.isNotEmpty()) {
            if (!imports.containsAll(listOf("net.minecraft.data.DataProvider", "com.google.common.collect.ImmutableList"))) return null
            val h = owner.getMethodsByName(name).singleOrNull()?.takeIf {
                it.isPrivate && !it.isStatic && it.thrownExceptions.isEmpty() && type.matches(it.typeAsString) &&
                it.parameters.size == 2 && type.matches(it.getParameter(0).typeAsString) &&
                it.getParameter(1).typeAsString == "CachedOutput" &&
                it.parameters.none { p -> p.isVarArgs || p.annotations.isNotEmpty() } && it.body.isPresent
            } ?: return null
            if (ast.findAll(MethodCallExpr::class.java).count { it.nameAsString == name } != if (dormant.isEmpty()) 1 else 0) return null
            val future = h.getParameter(0).nameAsString
            val out = h.getParameter(1).nameAsString
            val body = h.body.orElseThrow()
            if (body.statements.size != 4 || !body.getStatement(2).isForEachStmt) return null
            val b = accumulation.matchEntire(raw(body.getStatement(0)))?.groupValues?.get(1) ?: return null
            val bk = Regex.escape(b)
            val fk = Regex.escape(future)
            if (!Regex("""$bk\s*\.\s*add\(\s*$fk\s*\)\s*;""").matches(raw(body.getStatement(1)))) return null
            if (!Regex("""return\s+CompletableFuture\.allOf\(\s*$bk\.build\(\s*\)\.toArray\(\s*CompletableFuture\[\]::new\s*\)\s*\)\s*;""").matches(raw(body.getStatement(3)))) return null
            val loop = body.getStatement(2).asForEachStmt()
            val block = loop.body.takeIf { it.isBlockStmt }?.asBlockStmt() ?: return null
            val use = block.statements.lastOrNull()?.takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression
                ?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return null
            if (use.scope.map { it.toString() }.orElse("") != b || use.nameAsString != "add" || use.arguments.size != 1) return null
            val save = use.getArgument(0).takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return null
            if (save.scope.map { it.toString() }.orElse("") != "DataProvider" || save.nameAsString != "saveStable" ||
                save.arguments.size != 3 || !save.getArgument(0).isNameExpr || save.getArgument(0).asNameExpr().nameAsString != out) return null
            if (loop.findAll(NameExpr::class.java).count { it.nameAsString == b } != 1 ||
                loop.findAll(NameExpr::class.java).any { it.nameAsString == future } ||
                loop.findAll(ReturnStmt::class.java).isNotEmpty() ||
                loop.findAll(MethodCallExpr::class.java).count { it.nameAsString == "saveStable" } != 1) return null
            val start = span(h.getParameter(0))
            val end = span(h.getParameter(1)).first
            if (source.substring(start.last + 1, end).trim() != ",") return null
            edits += span(h.type) to "void"
            edits += (start.first until end) to ""
            val brace = span(body).first
            edits += (brace..brace) to "throws java.io.IOException {"
            for (i in listOf(0, 1, 3)) edits += span(body.getStatement(i)) to ""
            edits += span(use) to raw(save)
        }
        var result = source
        for ((r, replacement) in edits.sortedByDescending { it.first.first }) result = result.replaceRange(r, replacement)
        // Validate parsed output; unused imports are harmless and source-preserving.
        if (!runCatching { StaticJavaParser.parse(result) }.isSuccess) return null
        return result
    }
}
