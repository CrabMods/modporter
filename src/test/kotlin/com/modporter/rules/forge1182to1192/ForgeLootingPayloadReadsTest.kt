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

class ForgeLootingPayloadReadsTest {
    @TempDir
    lateinit var root: Path

    private val owner = "src/main/java/grove/loot/GroveLoot.java"
    private val caller = "src/main/java/grove/loot/LootObservations.java"
    private val legacy = "net.minecraftforge.event.entity.living.LootingLevelEvent"
    private val rule = "forge-native-looting-payload"
    private val mod = """
        package grove.loot;

        import net.minecraftforge.fml.common.Mod;

        @Mod("grove_loot")
        public final class GroveLoot {}
    """.trimIndent() + "\n"
    private val before = """
        package grove.loot;

        import net.minecraft.world.entity.LivingEntity;
        import net.minecraftforge.event.entity.living.LootingLevelEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "grove_loot", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class LootObservations {
            private static LivingEntity observed;
            private static int sampledLevel;

            @SubscribeEvent
            public static void observeLoot(LootingLevelEvent event) {
                if (event.getDamageSource() == null) {
                    observed = event.getEntityLiving();
                    return;
                }
                observed = event.getEntityLiving();
                sampledLevel = event.getLootingLevel();
                if (sampledLevel < 0) event.setLootingLevel(0);
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryKeepsNullableDamageAndOriginalLootLevelControls() {
        val m = put(owner, mod)
        val f = put(caller, before)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(2, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(before, Files.readString(f))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(2, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(before), Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    @Test
    fun theNullBranchAndTheOtherPayloadCanBePreservedWithOneLegacyGetter() =
        positive(before.replace("            observed = event.getEntityLiving();\n", ""), 1)

    @Test
    fun explicitDeliveryFlagStaysAsAuthored() =
        positive(before.replace("@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)"), 2)

    @Test
    fun oldInheritedEntityGetterCannotSilentlyBecomeCovariant() =
        hold(before.replace("            observed = event.getEntityLiving();",
            "            observed = (LivingEntity) event.getEntity();"))

    @Test
    fun aResultOrCancellationOverrideIsNotTheLootingPayloadContract() =
        hold(before.replace("event.setLootingLevel(0)", "event.setCanceled(true)"))

    @Test
    fun modBusDoesNotChangeToForgeBus() = hold(before.replace(".Bus.FORGE", ".Bus.MOD"))

    @Test
    fun deferredPayloadReferenceKeepsTheOriginalCallback() =
        hold(before.replace("        observed = event.getEntityLiving();\n        sampledLevel",
            "        java.util.function.Supplier<LivingEntity> later = event::getEntityLiving;\n" +
                "        observed = later.get();\n        sampledLevel"))

    @Test
    fun aLegacyMethodReferenceAloneStillProducesAnExplicitRefusal() =
        hold(before.replace("            observed = event.getEntityLiving();\n", "")
            .replace("        observed = event.getEntityLiving();",
                "        java.util.function.Supplier<LivingEntity> later = event::getEntityLiving;\n" +
                    "        observed = later.get();"))

    @Test
    fun escapedReceiverDoesNotPermitPartialGetterMigration() =
        hold(before.replace("        observed = event.getEntityLiving();\n        sampledLevel",
            "        var saved = event;\n        observed = saved.getEntityLiving();\n        sampledLevel"))

    @Test
    fun separateManualAttachmentKeepsTheTypedCallbackAndItsUse() {
        val other = """
            package grove.loot;
            import java.util.function.Consumer;
            import $legacy;
            final class OtherWiring {
                static final Consumer<LootingLevelEvent> FORWARD = LootObservations::observeLoot;
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/grove/loot/OtherWiring.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun aGeneratedEventOwnerCannotStandInForStockForge() {
        val other = "package net.minecraftforge.event.entity.living;\npublic class LootingLevelEvent {}\n"
        val f = put("src/generated/java/net/minecraftforge/event/entity/living/LootingLevelEvent.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun aManualConstructorIsNotTheStockLootingProducer() {
        val other = """
            package grove.loot;
            import net.minecraft.world.entity.LivingEntity;
            import $legacy;
            final class OtherConstruction {
                static LootingLevelEvent create(LivingEntity target) {
                    return new LootingLevelEvent(target, null, 0);
                }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/grove/loot/OtherConstruction.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun stockConstructorReferenceIsNotAnAutomaticSubscription() {
        val other = """
            package grove.loot;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.LivingEntity;
            import $legacy;
            final class OtherConstruction {
                interface Factory { LootingLevelEvent make(LivingEntity target, DamageSource source, int level); }
                static Factory factory() { return LootingLevelEvent::new; }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/grove/loot/OtherConstruction.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun fullyQualifiedOldTypeCannotAuthorizeThisSimpleCallbackRewrite() =
        hold(before.replace("import $legacy;\n", "").replace("(LootingLevelEvent event)", "($legacy event)"))

    @Test
    fun aSecondKnownSubscriberWithStableGettersNeedsNoRewrite() {
        val other = levelOnly()
        val peer = put(otherPath, other)
        positive(before, 2)
        assertEquals(other, Files.readString(peer))
    }

    @Test
    fun aSecondUnprovedCovariantReceiverHoldsBothCandidates() {
        val other = levelOnly().replace("level = event.getLootingLevel();", "level = event.getEntity().getId();")
        val files = mapOf(put(otherPath, other) to other, put(caller, before) to before, put(owner, mod) to mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(emptyList(), a.acceptedMatches)
        assertEquals(listOf(caller, otherPath).map { "$it: unproved stock looting payload subscriber; source retained" },
            a.skipped)
        files.forEach { (file, text) -> assertEquals(text, Files.readString(file)) }
        assertEquals(a, p.apply(root))
        files.forEach { (file, text) -> assertEquals(text, Files.readString(file)) }
    }

    @Test
    fun anUnchangedStableSubscriberAloneDoesNotClaimTheRoute() {
        val text = levelOnly()
        val f = put(otherPath, text)
        put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(text, Files.readString(f))
    }

    @Test
    fun anUnrelatedEventWithTheSameSimpleNameIsNotAStockCandidate() {
        val text = before.replace(legacy, "grove.other.LootingLevelEvent")
        val f = put(caller, text)
        put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(text, Files.readString(f))
    }

    @Test
    fun selectorIsExclusiveToTheOrdinaryTargetedRoute() {
        assertNotNull(ForgeLootingPayloadReads.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeLootingPayloadReads.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeLootingPayloadReads.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private val otherPath = "src/main/java/grove/loot/OtherObservation.java"

    private fun levelOnly() = """
        package grove.loot;
        import $legacy;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        @Mod.EventBusSubscriber(modid = "grove_loot", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class OtherObservation {
            private static int level;
            @SubscribeEvent
            public static void observeLevel(LootingLevelEvent event) { level = event.getLootingLevel(); }
        }
    """.trimIndent() + "\n"

    private fun positive(text: String, count: Int) {
        val f = put(caller, text)
        put(owner, mod)
        val pass = pass()
        val a = pass.analyze(root)
        assertEquals(count, a.changes.size)
        assertEquals(List(count) { rule }, a.acceptedMatches)
        assertEquals(emptyList(), a.skipped)
        assertEquals(text, Files.readString(f))
        assertEquals(a, pass.apply(root))
        assertEquals(after(text), Files.readString(f))
    }

    private fun after(text: String) = text.replace(".getEntityLiving()", ".getEntity()")

    private fun hold(text: String) {
        val f = put(caller, text)
        val m = put(owner, mod)
        val pass = pass()
        val a = pass.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$caller: unproved stock looting payload subscriber; source retained"), a.skipped)
        assertEquals(a, pass.apply(root))
        assertEquals(text, Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    private fun pass() = assertNotNull(ForgeLootingPayloadReads.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
