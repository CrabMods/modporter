package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission.OWNER_READ
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CommonRouteOutputTest {
    @TempDir lateinit var root: Path
    private val path = Path.of("src/main/java/example/Panel.java")
    private val source = """
        package example;
        import net.minecraft.network.chat.TranslatableComponent;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.event.entity.EntityJoinWorldEvent;

        final class Panel {
            static Object caption() { return new TranslatableComponent(/* key */ "panel.title"); }
            static Object machines() { return ForgeRegistries.BLOCK_ENTITIES; }
            static Object level(EntityJoinWorldEvent event) { return event.getWorld(); }
        }
    """.trimIndent().replace("\n", "\r\n")

    private fun passes(options: PipelineOptions) = Forge1181ToForge1192CommonRulePackProvider().create(
        MigrationEngine.context(
            MigrationRoutes.planner.plan(
                PlatformCoordinate.parse("forge@1.18.1"), PlatformCoordinate.parse("forge@1.19.2")
            ), allowExperimental = true
        ), options
    )

    private fun checkCopy(writable: Boolean) {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"))
        val input = root.resolve("input")
        val output = root.resolve("output")
        val src = input.resolve(path)
        val dst = output.resolve(path)
        Files.createDirectories(src.parent)
        val mode = if (writable) setOf(OWNER_READ, OWNER_WRITE) else setOf(OWNER_READ)
        Files.setPosixFilePermissions(Files.writeString(src, source), mode)
        val chat = source.replace("chat.TranslatableComponent;", "chat.Component;")
            .replace("new TranslatableComponent(", "Component.translatable(")
        val fields = chat.replace(".BLOCK_ENTITIES", ".BLOCK_ENTITY_TYPES")
        val events = fields.replace("EntityJoinWorldEvent", "EntityJoinLevelEvent")
            .replace("event.getWorld()", "event.getLevel()")
        val stages = listOf(source, chat, fields, events)
        fun verify(expected: String) {
            assertFalse(Files.isSameFile(src, dst))
            assertEquals(source, Files.readString(src))
            assertEquals(mode, Files.getPosixFilePermissions(src))
            assertEquals(expected, Files.readString(dst))
            assertEquals(mode, Files.getPosixFilePermissions(dst))
        }

        val options = PipelineOptions()
        options.portOutput.copyForPort(input, output).use {
            val rules = passes(options)
            assertEquals(3, rules.size)
            rules.forEachIndexed { index, rule ->
                val preview = rule.analyze(output)
                verify(stages[index])
                assertEquals(listOf(1, 1, 2)[index], preview.changes.size)
                assertTrue(preview.skipped.isEmpty() && preview.errors.isEmpty())
                assertTrue(preview.acceptedMatches.isEmpty())
                assertEquals(preview, rule.apply(output))
                verify(stages[index + 1])
            }
        }
        verify(events)
    }

    @Test fun readOnlyModeReturnsBetweenAllThreeWrites() = checkCopy(writable = false)
    @Test fun writableOutputHasTheSamePostimage() = checkCopy(writable = true)

    @Test fun theCopyWriterDoesNotSelectOtherApisOrStaticImports() {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"))
        val input = root.resolve("input")
        val output = root.resolve("output")
        val files = mapOf(
            "StaticKey" to """
                import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
                final class StaticKey { static Object value() { return BLOCK_ENTITIES; } }
            """,
            "Handles" to """
                import net.minecraftforge.registries.ForgeRegistries;
                final class Handles {
                    Object a = ForgeRegistries.ENTITIES;
                    Object b = net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
                }
            """,
            "Literal" to """
                import net.minecraft.network.chat.TextComponent;
                final class Literal { Object label = new TextComponent("panel"); }
            """,
            "Wildcard" to """
                import net.minecraft.network.chat.*;
                final class Wildcard { Object label = new TranslatableComponent("panel"); }
            """,
            "OtherEvent" to """
                import net.minecraftforge.event.entity.living.LivingDeathEvent;
                final class OtherEvent { Object who(LivingDeathEvent e) { return e.getEntityLiving(); } }
            """,
        ).mapKeys { path.resolveSibling(it.key + ".java") }
            .mapValues { "package example;\n" + it.value.trimIndent() }
        Files.createDirectories(input.resolve(path).parent)
        for ((file, text) in files) {
            Files.setPosixFilePermissions(Files.writeString(input.resolve(file), text), setOf(OWNER_READ))
        }
        val options = PipelineOptions()
        options.portOutput.copyForPort(input, output).use {
            for (rule in passes(options)) {
                val result = rule.apply(output)
                assertTrue(result.changes.isEmpty() && result.errors.isEmpty() && result.skipped.isEmpty())
            }
        }
        for ((file, text) in files) for (dir in listOf(input, output)) {
            assertEquals(text, Files.readString(dir.resolve(file)))
            assertEquals(setOf(OWNER_READ), Files.getPosixFilePermissions(dir.resolve(file)))
        }
    }

    @Test fun anActiveCopyGrantCannotWriteTheSourceOrBeCopiedWithOptions() {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"))
        val input = root.resolve("input")
        val output = root.resolve("output")
        val original = input.resolve(path)
        Files.createDirectories(original.parent)
        Files.setPosixFilePermissions(Files.writeString(original, source), setOf(OWNER_READ))
        assumeTrue(!Files.isWritable(original))
        val options = PipelineOptions()
        fun denied(dir: Path, view: PipelineOptions) {
            for (rule in passes(view)) {
                assertThrows(AccessDeniedException::class.java) { rule.apply(dir) }
                assertEquals(source, Files.readString(dir.resolve(path)))
                assertEquals(setOf(OWNER_READ), Files.getPosixFilePermissions(dir.resolve(path)))
            }
        }
        options.portOutput.copyForPort(input, output).use {
            denied(input, options)
            denied(output, options.copy())
        }
        denied(output, options)
    }
}
