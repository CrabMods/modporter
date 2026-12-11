package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeLateBlockFrictionPassTest {
    @TempDir lateinit var root: Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeLateRandomTickPass.FRICTION_TARGET_ENV)
    private fun write(raw:String,file:String="Carrier.java"):Path {
        val x=root.resolve("src/main/java").resolve(file)
        Files.createDirectories(x.parent)
        Files.writeString(x,raw)
        return x
    }
    private val template="""
        import net.minecraft.block.Block;
        import net.minecraft.block.material.Material;
        final class Carrier extends Block {
          private float before;
          public Carrier(Material m,float v) {
            super(m);
            before = slipperiness;
            this.slipperiness = v;
          }
          public float current() { return this.slipperiness; }
          public void turn(float v) { this.setDefaultSlipperiness(v); }
        }
    """.trimIndent()+"\n"
    private fun pins()=assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
    private fun pass()=Forge1122NativeLateRandomTickPass(old,null,null,null,target)
    @Test fun exactSelfFieldAndLegacySetterRebindWithoutHoisting() {
        pins()
        val f=write(template)
        assertEquals(1,pass().analyze(root).changes.size)
        assertEquals(template,Files.readString(f))
        assertEquals(1,pass().apply(root).changes.size)
        val out=Files.readString(f)
        assertTrue(out.indexOf("before = this.getSlipperiness();")<out.indexOf("this.modporter\$setLateFriction(v);"))
        assertTrue("super.getSlipperiness();" in out)
    }
    @Test fun fieldEscapesAndOtherWriteFormsStayUnchanged() {
        pins()
        for(input in listOf(
            template.replace("final class","public final class"),
            template.replace("return this.slipperiness","return ((Block)this).slipperiness"),
            template.replace("this.slipperiness = v;","this.slipperiness += v;"),
            template.replace("return this.slipperiness","return this.slipperiness = 0.2F"),
            template.replace("return this.slipperiness","return this.slipperiness++")
        )){
            val f=write(input)
            assertTrue(pass().apply(root).changes.isEmpty())
            assertEquals(input,Files.readString(f))
        }
    }
    @Test fun realSiblingUseOfPublicFieldBlocksTheFile() {
        pins()
        val f=write(template)
        val sibling="class User { float test(Carrier c) { return c.slipperiness; } }\n"
        val g=write(sibling,"User.java")
        assertTrue(pass().apply(root).changes.isEmpty())
        assertEquals(template,Files.readString(f))
        assertEquals(sibling,Files.readString(g))
    }
}
