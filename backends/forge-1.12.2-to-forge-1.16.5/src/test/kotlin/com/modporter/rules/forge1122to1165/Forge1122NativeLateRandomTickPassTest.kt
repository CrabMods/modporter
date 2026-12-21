package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1122NativeLateRandomTickPassTest {
    @TempDir lateinit var root: Path
    private val old get() = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get() = System.getenv(Forge1122NativeLateRandomTickPass.TARGET_ENV)
    private val source = """
        import net.minecraft.block.Block;
        import net.minecraft.block.material.Material;
        public final class Closed extends Block {
          private int trace;
          public Closed(Material m, boolean on) {
            super(m);
            trace = 1;
            setTickRandomly(first(on));
            trace = trace * 10 + 3;
          }
          private boolean first(boolean v) { trace = trace*10+(getTickRandomly()?9:2); return v; }
          public void turn(boolean b) { this.setTickRandomly(b); }
        }
    """.trimIndent() + "\n"
    private fun write(raw: String): Path {
        val f = root.resolve("src/main/java/Closed.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,raw)
        return f
    }
    private fun verifyPins() = assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank())
    @Test fun analyzesWithoutWritesAndAppliesLateOrder() {
        verifyPins()
        val f = write(source)
        val pass = Forge1122NativeLateRandomTickPass(old,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(source,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val text=Files.readString(f)
        assertTrue("super(net.minecraft.block.AbstractBlock.Properties.create(m))" in text)
        assertTrue(text.indexOf("trace = 1;") < text.indexOf("this.modporter\$lateRandomTick = first(on);"))
        assertTrue(text.indexOf("this.modporter\$lateRandomTick = first(on);") < text.indexOf("trace = trace * 10 + 3;"))
        assertTrue("@Override public boolean ticksRandomly(net.minecraft.block.BlockState state)" in text)
        assertFalse(".tickRandomly()" in text)
    }
    @Test fun openAuthorAndExternallyObservedOrConsumedSettersAreUnchanged() {
        verifyPins()
        val variants=listOf(
            source.replace("public final class","public class"),
            source.replace("private int trace;", "private int trace; public Block returnsOld(){ return setTickRandomly(true); }"),
            source.replace("private int trace;", "private int trace; public boolean read(Block b){return b.getTickRandomly();}"),
            source.replace("private int trace;", "private int trace; boolean read(){return needsRandomTick;}"),
            source.replace("private int trace;", "private int trace; private boolean modporter\$lateRandomTick;"),
            source.replace("private int trace;", "private int trace; public Closed(){ this(Material.ROCK,true); }"),
        )
        for(raw in variants) {
            val f = write(raw)
            assertTrue(Forge1122NativeLateRandomTickPass(old,target,null).apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun missingCapabilityOrWrongStockAbiNeverWrites() {
        verifyPins()
        val f=write(source)
        assertTrue(Forge1122NativeLateRandomTickPass(old,null,null).apply(root).changes.isEmpty())
        assertTrue(Forge1122NativeLateRandomTickPass(old,old,null).apply(root).changes.isEmpty())
        assertEquals(source,Files.readString(f))
    }
}
