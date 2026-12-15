package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ForgePlayerLogoutObserverReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/departure/LogoutObservations.java" to "package grove.departure;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedeparture\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LogoutObservations {\n    @SubscribeEvent\n    public static void observeLogout(PlayerLoggedOutEvent event) {\n        Player subject = event.getPlayer();\n        LogoutObservations.record(subject);\n    }\n\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/departure/GroveDeparture.java" to "package grove.departure;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedeparture\")\npublic final class GroveDeparture {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/departure/LogoutObservations.java" to "package grove.departure;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedeparture\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LogoutObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeLogout(PlayerLoggedOutEvent event) {\n        Player subject = event.getPlayer();\n        LogoutObservations.record(subject);\n    }\n\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/departure/GroveDeparture.java" to "package grove.departure;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedeparture\")\npublic final class GroveDeparture {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/departure/LogoutObservations.java" to "package grove.departure;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedeparture\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LogoutObservations {\n    @SubscribeEvent\n    public static void observeLogout(PlayerLoggedOutEvent event) {\n        Player subject = event.getPlayer();\n        LogoutObservations.recordEvent(event);\n        LogoutObservations.record(subject);\n    }\n\n    private static void recordEvent(Object event) {}\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/departure/GroveDeparture.java" to "package grove.departure;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedeparture\")\npublic final class GroveDeparture {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/departure/LogoutObservations.java" to "package grove.departure;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedeparture\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LogoutObservations {\n    @SubscribeEvent\n    public static void observeLogout(PlayerLoggedOutEvent event) {\n        Player subject = event.getPlayer();\n        boolean alive = event.getEntity().isAlive();\n        LogoutObservations.record(subject);\n    }\n\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/departure/GroveDeparture.java" to "package grove.departure;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedeparture\")\npublic final class GroveDeparture {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/departure/LogoutObservations.java" to "package grove.departure;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedeparture\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LogoutObservations {\n    @SubscribeEvent\n    public static void observeLogout(PlayerLoggedOutEvent event) {\n        Player subject = event.getPlayer();\n        java.util.function.Supplier<Player> readPlayer = event::getPlayer;\n        Player deferred = readPlayer.get();\n        LogoutObservations.record(subject);\n    }\n\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/departure/GroveDeparture.java" to "package grove.departure;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedeparture\")\npublic final class GroveDeparture {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/departure/LogoutObservations.java" to "package grove.departure;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovedeparture\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LogoutObservations {\n    @SubscribeEvent\n    public static void observeLogout(PlayerLoggedOutEvent event) {\n        Player subject = event.getPlayer();\n        LogoutObservations.record(subject);\n    }\n\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/departure/GroveDeparture.java" to "package grove.departure;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovedeparture\")\npublic final class GroveDeparture {}\n",
            "src/main/java/grove/departure/Wiring.java" to "package grove.departure;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(LogoutObservations::observeLogout); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerLogoutObserverReads.select(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerLogoutObserverReads.select(context(), ForwardOutput(), true))
        assertNull(ForgePlayerLogoutObserverReads.select(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerLogoutObserverReads.select(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-logout-observer" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/departure/LogoutObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player logout observer subscriber; source retained") else emptyList(),
            a.skipped, label)
        paths.forEach { (file, text) -> kotlin.test.assertContentEquals(text.toByteArray(), Files.readAllBytes(file), label) }
        assertEquals(a, pass.apply(root), label)
        paths.forEach { (file, text) ->
            val expected = if (changes != 0 && root.relativize(file).toString() == callback)
                text.replace("event.getPlayer()", "event.getEntity()") else text
            kotlin.test.assertContentEquals(expected.toByteArray(), Files.readAllBytes(file), label)
        }
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
