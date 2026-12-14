package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class RegistrySubscriberDestinationTest {
    @TempDir lateinit var project: Path

    private val source = """
        package example;

        import net.minecraft.world.item.Item;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        public final class Notice {
            private int count;

            @SubscribeEvent
            public void received(RegistryEvent.Register<Item> event) {
                count++;
            }
        }
    """.trimIndent()

    private fun checkOwner(sourceSet: String, owner: String, blocked: Boolean) {
        val listener = project.resolve("src/main/java/example").createDirectories().resolve("Notice.java")
        val declaration = project.resolve("src/$sourceSet/java").resolve(owner.replace('.', '/'))
            .createDirectories().resolve("RegisterEvent.java")
        val local = "package $owner; public final class RegisterEvent { public int sourceCount; }"
        listener.writeText(source)
        declaration.writeText(local)

        val pass = ForgeRegistrySubscribers()
        val preview = pass.analyze(project)
        assertEquals(source, listener.readText())
        assertEquals(local, declaration.readText())
        assertEquals(preview, pass.apply(project))
        assertEquals(local, declaration.readText())
        if (blocked) {
            assertEquals(0, preview.changeCount)
            assertTrue(preview.skipped.single().contains("authored source declares the target Forge registry event owner"))
            assertEquals(source, listener.readText())
        } else {
            assertEquals(1, preview.changeCount)
            assertTrue(preview.skipped.isEmpty())
            val after = listener.readText()
            assertTrue(after.contains("received(net.minecraftforge.registries.RegisterEvent event)"))
            assertTrue(after.contains("event.getRegistryKey() != net.minecraftforge.registries.ForgeRegistries.Keys.ITEMS"))
            assertTrue(after.contains("count++;"))
        }
    }

    @Test fun refusesProjectDestinationInMain() = checkOwner("main", "net.minecraftforge.registries", true)
    @Test fun refusesProjectDestinationInGenerated() = checkOwner("generated", "net.minecraftforge.registries", true)
    @Test fun acceptsSameSimpleNameInOtherPackage() = checkOwner("generated", "other.registries", false)
}
