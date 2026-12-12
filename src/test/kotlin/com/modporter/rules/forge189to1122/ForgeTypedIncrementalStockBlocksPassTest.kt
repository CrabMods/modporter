package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedIncrementalStockBlocksPassTest {
    @TempDir lateinit var temp: Path
    private val profile = ForgeTypedPartialMathCohortPass.stockBlocksProfile
    private fun rule(): ForgeTypedPartialMathCohortPass {
        val manifest = System.getenv("MODPORTER_FORGE189_STOCK_COHORT_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return ForgeTypedPartialMathCohortPass(Path.of(requireNotNull(manifest)), stockBlocks = true)
    }
    private fun java(root: Path, name: String, text: String): Path {
        val dir = Files.createDirectories(root.resolve("src/main/java"))
        return Files.writeString(dir.resolve("$name.java"), text)
    }

    @Test fun explicitSelectionReplacesOnlyInheritedLexicalRules() {
        val route = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
            listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL)
        val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
            allowExperimental = true)
        val provider = Forge189ToForge1122RulePackProvider()
        assertTrue(profile in provider.routeRuleInputProfiles)
        fun select(name: String) = provider.create(context, PipelineOptions(
            routeRuleInputs = temp.resolve("manifest"), validatedRouteRuleInputProfile = name))
        val previous = select(ForgeTypedPartialMathCohortPass.armorIndexProfile)
        val selected = select(profile)
        assertEquals(setOf(profile), selected.first().registeredRuleIds)
        assertEquals(setOf(ForgeTypedPartialMathCohortPass.armorIndexProfile), previous.first().registeredRuleIds)
        assertEquals(previous.drop(1).map { it.javaClass }, selected.drop(1).map { it.javaClass })
        assertTrue(selected.any { it is ForgeWorldProviderDimensionPass })
        assertTrue(selected.none { it is ForgeMathHelperSignaturePass || it is ForgeBlocksStaticFieldPass ||
            it is ForgeItemsStaticFieldPass || it is ForgeEntityWorldFieldPass })
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
    }

    @Test fun twoCompilerCohortRelocatesOnlyBoundFieldsAndExactDoubleFloor() {
        val pass = rule()
        val root = Files.createDirectory(temp.resolve("tree"))
        val original = "import net.minecraft.init.Blocks;\r\nimport net.minecraft.util.MathHelper;\r\n" +
            "class A { boolean f(double x) { return MathHelper.floor_double(x) < 0 && B.get() == Blocks.log; } }\r\n"
        val a = java(root, "A", original)
        val b = java(root, "B", "class B { static Object get(){return net.minecraft.init.Blocks.air;} }")
        val c = java(root, "C", "class C { static class Blocks {static int log;} int read(){return Blocks.log;} }")
        val oldB = Files.readString(b)
        val oldC = Files.readString(c)
        val plan = pass.analyze(root)
        assertEquals(List(3) { profile }, plan.acceptedMatches)
        assertEquals(original, Files.readString(a))
        assertEquals(oldB, Files.readString(b))
        val result = pass.apply(root)
        assertEquals(2, result.changeCount, result.toString())
        assertEquals(List(3) { profile }, result.acceptedMatches)
        assertTrue(result.errors.isEmpty() && result.refusals.isEmpty() && result.fallbacks.isEmpty())
        assertEquals(original.replace("util.MathHelper", "util.math.MathHelper")
            .replace(".floor_double(", ".floor(").replace("Blocks.log", "Blocks.LOG"), Files.readString(a))
        assertEquals(oldB.replace("Blocks.air", "Blocks.AIR"), Files.readString(b))
        assertEquals(oldC, Files.readString(c))
        val again = pass.apply(root)
        assertTrue(again.errors.isEmpty() && again.refusals.isEmpty() && again.changes.isEmpty())
    }

    @Test fun inheritedPrimitiveItemsAndArmorRolesCanShareTheSameUnit() {
        val pass = rule()
        val root = Files.createDirectory(temp.resolve("mix"))
        val file = java(root, "Mix", "import net.minecraft.init.Blocks; import net.minecraft.init.Items; " +
            "import net.minecraft.util.MathHelper; import net.minecraft.item.ItemArmor; " +
            "class Mix { Object[] all(ItemArmor a, float x){ return new Object[]{" +
            "Blocks.fire, Items.redstone, MathHelper.floor_float(x), 5 + a.armorType}; } }")
        val applied = pass.apply(root)
        assertEquals(List(4) { profile }, applied.acceptedMatches, applied.toString())
        val revised = Files.readString(file)
        assertTrue("Blocks.FIRE, Items.REDSTONE, MathHelper.floor(x), 5 +" in revised)
        assertTrue("applyAsInt(a.armorType)" in revised)
    }

    @Test fun doubleFloorRejectsImplicitWideningAndBoxingBeforePublishingAnyFile() {
        val pass = rule()
        // In particular, floor_double(16777217) is 16777217; target floor(16777217) is 16777216.
        for (type in listOf("int", "long", "float", "Double")) {
            val root = Files.createDirectory(temp.resolve(type))
            val a = java(root, "A", "class A {Object first(){return net.minecraft.init.Blocks.air;}}")
            val b = java(root, "B", "import net.minecraft.util.MathHelper; " +
                "class B {int read($type n){return MathHelper.floor_double(n);}}")
            val snapshot = listOf(a, b).associateWith { Files.readString(it) }
            val result = pass.apply(root)
            assertEquals(1, result.refusals.size, result.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            snapshot.forEach { (file, before) -> assertEquals(before, Files.readString(file)) }
        }
    }

    @Test fun doorOrUnusedStaticImportAloneIsNotAFalseCleanOutcome() {
        val pass = rule()
        val examples = listOf(
            "class B {Object x(){return net.minecraft.init.Blocks.iron_door;}}",
            "import static net.minecraft.init.Blocks.*; class B {}",
            "import static net.minecraft.init.Blocks.fire; class B {}"
        )
        examples.forEachIndexed { index, source ->
            val root = Files.createDirectory(temp.resolve("unsafe$index"))
            val file = java(root, "B", source)
            val result = pass.apply(root)
            assertEquals(1, result.refusals.size, result.toString())
            assertTrue(result.changes.isEmpty())
            assertEquals(source, Files.readString(file))
        }
    }
}
