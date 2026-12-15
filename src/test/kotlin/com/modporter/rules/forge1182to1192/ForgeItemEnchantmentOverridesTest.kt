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

class ForgeItemEnchantmentOverridesTest {
    @TempDir
    lateinit var root: Path

    private val file = "src/main/java/orchard/TuningCompass.java"
    private val original = """
        package orchard;

        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;

        public final class TuningCompass extends Item {
            public TuningCompass(Item.Properties properties) {
                super(properties);
            }

            @Override
            public int getEnchantmentValue() {
                return 4;
            }

            @Override
            public int getItemEnchantability(ItemStack stack) {
                return stack.getCount() == 1 ? getEnchantmentValue() + 8 : getEnchantmentValue();
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryKeepsTheStackArgumentAndBothExistingFallbackCalls() {
        val p = put(file, original)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(1, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(original, Files.readString(p))
        val b = MigrationEngine.run(root, context(), options, dryRun = false)
        assertEquals(listOf(1, 0, 0), listOf(b.totalChanges, b.totalSkipped, b.totalErrors))
        assertEquals(after(original), Files.readString(p))
    }

    @Test
    fun directSubclassCanKeepItsInheritedZeroArgumentFallback() {
        val before = """
            package orchard;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public final class MeadowCompass extends Item {
                public MeadowCompass(Item.Properties properties) { super(properties); }
                @java.lang.Override
                public int getItemEnchantability(final ItemStack supplied) {
                    return super.getEnchantmentValue() + supplied.getCount();
                }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/orchard/MeadowCompass.java", before)
        val pass = configured()
        val a = pass.analyze(root)
        assertEquals(1, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(before, Files.readString(f))
        assertEquals(a.changes, pass.apply(root).changes)
        assertEquals(before.replace("getItemEnchantability(", "getEnchantmentValue("), Files.readString(f))
    }

    @Test
    fun keepsAMatchingAuthoredTargetOverload() = hold(original.dropLast(2) + """
        |    public int getEnchantmentValue(ItemStack stack) { return 23; }
        |}
        |""".trimMargin())

    @Test
    fun keepsASeparateDirectUseOfTheExistingDeclaration() = withConsumer(
        "public static int observe(TuningCompass item, ItemStack stack) { return item.getItemEnchantability(stack); }"
    )

    @Test
    fun keepsASeparateOldMethodReference() = withConsumer(
        "public static java.util.function.ToIntFunction<ItemStack> observe(TuningCompass item) { return item::getItemEnchantability; }"
    )

    @Test
    fun keepsAnUnprovedReferenceToTheOverloadedTarget() = withConsumer(
        "public static java.util.function.IntSupplier observe(TuningCompass item) { return item::getEnchantmentValue; }"
    )

    @Test
    fun doesNotAssumeTheAuthoredAncestorContract() {
        val peer = """
            package orchard;
            import net.minecraft.world.item.Item;
            public class CompassItem extends Item {
                public CompassItem(Item.Properties properties) { super(properties); }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/orchard/CompassItem.java", peer)
        hold(original.replace("extends Item {", "extends CompassItem {"))
        assertEquals(peer, Files.readString(f))
    }

    @Test
    fun refusesAnAuthoredExactStockParameterType() {
        val authored = "package net.minecraft.world.item;\npublic final class ItemStack { public int getCount() { return 1; } }\n"
        val f = put("src/generated/java/net/minecraft/world/item/ItemStack.java", authored)
        hold(original)
        assertEquals(authored, Files.readString(f))
    }

    @Test
    fun keepsAnOpenItemSubtypeFamily() = hold(original.replace("public final class", "public class"))

    @Test
    fun ordinarySelectorDoesNotRunForClaimedOrSideRoutes() {
        assertNotNull(ForgeItemEnchantmentOverrides.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeItemEnchantmentOverrides.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeItemEnchantmentOverrides.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun after(before: String): String =
        before.replace("getItemEnchantability(ItemStack stack)", "getEnchantmentValue(ItemStack stack)")

    private fun withConsumer(method: String) {
        val value = """
            package orchard;
            import net.minecraft.world.item.ItemStack;
            public final class PlayerBook {
                $method
            }
        """.trimIndent() + "\n"
        val peer = put("src/main/java/orchard/PlayerBook.java", value)
        hold(original)
        assertEquals(value, Files.readString(peer))
    }

    private fun configured() = assertNotNull(ForgeItemEnchantmentOverrides.select(context(), ForwardOutput(), claimed = false))

    private fun hold(before: String) {
        val f = put(file, before)
        val p = configured()
        val a = p.analyze(root)
        val b = p.apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$file: unproved native item enchantment override; declaration left unchanged"), a.skipped)
        assertEquals(a.changes, b.changes)
        assertEquals(a.skipped, b.skipped)
        assertEquals(a.errors, b.errors)
        assertEquals(before, Files.readString(f))
    }

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
