package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.*

/**
 * Keep special recipe metadata and custom assembly while adapting the target serializer record.
 *
 * Recipe assembly registries: 1.21.1 Recipe#assemble(input, registries) became 26.1.2 Recipe#assemble(input) (Recipe 27).
 * A custom recipe whose 1.21.1 body reads the registries reads the 1.21.1 argument from the generated
 * LegacyRecipeRegistries: the caller's own registries for a project call (passed through `LegacyRecipeRegistries.assemble`),
 * and for the 26.1.2 vanilla callers, which run only on the server thread with a ServerLevel, that level's registries.
 * Exact cancellable RepairItemRecipe HEAD injections use the same context after their registry parameter is removed;
 * their input, callback, cancellation and source body remain in place.
 */
class Neo2612Recipes(private val requireRecipeCompat: (Path) -> Unit = {}) {
    private var helper: String? = null
    private var registriesHelper: String? = null
    var onRecipeCompatUsed: (Path) -> Unit = {}

    private fun markRecipeCompat(project: Path) {
        requireRecipeCompat(project)
        onRecipeCompatUsed(project)
    }

    private fun registries(project: Path): String {
        val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Recipe registries adapter needs a literal owning mod_id or rootProject.name" }
        return "com.modporter.generated.$mod.v2612.recipes.LegacyRecipeRegistries".also { registriesHelper = it }
    }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        assemblyMixins(project, unit, actions)
        assemblyCalls(project, unit, actions)
        cookingRecipes(project, unit, actions)
        blockStateRecipes(unit, actions)
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val isCustom = type.extendedTypes.any { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == "net.minecraft.world.item.crafting.CustomRecipe" }
            val isDirectCrafting = !isCustom && !type.isInterface && !type.isAbstract &&
                type.implementedTypes.any { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == "net.minecraft.world.item.crafting.CraftingRecipe" }
            if (!isCustom && !isDirectCrafting) continue
            if (isCustom) {
                require(type.methods.none { it.nameAsString == "isSpecial" }) { "Custom recipe visibility override needs a target recipe-book placement contract: ${type.nameAsString}" }
                var category = "modporterRecipeCategory"
                var suffix = 0
                while (type.fields.any { it.variables.any { variable -> variable.nameAsString == category } }) category = "modporterRecipeCategory${++suffix}"
                val name = category
                for (constructor in type.constructors) {
                    val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                        ?: throw IllegalArgumentException("Custom recipe constructor has no source category invocation: $constructor")
                    if (invocation.isThis) continue
                    require(invocation.arguments.size == 1)
                    actions += {
                        val value = invocation.getArgument(0).clone()
                        invocation.arguments.clear()
                        constructor.body.statements.add(1, StaticJavaParser.parseStatement("this.$name = $value;"))
                    }
                }
                require(type.constructors.isNotEmpty())
                actions += {
                    type.addField("net.minecraft.world.item.crafting.CraftingBookCategory", name, Modifier.Keyword.PRIVATE, Modifier.Keyword.FINAL)
                    if (type.methods.none { it.nameAsString == "category" && it.parameters.isEmpty() }) {
                        type.addMember(StaticJavaParser.parseMethodDeclaration("@Override public net.minecraft.world.item.crafting.CraftingBookCategory category() { return this.$name; }"))
                    }
                }
                type.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr && it.nameAsString == "category" && it.arguments.isEmpty() }
                    .forEach { call ->
                        require(call.resolve().declaringType().qualifiedName == "net.minecraft.world.item.crafting.CustomRecipe")
                        actions += { call.replace(StaticJavaParser.parseExpression("this.$name")) }
                    }
            }
            for (method in type.methods) {
                if (method.nameAsString == "assemble" && method.parameters.size == 2 &&
                    method.getParameter(1).type.resolve().describe() == "net.minecraft.core.HolderLookup.Provider") {
                    val registry = method.getParameter(1).nameAsString
                    val reads = method.findAll(NameExpr::class.java).any { it.nameAsString == registry }
                    require(!reads || method.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == registry }) {
                        "Recipe assembly reassigns its 1.21.1 registry context: $method"
                    }
                    val registriesType = registries(project).takeIf { reads }
                    actions += {
                        val target = Neo2612PrintedSource.reparseMethod(method)
                        target.parameters.removeAt(1)
                        if (target.annotations.none { it.nameAsString == "Override" }) target.addAnnotation("Override")
                        // The 1.21.1 argument, read where 26.1.2 no longer passes it (LegacyRecipeRegistries#current).
                        if (registriesType != null) target.body.orElseThrow().statements.add(0,
                            StaticJavaParser.parseStatement("final net.minecraft.core.HolderLookup.Provider $registry = $registriesType.current();"))
                        method.annotations.removeIf { it.nameAsString == "Override" }
                        val input = method.getParameter(0).nameAsString
                        method.setBody(StaticJavaParser.parseBlock(if (registriesType != null) "{ return $registriesType.assemble(this, $input, $registry); }"
                            else "{ return assemble($input); }"))
                        type.addMember(target)
                    }
                }
                if ((method.nameAsString == "canCraftInDimensions" && method.parameters.size == 2) ||
                    (isDirectCrafting && ((method.nameAsString == "getResultItem" && method.parameters.size == 1) ||
                        (method.nameAsString == "isSpecial" && method.parameters.isEmpty()) ||
                        (method.nameAsString == "getIngredients" && method.parameters.isEmpty())))) {
                    // In 1.21.1 these are legacy Recipe defaults not declared on 26.1.2 CraftingRecipe.
                    actions += { method.annotations.removeIf { it.nameAsString == "Override" } }
                }
                if (method.nameAsString == "getSerializer" && method.parameters.isEmpty()) {
                    val bound = if (isCustom) "net.minecraft.world.item.crafting.CustomRecipe" else "net.minecraft.world.item.crafting.CraftingRecipe"
                    val targetSerializerType = "net.minecraft.world.item.crafting.RecipeSerializer<? extends $bound>"
                    val narrowedReturnExprs = method.body.orElse(null)?.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)
                        ?.filter { it.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) === method &&
                            it.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty }
                        ?.mapNotNull { ret ->
                            val expr = ret.expression.orElse(null) ?: return@mapNotNull null
                            if (expr.isNullLiteralExpr) return@mapNotNull null
                            if (expr is com.github.javaparser.ast.expr.CastExpr && expr.type.toString() == targetSerializerType) {
                                return@mapNotNull null
                            }
                            val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
                            val needsCast = if (resolved != null && resolved.isReferenceType) {
                                val ref = resolved.asReferenceType()
                                if (ref.qualifiedName != "net.minecraft.world.item.crafting.RecipeSerializer") {
                                    true
                                } else {
                                    val arg = ref.typeParametersValues().singleOrNull()
                                    arg == null ||
                                        (arg.isWildcard && !arg.asWildcard().isExtends) ||
                                        (arg.isWildcard && arg.asWildcard().isExtends && runCatching {
                                            val b = arg.asWildcard().boundedType.asReferenceType()
                                            b.qualifiedName != bound && b.allAncestors.none { it.qualifiedName == bound }
                                        }.getOrDefault(true)) ||
                                        (!arg.isWildcard && runCatching {
                                            val b = arg.asReferenceType()
                                            b.qualifiedName != bound && b.allAncestors.none { it.qualifiedName == bound }
                                        }.getOrDefault(true))
                                }
                            } else {
                                true
                            }
                            if (needsCast) expr else null
                        }.orEmpty()
                    actions += {
                        method.setType(targetSerializerType)
                        if (narrowedReturnExprs.isNotEmpty()) {
                            if (method.getAnnotationByName("SuppressWarnings").isEmpty) {
                                method.addSingleMemberAnnotation("SuppressWarnings", com.github.javaparser.ast.expr.StringLiteralExpr("unchecked"))
                            }
                            for (expr in narrowedReturnExprs) {
                                val ret = expr.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ReturnStmt
                                if (ret != null && ret.expression.orElse(null) === expr) {
                                    ret.removeExpression()
                                    ret.setExpression(
                                        com.github.javaparser.ast.expr.CastExpr(
                                            StaticJavaParser.parseType(targetSerializerType),
                                            com.github.javaparser.ast.expr.EnclosedExpr(expr)
                                        )
                                    )
                                } else {
                                    expr.replace(
                                        com.github.javaparser.ast.expr.CastExpr(
                                            StaticJavaParser.parseType(targetSerializerType),
                                            com.github.javaparser.ast.expr.EnclosedExpr(expr.clone())
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (isDirectCrafting) {
                if (type.methods.none { it.nameAsString == "showNotification" && it.parameters.isEmpty() }) {
                    actions += { type.addMember(StaticJavaParser.parseMethodDeclaration("@Override public boolean showNotification() { return true; }")) }
                }
                if (type.methods.none { it.nameAsString == "group" && it.parameters.isEmpty() }) {
                    actions += { type.addMember(StaticJavaParser.parseMethodDeclaration("@Override public java.lang.String group() { return \"\"; }")) }
                }
                if (type.methods.none { it.nameAsString == "placementInfo" && it.parameters.isEmpty() }) {
                    actions += {
                        type.addMember(StaticJavaParser.parseMethodDeclaration(
                            "@Override public net.minecraft.world.item.crafting.PlacementInfo placementInfo() { return net.minecraft.world.item.crafting.PlacementInfo.NOT_PLACEABLE; }"))
                    }
                }
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "SimpleCraftingRecipeSerializer" }) {
            require(creation.resolve().declaringType().qualifiedName == "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer")
            require(creation.arguments.size == 1 && (creation.getArgument(0).isMethodReferenceExpr || creation.getArgument(0).isLambdaExpr)) {
                "Serializer factory object needs a source functional-interface adapter: $creation"
            }
            val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Recipe serializer adapter needs a literal owning mod_id or rootProject.name" }
            helper = "com.modporter.generated.$mod.v2612.recipes.LegacyRecipeSerializers"
            actions += {
                val call = com.github.javaparser.ast.expr.MethodCallExpr(StaticJavaParser.parseExpression(helper), "simple")
                    .addArgument(creation.getArgument(0).clone())
                creation.replace(call)
            }
        }
        return actions
    }

    /** A source repair-recipe HEAD callback receives the same registry context as a transported assembly body. */
    private fun assemblyMixins(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val repair = "net.minecraft.world.item.crafting.RepairItemRecipe"
        val input = "net.minecraft.world.item.crafting.CraftingInput"
        val provider = "net.minecraft.core.HolderLookup.Provider"
        val stack = "net.minecraft.world.item.ItemStack"
        val oldSelector = "assemble(Lnet/minecraft/world/item/crafting/CraftingInput;Lnet/minecraft/core/HolderLookup\$Provider;)Lnet/minecraft/world/item/ItemStack;"
        val newSelector = "assemble(Lnet/minecraft/world/item/crafting/CraftingInput;)Lnet/minecraft/world/item/ItemStack;"
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixin = type.annotations.singleOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
            val targetValue = when (mixin) {
                is SingleMemberAnnotationExpr -> mixin.memberValue
                is NormalAnnotationExpr -> mixin.pairs.singleOrNull { it.nameAsString == "value" }?.value
                else -> null
            }
            val targets = when (targetValue) {
                is ClassExpr -> listOf(targetValue)
                is ArrayInitializerExpr -> targetValue.values.filterIsInstance<ClassExpr>()
                else -> emptyList()
            }
            val nativeTargets = targets.filter { runCatching { it.type.resolve().describe() }.getOrNull() == repair }
            if (nativeTargets.isEmpty()) {
                require(mixin.findAll(StringLiteralExpr::class.java).none { it.value == repair }) {
                    "Repair recipe assembly mixin needs a typed native target"
                }
                continue
            }
            require(nativeTargets.size == 1 && targets.size == 1 && (targetValue !is ArrayInitializerExpr || targetValue.values.size == 1) &&
                (mixin !is NormalAnnotationExpr || mixin.pairs.none { it.nameAsString == "targets" }) &&
                mixin.resolve().qualifiedName == "org.spongepowered.asm.mixin.Mixin") {
                "Repair recipe assembly mixin needs one exact native target: $type"
            }
            val target = nativeTargets.single()
            for (method in type.methods) for (annotation in method.annotations.filterIsInstance<NormalAnnotationExpr>()) {
                val selectorValue = annotation.pairs.singleOrNull { it.nameAsString == "method" }?.value ?: continue
                val selectors = when (selectorValue) {
                    is StringLiteralExpr -> listOf(selectorValue)
                    is ArrayInitializerExpr -> selectorValue.values.filterIsInstance<StringLiteralExpr>()
                    else -> emptyList()
                }
                require(selectors.isNotEmpty() || method.parameters.getOrNull(1)?.type?.resolve()?.describe() != provider) {
                    "Repair recipe assembly needs a literal @Inject selector: $annotation"
                }
                if (selectors.none { it.value.startsWith("assemble") }) continue
                if (selectors.singleOrNull()?.value == newSelector && method.parameters.size == 2) continue
                require(selectors.size == 1 && (selectorValue !is ArrayInitializerExpr || selectorValue.values.size == 1) &&
                    selectors.single().value == oldSelector &&
                    annotation.resolve().qualifiedName == "org.spongepowered.asm.mixin.injection.Inject") {
                    "Repair recipe assembly needs one supported @Inject selector: $annotation"
                }
                val at = annotation.pairs.singleOrNull { it.nameAsString == "at" }?.value
                val head = when (at) {
                    is SingleMemberAnnotationExpr -> at.memberValue as? StringLiteralExpr
                    is NormalAnnotationExpr -> at.pairs.singleOrNull()?.takeIf { it.nameAsString == "value" }?.value as? StringLiteralExpr
                    else -> null
                }
                require(at is AnnotationExpr && at.resolve().qualifiedName == "org.spongepowered.asm.mixin.injection.At" && head?.value == "HEAD" &&
                    annotation.pairs.none { it.nameAsString in setOf("locals", "slice") } &&
                    annotation.pairs.singleOrNull { it.nameAsString == "cancellable" }?.value?.let { it is BooleanLiteralExpr && it.value } == true &&
                    !method.isStatic && method.type.isVoidType && method.body.isPresent && method.parameters.size == 3 &&
                    method.parameters.all { it.annotations.isEmpty() && !it.isVarArgs } &&
                    method.getParameter(0).type.resolve().describe() == input && method.getParameter(1).type.resolve().describe() == provider &&
                    method.getParameter(2).type.resolve().describe() == "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<$stack>") {
                    "Repair recipe assembly needs a cancellable HEAD callback with native input, registry and ItemStack result: $method"
                }
                val declaration = target.type.resolve().asReferenceType().typeDeclaration.orElseThrow()
                require(declaration.declaredMethods.any { native -> native.name == "assemble" && !native.isStatic && native.numberOfParams == 2 &&
                    native.getParam(0).type.describe() == input && native.getParam(1).type.describe() == provider && native.returnType.describe() == stack }) {
                    "Repair recipe assembly has no exact 1.21.1 native declaration"
                }
                val registry = method.getParameter(1)
                fun refers(name: NameExpr) = name.nameAsString == registry.nameAsString && name.resolve().toAst().orElse(null) == registry
                val reads = method.findAll(NameExpr::class.java).any(::refers)
                require(method.findAll(AssignExpr::class.java).none { it.target is NameExpr && refers(it.target.asNameExpr()) }) {
                    "Repair recipe assembly reassigns its 1.21.1 registry context: $method"
                }
                require(type.methods.none { other -> other !== method && other.nameAsString == method.nameAsString && other.parameters.size == 2 &&
                    other.getParameter(0).type.resolve().describe() == input &&
                    other.getParameter(1).type.resolve().describe().substringBefore('<') == "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable" }) {
                    "Repair recipe assembly callback collides after removing the registry parameter: $method"
                }
                val helperType = if (reads) registries(project) else null
                actions += {
                    selectors.single().setValue(newSelector)
                    method.parameters.removeAt(1)
                    if (helperType != null) method.body.orElseThrow().statements.add(0,
                        StaticJavaParser.parseStatement("final $provider ${registry.nameAsString} = $helperType.current();"))
                }
            }
        }
    }

    /**
     * A 1.21.1 `recipe.assemble(input, registries)` call through a vanilla recipe type (26.1.2 has only assemble(input)):
     * `LegacyRecipeRegistries.assemble(recipe, input, registries)`, evaluated in the same order, which assembles with the
     * caller's registries in context. A call on a project recipe class keeps its kept 1.21.1 two-argument method.
     */
    private fun assemblyCalls(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "assemble" || call.arguments.size != 2) continue
            val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
            if (resolved.numberOfParams != 2 || runCatching { resolved.getParam(1).type.describe() }.getOrNull() != "net.minecraft.core.HolderLookup.Provider") continue
            val owner = resolved.declaringType().qualifiedName
            if (!owner.startsWith("net.minecraft.world.item.crafting.")) continue
            val scope = call.scope.orElse(null)
            require(scope != null && scope !is SuperExpr) { "1.21.1 Recipe#assemble super call has no 26.1.2 registry context: $call" }
            val helperType = registries(project)
            actions += {
                call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helperType), "assemble",
                    com.github.javaparser.ast.NodeList(scope.clone(), call.getArgument(0).clone(), call.getArgument(1).clone())))
            }
        }
    }

    private fun cookingRecipes(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val abstractCooking = "net.minecraft.world.item.crafting.AbstractCookingRecipe"
        val recipeTypeFqn = "net.minecraft.world.item.crafting.RecipeType"
        val recipeSerializerFqn = "net.minecraft.world.item.crafting.RecipeSerializer"
        val modId = Neo2612ModMetadata.supportOwner(project)

        fun isCookingSubtype(resolved: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Boolean =
            resolved.qualifiedName == abstractCooking ||
                runCatching { resolved.allAncestors.any { it.qualifiedName == abstractCooking } }.getOrDefault(false)

        fun addUncheckedAndCastReturns(method: MethodDeclaration, targetTypeStr: String) {
            if (method.annotations.none { it.nameAsString == "SuppressWarnings" }) {
                method.addAnnotation(SingleMemberAnnotationExpr(Name("SuppressWarnings"), StringLiteralExpr("unchecked")))
            }
            for (ret in method.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)) {
                if (ret.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) !== method) continue
                val expr = ret.expression.orElse(null) ?: continue
                if (expr is NullLiteralExpr) continue
                ret.setExpression(CastExpr(StaticJavaParser.parseType(targetTypeStr), EnclosedExpr(expr.clone())))
            }
        }

        // Remove SimpleCookingSerializer import if no type/expression reference uses it
        for (imp in unit.imports.toList()) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.world.item.crafting.SimpleCookingSerializer") {
                val usedInAst = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { it.nameAsString == "SimpleCookingSerializer" } ||
                    unit.findAll(NameExpr::class.java).any { it.nameAsString == "SimpleCookingSerializer" }
                if (!usedInAst) actions += { imp.remove() }
            }
        }

        // Rewrite AbstractCookingRecipe / Recipe getGroup, and AbstractCookingRecipe getExperience / getCookingTime
        val cookingGetterRenames = mapOf(
            "getGroup" to "group",
            "getExperience" to "experience",
            "getCookingTime" to "cookingTime"
        )
        val recipeInterfaceFqn = "net.minecraft.world.item.crafting.Recipe"
        fun isRecipeSubtype(resolved: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Boolean =
            resolved.qualifiedName == recipeInterfaceFqn ||
                runCatching { resolved.allAncestors.any { it.qualifiedName == recipeInterfaceFqn } }.getOrDefault(false)
        for (mr in unit.findAll(MethodReferenceExpr::class.java)) {
            val targetName = cookingGetterRenames[mr.identifier] ?: continue
            val resolvedType = runCatching { (mr.scope as? TypeExpr)?.type?.resolve()?.asReferenceType()?.typeDeclaration?.orElse(null) }.getOrNull() ?: continue
            val matches = if (mr.identifier == "getGroup") isRecipeSubtype(resolvedType) else isCookingSubtype(resolvedType)
            if (matches) {
                actions += { mr.setIdentifier(targetName) }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val targetName = cookingGetterRenames[call.nameAsString] ?: continue
            if (call.arguments.isNotEmpty()) continue
            val resolved = runCatching { call.resolve() }.getOrNull()
            val ownerOk = if (resolved != null) {
                val decl = resolved.declaringType()
                if (call.nameAsString == "getGroup") {
                    decl.qualifiedName.startsWith("net.minecraft.world.item.crafting.") && isRecipeSubtype(decl)
                } else {
                    decl.qualifiedName in setOf(abstractCooking, recipeInterfaceFqn)
                }
            } else {
                // Unknown lambda parameter inside RecordCodecBuilder on a cooking subtype (e.g. `(recipe) -> recipe.getCookingTime()`)
                val sc = call.scope.orElse(null) as? NameExpr
                val lambda = sc?.let { s -> generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.filterIsInstance<LambdaExpr>().firstOrNull { l -> l.parameters.any { p -> p.nameAsString == s.nameAsString } } }
                val enc = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                lambda != null && enc != null && runCatching {
                    val outerClass = enc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(enc)
                    isCookingSubtype(outerClass.resolve())
                }.getOrDefault(false)
            }
            if (ownerOk) {
                actions += { call.setName(targetName) }
            }
        }
        // AbstractCookingRecipe::getIngredients method reference -> LegacyRecipeCompat::getIngredients
        if (modId != null) {
            val compat = "com.modporter.generated.$modId.v2612.recipes.LegacyRecipeCompat"
            for (mr in unit.findAll(MethodReferenceExpr::class.java)) {
                if (mr.identifier != "getIngredients") continue
                val t = (mr.scope as? TypeExpr)?.type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: continue
                val td = runCatching { t.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
                if (td.qualifiedName in setOf(abstractCooking, "net.minecraft.world.item.crafting.SingleItemRecipe")) {
                    markRecipeCompat(project)
                    actions += { mr.setScope(StaticJavaParser.parseExpression(compat)) }
                }
            }
        }

        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
            if (resolved.qualifiedName == abstractCooking || !isCookingSubtype(resolved)) continue
            val directCookingParent = type.extendedTypes.any { ext ->
                runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull() == abstractCooking
            }
            val cookingAncestors = runCatching { resolved.allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
            val hasSourceGroupField = resolved.getAllFields().any { it.name == "group" && it.declaringType().qualifiedName != "net.minecraft.world.item.crafting.SingleItemRecipe" && it.declaringType().qualifiedName != abstractCooking }
            if (!hasSourceGroupField) {
                for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                    if (fa.nameAsString != "group" || !type.isAncestorOf(fa)) continue
                    val scope = fa.scope
                    val targetIsCooking = if (scope is ThisExpr) true
                    else runCatching { scope.calculateResolvedType().asReferenceType().typeDeclaration.orElse(null)?.let(::isCookingSubtype) == true }.getOrDefault(false) ||
                        (scope is NameExpr && fa.findAncestor(LambdaExpr::class.java).map { l -> l.parameters.any { p -> p.nameAsString == scope.nameAsString } }.orElse(false))
                    if (targetIsCooking) {
                        actions += { fa.replace(MethodCallExpr(fa.scope.clone(), "group")) }
                    }
                }
            }
            if (directCookingParent) {
                if (modId != null) {
                    val compat = "com.modporter.generated.$modId.v2612.recipes.LegacyRecipeCompat"
                    var storedTypeField = false
                    for (ctor in type.constructors) {
                        val inv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                        if (inv.isThis || inv.arguments.size != 7) continue
                        val typeArg = inv.getArgument(0).clone()
                        val groupArg = inv.getArgument(1).clone()
                        val bookCatArg = inv.getArgument(2).clone()
                        val ingArg = inv.getArgument(3).clone()
                        val resArg = inv.getArgument(4).clone()
                        val expArg = inv.getArgument(5).clone()
                        val timeArg = inv.getArgument(6).clone()
                        markRecipeCompat(project)
                        storedTypeField = true
                        actions += {
                            inv.arguments.clear()
                            inv.addArgument(StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.Recipe.CommonInfo(true)"))
                            inv.addArgument(StaticJavaParser.parseExpression("new net.minecraft.world.item.crafting.AbstractCookingRecipe.CookingBookInfo($bookCatArg, $groupArg)"))
                            inv.addArgument(ingArg)
                            inv.addArgument(StaticJavaParser.parseExpression("$compat.templateFromStack($resArg)"))
                            inv.addArgument(expArg)
                            inv.addArgument(timeArg)
                            ctor.body.statements.add(1, StaticJavaParser.parseStatement("this.modporterCookingType = $typeArg;"))
                        }
                    }
                    if (storedTypeField && type.fields.none { f -> f.variables.any { it.nameAsString == "modporterCookingType" } }) {
                        actions += {
                            type.addField("$recipeTypeFqn<?>", "modporterCookingType", Modifier.Keyword.PROTECTED, Modifier.Keyword.FINAL)
                            if (type.methods.none { it.nameAsString == "getType" && it.parameters.isEmpty() }) {
                                type.addMember(
                                    StaticJavaParser.parseMethodDeclaration(
                                        "@SuppressWarnings(\"unchecked\") @Override public $recipeTypeFqn<? extends $abstractCooking> getType() { " +
                                            "return ($recipeTypeFqn<? extends $abstractCooking>) this.modporterCookingType; }"
                                    )
                                )
                            }
                        }
                    }
                }
                for (fa in type.findAll(FieldAccessExpr::class.java)) {
                    if (fa.nameAsString == "result" && fa.scope is ThisExpr && type.fields.none { f -> f.variables.any { it.nameAsString == "result" } }) {
                        actions += { fa.replace(StaticJavaParser.parseExpression("this.result().create()")) }
                    }
                }
            }
            for (method in type.methods) {
                if ((method.nameAsString == "getToastSymbol" && method.parameters.isEmpty()) ||
                    (method.nameAsString == "getResultItem" && method.parameters.size == 1) ||
                    (method.nameAsString == "canCraftInDimensions" && method.parameters.size == 2)
                ) {
                    actions += { method.annotations.removeIf { it.nameAsString.endsWith("Override") } }
                }
                if (method.nameAsString == "assemble" && method.parameters.size == 2 &&
                    runCatching { method.getParameter(1).type.resolve().describe() }.getOrNull() == "net.minecraft.core.HolderLookup.Provider"
                ) {
                    val p0Type = method.getParameter(0).typeAsString
                    val p0Name = method.getParameter(0).nameAsString
                    if (type.methods.none { it.nameAsString == "assemble" && it.parameters.size == 1 }) {
                        actions += {
                            method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                            type.addMember(
                                StaticJavaParser.parseMethodDeclaration(
                                    "@Override public net.minecraft.world.item.ItemStack assemble($p0Type $p0Name) { " +
                                        "return this.assemble($p0Name, net.minecraft.core.RegistryAccess.EMPTY); }"
                                )
                            )
                        }
                    }
                }
                if (method.nameAsString == "getSerializer" && method.parameters.isEmpty()) {
                    val targetTypeStr = "$recipeSerializerFqn<? extends $abstractCooking>"
                    actions += {
                        method.setType(targetTypeStr)
                        addUncheckedAndCastReturns(method, targetTypeStr)
                    }
                }
                if (method.nameAsString == "getType" && method.parameters.isEmpty()) {
                    val targetTypeStr = "$recipeTypeFqn<? extends $abstractCooking>"
                    actions += {
                        method.setType(targetTypeStr)
                        addUncheckedAndCastReturns(method, targetTypeStr)
                    }
                }
            }
            if (!type.isAbstract && type.methods.none { it.nameAsString == "furnaceIcon" && it.parameters.isEmpty() } &&
                runCatching { resolved.declaredMethods.none { it.name == "furnaceIcon" } }.getOrDefault(true)
            ) {
                val hasToast = type.methods.any { it.nameAsString == "getToastSymbol" && it.parameters.isEmpty() } ||
                    runCatching { resolved.allAncestors.any { it.qualifiedName != abstractCooking && it.qualifiedName !in setOf("net.minecraft.world.item.crafting.Recipe", "net.minecraft.world.item.crafting.SingleItemRecipe") && it.typeDeclaration.orElse(null)?.declaredMethods.orEmpty().any { m -> m.name == "getToastSymbol" && m.numberOfParams == 0 } } }.getOrDefault(false)
                val bodyExpr = if (hasToast) "this.getToastSymbol().getItem()" else "net.minecraft.world.item.Items.FURNACE"
                actions += {
                    type.addMember(
                        StaticJavaParser.parseMethodDeclaration(
                            "@Override protected net.minecraft.world.item.Item furnaceIcon() { return $bodyExpr; }"
                        )
                    )
                }
            }
            if (!type.isAbstract && type.methods.none { it.nameAsString == "recipeBookCategory" && it.parameters.isEmpty() } &&
                runCatching { resolved.declaredMethods.none { it.name == "recipeBookCategory" && it.numberOfParams == 0 } }.getOrDefault(true)
            ) {
                actions += {
                    type.addMember(
                        StaticJavaParser.parseMethodDeclaration(
                            "@Override public net.minecraft.world.item.crafting.RecipeBookCategory recipeBookCategory() { return net.minecraft.world.item.crafting.RecipeBookCategories.FURNACE_MISC; }"
                        )
                    )
                }
            }
        }
    }

    private fun blockStateRecipes(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val absBlockState = "com.aetherteam.nitrogen.recipe.recipes.AbstractBlockStateRecipe"
        val serializerTarget = "net.minecraft.world.item.crafting.RecipeSerializer<? extends $absBlockState>"
        val typeTarget = "net.minecraft.world.item.crafting.RecipeType<? extends $absBlockState>"
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
            if (resolved.qualifiedName == absBlockState ||
                runCatching { resolved.allAncestors.none { it.qualifiedName == absBlockState } }.getOrDefault(true)
            ) continue
            for (ctor in type.constructors) {
                val inv = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
                if (inv.isThis || inv.arguments.isEmpty()) continue
                val p0Type = runCatching { inv.getArgument(0).calculateResolvedType().describe() }.getOrNull() ?: continue
                if (p0Type.startsWith("net.minecraft.world.item.crafting.RecipeType<?") && !p0Type.contains(absBlockState)) {
                    actions += {
                        if (ctor.annotations.none { it.nameAsString == "SuppressWarnings" }) {
                            ctor.addAnnotation(SingleMemberAnnotationExpr(Name("SuppressWarnings"), StringLiteralExpr("unchecked")))
                        }
                        inv.setArgument(0, CastExpr(StaticJavaParser.parseType(typeTarget), EnclosedExpr(inv.getArgument(0).clone())))
                    }
                }
            }
            for (method in type.methods) {
                if (method.nameAsString == "getSerializer" && method.parameters.isEmpty()) {
                    actions += {
                        method.setType(serializerTarget)
                        if (method.annotations.none { it.nameAsString == "SuppressWarnings" }) {
                            method.addAnnotation(SingleMemberAnnotationExpr(Name("SuppressWarnings"), StringLiteralExpr("unchecked")))
                        }
                        for (ret in method.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)) {
                            if (ret.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) !== method) continue
                            val expr = ret.expression.orElse(null) ?: continue
                            if (expr is NullLiteralExpr) continue
                            ret.setExpression(CastExpr(StaticJavaParser.parseType(serializerTarget), EnclosedExpr(expr.clone())))
                        }
                    }
                }
            }
        }
    }

    fun generated(project: Path): Map<Path, String> = registriesGenerated(project) + serializersGenerated(project)

    private fun registriesGenerated(project: Path): Map<Path, String> {
        val qualified = registriesHelper ?: return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyRecipeRegistries.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    private fun serializersGenerated(project: Path): Map<Path, String> {
        val qualified = helper ?: return emptyMap()
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package ${qualified.substringBeforeLast('.')};
            public final class LegacyRecipeSerializers {
                private LegacyRecipeSerializers() {}
                public static <T extends net.minecraft.world.item.crafting.CraftingRecipe> net.minecraft.world.item.crafting.RecipeSerializer<T> simple(
                        java.util.function.Function<net.minecraft.world.item.crafting.CraftingBookCategory, T> factory) {
                    com.mojang.serialization.MapCodec<T> codec = com.mojang.serialization.codecs.RecordCodecBuilder.mapCodec(instance -> instance.group(
                        net.minecraft.world.item.crafting.CraftingBookCategory.CODEC.fieldOf("category").orElse(net.minecraft.world.item.crafting.CraftingBookCategory.MISC)
                            .forGetter(net.minecraft.world.item.crafting.CraftingRecipe::category)).apply(instance, factory));
                    net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, T> stream = net.minecraft.network.codec.StreamCodec.composite(
                        net.minecraft.world.item.crafting.CraftingBookCategory.STREAM_CODEC, net.minecraft.world.item.crafting.CraftingRecipe::category, factory);
                    return new net.minecraft.world.item.crafting.RecipeSerializer<>(codec, stream);
                }
            }
        """.trimIndent() + "\n"
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }
}
