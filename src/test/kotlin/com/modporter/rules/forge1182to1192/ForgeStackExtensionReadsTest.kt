package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Confidence
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeStackExtensionReadsTest {
    @TempDir lateinit var project: Path
    private val path = "src/main/java/orchard/EnchantmentScale.java"
    private val rule = "forge-native-stack-enchantment-value"
    private val before = "getItemEnchantability"
    private val after = "getEnchantmentValue"
    private val source = """
        package orchard;

        import net.minecraft.world.item.ItemStack;

        public final class EnchantmentScale {
            public static int scaled(ItemStack offered, int shelves) {
                int score = offered.getItemEnchantability();
                return score <= 0 ? 0 : score + shelves;
            }

            public static boolean eligible(boolean enabled, ItemStack focus) {
                return enabled && focus.getItemEnchantability() > 0;
            }
        }
    """.trimIndent() + "\n"
    private val expected = source.replace(before, after)

    private fun context(source: String = "forge@1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate.parse(source), PlatformCoordinate.parse("forge@1.19.2")),
        allowExperimental = true
    )

    private fun pass() = requireNotNull(ForgeStackExtensionReads.select(context(), ForwardOutput(), false))

    private fun put(text: String, name: String = path): Path {
        val file = project.resolve(name)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun held(text: String, name: String = path) {
        val file = put(text, name)
        val stage = pass()
        val result = stage.analyze(project)
        assertEquals(listOf("${project.relativize(file)}: unproved native stack extension caller group"), result.skipped)
        assertEquals(0, result.changeCount)
        assertEquals(0, result.errorCount)
        assertTrue(result.acceptedMatches.isEmpty())
        assertEquals(text, Files.readString(file))
        assertEquals(result, stage.apply(project))
        assertEquals(text, Files.readString(file))
    }

    private fun untouched(text: String) {
        val file = put(text)
        val stage = pass()
        val plan = stage.analyze(project)
        assertEquals(0, plan.changeCount)
        assertEquals(0, plan.errorCount)
        assertTrue(plan.skipped.isEmpty())
        assertEquals(plan, stage.apply(project))
        assertEquals(text, Files.readString(file))
    }

    @Test fun previewThenApplyThroughTheRegisteredRoute() {
        val file = put(source)
        val context = context()
        for (preview in listOf(true, false)) {
            val result = MigrationEngine.run(project, context, PipelineOptions(offline = true), dryRun = preview)
            assertEquals(2, result.totalChanges)
            assertEquals(0, result.totalErrors)
            assertEquals(0, result.totalSkipped)
            val stage = result.passResults.single { rule in it.registeredRuleIds }
            assertEquals(listOf(rule, rule), stage.acceptedMatches)
            assertEquals(listOf(7, 12), stage.changes.map { it.line })
            assertEquals(listOf(before, before), stage.changes.map { it.before })
            assertEquals(listOf(after, after), stage.changes.map { it.after })
            assertTrue(stage.changes.all { it.ruleId == rule && it.confidence == Confidence.HIGH })
            assertEquals(if (preview) source else expected, Files.readString(file))
        }
        val again = MigrationEngine.run(project, context, PipelineOptions(offline = true))
        assertEquals(0, again.totalChanges)
        assertEquals(0, again.totalErrors)
        assertEquals(0, again.totalSkipped)
        assertEquals(expected, Files.readString(file))
    }

    @Test fun declarationInAnotherUnitHoldsBothReads() {
        val item = """
            package orchard;

            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;

            public final class FruitItem extends Item {
                public FruitItem(Item.Properties properties) {
                    super(properties);
                }

                @Override
                public int getItemEnchantability(ItemStack stack) {
                    return 18;
                }
            }
        """.trimIndent() + "\n"
        val file = put(item, "src/main/java/orchard/FruitItem.java")
        held(source)
        assertEquals(item, Files.readString(file))
    }

    @Test fun tabsCommentsAndCrlfAreNotRenderedAgain() {
        val original = source.replace("offered.", "offered /* $before */ .\t").replace("\n", "\r\n")
        val revised = original.replace("$before()", "$after()")
        val file = put(original)
        val stage = pass()
        val preview = stage.analyze(project)
        assertEquals(2, preview.changeCount)
        assertEquals(original, Files.readString(file))
        assertEquals(preview, stage.apply(project))
        assertEquals(revised, Files.readString(file))
    }

    @Test fun bothCompilationUnitsAreReviewedBeforeWritingEither() {
        val other = source.replace("EnchantmentScale", "ExtraScale").replace("offered", "stock")
        val first = put(source)
        val second = put(other, "src/main/java/orchard/ExtraScale.java")
        val stage = pass()
        val preview = stage.analyze(project)
        assertEquals(4, preview.changeCount)
        assertEquals(List(4) { rule }, preview.acceptedMatches)
        assertEquals(source, Files.readString(first))
        assertEquals(other, Files.readString(second))
        assertEquals(preview, stage.apply(project))
        assertEquals(expected, Files.readString(first))
        assertEquals(other.replace(before, after), Files.readString(second))
    }

    @Test fun aLaterUnprovedCallerPreventsPartialConversion() {
        val other = source.replace("EnchantmentScale", "OtherScale")
            .replace("focus.$before()", "(focus).$before()")
        val first = put(source)
        val second = put(other, "src/main/java/orchard/OtherScale.java")
        val stage = pass()
        val preview = stage.analyze(project)
        assertEquals(0, preview.changeCount)
        assertEquals(0, preview.errorCount)
        assertEquals(listOf(path, "src/main/java/orchard/OtherScale.java").map {
            "$it: unproved native stack extension caller group"
        }, preview.skipped)
        assertEquals(preview, stage.apply(project))
        assertEquals(source, Files.readString(first))
        assertEquals(other, Files.readString(second))
    }

    @Test fun generatedDeclarationsOfEitherHookRemainUnmodified() {
        for (hook in listOf(before, after)) {
            val declaration = "package orchard; interface Formula { int $hook(Object value); }"
            val file = put(declaration, "src/generated/java/orchard/Formula.java")
            held(source)
            assertEquals(declaration, Files.readString(file))
        }
    }

    @Test fun allNativeReceiverDeclarationsRequireStockOwnership() {
        for (name in listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.item.Item",
            "net.minecraftforge.common.extensions.IForgeItemStack", "net.minecraftforge.common.extensions.IForgeItem")) {
            val declaration = "package " + name.substringBeforeLast('.') + "; class " + name.substringAfterLast('.') + " {}"
            put(declaration, "src/generated/java/owner/Owner.java")
            held(source)
        }
    }

    @Test fun generatedOldReadCannotBecomeInvisibleToCoverage() {
        put(source.replace("EnchantmentScale", "GeneratedScale"), "src/generated/java/orchard/GeneratedScale.java")
        held(source)
    }

    @Test fun argumentCallsAndMethodReferencesAreNotZeroArgumentEvidence() {
        for (body in listOf(
            "int score(Item item) { return item.$before(null); }",
            "java.util.function.ToIntFunction<ItemStack> score = ItemStack::$before;",
        )) {
            put("package orchard; import net.minecraft.world.item.*; class Other { $body }",
                "src/main/java/orchard/Other.java")
            held(source)
        }
    }

    @Test fun anUnresolvedProductionSurfaceCannotCloseTheGraph() {
        put("package orchard; class More {", "src/generated/java/orchard/More.java")
        held(source)
    }

    @Test fun mixedProductionSourcesRequireAttribution() {
        put("package orchard\nclass More\n", "src/main/kotlin/orchard/More.kt")
        held(source)
    }

    @Test fun aSecondShadowedOrAmbiguousReadRetainsTheFirst() {
        for ((from, to) in listOf(
            "ItemStack focus" to "Projection focus",
            "focus.$before()" to "(focus).$before()",
            "public static boolean" to "public boolean",
            "public static boolean" to "public static <ItemStack> boolean",
            "class EnchantmentScale" to "class EnchantmentScale extends Parent",
            "return enabled" to "ItemStack alias = focus; return enabled",
        )) {
            var text = source.replace(from, to)
            if ("alias" in text) text = text.replace("focus.$before()", "alias.$before()")
            held(text)
        }
    }

    @Test fun foreignImportsAndNativeCallsAreNotChanges() {
        untouched(source.replace("net.minecraft.world.item.ItemStack", "other.ItemStack"))
        untouched(expected)
    }

    @Test fun noActivationForAnotherRouteOrAnExplicitProfile() {
        val out = ForwardOutput()
        assertNull(ForgeStackExtensionReads.select(context(), out, claimed = true))
        assertNull(ForgeStackExtensionReads.select(context("forge@1.18.1"), out, claimed = false))
    }

    private val remainder = "forge-native-stack-crafting-remainder"
    private val recipePath = "src/main/java/orchard/RecipeRemainders.java"
    private val recipe = """
        package orchard;

        import net.minecraft.world.item.ItemStack;

        public final class RecipeRemainders {
            public static ItemStack after(boolean simulate, ItemStack used, ItemStack fallback) {
                if (simulate || !used.hasContainerItem()) return fallback;
                return used.getContainerItem();
            }
        }
    """.trimIndent() + "\n"
    private val modern = recipe.replace("hasContainerItem", "hasCraftingRemainingItem")
        .replace("getContainerItem", "getCraftingRemainingItem")

    @Test fun originalShortCircuitAndFallbackSurviveOnThePublicRoute() {
        val file = put(recipe, recipePath)
        val context = context()
        for (dry in listOf(true, false)) {
            val result = MigrationEngine.run(project, context, PipelineOptions(offline = true), dryRun = dry)
            assertEquals(2, result.totalChanges)
            assertEquals(0, result.totalSkipped)
            assertEquals(0, result.totalErrors)
            val stage = result.passResults.single { remainder in it.registeredRuleIds }
            assertEquals(listOf(remainder, remainder), stage.acceptedMatches)
            assertEquals(listOf(7, 8), stage.changes.map { it.line })
            assertEquals(listOf("hasContainerItem", "getContainerItem"), stage.changes.map { it.before })
            assertEquals(listOf("hasCraftingRemainingItem", "getCraftingRemainingItem"), stage.changes.map { it.after })
            assertEquals(if (dry) recipe else modern, Files.readString(file))
        }
        val done = pass().apply(project)
        assertTrue(done.skipped.isEmpty() && done.errors.isEmpty() && done.changes.isEmpty())
        assertEquals(modern, Files.readString(file))
    }

    @Test fun aSingleStackGetterDoesNotNeedAnInsertedPresenceCheck() {
        val noCheck = recipe.replace("simulate || !used.hasContainerItem()", "simulate")
        val file = put(noCheck, recipePath)
        val result = pass().apply(project)
        assertEquals(listOf(remainder), result.acceptedMatches)
        assertEquals(noCheck.replace("getContainerItem", "getCraftingRemainingItem"), Files.readString(file))
    }

    @Test fun presenceCanGuardAnUnrelatedReturnWithoutCreatingAnItem() {
        val onlyCheck = recipe.replace("used.getContainerItem()", "used")
        val file = put(onlyCheck, recipePath)
        val result = pass().apply(project)
        assertEquals(listOf(remainder), result.acceptedMatches)
        assertEquals(onlyCheck.replace("hasContainerItem", "hasCraftingRemainingItem"), Files.readString(file))
    }

    @Test fun separateGroupsHaveDistinctAcceptedRuleIds() {
        val first = put(source)
        val second = put(recipe, recipePath)
        val result = pass().apply(project)
        assertEquals(listOf(rule, rule, remainder, remainder), result.acceptedMatches)
        assertEquals(result.acceptedMatches, result.changes.map { it.ruleId })
        assertTrue(result.skipped.isEmpty() && result.errors.isEmpty())
        assertEquals(expected, Files.readString(first))
        assertEquals(modern, Files.readString(second))
    }

    @Test fun doNotReplaceTheForgeHooksWrapperWithAPlainStackRead() {
        val wrapper = """
            package orchard;

            import net.minecraft.world.item.ItemStack;
            import net.minecraftforge.common.ForgeHooks;

            public final class RecipeRemainders {
                public static ItemStack after(boolean simulate, ItemStack used, ItemStack fallback) {
                    if (simulate || !used.hasContainerItem()) return fallback;
                    return ForgeHooks.getContainerItem(used);
                }
            }
        """.trimIndent() + "\n"
        held(wrapper, recipePath)
    }

    @Test fun directItemCallsDoNotProveTheDefaultStackContract() {
        held(recipe.replace("used.hasContainerItem()", "used.getItem().hasContainerItem(used)"), recipePath)
        held(recipe.replace("used.getContainerItem()", "used.getItem().getContainerItem(used)"), recipePath)
    }

    @Test fun alternateHooksAnywhereInGeneratedSourcesBlockTheGroup() {
        for (prefix in listOf("has", "get")) {
            val type = if (prefix == "has") "boolean" else "ItemStack"
            for (suffix in listOf("ContainerItem", "CraftingRemainingItem")) {
                val other = "package orchard; import net.minecraft.world.item.ItemStack; " +
                    "interface Formula { $type $prefix$suffix(ItemStack used); }"
                put(other, "src/generated/java/orchard/Formula.java")
                held(recipe, recipePath)
            }
        }
    }

    @Test fun explicitStaticImportInANeighboringFileIsNotLeftStale() {
        val text = "package orchard; import static net.minecraftforge.common.ForgeHooks.getContainerItem; class Other {}"
        val other = put(text, "src/main/java/orchard/Other.java")
        held(recipe, recipePath)
        assertEquals(text, Files.readString(other))
    }

    @Test fun siblingBoundReferencesAreNotDirectParameterCalls() {
        val text = "package orchard; import net.minecraft.world.item.ItemStack; class Other { " +
            "static java.util.function.Predicate<ItemStack> check = ItemStack::hasContainerItem; }"
        val other = put(text, "src/main/java/orchard/Other.java")
        held(recipe, recipePath)
        assertEquals(text, Files.readString(other))
    }

    @Test fun anUnknownRemainderReceiverBlocksTheWholeTwoUnitPlan() {
        val first = put(source)
        val uncertain = recipe.replace("used.getContainerItem()", "(used).getContainerItem()")
        val second = put(uncertain, recipePath)
        val result = pass().apply(project)
        assertEquals(listOf(path, recipePath).map { "$it: unproved native stack extension caller group" }, result.skipped)
        assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(source, Files.readString(first))
        assertEquals(uncertain, Files.readString(second))
    }

    private val localPath = "src/main/java/orchard/IngredientChecks.java"
    private val ingredients = """
        package orchard;

        import java.util.List;
        import net.minecraft.world.item.ItemStack;

        public final class IngredientChecks {
            public static int enchantment(List<ItemStack> inputs, int slot) {
                final ItemStack current = inputs.get(slot);
                return current.getItemEnchantability();
            }

            public static ItemStack remainder(List<ItemStack> inputs, int slot, boolean simulate) {
                final ItemStack current = inputs.get(slot);
                if (simulate || !current.hasContainerItem()) return ItemStack.EMPTY;
                return current.getContainerItem();
            }
        }
    """.trimIndent() + "\n"

    private fun localRoute(text: String, lines: List<Int>, names: List<String>, fileName: String = localPath) {
        val file = put(text, fileName)
        val revised = text.replace(before, after).replace("hasContainerItem", "hasCraftingRemainingItem")
            .replace("getContainerItem", "getCraftingRemainingItem")
        val context = context()
        for (dry in listOf(true, false)) {
            val result = MigrationEngine.run(project, context, PipelineOptions(offline = true), dryRun = dry)
            assertEquals(0, result.totalSkipped)
            assertEquals(0, result.totalErrors)
            assertEquals(lines.size, result.totalChanges)
            val stage = result.passResults.single { remainder in it.registeredRuleIds }
            assertEquals(names, stage.changes.map { it.before })
            assertEquals(names.map { if (it == before) rule else remainder }, stage.acceptedMatches)
            assertEquals(lines, stage.changes.map { it.line })
            assertEquals(if (dry) text else revised, Files.readString(file))
        }
        val done = pass().apply(project)
        assertTrue(done.changes.isEmpty() && done.skipped.isEmpty() && done.errors.isEmpty())
        assertEquals(revised, Files.readString(file))
    }

    @Test fun localSlotsPreserveEachInitializerAndTheRemainderGuard() {
        localRoute(ingredients, listOf(9, 14, 15), listOf(before, "hasContainerItem", "getContainerItem"))
    }

    @Test fun statementOrderNotLineOrderKeepsAnAdvancingSlotSingleEvaluation() {
        val text = """
        package orchard;

        import java.util.List;
        import net.minecraft.world.item.ItemStack;

        public final class IngredientChecks {
            public static ItemStack firstOrFallback(List<ItemStack> inputs, int slot, ItemStack fallback) {
                final ItemStack used = inputs.get(slot++); if (used.hasContainerItem()) return used.getContainerItem();
                return slot < inputs.size() ? inputs.get(slot) : fallback;
            }
        }
    """.trimIndent() + "\n"
        localRoute(text, listOf(8, 8), listOf("hasContainerItem", "getContainerItem"))
    }

    @Test fun aFieldReadBeforeTheLocalDeclarationStopsEveryEdit() {
        val text = """
        package orchard;

        import java.util.List;
        import net.minecraft.world.item.ItemStack;

        public final class IngredientChecks {
            private static ItemStack current;

            public static ItemStack remainder(List<ItemStack> inputs, int slot) {
                if (current != null && current.hasContainerItem()) return ItemStack.EMPTY;
                final ItemStack current = inputs.get(slot);
                return current.getContainerItem();
            }
        }
    """.trimIndent() + "\n"
        held(text, localPath)
        held(text.replace("return ItemStack.EMPTY;\n        final", "return ItemStack.EMPTY; final"), localPath)
    }

    @Test fun uninitializedNestedAndMultiDeclaratorSlotsStayUnproved() {
        val declaration = "final ItemStack current = inputs.get(slot);"
        held(ingredients.replaceFirst(declaration, "final ItemStack current; current = inputs.get(slot);"), localPath)
        held(ingredients.replaceFirst(declaration, "final ItemStack current = inputs.get(slot), spare = current;"), localPath)
        val nested = ingredients.replaceFirst(declaration, "{ $declaration")
            .replaceFirst("return current.$before();", "return current.$before(); }")
        held(nested, localPath)
    }

    @Test fun aSecondLocalOfUnknownTypeKeepsBothMethods() {
        for (other in listOf("var", "Object", "ExternalStack", "ItemStack[]")) {
            held(ingredients.replaceFirst("final ItemStack current", "final $other current"), localPath)
        }
        held(ingredients.replaceFirst("final ItemStack current", "ItemStack current"), localPath)
    }

    @Test fun blockScopedNamesAreNotMatchedBySpelling() {
        val text = ingredients.replaceFirst("final ItemStack current = inputs.get(slot);",
            "if (slot < 0) { final ItemStack current = inputs.get(0); return current.$before(); } " +
                "final ItemStack current = inputs.get(slot);")
        held(text, localPath)
    }

    @Test fun aLocalAndAParameterMayUseTheSameNameInSeparateMethods() {
        val text = ingredients.replaceFirst("List<ItemStack> inputs, int slot", "ItemStack current")
            .replaceFirst("        final ItemStack current = inputs.get(slot);\n", "")
        localRoute(text, listOf(8, 13, 14), listOf(before, "hasContainerItem", "getContainerItem"))
    }

    @Test fun aGeneratedReceiverDeclarationStillPreventsLocalBindings() {
        val generated = "package net.minecraft.world.item; public final class ItemStack {}"
        val extra = put(generated, "src/generated/java/net/minecraft/world/item/ItemStack.java")
        held(ingredients, localPath)
        assertEquals(generated, Files.readString(extra))
    }

    @Test fun aLocalReadDoesNotAdmitTheForgeHooksEventPath() {
        val text = ingredients.replace("import java.util.List;", "import java.util.List;\nimport net.minecraftforge.common.ForgeHooks;")
            .replace("current.getContainerItem()", "ForgeHooks.getContainerItem(current)")
        held(text, localPath)
    }

    @Test fun unprovedCallsInAnotherClassHoldTheLocalAndTheParameterGroup() {
        val first = put(ingredients, localPath)
        val other = recipe.replace("used.getContainerItem()", "(used).getContainerItem()")
        val second = put(other, recipePath)
        val stage = pass()
        val result = stage.analyze(project)
        assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() && result.errors.isEmpty())
        assertEquals(listOf(localPath, recipePath).map { "$it: unproved native stack extension caller group" }, result.skipped)
        assertEquals(result, stage.apply(project))
        assertEquals(ingredients, Files.readString(first))
        assertEquals(other, Files.readString(second))
    }

    private val batchPath = "src/main/java/orchard/IngredientBatch.java"
    private val ingredientBatch = """
        package orchard;

        import java.util.ArrayList;
        import java.util.List;
        import net.minecraft.world.item.ItemStack;

        public final class IngredientBatch {
            public static int best(List<ItemStack> inputs) {
                int result = 0;
                for (ItemStack part : inputs) {
                    if (part.isEmpty()) continue;
                    result = Math.max(result, part.getItemEnchantability());
                }
                return result;
            }

            public static List<ItemStack> remainders(List<ItemStack> inputs) {
                List<ItemStack> output = new ArrayList<>();
                for (ItemStack part : inputs) {
                    if (part.hasContainerItem()) output.add(part.getContainerItem());
                }
                return output;
            }
        }
    """.trimIndent() + "\n"

    @Test fun ordinaryLoopReadsRetainContinueAndEncounterOrder() {
        localRoute(ingredientBatch, listOf(12, 20, 20),
            listOf(before, "hasContainerItem", "getContainerItem"), batchPath)
    }

    @Test fun aFinalArrayElementSupportsAnUnbracedLoopBody() {
        val text = """
        package orchard;

        import net.minecraft.world.item.ItemStack;

        public final class IngredientBatch {
            public static ItemStack first(ItemStack[] inputs) {
                for (final ItemStack part : inputs)
                    if (part.hasContainerItem()) return part.getContainerItem();
                return ItemStack.EMPTY;
            }
        }
    """.trimIndent() + "\n"
        localRoute(text, listOf(8, 8), listOf("hasContainerItem", "getContainerItem"), batchPath)
    }

    @Test fun aSameNamedFieldInTheIterableIsNotTheLoopVariable() {
        val text = """
        package orchard;

        import java.util.List;
        import net.minecraft.world.item.ItemStack;

        public final class IngredientBatch {
            private static ItemStack part;

            public static int cost() {
                int total = 0;
                for (ItemStack part : List.of(part.getContainerItem()))
                    total += part.getItemEnchantability();
                return total;
            }
        }
    """.trimIndent() + "\n"
        held(text, batchPath)
        held(text.replace("List.of(part.getContainerItem())", "List.of(part)")
            .replace("return total;", "return total + part.$before();"), batchPath)
    }

    @Test fun assigningAnElementEvenConditionallyHoldsTheEntireBatch() {
        held(ingredientBatch.replace("if (part.isEmpty()) continue;",
            "if (part.isEmpty()) part = inputs.get(0);"), batchPath)
    }

    @Test fun inferredOrForeignElementTypesCannotJustifyTheOtherLoop() {
        for (type in listOf("var", "Object", "other.ItemStack")) {
            held(ingredientBatch.replaceFirst("ItemStack part :", "$type part :"), batchPath)
        }
    }

    @Test fun repeatedElementNamesWithinOneMethodNeedSeparateBindings() {
        val text = ingredientBatch.replace("return result;",
            "for (ItemStack part : inputs) result += part.$before(); return result;")
        held(text, batchPath)
    }

    @Test fun iteratorCallbacksAndMethodReferencesAreNotLoopReads() {
        val text = ingredientBatch.replace("return result;",
            "inputs.forEach(ItemStack::$before); return result;")
        held(text, batchPath)
    }

    @Test fun generatedHookDeclarationsStillHoldBothIterationSites() {
        val generated = "package orchard; class Review { static int $before() { return 7; } }"
        val extra = put(generated, "src/generated/java/orchard/Review.java")
        held(ingredientBatch, batchPath)
        assertEquals(generated, Files.readString(extra))
    }

    private val slotPath = "src/main/java/orchard/RecipeSlot.java"
    private val slotSource = """
        package orchard;

        import net.minecraft.world.item.ItemStack;

        public final class RecipeSlot {
            private final ItemStack ingredient;

            public RecipeSlot(ItemStack ingredient) {
                this.ingredient = ingredient;
            }

            public int strength(boolean inspect) {
                return inspect ? this.ingredient.getItemEnchantability() : 0;
            }

            public ItemStack remainderOr(ItemStack fallback) {
                return this.ingredient.hasContainerItem()
                        ? this.ingredient.getContainerItem() : fallback;
            }
        }
    """.trimIndent() + "\n"
    private val slotReads = listOf(before, "hasContainerItem", "getContainerItem")

    @Test fun aPrivateFinalStackKeepsEachExplicitReceiverAndBranch() {
        localRoute(slotSource, listOf(13, 17, 18), slotReads, slotPath)
    }

    @Test fun anExplicitFieldAndASameNamedFallbackDoNotShareAReceiver() {
        localRoute(slotSource.replace("fallback", "ingredient"), listOf(13, 17, 18), slotReads, slotPath)
    }

    @Test fun onlyTheMethodTokenChangesInsideAQualifiedFieldRead() {
        val text = slotSource.replace("this.ingredient.", "this /* field */ .ingredient\t.").replace("\n", "\r\n")
        localRoute(text, listOf(13, 17, 18), slotReads, slotPath)
    }

    @Test fun fieldDispatchNeedsAPrivateInstanceSlotOfAnExactFinalOwner() {
        for ((from, to) in listOf(
            "private final ItemStack" to "private ItemStack",
            "private final ItemStack" to "public final ItemStack",
            "public final class" to "public class",
            "class RecipeSlot" to "class RecipeSlot extends Parent",
            "class RecipeSlot" to "class RecipeSlot<ItemStack>",
        )) {
            assertTrue(from in slotSource)
            held(slotSource.replace(from, to), slotPath)
        }
    }

    @Test fun anIndirectOrBareSiblingKeepsEveryExplicitFieldRead() {
        for (read in listOf("fallback", "ingredient", "this.ingredient.copy()", "(this.ingredient)")) {
            held(slotSource.replace("this.ingredient.getContainerItem()", "$read.getContainerItem()"), slotPath)
        }
    }

    @Test fun anotherObjectsFieldIsNotTheDirectInstanceSlot() {
        val text = slotSource.replace("ItemStack fallback", "ItemStack fallback, RecipeSlot other")
            .replace("this.ingredient.getContainerItem()", "other.ingredient.getContainerItem()")
        held(text, slotPath)
    }

    @Test fun aGeneratedStackDefinitionKeepsEachExplicitInstanceRead() {
        val text = "package net.minecraft.world.item; public final class ItemStack {}"
        val other = put(text, "src/generated/java/net/minecraft/world/item/ItemStack.java")
        held(slotSource, slotPath)
        assertEquals(text, Files.readString(other))
    }

    @Test fun anAuthoredExtensionDeclarationStillHoldsAnInstanceGroup() {
        val text = "package orchard; class Another { int $before() { return 0; } }"
        val other = put(text, "src/main/java/orchard/Another.java")
        held(slotSource, slotPath)
        assertEquals(text, Files.readString(other))
    }
}
