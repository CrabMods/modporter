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

class Forge1165EnergyCellsTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val javaRoot get() = project.resolve("src/main/java")
    private val marker get() = root.resolve("energy.txt")
    private val binary get() = root.resolve("vendor/legacy/Label.class")
    private val profile = Forge1165EnergyCells.profile
    private val api get() = javaRoot.resolve("line/Adjustable.java")
    private val base get() = javaRoot.resolve("line/Channel.java")
    private val port get() = javaRoot.resolve("depot/Socket.java")
    private val stock get() = javaRoot.resolve("depot/Flywheel.java")
    private val item get() = javaRoot.resolve("depot/Cell.java")
    private val samples get() = mapOf(
        api to """
            package line;
            import net.minecraftforge.energy.IEnergyStorage;
            public interface Adjustable extends IEnergyStorage {
                double level();
                void reset(int n);
            }
        """.trimIndent(),
        base to """
            package line;
            import net.minecraftforge.common.capabilities.ICapabilityProvider;
            import net.minecraftforge.common.util.LazyOptional;
            import net.minecraftforge.common.util.NonNullSupplier;
            import net.minecraft.util.Direction;
            import net.minecraftforge.common.capabilities.Capability;
            public abstract class Channel<A> implements ICapabilityProvider {
                private final Capability<A> kind;
                private final LazyOptional<A> cache;
                protected Channel(Capability<A> k, NonNullSupplier<A> build) {
                    this.kind = k;
                    this.cache = LazyOptional.of(build);
                }
                @Override public <B> LazyOptional<B> getCapability(Capability<B> q, Direction face) {
                    return q == this.kind ? this.cache.cast() : LazyOptional.empty();
                }
            }
        """.trimIndent(),
        port to """
            package depot;
            import line.Channel;
            import legacy.Label;
            import net.minecraft.util.ResourceLocation;
            import net.minecraftforge.common.util.NonNullSupplier;
            import net.minecraftforge.energy.IEnergyStorage;
            import net.minecraftforge.energy.CapabilityEnergy;
            public final class Socket extends Channel<IEnergyStorage> {
                public static final ResourceLocation CELL = new ResourceLocation(Label.ID, "aux/cell-3");
                public Socket(NonNullSupplier<IEnergyStorage> source) {
                    super(CapabilityEnergy.ENERGY, source);
                }
            }
        """.trimIndent().replace("\n", "\r\n"),
        stock to """
            package depot;
            import net.minecraftforge.energy.EnergyStorage;
            import line.Adjustable;
            import net.minecraft.util.math.MathHelper;
            public final class Flywheel extends EnergyStorage implements Adjustable {
                public Flywheel(int n, int i, int o, int v) {
                    super(n, i, o, v);
                }
                @Override public double level() { return (double)this.getEnergyStored() / (double)this.getMaxEnergyStored(); }
                @Override public void reset(int v) { this.energy = MathHelper.clamp(v, 0, this.getMaxEnergyStored()); }
            }
        """.trimIndent(),
        item to """
            package depot;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraftforge.common.util.Constants;
            import line.Adjustable;
            import net.minecraft.util.math.MathHelper;
            import net.minecraft.item.ItemStack;
            public final class Cell implements Adjustable {
                protected int ceiling;
                protected int drain;
                protected int intake;
                private final ItemStack pack;
                public Cell(ItemStack s, int n, int fill, int use, int seed) {
                    this.pack = s;
                    this.ceiling = n;
                    this.intake = fill;
                    this.drain = use;
                    final CompoundNBT data = this.pack.getTag();
                    if (data == null || !data.contains(Socket.CELL.toString(), Constants.NBT.TAG_INT)) {
                        this.reset(seed);
                    }
                }
                @Override public int getMaxEnergyStored() { return this.ceiling; }
                @Override public boolean canReceive() { return this.intake > 0; }
                @Override public boolean canExtract() { return this.drain > 0; }
                @Override public int getEnergyStored() {
                    CompoundNBT read = this.pack.getTag();
                    return read != null ? read.getInt(Socket.CELL.toString()) : 0;
                }
                @Override public int extractEnergy(int out, boolean preview) {
                    if (!this.canExtract() || out <= 0) { return 0; }
                    int debit = Math.min(out, Math.min(this.getEnergyStored(), this.drain));
                    if (!preview) { this.reset(this.getEnergyStored() - debit); }
                    return debit;
                }
                @Override public void reset(int v) {
                    // CompoundNBT and MathHelper.clamp stay literal in a comment.
                    CompoundNBT dest = this.pack.getOrCreateTag();
                    dest.putInt(Socket.CELL.toString(), MathHelper.clamp(v, 0, this.getMaxEnergyStored()));
                }
                @Override public int receiveEnergy(int in, boolean dry) {
                    if (!this.canReceive() || in <= 0) { return 0; }
                    final int credit = Math.min(in, Math.min(this.getMaxEnergyStored() - this.getEnergyStored(), this.intake));
                    if (!dry) { this.reset(this.getEnergyStored() + credit); }
                    return credit;
                }
                @Override public double level() {
                    return (double)this.getEnergyStored() / (double)this.getMaxEnergyStored();
                }
            }
        """.trimIndent()
    )

    private fun install(mod: String = "garden", field: String = "garden") {
        val supplied = System.getProperty("modporter.equippedPackage.marker")
        assumeTrue(supplied != null, "Requires patched client/server and the named target compiler class paths")
        val rows = Files.readAllLines(Path.of(requireNotNull(supplied)))
        assertEquals(19, rows.size)
        assertEquals(Forge1165StatePackage.profile, rows.first())
        val source = Files.createDirectories(root.resolve("source/legacy")).resolve("Label.java")
        Files.writeString(source, """
            package legacy;
            import net.minecraftforge.fml.common.Mod;
            @Mod("$mod")
            public final class Label {
                public static final String ID = "$field";
                public static final String OTHER = "$field";
            }
        """.trimIndent())
        val sdk = (listOf(rows[1]) + rows.slice(4..9) + rows[16]).joinToString(java.io.File.pathSeparator)
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
            "--release", "8", "-proc:none", "-implicit:none", "-sourcepath", "", "-classpath", sdk,
            "-d", root.resolve("vendor").toString(), source.toString()))
        val digest = java.util.HexFormat.of().formatHex(
            java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(binary)))
        Files.writeString(marker, (listOf(profile) + rows.drop(1) +
            listOf("legacy.Label", binary.toString(), digest, "garden")).joinToString("\n", postfix = "\n"))
        for ((file, code) in samples) {
            Files.createDirectories(file.parent)
            Files.writeString(file, code)
        }
    }

    private fun run(preview: Boolean = false) =
        MigrationEngine.run(project, MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true), PipelineOptions(offline = true, routeRuleInputs = marker), dryRun = preview)
    private fun snapshot() = Files.walk(project).use { paths ->
        paths.filter { Files.isRegularFile(it) }.toList().associateWith { Files.readString(it) }
    }
    private fun hold() {
        val before = snapshot()
        val result = run()
        assertEquals(0, result.totalChanges)
        assertTrue(result.totalErrors + result.totalSkipped > 0)
        assertTrue(result.passResults.flatMap { it.acceptedMatches }.isEmpty())
        assertEquals(before, snapshot())
    }
    private fun reject(path: Path, needle: String, replacement: String) {
        val body = Files.readString(path)
        assertTrue(needle in body)
        Files.writeString(path, body.replace(needle, replacement))
        hold()
        Files.writeString(path, body)
    }

    @Test fun previewPreservesTheSourceAndPortRebindsThePhaseGuard() {
        install()
        val plan = run(true)
        assertEquals(samples, snapshot())
        val applied = run()
        assertEquals(4, applied.totalChanges, applied.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        assertEquals(plan.passResults.flatMap { it.changes }, applied.passResults.flatMap { it.changes })
        val active = applied.passResults.flatMap { it.ruleOutcomes() }.filter { it.changes > 0 }
        assertEquals(mapOf(profile to 4), active.associate { it.ruleId to it.accepted })
        val after = snapshot()
        assertEquals(samples[api], after[api])
        assertTrue("new ResourceLocation(\"garden\", \"aux/cell-3\")" in after.getValue(port))
        assertTrue("super(CapabilityEnergy.ENERGY.isRegistered() ? CapabilityEnergy.ENERGY : null, source);" in after.getValue(port))
        assertFalse("\n" in after.getValue(port).replace("\r\n", ""))
        assertTrue("CompoundTag dest" in after.getValue(item))
        assertTrue("Tag.TAG_INT" in after.getValue(item))
        assertTrue("// CompoundNBT and MathHelper.clamp stay literal" in after.getValue(item))
        assertTrue("Mth.clamp" in after.getValue(stock))
        assertTrue("import net.minecraft.core.Direction;" in after.getValue(base))
        val replay = run()
        assertEquals(0, replay.totalChanges + replay.totalErrors + replay.totalSkipped)
        assertEquals(after, snapshot())
        reject(port, ".isRegistered() ? CapabilityEnergy.ENERGY : null", "")
        reject(port, "? CapabilityEnergy.ENERGY : null", "? null : CapabilityEnergy.ENERGY")
        reject(item, "Tag.TAG_INT", "Tag.TAG_ANY_NUMERIC")
    }

    @Test fun itemOnlyGraphIsIndependentOfStockStorage() {
        install()
        Files.delete(stock)
        val result = run()
        assertEquals(3, result.totalChanges, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, result.totalErrors + result.totalSkipped)
        assertFalse(Files.exists(stock))
        assertEquals(samples[api], Files.readString(api))
    }

    @Test fun requireSharedKeyAndDirectFreshLazyCapture() {
        install()
        reject(base, "q == this.kind", "q != this.kind")
        reject(port, "CapabilityEnergy.ENERGY,", "null,")
        reject(port, "Label.ID", "\"garden\"")
        reject(port, "\"aux/cell-3\"", "\"../not-a-path\"")
        reject(port, "ENERGY, source", "ENERGY, source::get")
        reject(item, "read.getInt(Socket.CELL.toString())", "read.getInt(\"elsewhere\")")
        install(mod = "orchard")
        hold()
        install(field = "orchard")
        hold()
    }

    @Test fun rejectSimulatedMutationOrChangedOperandAndNbtKinds() {
        install()
        reject(item, "if (!dry)", "if (dry)")
        reject(item, "this.getEnergyStored() - debit", "this.getEnergyStored() + debit")
        reject(item, "Math.min(out,", "Math.max(out,")
        reject(item, "this.intake = fill", "this.intake = use")
        reject(item, "Constants.NBT.TAG_INT", "99")
        reject(item, "this.reset(seed)", "this.reset(n)")
        reject(item, "read = this.pack.getTag()", "read = this.pack.getOrCreateTag()")
        reject(item, "v, 0, this.getMaxEnergyStored()", "v, 1, this.getMaxEnergyStored()")
        reject(stock, "super(n, i, o, v)", "super(n, o, i, v)")
        reject(stock, "(double)this.getEnergyStored()", "(float)this.getEnergyStored()")
    }

    @Test fun lateInterfaceChangeRestoresOwnedFilesButNotTheOtherWriter() {
        install()
        var fired = false
        val changed = samples.getValue(api) + "\n// later edit\n"
        val writer = Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            if (!fired && to in samples.keys) {
                fired = true
                Files.writeString(api, changed)
            }
        }
        val pass = Forge1165SlotRecordsPass(marker, writer, energyCells = true)
        val result = pass.apply(project, inventory(pass))
        assertTrue(fired)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(samples + (api to changed), snapshot())
    }

    private fun inventory(pass: Forge1165SlotRecordsPass): List<com.modporter.core.pipeline.PassResult> {
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true)
        val resources = Forge1165ToForge1182RulePackProvider().create(context, PipelineOptions(offline = true)).first()
        assertEquals("Forge translation-only pack metadata", resources.name)
        val route = pass.route(emptyList(), resources, true)
        val preceding = route.dropLast(1).map { it.apply(project) }
        assertTrue(preceding.all { it.errorCount == 0 && it.skipped.isEmpty() && it.changes.isEmpty() },
            preceding.flatMap { it.errors }.joinToString())
        return preceding
    }
}
