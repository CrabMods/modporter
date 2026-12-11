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

    @Test fun sourceProvenNamedIndependentlyCollectionChooserDoesNotChangeTheChooser() {
        val originalWithChooser="""
            import java.util.*;
            import com.google.common.base.Preconditions;
            import net.minecraft.block.BlockSnow;
            import net.minecraft.init.Blocks;
            class Probe {
                Integer select() {
                    final Integer value = Chooser.choose(BlockSnow.LAYERS.getAllowedValues());
                    return Blocks.SNOW_LAYER.getDefaultState().withProperty(BlockSnow.LAYERS,value).getValue(BlockSnow.LAYERS);
                }
            }
            class Chooser {
                static final Random generator = new Random();
                static <A> A head(Collection<A> input) {
                    Preconditions.checkArgument(!input.isEmpty(), "empty");
                    return input.iterator().next();
                }
                static <A> A choose(Collection<A> input) { return select(input, generator); }
                static <A> A select(Collection<A> input, Random fallback) {
                    final int count = input.size();
                    Preconditions.checkArgument(count > 0, "empty");
                    if (count == 1) return head(input);
                    int draw = generator.nextInt(count);
                    int index = 0;
                    for (A member : input) {
                        if (index == draw) return member;
                        index = index + 1;
                    }
                    return null;
                }
            }
        """.trimIndent()
        val work=fixture("chooser",originalWithChooser)
        val pass=pins().pass()
        val applied=pass.apply(work.first)
        assertEquals(listOf(Forge1122ClosedSnowStateStage.RULE),applied.acceptedMatches,applied.toString())
        val output=Files.readString(work.second)
        assertTrue("Chooser.choose(SnowBlock.LAYERS.getAllowedValues())" in output)
        assertTrue("Blocks.SNOW.getDefaultState().with(SnowBlock.LAYERS,value).get(SnowBlock.LAYERS)" in output)
        assertEquals(originalWithChooser.substringAfter("class Chooser"),output.substringAfter("class Chooser"))
        val unsupported=listOf(
            originalWithChooser.replace("if (index == draw) return member;","if (index == draw) return null;"),
            originalWithChooser.replace("generator.nextInt(count)","fallback.nextInt(count)"),
            originalWithChooser.replace("new Random()","new Random(){ public int nextInt(int bound){return bound;} }")
        )
        for((index,body) in unsupported.withIndex()) {
            val case=fixture("chooser-held"+index,body)
            val held=pass.apply(case.first)
            assertEquals(0,held.changes.size,held.toString())
            assertEquals(1,held.refusals.size,held.toString())
            assertEquals(body,Files.readString(case.second))
        }
    }
}
