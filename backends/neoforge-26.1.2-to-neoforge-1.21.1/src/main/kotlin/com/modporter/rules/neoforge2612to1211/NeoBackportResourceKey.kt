package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path

/**
 * NeoForge 26.1.2.126 / 21.1.230 userdev ResourceKey.compareTo and the two LanguageProviders
 * pair identifier()/location() on the key, not registry(). CommonHooks uses exactly the
 * Optional<Holder<T>>.flatMap(Holder::unwrapKey) path on both sides. Never infer a key from
 * a chained method such as recipeHolder.id(): its native carrier may itself have changed.
 */
internal object NeoBackportResourceKey {
    const val SECTION = "backport-resource-key"
    const val POLICY = "Read the same native ResourceKey entry location, preserving its receiver and optional flow. " +
        "Not a migration of enclosing callback signatures, recipe IDs, registries, or network carriers."

    private const val KEY = "net.minecraft.resources.ResourceKey"
    private const val HOLDER = "net.minecraft.core.Holder"
    private const val OPTIONAL = "java.util.Optional"
    private const val OUTPUT = "net.minecraft.data.recipes.RecipeOutput"
    private val exact = setOf(KEY, HOLDER, OPTIONAL, OUTPUT)
    private val reserved = exact.map { it.substringAfterLast('.') }.toSet() + setOf("net", "java")

    fun candidate(text: String) = "identifier" in text && (KEY in text || HOLDER in text && "unwrapKey" in text)

    fun edits(root: Path, file: Path, source: String, unit: CompilationUnit, starts: List<Int>,
              project: () -> Map<Path, CompilationUnit>): List<NeoBackportItemPredicateOwner.Edit> {
        val sites = unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "identifier" && it.scope.orElse(null) is NameExpr &&
                it.arguments.isEmpty() && it.typeArguments.isEmpty
        }
        if (sites.isEmpty() || unit.imports.any { it.isStatic || it.isAsterisk ||
                it.name.identifier in reserved && it.nameAsString !in exact }) return emptyList()
        val imports = unit.imports.map { it.nameAsString }.toSet()
        fun resolved(name: String, type: String) =
            name == type || name == type.substringAfterLast('.') && type in imports
        fun argument(t: Type?, owner: String): Type? {
            val ref = t as? ClassOrInterfaceType ?: return null
            if (!resolved(ref.nameWithScope, owner) || ref.scope.orElse(null)?.typeArguments?.isPresent == true) return null
            return ref.typeArguments.orElse(null)?.singleOrNull()
        }
        if (unit.findAll(SimpleName::class.java).any { it.identifier in reserved && declaration(it) }) return emptyList()
        val safe by lazy {
            val all = project()
            val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            try {
                NeoBackportModelLight.requireModelSources(root, all)
                all[file]?.tokenRange?.orElseThrow()?.toString() == source && all.values.none { other ->
                    val ns = other.packageDeclaration.map { it.nameAsString }.orElse("")
                    ns == "net" || ns == "net.minecraft" || ns.startsWith("net.minecraft.") ||
                        ns == "java" || ns.startsWith("java.") ||
                        ns == pkg && other.types.any { it.nameAsString in reserved } ||
                        other.tokenRange.orElseThrow().any { t -> "\\u" in t.text ||
                            t.text.any { it.isHighSurrogate() || Character.isIdentifierIgnorable(it) } }
                }
            } catch (_: IllegalArgumentException) {
                false // no closed source ownership
            }
        }
        return sites.mapNotNull { call ->
            val receiver = call.scope.orElseThrow().asNameExpr().nameAsString
            val parents = generateSequence<Node>(call) { it.parentNode.orElse(null) }.toList()
            val method = parents.filterIsInstance<MethodDeclaration>().firstOrNull() ?: return@mapNotNull null
            val body = parents.takeWhile { it !== method }
            if (body.any { it is TypeDeclaration<*> || it is ObjectCreationExpr && it.anonymousClassBody.isPresent } ||
                !method.body.map { it.isAncestorOf(call) }.orElse(false)) return@mapNotNull null
            if (parents.any { it is EnumConstantDeclaration || it is TypeDeclaration<*> &&
                    (it !is ClassOrInterfaceDeclaration || it.isInterface || it.extendedTypes.isNotEmpty() ||
                        it.implementedTypes.isNotEmpty()) }) return@mapNotNull null
            val anonymous = parents.filterIsInstance<ObjectCreationExpr>().filter { it.anonymousClassBody.isPresent }
            if (anonymous.isNotEmpty()) {
                // Only a fully-qualified formal in the stock accept override. Its 1.21.1
                // signature is different; this edit addresses ONLY the parameter read.
                val owner = anonymous.singleOrNull() ?: return@mapNotNull null
                if (method.parentNode.orElse(null) !== owner || !resolved(owner.type.nameWithScope, OUTPUT) ||
                    method.nameAsString != "accept" || !method.isPublic || !method.type.isVoidType ||
                    !method.isAnnotationPresent("Override") || method.parameters.size !in 3..4 ||
                    method.parameters.first().nameAsString != receiver ||
                    (method.parameters.first().type as? ClassOrInterfaceType)?.nameWithScope != KEY) return@mapNotNull null
            }
            fun unique(name: String, binding: Node) =
                method.findAll(SimpleName::class.java).filter { it.identifier == name && declaration(it) }
                    .singleOrNull()?.parentNode?.orElse(null) === binding
            fun parameter(name: String) = method.parameters.singleOrNull {
                it.nameAsString == name && !it.isVarArgs && unique(name, it)
            }
            val lambda = body.filterIsInstance<LambdaExpr>()
            val native = if (lambda.isEmpty()) {
                argument(parameter(receiver)?.type, KEY) != null || body.filterIsInstance<ForEachStmt>().any { loop ->
                    val v = loop.variable.variables.singleOrNull()
                    v != null && loop.body.isAncestorOf(call) && v.nameAsString == receiver &&
                        unique(receiver, v) && argument(v.type, KEY) != null
                }
            } else {
                val function = lambda.singleOrNull() ?: return@mapNotNull null
                val p = function.parameters.singleOrNull() ?: return@mapNotNull null
                val map = function.parentNode.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
                val flat = map.scope.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
                val origin = flat.scope.orElse(null) as? NameExpr ?: return@mapNotNull null
                val ref = flat.arguments.singleOrNull() as? MethodReferenceExpr ?: return@mapNotNull null
                p.nameAsString == receiver && p.type.isUnknownType && unique(receiver, p) &&
                    map.nameAsString == "map" && map.typeArguments.isEmpty && map.arguments.singleOrNull() === function &&
                    flat.nameAsString == "flatMap" && flat.typeArguments.isEmpty &&
                    ref.identifier == "unwrapKey" && ref.typeArguments.isEmpty && resolved(ref.scope.toString(), HOLDER) &&
                    argument(argument(parameter(origin.nameAsString)?.type, OPTIONAL), HOLDER) != null
            }
            if (!native || !safe) return@mapNotNull null
            val pos = call.name.begin.orElseThrow()
            val offset = starts[pos.line - 1] + pos.column - 1
            require(source.startsWith("identifier", offset)) { "Native ResourceKey token drift" }
            NeoBackportItemPredicateOwner.Edit(offset, "identifier", "location")
        }
    }

    private fun declaration(n: SimpleName): Boolean {
        val owner = n.parentNode.orElse(null)
        return owner is Parameter || owner is VariableDeclarator || owner is TypeDeclaration<*> ||
            owner is TypeParameter || owner is EnumConstantDeclaration || owner is TypePatternExpr
    }
}
