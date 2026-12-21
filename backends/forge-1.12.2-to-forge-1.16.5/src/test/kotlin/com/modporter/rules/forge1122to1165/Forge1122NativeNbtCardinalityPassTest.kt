package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeNbtCardinalityPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeNbtCardinalityPass.TARGET_ENV)
    private fun write(body:String, serializable:Boolean=false):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw="import net.minecraft.nbt.NBTTagCompound;\nclass Carrier"+
            (if(serializable) " implements java.io.Serializable" else "")+" {"+body+"}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun privateOwnedRootAndLocalCopyKeepCardinalityAndEffectOrder() {
        assumeTrue(source!=null&&target!=null)
        val (f,raw)=write("""
            private final NBTTagCompound root = new NBTTagCompound();
            boolean sample(String a,String b){
                this.root.setInteger(a,2);
                this.root.setBoolean(b,true);
                NBTTagCompound snapshot=this.root.copy();
                snapshot.removeTag(a);
                return snapshot.hasNoTags() || this.root.getSize()==0 || snapshot.hasKey(b,99);
            }
        """.trimIndent())
        val pass=Forge1122NativeNbtCardinalityPass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue(after.contains("private final net.minecraft.nbt.CompoundNBT root"))
        assertTrue(after.contains("this.root.putInt(a,2);"))
        assertTrue(after.contains("this.root.putBoolean(b,true);"))
        assertTrue(after.contains("snapshot=this.root.copy();"))
        assertTrue(after.contains("snapshot.remove(a);"))
        assertTrue(after.contains("snapshot.isEmpty() || this.root.size()==0 || snapshot.contains(b,99)"))
    }
    @Test fun borrowedTagsAliasesUnknownChildrenAndRawEscapesStayUnchanged() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeNbtCardinalityPass(source,target,null)
        for(body in listOf(
            "boolean f(NBTTagCompound x){NBTTagCompound t=x.copy();return t.hasNoTags();}",
            "public final NBTTagCompound t=new NBTTagCompound();boolean f(){return t.hasNoTags();}",
            "boolean f(){NBTTagCompound x=new NBTTagCompound();x.setTag(\"k\",new NBTTagCompound());return x.hasNoTags();}",
            "Object f(){NBTTagCompound x=new NBTTagCompound();return x.hasNoTags()?x:null;}",
            "boolean f(){NBTTagCompound x=new NBTTagCompound();NBTTagCompound y=x;return y.hasNoTags();}",
            "boolean f(){NBTTagCompound x=new NBTTagCompound();return x.hasNoTags()&&Carrier.class.getDeclaredFields().length>0;}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty(),body)
            assertEquals(raw,Files.readString(f))
        }
        val (f,raw)=write("private final NBTTagCompound t=new NBTTagCompound();boolean f(){return t.hasNoTags();}",true)
        assertTrue(pass.apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
    @Test fun wrongAndDisabledTargetDoNotWrite() {
        val (f,raw)=write("boolean f(){NBTTagCompound x=new NBTTagCompound();return x.hasNoTags();}")
        assertTrue(Forge1122NativeNbtCardinalityPass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeNbtCardinalityPass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
