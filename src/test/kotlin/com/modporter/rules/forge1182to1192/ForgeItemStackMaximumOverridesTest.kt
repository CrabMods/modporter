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

class ForgeItemStackMaximumOverridesTest {
    @TempDir
    lateinit var root: Path

    private val vialPath = "src/main/java/orchard/storage/OrchardVials.java"
    private val cratePath = "src/main/java/orchard/storage/OrchardCrate.java"
    private val manualPath = "src/main/java/orchard/storage/StoredLimits.java"
    private val vials = """
        package orchard.storage;

        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;

        public final class OrchardVials extends Item {
            public OrchardVials(Item.Properties properties) { super(properties); }

            @Override
            public int getItemStackLimit(ItemStack stack) {
                return stack.hasTag() ? 1 : super.getItemStackLimit(stack);
            }

            public static int readInventoryLimit(ItemStack sample) {
                return sample.getMaxStackSize();
            }
        }
    """.trimIndent() + "\n"
    private val crate = """
        package orchard.storage;

        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;

        public final class OrchardCrate extends Item {
            public OrchardCrate(Item.Properties properties) { super(properties); }

            @Override
            public int getItemStackLimit(ItemStack value) {
                return value.hasTag() ? 8 : 16;
            }
        }
    """.trimIndent() + "\n"
    private val manual = """
        package orchard.storage;

        import java.util.function.ToIntFunction;
        import net.minecraft.world.item.ItemStack;

        final class StoredLimits {
            static ToIntFunction<ItemStack> legacyReader(OrchardVials item) {
                return item::getItemStackLimit;
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryNamesTheTwoOverridesAndOnlyTheExistingDirectSuperCall() {
        val v = put(vialPath, vials)
        val c = put(cratePath, crate)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(3, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(vials, Files.readString(v))
        assertEquals(crate, Files.readString(c))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(3, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(vials), Files.readString(v))
        assertEquals(after(crate), Files.readString(c))
    }

    @Test
    fun noSuperCallNeedsOnlyTheSingleNativeDeclarationRename() {
        val c = put(cratePath, crate)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(1, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(crate, Files.readString(c))
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(crate), Files.readString(c))
    }

    @Test
    fun existingZeroArgumentSuperclassFallbackIsADifferentOverload() {
        val source = vials.replace("super.getItemStackLimit(stack)", "super.getMaxStackSize()")
        val p = pass()
        val f = put(vialPath, source)
        assertEquals(1, p.apply(root).changes.size)
        assertEquals(after(source), Files.readString(f))
    }

    @Test
    fun twoProvedDirectSuperCallsStayInTheirOriginalEvaluationSites() {
        val source = vials.replace("return stack.hasTag() ? 1 : super.getItemStackLimit(stack);",
            "return stack.hasTag() ? super.getItemStackLimit(stack) - 1 : super.getItemStackLimit(stack);")
        val p = pass()
        val f = put(vialPath, source)
        val a = p.analyze(root)
        assertEquals(3, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(source, Files.readString(f))
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(source), Files.readString(f))
    }

    @Test
    fun aNonFinalCohortMemberKeepsBothSourceFilesTogether() {
        val open = crate.replace("public final class", "public class")
        val f = put(cratePath, open)
        val v = put(vialPath, vials)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(listOf(reason(cratePath), reason(vialPath)), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(open, Files.readString(f))
        assertEquals(vials, Files.readString(v))
    }

    @Test
    fun leavesAnExistingMethodReferenceInASeparateSourceUnit() {
        val m = put(manualPath, manual)
        hold(vialPath, vials)
        assertEquals(manual, Files.readString(m))
    }

    @Test
    fun leavesAnExistingManualCallInASeparateSourceUnit() {
        val source = """
            package orchard.storage;
            import net.minecraft.world.item.ItemStack;
            final class StoredLimits {
                static int choose(OrchardVials item, ItemStack input) {
                    return item.getItemStackLimit(input);
                }
            }
        """.trimIndent() + "\n"
        val m = put(manualPath, source)
        hold(vialPath, vials)
        assertEquals(source, Files.readString(m))
    }

    @Test
    fun aSuperCallWithComputedArgumentIsNotAnExactForwardingSite() =
        hold(vialPath, vials.replace("super.getItemStackLimit(stack)", "super.getItemStackLimit(stack.copy())"))

    @Test
    fun leavesAVirtualThisCallWithoutInferringItsDispatch() =
        hold(vialPath, vials.replace("super.getItemStackLimit(stack)", "this.getItemStackLimit(stack)"))

    @Test
    fun leavesAnExistingDeferredSuperCallWithoutMovingItsBinding() =
        hold(vialPath, vials.replace("return stack.hasTag() ? 1 : super.getItemStackLimit(stack);",
            "java.util.function.IntSupplier read = () -> super.getItemStackLimit(stack);\n        return read.getAsInt();"))

    @Test
    fun existingModernSignatureWouldCompeteWithTheRenamedOverride() =
        hold(cratePath, crate.replace("    @Override",
            "    public int getMaxStackSize(ItemStack value) { return 4; }\n\n    @Override"))

    @Test
    fun authoredItemOwnerInGeneratedJavaHoldsTheCandidate() {
        val own = "package net.minecraft.world.item;\npublic class Item {}\n"
        val f = put("src/generated/java/net/minecraft/world/item/Item.java", own)
        hold(cratePath, crate)
        assertEquals(own, Files.readString(f))
    }

    @Test
    fun sameSimpleNameFromAnUnrelatedPackageIsNotAStockCandidate() {
        val unrelated = crate.replace("net.minecraft.world.item", "orchard.foreign")
        val f = put(cratePath, unrelated)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(unrelated, Files.readString(f))
    }

    @Test
    fun selectorLeavesTheReviewedBridgeAndEarlierSourceReleaseAlone() {
        assertNotNull(ForgeItemStackMaximumOverrides.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeItemStackMaximumOverrides.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeItemStackMaximumOverrides.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun after(source: String) = source.replace("getItemStackLimit", "getMaxStackSize")
    private fun reason(path: String) = "$path: unproved direct item stack-limit cohort; declarations left unchanged"

    private fun hold(path: String, source: String) {
        val f = put(path, source)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf(reason(path)), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(source, Files.readString(f))
    }

    private fun pass() = assertNotNull(ForgeItemStackMaximumOverrides.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
