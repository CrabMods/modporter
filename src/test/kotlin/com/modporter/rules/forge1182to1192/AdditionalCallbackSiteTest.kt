package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Pass
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class AdditionalCallbackSiteTest {
    @TempDir lateinit var project: Path

    private fun source(name: String, text: String, root: String = "main"): Path =
        project.resolve("src/$root/java/orchard").createDirectories().resolve("$name.java").also { it.writeText(text) }

    private fun events() = ForgeEventAccessors().withDepartureCallbacks().withLevelNotifications().withInputCallbacks()

    private fun held(pass: Pass, name: String, text: String, family: String, wiring: String, root: String = "main") {
        val path = source(name, text)
        val companion = source("Install", wiring, root)
        val dry = pass.analyze(project)
        assertEquals(text, path.readText())
        assertEquals(0, dry.errorCount)
        assertEquals(0, dry.changeCount)
        assertEquals("src/main/java/orchard/$name.java: additional callback use is not proved safe for $family; subscribers unchanged",
            dry.skipped.single())
        assertEquals(dry, pass.apply(project))
        assertEquals(text, path.readText())
        assertEquals(wiring, companion.readText())
    }

    private fun registration(call: String) = """
        package orchard;
        import net.minecraftforge.eventbus.api.IEventBus;
        class Install {
            static void wire(IEventBus bus) {
                $call
            }
        }
    """.trimIndent()

    @Test fun aDefaultConsumerDoesNotInheritTheAnnotatedLeaveFlag() {
        held(events(), "Departures", leave, "EntityLeaveWorldEvent",
            registration("bus.register(Departures.class); bus.addListener(Departures::onLeave);"))
    }

    @Test fun aSingleAdditionalListenerHoldsTheLevelImportGroup() {
        held(events(), "LevelSessions", level, "WorldEvent", registration("bus.addListener(LevelSessions::opened);"))
    }

    @Test fun aGeneratedChunkConsumerHoldsBothChunkCallbacks() {
        held(events(), "RegionLedger", chunks, "ChunkEvent", registration("bus.addListener(RegionLedger::departed);"), "generated")
    }

    @Test fun forwardedKeyCannotRelyOnAnAnnotation() {
        held(events(), "HintRefresh", key, "KeyInputEvent",
            registration("bus.addListener((net.minecraftforge.client.event.InputEvent.KeyInputEvent k) -> HintRefresh.refresh(k));"),
            "generated")
    }

    @Test fun aGenericRegistrationMustRetainTheOldSoundParameter() {
        held(ForgeRegistrySubscribers(), "Counters", sound, "RegistryEvent.Register",
            registration("bus.addGenericListener(net.minecraft.sounds.SoundEvent.class, Counters::notice);"))
    }

    @Test fun aBoundInstanceListenerAlsoReliesOnTheGenericSignature() {
        held(ForgeRegistrySubscribers(), "Totals", item, "RegistryEvent.Register",
            registration("bus.addGenericListener(net.minecraft.world.item.Item.class, new Totals()::notice);"))
    }

    @Test fun aGenericMappingConsumerCannotBecomeAnOrdinaryEvent() {
        held(NativeMissingMappings(), "MappingAudit", mapping, "RegistryEvent.MissingMappings",
            registration("bus.addGenericListener(net.minecraft.world.item.Item.class, MappingAudit::missing);"))
    }

    @Test fun aGeneratedStaticImportCanForwardTheMapping() {
        held(NativeMissingMappings(), "MappingAudit", mapping, "RegistryEvent.MissingMappings", """
            package orchard;
            import static orchard.MappingAudit.missing;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.IEventBus;
            class Install {
                static void wire(IEventBus bus) {
                    bus.addGenericListener(Item.class, (RegistryEvent.MissingMappings<Item> event) -> missing(event));
                }
            }
        """.trimIndent(), "generated")
    }

    @Test fun annotationRegistrationAndANullArgumentDoNotForwardALiveEvent() {
        val before = registration("bus.register(Counters.class);")
        val wire = source("Install", before)
        val counter = source("Counters", sound)
        val pass = ForgeRegistrySubscribers()
        val result = pass.analyze(project)
        assertEquals(1, result.changeCount)
        assertEquals(0, result.errorCount)
        assertTrue(result.skipped.isEmpty())
        assertEquals(result, pass.apply(project))
        assertTrue(counter.readText().contains("notice(net.minecraftforge.registries.RegisterEvent event)"))
        assertTrue(counter.readText().contains("notice(null);"))
        assertEquals(before, wire.readText())
    }

    @Test fun explicitlyCancelableScrollRemainsAnIndependentCase() {
        val before = registration("bus.addListener(ScrollHints::observe);")
        val wire = source("Install", before)
        val path = source("ScrollHints", scroll)
        val pass = events()
        val result = pass.analyze(project)
        assertEquals(1, result.changeCount)
        assertEquals(0, result.errorCount)
        assertTrue(result.skipped.isEmpty())
        assertEquals(result, pass.apply(project))
        assertEquals(scroll.replace("InputEvent.MouseScrollEvent", "InputEvent.MouseScrollingEvent"), path.readText())
        assertEquals(before, wire.readText())
    }

    private val leave = """
        package orchard;

        import java.util.IdentityHashMap;
        import java.util.Map;
        import java.util.Set;
        import net.minecraft.world.entity.Entity;
        import net.minecraft.world.level.Level;
        import net.minecraftforge.event.entity.EntityLeaveWorldEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class Departures {
            static final Map<Level, Set<Entity>> tracked = new IdentityHashMap<>();

            @SubscribeEvent(receiveCanceled = true)
            public static void onLeave(EntityLeaveWorldEvent event) {
                Set<Entity> active = tracked.get(event.getWorld());
                if (active != null) active.remove(event.getEntity());
            }
        }
    """.trimIndent() + "\n"

    private val level = """
        package orchard;

        import java.util.IdentityHashMap;
        import java.util.Map;
        import net.minecraft.world.level.LevelAccessor;
        import net.minecraftforge.event.world.WorldEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class LevelSessions {
            static final Map<LevelAccessor, Integer> saves = new IdentityHashMap<>();

            @SubscribeEvent(receiveCanceled = true)
            public static void opened(WorldEvent.Load event) {
                LevelAccessor world = event.getWorld();
                if (world != null) saves.putIfAbsent(world, 0);
            }

            @SubscribeEvent(receiveCanceled = true)
            public static void written(WorldEvent.Save event) {
                LevelAccessor world = event.getWorld();
                if (saves.containsKey(world)) saves.put(world, saves.get(world) + 1);
            }

            @SubscribeEvent(receiveCanceled = true)
            public static void closed(WorldEvent.Unload event) {
                saves.remove(event.getWorld());
            }
        }
    """.trimIndent() + "\n"

    private val chunks = """
        package orchard;

        import java.util.IdentityHashMap;
        import java.util.Map;
        import net.minecraft.world.level.LevelAccessor;
        import net.minecraft.world.level.chunk.ChunkAccess;
        import net.minecraftforge.event.world.ChunkEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class RegionLedger {
            static final Map<LevelAccessor, Map<ChunkAccess, Boolean>> live = new IdentityHashMap<>();

            @SubscribeEvent(receiveCanceled = true)
            public static void arrived(ChunkEvent.Load added) {
                LevelAccessor level = added.getWorld();
                if (level != null) {
                    live.computeIfAbsent(level, key -> new IdentityHashMap<>()).put(added.getChunk(), true);
                }
            }

            @SubscribeEvent(receiveCanceled = true)
            public static void departed(ChunkEvent.Unload removed) {
                Map<ChunkAccess, Boolean> chunks = live.get(removed.getWorld());
                if (chunks != null) chunks.remove(removed.getChunk());
            }
        }
    """.trimIndent() + "\n"

    private val key = """
        package orchard;

        import net.minecraftforge.client.event.InputEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class HintRefresh {
            static boolean redraw;

            @SubscribeEvent(receiveCanceled = true)
            public static void refresh(InputEvent.KeyInputEvent event) {
                if (event.getAction() == 1) redraw = true;
            }
        }
    """.trimIndent()

    private val sound = """
        package orchard;

        import net.minecraft.sounds.SoundEvent;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.MOD)
        public final class Counters {
            private static int visits;
            @net.minecraftforge.eventbus.api.SubscribeEvent(receiveCanceled = true)
            public static void notice(RegistryEvent.Register<SoundEvent> event) {
                visits++;
            }
            static void direct() { notice(null); }
        }
    """.trimIndent() + "\n"

    private val item = """
        package orchard;

        import net.minecraft.world.item.Item;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class Totals {
            private int visits;
            @SubscribeEvent(receiveCanceled = true)
            public void notice(RegistryEvent.Register<Item> event) {
                visits++;
            }
            void direct() { this.notice(null); }
        }
    """.trimIndent() + "\n"

    private val mapping = """
        package orchard;

        import net.minecraft.world.item.Item;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.registries.ForgeRegistries;

        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class MappingAudit {
            @SubscribeEvent(receiveCanceled = true)
            public static void missing(RegistryEvent.MissingMappings<Item> event) {
                for (final RegistryEvent.MissingMappings.Mapping<Item> mapping : event.getAllMappings()) {
                    if (mapping.key != null) {
                        mapping.warn();
                    }
                }
            }
        }
    """.trimIndent() + "\n"

    private val scroll = """
        package orchard;

        import net.minecraftforge.client.event.InputEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class ScrollHints {
            static double delta, x, y;
            static boolean held;

            @SubscribeEvent
            public static void observe(InputEvent.MouseScrollEvent event) {
                delta = event.getScrollDelta();
                x = event.getMouseX();
                y = event.getMouseY();
                held = event.isLeftDown() || event.isMiddleDown() || event.isRightDown();
            }
        }
    """.trimIndent() + "\n"
}
