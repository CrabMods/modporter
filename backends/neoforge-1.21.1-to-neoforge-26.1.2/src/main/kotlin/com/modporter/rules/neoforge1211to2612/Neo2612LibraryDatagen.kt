package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Datagen contracts of libraries that re-export vanilla data provider members (Registrate's RegistrateRecipeProvider,
 * RegistrateBlockLootTables, RegistrateEntityLootTables), and the provider shapes such libraries keep.
 *
 * 1. A RecipeProvider subclass keeps its 1.21.1 DataProvider identity if its hierarchy implements a DataProvider
 *    interface or its direct RecipeProvider subclass uses the inherited virtual provider name. It extends LegacyRecipeProvider
 *    (template documentation) instead of becoming a RecipeProvider.Runner product ([Neo2612Datagen] skips it).
 * 2. A project class implementing 1.21.1 RecipeOutput gains 26.1.2 `includeRootAdvancement()`, which no 1.21.1 code could
 *    call; only vanilla's own recipe provider calls it in 26.1.2, so it fails if it is ever reached.
 * 3. NeoForge DataMapProvider#gather() (1.21.1 deprecated hook, called by the 1.21.1 default gather(Provider)) becomes the
 *    26.1.2 abstract gather(Provider) with the same body.
 * 4. 1.21.1 static RecipeProvider helpers called from a static method (Registrate's public static re-exports) became 26.1.2
 *    protected instance methods reading the provider's registries, items and output. Lead decisions 1-3 (round 5A):
 *    - a helper whose 26.1.2 body produces the same recipes as its 1.21.1 body for the mapped arguments ([BOUND], each
 *      compared below with both sources) is called on the generated LegacyRecipeHelpers, a concrete RecipeProvider bound
 *      to (registries, output), the output being the helper's 1.21.1 RecipeOutput argument;
 *    - the 13 static builders whose signatures equal 26.1.2 protected instance methods (a static method of the same name
 *      cannot exist in a RecipeProvider subclass, JLS 8.4.8.2) are renamed (`legacy` + name) and bound with no output
 *      (the 26.1.2 builders read only `items`, RecipeProvider.java:234-295, 460-498);
 *    - a helper whose 26.1.2 body or signature differs gets a replica of its 1.21.1 body on 26.1.2 builders ([REPLICA]),
 *      as a method of LegacyRecipeHelpers;
 *    - the enclosing static method takes the data run's registries as a new first parameter; for public library members
 *      this is recorded in `datagen-contracts.json` (kind `registriesParameter`, with the new name when renamed), and a
 *      consumer port passes its data run's registries (consumer side below) or fails closed.
 *    trimSmithing(RecipeOutput, Item, ResourceLocation) has no exact transport (26.1.2 trim recipes carry a trim pattern,
 *    and 26.1.2 TrimPattern no longer names its template item): an uncalled pure re-export of it is withheld
 *    (withheld-members.json), anything else fails closed.
 * 5. Re-exports of loot sub-provider members that 26.1.2 changed ([LOOT]).
 */
class Neo2612LibraryDatagen {
    companion object {
        const val RECIPE_PROVIDER = "net.minecraft.data.recipes.RecipeProvider"
        private const val DATA_PROVIDER = "net.minecraft.data.DataProvider"
        private const val RECIPE_OUTPUT = "net.minecraft.data.recipes.RecipeOutput"
        private const val CACHED_OUTPUT = "net.minecraft.data.CachedOutput"
        private const val DATA_MAP_PROVIDER = "net.neoforged.neoforge.common.data.DataMapProvider"
        private const val BLOCK_LOOT = "net.minecraft.data.loot.BlockLootSubProvider"
        private const val ENTITY_LOOT = "net.minecraft.data.loot.EntityLootSubProvider"
        private const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        private const val ITEM_LIKE = "net.minecraft.world.level.ItemLike"
        private const val INGREDIENT = "net.minecraft.world.item.crafting.Ingredient"
        private const val CATEGORY = "net.minecraft.data.recipes.RecipeCategory"
        private const val ITEM = "net.minecraft.world.item.Item"
        private const val BLOCK = "net.minecraft.world.level.block.Block"
        private const val ITEM_TAG = "net.minecraft.tags.TagKey<net.minecraft.world.item.Item>"
        private const val FLAGS = "net.minecraft.world.flag.FeatureFlagSet"
        private const val FAMILY = "net.minecraft.data.BlockFamily"
        private const val ITEMS = "java.util.List<net.minecraft.world.item.Item>"

        /** The source hierarchy needs the 1.21.1 DataProvider instance and virtual dispatch. */
        fun dataProviderIdentity(type: ResolvedReferenceTypeDeclaration, project: Path): Boolean = runCatching {
            var current: ResolvedReferenceTypeDeclaration? = type
            while (current != null && current.qualifiedName != RECIPE_PROVIDER) {
                val declaration = current
                if (!declaration.isClass) return@runCatching false
                val interfaces = declaration.asClass().interfaces.mapNotNull { it.typeDeclaration.orElse(null) }
                if (interfaces.any { it.qualifiedName == DATA_PROVIDER || it.allAncestors.any { ancestor -> ancestor.qualifiedName == DATA_PROVIDER } }) return@runCatching true
                val parent = declaration.asClass().superClass.orElse(null)?.typeDeclaration?.orElse(null)
                if (parent?.qualifiedName == RECIPE_PROVIDER && usesProviderName(declaration, project)) return@runCatching true
                current = parent
            }
            false
        }.getOrDefault(false)

        private fun usesProviderName(type: ResolvedReferenceTypeDeclaration, project: Path): Boolean {
            val declaration = (type as? JavaParserClassDeclaration)?.wrappedNode ?: return false
            val source = declaration.findCompilationUnit().flatMap { it.storage }.orElse(null)?.path ?: return false
            if (!source.toAbsolutePath().normalize().startsWith(project.toAbsolutePath().normalize())) return false
            if (declaration.getMethodsByName("getName").any { !it.isStatic && it.parameters.isEmpty() &&
                    runCatching { it.type.resolve().describe() }.getOrNull() == "java.lang.String" }) return true
            return declaration.findAll(MethodCallExpr::class.java).any { call ->
                call.nameAsString == "getName" && call.arguments.isEmpty() &&
                    call.scope.orElse(null).let { it == null || it is ThisExpr || it is SuperExpr } &&
                    runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == RECIPE_PROVIDER
            }
        }
    }

    private enum class Kind { BOUND, BUILDER, REPLICA, PURE }

    /**
     * A 1.21.1 static RecipeProvider helper: [parameters] are its 1.21.1 parameter types; BOUND/REPLICA take the RecipeOutput
     * first and call [target] on a LegacyRecipeHelpers bound to it; BUILDER calls [target] on one bound to no output; PURE
     * calls the static [target]. The KDoc of each group cites the compared sources (1.21.1 / 26.1.2 RecipeProvider.java lines).
     */
    private data class Helper(val name: String, val parameters: List<String>, val kind: Kind, val target: String)

    private fun output(vararg rest: String) = listOf(RECIPE_OUTPUT) + rest

    /**
     * BOUND, same recipes for the mapped arguments (1.21.1 static body : 26.1.2 instance body). The 26.1.2 builders take the
     * data run's item lookup (`this.items`, a platform-wide change also in vanilla's providers):
     * twoByTwoPacker 215-222 : 180-187; threeByThreePacker 224-230 : 189-195; planksFromLog(s) 232-246 : 197-203;
     * woodFromLogs 248-256 : 205-213; woodenBoat 258-266 : 215-223; chestBoat 268-275 : 225-232; pressurePlate 295-297 :
     * 252-254; slab 303-305 : 260-262; hangingSign 329-339 : 297-307 (Items.CHAIN is Items.IRON_CHAIN, the vanilla rename of
     * the same item, report note); colorBlockWithDye 341-352 : colorItemWithDye/colorWithDye 309-329 with
     * RecipeCategory.BUILDING_BLOCKS and no uncolored item (the same loop, ingredient and id); carpet 354-361 : 331-338;
     * bedFromPlanksAndWool 363-372 : 340-349; stainedGlassFromGlassAndDye 386-396 : 365-375; stainedGlassPaneFromStainedGlass
     * 398-406 : 401-409; stainedGlassPaneFromGlassPaneAndDye 408-419 : 411-422; coloredTerracottaFromTerracottaAndDye 421-431 :
     * 424-434; concretePowder 433-442 : 436-445; candle 444-451 : 447-454; wall 453-455 : 456-458; polished 461-463 : 472-474;
     * cut 469-471 : 480-482; chiseled 477-479 : 488-490; mosaicBuilder 481-488 : 492-494; stonecutterResultFromBase 494-502 :
     * 500-508; copySmithingTemplate(ItemLike) 568-578 : 573-583; copySmithingTemplate(Ingredient) 580-590 : 585-595.
     * BUILDER, same builders: buttonBuilder 277-279 : 234-236; doorBuilder 281-283 : 238-240; fenceBuilder 285-289 : 242-246;
     * fenceGateBuilder 291-293 : 248-250; pressurePlateBuilder 299-301 : 256-258; slabBuilder 307-309 : 275-277; stairBuilder
     * 311-313 : 279-281; trapdoorBuilder 315-317 : 283-285; signBuilder 319-327 : 287-295; wallBuilder 457-459 : 460-462;
     * polishedBuilder 465-467 : 476-478; cutBuilder 473-475 : 484-486; chiseledBuilder 490-492 : 496-498.
     * REPLICA (26.1.2 differs): netheriteSmithing 199-205 (26.1.2 163-169 takes the NETHERITE_TOOL_MATERIALS tag); banner
     * 374-384 (26.1.2 351-363 also saves a duplicate recipe); smeltingResultFromBase 504-508 (26.1.2 510-514 fixes the book
     * category to BLOCKS); copySmithingTemplate(TagKey) 556-566 (removed); waxRecipes 621-635 (26.1.2 617-635 reads
     * HoneycombItem.WAXED_RECIPES); grate 637-645 and copperBulb 647-657 (26.1.2 637-659 add a group); generateRecipes
     * 659-682 and generateForEnabledBlockFamilies 129-131 (26.1.2 104-106, 709-755 add stonecutter recipes and new variants).
     * PURE: getBaseBlock 684-694 (26.1.2 getBaseBlockForCrafting 757-767, protected instance), replicated as a static.
     */
    private val helpers: List<Helper> = listOf(
        Helper("twoByTwoPacker", output(CATEGORY, ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "twoByTwoPacker"),
        Helper("threeByThreePacker", output(CATEGORY, ITEM_LIKE, ITEM_LIKE, "java.lang.String"), Kind.BOUND, "threeByThreePacker"),
        Helper("threeByThreePacker", output(CATEGORY, ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "threeByThreePacker"),
        Helper("planksFromLog", output(ITEM_LIKE, ITEM_TAG, "int"), Kind.BOUND, "planksFromLog"),
        Helper("planksFromLogs", output(ITEM_LIKE, ITEM_TAG, "int"), Kind.BOUND, "planksFromLogs"),
        Helper("woodFromLogs", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "woodFromLogs"),
        Helper("woodenBoat", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "woodenBoat"),
        Helper("chestBoat", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "chestBoat"),
        Helper("pressurePlate", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "pressurePlate"),
        Helper("slab", output(CATEGORY, ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "slab"),
        Helper("hangingSign", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "hangingSign"),
        Helper("colorBlockWithDye", output(ITEMS, ITEMS, "java.lang.String"), Kind.BOUND, "legacyColorBlockWithDye"),
        Helper("carpet", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "carpet"),
        Helper("bedFromPlanksAndWool", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "bedFromPlanksAndWool"),
        Helper("stainedGlassFromGlassAndDye", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "stainedGlassFromGlassAndDye"),
        Helper("stainedGlassPaneFromStainedGlass", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "stainedGlassPaneFromStainedGlass"),
        Helper("stainedGlassPaneFromGlassPaneAndDye", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "stainedGlassPaneFromGlassPaneAndDye"),
        Helper("coloredTerracottaFromTerracottaAndDye", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "coloredTerracottaFromTerracottaAndDye"),
        Helper("concretePowder", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "concretePowder"),
        Helper("candle", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "candle"),
        Helper("wall", output(CATEGORY, ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "wall"),
        Helper("polished", output(CATEGORY, ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "polished"),
        Helper("cut", output(CATEGORY, ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "cut"),
        Helper("chiseled", output(CATEGORY, ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "chiseled"),
        Helper("mosaicBuilder", output(CATEGORY, ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "mosaicBuilder"),
        Helper("stonecutterResultFromBase", output(CATEGORY, ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "stonecutterResultFromBase"),
        Helper("stonecutterResultFromBase", output(CATEGORY, ITEM_LIKE, ITEM_LIKE, "int"), Kind.BOUND, "stonecutterResultFromBase"),
        Helper("copySmithingTemplate", output(ITEM_LIKE, ITEM_LIKE), Kind.BOUND, "copySmithingTemplate"),
        Helper("copySmithingTemplate", output(ITEM_LIKE, INGREDIENT), Kind.BOUND, "copySmithingTemplate"),
        Helper("buttonBuilder", listOf(ITEM_LIKE, INGREDIENT), Kind.BUILDER, "buttonBuilder"),
        Helper("doorBuilder", listOf(ITEM_LIKE, INGREDIENT), Kind.BUILDER, "doorBuilder"),
        Helper("fenceBuilder", listOf(ITEM_LIKE, INGREDIENT), Kind.BUILDER, "fenceBuilder"),
        Helper("fenceGateBuilder", listOf(ITEM_LIKE, INGREDIENT), Kind.BUILDER, "fenceGateBuilder"),
        Helper("pressurePlateBuilder", listOf(CATEGORY, ITEM_LIKE, INGREDIENT), Kind.BUILDER, "pressurePlateBuilder"),
        Helper("slabBuilder", listOf(CATEGORY, ITEM_LIKE, INGREDIENT), Kind.BUILDER, "slabBuilder"),
        Helper("stairBuilder", listOf(ITEM_LIKE, INGREDIENT), Kind.BUILDER, "stairBuilder"),
        Helper("trapdoorBuilder", listOf(ITEM_LIKE, INGREDIENT), Kind.BUILDER, "trapdoorBuilder"),
        Helper("signBuilder", listOf(ITEM_LIKE, INGREDIENT), Kind.BUILDER, "signBuilder"),
        Helper("wallBuilder", listOf(CATEGORY, ITEM_LIKE, INGREDIENT), Kind.BUILDER, "wallBuilder"),
        Helper("polishedBuilder", listOf(CATEGORY, ITEM_LIKE, INGREDIENT), Kind.BUILDER, "polishedBuilder"),
        Helper("cutBuilder", listOf(CATEGORY, ITEM_LIKE, INGREDIENT), Kind.BUILDER, "cutBuilder"),
        Helper("chiseledBuilder", listOf(CATEGORY, ITEM_LIKE, INGREDIENT), Kind.BUILDER, "chiseledBuilder"),
        Helper("netheriteSmithing", output(ITEM, CATEGORY, ITEM), Kind.REPLICA, "legacyNetheriteSmithing"),
        Helper("banner", output(ITEM_LIKE, ITEM_LIKE), Kind.REPLICA, "legacyBanner"),
        Helper("smeltingResultFromBase", output(ITEM_LIKE, ITEM_LIKE), Kind.REPLICA, "legacySmeltingResultFromBase"),
        Helper("copySmithingTemplate", output(ITEM_LIKE, ITEM_TAG), Kind.REPLICA, "legacyCopySmithingTemplate"),
        Helper("waxRecipes", output(FLAGS), Kind.REPLICA, "legacyWaxRecipes"),
        Helper("grate", output(BLOCK, BLOCK), Kind.REPLICA, "legacyGrate"),
        Helper("copperBulb", output(BLOCK, BLOCK), Kind.REPLICA, "legacyCopperBulb"),
        Helper("generateRecipes", output(FAMILY, FLAGS), Kind.REPLICA, "legacyGenerateRecipes"),
        Helper("generateForEnabledBlockFamilies", output(FLAGS), Kind.REPLICA, "legacyGenerateForEnabledBlockFamilies"),
        Helper("getBaseBlock", listOf(FAMILY, "$FAMILY.Variant"), Kind.PURE, "legacyGetBaseBlock"),
    )
    private val helperNames = helpers.map { it.name }.toSet()
    private val trimSmithing = listOf(RECIPE_OUTPUT, ITEM, "net.minecraft.resources.ResourceLocation")

    /**
     * Loot sub-provider members a library re-exports (1.21.1 / 26.1.2 BlockLootSubProvider.java, EntityLootSubProvider.java):
     * - createShearsOnlyDrop(ItemLike), 1.21.1 protected static (447-450, HAS_SHEARS 77), is a 26.1.2 protected instance method
     *   of the same signature (462) whose shears condition takes the provider's item lookup (hasShears() 111): a static
     *   re-export cannot keep its name (JLS 8.4.8.2), so it is renamed and replicates the 1.21.1 body with the data run's
     *   registries, a new first parameter (`registriesParameter`);
     * - createSheepTable(ItemLike), 1.21.1 protected static (91-95), is removed: replicated (EntityType#getDefaultLootTable
     *   is optional in 26.1.2; a sheep always has its table);
     * - createPetalsDrops(Block) (1.21.1 624-643, PinkPetalsBlock.AMOUNT = BlockStateProperties.FLOWER_AMOUNT) became
     *   createSegmentedBlockDrops (683-700), which reads a SegmentableBlock's own property: replicated on the re-export;
     * - canHaveLootTable(EntityType) (1.21.1 158-160, SPECIAL_LOOT_TABLE_TYPES 61-63) is removed: replicated;
     * - killedByFrogVariant(ResourceKey) (1.21.1 166-175) takes the entity type and frog variant lookups in 26.1.2 (186-197):
     *   the re-export passes the provider's own registries' lookups (26.1.2 encodes the frog variant as an exact component
     *   predicate, the format vanilla 26.1.2 uses too; report note).
     */
    private data class LootMember(val owner: String, val name: String, val parameters: List<String>, val static: Boolean)
    private val shearsOnly = LootMember(BLOCK_LOOT, "createShearsOnlyDrop", listOf(ITEM_LIKE), true)
    private val sheepTable = LootMember(ENTITY_LOOT, "createSheepTable", listOf(ITEM_LIKE), true)
    private val petals = LootMember(BLOCK_LOOT, "createPetalsDrops", listOf(BLOCK), false)
    private val canHave = LootMember(ENTITY_LOOT, "canHaveLootTable", listOf("net.minecraft.world.entity.EntityType<?>"), false)
    private val frogVariant = LootMember(ENTITY_LOOT, "killedByFrogVariant",
        listOf("net.minecraft.resources.ResourceKey<net.minecraft.world.entity.animal.FrogVariant>"), false)
    private val loot = listOf(shearsOnly, sheepTable, petals, canHave, frogVariant)

    private var legacyRecipeProvider = false
    private var recipeHelpers = false
    private val contracts = mutableListOf<DatagenContractEntry>()
    private val notes = mutableListOf<ReportNote>()
    /** Hands a withheld public member to the withheld-member manifest ([Neo2612RenderStateHelpers.withhold]). */
    var withhold: (Path, WithheldMember) -> Unit = { _, member -> throw IllegalStateException("No withheld-member manifest for ${member.owner}#${member.method}") }

    fun contracts(): List<DatagenContractEntry> = contracts.toList()
    fun notes(): List<ReportNote> = notes.toList()

    private fun pkg(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.datagen"

    private fun parameters(method: ResolvedMethodDeclaration) = (0 until method.numberOfParams).map { method.getParam(it).type.describe() }

    private fun resolve(call: MethodCallExpr, types: TypeSolver): ResolvedMethodDeclaration? =
        runCatching { Neo2612Resolution.method(call, types) }.getOrNull()

    private fun ancestors(type: ClassOrInterfaceDeclaration): Set<String> =
        runCatching { type.resolve().allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())

    private fun freshName(scope: Node, base: String): String {
        val taken = scope.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        var candidate = base
        var index = 0
        while (candidate in taken) candidate = base + ++index
        return candidate
    }

    private fun exported(method: MethodDeclaration): Boolean {
        if (!method.isPublic && !method.isProtected) return false
        var node = method.parentNode.orElse(null)
        while (node != null) {
            if (node is ObjectCreationExpr) return false
            if (node is ClassOrInterfaceDeclaration && !node.isPublic && !((node.parentNode.orElse(null) as? ClassOrInterfaceDeclaration)?.isInterface ?: false)) return false
            node = node.parentNode.orElse(null)
        }
        return true
    }

    /** Units planned so far (main source set first, then the others): later units take this project's own changes as consumers. */
    private val planned = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CompilationUnit, Boolean>())
    /** This project's members that take the data run's registries now ([signatureChange]), exported or not. */
    private val ownChanges = mutableListOf<DatagenContractEntry>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, units: List<CompilationUnit>, linked: List<DatagenContractEntry>): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        planned += unit
        recipeProviders(project, unit, actions)
        recipeOutputs(unit, actions)
        dataMaps(unit, actions)
        val changed = HashMap<MethodDeclaration, Pair<String, String?>>()
        recipeHelperCalls(project, unit, types, units, actions, changed)
        lootReExports(project, unit, types, actions, changed)
        for ((method, change) in changed) signatureChange(project, method, change.first, change.second, units, types, actions)
        // A unit planned after a library member changed (its own test mod included) calls it as a consumer does.
        consumers(unit, types, linked + ownChanges, actions)
        tagAppenders(unit, actions)
        ingredientDelegates(project, unit, units, actions)
        lootValidation(unit, actions)
        stackIngredients(project, unit, types, units, actions)
        noLootTables(unit, types, actions)
        return actions
    }

    // ---- 9. Ingredient.of(ItemStack...) ---------------------------------------------------------------------------------

    /**
     * 1.21.1 Ingredient.of(ItemStack...) (Ingredient.java:214-220) made one ItemValue per non-empty stack: its test and JSON use
     * only the item (:107-122, ItemValue codec :251-254), but ItemValue#equals/hashCode compare the stack count (:257-268) and
     * getItems() hands out the stacks. 26.1.2 ingredients are item holder sets with neither, so no 26.1.2 ingredient keeps that
     * identity: the call has no exact transport. A public library factory nothing in the project calls is withheld
     * (withheld-members.json; Registrate's DataIngredient#stacks); any other use fails closed.
     */
    private fun stackIngredients(project: Path, unit: CompilationUnit, types: TypeSolver, units: List<CompilationUnit>, actions: MutableList<() -> Unit>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "of") continue
            val resolved = resolve(call, types) ?: continue
            if (runCatching { resolved.declaringType().qualifiedName }.getOrNull() != INGREDIENT || !resolved.isStatic ||
                parameters(resolved).singleOrNull() !in setOf("net.minecraft.world.item.ItemStack...", "net.minecraft.world.item.ItemStack[]")) continue
            // Other uses keep the 1.21.1 call, which the target compiler rejects (26.1.2 has no Ingredient.of(ItemStack...)).
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            if (!method.isStatic || !exported(method) || !ClientContracts.isLibrary(project)) continue
            val declared = method.resolve()
            val signature = declared.qualifiedSignature
            if (units.any { other -> other.findAll(MethodCallExpr::class.java).any { it.nameAsString == method.nameAsString && it !== call &&
                    runCatching { it.resolve().qualifiedSignature }.getOrNull() == signature } }) continue
            withhold(project, WithheldMember(declared.declaringType().qualifiedName, method.nameAsString, parameters(declared),
                "built a 1.21.1 Ingredient.of(ItemStack...) ingredient, whose equality compared stack counts; 26.1.2 ingredients are item sets"))
            actions += { method.comment.ifPresent { it.remove() }; method.remove() }
            notes += ReportNote("Library datagen contracts", "$signature withheld (listed in ${WithheldMembers.MANIFEST}): it built a 1.21.1 " +
                "Ingredient.of(ItemStack...) ingredient, whose test and JSON use only the items but whose equality compared stack counts; 26.1.2 has no such ingredient")
        }
    }

    // ---- 10. Blocks without a loot table --------------------------------------------------------------------------------

    /**
     * 1.21.1 BlockBehaviour#getLootTable() returned BuiltInLootTables.EMPTY for a block made with Properties#noLootTable()
     * (BlockBehaviour.java:370, 1133-1135; dropsLike copied it); 26.1.2 returns Optional.empty() for that block and has no EMPTY
     * key (BlockBehaviour#getLootTable returns Optional<ResourceKey<LootTable>>). `getLootTable().equals(EMPTY)` and
     * `getLootTable() == EMPTY` (and their negations) become `getLootTable().isEmpty()`. A receiver typed only through a type
     * variable in scope (Registrate's `ctx.getEntry()` of a `BlockBuilder<T extends Block, P>` data callback,
     * [Neo2612Resolution.scopedType]) is a block through its bound. A `getLootTable()` compared with EMPTY whose receiver has
     * no proven type fails closed: 26.1.2 has no EMPTY key, and which getLootTable() it calls decides the transport.
     */
    private fun noLootTables(unit: CompilationUnit, types: TypeSolver, actions: MutableList<() -> Unit>) {
        fun emptyKey(expression: com.github.javaparser.ast.expr.Expression) = expression is com.github.javaparser.ast.expr.FieldAccessExpr &&
            expression.nameAsString == "EMPTY" && runCatching { (expression.resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration)
                .let { it.isField && it.asField().declaringType().qualifiedName == "net.minecraft.world.level.storage.loot.BuiltInLootTables" } }.getOrDefault(false)
        val behaviour = "net.minecraft.world.level.block.state.BlockBehaviour"
        fun blockType(type: com.github.javaparser.resolution.types.ResolvedType, depth: Int = 0): Boolean = depth < 4 && when {
            type.isTypeVariable -> type.asTypeParameter().bounds.any { it.isExtends && blockType(it.type, depth + 1) }
            type.isReferenceType -> type.asReferenceType().qualifiedName == behaviour ||
                runCatching { type.asReferenceType().allAncestors.any { it.qualifiedName == behaviour } }.getOrDefault(false)
            else -> false
        }
        fun lootTable(expression: com.github.javaparser.ast.expr.Expression): Boolean {
            val call = expression as? MethodCallExpr ?: return false
            if (call.nameAsString != "getLootTable" || call.arguments.isNotEmpty()) return false
            runCatching { resolve(call, types)?.declaringType()?.qualifiedName }.getOrNull()?.let { return it == behaviour }
            // 1.21.1 BlockBehaviour#getLootTable() is final: on any block receiver (a type variable bounded by Block included) it is that method.
            val receiver = runCatching { Neo2612Resolution.receiverType(call, types) }.getOrNull()
            if (receiver != null && blockType(receiver)) return true
            val scoped = call.scope.orElse(null)?.let { Neo2612Resolution.scopedType(it, types) }
            requireNotNull(scoped) {
                "`$call` is compared with BuiltInLootTables.EMPTY (absent in 26.1.2) but its receiver has no proven type, so which " +
                    "getLootTable() it calls is unknown (line ${call.begin.map { it.line }.orElse(0)})"
            }
            return blockType(scoped)
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "equals" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null) ?: continue
            if (!emptyKey(call.getArgument(0)) || !lootTable(scope)) continue
            actions += { call.replace(StaticJavaParser.parseExpression("$scope.isEmpty()")) }
        }
        for (binary in unit.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java)) {
            val operator = binary.operator
            if (operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS && operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) continue
            val table = when {
                emptyKey(binary.right) && lootTable(binary.left) -> binary.left
                emptyKey(binary.left) && lootTable(binary.right) -> binary.right
                else -> continue
            }
            val negation = if (operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) "!" else ""
            actions += { binary.replace(StaticJavaParser.parseExpression("$negation$table.isEmpty()")) }
        }
    }

    // ---- 8. LootTableProvider#validate ----------------------------------------------------------------------------------

    /**
     * 1.21.1 LootTableProvider#validate(WritableRegistry<LootTable>, ValidationContext, ProblemReporter.Collector) received
     * `new ValidationContext(collector, LootContextParamSets.ALL_PARAMS, provider)` over the frozen table registry
     * (LootTableProvider.java:78-81); 26.1.2 passes `new ValidationContextSource(problems, provider)` over the same registry
     * (LootTableProvider.java:81-83), whose `context(LootContextParamSets.ALL_PARAMS)` is that ValidationContext
     * (ValidationContextSource.java). An override takes the source and keeps its 1.21.1 context as a local.
     */
    private fun lootValidation(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface || "net.minecraft.data.loot.LootTableProvider" !in ancestors(type)) continue
            for (method in type.getMethodsByName("validate")) {
                if (method.isStatic || !method.body.isPresent || method.parameters.size != 3) continue
                val types = runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull() ?: continue
                if (types != listOf("net.minecraft.core.WritableRegistry<net.minecraft.world.level.storage.loot.LootTable>",
                        "net.minecraft.world.level.storage.loot.ValidationContext", "net.minecraft.util.ProblemReporter.Collector")) continue
                val context = method.getParameter(1)
                require(method.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == context.nameAsString }) {
                    "LootTableProvider#validate override reassigns its validation context: ${method.declarationAsString}"
                }
                val source = freshName(method, "modporterValidation")
                actions += {
                    method.body.orElseThrow().statements.addFirst(StaticJavaParser.parseStatement("net.minecraft.world.level.storage.loot.ValidationContext " +
                        "${context.nameAsString} = $source.context(net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.ALL_PARAMS);"))
                    method.setParameter(1, Parameter(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.level.storage.loot.ValidationContextSource"), source))
                }
                notes += ReportNote("Library datagen contracts", "${owner(method)}#validate takes 26.1.2's ValidationContextSource and keeps the 1.21.1 " +
                    "ValidationContext (all loot parameters, the same reporter and table registry) as a local")
            }
        }
    }

    // ---- 6. Tag provider re-exports -------------------------------------------------------------------------------------

    private val keyAppender = "net.minecraft.data.tags.TagsProvider.TagAppender"
    private val intrinsicAppender = "net.minecraft.data.tags.IntrinsicHolderTagsProvider.IntrinsicTagAppender"
    private val intrinsicProvider = "net.minecraft.data.tags.IntrinsicHolderTagsProvider"

    /**
     * An IntrinsicHolderTagsProvider method that returns its IntrinsicTagAppender while overriding a method declared to return
     * TagsProvider.TagAppender (Registrate's RegistrateTagsProvider.IntrinsicImpl#addTag): 1.21.1 IntrinsicTagAppender<T>
     * extended TagAppender<T>, but the two map to unrelated 26.1.2 types (TagAppender<T, T> and TagAppender<ResourceKey<T>, T>).
     * Through the overridden method a caller had the 1.21.1 key appender over the tag's raw builder
     * (IntrinsicHolderTagsProvider.java:61-64, TagsProvider.TagAppender add/addTag/addOptional write that builder); 26.1.2
     * `TagAppender.forBuilder(getOrCreateRawBuilder(tag))` (TagAppender.java:36-80, IntrinsicHolderTagsProvider.java:54-57) is
     * that appender. The override returns it with the overridden 26.1.2 type; callers that used the intrinsic `add(T)` through
     * the override's own type no longer compile and are gated.
     */
    private fun tagAppenders(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.isStatic || !method.body.isPresent) continue
            val declared = runCatching { method.type.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: continue
            if (declared.qualifiedName != intrinsicAppender) continue
            val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            if (intrinsicProvider !in ancestors(type)) continue
            val erased = runCatching { method.parameters.map { it.type.resolve().erasure().describe() } }.getOrNull() ?: continue
            val overridesKeyAppender = runCatching {
                type.resolve().allAncestors.flatMap { it.typeDeclaration.orElseThrow().declaredMethods }.any { candidate ->
                    candidate.name == method.nameAsString && !candidate.isStatic && candidate.numberOfParams == erased.size &&
                        (0 until candidate.numberOfParams).all { candidate.getParam(it).type.erasure().describe() == erased[it] } &&
                        candidate.returnType.isReferenceType && candidate.returnType.asReferenceType().qualifiedName == keyAppender
                }
            }.getOrDefault(false)
            if (!overridesKeyAppender) continue
            val element = method.type.asClassOrInterfaceType().typeArguments.orElse(null)?.singleOrNull()?.toString()
                ?: throw IllegalArgumentException("Intrinsic tag appender override needs its element type: ${method.declarationAsString}")
            val returns = method.findAll(ReturnStmt::class.java).filter { statement ->
                statement.findAncestor(LambdaExpr::class.java).map { !method.isAncestorOf(it) }.orElse(true) &&
                    statement.findAncestor(ObjectCreationExpr::class.java).map { !method.isAncestorOf(it) }.orElse(true)
            }
            val tags = returns.map { statement ->
                val call = statement.expression.orElse(null) as? MethodCallExpr
                val scope = call?.scope?.orElse(null)
                require(call != null && call.nameAsString == "tag" && call.arguments.size == 1 &&
                    (scope == null || scope is SuperExpr || scope is com.github.javaparser.ast.expr.ThisExpr) &&
                    runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == intrinsicProvider) {
                    "Intrinsic tag appender override returns something other than its provider's tag appender: $statement"
                }
                call.getArgument(0)
            }
            actions += {
                returns.zip(tags).forEach { (statement, tag) ->
                    statement.setExpression(StaticJavaParser.parseExpression("net.minecraft.data.tags.TagAppender.forBuilder(this.getOrCreateRawBuilder($tag))"))
                }
                val target = StaticJavaParser.parseType("net.minecraft.data.tags.TagAppender<net.minecraft.resources.ResourceKey<$element>, $element>")
                method.setType(com.github.javaparser.ast.type.VoidType())
                method.setType(target)
            }
            notes += ReportNote("Library datagen contracts", "${owner(method)}#${method.nameAsString} returned its IntrinsicTagAppender for a method declared " +
                "to return TagsProvider.TagAppender; it returns the 26.1.2 key appender over the same raw tag builder (the members callers had through " +
                "that declaration); the intrinsic add(T) of its own type has no 26.1.2 counterpart on that appender")
        }
    }

    // ---- 7. Ingredient delegates ----------------------------------------------------------------------------------------

    /** 1.21.1 Ingredient members with no 26.1.2 counterpart: getStackingIds() (Ingredient.java:125) and hasNoItems() (:152). */
    private val removedIngredientMembers = setOf("getStackingIds", "hasNoItems")

    /**
     * A delombok'd `@Delegate` of an Ingredient (`@javax.annotation.Generated("lombok")`, body `return this.x.m(...)`) to a member
     * 26.1.2 Ingredient no longer has is withheld when nothing in the project calls it (public API: withheld-members.json), and
     * the private `Excludes` interface such a delegate list was declared with goes when nothing references it and it names the
     * removed `Ingredient.Value`.
     */
    private fun ingredientDelegates(project: Path, unit: CompilationUnit, units: List<CompilationUnit>, actions: MutableList<() -> Unit>) {
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in removedIngredientMembers || method.parameters.isNotEmpty() || method.isStatic) continue
            if (method.annotations.none { it.nameAsString.substringAfterLast('.') == "Generated" && it.toString().contains("\"lombok\"") }) continue
            val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: continue
            if (returned.nameAsString != method.nameAsString || returned.arguments.isNotEmpty()) continue
            val receiver = returned.scope.orElse(null) ?: continue
            if (runCatching { receiver.calculateResolvedType().describe() }.getOrNull() != INGREDIENT) continue
            val resolved = method.resolve()
            val signature = resolved.qualifiedSignature
            require(units.none { other -> other.findAll(MethodCallExpr::class.java).any { it.nameAsString == method.nameAsString && it !== returned &&
                runCatching { it.resolve().qualifiedSignature }.getOrNull() == signature } }) {
                "Ingredient delegate $signature forwards to a member 26.1.2 removed, and the project calls it"
            }
            if (exported(method)) withhold(project, WithheldMember(resolved.declaringType().qualifiedName, method.nameAsString, emptyList(),
                "delegated to 1.21.1 Ingredient#${method.nameAsString}(), which 26.1.2 Ingredient (an item holder set) no longer has"))
            actions += { method.comment.ifPresent { it.remove() }; method.remove() }
            notes += ReportNote("Library datagen contracts", "$signature withheld: it delegated to 1.21.1 Ingredient#${method.nameAsString}(), which 26.1.2 removed" +
                if (exported(method)) " (listed in ${WithheldMembers.MANIFEST})" else "")
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!type.isInterface || !type.isPrivate || !type.isNestedType) continue
            if (!type.toString().contains("Ingredient.Value")) continue
            val named = type.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { reference ->
                reference.nameWithScope.endsWith("Ingredient.Value") &&
                    runCatching { reference.resolve().asReferenceType().qualifiedName }.getOrNull() == "$INGREDIENT.Value"
            }
            if (!named) continue
            val referenced = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { it.nameAsString == type.nameAsString && !type.isAncestorOf(it) } ||
                unit.findAll(NameExpr::class.java).any { it.nameAsString == type.nameAsString }
            if (referenced) continue
            actions += { type.comment.ifPresent { it.remove() }; type.remove() }
            notes += ReportNote("Library datagen contracts", "Unreferenced private interface ${type.fullyQualifiedName.orElse(type.nameAsString)} (a delombok'd " +
                "delegate exclusion list) named the removed 1.21.1 Ingredient.Value and is dropped")
        }
    }

    // ---- 1. DataProvider identity ---------------------------------------------------------------------------------------

    private fun recipeProviders(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val base = type.extendedTypes.singleOrNull() ?: continue
            if (!dataProviderIdentity(runCatching { type.resolve() }.getOrNull() ?: continue, project)) continue
            if (RECIPE_PROVIDER !in ancestors(type)) continue
            bindCustomRecipeRun(type, actions)
            if (runCatching { base.resolve().asReferenceType().qualifiedName }.getOrNull() != RECIPE_PROVIDER) continue
            legacyRecipeProvider = true
            val target = "${pkg(project)}.LegacyRecipeProvider"
            actions += { base.replace(StaticJavaParser.parseClassOrInterfaceType(target)) }
            notes += ReportNote("Library datagen contracts", "${type.fullyQualifiedName.orElse(type.nameAsString)} is a RecipeProvider and itself a " +
                "DataProvider: it keeps its 1.21.1 identity on the generated LegacyRecipeProvider (constructed at gather time, run once per " +
                "data run; the 26.1.2 registries, items and output read that run)")
        }
    }

    /** A source run owns its output. Bind the target fields while that output drives the original build hook. */
    private fun bindCustomRecipeRun(type: ClassOrInterfaceDeclaration, actions: MutableList<() -> Unit>) {
        val adapter = "modporterBuildRecipesInRun"
        require(type.getMethodsByName(adapter).isEmpty()) { "Custom recipe provider conflicts with $adapter: ${type.nameAsString}" }
        for (method in type.getMethodsByName("run")) {
            if (method.isStatic || method.parameters.size != 2 || method.body.isEmpty) continue
            if (runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull() != listOf(CACHED_OUTPUT, PROVIDER)) continue
            val hooks = method.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "buildRecipes" && call.arguments.size == 2 &&
                    call.findAncestor(MethodDeclaration::class.java).orElse(null) === method
            }
            if (hooks.isEmpty()) continue
            require(hooks.all { call ->
                call.scope.orElse(null).let { it == null || it is ThisExpr && it.typeName.isEmpty } &&
                    call.parentNode.orElse(null) is ExpressionStmt &&
                    runCatching { call.resolve() }.getOrNull()?.let { bound ->
                        bound.numberOfParams == 2 && bound.getParam(0).type.describe() == RECIPE_OUTPUT && bound.getParam(1).type.describe() == PROVIDER
                    } == true
            }) { "Custom recipe provider needs an explicit build hook binding: ${type.nameAsString}" }
            actions += { hooks.forEach { it.setName(adapter) } }
        }
    }

    // ---- 2. RecipeOutput implementors -----------------------------------------------------------------------------------

    private val rootAdvancement = """
        @Override
        public void includeRootAdvancement() {
            throw new UnsupportedOperationException("RecipeOutput#includeRootAdvancement does not exist in 1.21.1; only vanilla's 26.1.2 recipe provider calls it");
        }
    """.trimIndent()

    private fun recipeOutputs(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        fun implementsOutput(types: List<com.github.javaparser.ast.type.ClassOrInterfaceType>) =
            types.any { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == RECIPE_OUTPUT }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface || !implementsOutput(type.implementedTypes)) continue
            acceptOverrides(type.methods, actions)
            if (type.getMethodsBySignature("includeRootAdvancement").isNotEmpty()) continue
            actions += { type.addMember(StaticJavaParser.parseBodyDeclaration(rootAdvancement)) }
            notes += ReportNote("Library datagen contracts", "${type.fullyQualifiedName.orElse(type.nameAsString)} implements RecipeOutput and gains 26.1.2 " +
                "includeRootAdvancement(), which no 1.21.1 code calls (only VanillaRecipeProvider calls it in 26.1.2); it throws if reached")
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val body = creation.anonymousClassBody.orElse(null) ?: continue
            if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != RECIPE_OUTPUT) continue
            acceptOverrides(body.filterIsInstance<MethodDeclaration>(), actions)
            if (body.any { it is MethodDeclaration && it.nameAsString == "includeRootAdvancement" && it.parameters.isEmpty() }) continue
            actions += { body.add(StaticJavaParser.parseBodyDeclaration(rootAdvancement)) }
        }
    }

    /**
     * 1.21.1 RecipeOutput#accept(ResourceLocation, Recipe, AdvancementHolder[, ICondition...]) (and NeoForge
     * IRecipeOutputExtension's) became accept(ResourceKey<Recipe<?>>, ...) in 26.1.2: an implementation takes the key and
     * reads the same id from it (`key.identifier()`, the 1.21.1 argument every 26.1.2 caller's key was made from).
     */
    private fun acceptOverrides(methods: List<MethodDeclaration>, actions: MutableList<() -> Unit>) {
        for (method in methods.filter { it.nameAsString == "accept" }) {
            if (method.isStatic || !method.body.isPresent || method.parameters.size !in 3..4) continue
            val types = runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull() ?: continue
            if (types[0] != "net.minecraft.resources.ResourceLocation" || types[1] != "net.minecraft.world.item.crafting.Recipe<?>" ||
                types[2] != "net.minecraft.advancements.AdvancementHolder" ||
                types.size == 4 && !(method.getParameter(3).isVarArgs && types[3] == "net.neoforged.neoforge.common.conditions.ICondition")) continue
            val id = method.getParameter(0)
            require(method.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == id.nameAsString }) {
                "RecipeOutput#accept override reassigns its id: ${method.declarationAsString}"
            }
            val key = freshName(method, "modporterKey")
            actions += {
                val modifiers = if (id.isFinal) "final " else ""
                method.body.orElseThrow().statements.addFirst(StaticJavaParser.parseStatement("${modifiers}net.minecraft.resources.Identifier ${id.nameAsString} = $key.identifier();"))
                method.setParameter(0, Parameter(StaticJavaParser.parseClassOrInterfaceType(
                    "net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>>"), key).also { parameter ->
                    id.annotations.forEach { parameter.addAnnotation(it.clone()) }
                })
            }
        }
    }

    // ---- 3. DataMapProvider#gather() ------------------------------------------------------------------------------------

    private fun dataMaps(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface || DATA_MAP_PROVIDER !in ancestors(type)) continue
            val gathers = type.getMethodsByName("gather")
            val legacy = gathers.singleOrNull { it.parameters.isEmpty() && !it.isStatic && it.body.isPresent } ?: continue
            require(gathers.size == 1 && legacy.findAll(MethodCallExpr::class.java).none { it.nameAsString == "gather" }) {
                "DataMapProvider#gather() override needs its 1.21.1 dispatch through gather(HolderLookup.Provider): ${type.nameAsString}"
            }
            val name = freshName(legacy, "registries")
            actions += { legacy.addParameter(Parameter(StaticJavaParser.parseClassOrInterfaceType(PROVIDER), name)) }
        }
    }

    // ---- 4. Static RecipeProvider helpers -------------------------------------------------------------------------------

    private fun helperClass(project: Path) = "${pkg(project)}.LegacyRecipeHelpers"

    private fun recipeHelperCalls(project: Path, unit: CompilationUnit, types: TypeSolver, units: List<CompilationUnit>, actions: MutableList<() -> Unit>,
                                  changed: MutableMap<MethodDeclaration, Pair<String, String?>>) {
        val projectTypes by lazy {
            units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in helperNames && call.nameAsString != "trimSmithing") continue
            val resolved = resolve(call, types) ?: continue
            if (runCatching { resolved.declaringType().qualifiedName }.getOrNull() != RECIPE_PROVIDER) continue
            val signature = parameters(resolved)
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            if (!resolved.isStatic) {
                // A re-export of a changed instance helper: `super.h(output, ...)` in its own override.
                val helper = helpers.firstOrNull { it.name == call.nameAsString && it.parameters == signature && it.kind == Kind.REPLICA } ?: continue
                if (call.scope.orElse(null) !is SuperExpr || method == null || method.isStatic || method.nameAsString != call.nameAsString) continue
                recipeHelpers = true
                val registries = "this.registries"
                actions += {
                    call.replace(StaticJavaParser.parseExpression("new ${helperClass(project)}($registries, ${call.getArgument(0)}).${helper.target}(" +
                        call.arguments.drop(1).joinToString(", ") + ")"))
                    method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                }
                notes += ReportNote("Library datagen contracts", "${owner(method)}#${method.nameAsString} re-exported RecipeProvider#${call.nameAsString}" +
                    "(${signature.joinToString()}), which 26.1.2 changed; it keeps its signature and replicates the 1.21.1 body on 26.1.2 builders")
                continue
            }
            if (method == null) continue
            val externalInstanceSubclass = !method.isStatic &&
                call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { inheritsExternalRecipeProvider(it, projectTypes) } == true
            if (!method.isStatic && !externalInstanceSubclass) continue
            if (externalInstanceSubclass && call.nameAsString in setOf("has", "getHasName") &&
                (call.scope.isEmpty || call.scope.get() is ThisExpr || call.scope.get() is SuperExpr)) continue
            if (call.nameAsString == "trimSmithing" && signature == trimSmithing) {
                if (method.isStatic) withholdTrimSmithing(project, call, method, actions)
                continue
            }
            val helper = helpers.firstOrNull { it.name == call.nameAsString && it.parameters == signature } ?: continue
            recipeHelpers = true
            when (helper.kind) {
                Kind.PURE -> actions += { call.setScope(StaticJavaParser.parseExpression(helperClass(project))); call.setName(helper.target) }
                Kind.BUILDER -> {
                    val registries = if (externalInstanceSubclass) "this.registries" else registriesParameter(method, changed, renamed = collides(method, helper))
                    actions += {
                        call.replace(StaticJavaParser.parseExpression("new ${helperClass(project)}($registries, null).${helper.target}(" +
                            call.arguments.joinToString(", ") + ")"))
                    }
                }
                Kind.BOUND, Kind.REPLICA -> {
                    val registries = if (externalInstanceSubclass) "this.registries" else registriesParameter(method, changed, renamed = false)
                    actions += {
                        call.replace(StaticJavaParser.parseExpression("new ${helperClass(project)}($registries, ${call.getArgument(0)}).${helper.target}(" +
                            call.arguments.drop(1).joinToString(", ") + ")"))
                    }
                }
            }
        }
    }

    private fun inheritsExternalRecipeProvider(type: ClassOrInterfaceDeclaration, projectTypes: Set<String>): Boolean {
        var current: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration =
            runCatching { type.resolve() }.getOrNull() ?: return false
        val seen = mutableSetOf<String>()
        while (seen.add(current.qualifiedName)) {
            val superClass = runCatching { current.asClass().superClass.orElse(null) }.getOrNull() ?: return false
            val superDecl = superClass.typeDeclaration.orElse(null) ?: return false
            if (superDecl.qualifiedName in projectTypes) {
                current = superDecl
                continue
            }
            return superDecl.qualifiedName != RECIPE_PROVIDER &&
                runCatching { superDecl.allAncestors.any { it.qualifiedName == RECIPE_PROVIDER } }.getOrDefault(false)
        }
        return false
    }

    private fun owner(method: MethodDeclaration): String =
        method.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?")

    /** A static method named and typed like a 26.1.2 RecipeProvider instance builder, in a RecipeProvider subclass. */
    private fun collides(method: MethodDeclaration, helper: Helper): Boolean {
        if (method.nameAsString != helper.name) return false
        val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (RECIPE_PROVIDER !in ancestors(type)) return false
        val declared = runCatching { method.resolve().let { parameters(it) } }.getOrNull() ?: return false
        return declared == helper.parameters
    }

    /** The name of [method]'s new first parameter holding the data run's registries (planned once per method). */
    private fun registriesParameter(method: MethodDeclaration, changed: MutableMap<MethodDeclaration, Pair<String, String?>>, renamed: Boolean): String {
        val existing = changed[method]
        if (existing != null) {
            if (renamed && existing.second == null) changed[method] = existing.first to "legacy" + method.nameAsString.replaceFirstChar { it.uppercase() }
            return existing.first
        }
        val name = freshName(method, "modporterRegistries")
        changed[method] = name to (if (renamed) "legacy" + method.nameAsString.replaceFirstChar { it.uppercase() } else null)
        return name
    }

    /**
     * [method] takes the data run's registries as a new first parameter (and the new name, when renamed). Project calls of it
     * would need a registries argument this rule does not derive: they fail closed. A public library member is recorded for
     * consumer ports.
     */
    private fun signatureChange(project: Path, method: MethodDeclaration, parameter: String, rename: String?, units: List<CompilationUnit>,
                                types: TypeSolver, actions: MutableList<() -> Unit>) {
        val resolved = method.resolve()
        val signature = resolved.qualifiedSignature
        val owner = resolved.declaringType().qualifiedName
        for (other in units) {
            // A unit planned later calls the member as a consumer of this project's own contract ([consumers]).
            if (other !in planned) continue
            for (call in other.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != method.nameAsString) continue
                val target = resolve(call, types) ?: Neo2612Resolution.methodOnErasure(call, types)
                require(target?.qualifiedSignature != signature) {
                    "Library datagen contract: $signature takes the data run's registries now, and its project call needs them: $call"
                }
                require(target != null || Neo2612Resolution.cannotBeOwnedBy(call, setOf(owner), types)) {
                    "Library datagen contract: $signature takes the data run's registries now, and `$call` may call it with no provable type"
                }
            }
            for (reference in other.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != method.nameAsString) continue
                require(runCatching { reference.resolve().qualifiedSignature }.getOrNull() != signature) {
                    "Library datagen contract: $signature takes the data run's registries now, and its project method reference cannot pass them: $reference"
                }
            }
        }
        val params = parameters(resolved)
        actions += {
            method.parameters.addFirst(Parameter(StaticJavaParser.parseClassOrInterfaceType(PROVIDER), parameter))
            if (rename != null) method.setName(rename)
        }
        ownChanges += DatagenContractEntry(owner, method.nameAsString, params, "registriesParameter", target = rename)
        if (ClientContracts.isLibrary(project) && exported(method)) {
            contracts += DatagenContractEntry(owner, method.nameAsString, params, "registriesParameter", target = rename)
        }
        notes += ReportNote("Library datagen contracts", "$signature takes the data run's registries (HolderLookup.Provider) as a new first parameter" +
            (rename?.let { " and is renamed $it (a static method of that name and signature cannot coexist with 26.1.2's protected instance method)" } ?: "") +
            (if (ClientContracts.isLibrary(project) && exported(method)) "; recorded in ${DatagenContracts.MANIFEST} for consumer ports" else ""))
    }

    /**
     * 1.21.1 trimSmithing(RecipeOutput, Item, ResourceLocation) (RecipeProvider.java:207-213) wrote a smithing_trim recipe
     * without a pattern; 26.1.2 trimSmithing(Item, ResourceKey<TrimPattern>, ResourceKey<Recipe<?>>) (171-178) writes the
     * pattern, and 26.1.2 TrimPattern (asset id, description, decal) no longer names its template item, so the 1.21.1
     * arguments do not determine it. A pure public re-export nothing in the project calls is withheld; anything else fails.
     */
    private fun withholdTrimSmithing(project: Path, call: MethodCallExpr, method: MethodDeclaration, actions: MutableList<() -> Unit>) {
        val statement = method.body.orElse(null)?.statements?.singleOrNull()
        val pure = statement is ExpressionStmt && statement.expression === call &&
            call.arguments.map { (it as? NameExpr)?.nameAsString } == method.parameters.map { it.nameAsString }
        // Anything but an uncalled pure library re-export is left to the target compiler, which rejects the 1.21.1 call.
        if (!pure || !exported(method) || !ClientContracts.isLibrary(project)) return
        val resolved = method.resolve()
        val signature = resolved.qualifiedSignature
        if (method.findCompilationUnit().map { unit -> unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == method.nameAsString && it !== call } }.orElse(true)) return
        val member = WithheldMember(resolved.declaringType().qualifiedName, method.nameAsString, parameters(resolved),
            "re-exported 1.21.1 RecipeProvider#trimSmithing(RecipeOutput, Item, ResourceLocation), whose recipe has no trim pattern; a 26.1.2 " +
                "smithing_trim recipe needs one and 26.1.2 TrimPattern no longer names its template item")
        withhold(project, member)
        actions += { method.comment.ifPresent { it.remove() }; method.remove() }
        notes += ReportNote("Library datagen contracts", "$signature withheld (listed in ${WithheldMembers.MANIFEST}): ${member.reason}")
    }

    // ---- 5. Loot sub-provider re-exports --------------------------------------------------------------------------------

    private fun lootReExports(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<() -> Unit>,
                              changed: MutableMap<MethodDeclaration, Pair<String, String?>>) {
        val names = loot.map { it.name }.toSet()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in names) continue
            val resolved = resolve(call, types) ?: continue
            val member = loot.firstOrNull { it.owner == runCatching { resolved.declaringType().qualifiedName }.getOrNull() &&
                it.name == resolved.name && it.parameters == parameters(resolved) } ?: continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                ?: throw IllegalArgumentException("Loot sub-provider member ${member.name} changed in 26.1.2 and is used outside a method: $call")
            val argument = { call.getArgument(0).toString() }
            when (member) {
                shearsOnly -> {
                    // From an instance method of a sub-provider the call binds 26.1.2's instance method of the same signature,
                    // whose table is the 1.21.1 one with the provider's item lookup: nothing to transport.
                    if (!method.isStatic) continue
                    val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                    val colliding = type != null && BLOCK_LOOT in ancestors(type) && method.nameAsString == member.name
                    val registries = registriesParameter(method, changed, renamed = colliding)
                    actions += {
                        call.replace(StaticJavaParser.parseExpression("net.minecraft.world.level.storage.loot.LootTable.lootTable().withPool(" +
                            "net.minecraft.world.level.storage.loot.LootPool.lootPool().setRolls(net.minecraft.world.level.storage.loot.providers.number.ConstantValue.exactly(1.0F))" +
                            ".when(net.minecraft.world.level.storage.loot.predicates.MatchTool.toolMatches(net.minecraft.advancements.criterion.ItemPredicate.Builder.item()" +
                            ".of($registries.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM), net.minecraft.world.item.Items.SHEARS)))" +
                            ".add(net.minecraft.world.level.storage.loot.entries.LootItem.lootTableItem(${argument()})))"))
                    }
                }
                sheepTable -> actions += {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.world.level.storage.loot.LootTable.lootTable()" +
                        ".withPool(net.minecraft.world.level.storage.loot.LootPool.lootPool().setRolls(net.minecraft.world.level.storage.loot.providers.number.ConstantValue.exactly(1.0F))" +
                        ".add(net.minecraft.world.level.storage.loot.entries.LootItem.lootTableItem(${argument()})))" +
                        ".withPool(net.minecraft.world.level.storage.loot.LootPool.lootPool().setRolls(net.minecraft.world.level.storage.loot.providers.number.ConstantValue.exactly(1.0F))" +
                        ".add(net.minecraft.world.level.storage.loot.entries.NestedLootTable.lootTableReference(net.minecraft.world.entity.EntityType.SHEEP.getDefaultLootTable().orElseThrow())))"))
                }
                else -> {
                    // Only a re-export override (`super.m(...)` in m) transports here; other uses are left to the target compiler.
                    if (call.scope.orElse(null) !is SuperExpr || method.isStatic || method.nameAsString != member.name) continue
                    val replacement = when (member) {
                        petals -> "net.minecraft.world.level.storage.loot.LootTable.lootTable().withPool(net.minecraft.world.level.storage.loot.LootPool.lootPool()" +
                            ".setRolls(net.minecraft.world.level.storage.loot.providers.number.ConstantValue.exactly(1.0F))" +
                            ".add((net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer.Builder<?>) this.applyExplosionDecay(${argument()}, " +
                            "net.minecraft.world.level.storage.loot.entries.LootItem.lootTableItem(${argument()}).apply(java.util.stream.IntStream.rangeClosed(1, 4).boxed().toList(), " +
                            "modporterCount -> net.minecraft.world.level.storage.loot.functions.SetItemCountFunction.setCount(" +
                            "net.minecraft.world.level.storage.loot.providers.number.ConstantValue.exactly((float) modporterCount.intValue()))" +
                            ".when(net.minecraft.world.level.storage.loot.predicates.LootItemBlockStatePropertyCondition.hasBlockStateProperties(${argument()})" +
                            ".setProperties(net.minecraft.advancements.criterion.StatePropertiesPredicate.Builder.properties()" +
                            ".hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.FLOWER_AMOUNT, modporterCount.intValue())))))))"
                        canHave -> "(java.util.Set.of(net.minecraft.world.entity.EntityType.PLAYER, net.minecraft.world.entity.EntityType.ARMOR_STAND, " +
                            "net.minecraft.world.entity.EntityType.IRON_GOLEM, net.minecraft.world.entity.EntityType.SNOW_GOLEM, net.minecraft.world.entity.EntityType.VILLAGER)" +
                            ".contains(${argument()}) || ${argument()}.getCategory() != net.minecraft.world.entity.MobCategory.MISC)"
                        else -> "super.killedByFrogVariant(this.registries.lookupOrThrow(net.minecraft.core.registries.Registries.ENTITY_TYPE), " +
                            "this.registries.lookupOrThrow(net.minecraft.core.registries.Registries.FROG_VARIANT), ${argument()})"
                    }
                    require(call.arguments.all { it is NameExpr }) { "Loot re-export argument has evaluation effects: $call" }
                    if (member == canHave && owner(method) == "com.tterrag.registrate.providers.loot.RegistrateEntityLootTables")
                        actions += registrateLootTypes(method)
                    actions += {
                        call.replace(StaticJavaParser.parseExpression(replacement))
                        method.annotations.removeIf { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }
                    }
                }
            }
            notes += ReportNote("Library datagen contracts", "${owner(method)}#${method.nameAsString} re-exports ${member.owner.substringAfterLast('.')}#${member.name}" +
                "(${member.parameters.joinToString()}), which 26.1.2 changed: " + when (member) {
                    shearsOnly -> "it replicates the 1.21.1 shears-only table with the data run's item lookup"
                    frogVariant -> "it passes the provider's entity type and frog variant lookups to the 26.1.2 condition (an exact frog_variant component " +
                        "predicate in 26.1.2 data, as in vanilla 26.1.2)"
                    else -> "it replicates the 1.21.1 body"
                })
        }
    }

    private fun registrateLootTypes(reexport: MethodDeclaration): () -> Unit {
        val owner = reexport.parentNode.orElseThrow() as ClassOrInterfaceDeclaration
        val knownTypes = owner.getMethodsByName("getKnownEntityTypes").single()
        val result = knownTypes.body.orElseThrow().statements.single().asReturnStmt()
        val stream = result.expression.orElseThrow()
        require(knownTypes.parameters.isEmpty() && stream.toString() == "parent.getAll(Registries.ENTITY_TYPE).stream().map(Supplier::get)") {
            "Registrate's known entity types changed: ${knownTypes.declarationAsString}"
        }
        // 1.21.1 validates eligible types and refuses explicit tables for ineligible types. The target provider
        // still rejects tables left over after validation, so filter the known types and keep the runtime loot keys.
        val filtered = MethodCallExpr(stream.clone(), "filter").addArgument(StaticJavaParser.parseExpression("this::canHaveLootTable"))
        return { result.setExpression(filtered) }
    }

    // ---- Consumer side --------------------------------------------------------------------------------------------------

    /**
     * A call of a linked library member that takes the data run's registries now (kind `registriesParameter`) passes them:
     * `this.registries` in an instance method of a RecipeProvider or loot sub-provider (26.1.2 declares that protected field,
     * holding the run's registries), or the one public no-argument HolderLookup.Provider accessor of a callback parameter of
     * such a provider type (as Registrate's RegistrateRecipeProvider#getProvider()). Anything else fails closed.
     */
    private fun consumers(unit: CompilationUnit, types: TypeSolver, linked: List<DatagenContractEntry>, actions: MutableList<() -> Unit>) {
        val entries = linked.filter { it.kind == "registriesParameter" }
        if (entries.isEmpty()) return
        val names = entries.map { it.method }.toSet()
        val owners = entries.map { it.owner }.toSet()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in names) continue
            // A call JavaParser cannot resolve is typed through its receiver's erasure (a builder callback parameter); one that
            // still has no target and may be such a member fails closed instead of reaching the target compiler unchanged.
            val resolved = resolve(call, types) ?: Neo2612Resolution.methodOnErasure(call, types)
            if (resolved == null) {
                require(Neo2612Resolution.cannotBeOwnedBy(call, owners, types)) {
                    "Library datagen contract: `$call` may call a member that takes the data run's registries now " +
                        "(${entries.filter { it.method == call.nameAsString }.joinToString { "${it.owner}#${it.method}" }}), and its target cannot be proven"
                }
                continue
            }
            val owner = runCatching { resolved.declaringType().qualifiedName }.getOrNull()
            val entry = entries.firstOrNull { it.owner == owner && it.method == resolved.name && it.parameters == parameters(resolved) } ?: continue
            val registries = registriesFor(call, types) ?: throw IllegalArgumentException("Library datagen contract: ${entry.owner}#${entry.method}" +
                "(${entry.parameters.joinToString()}) takes the data run's registries as a new first parameter, and none reaches $call")
            actions += {
                entry.target?.let { call.setName(it) }
                call.arguments.addFirst(StaticJavaParser.parseExpression(registries))
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier !in names) continue
            val resolved = runCatching { reference.resolve() }.getOrNull() ?: continue
            val owner = runCatching { resolved.declaringType().qualifiedName }.getOrNull()
            require(entries.none { it.owner == owner && it.method == resolved.name && it.parameters == parameters(resolved) }) {
                "Library datagen contract: ${owner}#${resolved.name} takes the data run's registries now; its method reference cannot pass them: $reference"
            }
        }
    }

    private val registryOwners = setOf(RECIPE_PROVIDER, BLOCK_LOOT, ENTITY_LOOT)

    private fun registriesFor(call: MethodCallExpr, types: TypeSolver): String? {
        var lambda = call.findAncestor(LambdaExpr::class.java).orElse(null)
        while (lambda != null) {
            for (index in lambda.parameters.indices) {
                val type = Neo2612Resolution.lambdaParameterErasure(lambda, index, types)?.takeIf { it.isReferenceType }?.asReferenceType() ?: continue
                val declaration = type.typeDeclaration.orElse(null) ?: continue
                val ancestry = runCatching { declaration.allAncestors.map { it.qualifiedName }.toSet() + declaration.qualifiedName }.getOrDefault(emptySet())
                if (ancestry.none { it in registryOwners }) continue
                val accessors = declaration.allMethods.filter { usage ->
                    val method = usage.declaration
                    !method.isStatic && method.numberOfParams == 0 && method.accessSpecifier() == com.github.javaparser.ast.AccessSpecifier.PUBLIC &&
                        runCatching { method.returnType.describe() }.getOrNull() == PROVIDER
                }.map { it.name }.distinct()
                return accessors.singleOrNull()?.let { "${lambda!!.parameters[index].nameAsString}.$it()" }
            }
            lambda = lambda.findAncestor(LambdaExpr::class.java).orElse(null)
        }
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        // Inside an anonymous class of the method, `this` is that anonymous instance.
        val anonymous = call.findAncestor(ObjectCreationExpr::class.java).map { it.anonymousClassBody.isPresent && it.isDescendantOf(method) }.orElse(false)
        if (method.isStatic || anonymous) return null
        val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        return if (ancestors(type).any { it in registryOwners }) "this.registries" else null
    }

    // ---- Generated sources ----------------------------------------------------------------------------------------------

    fun generated(project: Path): Map<Path, String> {
        val pkg = pkg(project)
        val files = mutableListOf<String>()
        if (legacyRecipeProvider) files += "LegacyRecipeProvider"
        if (recipeHelpers) files += "LegacyRecipeHelpers"
        return files.associate { name ->
            val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) { "Missing $name template" }
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
            project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to text
        }
    }
}
