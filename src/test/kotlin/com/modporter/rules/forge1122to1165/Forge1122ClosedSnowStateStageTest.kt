package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122ClosedSnowStateStageTest {
    @TempDir lateinit var root:Path

    private val original="""
        import net.minecraft.block.BlockSnow;
        import net.minecraft.init.Blocks;
        import java.util.*;
        class Probe {
            List<Integer> run() {
                List<Integer> result = new ArrayList<>();
                for(final Integer x: BlockSnow.LAYERS.getAllowedValues())
                    result.add(Blocks.SNOW_LAYER.getDefaultState().withProperty(BlockSnow.LAYERS,x).getValue(BlockSnow.LAYERS));
                return result;
            }
        }
    """.trimIndent()

    private fun fixture(label:String, source:String):Pair<Path,Path> {
        val folder=Files.createDirectory(root.resolve(label))
        val file=Files.createDirectories(folder.resolve("src/main/java")).resolve("Probe.java")
        Files.writeString(file,source)
        return folder to file
    }

    private data class Pins(val original:String,val target:String,val guava:String) {
        fun pass(pin:String=target)=Forge1122StatePropertiesPass(original,null,pin,guava)
    }

    private fun pins():Pins {
        val a=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val b=System.getenv(Forge1122ClosedSnowStateStage.TARGET_ENV)
        val c=System.getenv(Forge1122ClosedSnowStateStage.GUAVA_ENV)
        assumeTrue(listOf(a,b,c).all {it!=null},"requires the exact two implementation ABIs and approved Guava")
        return Pins(requireNotNull(a),requireNotNull(b),requireNotNull(c))
    }

    @Test fun genuineOrderedValuesAndReadbackCloseThroughOneStockKey() {
        val (dir,file)=fixture("paired",original)
        val pass=pins().pass()
        val first=pass.analyze(dir)
        assertEquals(1,first.acceptedMatches.size,first.toString())
        assertEquals(original,Files.readString(file))
        val result=pass.apply(dir)
        assertTrue(result.errors.isEmpty() && result.refusals.isEmpty(),result.toString())
        assertEquals(listOf(Forge1122ClosedSnowStateStage.RULE),result.acceptedMatches)
        assertEquals(original.replace("net.minecraft.block.BlockSnow","net.minecraft.block.SnowBlock")
            .replace("net.minecraft.init.Blocks","net.minecraft.block.Blocks")
            .replace("BlockSnow.LAYERS","SnowBlock.LAYERS").replace("Blocks.SNOW_LAYER","Blocks.SNOW")
            .replace(".withProperty(",".with(").replace(".getValue(",".get("),Files.readString(file))
    }

    @Test fun sideEffectsWrongReceiverEscapesUncheckedValueAndForeignAbiStayHeld() {
        val pins=pins()
        val held=listOf(
            original.replace("Blocks.SNOW_LAYER","Blocks.STONE"),
            original.replace("class Probe {","class Probe { static Object leak(){return BlockSnow.LAYERS;}"),
            original.replace("final Integer x","Integer x"),
            original.replace("BlockSnow.LAYERS","snow().LAYERS")
                .replace("class Probe {","class Probe { static BlockSnow snow(){throw new IllegalStateException();}"),
            original
        )
        for ((index, source) in held.withIndex()) {
            val (dir,file)=fixture("held"+index,source)
            val outcome=pins.pass(if(index==4)pins.original else pins.target).apply(dir)
            assertTrue(outcome.errors.isEmpty() && outcome.changes.isEmpty(),outcome.toString())
            assertEquals(1,outcome.refusals.size,outcome.toString())
            assertEquals(source,Files.readString(file))
        }
    }

    @Test fun oldRuleWithoutProfileStaysUnchanged() {
        val (dir,file)=fixture("baseline",original)
        val p=pins()
        val outcome=Forge1122StatePropertiesPass(p.original,null,null,null).apply(dir)
        assertTrue(outcome.refusals.none { it.ruleId==Forge1122ClosedSnowStateStage.RULE })
        assertTrue(outcome.changes.none { it.ruleId==Forge1122ClosedSnowStateStage.RULE })
        assertFalse("SnowBlock.LAYERS" in Files.readString(file))
    }
}
