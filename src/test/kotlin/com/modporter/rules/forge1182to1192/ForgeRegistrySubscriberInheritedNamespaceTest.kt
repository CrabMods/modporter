package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ForgeRegistrySubscriberInheritedNamespaceTest {
    @TempDir lateinit var project: Path

    @Test fun inheritedValueInAnotherFilePreventsExpressionNamespaceRewrite() {
        val src=project.resolve("src/main/java").createDirectories()
        src.resolve("Holder.java").writeText("class Holder { protected final int net = 7; }")
        val old=source(" extends Holder")
        val subscriber=src.resolve("Receiver.java")
        subscriber.writeText(old)
        val output=ForgeRegistrySubscribers().apply(project)
        assertEquals(0,output.changeCount)
        assertEquals(old,subscriber.readText())
        assertTrue(output.skipped.single().contains("unproved inherited namespace"))
    }

    @Test fun noInheritedNamespaceMaintainsNormalRegistryKeySelector() {
        val subscriber=project.resolve("src/main/java").createDirectories().resolve("Receiver.java")
        subscriber.writeText(source(""))
        val output=ForgeRegistrySubscribers().apply(project)
        assertEquals(1,output.changeCount)
        assertTrue(output.skipped.isEmpty())
        assertTrue(subscriber.readText().contains("!= net.minecraftforge.registries.ForgeRegistries.Keys.ITEMS"))
    }

    private fun source(base:String)= """
        import net.minecraft.world.item.Item;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        final class Receiver$base {
            @SubscribeEvent(receiveCanceled = true) public void observe(RegistryEvent.Register<Item> event) {}
        }
    """.trimIndent()
}
