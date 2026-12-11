package com.modporter.rules.forge1165to1182

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165WeightedChoiceTest {
    @TempDir lateinit var temp: Path
    private fun rule(dialect: String = "old", swapped: Boolean = false): Forge1165WeightedChoicePass {
        val inputs = listOf(dialect, "target").map { System.getProperty("modporter.forgeWeightedChoice.$it") }
        assumeTrue(inputs.all { it != null }, "Pinned native weighted choice SDKs not configured")
        val paths = inputs.map { Path.of(requireNotNull(it)).toRealPath().toString() }
        val marker = temp.resolve("sdk-proof")
        Files.writeString(marker, (listOf(Forge1165WeightedChoicePass.profile) +
            (if (swapped) paths.reversed() else paths)).joinToString("\n", postfix = "\n"))
        return Forge1165WeightedChoicePass(marker)
    }

    private fun source(second:Int=4, rand:String="new Random(1L)", body:String=""):Path {
        val p=temp.resolve("src/main/java/Proof.java")
        Files.createDirectories(p.parent)
        Files.writeString(p,"""import java.util.Arrays;
            |import java.util.Random;
            |import net.minecraft.util.WeightedRandom;
            |class Proof {
            | static String draw(){return WeightedRandom.getRandomItem($rand,Arrays.asList(new Entry("left",3),new Entry("right",$second))).payload;}
            | private static final class Entry extends WeightedRandom.Item {
            |  private final String payload;
            |  Entry(String value, int weight){super(weight);this.payload=value;}
            | }
            | $body
            |}
            |""".trimMargin())
        return p
    }

    @Test fun typedBoundedDrawDoesNotReplaceRngOrPayload() {
        val p=source();val pre=Files.readString(p);val pass=rule()
        assertEquals(2,pass.analyze(temp).acceptedMatches.size)
        assertEquals(pre,Files.readString(p))
        assertEquals(2,pass.apply(temp).acceptedMatches.size)
        assertTrue("new Random(1L),Arrays.asList(new Entry(\"left\",3),new Entry(\"right\",4))).orElseThrow().payload" in Files.readString(p))
    }

    @Test fun authenticOfficialOldNativeBindingProducesTheSameClosedPlan() {
        val p=source()
        assertEquals(2,rule("official").apply(temp).acceptedMatches.size)
        assertTrue("net.minecraft.util.random.WeightedEntry.IntrusiveBase" in Files.readString(p))
    }

    @Test fun zeroNegativeAndOverflowCannotBeSilentlyDropped() {
        val pass=rule()
        for(w in listOf(0,-1,Int.MAX_VALUE)) {
            val p=source(second=w);val pre=Files.readString(p)
            val r=pass.apply(temp)
            assertTrue(r.refusals.isNotEmpty())
            assertEquals(0,r.acceptedMatches.size)
            assertEquals(pre,Files.readString(p))
        }
    }

    @Test fun mutableAuthorityOrOpenEntryKeepsCohortUnchanged() {
        val p=source(rand="new Random(1L){ public int nextInt(int n){return 7;} }",body="static Object expose(){return new Entry(\"outside\",5);}")
        val pre=Files.readString(p)
        assertTrue(rule().apply(temp).refusals.isNotEmpty())
        assertTrue(rule(swapped=true).apply(temp).errors.isNotEmpty())
        assertEquals(pre,Files.readString(p))
    }
}

