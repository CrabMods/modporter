package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver

/**
 * External Create library interop contracts (`com.simibubi.create.*` consumed from dependency JARs).
 * Every rule here is strictly gated on [Neo2612LibraryApiSurfaces.isExternalLibraryType] so it only
 * runs for downstream addons depending on Create and never when porting Create's own sources.
 */
internal object Neo2612ExternalCreateInterop {
    private const val OPEN_ENDED_PIPE = "com.simibubi.create.content.fluids.OpenEndedPipe"
    private const val FLOW_SOURCE = "com.simibubi.create.content.fluids.FlowSource"
    private const val CREATE_FLUID_INGREDIENT = "com.simibubi.create.foundation.fluid.FluidIngredient"
    private const val SIZED_FLUID_INGREDIENT = "net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient"
    private const val PROCESSING_RECIPE = "com.simibubi.create.content.processing.recipe.ProcessingRecipe"
    private const val BLOCK_CAPABILITY_CACHE = "net.neoforged.neoforge.capabilities.BlockCapabilityCache"
    private const val CREATE_CAPABILITY_PROVIDER = "com.simibubi.create.foundation.ICapabilityProvider"
    private const val CREATE_LAZY_OPTIONAL = "com.modporter.generated.create.compat.LazyOptional"
    private const val HOLDER_LOOKUP_PROVIDER = "net.minecraft.core.HolderLookup.Provider"
    private const val BLOCK_POS = "net.minecraft.core.BlockPos"

    val names: List<String> = listOf(
        OPEN_ENDED_PIPE,
        FLOW_SOURCE,
        CREATE_FLUID_INGREDIENT,
        SIZED_FLUID_INGREDIENT,
        PROCESSING_RECIPE,
        BLOCK_CAPABILITY_CACHE,
        CREATE_CAPABILITY_PROVIDER,
        "getFluidIngredients",
        "manageSource",
        "provideHandler"
    )

    fun plan(
        unit: CompilationUnit,
        types: TypeSolver,
        projectDeclaredTypes: Set<String>
    ): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        var rewroteFluidType = false
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "fromNBT" && call.arguments.size == 3) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                if (resolved != null && resolved.declaringType().qualifiedName == OPEN_ENDED_PIPE &&
                    Neo2612LibraryApiSurfaces.isExternalLibraryType(OPEN_ENDED_PIPE, projectDeclaredTypes) &&
                    resolved.numberOfParams == 3
                ) {
                    val p1 = runCatching { resolved.getParam(1).type.describe() }.getOrNull()
                    val p2 = runCatching { resolved.getParam(2).type.describe() }.getOrNull()
                    val arg2Type = runCatching { call.getArgument(2).calculateResolvedType().describe() }.getOrNull()
                    if (isHolderLookupProvider(p1) && p2 == BLOCK_POS && isHolderLookupProviderExpr(call.getArgument(1), types) && arg2Type == BLOCK_POS) {
                        actions += call to {
                            val registries = call.getArgument(1).clone()
                            val pos = call.getArgument(2).clone()
                            call.setArgument(1, pos)
                            call.setArgument(2, registries)
                        }
                    }
                }
            }
            if (call.nameAsString == "manageSource" && call.arguments.size == 2) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                val owner = resolved?.declaringType()?.qualifiedName
                if ((owner == OPEN_ENDED_PIPE || owner == FLOW_SOURCE) &&
                    Neo2612LibraryApiSurfaces.isExternalLibraryType(owner, projectDeclaredTypes) &&
                    resolved.numberOfParams == 2
                ) {
                    actions += call to { call.getArgument(1).remove() }
                }
            }
            if (call.nameAsString == "getCapability" && call.arguments.isEmpty() && call.scope.isPresent) {
                val receiver = call.scope.get()
                val receiverType = runCatching { receiver.calculateResolvedType().describe() }.getOrNull()
                val methodOwner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                val externalProvider = Neo2612LibraryApiSurfaces.isExternalLibraryType(CREATE_CAPABILITY_PROVIDER, projectDeclaredTypes)
                val isLazyWrapper = (receiverType?.startsWith(CREATE_LAZY_OPTIONAL) == true || methodOwner?.startsWith(CREATE_LAZY_OPTIONAL) == true) &&
                    externalProvider &&
                    Neo2612LibraryApiSurfaces.isExternalLibraryType(methodOwner ?: receiverType!!.substringBefore('<'), projectDeclaredTypes)
                val isExternalCapProvider = (receiverType?.startsWith(CREATE_CAPABILITY_PROVIDER) == true || methodOwner == CREATE_CAPABILITY_PROVIDER) &&
                    externalProvider
                val isExternalCapCache = (receiverType?.startsWith(BLOCK_CAPABILITY_CACHE) == true || methodOwner == BLOCK_CAPABILITY_CACHE || methodOwner == null) &&
                    isExternalCreateCallResult(receiver, types, projectDeclaredTypes, mutableSetOf())
                if (isLazyWrapper || isExternalCapProvider || isExternalCapCache) {
                    actions += call to {
                        call.setName("orElse")
                        call.addArgument(StaticJavaParser.parseExpression("null"))
                    }
                }
            }
            if (call.nameAsString == "amount" && call.arguments.isEmpty() && call.scope.isPresent) {
                val receiver = call.scope.get()
                val receiverType = runCatching { receiver.calculateResolvedType().describe() }.getOrNull()
                val methodOwner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                val isDirectCreateFluid = (receiverType == CREATE_FLUID_INGREDIENT || methodOwner == CREATE_FLUID_INGREDIENT) &&
                    Neo2612LibraryApiSurfaces.isExternalLibraryType(CREATE_FLUID_INGREDIENT, projectDeclaredTypes)
                val isSizedFromCreate = (receiverType == SIZED_FLUID_INGREDIENT || methodOwner == SIZED_FLUID_INGREDIENT || methodOwner == null) &&
                    isCreateFluidIngredientElement(receiver, types, projectDeclaredTypes, mutableSetOf())
                if (isDirectCreateFluid || isSizedFromCreate) {
                    actions += call to { call.setName("getRequiredAmount") }
                }
            }
        }
        if (Neo2612LibraryApiSurfaces.isExternalLibraryType(CREATE_FLUID_INGREDIENT, projectDeclaredTypes)) {
            for (decl in unit.findAll(VariableDeclarator::class.java)) {
                // Only a declaration containing this type can be rewritten below. Avoid
                // resolving arbitrary initializers, especially large unrelated static fields.
                val candidates = decl.type.findAll(ClassOrInterfaceType::class.java)
                    .filter { it.nameAsString == SIZED_FLUID_INGREDIENT.substringAfterLast('.') }
                if (candidates.isEmpty()) continue
                val loop = enclosingForEachHeader(decl)
                val fromCreate = if (loop != null) {
                    isCreateFluidIngredientCollection(loop.iterable, types, projectDeclaredTypes, mutableSetOf())
                } else {
                    val init = decl.initializer.orElse(null) ?: continue
                    isCreateFluidIngredientElement(init, types, projectDeclaredTypes, mutableSetOf()) ||
                        isCreateFluidIngredientCollection(init, types, projectDeclaredTypes, mutableSetOf())
                }
                if (!fromCreate) continue
                for (typeNode in candidates) {
                    val fqn = runCatching { typeNode.resolve().describe() }.getOrNull()
                    if (fqn == SIZED_FLUID_INGREDIENT) {
                        rewroteFluidType = true
                        actions += typeNode to {
                            typeNode.replace(StaticJavaParser.parseClassOrInterfaceType("FluidIngredient"))
                            if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == CREATE_FLUID_INGREDIENT }) {
                                unit.addImport(CREATE_FLUID_INGREDIENT)
                            }
                        }
                    }
                }
            }
        }
        if (rewroteFluidType) actions += unit to {
            val stillUsesSized = unit.findAll(ClassOrInterfaceType::class.java).any {
                runCatching { it.resolve().describe() }.getOrNull() == SIZED_FLUID_INGREDIENT
            }
            if (!stillUsesSized) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == SIZED_FLUID_INGREDIENT }.forEach { it.remove() }
            }
        }
        return actions
    }

    private fun isHolderLookupProvider(name: String?): Boolean =
        name == HOLDER_LOOKUP_PROVIDER || name == "net.minecraft.core.HolderLookup\$Provider"

    private fun isHolderLookupProviderExpr(expr: Expression, types: TypeSolver): Boolean {
        val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
            ?: (unwrapExpr(expr) as? MethodCallExpr)?.let { call ->
                runCatching { Neo2612Resolution.method(call, types).returnType }.getOrNull()
            }
            ?: return false
        if (!resolved.isReferenceType) return false
        val decl = resolved.asReferenceType().typeDeclaration.orElse(null) ?: return false
        val isProvider = decl.qualifiedName == HOLDER_LOOKUP_PROVIDER ||
            runCatching { decl.allAncestors.any { it.qualifiedName == HOLDER_LOOKUP_PROVIDER } }.getOrDefault(false)
        return decl.qualifiedName != BLOCK_POS && (
            isProvider ||
                decl.qualifiedName == "net.minecraft.core.RegistryAccess" ||
                decl.qualifiedName == "net.minecraft.core.RegistryAccess.Frozen"
            )
    }

    private fun unwrapExpr(expr: Expression): Expression = when (expr) {
        is EnclosedExpr -> unwrapExpr(expr.inner)
        is CastExpr -> unwrapExpr(expr.expression)
        else -> expr
    }

    private fun isExternalCreateCallResult(
        expr: Expression,
        types: TypeSolver,
        projectDeclaredTypes: Set<String>,
        visited: MutableSet<String>
    ): Boolean {
        val inner = unwrapExpr(expr)
        if (inner is MethodCallExpr) {
            val owner = runCatching { Neo2612Resolution.method(inner, types).declaringType().qualifiedName }.getOrNull()
            if (owner != null && owner.startsWith("com.simibubi.create.") &&
                Neo2612LibraryApiSurfaces.isExternalLibraryType(owner, projectDeclaredTypes)
            ) {
                return true
            }
        }
        if (inner is NameExpr) {
            val name = inner.nameAsString
            if (!visited.add(name)) return false
            val decl = findLocalVariable(inner, name) ?: return false
            val init = decl.initializer.orElse(null) ?: return false
            return isExternalCreateCallResult(init, types, projectDeclaredTypes, visited)
        }
        return false
    }

    private fun isCreateFluidIngredientsCall(
        expr: Expression,
        types: TypeSolver,
        projectDeclaredTypes: Set<String>
    ): Boolean {
        val inner = unwrapExpr(expr) as? MethodCallExpr ?: return false
        if (inner.nameAsString != "getFluidIngredients" || inner.arguments.isNotEmpty()) return false
        val resolved = runCatching { Neo2612Resolution.method(inner, types) }.getOrNull() ?: return false
        val owner = resolved.declaringType().qualifiedName
        return owner.startsWith("com.simibubi.create.") &&
            Neo2612LibraryApiSurfaces.isExternalLibraryType(owner, projectDeclaredTypes)
    }

    private fun isCreateFluidIngredientCollection(
        expr: Expression,
        types: TypeSolver,
        projectDeclaredTypes: Set<String>,
        visited: MutableSet<String>
    ): Boolean {
        val inner = unwrapExpr(expr)
        if (isCreateFluidIngredientsCall(inner, types, projectDeclaredTypes)) return true
        if (inner is NameExpr) {
            val name = inner.nameAsString
            if (!visited.add(name)) return false
            val decl = findLocalVariable(inner, name) ?: return false
            val init = decl.initializer.orElse(null) ?: return false
            return isCreateFluidIngredientCollection(init, types, projectDeclaredTypes, visited)
        }
        return false
    }

    private fun isCreateFluidIngredientElement(
        expr: Expression,
        types: TypeSolver,
        projectDeclaredTypes: Set<String>,
        visited: MutableSet<String>
    ): Boolean {
        val inner = unwrapExpr(expr)
        val resolved = runCatching { inner.calculateResolvedType().describe() }.getOrNull()
        if (resolved == CREATE_FLUID_INGREDIENT &&
            Neo2612LibraryApiSurfaces.isExternalLibraryType(CREATE_FLUID_INGREDIENT, projectDeclaredTypes)
        ) {
            return true
        }
        if (inner is MethodCallExpr && inner.nameAsString in setOf("get", "getFirst", "getLast", "remove", "removeFirst")) {
            val scope = inner.scope.orElse(null) ?: return false
            if (isCreateFluidIngredientCollection(scope, types, projectDeclaredTypes, visited)) return true
        }
        if (inner is ArrayAccessExpr && isCreateFluidIngredientCollection(inner.name, types, projectDeclaredTypes, visited)) return true
        if (inner is NameExpr) {
            val name = inner.nameAsString
            if (!visited.add(name)) return false
            val decl = findLocalVariable(inner, name) ?: return false
            val loop = enclosingForEachHeader(decl)
            if (loop != null && isCreateFluidIngredientCollection(loop.iterable, types, projectDeclaredTypes, visited)) return true
            val init = decl.initializer.orElse(null) ?: return false
            return isCreateFluidIngredientElement(init, types, projectDeclaredTypes, visited)
        }
        return false
    }

    private fun enclosingForEachHeader(decl: VariableDeclarator): ForEachStmt? {
        val varExpr = decl.parentNode.orElse(null) ?: return null
        val loop = varExpr.parentNode.orElse(null) as? ForEachStmt ?: return null
        return loop.takeIf { it.variable === varExpr }
    }

    private fun findLocalVariable(anchor: Node, name: String): VariableDeclarator? {
        val scope: Node = anchor.findAncestor(CallableDeclaration::class.java).orElse(null)
            ?: anchor.findAncestor(BlockStmt::class.java).orElse(null)
            ?: return null
        return scope.findAll(VariableDeclarator::class.java).firstOrNull {
            it.nameAsString == name &&
                it.range.map { r -> r.begin }.orElse(null)?.let { pos ->
                    anchor.range.map { ar -> ar.begin }.orElse(null)?.let { aPos -> pos.isBefore(aPos) } ?: true
                } ?: true
        }
    }
}
