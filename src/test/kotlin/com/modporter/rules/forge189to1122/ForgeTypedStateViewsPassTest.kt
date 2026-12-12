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

class ForgeTypedStateViewsPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedStateViews.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_STATE_VIEW_INPUTS")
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
        assertEquals(setOf(profile), selected.single().registeredRuleIds)
        assertTrue(selected.none { it is ForgeWorldProviderDimensionPass || it is ForgeBlocksStaticFieldPass })
    }

    private val source = """
        package sample;
        import net.minecraft.block.Block;
        import net.minecraft.block.state.IBlockState;
        public class Datum {
            private Block owner;
            private IBlockState value;
            private int encoded;
            public Datum(Block b, int m) {
                this.owner = b;
                this.encoded = m;
                this.value = b.getStateFromMeta(m);
            }
            public Datum(IBlockState input) {
                this.owner = input.getBlock();
                this.value = input;
                this.encoded = owner.getMetaFromState(input);
            }
            public IBlockState view() {
                if (value != null) return value;
                return this.owner.getStateFromMeta(encoded);
            }
            public IBlockState zero(Block b) { return b.getDefaultState(); }
            public int read(IBlockState s) {
                Block b = s.getBlock();
                return b.getMetaFromState(s);
            }
        }
    """.trimIndent()

    private fun write(folder: Path, body: String, name: String = "Datum"): Path =
        Files.writeString(Files.createDirectories(folder.resolve("src/main/java/sample")).resolve("$name.java"), body)

    @Test fun preserveRecordStorageAndExactPairedReceivers() {
        val path = write(temp, source)
        val pass = rule()
        val analysis = pass.analyze(temp)
        assertEquals(5, analysis.acceptedMatches.size, analysis.toString())
        assertEquals(source, Files.readString(path))
        val port = pass.apply(temp)
        assertEquals(5, port.acceptedMatches.size, port.toString())
        val prefix = "com.modporter.runtime.forge1122.stateview.NativeStateViews."
        val args = "(\"forge1122-block-state-view/1\", "
        val expected = source.replace("b.getStateFromMeta(m)", prefix + "from" + args + "b, m)")
            .replace("owner.getMetaFromState(input)", prefix + "meta" + args + "owner, input)")
            .replace("this.owner.getStateFromMeta(encoded)", prefix + "from" + args + "this.owner, encoded)")
            .replace("b.getDefaultState()", prefix + "initial" + args + "b)")
            .replace("b.getMetaFromState(s)", prefix + "meta" + args + "b, s)")
        assertEquals(expected, Files.readString(path))
        assertTrue(port.notes.any { "no native state transport" in it.toString() })
        assertFalse(Files.exists(temp.resolve("modporter-runtime")))
    }

    private fun hold(i: Int, text: String, selected: PipelineOptions = options()) {
        val root = temp.resolve("invalid-$i")
        val datum = write(root, text)
        val port = provider.create(context, selected).first().apply(root)
        assertEquals(0, port.changeCount, port.toString())
        assertTrue(port.refusals.isNotEmpty() || port.errors.isNotEmpty(), port.toString())
        assertEquals(text, Files.readString(datum))
    }

    @Test fun doNotChangeForeignOrUnprovenStateIdentities() {
        hold(0, source.replace("Block b = s.getBlock();", "Block b = owner;"))
        hold(1, source.replace("this.owner = input.getBlock();", "this.owner = null;"))
        hold(2, source.replace("this.value = input;", "this.value = input; owner = null;"))
        hold(3, source.replace("this.value = input;", "this.value = input; input = null;"))
        hold(4, source.replace("owner.getMetaFromState(input)", "owner.getMetaFromState(this.value)"))
        hold(5, source.replace("private Block owner", "public Block owner"))
        hold(6, source.replace("b.getStateFromMeta(m)", "b.getStateFromMeta(m++)"))
        hold(7, source.replace("b.getStateFromMeta(m)", "b.getStateFromMeta(/*keep*/m)"))
        hold(8, source.replace("IBlockState view()", "Object view()"))
    }

    @Test fun noNativeConsumersAndNoCrossUnitPartialWrite() {
        val root = temp.resolve("world")
        val datum = write(root, source)
        val world = """
            package sample;
            public final class Place {
                public void place(net.minecraft.world.World w, net.minecraft.util.BlockPos p, Datum data) {
                    w.setBlockState(p, data.view(), 2);
                }
            }
        """.trimIndent()
        val consumer = write(root, world, "Place")
        val port = rule().apply(root)
        assertEquals(0, port.changeCount, port.toString())
        assertTrue(port.refusals.isNotEmpty() || port.errors.isNotEmpty(), port.toString())
        assertEquals(source, Files.readString(datum))
        assertEquals(world, Files.readString(consumer))
    }

    @Test fun explicitDataRoleAndPinnedArtifactAreMandatory() {
        val selected = options()
        val lines = Files.readAllLines(requireNotNull(selected.routeRuleInputs))
        for ((i, wrong) in listOf(23 to "wrong", 24 to lines[17], 25 to "allow-native-world")) {
            val path = temp.resolve("inputs-$i.txt")
            Files.write(path, lines.toMutableList().apply { set(i, wrong) })
            hold(i, source, selected.copy(routeRuleInputs = path))
        }
    }
}
