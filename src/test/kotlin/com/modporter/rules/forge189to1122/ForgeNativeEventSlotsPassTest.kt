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

class ForgeNativeEventSlotsPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeNativeEventSlots.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }

    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_EVENT_SLOTS_INPUTS")
        val catalog = System.getenv("MODPORTER_FORGE189_EVENT_SLOTS_CATALOG")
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
            provider.create(context, options().copy(validatedRouteRuleInputProfile = ForgeTypedLegacyHurtRuntime.profile))
        }
        assertEquals(setOf(profile), provider.create(context, options()).single().registeredRuleIds)
    }

    private fun source(body: String) = """
        package sample;
        import net.minecraftforge.event.entity.living.LivingHurtEvent;
        import net.minecraftforge.event.entity.player.PlayerEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
        @Mod(modid = "fields", dependencies = "after:other")
        public final class Host {
            @Mod.EventHandler public void load(FMLPreInitializationEvent e) {}
            static final class Own { float ammount; }
            static float local(Own e) { return e.ammount; }
            static float run(LivingHurtEvent a, LivingHurtEvent b) { $body }
        }
    """.trimIndent()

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

    @Test fun fullTransactionKeepsTheAssignmentValueAndSelectsCloneSlotsOnce() {
        val rule = provider.create(context, options()).single()
        val original = source("return a.ammount = (b.ammount = a.ammount);")
            .replace("static float run", "static boolean same(PlayerEvent.Clone c) { return c.entityPlayer == c.original; }\n    static float run")
        val path = put(original)
        val analysis = rule.analyze(temp)
        assertEquals(5, analysis.acceptedMatches.size, analysis.toString())
        unchanged(path, original)
        val applied = rule.apply(temp)
        assertEquals(5, applied.acceptedMatches.size, applied.toString())
        val text = Files.readString(path)
        assertTrue("after:other;required-after:modporter_legacy_runtime_1122@[2.0.0]" in text)
        assertTrue("requireNativeEventSlots(\"forge1122-native-event-slots/2\")" in text)
        val prefix = ForgeNativeEventSlots.prefix
        val assign = prefix + "LegacyHurtAmount.assign(\"forge1122-legacy-hurt-amount/1\", "
        val read = prefix + "LegacyHurtAmount.read(\"forge1122-legacy-hurt-amount/1\", a)"
        assertTrue("return " + assign + "a, (" + assign + "b, " + read + ")));" in text)
        assertTrue((prefix + "LegacyPlayerEventSlot.player(") in text &&
            (prefix + "LegacyPlayerCloneSlot.original(") in text)
        assertTrue("static float local(Own e) { return e.ammount; }" in text)
        assertTrue("ContainedDeps" in Files.readString(temp.resolve("build.gradle")))
        assertTrue(Files.isRegularFile(temp.resolve("modporter-runtime/forge1122-legacy-runtime-2.0.0.jar")))
    }

    @Test fun wideningAndCompoundWritesNeverPartiallyInstallTheOtherSlots() {
        val rule = provider.create(context, options()).single()
        for (body in listOf("return a.ammount += b.ammount;", "return a.ammount = 1;", "return a.ammount++;")) {
            val original = source(body).replace("static float run",
                "static Object read(PlayerEvent.Clone c) { return c.original; }\n    static float run")
            val file = put(original)
            val result = rule.apply(temp)
            assertEquals(0, result.changeCount, result.toString())
            assertEquals(1, result.refusals.size, result.toString())
            unchanged(file, original)
        }
    }

    @Test fun clientAndRuntimeOwnersCannotBeShadowed() {
        val rule = provider.create(context, options()).single()
        val original = source("return a.ammount;")
        for (text in listOf(
            original.replace("class Own", "class com {} static final class Own"),
            original.replace("package sample;", "package com.modporter.intruder;"),
            original.replace("@Mod.EventHandler", ""),
            original.replace("after:other", "required-after:modporter_legacy_runtime_1122@[1.6.0]"))) {
            val file = put(text)
            val result = rule.apply(temp)
            assertEquals(0, result.changeCount, result.toString())
            if ("@Mod.EventHandler" !in text) {
                assertEquals(listOf("No exact native preInit entrypoint/runtime dependency edit"), result.skipped)
            } else {
                assertEquals(1, result.errors.size, result.toString())
            }
            unchanged(file, text)
        }
    }

    @Test fun matchingTextOnAnAuthorFieldDoesNotBootstrapARuntime() {
        val rule = provider.create(context, options()).single()
        val text = source("return local(new Own());")
        val file = put(text)
        val result = rule.apply(temp)
        assertEquals(0, result.changeCount, result.toString())
        unchanged(file, text)
    }
}
