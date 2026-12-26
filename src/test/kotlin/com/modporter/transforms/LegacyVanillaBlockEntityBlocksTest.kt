package com.modporter.transforms

import com.modporter.core.transforms.structural.LegacyVanillaBlockEntityBlocks
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LegacyVanillaBlockEntityBlocksTest {
    @TempDir
    lateinit var tempDir: Path

    private fun write(root: Path, rel: String, content: String): Path {
        val target = root.resolve(rel)
        Files.createDirectories(target.parent)
        Files.writeString(target, content)
        return target
    }

    @Test
    fun `binds concrete vanilla BedBlock subclass without newBlockEntity override`() {
        val project = tempDir.resolve("bed-direct")
        write(
            project,
            "src/main/java/com/example/samplemod/CustomBedBlock.java",
            """
            package com.example.samplemod;
            import net.minecraft.world.level.block.BedBlock;
            import net.minecraft.world.item.DyeColor;
            public class CustomBedBlock extends BedBlock {
                public CustomBedBlock(DyeColor color, Properties props) {
                    super(color, props);
                }
            }
            """.trimIndent()
        )
        val result = LegacyVanillaBlockEntityBlocks.migrate(
            project,
            "samplemod",
            { "com.modporter.generated.samplemod.compat" },
            dryRun = false
        )
        assertTrue(result.gates.isEmpty(), result.gates.toString())
        assertEquals(1, result.changes.size)
        val helper = project.resolve("src/main/java/com/modporter/generated/samplemod/compat/LegacyVanillaBlockEntityBlocks.java")
        assertTrue(helper.exists())
        val text = helper.readText()
        assertTrue(text.contains("""@EventBusSubscriber(modid = "samplemod", bus = EventBusSubscriber.Bus.MOD)"""))
        assertTrue(text.contains("if (block instanceof com.example.samplemod.CustomBedBlock)"))
        assertTrue(text.contains("event.modify(BlockEntityType.BED, block);"))
    }

    @Test
    fun `binds indirect concrete subclass and skips abstract base`() {
        val project = tempDir.resolve("bed-indirect")
        write(
            project,
            "src/main/java/com/example/samplemod/BaseCustomBed.java",
            """
            package com.example.samplemod;
            import net.minecraft.world.level.block.*;
            public abstract class BaseCustomBed extends BedBlock {
                public BaseCustomBed(Properties props) { super(null, props); }
            }
            """.trimIndent()
        )
        write(
            project,
            "src/main/java/com/example/samplemod/SubCustomBed.java",
            """
            package com.example.samplemod;
            public class SubCustomBed extends BaseCustomBed {
                public SubCustomBed(Properties props) { super(props); }
            }
            """.trimIndent()
        )
        val result = LegacyVanillaBlockEntityBlocks.migrate(
            project,
            "samplemod",
            { "com.modporter.generated.samplemod.compat" },
            dryRun = false
        )
        assertTrue(result.gates.isEmpty())
        val text = result.changes.single().after
        assertTrue(text.contains("if (block instanceof com.example.samplemod.SubCustomBed)"))
        assertFalse(text.contains("BaseCustomBed"))
    }

    @Test
    fun `skips subclass that overrides newBlockEntity`() {
        val project = tempDir.resolve("bed-override")
        write(
            project,
            "src/main/java/com/example/samplemod/CustomOwnedBed.java",
            """
            package com.example.samplemod;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.BedBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            public class CustomOwnedBed extends BedBlock {
                public CustomOwnedBed(Properties props) { super(null, props); }
                @Override
                public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return null; }
            }
            """.trimIndent()
        )
        val result = LegacyVanillaBlockEntityBlocks.migrate(
            project,
            "samplemod",
            { "com.modporter.generated.samplemod.compat" },
            dryRun = false
        )
        assertTrue(result.gates.isEmpty())
        assertTrue(result.changes.isEmpty())
    }

    @Test
    fun `skips project that already handles BlockEntityTypeAddBlocksEvent`() {
        val project = tempDir.resolve("bed-existing")
        write(
            project,
            "src/main/java/com/example/samplemod/CustomBedBlock.java",
            """
            package com.example.samplemod;
            import net.minecraft.world.level.block.BedBlock;
            public class CustomBedBlock extends BedBlock {
                public CustomBedBlock(Properties props) { super(null, props); }
            }
            """.trimIndent()
        )
        write(
            project,
            "src/main/java/com/example/samplemod/Events.java",
            """
            package com.example.samplemod;
            import net.neoforged.neoforge.event.BlockEntityTypeAddBlocksEvent;
            public class Events {
                public static void onAdd(BlockEntityTypeAddBlocksEvent event) {}
            }
            """.trimIndent()
        )
        val result = LegacyVanillaBlockEntityBlocks.migrate(
            project,
            "samplemod",
            { "com.modporter.generated.samplemod.compat" },
            dryRun = false
        )
        assertTrue(result.gates.isEmpty())
        assertTrue(result.changes.isEmpty())
    }

    @Test
    fun `fails closed on non-public subclass`() {
        val project = tempDir.resolve("bed-nonpublic")
        write(
            project,
            "src/main/java/com/example/samplemod/PackageBed.java",
            """
            package com.example.samplemod;
            import net.minecraft.world.level.block.BedBlock;
            class PackageBed extends BedBlock {
                PackageBed(Properties props) { super(null, props); }
            }
            """.trimIndent()
        )
        val result = LegacyVanillaBlockEntityBlocks.migrate(
            project,
            "samplemod",
            { "com.modporter.generated.samplemod.compat" },
            dryRun = false
        )
        assertTrue(result.changes.isEmpty())
        assertEquals(1, result.gates.size)
        assertTrue(result.gates.single().contains("com.example.samplemod.PackageBed"))
    }
}
