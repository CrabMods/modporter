package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ForgeOreFeatureRandomGraphExportedTest {
    @TempDir lateinit var project: Path

    @Test fun exportedEntropyGraphRefusesWithoutChangingEitherUnit() {
        val owner = source("author/CompatibleOre.java", """
            package author;
            import java.util.Random;
            import java.util.function.Function;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.WorldGenLevel;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.levelgen.feature.OreFeature;
            import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
            import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
            
            public final class CompatibleOre extends OreFeature {
                public CompatibleOre(com.mojang.serialization.Codec<OreConfiguration> codec) { super(codec); }
            
                @Override public boolean place(FeaturePlaceContext<OreConfiguration> context) {
                    Random random = context.random();
                    return doPlace(null, random, null, 0., 0., 0., 0., 0., 0., 0, 0, 0, 0, 0);
                }
            
                @Override protected boolean doPlace(WorldGenLevel level, Random random, OreConfiguration cfg,
                        double x1, double x2, double y1, double y2, double z1, double z2,
                        int x, int y, int z, int i, int j) {
                    return canPlaceOre(null, null, random, cfg, null, null);
                }
            
                public static boolean canPlaceOre(BlockState state, Function<BlockPos,BlockState> getter, Random random,
                        OreConfiguration cfg, OreConfiguration.TargetBlockState target, BlockPos.MutableBlockPos at) {
                    return target.target.test(state, random) && shouldSkipAirCheck(random, 0.25f);
                }
            
                public static boolean shouldSkipAirCheck(Random random, float limit) {
                    return random.nextFloat() < limit;
                }
            }
        """.trimIndent())
        val caller = source("downstream/ExternalOreCaller.java", """
            package downstream;
            import author.CompatibleOre;
            import java.util.Random;
            public final class ExternalOreCaller {
                public static boolean check(Random existing) {
                    return CompatibleOre.shouldSkipAirCheck(existing, 0.75f);
                }
            }
        """.trimIndent())
        val originalOwner = owner.readText()
        val originalCaller = caller.readText()
        val pass = ForgeOreFeatureRandomGraph()
        for (result in listOf(pass.analyze(project), pass.apply(project))) {
            assertEquals(0, result.changeCount)
            assertTrue(result.skipped.single().contains("external Java callers"))
        }
        assertEquals(originalOwner, owner.readText())
        assertEquals(originalCaller, caller.readText())
    }

    @Test fun unrelatedJavaRandomOverloadIsNotAnOreGraph() {
        val text = """
            import java.util.Random;
            public final class PlainHelper {
              public static boolean shouldSkipAirCheck(Random random, float threshold) {
                return random.nextFloat() < threshold;
              }
            }
        """.trimIndent()
        val file = source("PlainHelper.java", text)
        val result = ForgeOreFeatureRandomGraph().apply(project)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.isEmpty())
        assertEquals(text, file.readText())
    }

    private fun source(relative: String, body: String): Path {
        val path = project.resolve("src/main/java").resolve(relative)
        path.parent.createDirectories()
        path.writeText(body)
        return path
    }
}
