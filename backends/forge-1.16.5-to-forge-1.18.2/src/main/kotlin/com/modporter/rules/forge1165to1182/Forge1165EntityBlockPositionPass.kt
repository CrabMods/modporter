package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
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

/** Read native cached block position. This is not a hand-built BlockPos or an absolute axis location. */
internal class Forge1165EntityBlockPositionPass(private val inputs: Path?) : Pass {
    override val name = "Forge typed cached block position"
    override val order = 17
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)
    private val beforeOwner = "net.minecraft.entity.Entity"
    private val afterOwner = "net.minecraft.world.entity.Entity"
    private val oldDesc = "()Lnet/minecraft/util/math/BlockPos;"
    private val targetDesc = "()Lnet/minecraft/core/BlockPos;"
    private val receivers = mapOf(
        beforeOwner to afterOwner,
        "net.minecraft.entity.LivingEntity" to "net.minecraft.world.entity.LivingEntity",
        "net.minecraft.entity.player.PlayerEntity" to "net.minecraft.world.entity.player.Player"
    )
    private val moves = mapOf("getPosition" to "blockPosition")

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

    private fun matches(m: ResolvedMethodDeclaration, owner: String, name: String): Boolean =
        m.declaringType().qualifiedName == owner && m.name == name && m.toDescriptor() == (if (owner == beforeOwner) oldDesc else targetDesc) &&
            !m.isStatic && !m.isAbstract && m.accessSpecifier() == AccessSpecifier.PUBLIC

    private class UnitSource(val path: Path, val unit: CompilationUnit)
    private data class Rename(val file: UnitSource, val call: MethodCallExpr, val next: String)

    private fun process(project: Path, write: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main")
        val root = main.resolve("java")
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val pinned = inputs?.resolve("forge1165to1182") ?: return PassResult(name, emptyList(), skipped =
            listOf("Block position require --named-api-inputs with source and target named jars"))
        return try {
            require(listOf(src, main, root, pinned).none(Files::isSymbolicLink)) { "Ambiguous source or API roots" }
            val local = JavaParserTypeSolver(root)
            require((receivers.keys + receivers.values + listOf("net.minecraft.util.math.BlockPos","net.minecraft.core.BlockPos"))
                    .none { local.tryToSolveType(it).isSolved }) {
                "Project shadows standard Entity owner"
            }
            val oldSurface = CombinedTypeSolver(api(pinned, "source"), ReflectionTypeSolver())
            val old = CombinedTypeSolver(local, oldSurface)
            val target = CombinedTypeSolver(api(pinned, "target"), ReflectionTypeSolver())
            val targetType = target.solveType(afterOwner)
            require(oldSurface.solveType(beforeOwner).declaredMethods.count { matches(it, beforeOwner, "getPosition") } == 1) {
                "Authentic source block position getter is not present"
            }
            require(targetType.declaredMethods.count { matches(it, afterOwner, "blockPosition") } == 1) {
                "Authentic target block position getter is not present"
            }
            val parser = JavaParser(ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(JavaSymbolSolver(old)))
            val units = Files.walk(root).use { files ->
                files.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }
                    .sorted().map { path ->
                        val parsed = parser.parse(path)
                        require(parsed.isSuccessful) { "Unparseable source: " + path }
                        UnitSource(path, LexicalPreservingPrinter.setup(parsed.result.orElseThrow()))
                    }.toList()
            }

            val plan = mutableListOf<Rename>()
            val skipped = mutableListOf<String>()
            for (u in units) for (call in u.unit.findAll(MethodCallExpr::class.java)) {
                val next = moves[call.nameAsString] ?: continue
                if (call.arguments.isNotEmpty() || call.typeArguments.isPresent ||
                    call.name.comment.isPresent || call.name.allContainedComments.isNotEmpty()) continue
                val from = try { call.resolve() } catch (e: Exception) {
                    skipped += u.path.toString() + ": could not prove exact cached block-position call: " + call.toString()
                    continue
                }
                if (!matches(from, beforeOwner, call.nameAsString)) continue
                require(call.scope.isPresent && !call.scope.get().isSuperExpr) { "Implicit or super entity receiver requires a separate contract" }
                val carrier = call.scope.get().calculateResolvedType()
                if (!carrier.isReferenceType) continue
                val mappedReceiver = receivers[carrier.asReferenceType().qualifiedName] ?: continue
                val counterpart = target.tryToSolveType(mappedReceiver)
                if (!counterpart.isSolved || (mappedReceiver != afterOwner && counterpart.correspondingDeclaration
                        .allAncestors.none { it.qualifiedName == afterOwner })) {
                    skipped += u.path.toString() + ": exact mapped entity receiver hierarchy unavailable"
                    continue
                }
                plan += Rename(u, call, next)
            }
            if (plan.isEmpty()) return PassResult(name, emptyList(), skipped = skipped)

            // An old or new local virtual override can affect the same dynamically dispatched native state.
            // Refuse the whole family rather than rewrite callers around an unported override.
            val watched = moves.keys + moves.values
            val extras = Files.list(src).use { dirs ->
                dirs.filter { it != main }.anyMatch { dir ->
                    val java = dir.resolve("java")
                    Files.isDirectory(java, NOFOLLOW_LINKS) && Files.walk(java).use { paths ->
                        paths.anyMatch { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }
                    }
                }
            }
            require(!extras) { "Additional conventional Java sources are not proven free of overrides" }
            for (u in units) {
                for (s in u.unit.findAll(StringLiteralExpr::class.java)) {
                    val value = s.asString()
                    require(moves.keys.none { oldName -> value == oldName || value.contains(oldName + oldDesc) }) {
                        "Block position descriptor used reflectively or in a mixin requires a separate contract"
                    }
                }
                for (m in u.unit.findAll(MethodDeclaration::class.java).filter {
                    it.nameAsString in watched && it.parameters.isEmpty() && !it.isStatic
                }) {
                    if (m.resolve().toDescriptor() !in setOf(oldDesc, targetDesc)) continue
                    val parent = m.parentNode.orElse(null)
                    if (parent is ObjectCreationExpr && parent.anonymousClassBody.isPresent) {
                        val base = parent.type.resolve().asReferenceType()
                        val hierarchy = listOf(base.qualifiedName) + base.typeDeclaration.orElseThrow().allAncestors.map { it.qualifiedName }
                        require(beforeOwner !in hierarchy && afterOwner !in hierarchy) { "Anonymous Entity block-position override" }
                    }
                    val owner = m.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    val ancestry = owner.resolve().allAncestors.map { it.qualifiedName }
                    require(beforeOwner !in ancestry && afterOwner !in ancestry) {
                        "Project declares an Entity block-position override: " + owner.nameAsString + "." + m.nameAsString
                    }
                    require(owner.annotations.none { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") }) {
                        "Mixin block-position access needs a separate dispatch contract"
                    }
                }
                for (ref in u.unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in moves }) {
                    val m = ref.resolve()
                    require(!matches(m, beforeOwner, ref.identifier)) { "Unported typed Entity method reference: " + ref }
                }
            }
            val changes = plan.map { edit ->
                val call = edit.call
                val before = call.toString()
                val line = call.begin.map { it.line }.orElse(1)
                call.setName(edit.next)
                Change(edit.file.path, line, "Rename native cached block-position getter; preserve original coordinate object and receiver",
                    before, call.toString(), Confidence.HIGH, "forge1165-forge1182-entity-block-position")
            }
            val outputs = plan.map { it.file }.distinct().associate { it.path to LexicalPreservingPrinter.print(it.unit) }
            if (write) for ((path, content) in outputs) Files.writeString(path, content)
            PassResult(name, changes, skipped = skipped)
        } catch (e: Exception) {
            PassResult(name, emptyList(), skipped = listOf("Block position call graph not closed: " +
                (e.message ?: e.javaClass.simpleName)))
        }
    }
}
