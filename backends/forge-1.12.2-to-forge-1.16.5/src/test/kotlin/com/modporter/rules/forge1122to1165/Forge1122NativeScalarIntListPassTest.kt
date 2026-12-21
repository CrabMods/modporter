package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122NativeScalarIntListPassTest {
    @TempDir lateinit var root:Path
    private val source=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target=System.getenv(Forge1122NativeScalarIntListPass.TARGET_ENV)
    private fun write(body:String):Pair<Path,String> {
        val f=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(f.parent)
        val raw="import net.minecraft.nbt.NBTTagList;\nimport net.minecraft.nbt.NBTTagInt;\nclass Carrier {"+body+"}"
        return Files.writeString(f,raw) to raw
    }
    @Test fun preservesOrderedIntegerAppendReadsAndNativeSize() {
        assumeTrue(source!=null&&target!=null)
        val (file,raw)=write("""
            int run(int[] values,int index){
            NBTTagList l=new NBTTagList();
            for(int v:values)l.appendTag(new NBTTagInt(v));
            return l.getIntAt(index)+l.tagCount()+l.getIntAt(l.tagCount());
            }
        """.trimIndent())
        val pass=Forge1122NativeScalarIntListPass(source,target,null)
        assertEquals(1,pass.analyze(root).changes.size)
        assertEquals(raw,Files.readString(file))
        assertEquals(1,pass.apply(root).changes.size)
        val after=Files.readString(file)
        assertTrue(after.contains("l.add(net.minecraft.nbt.IntNBT.valueOf(v))"))
        assertTrue(after.contains("l.getInt(index)+l.size()+l.getInt(l.size())"))
    }
    @Test fun borrowedMixedObjectsAndReferenceEscapesAreHeld() {
        assumeTrue(source!=null&&target!=null)
        val pass=Forge1122NativeScalarIntListPass(source,target,null)
        for(body in listOf(
            "int f(NBTTagList p){return p.getIntAt(0);}",
            "int f(){NBTTagList p=new NBTTagList();p.appendTag(new net.minecraft.nbt.NBTTagString(\"x\"));return p.getIntAt(0);}",
            "Object f(){NBTTagList p=new NBTTagList();p.getIntAt(1);return p.get(0);}",
            "Object f(){NBTTagList p=new NBTTagList();p.getIntAt(1);return p;}",
            "java.util.function.IntUnaryOperator f(){NBTTagList p=new NBTTagList();p.getIntAt(1);return p::getIntAt;}"
        )){
            val (f,raw)=write(body)
            assertTrue(pass.apply(root).changes.isEmpty())
            assertEquals(raw,Files.readString(f))
        }
    }
    @Test fun absentAndWrongAbiKeepOriginal() {
        val (f,raw)=write("int f(){NBTTagList l=new NBTTagList();return l.getIntAt(-1);}")
        assertTrue(Forge1122NativeScalarIntListPass(source,null,null).apply(root).changes.isEmpty())
        if(source!=null)assertTrue(Forge1122NativeScalarIntListPass(source,source,null).apply(root).changes.isEmpty())
        assertEquals(raw,Files.readString(f))
    }
}
