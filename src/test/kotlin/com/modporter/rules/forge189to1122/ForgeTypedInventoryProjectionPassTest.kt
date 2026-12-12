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

class ForgeTypedInventoryProjectionPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val plain = ForgeTypedInventoryProjection.plainProfile
    private val signed = ForgeTypedInventoryProjection.signedProfile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(profile: String): PipelineOptions {
        val manifest = System.getenv(if (profile == signed) "MODPORTER_FORGE189_SLOTS_SIGNED_INPUTS"
            else "MODPORTER_FORGE189_SLOTS_PLAIN_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        val selected = PipelineOptions(routeRuleInputs = Path.of(requireNotNull(manifest)),
            validatedRouteRuleInputProfile = profile)
        if (profile == plain) return selected
        val catalog = System.getenv("MODPORTER_FORGE189_STACK_COUNT_CATALOG")
        assumeTrue(!catalog.isNullOrBlank())
        return selected.copy(portCandidates = PortCandidateCatalog.load(Path.of(requireNotNull(catalog))))
    }

    private fun rule(profile: String) = provider.create(context, options(profile)).single()
    private val prefix = """
        package sample;
        import net.minecraft.item.ItemStack;
        import net.minecraft.inventory.IInventory;
        abstract class Store implements IInventory {
    """.trimIndent() + "\n"
    private val scalar = prefix + """
          private volatile ItemStack selected;
          public ItemStack getStackInSlot(int n) {
            if (n == 0) { return selected; } else { return null; }
          }
          public void setInventorySlotContents(int n, final ItemStack s) {
            if (n < 1) { selected = s; }
          }
        }
    """.trimIndent() + "\n"
    private val getter = prefix + """
          protected ItemStack[] stacks;
          public ItemStack getStackInSlot(int slot) { return stacks[slot]; }
    """.trimIndent() + "\n"
    private val take = """
          public ItemStack removeStackFromSlot(int slot) {
            ItemStack previous = getStackInSlot(slot);
            setInventorySlotContents(slot, null);
            return previous;
          }
    """.trimIndent() + "\n"
    private val simple = getter + take + """
          public void setInventorySlotContents(int i, ItemStack s) { stacks[i] = s; markDirty(); }
        }
    """.trimIndent() + "\n"
    private val bounded = getter + take + """
          public void setInventorySlotContents(int i, ItemStack s) {
            stacks[i] = s;
            if (s != null && s.stackSize > getInventoryStackLimit()) {
              s.stackSize = getInventoryStackLimit();
            }
            markDirty();
          }
        }
    """.trimIndent() + "\n"

    private fun file(label: String, body: String): Pair<Path, Path> {
        val root = temp.resolve(label)
        val dir = Files.createDirectories(root.resolve("src/main/java/sample"))
        return root to Files.writeString(dir.resolve("Store.java"), body)
    }

    private fun projected(label: String, text: String, profile: String, changes: Int): String {
        val (root, path) = file(label, text)
        val plan = rule(profile).analyze(root)
        assertEquals(changes, plan.acceptedMatches.size, plan.toString())
        assertEquals(text, Files.readString(path))
        val result = rule(profile).apply(root)
        assertEquals(changes, result.acceptedMatches.size, result.toString())
        val target = Files.readString(path)
        assertFalse("isEmpty(" in target || "getCount(" in target)
        val repeat = rule(profile).apply(root)
        assertTrue(repeat.refusals.isEmpty() && repeat.changes.isEmpty() && repeat.errors.isEmpty(), repeat.toString())
        assertEquals(target, Files.readString(path))
        return target
    }

    private fun held(label: String, text: String, profile: String = plain) {
        val (root, path) = file(label, text)
        val legal = (if (profile == plain) simple else bounded).replace("class Store ", "class Other ")
        val sibling = Files.writeString(path.resolveSibling("Other.java"), legal)
        val r = rule(profile).apply(root)
        assertTrue(r.acceptedMatches.isEmpty() && r.changes.isEmpty() &&
            (r.refusals.isNotEmpty() || r.errors.isNotEmpty()), "$label: $r")
        assertEquals(text, Files.readString(path))
        assertEquals(legal, Files.readString(sibling))
    }

    @Test fun twoExplicitProfilesNeverInstallAnUnneededRuntime() {
        val defaults = provider.create(context, PipelineOptions())
        for (profile in listOf(plain, signed)) {
            assertTrue(profile in provider.routeRuleInputProfiles)
            assertTrue(defaults.none { profile in it.registeredRuleIds })
            assertEquals(setOf(profile), rule(profile).registeredRuleIds)
        }
        assertFailsWith<IllegalArgumentException> {
            provider.create(context, options(plain).copy(validatedRouteRuleInputProfile = signed))
        }
        assertFailsWith<IllegalArgumentException> {
            provider.create(context, options(signed).copy(validatedRouteRuleInputProfile = plain))
        }
    }

    @Test fun scalarRangeGuardsStayAsymmetricAndVolatileReadOccursOnce() {
        val target = projected("scalar", scalar.replace("\n", "\r\n"), plain, 3)
        assertTrue("if (n == 0)" in target && "if (n < 1)" in target)
        assertTrue("return net.minecraft.item.ItemStack.EMPTY;" in target)
        assertTrue("selected = s != null && s == net.minecraft.item.ItemStack.EMPTY ? null : s;" in target)
        assertEquals(1, target.split("= selected;").size - 1)
        assertFalse("LegacyStackCount" in target || '\n' in target.replace("\r\n", ""))
    }

    @Test fun readThenClearDoesNotBypassDispatchOrReevaluateARead() {
        val target = projected("simple", simple, plain, 4)
        assertTrue("ItemStack previous = getStackInSlot(slot);" in target)
        assertTrue("setInventorySlotContents(slot, net.minecraft.item.ItemStack.EMPTY);" in target)
        assertEquals(1, target.split("= stacks[slot];").size - 1)
        assertTrue("return previous == null ? net.minecraft.item.ItemStack.EMPTY : previous;" in target)
        assertTrue("markDirty();" in target)
        projected("abstract", getter + "}\n", plain, 1)
    }

    @Test fun signedSetterStaysPairedAndUsesItsExistingRawContract() {
        val target = projected("combined", bounded, signed, 6)
        assertTrue("LegacyStackCount.read(" in target && "s.setCount((getInventoryStackLimit()));" in target)
        assertEquals(2, target.split("getInventoryStackLimit()").size - 1)
        held("differentProfile", bounded)
        held("missingSignedWriter", getter + "}\n", signed)
        held("wrongSetter", simple, signed)
    }

    @Test fun storageOwnerSlotAndRemovalOrderAreProvedAsOneTransaction() {
        held("mismatch", simple.replace("ItemStack[] stacks;", "ItemStack[] stacks, second;")
            .replace("stacks[i] = s", "second[i] = s"))
        held("static", simple.replace("protected ItemStack[]", "static ItemStack[]"))
        held("otherIndex", simple.replace("stacks[slot]", "stacks[slot++]"))
        held("wrongClear", simple.replace("Contents(slot, null)", "Contents(0, null)"))
        held("wrongReturn", simple.replace("return previous;", "return stacks[slot];"))
        held("callback", simple.replace("return previous;", "markDirty(); return previous;"))
        held("comment", simple.replace("return stacks", "return /*preserve*/ stacks"))
        held("branch", scalar.replace("n == 0", "n++ == 0"))
        held("differentFallback", scalar.replace("return null;", "return selected;"))
        held("missingPair", getter + take + "}\n")
    }

    @Test fun inheritedForwardersAndReferenceConsumersAreNotSilentlyMigrated() {
        for ((index, call) in listOf(
            "return getStackInSlot(n) != null;",
            "return x.getStackInSlot(n) == null;",
            "return x.removeStackFromSlot(n) == null;",
            "x.setInventorySlotContents(n, null); return false;",
            "java.util.function.IntFunction<ItemStack> f = x::getStackInSlot; return false;"
        ).withIndex()) held("consumer$index", simple.replace("protected ItemStack[] stacks;",
            "protected ItemStack[] stacks; boolean present(IInventory x, int n) { $call }"))
        held("occupiedName", scalar.replace("selected", "modporter\$slotValue"))
        held("shadow", simple.replace("protected ItemStack[] stacks;", "int net; protected ItemStack[] stacks;"))
    }
}
