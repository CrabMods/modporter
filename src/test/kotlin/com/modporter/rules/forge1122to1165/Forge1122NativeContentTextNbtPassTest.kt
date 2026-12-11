package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeContentTextNbtPassTest {
    @TempDir lateinit var root:Path
    private val old get()=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val target get()=System.getenv(Forge1122NativeNbtCardinalityPass.TEXT_TARGET_ENV)
    private fun pins()=assumeTrue(!old.isNullOrBlank()&&!target.isNullOrBlank())
    private fun source(s:String)="import java.io.*; import net.minecraft.nbt.NBTTagCompound; import net.minecraft.nbt.CompressedStreamTools; class Carrier { $s }\n"
    private fun write(s:String):Path {
        val x=root.resolve("src/main/java/Carrier.java")
        Files.createDirectories(x.parent)
        Files.writeString(x,s)
        return x
    }
    private fun pass()=Forge1122NativeNbtCardinalityPass(old,null,null,null,target)
    @Test fun authorConstantNullableSafeConcatenationAndDirectContentKeepOrder() {
        pins()
        val body="""static final String VERSION="1.0.0";
            int f(String suffix, DataOutput data)throws IOException {
                NBTTagCompound root=new NBTTagCompound();
                root.setString("version", VERSION);
                root.setString("text", "prefix"+suffix);
                root.setString("checked", java.util.Objects.requireNonNull(suffix));
                CompressedStreamTools.write(root,data);
                return root.getString("version").equals(VERSION)
                    ? (root.getString("text")).length() : root.getString("missing").hashCode();
            }"""
        val raw=source(body);val f=write(raw)
        assertEquals(1,pass().analyze(root).changes.size)
        assertEquals(raw,Files.readString(f))
        assertEquals(1,pass().apply(root).changes.size)
        val out=Files.readString(f)
        assertTrue("root.putString(\"version\", VERSION);" in out)
        assertTrue("root.putString(\"text\", \"prefix\"+suffix);" in out)
        assertTrue("root.putString(\"checked\", java.util.Objects.requireNonNull(suffix));" in out)
        assertTrue("root.getString(\"version\").equals(VERSION)" in out)
    }
    @Test fun nullArgumentsIdentityAndUnboundedConsumersStayUntouched() {
        pins()
        val variants=listOf(
            "void f(String s){NBTTagCompound nbt=new NBTTagCompound();nbt.setString(\"x\",s);}",
            "void f(){NBTTagCompound nbt=new NBTTagCompound();nbt.setString(\"x\",null);}",
            "String f(){NBTTagCompound nbt=new NBTTagCompound();nbt.setString(\"x\",\"\");return nbt.getString(\"x\");}",
            "boolean f(){NBTTagCompound nbt=new NBTTagCompound();nbt.setString(\"x\",\"\");return nbt.getString(\"x\")==\"\";}",
            "String f(){NBTTagCompound nbt=new NBTTagCompound();nbt.setString(\"x\",\"\");return nbt.getString(\"x\").trim();}",
            "String f(NBTTagCompound nbt){nbt.setString(\"x\",\"\");return nbt.getString(\"x\");}",
        )
        for(v in variants) {
            val input=source(v);val f=write(input)
            assertTrue(pass().apply(root).changes.isEmpty())
            assertEquals(input,Files.readString(f))
        }
    }
    @Test fun integralAndTextShareOneAttributedOutput() {
        pins()
        val input=source("long f(){NBTTagCompound nbt=new NBTTagCompound();nbt.setString(\"s\",\"v\");nbt.setLong(\"l\",1L);return nbt.getLong(\"l\");}")
        val f=write(input)
        assertTrue(pass().apply(root).changes.isEmpty())
        assertEquals(input,Files.readString(f))
        assertEquals(2,Forge1122NativeNbtCardinalityPass(old,null,null,target,target).apply(root).changes.size)
        assertTrue("nbt.putString(\"s\",\"v\");nbt.putLong(\"l\",1L);" in Files.readString(f))
    }
}
