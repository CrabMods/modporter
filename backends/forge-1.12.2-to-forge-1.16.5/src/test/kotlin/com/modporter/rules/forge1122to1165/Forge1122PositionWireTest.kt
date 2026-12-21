package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122PositionWireTest {
    @TempDir lateinit var root: Path
    private val frames get() = root.resolve("src/main/java/transfer/Points.java")
    private val lang get() = root.resolve("src/main/resources/assets/transfer/lang/en_us.lang")
    private val json get() = lang.resolveSibling("en_us.json")
    private val body = """
        package transfer;
        import io.netty.buffer.ByteBuf;
        import net.minecraft.util.math.BlockPos;
        import net.minecraftforge.fml.common.network.ByteBufUtils;
        public final class Points {
            public static BlockPos decode(ByteBuf stream) {
                final int east = ByteBufUtils.readVarInt(stream, 5);
                final int up = ByteBufUtils.readVarInt(stream, 5);
                final int south = ByteBufUtils.readVarInt(stream, 5);
                return new BlockPos(east, up, south);
            }
            public static void encode(ByteBuf sink, BlockPos coordinate) {
                ByteBufUtils.writeVarInt(sink, coordinate.getX(), 5);
                ByteBufUtils.writeVarInt(sink, coordinate.getY(), 5);
                ByteBufUtils.writeVarInt(sink, coordinate.getZ(), 5);
            }
        }
    """.trimIndent()
    private val profile = Forge1122StableProducerPass.POSITION_MODE
    private fun write(file: Path, source: String) {
        Files.createDirectories(file.parent)
        Files.writeString(file, source)
    }
    private fun pass(mode: String = profile) = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass(mode), Forge1122ProjectLanguagesPass("closed")))

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StableProducerPass.OLD_NETTY,
            Forge1122StableProducerPass.STOCK_NETTY, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null },
            "Both authenticated Netty inputs, stable-39 client, previous resource reader and stock controls required")
        write(frames, body)
        write(lang, "transfer.test=Point\n")
    }

    @Test fun transferAllBitsOfThreeIndependentSignedIntsInTheOriginalOrder() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(8, preview.changes.size)
        assertFalse(Files.exists(json))
        assertEquals(body, Files.readString(frames))
        val installed = pass().apply(root)
        assertEquals(7, installed.changes.count { it.file == frames })
        val post = Files.readString(frames)
        assertTrue("import net.minecraft.network.PacketBuffer;" in post)
        assertFalse("writeBlockPos" in post || "readBlockPos" in post)
        assertTrue("return new BlockPos(east, up, south);" in post)
        assertTrue("new PacketBuffer(sink).writeVarInt(coordinate.getY());" in post)
        assertTrue("final int south = new PacketBuffer(stream).readVarInt();" in post)
        assertTrue(Files.exists(json))
        val again = pass().apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty(), again.refusals.toString())
    }

    @Test fun smallerDynamicAndOutOfRangeCapsMustNotLoseValidation() {
        for (cap in listOf("0", "4", "6", "4 + 1", "Integer.SIZE / 6")) {
            val candidate = body.replace("getX(), 5", "getX(), $cap")
            write(frames, candidate)
            val held = pass().apply(root)
            assertTrue(held.changes.isEmpty() && held.refusals.isNotEmpty(), cap)
            assertEquals(candidate, Files.readString(frames))
            assertFalse(Files.exists(json))
        }
    }

    @Test fun reorderedLocalsGettersAndBufferAliasesCannotEnterThePacket() {
        for (candidate in listOf(
            body.replace("east, up, south", "south, east, up"),
            body.replace("getX()", "getY()"),
            body.replace("coordinate.getX()", "coordinate.getX() + 1"),
            body.replace("writeVarInt(sink,", "writeVarInt(sink.duplicate(),"),
            body.replace("readVarInt(stream,", "readVarInt(stream.copy(),"),
            body.replace("ByteBufUtils.writeVarInt", "((ByteBufUtils) null).writeVarInt"),
            body.replace("getX(), 5", "getX(), /* preserve this note */ 5"),
            body.replace("final int east", "stream.readByte(); final int east"),
        )) {
            write(frames, candidate)
            val held = pass().apply(root)
            assertTrue(held.refusals.isNotEmpty() && held.changes.isEmpty(), candidate)
            assertEquals(candidate, Files.readString(frames))
            assertFalse(Files.exists(json))
        }
    }

    @Test fun staleSourcesConsumersAndDuplicateProfilesHoldOtherOutputs() {
        val peer = frames.resolveSibling("Observer.java")
        write(peer, "package transfer; class Observer { Object type = Points.class; }")
        val held = pass().apply(root)
        assertTrue(held.refusals.isNotEmpty() && held.changes.isEmpty())
        Files.delete(peer)
        for (mode in listOf("$profile,$profile", "$profile,identity-serializer", "all")) {
            val invalid = pass(mode).apply(root)
            assertTrue(invalid.refusals.isNotEmpty() && invalid.changes.isEmpty())
        }
        assertEquals(body, Files.readString(frames))
        assertFalse(Files.exists(json))
    }
}
