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

class Forge1165DeferredSoundTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val javaRoot get() = project.resolve("src/main/java")
    private val first get() = javaRoot.resolve("garden/Chimes.java")
    private val second get() = javaRoot.resolve("yard/Steps.java")
    private val marker get() = root.resolve("registrars.txt")
    private val binary get() = root.resolve("vendor/legacy/Label.class")
    private val profile = Forge1165DeferredSound.profile
    private fun registrar(pkg: String, type: String, key: String) = """
        package $pkg;
        import legacy.Label; // Label.ID stays in this note.
        import net.minecraftforge.fml.RegistryObject;
        import net.minecraft.util.SoundEvent;
        import net.minecraft.util.ResourceLocation;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class $type {
            private static final DeferredRegister<SoundEvent> queue =
                DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, Label.ID);
            public static final RegistryObject<SoundEvent> EVENT = queue.register("$key",
                () -> new SoundEvent(new ResourceLocation(Label.ID, "$key")));
            public static void connect() {
                queue.register(FMLJavaModLoadingContext.get().getModEventBus());
            }
        }
    """.trimIndent()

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
        Files.createDirectories(first.parent)
        Files.createDirectories(second.parent)
        Files.writeString(first, registrar("garden", "Chimes", "high/wind").replace("\n", "\r\n"))
        Files.writeString(second, registrar("yard", "Steps", "path.stone"))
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
    private fun reject(old: String, replacement: String) {
        val original = Files.readString(second)
        assertTrue(old in original)
        Files.writeString(second, original.replace(old, replacement))
        hold()
        Files.writeString(second, original)
    }

    @Test fun bothRegistrarsStageTogetherAndReplayWithoutRewritingComments() {
        install()
        val before = snapshot()
        val plan = run(true)
        assertEquals(before, snapshot())
        val applied = run()
        assertEquals(2, applied.totalChanges, applied.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        assertEquals(plan.passResults.flatMap { it.changes }, applied.passResults.flatMap { it.changes })
        val active = applied.passResults.flatMap { it.ruleOutcomes() }.filter { it.changes > 0 }
        assertEquals(mapOf(profile to 2), active.associate { it.ruleId to it.accepted })
        val after = snapshot()
        for ((path, text) in before) {
            val expected = text.replace("import legacy.Label;", "")
                .replace("net.minecraftforge.fml.RegistryObject", "net.minecraftforge.registries.RegistryObject")
                .replace("net.minecraft.util.SoundEvent", "net.minecraft.sounds.SoundEvent")
                .replace("net.minecraft.util.ResourceLocation", "net.minecraft.resources.ResourceLocation")
                .replace(", Label.ID);", ", \"garden\");")
                .replace("new ResourceLocation(Label.ID,", "new ResourceLocation(\"garden\",")
            assertEquals(expected, after.getValue(path))
        }
        val replay = run()
        assertEquals(0, replay.totalChanges + replay.totalErrors + replay.totalSkipped)
        assertEquals(after, snapshot())
        reject("\"garden\"", "\"foreign\"")
        Files.writeString(first, before.getValue(first))
        hold()
    }

    @Test fun keyCollisionsSupplierChangesAndExtraResourcesRejectTheCohort() {
        install()
        reject("path.stone", "high/wind")
        reject("path.stone", "bad/../key")
        reject("Label.ID, \"path.stone\"", "Label.OTHER, \"path.stone\"")
        reject("() -> new SoundEvent(new ResourceLocation(Label.ID, \"path.stone\"))",
            "() -> { System.out.print(\"side effect\"); return new SoundEvent(new ResourceLocation(Label.ID, \"path.stone\")); }")
        reject("queue.register(FMLJavaModLoadingContext.get().getModEventBus());",
            "queue.register(net.minecraftforge.common.MinecraftForge.EVENT_BUS);")
        val resources = Files.createDirectories(project.resolve("src/main/resources/assets/garden"))
        Files.writeString(resources.resolve("sounds.json"), "{}")
        hold()
    }

    @Test fun declaringModAndConstantAreNotInterchangeable() {
        install(mod = "other")
        hold()
        install(field = "other")
        hold()
    }

    @Test fun producerReplacementDuringInstallRollsBackBothUnitsButNotTheReplacement() {
        install()
        val before = snapshot()
        val altered = Files.readAllBytes(binary).also { it[it.lastIndex] = (it.last() + 1).toByte() }
        var changed = false
        val writer = Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            if (!changed && (to == first || to == second)) {
                changed = true
                Files.write(binary, altered)
            }
        }
        val pass = Forge1165SlotRecordsPass(marker, writer, soundRegistry = true)
        // A Java-only profile must not claim a descriptor it did not receive.
        val withDescriptor = pass.route(emptyList(), Forge1165ConfigPackage.stage(6, 8), true)
        val blocked = withDescriptor.dropLast(1).map { it.apply(project) }
        assertTrue(blocked.any { it.skipped.isNotEmpty() })
        assertTrue(pass.apply(project, blocked).changes.isEmpty())
        assertFalse(changed)
        assertEquals(before, snapshot())

        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true)
        val resources = Forge1165ToForge1182RulePackProvider().create(context, PipelineOptions(offline = true)).first()
        assertEquals("Forge translation-only pack metadata", resources.name)
        val route = pass.route(emptyList(), resources, true)
        val preceding = route.dropLast(1).map { it.apply(project) }
        assertTrue(preceding.all { it.errorCount == 0 && it.skipped.isEmpty() && it.changes.isEmpty() },
            preceding.flatMap { it.errors }.joinToString())
        val result = pass.apply(project, preceding)
        assertTrue(changed)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(before, snapshot())
        assertArrayEquals(altered, Files.readAllBytes(binary))
    }
}
