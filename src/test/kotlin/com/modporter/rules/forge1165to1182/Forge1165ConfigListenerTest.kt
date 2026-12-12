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

class Forge1165ConfigListenerTest {
    @TempDir lateinit var root: Path
    private val profile = Forge1165ConfigListenerPass.profile
    private val old = "ModConfig.ModConfigEvent"
    private val target = "net.minecraftforge.fml.event.config.ModConfigEvent"
    private val project get() = root.resolve("project")
    private val folder get() = project.resolve("src/main/java/sample")
    private val src get() = folder.resolve("Change.java")
    private val text = """
        package sample;
        import net.minecraftforge.fml.config.ModConfig;
        import net.minecraftforge.eventbus.api.IEventBus;
        public class Change {
            public static final String CODE = "sample";
            private final StringBuilder log;
            public Change(IEventBus bus, StringBuilder log) {
                this.log = log;
                bus.addListener(this::reload);
            }
            private void reload(ModConfig.ModConfigEvent event) {
                if (event.getConfig().getModId().equals(CODE)) {
                    log.append("reset");
                    log.append("read");
                }
            }
        }
    """.trimIndent()
    private fun inputs(): List<String> {
        val supplied = listOf("old", "target", "oldBus", "targetBus", "targetForge")
            .map { System.getProperty("modporter.modBus.$it") }
        assumeTrue(supplied.all { it != null }, "Five original Forge/EventBus components required")
        return supplied.map { requireNotNull(it) }
    }
    private fun execute(preview: Boolean = false, roles: List<String> = inputs()) =
        MigrationEngine.run(project, MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true), PipelineOptions(
            offline = true, routeRuleInputs = Files.writeString(root.resolve("marker"),
                (listOf(profile) + roles + "").joinToString("\n"))
        ), dryRun = preview)
    private fun prepare(value: String = text) {
        Files.createDirectories(folder)
        Files.writeString(src, value)
    }
    @Test fun subscriptionFilterAndEffectsAreBytePreserved() {
        prepare()
        val preview = execute(true)
        assertEquals(text, Files.readString(src))
        val applied = execute()
        assertEquals(preview.passResults.flatMap { it.changes }, applied.passResults.flatMap { it.changes })
        assertEquals(1, applied.totalChanges)
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        assertEquals(text.replace(old, target), Files.readString(src))
        val again = execute()
        assertEquals(0, again.totalChanges + again.totalErrors + again.totalSkipped)
    }

    @Test fun twoBindingsRebindTogetherEvenWithDifferentOwnerIdentifiers() {
        prepare()
        val other = folder.resolve("Secondary.java")
        val next = text.replace("Change", "Secondary").replace("CODE", "KEY")
            .replace(old, "net.minecraftforge.fml.config.$old")
        Files.writeString(other, next)
        val applied = execute()
        assertEquals(2, applied.totalChanges)
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        assertEquals(text.replace(old, target), Files.readString(src))
        assertEquals(next.replace("net.minecraftforge.fml.config.$old", target), Files.readString(other))
    }

    @Test fun exposedOrAliasedCallbacksBlockTheEntireCohort() {
        prepare()
        val unsafe = folder.resolve("Unsafe.java")
        val next = text.replace("Change", "Unsafe")
        val variants = listOf(
            next.replace("private void reload", "public void reload"),
            next.replace("bus.addListener(this::reload);", "java.util.function.Consumer<$old> a = this::reload; bus.addListener(a);"),
            next.replace("bus.addListener(this::reload);", "bus.addListener(this::reload); bus.addListener(this::reload);"),
            next.replace("bus.addListener(this::reload);", "bus.addListener(this::reload); reload(null);"),
            next.replace("log.append(\"read\");", "log.append(event);"),
            next.replace("log.append(\"read\");", "log.append(event.getConfig().getFileName());"),
            next.replace("event.getConfig().getModId().equals(CODE)", "CODE.equals(event.getConfig().getModId())"),
            next.replace("static final String CODE", "static String CODE"),
            next.replace("bus.addListener(this::reload);", "bus.addListener(e -> {});"),
            next.replace("log.append(\"read\");", "log.append(Unsafe.class.getDeclaredMethods().length);")
        )
        for (value in variants) {
            Files.writeString(unsafe, value)
            val result = execute()
            assertEquals(0, result.totalChanges, value)
            assertTrue(result.totalErrors + result.totalSkipped > 0, value)
            assertEquals(text, Files.readString(src))
            assertEquals(value, Files.readString(unsafe))
        }
    }

    @Test fun wrongMissingOrReorderedNativeInputsAreNotAuthority() {
        prepare()
        val roles = inputs()
        for (bad in listOf(roles.dropLast(1), roles + roles.last(), roles.take(4) + roles.first(),
            listOf(roles[0], roles[4], roles[2], roles[3], roles[1]))) {
            val outcome = execute(roles = bad)
            assertEquals(0, outcome.totalChanges)
            assertTrue(outcome.totalErrors > 0)
            assertEquals(text, Files.readString(src))
        }
    }
}
