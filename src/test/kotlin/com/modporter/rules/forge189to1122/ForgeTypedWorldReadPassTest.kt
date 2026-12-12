package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedWorldReadPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedWorldRead.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_WORLD_READ_INPUTS")
        val catalog = System.getenv("MODPORTER_FORGE189_DECORATION_CATALOG")
        assumeTrue(!manifest.isNullOrBlank() && !catalog.isNullOrBlank())
        return PipelineOptions(portCandidates = PortCandidateCatalog.load(Path.of(requireNotNull(catalog))),
            routeRuleInputs = Path.of(requireNotNull(manifest)), validatedRouteRuleInputProfile = profile)
    }
    private fun rule() = provider.create(context, options()).first()

    @Test fun requiresThePinnedSharedCatalogAndPreservesDefaultSelection() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        assertFailsWith<IllegalArgumentException> {
            provider.create(context, PipelineOptions(routeRuleInputs = temp, validatedRouteRuleInputProfile = profile))
        }
        for (other in listOf(ForgeTypedProviderSlot.profile, ForgeNativeEventSlots.stackProfile, ForgeNativeEventSlots.profile)) {
            assertFailsWith<IllegalArgumentException> { provider.create(context, options().copy(validatedRouteRuleInputProfile = other)) }
        }
        val selected = provider.create(context, options())
        assertEquals(setOf(profile), selected.first().registeredRuleIds)
        assertTrue(selected.none { it is ForgeWorldProviderDimensionPass || it is ForgeBlocksStaticFieldPass })
    }

    private val carrier = """
        package sample;
        public final class Snapshot {
            private final int x, y, z;
            public Snapshot(int a, int b, int c){this.x=a; this.y=b; this.z=c;}
            public Snapshot(net.minecraft.util.BlockPos p){this(p.getX(), p.getY(), p.getZ());}
            public net.minecraft.util.BlockPos unbox(){return new net.minecraft.util.BlockPos(x,y,z);}
        }
    """.trimIndent()
    private val source = """
        package sample;
        import net.minecraft.block.state.IBlockState;
        import net.minecraft.world.World;
        public class Reader {
            private final World w;
            public Reader(World w){this.w=w;}
            public IBlockState local(Snapshot p){
                IBlockState state = this.w.getBlockState(p.unbox());
                return state;
            }
            public IBlockState param(World realm, Snapshot p){return realm.getBlockState(p.unbox());}
            public IBlockState alias(Snapshot p){World here = w; return here.getBlockState(p.unbox());}
            private IBlockState getBlockState(int number){return null;}
            public IBlockState foreign(){return getBlockState(17);}
        }
    """.trimIndent()
    private fun files(folder: Path, text: String, snapshot: String = carrier): List<Path> {
        val base = Files.createDirectories(folder.resolve("src/main/java/sample"))
        return listOf(Files.writeString(base.resolve("Reader.java"), text),
            Files.writeString(base.resolve("Snapshot.java"), snapshot))
    }
    @Test fun verifyFreshReadsOnPrivateFieldParameterAndLocalWithoutChangingOverloads() {
        val (reader, position) = files(temp, source)
        val pass = rule()
        val analysis = pass.analyze(temp)
        assertEquals(6, analysis.acceptedMatches.size, analysis.toString())
        assertEquals(source, Files.readString(reader))
        val applied = pass.apply(temp)
        assertEquals(6, applied.acceptedMatches.size, applied.toString())
        val expected = listOf("this.w", "realm", "here").fold(source) { text, receiver ->
            text.replace("$receiver.getBlockState(p.unbox())",
                "com.modporter.runtime.forge1122.blockread.NativeBlockRead.read(\"forge1122-native-world-read/1\", $receiver, p.unbox())")
        }
        assertEquals(expected, Files.readString(reader))
        assertEquals(carrier.replace("util.BlockPos", "util.math.BlockPos"), Files.readString(position))
        assertFalse(Files.exists(temp.resolve("modporter-runtime")))
        assertTrue(applied.notes.any { "World read deployment" in it.toString() })
    }

    private fun refuse(i: Int, text: String, snapshot: String = carrier) {
        val folder = temp.resolve("negative-$i")
        val (reader, position) = files(folder, text, snapshot)
        val result = rule().apply(folder)
        assertEquals(0, result.changeCount, result.toString())
        assertTrue(result.refusals.isNotEmpty() || result.errors.isNotEmpty(), result.toString())
        assertEquals(text, Files.readString(reader))
        assertEquals(snapshot, Files.readString(position))
    }

    @Test fun unsupportedReceiversOrConsumersMakeNoEdits() {
        val direct = "this.w.getBlockState(p.unbox())"
        listOf("((World)this.w).getBlockState(p.unbox())", "this.w./*keep*/getBlockState(p.unbox())",
            "this.w.getBlockState(null)", "this.w.getBlockState((p.unbox()))",
            "java.util.Objects.requireNonNull($direct)").forEachIndexed { index, changed ->
            refuse(index, source.replace(direct, changed))
        }
        refuse(5, source.replace("private final World", "public final World"))
        refuse(6, source.replace("IBlockState state =", "Object state =").replace("return state;", "return (IBlockState)state;"))
    }

    @Test fun requireTheProvenFreshProjectionAndAnUnshadowedHelper() {
        refuse(0, source, carrier.replace("p.getZ()", "p.getX()"))
        refuse(1, source, carrier.replace("(x,y,z);", "(x,z,y);"))
        refuse(2, source.replace("public class Reader {", "public class Reader { static class com {}"))
        refuse(3, source.replace("public class Reader {", "public class Reader { String id=\"modporter_blockread_1122\";"))
        refuse(4, source + "\nabstract class Other extends World { Other(){super(null,null,null,null,false);} }")
    }

    @Test fun wrongRuntimeRoleNeverWritesSources() {
        val options = options()
        val folder = temp.resolve("case")
        val (reader, position) = files(folder, source)
        val external = temp.resolve("read-inputs.txt")
        Files.writeString(external, Files.readString(requireNotNull(options.routeRuleInputs))
            .replace(ForgeTypedWorldRead.module, "forge1122-scoped-world-read-runtime/2"))
        val result = provider.create(context, options.copy(routeRuleInputs = external)).first().apply(folder)
        assertEquals(0, result.changeCount)
        assertTrue(result.refusals.isNotEmpty() || result.errors.isNotEmpty())
        assertEquals(source, Files.readString(reader))
        assertEquals(carrier, Files.readString(position))
    }
}
