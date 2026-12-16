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

class ForgePlayerLoginObserverReadsTest {
    @TempDir lateinit var root: Path

    @Test
    fun originalPreservesExactBytesAndDisposition() = checkCase(
        "original", 1,
        mapOf(
            "src/main/java/grove/login/LoginObservations.java" to "package grove.login;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovelogin\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LoginObservations {\n    @SubscribeEvent\n    public static void observeLogin(PlayerLoggedInEvent event) {\n        Player subject = event.getPlayer();\n        LoginObservations.record(subject);\n    }\n\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/login/GroveLogin.java" to "package grove.login;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovelogin\")\npublic final class GroveLogin {}\n",
        ),
    )

    @Test
    fun explicitPreservesExactBytesAndDisposition() = checkCase(
        "explicit", 1,
        mapOf(
            "src/main/java/grove/login/LoginObservations.java" to "package grove.login;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovelogin\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LoginObservations {\n    @SubscribeEvent(receiveCanceled = true)\n    public static void observeLogin(PlayerLoggedInEvent event) {\n        Player subject = event.getPlayer();\n        LoginObservations.record(subject);\n    }\n\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/login/GroveLogin.java" to "package grove.login;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovelogin\")\npublic final class GroveLogin {}\n",
        ),
    )

    @Test
    fun escapePreservesExactBytesAndDisposition() = checkCase(
        "escape", 0,
        mapOf(
            "src/main/java/grove/login/LoginObservations.java" to "package grove.login;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovelogin\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LoginObservations {\n    @SubscribeEvent\n    public static void observeLogin(PlayerLoggedInEvent event) {\n        Player subject = event.getPlayer();\n        LoginObservations.recordEvent(event);\n        LoginObservations.record(subject);\n    }\n\n    private static void recordEvent(Object event) {}\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/login/GroveLogin.java" to "package grove.login;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovelogin\")\npublic final class GroveLogin {}\n",
        ),
    )

    @Test
    fun covariantPreservesExactBytesAndDisposition() = checkCase(
        "covariant", 0,
        mapOf(
            "src/main/java/grove/login/LoginObservations.java" to "package grove.login;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovelogin\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LoginObservations {\n    @SubscribeEvent\n    public static void observeLogin(PlayerLoggedInEvent event) {\n        Player subject = event.getPlayer();\n        boolean alive = event.getEntity().isAlive();\n        LoginObservations.record(subject);\n    }\n\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/login/GroveLogin.java" to "package grove.login;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovelogin\")\npublic final class GroveLogin {}\n",
        ),
    )

    @Test
    fun methodRefPreservesExactBytesAndDisposition() = checkCase(
        "methodRef", 0,
        mapOf(
            "src/main/java/grove/login/LoginObservations.java" to "package grove.login;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovelogin\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LoginObservations {\n    @SubscribeEvent\n    public static void observeLogin(PlayerLoggedInEvent event) {\n        Player subject = event.getPlayer();\n        java.util.function.Supplier<Player> readPlayer = event::getPlayer;\n        Player deferred = readPlayer.get();\n        LoginObservations.record(subject);\n    }\n\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/login/GroveLogin.java" to "package grove.login;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovelogin\")\npublic final class GroveLogin {}\n",
        ),
    )

    @Test
    fun manualPreservesExactBytesAndDisposition() = checkCase(
        "manual", 0,
        mapOf(
            "src/main/java/grove/login/LoginObservations.java" to "package grove.login;\n\nimport net.minecraft.world.entity.player.Player;\nimport net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent;\nimport net.minecraftforge.eventbus.api.SubscribeEvent;\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod.EventBusSubscriber(modid = \"grovelogin\", bus = Mod.EventBusSubscriber.Bus.FORGE)\npublic final class LoginObservations {\n    @SubscribeEvent\n    public static void observeLogin(PlayerLoggedInEvent event) {\n        Player subject = event.getPlayer();\n        LoginObservations.record(subject);\n    }\n\n    private static void record(Player subject) {}\n}\n",
            "src/main/java/grove/login/GroveLogin.java" to "package grove.login;\n\nimport net.minecraftforge.fml.common.Mod;\n\n@Mod(\"grovelogin\")\npublic final class GroveLogin {}\n",
            "src/main/java/grove/login/Wiring.java" to "package grove.login;\nimport net.minecraftforge.common.MinecraftForge;\nfinal class Wiring { static void attach() { MinecraftForge.EVENT_BUS.addListener(LoginObservations::observeLogin); } }\n",
        ),
    )

    @Test
    fun restrictedOrClaimedRouteDoesNotSelectThisPass() {
        assertNull(ForgePlayerLogoutObserverReads.selectLogin(context("1.18.1"), ForwardOutput(), true))
        assertNull(ForgePlayerLogoutObserverReads.selectLogin(context(), ForwardOutput(), true))
        assertNull(ForgePlayerLogoutObserverReads.selectLogin(context("1.18.1"), ForwardOutput(), false))
    }

    private fun checkCase(label: String, changes: Int, input: Map<String, String>) {
        val paths = input.mapKeys { (name, text) ->
            root.resolve(name).also { Files.createDirectories(it.parent); Files.writeString(it, text) }
        }
        val pass = assertNotNull(ForgePlayerLogoutObserverReads.selectLogin(context(), ForwardOutput(), false))
        val a = pass.analyze(root)
        assertEquals(changes, a.changes.size, label)
        assertEquals(emptyList(), a.errors, label)
        assertEquals(List(changes) { "forge-native-player-login-observer" }, a.acceptedMatches, label)
        val callback = "src/main/java/grove/login/LoginObservations.java"
        assertEquals(if (changes == 0) listOf("$callback: unproved stock player login observer subscriber; source retained") else emptyList(),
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
