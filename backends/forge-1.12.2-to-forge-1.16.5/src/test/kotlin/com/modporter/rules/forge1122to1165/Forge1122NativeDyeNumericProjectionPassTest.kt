package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeDyeNumericProjectionPassTest {
    @TempDir lateinit var tmp:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeDyeNumericProjectionPass.TARGET_ENV)
    private val original="""
        import net.minecraft.item.EnumDyeColor;
        class Probe {
         int memo;
         int arg(int x){memo++;return x;}
         int metadata(int x){return EnumDyeColor.byMetadata(arg(x)).getMetadata();}
         int rgb(int x){EnumDyeColor d=EnumDyeColor.byMetadata(arg(x));return d.getColorValue();}
         int silver(){return EnumDyeColor.SILVER.getColorValue();}
         int sequence(){
          int s=0;
          for(final EnumDyeColor d:EnumDyeColor.values())s=s*31+d.getMetadata()+d.getColorValue();
          return s;
         }
        }
    """.trimIndent()
    private fun put(dir:Path,raw:String):Path {
        val file=dir.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent);Files.writeString(file,raw);return file
    }

    @Test fun `metadata ordered enumeration and packed RGB retain a closed numeric scope`() {
        assumeTrue(source!=null&&target!=null)
        val file=put(tmp,original)
        val pass=Forge1122NativeDyeNumericProjectionPass(source,target,null)
        val dry=pass.analyze(tmp);assertEquals(1,dry.changes.size,dry.toString());assertEquals(original,Files.readString(file))
        val result=pass.apply(tmp);assertEquals(1,result.changes.size,result.toString())
        assertEquals(original.replace("EnumDyeColor","DyeColor").replace("byMetadata","byId")
            .replace("getMetadata","getId").replace("SILVER","LIGHT_GRAY"),Files.readString(file))
    }

    @Test fun `names damage array and escaped enum identity do not write`() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeDyeNumericProjectionPass(source,target,null)
        val cases=listOf(
            original.replace("int silver(){return EnumDyeColor.SILVER.getColorValue();}","String silver(){return EnumDyeColor.SILVER.name();}"),
            original.replace("byMetadata(arg(x))","byDyeDamage(arg(x))"),
            original.replace("int rgb(int x)","float[] rgb(int x)").replace("return d.getColorValue();","return d.getColorComponentValues();"),
            original.replace("return d.getColorValue();","java.util.Collections.singleton(d);return d.getColorValue();"),
            original.replace("int memo;","int memo; static int risk=EnumDyeColor.RED.getColorValue();"))
        cases.forEachIndexed { i,raw->
            val dir=Files.createDirectory(tmp.resolve("negative"+i))
            val file=put(dir,raw);val denied=pass.apply(dir)
            assertTrue(denied.changes.isEmpty(),denied.toString());assertTrue(denied.errors.isEmpty(),denied.toString())
            assertEquals(raw,Files.readString(file))
        }
    }

    @Test fun `default wrong ABI and unused import do not write`() {
        val file=put(tmp,original)
        assertTrue(Forge1122NativeDyeNumericProjectionPass(null,null,null).apply(tmp).changes.isEmpty())
        assumeTrue(source!=null&&target!=null)
        assertTrue(Forge1122NativeDyeNumericProjectionPass(source,source,null).apply(tmp).changes.isEmpty())
        assertEquals(original,Files.readString(file))
        val dir=Files.createDirectory(tmp.resolve("unused"))
        val unused="import net.minecraft.item.EnumDyeColor; class Probe { int plain(){return 3;} }"
        val second=put(dir,unused)
        val result=Forge1122NativeDyeNumericProjectionPass(source,target,null).apply(dir)
        assertTrue(result.changes.isEmpty(),result.toString())
        assertEquals(unused,Files.readString(second))
    }
}
