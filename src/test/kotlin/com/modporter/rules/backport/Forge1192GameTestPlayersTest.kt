package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192GameTestPlayersTest {
    @TempDir lateinit var root: Path
    private val gate = Forge1192GameTestPlayers
    private val path get() = root.resolve("src/main/java/verify/ActorTests.java")
    private fun put(source: String) {
        path.parent.createDirectories()
        path.writeText(source)
    }
    private val source = """
        package verify;

        import com.mojang.authlib.GameProfile;
        import io.netty.channel.embedded.EmbeddedChannel;
        import net.minecraft.gametest.framework.GameTest;
        import net.minecraft.gametest.framework.GameTestHelper;
        import net.minecraft.network.Connection;
        import net.minecraft.network.protocol.PacketFlow;
        import net.minecraft.server.level.ServerPlayer;
        import net.minecraft.world.InteractionHand;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.Items;
        import net.minecraftforge.gametest.GameTestHolder;
        import java.util.UUID;

        @GameTestHolder("testactors")
        public final class ActorTests {
            @GameTest(template = "empty")
            public static void survival(GameTestHelper context) {
                Player player = context.makeMockSurvivalPlayer();
                ItemStack item = new ItemStack(Items.APPLE, 3);
                player.setItemInHand(InteractionHand.MAIN_HAND, item);
                context.assertTrue(!player.isCreative() && !player.isSpectator(), "role");
                context.assertTrue(item == player.getMainHandItem(), "same stack");
                context.succeed();
            }

            @GameTest(template = "empty")
            public static void joined(GameTestHelper holder) {
                ServerPlayer visitor = connect(holder);
                holder.assertTrue(visitor.connection != null, "embedded connection");
                holder.succeed();
            }

            private static ServerPlayer connect(GameTestHelper current) {
                UUID name = UUID.randomUUID();
                ServerPlayer visitor = new ServerPlayer(
                        current.getLevel().getServer(),
                        current.getLevel(),
                        new GameProfile(name, "case" + name.toString().replace("-", "").substring(0, 7))
                );
                Connection link = new Connection(PacketFlow.SERVERBOUND);
                new EmbeddedChannel(link);
                current.getLevel().getServer().getPlayerList().placeNewPlayer(link, visitor);
                return visitor;
            }
        }
    """.trimIndent()

    @Test fun preserveRoleAndArgumentsAfterAssertions() {
        put(source.replace("\n", "\r\n"))
        assertEquals(4, Forge1192GameTestAssertions.apply(root).changes.size)
        val before = path.readText()
        val analyzed = gate.analyze(root)
        assertEquals(3, analyzed.changes.size)
        assertEquals(before, path.readText())
        assertEquals(analyzed.changes, gate.apply(root).changes)
        val after = path.readText()
        assertTrue(after.contains("boolean isCreative() { return false; }"))
        assertTrue(after.contains("boolean isSpectator() { return false; }"))
        assertTrue(after.contains("source.getLevel(), net.minecraft.core.BlockPos.ZERO, 0.0F"))
        assertTrue(after.contains("new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), \"test-mock-player\"), null)"))
        assertTrue(after.contains("substring(0, 7)), null\r\n        );"))
        assertTrue(after.contains("placeNewPlayer(link, visitor)"))
        assertFalse(after.contains(".makeMockPlayer("))
        assertFalse('\n' in after.replace("\r\n", ""))
        val again = gate.apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty())
        assertEquals(after, path.readText())
    }

    @Test fun literalNameAndRandomUuidRemainACallSitePair() {
        put(source.replace("UUID name = UUID.randomUUID();", "")
            .replace("name, \"case\" + name.toString().replace(\"-\", \"\").substring(0, 7)", "UUID.randomUUID(), \"fresh-test\""))
        assertEquals(3, gate.apply(root).changes.size)
        assertTrue(path.readText().contains("new GameProfile(UUID.randomUUID(), \"fresh-test\"), null\n        )"))
    }

    @Test fun noProfileGuessingAndNoPartialMockReplacement() {
        for ((from, to) in listOf(
            "new GameProfile(name," to "new GameProfile(UUID.randomUUID(),",
            "UUID.randomUUID()" to "UUID.fromString(\"other\")",
            "new GameProfile" to "new OtherProfile",
            "new EmbeddedChannel(link);" to "open(link);",
            "PacketFlow.SERVERBOUND" to "PacketFlow.CLIENTBOUND",
            "current.getLevel()," to "other.getLevel(),",
            "private static ServerPlayer" to "public static ServerPlayer",
            "connect(holder)" to "connect(null)",
            "context.makeMockSurvivalPlayer()" to "other.makeMockSurvivalPlayer()",
            "context.makeMockSurvivalPlayer()" to "context.makeMockSurvivalPlayer(1)",
            "item == player.getMainHandItem()" to "player.getClass() == Player.class",
            "public final class" to "public class",
            "UUID name" to "UUID java",
            "testactors" to "modporter\$survivalActor",
            "import java.util.UUID" to "import other.UUID",
            "import net.minecraft.server.level.ServerPlayer" to "import other.ServerPlayer"
        )) {
            val bad = source.replace(from, to)
            assertFalse(bad == source)
            put(bad)
            val result = gate.apply(root)
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty(), from)
            assertEquals(bad, path.readText())
        }
    }

    @Test fun ownerAndExternalCallsInOtherSourceSetsAreInTheProof() {
        put(source)
        val peer = root.resolve("src/extra/java/unrelated/Extra.java")
        peer.parent.createDirectories()
        for (other in listOf(
            "package net.minecraft.server.level; class ServerPlayer {}",
            "package com.mojang.authlib; class GameProfile {}",
            "package other; class Calls { void call(){ verify.ActorTests.survival(null); } }",
            "package other; class Own extends GameTestHelper {}",
            "package net.minecraft.world.entity.player; class Player {}"
        )) {
            peer.writeText(other)
            assertTrue(gate.apply(root).refusals.isNotEmpty(), other)
            assertEquals(source, path.readText())
        }
        peer.writeText("package other; class Player {}")
        // A held assertion pass on a second source root is not an actor pass.
        assertTrue(gate.apply(root).refusals.isNotEmpty())
        assertEquals(source, path.readText())
        val direct = source.lineSequence().joinToString("\n") { line ->
            val match = Regex("""^(\s*)(context|holder)\.assertTrue\((.*), ("[^"]+")\);$""").matchEntire(line)
            if (match == null) line else {
                val (space, owner, value, message) = match.destructured
                "$space" + "if (!($value)) $owner.fail($message);"
            }
        }
        assertFalse("assertTrue(" in direct)
        put(direct)
        assertEquals(3, gate.apply(root).changes.size)
        assertEquals("package other; class Player {}", peer.readText())
    }

    @Test fun inheritedMemberTypesCanHideTheInspectedPlayerOverload() {
        val reader = path.resolveSibling("LocalRead.java")
        val base = path.resolveSibling("ReadBase.java")
        val oneHop = source.replace("player.getMainHandItem()", "LocalRead.read(player)")
        val body = """
            package verify;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            public class LocalRead extends ReadBase {
                public static ItemStack read(Player actor) { return actor.getUseItem(); }
            }
        """.trimIndent()
        val parent = """
            package verify;
            import net.minecraft.world.item.ItemStack;
            public class ReadBase {
                public static class Player {
                    public ItemStack getUseItem() { return null; }
                }
                public static ItemStack read(net.minecraft.world.entity.player.Player unused) {
                    return inheritedMarker();
                }
                private static ItemStack inheritedMarker() { return null; }
            }
        """.trimIndent()
        put(oneHop)
        reader.writeText(body)
        base.writeText(parent)
        val dry = gate.analyze(root)
        assertEquals(0, dry.changes.size)
        assertEquals("forge1192-game-test-survival-actor", dry.refusals.single().ruleId)
        val applied = gate.apply(root)
        assertEquals(dry.refusals, applied.refusals)
        assertTrue(applied.changes.isEmpty())
        assertEquals(oneHop, path.readText())
        assertEquals(body, reader.readText())
        assertEquals(parent, base.readText())
    }

    @Test fun permitOneResolvedInventoryReadAndNoActorEscape() {
        val pathReader = path.resolveSibling("HeldItems.java")
        val read = """
            package verify;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            public class HeldItems {
                public static ItemStack read(Player actor) {
                    ItemStack active = actor.getUseItem();
                    if (!active.isEmpty()) return active;
                    return actor.getMainHandItem();
                }
            }
        """.trimIndent()
        val oneHop = source.replace("player.getMainHandItem()", "HeldItems.read(player)")
        put(oneHop)
        pathReader.writeText(read)
        val checked = gate.analyze(root)
        assertEquals(3, checked.changes.size)
        assertEquals(checked.changes, gate.apply(root).changes)
        assertTrue("HeldItems.read(player)" in path.readText())
        assertEquals(read, pathReader.readText())

        put(oneHop)
        for (bad in listOf(
            read.replace("return active;", "save(actor);"),
            read.replace("return active;", "return Ref.other(actor);"),
            read.replace("return active;", "return actor.getClass() == Player.class ? active : null;"),
            read.replace("actor.getUseItem()", "actor.getInventory().getSelected()"),
            read.replace("getMainHandItem()", "getMainHandItem(true)"),
            read.replace("public static", "public"),
            read.replace("public class HeldItems {", "public class HeldItems implements Other {"),
            read.replace("package verify;", "package missing;"),
            read.replace("import net.minecraft.world.entity.player.Player;", "import other.Player;")
        )) {
            pathReader.writeText(bad)
            assertTrue(gate.apply(root).refusals.isNotEmpty(), bad)
            assertEquals(oneHop, path.readText())
            assertEquals(bad, pathReader.readText())
        }
        pathReader.writeText(read)
        for (extra in listOf(
            "Object escape = player;",
            "Peer.send(player);",
            "Object[] snapshot = new Object[]{player};",
            "java.util.function.Supplier<ItemStack> operation = player::getUseItem;",
            "java.util.function.Supplier<ItemStack> operation = () -> player.getUseItem();",
            "player = null;",
            "var HeldItems = new Object();"
        )) {
            val bad = oneHop.replace("context.succeed();", "$extra context.succeed();")
            put(bad)
            assertTrue(gate.apply(root).refusals.isNotEmpty(), extra)
            assertEquals(bad, path.readText())
        }
    }
}
