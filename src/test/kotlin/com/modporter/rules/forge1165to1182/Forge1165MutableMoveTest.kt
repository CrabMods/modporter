package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165MutableMoveTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.mutableMove."+role)
        assumeTrue(p!=null,"Supply exact native SDK role $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target"),moves:Boolean=true):Forge1165MutablePositionPass {
        val marker=root.resolve("route-inputs")
        val profile=if(moves)Forge1165MutablePositionPass.moveProfile else Forge1165MutablePositionPass.profile
        Files.writeString(marker,listOf(profile,old,target,"").joinToString("\n"))
        return Forge1165MutablePositionPass(marker,snapshots=false,moves=moves)
    }
    private fun source(tail:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.util.math.BlockPos; import net.minecraft.util.Direction; class W { int f(){ BlockPos.Mutable p=new BlockPos.Mutable(1,2,3); "+tail+" } }")
    }
    @Test fun twoNativeOverloadsAndUpdateOrderAreKept() {
        val f=source("p.move(Direction.UP); p.move(Direction.WEST, -2); return p.getX();")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("p.move(net.minecraft.core.Direction.UP); p.move(net.minecraft.core.Direction.WEST, -2);" in after)
    }
    @Test fun nullAndAliasStayReadOnly() {
        val f=source("p.move((Direction)null); Object q=p.move(Direction.WEST); return p.getX();")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun existingExactPositionProfileStillRefusesDirectionMovement() {
        val f=source("p.move(Direction.UP); return p.getY();")
        val before=Files.readString(f)
        assertTrue(pass(moves=false).apply(root).skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun inverseRolesNeverWrite() {
        val f=source("p.move(Direction.UP); return p.getY();")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
