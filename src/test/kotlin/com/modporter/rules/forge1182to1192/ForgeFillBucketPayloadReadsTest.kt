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

class ForgeFillBucketPayloadReadsTest {
    @TempDir
    lateinit var root: Path

    private val owner = "src/main/java/grove/buckets/GroveBuckets.java"
    private val caller = "src/main/java/grove/buckets/BucketObservations.java"
    private val extra = "src/main/java/grove/buckets/ExtraBucketListener.java"
    private val mod = """
        package grove.buckets;

        import net.minecraftforge.fml.common.Mod;

        @Mod("grove_buckets")
        public final class GroveBuckets {}
    """.trimIndent() + "\n"
    private val before = """
        package grove.buckets;

        import net.minecraft.world.phys.HitResult;
        import net.minecraft.world.entity.player.Player;
        import net.minecraftforge.event.entity.player.FillBucketEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "grove_buckets", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class BucketObservations {
            private static Player lastPlayer;
            private static HitResult lastPosition;
            private static int lastStackSize;

            @SubscribeEvent(receiveCanceled = true)
            public static void observeBucket(FillBucketEvent event) {
                if (event.getWorld().isClientSide) return;
                lastPlayer = event.getPlayer();
                lastPosition = event.getTarget();
                lastStackSize = event.getEmptyBucket().getCount();
                if (!event.isCanceled() && event.getTarget() == null) event.setCanceled(true);
            }
        }
    """.trimIndent() + "\n"
    private val manual = """
        package grove.buckets;

        import net.minecraftforge.common.MinecraftForge;

        final class ExtraBucketListener {
            static void attach() {
                MinecraftForge.EVENT_BUS.addListener(BucketObservations::observeBucket);
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryKeepsTheWholeSideAndCancellationFlowWithTheSamePayloads() {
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
    fun aLevelOnlyCallbackRenamesOnlyTheLevelGetter() =
        positive(before.replace("        lastPlayer = event.getPlayer();\n", ""), 1)

    @Test
    fun aPlayerOnlyCallbackRenamesOnlyThePlayerGetter() =
        positive(before.replace("        if (event.getWorld().isClientSide) return;\n", ""), 1)

    @Test
    fun anExistingExplicitResultDecisionKeepsTheSameControlCalls() {
        val s = before.replace("        if (!event.isCanceled() && event.getTarget() == null) event.setCanceled(true);",
            "        if (event.getResult() == net.minecraftforge.eventbus.api.Event.Result.DEFAULT)\n" +
                "            event.setResult(net.minecraftforge.eventbus.api.Event.Result.ALLOW);")
        positive(s, 2)
    }

    @Test
    fun inheritedEntityReturningOldGetterDoesNotAuthorizePartialMigration() =
        hold(before.replace("lastPlayer = event.getPlayer();", "lastPlayer = (Player) event.getEntity();"))

    @Test
    fun aMethodReferenceToTheLegacyPlayerGetterHoldsTheWholeUnit() =
        hold(before.replace("lastPlayer = event.getPlayer();",
            "java.util.function.Supplier<Player> delayed = event::getPlayer;\n        lastPlayer = delayed.get();"))

    @Test
    fun anEscapedReceiverHoldsEvenWhenAnIndependentGetterCouldBeRenamed() =
        hold(before.replace("lastPlayer = event.getPlayer();", "var retained = event;\n        lastPlayer = retained.getPlayer();"))

    @Test
    fun aDeferredFillBucketControlCallIsNotTheDirectStockCallback() =
        hold(before.replace("if (!event.isCanceled() && event.getTarget() == null) event.setCanceled(true);",
            "Runnable later = () -> event.setCanceled(true);"))

    @Test
    fun anExistingDefaultListenerIsNotGivenADifferentDeliveryFlag() =
        hold(before.replace("@SubscribeEvent(receiveCanceled = true)", "@SubscribeEvent"))

    @Test
    fun modBusDoesNotBecomeTheOrdinaryForgeBus() =
        hold(before.replace(".Bus.FORGE", ".Bus.MOD"))

    @Test
    fun aSeparateManualListenerKeepsTheExactOldCallback() {
        val x = put(extra, manual)
        hold(before)
        assertEquals(manual, Files.readString(x))
    }

    @Test
    fun anAuthoredFillBucketSubtypeKeepsTheStockDispatchUnproved() {
        val text = """
            package grove.buckets;
            import net.minecraft.world.phys.HitResult;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            
            import net.minecraftforge.event.entity.player.FillBucketEvent;
            final class ExtraBucketListener extends FillBucketEvent {
                ExtraBucketListener(Player player, Level level, ItemStack stack, HitResult pos) {
                    super(player, stack, level, pos);
                }
            }
        """.trimIndent() + "\n"
        val x = put(extra, text)
        hold(before)
        assertEquals(text, Files.readString(x))
    }

    @Test
    fun aFillBucketConstructorReferenceIsNotTheStockProducer() {
        val text = """
            package grove.buckets;
            import net.minecraft.world.phys.HitResult;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            
            import net.minecraftforge.event.entity.player.FillBucketEvent;
            final class ExtraBucketListener {
                interface Factory {
                    FillBucketEvent build(Player player, Level level, ItemStack stack, HitResult pos);
                }
                static Factory newEvent() { return FillBucketEvent::new; }
            }
        """.trimIndent() + "\n"
        val x = put(extra, text)
        hold(before)
        assertEquals(text, Files.readString(x))
    }

    @Test
    fun anIndependentGetterAlreadyPresentOnBothSidesIsNotAReasonToHold() {
        val text = """
            package grove.buckets;
            import net.minecraft.world.phys.HitResult;
            import net.minecraftforge.event.entity.player.FillBucketEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            @Mod.EventBusSubscriber(modid = "grove_buckets", bus = Mod.EventBusSubscriber.Bus.FORGE)
            public final class ExtraBucketListener {
                private static HitResult pos;
                @SubscribeEvent(receiveCanceled = true)
                public static void notePosition(FillBucketEvent e) { pos = e.getTarget(); }
            }
        """.trimIndent() + "\n"
        val x = put(extra, text)
        positive(before, 2)
        assertEquals(text, Files.readString(x))
    }

    @Test
    fun anUnrelatedEventWithTheSameLeafNameIsNotAStockCandidate() {
        val source = before.replace("net.minecraftforge.event.entity.player.FillBucketEvent",
            "orchard.other.FillBucketEvent")
        val f = put(caller, source)
        put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun selectorIsExclusiveToTheOrdinaryExactRoute() {
        assertNotNull(ForgeFillBucketPayloadReads.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeFillBucketPayloadReads.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeFillBucketPayloadReads.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun positive(text: String, count: Int) {
        val f = put(caller, text)
        put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(count, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(text, Files.readString(f))
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(text), Files.readString(f))
    }

    private fun after(text: String) = text.replace(".getWorld()", ".getLevel()").replace(".getPlayer()", ".getEntity()")

    private fun hold(text: String) {
        val f = put(caller, text)
        val m = put(owner, mod)
        val p = pass()
        val a = p.analyze(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$caller: unproved stock fill bucket subscriber; source retained"), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(text, Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    private fun pass() = assertNotNull(ForgeFillBucketPayloadReads.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
