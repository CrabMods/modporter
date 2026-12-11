package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165DirectionDataIdTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.directionDataId."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165DirectionDataIdPass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165DirectionDataIdPass.profile,old,target,"").joinToString("\n"))
        return Forge1165DirectionDataIdPass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.util.Direction; class W { "+code+" }")
        return f
    }

    @Test fun signedByteAndIntStayOriginalOperands() {
        val f=source("int f(byte b){return Direction.byIndex(/* signed */ b).getIndex();} String g(int i){return Direction.byIndex(i).name();}")
        val original=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(original,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val s=Files.readString(f)
        assertTrue("net.minecraft.core.Direction.from3DDataValue(/* signed */ b).get3DDataValue()" in s)
        assertTrue("net.minecraft.core.Direction.from3DDataValue(i).name()" in s)
        assertFalse("floorMod" in s)
    }

    @Test fun cannotMixHorizontalOrOrdinal() {
        val f=source("int f(int i){return Direction.byIndex(i).getIndex()+Direction.byHorizontalIndex(i).ordinal();}")
        val original=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun officialEscapeDoesNotChangeNominalAbi() {
        val f=source("public Direction f(int i){return Direction.from3DDataValue(i);}")
        val original=Files.readString(f)
        val r=pass(sdk("official")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }

    @Test fun wrongRoleRefused() {
        val f=source("int f(int i){return Direction.byIndex(i).getIndex();}")
        val original=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.isNotEmpty())
        assertEquals(original,Files.readString(f))
    }
}
