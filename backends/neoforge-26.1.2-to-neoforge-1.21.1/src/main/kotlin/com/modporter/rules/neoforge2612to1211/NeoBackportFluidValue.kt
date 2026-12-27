package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path

/**
 * Inverse of the stock DefaultedRegistry.get(ResourceLocation) → getValue(Identifier) mapping.
 * No holder, resource key, tag, optional value or registry initialization is substituted.
 */
internal object NeoBackportFluidValue {
    const val SECTION = "backport-fluid-value"
    const val POLICY = "Retain the bound native defaulted FLUID lookup for parsed identifiers. " +
        "Preserve the receiver, parse argument and fallback owner; not a proof of bootstrap timing, " +
        "custom aliases, external hooks, pack contents, or reload compatibility."

    private const val REGISTRY = "net.minecraft.core.registries.BuiltInRegistries"
    private const val IDENTIFIER = "net.minecraft.resources.Identifier"
    private const val FLUID = "net.minecraft.world.level.material.Fluid"
    private const val PREDICATE = "java.util.function.Predicate"
    private val owners = setOf(REGISTRY, IDENTIFIER, FLUID, PREDICATE, "net.minecraft.resources.ResourceLocation")
    private val guarded = owners.map { it.substringAfterLast('.') }.toSet() + setOf("net", "java")

    fun edits(root: Path, file: Path, source: String, unit: CompilationUnit, starts: List<Int>,
              identifiers: Set<Int>, project: () -> Map<Path, CompilationUnit>): List<NeoBackportItemPredicateOwner.Edit> {
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }.toSet()
        fun exact(name: String, target: String) = name == target ||
            (name == target.substringAfterLast('.') && target in imports)
        fun exactFluid(type: ClassOrInterfaceType?) = type != null &&
            !type.typeArguments.isPresent && exact(type.nameWithScope, FLUID)
        fun staticOwner(expression: Expression?, target: String) =
            (expression is NameExpr || expression is FieldAccessExpr) && exact(expression.toString(), target)
        val sites = unit.findAll(MethodCallExpr::class.java).filter { call ->
            val field = call.scope.orElse(null) as? FieldAccessExpr
            field != null && field.nameAsString == "FLUID" && staticOwner(field.scope, REGISTRY) &&
                call.nameAsString == "getValue" && call.typeArguments.isEmpty && call.arguments.size == 1
        }
        if (sites.isEmpty()) return emptyList()
        if (unit.imports.any { it.isStatic || it.isAsterisk ||
                (it.name.identifier in guarded && it.nameAsString !in owners) }) return emptyList()
        if (unit.findAll(SimpleName::class.java).any { it.identifier in guarded && declaration(it) }) return emptyList()

        val safeProject by lazy {
            val currentPackage = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            val all = project()
            NeoBackportModelLight.requireModelSources(root, all)
            all[file]?.tokenRange?.orElseThrow()?.toString() == source && all.values.none { other ->
                val at = other.packageDeclaration.map { it.nameAsString }.orElse("")
                at == "net" || at == "net.minecraft" || at.startsWith("net.minecraft.") ||
                    at == "java" || at.startsWith("java.") ||
                    // Unimported nested types elsewhere in the project cannot shadow this
                    // direct import. Top-level peers and package roots can affect resolution.
                    at == currentPackage && other.types.any { it.nameAsString in guarded } ||
                    other.tokenRange.orElseThrow().any { token -> "\\u" in token.text ||
                        token.text.any { it.isHighSurrogate() || Character.isIdentifierIgnorable(it) } }
            }
        }
        return sites.mapNotNull { call ->
            val chain = generateSequence<Node>(call) { it.parentNode.orElse(null) }.toList()
            if (chain.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent ||
                    it is EnumConstantDeclaration || it is LambdaExpr }) return@mapNotNull null
            val method = chain.filterIsInstance<MethodDeclaration>().firstOrNull() ?: return@mapNotNull null
            // The nearest method of a local class field or initializer would belong to its
            // enclosing class, not its dispatch owner. Never inherit that outer proof.
            if (chain.takeWhile { it !== method }.any { it is TypeDeclaration<*> }) return@mapNotNull null
            val top = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return@mapNotNull null
            if (method.parentNode.orElse(null) !== top || top.isInterface || top.extendedTypes.isNotEmpty() ||
                top.implementedTypes.any { !exact(it.nameWithScope, PREDICATE) }) return@mapNotNull null
            val arg = call.arguments.single() as? MethodCallExpr ?: return@mapNotNull null
            if (arg.nameAsString != "parse" || arg.typeArguments.isPresent || arg.arguments.size != 1 ||
                !staticOwner(arg.scope.orElse(null), IDENTIFIER)) return@mapNotNull null
            // Require the exact same parse token to have been admitted by the Identifier pass.
            val end = arg.scope.orElseThrow().range.orElseThrow().end
            if (starts[end.line - 1] + end.column - "Identifier".length !in identifiers) return@mapNotNull null
            val value = when (val use = call.parentNode.orElse(null)) {
                is VariableDeclarator -> if (use.initializer.orElse(null) === call &&
                    use.parentNode.orElse(null) is VariableDeclarationExpr) use.type else null
                is ReturnStmt -> if (use.expression.orElse(null) === call) method.type else null
                else -> null
            }
            if (!exactFluid(value as? ClassOrInterfaceType) || !safeProject) return@mapNotNull null
            val pos = call.name.begin.orElseThrow()
            val offset = starts[pos.line - 1] + pos.column - 1
            require(source.startsWith(call.nameAsString, offset)) { "Native FLUID member token drift" }
            NeoBackportItemPredicateOwner.Edit(offset, call.nameAsString, "get")
        }
    }

    private fun declaration(name: SimpleName): Boolean {
        val parent = name.parentNode.orElse(null) ?: return false
        return parent is VariableDeclarator || parent is Parameter || parent is TypeDeclaration<*> ||
            parent is TypeParameter || parent is EnumConstantDeclaration || parent is TypePatternExpr
    }
}
