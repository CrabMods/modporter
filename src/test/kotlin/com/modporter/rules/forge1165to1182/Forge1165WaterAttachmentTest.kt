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

class Forge1165WaterAttachmentTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val javaRoot get() = project.resolve("src/main/java")
    private val first get() = javaRoot.resolve("stone/Lens.java")
    private val second get() = javaRoot.resolve("grit/Disc.java")
    private val marker get() = root.resolve("attachment.txt")
    private val profile = Forge1165WaterAttachment.profile

    private fun fixture(pkg: String, name: String, count: Int) = """
        package $pkg;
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
        public final class $name extends Block implements IWaterLoggable {
            public static final IntegerProperty DIAL = IntegerProperty.create("dial", 0, ${count - 1});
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

            public $name() {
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
                        return probe.setValue(DIAL,board.random.nextInt($count));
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

    private fun install() {
        val supplied = System.getProperty("modporter.equippedPackage.marker")
        assumeTrue(supplied != null, "Requires patched physical sides and the named target")
        val rows = Files.readAllLines(Path.of(requireNotNull(supplied)))
        assertEquals(19, rows.size)
        assertEquals(Forge1165StatePackage.profile, rows.first())
        Files.writeString(marker, (listOf(profile) + rows.drop(1)).joinToString("\n", postfix = "\n"))
        Files.createDirectories(first.parent)
        Files.createDirectories(second.parent)
        Files.writeString(first, fixture("stone", "Lens", 8).replace("\n", "\r\n"))
        Files.writeString(second, fixture("grit", "Disc", 2))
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

    @Test fun differentSizesAndNamesKeepTheirPropertiesAndTheirOwnLineEndings() {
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
            val actual = after.getValue(path)
            val count = if (path == first) 8 else 2
            assertEquals(text.contains("\r"), actual.contains("\r"))
            if (path == first) assertFalse(actual.replace("\r\n", "").contains("\n"))
            assertTrue("// World and the text getLiquidTicks() here are comments." in actual)
            assertTrue("extends Block implements SimpleWaterloggedBlock" in actual)
            assertTrue("board.random.nextInt($count)" in actual)
            assertTrue("area.scheduleTick(point,Fluids.WATER,Fluids.WATER.getTickDelay(area))" in actual)
            assertTrue("ItemStack pickupBlock(LevelAccessor level, BlockPos position, BlockState original)" in actual)
            assertTrue("level.setBlock(position, original.setValue(BlockStateProperties.WATERLOGGED, false), 3);" in actual)
            assertTrue("net.minecraft.world.item.Items.WATER_BUCKET" in actual)
            assertFalse("destroyBlock" in actual || "@SuppressWarnings" in actual)
        }
        val replay = run()
        assertEquals(0, replay.totalChanges + replay.totalErrors + replay.totalSkipped)
        assertEquals(after, snapshot())
        reject("WATER_BUCKET", "LAVA_BUCKET")
        reject("false), 3);", "false), 2);")
        Files.writeString(first, before.getValue(first))
        hold()
    }

    @Test fun changingTheDrawOrTheOrderOfWaterAndSupportDoesNotPartiallyWrite() {
        install()
        reject("nextInt(2)", "nextInt(1)")
        reject("normal.getOpposite()", "normal")
        reject("canSurvive(area,point)", "canSurvive(area,adjacent)")
        reject("scheduleTick(point,", "scheduleTick(adjacent,")
        reject("area.getLiquidTicks()", "area./* audience */getLiquidTicks()")
        reject("return null;", "return probe;")
    }

    @Test fun geometryOwnershipAndUnexpectedInputsFailClosed() {
        install()
        reject("private static final Map", "public static final Map")
        reject("Collections.unmodifiableMap(parts)", "parts")
        reject("Direction.NORTH, Block.box", "Direction.SOUTH, Block.box")
        reject("Block.box(5,0,5,11,1,11)", "Block.box(5,0,5,5,1,11)")
        reject("DIAL, 1)", "DIAL, 2)")
        val folder = Files.createDirectories(project.resolve("src/main/resources/data/stone"))
        Files.writeString(folder.resolve("unexpected.json"), "{}")
        hold()
    }

    @Test fun aReplacedMarkerDuringCommitRevertsTheEntireSourceGroup() {
        install()
        val before = snapshot()
        val replacement = Files.readString(marker) + "extra\n"
        var changed = false
        val writer = Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING)
            if (!changed && (to == first || to == second)) {
                changed = true
                Files.writeString(marker, replacement)
            }
        }
        val pass = Forge1165SlotRecordsPass(marker, writer, waterAttachment = true)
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
        assertEquals(replacement, Files.readString(marker))
    }
}
