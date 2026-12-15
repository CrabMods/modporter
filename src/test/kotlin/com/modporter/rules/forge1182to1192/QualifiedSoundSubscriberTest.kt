package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class QualifiedSoundSubscriberTest {
    @TempDir lateinit var root: Path
    private val file get() = root.resolve("src/main/java/observations").createDirectories().resolve("Notice.java")
    private val pass = ForgeRegistrySubscribers()
    private val marker = "@net.minecraftforge.eventbus.api.SubscribeEvent(receiveCanceled = true)"
    private val source = """
        package observations;
        import net.minecraft.sounds.SoundEvent;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.MOD)
        public final class Notice {
            static int count;
            $marker
            public static void update(RegistryEvent.Register<SoundEvent> event) {
                count++; /* non-consuming */
            }
            static void direct() { update(null); }
        }
    """.trimIndent()

    private fun held(before: String) {
        file.writeText(before)
        val preview = pass.analyze(root)
        assertEquals(0, preview.changeCount)
        assertTrue(preview.skipped.isNotEmpty())
        assertEquals(before, file.readText())
        assertEquals(preview, pass.apply(root))
        assertEquals(before, file.readText())
    }

    @Test fun exactSubscriptionKeepsTheAnnotationAndDirectDispatch() {
        val before = source.replace("\n", "\r\n")
        val guard = "if (event != null && event.getRegistryKey() != net.minecraftforge.registries.ForgeRegistries.Keys.SOUND_EVENTS) return;"
        val after = before.replace("import net.minecraftforge.event.RegistryEvent;", "")
            .replace("RegistryEvent.Register<SoundEvent>", "net.minecraftforge.registries.RegisterEvent")
            .replace("count++;", "$guard\r\n        count++;")
        file.writeText(before)
        val preview = pass.analyze(root)
        assertTrue(preview.skipped.isEmpty())
        assertEquals("forge-filtered-registry-subscriber", preview.changes.single().ruleId)
        assertEquals(before, file.readText())
        assertEquals(preview, pass.apply(root))
        assertEquals(after, file.readText())
        assertEquals(0, pass.apply(root).changeCount)
        assertEquals(after, file.readText())
    }

    @Test fun namesakesAndMarkersDoNotSupplyUnconditionalDelivery() {
        held(source.replace(marker, "@survey.SubscribeEvent"))
        held(source.replace(marker, "@SubscribeEvent"))
        held(source.replace(marker, "@net.minecraftforge.eventbus.api.SubscribeEvent"))
        held(source.replace(marker, marker.replace("true", "false")))
        held(source.replace(marker, "@Deprecated $marker"))
    }

    @Test fun namesAndImportsRemainUnambiguous() {
        held(source.replace("static int count;", "static int count; @interface SubscribeEvent {}"))
        held(source.replace("static int count;", "static int count; static int net;"))
        held(source.replace("package observations;", "package observations; import survey.SubscribeEvent;"))
        held(source.replace("package observations;", "package observations; import java.util.*;"))
    }

    @Test fun projectDefinedMarkerStillWins() {
        root.resolve("src/generated/java/net/minecraftforge/eventbus/api").createDirectories()
            .resolve("SubscribeEvent.java").writeText("package net.minecraftforge.eventbus.api; public @interface SubscribeEvent {}")
        held(source)
    }

    @Test fun requireTheSameModBusAndUnusedEvent() {
        held(source.replace("Bus.MOD", "Bus.FORGE"))
        held(source.replace("static void update", "void update"))
        held(source.replace("count++;", "event.getRegistry().getValues();"))
        held(source.replace("count++;", "/* observation */ count++;"))
    }

    @Test fun rejectOtherPayloadsAndMixedListeners() {
        held(source.replace("net.minecraft.sounds.SoundEvent", "net.minecraft.world.item.Item").replace("SoundEvent", "Item"))
        held(source.replace("net.minecraft.sounds.SoundEvent", "net.minecraft.world.entity.npc.VillagerProfession")
            .replace("SoundEvent", "VillagerProfession"))
        held(source.replace("static void direct()", "$marker public static void second(RegistryEvent.Register<SoundEvent> e) {} static void direct()"))
        held(source.replace("static void direct()", "@survey.SubscribeEvent public static void second(RegistryEvent.Register<SoundEvent> e) {} static void direct()"))
    }
}
