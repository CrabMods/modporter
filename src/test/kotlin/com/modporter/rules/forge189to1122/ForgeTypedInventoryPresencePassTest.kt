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

class ForgeTypedInventoryPresencePassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private val profile = ForgeTypedInventoryPresence.profile
    private val temporary = "modporter\$slotPresence"
    private val marker = "net.minecraft.item.ItemStack.EMPTY"

    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_SLOT_PRESENCE_INPUTS")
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
    private val simple = predicate("return inv.getStackInSlot(i) == null;")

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

    @Test fun explicitOnlyWithoutRuntime() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        assertEquals(setOf(profile), rule().registeredRuleIds)
        assertFailsWith<IllegalArgumentException> {
            provider.create(context, options().copy(validatedRouteRuleInputProfile = ForgeTypedInventoryProjection.signedProfile))
        }
        // Both direct profiles are runtime-free. The selector is checked against the
        // manifest's first row by the pass, not when a caller manually constructs options.
        val (root, path) = file("mismatch", simple)
        val stale = options().copy(validatedRouteRuleInputProfile = ForgeTypedInventoryProjection.plainProfile)
        for (write in listOf(false, true)) {
            val pass = provider.create(context, stale).single()
            val result = if (write) pass.apply(root) else pass.analyze(root)
            assertTrue(result.errors.any { "Expected the typed profile" in it }, result.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertEquals(simple, Files.readString(path))
        }
    }

    @Test fun nullableAndSingletonAreAbsentButSignedStacksAreNot() {
        val target = projected("plain", simple, 1)
        assertTrue("return (($temporary = inv.getStackInSlot(i)) == null || $temporary == $marker);" in target)
        assertFalse("LegacyStackCount" in target)
        assertEquals(1, target.split("getStackInSlot(").size - 1)
    }

    @Test fun reversedNullAndRepeatedCallsKeepTheirExactShortCircuitPositions() {
        val body = "return gate && null /*test*/ != inv.getStackInSlot(i++) || !gate && inv.getStackInSlot(++i)==null;"
        val target = projected("order", predicate(body).replace("\n", "\r\n"), 2)
        assertTrue("gate && (null /*test*/ != ($temporary = inv.getStackInSlot(i++)) && $temporary != $marker)" in target)
        assertTrue("|| !gate && (($temporary = inv.getStackInSlot(++i))==null || $temporary == $marker)" in target)
        assertEquals(1, target.split("net.minecraft.item.ItemStack $temporary;").size - 1)
        assertFalse('\n' in target.replace("\r\n", ""))
    }

    @Test fun inheritedInventoryDispatchAndLoopScopeArePreserved() {
        val body = prefix.replace("class Store {", "class Store extends net.minecraft.inventory.InventoryBasic {") +
            """
              Store() { super("sample", false, 8); }
              int mask() {
                int mask = 0;
                for (int i = 0; i < getSizeInventory(); ++i)
                  if (getStackInSlot(i) != null) mask |= 1 << i;
                return mask;
              }
            }
            """.trimIndent()
        val target = projected("loop", body, 1)
        assertTrue("if ((($temporary = getStackInSlot(i)) != null && $temporary != $marker))" in target)
    }

    @Test fun methodLocalCaptureIsNotSharedOrHoistedPastShortCircuit() {
        val body = prefix + """
              abstract IInventory next();
              boolean left(int i) { return i > 0 && next().getStackInSlot(i++) != null; }
              boolean right(int i) { return !(next().getStackInSlot(i) == null); }
            }
        """.trimIndent()
        val target = projected("separate", body.replace("class Store {", "abstract class Store {"), 2)
        assertEquals(2, target.split("net.minecraft.item.ItemStack $temporary;").size - 1)
        assertEquals(2, target.split("next().getStackInSlot").size - 1)
        assertTrue("i > 0 && (($temporary = next()" in target)
    }

    @Test fun unprovenProducerOrEscapingInventoryValueHoldsWholeTree() {
        held("fake", prefix + "  Object getStackInSlot(int i) {return null;}\n" +
            "  boolean test() {return getStackInSlot(0) == null;}\n}")
        held("alias", predicate("ItemStack s = inv.getStackInSlot(i); return s == null;"))
        held("peer", predicate("inv.setInventorySlotContents(i, null); return inv.getStackInSlot(i) == null;"))
        held("ref", predicate("java.util.function.IntFunction<ItemStack> f = inv::getStackInSlot; return f.apply(i)==null;"))
        held("write", predicate("return (inv.getStackInSlot(i).stackSize = 0) == 1;"))
    }

    @Test fun collisionsAndChangedCanonicalMarkersDoNotPartiallyApply() {
        held("collision", predicate("Object $temporary = null; return inv.getStackInSlot(i)==null;"))
        held("lambda", predicate("java.util.function.BooleanSupplier f = () -> inv.getStackInSlot(i)==null; return f.getAsBoolean();"))
        held("box", simple.replace("boolean test", "Boolean test"))
        held("result", predicate("boolean b = inv.getStackInSlot(i)==null; return b;"))
        val target = projected("control", simple, 1)
        held("badMarker", target.replace(marker, "null"))
        held("badJoin", target.replace(" || ", " && "))
    }
}
