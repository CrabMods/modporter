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

class ForgeTypedDecorationSlotsPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedDecorationSlots.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_DECORATION_INPUTS")
        val catalog = System.getenv("MODPORTER_FORGE189_DECORATION_CATALOG")
        assumeTrue(!manifest.isNullOrBlank() && !catalog.isNullOrBlank())
        return PipelineOptions(portCandidates = PortCandidateCatalog.load(Path.of(requireNotNull(catalog))),
            routeRuleInputs = Path.of(requireNotNull(manifest)), validatedRouteRuleInputProfile = profile)
    }
    private fun rule() = provider.create(context, options()).first()

    @Test fun dependsOnItsOwnCatalogAndKeepsOldProfilesSeparate() {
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
        import net.minecraftforge.event.terraingen.DecorateBiomeEvent;
        import net.minecraftforge.event.terraingen.DecorateBiomeEvent.Decorate;
        import net.minecraftforge.event.terraingen.DecorateBiomeEvent.Decorate.EventType;
        public class Reader {
            public boolean matches(Decorate e){return e.type == EventType.TREE;}
            public boolean reversed(Decorate e){return EventType.GRASS != e.type;}
            private Snapshot copy(DecorateBiomeEvent e){return new Snapshot(e.pos);}
            private Snapshot inherited(Decorate child){return new Snapshot(child.pos);}
            static class Foreign { EventType type; }
            boolean own(Foreign e){return e.type == EventType.GRASS;}
        }
    """.trimIndent()
    private fun files(folder: Path, text: String, snapshot: String = carrier): List<Path> {
        val base = Files.createDirectories(folder.resolve("src/main/java/sample"))
        return listOf(Files.writeString(base.resolve("Reader.java"), text),
            Files.writeString(base.resolve("Snapshot.java"), snapshot))
    }
    @Test fun identityAndVerifiedSnapshotRetainTheOriginalRead() {
        val (reader, position) = files(temp, source)
        val first = rule()
        val analysis = first.analyze(temp)
        assertEquals(7, analysis.acceptedMatches.size, analysis.toString())
        assertEquals(source, Files.readString(reader))
        val edit = first.apply(temp)
        assertEquals(7, edit.acceptedMatches.size, edit.toString())
        val type = ForgeTypedDecorationSlots.replacement("decoration|type|e")
        val origin = ForgeTypedDecorationSlots.replacement("decoration|origin|e")
        val inherited = ForgeTypedDecorationSlots.replacement("decoration|origin|child")
        val expected = source.replace("e.type == EventType.TREE", "$type == EventType.TREE")
            .replace("EventType.GRASS != e.type", "EventType.GRASS != $type")
            .replace("Snapshot(e.pos)", "Snapshot($origin)").replace("Snapshot(child.pos)", "Snapshot($inherited)")
        assertEquals(expected, Files.readString(reader))
        assertEquals(carrier.replace("util.BlockPos", "util.math.BlockPos"), Files.readString(position))
        assertFalse(Files.exists(temp.resolve("modporter-runtime")))
        assertTrue(edit.notes.any { "TerrainGen" in it.toString() })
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

    @Test fun rejectOrdinalEscapeUnboundConstantsAndIndirectReceivers() {
        val which = "e.type == EventType.TREE"
        listOf("e.type.ordinal() == 14", "e.type != null", "e.type.equals(EventType.TREE)",
            "e./*keep*/type == EventType.TREE", "((Decorate)(Object)e).type == EventType.TREE").forEachIndexed { i, change ->
            refuse(i, source.replace(which, change))
        }
    }

    @Test fun rejectAnUnprovenPositionConsumerOrInterposedHelper() {
        refuse(0, source.replace("Snapshot(e.pos)", "Snapshot(e./*keep*/pos)"))
        refuse(1, source.replace("Snapshot(e.pos)", "Snapshot(null)"), carrier.replace("p.getZ()", "p.getY()"))
        refuse(2, source, carrier.replace("p.getZ()", "p.getX()"))
        refuse(3, source.replace("public class Reader {", "public class Reader { static class com {}"))
        refuse(4, source.replace("public class Reader {", "public class Reader { String m = \"modporter_legacy_runtime_1122\";"))
    }
}
