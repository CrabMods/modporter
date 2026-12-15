package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission.OWNER_READ
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class OrdinaryMissingMappingsOutputTest {
    private val file = Path.of("src/main/java/meadow/direct/Orchard.java")
    private val source = """
        package meadow.direct;

        import net.minecraft.world.item.Item;
        import net.minecraftforge.event.RegistryEvent;
        import net.minecraftforge.eventbus.api.SubscribeEvent;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.registries.ForgeRegistries;

        @Mod.EventBusSubscriber(modid = "meadow", bus = Mod.EventBusSubscriber.Bus.FORGE)
        public final class Orchard {
            @SubscribeEvent(receiveCanceled = true)
            public static void missing(RegistryEvent.MissingMappings<Item> event) {
                for (final RegistryEvent.MissingMappings.Mapping<Item> mapping : event.getAllMappings()) {
                    mapping.warn();
                }
            }
        }
    """.trimIndent() + "\n"
    private val expected = source.replace("import net.minecraftforge.event.RegistryEvent;", "")
        .replace("RegistryEvent.MissingMappings<Item>", "net.minecraftforge.registries.MissingMappingsEvent")
        .replace("RegistryEvent.MissingMappings.Mapping<Item>",
            "net.minecraftforge.registries.MissingMappingsEvent.Mapping<Item>")
        .replace("event.getAllMappings()", "event.getAllMappings(ForgeRegistries.Keys.ITEMS)")

    private fun pass(options: PipelineOptions): NativeMissingMappings {
        val route = MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.18.2"), PlatformCoordinate.parse("forge@1.19.2")
        )
        return Forge1182ToForge1192RulePackProvider().create(
            MigrationEngine.context(route, allowExperimental = true), options
        ).filterIsInstance<NativeMissingMappings>().single()
    }

    private fun input(root: Path, text: String, locked: Boolean): Path {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"))
        val src = root.resolve("input")
        val path = src.resolve(file)
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
        Files.setPosixFilePermissions(path, if (locked) setOf(OWNER_READ) else setOf(OWNER_READ, OWNER_WRITE))
        if (locked) assumeFalse(Files.isWritable(path))
        return src
    }

    private fun migrate(root: Path, locked: Boolean) {
        val options = PipelineOptions()
        val rule = pass(options)
        val src = input(root, source, locked)
        val out = root.resolve("output")
        val original = src.resolve(file)
        val copy = out.resolve(file)
        val permissions = Files.getPosixFilePermissions(original)
        fun key() = checkNotNull(Files.readAttributes(copy, BasicFileAttributes::class.java).fileKey())
        fun verify(text: String) {
            assertFalse(Files.isSameFile(original, copy))
            assertEquals(source, Files.readString(original))
            assertEquals(text, Files.readString(copy))
            for (path in listOf(original, copy)) assertEquals(permissions, Files.getPosixFilePermissions(path))
        }
        options.portOutput.copyForPort(src, out).use {
            val identity = key()
            val analysis = rule.analyze(out)
            assertEquals(1, analysis.changeCount)
            verify(source)
            assertEquals(analysis, rule.apply(out))
            verify(expected)
            assertEquals(identity, key())
            assertEquals(0, rule.analyze(out).changeCount)
        }
        verify(expected)
    }

    @Test fun readOnlyInputRetainsItsMode(@TempDir root: Path) = migrate(root, true)

    @Test fun writableOutputIsUnchanged(@TempDir root: Path) = migrate(root, false)

    @Test fun activeCopyDoesNotAuthorizeTheOriginal(@TempDir root: Path) {
        val src = input(root, source, true)
        val options = PipelineOptions()
        val rule = pass(options)
        options.portOutput.copyForPort(src, root.resolve("output")).use {
            assertEquals(1, rule.analyze(src).changeCount)
            assertThrows(AccessDeniedException::class.java) { rule.apply(src) }
            assertEquals(source, Files.readString(src.resolve(file)))
            assertEquals(setOf(OWNER_READ), Files.getPosixFilePermissions(src.resolve(file)))
        }
    }

    @Test fun unprovenLoopsStayUnchanged(@TempDir root: Path) {
        val inferred = source.replace("final RegistryEvent.MissingMappings.Mapping<Item> mapping", "final var mapping")
        val samples = listOf(
            inferred,
            inferred.replace("    @SubscribeEvent", "    static { System.out.println(\"registered\"); }\n\n    @SubscribeEvent"),
            inferred.replace("event.getAllMappings()", "event.getMappings()")
        )
        for ((index, text) in samples.withIndex()) {
            val base = Files.createDirectory(root.resolve(index.toString()))
            val src = input(base, text, true)
            val out = base.resolve("output")
            val options = PipelineOptions()
            val rule = pass(options)
            options.portOutput.copyForPort(src, out).use {
                val analysis = rule.analyze(out)
                assertEquals(1, analysis.skipped.size)
                assertEquals(0, analysis.changeCount)
                assertEquals(analysis, rule.apply(out))
                for (dir in listOf(src, out)) {
                    assertEquals(text, Files.readString(dir.resolve(file)))
                    assertEquals(setOf(OWNER_READ), Files.getPosixFilePermissions(dir.resolve(file)))
                }
            }
        }
    }
}
