package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeNativeInteractionTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/java/interaction")
    private val text = """
        package interaction;

        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.Blocks;
        import net.minecraftforge.registries.RegistryObject;
        import net.minecraftforge.event.entity.player.PlayerInteractEvent;
        import net.minecraftforge.eventbus.api.Event;
        import net.minecraftforge.eventbus.api.EventPriority;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod("example")
        @Mod.EventBusSubscriber(modid="example", bus=Mod.EventBusSubscriber.Bus.FORGE)
        public class Check {
            public static volatile RegistryObject<Block> selected;
            @SubscribeEvent(priority=EventPriority.LOWEST, receiveCanceled=true)
            public static void right(PlayerInteractEvent.RightClickBlock action) {
                if (action./* keep */getWorld().getBlockState(action.getPos()).getBlock() == Blocks.STONE) {
                    action.setUseBlock(Event.Result.ALLOW);
                    action.setUseItem(Event.Result.DENY);
                    action.setCanceled(false);
                }
            }
        }
    """.trimIndent().replace("\n", "\r\n")
    private fun save(source: String): Path {
        Files.createDirectories(root)
        return Files.writeString(root.resolve("Check.java"), source)
    }
    private fun profile(schedule: Boolean = false): ForgeNativeDataLifecycle {
        val evidence = listOf("Old", "Target").flatMap {
            val path = System.getProperty("modporter.test.namedResource" + it + "Manifest")
            assumeTrue(path != null, "Both exact native SDK manifests required")
            val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(Path.of(requireNotNull(path))))
            listOf(HexFormat.of().formatHex(digest), path)
        }.joinToString("\t")
        return ForgeNativeDataLifecycle(evidence, scheduling = schedule, interactions = true)
    }
    private fun accept(source: String) {
        val path = save(source)
        val pass = profile()
        val dry = pass.analyze(project)
        assertTrue(dry.refusals.isEmpty() && dry.skipped.isEmpty(), dry.toString())
        assertEquals(source, Files.readString(path))
        assertEquals(1, dry.changes.size)
        val result = pass.apply(project)
        assertEquals(dry.changes, result.changes)
        assertEquals(listOf("forge-stock-interaction-virtual-world"), result.acceptedMatches)
        assertEquals(source.replace("getWorld()", "getEntity().getCommandSenderWorld()"), Files.readString(path))
    }
    private fun refuse(source: String, data: Boolean = false) {
        val p = save(source)
        val result = profile(data).apply(project)
        assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(source, Files.readString(p))
    }
    @Test fun sameDispatchPriorityAndArm() = accept(text)
    @Test fun volatileRegistryHandleIsReadAfterBlockAndOnlyOnce() =
        accept(text.replace("Blocks.STONE", "Check.selected.get()").replace(" == ", " != "))
    @Test fun noImplicitExtraDataRole() = refuse(text, true)
    @Test fun anotherBus() = refuse(text.replace("Bus.FORGE","Bus.MOD"))
    @Test fun missingRoot() = refuse(text.replace("@Mod(\"example\")",""))
    @Test fun customSubtypeIsNotStock() = refuse(text +
        "\r\nclass Child extends PlayerInteractEvent.RightClickBlock { Child(){super(null,null,null,null);} }")
    @Test fun methodReferenceOutsideCallbackIsEscape() = refuse(text +
        "\r\nclass Extra { java.util.function.Consumer<PlayerInteractEvent.RightClickBlock> x = Check::right; }")
    @Test fun directCallerOutsideCallbackIsEscape() = refuse(text +
        "\r\nclass Extra { void use(){ Check.right(null); } }")
    @Test fun noCustomPost() = refuse(text +
        "\r\nclass Extra { void post(Event e){ net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(e); } }")
    @Test fun additionalEventReadsNotDropped() = refuse(text.replace("action.setCanceled(false);",
        "action.setCanceled(false); action.getWorld();"))
    @Test fun conditionalCancellationNeedsOwnProof() = refuse(text.replace("setCanceled(false)", "setCanceled(action.isCanceled())"))
    @Test fun preserveButDoNotInferEvaluatedFieldReceiver() = refuse(text.replace("Blocks.STONE","((Check)null).selected.get()"))
    @Test fun unprovedCustomBranch() = refuse(text.replace("getBlockState(action.getPos())",
        "getBlockState(action.getPos().above())"))
    @Test fun targetMustRebindWholeSubscriberUnit() = refuse(text +
        "\r\nclass Extra { net.minecraft.network.chat.TextComponent stale; }")
}

