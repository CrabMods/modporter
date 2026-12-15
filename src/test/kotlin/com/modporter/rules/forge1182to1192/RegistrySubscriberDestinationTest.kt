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

            @SubscribeEvent(receiveCanceled = true)
            public void received(RegistryEvent.Register<Item> event) {
                count++;
            }
        }
    """.trimIndent()

    private val stock = "net.minecraftforge.registries"
    private val eventRefusal = "authored source declares the target Forge registry event owner"
    private val keyRefusal = "authored source declares the Forge registry key owner"

    private fun checkOwner(sourceSet: String, owner: String, type: String, refusal: String?) {
        val listener = project.resolve("src/main/java/example").createDirectories().resolve("Notice.java")
        val declaration = project.resolve("src/$sourceSet/java").resolve(owner.replace('.', '/'))
            .createDirectories().resolve("$type.java")
        val local = "package $owner; public final class $type { public int sourceCount; }"
        listener.writeText(source)
        declaration.writeText(local)

        val pass = ForgeRegistrySubscribers()
        val preview = pass.analyze(project)
        assertEquals(source, listener.readText())
        assertEquals(local, declaration.readText())
        assertEquals(preview, pass.apply(project))
        assertEquals(local, declaration.readText())
        if (refusal != null) {
            assertEquals(0, preview.changeCount)
            assertTrue(preview.skipped.single().contains(refusal))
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

    @Test fun refusesProjectDestinationInMain() = checkOwner("main", stock, "RegisterEvent", eventRefusal)
    @Test fun refusesProjectDestinationInGenerated() = checkOwner("generated", stock, "RegisterEvent", eventRefusal)
    @Test fun acceptsSameSimpleNameInOtherPackage() = checkOwner("generated", "other.registries", "RegisterEvent", null)

    @Test fun refusesKeyOwnerInMain() = checkOwner("main", stock, "ForgeRegistries", keyRefusal)
    @Test fun refusesKeyOwnerInGenerated() = checkOwner("generated", stock, "ForgeRegistries", keyRefusal)
    @Test fun acceptsKeyOwnerNameInOtherPackage() = checkOwner("generated", "other.registries", "ForgeRegistries", null)
}
