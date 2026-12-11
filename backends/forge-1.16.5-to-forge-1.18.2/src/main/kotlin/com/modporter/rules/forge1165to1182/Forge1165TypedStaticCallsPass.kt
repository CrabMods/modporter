package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.UnsolvedSymbolException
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
import java.util.IdentityHashMap

/** Owner/descriptor contracts, not mod rules. This initial rule moves type-qualified static calls only. */
internal class Forge1165TypedStaticCallsPass(
    private val inputs: Path?,
    private val exactClampProfileSelected: Boolean = false,
    private val exactFloatClampProfileSelected: Boolean = false,
    private val exactDoubleClampProfileSelected: Boolean = false,
    private val exactIntClampProfileSelected: Boolean = false,
    private val exactRecoveredFloatingClampProfileSelected: Boolean = false,
) : Pass {
    override val name = "Forge 1.16.5 to 1.18.2 typed static API"
    override val order = 2
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)
    override fun isApplicable(projectDir: Path) =
        Files.isDirectory(projectDir.resolve("src/main/java"), NOFOLLOW_LINKS)

    private data class Edge(val source: String, val method: String, val descriptor: String, val target: String)
    private val edges = Forge1165NativeStaticMathContracts.legacyDefault.map {
        Edge(Forge1165NativeStaticMathContracts.sourceOwner, it.name, it.descriptor(), Forge1165NativeStaticMathContracts.targetOwner)
    }

    // No textual guessing: use exact primitive JVM descriptors after source resolution.
    private fun primitive(name: String): String? = when (name) {
        "boolean" -> "Z"; "byte" -> "B"; "char" -> "C"; "short" -> "S"
        "int" -> "I"; "long" -> "J"; "float" -> "F"; "double" -> "D"; "void" -> "V"
        else -> null
    }

    private fun descriptor(method: ResolvedMethodDeclaration): String? {
        val ret = primitive(method.returnType.describe()) ?: return null
        val args = (0 until method.numberOfParams).map { primitive(method.getParam(it).type.describe()) ?: return null }
        return args.joinToString("", "(", ")") + ret
    }

    private fun matching(method: ResolvedMethodDeclaration, owner: String, edge: Edge) =
        method.name == edge.method && method.declaringType().qualifiedName == owner &&
            method.isStatic && method.accessSpecifier() == AccessSpecifier.PUBLIC && descriptor(method) == edge.descriptor

    private fun readPin(dir: Path, name: String): Path {
        val jar = dir.resolve(name)
        val checksum = dir.resolve("$name.sha256")
        require(Files.isRegularFile(jar, NOFOLLOW_LINKS) && Files.isRegularFile(checksum, NOFOLLOW_LINKS)) {
            "Missing named classpath JAR or receipt: $name"
        }
        val expected = Files.readString(checksum).trim()
        require(expected.matches(Regex("[a-f0-9]{64}"))) { "Expected one SHA-256 for $name" }
        val md = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(jar).use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        require(HexFormat.of().formatHex(md.digest()) == expected) { "Named classpath SHA-256 mismatch for $name" }
        return jar
    }

    private fun process(project: Path, write: Boolean): PassResult {
        val root = project.resolve("src/main/java")
        if (!isApplicable(project)) return PassResult(name, emptyList())
        val dir = inputs?.resolve("forge1165to1182")
            ?: return PassResult(name, emptyList(), skipped = listOf(
                "Typed static API needs --named-api-inputs with forge1165to1182 source/target named classpath receipts"))
        return try {
            val old = readPin(dir, "source-named.jar")
            val new = readPin(dir, "target-named.jar")
            val local = JavaParserTypeSolver(root)
            val source = CombinedTypeSolver(local, JarTypeSolver(old), ReflectionTypeSolver())
            val target = JarTypeSolver(new)
            val proven = edges.filter { edge ->
                target.tryToSolveType(edge.target).let { proof ->
                    !local.tryToSolveType(edge.source).isSolved && !local.tryToSolveType(edge.target).isSolved && proof.isSolved && proof.correspondingDeclaration.declaredMethods.count { matching(it, edge.target, edge) } == 1
                }
            }
            val parser = JavaParser(ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(JavaSymbolSolver(source)))
            val changes = mutableListOf<Change>()
            val skipped = mutableListOf<String>()
            val outputs = linkedMapOf<Path, String>()
            val javaFiles = Files.walk(root).use { paths ->
                paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted().toList()
            }
            for (path in javaFiles) {
                val parsed = parser.parse(path)
                require(parsed.isSuccessful) { "Unparseable Java: $path" }
                val unit = parsed.result.orElseThrow()
                LexicalPreservingPrinter.setup(unit)
                for ((owner, rules) in proven.groupBy { it.source }) {
                    val simple = owner.substringAfterLast('.')
                    val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == owner }
                    if (unit.imports.any { it.isStatic && (it.nameAsString == owner || it.nameAsString.startsWith(owner + ".")) }) {
                        skipped += "$path: static import of $owner requires a separate contract"
                        continue
                    }
                    // The explicit authoritative profile owns this method contract only. Keep any
                    // independently unsupported static imports and all other contracts visible.
                    val active = when {
                        exactClampProfileSelected -> rules.filterNot {
                            it.source == Forge1165NativeStaticMathContracts.sourceOwner && it.method == "clamp"
                        }
                        exactRecoveredFloatingClampProfileSelected -> rules.filterNot {
                            it.source == Forge1165NativeStaticMathContracts.sourceOwner &&
                                it.method == "clamp" && it.descriptor in setOf("(FFF)F", "(DDD)D")
                        }
                        exactIntClampProfileSelected -> rules.filterNot {
                            it.source == Forge1165NativeStaticMathContracts.sourceOwner &&
                                it.method == "clamp" && it.descriptor == "(III)I"
                        }
                        exactFloatClampProfileSelected || exactDoubleClampProfileSelected -> {
                            val exact = if(exactFloatClampProfileSelected) Forge1165NativeStaticMathContracts.floatClamp
                                else Forge1165NativeStaticMathContracts.doubleClamp
                            rules.filterNot {
                                it.source == Forge1165NativeStaticMathContracts.sourceOwner &&
                                    it.method == exact.name && it.descriptor == exact.descriptor()
                            }
                        }
                        else -> rules
                    }
                    if (active.isEmpty()) continue
                    var blockedDefaultOverload = false
                    val calls = unit.findAll(MethodCallExpr::class.java).mapNotNull { call ->
                        val scope = call.scope.orElse(null) ?: return@mapNotNull null
                        if (scope.toString() != owner && (imports.size != 1 || scope.toString() != simple)) return@mapNotNull null
                        if (active.none { it.method == call.nameAsString }) return@mapNotNull null
                        // Do not drop a Java expression receiver: even a static invocation evaluates it.
                        var qualifier = scope
                        while (qualifier is FieldAccessExpr) qualifier = qualifier.scope
                        val left = qualifier as? NameExpr ?: return@mapNotNull null
                        val isTypeQualifier = try { left.resolve(); false } catch (_: UnsolvedSymbolException) { true }
                        if (!isTypeQualifier) return@mapNotNull null
                        val resolved = try { call.resolve() } catch (_: UnsolvedSymbolException) {
                            skipped += "$path: could not resolve $call"
                            return@mapNotNull null
                        }
                        val edge = active.singleOrNull { matching(resolved, owner, it) } ?: return@mapNotNull null
                        if (edge.source == Forge1165NativeStaticMathContracts.sourceOwner && edge.method == "clamp" &&
                            edge.descriptor == "(III)I" && call.arguments.none {
                                runCatching { it.calculateResolvedType().let { t -> t.isPrimitive && t.describe() == "int" } }
                                    .getOrDefault(false)
                            }) {
                            // A target byte overload exists. Source numeric promotion alone
                            // cannot prove which target overload the caller will select.
                            blockedDefaultOverload = true
                            return@mapNotNull null
                        }
                        call to edge
                    }
                    if (blockedDefaultOverload) {
                        skipped += "$path: target byte clamp overload is not excluded by an exact primitive-int operand"
                        continue
                    }
                    if (calls.isEmpty()) continue
                    if (imports.isNotEmpty()) {
                        val covered = IdentityHashMap<SimpleName, Boolean>()
                        calls.forEach { (call, _) ->
                            call.scope.get().findAll(SimpleName::class.java).forEach { covered[it] = true }
                        }
                        if (unit.findAll(SimpleName::class.java).any { it.identifier == simple && it !in covered }) {
                            skipped += "$path: unported use of $owner prevents removing its import"
                            continue
                        }
                    }
                    for ((call, edge) in calls) {
                        val before = call.toString()
                        call.setScope(StaticJavaParser.parseExpression(edge.target))
                        changes += Change(path, call.begin.map { it.line }.orElse(1),
                            "Move resolved static API call "+edge.source+"#"+edge.method+edge.descriptor, before,
                            call.toString(), Confidence.HIGH, "forge1165-forge1182-typed-static")
                    }
                    imports.forEach { it.remove() }
                    outputs[path] = LexicalPreservingPrinter.print(unit)
                }
            }
            if (write) for ((path, content) in outputs) Files.writeString(path, content)
            PassResult(name, changes, skipped = skipped)
        } catch (e: Exception) {
            PassResult(name, emptyList(), errors = listOf("Typed static API: " + (e.message ?: e.javaClass.simpleName)))
        }
    }
}
