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

class ForgeEffectAddedObservationsTest {
    @TempDir
    lateinit var root: Path

    private val caller = "src/main/java/orchard/condition/EffectLedger.java"
    private val owner = "src/main/java/orchard/condition/OrchardCondition.java"
    private val extra = "src/main/java/orchard/condition/ExtraListener.java"
    private val deprecatedGetters = mapOf(
        "getEntityLiving" to "getEntity",
        "getOldPotionEffect" to "getOldEffectInstance",
        "getPotionEffect" to "getEffectInstance",
        "getPotionSource" to "getEffectSource",
    )
    private val mod = """
        package orchard.condition;

        import net.minecraftforge.fml.common.Mod;

        @Mod("orchard_condition")
        public final class OrchardCondition {}
    """.trimIndent() + "\n"
    private val before = """
        package orchard.condition;

        import net.minecraft.world.effect.MobEffectInstance;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraftforge.event.entity.living.PotionEvent.PotionAddedEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard_condition", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class EffectLedger {
            private static LivingEntity affected;
            private static MobEffectInstance previous;
            private static MobEffectInstance current;
            private static Entity effectSource;

            @SubscribeEvent(receiveCanceled = true)
            public static void stockAdded(PotionAddedEvent event) {
                affected = event.getEntityLiving();
                previous = event.getOldPotionEffect();
                current = event.getPotionEffect();
                effectSource = event.getPotionSource();
            }
        }
    """.trimIndent() + "\n"
    private val outer = before.replace("PotionEvent.PotionAddedEvent;", "PotionEvent;")
        .replace("stockAdded(PotionAddedEvent ", "stockAdded(PotionEvent.PotionAddedEvent ")

    @Test
    fun ordinaryKeepsAllFourPayloadReadsAndItsExistingSubscriber() {
        val inMod = put(owner, mod)
        val f = put(caller, before)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(6, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(before, Files.readString(f))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(6, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(before), Files.readString(f))
        assertEquals(mod, Files.readString(inMod))
    }

    @Test
    fun outerImportPreservesTheQualifiedCallbackWithOnlySevenEdits() {
        put(owner, mod)
        val f = put(caller, outer)
        val p = pass()
        val dra = p.analyze(root)
        assertEquals(7, dra.changes.size)
        assertEquals(emptyList(), dra.skipped)
        assertEquals(outer, Files.readString(f))
        assertEquals(dra.changes, p.apply(root).changes)
        assertEquals(after(outer), Files.readString(f))
    }

    @Test
    fun keepsAnExistingDefaultListenerRatherThanChoosingDelivery() =
        hold(before.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun keepsAnExistingCovariantlyChangedInheritedGetter() =
        hold(before.replace("affected = event.getEntityLiving();", "effectSource = event.getEntity();"))

    @Test
    fun keepsAnEscapedParameterDespiteTheOtherProvedReads() =
        hold(before.replace("affected = event.getEntityLiving();",
            "var saved = event;\n        affected = saved.getEntityLiving();"))

    @Test
    fun keepsAGetterUnderADeferredLambdaScope() =
        hold(before.replace("affected = event.getEntityLiving();",
            "Runnable pending = () -> affected = event.getEntityLiving();"))

    @Test
    fun keepsASeparateSourceUnitManualSubscriberReference() {
        val source = """
            package orchard.condition;
            import net.minecraftforge.common.MinecraftForge;
            final class ExtraListener {
                static void attach() { MinecraftForge.EVENT_BUS.addListener(EffectLedger::stockAdded); }
            }
        """.trimIndent() + "\n"
        val f = put(extra, source)
        hold(before)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun keepsAnAuthoredCallEvenWhenTheLiteralArgumentIsNull() {
        val source = """
            package orchard.condition;
            final class ExtraListener {
                static void call() { EffectLedger.stockAdded(null); }
            }
        """.trimIndent() + "\n"
        val f = put(extra, source)
        hold(before)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun keepsTheSiblingRemoveEventUnderTheSameOuterImport() =
        hold(outer.replace("    @SubscribeEvent(receiveCanceled = true)",
            "    @SubscribeEvent(receiveCanceled = true)\n" +
                "    public static void removed(PotionEvent.PotionRemoveEvent event) { current = event.getPotionEffect(); }\n\n" +
                "    @SubscribeEvent(receiveCanceled = true)"))

    @Test
    fun holdsForAnAuthoredTargetOwnerInGeneratedJava() {
        val source = """
            package net.minecraftforge.event.entity.living;
            public class MobEffectEvent { public static final class Added {} }
        """.trimIndent() + "\n"
        val f = put("src/generated/java/net/minecraftforge/event/entity/living/MobEffectEvent.java", source)
        hold(before)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun doesNotInferTheStockPostForAnAuthoredConstruction() {
        val source = """
            package orchard.condition;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            final class ExtraListener {
                static Object create(LivingEntity entity, MobEffectInstance previous, MobEffectInstance next, Entity source) {
                    return new net.minecraftforge.event.entity.living.PotionEvent.PotionAddedEvent(entity, previous, next, source);
                }
            }
        """.trimIndent() + "\n"
        val f = put(extra, source)
        hold(before)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun aForeignEventWithTheSameLeafNameAloneIsNotAForgeCandidate() {
        val unrelated = before.replace("net.minecraftforge.event.entity.living.PotionEvent.PotionAddedEvent",
            "orchard.foreign.PotionEvent.PotionAddedEvent")
        val f = put(caller, unrelated)
        put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(unrelated, Files.readString(f))
    }

    @Test
    fun keepsADifferentModNamespaceAndDoesNotMoveTheClassAcrossBuses() =
        hold(before.replace("modid = \"orchard_condition\"", "modid = \"other_condition\"")
            .replace(".Bus.FORGE", ".Bus.MOD"))

    @Test
    fun selectorIsExclusiveToTheOrdinaryExactRoute() {
        assertNotNull(ForgeEffectAddedObservations.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeEffectAddedObservations.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeEffectAddedObservations.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun after(text: String): String = deprecatedGetters.entries.fold(
        text.replace("PotionEvent.PotionAddedEvent", "MobEffectEvent.Added")
            .replace("import net.minecraftforge.event.entity.living.PotionEvent;", "import net.minecraftforge.event.entity.living.MobEffectEvent;")
            .replace("stockAdded(PotionAddedEvent ", "stockAdded(Added "),
    ) { result, e -> result.replace(".${e.key}()", ".${e.value}()") }

    private fun hold(text: String) {
        val f = put(caller, text)
        val m = put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        val b = p.apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$caller: unproved stock effect-added event group; callbacks left unchanged"), a.skipped)
        assertEquals(a, b)
        assertEquals(text, Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    private fun pass() = assertNotNull(ForgeEffectAddedObservations.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
