package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedFreshAabbGrowPassTest {
    @TempDir lateinit var temp: Path
    private val oldName="net.minecraft.util.AxisAlignedBB"
    private val targetName="net.minecraft.util.math.AxisAlignedBB"
    private val exact="new AxisAlignedBB(0,0,0,1,2,3).expand(1,2,3).minY"

    @Test fun provesImportedAndQualifiedFreshNativeBounds() {
        val pass=pass()
        val before="import $oldName; class Probe { double a(){return $exact;} "+
            "double b(){return new $oldName(0,0,0,1,2,3).expand(3,4,5).maxZ;} }"
        val f=src(before)
        assertEquals(2,pass.analyze(root()).acceptedMatches.size)
        assertEquals(before,Files.readString(f))
        val result=pass.apply(root())
        assertEquals(2,result.acceptedMatches.size,result.toString())
        assertEquals(before.replace(oldName,targetName).replace(".expand(", ".grow("),Files.readString(f))
        assertEquals(0,pass.apply(root()).changeCount)
    }

    @Test fun neverRetargetsAnEscapingNativeTypeThroughItsImport() {
        val pass=pass()
        val before="import $oldName; class Probe { AxisAlignedBB keep(AxisAlignedBB x){return x;} "+
            "double bound(){return $exact;} }"
        val f=src(before)
        val result=pass.apply(root())
        assertTrue(result.refusals.any { "unproved type use" in it.reason },result.toString())
        assertEquals(before,Files.readString(f))
    }

    @Test fun refusesOpenVirtualBoundsBlockPosConstructorAndObjectEscape() {
        val pass=pass()
        val cases=listOf(
            "double f(AxisAlignedBB b){ return b.expand(1,2,3).minY; }" to "Open receiver",
            "double f(net.minecraft.util.BlockPos pos){ return new AxisAlignedBB(pos,pos.up()).expand(3,0,3).minY; }" to "six-double",
            "Object f(){ return new AxisAlignedBB(0,0,0,1,2,3).expand(1,2,3); }" to "would escape"
        )
        for ((body,reason) in cases) {
            val before="import $oldName; class Probe { $body }"
            val f=src(before)
            val result=pass.apply(root())
            assertTrue(result.refusals.any { reason in it.reason },result.toString())
            assertEquals(before,Files.readString(f))
        }
    }

    private fun root()=temp.resolve("project")
    private fun src(s:String)=root().resolve("src/main/java/Probe.java").also { Files.createDirectories(it.parent); Files.writeString(it,s) }
    private fun pass(): ForgeTypedFreshAabbGrowPass {
        val old=System.getenv("MODPORTER_FORGE189_NAMED_SDK")
        val target=System.getenv("MODPORTER_FORGE1122_STAGED_MCP_SDK")
        assumeTrue(!old.isNullOrBlank() && !target.isNullOrBlank(),"exact source and target authorities required")
        val selector=temp.resolve("profile")
        Files.writeString(selector,"${ForgeTypedFreshAabbGrowPass.profile}\n$old\n$target\n")
        return ForgeTypedFreshAabbGrowPass(selector)
    }
}
