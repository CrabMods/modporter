package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedInventoryIngressPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedInventoryIngress.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_INVENTORY_SETTER_INPUTS")
        val catalog = System.getenv("MODPORTER_FORGE189_STACK_COUNT_CATALOG")
        assumeTrue(!manifest.isNullOrBlank() && !catalog.isNullOrBlank())
        return PipelineOptions(portCandidates = PortCandidateCatalog.load(Path.of(requireNotNull(catalog))),
            routeRuleInputs = Path.of(requireNotNull(manifest)), validatedRouteRuleInputProfile = profile)
    }
    private fun rule(options: PipelineOptions = options()) = provider.create(context, options).single()
    private val base = """
        package sample;
        import net.minecraft.item.ItemStack;
        import net.minecraft.inventory.IInventory;
        abstract class Bin implements IInventory {
            ItemStack[] inventory;
            int choose(int k) { return k; }
            long choose(long k) { return k + 1; }
            public void setInventorySlotContents(int slot, ItemStack s) {
                inventory[slot] = s;
                if (s != null && s.stackSize > getInventoryStackLimit()) {
                    s.stackSize = getInventoryStackLimit();
                }
                markDirty();
            }
        }
    """.trimIndent() + "\n"
    private fun sources(name: String, body: String): Pair<Path, Path> {
        val root = temp.resolve(name)
        val dir = Files.createDirectories(root.resolve("src/main/java/sample"))
        Files.writeString(dir.resolve("Other.java"), base.replace("class Bin ", "class Other "))
        return root to Files.writeString(dir.resolve("Bin.java"), body)
    }
    private fun refused(name: String, body: String, inputs: PipelineOptions = options()) {
        val (root, file) = sources(name, body)
        val sibling = file.resolveSibling("Other.java")
        val untouched = Files.readString(sibling)
        val report = rule(inputs).apply(root)
        assertTrue(report.acceptedMatches.isEmpty() && report.changes.isEmpty() &&
            (report.errors.isNotEmpty() || report.refusals.isNotEmpty()), "$name: $report")
        assertEquals(body, Files.readString(file))
        assertEquals(untouched, Files.readString(sibling))
    }

    @Test fun realSelectorIsNotTheReadOnlyPass() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        assertFailsWith<IllegalArgumentException> {
            provider.create(context, PipelineOptions(routeRuleInputs = temp, validatedRouteRuleInputProfile = profile))
        }
        assertEquals(setOf(profile), rule().registeredRuleIds)
        refused("reads", base, options().copy(validatedRouteRuleInputProfile = ForgeTypedStackCountPass.profile))
    }

    @Test fun preservesBothVirtualCallsAndNullStorage() {
        val original = base.replace("\n", "\r\n")
        val (root, file) = sources("entry", original)
        val analyze = rule().analyze(root)
        assertEquals(6, analyze.acceptedMatches.size, analyze.toString())
        assertEquals(original, Files.readString(file))
        val report = rule().apply(root)
        assertEquals(6, report.acceptedMatches.size, report.toString())
        val target = Files.readString(file)
        assertTrue("s != null && s == net.minecraft.item.ItemStack.EMPTY) s = null;" in target)
        assertTrue(target.indexOf("s = null;") < target.indexOf("inventory[slot] = s;"))
        assertTrue("s.setCount((getInventoryStackLimit()));" in target)
        assertFalse(".isEmpty()" in target || ".getCount()" in target || ".stackSize" in target)
        assertEquals(2, target.split("getInventoryStackLimit()").size - 1)
        assertEquals(original.count { it == '\r' }, target.count { it == '\r' })
        val again = rule().apply(root)
        assertTrue(again.changes.isEmpty() && again.errors.isEmpty() && again.refusals.isEmpty(), again.toString())
        assertEquals(target, Files.readString(file))
    }

    @Test fun capturesBeforeCompoundRhsAndPreservesTheIntOverload() {
        val body = base.replace("s.stackSize = getInventoryStackLimit();", """
            s.stackSize += choose(getInventoryStackLimit());
            s.stackSize -= choose(s.stackSize);
            s.stackSize++;
            s.stackSize--;
        """.trimIndent())
        val (root, file) = sources("reentrant", body)
        val result = rule().apply(root)
        assertEquals(10, result.acceptedMatches.size, result.toString())
        val target = Files.readString(file)
        val capture = ForgeTypedStackCountPass.helper + ".read(\"" + ForgeTypedStackCountPass.abi + "\", s)"
        assertTrue("s.setCount($capture + (choose(getInventoryStackLimit())))" in target)
        assertTrue("s.setCount($capture - (choose($capture)))" in target)
        assertTrue("s.grow(1);" in target && "s.shrink(1);" in target)
        val again = rule().apply(root)
        assertTrue(again.changes.isEmpty() && again.errors.isEmpty() && again.refusals.isEmpty(), again.toString())
    }

    @Test fun refusesUnprovenOwnerStorageAndReceiverAcrossTheBatch() {
        refused("foreign", base.replace(" implements IInventory", "")
            .replace("ItemStack[] inventory;", "abstract void markDirty(); abstract int getInventoryStackLimit(); ItemStack[] inventory;"))
        refused("wrongSlot", base.replace("inventory[slot]", "inventory[slot+1]"))
        refused("finalArg", base.replace("int slot, ItemStack", "int slot, final ItemStack"))
        refused("sharedArray", base.replace("ItemStack[] inventory;", "static ItemStack[] inventory;"))
        refused("alias", base.replace("markDirty();", "ItemStack t = s; markDirty();"))
        refused("overwrite", base.replace("markDirty();", "s = null; markDirty();"))
        refused("escape", base.replace("markDirty();", "System.out.println(s); markDirty();"))
        refused("foreignWrite", base.replace("s.stackSize =", "inventory[slot].stackSize ="))
    }

    @Test fun holdsWrongControlConsumedUpdatesAndChangedPromotion() {
        refused("absentGuard", base.replace("s != null && ", ""))
        refused("wrongGuard", base.replace("s != null &&", "s != null ||"))
        refused("badWidth", base.replace("= getInventoryStackLimit();", "+= 1L;"))
        refused("effect", base.replace("s.stackSize = getInventoryStackLimit();", "int n = s.stackSize--;"))
        refused("newStack", base.replace("s.stackSize = getInventoryStackLimit();", "s.copy().stackSize++;"))
        refused("front", base.replace("s.stackSize = getInventoryStackLimit();", "++s.stackSize;"))
        refused("comment", base.replace("s.stackSize = ", "s.stackSize /*note*/ = "))
        refused("branch", base.replace("s.stackSize =", "s.stackSize *="))
    }

    @Test fun nullableStorageCannotFlowIntoASecondInventoryOrAdapter() {
        val second = base.replace("ItemStack[] inventory;", """
            ItemStack[] inventory;
            IInventory next;
            ItemStack stored(int i) { return inventory[i]; }
            void accept(Object o) {}
        """.trimIndent())
        refused("indirect", second.replace("void accept(Object o) {}",
            "public void markDirty() { next.setInventorySlotContents(0, inventory[0]); }"))
        refused("indirectNative", second.replace("IInventory next;",
            "net.minecraft.inventory.InventoryBasic next;").replace("void accept(Object o) {}",
            "public void markDirty() { next.setInventorySlotContents(0, stored(0)); }"))
        for ((i, extra) in listOf(
            "next.setInventorySlotContents(slot, inventory[slot]);",
            "next.setInventorySlotContents(slot, stored(slot));",
            "next.setInventorySlotContents(slot, null);",
            "ItemStack[] second = this.inventory;",
            "ItemStack local = inventory[slot];",
            "ItemStack local = stored(slot);",
            "accept(null);",
            "java.util.function.IntFunction<ItemStack> f = this::stored;"
        ).withIndex()) {
            refused("second$i", second.replace("markDirty();", "$extra markDirty();"))
        }
    }
}
