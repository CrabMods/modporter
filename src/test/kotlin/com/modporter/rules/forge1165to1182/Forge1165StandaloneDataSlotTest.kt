package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165StandaloneDataSlotTest {
    @TempDir lateinit var root:Path
    private fun sdk(role:String):String {
        val p=System.getProperty("modporter.standaloneDataSlot."+role)
        assumeTrue(p!=null,"Supply exact native SDK role $role")
        return requireNotNull(p)
    }
    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165StandaloneDataSlotPass {
        val marker=root.resolve("route-inputs")
        Files.writeString(marker,listOf(Forge1165StandaloneDataSlotPass.profile,old,target,"").joinToString("\n"))
        return Forge1165StandaloneDataSlotPass(marker)
    }
    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java");Files.createDirectories(f.parent)
        return Files.writeString(f,"import net.minecraft.util.IntReferenceHolder; "+code)
    }
    @Test fun ownedFinalFieldKeepsFullWidthAndDirtyReset() {
        val f=source("class W { private final IntReferenceHolder value=IntReferenceHolder.single(); boolean f(int n){this.value.set(n);return value.isDirty()&&value.get()==n;} }")
        val before=Files.readString(f);val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        val after=Files.readString(f)
        assertTrue("net.minecraft.world.inventory.DataSlot.standalone()" in after && "value.checkAndClearUpdateFlag()" in after)
    }
    @Test fun officialStandaloneLocalKeepsTheSameSequence() {
        val f=source("class W { int f(){IntReferenceHolder x=IntReferenceHolder.standalone();x.set(32768);return x.get();} }")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue("x.set(32768);return x.get()" in Files.readString(f))
    }
    @Test fun actualMenuRegistrationCannotBeWritten() {
        val f=source("import net.minecraft.inventory.container.Container; abstract class W extends Container { private final IntReferenceHolder x=IntReferenceHolder.single(); W(){super(null,1);this.trackInt(x);} }")
        val before=Files.readString(f);val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
    @Test fun inverseSdkRolesCannotWrite() {
        val f=source("class W { int f(){IntReferenceHolder x=IntReferenceHolder.single();return x.get();} }")
        val before=Files.readString(f)
        assertTrue(pass(sdk("target"),sdk("old")).apply(root).errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
