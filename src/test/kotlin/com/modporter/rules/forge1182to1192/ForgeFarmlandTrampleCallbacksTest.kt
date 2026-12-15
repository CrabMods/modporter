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

class ForgeFarmlandTrampleCallbacksTest {
    @TempDir
    lateinit var root: Path

    private val owner = "src/main/java/meadow/ground/MeadowGround.java"
    private val caller = "src/main/java/meadow/ground/GroundObservations.java"
    private val legacy = "net.minecraftforge.event.world.BlockEvent.FarmlandTrampleEvent"
    private val target = "net.minecraftforge.event.level.BlockEvent.FarmlandTrampleEvent"
    private val rule = "forge-native-farmland-trample"
    private val mod = """
        package meadow.ground;

        import net.minecraftforge.fml.common.Mod;

        @Mod("meadow_ground")
        public final class MeadowGround {}
    """.trimIndent() + "\n"
    private val before = """
        package meadow.ground;

        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.Entity;
        import net.minecraftforge.event.world.BlockEvent.FarmlandTrampleEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "meadow_ground", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class GroundObservations {
            private static Entity observedEntity;
            private static BlockPos observedPosition;
            private static float observedFall;

            @SubscribeEvent(receiveCanceled = true)
            public static void observeTrampling(FarmlandTrampleEvent event) {
                if (event.getWorld().isClientSide()) return;
                observedEntity = event.getEntity();
                observedPosition = event.getPos();
                observedFall = event.getFallDistance();
                if (!event.isCanceled() && event.getState().isAir()) event.setCanceled(true);
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryKeepsTheSameSideBranchPayloadReadsAndCancellationAction() {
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
    fun aFallDistanceObserverMovesOnlyTheMemberImport() =
        positive(before.replace("        if (event.getWorld().isClientSide()) return;\n", ""), 1)

    @Test
    fun existingCancellationResetRemainsItsOriginalExpression() =
        positive(before.replace("event.setCanceled(true)", "event.setCanceled(false)"), 2)

    @Test
    fun defaultDeliveryDoesNotAcquireANewFlag() =
        hold(before.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun explicitFalseDeliveryDoesNotAcquireANewFlag() =
        hold(before.replace("receiveCanceled = true", "receiveCanceled = false"))

    @Test
    fun modBusDoesNotChangeToForgeBus() = hold(before.replace(".Bus.FORGE", ".Bus.MOD"))

    @Test
    fun aDeferredGetterReferenceKeepsTheWholeUnit() =
        hold(before.replace("observedPosition = event.getPos();",
            "java.util.function.Supplier<BlockPos> later = event::getPos;\n        observedPosition = later.get();"))

    @Test
    fun aDeferredCancellationKeepsTheWholeUnit() =
        hold(before.replace("if (!event.isCanceled() && event.getState().isAir()) event.setCanceled(true);",
            "Runnable later = () -> event.setCanceled(true);"))

    @Test
    fun anEscapedReceiverKeepsTheWholeUnit() =
        hold(before.replace("observedPosition = event.getPos();",
            "var saved = event;\n        observedPosition = saved.getPos();"))

    @Test
    fun aSeparateManualListenerPreservesTheTypedCallbackAndItsUse() {
        val other = """
            package meadow.ground;
            import java.util.function.Consumer;
            import $legacy;
            final class OtherWiring {
                static final Consumer<FarmlandTrampleEvent> FORWARD = GroundObservations::observeTrampling;
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/meadow/ground/OtherWiring.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun aGeneratedTargetOwnerIsNotStockForge() {
        val generated = """
            package net.minecraftforge.event.level;
            public class BlockEvent {
                public static class FarmlandTrampleEvent {}
            }
        """.trimIndent() + "\n"
        val f = put("src/generated/java/net/minecraftforge/event/level/BlockEvent.java", generated)
        hold(before)
        assertEquals(generated, Files.readString(f))
    }

    @Test
    fun anIndependentOldOuterImportKeepsTheDirectMemberGroupFromSplitting() {
        val other = """
            package meadow.ground;
            import net.minecraftforge.event.world.BlockEvent;
            final class OtherObservation {
                static float observe(BlockEvent.FarmlandTrampleEvent event) { return event.getFallDistance(); }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/meadow/ground/OtherObservation.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun authoredTrampleSubtypeCannotAuthorizeStockDelivery() {
        val other = """
            package meadow.ground;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import $legacy;
            final class CustomTrample extends FarmlandTrampleEvent {
                CustomTrample(Level level, BlockPos pos, BlockState state, float fall, Entity entity) {
                    super(level, pos, state, fall, entity);
                }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/meadow/ground/CustomTrample.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun anExplicitConstructorReferenceIsNotTheStockProducer() {
        val other = """
            package meadow.ground;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import $legacy;
            final class OtherConstruction {
                interface Factory {
                    FarmlandTrampleEvent build(Level level, BlockPos pos, BlockState state, float fall, Entity entity);
                }
                static Factory factory() { return FarmlandTrampleEvent::new; }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/meadow/ground/OtherConstruction.java", other)
        hold(before)
        assertEquals(other, Files.readString(f))
    }

    @Test
    fun twoOrdinaryDirectMemberObserversMoveTheirImportsTogether() {
        val peer = """
            package meadow.ground;
            import $legacy;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            @Mod.EventBusSubscriber(modid = "meadow_ground", bus = Mod.EventBusSubscriber.Bus.FORGE)
            public final class FallObservation {
                private static float distance;
                @SubscribeEvent(receiveCanceled = true)
                public static void captureDistance(FarmlandTrampleEvent e) { distance = e.getFallDistance(); }
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/meadow/ground/FallObservation.java", peer)
        positive(before, 3)
        assertEquals(after(peer), Files.readString(f))
    }

    @Test
    fun anUnrelatedForeignMemberWithTheSameLeafIsNotAStockCandidate() {
        val text = before.replace(legacy, "meadow.other.BlockEvent.FarmlandTrampleEvent")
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
        assertNotNull(ForgeFarmlandTrampleCallbacks.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeFarmlandTrampleCallbacks.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeFarmlandTrampleCallbacks.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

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

    private fun after(text: String) = text.replace(legacy, target).replace(".getWorld()", ".getLevel()")

    private fun hold(text: String) {
        val f = put(caller, text)
        val m = put(owner, mod)
        val pass = pass()
        val a = pass.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$caller: unproved stock farmland trample subscriber; source retained"), a.skipped)
        assertEquals(a, pass.apply(root))
        assertEquals(text, Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    private fun pass() = assertNotNull(ForgeFarmlandTrampleCallbacks.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
