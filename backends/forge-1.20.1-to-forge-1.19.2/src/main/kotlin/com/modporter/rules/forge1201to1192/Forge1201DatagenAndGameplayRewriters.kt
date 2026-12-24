package com.modporter.rules.forge1201to1192

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * SDK-verified Forge 1.20.1 -> Forge 1.19.2 rewrites for datagen providers, recipe builders,
 * and GameTest boolean assertions:
 *  - `PackOutput` -> `DataGenerator` (`generator.getPackOutput()` -> `generator`)
 *  - `RecipeProvider.buildRecipes` -> `buildCraftingRecipes`
 *  - Drop 1.20.1 `RecipeCategory` arg from `ShapedRecipeBuilder.shaped`, `ShapelessRecipeBuilder.shapeless`,
 *    `SimpleCookingRecipeBuilder.*`, and `SingleItemRecipeBuilder.stonecutting`
 *  - `SimpleCraftingRecipeSerializer` -> `SimpleRecipeSerializer`
 *  - `GameTestHelper.assertTrue/assertFalse` -> `modporter$checkGameTest` (eager message evaluation)
 */
internal object Forge1201DatagenAndGameplayRewriters {
    const val RULE_PACK_OUTPUT = "forge1201-1192.pack-output"
    const val RULE_RECIPE_DATAGEN = "forge1201-1192.recipe-datagen"
    const val RULE_LOOT_DATAGEN = "forge1201-1192.loot-datagen"
    const val RULE_SIMPLE_RECIPE_SERIALIZER = "forge1201-1192.simple-recipe-serializer"
    const val RULE_GAMETEST_ASSERT = "forge1201-1192.gametest-assert"

    private const val BLOCK_LOOT_SUB_FQN = "net.minecraft.data.loot.BlockLootSubProvider"
    private const val BLOCK_LOOT_1192_FQN = "net.minecraft.data.loot.BlockLoot"
    private const val FEATURE_FLAGS_FQN = "net.minecraft.world.flag.FeatureFlags"
    private const val LOOT_TABLE_PROVIDER_FQN = "net.minecraft.data.loot.LootTableProvider"
    private const val SUB_PROVIDER_ENTRY_FQN = "net.minecraft.data.loot.LootTableProvider.SubProviderEntry"
    private const val LOOT_ENTRY_PAIR_TYPE =
        "com.mojang.datafixers.util.Pair<java.util.function.Supplier<java.util.function.Consumer<java.util.function.BiConsumer<net.minecraft.resources.ResourceLocation, net.minecraft.world.level.storage.loot.LootTable.Builder>>>, net.minecraft.world.level.storage.loot.parameters.LootContextParamSet>"
    private const val LOOT_SUB_HELPER = "modporter\$lootSubProvider"
    private const val LOOT_PROVIDER_HELPER = "modporter\$lootTableProvider"
    private const val LOOT_SUB_HELPER_SOURCE = """
    private static $LOOT_ENTRY_PAIR_TYPE $LOOT_SUB_HELPER(
            java.util.function.Supplier<? extends java.util.function.Consumer<java.util.function.BiConsumer<net.minecraft.resources.ResourceLocation, net.minecraft.world.level.storage.loot.LootTable.Builder>>> provider,
            net.minecraft.world.level.storage.loot.parameters.LootContextParamSet paramSet) {
        return com.mojang.datafixers.util.Pair.of(provider::get, paramSet);
    }
    """
    private const val LOOT_PROVIDER_HELPER_SOURCE = """
    private static net.minecraft.data.loot.LootTableProvider $LOOT_PROVIDER_HELPER(
            net.minecraft.data.DataGenerator gen,
            java.util.Set<net.minecraft.resources.ResourceLocation> requiredTables,
            java.util.List<$LOOT_ENTRY_PAIR_TYPE> subProviders) {
        return new net.minecraft.data.loot.LootTableProvider(gen) {
            @Override
            protected java.util.List<$LOOT_ENTRY_PAIR_TYPE> getTables() {
                return subProviders;
            }
            @Override
            protected void validate(java.util.Map<net.minecraft.resources.ResourceLocation, net.minecraft.world.level.storage.loot.LootTable> map, net.minecraft.world.level.storage.loot.ValidationContext validationtracker) {
                for (net.minecraft.resources.ResourceLocation req : requiredTables) {
                    if (!map.containsKey(req)) {
                        validationtracker.reportProblem("Missing built-in table: " + req);
                    }
                }
                map.forEach((id, table) -> net.minecraft.world.level.storage.loot.LootTables.validate(validationtracker, id, table));
            }
        };
    }
    """

    private const val PACK_OUTPUT_FQN = "net.minecraft.data.PackOutput"
    private const val DATA_GEN_FQN = "net.minecraft.data.DataGenerator"
    private const val RECIPE_CATEGORY_FQN = "net.minecraft.data.recipes.RecipeCategory"
    private const val RECIPE_PROVIDER_FQN = "net.minecraft.data.recipes.RecipeProvider"
    private const val SIMPLE_CRAFTING_SER = "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer"
    private const val SIMPLE_SER_1192 = "net.minecraft.world.item.crafting.SimpleRecipeSerializer"
    private const val GAMETEST_HELPER_FQN = "net.minecraft.gametest.framework.GameTestHelper"
    private const val CHECK_HELPER = "modporter\$checkGameTest"

    private val CHECK_HELPER_SOURCE = """
    private static void $CHECK_HELPER(net.minecraft.gametest.framework.GameTestHelper receiver,
            boolean expected, boolean actual, String message) {
        if (receiver == null) throw new NullPointerException();
        if (actual != expected) {
            throw new net.minecraft.gametest.framework.GameTestAssertException(message);
        }
    }
    """.trimIndent()

    data class RewriteOutcome(
        val updatedSource: String? = null,
        val changes: List<Change> = emptyList(),
        val refusals: List<RuleRefusal> = emptyList(),
    )

    private fun hasImport(unit: CompilationUnit, fqn: String): Boolean =
        unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }

    private fun isShadowedType(unit: CompilationUnit, simpleName: String): Boolean =
        unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simpleName } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == simpleName }

    fun rewrite(
        file: Path,
        unit: CompilationUnit,
        sdkContext: Forge1201BackportSdkContext? = null,
        projectTypeIndex: Forge1201NameResolution.ProjectTypeIndex? = null,
    ): RewriteOutcome {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        var changed = false

        // 1. PackOutput -> DataGenerator
        if (hasImport(unit, PACK_OUTPUT_FQN)) {
            if (isShadowedType(unit, "PackOutput")) {
                val poAnalysis = Forge1201NameResolution.analyzeSourceReferences(
                    file = file, unit = unit, srcFqn = PACK_OUTPUT_FQN,
                    hasExplicitImport = true, hasWildcardImport = false,
                    sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                if (!poAnalysis.hasAmbiguity && !poAnalysis.hasMcRefs &&
                    (poAnalysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, "PackOutput"))
                ) {
                    val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == PACK_OUTPUT_FQN }
                    if (imp != null) {
                        imp.remove()
                        changes += Change(file, imp.begin.map { it.line }.orElse(1),
                            "Remove unused 1.20.1 SDK import $PACK_OUTPUT_FQN (all references bind to project declarations)",
                            PACK_OUTPUT_FQN, "(removed)", Confidence.HIGH, RULE_PACK_OUTPUT)
                        changed = true
                    }
                } else {
                    refusals += RuleRefusal(RULE_PACK_OUTPUT, file, 1,
                        poAnalysis.ambiguousNodes.firstOrNull()?.second ?: "PackOutput is shadowed by a project declaration")
                }
            } else {
                val dgPlan = Forge1201NameResolution.planTargetType(
                    file, unit, DATA_GEN_FQN, needExprPosition = false,
                    srcSimpleBeingReplaced = "PackOutput", sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                if (dgPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                    refusals += RuleRefusal(RULE_PACK_OUTPUT, file, 1, dgPlan.reason ?: "DataGenerator is shadowed")
                } else {
                    for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                        if (call.nameAsString == "getPackOutput" && call.arguments.isEmpty() && call.scope.isPresent) {
                            val scope = call.scope.get().clone()
                            call.replace(scope)
                            changes += Change(file, call.begin.map { it.line }.orElse(1),
                                "Rewrite generator.getPackOutput() -> generator",
                                "getPackOutput()", "generator", Confidence.HIGH, RULE_PACK_OUTPUT)
                            changed = true
                        }
                    }
                    for (t in unit.findAll(ClassOrInterfaceType::class.java).toList()) {
                        if (t.nameAsString == "PackOutput" && (!t.scope.isPresent || t.toString() == PACK_OUTPUT_FQN)) {
                            Forge1201NameResolution.applyTypeTarget(t, dgPlan.refText)
                            changes += Change(file, t.begin.map { it.line }.orElse(1),
                                "Rename type PackOutput -> ${dgPlan.refText}", "PackOutput", dgPlan.refText, Confidence.HIGH, RULE_PACK_OUTPUT)
                            changed = true
                        }
                    }
                    val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == PACK_OUTPUT_FQN }
                    if (imp != null) {
                        if (dgPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN || hasImport(unit, DATA_GEN_FQN)) {
                            imp.remove()
                        } else {
                            imp.setName(DATA_GEN_FQN)
                        }
                        changed = true
                    }
                }
            }
        }

        // 2. RecipeProvider.buildRecipes -> buildCraftingRecipes
        val hasRecipesWildcard = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.data.recipes" }
        if (hasImport(unit, RECIPE_PROVIDER_FQN) || hasRecipesWildcard) {
            for (md in unit.findAll(MethodDeclaration::class.java).toList()) {
                if (md.nameAsString == "buildRecipes" && md.parameters.size == 1 &&
                    md.annotations.any { it.nameAsString == "Override" }
                ) {
                    val cls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val isRecipeProviderSub = cls != null && (
                        cls.extendedTypes.any { it.nameAsString == "RecipeProvider" || it.nameAsString.endsWith("RecipeProvider") }
                        )
                    val hasFinishedRecipeParam = md.parameters[0].typeAsString.contains("FinishedRecipe")
                    if (isRecipeProviderSub && (cls!!.extendedTypes.any { it.nameAsString == "RecipeProvider" } || hasFinishedRecipeParam)) {
                        md.setName("buildCraftingRecipes")
                        changes += Change(file, md.begin.map { it.line }.orElse(1),
                            "Rewrite RecipeProvider.buildRecipes -> buildCraftingRecipes",
                            "buildRecipes", "buildCraftingRecipes", Confidence.HIGH, RULE_RECIPE_DATAGEN)
                        changed = true
                    }
                }
            }
        }

        // 3. Drop RecipeCategory arg from recipe builders
        if ((hasImport(unit, RECIPE_CATEGORY_FQN) || hasRecipesWildcard) && !isShadowedType(unit, "RecipeCategory")) {
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                val owner = call.scope.orElse(null)?.toString() ?: continue
                val name = call.nameAsString
                val catIdx = when {
                    owner == "ShapedRecipeBuilder" && name == "shaped" && call.arguments.size >= 2 -> 0
                    owner == "ShapelessRecipeBuilder" && name == "shapeless" && call.arguments.size >= 2 -> 0
                    owner == "SimpleCookingRecipeBuilder" && name in setOf("smelting", "blasting", "smoking", "campfireCooking") && call.arguments.size >= 3 -> 1
                    owner == "SingleItemRecipeBuilder" && name == "stonecutting" && call.arguments.size >= 3 -> 1
                    else -> continue
                }
                val argStr = call.getArgument(catIdx).toString()
                if (argStr.startsWith("RecipeCategory.")) {
                    val newArgs = NodeList(call.arguments.mapIndexedNotNull { i, e -> if (i == catIdx) null else e.clone() })
                    call.setArguments(newArgs)
                    changes += Change(file, call.begin.map { it.line }.orElse(1),
                        "Drop 1.20.1 $argStr from $owner.$name",
                        "$owner.$name(..., $argStr, ...)", "$owner.$name(...)", Confidence.HIGH, RULE_RECIPE_DATAGEN)
                    changed = true
                }
            }
            val stillUsed = unit.findAll(NameExpr::class.java).any { it.nameAsString == "RecipeCategory" } ||
                unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "RecipeCategory" }
            if (!stillUsed) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == RECIPE_CATEGORY_FQN }.forEach { it.remove() }
                changed = true
            }
        }

        // 4. SimpleCraftingRecipeSerializer -> SimpleRecipeSerializer
        if (hasImport(unit, SIMPLE_CRAFTING_SER)) {
            if (isShadowedType(unit, "SimpleCraftingRecipeSerializer")) {
                val srAnalysis = Forge1201NameResolution.analyzeSourceReferences(
                    file = file, unit = unit, srcFqn = SIMPLE_CRAFTING_SER,
                    hasExplicitImport = true, hasWildcardImport = false,
                    sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                if (!srAnalysis.hasAmbiguity && !srAnalysis.hasMcRefs &&
                    (srAnalysis.hasUserRefs || Forge1201NameResolution.hasAnyUnitTypeOrTypeParamDecl(unit, "SimpleCraftingRecipeSerializer"))
                ) {
                    val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == SIMPLE_CRAFTING_SER }
                    if (imp != null) {
                        imp.remove()
                        changes += Change(file, imp.begin.map { it.line }.orElse(1),
                            "Remove unused 1.20.1 SDK import $SIMPLE_CRAFTING_SER (all references bind to project declarations)",
                            SIMPLE_CRAFTING_SER, "(removed)", Confidence.HIGH, RULE_SIMPLE_RECIPE_SERIALIZER)
                        changed = true
                    }
                } else {
                    refusals += RuleRefusal(RULE_SIMPLE_RECIPE_SERIALIZER, file, 1,
                        srAnalysis.ambiguousNodes.firstOrNull()?.second ?: "SimpleCraftingRecipeSerializer is shadowed by a project declaration")
                }
            } else {
                val srsPlan = Forge1201NameResolution.planTargetType(
                    file, unit, SIMPLE_SER_1192, needExprPosition = false,
                    srcSimpleBeingReplaced = "SimpleCraftingRecipeSerializer", sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
                )
                if (srsPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                    refusals += RuleRefusal(RULE_SIMPLE_RECIPE_SERIALIZER, file, 1, srsPlan.reason ?: "SimpleRecipeSerializer is shadowed")
                } else {
                    for (t in unit.findAll(ClassOrInterfaceType::class.java).toList()) {
                        if (t.nameAsString == "SimpleCraftingRecipeSerializer") {
                            Forge1201NameResolution.applyTypeTarget(t, srsPlan.refText)
                            changes += Change(file, t.begin.map { it.line }.orElse(1),
                                "Rename SimpleCraftingRecipeSerializer -> ${srsPlan.refText}",
                                "SimpleCraftingRecipeSerializer", srsPlan.refText, Confidence.HIGH, RULE_SIMPLE_RECIPE_SERIALIZER)
                            changed = true
                        }
                    }
                    val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == SIMPLE_CRAFTING_SER }
                    if (imp != null) {
                        if (srsPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN || hasImport(unit, SIMPLE_SER_1192)) {
                            imp.remove()
                        } else {
                            imp.setName(SIMPLE_SER_1192)
                        }
                        changed = true
                    }
                }
            }
        }

        // 4b. CustomRecipe / CraftingRecipe 1.20.1 CraftingBookCategory & RegistryAccess parameter removal
        val craftingBookFqn = "net.minecraft.world.item.crafting.CraftingBookCategory"
        val hasCraftingWildcard = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.world.item.crafting" }
        val registryAccessFqn = "net.minecraft.core.RegistryAccess"
        if ((hasImport(unit, craftingBookFqn) || hasCraftingWildcard) && !isShadowedType(unit, "CraftingBookCategory")) {
            for (ctor in unit.findAll(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).toList()) {
                if (ctor.parameters.size == 2 && ctor.parameters[1].typeAsString == "CraftingBookCategory") {
                    val catParam = ctor.parameters[1].nameAsString
                    val superCall = ctor.body.findFirst(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).orElse(null)
                    if (superCall != null && !superCall.isThis && superCall.arguments.size == 2 &&
                        superCall.getArgument(1).toString() == catParam
                    ) {
                        superCall.arguments.removeAt(1)
                        ctor.parameters.removeAt(1)
                        changes += Change(file, ctor.begin.map { it.line }.orElse(1),
                            "Drop 1.20.1 CraftingBookCategory parameter from CustomRecipe constructor",
                            "(ResourceLocation, CraftingBookCategory)", "(ResourceLocation)", Confidence.HIGH, RULE_SIMPLE_RECIPE_SERIALIZER)
                        changed = true
                    } else {
                        refusals += RuleRefusal(RULE_SIMPLE_RECIPE_SERIALIZER, file, ctor.begin.map { it.line }.orElse(1),
                            "CustomRecipe constructor uses CraftingBookCategory outside direct super(...) call")
                    }
                }
            }
            for (md in unit.findAll(MethodDeclaration::class.java).toList()) {
                if (md.nameAsString == "category" && md.parameters.isEmpty() &&
                    md.typeAsString == "CraftingBookCategory" &&
                    md.annotations.any { it.nameAsString == "Override" }
                ) {
                    val cls = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val isCraftingRecipe = cls != null && (
                        cls.implementedTypes.any { it.nameAsString == "CraftingRecipe" } ||
                            cls.extendedTypes.any { it.nameAsString == "CustomRecipe" }
                        )
                    if (isCraftingRecipe) {
                        md.remove()
                        changes += Change(file, md.begin.map { it.line }.orElse(1),
                            "Remove 1.20.1 CraftingRecipe.category() override absent on Forge 1.19.2",
                            "@Override public CraftingBookCategory category()", "(removed)", Confidence.HIGH, RULE_SIMPLE_RECIPE_SERIALIZER)
                        changed = true
                    }
                }
            }
            val stillUsed = unit.findAll(NameExpr::class.java).any { it.nameAsString == "CraftingBookCategory" } ||
                unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "CraftingBookCategory" }
            if (!stillUsed) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == craftingBookFqn }.forEach { it.remove() }
                changed = true
            }
        }
        if (hasImport(unit, registryAccessFqn) && !isShadowedType(unit, "RegistryAccess")) {
            for (md in unit.findAll(MethodDeclaration::class.java).toList()) {
                if (md.nameAsString in setOf("assemble", "getResultItem") &&
                    md.annotations.any { it.nameAsString == "Override" } &&
                    md.parameters.lastOrNull()?.typeAsString == "RegistryAccess"
                ) {
                    val paramName = md.parameters.last().nameAsString
                    val bodyUsesParam = md.body.orElse(null)?.findAll(NameExpr::class.java)?.any { it.nameAsString == paramName } == true
                    if (bodyUsesParam) {
                        refusals += RuleRefusal(RULE_SIMPLE_RECIPE_SERIALIZER, file, md.begin.map { it.line }.orElse(1),
                            "Recipe.${md.nameAsString} uses RegistryAccess parameter; cannot drop losslessly for Forge 1.19.2")
                    } else {
                        md.parameters.removeAt(md.parameters.size - 1)
                        changes += Change(file, md.begin.map { it.line }.orElse(1),
                            "Drop unused 1.20.1 RegistryAccess parameter from Recipe.${md.nameAsString}",
                            "${md.nameAsString}(..., RegistryAccess)", "${md.nameAsString}(...)", Confidence.HIGH, RULE_SIMPLE_RECIPE_SERIALIZER)
                        changed = true
                    }
                }
            }
            val stillUsed = unit.findAll(NameExpr::class.java).any { it.nameAsString == "RegistryAccess" } ||
                unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "RegistryAccess" }
            if (!stillUsed) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == registryAccessFqn }.forEach { it.remove() }
                changed = true
            }
        }

        // 4c. BlockLootSubProvider -> BlockLoot
        val hasBlockLootSubImport = hasImport(unit, BLOCK_LOOT_SUB_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.data.loot" }
        val hasBlockLootSubFqn = unit.findAll(ClassOrInterfaceType::class.java).any { it.toString() == BLOCK_LOOT_SUB_FQN } ||
            unit.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { it.typeAsString == BLOCK_LOOT_SUB_FQN }
        if ((hasBlockLootSubImport && (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "BlockLootSubProvider" } ||
                unit.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { it.typeAsString == "BlockLootSubProvider" })) ||
            hasBlockLootSubFqn
        ) {
            val blockLootPlan = Forge1201NameResolution.planTargetType(
                file, unit, BLOCK_LOOT_1192_FQN, needExprPosition = false,
                srcSimpleBeingReplaced = "BlockLootSubProvider", sdkContext = sdkContext, projectTypeIndex = projectTypeIndex,
            )
            if (isShadowedType(unit, "BlockLootSubProvider")) {
                refusals += RuleRefusal(RULE_LOOT_DATAGEN, file, 1,
                    "BlockLootSubProvider is shadowed by a project declaration")
            } else if (blockLootPlan.mode == Forge1201NameResolution.TargetRefMode.REFUSE) {
                refusals += RuleRefusal(RULE_LOOT_DATAGEN, file, 1,
                    blockLootPlan.reason ?: "BlockLoot is shadowed")
            } else {
                val blockLootSubClasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
                    cls.extendedTypes.any { it.nameAsString == "BlockLootSubProvider" }
                }
                var blockLootBlocked = false
                for (cls in blockLootSubClasses) {
                    val paramNamesByCtor = cls.constructors.associateWith { c -> c.parameters.map { it.nameAsString }.toSet() }
                    for (ctor in cls.constructors) {
                        val superCall = ctor.body.findFirst(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).orElse(null)
                            ?: continue
                        if (superCall.isThis || superCall.arguments.size != 2) continue
                        val expArg = superCall.getArgument(0).toString().replace(" ", "")
                        val flagArg = superCall.getArgument(1).toString().replace(" ", "")
                        val validExp = expArg == "Set.of()" || expArg == "Collections.emptySet()" ||
                            expArg == "java.util.Set.of()" || expArg == "java.util.Collections.emptySet()" ||
                            (superCall.getArgument(0) is NameExpr && superCall.getArgument(0).toString() in (paramNamesByCtor[ctor] ?: emptySet()))
                        val validFlags = flagArg in setOf(
                            "FeatureFlags.DEFAULT_FLAGS", "FeatureFlags.VANILLA_SET", "FeatureFlags.REGISTRY.allFlags()",
                            "$FEATURE_FLAGS_FQN.DEFAULT_FLAGS", "$FEATURE_FLAGS_FQN.VANILLA_SET", "$FEATURE_FLAGS_FQN.REGISTRY.allFlags()",
                        )
                        if (!validExp || !validFlags) {
                            refusals += RuleRefusal(RULE_LOOT_DATAGEN, file, superCall.begin.map { it.line }.orElse(1),
                                "BlockLootSubProvider super(${superCall.getArgument(0)}, ${superCall.getArgument(1)}) cannot be lowered losslessly to BlockLoot()")
                            blockLootBlocked = true
                        }
                    }
                    val hasAddTables = cls.methods.any { it.nameAsString == "addTables" && it.parameters.isEmpty() }
                    for (md in cls.methods) {
                        if (md.nameAsString == "generate" && md.parameters.isEmpty() && md.annotations.any { it.nameAsString == "Override" }) {
                            if (hasAddTables) {
                                val stmts = md.body.orElse(null)?.statements
                                val onlyDelegates = stmts != null && stmts.size == 1 &&
                                    stmts[0].toString().trim() in setOf("this.addTables();", "addTables();")
                                if (!onlyDelegates) {
                                    refusals += RuleRefusal(RULE_LOOT_DATAGEN, file, md.begin.map { it.line }.orElse(1),
                                        "BlockLootSubProvider subclass declares both addTables() and non-delegating generate()")
                                    blockLootBlocked = true
                                }
                            }
                        }
                    }
                }
                if (!blockLootBlocked) {
                    for (cls in blockLootSubClasses) {
                        for (ctor in cls.constructors) {
                            val superCall = ctor.body.findFirst(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).orElse(null)
                                ?: continue
                            if (superCall.isThis || superCall.arguments.size != 2) continue
                            superCall.setArguments(NodeList())
                            changes += Change(file, superCall.begin.map { it.line }.orElse(1),
                                "Lower BlockLootSubProvider super(explosionResistant, flags) -> BlockLoot super()",
                                "super(..., FeatureFlags)", "super()", Confidence.HIGH, RULE_LOOT_DATAGEN)
                            changed = true
                        }
                        val hasAddTables = cls.methods.any { it.nameAsString == "addTables" && it.parameters.isEmpty() }
                        for (md in cls.methods) {
                            if (md.nameAsString == "generate" && md.parameters.isEmpty() && md.annotations.any { it.nameAsString == "Override" }) {
                                if (hasAddTables) {
                                    md.annotations.filter { it.nameAsString == "Override" }.forEach { it.remove() }
                                    changes += Change(file, md.begin.map { it.line }.orElse(1),
                                        "Remove @Override from delegating generate() after lowering BlockLootSubProvider -> BlockLoot",
                                        "@Override protected void generate()", "protected void generate()", Confidence.HIGH, RULE_LOOT_DATAGEN)
                                    changed = true
                                } else {
                                    md.setName("addTables")
                                    changes += Change(file, md.begin.map { it.line }.orElse(1),
                                        "Rename BlockLootSubProvider.generate() -> BlockLoot.addTables()",
                                        "generate()", "addTables()", Confidence.HIGH, RULE_LOOT_DATAGEN)
                                    changed = true
                                }
                            }
                        }
                    }
                    for (t in unit.findAll(ClassOrInterfaceType::class.java).toList()) {
                        if (t.nameAsString == "BlockLootSubProvider" && (!t.scope.isPresent || t.toString() == BLOCK_LOOT_SUB_FQN)) {
                            Forge1201NameResolution.applyTypeTarget(t, blockLootPlan.refText)
                            changes += Change(file, t.begin.map { it.line }.orElse(1),
                                "Rename BlockLootSubProvider -> ${blockLootPlan.refText}",
                                "BlockLootSubProvider", blockLootPlan.refText, Confidence.HIGH, RULE_LOOT_DATAGEN)
                            changed = true
                        }
                    }
                    for (ce in unit.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).toList()) {
                        if (ce.typeAsString == "BlockLootSubProvider" || ce.typeAsString == BLOCK_LOOT_SUB_FQN) {
                            ce.setType(Forge1201NameResolution.parseTypeNode(blockLootPlan.refText))
                            changes += Change(file, ce.begin.map { it.line }.orElse(1),
                                "Rename BlockLootSubProvider.class -> ${blockLootPlan.refText}.class",
                                "BlockLootSubProvider.class", "${blockLootPlan.refText}.class", Confidence.HIGH, RULE_LOOT_DATAGEN)
                            changed = true
                        }
                    }
                    val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == BLOCK_LOOT_SUB_FQN }
                    if (blockLootPlan.mode == Forge1201NameResolution.TargetRefMode.USE_FQN) {
                        imp?.remove()
                        if (imp != null) changed = true
                    } else if (imp != null) {
                        if (!hasImport(unit, BLOCK_LOOT_1192_FQN)) imp.setName(BLOCK_LOOT_1192_FQN) else imp.remove()
                        changed = true
                    } else if (!hasImport(unit, BLOCK_LOOT_1192_FQN) &&
                        unit.imports.none { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.data.loot" }
                    ) {
                        unit.addImport(BLOCK_LOOT_1192_FQN)
                        changed = true
                    }
                    val stillUsesFlags = unit.findAll(NameExpr::class.java).any { it.nameAsString == "FeatureFlags" } ||
                        unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "FeatureFlags" }
                    if (!stillUsesFlags) {
                        unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == FEATURE_FLAGS_FQN }.forEach { it.remove() }
                    }
                }
            }
        }

        // 4d. LootTableProvider.SubProviderEntry & 3-arg LootTableProvider -> 1.19.2 Pair<...> + overrides
        val hasLootProviderOwner = hasImport(unit, LOOT_TABLE_PROVIDER_FQN) ||
            hasImport(unit, SUB_PROVIDER_ENTRY_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.data.loot" }
        val hasSubProviderEntryImport = hasImport(unit, SUB_PROVIDER_ENTRY_FQN)
        val inheritsLootTableProvider = unit.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
            cls.extendedTypes.any { et -> et.nameAsString == "LootTableProvider" }
        }
        fun isOwnedSubProviderType(t: ClassOrInterfaceType): Boolean =
            t.nameAsString == "SubProviderEntry" && (
                hasSubProviderEntryImport ||
                    inheritsLootTableProvider ||
                    t.scope.orElse(null)?.nameAsString == "LootTableProvider" ||
                    t.toString() == SUB_PROVIDER_ENTRY_FQN
                )
        val hasSubProviderRef = unit.findAll(ClassOrInterfaceType::class.java).any(::isOwnedSubProviderType)
        val hasThreeArgLootCtor = unit.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).any {
            it.arguments.size == 3 && (it.type.nameAsString == "LootTableProvider" || it.typeAsString == LOOT_TABLE_PROVIDER_FQN)
        }
        val hasThreeArgLootSuper = unit.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).any {
            !it.isThis && it.arguments.size == 3 && inheritsLootTableProvider
        }
        if (hasLootProviderOwner && (hasSubProviderRef || hasThreeArgLootCtor || hasThreeArgLootSuper)) {
            val primaryClass = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull()
            if (isShadowedType(unit, "SubProviderEntry") || isShadowedType(unit, "LootTableProvider")) {
                refusals += RuleRefusal(RULE_LOOT_DATAGEN, file, 1,
                    "LootTableProvider or SubProviderEntry is shadowed by a project declaration")
            } else if (primaryClass == null) {
                refusals += RuleRefusal(RULE_LOOT_DATAGEN, file, 1,
                    "LootTableProvider lowering requires a top-level class")
            } else {
                var needsSubHelper = false
                var needsProviderHelper = false
                for (oce in unit.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).toList()) {
                    if (oce.arguments.size == 2 && isOwnedSubProviderType(oce.type)) {
                        oce.replace(MethodCallExpr(null, LOOT_SUB_HELPER, NodeList(oce.getArgument(0).clone(), oce.getArgument(1).clone())))
                        needsSubHelper = true
                        changes += Change(file, oce.begin.map { it.line }.orElse(1),
                            "Lower new SubProviderEntry(supplier, paramSet) -> 1.19.2 Pair.of",
                            "new SubProviderEntry(...)", "$LOOT_SUB_HELPER(...)", Confidence.HIGH, RULE_LOOT_DATAGEN)
                        changed = true
                    } else if (oce.arguments.size == 3 &&
                        (oce.type.nameAsString == "LootTableProvider" || oce.typeAsString == LOOT_TABLE_PROVIDER_FQN)
                    ) {
                        oce.replace(MethodCallExpr(null, LOOT_PROVIDER_HELPER, NodeList(oce.getArgument(0).clone(), oce.getArgument(1).clone(), oce.getArgument(2).clone())))
                        needsProviderHelper = true
                        changes += Change(file, oce.begin.map { it.line }.orElse(1),
                            "Lower 3-arg new LootTableProvider(gen, req, subs) -> 1.19.2 helper",
                            "new LootTableProvider(gen, req, subs)", "$LOOT_PROVIDER_HELPER(...)", Confidence.HIGH, RULE_LOOT_DATAGEN)
                        changed = true
                    }
                }
                for (t in unit.findAll(ClassOrInterfaceType::class.java).toList()) {
                    if (isOwnedSubProviderType(t)) {
                        t.replace(StaticJavaParser.parseClassOrInterfaceType(LOOT_ENTRY_PAIR_TYPE))
                        changes += Change(file, t.begin.map { it.line }.orElse(1),
                            "Lower LootTableProvider.SubProviderEntry type -> 1.19.2 Pair<...>",
                            "SubProviderEntry", "Pair<...>", Confidence.HIGH, RULE_LOOT_DATAGEN)
                        changed = true
                    }
                }
                for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
                    if (cls.extendedTypes.none { it.nameAsString == "LootTableProvider" }) continue
                    var lowerSub = false
                    for (ctor in cls.constructors) {
                        val superCall = ctor.body.findFirst(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java).orElse(null)
                            ?: continue
                        if (superCall.isThis || superCall.arguments.size != 3) continue
                        val genArg = superCall.getArgument(0).clone()
                        val reqArg = superCall.getArgument(1).clone()
                        val subsArg = superCall.getArgument(2).clone()
                        superCall.setArguments(NodeList(genArg))
                        ctor.body.addStatement(1, StaticJavaParser.parseStatement("this.modporter\$requiredTables = $reqArg;"))
                        ctor.body.addStatement(2, StaticJavaParser.parseStatement("this.modporter\$subProviders = $subsArg;"))
                        lowerSub = true
                        changes += Change(file, superCall.begin.map { it.line }.orElse(1),
                            "Lower LootTableProvider super(gen, req, subs) -> super(gen) + 1.19.2 getTables()/validate()",
                            "super(gen, req, subs)", "super(gen)", Confidence.HIGH, RULE_LOOT_DATAGEN)
                        changed = true
                    }
                    if (lowerSub) {
                        if (cls.fields.none { f -> f.variables.any { it.nameAsString == "modporter\$requiredTables" } }) {
                            cls.addMember(StaticJavaParser.parseBodyDeclaration("private java.util.Set<net.minecraft.resources.ResourceLocation> modporter\$requiredTables;"))
                        }
                        if (cls.fields.none { f -> f.variables.any { it.nameAsString == "modporter\$subProviders" } }) {
                            cls.addMember(StaticJavaParser.parseBodyDeclaration("private java.util.List<$LOOT_ENTRY_PAIR_TYPE> modporter\$subProviders;"))
                        }
                        if (cls.methods.none { it.nameAsString == "getTables" && it.parameters.isEmpty() }) {
                            cls.addMember(StaticJavaParser.parseMethodDeclaration("""
                                @Override
                                protected java.util.List<$LOOT_ENTRY_PAIR_TYPE> getTables() {
                                    return this.modporter${'$'}subProviders;
                                }
                            """.trimIndent()))
                        }
                        if (cls.methods.none { it.nameAsString == "validate" && it.parameters.size == 2 }) {
                            cls.addMember(StaticJavaParser.parseMethodDeclaration("""
                                @Override
                                protected void validate(java.util.Map<net.minecraft.resources.ResourceLocation, net.minecraft.world.level.storage.loot.LootTable> map, net.minecraft.world.level.storage.loot.ValidationContext validationtracker) {
                                    for (net.minecraft.resources.ResourceLocation req : this.modporter${'$'}requiredTables) {
                                        if (!map.containsKey(req)) {
                                            validationtracker.reportProblem("Missing built-in table: " + req);
                                        }
                                    }
                                    map.forEach((id, table) -> net.minecraft.world.level.storage.loot.LootTables.validate(validationtracker, id, table));
                                }
                            """.trimIndent()))
                        }
                    }
                }
                if (needsSubHelper && primaryClass.methods.none { it.nameAsString == LOOT_SUB_HELPER }) {
                    primaryClass.addMember(StaticJavaParser.parseMethodDeclaration(LOOT_SUB_HELPER_SOURCE.trimIndent()))
                }
                if (needsProviderHelper && primaryClass.methods.none { it.nameAsString == LOOT_PROVIDER_HELPER }) {
                    primaryClass.addMember(StaticJavaParser.parseMethodDeclaration(LOOT_PROVIDER_HELPER_SOURCE.trimIndent()))
                }
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == SUB_PROVIDER_ENTRY_FQN }.forEach { it.remove() }
            }
        }

        // 5. GameTestHelper.assertTrue/assertFalse -> eager-message helper throwing GameTestAssertException
        val hasGameTestOwner = hasImport(unit, GAMETEST_HELPER_FQN) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.gametest.framework" }
        if (hasGameTestOwner && !isShadowedType(unit, "GameTestHelper")) {
            val primaryClass = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull()
            val helperVars = buildSet {
                for (p in unit.findAll(com.github.javaparser.ast.body.Parameter::class.java)) {
                    if (p.typeAsString.substringAfterLast('.') == "GameTestHelper") add(p.nameAsString)
                }
                for (v in unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                    if (v.typeAsString.substringAfterLast('.') == "GameTestHelper") add(v.nameAsString)
                }
            }
            var needsCheckHelper = false
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString !in setOf("assertTrue", "assertFalse") || call.arguments.size != 2) continue
                val scope = call.scope.orElse(null) ?: continue
                val ownerType = runCatching {
                    val t = scope.calculateResolvedType()
                    if (t.isReferenceType) t.asReferenceType().qualifiedName else null
                }.getOrNull()
                val isHelper = ownerType == GAMETEST_HELPER_FQN ||
                    (ownerType == null && scope is NameExpr && scope.nameAsString in helperVars)
                if (!isHelper) continue
                if (primaryClass == null) {
                    refusals += RuleRefusal(RULE_GAMETEST_ASSERT, file, call.begin.map { it.line }.orElse(1),
                        "GameTestHelper assertion helper requires a top-level class")
                    continue
                }
                val expected = com.github.javaparser.ast.expr.BooleanLiteralExpr(call.nameAsString == "assertTrue")
                val replacement = MethodCallExpr(
                    null, CHECK_HELPER, NodeList(scope.clone(), expected, call.getArgument(0).clone(), call.getArgument(1).clone())
                )
                call.replace(replacement)
                needsCheckHelper = true
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Lower GameTestHelper.${call.nameAsString} to eager-message helper",
                    call.nameAsString, CHECK_HELPER, Confidence.HIGH, RULE_GAMETEST_ASSERT)
                changed = true
            }
            if (needsCheckHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == CHECK_HELPER }) {
                primaryClass.addMember(StaticJavaParser.parseMethodDeclaration(CHECK_HELPER_SOURCE))
            }
        }

        // 6. DataResult.error(Supplier<String>, ...) -> eager String for DFU 5 (Forge 1.19.2)
        val dataResultFqn = "com.mojang.serialization.DataResult"
        val hasDataResultOwner = hasImport(unit, dataResultFqn) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "com.mojang.serialization" }
        if ((hasDataResultOwner || unit.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null)?.toString() == dataResultFqn }) &&
            !isShadowedType(unit, "DataResult")
        ) {
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "error" || call.arguments.size !in 1..3) continue
                val scopeText = call.scope.orElse(null)?.toString() ?: continue
                val owned = (hasDataResultOwner && scopeText == "DataResult") || scopeText == dataResultFqn
                if (!owned) continue
                val arg0 = call.getArgument(0)
                val line = call.begin.map { it.line }.orElse(1)
                val eagerArg: com.github.javaparser.ast.expr.Expression? = when (arg0) {
                    is com.github.javaparser.ast.expr.MethodReferenceExpr -> {
                        if (arg0.identifier == "new") null
                        else MethodCallExpr(arg0.scope.clone(), arg0.identifier)
                    }
                    is com.github.javaparser.ast.expr.LambdaExpr -> {
                        if (arg0.parameters.isNotEmpty()) null
                        else when (val body = arg0.body) {
                            is com.github.javaparser.ast.stmt.ExpressionStmt -> body.expression.clone()
                            is com.github.javaparser.ast.stmt.BlockStmt ->
                                StaticJavaParser.parseExpression("((java.util.function.Supplier<String>) ($arg0)).get()")
                            else -> null
                        }
                    }
                    else -> {
                        val resolved = runCatching {
                            val t = arg0.calculateResolvedType()
                            if (t.isReferenceType) t.asReferenceType().qualifiedName else null
                        }.getOrNull()
                        if (resolved == "java.util.function.Supplier") {
                            val recv = if (arg0 is NameExpr || arg0 is com.github.javaparser.ast.expr.FieldAccessExpr || arg0 is MethodCallExpr) {
                                arg0.clone()
                            } else {
                                com.github.javaparser.ast.expr.EnclosedExpr(arg0.clone())
                            }
                            MethodCallExpr(recv, "get")
                        } else {
                            null
                        }
                    }
                }
                if (eagerArg != null) {
                    call.setArgument(0, eagerArg)
                    changes += Change(file, line,
                        "Lower DFU 6 DataResult.error(Supplier<String>) to DFU 5 eager String",
                        "DataResult.error(supplier)", "DataResult.error(string)", Confidence.HIGH, RULE_PACK_OUTPUT)
                    changed = true
                }
            }
        }

        // 7. DataProvider.run(CachedOutput) CompletableFuture<?> -> void throws IOException + saveStable adapter
        val dataProviderFqn = "net.minecraft.data.DataProvider"
        val hasDataProviderOwner = hasImport(unit, dataProviderFqn) ||
            unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.data" }
        if (hasDataProviderOwner && !isShadowedType(unit, "DataProvider")) {
            val primaryClass = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().firstOrNull()
            var needsSaveStableHelper = false
            val providerClasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
                cls.implementedTypes.any { it.nameAsString == "DataProvider" || it.toString() == dataProviderFqn }
            }
            val providerClassSet = providerClasses.toSet()
            for (cls in providerClasses) {
                val runMethod = cls.methods.firstOrNull { md ->
                    md.nameAsString == "run" &&
                        md.parameters.size == 1 &&
                        md.parameters[0].typeAsString.substringAfterLast('.') == "CachedOutput" &&
                        md.typeAsString.substringBefore('<').substringAfterLast('.') == "CompletableFuture" &&
                        md.annotations.any { it.nameAsString == "Override" }
                } ?: continue
                val paramName = runMethod.parameters[0].nameAsString
                runMethod.annotations.filter { it.nameAsString == "Override" }.forEach { it.remove() }
                runMethod.setName("modporter\$run")
                if (runMethod.isPublic) {
                    runMethod.setModifier(com.github.javaparser.ast.Modifier.Keyword.PUBLIC, false)
                    runMethod.setModifier(com.github.javaparser.ast.Modifier.Keyword.PROTECTED, true)
                }
                val wrapper = StaticJavaParser.parseMethodDeclaration("""
                    @Override
                    public void run(net.minecraft.data.CachedOutput $paramName) throws java.io.IOException {
                        java.util.concurrent.CompletableFuture<?> future = this.modporter${'$'}run($paramName);
                        if (future != null) {
                            try {
                                future.join();
                            } catch (java.util.concurrent.CompletionException e) {
                                if (e.getCause() instanceof java.io.IOException) {
                                    throw (java.io.IOException) e.getCause();
                                }
                                throw e;
                            }
                        }
                    }
                """.trimIndent())
                cls.addMember(wrapper)
                changes += Change(file, runMethod.begin.map { it.line }.orElse(1),
                    "Adapt DataProvider.run(CachedOutput) from CompletableFuture<?> to Forge 1.19.2 void throws IOException",
                    "CompletableFuture<?> run(CachedOutput)", "void run(CachedOutput) throws IOException",
                    Confidence.HIGH, RULE_PACK_OUTPUT)
                changed = true
            }
            for (call in unit.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString != "saveStable" || call.arguments.size != 3) continue
                val scopeText = call.scope.orElse(null)?.toString() ?: continue
                if (scopeText != "DataProvider" && scopeText != dataProviderFqn) continue
                val enc = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val inProviderClass = enc != null && enc in providerClassSet
                val isValueUsed = call.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.ExpressionStmt
                if (!inProviderClass && !isValueUsed) continue
                call.replace(MethodCallExpr(null, "modporter\$saveStable", NodeList(
                    call.getArgument(0).clone(), call.getArgument(1).clone(), call.getArgument(2).clone()
                )))
                needsSaveStableHelper = true
                changes += Change(file, call.begin.map { it.line }.orElse(1),
                    "Wrap DataProvider.saveStable(...) in CompletableFuture-returning helper for 1.19.2",
                    "DataProvider.saveStable", "modporter\$saveStable", Confidence.HIGH, RULE_PACK_OUTPUT)
                changed = true
            }
            if (needsSaveStableHelper && primaryClass != null && primaryClass.methods.none { it.nameAsString == "modporter\$saveStable" }) {
                primaryClass.addMember(StaticJavaParser.parseMethodDeclaration("""
                    private static java.util.concurrent.CompletableFuture<?> modporter${'$'}saveStable(
                            net.minecraft.data.CachedOutput cache, com.google.gson.JsonElement json, java.nio.file.Path path) {
                        try {
                            net.minecraft.data.DataProvider.saveStable(cache, json, path);
                            return java.util.concurrent.CompletableFuture.completedFuture(null);
                        } catch (java.io.IOException e) {
                            return java.util.concurrent.CompletableFuture.failedFuture(e);
                        }
                    }
                """.trimIndent()))
            }
        }

        // 8. Fail-closed refusal for 1.20-only datapack builtin worldgen datagen APIs absent on Forge 1.19.2
        val unsupportedDatagenTypes = listOf(
            "net.minecraftforge.common.data.DatapackBuiltinEntriesProvider",
            "net.minecraft.core.RegistrySetBuilder",
        )
        for (fqn in unsupportedDatagenTypes) {
            val simple = fqn.substringAfterLast('.')
            if (isShadowedType(unit, simple)) continue
            val pkg = fqn.substringBeforeLast('.')
            val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
            val hasWild = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == pkg }
            val typeHit = unit.findAll(ClassOrInterfaceType::class.java).firstOrNull {
                it.toString() == fqn || ((imp != null || hasWild) && it.nameAsString == simple && !it.scope.isPresent)
            }
            if (imp != null || typeHit != null) {
                val line = (imp ?: typeHit)?.begin?.map { it.line }?.orElse(1) ?: 1
                refusals += RuleRefusal(
                    RULE_PACK_OUTPUT,
                    file,
                    line,
                    "$simple has no Forge 1.19.2 equivalent (1.20 datapack builtin worldgen datagen)",
                )
            }
        }

        if (!changed) return RewriteOutcome(refusals = refusals)
        return RewriteOutcome(updatedSource = unit.toString(), changes = changes, refusals = refusals)
    }
}
