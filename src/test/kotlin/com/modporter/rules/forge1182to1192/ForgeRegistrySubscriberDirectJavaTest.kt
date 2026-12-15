package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ForgeRegistrySubscriberDirectJavaTest {
    @TempDir lateinit var project: Path

    @Test fun directThisNullPreservesBodyAndNativeSelection() {
        val out = migrate("void caller() { this.observe(null); }")
        assertTrue(out.contains("if (event != null && event.getRegistryKey() !="))
        assertTrue(out.contains("this.observe(null);"))
    }

    @Test fun stockDispatchStillTestsRegistryForNonNullEvents() {
        val out = migrate("""
            private void observe(String input) {}
            static final class Foreign {
                void observe(Object input) {}
                void caller() { this.observe(null); }
            }
        """.trimIndent())
        assertTrue(out.contains("if (event != null && event.getRegistryKey() != net.minecraftforge.registries.ForgeRegistries.Keys.ITEMS) return;"))
    }

    private fun migrate(extra: String): String {
        val subscriber = project.resolve("src/main/java").createDirectories().resolve("Receiver.java")
        subscriber.writeText("""
            import net.minecraft.world.item.Item;
            import net.minecraftforge.event.RegistryEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            final class Receiver {
                private int touched;
                @SubscribeEvent(receiveCanceled = true) public void observe(RegistryEvent.Register<Item> event) { touched++; }
                $extra
            }
        """.trimIndent())
        val output = ForgeRegistrySubscribers().apply(project)
        assertEquals(1, output.changeCount)
        assertTrue(output.skipped.isEmpty())
        return subscriber.readText()
    }
}
