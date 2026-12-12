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

class ForgeNativeEventStackPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeNativeEventSlots.stackProfile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }

    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_EVENT_STACK_INPUTS")
        val catalog = System.getenv("MODPORTER_FORGE189_EVENT_STACK_CATALOG")
        assumeTrue(!manifest.isNullOrBlank() && !catalog.isNullOrBlank(), "Requires exact slot runtime and both native SDKs")
        return PipelineOptions(
            portCandidates = PortCandidateCatalog.load(Path.of(requireNotNull(catalog))),
            routeRuleInputs = Path.of(requireNotNull(manifest)), validatedRouteRuleInputProfile = profile)
    }

    @Test fun neverSelectedByDefaultOrByAnEarlierCapability() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        assertFailsWith<IllegalArgumentException> {
            provider.create(context, PipelineOptions(routeRuleInputs = temp, validatedRouteRuleInputProfile = profile))
        }
        assertFailsWith<IllegalArgumentException> {
            provider.create(context, options().copy(validatedRouteRuleInputProfile = ForgeNativeEventSlots.profile))
        }
        assertEquals(setOf(profile), provider.create(context, options()).single().registeredRuleIds)
    }

    private fun put(text: String): Path {
        val java = Files.createDirectories(temp.resolve("java/sample"))
        val resources = Files.createDirectories(temp.resolve("resources"))
        Files.writeString(resources.resolve("mcmod.info"), "[]")
        return Files.writeString(java.resolve("Host.java"), text)
    }

    private fun unchanged(path: Path, text: String) {
        assertEquals(text, Files.readString(path))
        assertFalse(Files.exists(temp.resolve("build.gradle")))
        assertFalse(Files.exists(temp.resolve("modporter-runtime")))
        assertEquals("[]", Files.readString(temp.resolve("resources/mcmod.info")))
    }

    private val pair = "a.isItemEqual(b) && ItemStack.areItemStackTagsEqual(a, b)"

    private fun source(expr: String, event: String = "e.ammount") = """
        package sample;
        import net.minecraft.item.ItemStack;
        import net.minecraftforge.event.entity.living.LivingHurtEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        @Mod(modid = "mix", dependencies = "after:other")
        public final class Host {
            @Mod.EventHandler public void init(FMLPreInitializationEvent e) {}
            public float event(LivingHurtEvent e) { return $event; }
            ItemStack field;
            boolean equal(ItemStack a, ItemStack b) { return $expr; }
        }
    """.trimIndent()

    @Test fun sameRuntimeOwnsTheGuardedJointPredicateAndHurtField() {
        val rule = provider.create(context, options()).single()
        val original = source("b != null && $pair")
        val path = put(original)
        val analysis = rule.analyze(temp)
        assertEquals(3, analysis.acceptedMatches.size, analysis.toString())
        unchanged(path, original)
        val applied = rule.apply(temp)
        assertEquals(3, applied.acceptedMatches.size, applied.toString())
        val text = Files.readString(path)
        val owner = ForgeNativeEventSlots.stackRuntime
        val abi = ForgeNativeEventSlots.stackToken
        assertTrue("after:other;required-after:modporter_legacy_runtime_1122@[2.1.0]" in text)
        assertTrue("$owner.requireStackItemTagComparison(\"$abi\")" in text)
        assertTrue("return b != null && $owner.sameItem(\"$abi\", a, b) && $owner.sameTags(\"$abi\", a, b);" in text)
        assertTrue(ForgeNativeEventSlots.prefix + "LegacyHurtAmount.read(" in text)
        assertTrue("ContainedDeps" in Files.readString(temp.resolve("build.gradle")))
        assertTrue(Files.isRegularFile(temp.resolve("modporter-runtime/forge1122-legacy-runtime-2.1.0.jar")))
        assertFalse(Files.exists(temp.resolve("modporter-runtime/forge1122-legacy-runtime-2.0.0.jar")))
    }

    @Test fun reversedTagsOrUnstableOperandsCannotPartiallyInstallTheEventEdit() {
        val rule = provider.create(context, options()).single()
        for (expr in listOf(pair.replace("a, b", "b, a"), "a != null && $pair", "a.isItemEqual(b)",
            "ItemStack.areItemStackTagsEqual(a, b)", pair.replace("&&", "&"),
            pair.replace("a.isItemEqual", "field.isItemEqual").replace("a, b", "field, b"),
            pair.replace("a.isItemEqual", "a./*keep*/isItemEqual"))) {
            val original = source(expr)
            val path = put(original)
            val applied = rule.apply(temp)
            assertEquals(0, applied.changeCount, applied.toString())
            assertEquals(1, applied.refusals.size, applied.toString())
            unchanged(path, original)
        }
    }

    @Test fun unsafeEventWriteCannotPartiallyInstallAnOtherwiseValidComparison() {
        val original = source(pair, "e.ammount += 1.0f")
        val path = put(original)
        val result = provider.create(context, options()).single().apply(temp)
        assertEquals(0, result.changeCount, result.toString())
        assertEquals(1, result.refusals.size, result.toString())
        unchanged(path, original)
    }

    @Test fun noOwnerGuessFromAuthorSpellingAndNoStaticOrEscapingCallers() {
        val rule = provider.create(context, options()).single()
        val own = source(pair, "1f").replace("import net.minecraft.item.ItemStack;", "")
            .replace("public final class Host {", """public final class Host {
            static final class ItemStack {
                boolean isItemEqual(ItemStack b) { return true; }
                static boolean areItemStackTagsEqual(ItemStack a, ItemStack b) { return true; }
            }""")
        val other = source(pair)
        for (text in listOf(own, other.replace("boolean equal", "static boolean equal"),
            other.replace("return $pair;", "return ((java.util.function.BooleanSupplier) () -> $pair).getAsBoolean();"),
            other.replace("return $pair;", "return ((java.util.function.Predicate<ItemStack>) a::isItemEqual).test(b);"))) {
            val path = put(text)
            val result = rule.apply(temp)
            assertEquals(0, result.changeCount, result.toString())
            unchanged(path, text)
        }
    }
}
