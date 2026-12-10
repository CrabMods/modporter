package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.resolution.UnsolvedSymbolException
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Native thorns source factory and its exact optional fire-mark chain; never rewrite the damage callback. */
internal class Forge1165ThornsFactoryPass(private val inputs: Path?) : Pass {
    override val name = "Forge typed native thorns source factory"
    override val order = 14
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private data class Side(val owner: String, val entity: String, val factory: String, val fire: String) {
        private val t get() = "L"+owner.replace('.', '/')+";"
        val factoryDesc get() = "(L"+entity.replace('.', '/')+";)"+t
        val fireDesc get() = "()"+t
    }
    private val old = Side("net.minecraft.util.DamageSource", "net.minecraft.entity.Entity",
        "causeThornsDamage", "setFireDamage")
    private val next = Side("net.minecraft.world.damagesource.DamageSource", "net.minecraft.world.entity.Entity",
        "thorns", "setIsFire")

    private fun api(root: Path, role: String): JarTypeSolver {
        val jar = root.resolve(role + "-named.jar")
        val receipt = root.resolve(role + "-named.jar.sha256")
        require(Files.isRegularFile(jar, NOFOLLOW_LINKS) && Files.isRegularFile(receipt, NOFOLLOW_LINKS)) {
            "Missing named API or digest: " + role
        }
        val expected = Files.readString(receipt).trim()
        val hash = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(jar).use { f ->
            val buf = ByteArray(65536)
            while (true) {
                val n = f.read(buf)
                if (n < 0) break
                hash.update(buf, 0, n)
            }
        }
        require(expected.matches(Regex("[a-f0-9]{64}")) && HexFormat.of().formatHex(hash.digest()) == expected) {
            "Named API SHA-256 mismatch: " + role
        }
        return JarTypeSolver(jar)
    }


    private fun matches(m: ResolvedMethodDeclaration, s: Side, static: Boolean): Boolean =
        m.declaringType().qualifiedName == s.owner && m.isStatic == static && !m.isAbstract &&
            m.accessSpecifier() == AccessSpecifier.PUBLIC &&
            m.name == (if (static) s.factory else s.fire) &&
            m.toDescriptor() == (if (static) s.factoryDesc else s.fireDesc)

    private fun typedQualifier(q: Expression): Boolean {
        if (q.comment.isPresent || q.allContainedComments.isNotEmpty()) return false
        var left = q
        while (left is FieldAccessExpr) left = left.scope
        if (left !is NameExpr) return false
        // Java does evaluate instance-qualified static receivers. Reject all expression/value receivers.
        return try { left.resolve(); false } catch (_: UnsolvedSymbolException) { true }
    }

    private data class Edit(val factory: MethodCallExpr, val mark: MethodCallExpr?)

    private fun process(project: Path, write: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main")
        val java = main.resolve("java")
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val receipts = inputs?.resolve("forge1165to1182") ?: return PassResult(name, emptyList(),
            skipped = listOf("Native thorns factory requires explicitly paired named API receipts"))
        return try {
            require(listOf(src, main, java, receipts).none(Files::isSymbolicLink)) { "Ambiguous source or named API roots" }
            val local = JavaParserTypeSolver(java)
            require(listOf(old.owner, old.entity, next.owner, next.entity).none { local.tryToSolveType(it).isSolved }) {
                "Project shadows a canonical thorns factory type"
            }
            val from = CombinedTypeSolver(api(receipts, "source"), ReflectionTypeSolver())
            val into = CombinedTypeSolver(api(receipts, "target"), ReflectionTypeSolver())
            for ((solver, s) in listOf(from to old, into to next)) {
                val owner = solver.solveType(s.owner)
                solver.solveType(s.entity)
                require(owner.declaredMethods.count { matches(it, s, true) } == 1 &&
                    owner.declaredMethods.count { matches(it, s, false) } == 1) {
                    "Exact native thorns factory and fire-mark method are not available: " + s.owner
                }
            }
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(JavaSymbolSolver(CombinedTypeSolver(local, from))))
            val changes = mutableListOf<Change>()
            val skips = mutableListOf<String>()
            val render = linkedMapOf<Path, String>()
            Files.walk(java).use { all ->
                all.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted()
                    .forEach { file ->
                        val result = parser.parse(file)
                        require(result.isSuccessful) { "Unparseable source: " + file }
                        val unit = LexicalPreservingPrinter.setup(result.result.orElseThrow())
                        val imported = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == old.owner }
                        val edits = unit.findAll(MethodCallExpr::class.java).mapNotNull { call ->
                            if (call.nameAsString != old.factory || call.arguments.size != 1 ||
                                call.typeArguments.isPresent || call.name.comment.isPresent ||
                                call.name.allContainedComments.isNotEmpty()) return@mapNotNull null
                            // Work only on type-qualified calls; preserve every actor expression.
                            val scope = call.scope.orElse(null) ?: return@mapNotNull null
                            if (scope.toString() != old.owner &&
                                (scope.toString() != "DamageSource" || imported.size != 1)) return@mapNotNull null
                            try {
                                if (!typedQualifier(scope) || !matches(call.resolve(), old, true)) return@mapNotNull null
                                val parent = call.parentNode.orElse(null) as? MethodCallExpr
                                if (parent != null && parent.scope.orElse(null) === call) {
                                    if (parent.nameAsString != old.fire || parent.arguments.isNotEmpty() ||
                                        parent.typeArguments.isPresent || parent.name.comment.isPresent ||
                                        parent.name.allContainedComments.isNotEmpty() ||
                                        !matches(parent.resolve(), old, false)) {
                                        skips += file.toString()+": unresolved native thorns fluent chain"
                                        return@mapNotNull null
                                    }
                                    Edit(call, parent)
                                } else Edit(call, null)
                            } catch (e: Exception) {
                                skips += file.toString()+": exact typed thorns binding unavailable"
                                null
                            }
                        }
                        if (edits.isEmpty()) return@forEach
                        for ((call, mark) in edits) {
                            val expression = mark ?: call
                            val before = expression.toString()
                            call.setScope(StaticJavaParser.parseExpression<Expression>(next.owner))
                            call.setName(next.factory)
                            mark?.setName(next.fire)
                            changes += Change(file, call.begin.map { it.line }.orElse(1),
                                "Relocate exact native thorns factory and proven optional fire mark; keep original actor",
                                before, expression.toString(), Confidence.HIGH, "forge1165-forge1182-thorns-factory")
                        }
                        // Other old-side type declarations may still need their own migration. Do not
                        // block these known expressions or delete imports needed by untouched declarations.
                        val keep = unit.findAll(SimpleName::class.java).any { n ->
                            n.identifier == "DamageSource" &&
                                n.findAncestor(com.github.javaparser.ast.ImportDeclaration::class.java).isEmpty &&
                                edits.none { e -> e.factory.scope.get().findAll(SimpleName::class.java).any { it === n } }
                        }
                        if (!keep) imported.forEach { it.remove() }
                        render[file] = LexicalPreservingPrinter.print(unit)
                    }
            }
            if (write) for ((file, text) in render) Files.writeString(file, text)
            PassResult(name, changes, skipped = skips)
        } catch (e: Exception) {
            PassResult(name, emptyList(), skipped = listOf("Native thorns ABI not proven: " + (e.message ?: e.javaClass.simpleName)))
        }
    }
}
