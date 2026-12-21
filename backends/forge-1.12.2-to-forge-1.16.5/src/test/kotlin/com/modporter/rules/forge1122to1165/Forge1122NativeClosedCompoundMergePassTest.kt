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

class Forge1122NativeClosedCompoundMergePassTest {
    @TempDir lateinit var tmp:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeClosedCompoundMergePass.TARGET_ENV)
    private val original="""
        import net.minecraft.nbt.NBTTagCompound;
        class Probe{
         int count;
         int val(int x){count++;return x;}
         int run(int a,int b){
          NBTTagCompound dst=new NBTTagCompound();
          NBTTagCompound src=new NBTTagCompound();
          NBTTagCompound keep=new NBTTagCompound();
          NBTTagCompound gain=new NBTTagCompound();
          keep.setInteger("existing",val(a));
          gain.setInteger("added",val(b));
          dst.setTag("nested",keep);
          src.setTag("nested",gain);
          dst.merge(src);
          return dst.getCompoundTag("nested").getInteger("existing") ^ dst.getCompoundTag("nested").getInteger("added");
         }
        }
    """.trimIndent()
    private fun put(root:Path,raw:String):Path {
        val file=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent);Files.writeString(file,raw)
        return file
    }
    @Test fun `owned nested compounds use ordered merge and scalar projection`() {
        assumeTrue(source!=null&&target!=null)
        val file=put(tmp,original)
        val pass=Forge1122NativeClosedCompoundMergePass(source,target,null)
        val planned=pass.analyze(tmp)
        assertEquals(1,planned.changes.size,planned.toString());assertEquals(original,Files.readString(file))
        val result=pass.apply(tmp)
        assertEquals(1,result.changes.size,result.toString())
        assertEquals(original.replace("NBTTagCompound","CompoundNBT").replace("setInteger","putInt")
            .replace("setTag","put").replace("getCompoundTag","getCompound").replace("getInteger","getInt"),Files.readString(file))
    }
    @Test fun `self cycle shared child foreign roots and scoped order violations do not write`() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeClosedCompoundMergePass(source,target,null)
        val cases=listOf(original.replace("dst.merge(src)","dst.merge(dst)"),
            original.replace("src.setTag(\"nested\",gain);","src.setTag(\"nested\",gain);gain.setTag(\"cycle\",src);"),
            original.replace("src.setTag(\"nested\",gain)","src.setTag(\"nested\",keep)"),
            original.replace("run(int a,int b)","run(int a,int b,NBTTagCompound ext)").replace("dst.merge(src)","dst.merge(ext)"),
            original.replace("dst.merge(src);","if(a==0)dst.merge(src);"),
            original.replace("dst.merge(src);","Object alias=src;dst.merge(src);"))
        cases.forEachIndexed { i,raw ->
            val root=Files.createDirectory(tmp.resolve("bad"+i));val file=put(root,raw);val result=pass.apply(root)
            assertTrue(result.changes.isEmpty(),result.toString()); assertTrue(result.errors.isEmpty(),result.toString())
            assertEquals(raw,Files.readString(file))
        }
    }
    @Test fun `unsupported platform retains baseline compound ownership despite merge option`() {
        assumeTrue(source!=null&&target!=null)
        val route=MigrationRoute("forge-1.12.2-to-forge-1.16.5","forge@1.12.2","forge@1.16.5",
            listOf("forge1122-forge1165"),"fixture",RouteStatus.EXPERIMENTAL)
        val old=PlatformProfile("forge@1.12.2",8,"mcp","14.23.5.2859")
        val unsupported=PlatformProfile("forge@1.16.5",8,"mcp","36.2.41")
        val left=Files.createDirectory(tmp.resolve("baseline"));val right=Files.createDirectory(tmp.resolve("unsupported"))
        val first=put(left,original);val second=put(right,original)
        val base=Forge1122NbtCompoundPass(sdk=source).apply(left)
        assertTrue(base.changes.isNotEmpty(),base.toString())
        val passes=Forge1122To1165RulePackProvider().create(MigrationContext(route,old,unsupported,allowExperimental=true),PipelineOptions())
        assertTrue(passes.none {it is Forge1122NativeClosedCompoundMergePass})
        val result=passes.filterIsInstance<Forge1122NbtCompoundPass>().single().apply(right)
        assertEquals(base.changes.size,result.changes.size)
        assertEquals(Files.readString(first),Files.readString(second))
    }
    @Test fun `map merge is not a native candidate and unknown SDK does not install`() {
        val unrelated="import net.minecraft.nbt.NBTTagCompound; class Probe { void m(java.util.Map<String,Integer> x){ x.merge(\"a\",1,Integer::sum); } }"
        assertTrue(!Forge1122NativeClosedCompoundMergePass.candidate(unrelated))
        val file=put(tmp,original)
        assertTrue(Forge1122NativeClosedCompoundMergePass(null,null,null).apply(tmp).changes.isEmpty())
        assumeTrue(source!=null)
        val result=Forge1122NativeClosedCompoundMergePass(source,source,null).apply(tmp)
        assertTrue(result.changes.isEmpty(),result.toString());assertEquals(original,Files.readString(file))
    }
}
