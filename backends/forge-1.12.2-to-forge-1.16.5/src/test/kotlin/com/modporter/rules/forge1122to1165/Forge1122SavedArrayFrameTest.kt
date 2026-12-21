package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122SavedArrayFrameTest {
    @TempDir lateinit var root: Path
    private val base get() = root.resolve("src/main/java/other")
    private val key get() = root.resolve("src/main/resources/assets/other/lang/en_us.lang")
    private val target get() = key.resolveSibling("en_us.json")
    private val image = """
        package other;
        import net.minecraft.nbt.NBTTagCompound;
        import net.minecraft.nbt.NBTTagList;
        import net.minecraft.network.PacketBuffer;
        import net.minecraft.world.storage.WorldSavedData;
        public class Grid extends WorldSavedData {
            public static class Cell {
                public byte[] values = new byte[8];
                public void readFromNBT(NBTTagCompound from) { values = from.getByteArray("v"); }
                public void writeToNBT(NBTTagCompound to) { to.setByteArray("v", values); }
                public void get(PacketBuffer src) { src.readBytes(values); }
                public void send(PacketBuffer dst) { dst.writeBytes(values); }
            }
            public int version;
            public Cell[] cells = new Cell[0];
            public Grid(String name) { super(name); }
            @Override public void readFromNBT(NBTTagCompound from) {
                version = from.getInteger("revision");
                NBTTagList records = from.getTagList("parts", 10);
                int n = records.tagCount();
                cells = new Cell[n];
                for (int i=0; i<n; ++i) {
                    NBTTagCompound entry = records.getCompoundTagAt(i);
                    Cell cell = new Cell();
                    cell.readFromNBT(entry);
                    cells[i] = cell;
                }
            }
            @Override public NBTTagCompound writeToNBT(NBTTagCompound to) {
                to.setInteger("revision", version);
                NBTTagList records = new NBTTagList();
                for (Cell cell : cells) {
                    NBTTagCompound entry = new NBTTagCompound();
                    cell.writeToNBT(entry);
                    records.appendTag(entry);
                }
                to.setTag("parts", records);
                return to;
            }
            public void load(PacketBuffer src) {
                version = src.readInt();
                int n = src.readVarInt();
                cells = new Cell[n];
                for (int i=0; i<n; i++) {
                    Cell cell = new Cell();
                    cell.get(src);
                    cells[i] = cell;
                }
            }
            public void store(PacketBuffer dst) {
                dst.writeInt(version);
                dst.writeVarInt(cells.length);
                for (Cell cell : cells) cell.send(dst);
            }
        }
    """.trimIndent()

    private fun put(name: String, body: String) = Files.writeString(base.resolve("$name.java"), body)
    private fun text(name: String) = Files.readString(base.resolve("$name.java"))
    private fun migrate(value: String) = value.replace("NBTTagCompound", "CompoundNBT")
        .replace("NBTTagList", "ListNBT")
        .replace("getTagList", "getList").replace("tagCount", "size")
        .replace("getCompoundTagAt", "getCompound").replace("appendTag", "add")
        .replace("setTag", "put").replace("setByteArray", "putByteArray")
        .replace("getInteger", "getInt").replace("setInteger", "putInt")
        .replace("@Override public void readFromNBT", "@Override public void read")
        .replace("@Override public CompoundNBT writeToNBT", "@Override public CompoundNBT write")
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        Forge1122StableProducerPass("integral-tag-frames"), Forge1122ProjectLanguagesPass("closed")
    ))

    @BeforeEach fun prepare() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
            Forge1122StableProducerPass.OLD_NETTY, Forge1122StableProducerPass.STOCK_NETTY,
            Forge1122StockGeometryPass.GUAVA, Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null })
        Files.createDirectories(base)
        Files.createDirectories(key.parent)
        Files.writeString(key, "other.slot=Slot\n")
        put("Grid", image)
    }

    @Test fun bindTheActualOverridesButLeaveThePlainRowMethodsIntact() {
        val scan = pass().analyze(root)
        assertTrue(scan.refusals.isEmpty(), scan.toString())
        assertEquals(image, text("Grid"))
        assertFalse(Files.exists(target))
        val port = pass().apply(root)
        assertTrue(port.refusals.isEmpty(), port.toString())
        assertEquals(scan.changes.size, port.changes.size)
        assertEquals(migrate(image), text("Grid"))
        assertTrue(Files.exists(target))
        val again = pass().apply(root)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty(), again.toString())
    }

    private fun refuse(before: String, after: String) {
        val changed = image.replace(before, after)
        assertNotEquals(image, changed)
        put("Grid", changed)
        val port = pass().apply(root)
        assertTrue(port.refusals.isNotEmpty() && port.changes.isEmpty(), port.toString())
        assertEquals(changed, text("Grid"))
        assertTrue(Files.exists(key))
        assertFalse(Files.exists(target))
    }

    @Test fun listIdentityTypeAndCursorRemainBound() {
        refuse("getTagList(\"parts\", 10)", "getTagList(\"parts\", 8)")
        refuse("setTag(\"parts\"", "setTag(\"part\"")
        refuse("records.getCompoundTagAt(i)", "records.getCompoundTagAt(0)")
        refuse("records.appendTag(entry)", "records.appendTag(new NBTTagCompound())")
        refuse("return to;", "return new NBTTagCompound();")
    }

    @Test fun packetCountsAndRawRecordStorageCannotBeReencoded() {
        refuse("src.readVarInt()", "src.readInt()")
        refuse("cells.length", "cells.length+1")
        refuse("src.readBytes(values)", "values = src.readByteArray()")
        refuse("dst.writeBytes(values)", "dst.writeByteArray(values)")
        refuse("from.getByteArray(\"v\")", "from.getByteArray(\"v\").clone()")
        refuse("cell.get(src);", "cell.send(src);")
    }

    @Test fun rejectIncompleteOrExternalConsumptionAsOneProject() {
        refuse("new Cell[n]", "new Cell[n+1]")
        refuse("cells[i] = cell;", "cells[0] = cell;")
        refuse("cell.writeToNBT(entry)", "cell.writeToNBT(to)")
        refuse("to.setTag(\"parts\"", "to.setTag(\"revision\"")
        put("Grid", image)
        put("Call", "package other; public class Call { Grid.Cell row; }")
        val port = pass().apply(root)
        assertTrue(port.changes.isEmpty() && port.refusals.isNotEmpty(), port.toString())
        assertEquals(image, text("Grid"))
        assertTrue(Files.exists(key))
        assertFalse(Files.exists(target))
    }

    @Test fun earlierListBoundaryCanDeferOnlyToTheProvedWriter() {
        val bare = Forge1122NativeCompoundListPass(holdWhenUnselected = true)
        assertTrue(bare.apply(root).refusals.isNotEmpty())
        val integrated = Forge1122NativeCompoundListPass(holdWhenUnselected = true, savedFrames = pass())
        assertTrue(integrated.apply(root).let { it.changes.isEmpty() && it.errorCount == 0 })
        assertEquals(image, text("Grid"))
        assertTrue(Files.exists(key))
        assertFalse(Files.exists(target))

        val changed = image.replace("records.appendTag(entry)", "records.appendTag(new NBTTagCompound())")
        put("Grid", changed)
        val hold = integrated.apply(root)
        assertTrue(hold.changes.isEmpty() && hold.refusals.isNotEmpty(), hold.toString())
        assertEquals(changed, text("Grid"))
        assertTrue(Files.exists(key))
        assertFalse(Files.exists(target))
    }
}
