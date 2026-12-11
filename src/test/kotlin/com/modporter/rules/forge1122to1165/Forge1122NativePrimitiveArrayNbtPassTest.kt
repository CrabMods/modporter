package com.modporter.rules.forge1122to1165

import com.modporter.platforms.PlatformProfile
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativePrimitiveArrayNbtPassTest {
    @TempDir lateinit var tmp:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativePrimitiveArrayNbtPass.TARGET_ENV)
    private val guava=System.getenv(Forge1122NativePrimitiveArrayNbtPass.GUAVA_ENV)
    private val original="""
        import net.minecraft.nbt.NBTTagCompound;
        class Probe {
         int[] ints(int[] values) {
          NBTTagCompound t=new NBTTagCompound();
          t.setIntArray("k",values);
          int[] out=t.getIntArray("k");
          if(out!=values)throw new AssertionError();
          if(out!=null&&out.length!=0)out[0]^=91;
          return out;
         }
         byte[] bytes(byte[] values) {
          NBTTagCompound t=new NBTTagCompound();
          t.setByteArray("b",values);
          return t.getByteArray("b");
         }
        }
    """.trimIndent()
    private fun put(root:Path,raw:String):Path {
        val file=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,raw)
        return file
    }
    @Test fun `closed fresh compound updates only actual array setter and nested type tokens`() {
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val file=put(tmp,original)
        val pass=Forge1122NativePrimitiveArrayNbtPass(source,target,guava,null)
        val dry=pass.analyze(tmp)
        assertEquals(1,dry.changes.size,dry.toString())
        assertEquals(original,Files.readString(file))
        val changed=pass.apply(tmp)
        assertEquals(1,changed.changes.size,changed.toString())
        assertEquals(original.replace("NBTTagCompound","CompoundNBT").replace("setIntArray","putIntArray")
            .replace("setByteArray","putByteArray"),Files.readString(file))
    }
    @Test fun `both array arms bind the same target overload without changing lazy selection`() {
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val candidate=original.replace("ints(int[] values)","ints(int[] values,boolean preserve)")
            .replace("setIntArray(\"k\",values)","setIntArray(\"k\",preserve?values:new int[0])")
        val file=put(tmp,candidate)
        val result=Forge1122NativePrimitiveArrayNbtPass(source,target,guava,null).apply(tmp)
        assertEquals(1,result.changes.size,result.toString())
        assertTrue(Files.readString(file).contains("putIntArray(\"k\",preserve?values:new int[0])"))
    }
    @Test fun `bare null foreign receiver source escape and unrelated compound behavior do not write`() {
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val pass=Forge1122NativePrimitiveArrayNbtPass(source,target,guava,null)
        val cases=listOf(
            original.replace("setIntArray(\"k\",values)","setIntArray(\"k\",null)"),
            original.replace("ints(int[] values)","ints(int[] values,NBTTagCompound input)")
                .replaceFirst("t=new NBTTagCompound()","t=input"),
            original.replace("int[] out=","Object alias=t;int[] out="),
            original.replace("int[] out=","t.setInteger(\"other\",0);int[] out="),
            original.replace("int[] out=","java.util.Collections.singleton(t);int[] out="),
            original.replace("class Probe {","class Probe { NBTTagCompound retained;"),
        )
        cases.forEachIndexed { i,raw ->
            val root=Files.createDirectory(tmp.resolve("negative"+i))
            val file=put(root,raw)
            val result=pass.apply(root)
            assertTrue(result.changes.isEmpty(),result.toString())
            assertTrue(result.errors.isEmpty(),result.toString())
            assertEquals(raw,Files.readString(file))
        }
    }
    @Test fun `unsupported loader or Java profile leaves ownership in normal legacy pass even with environment set`() {
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val route=MigrationRoute("forge-1.12.2-to-forge-1.16.5","forge@1.12.2","forge@1.16.5",
            listOf("forge1122-forge1165"),"fixture",RouteStatus.EXPERIMENTAL)
        val old=PlatformProfile("forge@1.12.2",8,"mcp","14.23.5.2859")
        val baseline=Files.createDirectory(tmp.resolve("baseline"))
        val baseFile=put(baseline,original)
        val base=Forge1122NbtCompoundPass(sdk=source).apply(baseline)
        assertTrue(base.changes.isNotEmpty(),base.toString())
        for (profile in listOf(PlatformProfile("forge@1.16.5",8,"mcp","36.2.41"),
            PlatformProfile("forge@1.16.5",17,"mcp","36.2.42"))) {
            val dir=Files.createDirectory(tmp.resolve("unsupported-"+profile.javaRelease))
            val file=put(dir,original)
            val passes=Forge1122To1165RulePackProvider().create(MigrationContext(route,old,profile,allowExperimental=true),PipelineOptions())
            assertTrue(passes.none {it is Forge1122NativePrimitiveArrayNbtPass})
            val result=passes.filterIsInstance<Forge1122NbtCompoundPass>().single().apply(dir)
            assertEquals(base.changes.size,result.changes.size,result.toString())
            assertEquals(Files.readString(baseFile),Files.readString(file))
        }
    }
    @Test fun `default and wrong target pin leave bytes untouched`() {
        val file=put(tmp,original)
        assertTrue(Forge1122NativePrimitiveArrayNbtPass(null,null,null,null).apply(tmp).changes.isEmpty())
        assumeTrue(source!=null&&guava!=null)
        assertTrue(Forge1122NativePrimitiveArrayNbtPass(source,source,guava,null).apply(tmp).changes.isEmpty())
        assertEquals(original,Files.readString(file))
    }
}
