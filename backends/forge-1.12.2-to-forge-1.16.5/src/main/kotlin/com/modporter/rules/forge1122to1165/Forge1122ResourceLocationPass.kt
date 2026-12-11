package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal object ResourceLocationAccessorCalls {
    const val OWNER = "net.minecraft.util.ResourceLocation"
    const val RULE = "forge1122-1165.resource-location-accessors"
    private val names = mapOf("getResourceDomain" to "getNamespace", "getResourcePath" to "getPath")
    private val namespace = Regex("[a-z0-9_.-]+")
    private val path = Regex("[a-z0-9_./-]+")
    // 1.12's combined constructor only activates a non-empty namespace at colon index > 1.
    private fun sharedLiteralDomain(values: List<String>): Boolean = when (values.size) {
        1 -> {
            val id = values.single()
            val colon = id.indexOf(':')
            when {
                colon < 0 -> path.matches(id)
                colon == 0 -> path.matches(id.substring(1))
                colon == 1 -> false
                else -> namespace.matches(id.substring(0, colon)) && path.matches(id.substring(colon + 1))
            }
        }
        2 -> (values[0].isEmpty() || namespace.matches(values[0])) && path.matches(values[1])
        else -> false
    }
    data class Edit(val call: MethodCallExpr, val target: String)
    data class Plan(val edits: List<Edit>, val skipped: List<Pair<MethodCallExpr, String>>)
    fun inspect(unit: CompilationUnit): Plan {
        val edits = mutableListOf<Edit>()
        val skipped = mutableListOf<Pair<MethodCallExpr, String>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val target = names[call.nameAsString] ?: continue
            if (!call.arguments.isEmpty()) continue
            val method = try { call.resolve() } catch (_: RuntimeException) {
                skipped += call to "source owner not resolved"
                continue
            }
            if (method.declaringType().qualifiedName != OWNER || method.isStatic ||
                method.numberOfParams != 0 || method.returnType.describe() != "java.lang.String") continue
            var receiver = call.scope.orElse(null)
            while (receiver is EnclosedExpr) receiver = receiver.inner
            val creation = receiver as? ObjectCreationExpr
            val constructor = creation?.let { runCatching { it.resolve() }.getOrNull() }
            if (creation == null || creation.anonymousClassBody.isPresent || creation.scope.isPresent ||
                constructor?.declaringType()?.qualifiedName != OWNER ||
                (0 until constructor.numberOfParams).any { constructor.getParam(it).type.describe() != "java.lang.String" }) {
                skipped += call to "fresh exact stock ResourceLocation receiver not proved; an open receiver may override this legacy accessor"
                continue
            }
            val literals = creation.arguments.mapNotNull { (it as? StringLiteralExpr)?.asString() }
            if (literals.size != creation.arguments.size || !sharedLiteralDomain(literals)) {
                skipped += call to "ResourceLocation constructor input equivalence not proved on both versions"
                continue
            }
            edits += Edit(call, target)
        }
        return Plan(edits, skipped)
    }
}

/** Only the two native field accessors on fresh stock literals common to both constructor contracts. */
internal class Forge1122ResourceLocationPass(
    private val abi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val dependencies: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV)
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 native ResourceLocation accessors"
    override val order = 87
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val output = mutableListOf<Pair<Path, String>>()
        try {
            val root = projectDir.toRealPath()
            val sources = root.resolve("src/main/java").toRealPath()
            require(Files.isDirectory(sources) && sources.startsWith(root))
            val solver = CombinedTypeSolver()
            solver.add(JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(abi)))
            solver.add(JavaParserTypeSolver(sources))
            val sourceDeps = PinnedSourceRoots.read(dependencies)
            require(sourceDeps.none { it.root == sources })
            sourceDeps.forEach { solver.add(JavaParserTypeSolver(it.root)) }
            solver.add(ReflectionTypeSolver())
            val parser = JavaParser(ParserConfiguration().setCharacterEncoding(UTF_8).setSymbolResolver(JavaSymbolSolver(solver)))
            val files = Files.walk(sources).use { stream -> stream.filter {
                Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")
            }.sorted().toList() }
            for (file in files) {
                require(file.toRealPath().startsWith(sources))
                val parsed = parser.parse(file)
                if (!parsed.isSuccessful || parsed.result.isEmpty) {
                    errors += "$file: ${parsed.problems}"
                    continue
                }
                val unit = parsed.result.get()
                val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
                if (unit.types.any { "$pkg.${it.nameAsString}" == ResourceLocationAccessorCalls.OWNER }) {
                    errors += "$file: authored source shadows authenticated ResourceLocation"
                    continue
                }
                val plan = ResourceLocationAccessorCalls.inspect(unit)
                plan.skipped.forEach { (call, reason) ->
                    skipped += "$file:${call.begin.map { it.line }.orElse(0)} $reason: $call"
                }
                // Never update a supported accessor beside a held accessor in the same file.
                if (plan.edits.isEmpty() || plan.skipped.isNotEmpty()) continue
                LexicalPreservingPrinter.setup(unit)
                for ((call, target) in plan.edits) {
                    changes += Change(file, call.begin.map { it.line }.orElse(0), "Resolved native ResourceLocation accessor",
                        call.nameAsString, target, Confidence.HIGH, ResourceLocationAccessorCalls.RULE)
                    call.setName(target)
                }
                output += file to LexicalPreservingPrinter.print(unit)
            }
            sourceDeps.forEach { it.verify() }
            if (write && errors.isEmpty()) output.forEach { (path, text) -> Files.writeString(path, text, UTF_8) }
        } catch (e: Exception) {
            errors += e.message ?: e.javaClass.name
        }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors, skipped)
    }
}
