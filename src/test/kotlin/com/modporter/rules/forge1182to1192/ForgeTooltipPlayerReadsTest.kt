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

class ForgeTooltipPlayerReadsTest {
    @TempDir
    lateinit var root: Path

    private val file = "src/main/java/orchard/TooltipView.java"
    private val original = """
        package orchard;
        
        import java.util.List;
        import net.minecraft.network.chat.Component;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.TooltipFlag;
        import net.minecraftforge.event.ForgeEventFactory;
        import net.minecraftforge.event.entity.player.ItemTooltipEvent;
        
        public final class TooltipView {
            public static Player afterTooltip(ItemStack stack, Player viewer, List<Component> text, TooltipFlag flags) {
                final ItemTooltipEvent event = ForgeEventFactory.onItemTooltip(stack, viewer, text, flags);
                return event.getPlayer();
            }
        
            public static boolean isSearchPreview(ItemStack stack, List<Component> text, TooltipFlag flags) {
                final ItemTooltipEvent event = new ItemTooltipEvent(stack, null, text, flags);
                return event.getPlayer() == null;
            }
        }
    """.trimIndent() + "\n"
    private val subscriber = """
        package orchard;
        
        import net.minecraft.world.entity.player.Player;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.event.entity.player.ItemTooltipEvent;
        
        public final class TooltipObserver {
            @SubscribeEvent
            public static void observe(ItemTooltipEvent event) {
                final Player viewer = event.getPlayer();
                if (viewer != null && viewer.isCrouching()) {
                    event.getToolTip().add(viewer.getDisplayName());
                }
            }
        }
    """.trimIndent() + "\n"
    private val authored = """
        package orchard;
        
        import java.util.List;
        import net.minecraft.network.chat.Component;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.TooltipFlag;
        import net.minecraftforge.event.entity.player.ItemTooltipEvent;
        
        public final class SimulatedTooltip {
            public static Player observedViewer(ItemStack stack, Player viewer, Player preview, List<Component> text, TooltipFlag flags) {
                final ItemTooltipEvent event = new ItemTooltipEvent(stack, viewer, text, flags) {
                    @Override
                    public Player getPlayer() {
                        return preview;
                    }
                };
                return event.getPlayer();
            }
        }
    """.trimIndent() + "\n"
    private val reassigned = """
        package orchard;
        
        import java.util.List;
        import net.minecraft.network.chat.Component;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.TooltipFlag;
        import net.minecraftforge.event.ForgeEventFactory;
        import net.minecraftforge.event.entity.player.ItemTooltipEvent;
        
        public final class TooltipView {
            public static Player afterTooltip(ItemStack stack, Player viewer, List<Component> text, TooltipFlag flags) {
                ItemTooltipEvent event = ForgeEventFactory.onItemTooltip(stack, viewer, text, flags);
                event = alternate(event);
                return event.getPlayer();
            }
        
            private static ItemTooltipEvent alternate(ItemTooltipEvent event) {
                return event;
            }
        
        }
    """.trimIndent() + "\n"

    @Test
    fun routeKeepsOneFactoryPostAndOneNullableConstructor() {
        val source = put(file, original)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(2, a.totalChanges)
        assertEquals(0, a.totalSkipped)
        assertEquals(0, a.totalErrors)
        assertEquals(original, Files.readString(source))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(2, p.totalChanges)
        assertEquals(0, p.totalSkipped)
        assertEquals(0, p.totalErrors)
        assertEquals(original.replace("event.getPlayer()", "event.getEntity()"), Files.readString(source))
    }

    @Test
    fun rewritesAnUnboundDirectStockFactoryResultWithoutAddingACall() {
        val before = original.replace("import net.minecraftforge.event.entity.player.ItemTooltipEvent;\n", "")
            .substringBefore("    public static boolean") + "}\n"
        edits(before.replace("final ItemTooltipEvent event = ForgeEventFactory.onItemTooltip(stack, viewer, text, flags);\n        return event.getPlayer();",
            "return ForgeEventFactory.onItemTooltip(stack, viewer, text, flags).getPlayer();"), count = 1)
    }

    @Test
    fun rewritesAnAlreadyEffectivelyFinalLocalWithoutChangingItsDeclaration() {
        edits(original.replace("final ItemTooltipEvent event = ForgeEventFactory.", "var event = ForgeEventFactory."), count = 2)
    }

    @Test
    fun keepsAPlainSubscriberParameter() =
        hold("src/main/java/orchard/TooltipObserver.java", subscriber)

    @Test
    fun keepsAnAnonymousSubclassWithAnOverriddenPlayerGetter() =
        hold("src/main/java/orchard/SimulatedTooltip.java", authored)

    @Test
    fun keepsAReassignedLocal() = hold(file, reassigned)

    @Test
    fun keepsAnExistingMethodReference() = hold(file, original
        .replace("public static Player afterTooltip(", "public static java.util.function.Supplier<Player> afterTooltip(")
        .replace("return event.getPlayer();", "return event::getPlayer;"))

    @Test
    fun keepsAPotentiallyInheritedOwnerBinding() =
        hold(file, original.replace("public final class TooltipView", "public final class TooltipView extends OptionalTooltipOwner"))

    @Test
    fun keepsAPartiallyProvedFileTogether() =
        hold(file, original.replace("public static boolean isSearchPreview(ItemStack stack, List<Component> text, TooltipFlag flags) {\n" +
            "        final ItemTooltipEvent event = new ItemTooltipEvent(stack, null, text, flags);",
            "public static boolean isSearchPreview(ItemTooltipEvent event) {"))

    @Test
    fun keepsAnAuthoredSameFqnInGeneratedSource() {
        val owner = "src/generated/java/net/minecraftforge/event/entity/player/ItemTooltipEvent.java"
        val replacement = "package net.minecraftforge.event.entity.player;\npublic final class ItemTooltipEvent {}\n"
        put(owner, replacement)
        hold(file, original)
        assertEquals(replacement, Files.readString(root.resolve(owner)))
    }

    @Test
    fun keepsAnUnverifiedJavaInputLayout() {
        val build = "sourceSets.main.java.srcDir 'generatedElsewhere'\n"
        put("build.gradle", build)
        hold(file, original)
        assertEquals(build, Files.readString(root.resolve("build.gradle")))
    }

    @Test
    fun entryDoesNotOperateOnClaimedOrSideRoutes() {
        assertNotNull(ForgeTooltipPlayerReads.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeTooltipPlayerReads.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeTooltipPlayerReads.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun edits(before: String, count: Int) {
        val source = put(file, before)
        val pass = assertNotNull(ForgeTooltipPlayerReads.select(context(), ForwardOutput(), claimed = false))
        val a = pass.analyze(root)
        assertEquals(count, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(before, Files.readString(source))
        assertEquals(a.changes, pass.apply(root).changes)
        assertEquals(before.replace(".getPlayer()", ".getEntity()"), Files.readString(source))
    }

    private fun hold(path: String, value: String) {
        val source = put(path, value)
        val pass = assertNotNull(ForgeTooltipPlayerReads.select(context(), ForwardOutput(), claimed = false))
        for (r in listOf(pass.analyze(root), pass.apply(root))) {
            assertEquals(emptyList(), r.changes)
            assertEquals(listOf("$path: unproved stock nullable tooltip receiver; player read left unchanged"), r.skipped)
        }
        assertEquals(value, Files.readString(source))
    }

    private fun put(path: String, source: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, source)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
