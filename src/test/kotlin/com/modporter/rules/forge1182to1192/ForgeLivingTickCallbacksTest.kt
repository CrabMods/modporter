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

class ForgeLivingTickCallbacksTest {
    @TempDir
    lateinit var root: Path

    private val owner = "src/main/java/pasture/life/PastureLife.java"
    private val caller = "src/main/java/pasture/life/LivingObservations.java"
    private val outer = "net.minecraftforge.event.entity.living.LivingEvent"
    private val legacy = "$outer.LivingUpdateEvent"
    private val rule = "forge-native-living-tick"
    private val mod = """
        package pasture.life;

        import net.minecraftforge.fml.common.Mod;

        @Mod("pasture_life")
        public final class PastureLife {}
    """.trimIndent() + "\n"
    private val before = """
        package pasture.life;

        import net.minecraft.world.entity.LivingEntity;
        import net.minecraftforge.event.entity.living.LivingEvent.LivingUpdateEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "pasture_life", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class LivingObservations {
            private static LivingEntity observed;

            @SubscribeEvent(receiveCanceled = true)
            public static void observeLivingTick(LivingUpdateEvent event) {
                observed = event.getEntityLiving();
                if (!event.isCanceled() && event.getEntityLiving().isRemoved()) event.setCanceled(true);
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryKeepsTheWholeCancellationBranchAndEntityAssignment() {
        val m = put(owner, mod)
        val f = put(caller, before)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(4, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(before, Files.readString(f))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(4, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(before), Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    @Test
    fun unchangedOuterImportStillBindsItsNestedTickMember() = positive(outerSpelling(before), 3)

    @Test
    fun unchangedEventBusCancellationCallsNeedNoEntityPayloadRewrite() =
        positive(before.replace("        observed = event.getEntityLiving();\n", "")
            .replace(" && event.getEntityLiving().isRemoved()", ""), 2)

    @Test
    fun existingCanceledDeliveryResetIsPreserved() =
        positive(before.replace("event.setCanceled(true)", "event.setCanceled(false)"), 4)

    @Test
    fun theOldInheritedEntityGetterDoesNotBecomeACovariantBinding() =
        hold(before.replace("observed = event.getEntityLiving();", "observed = (LivingEntity) event.getEntity();"))

    @Test
    fun defaultDeliveryDoesNotAcquireANewFlag() =
        hold(before.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun explicitFalseDeliveryDoesNotAcquireANewFlag() =
        hold(before.replace("receiveCanceled = true", "receiveCanceled = false"))

    @Test
    fun modBusDoesNotChangeToForgeBus() = hold(before.replace(".Bus.FORGE", ".Bus.MOD"))

    @Test
    fun deferredGetterReferenceKeepsTheWholeUnit() =
        hold(before.replace("observed = event.getEntityLiving();",
            "java.util.function.Supplier<LivingEntity> later = event::getEntityLiving;\n        observed = later.get();"))

    @Test
    fun anEscapedReceiverKeepsEvenIndependentGettersUnchanged() =
        hold(before.replace("observed = event.getEntityLiving();",
            "var saved = event;\n        observed = saved.getEntityLiving();"))

    @Test
    fun separateManualAttachmentKeepsTheTypedCallbackAndItsUse() {
        val other = """
            package pasture.life;
            import java.util.function.Consumer;
            import $legacy;
            final class OtherWiring {
                static final Consumer<LivingUpdateEvent> FORWARD = LivingObservations::observeLivingTick;
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/pasture/life/OtherWiring.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun anAuthoredGeneratedOuterOwnerIsNotStockForge() {
        val generated = """
            package net.minecraftforge.event.entity.living;
            public class LivingEvent {
                public static class LivingTickEvent {}
            }
        """.trimIndent() + "\n"
        val f = put("src/generated/java/net/minecraftforge/event/entity/living/LivingEvent.java", generated)
        hold(before)
        assertEquals(generated, Files.readString(f))
    }

    @Test
    fun fullyQualifiedOldTypeDoesNotBecomeAnUnprovedBinding() =
        hold(before.replace("import $legacy;\n", "").replace("(LivingUpdateEvent event)", "($legacy event)"))

    @Test
    fun aSecondQualifiedUnownedConsumerKeepsTheCohortUnchanged() {
        val other = """
            package pasture.life;
            final class OtherObservation {
                static boolean extra($legacy e) { return e.isCanceled(); }
            }
        """.trimIndent() + "\n"
        val otherPath = "src/main/java/pasture/life/OtherObservation.java"
        val inputs = mapOf(
            put(caller, before) to before.toByteArray(),
            put(owner, mod) to mod.toByteArray(),
            put(otherPath, other) to other.toByteArray(),
        )
        val p = pass()
        val analyzed = p.analyze(root)
        assertEquals(emptyList(), analyzed.changes)
        assertEquals(emptyList(), analyzed.errors)
        assertEquals(emptyList(), analyzed.acceptedMatches)
        assertEquals(listOf(caller, otherPath).map { "$it: unproved stock living tick subscriber; source retained" },
            analyzed.skipped)
        inputs.forEach { (path, bytes) -> kotlin.test.assertContentEquals(bytes, Files.readAllBytes(path)) }
        assertEquals(analyzed, p.apply(root))
        inputs.forEach { (path, bytes) -> kotlin.test.assertContentEquals(bytes, Files.readAllBytes(path)) }
    }

    @Test
    fun authoredTickSubtypeCannotAuthorizeStockDelivery() {
        val other = """
            package pasture.life;
            import net.minecraft.world.entity.LivingEntity;
            import $legacy;
            final class CustomTick extends LivingUpdateEvent {
                CustomTick(LivingEntity entity) { super(entity); }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/pasture/life/CustomTick.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun constructorReferenceIsNotTheStockTickProducer() {
        val other = """
            package pasture.life;
            import java.util.function.Function;
            import net.minecraft.world.entity.LivingEntity;
            import $legacy;
            final class OtherConstruction {
                static final Function<LivingEntity, LivingUpdateEvent> FACTORY = LivingUpdateEvent::new;
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/pasture/life/OtherConstruction.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun anIndependentDirectHookInvocationIsNotTheStockTickEntry() {
        val other = """
            package pasture.life;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraftforge.common.ForgeHooks;
            final class OtherProducer {
                static boolean call(LivingEntity entity) { return ForgeHooks.onLivingUpdate(entity); }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/pasture/life/OtherProducer.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun stockDirectAndOuterSubscribersMoveAsOneCohort() {
        val other = outerSpelling(before).replace("LivingObservations", "SecondObservation")
            .replace("observeLivingTick", "recordSecondTick")
        val f = put("src/main/java/pasture/life/SecondObservation.java", other)
        positive(before, 7)
        assertEquals(after(other), Files.readString(f))
    }

    @Test
    fun aPreexistingForeignTargetSimpleNameCannotBecomeItsBinding() {
        val text = before.replace("import $legacy;", "import $legacy;\nimport pasture.other.LivingTickEvent;")
        val other = "package pasture.other;\npublic class LivingTickEvent {}\n"
        val f = put("src/main/java/pasture/other/LivingTickEvent.java", other)
        hold(text)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun anUnrelatedForeignMemberWithTheSameLeafIsNotAStockCandidate() {
        val text = before.replace(legacy, "pasture.other.LivingEvent.LivingUpdateEvent")
        val f = put(caller, text)
        put(owner, mod)
        val pass = pass()
        val a = pass.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, pass.apply(root))
        assertEquals(text, Files.readString(f))
    }

    @Test
    fun selectorIsExclusiveToTheOrdinaryTargetedRoute() {
        assertNotNull(ForgeLivingTickCallbacks.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeLivingTickCallbacks.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeLivingTickCallbacks.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun outerSpelling(text: String) = text.replace("import $legacy;", "import $outer;")
        .replace("(LivingUpdateEvent event)", "(LivingEvent.LivingUpdateEvent event)")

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

    private fun after(text: String) = text.replace("LivingUpdateEvent", "LivingTickEvent").replace(".getEntityLiving()", ".getEntity()")

    private fun hold(text: String) {
        val f = put(caller, text)
        val m = put(owner, mod)
        val pass = pass()
        val a = pass.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$caller: unproved stock living tick subscriber; source retained"), a.skipped)
        assertEquals(a, pass.apply(root))
        assertEquals(text, Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    private fun pass() = assertNotNull(ForgeLivingTickCallbacks.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
