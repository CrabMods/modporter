package com.modporter.rules.backport

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType

/**
 * Prove an owned PackOutput forwarding chain across a genuine dependency, two source
 * providers, and one gated event edge. Unrelated PackOutput/HolderLookup uses are kept.
 */
internal object Forge1192VerifiedDatagenLauncherEdge {
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val gather = "net.minecraftforge.data.event.GatherDataEvent"

    private data class Source(val raw: String, val ast: CompilationUnit, val cls: ClassOrInterfaceDeclaration) {
        val pkg get() = ast.packageDeclaration.orElseThrow().nameAsString
        val owner get() = pkg + "." + cls.nameAsString
        fun imp(fqn: String) = ast.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
        fun resolves(spelling: String, fqn: String, ownedSourceTypes: Set<String> = emptySet()): Boolean {
            val simple = fqn.substringAfterLast('.')
            if (ast.findAll(ClassOrInterfaceDeclaration::class.java).any { it.nameAsString == simple } ||
                ast.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString == simple }) return false
            if (spelling == fqn) return true
            if (spelling != simple) return false
            val exact = ast.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == simple }
            if (exact.isNotEmpty()) return exact.singleOrNull()?.nameAsString == fqn
            if (pkg + "." + simple == fqn) return true
            val wild = ast.imports.filter { it.isAsterisk && !it.isStatic }.map { it.nameAsString }.toSet()
            val pkgSet = ownedSourceTypes.map { it.substringBeforeLast('.') }.toSet()
            return wild.isNotEmpty() && pkgSet.containsAll(wild) && wild.map { it + "." + simple }
                .filter { it in ownedSourceTypes } == listOf(fqn)
        }
        private val lines = listOf(0) + raw.indices.filter { raw[it] == '\n' }.map { it + 1 }
        fun replace(vararg updates: Pair<Node, String>): String? {
            val positions = updates.map { (n, s) ->
                val r = n.range.orElse(null) ?: return null
                Triple(lines[r.begin.line - 1] + r.begin.column - 1, lines[r.end.line - 1] + r.end.column, s)
            }.sortedByDescending { it.first }
            if (positions.zipWithNext().any { (a, b) -> b.second > a.first }) return null
            var result = raw
            for ((from, to, s) in positions) result = result.replaceRange(from, to, s)
            return result.takeIf { parse(it) != null }
        }
    }
    private fun parse(raw: String): Source? {
        val ast = runCatching { StaticJavaParser.parse(raw) }.getOrNull() ?: return null
        if (ast.packageDeclaration.isEmpty) return null
        val cls = ast.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        return Source(raw, ast, cls)
    }
    fun rewrite(launcherJava: String, provedLeafOwner: String, ownedSourceTypes: Set<String>) =
        transfer(launcherJava, provedLeafOwner, ownedSourceTypes, false)

    fun rewriteServer(launcherJava: String, provedLeafOwner: String, ownedSourceTypes: Set<String>) =
        transfer(launcherJava, provedLeafOwner, ownedSourceTypes, true)

    fun rewriteMixedServer(launcherJava: String, provedLeafOwner: String, ownedSourceTypes: Set<String>) =
        transfer(launcherJava, provedLeafOwner, ownedSourceTypes, true, true)

    private fun transfer(launcherJava: String, provedLeafOwner: String, ownedSourceTypes: Set<String>,
                         server: Boolean, mixed: Boolean = false): String? {
        val a=parse(launcherJava)?:return null
        if(a.owner !in ownedSourceTypes || provedLeafOwner !in ownedSourceTypes)return null
        val simple=provedLeafOwner.substringAfterLast('.')
        if (a.imp(pack) == null || a.imp(generator) == null || a.imp(gather) == null ||
            a.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                it.identifier == "new" && it.scope.toString().substringAfterLast('.') == simple }) return null
        val n = a.ast.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == simple }
            .singleOrNull()?.takeIf { it.anonymousClassBody.isEmpty && it.arguments.size == 1 } ?: return null
        if (!a.resolves(n.type.nameWithScope, provedLeafOwner, ownedSourceTypes)) return null
        val launch = n.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val event = launch.parameters.singleOrNull()?.takeIf { it.typeAsString == "GatherDataEvent" }?.nameAsString ?: return null
        val call = n.parentNode.orElse(null) as? MethodCallExpr ?: return null
        val gen = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        val out = n.getArgument(0) as? NameExpr ?: return null
        val gate = call.arguments.firstOrNull()
        val properGate = gate?.isBooleanLiteralExpr == true || (gate as? MethodCallExpr)?.let {
            it.scope.orElse(null)?.toString() == event && it.arguments.isEmpty() && it.nameAsString in setOf("includeServer", "includeClient")
        } == true
        if (call.nameAsString != "addProvider" || call.arguments.size != 2 || call.getArgument(1) !== n || !properGate ||
            call.parentNode.orElse(null) !is ExpressionStmt) return null
        val top = launch.body.orElse(null)?.statements ?: return null
        val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val registration = if (!server) statement else {
            // Preserve eager construction under addProvider(includeServer(), ...) versus
            // construction only inside if (includeServer()) addProvider(true, ...).
            val conditional = if (mixed) top.filterIsInstance<com.github.javaparser.ast.stmt.IfStmt>()
                .singleOrNull { branch -> branch.thenStmt === statement ||
                    (branch.thenStmt.isBlockStmt && branch.thenStmt.asBlockStmt().statements.singleOrNull() === statement) }
                else top.lastOrNull()?.takeIf { it.isIfStmt }?.asIfStmt()
            if (conditional == null) {
                if (gate.toString() != event + ".includeServer()") return null
                statement
            } else {
                val branch = conditional.thenStmt
                val single = if (branch.isBlockStmt) branch.asBlockStmt().statements.singleOrNull() else branch
                if (conditional.elseStmt.isPresent || conditional.condition.toString() != event + ".includeServer()" ||
                    single !== statement || gate?.isBooleanLiteralExpr != true || !gate.asBooleanLiteralExpr().value) return null
                conditional
            }
        }
        val registerAt = top.indexOfFirst { it === registration }
        if (registerAt < 0) return null
        val decl = top.filterIsInstance<ExpressionStmt>().map { it.expression }
            .filter { it.isVariableDeclarationExpr }.flatMap { it.asVariableDeclarationExpr().variables }
        fun liveDecl(name: String, type: String, init: String): Boolean {
            val v = decl.singleOrNull { it.nameAsString == name && it.typeAsString == type } ?: return false
            if (launch.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { it.target.toString() == name }) return false
            return v.initializer.orElse(null)?.toString() == init &&
                launch.findAll(VariableDeclarator::class.java).count { it.nameAsString == name } == 1 &&
                top.indexOfFirst { it === v.findAncestor(ExpressionStmt::class.java).orElse(null) } in 0 until registerAt
        }
        if (!liveDecl(gen, "DataGenerator", event + ".getGenerator()") || !liveDecl(out.nameAsString, "PackOutput", gen + ".getPackOutput()")) return null
        if (!Forge1192DatagenOutputBinding.stable(launch, n,
                decl.singleOrNull { it.nameAsString == gen },
                decl.singleOrNull { it.nameAsString == out.nameAsString })) return null
        if (launch.findAll(NameExpr::class.java).filter { it.nameAsString == out.nameAsString }.singleOrNull() !== out)
            return a.replace(out to gen) // An unrelated authored provider still owns PackOutput.
        val local=decl.singleOrNull { it.nameAsString==out.nameAsString && it.typeAsString=="PackOutput" } ?: return null
        val declaration=local.findAncestor(ExpressionStmt::class.java).orElse(null) ?: return null
        if (!declaration.expression.isVariableDeclarationExpr || declaration.expression.asVariableDeclarationExpr().variables.size!=1)
            return a.replace(out to gen)
        val deadImport=a.imp(pack)?:return null
        val typeUses=a.ast.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString=="PackOutput" }
        return if(typeUses.singleOrNull()===local.type) a.replace(out to gen,declaration to "",deadImport to "")
               else a.replace(out to gen,declaration to "")
    }
}
