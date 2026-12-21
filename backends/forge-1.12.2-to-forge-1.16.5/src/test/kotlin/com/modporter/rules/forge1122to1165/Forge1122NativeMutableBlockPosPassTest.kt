package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeMutableBlockPosPassTest {
    @TempDir lateinit var tmp:Path
    private val source=System.getenv(Forge1122NativeMutableBlockPosPass.SOURCE_ENV)
    private val target=System.getenv(Forge1122NativeMutableBlockPosPass.TARGET_ENV)
    private val guava=System.getenv(Forge1122NativeMutableBlockPosPass.GUAVA_ENV)

    private val base="""
        import net.minecraft.util.math.BlockPos;
        import net.minecraft.util.math.BlockPos.MutableBlockPos;
        class Probe {
            BlockPos f(int x,int y,int z) {
                MutableBlockPos p=new MutableBlockPos();
                p.setPos(x,y,z);
                BlockPos result=p.toImmutable();
                p.setPos(p.getX()+1,2,3);
                return result;
            }
        }
    """.trimIndent()

    private fun put(root:Path,raw:String):Path {
        val file=root.resolve("src/main/java/Probe.java")
        Files.createDirectories(file.parent)
        Files.writeString(file,raw)
        return file
    }

    @Test fun `analyze is dry and apply changes exactly nested name for local int mutator and snapshot`() {
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val file=put(tmp,base)
        val pass=Forge1122NativeMutableBlockPosPass(source,target,guava,null)
        val dry=pass.analyze(tmp)
        assertEquals(1,dry.changes.size,dry.toString())
        assertEquals(base,Files.readString(file))
        val result=pass.apply(tmp)
        assertEquals(1,result.changes.size,result.toString())
        assertEquals(base.replace("MutableBlockPos","Mutable"),Files.readString(file))
    }

    @Test fun `escapes mutation expressions entity overload and nested captures are held`() {
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val cases=listOf(
            base.replace("return result;","return p;"),
            base.replace("return result;","Object alias=p;return result;"),
            base.replace("return result;","java.util.function.IntSupplier read=()->p.getX();return result;"),
            base.replace("p.setPos(x,y,z);","p.setPos((net.minecraft.entity.Entity)null);"),
            base.replace("return result;","return p.setPos(1,2,3).toImmutable();"),
            base.replace("return result;","java.util.Collections.singleton(p);return result;"),
            base.replace("return result;","Class<?> c=MutableBlockPos.class;return result;")
        )
        val pass=Forge1122NativeMutableBlockPosPass(source,target,guava,null)
        cases.forEachIndexed { i,raw ->
            val root=Files.createDirectory(tmp.resolve("negative"+i))
            val file=put(root,raw)
            val result=pass.apply(root)
            assertTrue(result.changes.isEmpty(),result.toString())
            assertTrue(result.errors.isEmpty(),result.toString())
            assertEquals(raw,Files.readString(file))
        }
    }

    @Test fun `double setter keeps exact call and closed receiver`() {
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val double=base.replace("int x,int y,int z","double x,float y,long z")
        val file=put(tmp,double)
        val pass=Forge1122NativeMutableBlockPosPass(source,target,guava,null)
        assertEquals(1,pass.apply(tmp).changes.size)
        assertEquals(double.replace("MutableBlockPos","Mutable"),Files.readString(file))
        val forbidden=double.replace("p.setPos(x,y,z);",
            "java.util.Collections.singleton(p.setPos(x,y,z));")
        Files.writeString(file,forbidden)
        assertTrue(pass.apply(tmp).changes.isEmpty())
        assertEquals(forbidden,Files.readString(file))
    }

    @Test fun `mutable vector copy only admits a second owned receiver`() {
        assumeTrue(source!=null&&target!=null&&guava!=null)
        val copy=base.replace("p.setPos(x,y,z);",
            "MutableBlockPos q=new MutableBlockPos(x,y,z);p.setPos(q);q.setPos(q);")
        val file=put(tmp,copy)
        val pass=Forge1122NativeMutableBlockPosPass(source,target,guava,null)
        assertEquals(1,pass.apply(tmp).changes.size)
        assertEquals(copy.replace("MutableBlockPos","Mutable"),Files.readString(file))
        val forbidden=copy.replace("p.setPos(q);","p.setPos((BlockPos) null);")
        Files.writeString(file,forbidden)
        assertTrue(pass.apply(tmp).changes.isEmpty())
        assertEquals(forbidden,Files.readString(file))
    }

    @Test fun `default and incorrect source pin do not write`() {
        val file=put(tmp,base)
        assertTrue(Forge1122NativeMutableBlockPosPass(null,null,null,null).apply(tmp).changes.isEmpty())
        assumeTrue(target!=null&&guava!=null)
        assertTrue(Forge1122NativeMutableBlockPosPass(target,target,guava,null).apply(tmp).changes.isEmpty())
        assertEquals(base,Files.readString(file))
    }
}
