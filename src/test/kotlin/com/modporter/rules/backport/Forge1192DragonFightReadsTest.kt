package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192DragonFightReadsTest {
    @TempDir lateinit var root: Path
    private val gate = Forge1192DragonFightReads
    private val base get() = root.resolve("src/main/java/witness")
    private val reads get() = base.resolve("LevelFacts.java")
    private val entry get() = base.resolve("LevelViews.java")
    private val facts = """
        package witness;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.level.dimension.end.EndDragonFight;
        public final class LevelFacts {
            public static EndDragonFight query(ServerLevel level) {
                if (level == null) throw new IllegalArgumentException("level");
                return level.getDragonFight();
            }
            public static boolean empty(ServerLevel other) {
                if (other == null) { return true; }
                return other.getDragonFight() == null;
            }
        }
    """.trimIndent()
    private val service = """
        package witness;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.level.dimension.end.EndDragonFight;
        import net.minecraft.world.level.Level;
        public final class LevelViews {
            public static final class Session implements AutoCloseable {
                private final ServerLevel source;
                public Session(ServerLevel level) { this.source = level; }
                private EndDragonFight check() {
                    if (source.dimension() != Level.END || source.getDragonFight() == null) {
                        return null;
                    }
                    EndDragonFight current = source.getDragonFight();
                    return current;
                }
                public EndDragonFight read() { return check(); }
                @Override public void close() {}
            }
        }
    """.trimIndent()
    private val branch = """
        package witness;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.server.level.ServerPlayer;
        public final class SessionBar {
            public static void join(ServerLevel server, ServerPlayer player) {
                if (server == null) return;
                if (server.getDragonFight() != null) {
                    server.getDragonFight().addPlayer(player);
                }
            }
        }
    """.trimIndent()

    private fun setup(a: String = facts, b: String = service) {
        base.createDirectories()
        reads.writeText(a)
        entry.writeText(b)
    }

    private fun unchanged(a: String = facts, b: String = service) {
        setup(a, b)
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val dry = gate.analyze(root)
        assertTrue(dry.refusals.isNotEmpty() && dry.changes.isEmpty(), a + b)
        val result = gate.apply(root)
        assertTrue(result.changes.isEmpty())
        assertEquals(dry.refusals, result.refusals)
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
    }

    @Test fun preservesEachReadAndNullChecksWithoutHoisting() {
        val original = service.replace("    ", "\t").replace("\n", "\r\n")
        val plain = facts.replace("level.getDragonFight()", "level. /* info */ getDragonFight()")
        setup(plain, original)
        val before = Forge1192JavaSources.snapshotWithPeers(root)
        val dry = gate.analyze(root)
        assertEquals(4, dry.changes.size, dry.refusals.toString())
        assertEquals(before, Forge1192JavaSources.snapshotWithPeers(root))
        val wet = gate.apply(root)
        assertEquals(dry.changes, wet.changes)
        assertEquals(original.replace("getDragonFight", "dragonFight"), entry.readText())
        assertEquals(plain.replace("getDragonFight", "dragonFight"), reads.readText())
        assertTrue(gate.apply(root).changes.isEmpty())
    }

    @Test fun nativeBossBarUseMustImmediatelyFollowTheSameSlotCheck() {
        for (verb in listOf("addPlayer", "removePlayer")) {
            val raw = branch.replace("addPlayer", verb)
            setup(b = raw)
            assertEquals(4, gate.apply(root).changes.size)
            assertEquals(raw.replace("getDragonFight", "dragonFight"), entry.readText())
        }
        for ((before, after) in listOf(
            "!= null" to "== null",
            "addPlayer(player)" to "addPlayer(load())",
            "addPlayer(player)" to "run(player)",
            "server.getDragonFight().addPlayer" to "other.getDragonFight().addPlayer",
            "server.getDragonFight().addPlayer" to "check(); server.getDragonFight().addPlayer",
            "if (server.getDragonFight() != null)" to "if (active)"
        )) unchanged(b = branch.replace(before, after))
    }

    @Test fun rejectsUnboundedReceiversAndNullableDispatch() {
        for ((before, after) in listOf(
            "level == null" to "level != null",
            "throw new IllegalArgumentException(\"level\")" to "observe(level)",
            "return level." to "level = replacement; return level.",
            "level.getDragonFight()" to "level.getDragonFight().getDragonUUID()",
            "level.getDragonFight()" to "level.getDragonFight(0)",
            "level.getDragonFight()" to "level::getDragonFight",
            "level.getDragonFight()" to "load(level).getDragonFight()",
            "return level." to "level.setDragonFight(null); return level.",
            "ServerLevel level" to "Object level",
            "net.minecraft.server.level.ServerLevel" to "foreign.ServerLevel",
            "LevelFacts {" to "LevelFacts extends Other {"
        )) unchanged(a = facts.replace(before, after))
    }

    @Test fun rejectsUnstableGuardsAndBindings() {
        for ((before, after) in listOf(
            "private final ServerLevel" to "private ServerLevel",
            "private final ServerLevel" to "protected final ServerLevel",
            "Session implements" to "Session extends Base implements",
            "static final class Session" to "final class Session",
            "private EndDragonFight check()" to "private EndDragonFight check(ServerLevel source)",
            "source.dimension() != Level.END || " to "",
            "Level.END || " to "Level.END && ",
            "EndDragonFight current" to "var current"
        )) unchanged(b = service.replace(before, after))
    }

    @Test fun rejectsPeersAndVirtualDispatch() {
        val peer = root.resolve("src/test/java/Some.java")
        peer.parent.createDirectories()
        for (text in listOf(
            "package net.minecraft.server.level; class ServerLevel {}",
            "package net.minecraft.world.level.dimension.end; class EndDragonFight {}",
            "class Custom extends ServerLevel { EndDragonFight getDragonFight(){ return null; } }",
            "class Custom extends ServerLevel { EndDragonFight dragonFight(){ return null; } }",
            "record Hook(EndDragonFight dragonFight) {}",
            "@Mixin(ServerLevel.class) class Extra {}",
            "class Broken {"
        )) {
            peer.writeText(text)
            unchanged()
            peer.deleteIfExists()
        }
    }
}
