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

class Forge1165ConfiguredFeaturesTest {
    @TempDir lateinit var root: Path
    private val project get() = root.resolve("input")
    private val javaRoot get() = project.resolve("src/main/java")
    private val marker get() = root.resolve("features.txt")
    private val binary get() = root.resolve("vendor/legacy/Label.class")
    private val profile = Forge1165ConfiguredFeatures.profile
    private val holder get() = javaRoot.resolve("settings/Strip.java")
    private val block get() = javaRoot.resolve("stone/Medallion.java")
    private val record get() = javaRoot.resolve("draw/Range.java")
    private val placement get() = javaRoot.resolve("draw/Scatter.java")
    private val register get() = javaRoot.resolve("palette/Features.java")

    private val tile = """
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

        // A waterlogged marker with five distinct engravings.
        public final class Medallion extends Block implements IWaterLoggable {
            public static final IntegerProperty DIAL = IntegerProperty.create("dial", 0, 4);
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

            public Medallion() {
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
                        return probe.setValue(DIAL,board.random.nextInt(5));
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

    private val samples get() = mapOf(
        block to tile,
        holder to """
            package settings;
            import net.minecraftforge.common.ForgeConfigSpec;
            import org.apache.commons.lang3.tuple.Pair;
            public class Strip {
                public static final Scene SCENE;
                public static final ForgeConfigSpec SPEC;
                static {
                    final Pair<Scene, ForgeConfigSpec> made = new ForgeConfigSpec.Builder().configure(Scene::new);
                    SCENE = made.getLeft();
                    SPEC = made.getRight();
                }
                public static class Scene {
                    public final Span top;
                    public Scene(ForgeConfigSpec.Builder p) {
                        this.top = new Span(p, "upper", true, 3, 9);
                    }
                    public static class Span {
                        public final ForgeConfigSpec.BooleanValue present;
                        public final ForgeConfigSpec.IntValue first;
                        public final ForgeConfigSpec.IntValue last;
                        public Span(ForgeConfigSpec.Builder p, String key, boolean flag, int a, int b) {
                            p.comment("").push(key);
                            this.present = p.comment("").define("present", flag);
                            this.first = p.comment("").defineInRange("first", a, 0, 100);
                            this.last = p.comment("Upper bound").defineInRange("last", b, 0, 120);
                            p.pop();
                        }
                    }
                }
            }
        """.trimIndent(),
        record to """
            package draw;
            import stone.Medallion;
            import settings.Strip.Scene.Span;
            import java.util.Random;
            import com.mojang.serialization.Codec;
            import net.minecraft.world.gen.feature.IFeatureConfig;
            public class Range implements IFeatureConfig {
                public static final Codec<Range> LOCAL = Codec.unit(() -> null);
                private final Span limits;
                private final Medallion token;
                public Range(Span data, Medallion stone) {
                    this.token = stone;
                    this.limits = data;
                }
                public Medallion stamp() { return token; }
                public Span bands() { return limits; }
                public int pick(Random r) {
                    int low = limits.first.get();
                    int high = limits.last.get();
                    return low >= high ? low : low + r.nextInt(high - low + 1);
                }
            }
        """.trimIndent(),
        placement to """
            package draw;
            import java.util.Random;
            import com.mojang.serialization.Codec;
            import net.minecraft.block.BlockState;
            import net.minecraft.block.Blocks;
            import net.minecraft.state.properties.BlockStateProperties;
            import net.minecraft.util.Direction;
            import net.minecraft.util.math.BlockPos;
            import net.minecraft.world.ISeedReader;
            import net.minecraft.world.IWorldReader;
            import net.minecraft.world.gen.ChunkGenerator;
            import net.minecraft.world.gen.Heightmap;
            import net.minecraft.world.gen.Heightmap.Type;
            import net.minecraft.world.gen.feature.Feature;
            public class Scatter extends Feature<Range> {
                public Scatter(Codec<Range> input) { super(input); }
                @Override public boolean place(ISeedReader area, ChunkGenerator noise, Random roll, BlockPos base, Range rule) {
                    // Heightmap.Type.OCEAN_FLOOR in a comment must not change.
                    if (!rule.bands().present.get()) return false;
                    int dx = rule.pick(roll);
                    int u = base.getX() + dx;
                    int v = base.getZ() - roll.nextInt(3);
                    int roof = noise.getBaseHeight(u, v, Type.OCEAN_FLOOR);
                    int bed = area.getHeight(Heightmap.Type.OCEAN_FLOOR, u, v);
                    if (bed < rule.bands().first.get() || bed > roof) return false;
                    BlockPos point = new BlockPos(u, bed, v);
                    BlockState token = rule.stamp().defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP);
                    if (area.getBlockState(point).is(Blocks.WATER) && token.canSurvive((IWorldReader) area, point)) {
                        return area.setBlock(point, token, 2);
                    }
                    return false;
                }
            }
        """.trimIndent().replace("\n", "\r\n"),
        register to """
            package palette;
            import legacy.Label;
            import draw.Range;
            import draw.Scatter;
            import net.minecraft.world.gen.feature.Feature;
            import net.minecraftforge.fml.RegistryObject;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            public class Features {
                private static final DeferredRegister<Feature<?>> ALL = DeferredRegister.create(ForgeRegistries.FEATURES, Label.ID);
                public static final RegistryObject<Scatter> CENTER = ALL.register("island/center", () -> new Scatter(Range.LOCAL));
                public static void bind() { ALL.register(FMLJavaModLoadingContext.get().getModEventBus()); }
            }
        """.trimIndent(),
    )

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
        for ((file, code) in samples) {
            Files.createDirectories(file.parent)
            Files.writeString(file, code)
        }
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
    private fun reject(path: Path, needle: String, replacement: String) {
        val body = Files.readString(path)
        assertTrue(needle in body)
        Files.writeString(path, body.replace(needle, replacement))
        hold()
        Files.writeString(path, body)
    }

    @Test fun deferredConstructionContextAndBothHeightReadersRebindWithoutRerolling() {
        install()
        val preview = run(true)
        assertEquals(samples, snapshot())
        val applied = run()
        assertEquals(5, applied.totalChanges, applied.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, applied.totalErrors + applied.totalSkipped)
        assertEquals(preview.passResults.flatMap { it.changes }, applied.passResults.flatMap { it.changes })
        val active = applied.passResults.flatMap { it.ruleOutcomes() }.filter { it.changes > 0 }
        assertEquals(mapOf(profile to 5), active.associate { it.ruleId to it.accepted })
        val after = snapshot()
        val code = after.getValue(placement)
        assertTrue("FeaturePlaceContext<Range> __mpPlace" in code)
        assertTrue("Random roll = __mpPlace.random();" in code)
        assertTrue("WorldGenLevel area = __mpPlace.level();" in code)
        assertTrue("noise.getBaseHeight(u, v, Types.OCEAN_FLOOR, area)" in code)
        assertTrue("area.getHeight(Heightmap.Types.OCEAN_FLOOR, u, v)" in code)
        assertTrue("token.canSurvive((LevelReader) area, point)" in code)
        assertTrue("// Heightmap.Type.OCEAN_FLOOR in a comment" in code)
        assertFalse("\n" in code.replace("\r\n", ""))
        assertTrue("implements FeatureConfiguration" in after.getValue(record))
        assertTrue("Codec.unit(() -> null)" in after.getValue(record))
        assertTrue("ForgeRegistries.FEATURES, \"garden\"" in after.getValue(register))
        assertTrue("pickupBlock(" in after.getValue(block))
        val replay = run()
        assertEquals(0, replay.totalChanges + replay.totalErrors + replay.totalSkipped)
        assertEquals(after, snapshot())
        reject(placement, "__mpPlace.random()", "new Random()")
        reject(placement, "Types.OCEAN_FLOOR, area", "Types.OCEAN_FLOOR, null")
        reject(placement, "__mpPlace.origin()", "BlockPos.ZERO")
        reject(placement, "WorldGenLevel area", "var area")
        reject(register, "\"garden\"", "\"other\"")
    }

    @Test fun aColumnIsNotANewRandomOrAnArbitraryLevelWrite() {
        install()
        reject(placement, "roll.nextInt(3)", "new Random().nextInt(3)")
        reject(placement, "int dx =", "area = null; int dx =")
        reject(placement, "int roof =", "int __mpPlace = 2; int roof =")
        reject(placement, "Heightmap.Type.OCEAN_FLOOR, u", "Heightmap.Type.WORLD_SURFACE, u")
        reject(placement, "point, token, 2", "point, token, 3")
        reject(placement, "if (!rule", "System.nanoTime(); if (!rule")
        reject(placement, "(IWorldReader) area", "(IWorldReader) null")
    }

    @Test fun collectionCodecAndDeclarationMustComeFromTheSameGraph() {
        install()
        reject(record, "limits.last.get()", "limits.first.get()")
        reject(record, "low >= high", "low > high")
        reject(record, "high - low + 1", "high - low + 2")
        reject(record, "Codec.unit(() -> null)", "Codec.unit(() -> new Range(null, null))")
        reject(record, "this.limits = data", "this.limits = null")
        reject(register, "new Scatter(Range.LOCAL)", "new Scatter(com.mojang.serialization.Codec.unit(() -> null))")
        reject(register, "island/center", "../middle")
        reject(register, "ForgeRegistries.FEATURES", "ForgeRegistries.BLOCKS")
        reject(register, "Label.ID", "\"garden\"")
        Files.delete(register)
        hold()
    }

    @Test fun unsupportedOverloadsIdentifyTheOffendingOwnerBeforeAnyEdit() {
        install()
        fun mismatch(file: Path, old: String, replacement: String, role: String, expected: String) {
            val original = Files.readString(file)
            assertTrue(old in original)
            Files.writeString(file, original.replace(old, replacement))
            val before = snapshot()
            for (analyze in listOf(true, false)) {
                val result = run(analyze)
                assertEquals(0, result.totalChanges)
                assertTrue(result.passResults.flatMap { it.acceptedMatches }.isEmpty())
                val error = result.passResults.flatMap { it.errors }.single()
                assertTrue(role in error && expected in error, error)
                assertFalse("com.sun." in error || "cannot be cast" in error)
                assertEquals(before, snapshot())
            }
            Files.writeString(file, original)
        }
        mismatch(record, "Codec.unit(() -> null)", "Codec.unit((Range) null)",
            "Legacy feature data in draw.Range", "Codec.unit(Supplier)")
        mismatch(record, "limits.last.get()", "3",
            "Legacy feature data in draw.Range", "live configuration reads")
        mismatch(register, "new Scatter(Range.LOCAL)", "new Scatter(null)",
            "Legacy feature registration in palette.Features", "codec field")
    }

    @Test fun anAlternateOwnerOrResourceCannotAuthorizeAPartialRewrite() {
        install()
        val extra = Files.createDirectories(project.resolve("src/main/resources")).resolve("pack.mcmeta")
        Files.writeString(extra, "{}")
        hold()
        Files.delete(extra)
        Files.writeString(binary, "invalid-owner")
        hold()
    }

    @Test fun declarationIdMustAgreeWithModOwner() {
        install(mod = "field")
        hold()
    }

    @Test fun beforeReplacingTheSecondFileRestoreTheFirstAndLeaveNoStagingFiles() {
        install()
        var concurrent: Path? = null
        val writer = Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            if (concurrent == null && to in samples.keys) {
                val pending = samples.keys.first { it != to }
                concurrent = pending
                Files.writeString(pending, samples.getValue(pending) + "\n// pending writer\n")
            }
        }
        val pass = Forge1165SlotRecordsPass(marker, writer, configuredFeatures = true)
        val result = pass.apply(project, inventory(pass))
        val edited = requireNotNull(concurrent)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(samples + (edited to (samples.getValue(edited) + "\n// pending writer\n")), snapshot())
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

    private val terrain get() = javaRoot.resolve("terrain/Bands.java")
    private val stones get() = javaRoot.resolve("yard/Fixtures.java")
    private val pickaxe get() = Forge1165MineableBlocks.target(project)

    private fun biome() {
        install()
        Files.writeString(marker, Files.readString(marker).replaceFirst(profile, Forge1165BiomeFeatures.profile))
        Files.createDirectories(stones.parent)
        Files.writeString(stones, """
            package yard;
            import legacy.Label;
            import stone.Medallion;
            import net.minecraft.block.AbstractBlock.Properties;
            import net.minecraft.block.Block;
            import net.minecraft.block.Blocks;
            import net.minecraftforge.fml.RegistryObject;
            import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            public final class Fixtures {
                public static final DeferredRegister<Block> SET = DeferredRegister.create(ForgeRegistries.BLOCKS, Label.ID);
                public static final RegistryObject<Block> PAD = SET.register("beam", () -> new Block(Properties.copy(Blocks.IRON_BLOCK)));
                public static final RegistryObject<Medallion> TOKEN = SET.register("star", Medallion::new);
                public static void attach() { SET.register(FMLJavaModLoadingContext.get().getModEventBus()); }
            }
        """.trimIndent())
        Files.createDirectories(terrain.parent)
        Files.writeString(terrain, """
            package terrain;
            import legacy.Label;
            import draw.Range;
            import settings.Strip;
            import settings.Strip.Scene.Span;
            import stone.Medallion;
            import palette.Features;
            import yard.Fixtures;
            import net.minecraft.util.ResourceLocation;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.util.registry.WorldGenRegistries;
            import net.minecraft.world.biome.Biome.Category;
            import net.minecraft.world.gen.GenerationStage.Decoration;
            import net.minecraft.world.gen.feature.ConfiguredFeature;
            import net.minecraft.world.gen.feature.Feature;
            import net.minecraftforge.event.world.BiomeLoadingEvent;
            import net.minecraftforge.eventbus.api.SubscribeEvent;
            import net.minecraftforge.fml.common.Mod;

            @Mod.EventBusSubscriber(modid = Label.ID)
            public final class Bands {
                public static ConfiguredFeature<Range, ?> dawn;
                public static ConfiguredFeature<Range, ?> dusk;
                private static ConfiguredFeature<Range, ?> attach(String path, Feature<Range> generator, Medallion tile, Span limits) {
                    return Registry.register(WorldGenRegistries.CONFIGURED_FEATURE, new ResourceLocation(Label.ID, path), generator.configured(new Range(limits, tile)));
                }
                public static void connect() {
                    dawn = attach("light/a", Features.CENTER.get(), Fixtures.TOKEN.get(), Strip.SCENE.top);
                    dusk = attach("light/b", Features.CENTER.get(), Fixtures.TOKEN.get(), Strip.SCENE.top);
                }
                @SubscribeEvent
                public static void load(BiomeLoadingEvent update) {
                    // Category.OCEAN must remain a comment.
                    if (update.getCategory() == Category.BEACH) {
                        update.getGeneration().addFeature(Decoration.VEGETAL_DECORATION, dusk);
                        update.getGeneration().addFeature(Decoration.VEGETAL_DECORATION, dawn);
                    }
                }
            }
        """.trimIndent() + "\n")
    }

    @Test fun configuredAndPlacedKeysStayIndependentFromBlocksAndCallbackOrder() {
        biome()
        val original = snapshot()
        val preview = run(true)
        assertEquals(original, snapshot())
        val result = run()
        assertEquals(8, result.totalChanges, result.passResults.flatMap { it.errors }.joinToString())
        assertEquals(0, result.totalErrors + result.totalSkipped)
        assertEquals(preview.passResults.flatMap { it.changes }, result.passResults.flatMap { it.changes })
        val active = result.passResults.flatMap { it.ruleOutcomes() }.filter { it.changes > 0 }
        assertEquals(mapOf(Forge1165BiomeFeatures.profile to 8), active.associate { it.ruleId to it.accepted })
        val migrated = snapshot()
        val out = migrated.getValue(terrain)
        assertTrue("@Mod.EventBusSubscriber(modid = \"garden\")" in out)
        assertTrue("new ConfiguredFeature<>(generator, new Range(limits, tile))" in out)
        assertTrue("Feature registry collision: garden:light/b" in out)
        assertTrue(out.indexOf("garden:light/b") < out.indexOf("dawn = attach("))
        assertTrue("new ResourceLocation(\"garden\", path)" in out)
        assertTrue("new net.minecraft.world.level.levelgen.placement.PlacedFeature(value, java.util.List.of())" in out)
        assertTrue("update.getCategory() == BiomeCategory.BEACH" in out)
        assertTrue("// Category.OCEAN must remain a comment." in out)
        assertTrue(out.indexOf("modporter\$placed(dusk)") in 1 until out.indexOf("modporter\$placed(dawn)"))
        assertEquals("""{"replace":false,"values":["garden:beam"]}""" + "\n", migrated.getValue(pickaxe))
        val again = run()
        assertEquals(0, again.totalErrors + again.totalChanges + again.totalSkipped)
        assertEquals(migrated, snapshot())
        reject(terrain, "placed.get().value().feature().value() == value", "true")
        reject(terrain, "garden:light/b", "garden:light/a")
        reject(terrain, "modporter\$placed(dusk)", "modporter\$placed(dawn)")
        reject(pickaxe, "garden:beam", "garden:star")
    }

    @Test fun noPartialBiomeGraphWhenLifecycleOrCurrentValuesAreUnproved() {
        biome()
        reject(terrain, "modid = Label.ID", "modid = Label.OTHER")
        reject(terrain, "modid = Label.ID", "modid = Label.ID, bus = Mod.EventBusSubscriber.Bus.MOD")
        reject(terrain, "@SubscribeEvent", "@SubscribeEvent(receiveCanceled = true)")
        reject(terrain, "Category.BEACH", "Category.BEACH || update.getCategory() == Category.OCEAN")
        reject(terrain, "DECORATION, dusk", "DECORATION, dawn")
        reject(terrain, "DECORATION, dusk", "DECORATION, (dusk == null ? dawn : dusk)")
        reject(terrain, "light/b", "light/a")
        reject(terrain, "light/b", "../b")
        reject(terrain, "Features.CENTER.get()", "((Features) null).CENTER.get()")
        reject(terrain, "Strip.SCENE.top", "true ? Strip.SCENE.top : null")
        reject(terrain, "new Range(limits, tile)", "new Range(limits, new Medallion())")
        Files.createDirectories(pickaxe.parent)
        Files.writeString(pickaxe, """{"replace":false,"values":["garden:beam"]}""" + "\n")
        hold()
        Files.delete(pickaxe)
        Files.delete(stones)
        hold()
    }

    @Test fun aLateWriterRestoresAllEarlierJavaAndWithdrawsTheOwnedMiningTag() {
        biome()
        val original = snapshot()
        val finalPath = original.keys.maxOrNull()!!
        val concurrent = original.getValue(finalPath) + "\n// concurrent edit\n"
        var writes = 0
        val writer = Forge1165NamespaceWriteback { from, to ->
            Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            if (to in original && ++writes == original.size - 1) {
                assertTrue(Files.exists(pickaxe))
                Files.writeString(finalPath, concurrent)
            }
        }
        val pass = Forge1165SlotRecordsPass(marker, writer, configuredFeatures = true, biomeFeatures = true)
        val result = pass.apply(project, inventory(pass))
        assertTrue(writes >= original.size - 1)
        assertTrue(result.errorCount > 0 && result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertFalse(Files.exists(pickaxe))
        assertEquals(original + (finalPath to concurrent), snapshot())
    }
}
