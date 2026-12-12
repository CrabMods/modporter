package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.zip.GZIPInputStream

/**
 * Virtual member renames of the `api-types.json` method deltas marked `overrides`. Unlike a plain call delta,
 * a rename binds every member that is, or overrides, the source member: calls bound to the owner, to a vanilla
 * subclass override, or to a project override, and the project's overriding declarations themselves, so an
 * override keeps overriding after the rename. Parameters are compared erased.
 *
 * `resultOffset` k means `source() == target() + k` (an exclusive bound that became inclusive): a call becomes
 * `(target() + k)` and an overriding declaration returns `(value) - k` under the target name.
 *
 * An unbindable call is left untouched only when the source member has no same-name, same-arity member on the
 * target owner or its target supertypes (`target-members-26.1.2.tsv.gz`): the target compiler then rejects it.
 * A source name the target reuses (`Registry.get(ResourceKey)` returns a holder in 26.1.2) fails closed instead.
 */
internal class Neo2612MemberRenames {
    @Serializable
    private data class Rule(val owner: String, val name: String, val parameters: List<String>, val targetName: String,
        val overrides: Boolean = false, val resultOffset: Int = 0)
    @Serializable
    private data class Moved(val from: String, val to: String)
    @Serializable
    private data class Delta(val types: List<Moved>, val methods: List<Rule>)

    private val delta = Json { ignoreUnknownKeys = true }.decodeFromString<Delta>(requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/api-types.json")).bufferedReader().use { it.readText() })
    private val rules = delta.methods.filter { it.overrides }
    private val byName = rules.groupBy { it.name }

    /** Owners whose files need symbols. */
    val owners: Set<String> get() = rules.map { it.owner }.toSet()

    /** A lost lambda receiver does not make a string key or index a ResourceKey.
     * Keep ambiguous calls (including null and unbound method invocations) under the ownership gate. */
    private fun excludesRegistryGet(call: MethodCallExpr, candidates: List<Rule>): Boolean {
        if (call.nameAsString != "get" || call.arguments.size != 1 || candidates.isEmpty() ||
            candidates.any { it.owner != "net.minecraft.core.Registry" ||
                it.parameters != listOf("net.minecraft.resources.ResourceKey") }) return false
        val key = call.getArgument(0)
        if (key is LiteralExpr) return key !is NullLiteralExpr
        if (key is BinaryExpr && key.operator == BinaryExpr.Operator.PLUS &&
            (key.left is StringLiteralExpr || key.right is StringLiteralExpr)) return true
        // Do not use a context-dependent type inferred for a generic method invocation.
        if (key !is NameExpr && key !is FieldAccessExpr && key !is MethodCallExpr) return false
        val type = runCatching {
            if (key is MethodCallExpr) key.resolve().returnType else key.calculateResolvedType()
        }.getOrNull() ?: return false
        return type.isPrimitive || type.isReferenceType && type.asReferenceType().qualifiedName in setOf("java.lang.String", "java.util.UUID")
    }

    /** Actions keyed by the node they rewrite; the caller orders them innermost first. */
    fun plan(unit: CompilationUnit, types: TypeSolver, replaced: (MethodCallExpr) -> Boolean = { false }): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            // Another contract replaces this call as a whole (a cooking recipe's getIngredients().get(0)).
            if (replaced(call)) continue
            val candidates = byName[call.nameAsString]?.filter { it.parameters.size == call.arguments.size } ?: continue
            val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                if (excludesRegistryGet(call, candidates)) continue
                if (Neo2612Resolution.cannotBeOwnedBy(call, candidates.map { it.owner }.toSet(), types)) continue
                // The target compiler rejects a source name that no target owner keeps.
                if (candidates.all { absentInTarget(it) }) continue
                throw IllegalArgumentException("Cannot bind $call to a renamed member whose name the target reuses: ${failure.message}")
            }
            val rule = candidates.singleOrNull { binds(resolved, it) } ?: continue
            actions += call to { renameCall(call, rule) }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            val candidates = byName[reference.identifier] ?: continue
            if (referenceCannotBeOwnedBy(reference, candidates.map { it.owner }.toSet(), types)) continue
            val resolved = try { reference.resolve() } catch (failure: RuntimeException) {
                if (candidates.all { absentInTarget(it) }) continue
                throw IllegalArgumentException("Cannot bind method reference $reference to a renamed member whose name the target reuses: ${failure.message}")
            }
            val rule = candidates.singleOrNull { binds(resolved, it) } ?: continue
            require(rule.resultOffset == 0) { "Method reference $reference needs result transport to ${rule.targetName}" }
            actions += reference to { reference.setIdentifier(rule.targetName) }
        }
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.isStatic || method.isPrivate) continue
            val candidates = byName[method.nameAsString]?.filter { it.parameters.size == method.parameters.size } ?: continue
            val resolved = method.resolve()
            val ancestors = try { ancestors(resolved.declaringType()) } catch (failure: RuntimeException) {
                throw IllegalArgumentException("Cannot prove whether ${resolved.qualifiedSignature} overrides a renamed member: ${failure.message}")
            }
            val parameters = erased(resolved) ?: continue
            val rule = candidates.singleOrNull { it.owner in ancestors && it.parameters == parameters } ?: continue
            actions += method to {
                method.setName(rule.targetName)
                if (rule.resultOffset != 0) method.body.ifPresent { body ->
                    body.findAll(ReturnStmt::class.java).filter { ownReturn(it, method) }.forEach { ret ->
                        val value = ret.expression.orElseThrow()
                        val placeholder = NullLiteralExpr()
                        value.replace(placeholder)
                        placeholder.replace(EnclosedExpr(BinaryExpr(EnclosedExpr(value), IntegerLiteralExpr(rule.resultOffset.toString()), BinaryExpr.Operator.MINUS)))
                    }
                }
            }
        }
        return actions
    }

    private fun renameCall(call: MethodCallExpr, rule: Rule) {
        // Rename while attached: the lexical printer observes the change before the node moves.
        call.setName(rule.targetName)
        if (rule.resultOffset == 0) return
        // Move the original call node so later contracts on its receiver still reach it.
        val placeholder = NullLiteralExpr()
        call.replace(placeholder)
        placeholder.replace(EnclosedExpr(BinaryExpr(call, IntegerLiteralExpr(rule.resultOffset.toString()), BinaryExpr.Operator.PLUS)))
    }

    /** A return of [method] itself, not of a lambda or a nested class inside it. */
    private fun ownReturn(ret: ReturnStmt, method: MethodDeclaration): Boolean {
        var node: Node? = ret.parentNode.orElse(null)
        while (node != null && node !== method) {
            if (node is LambdaExpr || node is com.github.javaparser.ast.body.TypeDeclaration<*> || node is ObjectCreationExpr ||
                node is MethodDeclaration) return false
            node = node.parentNode.orElse(null)
        }
        return node === method && ret.expression.isPresent
    }

    /** A method reference whose receiver type (a type name or a typed expression) neither is nor extends any owner. */
    private fun referenceCannotBeOwnedBy(reference: MethodReferenceExpr, owners: Set<String>, types: TypeSolver): Boolean = runCatching {
        val type = Neo2612Resolution.referenceScopeWithErasure(reference.scope, types) ?: return@runCatching false
        if (!type.isReferenceType) return@runCatching !type.isTypeVariable
        val declaration = type.asReferenceType().typeDeclaration.orElse(null) ?: return@runCatching false
        declaration.qualifiedName !in owners && ancestors(declaration).none { it in owners }
    }.getOrDefault(false)

    private fun binds(resolved: ResolvedMethodDeclaration, rule: Rule): Boolean {
        if (erased(resolved) != rule.parameters) return false
        val owner = resolved.declaringType()
        if (owner.qualifiedName == rule.owner) return true
        if (resolved.isStatic) return false
        return runCatching { rule.owner in ancestors(owner) }.getOrDefault(false)
    }

    private fun ancestors(type: ResolvedReferenceTypeDeclaration): Set<String> =
        type.getAllAncestors().map { it.qualifiedName }.toSet()

    private fun erased(method: ResolvedMethodDeclaration): List<String>? = runCatching {
        (0 until method.numberOfParams).map { index -> method.getParam(index).type.erasure().describe() }
    }.getOrNull()

    /** True when neither the mapped target owner nor any target supertype declares [rule]'s name with its arity. */
    private fun absentInTarget(rule: Rule): Boolean {
        val owner = delta.types.firstOrNull { it.from == rule.owner }?.to ?: rule.owner
        if (owner == "com.mojang.authlib.GameProfile" && rule.parameters.isEmpty() && rule.name in setOf("getId", "getProperties")) {
            return true
        }
        val table = targetMembers
        if (owner !in table.supertypes && owner !in table.members) return false
        val seen = mutableSetOf<String>()
        val queue = ArrayDeque(listOf(owner))
        while (queue.isNotEmpty()) {
            val type = queue.removeFirst()
            if (!seen.add(type)) continue
            if ("${rule.name}/${rule.parameters.size}" in table.members[type].orEmpty()) return false
            queue += table.supertypes[type].orEmpty()
        }
        return true
    }

    private class Members(val members: Map<String, Set<String>>, val supertypes: Map<String, List<String>>)

    private val targetMembers: Members by lazy {
        val members = mutableMapOf<String, MutableSet<String>>()
        val supertypes = mutableMapOf<String, MutableList<String>>()
        val stream = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/target-members-26.1.2.tsv.gz"))
        GZIPInputStream(stream).bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.startsWith("#")) continue
                val row = line.split('\t')
                when (row[0]) {
                    "M" -> members.getOrPut(row[1].replace('$', '.')) { mutableSetOf() } += "${row[2]}/${arity(row[3])}"
                    "S" -> supertypes.getOrPut(row[1].replace('$', '.')) { mutableListOf() } += row[2].replace('$', '.')
                }
            }
        }
        Members(members, supertypes)
    }

    private fun arity(descriptor: String): Int {
        var count = 0
        var index = 1
        while (descriptor[index] != ')') {
            while (descriptor[index] == '[') index++
            index = if (descriptor[index] == 'L') descriptor.indexOf(';', index) + 1 else index + 1
            count++
        }
        return count
    }
}
