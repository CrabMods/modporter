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

class OrdinaryLootOutputTest {
    private val source = """
        package example;

        import java.util.List;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.level.storage.loot.LootContext;
        import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
        import net.minecraftforge.common.loot.LootModifier;

        abstract class FilterDrops extends LootModifier {
            FilterDrops(LootItemCondition[] conditions) { super(conditions); }
            @Override protected List<ItemStack> doApply(List<ItemStack> generatedLoot, LootContext context) {
                generatedLoot.removeIf(ItemStack::isEmpty);
                return generatedLoot;
            }
        }
    """.trimIndent()

    private fun checkOutput(root: Path, writable: Boolean, copiedReturn: Boolean = false) {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"))
        val input = root.resolve("input")
        val output = root.resolve("output")
        val file = Path.of("src/main/java/example/FilterDrops.java")
        val mode = if (writable) setOf(OWNER_READ, OWNER_WRITE) else setOf(OWNER_READ)
        val original = if (!copiedReturn) source else source.replace(
            "return generatedLoot;", "return new java.util.ArrayList<>(generatedLoot);"
        )
        val expected = if (copiedReturn) original else source
            .replace("List<ItemStack>", "it.unimi.dsi.fastutil.objects.ObjectArrayList<ItemStack>")
            .replace("generatedLoot, LootContext", "modporterNativeLoot, LootContext")
            .replace("generatedLoot.removeIf", "final List<ItemStack> generatedLoot = modporterNativeLoot;\n        generatedLoot.removeIf")
            .replace("return generatedLoot;", "return modporterNativeLoot;")
        Files.createDirectories(input.resolve(file).parent)
        val before = Files.writeString(input.resolve(file), original)
        Files.setPosixFilePermissions(before, mode)
        val after = output.resolve(file)
        fun checkPair(result: String) {
            assertFalse(Files.isSameFile(before, after))
            assertEquals(original, Files.readString(before))
            assertEquals(result, Files.readString(after))
            assertEquals(mode, Files.getPosixFilePermissions(before))
            assertEquals(mode, Files.getPosixFilePermissions(after))
        }

        val options = PipelineOptions()
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.18.2"), PlatformCoordinate.parse("forge@1.19.2")
        )
        val pass = Forge1182ToForge1192RulePackProvider().create(
            MigrationEngine.context(plan, allowExperimental = true), options
        ).filterIsInstance<ForgeLootListAbi>().single()
        options.portOutput.copyForPort(input, output).use {
            val preview = pass.analyze(output)
            checkPair(original)
            assertEquals(0, preview.errorCount)
            assertEquals(if (copiedReturn) 0 else 1, preview.changes.size)
            assertEquals(if (copiedReturn) 1 else 0, preview.skipped.size)
            assertEquals(preview, pass.apply(output))
            checkPair(expected)
        }
        checkPair(expected)
    }

    @Test fun readOnlyCopyRestoresModeAfterListRewrite(@TempDir root: Path) =
        checkOutput(root, writable = false)

    @Test fun writableCopyGetsTheSameSignatureAndListView(@TempDir root: Path) =
        checkOutput(root, writable = true)

    @Test fun differentListStaysReadOnlyAndUnchanged(@TempDir root: Path) =
        checkOutput(root, writable = false, copiedReturn = true)
}
