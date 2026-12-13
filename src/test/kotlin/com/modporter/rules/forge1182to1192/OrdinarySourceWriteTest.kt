package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission.OWNER_READ
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class OrdinarySourceWriteTest {
    private val source = """
        package example;
        import net.minecraft.network.chat.TranslatableComponent;
        import net.minecraftforge.registries.ForgeRegistries;
        final class Labels {
            static Object title() { return new TranslatableComponent("panel.label"); }
            static Object entities() { return ForgeRegistries.ENTITIES; }
        }
    """.trimIndent()

    private fun checkCopy(root: Path, writable: Boolean, refused: Boolean = false) {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"))
        val input = root.resolve("input")
        val output = root.resolve("output")
        val path = Path.of("src/main/java/example/Labels.java")
        val original = if (!refused) source else source
            .replace("final class Labels {", "class Parent {}\nfinal class Labels extends Parent {")
            .replace("return new", "var text = new").replace("label\"); }", "label\"); return text; }")
        Files.createDirectories(input.resolve(path).parent)
        val before = Files.writeString(input.resolve(path), original)
        val mode = if (writable) setOf(OWNER_READ, OWNER_WRITE) else setOf(OWNER_READ)
        Files.setPosixFilePermissions(before, mode)

        val options = PipelineOptions()
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.18.2"), PlatformCoordinate.parse("forge@1.19.2")
        )
        val passes = Forge1182ToForge1192RulePackProvider().create(
            MigrationEngine.context(plan, allowExperimental = true), options
        )
        val chat = passes.filterIsInstance<LegacyChatFactories>().single()
        val fields = passes.filterIsInstance<ForgeRegistryFieldRenames>().single()
        val target = output.resolve(path)
        val translated = if (refused) original else original
            .replace("chat.TranslatableComponent;", "chat.Component;")
            .replace("new TranslatableComponent(", "Component.translatable(")
        val expected = if (refused) original else translated.replace(".ENTITIES;", ".ENTITY_TYPES;")
        fun assertCopy(text: String) {
            assertFalse(Files.isSameFile(before, target))
            assertEquals(text, Files.readString(target))
            assertEquals(mode, Files.getPosixFilePermissions(target))
            assertEquals(original, Files.readString(before))
            assertEquals(mode, Files.getPosixFilePermissions(before))
        }

        options.portOutput.copyForPort(input, output).use {
            val message = chat.analyze(output)
            assertCopy(original)
            assertEquals(message, chat.apply(output))
            assertCopy(translated)
            val handle = fields.analyze(output)
            assertCopy(translated)
            assertEquals(handle, fields.apply(output))
            assertCopy(expected)
            assertEquals(0, message.errorCount + handle.errorCount)
            assertEquals(if (refused) 1 else 0, message.skipped.size)
            assertEquals(if (refused) 1 else 0, handle.skipped.size)
            assertEquals(if (refused) 0 else 1, message.changes.size)
            assertEquals(if (refused) 0 else 1, handle.changes.size)
        }
        assertCopy(expected)
    }

    @Test fun consecutiveWritesRestoreTheModeBetweenPasses(@TempDir root: Path) =
        checkCopy(root, writable = false)

    @Test fun writableCopyHasTheSameEdits(@TempDir root: Path) =
        checkCopy(root, writable = true)

    @Test fun unprovedTypesKeepBothRefusalsAndTheOriginalBytes(@TempDir root: Path) =
        checkCopy(root, writable = false, refused = true)
}
