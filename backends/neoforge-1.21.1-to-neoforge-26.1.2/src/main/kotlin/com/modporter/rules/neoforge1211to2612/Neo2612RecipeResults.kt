package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.resolution.declarations.ResolvedClassDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/**
 * 1.21.1 `Recipe#getResultItem(HolderLookup.Provider)`, which 26.1.2 Recipe no longer declares,
 * as a generated table over the recipe's runtime class.
 *
 * Evidence (1.21.1 = NeoForge 21.1 sourcesAndCompiled; 26.1.2 = minecraft-patched-26.1.2.126 sources):
 *  - ShapedRecipe (49-51) and ShapelessRecipe (47-49) returned their result field. 26.1.2 keeps the result as a private
 *    ItemStackTemplate (ShapedRecipe 41, ShapelessRecipe 39) that generated accessor mixins read; each call creates a
 *    fresh stack where 1.21.1 returned the recipe's own stack.
 *  - MapExtendingRecipe extended ShapedRecipe with the result `new ItemStack(Items.MAP)` (MapExtendingRecipe 13-20);
 *    26.1.2 MapExtendingRecipe extends CustomRecipe with a data-driven result (MapExtendingRecipe 16, 38).
 *  - FireworkRocketRecipe (77-79) and FireworkStarRecipe (130-132) returned a new rocket and star; the other vanilla
 *    CustomRecipe subclasses 26.1.2 still has (BannerDuplicateRecipe, BookCloningRecipe, DecoratedPotRecipe,
 *    FireworkStarFadeRecipe, RepairItemRecipe, ShieldDecorationRecipe) inherited CustomRecipe#getResultItem, which
 *    returned ItemStack.EMPTY (CustomRecipe 19-21). ArmorDyeRecipe, MapCloningRecipe, ShulkerBoxColoring,
 *    SuspiciousStewRecipe and TippedArrowRecipe have no 26.1.2 class; NeoForge 21.1 declares no crafting recipe class.
 *  - A project class keeps its own source getResultItem; one inheriting a vanilla result maps to that result.
 *  - Cooking and stonecutting: 1.21.1 AbstractCookingRecipe (54-56) and SingleItemRecipe (45-47) returned their result
 *    field; 26.1.2 AbstractCookingRecipe and StonecutterRecipe extend SingleItemRecipe, whose result is private (15).
 *  - Smithing: 1.21.1 SmithingTransformRecipe returned its stored result; 26.1.2 keeps its private result template.
 *    SmithingTrimRecipe displayed an iron chestplate with the first loaded trim pattern and redstone material when both
 *    exist. Rebuild that preview from the original registry arguments instead of assembling with synthetic inputs.
 *  - 26.1.2 classes without a 1.21.1 class (lead decision 2026-11-18, both vanilla datapacks scanned): DyeRecipe
 *    (vanilla leather_*_dyed, wolf_armor_dyed; absent in 1.21.1, whose armor_dye was the special ArmorDyeRecipe) and
 *    ImbueRecipe (tipped_arrow; 1.21.1 crafting_special_tippedarrow) compute their result from the input like the
 *    1.21.1 CustomRecipe they replaced, so they answer ItemStack.EMPTY. TransmuteRecipe answers EMPTY for an id that
 *    was a special recipe in the 1.21.1 vanilla datapack (map_cloning, 1.21.1 crafting_special_mapcloning) and its
 *    own result template otherwise (vanilla *_bundle and *_shulker_box, absent in 1.21.1; or other data), which
 *    needs the recipe's id: a holder-less TransmuteRecipe refuses.
 * Any other runtime class (another mod's recipe) stops with an IllegalStateException naming it.
 */
internal class Neo2612RecipeResults(private val project: Path, private val units: List<CompilationUnit>,
                                    private val mixins: Neo2612GeneratedMixins) {
    private val helperPackage by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes" }
    val helper: String get() = "$helperPackage.LegacyRecipeResults"
    private val sourceTypes = units.flatMap { it.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java) }
        .mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()
    private var used = false
    private var levelResult = false
    private var recipeValue = false
    private var blueprintIngredients = false
    private var legacyIngredientLists = false
    private var lenientNullCheck = false

    fun requireLevelResult() { levelResult = true }
    fun requireRecipeValue() { recipeValue = true; use() }
    fun requireLenientNullCheck() { lenientNullCheck = true; use() }
    fun requireBlueprintIngredients() {
        requireShapelessIngredients()
        blueprintIngredients = true
        requireLevelResult()
        use()
    }

    fun requireLegacyIngredientLists() {
        requireShapelessIngredients()
        legacyIngredientLists = true
        use()
    }

    private fun requireShapelessIngredients() {
        ingredientShapes
        if (blueprintIngredients || legacyIngredientLists) return
        mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyShapelessIngredients", """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;

            import java.util.List;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.item.crafting.ShapelessRecipe;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;

            @Mixin(ShapelessRecipe.class)
            public interface LegacyShapelessIngredients {
                @Accessor("ingredients")
                List<Ingredient> modporter${'$'}ingredients();
            }
        """.trimIndent() + "\n", SHAPELESS, "net/minecraft/world/item/crafting/ShapelessRecipe.java",
            SHAPELESS_SHA256, family = "recipe ingredients"))
    }

    /**
     * Whether a 1.21.1 receiver or query type lies in the table's domain: crafting, cooking, stonecutting and smithing, and
     * (lead decision 2026-11-21) a project recipe class whose 1.21.1 getResultItem is a concrete project declaration (its own
     * or a project superclass's), which the table calls virtually as 1.21.1 did.
     */
    fun covers(type: String, ancestors: Collection<String>): Boolean = type in DOMAIN || ancestors.any { it in DOMAIN } || type in projectDeclared

    /** Project recipe classes outside [DOMAIN] whose 1.21.1 getResultItem(Provider) is declared by a project class. */
    private val projectDeclared: Set<String> by lazy {
        units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { !it.isInterface }.mapNotNull { type ->
            val resolved = runCatching { type.resolve() }.getOrNull() ?: return@mapNotNull null
            val ancestors = runCatching { resolved.allAncestors.map { it.qualifiedName } }.getOrNull() ?: return@mapNotNull null
            if (RECIPE !in ancestors || ancestors.any { it in DOMAIN }) return@mapNotNull null
            resolved.qualifiedName.takeIf { runCatching { resultOwner(resolved).first }.getOrNull() in sourceTypes }
        }.toSet()
    }

    private sealed interface Entry { val type: String }
    /** A source declaration answers for its class and every subclass. */
    private data class Declared(override val type: String) : Entry
    /** A concrete source class answering with the result 1.21.1 inherited from [vanilla]. */
    private data class Inherited(override val type: String, val vanilla: String) : Entry

    /** The project crafting recipe classes, computed once the table is needed; a class without a provable result refuses. */
    private val entries: List<Entry> by lazy {
        val found = linkedMapOf<String, Entry>()
        for (unit in units) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent }) {
                val ancestors = runCatching { creation.type.resolve().asReferenceType().allAncestors.map { it.qualifiedName } + creation.type.resolve().describe() }.getOrNull()
                require(ancestors == null || ancestors.none { it in DOMAIN }) {
                    "Anonymous recipe class needs a named class for the 1.21.1 result table: $creation"
                }
            }
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (type.isInterface) continue
                val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
                if (resolved.qualifiedName in projectDeclared) {
                    found.putIfAbsent(resultOwner(resolved).first!!, Declared(resultOwner(resolved).first!!))
                    continue
                }
                val ancestors = runCatching { resolved.allAncestors }.getOrNull() ?: continue
                if (ancestors.none { it.qualifiedName in DOMAIN }) continue
                val (owner, firstVanilla) = resultOwner(resolved)
                when {
                    owner in sourceTypes -> found.putIfAbsent(owner!!, Declared(owner))
                    type.isAbstract -> Unit
                    firstVanilla == MAP_EXTENDING -> found[resolved.qualifiedName] = Inherited(resolved.qualifiedName, MAP_EXTENDING)
                    // A constant vanilla result holds for any 26.1.2 class of that name; a result field only for its own class.
                    owner != null && owner in VANILLA && (firstVanilla == owner || owner !in FIELD_RESULTS && firstVanilla in VANILLA_CLASSES ||
                        owner in COOKING_OWNERS && firstVanilla in COOKING_CLASSES) ->
                        found[resolved.qualifiedName] = Inherited(resolved.qualifiedName, owner)
                    else -> throw IllegalArgumentException("Crafting recipe ${resolved.qualifiedName} inherits a 1.21.1 getResultItem from " +
                        "${owner ?: "no class"} through ${firstVanilla ?: "no vanilla class"}, which the 26.1.2 result table cannot read")
                }
            }
        }
        found.values.toList()
    }

    /** The class declaring the 1.21.1 concrete getResultItem(Provider), and the first non-source class above [type]. */
    private fun resultOwner(type: ResolvedReferenceTypeDeclaration): Pair<String?, String?> {
        var current: ResolvedReferenceTypeDeclaration? = type
        var firstVanilla: String? = null
        var owner: String? = null
        while (current != null) {
            if (firstVanilla == null && current.qualifiedName !in sourceTypes) firstVanilla = current.qualifiedName
            if (owner == null && current.declaredMethods.any { method ->
                    method.name == "getResultItem" && method.numberOfParams == 1 && !method.isAbstract &&
                        method.getParam(0).type.describe() == HOLDER_LOOKUP_PROVIDER
                }) owner = current.qualifiedName
            if (owner != null && firstVanilla != null) break
            current = (current as? ResolvedClassDeclaration)?.superClass?.orElse(null)?.typeDeclaration?.orElse(null)
        }
        return owner to firstVanilla
    }

    /** Marks the table used; refuses here when a project crafting recipe class has no provable 1.21.1 result. */
    fun use() {
        entries
        emptySingleItemTypes
        if (used) return
        used = true
        for ((vanilla, sha) in ACCESSORS) {
            val simple = vanilla.substringAfterLast('.')
            mixins.register(project, Neo2612GeneratedMixins.Mixin(accessor(vanilla), """
                // SPDX-License-Identifier: Apache-2.0
                package @PACKAGE@;

                import net.minecraft.world.item.ItemStackTemplate;
                import net.minecraft.world.item.crafting.$simple;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.gen.Accessor;

                /** The result template 26.1.2 $simple keeps private, which the 1.21.1 result table reads. */
                @Mixin($simple.class)
                public interface ${accessor(vanilla)} {
                    @Accessor("result")
                    ItemStackTemplate modporter${'$'}result();
                }
            """.trimIndent() + "\n", vanilla, "${vanilla.replace('.', '/')}.java", sha, family = "recipe results"))
        }
    }

    private fun accessor(vanilla: String) = "Legacy${vanilla.substringAfterLast('.')}Result"

    private fun value(vanilla: String): String = when (vanilla) {
        SHAPED, SHAPELESS, SMITHING_TRANSFORM -> "((${mixins.packageName(project)}.${accessor(vanilla)}) (Object) recipe).modporter${'$'}result().create()"
        in COOKING_OWNERS, in COOKING_CLASSES -> "((${mixins.packageName(project)}.${accessor(SINGLE_ITEM)}) (Object) recipe).modporter${'$'}result().create()"
        MAP_EXTENDING -> "new ItemStack(Items.MAP)"
        FIREWORK_ROCKET -> "new ItemStack(Items.FIREWORK_ROCKET)"
        FIREWORK_STAR -> "new ItemStack(Items.FIREWORK_STAR)"
        SMITHING_TRIM -> "smithingTrimPreview(registries)"
        else -> "ItemStack.EMPTY"
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val body = StringBuilder()
        for (entry in entries.filterIsInstance<Declared>()) {
            body.append("        if (recipe instanceof ${entry.type} source) {\n            return source.getResultItem(registries);\n        }\n")
        }
        body.append("        Class<?> type = recipe.getClass();\n")
        for (entry in entries.filterIsInstance<Inherited>()) {
            // Inherited single-item recipes built with ItemStack.EMPTY retain an empty single result even without a template.
            val result = if (legacyIngredientLists && entry.type in emptySingleItemTypes) "ItemStack.EMPTY" else value(entry.vanilla)
            body.append("        if (type == ${entry.type}.class) {\n            return $result;\n        }\n")
        }
        for (vanilla in VANILLA_CLASSES + COOKING_CLASSES.filter { it !in COOKING_OWNERS } + listOf(DYE, IMBUE)) {
            body.append("        if (type == $vanilla.class) {\n            return ${value(vanilla)};\n        }\n")
        }
        val transmuteStrict = buildString {
            append("        if (type == $TRANSMUTE.class) {\n")
            append("            if (id == null) {\n                throw new IllegalStateException(\"26.1.2 TransmuteRecipe needs its recipe id for a 1.21.1 result\");\n            }\n")
            append("            return SPECIAL_1211.contains(id.identifier()) ? ItemStack.EMPTY\n")
            append("                : ((${mixins.packageName(project)}.${accessor(TRANSMUTE)}) (Object) recipe).modporter${'$'}result().create();\n        }\n")
        }
        val transmuteLenient = buildString {
            append("        if (type == $TRANSMUTE.class) {\n")
            append("            if (id == null) {\n                return ItemStack.EMPTY;\n            }\n")
            append("            return SPECIAL_1211.contains(id.identifier()) ? ItemStack.EMPTY\n")
            append("                : ((${mixins.packageName(project)}.${accessor(TRANSMUTE)}) (Object) recipe).modporter${'$'}result().create();\n        }\n")
        }
        val commonBody = body.toString()
        body.append(transmuteStrict)
        val resultInLevel = if (levelResult) """
            |    /** Recovers the current holder for a transmute result, even when a legacy machine kept only its value. */
            |    public static ItemStack getResultItemInLevel(Recipe<?> recipe, Level level) {
            |        HolderLookup.Provider registries = level.registryAccess();
            |        return result(recipe, recipe.getClass() == $TRANSMUTE.class ? loadedCraftingId(recipe, level) : null,
            |            registries);
            |    }
            |
            |    private static @Nullable ResourceKey<Recipe<?>> loadedCraftingId(Recipe<?> recipe, Level level) {
            |        ResourceKey<Recipe<?>> id = null;
            |        for (RecipeHolder<?> holder : LegacyRecipeLookup.of(level).getAllRecipesFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING)) {
            |            if (holder.value() != recipe) continue;
            |            if (id != null && !id.equals(holder.id())) {
            |                throw new IllegalStateException("26.1.2 TransmuteRecipe belongs to multiple loaded recipe ids");
            |            }
            |            id = holder.id();
            |        }
            |        return id;
            |    }
            |
        """.trimMargin() + "\n" else ""
        val blueprintIngredients = if (blueprintIngredients) """
            |    /** The 1.21.1 blueprint reads ordered inputs, including the empty cells of shaped recipes. */
            |    public static NonNullList<Ingredient> getBlueprintIngredients(Recipe<?> recipe, Level level) {
            |        return getIngredientList(recipe, value -> {
            |            var id = loadedCraftingId(value, level);
            |            if (id == null) throw new IllegalStateException("26.1.2 TransmuteRecipe needs its recipe id for 1.21.1 ingredients");
            |            return id.identifier();
            |        });
            |    }
            |
        """.trimMargin() + "\n" else ""
        val compatPkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.compat"
        val generalIngredients = if (legacyIngredientLists) """
            |    public static NonNullList<Ingredient> getLegacyIngredients(Recipe<?> recipe) {
            |        return getIngredientList(recipe, $compatPkg.LegacyRecipeIds::id);
            |    }
            |
        """.trimMargin() + "\n" else ""
        val (customIngredientOwners, customNoIngredientOwners) =
            if (blueprintIngredients.isNotEmpty() || generalIngredients.isNotEmpty()) ingredientShapes else (emptyList<String>() to emptyList())
        val customBranches = customIngredientOwners.joinToString("") { owner ->
            "        if (recipe instanceof $owner customRecipe) {\n            return customRecipe.getIngredients();\n        }\n"
        }
        val extraExcluded = customNoIngredientOwners.joinToString("") { owner ->
            "\n            && !(recipe instanceof $owner)"
        }
        val ingredientList = if (blueprintIngredients.isNotEmpty() || generalIngredients.isNotEmpty()) """
            |    private static NonNullList<Ingredient> getIngredientList(Recipe<?> recipe, java.util.function.Function<Recipe<?>, Identifier> idLookup) {
            |$customBranches        NonNullList<Ingredient> ingredients = NonNullList.create();
            |        if (recipe instanceof $SHAPED shaped) {
            |            for (var cell : shaped.getIngredients()) {
            |                ingredients.add(cell.orElse(LegacyEmptyIngredient.EMPTY));
            |            }
            |        } else if (recipe instanceof $SHAPELESS shapeless) {
            |            ingredients.addAll(((${mixins.packageName(project)}.LegacyShapelessIngredients) (Object) shapeless).modporter${'$'}ingredients());
            |        } else if (recipe instanceof $SINGLE_ITEM single) {
            |            ingredients.add(single.input());
            |        } else if (recipe.getClass() == $MAP_EXTENDING.class) {
            |            // 1.21.1 MapExtendingRecipe's 3 by 3 paper pattern with one filled map in the centre.
            |            for (int slot = 0; slot < 9; slot++) {
            |                ingredients.add(Ingredient.of(slot == 4 ? Items.FILLED_MAP : Items.PAPER));
            |            }
            |        } else if (recipe instanceof $TRANSMUTE transmute) {
            |            if (!SPECIAL_1211.contains(idLookup.apply(recipe))) ingredients.addAll(transmute.placementInfo().ingredients());
            |        } else if (!(recipe instanceof $CUSTOM)
            |            && recipe.getClass() != $SMITHING_TRANSFORM.class && recipe.getClass() != $SMITHING_TRIM.class
            |            && recipe.getClass() != $DYE.class && recipe.getClass() != $IMBUE.class$extraExcluded) {
            |            throw new IllegalStateException("1.21.1 ingredients have no 26.1.2 entry for " + recipe.getClass().getName());
            |        }
            |        return ingredients;
            |    }
            |
        """.trimMargin() + "\n" else ""
        val unwrap = if (recipeValue) """
            |    /** JEI's universal transfer callback may supply a vanilla holder or a project recipe value. */
            |    public static Object recipeValue(Object candidate) {
            |        return candidate instanceof RecipeHolder<?> holder ? holder.value() : candidate;
            |    }
            |
        """.trimMargin() + "\n" else ""
        val lenient = if (lenientNullCheck) """
            |    /** Null-only sanity check over arbitrary loaded recipes: known classes use the 1.21.1 result table; foreign 26.1.2 recipes without getResultItem answer ItemStack.EMPTY. */
            |    public static ItemStack getResultItemOrEmpty(RecipeHolder<?> holder, HolderLookup.Provider registries) {
            |        return resultOrEmpty(holder.value(), holder.id(), registries);
            |    }
            |
            |    public static ItemStack getResultItemOrEmpty(Recipe<?> recipe, HolderLookup.Provider registries) {
            |        return resultOrEmpty(recipe, null, registries);
            |    }
            |
            |    private static ItemStack resultOrEmpty(Recipe<?> recipe, @Nullable ResourceKey<Recipe<?>> id, HolderLookup.Provider registries) {
            |${commonBody}${transmuteLenient}        return ItemStack.EMPTY;
            |    }
            |
        """.trimMargin() + "\n" else ""
        val source = """
            |// SPDX-License-Identifier: Apache-2.0
            |package $helperPackage;
            |
            |import java.util.Set;
            |import net.minecraft.core.HolderLookup;
            |import net.minecraft.core.NonNullList;
            |import net.minecraft.core.component.DataComponents;
            |import net.minecraft.core.registries.Registries;
            |import net.minecraft.resources.Identifier;
            |import net.minecraft.resources.ResourceKey;
            |import net.minecraft.world.item.ItemStack;
            |import net.minecraft.world.item.Items;
            |import net.minecraft.world.item.crafting.Recipe;
            |import net.minecraft.world.item.crafting.RecipeHolder;
            |import net.minecraft.world.item.crafting.Ingredient;
            |import net.minecraft.world.item.equipment.trim.ArmorTrim;
            |import net.minecraft.world.item.equipment.trim.TrimMaterials;
            |import net.minecraft.world.level.Level;
            |import org.jspecify.annotations.Nullable;
            |
            |/**
            | * 1.21.1 Recipe#getResultItem for this mod's recipes and the vanilla recipe families: its own recipe
            | * classes, the vanilla classes 26.1.2 still has, and the 26.1.2 vanilla classes that replaced 1.21.1 special
            | * recipes. Any other recipe class has no 1.21.1 result and is refused.
            | */
            |public final class LegacyRecipeResults {
            |    /** The special (CustomRecipe) recipe ids of the 1.21.1 vanilla datapack. */
            |    private static final Set<Identifier> SPECIAL_1211 = Set.of(${SPECIAL_1211.joinToString(", ") { "Identifier.withDefaultNamespace(\"$it\")" }});
            |
            |    private LegacyRecipeResults() {}
            |
            |    public static ItemStack getResultItem(RecipeHolder<?> holder, HolderLookup.Provider registries) {
            |        return result(holder.value(), holder.id(), registries);
            |    }
            |
            |    public static ItemStack getResultItem(Recipe<?> recipe, HolderLookup.Provider registries) {
            |        return result(recipe, null, registries);
            |    }
            |
            |${resultInLevel}${blueprintIngredients}${generalIngredients}${ingredientList}${unwrap}${lenient}    private static ItemStack smithingTrimPreview(HolderLookup.Provider registries) {
            |        var preview = new ItemStack(Items.IRON_CHESTPLATE);
            |        var pattern = registries.lookupOrThrow(Registries.TRIM_PATTERN).listElements().findFirst();
            |        var material = registries.lookupOrThrow(Registries.TRIM_MATERIAL).get(TrimMaterials.REDSTONE);
            |        if (pattern.isPresent() && material.isPresent()) {
            |            preview.set(DataComponents.TRIM, new ArmorTrim(material.get(), pattern.get()));
            |        }
            |        return preview;
            |    }
            |
            |    private static ItemStack result(Recipe<?> recipe, @Nullable ResourceKey<Recipe<?>> id, HolderLookup.Provider registries) {
            |${body}        throw new IllegalStateException("1.21.1 Recipe#getResultItem has no 26.1.2 result for recipe class " + type.getName());
            |    }
            |}
            |""".trimMargin()
        return mapOf(project.resolve("src/main/java/${helperPackage.replace('.', '/')}/LegacyRecipeResults.java") to source)
    }

    private val emptySingleItemTypes: Set<String> by lazy { computeEmptySingleItemResultTypes() }

    private fun computeEmptySingleItemResultTypes(): Set<String> {
        val result = mutableSetOf<String>()
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val fqn = type.fullyQualifiedName.orElse(null) ?: continue
            val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
            val ancestors = runCatching { resolved.allAncestors }.getOrNull() ?: continue
            if (ancestors.none { it.qualifiedName == SINGLE_ITEM }) continue
            val emptySuper = type.constructors.any { ctor ->
                val inv = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                inv != null && !inv.isThis && inv.arguments.any { it.toString() == "ItemStack.EMPTY" || it.toString() == "net.minecraft.world.item.ItemStack.EMPTY" }
            }
            if (emptySuper) result += fqn
        }
        return result
    }

    private val ingredientShapes: Pair<List<String>, List<String>> by lazy { computeProjectRecipeIngredientShapes() }

    private fun computeProjectRecipeIngredientShapes(): Pair<List<String>, List<String>> {
        val withIngredients = mutableListOf<String>()
        val withoutIngredients = mutableListOf<String>()
        val vanillaHandled = setOf(SHAPED, SHAPELESS, SINGLE_ITEM, ABSTRACT_COOKING, CUSTOM, SMITHING)
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface || type.isAbstract) continue
            val fqn = type.fullyQualifiedName.orElse(null) ?: continue
            val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
            val ancestors = runCatching { resolved.allAncestors.map { it.qualifiedName }.toSet() }.getOrNull() ?: continue
            if (RECIPE !in ancestors || vanillaHandled.any { it in ancestors }) continue
            val allMethods = runCatching { resolved.allMethods }.getOrNull() ?: continue
            val ownGetIngredients = allMethods.firstOrNull { m ->
                m.name == "getIngredients" && m.declaration.numberOfParams == 0 &&
                    m.declaration.declaringType().qualifiedName in sourceTypes &&
                    m.declaration.returnType.erasure().describe() == "net.minecraft.core.NonNullList"
            }
            if (ownGetIngredients != null) {
                val declarer = ownGetIngredients.declaration.declaringType()
                val typeExpr = if (declarer.typeParameters.isNotEmpty()) "${declarer.qualifiedName}<?>" else declarer.qualifiedName
                if (typeExpr !in withIngredients) withIngredients += typeExpr
            } else {
                val typeExpr = if (type.typeParameters.isNotEmpty()) "$fqn<?>" else fqn
                withoutIngredients += typeExpr
            }
        }
        return withIngredients to withoutIngredients
    }

    companion object {
        const val CRAFTING_RECIPE = "net.minecraft.world.item.crafting.CraftingRecipe"
        private const val RECIPE = "net.minecraft.world.item.crafting.Recipe"
        const val HOLDER_LOOKUP_PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        private const val SHAPED = "net.minecraft.world.item.crafting.ShapedRecipe"
        private const val SHAPELESS = "net.minecraft.world.item.crafting.ShapelessRecipe"
        private const val CUSTOM = "net.minecraft.world.item.crafting.CustomRecipe"
        private const val MAP_EXTENDING = "net.minecraft.world.item.crafting.MapExtendingRecipe"
        private const val FIREWORK_ROCKET = "net.minecraft.world.item.crafting.FireworkRocketRecipe"
        private const val FIREWORK_STAR = "net.minecraft.world.item.crafting.FireworkStarRecipe"
        /** 1.21.1 owners of a concrete crafting getResultItem a 26.1.2 class still inherits under the same name. */
        private const val ABSTRACT_COOKING = "net.minecraft.world.item.crafting.AbstractCookingRecipe"
        private const val SINGLE_ITEM = "net.minecraft.world.item.crafting.SingleItemRecipe"
        private const val DYE = "net.minecraft.world.item.crafting.DyeRecipe"
        private const val IMBUE = "net.minecraft.world.item.crafting.ImbueRecipe"
        private const val TRANSMUTE = "net.minecraft.world.item.crafting.TransmuteRecipe"
        private const val SMITHING = "net.minecraft.world.item.crafting.SmithingRecipe"
        private const val SMITHING_TRANSFORM = "net.minecraft.world.item.crafting.SmithingTransformRecipe"
        private const val SMITHING_TRIM = "net.minecraft.world.item.crafting.SmithingTrimRecipe"
        /** The 1.21.1 recipe types whose getResultItem the table reproduces, and their subtypes. */
        val DOMAIN = setOf(CRAFTING_RECIPE, ABSTRACT_COOKING, SINGLE_ITEM, SMITHING)
        private val VANILLA = setOf(SHAPED, SHAPELESS, CUSTOM, FIREWORK_ROCKET, FIREWORK_STAR, ABSTRACT_COOKING, SINGLE_ITEM, SMITHING_TRANSFORM, SMITHING_TRIM)
        /** Owners whose result is a field only their own 26.1.2 class (or a subclass) holds. */
        private val FIELD_RESULTS = setOf(SHAPED, SHAPELESS, ABSTRACT_COOKING, SINGLE_ITEM, SMITHING_TRANSFORM)
        private val COOKING_OWNERS = setOf(ABSTRACT_COOKING, SINGLE_ITEM)
        val LEGACY_INGREDIENT_OWNERS = setOf(RECIPE, SHAPED, SHAPELESS, SINGLE_ITEM, ABSTRACT_COOKING)
        /** 1.21.1 cooking and stonecutting classes; each is a SingleItemRecipe in 26.1.2. */
        private val COOKING_CLASSES = listOf(ABSTRACT_COOKING, SINGLE_ITEM, "net.minecraft.world.item.crafting.SmeltingRecipe",
            "net.minecraft.world.item.crafting.BlastingRecipe", "net.minecraft.world.item.crafting.SmokingRecipe",
            "net.minecraft.world.item.crafting.CampfireCookingRecipe", "net.minecraft.world.item.crafting.StonecutterRecipe")
        /**
         * The special recipe ids of the 1.21.1 vanilla datapack (client resources sha256
         * 8e9cf6f4b6eafb1c6bf745a67a61dd1736f31865cad409e5b2bec918667dab5e, every `crafting_special_*` and
         * `crafting_decorated_pot` recipe).
         */
        private val SPECIAL_1211 = listOf("armor_dye", "banner_duplicate", "book_cloning", "decorated_pot", "firework_rocket", "firework_star",
            "firework_star_fade", "map_cloning", "map_extending", "repair_item", "shield_decoration", "shulker_box_coloring", "suspicious_stew", "tipped_arrow")
        /** 1.21.1 vanilla crafting recipe classes that 26.1.2 still declares, matched by exact runtime class. */
        private val VANILLA_CLASSES = listOf(SHAPED, SHAPELESS, MAP_EXTENDING, FIREWORK_ROCKET, FIREWORK_STAR,
            SMITHING_TRANSFORM, SMITHING_TRIM,
            "net.minecraft.world.item.crafting.BannerDuplicateRecipe", "net.minecraft.world.item.crafting.BookCloningRecipe",
            "net.minecraft.world.item.crafting.DecoratedPotRecipe", "net.minecraft.world.item.crafting.FireworkStarFadeRecipe",
            "net.minecraft.world.item.crafting.RepairItemRecipe", "net.minecraft.world.item.crafting.ShieldDecorationRecipe")
        /** minecraft-patched-26.1.2.126 sources. */
        private const val SHAPED_SHA256 = "d6e306f5b12ad895f38c61cc1318eb1536d76f2aacb0aabcfaf077bee75df009"
        private const val SHAPELESS_SHA256 = "1f7c61167c8fd995e84552bd7a015ec1386a7543115fdd1d52082d0994aae26e"
        private const val SINGLE_ITEM_SHA256 = "b15eaad6d7ae096e763467e2e47942b45c597bd73625459e1e824454d84f432c"
        private const val TRANSMUTE_SHA256 = "b92fc7ec011ca30e33a246fd07e4b74487152ca779ca0819787b6bcf41c365ca"
        private const val SMITHING_TRANSFORM_SHA256 = "179d9ac000a75e938ca04cec7bab7663fb568bd9d1e234d6b2687cbd6f245a17"
        private val ACCESSORS = listOf(SHAPED to SHAPED_SHA256, SHAPELESS to SHAPELESS_SHA256, SINGLE_ITEM to SINGLE_ITEM_SHA256,
            TRANSMUTE to TRANSMUTE_SHA256, SMITHING_TRANSFORM to SMITHING_TRANSFORM_SHA256)
    }
}
