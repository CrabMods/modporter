package com.modporter.rules.forge189to1122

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

class ForgeTypedSlotSnapshotPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private val profile = ForgeTypedInventoryPresence.snapshots
    private val temporary = "modporter\$slotPresence"
    private val marker = "net.minecraft.item.ItemStack.EMPTY"

    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_SLOT_SNAPSHOT_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return PipelineOptions(routeRuleInputs = Path.of(requireNotNull(manifest)),
            validatedRouteRuleInputProfile = profile)
    }
    private fun rule() = provider.create(context, options()).single()
    private val prefix = """
        package sample;
        import net.minecraft.item.ItemStack;
        import net.minecraft.inventory.IInventory;
        class Store {
    """.trimIndent() + "\n"
    private fun predicate(body: String) = prefix +
        "  boolean test(IInventory inv, int i, boolean gate) { $body }\n}\n"
    private val simple = predicate("ItemStack stack = inv.getStackInSlot(i); if (stack == null) return true; return false;")

    private fun file(label: String, body: String): Pair<Path, Path> {
        val root = temp.resolve(label)
        val dir = Files.createDirectories(root.resolve("src/main/java/sample"))
        return root to Files.writeString(dir.resolve("Store.java"), body)
    }

    private fun projected(label: String, text: String, changes: Int): String {
        val (root, path) = file(label, text)
        val plan = rule().analyze(root)
        assertEquals(changes, plan.acceptedMatches.size, plan.toString())
        assertEquals(text, Files.readString(path))
        val result = rule().apply(root)
        assertEquals(changes, result.acceptedMatches.size, result.toString())
        val target = Files.readString(path)
        assertFalse("isEmpty(" in target || "getCount(" in target)
        val repeat = rule().apply(root)
        assertTrue(repeat.refusals.isEmpty() && repeat.changes.isEmpty() && repeat.errors.isEmpty(), repeat.toString())
        assertEquals(target, Files.readString(path))
        return target
    }

    private fun held(label: String, text: String) {
        val (root, path) = file(label, text)
        val legal = simple.replace("class Store ", "class Other ")
        val sibling = Files.writeString(path.resolveSibling("Other.java"), legal)
        val r = rule().apply(root)
        assertTrue(r.acceptedMatches.isEmpty() && r.changes.isEmpty() &&
            (r.refusals.isNotEmpty() || r.errors.isNotEmpty()), "$label: $r")
        assertEquals(text, Files.readString(path))
        assertEquals(legal, Files.readString(sibling))
    }

    @Test fun newSelectorIsIndependentAndExplicit() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        assertEquals(setOf(profile), rule().registeredRuleIds)
        val (root, path) = file("mismatched", simple)
        val direct = provider.create(context, options().copy(
            validatedRouteRuleInputProfile = ForgeTypedInventoryPresence.profile)).single()
        assertTrue(direct.analyze(root).errors.isNotEmpty())
        assertTrue(direct.apply(root).errors.isNotEmpty())
        assertEquals(simple, Files.readString(path))
    }

    @Test fun identityAndOrderSurviveAReversedGuardAndFinalReceiver() {
        val source = prefix.replace("class Store", "abstract class Store") + """
              abstract IInventory next();
              abstract int index();
              abstract void take(Object value);
              abstract void take(ItemStack value);
              void run(boolean ready) {
                if (!ready) return;
                final ItemStack item = next().getStackInSlot(index());
                if (null != item) take(item);
              }
            }
        """.trimIndent()
        val target = projected("final", source, 1)
        assertTrue("final ItemStack item = (($temporary = next().getStackInSlot(index())) == null || " +
            "$temporary == $marker ? null : $temporary);" in target)
        assertTrue("if (null != item) take(item);" in target)
        assertEquals(1, target.split("next().getStackInSlot(index())").size - 1)
        assertTrue(target.indexOf("if (!ready) return;") < target.indexOf("$temporary = next()"))
    }

    @Test fun snapshotFollowsItsOwnGuardAndSurvivesLaterReads() {
        val text = prefix + """
              ItemStack test(IInventory inv, int i) {
                ItemStack item = inv.getStackInSlot(i++);
                if (item == null) return null;
                ItemStack other = inv.getStackInSlot(i++);
                if (other != null) return item;
                if (inv.getStackInSlot(i) == null) return item;
                return other;
              }
            }
        """.trimIndent()
        val target = projected("mixed", text, 3)
        assertEquals(1, target.split("net.minecraft.item.ItemStack $temporary;").size - 1)
        assertEquals(2, target.split("? null : $temporary)").size - 1)
        assertEquals(2, target.split("getStackInSlot(i++)").size - 1)
        assertTrue("if (other != null) return item;" in target)
    }

    @Test fun immediateGuardDoesNotChangeWhenLocalEscapesIntoALambda() {
        val body = prefix + """
              java.util.function.Supplier<ItemStack> select(IInventory inv, int slot) {
                final ItemStack saved = inv.getStackInSlot(slot);
                if (saved == null) return () -> null;
                return () -> saved;
              }
            }
        """.trimIndent()
        val target = projected("capture", body, 1)
        assertTrue("return () -> saved;" in target)
        assertEquals(1, target.split("getStackInSlot(").size - 1)
    }

    @Test fun wrongGuardsAndAmbiguousLocalShapesHoldUnrelatedSiblings() {
        val start = "ItemStack saved = inv.getStackInSlot(i); "
        held("escape", predicate(start + "return saved == null;"))
        held("late", predicate(start + "i++; if (saved == null) return false; return true;"))
        held("compound", predicate(start + "if (saved != null && gate) return true; return false;"))
        held("other", predicate("ItemStack different = null; " + start +
            "if (different == null) return false; return true;"))
        held("boxed", predicate("Object saved = inv.getStackInSlot(i); if (saved == null) return false; return true;"))
        held("merged", predicate("ItemStack first = null, saved = inv.getStackInSlot(i); " +
            "if (saved == null) return false; return true;"))
        held("assigned", predicate("ItemStack saved; saved = inv.getStackInSlot(i); " +
            "if (saved == null) return false; return true;"))
    }

    @Test fun nonInventoryCallsAndNativeStackOperationsStayOutside() {
        held("peer", prefix + " ItemStack getStackInSlot(int i) { return null; }\n" +
            " void test() { ItemStack x = getStackInSlot(0); if (x == null) return; }\n}")
        held("native", predicate("ItemStack x = inv.getStackInSlot(i); " +
            "if (x == null) return false; return x.getItem() != null;"))
        held("setter", predicate("ItemStack x = inv.getStackInSlot(i); " +
            "if (x == null) return false; inv.setInventorySlotContents(i, x); return true;"))
    }

    @Test fun tamperingWithTheMarkerOrCapturedNameIsNotAnIdempotentTarget() {
        val target = projected("legal", simple, 1)
        held("marker", target.replace(marker, "null"))
        held("whenEmpty", target.replace("? null :", "? $temporary :"))
        held("whenPresent", target.replace(": $temporary)", ": null)"))
        held("collision", simple.replace("ItemStack stack =", "Object $temporary = null; ItemStack stack ="))
    }
}
