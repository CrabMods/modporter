package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedCoordinateCarrierPassTest {
    @TempDir lateinit var temp: Path
    private val profile = ForgeTypedCoordinateCarrier.profile
    private fun rule(): ForgeTypedPartialMathCohortPass {
        val manifest = System.getenv("MODPORTER_FORGE189_COORDINATE_CARRIER_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return ForgeTypedPartialMathCohortPass(Path.of(requireNotNull(manifest)), coordinateCarrier = true)
    }
    private fun java(root: Path, name: String, text: String): Path {
        val dir = Files.createDirectories(root.resolve("src/main/java"))
        return Files.writeString(dir.resolve("$name.java"), text)
    }

    @Test fun explicitSelectionReplacesOnlyInheritedLexicalRules() {
        val route = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
            listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL)
        val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
            allowExperimental = true)
        val provider = Forge189ToForge1122RulePackProvider()
        assertTrue(profile in provider.routeRuleInputProfiles)
        fun select(name: String) = provider.create(context, PipelineOptions(
            routeRuleInputs = temp.resolve("manifest"), validatedRouteRuleInputProfile = name))
        val previous = select(ForgeTypedPartialMathCohortPass.armorIndexProfile)
        val selected = select(profile)
        assertEquals(setOf(profile), selected.first().registeredRuleIds)
        assertEquals(setOf(ForgeTypedPartialMathCohortPass.armorIndexProfile), previous.first().registeredRuleIds)
        assertEquals(previous.drop(1).map { it.javaClass }, selected.drop(1).map { it.javaClass })
        assertTrue(selected.any { it is ForgeWorldProviderDimensionPass })
        assertTrue(selected.none { it is ForgeMathHelperSignaturePass || it is ForgeBlocksStaticFieldPass ||
            it is ForgeItemsStaticFieldPass || it is ForgeEntityWorldFieldPass })
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
    }

    private val units = mapOf(
        "Tuple" to """package custom;
public final class Tuple {
    private final int east, level, south;
    public Tuple(int a, int b, int c) { this.east=a; this.level=b; this.south=c; }
    public Tuple(net.minecraft.util.BlockPos source) { this(source.getX(), source.getY(), source.getZ()); }
    public net.minecraft.util.BlockPos encode() {
        return new net.minecraft.util.BlockPos(this.east, this.level, this.south);
    }
    public int getY() { return level; }
}
""",
        "Generator" to """package custom;
import java.util.Random;
import net.minecraft.world.World;
import net.minecraft.world.gen.feature.WorldGenerator;
public final class Generator extends WorldGenerator {
    public Random seen;
    @Override public boolean generate(World w, Random random, net.minecraft.util.BlockPos pos) {
        return record(w, random, new Tuple(pos));
    }
    private boolean record(World input, Random r, Tuple value) {
        seen=r;
        return value.getY()==86;
    }
}
""",
        "Reader" to """package custom;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
public final class Reader {
    private final World terrain;
    public Reader(World world) { this.terrain=world; }
    public BiomeGenBase read(Tuple sample) {
        return terrain.getBiomeGenForCoords(sample.encode());
    }
}
""",
        "Other" to """package custom;
import net.minecraft.init.Blocks;
import net.minecraft.util.MathHelper;
public class Other {
    int use(double x) {return MathHelper.floor_double(x);}
    Object test() {return Blocks.bedrock;}
}
""",
        "BlockPos" to """package custom;
class BlockPos {
    static class World { int getBiomeGenForCoords(Object shape){return -1;} }
    int run(World w) {return w.getBiomeGenForCoords(null);}
}
""",
    )

    @Test fun snapshotCallbackAndBiomeAccessorFormOneRecheckedGraph() {
        val root = Files.createDirectory(temp.resolve("mapped"))
        val files = units.mapValues { (name, text) -> java(root, name, text) }
        val pass = rule()
        val plan = pass.analyze(root)
        assertEquals(List(9) { profile }, plan.acceptedMatches, plan.toString())
        files.forEach { (name, file) -> assertEquals(units[name], Files.readString(file)) }
        val result = pass.apply(root)
        assertEquals(4, result.changeCount, result.toString())
        assertEquals(List(9) { profile }, result.acceptedMatches)
        assertTrue(result.errors.isEmpty() && result.refusals.isEmpty() && result.fallbacks.isEmpty())
        files.forEach { (name, file) ->
            val expected = units.getValue(name).replace("net.minecraft.util.BlockPos", "net.minecraft.util.math.BlockPos")
                .replace("BiomeGenBase", "Biome").replace("terrain.getBiomeGenForCoords", "terrain.getBiome")
                .replace("util.MathHelper", "util.math.MathHelper").replace("floor_double", "floor")
                .replace("Blocks.bedrock", "Blocks.BEDROCK")
            assertEquals(expected, Files.readString(file))
        }
        val repeat = pass.apply(root)
        assertTrue(repeat.errors.isEmpty() && repeat.refusals.isEmpty() && repeat.changes.isEmpty())
    }

    @Test fun swappedAxesAndEscapingPositionsRejectTheWholeTree() {
        val pass = rule()
        val tuple = units.getValue("Tuple")
        listOf(
            tuple.replace("source.getX(), source.getY()", "source.getY(), source.getX()"),
            tuple.replace("this.level=b; this.south=c;", "this.level=c; this.south=b;"),
            tuple.replace("private final int", "private net.minecraft.util.BlockPos escaped; private final int"),
            tuple.replace("(this.east, this.level", "((double) this.east, this.level")
        ).forEachIndexed { index, text ->
            val root = Files.createDirectory(temp.resolve("reject$index"))
            val files = (units + ("Tuple" to text)).mapValues { (name, source) -> java(root, name, source) }
            val before = files.mapValues { Files.readString(it.value) }
            val result = pass.apply(root)
            assertEquals(1, result.refusals.size, result.toString())
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertEquals(before, files.mapValues { Files.readString(it.value) })
        }
    }
}
