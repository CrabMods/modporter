package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BlockContractsTest {
    @Test fun `project equality assertions observe the legacy enum values`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/ResultAssertions.java", """
            package example;
            import net.minecraft.world.InteractionResult;
            class ResultAssertions {
                void verify(InteractionResult result) {
                    assertEquals(InteractionResult.SUCCESS, result, "interaction");
                }

                private static void assertEquals(Object expected, Object actual, String message) {
                    assertTrue(expected == null ? actual == null : expected.equals(actual),
                        message + " (expected=" + expected + ", actual=" + actual + ")");
                }

                private static void assertTrue(boolean passed, String message) {
                    if (!passed) throw new AssertionError(message);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val printed = file.readText()
        assertContains(printed, "LegacyInteractionResults.Legacy.SUCCESS")
        assertContains(printed, "LegacyInteractionResults.nullableOf(result)")
        val support = source.resolve("src/main/java/com/modporter/generated/example/v2612/world/LegacyInteractionResults.java").readText()
        assertContains(support, "return result == null ? null : of(result);")
    }

    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/world/InteractionResult.java" to """
                package net.minecraft.world;
                public enum InteractionResult { SUCCESS, SUCCESS_NO_ITEM_USED, CONSUME, CONSUME_PARTIAL, PASS, FAIL;
                    public boolean consumesAction() { return false; } public boolean shouldSwing() { return false; } public boolean indicateItemUse() { return false; }
                    public static InteractionResult sidedSuccess(boolean client) { return client ? SUCCESS : CONSUME; } }
            """.trimIndent(),
            "net/minecraft/world/ItemInteractionResult.java" to """
                package net.minecraft.world;
                public enum ItemInteractionResult { SUCCESS, CONSUME, CONSUME_PARTIAL, PASS_TO_DEFAULT_BLOCK_INTERACTION, SKIP_DEFAULT_BLOCK_INTERACTION, FAIL;
                    public boolean consumesAction() { return false; } public InteractionResult result() { return null; }
                    public static ItemInteractionResult sidedSuccess(boolean client) { return client ? SUCCESS : CONSUME; } }
            """.trimIndent(),
            "net/minecraft/world/InteractionHand.java" to "package net.minecraft.world; public enum InteractionHand { MAIN_HAND, OFF_HAND }",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos { public BlockPos below() { return this; } }",
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP, DOWN }",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/nbt/CompoundTag.java" to """
                package net.minecraft.nbt;
                public class CompoundTag { public void putInt(String key, int value) {} public int getInt(String key) { return 0; } public void put(String key, CompoundTag value) {} }
            """.trimIndent(),
            "net/minecraft/world/level/BlockGetter.java" to "package net.minecraft.world.level; public interface BlockGetter { net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos); net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(net.minecraft.core.BlockPos pos); }",
            "net/minecraft/world/level/LevelReader.java" to "package net.minecraft.world.level; public interface LevelReader extends BlockGetter { boolean isClientSide(); }",
            "net/minecraft/world/ticks/LevelTickAccess.java" to """
                package net.minecraft.world.ticks;
                public interface LevelTickAccess<T> { boolean hasScheduledTick(net.minecraft.core.BlockPos pos, T type); }
            """.trimIndent(),
            "net/minecraft/world/level/LevelAccessor.java" to """
                package net.minecraft.world.level;
                public interface LevelAccessor extends LevelReader {
                    default net.minecraft.world.ticks.LevelTickAccess<net.minecraft.world.level.block.Block> getBlockTicks() { return null; }
                    default void scheduleTick(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.Block block, int delay) {}
                    default boolean setBlock(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, int flags) { return true; } }
            """.trimIndent(),
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public abstract class Level implements LevelAccessor { public final boolean isClientSide = false;
                    public boolean isClientSide() { return isClientSide; }
                    public void updateNeighbourForOutputSignal(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.Block block) {}
                    public void removeBlockEntity(net.minecraft.core.BlockPos pos) {}
                    public void onBlockStateChange(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState oldState, net.minecraft.world.level.block.state.BlockState newState) {} }
            """.trimIndent(),
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public net.minecraft.world.level.Level level() { return null; } }",
            "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.Entity { public boolean isShiftKeyDown() { return false; } }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public boolean isEmpty() { return false; } }",
            "net/minecraft/world/item/BlockItem.java" to "package net.minecraft.world.item; public class BlockItem { public static void setBlockEntityData(ItemStack stack, net.minecraft.world.level.block.entity.BlockEntityType<?> type, net.minecraft.nbt.CompoundTag tag) {} }",
            "net/minecraft/world/phys/BlockHitResult.java" to "package net.minecraft.world.phys; public class BlockHitResult {}",
            "com/mojang/datafixers/types/Type.java" to "package com.mojang.datafixers.types; public class Type<A> {}",
            "net/minecraft/world/level/block/state/BlockBehaviour.java" to """
                package net.minecraft.world.level.block.state;
                import net.minecraft.core.*; import net.minecraft.world.*; import net.minecraft.world.level.*; import net.minecraft.world.entity.player.Player;
                import net.minecraft.world.item.ItemStack; import net.minecraft.world.phys.BlockHitResult;
                public abstract class BlockBehaviour {
                    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighbour, LevelAccessor level, BlockPos pos, BlockPos neighbourPos) { return state; }
                    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {}
                    protected boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) { return false; }
                    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) { return InteractionResult.PASS; }
                    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) { return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION; }
                    public abstract static class BlockStateBase { public net.minecraft.world.level.block.Block getBlock() { return null; }
                        public boolean is(net.minecraft.world.level.block.Block block) { return false; }
                        public boolean hasBlockEntity() { return false; }
                        public void onRemove(Level level, BlockPos pos, BlockState newState, boolean moving) {}
                        public BlockState updateShape(Direction direction, BlockState neighbour, LevelAccessor level, BlockPos pos, BlockPos neighbourPos) { return neighbour; }
                        public boolean canSurvive(LevelReader level, BlockPos pos) { return true; } }
                }
            """.trimIndent(),
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState extends BlockBehaviour.BlockStateBase {}",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {}",
            "net/minecraft/world/level/block/BushBlock.java" to "package net.minecraft.world.level.block; public abstract class BushBlock extends Block { protected abstract com.mojang.serialization.MapCodec<? extends BushBlock> codec(); }",
            "com/mojang/serialization/MapCodec.java" to "package com.mojang.serialization; public abstract class MapCodec<A> {}",
            "net/minecraft/world/level/block/EntityBlock.java" to "package net.minecraft.world.level.block; public interface EntityBlock {}",
            "net/minecraft/world/level/block/BaseEntityBlock.java" to "package net.minecraft.world.level.block; public abstract class BaseEntityBlock extends Block implements EntityBlock {}",
            "net/minecraft/world/level/block/entity/BlockEntity.java" to """
                package net.minecraft.world.level.block.entity;
                import net.minecraft.core.HolderLookup; import net.minecraft.nbt.CompoundTag;
                public abstract class BlockEntity implements net.neoforged.neoforge.common.extensions.IBlockEntityExtension { protected net.minecraft.world.level.Level level;
                    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {}
                    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {}
                    public void loadWithComponents(CompoundTag tag, HolderLookup.Provider registries) {} }
            """.trimIndent(),
            "net/neoforged/neoforge/event/entity/player/PlayerInteractEvent.java" to """
                package net.neoforged.neoforge.event.entity.player;
                public abstract class PlayerInteractEvent { public net.minecraft.world.level.Level getLevel() { return null; }
                    public static class RightClickBlock extends PlayerInteractEvent { public void setCancellationResult(net.minecraft.world.InteractionResult result) {} } }
            """.trimIndent(),
            "net/minecraft/world/Container.java" to "package net.minecraft.world; public interface Container { int getContainerSize(); }",
            "net/minecraft/world/Containers.java" to "package net.minecraft.world; public class Containers { public static void dropContents(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos, Container container) {} }",
            "net/minecraft/network/Connection.java" to "package net.minecraft.network; public class Connection {}",
            "net/minecraft/network/protocol/game/ClientboundBlockEntityDataPacket.java" to "package net.minecraft.network.protocol.game; public class ClientboundBlockEntityDataPacket { public net.minecraft.nbt.CompoundTag getTag() { return null; } }",
            "net/neoforged/neoforge/common/extensions/IBlockEntityExtension.java" to """
                package net.neoforged.neoforge.common.extensions;
                import net.minecraft.core.HolderLookup; import net.minecraft.nbt.CompoundTag;
                public interface IBlockEntityExtension {
                    default void onDataPacket(net.minecraft.network.Connection net, net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket packet, HolderLookup.Provider registries) {}
                    default void handleUpdateTag(CompoundTag tag, HolderLookup.Provider registries) {} }
            """.trimIndent(),
            "net/minecraft/world/level/block/entity/BlockEntityType.java" to """
                package net.minecraft.world.level.block.entity;
                import net.minecraft.world.level.block.Block;
                public class BlockEntityType<T extends BlockEntity> {
                    public interface BlockEntitySupplier<T extends BlockEntity> { T create(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state); }
                    public static final class Builder<T extends BlockEntity> {
                        public static <T extends BlockEntity> Builder<T> of(BlockEntitySupplier<? extends T> factory, Block... blocks) { return null; }
                        public BlockEntityType<T> build(com.mojang.datafixers.types.Type<?> type) { return null; } } }
            """.trimIndent()
        ).forEach { (path, value) -> put(api, path, value) }
        return source to api
    }

    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `discarded sided factories retain Java statement and lambda forms without adding an early return`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Results.java", """
            package example;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.level.Level;
            class Results {
                int calls;
                boolean flag(Level level) { calls++; return level.isClientSide; }
                void runNow(java.util.function.Consumer<Level> action, Level value) { action.accept(value); }
                InteractionResult valueNow(java.util.function.Supplier<InteractionResult> action) { return action.get(); }
                InteractionResult use(Level level) {
                    InteractionResult.sidedSuccess(flag(level));
                    for (int i=0; i<1; InteractionResult.sidedSuccess(flag(level))) { i++; }
                    runNow(ignored -> InteractionResult.sidedSuccess(level.isClientSide), level);
                    valueNow(() -> InteractionResult.sidedSuccess(level.isClientSide));
                    calls += 10;
                    return InteractionResult.PASS;
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertEquals(4, Regex("LegacyInteractionResults.statementValue\\(").findAll(output).count(), output)
        assertEquals(2, Regex("flag\\(level\\)").findAll(output).count(), output)
        assertTrue(output.contains("calls += 10;"), output)
        assertTrue(output.contains("return InteractionResult.PASS;"), output)
        val parsed = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)).parse(output)
        assertTrue(parsed.isSuccessful, parsed.problems.toString())
        // Execute the printed source with the real generated identity method, so parser acceptance alone cannot pass.
        val execution = temp.resolve("execution").createDirectories()
        put(execution, "example/Results.java", output)
        put(execution, "net/minecraft/world/InteractionResult.java", "package net.minecraft.world; public enum InteractionResult { SUCCESS, SUCCESS_SERVER, CONSUME, PASS; }")
        put(execution, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level { public final boolean isClientSide; public Level(boolean client){isClientSide=client;} public boolean isClientSide(){return isClientSide;} }")
        val support = source.resolve("src/main/java/com/modporter/generated/example/v2612/world/LegacyInteractionResults.java").readText()
        val supportUnit = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)).parse(support).result.orElseThrow()
        val method = supportUnit.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).single { it.nameAsString == "statementValue" }
        put(execution, "com/modporter/generated/example/v2612/world/LegacyInteractionResults.java", "package com.modporter.generated.example.v2612.world; import net.minecraft.world.InteractionResult; public class LegacyInteractionResults { $method }")
        put(execution, "example/Probe.java", """
            package example;
            public class Probe { public static void main(String[] args) {
                for(boolean client:new boolean[]{false,true}) {
                    Results result=new Results();
                    if(result.use(new net.minecraft.world.level.Level(client))!=net.minecraft.world.InteractionResult.PASS || result.calls!=12)
                        throw new AssertionError("discarded factory changed evaluation count or control flow: "+result.calls);
                }
            } }
        """.trimIndent())
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
        val classes = execution.resolve("classes").createDirectories()
        compiler.getStandardFileManager(null, null, null).use { manager ->
            val sources = java.nio.file.Files.walk(execution).use { paths -> paths.filter { it.toString().endsWith(".java") }.toList() }
            val diagnostics = javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>()
            assertTrue(compiler.getTask(null, manager, diagnostics, listOf("-d", classes.toString()), null, manager.getJavaFileObjectsFromPaths(sources)).call(), diagnostics.diagnostics.joinToString())
        }
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader -> loader.loadClass("example.Probe").getMethod("main", Array<String>::class.java).invoke(null, emptyArray<String>() as Any) }
    }

    @Test fun `item interaction results keep their per-side swing and item-use contracts`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/PotBlock.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.*;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.phys.BlockHitResult;
            class PotBlock extends Block {
                @Override
                protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
                    if (level.isClientSide()) {
                        if (eat(level, player).consumesAction()) return ItemInteractionResult.SUCCESS;
                        if (stack.isEmpty()) return ItemInteractionResult.CONSUME;
                    }
                    if (player.isShiftKeyDown()) return ItemInteractionResult.sidedSuccess(level.isClientSide());
                    if (stack.isEmpty()) return ItemInteractionResult.CONSUME_PARTIAL;
                    return switch (eat(level, player)) {
                        case SUCCESS -> ItemInteractionResult.SUCCESS;
                        case SUCCESS_NO_ITEM_USED -> ItemInteractionResult.SUCCESS;
                        case CONSUME -> ItemInteractionResult.CONSUME;
                        case FAIL -> ItemInteractionResult.FAIL;
                        default -> ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
                    };
                }
                InteractionResult eat(Level world, Player player) {
                    if (world.isClientSide || player == null) return InteractionResult.FAIL;
                    if (player.isShiftKeyDown()) return InteractionResult.SUCCESS_NO_ITEM_USED;
                    return eaten(world) == InteractionResult.SUCCESS ? InteractionResult.CONSUME_PARTIAL : InteractionResult.SUCCESS;
                }
                InteractionResult eaten(Level level) { return InteractionResult.PASS; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("protected InteractionResult useItemOn("), output)
        assertTrue(output.contains("consumesAction()) return InteractionResult.SUCCESS;"), output)
        assertTrue(output.contains("if (stack.isEmpty()) return InteractionResult.CONSUME;"), output)
        assertTrue(output.contains("return (level.isClientSide() ? InteractionResult.SUCCESS : InteractionResult.CONSUME);"), output)
        assertTrue(output.contains("return InteractionResult.CONSUME.withoutItem();"), output)
        assertTrue(output.contains("switch (com.modporter.generated.example.v2612.world.LegacyInteractionResults.of(eat(level, player)))"), output)
        assertTrue(output.contains("case SUCCESS -> (level.isClientSide() ? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER);"), output)
        assertTrue(output.contains("default -> InteractionResult.TRY_WITH_EMPTY_HAND;"), output)
        // After an exiting client guard the method runs on the logical server.
        assertTrue(output.contains("return InteractionResult.SUCCESS_SERVER.withoutItem();"), output)
        assertTrue(output.contains("LegacyInteractionResults.is(eaten(world), com.modporter.generated.example.v2612.world.LegacyInteractionResults.Legacy.SUCCESS) ? InteractionResult.CONSUME.withoutItem() : InteractionResult.SUCCESS_SERVER;"), output)
        assertFalse(output.contains("ItemInteractionResult"), output)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/world/LegacyInteractionResults.java").exists())
    }

    @Test fun `a cancelled interaction event result belongs to the event's side`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Events.java", """
            package example;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
            class Events {
                static void onRightClick(PlayerInteractEvent.RightClickBlock event) {
                    Level level = event.getLevel();
                    if (level.isClientSide()) event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide()));
                    else event.setCancellationResult(InteractionResult.SUCCESS);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("if (level.isClientSide()) event.setCancellationResult(InteractionResult.SUCCESS);"), output)
        assertTrue(output.contains("else event.setCancellationResult(InteractionResult.SUCCESS_SERVER);"), output)
    }

    @Test fun `a lambda applied before its source helper returns keeps the interaction side`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Helper.java", """
            package example;
            import net.minecraft.world.InteractionResult;
            interface Helper {
                default InteractionResult onEntityUse(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos,
                        java.util.function.Function<Object, InteractionResult> action) {
                    return java.util.Optional.<Object>ofNullable(level.getBlockEntity(pos)).map(action).orElse(InteractionResult.PASS);
                }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Belt.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.phys.BlockHitResult;
            class Belt extends net.minecraft.world.level.block.Block implements Helper {
                @Override
                protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
                    return onEntityUse(level, pos, be -> be == null ? InteractionResult.PASS : InteractionResult.SUCCESS);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("be -> be == null ? InteractionResult.PASS : (level.isClientSide() ? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER)"), file.readText())
    }

    @Test fun `a lambda kept beyond the interaction aborts every Java edit`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Belt.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.phys.BlockHitResult;
            class Belt extends net.minecraft.world.level.block.Block {
                static java.util.function.Supplier<InteractionResult> later;
                static void defer(java.util.function.Supplier<InteractionResult> action) { later = action; }
                @Override
                protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
                    defer(() -> InteractionResult.SUCCESS);
                    return InteractionResult.PASS;
                }
            }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "interaction's level in scope" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }

    @Test fun `placement uses the captured level when the context parameter is reassigned later`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/item/context/UseOnContext.java", """
            package net.minecraft.world.item.context;
            public class UseOnContext { public net.minecraft.world.level.Level getLevel() { return null; } }
        """.trimIndent())
        put(api, "net/minecraft/world/item/context/BlockPlaceContext.java", """
            package net.minecraft.world.item.context;
            public class BlockPlaceContext extends UseOnContext {}
        """.trimIndent())
        val fixture = """
            package example;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.item.context.BlockPlaceContext;
            import net.minecraft.world.level.Level;
            class Placement {
                InteractionResult place(BlockPlaceContext context, boolean move) {
                    Level world = context.getLevel();
                    if (move) context = new BlockPlaceContext();
                    else {
                        if (world.isClientSide()) return InteractionResult.PASS;
                        return InteractionResult.SUCCESS;
                    }
                    return InteractionResult.PASS;
                }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/Placement.java", fixture)
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertContains(output, "return InteractionResult.SUCCESS_SERVER;")
        assertEquals(1, Regex("context\\.getLevel\\(\\)").findAll(output).count())

        val changedBefore = fixture.replace("Level world = context.getLevel();", "context = new BlockPlaceContext();\n        Level world = context.getLevel();")
        file.writeText(changedBefore)
        val refused = pass(source, api)
        assertTrue(refused.errors.any { "interaction's level in scope" in it }, refused.errors.joinToString())
        assertEquals(changedBefore, file.readText())
    }

    @Test fun `a block entity result reuses its original logical side before the world update`() {
        val (source, api) = fixture()
        val fixture = """
            package example;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.level.block.entity.BlockEntity;
            abstract class Wheel extends BlockEntity {
                abstract boolean isVirtual();
                abstract void changeMaterial();
                InteractionResult applyMaterial(boolean valid) {
                    if (!valid) return InteractionResult.PASS;
                    if (level.isClientSide() && !isVirtual()) return InteractionResult.SUCCESS;
                    changeMaterial();
                    return InteractionResult.SUCCESS;
                }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/Wheel.java", fixture)
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val declaration = "final boolean modporterLevelIsClient1 = level.isClientSide();"
        assertContains(output, declaration)
        assertContains(output, "if (modporterLevelIsClient1 && !isVirtual()) return InteractionResult.SUCCESS;")
        assertContains(output, "return (modporterLevelIsClient1 ? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER);")
        assertEquals(1, Regex("level\\.isClientSide\\(\\)").findAll(output).count())
        assertTrue(output.indexOf(declaration) < output.indexOf("changeMaterial();", output.indexOf(declaration)), output)

        val unsafe = fixture.replace("level.isClientSide() && !isVirtual()", "!isVirtual() && level.isClientSide()")
        file.writeText(unsafe)
        val refused = pass(source, api)
        assertTrue(refused.errors.any { "interaction's level in scope" in it }, refused.errors.joinToString())
        assertEquals(unsafe, file.readText())
    }

    @Test fun `a swinging success without the interaction level aborts every Java edit`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Results.java", """
            package example;
            import net.minecraft.world.InteractionResult;
            class Results { static final InteractionResult DONE = InteractionResult.SUCCESS; }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "interaction's level in scope" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }

    @Test fun `block entity data keeps its compound code through value input and output`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/PotBlockEntity.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.*;
            class PotBlockEntity extends BlockEntity {
                static Block POT;
                static final BlockEntityType<PotBlockEntity> TYPE = BlockEntityType.Builder.of(PotBlockEntity::new, POT).build(null);
                PotBlockEntity(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {}
                int time;
                @Override
                protected void loadAdditional(CompoundTag compound, HolderLookup.Provider registries) {
                    super.loadAdditional(compound, registries);
                    time = compound.getInt("Time");
                }
                @Override
                public void saveAdditional(CompoundTag compound, HolderLookup.Provider registries) {
                    super.saveAdditional(compound, registries);
                    compound.putInt("Time", time);
                }
                CompoundTag update(HolderLookup.Provider registries) {
                    CompoundTag tag = new CompoundTag();
                    super.saveAdditional(tag, registries);
                    return tag;
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val io = "com.modporter.generated.example.v2612.storage.LegacyValueIO"
        assertTrue(output.contains("new BlockEntityType<>(PotBlockEntity::new, com.google.common.collect.ImmutableSet.<net.minecraft.world.level.block.Block>of(POT))"), output)
        assertTrue(output.contains("protected void loadAdditional(net.minecraft.world.level.storage.ValueInput input)"), output)
        assertTrue(output.contains("CompoundTag compound = $io.tag(input);"), output)
        assertTrue(output.contains("super.loadAdditional(input);"), output)
        assertTrue(output.contains("time = compound.getIntOr(\"Time\", 0);"), output)
        assertTrue(output.contains("public void saveAdditional(net.minecraft.world.level.storage.ValueOutput output)"), output)
        assertTrue(output.contains("CompoundTag compound = new CompoundTag();"), output)
        assertTrue(output.contains("HolderLookup.Provider registries = $io.registries(output);"), output)
        assertEquals(2, Regex(Regex.escape("$io.save(")).findAll(output).count(), output)
        assertTrue(output.contains("$io.save(compound, registries, super::saveAdditional);"), output)
        assertTrue(output.trimEnd().contains("output.store(compound);\n    }"), output)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/storage/LegacyValueIO.java").exists())
    }

    @Test fun `a Registrate-shaped builder chain with a factory lambda becomes the target constructor`() {
        val (source, api) = fixture()
        // Registrate BlockEntityBuilder#createEntry: the lambda targets a generic BlockEntitySupplier, so the chain does not
        // resolve, and the single block argument is an array of a stream (the variable-arity array itself).
        val file = put(source, "src/main/java/example/EntryBuilder.java", """
            package example;
            import java.util.HashSet;
            import java.util.Set;
            import java.util.function.Supplier;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.state.BlockState;
            class EntryBuilder<T extends BlockEntity> {
                interface Factory<T extends BlockEntity> { T create(BlockEntityType<T> type, BlockPos pos, BlockState state); }
                private final Factory<T> factory = null;
                private final Set<Supplier<? extends Block>> validBlocks = new HashSet<>();
                Supplier<BlockEntityType<T>> asSupplier() { return null; }
                BlockEntityType<T> createEntry() {
                    Factory<T> factory = this.factory;
                    final var supplier = asSupplier();
                    return BlockEntityType.Builder.of((pos, state) -> factory.create(supplier.get(), pos, state), validBlocks.stream().map(Supplier::get).toArray(Block[]::new))
                            .build(null);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertFalse(output.contains("BlockEntityType.Builder"), output)
        // The moved lambda is reprinted with its own parameter spacing.
        assertTrue(Regex("""return new BlockEntityType<>\(\(\s*pos,\s+state\) -> factory\.create\(supplier\.get\(\), pos, state\), """ +
            Regex.escape("com.google.common.collect.ImmutableSet.copyOf(validBlocks.stream().map(Supplier::get).toArray(Block[]::new)));")).containsMatchIn(output), output)
    }

    @Test fun `update tags and data packets read the same compound through value input`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/SyncedEntity.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.Connection;
            import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
            class SyncedEntity extends net.minecraft.world.level.block.entity.BlockEntity {
                int count;
                @Override
                public void handleUpdateTag(CompoundTag tag, HolderLookup.Provider lookup) {
                    count = tag.getInt("count");
                }
                @Override
                public void onDataPacket(Connection connection, ClientboundBlockEntityDataPacket packet, HolderLookup.Provider lookup) {
                    super.onDataPacket(connection, packet, lookup);
                    if (packet != null) {
                        CompoundTag compound = packet.getTag();
                        if (compound != null) this.handleUpdateTag(compound, lookup);
                    }
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val io = "com.modporter.generated.example.v2612.storage.LegacyValueIO"
        assertTrue(output.contains("public void handleUpdateTag(net.minecraft.world.level.storage.ValueInput input)"), output)
        assertTrue(output.contains("CompoundTag tag = $io.tag(input);"), output)
        assertTrue(output.contains("public void onDataPacket(Connection connection, net.minecraft.world.level.storage.ValueInput input)"), output)
        assertTrue(output.contains("net.minecraft.nbt.CompoundTag packetTag = $io.tag(input);"), output)
        assertTrue(Regex("""if \(!packetTag\.isEmpty\(\)\)\s+super\.onDataPacket\(connection, input\);""").containsMatchIn(output), output)
        assertTrue(output.contains("CompoundTag compound = packetTag;"), output)
        assertTrue(output.contains("if (true) {"), output)
        assertTrue(output.contains("$io.load(compound, lookup, this::handleUpdateTag);"), output)
    }

    @Test fun `data packet read beyond its tag aborts every Java edit`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/SyncedEntity.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.network.Connection;
            import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
            class SyncedEntity extends net.minecraft.world.level.block.entity.BlockEntity {
                Object last;
                @Override
                public void onDataPacket(Connection connection, ClientboundBlockEntityDataPacket packet, HolderLookup.Provider lookup) { last = packet; }
            }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "read beyond its tag" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }

    private val legacyOnRemove = "com.modporter.generated.example.v2612.block.LegacyOnRemove"
    private fun removalMixin(source: Path) = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyBlockRemovalMixin.java")

    @Test fun `block removal keeps its 1_21_1 onRemove through the generated LevelChunk mixin`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/PotBlockEntity.java", """
            package example;
            import net.minecraft.world.level.block.entity.BlockEntity;
            public class PotBlockEntity extends BlockEntity { void drop() {} }
        """.trimIndent())
        val block = put(source, "src/main/java/example/PotBlock.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.BaseEntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            class PotBlock extends BaseEntityBlock {
                @Override
                protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {
                    if (state.getBlock() != newState.getBlock()) {
                        BlockEntity found = level.getBlockEntity(pos);
                        if (found instanceof PotBlockEntity pot) {
                            pot.drop();
                            level.updateNeighbourForOutputSignal(pos, this);
                        }
                        super.onRemove(state, level, pos, newState, moving);
                    }
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = block.readText()
        assertTrue(output.contains("class PotBlock extends BaseEntityBlock implements $legacyOnRemove"), output)
        // The 1.21.1 body, parameters and super removal are kept; the root's super removal is the 1.21.1 default.
        assertTrue(output.contains("public void modporterOnRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {"), output)
        assertTrue(output.contains("if (state.getBlock() != newState.getBlock()) {"), output)
        assertTrue(output.contains("level.updateNeighbourForOutputSignal(pos, this);"), output)
        assertTrue(output.contains("$legacyOnRemove.super.modporterOnRemove(state, level, pos, newState, moving);"), output)
        assertFalse(output.contains("onRemove("), output)
        val removal = source.resolve("src/main/java/com/modporter/generated/example/v2612/block/LegacyOnRemove.java").readText()
        assertTrue(removal.contains("if (state.hasBlockEntity() && !state.is(newState.getBlock())) {"), removal)
        assertTrue(removal.contains("level.getChunkAt(pos).removeBlockEntity(pos);"), removal)
        val mixin = removalMixin(source).readText()
        assertTrue(mixin.contains("package com.modporter.generated.example.v2612.mixin;"), mixin)
        assertTrue(mixin.contains("@Mixin(LevelChunk.class)"), mixin)
        assertTrue(mixin.contains("target = \"Lnet/minecraft/world/level/block/state/BlockState;is(Ljava/lang/Object;)Z\", ordinal = 0"), mixin)
        assertTrue(mixin.contains("oldState.getBlock() instanceof $legacyOnRemove removal"), mixin)
        assertTrue(mixin.contains("removal.modporterOnRemove(oldState, this.level, pos, state, (flags & 64) != 0);"), mixin)
        assertTrue(mixin.contains("return original.call(oldState) && (this.level.isClientSide() || !(oldState.getBlock() instanceof $legacyOnRemove));"), mixin)
    }

    @Test fun `a child block's super removal reaches its project parent and the root takes the 1_21_1 default`() {
        val (source, api) = fixture()
        val base = put(source, "src/main/java/example/MachineBlock.java", """
            package example;
            abstract class MachineBlock extends net.minecraft.world.level.block.BaseEntityBlock {}
        """.trimIndent())
        val child = put(source, "src/main/java/example/PressBlock.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            class PressBlock extends MachineBlock {
                @Override
                public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {
                    if (state.is(newState.getBlock())) return;
                    super.onRemove(state, level, pos, newState, moving);
                }
            }
        """.trimIndent())
        val plain = put(source, "src/main/java/example/Stone.java", """
            package example;
            class Stone extends net.minecraft.world.level.block.Block {}
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(base.readText().contains("abstract class MachineBlock extends net.minecraft.world.level.block.BaseEntityBlock implements $legacyOnRemove"), base.readText())
        val output = child.readText()
        assertTrue(output.contains("class PressBlock extends MachineBlock {"), output)
        assertTrue(output.contains("public void modporterOnRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {"), output)
        assertTrue(output.contains("if (state.is(newState.getBlock())) return;"), output)
        assertTrue(output.contains("        super.modporterOnRemove(state, level, pos, newState, moving);"), output)
        // A block without a block entity and without an override is unaffected by either version's removal.
        assertEquals("package example;\nclass Stone extends net.minecraft.world.level.block.Block {}", plain.readText())
        assertTrue(removalMixin(source).exists())
    }

    @Test fun `an entity block without an override keeps the 1_21_1 removal and drops no contents`() {
        val (source, api) = fixture()
        val block = put(source, "src/main/java/example/Fridge.java", """
            package example;
            class Fridge extends net.minecraft.world.level.block.BaseEntityBlock {
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(block.readText().contains("class Fridge extends net.minecraft.world.level.block.BaseEntityBlock implements $legacyOnRemove {"), block.readText())
        assertTrue(removalMixin(source).exists())
        val removal = source.resolve("src/main/java/com/modporter/generated/example/v2612/block/LegacyOnRemove.java").readText()
        assertFalse(removal.contains("dropContents"), removal)
    }

    @Test fun `a library test mod's entity block takes the removal interface and mixin of that test mod`() {
        val (_, api) = fixture()
        // A library: its main source set declares no mod; its test source set is the test mod `testmod`.
        val library = temp.resolve("library").createDirectories()
        put(library, "settings.gradle", "rootProject.name = 'Registrate'\n")
        put(library, "src/main/java/lib/Api.java", "package lib;\npublic class Api {}")
        put(library, "src/test/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"testmod\"\n")
        val block = put(library, "src/test/java/lib/test/TestMod.java", """
            package lib.test;
            public class TestMod {
                private class TestBlock extends net.minecraft.world.level.block.Block implements net.minecraft.world.level.block.EntityBlock {}
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(library.resolve("src/main/java"), config))
        solver.add(JavaParserTypeSolver(library.resolve("src/test/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(library)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val removal = "com.modporter.generated.testmod.v2612.block.LegacyOnRemove"
        assertTrue(block.readText().contains("implements net.minecraft.world.level.block.EntityBlock, $removal"), block.readText())
        assertTrue(library.resolve("src/test/java/com/modporter/generated/testmod/v2612/block/LegacyOnRemove.java").exists())
        val mixin = library.resolve("src/test/java/com/modporter/generated/testmod/v2612/mixin/LegacyBlockRemovalMixin.java").readText()
        assertTrue(mixin.contains("package com.modporter.generated.testmod.v2612.mixin;"), mixin)
        assertTrue(mixin.contains("oldState.getBlock() instanceof $removal removal"), mixin)
        // Nothing of the test mod's removal lands in the library's own main source set.
        assertFalse(library.resolve("src/main/java/com/modporter").exists())
    }

    @Test fun `a project without observable block removal gets no removal mixin`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Stone.java", """
            package example;
            class Stone extends net.minecraft.world.level.block.Block {}
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(removalMixin(source).exists())
        assertFalse(source.resolve("src/main/java/com/modporter/generated/example/v2612/block/LegacyOnRemove.java").exists())
    }

    @Test fun `a block under a vanilla ancestor with its own 1_21_1 onRemove aborts every Java edit`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/level/block/ComposterBlock.java", """
            package net.minecraft.world.level.block;
            import net.minecraft.core.BlockPos; import net.minecraft.world.level.Level; import net.minecraft.world.level.block.state.BlockState;
            public class ComposterBlock extends Block {
                protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {} }
        """.trimIndent())
        val block = put(source, "src/main/java/example/BarrelBin.java", """
            package example;
            class BarrelBin extends net.minecraft.world.level.block.ComposterBlock {}
        """.trimIndent())
        val other = put(source, "src/main/java/example/Fridge.java", """
            package example;
            class Fridge extends net.minecraft.world.level.block.BaseEntityBlock {}
        """.trimIndent())
        val before = block.readText() to other.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "BarrelBin extends net.minecraft.world.level.block.ComposterBlock, whose 1.21.1 onRemove logic has no exact 26.1.2 transport" in it },
            result.errors.joinToString())
        assertEquals(before, block.readText() to other.readText())
        assertFalse(removalMixin(source).exists())
    }

    @Test fun `HopperBlock and LeverBlock onRemove and live Level updateShape transport cleanly`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/level/block/HopperBlock.java", """
            package net.minecraft.world.level.block;
            import net.minecraft.core.BlockPos; import net.minecraft.world.level.Level; import net.minecraft.world.level.block.state.BlockState;
            public class HopperBlock extends BaseEntityBlock {
                protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {} }
        """.trimIndent())
        put(api, "net/minecraft/world/level/block/LeverBlock.java", """
            package net.minecraft.world.level.block;
            import net.minecraft.core.BlockPos; import net.minecraft.world.level.Level; import net.minecraft.world.level.block.state.BlockState;
            public class LeverBlock extends Block {
                protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {} }
        """.trimIndent())
        put(api, "net/minecraft/core/Direction.java", "package net.minecraft.core; public enum Direction { NORTH }")
        put(api, "net/minecraft/world/level/LevelAccessor.java", "package net.minecraft.world.level; public interface LevelAccessor {}")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level implements LevelAccessor { public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) { return null; } }")
        put(source, "src/main/java/example/CustomHopper.java", """
            package example;
            class CustomHopper extends net.minecraft.world.level.block.HopperBlock {}
        """.trimIndent())
        put(source, "src/main/java/example/CustomLever.java", """
            package example;
            class CustomLever extends net.minecraft.world.level.block.LeverBlock {}
        """.trimIndent())
        val framed = put(source, "src/main/java/example/Framed.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            public class Framed extends Block {
                public BlockState updateShape(BlockState state, Direction dir, BlockState neighbour, LevelAccessor level, BlockPos pos, BlockPos neighbourPos) {
                    return state;
                }
                public void neighborChanged(BlockState state, Level level, BlockPos pos, Block block, BlockPos pos2, boolean moving) {
                    this.updateShape(state, Direction.NORTH, level.getBlockState(pos2), level, pos, pos2);
                }
                public void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean moving) {
                    this.updateShape(state, Direction.NORTH, oldState, level, pos, pos);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = framed.readText()
        assertContains(out, "LegacyBlockShapeUpdates.updateShape(this::updateShape, state, Direction.NORTH, level.getBlockState(pos2), level, pos, pos2);")
        assertContains(out, "LegacyBlockShapeUpdates.updateShape(this::updateShape, state, Direction.NORTH, oldState, level, pos, pos);")
    }

    /** Vanilla ancestors with a proven transport, each declaring its 1.21.1 onRemove. */
    private fun vanillaAncestors(api: Path) {
        fun ancestor(name: String, parent: String, members: String = "") = put(api, "net/minecraft/world/level/block/$name.java", """
            package net.minecraft.world.level.block;
            import net.minecraft.core.BlockPos; import net.minecraft.world.level.Level; import net.minecraft.world.level.block.state.BlockState;
            public abstract class $name extends $parent {
                protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {}
                $members }
        """.trimIndent())
        ancestor("ChestBlock", "BaseEntityBlock")
        ancestor("AbstractFurnaceBlock", "BaseEntityBlock")
        ancestor("LecternBlock", "BaseEntityBlock")
        ancestor("DiodeBlock", "Block", "protected void updateNeighborsInFront(Level level, BlockPos pos, BlockState state) {}")
        ancestor("BaseRailBlock", "Block", "public boolean isStraight() { return false; }")
        ancestor("ButtonBlock", "Block")
        ancestor("BasePressurePlateBlock", "Block", "protected int getSignalForState(BlockState s) { return 0; } protected void updateNeighbours(Level l, BlockPos p) {}")
    }

    private val removalParameters = "(net.minecraft.world.level.block.state.BlockState state, net.minecraft.world.level.Level level, " +
        "net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState newState, boolean movedByPiston)"

    @Test fun `a block under a vanilla chest takes the transported 1_21_1 chest removal and drops the 26_1_2 neighbour hook`() {
        val (source, api) = fixture()
        vanillaAncestors(api)
        val block = put(source, "src/main/java/example/Crate.java", """
            package example;
            class Crate extends net.minecraft.world.level.block.ChestBlock {}
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = block.readText()
        assertTrue(output.contains("class Crate extends net.minecraft.world.level.block.ChestBlock implements $legacyOnRemove"), output)
        val transported = output.substringAfter("private void modporterVanillaOnRemove$removalParameters {")
        assertTrue(output.contains("private void modporterVanillaOnRemove$removalParameters {"), output)
        // 1.21.1 ChestBlock#onRemove: Containers#dropContentsOnDestroy inlined, then the BlockBehaviour super removal.
        val lines = transported.lines().map { it.trim() }.filter { it.isNotEmpty() }
        assertEquals(listOf(
            "if (!state.is(newState.getBlock())) {",
            "net.minecraft.world.level.block.entity.BlockEntity blockEntity = level.getBlockEntity(pos);",
            "if (blockEntity instanceof net.minecraft.world.Container) {",
            "net.minecraft.world.Containers.dropContents(level, pos, (net.minecraft.world.Container) blockEntity);",
            "level.updateNeighbourForOutputSignal(pos, state.getBlock());",
            "}", "}",
            "$legacyOnRemove.super.modporterOnRemove(state, level, pos, newState, movedByPiston);",
            "}"), lines.take(9), output)
        assertTrue(Regex("""@Override\s+protected void affectNeighborsAfterRemoval\(net\.minecraft\.world\.level\.block\.state\.BlockState state, """ +
            """net\.minecraft\.server\.level\.ServerLevel level, net\.minecraft\.core\.BlockPos pos, boolean movedByPiston\) \{\s+}""").containsMatchIn(output), output)
        assertTrue(output.contains("public void modporterOnRemove$removalParameters {"), output)
        assertTrue(output.contains("this.modporterVanillaOnRemove(state, level, pos, newState, movedByPiston);"), output)
        assertTrue(removalMixin(source).exists())
    }

    @Test fun `a project removal override under a vanilla lectern reaches the transported lectern removal through its super call`() {
        val (source, api) = fixture()
        vanillaAncestors(api)
        val block = put(source, "src/main/java/example/ControllerLectern.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            class ControllerLectern extends net.minecraft.world.level.block.LecternBlock {
                @Override
                public void onRemove(BlockState state, Level world, BlockPos pos, BlockState newState, boolean isMoving) {
                    if (!state.is(newState.getBlock())) {
                        super.onRemove(state, world, pos, newState, isMoving);
                    }
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = block.readText()
        assertTrue(output.contains("public void modporterOnRemove(BlockState state, Level world, BlockPos pos, BlockState newState, boolean isMoving) {"), output)
        assertTrue(output.contains("this.modporterVanillaOnRemove(state, world, pos, newState, isMoving);"), output)
        // The project override is the removal entry; no second one is generated.
        assertEquals(1, Regex("""public void modporterOnRemove\(""").findAll(output).count(), output)
        // 1.21.1 LecternBlock#onRemove with its private popBook inlined.
        for (line in listOf("if (state.getValue(net.minecraft.world.level.block.LecternBlock.HAS_BOOK)) {",
            "net.minecraft.world.item.ItemStack book = lectern.getBook().copy();",
            "entity.setDefaultPickUpDelay();", "level.addFreshEntity(entity);", "lectern.clearContent();",
            "$legacyOnRemove.super.modporterOnRemove(state, level, pos, newState, movedByPiston);",
            "if (state.getValue(net.minecraft.world.level.block.LecternBlock.POWERED)) {", "level.updateNeighborsAt(pos.below(), this);")) {
            assertTrue(output.contains(line), "$line\n$output")
        }
        assertTrue(output.indexOf("lectern.clearContent();") < output.indexOf("$legacyOnRemove.super.modporterOnRemove(") &&
            output.indexOf("$legacyOnRemove.super.modporterOnRemove(") < output.indexOf("level.updateNeighborsAt(pos.below(), this);"), output)
    }

    @Test fun `buttons and plates notify once at removal with the original power, support and virtual hooks`() {
        val (source, api) = fixture()
        vanillaAncestors(api)
        val button = put(source, "src/main/java/example/Key.java", """
            package example;
            class Key extends net.minecraft.world.level.block.ButtonBlock {}
        """.trimIndent())
        val plate = put(source, "src/main/java/example/Pad.java", """
            package example;
            class Pad extends net.minecraft.world.level.block.BasePressurePlateBlock {
                @Override protected int getSignalForState(net.minecraft.world.level.block.state.BlockState state) { return 7; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val key = button.readText()
        val pad = plate.readText()
        for (text in listOf(key, pad)) {
            assertTrue("if (movedByPiston || state.is(newState.getBlock()))" in text, text)
            assertTrue("protected void affectNeighborsAfterRemoval(" in text, text)
            assertEquals(1, Regex(Regex.escape("$legacyOnRemove.super.modporterOnRemove(")).findAll(text).count(), text)
        }
        assertTrue("ButtonBlock.POWERED" in key && "FaceAttachedHorizontalDirectionalBlock.getConnectedDirection(state).getOpposite()" in key, key)
        val here = key.indexOf("level.updateNeighborsAt(pos, this)")
        val adjacent = key.indexOf("level.updateNeighborsAt(pos.relative(support), this)")
        assertTrue(here >= 0 && adjacent > here && adjacent < key.indexOf("$legacyOnRemove.super.modporterOnRemove("), key)
        assertTrue("this.getSignalForState(state) > 0" in pad && "return 7;" in pad, pad)
        assertTrue(pad.indexOf("this.updateNeighbours(level, pos)") in 0 until pad.indexOf("$legacyOnRemove.super.modporterOnRemove("), pad)
    }

    @Test fun `diode, rail and furnace ancestors take their transported 1_21_1 removal bodies`() {
        val (source, api) = fixture()
        vanillaAncestors(api)
        val diode = put(source, "src/main/java/example/Latch.java", """
            package example;
            abstract class Latch extends net.minecraft.world.level.block.DiodeBlock {}
        """.trimIndent())
        val rail = put(source, "src/main/java/example/Track.java", """
            package example;
            class Track extends net.minecraft.world.level.block.BaseRailBlock {}
        """.trimIndent())
        val furnace = put(source, "src/main/java/example/Altar.java", """
            package example;
            class Altar extends net.minecraft.world.level.block.AbstractFurnaceBlock {}
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val diodeOutput = diode.readText()
        assertTrue(diodeOutput.contains("if (!movedByPiston && !state.is(newState.getBlock())) {"), diodeOutput)
        assertTrue(diodeOutput.indexOf("$legacyOnRemove.super.modporterOnRemove(") < diodeOutput.indexOf("this.updateNeighborsInFront(level, pos, state);"), diodeOutput)
        val railOutput = rail.readText()
        for (line in listOf("if (!movedByPiston) {",
            "if (this.getRailDirection(state, level, pos, (net.minecraft.world.entity.vehicle.minecart.AbstractMinecart) null).isSlope()) {",
            "level.updateNeighborsAt(pos.above(), this);", "if (this.isStraight()) {", "level.updateNeighborsAt(pos, this);",
            "level.updateNeighborsAt(pos.below(), this);")) assertTrue(railOutput.contains(line), "$line\n$railOutput")
        val furnaceOutput = furnace.readText()
        for (line in listOf("if (blockEntity instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) {",
            "if (level instanceof net.minecraft.server.level.ServerLevel) {",
            "net.minecraft.world.Containers.dropContents(level, pos, (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) blockEntity);",
            "level.updateNeighbourForOutputSignal(pos, this);", "} else {")) assertTrue(furnaceOutput.contains(line), "$line\n$furnaceOutput")
        assertEquals(2, Regex(Regex.escape("$legacyOnRemove.super.modporterOnRemove(")).findAll(furnaceOutput).count(), furnaceOutput)
        for (output in listOf(diodeOutput, railOutput, furnaceOutput)) {
            assertTrue(output.contains("protected void affectNeighborsAfterRemoval("), output)
            assertTrue(output.contains("implements $legacyOnRemove"), output)
        }
    }

    @Test fun `a project block overriding a getter the transported rail removal reads aborts every Java edit`() {
        val (source, api) = fixture()
        vanillaAncestors(api)
        val block = put(source, "src/main/java/example/Track.java", """
            package example;
            class Track extends net.minecraft.world.level.block.BaseRailBlock {
                @Override public boolean isStraight() { return true; }
            }
        """.trimIndent())
        val before = block.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "Track overrides isStraight()" in it }, result.errors.joinToString())
        assertEquals(before, block.readText())
    }

    @Test fun `a block under a vanilla ancestor that still affects neighbours after removal aborts every Java edit`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/level/block/LeverBlock.java", "package net.minecraft.world.level.block; public class LeverBlock extends Block {}")
        val block = put(source, "src/main/java/example/Switch.java", """
            package example;
            class Switch extends net.minecraft.world.level.block.LeverBlock implements net.minecraft.world.level.block.EntityBlock {}
        """.trimIndent())
        val before = block.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "whose 26.1.2 affectNeighborsAfterRemoval has no 1.21.1 counterpart" in it }, result.errors.joinToString())
        assertEquals(before, block.readText())
    }

    @Test fun `a removal call outside the chunk's state change aborts every Java edit`() {
        val (source, api) = fixture()
        val block = put(source, "src/main/java/example/Shaft.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            class Shaft extends net.minecraft.world.level.block.BaseEntityBlock {
                void clear(BlockState state, Level level, BlockPos pos, BlockState air) {
                    state.onRemove(level, pos, air, false);
                }
            }
        """.trimIndent())
        val before = block.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "Block removal is called outside LevelChunk#setBlockState" in it }, result.errors.joinToString())
        assertEquals(before, block.readText())
    }

    @Test fun `the level's POI block-state hook keeps overriding under its 26_1_2 name`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Scratch.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            abstract class Scratch extends Level {
                @Override
                public void onBlockStateChange(BlockPos pos, BlockState oldState, BlockState newState) {}
                void notify(Level level, BlockPos pos, BlockState a, BlockState b) { level.onBlockStateChange(pos, a, b); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        // Same two 26.1.2 callers (Level#markAndNotifyBlock, WorldGenRegion#setBlock) and arguments as 1.21.1's hook.
        assertTrue(output.contains("public void updatePOIOnBlockStateChange(BlockPos pos, BlockState oldState, BlockState newState) {}"), output)
        assertTrue(output.contains("level.updatePOIOnBlockStateChange(pos, a, b);"), output)
    }

    @Test fun `an anonymous block overriding onRemove aborts every Java edit`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Blocks.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.state.BlockState;
            class Blocks {
                static final net.minecraft.world.level.block.Block GATE = new net.minecraft.world.level.block.Block() {
                    @Override
                    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean moving) {}
                };
            }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "Anonymous block" in it && "cannot carry the 1.21.1 removal contract" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }

    @Test fun `shape updates read the level and schedule ticks through the tick access`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Plant.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            class Plant extends Block {
                @Override
                public BlockState updateShape(BlockState state, Direction facing, BlockState neighbour, LevelAccessor world, BlockPos pos, BlockPos neighbourPos) {
                    if (!state.canSurvive(world, pos) && !world.getBlockTicks().hasScheduledTick(pos, this))
                        world.scheduleTick(pos, this, 1);
                    return super.updateShape(transformed(state), facing, neighbour, world, pos, neighbourPos);
                }
                private BlockState transformed(BlockState state) { return state; }
                @Override
                public boolean propagatesSkylightDown(BlockState state, net.minecraft.world.level.BlockGetter level, BlockPos pos) {
                    return true;
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("public BlockState updateShape(BlockState state, net.minecraft.world.level.LevelReader world, net.minecraft.world.level.ScheduledTickAccess scheduledTicks, BlockPos pos, Direction facing, BlockPos neighbourPos, BlockState neighbour, net.minecraft.util.RandomSource random)"), output)
        assertTrue(output.contains("scheduledTicks.scheduleTick(pos, this, 1);"), output)
        assertTrue(output.contains("!scheduledTicks.getBlockTicks().hasScheduledTick(pos, this)"), output)
        assertTrue(output.contains("super.updateShape(transformed(state), world, scheduledTicks, pos, facing, neighbourPos, neighbour, random)"), output)
        assertTrue(output.contains("public boolean propagatesSkylightDown(BlockState state) {"), output)
    }

    @Test fun `an explicit block state update keeps evaluation order and takes its world context`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Wand.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.state.BlockState;
            class Wand {
                BlockState shape(BlockState state, Direction direction, LevelAccessor world, BlockPos pos, BlockPos neighbour) {
                    return state.updateShape(direction, world.getBlockState(neighbour), world, pos, neighbour);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("LegacyBlockShapeUpdates.updateShape(state, direction, world.getBlockState(neighbour), world, pos, neighbour)"), file.readText())
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/block/LegacyBlockShapeUpdates.java").readText()
        assertTrue(helper.contains("state.updateShape(level, level, pos, direction, neighbourPos, neighbour, level.getRandom())"), helper)
    }

    @Test fun `context shape updates dispatch on the invoking block and keep the two level reads`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/item/context/UseOnContext.java", """
            package net.minecraft.world.item.context;
            public class UseOnContext { public net.minecraft.world.level.Level getLevel() { return null; } }
        """.trimIndent())
        put(api, "net/minecraft/world/item/context/BlockPlaceContext.java", """
            package net.minecraft.world.item.context;
            public class BlockPlaceContext extends UseOnContext {}
        """.trimIndent())
        val file = put(source, "src/main/java/example/Placement.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.world.item.context.BlockPlaceContext;
            import net.minecraft.world.item.context.UseOnContext;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            class Placement extends Block {
                BlockState getStateForPlacement(BlockPlaceContext context) {
                    BlockPos pos = new BlockPos();
                    BlockPos neighbour = pos.below();
                    BlockState state = new BlockState();
                    return updateShape(state, Direction.DOWN, context.getLevel().getBlockState(neighbour), context.getLevel(), pos, neighbour);
                }
                BlockState updateAfterWrenched(BlockState newState, UseOnContext context) {
                    BlockPos pos = new BlockPos();
                    BlockPos neighbour = pos.below();
                    return updateShape(newState, Direction.UP, context.getLevel().getBlockState(neighbour), context.getLevel(), pos, neighbour);
                }
                @Override protected BlockState updateShape(BlockState state, Direction direction, BlockState neighbour,
                        LevelAccessor level, BlockPos pos, BlockPos neighbourPos) { return neighbour; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertContains(file.readText(), "LegacyBlockShapeUpdates.updateShape(this::updateShape, state, Direction.DOWN, " +
            "context.getLevel().getBlockState(neighbour), context.getLevel(), pos, neighbour)")
        assertContains(file.readText(), "LegacyBlockShapeUpdates.updateShape(this::updateShape, newState, Direction.UP, " +
            "context.getLevel().getBlockState(neighbour), context.getLevel(), pos, neighbour)")
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/block/LegacyBlockShapeUpdates.java").readText()
        assertContains(helper, "update.update(state, level, level, pos, direction, neighbourPos, neighbour, level.getRandom())")
    }

    @Test fun `a renamed type inside a wildcard bound is printed with its owning type`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Shoot.java", """
            package example;
            import net.minecraft.world.level.block.BushBlock;
            abstract class Shoot extends BushBlock {
                @Override
                protected com.mojang.serialization.MapCodec<? extends net.minecraft.world.level.block.BushBlock> codec() { return null; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("abstract class Shoot extends VegetationBlock"), output)
        assertTrue(output.contains("protected com.mojang.serialization.MapCodec<? extends net.minecraft.world.level.block.VegetationBlock> codec()"), output)
    }

    @Test fun `private shape helpers take the reader and only the scheduler receives tick access`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Multi.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            class Multi extends Block {
                @Override
                public BlockState updateShape(BlockState state, Direction facing, BlockState neighbour, LevelAccessor world, BlockPos pos, BlockPos neighbourPos) {
                    if (indices(state, facing, world) > 0) {
                        queue(world, pos);
                        return state;
                    }
                    return below(world, pos);
                }
                private int indices(BlockState state, Direction direction, LevelAccessor unused) { return 1; }
                private BlockState below(LevelAccessor level, BlockPos pos) { return level.getBlockState(pos.below()); }
                private void queue(LevelAccessor level, BlockPos pos) {
                    if (!level.getBlockTicks().hasScheduledTick(pos, this)) level.scheduleTick(pos, this, 1);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("private int indices(BlockState state, Direction direction, net.minecraft.world.level.LevelReader unused)"), output)
        assertTrue(output.contains("private BlockState below(net.minecraft.world.level.LevelReader level, BlockPos pos)"), output)
        assertTrue(output.contains("queue(world, scheduledTicks, pos);"), output)
        assertTrue(output.contains("!modporterShapeTicks.getBlockTicks().hasScheduledTick(pos, this)"), output)
        assertTrue(output.contains("modporterShapeTicks.scheduleTick(pos, this, 1);"), output)
    }

    @Test fun `a writable shape helper receives the original paired world without widening its signature`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Writable.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            class Writable extends Block {
                @Override public BlockState updateShape(BlockState state, Direction side, BlockState neighbour,
                        LevelAccessor world, BlockPos pos, BlockPos neighbourPos) {
                    if (side == Direction.DOWN) replaceBelow(world, pos, state);
                    return state;
                }
                protected void replaceBelow(LevelAccessor world, BlockPos pos, BlockState state) {
                    world.setBlock(pos.below(), state, 3);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val support = "com.modporter.generated.example.v2612.block.LegacyBlockShapeUpdates"
        assertContains(output, "if (side == Direction.DOWN) replaceBelow($support.writableLevel(world, scheduledTicks), pos, state);")
        assertContains(output, "protected void replaceBelow(LevelAccessor world, BlockPos pos, BlockState state)")
        val generated = source.resolve("src/main/java/${support.replace('.', '/')}.java").readText()
        assertContains(generated, "reader instanceof LevelAccessor level && ticks == level")
        assertContains(generated, "throw new IllegalArgumentException(")
    }

    @Test fun `public shape helpers preserve the legacy override and use split ticker or reader contexts`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Contact.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            class Contact extends Block {
                BlockState seen;
                @Override public BlockState updateShape(BlockState state, Direction face, BlockState neighbor,
                        LevelAccessor world, BlockPos pos, BlockPos neighborPos) {
                    schedule(world, pos);
                    inspect(state, world, pos);
                    return state;
                }
                public void schedule(LevelAccessor world, BlockPos pos) {
                    // Keep the duplicate tick check.
                    if (!world.getBlockTicks().hasScheduledTick(pos, this)) world.scheduleTick(pos, this, 1);
                }
                public void inspect(BlockState state, LevelAccessor world, BlockPos pos) {
                    withLookup(() -> seen = world.getBlockState(pos));
                }
                public void updateOrdinarily(LevelAccessor world, BlockPos pos) { schedule(world, pos); }
                private void withLookup(Runnable action) { action.run(); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertContains(output, "modporterScheduleForShape(world, scheduledTicks, pos);")
        assertContains(output, "modporterInspectForShape(state, world, true, pos);")
        assertContains(output, "this.modporterScheduleForShape(null, world, pos);")
        assertContains(output, "this.modporterInspectForShape(state, world, false, pos);")
        assertContains(output, "modporterOriginalLevel == world")
        assertContains(output, "this.schedule(modporterOriginalLevel, pos);")
        assertContains(output, "this.inspect(state, modporterOriginalLevel, pos);")
        assertContains(output, "withLookup(() -> seen = world.getBlockState(pos));")
        assertContains(output, "schedule(world, pos);")
        assertEquals(1, Regex("Keep the duplicate tick check").findAll(output).count())
    }

    @Test fun `legacy shape writes use the checked level and keep their drop and update flags`() {
        val (source, api) = fixture()
        val accessor = api.resolve("net/minecraft/world/level/LevelAccessor.java")
        accessor.writeText(accessor.readText().replace("extends LevelReader", "extends LevelReader, LevelWriter")
            .replace("default boolean setBlock(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, int flags) { return true; }", ""))
        put(api, "net/minecraft/world/level/LevelWriter.java", """
            package net.minecraft.world.level;
            public interface LevelWriter {
                default boolean destroyBlock(net.minecraft.core.BlockPos pos, boolean drops) { return true; }
                default boolean setBlock(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, int flags) { return true; }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Plant.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            class Plant extends Block {
                @Override public BlockState updateShape(BlockState state, Direction facing, BlockState neighbour, LevelAccessor world, BlockPos pos, BlockPos neighbourPos) {
                    if (facing == Direction.DOWN) world.destroyBlock(pos, true);
                    else world.setBlock(pos, state, 3);
                    return state;
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertContains(file.readText(), "LegacyBlockShapeUpdates.writableLevel(world, scheduledTicks).destroyBlock(pos, true)")
        assertContains(file.readText(), "LegacyBlockShapeUpdates.writableLevel(world, scheduledTicks).setBlock(pos, state, 3)")
    }

    @Test fun `shape update that writes the level aborts every Java edit`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Plant.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            class Plant extends Block {
                @Override
                public BlockState updateShape(BlockState state, Direction facing, BlockState neighbour, LevelAccessor world, BlockPos pos, BlockPos neighbourPos) {
                    world.setBlock(pos.below(), state, 3);
                    return state;
                }
            }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "level writer member" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
    }

    @Test fun `shape readers follow a cross-file static chain and keep its original signatures`() {
        val (source, api) = fixture()
        val helper = put(source, "src/main/java/example/Connections.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.state.BlockState;
            public class Connections {
                public static BlockState connection(BlockPos pos) { return null; }
                public static BlockState connection(LevelAccessor level, BlockPos pos) {
                    return below(level, pos);
                }
                private static BlockState below(LevelAccessor level, BlockPos pos) {
                    return level.getBlockState(pos.below());
                }
            }
        """.trimIndent())
        val block = put(source, "src/main/java/example/Rail.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            class Rail extends Block {
                @Override
                public BlockState updateShape(BlockState state, Direction facing, BlockState neighbour, LevelAccessor world, BlockPos pos, BlockPos neighbourPos) {
                    return Connections.connection(world, pos);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = helper.readText()
        assertTrue(output.contains("public static BlockState connection(net.minecraft.world.level.LevelReader level, BlockPos pos)"), output)
        assertTrue(output.contains("private static BlockState below(net.minecraft.world.level.LevelReader level, BlockPos pos)"), output)
        assertTrue(output.contains("public static BlockState connection(LevelAccessor level, BlockPos pos)"), output)
        assertTrue(output.contains("public static BlockState connection(BlockPos pos) { return null; }"), output)
        assertTrue(output.contains("return connection((net.minecraft.world.level.LevelReader) level, pos);"), output)
        assertTrue(block.readText().contains("return Connections.connection(world, pos);"), block.readText())
    }

    @Test fun `BlockItem setBlockEntityData and BlockEntity loadWithComponents route through LegacyValueIO`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/TileSync.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            class TileSync {
                void apply(ItemStack stack, BlockEntityType<?> type, BlockEntity be, CompoundTag tag, HolderLookup.Provider registries) {
                    BlockItem.setBlockEntityData(stack, type, tag);
                    be.loadWithComponents(tag, registries);
                }
            }
        """.trimIndent())
        val subFile = put(source, "src/main/java/example/SubReload.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.level.block.entity.BlockEntity;
            class SubBe extends BlockEntity {}
            class SubReload {
                void reload(SubBe sub, HolderLookup.Provider lookup) {
                    sub.loadWithComponents(null, lookup);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val io = "com.modporter.generated.example.v2612.storage.LegacyValueIO"
        val nbt = "com.modporter.generated.example.v2612.entity.LegacyEntityNbt"
        assertTrue(output.contains("$io.setBlockEntityData(stack, type, tag);"), output)
        assertTrue(output.contains("$nbt.loadWithComponents(be, tag, registries);"), output)
        assertTrue(subFile.readText().contains("$nbt.loadWithComponents(sub, null, lookup);"), subFile.readText())
    }

    @Test fun `dominating non-null local LevelReader supplies interaction result side and ambiguous or unproven locals refuse`() {
        val (source, api) = fixture()
        val wrapper = put(source, "src/main/java/example/CustomUseEvent.java", """
            package example;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.level.Level;
            interface CustomUseEvent {
                Level getLevel();
                void setCancellationResult(InteractionResult result);
            }
        """.trimIndent())
        val handler = put(source, "src/main/java/example/CustomHandler.java", """
            package example;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.level.Level;
            class CustomHandler {
                static void onUse(CustomUseEvent event, boolean flag) {
                    if (flag) {
                        Level world = event.getLevel();
                        if (!world.isClientSide) {
                            event.setCancellationResult(InteractionResult.SUCCESS);
                        }
                        event.setCancellationResult(InteractionResult.SUCCESS);
                    }
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = handler.readText()
        assertContains(output, "event.setCancellationResult(InteractionResult.SUCCESS_SERVER);")
        assertContains(output, "event.setCancellationResult((world.isClientSide() ? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER));")

        // Negative cases: two dominating levels, reassigned local, and unverified nullable local must refuse atomically.
        val refusals = listOf(
            "ambiguous" to """
                package example;
                import net.minecraft.world.InteractionResult;
                import net.minecraft.world.level.Level;
                class BadHandler {
                    static void onUse(CustomUseEvent a, CustomUseEvent b) {
                        Level w1 = a.getLevel();
                        Level w2 = b.getLevel();
                        if (w1.isClientSide && w2.isClientSide) a.setCancellationResult(InteractionResult.SUCCESS);
                    }
                }
            """.trimIndent(),
            "reassigned" to """
                package example;
                import net.minecraft.world.InteractionResult;
                import net.minecraft.world.level.Level;
                class BadHandler {
                    static void onUse(CustomUseEvent a, CustomUseEvent b) {
                        Level w = a.getLevel();
                        if (w.isClientSide) w = b.getLevel();
                        a.setCancellationResult(InteractionResult.SUCCESS);
                    }
                }
            """.trimIndent(),
            "unproven-null" to """
                package example;
                import net.minecraft.world.InteractionResult;
                import net.minecraft.world.level.Level;
                class BadHandler {
                    static void onUse(CustomUseEvent a) {
                        Level w = a.getLevel();
                        a.setCancellationResult(InteractionResult.SUCCESS);
                    }
                }
            """.trimIndent()
        )
        for ((label, code) in refusals) {
            val (badSrc, badApi) = fixture()
            put(badSrc, "src/main/java/example/CustomUseEvent.java", wrapper.readText())
            val bad = put(badSrc, "src/main/java/example/BadHandler.java", code)
            val before = bad.readText()
            val badResult = pass(badSrc, badApi)
            assertTrue(badResult.errors.any { "interaction's level in scope" in it }, "$label: " + badResult.errors.joinToString())
            assertEquals(before, bad.readText(), label)
        }
    }
}
