package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * A native-typed parameter need not carry an instance of the exact event class that Forge posts.
 * Do not change that dispatch (or rewrite a constructor reference) from lexical ownership alone.
 * A closed, client-only automatic MOD subscriber is a separate native producer contract.
 * The separately selected reviewed scope can move exact fresh events before this pass is reached.
 */
internal object Forge1192ParticleSpriteProviders : Pass {
    override val name = "Forge 1.19.2 particle sprite providers"
    override val order = 44

    private const val event = "net.minecraftforge.client.event.RegisterParticleProvidersEvent"
    private const val eventName = "RegisterParticleProvidersEvent"
    private val modern = setOf("registerSpriteSet", "registerSpecial")

    override val registeredRuleIds = setOf(Forge1192ParticleSubscriber.ID)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(root: Path, write: Boolean): PassResult =
        Forge1192ParticleSubscriber.plan(root, name, write) ?: inspect(root)

    internal fun remaining(root: Path, path: Path, proposed: String): List<String> =
        inspect(root, path to proposed).errors

    private fun inspect(projectDir: Path, projected: Pair<Path, String>? = null): PassResult {
        val src = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(src, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val errors = mutableListOf<String>()
        Files.walk(src).use { paths ->
            for (path in paths.filter {
                it.toString().endsWith(".java") && Files.isRegularFile(it, NOFOLLOW_LINKS)
            }.sorted().toList()) {
                val original = if (projected != null && path == projected.first) projected.second else path.readText()
                if (eventName !in original || modern.none { it in original }) continue
                val outcome = parser.parse(original)
                if (!outcome.isSuccessful || outcome.result.isEmpty) {
                    errors += "Unproved Forge particle registration in $path: unparseable event source"
                    continue
                }
                val unit = outcome.result.get()
                val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic &&
                    it.nameAsString.substringAfterLast('.') == eventName }
                val exactImport = imports.singleOrNull()?.nameAsString == event
                fun explicitType(type: ClassOrInterfaceType) =
                    type.nameWithScope == event || (exactImport && type.nameWithScope == eventName)
                val eventParameters = unit.findAll(Parameter::class.java).filter {
                    (it.type as? ClassOrInterfaceType)?.let(::explicitType) == true
                }
                val declarations = unit.findAll(MethodDeclaration::class.java)
                val declaredModernBody = declarations.any { it.nameAsString in modern }
                val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in modern }
                for (call in calls) {
                    val receiver = call.scope.orElse(null)?.takeIf { it.isNameExpr }?.asNameExpr()?.nameAsString
                        ?: continue
                    var ancestor = call.parentNode.orElse(null)
                    var reason: String? = null
                    while (ancestor != null) {
                        val enclosing = ancestor
                        if (enclosing is MethodDeclaration && enclosing.parameters.any {
                            it.nameAsString == receiver && it in eventParameters
                        }) {
                            reason = when {
                                enclosing.findAll(AssignExpr::class.java).any { it.target.toString() == receiver } ->
                                    "event parameter is rebound"
                                declaredModernBody -> "a source-visible registration declaration can change dispatch"
                                else -> "event parameter is externally supplied or has no exact receiver proof"
                            }
                            break
                        }
                        ancestor = enclosing.parentNode.orElse(null)
                    }
                    if (reason != null) errors += "Unproved Forge particle registration in $path:${call.begin.map { it.line }.orElse(1)}: $reason"
                }
                for (ref in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in modern }) {
                    if (ref.scope.toString() == event || (exactImport && ref.scope.toString() == eventName) ||
                        eventParameters.any { it.nameAsString == ref.scope.toString() })
                        errors += "Unproved Forge particle registration in $path:${ref.begin.map { it.line }.orElse(1)}: open event method reference"
                }
            }
        }
        return PassResult(name, emptyList(), errors = errors)
    }
}
