package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165FixedNonNullListTest {
    @TempDir lateinit var root:Path
    private val header="import net.minecraft.util.NonNullList; class W { "
    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.fixedNonNullList."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165NonNullListPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165NonNullListPass.fixedProfile,old,target,"").joinToString("\n"))
        return Forge1165NonNullListPass(marker,fixed=true)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent);Files.writeString(f,code)
        return f
    }
    @Test fun fixedClearKeepsNativeSlotCountAndNoAnalyzeWrite() {
        val code=header+"""String f(){NonNullList<String> x=NonNullList.withSize(2,new String("r"));x.set(0,"s");x.clear();return x.get(1)+x.size();} }"""
        val f=source(code);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(code,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("""net.minecraft.core.NonNullList.withSize(2,new String("r"))""" in Files.readString(f))
    }
    @Test fun liveArrayAliasIsNotAutomaticallyMoved() {
        val code=header+"""int f(String[] backing){NonNullList<String> x=NonNullList.from("r",backing);x.clear();return x.size();} }"""
        val f=source(code);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
    @Test fun officialFixedVarargKeptNative() {
        val code=header+"""String f(){NonNullList<String> x=NonNullList.of("r","a","b");x.clear();return x.get(0);} }"""
        val f=source(code)
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("""net.minecraft.core.NonNullList.of("r","a","b")""" in Files.readString(f))
    }
    @Test fun swappedSdkRolesAndInvalidLiteralIndexDoNotWrite() {
        val code=header+"""String f(){NonNullList<String> x=NonNullList.withSize(1,"r");return x.get(1);} }"""
        val f=source(code)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertTrue(pass().apply(root).skipped.isNotEmpty())
        assertEquals(code,Files.readString(f))
    }
}
