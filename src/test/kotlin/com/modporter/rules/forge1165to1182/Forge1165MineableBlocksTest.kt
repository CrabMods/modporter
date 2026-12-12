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

class Forge1165MineableBlocksTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val javaRoot get() = project.resolve("src/main/java")
    private val first get() = javaRoot.resolve("stone/Lens.java")
    private val second get() = javaRoot.resolve("yard/Fixtures.java")
    private val marker get() = root.resolve("registrars.txt")
    private val binary get() = root.resolve("vendor/legacy/Label.class")
    private val profile = Forge1165MineableBlocks.profile

    private val tag get() = Forge1165MineableBlocks.target(project)
    private val registry = """
        package yard;
        import legacy.Label; // Label.ID and Blocks.IRON_BLOCK stay in this note.
        import stone.Lens;
        import net.minecraft.block.AbstractBlock.Properties;
        import net.minecraft.block.Block;
        import net.minecraft.block.Blocks;
        import net.minecraftforge.fml.RegistryObject;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class Fixtures {
            public static final DeferredRegister<Block> queue =
                DeferredRegister.create(ForgeRegistries.BLOCKS, Label.ID);
            public static final RegistryObject<Block> HEAVY = queue.register("zinc/panel",
                () -> new Block(Properties.copy(Blocks.IRON_BLOCK)));
            public static final RegistryObject<Lens> LIGHT = queue.register("lens", Lens::new);
            public static final RegistryObject<Block> CLAD = queue.register("alloy",
                () -> new Block(Properties.copy(Blocks.IRON_BLOCK)));
            public static void connect() {
                queue.register(FMLJavaModLoadingContext.get().getModEventBus());
            }
        }
    """.trimIndent().replace("\n", "\r\n")
    private val json = """{"replace":false,"values":["garden:alloy","garden:zinc/panel"]}""" + "\n"

    private fun fixture() = """
        package stone;
        import java.util.Map;
        import java.util.Collections;
        import java.util.EnumMap;
        import net.minecraft.world.World;
        import net.minecraft.world.IWorldReader;
        import net.minecraft.world.IWorld;
        import net.minecraft.world.IBlockReader;
        import net.minecraft.util.math.shapes.VoxelShape;
        import net.minecraft.util.math.shapes.ISelectionContext;
        import net.minecraft.util.math.BlockPos;
        import net.minecraft.util.Rotation;
        import net.minecraft.util.Mirror;
        import net.minecraft.util.Direction;
        import net.minecraft.state.properties.BlockStateProperties;
        import net.minecraft.state.StateContainer.Builder;
        import net.minecraft.state.IntegerProperty;
        import net.minecraft.item.BlockItemUseContext;
        import net.minecraft.fluid.Fluids;
        import net.minecraft.fluid.FluidState;
        import net.minecraft.block.material.Material;
        import net.minecraft.block.IWaterLoggable;
        import net.minecraft.block.Blocks;
        import net.minecraft.block.BlockState;
        import net.minecraft.block.Block;
        import net.minecraft.block.AbstractBlock;

        // World and the text getLiquidTicks() here are comments.
        public final class Lens extends Block implements IWaterLoggable {
            public static final IntegerProperty DIAL = IntegerProperty.create("dial", 0, 3);
            private static final Map<Direction, VoxelShape> BOUNDS;
            static {
                Map<Direction, VoxelShape> parts = new EnumMap<>(Direction.class);
                parts.put(Direction.NORTH, Block.box(3,2,14,9,12,16));
                parts.put(Direction.EAST, Block.box(0,7,3,1.5,8,11));
                parts.put(Direction.WEST, Block.box(13,6,4,16,9,12));
                parts.put(Direction.UP, Block.box(5,0,5,11,1,11));
                parts.put(Direction.DOWN, Block.box(3,11,2,12,16,14));
                parts.put(Direction.SOUTH, Block.box(4,2,0,10,10,5));
                BOUNDS = Collections.unmodifiableMap(parts);
            }

            public Lens() {
                super(AbstractBlock.Properties.of(Material.SAND));
                this.registerDefaultState(this.stateDefinition.any()
                    .setValue(BlockStateProperties.FACING, Direction.EAST)
                    .setValue(DIAL, 1).setValue(BlockStateProperties.WATERLOGGED, false));
            }
            @Override protected void createBlockStateDefinition(Builder<Block, BlockState> settings) {
                settings.add(BlockStateProperties.FACING,DIAL,BlockStateProperties.WATERLOGGED);
            }
            @Override public VoxelShape getShape(BlockState cell, IBlockReader space, BlockPos point, ISelectionContext subject) {
                return BOUNDS.get(cell.getValue(BlockStateProperties.FACING));
            }
            @Override public boolean canSurvive(BlockState cell, IWorldReader zone, BlockPos point) {
                final Direction normal = cell.getValue(BlockStateProperties.FACING);
                final BlockPos base = point.relative(normal.getOpposite());
                return zone.getBlockState(base).isFaceSturdy(zone,base,normal);
            }
            @Override public BlockState getStateForPlacement(BlockItemUseContext gesture) {
                BlockState probe = this.defaultBlockState();
                final World board = gesture.getLevel();
                final BlockPos site = gesture.getClickedPos();
                for (Direction axis : gesture.getNearestLookingDirections()) {
                    probe = probe.setValue(BlockStateProperties.FACING, axis.getOpposite());
                    if (this.canSurvive(probe,board,site)) {
                        return probe.setValue(DIAL,board.random.nextInt(4));
                    }
                }
                return null;
            }
            @Override public FluidState getFluidState(BlockState cell) {
                return cell.getValue(BlockStateProperties.WATERLOGGED)
                    ? Fluids.WATER.getSource(false) : super.getFluidState(cell);
            }
            @Override public BlockState updateShape(BlockState cell, Direction side, BlockState other,
                    IWorld area, BlockPos point, BlockPos adjacent) {
                if (side.getOpposite() == cell.getValue(BlockStateProperties.FACING) && !cell.canSurvive(area,point)) {
                    return Blocks.AIR.defaultBlockState();
                }
                if (cell.getValue(BlockStateProperties.WATERLOGGED)) {
                    area.getLiquidTicks().scheduleTick(point,Fluids.WATER,Fluids.WATER.getTickDelay(area));
                }
                return cell;
            }
            @Override public BlockState mirror(BlockState seed, Mirror fold) {
                return seed.setValue(BlockStateProperties.FACING, fold.mirror(seed.getValue(BlockStateProperties.FACING)));
            }
            @Override public BlockState rotate(BlockState seed, Rotation turn) {
                return seed.setValue(BlockStateProperties.FACING, turn.rotate(seed.getValue(BlockStateProperties.FACING)));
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
        Files.writeString(first, fixture())
        Files.writeString(second, registry)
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

    @Test fun portIsJointAndOnlyTheStockCopiesAddKeys() {
        install()
        val before = snapshot()
        val plan = run(true)
        assertEquals(before, snapshot())
        assertFalse(Files.exists(tag.parent))
        val applied = run()
        assertEquals(3, applied.totalChanges, applied.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        assertEquals(plan.passResults.flatMap { it.changes }, applied.passResults.flatMap { it.changes })
        val active = applied.passResults.flatMap { it.ruleOutcomes() }.filter { it.changes > 0 }
        assertEquals(mapOf(profile to 3), active.associate { it.ruleId to it.accepted })
        assertEquals(json, Files.readString(tag))
        assertTrue("pickupBlock(" in Files.readString(first))
        val expected = registry.replace("import legacy.Label;", "")
            .replace("net.minecraft.block.AbstractBlock.Properties", "net.minecraft.world.level.block.state.BlockBehaviour.Properties")
            .replace("net.minecraft.block.Block", "net.minecraft.world.level.block.Block")
            .replace("net.minecraftforge.fml.RegistryObject", "net.minecraftforge.registries.RegistryObject")
            .replace(", Label.ID);", ", \"garden\");")
        assertEquals(expected, Files.readString(second))
        val after = snapshot()
        val replay = run()
        assertEquals(0, replay.totalChanges + replay.totalErrors + replay.totalSkipped)
        assertEquals(after, snapshot())
        Files.writeString(tag, json.replace("alloy", "lens"))
        hold()
        Files.delete(tag)
        hold()
    }

    @Test fun unrelatedDonorsAmbiguousSuppliersAndNamespaceConflictsRejectTheCohort() {
        install()
        reject("Blocks.IRON_BLOCK", "Blocks.GOLD_BLOCK")
        reject("Lens::new", "() -> new Lens()")
        reject("Lens::new", "() -> null")
        reject("\"zinc/panel\"", "\"lens\"")
        reject("\"zinc/panel\"", "\"x/../ore\"")
        reject("public static final DeferredRegister", "public static DeferredRegister")
        reject("FMLJavaModLoadingContext.get().getModEventBus()", "net.minecraftforge.common.MinecraftForge.EVENT_BUS")
        install(mod = "other")
        hold()
    }

    @Test fun anExistingTagEvenWithTheRightContentsAndOtherResourcesAreNeverClaimed() {
        install()
        Files.createDirectories(tag.parent)
        Files.writeString(tag, json)
        hold()
        Files.writeString(tag, "{}")
        hold()
        Files.delete(tag)
        Files.writeString(tag.parent.parent.resolve("needs_stone_tool.json"), json)
        hold()
    }

    @Test fun aTagArrivingBetweenInventoryAndApplyIsNotOverwritten() {
        install()
        val pass = Forge1165SlotRecordsPass(marker, waterAttachment = true, registeredBlocks = true)
        val prior = inventory(pass)
        Files.createDirectories(tag.parent)
        Files.writeString(tag, json)
        val before = snapshot()
        val result = pass.apply(project, prior)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(before, snapshot())
    }

    @Test fun aProducerFailureRestoresBothFilesAndRemovesNewTagDirectories() {
        install()
        val before = snapshot()
        rollback { Files.writeString(marker, Files.readString(marker) + "extra\n") }
        assertEquals(before, snapshot())
        assertFalse(Files.exists(project.resolve("src/main/resources")))
    }

    @Test fun editingTheNewTagInPlaceRestoresTheJavaButKeepsTheOtherWriter() {
        install()
        val before = snapshot()
        rollback { Files.writeString(tag, "external\n") }
        assertEquals(before + (tag to "external\n"), snapshot())
    }

    @Test fun replacingTheNewTagWithIdenticalBytesStillChangesOwnership() {
        install()
        val before = snapshot()
        rollback {
            val incoming = Files.writeString(root.resolve("incoming"), json)
            Files.move(incoming, tag, ATOMIC_MOVE, REPLACE_EXISTING)
        }
        assertEquals(before + (tag to json), snapshot())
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

    private fun rollback(alter: () -> Unit) {
        var changed = false
        val writer = Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            if (!changed && (to == first || to == second)) {
                assertEquals(json, Files.readString(tag))
                changed = true
                alter()
            }
        }
        val pass = Forge1165SlotRecordsPass(marker, writer, waterAttachment = true, registeredBlocks = true)
        val result = pass.apply(project, inventory(pass))
        assertTrue(changed)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
    }
}
