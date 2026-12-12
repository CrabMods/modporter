package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165CapabilityViewsTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("project")
    private val tree get() = project.resolve("src/main/java/sensors")
    private val marker get() = root.resolve("inputs")
    private val main get() = tree.resolve("SingleSensor.java")
    private val profile = Forge1165CapabilityViews.profile
    private val text = """
        package sensors;
        import net.minecraftforge.common.util.NonNullSupplier;
        import net.minecraft.util.Direction;
        import net.minecraftforge.common.capabilities.Capability;
        import net.minecraftforge.common.util.LazyOptional;
        import net.minecraftforge.common.capabilities.ICapabilityProvider;
        // net.minecraft.util.Direction stays in this explanation.
        public final class SingleSensor<V> implements ICapabilityProvider {
            private final LazyOptional<V> cache;
            protected final Capability<V> key;
            public SingleSensor(Capability<V> token, NonNullSupplier<V> supply) {
                this.key = token;
                this.cache = LazyOptional.of(supply);
            }
            @Override public <R> LazyOptional<R> getCapability(final Capability<R> test, Direction face) {
                return test == this.key ? this.cache.cast() : LazyOptional.empty();
            }
        }
    """.trimIndent()
    private val modern get() = text.replace("import net.minecraft.util.Direction;", "import net.minecraft.core.Direction;")

    private fun install() {
        val source = System.getProperty("modporter.capabilityView.marker")
        assumeTrue(source != null, "Requires authenticated .31 sides, the target SDK and runtime APIs")
        Files.createDirectories(tree)
        Files.copy(Path.of(requireNotNull(source)), marker)
        assertEquals(profile, Files.readAllLines(marker).first())
        Files.writeString(main, text)
    }
    private fun snapshot() = Files.walk(project).use { stream ->
        stream.filter { Files.isRegularFile(it) }.toList().associateWith { Files.readString(it) }
    }
    private fun run(preview: Boolean = false) =
        MigrationEngine.run(project, MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true), PipelineOptions(offline = true, routeRuleInputs = marker), dryRun = preview)
    private fun hold() {
        val before = snapshot()
        val outcome = run()
        assertEquals(0, outcome.totalChanges)
        assertTrue(outcome.totalErrors + outcome.totalSkipped > 0)
        assertTrue(outcome.passResults.flatMap { it.acceptedMatches }.isEmpty())
        assertEquals(before, snapshot())
    }
    private fun unsafe(original: String, changed: String) {
        assertTrue(original in text)
        Files.writeString(main, text.replace(original, changed))
        hold()
        Files.writeString(main, text)
    }

    @Test fun keepsOriginalLookupAndLazyHandleWithNoImportSubstringEdits() {
        install()
        val initial = snapshot()
        val plan = run(true)
        assertEquals(initial, snapshot())
        val result = run()
        assertEquals(1, result.totalChanges, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, result.totalErrors + result.totalSkipped)
        assertEquals(plan.passResults.flatMap { it.changes }, result.passResults.flatMap { it.changes })
        val active = result.passResults.flatMap { it.ruleOutcomes() }.single { it.changes > 0 }
        assertTrue(active.registered && active.ruleId == profile && active.accepted == 1)
        assertEquals(0, active.refused + active.fallbacks)
        assertEquals(modern, Files.readString(main))
        val before = snapshot()
        val replay = run()
        assertEquals(0, replay.totalErrors + replay.totalChanges + replay.totalSkipped)
        assertEquals(before, snapshot())
    }

    @Test fun directionSensitiveDispatchNullHandlingAndDerivedOptionalsStayClosed() {
        install()
        unsafe("test == this.key", "face == null && test == this.key")
        unsafe("test == this.key", "this.key.equals(test)")
        unsafe("test == this.key", "test != this.key")
        unsafe("this.cache.cast()", "this.cache.lazyMap(x -> x).cast()")
        unsafe("LazyOptional.empty()", "this.cache.cast()")
    }

    @Test fun earlyResolveAndSupplierDriftNeverCreateASecondView() {
        install()
        unsafe("of(supply)", "of(null)")
        unsafe("of(supply)", "of(() -> supply.get())")
        unsafe("this.key = token;", "this.key = token; supply.get();")
        unsafe("this.key = token;", "this.key = null;")
        unsafe("private final LazyOptional<V>", "private LazyOptional<V>")
        unsafe("return test", "this.cache.invalidate(); return test")
    }

    @Test fun graphIsBoundOnBothSidesAndEveryPeerIsClassified() {
        install()
        val peer = tree.resolve("Reserve.java")
        val source = text.replace("SingleSensor", "Reserve").replace("public final class", "public abstract class")
            .replace("private final", "public final")
        Files.writeString(peer, source.replace("this.key = token;", "this.key = null;"))
        hold()
        Files.writeString(peer, source.replace("import net.minecraft.util.Direction;", "import net.minecraft.core.Direction;"))
        hold()
        Files.writeString(peer, source)
        assertEquals(2, run().totalChanges)
        assertEquals(modern, Files.readString(main))
        val ported = Files.readString(peer)
        assertEquals(source.replace("import net.minecraft.util.Direction;", "import net.minecraft.core.Direction;"), ported)
        Files.writeString(peer, ported.replace("test == this.key", "test != this.key"))
        hold()
    }

    @Test fun serializedStorageExtraRolesAndShadowedForgeTypesRemainRejected() {
        install()
        unsafe("implements ICapabilityProvider", "implements ICapabilityProvider, java.io.Serializable")
        unsafe("this.key = token;", "this.key = token; if (supply == null) throw new IllegalArgumentException();")
        val foreign = project.resolve("src/main/java/net/minecraftforge/common/util/NonNullSupplier.java")
        Files.createDirectories(foreign.parent)
        Files.writeString(foreign, "package net.minecraftforge.common.util; public interface NonNullSupplier<X> { X get(); }")
        hold()
        Files.delete(foreign)
        Files.writeString(tree.resolve("Anonymous.java"), "package sensors; public class Anonymous { public int key; }")
        hold()
    }

    @Test fun markerSwapsAndResourcePeersCannotAuthorizePartialChanges() {
        install()
        val raw = Files.readAllLines(marker)
        val swapped = raw.toMutableList()
        swapped[1] = raw[2]
        swapped[2] = raw[1]
        Files.write(marker, swapped)
        hold()
        Files.write(marker, listOf(Forge1165PlayerStateBindings.profile) + raw.drop(1))
        hold()
        Files.write(marker, raw)
        val resource = project.resolve("src/main/resources/pack.mcmeta")
        Files.createDirectories(resource.parent)
        Files.writeString(resource, """{"pack":{"description":"fixture","pack_format":6}}""")
        hold()
    }
}
