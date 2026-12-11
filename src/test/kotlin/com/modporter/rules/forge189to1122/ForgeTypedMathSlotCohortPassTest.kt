package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedMathSlotCohortPassTest {
    @TempDir lateinit var tmp:Path
    private fun pass():ForgeTypedPartialMathCohortPass {
        val v=System.getenv("MODPORTER_FORGE189_MATH_SLOT_INPUTS")
        assumeTrue(!v.isNullOrBlank())
        return ForgeTypedPartialMathCohortPass(Path.of(requireNotNull(v)),slots=true)
    }
    private fun put(root:Path,name:String,text:String):Path =
        Files.writeString(Files.createDirectories(root.resolve("src/main/java")).resolve("$name.java"),text)
    @Test fun replacesOnlyNativeOperandsInTheTwoUnits() {
        val pass=pass()
        val root=Files.createDirectory(tmp.resolve("project"))
        val first="import net.minecraft.inventory.Slot; class Alpha { int use(Slot s,int n) { s.xDisplayPosition=n; return s.yDisplayPosition; } }"
        val second="import net.minecraft.inventory.Slot; import net.minecraft.util.MathHelper; class Beta { int use(Slot s) { return MathHelper.clamp_int(s.xDisplayPosition,0,9); } }"
        val fake="class Shadow { public int xDisplayPosition; int get(){ return this.xDisplayPosition; } }"
        val a=put(root,"Alpha",first)
        val b=put(root,"Beta",second)
        val c=put(root,"Shadow",fake)
        assertEquals(4,pass.analyze(root).acceptedMatches.size)
        assertEquals(first,Files.readString(a))
        val applied=pass.apply(root)
        assertEquals(4,applied.acceptedMatches.size)
        assertEquals(2,applied.changes.size)
        assertTrue(applied.errors.isEmpty())
        assertEquals(first.replace("xDisplayPosition","xPos").replace("yDisplayPosition","yPos"),Files.readString(a))
        assertEquals(second.replace("net.minecraft.util.MathHelper","net.minecraft.util.math.MathHelper")
            .replace("clamp_int","clamp").replace("xDisplayPosition","xPos"),Files.readString(b))
        assertEquals(fake,Files.readString(c))
        val repeated=pass.apply(root)
        assertTrue(repeated.changes.isEmpty())
        assertTrue(repeated.errors.isEmpty())
    }
    @Test fun explicitlyRefusesParenthesizedCompoundAssignmentInAnyUnit() {
        val pass=pass()
        val root=Files.createDirectory(tmp.resolve("project"))
        val first="import net.minecraft.inventory.Slot; class Alpha { int use(Slot s){ return s.yDisplayPosition; } }"
        val second="import net.minecraft.inventory.Slot; class Beta { void use(Slot s){ (s.xDisplayPosition) += 4; } }"
        val a=put(root,"Alpha",first)
        val b=put(root,"Beta",second)
        val applied=pass.apply(root)
        assertEquals(1,applied.refusals.size)
        assertTrue(applied.changes.isEmpty())
        assertEquals(first,Files.readString(a))
        assertEquals(second,Files.readString(b))
    }
}
