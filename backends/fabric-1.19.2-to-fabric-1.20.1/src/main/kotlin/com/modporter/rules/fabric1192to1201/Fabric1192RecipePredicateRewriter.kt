package com.modporter.rules.fabric1192to1201

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Carry the owning server's registry through private wrappers around a Recipe predicate. */
internal object Fabric1192RecipePredicateRewriter {
    const val RULE = "fabric1192.recipe-predicate"
    private const val MANAGER = "net.minecraft.recipe.RecipeManager"
    private const val RECIPE = "net.minecraft.recipe.Recipe"
    private const val SERVER = "net.minecraft.server.MinecraftServer"
    private const val EVENTS = "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents"
    private const val REGISTRY = "net.minecraft.registry.DynamicRegistryManager"
    private const val PARAM = "modporterRegistries"

    private fun verified(sdk: Fabric1192SdkContext): Boolean {
        val source = sdk.sourceIndex ?: return false
        val target = sdk.targetIndex ?: return false
        return source.hasMethod(RECIPE, "getOutput", "()Lnet/minecraft/item/ItemStack;") &&
            target.hasMethod(RECIPE, "getOutput", "(Lnet/minecraft/registry/DynamicRegistryManager;)Lnet/minecraft/item/ItemStack;") &&
            source.hasMethod(SERVER, "getRegistryManager", "()Lnet/minecraft/util/registry/DynamicRegistryManager\$Immutable;") &&
            target.hasMethod(SERVER, "getRegistryManager", "()Lnet/minecraft/registry/DynamicRegistryManager\$Immutable;") &&
            listOf(source, target).all { index ->
                index.hasMethod(SERVER, "getRecipeManager", "()Lnet/minecraft/recipe/RecipeManager;") &&
                    index.getFieldDescriptor(EVENTS, "SERVER_STARTED") == "Lnet/fabricmc/fabric/api/event/Event;" &&
                    index.getClass(EVENTS)?.getDeclaredField("SERVER_STARTED")?.genericSignature ==
                        "Lnet/fabricmc/fabric/api/event/Event<Lnet/fabricmc/fabric/api/event/lifecycle/v1/ServerLifecycleEvents\$ServerStarted;>;" &&
                    index.hasMethod("$EVENTS\$ServerStarted", "onServerStarted", "(Lnet/minecraft/server/MinecraftServer;)V")
            }
    }

    private fun recipePredicate(method: MethodDeclaration, resolver: Fabric1192AstResolver): Boolean {
        val type = method.parameters.getOrNull(1)?.type as? ClassOrInterfaceType ?: return false
        if (resolver.resolveTypeFqn(type) != "java.util.function.Predicate") return false
        val recipe = type.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
        return resolver.resolveTypeFqn(recipe) == RECIPE
    }

    // Only a final local, initialized directly from the same server, can supply the manager.
    private fun owningServer(call: MethodCallExpr, resolver: Fabric1192AstResolver): String? {
        val manager = call.arguments.first() as? NameExpr ?: return null
        val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return null
        val callback = block.parentNode.orElse(null) as? LambdaExpr ?: return null
        val server = callback.parameters.singleOrNull() ?: return null
        if (!server.type.isUnknownType || block.findAll(AssignExpr::class.java).any {
                (it.target as? NameExpr)?.nameAsString == server.nameAsString
            }) return null
        val registration = callback.parentNode.orElse(null) as? MethodCallExpr ?: return null
        val event = registration.scope.orElse(null) as? FieldAccessExpr ?: return null
        if (registration.nameAsString != "register" || registration.arguments.size != 1 ||
            event.nameAsString != "SERVER_STARTED" || resolver.resolveStaticTypeExpr(event.scope) != EVENTS
        ) return null
        val binding = block.statements.takeWhile { it !== statement }.mapNotNull {
            (it as? ExpressionStmt)?.expression as? VariableDeclarationExpr
        }.singleOrNull { it.variables.singleOrNull()?.nameAsString == manager.nameAsString } ?: return null
        val variable = binding.variables.single()
        if (!binding.isFinal || resolver.resolveTypeFqn(variable.type) != MANAGER) return null
        val init = variable.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (init.nameAsString != "getRecipeManager" || init.arguments.isNotEmpty() ||
            (init.scope.orElse(null) as? NameExpr)?.nameAsString != server.nameAsString
        ) return null
        return server.nameAsString
    }

    fun rewrite(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric1192AstResolver,
        sdk: Fabric1192SdkContext,
        refusals: MutableList<RuleRefusal>,
        mark: (String, Int, String, String, String) -> Unit,
    ) {
        for (owner in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            for ((name, family) in owner.methods.groupBy { it.nameAsString }) {
                if (family.none { recipePredicate(it, resolver) && resolver.resolveTypeFqn(it.parameters[0].type) == MANAGER }) continue
                val calls = owner.findAll(MethodCallExpr::class.java).filter { it.nameAsString == name }
                val filters = calls.filter { it.arguments.size == 2 && it.arguments[1] is LambdaExpr && !it.scope.isPresent }
                val outputs = filters.flatMap { filter ->
                    val predicate = filter.arguments[1] as LambdaExpr
                    val param = predicate.parameters.singleOrNull()
                    predicate.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "getOutput" && it.arguments.isEmpty() && param != null &&
                            (it.scope.orElse(null) as? NameExpr)?.nameAsString == param.nameAsString
                    }
                }
                if (outputs.isEmpty()) continue
                fun reject(reason: String) {
                    refusals.add(RuleRefusal(RULE, file, outputs.first().begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] $reason"))
                }
                val wrappers = family.filterNot { recipePredicate(it, resolver) }
                val concreteTypes = wrappers.map { method -> method.parameters.getOrNull(1)?.let { resolver.resolveTypeFqn(it.type) } }
                if (!verified(sdk) || !owner.isTopLevelType || owner.isInterface || owner.extendedTypes.isNotEmpty() ||
                    owner.implementedTypes.isNotEmpty() || owner.findAll(TypeDeclaration::class.java).size != 1 ||
                    owner.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
                    owner.findAll(SimpleName::class.java).any { it.identifier == PARAM } ||
                    cu.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == name) } ||
                    owner.findAll(MethodReferenceExpr::class.java).any { it.identifier == name } ||
                    family.any { !it.isPrivate || !it.isStatic || it.parameters.size != 2 || !it.body.isPresent ||
                        it.annotations.isNotEmpty() ||
                        it.typeParameters.isNotEmpty() || it.parameters.any { p -> p.isVarArgs } ||
                        resolver.resolveTypeFqn(it.parameters[0].type) != MANAGER } ||
                    family.size != wrappers.size + 1 || wrappers.isEmpty() ||
                    concreteTypes.distinct().size != wrappers.size ||
                    concreteTypes.any { it == null || sdk.sourceIndex?.getClass(it)?.isInterface != false } ||
                    calls.any { it.scope.isPresent || it.arguments.size != 2 || it.typeArguments.isPresent }
                ) {
                    reject("Cannot verify a closed private RecipeManager overload family and paired server APIs.")
                    continue
                }
                // A lambda can only bind the single Predicate overload. Ordinary calls must
                // select a concrete wrapper, and each wrapper must use its own manager.
                val roots = calls.filterNot { call -> filters.any { it === call } }
                val servers = roots.map { owningServer(it, resolver) }
                if (roots.isEmpty() || servers.any { it == null }) {
                    reject("Cannot trace every RecipeManager to its owning server callback.")
                    continue
                }
                if (roots.any { resolver.resolveExprType(it.arguments[1]) !in concreteTypes }) {
                    reject("Cannot uniquely bind every recipe filter argument to a concrete source overload.")
                    continue
                }
                if (filters.size != wrappers.size || wrappers.any { wrapper ->
                        val filter = filters.singleOrNull { wrapper.isAncestorOf(it) }
                        filter == null || (filter.arguments[0] as? NameExpr)?.nameAsString != wrapper.parameters[0].nameAsString ||
                            (filter.arguments[1] as LambdaExpr).parameters.singleOrNull()?.type?.isUnknownType != true ||
                            wrapper.findAll(AssignExpr::class.java).any {
                                (it.target as? NameExpr)?.nameAsString == wrapper.parameters[0].nameAsString
                            } ||
                            outputs.none { filter.isAncestorOf(it) }
                    }
                ) {
                    reject("Cannot trace every recipe predicate to the same server as its RecipeManager.")
                    continue
                }
                fun edit(node: Node, description: String, update: () -> Unit) {
                    val before = node.toString()
                    update()
                    mark(RULE, node.begin.map { it.line }.orElse(1), description, before, node.toString())
                }
                for ((call, server) in roots.zip(servers)) {
                    edit(call, "Pass the recipe manager owner's registries") {
                        call.addArgument(MethodCallExpr(NameExpr(requireNotNull(server)), "getRegistryManager"))
                    }
                }
                for (wrapper in wrappers) {
                    edit(wrapper, "Forward registries through a private recipe filter") {
                        wrapper.addParameter(resolver.buildQualifiedType(REGISTRY), PARAM)
                    }
                }
                for (output in outputs) {
                    edit(output, "Supply the owning server's registries to Recipe.getOutput") {
                        output.addArgument(NameExpr(PARAM))
                    }
                }
            }
        }
    }
}
