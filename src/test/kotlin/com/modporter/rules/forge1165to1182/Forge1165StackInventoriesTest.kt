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

class Forge1165StackInventoriesTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val javaRoot get() = project.resolve("src/main/java")
    private val marker get() = root.resolve("inventory.txt")
    private val binary get() = root.resolve("vendor/legacy/Label.class")
    private val profile = Forge1165EnergyCells.inventoryProfile
    private val base get() = javaRoot.resolve("line/Channel.java")
    private val port get() = javaRoot.resolve("depot/Socket.java")
    private val item get() = javaRoot.resolve("depot/Cell.java")
    private val samples get() = mapOf(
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
            import net.minecraftforge.items.IItemHandler;
            import net.minecraftforge.items.CapabilityItemHandler;
            public final class Socket extends Channel<IItemHandler> {
                public static final ResourceLocation CELL = new ResourceLocation(Label.ID, "aux/cell-3");
                public Socket(NonNullSupplier<IItemHandler> source) {
                    super(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, source);
                }
            }
        """.trimIndent().replace("\n", "\r\n"),
        item to """
            package depot;
            import net.minecraftforge.items.ItemStackHandler;
            import net.minecraft.nbt.CompoundNBT;
            import net.minecraft.item.ItemStack;
            import net.minecraftforge.common.util.Constants;
            public final class Cell extends ItemStackHandler {
                private boolean ready = false;
                private final ItemStack mount;
                public Cell(final ItemStack owner, int span) {
                    super(span);
                    this.mount = owner;
                    final CompoundNBT source = this.mount.getOrCreateTag();
                    if (source.contains(Socket.CELL.toString(), Constants.NBT.TAG_COMPOUND)) {
                        this.deserializeNBT(null);
                    } else { this.serializeNBT(); }
                }
                @Override public void onContentsChanged(int n) { this.serializeNBT(); }
                @Override public void deserializeNBT(CompoundNBT ignored) {
                    CompoundNBT saved = this.mount.getOrCreateTag();
                    super.deserializeNBT(saved.getCompound(Socket.CELL.toString()));
                    this.ready = true;
                }
                @Override public ItemStack getStackInSlot(final int at) {
                    if (!this.ready) { this.deserializeNBT(null); }
                    return super.getStackInSlot(at);
                }
                @Override public CompoundNBT serializeNBT() {
                    // CompoundNBT and Constants.NBT stay literal in a comment.
                    CompoundNBT dest = this.mount.getOrCreateTag();
                    dest.put(Socket.CELL.toString(), super.serializeNBT());
                    return null;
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
        assertEquals(3, applied.totalChanges, applied.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        assertEquals(plan.passResults.flatMap { it.changes }, applied.passResults.flatMap { it.changes })
        val active = applied.passResults.flatMap { it.ruleOutcomes() }.filter { it.changes > 0 }
        assertEquals(mapOf(profile to 3), active.associate { it.ruleId to it.accepted })
        val after = snapshot()
        assertTrue("new ResourceLocation(\"garden\", \"aux/cell-3\")" in after.getValue(port))
        assertTrue("super(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY.isRegistered() ? CapabilityItemHandler.ITEM_HANDLER_CAPABILITY : null, source);" in after.getValue(port))
        assertFalse("\n" in after.getValue(port).replace("\r\n", ""))
        assertTrue("CompoundTag dest" in after.getValue(item))
        assertTrue("Tag.TAG_COMPOUND" in after.getValue(item))
        assertTrue("// CompoundNBT and Constants.NBT stay literal" in after.getValue(item))
        assertTrue("super.deserializeNBT(saved.getCompound(Socket.CELL.toString()))" in after.getValue(item))
        assertTrue("import net.minecraft.core.Direction;" in after.getValue(base))
        val replay = run()
        assertEquals(0, replay.totalChanges + replay.totalErrors + replay.totalSkipped)
        assertEquals(after, snapshot())
        reject(port, ".isRegistered() ? CapabilityItemHandler.ITEM_HANDLER_CAPABILITY : null", "")
        reject(port, "? CapabilityItemHandler.ITEM_HANDLER_CAPABILITY : null", "? null : CapabilityItemHandler.ITEM_HANDLER_CAPABILITY")
        reject(item, "Tag.TAG_COMPOUND", "Tag.TAG_ANY_NUMERIC")
    }

    @Test fun aStorageProtocolCannotRunInTheEnergyOrViewOnlyProfile() {
        install()
        val old = Files.readString(marker)
        for (other in listOf(Forge1165EnergyCells.profile, Forge1165CapabilityViews.profile)) {
            Files.writeString(marker, old.replaceFirst(profile, other))
            hold()
        }
        Files.writeString(marker, old)
        Files.delete(item)
        hold()
        Files.writeString(item, samples.getValue(item))
        Files.delete(port)
        hold()
    }

    @Test fun requireSharedKeyAndDirectFreshLazyCapture() {
        install()
        reject(base, "q == this.kind", "q != this.kind")
        reject(port, "CapabilityItemHandler.ITEM_HANDLER_CAPABILITY,", "null,")
        reject(port, "Label.ID", "\"garden\"")
        reject(port, "\"aux/cell-3\"", "\"../not-a-path\"")
        reject(port, "ITEM_HANDLER_CAPABILITY, source", "ITEM_HANDLER_CAPABILITY, source::get")
        reject(item, "saved.getCompound(Socket.CELL.toString())", "saved.getCompound(\"elsewhere\")")
        install(mod = "orchard")
        hold()
        install(field = "orchard")
        hold()
    }

    @Test fun rejectChangedFirstReadOwnershipAndSerializerProtocol() {
        install()
        reject(item, "ready = false", "ready = true")
        reject(item, "if (!this.ready)", "if (this.ready)")
        reject(item, "getStackInSlot(at)", "getStackInSlot(at + 1)")
        reject(item, "super(span)", "super(span + 1)")
        reject(item, "return null;", "return dest;")
        reject(item, "this.ready = true", "this.ready = false")
        reject(item, "saved.getCompound(Socket.CELL.toString())", "ignored")
        reject(item, "Constants.NBT.TAG_COMPOUND", "10")
        reject(item, "dest.put(", "this.ready = false; dest.put(")
        reject(item, "saved = this.mount.getOrCreateTag()", "saved = this.mount.getTag()")
        reject(item, "onContentsChanged(int n) { this.serializeNBT(); }", "onContentsChanged(int n) { }")
        reject(item, "this.deserializeNBT(null)", "this.deserializeNBT(new CompoundNBT())")
    }

    @Test fun lateMountedStackChangeRestoresOwnedFilesButNotTheOtherWriter() {
        install()
        var fired = false
        val changed = samples.getValue(item) + "\n// later edit\n"
        val writer = Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            if (!fired && to == item) {
                fired = true
                Files.writeString(item, changed)
            }
        }
        val pass = Forge1165SlotRecordsPass(marker, writer, stackInventory = true)
        val result = pass.apply(project, inventory(pass))
        assertTrue(fired)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        val all = snapshot()
        val backup = (all.keys - samples.keys).single()
        assertTrue(backup.parent == item.parent && backup.fileName.toString().startsWith(".modporter-namespace-"))
        assertTrue(backup.fileName.toString().endsWith(".backup"))
        assertTrue(result.errors.any { it.contains(item.toString()) && it.contains(backup.toString()) })
        assertEquals(samples.getValue(item), all.getValue(backup))
        // A Path is also Iterable<Path>; compare the complete map, not map-minus-components.
        assertEquals(samples + (item to changed) + (backup to samples.getValue(item)), all)
    }

    @Test fun beforeReplacingTheSecondFileRestoreTheFirstAndLeaveNoStagingFiles() {
        install()
        var concurrent: Path? = null
        val writer = Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            if (concurrent == null && to in samples.keys) {
                val pending = samples.keys.first { it != to }
                concurrent = pending
                Files.writeString(pending, samples.getValue(pending) + "\n// pending writer\n")
            }
        }
        val pass = Forge1165SlotRecordsPass(marker, writer, stackInventory = true)
        val result = pass.apply(project, inventory(pass))
        val edited = requireNotNull(concurrent)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(samples + (edited to (samples.getValue(edited) + "\n// pending writer\n")), snapshot())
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
