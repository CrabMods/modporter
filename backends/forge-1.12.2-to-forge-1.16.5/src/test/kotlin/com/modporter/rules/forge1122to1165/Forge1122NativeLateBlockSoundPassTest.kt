package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeLateBlockSoundPassTest {
    @TempDir lateinit var root: Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val new get()=System.getenv(Forge1122NativeLateRandomTickPass.SOUND_TARGET_ENV)
    private fun write(raw:String):Path {
        val x=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(x.parent)
        Files.writeString(x,raw)
        return x
    }
    private val template="""
        import net.minecraft.block.Block;
        import net.minecraft.block.SoundType;
        import net.minecraft.block.material.Material;
        public final class Carrier extends Block {
          public Carrier(Material m) {
            super(m);
            setSoundType(SoundType.GROUND);
          }
          public SoundType current() { return getSoundType(); }
          public void clear() { setSoundType(null); }
        }
    """.trimIndent()+"\n"
    private fun pins()=assumeTrue(!old.isNullOrBlank()&&!new.isNullOrBlank())
    @Test fun soundOnlyRetainsExplicitNullAndNativeFallback() {
        pins()
        val f=write(template)
        val pass=Forge1122NativeLateRandomTickPass(old,null,null,new)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(template,Files.readString(f))
        val result=pass.apply(root)
        assertEquals(1,result.changes.size)
        val out=Files.readString(f)
        assertTrue("this.modporter\$setLateSound(null)" in out)
        assertTrue("this.modporter\$lateSoundAssigned ? this.modporter\$lateSoundValue : super.getSoundType(null)" in out)
        assertTrue("public net.minecraft.block.SoundType getSoundType(net.minecraft.block.BlockState state)" in out)
    }
    @Test fun mixedOptionsRequireBothAndCommitTogether() {
        pins()
        val input=template.replace("setSoundType(SoundType.GROUND);","setSoundType(SoundType.GROUND); setTickRandomly(true);")
        val f=write(input)
        for(pass in listOf(Forge1122NativeLateRandomTickPass(old,new,null,null),
                           Forge1122NativeLateRandomTickPass(old,null,null,new),
                           Forge1122NativeLateRandomTickPass(old,new,null,old))) {
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(input,Files.readString(f))
        }
        val out=Forge1122NativeLateRandomTickPass(old,new,null,new).apply(root)
        assertEquals(2,out.changes.size)
        assertTrue("this.modporter\$lateRandomTick = true;" in Files.readString(f))
    }
    @Test fun unprovedSoundValuesAndForeignOverrideDoNotWrite() {
        pins()
        for(input in listOf(
            template.replace("SoundType.GROUND", "SoundType.ANVIL"),
            template.replace("public final class", "public class"),
            template.replace("public void clear() { setSoundType(null); }","public void clear(SoundType external) { setSoundType(external); }"),
            template.replace("public SoundType current() { return getSoundType(); }",
                "@Override public SoundType getSoundType() { return SoundType.GLASS; }")
        )) {
            val f=write(input)
            assertTrue(Forge1122NativeLateRandomTickPass(old,null,null,new).apply(root).changes.isEmpty())
            assertEquals(input,Files.readString(f))
        }
    }
}
