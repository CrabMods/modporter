package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165StockBlockStateTest {
    @TempDir lateinit var root:Path

    private fun sdk(role:String):String {
        val path=System.getProperty("modporter.stockBlockState."+role)
        assumeTrue(path!=null,"Provide pinned real "+role+" SDK")
        return requireNotNull(path)
    }

    private fun pass(old:String=sdk("old"),target:String=sdk("target")):Forge1165StockBlockStatePass {
        val marker=root.resolve("rule-inputs")
        Files.writeString(marker,listOf(Forge1165StockBlockStatePass.profile,old,target,"").joinToString("\n"))
        return Forge1165StockBlockStatePass(marker)
    }

    private fun source(code:String):Path {
        val f=root.resolve("src/main/java/W.java")
        Files.createDirectories(f.parent)
        Files.writeString(f,"import net.minecraft.block.Blocks; import net.minecraft.block.FarmlandBlock; import net.minecraft.block.PoweredRailBlock; import net.minecraft.state.properties.BlockStateProperties; import net.minecraft.state.properties.RailShape; import net.minecraft.util.Rotation; import net.minecraft.util.Mirror; class W { "+code+" }")
        return f
    }

    @Test fun movesExactFarmlandPropertyAndPreservesCanonicalObservation() {
        val f=source("""boolean f(){return Blocks.FARMLAND.getDefaultState().with(FarmlandBlock.MOISTURE,2)==
          Blocks.FARMLAND.getDefaultState().with(BlockStateProperties.MOISTURE_0_7,2);}""")
        val before=Files.readString(f)
        val p=pass()
        assertEquals(1,p.analyze(root).changes.size)
        assertEquals(before,Files.readString(f))
        assertEquals(1,p.apply(root).changes.size)
        assertTrue("net.minecraft.world.level.block.FarmBlock.MOISTURE" in Files.readString(f))
        assertTrue("net.minecraft.world.level.block.state.properties.BlockStateProperties.MOISTURE" in Files.readString(f))
    }

    @Test fun verifiesOfficialRailPropertyAfterMirror() {
        val f=source("""boolean f(){return Blocks.POWERED_RAIL.defaultBlockState()
          .setValue(PoweredRailBlock.SHAPE,RailShape.ASCENDING_EAST).rotate(Rotation.CLOCKWISE_90)
          .mirror(Mirror.FRONT_BACK).getValue(BlockStateProperties.RAIL_SHAPE_STRAIGHT).isAscending();}""")
        assertEquals(1,pass(sdk("official")).apply(root).changes.size)
        assertTrue(".mirror(net.minecraft.world.level.block.Mirror.FRONT_BACK)" in Files.readString(f))
    }

    @Test fun wrongPropertyAndCornerRailCannotLeakPartialMoves() {
        val f=source("""boolean a(){return Blocks.FARMLAND.getDefaultState().get(BlockStateProperties.LIT);}
          String b(){return Blocks.POWERED_RAIL.getDefaultState().with(PoweredRailBlock.SHAPE,RailShape.NORTH_WEST).get(PoweredRailBlock.SHAPE).name();}""")
        val before=Files.readString(f)
        val r=pass().apply(root)
        assertTrue(r.changes.isEmpty() && r.skipped.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }

    @Test fun wrongSdkRolesRefuse() {
        val f=source("""int f(){return Blocks.FARMLAND.getDefaultState().get(FarmlandBlock.MOISTURE);}""")
        val before=Files.readString(f)
        val r=pass(sdk("target"),sdk("old")).apply(root)
        assertTrue(r.changes.isEmpty() && r.errors.isNotEmpty())
        assertEquals(before,Files.readString(f))
    }
}
