package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeTypedClientConnectionPassTest {
    @TempDir lateinit var temp: Path

    @Test fun preservesNativeReferenceAndEvaluation() {
        val (pass, root) = fixture()
        val original = """
            package alpha;
            import net.minecraft.client.entity.EntityPlayerSP;
            import net.minecraft.client.network.NetHandlerPlayClient;
            final class Case {
                private EntityPlayerSP evaluated(EntityPlayerSP player) { return player; }
                NetHandlerPlayClient read(EntityPlayerSP player) { return evaluated(player).sendQueue; }
            }
        """.trimIndent()
        val file = source(root, original)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(1, result.acceptedMatches.size, result.toString())
        assertEquals(original.replace(").sendQueue", ").connection"), Files.readString(file))
    }

    @Test fun authoredHomonymIsNotRewritten() {
        val (pass, root) = fixture()
        val original = """
            package beta;
            final class Case {
                final Object sendQueue = this;
                Object own(Case other) { return other.sendQueue; }
                Object nativeRead(net.minecraft.client.entity.EntityPlayerSP player) { return player.sendQueue; }
            }
        """.trimIndent()
        val file = source(root, original)
        val result = pass.apply(root)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(1, result.acceptedMatches.size, result.toString())
        assertEquals(original.replace("player.sendQueue", "player.connection"), Files.readString(file))
    }

    @Test fun holdsOpenLegacySendRatherThanPartiallyApplyingFieldRead() {
        val (pass, root) = fixture()
        val original = """
            package gamma;
            import net.minecraft.client.entity.EntityPlayerSP;
            import net.minecraft.network.Packet;
            final class Case {
                void send(EntityPlayerSP p, Packet packet) { p.sendQueue.addToSendQueue(packet); }
            }
        """.trimIndent()
        val file = source(root, original)
        val result = pass.apply(root)
        assertEquals(0, result.changeCount, result.toString())
        assertTrue(result.errorCount > 0 || result.refusals.isNotEmpty(), result.toString())
        assertEquals(original, Files.readString(file))
    }

    private fun source(root: Path, bytes: String): Path = root.resolve("src/main/java/Case.java").also {
        Files.createDirectories(it.parent)
        Files.writeString(it, bytes)
    }

    private fun fixture(): Pair<ForgeTypedClientConnectionPass, Path> {
        val old = System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target = System.getenv("MODPORTER_FORGE1122_CLIENT_NAMED_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(), "exact old and target client SDKs not configured")
        val selector = temp.resolve("profile")
        Files.writeString(selector, "${ForgeTypedClientConnectionPass.profile}\n$old\n$target\n")
        return ForgeTypedClientConnectionPass(selector) to temp.resolve("project").toAbsolutePath()
    }
}
