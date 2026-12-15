package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ForgeCraftingRemainderOverridesTest {
    @TempDir
    lateinit var root: Path

    private val taggedPath = "src/main/java/apiary/items/TaggedVial.java"
    private val emptyAwarePath = "src/main/java/apiary/items/EmptyAwareVial.java"
    private val rule = "forge-native-crafting-remainder-override"
    private val tagged = """
        package apiary.items;

        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;

        public final class TaggedVial extends Item {
            public TaggedVial(Item.Properties properties) { super(properties); }

            @Override
            public boolean hasContainerItem(ItemStack stack) {
                return stack.hasTag() && super.hasContainerItem(stack);
            }

            @Override
            public ItemStack getContainerItem(ItemStack stack) {
                return super.getContainerItem(stack);
            }
        }
    """.trimIndent() + "\n"
    private val emptyAware = """
        package apiary.items;

        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;

        public final class EmptyAwareVial extends Item {
            public EmptyAwareVial(Item.Properties properties) { super(properties); }

            @Override
            public ItemStack getContainerItem(ItemStack stack) {
                return stack.isEmpty() ? ItemStack.EMPTY : super.getContainerItem(stack);
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryKeepsTheOriginalBranchOrderStackAndRemainder() {
        val cases = mapOf(taggedPath to tagged, emptyAwarePath to emptyAware)
        val files = cases.mapKeys { (name, text) -> put(name, text) }
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(6, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        files.forEach { (file, original) -> assertEquals(original, Files.readString(file)) }
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(6, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        files.forEach { (file, original) -> assertEquals(after(original), Files.readString(file)) }
    }

    @Test
    fun getterOnlyKeepsTheInheritedPresenceDecision() =
        positive(mapOf(emptyAwarePath to emptyAware), 2)

    @Test
    fun predicateOnlyKeepsTheInheritedRemainderDelegate() =
        positive(mapOf(taggedPath to tagged.replace(
            "\n    @Override\n    public ItemStack getContainerItem(ItemStack stack) {\n" +
                "        return super.getContainerItem(stack);\n    }\n", "")), 2)

    @Test
    fun bothStackOverloadsCanUseTheSameImmediateSuperReceiver() =
        positive(mapOf(taggedPath to tagged.replace("return super.getContainerItem(stack);",
            "return super.hasContainerItem(stack) ? super.getContainerItem(stack) : ItemStack.EMPTY;")), 5)

    @Test
    fun vanillaNoArgumentPresenceAndFallbackRetainTheirOriginalSpelling() {
        val vanilla = "    @Override\n    public boolean hasCraftingRemainingItem() { return super.hasCraftingRemainingItem(); }\n\n" +
            "    private Item fallback() { return getCraftingRemainingItem(); }\n\n"
        val withVanilla = tagged.replaceFirst("    @Override", vanilla + "    @Override")
        positive(mapOf(taggedPath to withVanilla), 4)
    }

    @Test
    fun legacyManualStackCallDoesNotPartiallyPortTheOverrides() {
        val other = """
            package apiary.items;
            import net.minecraft.world.item.ItemStack;
            final class ManualCheck {
                static ItemStack get(ItemStack stack) { return stack.getContainerItem(); }
            }
        """.trimIndent() + "\n"
        val p = put("src/main/java/apiary/items/ManualCheck.java", other)
        hold(tagged)
        assertEquals(other, Files.readString(p))
    }

    @Test
    fun legacyMethodReferenceDoesNotPartiallyPortTheOverrides() {
        val other = """
            package apiary.items;
            import java.util.function.Function;
            import net.minecraft.world.item.ItemStack;
            final class ManualCheck {
                static final Function<ItemStack, ItemStack> REMAINDER = ItemStack::getContainerItem;
            }
        """.trimIndent() + "\n"
        val p = put("src/main/java/apiary/items/ManualCheck.java", other)
        hold(tagged)
        assertEquals(other, Files.readString(p))
    }

    @Test
    fun aComputedStackToSuperIsNotClaimed() =
        hold(tagged.replace("super.getContainerItem(stack)", "super.getContainerItem(stack.copy())"))

    @Test
    fun anExplicitThisReceiverIsNotTheProvedSuperCall() =
        hold(tagged.replace("return super.getContainerItem(stack);",
            "return this.hasContainerItem(stack) ? super.getContainerItem(stack) : ItemStack.EMPTY;"))

    @Test
    fun aDeferredSuperReadDoesNotBecomeAnImmediateOne() =
        hold(tagged.replace("return super.getContainerItem(stack);",
            "java.util.function.Supplier<ItemStack> later = () -> super.getContainerItem(stack);\n        return later.get();"))

    @Test
    fun anOpenAuthorHierarchyDoesNotGainAVirtualRename() =
        hold(tagged.replace("public final class TaggedVial", "public class TaggedVial"))

    @Test
    fun anotherOwnerCannotStandInForTheDirectStockItemBase() {
        val other = """
            package apiary.items;
            import net.minecraft.world.item.Item;
            abstract class VialBase extends Item {
                VialBase(Item.Properties p) { super(p); }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/apiary/items/VialBase.java", other)
        hold(tagged.replace("extends Item", "extends VialBase"))
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun generatedStockOwnerIsNotAssumedToBeForge() {
        val other = "package net.minecraft.world.item;\npublic class Item {}\n"
        val p = put("src/generated/java/net/minecraft/world/item/Item.java", other)
        hold(tagged)
        assertEquals(other, Files.readString(p))
    }

    @Test
    fun aPreexistingModernOverloadPreventsOverloadRebinding() {
        val withOverload = tagged.trimEnd().removeSuffix("}") +
            "    public boolean hasCraftingRemainingItem(ItemStack stack) { return false; }\n}\n"
        hold(withOverload)
    }

    @Test
    fun wrongShapeInSecondLeafHoldsBothOriginalHooks() {
        val other = emptyAware.replace("public final class EmptyAwareVial", "public class EmptyAwareVial")
        val peer = put(emptyAwarePath, other)
        val main = put(taggedPath, tagged)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.acceptedMatches)
        assertEquals(listOf(emptyAwarePath, taggedPath).map(::refusal), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(tagged, Files.readString(main))
        assertEquals(other, Files.readString(peer))
    }

    @Test
    fun aForeignSameNamedMethodWithoutStockStackImportIsNotACandidate() {
        val f = put("src/main/java/apiary/items/ForeignItem.java",
            "package apiary.items;\nfinal class ForeignItem { int getContainerItem(String id) { return 0; } }\n")
        val bytes = Files.readAllBytes(f)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, p.apply(root))
        kotlin.test.assertContentEquals(bytes, Files.readAllBytes(f))
    }

    @Test
    fun selectorIsExclusiveToTheOrdinaryTargetedRoute() {
        assertNotNull(ForgeCraftingRemainderOverrides.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeCraftingRemainderOverrides.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeCraftingRemainderOverrides.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun positive(sources: Map<String, String>, count: Int) {
        val files = sources.mapKeys { (name, text) -> put(name, text) }
        val p = pass()
        val a = p.analyze(root)
        assertEquals(count, a.changes.size)
        assertEquals(List(count) { rule }, a.acceptedMatches)
        assertEquals(emptyList(), a.skipped)
        files.forEach { (file, text) -> assertEquals(text, Files.readString(file)) }
        assertEquals(a, p.apply(root))
        files.forEach { (file, text) -> assertEquals(after(text), Files.readString(file)) }
    }

    private fun after(text: String) = text.replace("hasContainerItem", "hasCraftingRemainingItem")
        .replace("getContainerItem", "getCraftingRemainingItem")

    private fun refusal(path: String) = "$path: unproved direct crafting remainder override cohort; declarations left unchanged"

    private fun hold(text: String) {
        val f = put(taggedPath, text)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(emptyList(), a.acceptedMatches)
        assertEquals(listOf(refusal(taggedPath)), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(text, Files.readString(f))
    }

    private fun pass() = assertNotNull(ForgeCraftingRemainderOverrides.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
