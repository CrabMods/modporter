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
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

class Forge1165PlayerStateBindingsTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("src-case")
    private val tree get() = project.resolve("src/main/java/wind")
    private val marker get() = root.resolve("inputs")
    private val event get() = tree.resolve("Motion.java")
    private val api get() = tree.resolve("Gauge.java")
    private val instance get() = tree.resolve("MutableGauge.java")
    private val gate get() = tree.resolve("Gate.java")
    private val profile = Forge1165PlayerStateBindings.profile
    private val payload = """
        package wind;
        import net.minecraft.entity.player.PlayerEntity;
        import net.minecraftforge.eventbus.api.Event;
        import net.minecraftforge.eventbus.api.Cancelable;
        // A PlayerEntity comment is not a type reference.
        @Deprecated @Cancelable
        public final class Motion extends Event {
            private final PlayerEntity actor;
            private boolean allowed;
            private double step;
            public Motion(PlayerEntity actor, boolean allowed, double step) {
                this.actor = actor;
                this.allowed = allowed;
                this.step = step;
            }
            public PlayerEntity actor() { return this.actor; }
            public boolean allowed() { return this.allowed; }
            public void setAllowed(boolean allowed) { this.allowed = allowed; }
            public double step() { return this.step; }
            public void setStep(double step) { this.step = step; }
        }
    """.trimIndent()
    private val contract = """
        package wind;
        import net.minecraft.util.math.MathHelper;
        public interface Gauge {
            int limit();
            int value();
            void setValue(int n);
            default void adjust(int delta) {
                this.setValue(MathHelper.clamp(this.value() + delta, 0, this.limit()));
            }
        }
    """.trimIndent()
    private val concrete = """
        package wind;
        import net.minecraft.util.math.MathHelper;
        public class MutableGauge implements Gauge {
            private final int cap;
            private int value;
            public MutableGauge(int cap) { this.cap = cap; this.setValue(0); }
            @Override public int limit() { return this.cap; }
            @Override public int value() { return this.value; }
            @Override public void setValue(int n) { this.value = MathHelper.clamp(n, 0, this.limit()); }
        }
    """.trimIndent()
    private val role = """
        package wind;
        import net.minecraft.entity.player.PlayerEntity;
        import net.minecraft.inventory.EquipmentSlotType;
        import net.minecraftforge.energy.IEnergyStorage;
        public interface Gate extends IEnergyStorage {
            boolean active(PlayerEntity host, EquipmentSlotType place);
        }
    """.trimIndent()

    private fun install() {
        val source = System.getProperty("modporter.playerState.marker")
        assumeTrue(source != null, "Needs the authenticated source sides, target SDK and both event buses")
        Files.createDirectories(tree)
        Files.copy(Path.of(requireNotNull(source)), marker)
        assertEquals(profile, Files.readAllLines(marker).first())
        Files.writeString(event, payload)
        Files.writeString(api, contract)
        Files.writeString(instance, concrete)
        Files.writeString(gate, role)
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
        val result = run()
        assertEquals(0, result.totalChanges)
        assertTrue(result.totalErrors + result.totalSkipped > 0)
        assertTrue(result.passResults.flatMap { it.acceptedMatches }.isEmpty())
        assertEquals(before, snapshot())
    }
    private fun reject(path: Path, key: String, changed: String) {
        val before = Files.readString(path)
        assertTrue(key in before)
        Files.writeString(path, before.replace(key, changed))
        hold()
        Files.writeString(path, before)
    }

    @Test fun directEventsAndDefaultMethodsRetainTheirOwnSourceSurface() {
        install()
        val initial = snapshot()
        val preview = run(true)
        assertEquals(initial, snapshot())
        val port = run()
        assertEquals(4, port.totalChanges, port.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, port.totalErrors + port.totalSkipped)
        assertEquals(preview.passResults.flatMap { it.changes }, port.passResults.flatMap { it.changes })
        val active = port.passResults.flatMap { it.ruleOutcomes() }.single { it.changes > 0 }
        assertTrue(active.registered && active.ruleId == profile && active.accepted == 4)
        assertEquals(0, active.refused + active.fallbacks)
        val expected = payload.replace("minecraft.entity.", "minecraft.world.entity.")
            .replace("PlayerEntity", "Player").replace("// A Player comment", "// A PlayerEntity comment")
        assertEquals(expected, Files.readString(event))
        val modern = role.replace("minecraft.inventory.", "minecraft.world.entity.")
            .replace("minecraft.entity.", "minecraft.world.entity.")
            .replace("PlayerEntity", "Player").replace("EquipmentSlotType", "EquipmentSlot")
        assertEquals(modern, Files.readString(gate))
        for ((path, text) in listOf(api to contract, instance to concrete)) {
            assertEquals(text.replace("minecraft.util.math.", "minecraft.util.").replace("MathHelper", "Mth"),
                Files.readString(path))
        }
        val after = snapshot()
        val next = run()
        assertEquals(0, next.totalChanges + next.totalErrors + next.totalSkipped)
        assertEquals(after, snapshot())
    }

    @Test fun envelopeAndForgeTransformsCannotBeSilentlyRepurposed() {
        install()
        reject(event, "private final PlayerEntity", "private PlayerEntity")
        reject(event, "this.allowed = allowed;", "this.allowed = !allowed;")
        reject(event, "return this.actor;", "return null;")
        reject(event, "return this.step;", "return this.step + 0.0;")
        reject(event, "@Deprecated", "@Event.HasResult")
        reject(event, "class Motion extends Event {", "class Motion extends Event { public boolean isCancelable() { return true; }")
        reject(event, "public void setStep", "public synchronized void setStep")
        reject(event, "this.step = step;", "this.step = step; this.setCanceled(true);")
        reject(event, "public final class", "public abstract class")
    }

    @Test fun arithmeticSelectorsAndInheritedBodiesStayTyped() {
        install()
        reject(api, "this.value() + delta", "this.value() * delta")
        reject(api, "MathHelper.clamp", "java.lang.Math.max")
        reject(instance, "MathHelper.clamp(n, 0, this.limit())", "(int) MathHelper.clamp((float) n, 0.0F, this.limit())")
        reject(instance, "this.setValue(0);", "this.value++;")
        reject(instance, "@Override public void", "public void")
        reject(api, "int value();", "int value(); static int injected() { return 3; }")
        reject(api, "void adjust(int delta)", "void adjust(int... delta)")
        reject(gate, "EquipmentSlotType place", "EquipmentSlotType[] place")
        reject(gate, "public interface Gate", "public interface Gate<T>")
    }

    @Test fun aConcreteEnergyBaseOrUnboundSubscriberBlocksAllWrites() {
        install()
        val extra = tree.resolve("Cell.java")
        Files.writeString(extra, """
            package wind;
            import net.minecraftforge.energy.EnergyStorage;
            public class Cell extends EnergyStorage {
                public Cell(int capacity) { super(capacity); }
            }
        """.trimIndent())
        hold()
        Files.writeString(extra, """
            package wind;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            public class Cell {
                @SubscribeEvent public void listen(Motion current) { current.setAllowed(true); }
            }
        """.trimIndent())
        hold()
        Files.delete(extra)
        Files.writeString(tree.resolve("Extra.txt"), "not a closed Java unit")
        hold()
    }

    @Test fun migratedNamesDoNotAuthorizeDriftOrAReorderedEventBusPair() {
        install()
        assertEquals(4, run().totalChanges)
        reject(event, "this.step = step;", "this.step = -step;")
        reject(api, "Mth.clamp", "MathHelper.clamp")
        reject(gate, "EquipmentSlot place", "net.minecraft.world.entity.EquipmentSlot place")
        reject(gate, "minecraft.world.entity.player.Player", "minecraft.entity.player.PlayerEntity")
        val lines = Files.readAllLines(marker)
        assertEquals(18, lines.size)
        Files.write(marker, lines.take(16) + lines.takeLast(2).reversed())
        hold()
        Files.write(marker, lines.dropLast(1))
        hold()
    }

    @Test fun anUnexpectedPeerAtTheLastMoveIsNeverACompletedBatch() {
        install()
        val original = snapshot()
        val peer = tree.resolve("Late.java")
        var moves = 0
        val writer = Forge1165NamespaceWriteback { a, b ->
            Files.move(a, b, ATOMIC_MOVE, REPLACE_EXISTING)
            if (++moves == 4) Files.writeString(peer, "package wind; class Late {}")
        }
        val result = Forge1165SlotRecordsPass(marker, writer, configIndex = true, loadout = true, playerModel = true)
            .apply(project)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(8, moves)
        assertEquals(original + (peer to "package wind; class Late {}"), snapshot())
    }
}
