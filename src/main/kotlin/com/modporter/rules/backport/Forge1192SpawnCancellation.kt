package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * FinalizeSpawn has a separate flag that rejects the spawn itself. Canceling
 * finalization is not that contract. Report the proven use, never approximate
 * it by changing the event, its bus, or any part of the handler.
 */
internal object Forge1192SpawnCancellation : Pass {
    override val name = "Forge 1.19.2 spawn cancellation boundary"
    override val order = 100
    private const val ID = "forge1192-spawn-cancellation"
    private const val EVENT = "net.minecraftforge.event.entity.living.MobSpawnEvent"
    private const val FINALIZE = "$EVENT.FinalizeSpawn"
    private const val HANDLER = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private const val REASON = "Cannot automatically preserve spawn cancellation on Forge 1.19.2: " +
        "canceling finalization does not prevent spawning."
    override val registeredRuleIds = setOf(ID)
    private val owners = setOf(EVENT, FINALIZE, HANDLER)
    private val names = setOf("MobSpawnEvent", "SubscribeEvent")

    override fun analyze(projectDir: Path) = inspect(projectDir)
    override fun apply(projectDir: Path) = inspect(projectDir)

    private fun inspect(root: Path): PassResult {
        val none = PassResult(name, emptyList())
        val ordinary = Forge1192JavaSources.snapshotWithPeers(root)
        val witness = if (ordinary == null) Forge1192JavaSources.coordinateWitness(root) else null
        // Nested declarations can invalidate attribution. Only report handlers in main.
        val sources = ordinary ?: witness?.java ?: return none
        val main = root.resolve("src/main/java")
        val candidates = sources.filter { (path, text) ->
            path.startsWith(main) && "setSpawnCancelled" in text && "MobSpawnEvent" in text &&
                "\\u" !in text && text.none(Character::isIdentifierIgnorable)
        }
        if (candidates.isEmpty() || Forge1192NativeOwnerCensus.conflict(root, owners) != null) return none

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val refusals = mutableListOf<RuleRefusal>()
        for ((file, text) in candidates) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            val eventType = importedEventType(unit) ?: continue
            for (type in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                if (type.isInterface || type.extendedTypes.isNotEmpty() || type.implementedTypes.isNotEmpty()) continue
                for (method in type.methods) {
                    val receiver = handlerReceiver(method, eventType) ?: continue
                    val body = method.body.orElse(null) ?: continue
                    for (call in body.findAll(MethodCallExpr::class.java)) {
                        if (!cancels(call, receiver, body)) continue
                        val line = call.name.begin.orElse(null)?.line ?: continue
                        refusals += RuleRefusal(ID, file, line, REASON)
                    }
                }
            }
        }
        if (refusals.isEmpty()) return none
        val stable = if (witness == null) sources == Forge1192JavaSources.snapshotWithPeers(root)
            else witness == Forge1192JavaSources.coordinateWitness(root)
        if (!stable) return none
        return PassResult(name, emptyList(), refusals = refusals)
    }

    private fun importedEventType(unit: CompilationUnit): String? {
        if (unit.imports.any { it.isStatic || it.isAsterisk }) return null
        fun direct(owner: String) = unit.imports
            .singleOrNull { it.name.identifier == owner.substringAfterLast('.') }?.nameAsString == owner

        if (!direct(HANDLER)) return null
        val declared = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        if (declared.any { it in names }) return null
        if (direct(EVENT)) return "MobSpawnEvent.FinalizeSpawn"

        // A member type or type parameter can hide the imported nested type
        // without declaring an SDK owner anywhere in the source graph.
        if ("FinalizeSpawn" in declared || unit.imports.any { it.name.identifier == "MobSpawnEvent" }) return null
        return if (direct(FINALIZE)) "FinalizeSpawn" else null
    }

    private fun handlerReceiver(method: MethodDeclaration, eventType: String): String? {
        if (!method.isPublic || !method.isStatic || !method.type.isVoidType ||
            method.annotations.none { it.nameAsString == "SubscribeEvent" }) return null
        val parameter = method.parameters.singleOrNull() ?: return null
        if (parameter.isVarArgs || parameter.type.toString() != eventType) return null
        val receiver = parameter.nameAsString
        if (method.findAll(Parameter::class.java).any { it !== parameter && it.nameAsString == receiver } ||
            method.findAll(VariableDeclarator::class.java).any { it.nameAsString == receiver } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == receiver } ||
            method.findAll(AssignExpr::class.java).any { assignment ->
                assignment.target.findAll(NameExpr::class.java).any { it.nameAsString == receiver }
            }) return null
        return receiver
    }

    private fun cancels(call: MethodCallExpr, receiver: String, body: BlockStmt): Boolean {
        if (call.nameAsString != "setSpawnCancelled" || call.typeArguments.isPresent ||
            (call.scope.orElse(null) as? NameExpr)?.nameAsString != receiver ||
            (call.arguments.singleOrNull() as? BooleanLiteralExpr)?.value != true) return false
        val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
        // Do not attribute calls in a lambda, anonymous class or local class to this handler.
        var parent = statement.parentNode.orElse(null)
        while (parent is BlockStmt || parent is IfStmt) {
            if (parent === body) return true
            parent = parent.parentNode.orElse(null)
        }
        return false
    }
}
