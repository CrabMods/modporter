package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeClientDisconnectObserverTest {
    @TempDir lateinit var root: Path
    private val entry = """
        package orchard;
        import net.minecraftforge.fml.common.Mod;
        @Mod("orchard")
        public class Orchard {}
    """.trimIndent() + "\n"
    private val listener = """
        package orchard;
        import net.minecraftforge.api.distmarker.Dist;
        import net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedOutEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        @Mod.EventBusSubscriber(modid = "orchard", bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
        public class ClientHooks {
            private static final java.util.Set<String> OBSERVED = new java.util.HashSet<>();
            @SubscribeEvent
            public static void seenDisconnect(LoggedOutEvent unused) {
                OBSERVED.clear();
            }
            @SubscribeEvent
            public static void serverLeft(net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent event) {}
        }
    """.trimIndent() + "\n"

    private fun verify(
        accept: Boolean,
        source: String = listener,
        extra: Pair<String, String>? = null,
    ) {
        val hook = "src/main/java/orchard/ClientHooks.java"
        val leaves = linkedMapOf("src/main/java/orchard/Orchard.java" to entry, hook to source)
        if (extra != null) leaves[extra.first] = extra.second
        for ((path, body) in leaves) {
            val file = root.resolve(path)
            Files.createDirectories(file.parent)
            Files.writeString(file, body)
        }
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")),
            allowExperimental = true,
        )
        val pass = assertNotNull(ForgeClientDisconnectObserver.select(context, ForwardOutput(), false))
        val result = pass.analyze(root)
        for ((path, body) in leaves) assertEquals(body, Files.readString(root.resolve(path)))
        assertEquals(result, pass.apply(root))
        assertEquals(emptyList(), result.errors)
        if (accept) {
            assertEquals(listOf("LoggedOutEvent", "LoggedOutEvent"), result.changes.map { it.before })
            assertEquals(listOf("LoggingOut", "LoggingOut"), result.changes.map { it.after })
            assertEquals(List(2) { "forge-native-client-disconnect-observer" }, result.acceptedMatches)
            assertEquals(emptyList(), result.skipped)
            leaves[hook] = source.replace(".LoggedOutEvent;", ".LoggingOut;").replace("(LoggedOutEvent ", "(LoggingOut ")
        } else {
            assertEquals(emptyList(), result.changes)
            assertEquals(emptyList(), result.acceptedMatches)
            assertEquals(listOf("$hook: unproved stock client disconnect subscriber; source retained"), result.skipped)
        }
        for ((path, body) in leaves) assertEquals(body, Files.readString(root.resolve(path)))
    }

    @Test fun typedClientDisconnectTracksNoPayloadAndLeavesServerCallback() = verify(true)

    @Test fun observationOfEventObjectStaysWhole() =
        verify(false, source = listener.replace("OBSERVED.clear();", "OBSERVED.add(unused.toString());"))

    @Test fun explicitPriorityStaysWhole() =
        verify(false, source = listener.replace("@SubscribeEvent\n", "@SubscribeEvent(receiveCanceled = true)\n"))

    @Test fun crossedBusStaysWhole() =
        verify(false, source = listener.replace("Bus.FORGE", "Bus.MOD"))

    @Test fun manualRegistrationInAnotherFileStaysWhole() = verify(false,
        extra = "src/main/java/orchard/Manual.java" to
            "package orchard; public class Manual { Object listener = (java.util.function.Consumer<net.minecraftforge.client.event.ClientPlayerNetworkEvent.LoggedOutEvent>) ClientHooks::seenDisconnect; }")

    @Test fun generatedForgePeerStaysWhole() = verify(false,
        extra = "src/generated/java/net/minecraftforge/client/event/ClientPlayerNetworkEvent.java" to
            "package net.minecraftforge.client.event; public class ClientPlayerNetworkEvent { public static class LoggedOutEvent {} }")

    @Test fun nonemptyMixinOutsideHolderUsesExistingClosedCensus() = verify(false,
        extra = "src/main/java/orchard/Mixed.java" to
            "package orchard; @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.entity.npc.Villager.class) abstract class Mixed {}")

    @Test fun anotherEventUseInSameFileStaysWhole() =
        verify(false, source = listener.replace("public class ClientHooks {", "public class ClientHooks {\n    Class<?> type = LoggedOutEvent.class;"))
}
