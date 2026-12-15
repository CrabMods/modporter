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

class ForgeBonemealPayloadReadsTest {
    @TempDir
    lateinit var root: Path

    private val owner = "src/main/java/orchard/growth/OrchardGrowth.java"
    private val caller = "src/main/java/orchard/growth/GrowthObservations.java"
    private val extra = "src/main/java/orchard/growth/ExtraMealListener.java"
    private val mod = """
        package orchard.growth;

        import net.minecraftforge.fml.common.Mod;

        @Mod("orchard_growth")
        public final class OrchardGrowth {}
    """.trimIndent() + "\n"
    private val before = """
        package orchard.growth;

        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.player.Player;
        import net.minecraftforge.event.entity.player.BonemealEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "orchard_growth", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class GrowthObservations {
            private static Player lastPlayer;
            private static BlockPos lastPosition;
            private static int lastStackSize;

            @SubscribeEvent(receiveCanceled = true)
            public static void beforeGrowth(BonemealEvent event) {
                if (event.getWorld().isClientSide) return;
                lastPlayer = event.getPlayer();
                lastPosition = event.getPos();
                lastStackSize = event.getStack().getCount();
                if (!event.isCanceled() && event.getBlock().isAir()) event.setCanceled(true);
            }
        }
    """.trimIndent() + "\n"
    private val manual = """
        package orchard.growth;

        import net.minecraftforge.common.MinecraftForge;

        final class ExtraMealListener {
            static void attach() {
                MinecraftForge.EVENT_BUS.addListener(GrowthObservations::beforeGrowth);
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
        val s = before.replace("        if (!event.isCanceled() && event.getBlock().isAir()) event.setCanceled(true);",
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
    fun aDeferredBonemealControlCallIsNotTheDirectStockCallback() =
        hold(before.replace("if (!event.isCanceled() && event.getBlock().isAir()) event.setCanceled(true);",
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
    fun anAuthoredBonemealSubtypeKeepsTheStockDispatchUnproved() {
        val text = """
            package orchard.growth;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.event.entity.player.BonemealEvent;
            final class ExtraMealListener extends BonemealEvent {
                ExtraMealListener(Player player, Level level, BlockPos pos, BlockState block, ItemStack stack) {
                    super(player, level, pos, block, stack);
                }
            }
        """.trimIndent() + "\n"
        val x = put(extra, text)
        hold(before)
        assertEquals(text, Files.readString(x))
    }

    @Test
    fun aBonemealConstructorReferenceIsNotTheStockProducer() {
        val text = """
            package orchard.growth;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraftforge.event.entity.player.BonemealEvent;
            final class ExtraMealListener {
                interface Factory {
                    BonemealEvent build(Player player, Level level, BlockPos pos, BlockState block, ItemStack stack);
                }
                static Factory newEvent() { return BonemealEvent::new; }
            }
        """.trimIndent() + "\n"
        val x = put(extra, text)
        hold(before)
        assertEquals(text, Files.readString(x))
    }

    @Test
    fun anIndependentGetterAlreadyPresentOnBothSidesIsNotAReasonToHold() {
        val text = """
            package orchard.growth;
            import net.minecraft.core.BlockPos;
            import net.minecraftforge.event.entity.player.BonemealEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;
            @Mod.EventBusSubscriber(modid = "orchard_growth", bus = Mod.EventBusSubscriber.Bus.FORGE)
            public final class ExtraMealListener {
                private static BlockPos pos;
                @SubscribeEvent(receiveCanceled = true)
                public static void notePosition(BonemealEvent e) { pos = e.getPos(); }
            }
        """.trimIndent() + "\n"
        val x = put(extra, text)
        positive(before, 2)
        assertEquals(text, Files.readString(x))
    }

    @Test
    fun anUnrelatedEventWithTheSameLeafNameIsNotAStockCandidate() {
        val source = before.replace("net.minecraftforge.event.entity.player.BonemealEvent",
            "orchard.other.BonemealEvent")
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
        assertNotNull(ForgeBonemealPayloadReads.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeBonemealPayloadReads.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeBonemealPayloadReads.select(context("1.18.1"), ForwardOutput(), claimed = false))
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
        assertEquals(listOf("$caller: unproved stock bonemeal payload group; callbacks left unchanged"), a.skipped)
        assertEquals(a, p.apply(root))
        assertEquals(text, Files.readString(f))
        assertEquals(mod, Files.readString(m))
    }

    private fun pass() = assertNotNull(ForgeBonemealPayloadReads.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
