package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class RegistrySubscriberGeneratedOwnerTest {
    @TempDir lateinit var root: Path

    private val observer = """
        package orchard;

        import net.minecraft.world.item.Item;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;

        final class Notice {
            private int count;

            @SubscribeEvent(receiveCanceled = true)
            public void received(RegistryEvent.Register<Item> event) {
                count++;
            }
        }
    """.trimIndent() + "\n"

    private fun checkOwner(namespace: String, expected: String) {
        val owner = root.resolve("src/generated/java/graph/RegistryEvent.java")
        val consumer = root.resolve("src/main/java/orchard/Notice.java")
        val declaration = """
            package $namespace;

            public class RegistryEvent {
                public static final class Register<T> {}
            }
        """.trimIndent() + "\n"
        Files.createDirectories(owner.parent)
        Files.createDirectories(consumer.parent)
        Files.writeString(owner, declaration)
        Files.writeString(consumer, observer)

        val pass = ForgeRegistrySubscribers()
        val preview = pass.analyze(root)
        assertEquals(observer, Files.readString(consumer))
        assertEquals(declaration, Files.readString(owner))
        if (expected == observer) {
            assertEquals(0, preview.changeCount)
            assertTrue(preview.skipped.single().contains("authored source declares"))
        } else {
            assertEquals(1, preview.changeCount)
            assertTrue(preview.skipped.isEmpty())
        }
        assertEquals(preview, pass.apply(root))
        assertEquals(expected, Files.readString(consumer))
        assertEquals(declaration, Files.readString(owner))
    }

    @Test fun generatedEventOwnerRetainsItsItemObserver() {
        checkOwner("net.minecraftforge.event", observer)
    }

    @Test fun anotherPackageDoesNotBlockTheNativeObserver() {
        val selector = "if (event != null && event.getRegistryKey() != " +
            "net.minecraftforge.registries.ForgeRegistries.Keys.ITEMS) return;"
        val expected = observer.replace("import net.minecraftforge.event.RegistryEvent;", "")
            .replace("RegistryEvent.Register<Item>", "net.minecraftforge.registries.RegisterEvent")
            .replace("        count++;", "        $selector\n        count++;")
        checkOwner("orchard.other", expected)
    }
}
