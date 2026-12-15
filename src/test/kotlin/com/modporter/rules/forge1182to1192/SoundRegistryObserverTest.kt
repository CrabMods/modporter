package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class SoundRegistryObserverTest {
    @TempDir lateinit var project: Path

    private val file get() = project.resolve("src/main/java/example").createDirectories().resolve("Observer.java")
    private val pass = ForgeRegistrySubscribers()
    private val old = "RegistryEvent.Register<SoundEvent>"
    private val target = "net.minecraftforge.registries.RegisterEvent"
    private val selector =
        "if (event != null && event.getRegistryKey() != net.minecraftforge.registries.ForgeRegistries.Keys.SOUND_EVENTS) return;"

    private fun source(body: String = "reports++;") = """
        package example;

        import net.minecraft.sounds.SoundEvent;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;

        @Mod.EventBusSubscriber(modid = "example", bus = Mod.EventBusSubscriber.Bus.MOD)
        public final class Observer {
            private static int reports;
            @SubscribeEvent(receiveCanceled = true) public static void sounds($old event) {
                $body
            }
            static void direct() { sounds(null); }
        }
    """.trimIndent()

    private fun held(before: String) {
        file.writeText(before)
        val preview = pass.analyze(project)
        assertEquals(0, preview.changeCount)
        assertTrue(preview.skipped.isNotEmpty())
        assertEquals(before, file.readText())
        assertEquals(preview, pass.apply(project))
        assertEquals(before, file.readText())
    }

    @Test fun filtersOnlyTheSoundRegistryAndKeepsTheDirectNullCall() {
        val before = source().replace("\n", "\r\n")
        val after = before.replace("import net.minecraftforge.event.RegistryEvent;", "")
            .replace(old, target)
            .replace("reports++;", "$selector\r\n        reports++;")
        file.writeText(before)
        val preview = pass.analyze(project)
        assertEquals("forge-filtered-registry-subscriber", preview.changes.single().ruleId)
        assertTrue(preview.skipped.isEmpty())
        assertEquals(before, file.readText())
        assertEquals(preview, pass.apply(project))
        assertEquals(after, file.readText())
        assertEquals(0, pass.apply(project).changeCount)
        assertEquals(after, file.readText())
    }

    @Test fun eventAccessAndRegistrationBelongToOtherProofs() {
        held(source("event.getRegistry().getValues();"))
        held(source("event.getRegistry().register(chime);")
            .replace("private static int", "private static SoundEvent chime;\n    private static int"))
        held(source("java.util.function.Supplier<?> registry = event::getRegistry;"))
        held(source("reports += ev\u200Bent.getRegistry().getValues().size();"))
        held(source("ForgeRegistries.SOUND_EVENTS.getValues();")
            .replace("import net.minecraft.sounds", "import net.minecraftforge.registries.ForgeRegistries;\nimport net.minecraft.sounds"))
    }

    @Test fun requiresExplicitStockNamesAndModBus() {
        held(source().replace("net.minecraft.sounds.SoundEvent", "example.other.SoundEvent"))
        held(source().replace("net.minecraftforge.fml.common.Mod", "other.Mod"))
        held(source().replace("Bus.MOD", "Bus.FORGE"))
        held(source().replace("public static void sounds", "public void sounds"))
        held(source().replace("Observer {", "Observer extends Parent {"))
        held(source().replace("Observer {", "Observer { static int net;"))
        held(source().replace("Observer {", "Observer { static class SoundEvent {}"))
        held(source().replace("Observer {", "Observer { static void sounds(String other) {}"))
    }

    @Test fun platformOwnersInTheGeneratedGraphAreNotStock() {
        val name = project.resolve("src/generated/java/elsewhere").createDirectories().resolve("Authored.java")
        for ((pkg, type) in listOf(
            "net.minecraft.sounds" to "SoundEvent",
            "net.minecraftforge.registries" to "ForgeRegistries",
            "net.minecraftforge.registries" to "RegisterEvent",
            "net.minecraftforge.fml.common" to "Mod",
            "net.minecraftforge.eventbus.api" to "SubscribeEvent",
            "net.minecraftforge.event" to "RegistryEvent"
        )) {
            name.writeText("package $pkg; class $type {}")
            held(source())
        }
    }

    @Test fun oneUnprovedListenerKeepsTheWholeSourceUnchanged() {
        val item = "@SubscribeEvent(receiveCanceled = true) public static void items(RegistryEvent.Register<Item> item) { reports++; }"
        val both = source("event.getRegistry().getValues();")
            .replace("import net.minecraft.sounds", "import net.minecraft.world.item.Item;\nimport net.minecraft.sounds")
            .replace("private static int reports;", "private static int reports;\n    $item")
        held(both)
    }
}
