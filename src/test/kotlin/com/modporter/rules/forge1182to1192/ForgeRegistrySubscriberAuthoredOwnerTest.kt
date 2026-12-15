package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ForgeRegistrySubscriberAuthoredOwnerTest {
    @TempDir lateinit var project: Path

    @Test fun topLevelOwnerOutsideTheConsumerUnitMustRefuse() =
        assertHeld("package net.minecraftforge.event; public class RegistryEvent {}")

    @Test fun unicodeEscapesInTheDeclaredPackageAndTypeMustRefuse() =
        assertHeld("""package net.minecraftforge.e\u0076ent; public class Registry\u0045vent {}""")

    @Test fun differentPackageAndCommentDoNotRefuseNativeOwner() {
        val observer = fixture("""
            package author.api;
            // package net.minecraftforge.event; public class RegistryEvent {}
            public class RegistryEvent {}
        """.trimIndent())
        val result = ForgeRegistrySubscribers().apply(project)
        assertEquals(1, result.changeCount)
        assertTrue(result.skipped.isEmpty())
        assertTrue(observer.readText().contains("event.getRegistryKey() !="))
    }

    private fun assertHeld(declaration: String) {
        val observer = fixture(declaration)
        val before = observer.readText()
        val pass = ForgeRegistrySubscribers()
        for (result in listOf(pass.analyze(project), pass.apply(project))) {
            assertEquals(0, result.changeCount)
            assertTrue(result.skipped.single().contains("authored source declares"))
        }
        assertEquals(before, observer.readText())
    }

    private fun fixture(declaration: String): Path {
        val source = project.resolve("src/main/java").createDirectories()
        // Java compiler declarations, not paths, establish authority.
        source.resolve("unusual").createDirectories().resolve("RegistryEvent.java").writeText(declaration)
        return source.resolve("actual").createDirectories().resolve("Observer.java").also {
            it.writeText("""
                package actual;
                import net.minecraft.world.item.Item;
                import net.minecraftforge.event.RegistryEvent;
                import net.minecraftforge.eventbus.api.SubscribeEvent;
                final class Observer {
                    private int count;
                    @SubscribeEvent(receiveCanceled = true) public void observe(RegistryEvent.Register<Item> event) { count++; }
                }
            """.trimIndent())
        }
    }
}
