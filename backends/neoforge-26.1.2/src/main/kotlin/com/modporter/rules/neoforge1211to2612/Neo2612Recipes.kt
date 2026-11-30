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
class Neo2612Recipes {
    private var helper: String? = null
    private var registriesHelper: String? = null

    private fun registries(project: Path): String {
        val mod = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Recipe registries adapter needs a literal owning mod_id or rootProject.name" }
        return "com.modporter.generated.$mod.v2612.recipes.LegacyRecipeRegistries".also { registriesHelper = it }
    }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        assemblyMixins(project, unit, actions)
        assemblyCalls(project, unit, actions)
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
                    actions += { method.setType("net.minecraft.world.item.crafting.RecipeSerializer<? extends $bound>") }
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
