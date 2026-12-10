package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612AccessTransformerPass
import com.modporter.rules.neoforge1211to2612.Neo2612AccessWidenings
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Server, command and chunk internals: teleports, command block sources, text JSON, chunk flags, neighbor updates and access. */
class Neo2612ServerCommandContractsTest {
    @TempDir lateinit var temp: Path
    private val mixins = Neo2612GeneratedMixins()
    private val widenings = Neo2612AccessWidenings()
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    private fun fixture(): Pair<Path, Path> = fixtureIn(temp)

    private fun fixtureIn(base: Path): Pair<Path, Path> {
        val source = base.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = base.resolve("api")
        mapOf(
            "com/google/gson/JsonElement.java" to "package com.google.gson; public abstract class JsonElement {}",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos { public BlockPos west() { return this; } public BlockPos east() { return this; } }",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 { public double x; }",
            "net/minecraft/network/chat/Component.java" to """
                package net.minecraft.network.chat;
                public interface Component {
                    class Serializer {
                        public static MutableComponent fromJson(com.google.gson.JsonElement json, net.minecraft.core.HolderLookup.Provider registries) { return null; }
                        public static MutableComponent fromJson(String json, net.minecraft.core.HolderLookup.Provider registries) { return null; }
                        public static MutableComponent fromJsonLenient(String json, net.minecraft.core.HolderLookup.Provider registries) { return null; }
                        public static String toJson(Component component, net.minecraft.core.HolderLookup.Provider registries) { return null; }
                    }
                    static MutableComponent literal(String text) { return null; }
                }
            """.trimIndent(),
            "net/minecraft/network/chat/MutableComponent.java" to "package net.minecraft.network.chat; public class MutableComponent implements Component {}",
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block { public static final int UPDATE_NEIGHBORS = 1; public static final int UPDATE_MOVE_BY_PISTON = 64; }",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                import net.minecraft.core.BlockPos;
                import net.minecraft.world.level.block.Block;
                import net.minecraft.world.level.block.state.BlockState;
                public class Level {
                    public final boolean isClientSide = false;
                    public void neighborChanged(BlockPos pos, Block block, BlockPos from) {}
                    public void neighborChanged(BlockState state, BlockPos pos, Block block, BlockPos from, boolean moved) {}
                    public void onBlockStateChange(BlockPos pos, BlockState from, BlockState to) {}
                    public net.minecraft.core.HolderLookup.Provider registryAccess() { return null; }
                }
            """.trimIndent(),
            "net/minecraft/server/level/ServerLevel.java" to """
                package net.minecraft.server.level;
                public class ServerLevel extends net.minecraft.world.level.Level {
                    @Override public void onBlockStateChange(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState from, net.minecraft.world.level.block.state.BlockState to) {}
                }
            """.trimIndent(),
            "net/minecraft/server/level/ServerPlayer.java" to """
                package net.minecraft.server.level;
                public class ServerPlayer {
                    public void teleportTo(ServerLevel level, double x, double y, double z, float yRot, float xRot) {}
                    public net.minecraft.world.level.Level level() { return null; }
                }
            """.trimIndent(),
            "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer { public boolean pollTask() { return false; } }",
            "net/minecraft/commands/CommandSource.java" to "package net.minecraft.commands; public interface CommandSource { void sendSystemMessage(net.minecraft.network.chat.Component message); }",
            "net/minecraft/commands/CommandSourceStack.java" to "package net.minecraft.commands; public class CommandSourceStack { public final CommandSource source = null; }",
            "net/minecraft/world/level/BaseCommandBlock.java" to """
                package net.minecraft.world.level;
                public abstract class BaseCommandBlock implements net.minecraft.commands.CommandSource {
                    public abstract net.minecraft.server.level.ServerLevel getLevel();
                    public abstract net.minecraft.world.phys.Vec3 getPosition();
                    @Override public void sendSystemMessage(net.minecraft.network.chat.Component message) {}
                    public net.minecraft.network.chat.Component getName() { return null; }
                }
            """.trimIndent(),
            "net/minecraft/world/level/ChunkPos.java" to "package net.minecraft.world.level; public class ChunkPos {}",
            "net/minecraft/world/level/LevelHeightAccessor.java" to "package net.minecraft.world.level; public interface LevelHeightAccessor {}",
            "net/minecraft/world/level/biome/Biome.java" to "package net.minecraft.world.level.biome; public class Biome {}",
            "net/minecraft/world/level/chunk/UpgradeData.java" to "package net.minecraft.world.level.chunk; public class UpgradeData {}",
            "net/minecraft/world/level/chunk/LevelChunkSection.java" to "package net.minecraft.world.level.chunk; public class LevelChunkSection {}",
            "net/minecraft/world/level/levelgen/blending/BlendingData.java" to "package net.minecraft.world.level.levelgen.blending; public class BlendingData {}",
            "net/minecraft/world/level/chunk/ChunkAccess.java" to """
                package net.minecraft.world.level.chunk;
                public abstract class ChunkAccess {
                    public ChunkAccess(net.minecraft.world.level.ChunkPos pos, UpgradeData upgrade, net.minecraft.world.level.LevelHeightAccessor height,
                        net.minecraft.core.Registry<net.minecraft.world.level.biome.Biome> biomes, long inhabited, LevelChunkSection[] sections,
                        net.minecraft.world.level.levelgen.blending.BlendingData blending) {}
                    public abstract net.minecraft.world.level.block.state.BlockState setBlockState(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, boolean moved);
                }
            """.trimIndent(),
            "net/minecraft/world/level/chunk/LevelChunk.java" to """
                package net.minecraft.world.level.chunk;
                public class LevelChunk extends ChunkAccess {
                    public LevelChunk() { super(null, null, null, null, 0L, null, null); }
                    @Override public net.minecraft.world.level.block.state.BlockState setBlockState(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, boolean moved) { return null; }
                }
            """.trimIndent(),
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity { public final net.minecraft.nbt.CompoundTag saveWithId(net.minecraft.core.HolderLookup.Provider registries) { return null; } }",
            "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag {}",
            "net/minecraft/world/InteractionHand.java" to "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }",
            "net/minecraft/world/InteractionResult.java" to "package net.minecraft.world; public enum InteractionResult { SUCCESS, PASS }",
            "net/minecraft/world/InteractionResultHolder.java" to "package net.minecraft.world; public class InteractionResultHolder<T> { public InteractionResult getResult() { return null; } }",
            "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player {}",
            "net/minecraft/world/item/Item.java" to """
                package net.minecraft.world.item;
                public class Item {
                    public net.minecraft.world.InteractionResultHolder<ItemStack> use(net.minecraft.world.level.Level level, net.minecraft.world.entity.player.Player player, net.minecraft.world.InteractionHand hand) { return null; }
                    public String getDescriptionId() { return null; }
                    public String getDescriptionId(ItemStack stack) { return getDescriptionId(); }
                    public net.minecraft.network.chat.Component getName(ItemStack stack) { return null; }
                }
            """.trimIndent(),
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public Item getItem() { return null; } public String getDescriptionId() { return null; } public boolean isEmpty() { return false; } }",
            "net/minecraft/world/item/PlayerHeadItem.java" to "package net.minecraft.world.item; public class PlayerHeadItem extends Item { @Override public net.minecraft.network.chat.Component getName(ItemStack stack) { return null; } }",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; }"
        ).forEach { (path, value) -> put(api, path, value) }
        return source to api
    }

    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins, widenings = widenings).apply(source)
    }

    private fun generated(source: Path, path: String) = source.resolve("src/main/java/com/modporter/generated/example/v2612/$path")

    @Test fun `a 1_21_1 player teleport runs the generated 1_21_1 body with its connection and dimension-change mixins`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Mover.java", """
            package example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;
            class Mover {
                void move(ServerPlayer player, ServerLevel level) {
                    player.teleportTo(level, 1.0, 2.0, 3.0, 4.0F, 5.0F);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("com.modporter.generated.example.v2612.server.LegacyServerPlayers.teleportTo(player, level, 1.0, 2.0, 3.0, 4.0F, 5.0F);"), output)
        val helper = generated(source, "server/LegacyServerPlayers.java").readText()
        assertTrue(helper.contains("player.setCamera(player);") && helper.contains("connection.teleport(x, y, z, yRot, xRot)"), helper)
        assertEquals(listOf("LegacyTeleportConnectionMixin", "LegacyTeleportPlayerMixin"), mixins.registered(source).map { it.name })
        val connection = generated(source, "mixin/LegacyTeleportConnectionMixin.java").readText()
        assertTrue(connection.contains("package com.modporter.generated.example.v2612.mixin;"), connection)
        assertTrue(connection.contains("com.modporter.generated.example.v2612.server.LegacyServerPlayers.consumeConnectionTeleport("), connection)
        assertTrue(connection.contains("this.player.absSnapTo(x, y, z, yRot, xRot);"), connection)
        val player = generated(source, "mixin/LegacyTeleportPlayerMixin.java").readText()
        assertFalse(player.contains("@SERVER@"), player)
        assertTrue(player.contains("teleportSpectators") && player.contains("stopUsingItem") && player.contains("removeVehicle"), player)
    }

    @Test fun `a project override of the removed teleport fails closed and changes nothing`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Custom.java", """
            package example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;
            class Custom extends ServerPlayer {
                @Override
                public void teleportTo(ServerLevel level, double x, double y, double z, float yRot, float xRot) {}
            }
        """.trimIndent())
        val before = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "override of the removed ServerPlayer#teleportTo" in it }, result.errors.joinToString())
        assertEquals(before, file.readText())
        assertTrue(mixins.registered(source).isEmpty())
    }

    private val sender = """
        package example;
        import net.minecraft.commands.CommandSourceStack;
        import net.minecraft.network.chat.Component;
        import net.minecraft.world.level.BaseCommandBlock;
        class Sender {
            private final BaseCommandBlock sender;
            Sender(BaseCommandBlock sender) { this.sender = sender; }
            static Sender adapt(CommandSourceStack stack) {
                if (stack.source instanceof BaseCommandBlock commandBlock) {
                    return new Sender(commandBlock);
                }
                return null;
            }
            void print(com.google.gson.JsonElement json) {
                Object level = sender.getLevel();
                Object position = sender.getPosition();
                this.sender.sendSystemMessage(Component.Serializer.fromJson(json, sender.getLevel().registryAccess()));
            }
        }
    """.trimIndent()

    @Test fun `command block members, source tests and component json reads go through the generated transports`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Sender.java", sender)
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val blocks = "com.modporter.generated.example.v2612.commands.LegacyCommandBlocks"
        assertTrue(output.contains("if ($blocks.of(stack.source) instanceof BaseCommandBlock commandBlock) {"), output)
        assertTrue(output.contains("Object level = $blocks.getLevel(sender);"), output)
        assertTrue(output.contains("Object position = $blocks.getPosition(sender);"), output)
        assertTrue(output.contains("$blocks.sendSystemMessage(this.sender, com.modporter.generated.example.v2612.network.chat.LegacyComponentJson.fromJson(json, $blocks.getLevel(sender).registryAccess()));"), output)
        listOf("commands/LegacyCommandBlocks.java", "commands/LegacyCommandBlockSource.java", "commands/LegacyCommandBlockOwner.java",
            "network/chat/LegacyComponentJson.java").forEach { assertTrue(generated(source, it).exists(), it) }
        val json = generated(source, "network/chat/LegacyComponentJson.java").readText()
        assertTrue(json.contains("STRUCTURED_TEXT_COMPONENT_VERSION = 4290") && json.contains("References.TEXT_COMPONENT"), json)
        assertEquals(setOf("LegacyCommandBlockSourceMixin", "LegacyCommandBlockEntityOwnerMixin", "LegacyMinecartCommandBlockOwnerMixin"),
            mixins.registered(source).map { it.name }.toSet())
        val wrap = generated(source, "mixin/LegacyCommandBlockSourceMixin.java").readText()
        assertTrue(wrap.contains("implements com.modporter.generated.example.v2612.commands.LegacyCommandBlockOwner"), wrap)
        assertTrue(wrap.contains("new com.modporter.generated.example.v2612.commands.LegacyCommandBlockSource(source, (BaseCommandBlock) (Object) this)"), wrap)
    }

    @Test fun `any other command source test against a command block, and a project command block, fail closed`() {
        val (source, api) = fixture()
        val cast = put(source, "src/main/java/example/Cast.java", """
            package example;
            import net.minecraft.commands.CommandSource;
            import net.minecraft.world.level.BaseCommandBlock;
            class Cast {
                BaseCommandBlock block(CommandSource source) { return (BaseCommandBlock) source; }
            }
        """.trimIndent())
        val before = cast.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "cast to a command block needs source dataflow" in it }, result.errors.joinToString())
        assertEquals(before, cast.readText())

        cast.deleteExisting()
        put(source, "src/main/java/example/Own.java", """
            package example;
            abstract class Own extends net.minecraft.world.level.BaseCommandBlock {}
        """.trimIndent())
        val own = pass(source, api)
        assertTrue(own.errors.any { "project BaseCommandBlock subclass" in it }, own.errors.joinToString())
    }

    @Test fun `level chunk placement flags keep the 1_21_1 removal, and a mixin constructor follows the 26_1_2 superclass constructor`() {
        val (source, api) = fixture()
        val access = put(source, "src/main/java/example/Access.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.chunk.LevelChunk;
            class Access {
                void set(LevelChunk chunk, BlockPos pos, BlockState state) {
                    chunk.setBlockState(pos, state, false);
                    chunk.setBlockState(pos, state, true);
                }
            }
        """.trimIndent())
        val hook = put(source, "src/main/java/example/Hook.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Registry;
            import net.minecraft.world.level.ChunkPos;
            import net.minecraft.world.level.LevelHeightAccessor;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.chunk.ChunkAccess;
            import net.minecraft.world.level.chunk.LevelChunk;
            import net.minecraft.world.level.chunk.LevelChunkSection;
            import net.minecraft.world.level.chunk.UpgradeData;
            import net.minecraft.world.level.levelgen.blending.BlendingData;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(LevelChunk.class)
            abstract class Hook extends ChunkAccess {
                private boolean shouldUpdate = true;

                public Hook(ChunkPos chunkPos, UpgradeData upgradeData, LevelHeightAccessor heightAccessor, Registry<Biome> registry, long l, LevelChunkSection[] sections, BlendingData blendingData) {
                    super(chunkPos, upgradeData, heightAccessor, registry, l, sections, blendingData);
                }

                public BlockState setBlockState(BlockPos pos, BlockState state, boolean moved, boolean update) {
                    return setBlockState(pos, state, moved);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = access.readText()
        assertTrue(output.contains("chunk.setBlockState(pos, state, net.minecraft.world.level.block.Block.UPDATE_NEIGHBORS);"), output)
        assertTrue(output.contains("chunk.setBlockState(pos, state, net.minecraft.world.level.block.Block.UPDATE_NEIGHBORS | net.minecraft.world.level.block.Block.UPDATE_MOVE_BY_PISTON);"), output)
        val mixin = hook.readText()
        assertTrue(mixin.contains("return setBlockState(pos, state, moved ? (net.minecraft.world.level.block.Block.UPDATE_NEIGHBORS | net.minecraft.world.level.block.Block.UPDATE_MOVE_BY_PISTON) : net.minecraft.world.level.block.Block.UPDATE_NEIGHBORS);"), mixin)
        assertTrue(mixin.contains("public Hook(net.minecraft.world.level.ChunkPos arg0, net.minecraft.world.level.chunk.UpgradeData arg1, net.minecraft.world.level.LevelHeightAccessor arg2, " +
            "net.minecraft.world.level.chunk.PalettedContainerFactory arg3, long arg4, net.minecraft.world.level.chunk.LevelChunkSection[] arg5, net.minecraft.world.level.levelgen.blending.BlendingData arg6)"), mixin)
        assertTrue(mixin.contains("super(arg0, arg1, arg2, arg3, arg4, arg5, arg6);"), mixin)
        assertTrue(mixin.contains("private boolean shouldUpdate = true;"), mixin)
    }

    @Test fun `vanilla chunk receivers and no-op project chunk overrides take the flags`() {
        val (source, api) = fixture()
        val any = put(source, "src/main/java/example/Any.java", """
            package example;
            class Any {
                void set(net.minecraft.world.level.chunk.ChunkAccess chunk, net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
                    chunk.setBlockState(pos, state, false);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(any.readText().contains("chunk.setBlockState(pos, state, net.minecraft.world.level.block.Block.UPDATE_NEIGHBORS);"), any.readText())

        val own = put(source, "src/main/java/example/OwnChunk.java", """
            package example;
            abstract class OwnChunk extends net.minecraft.world.level.chunk.ChunkAccess {
                OwnChunk() { super(null, null, null, null, 0L, null, null); }
                @Override
                public net.minecraft.world.level.block.state.BlockState setBlockState(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, boolean moved) { return null; }
            }
        """.trimIndent())
        val override = pass(source, api)
        assertTrue(override.errors.isEmpty(), override.errors.joinToString())
        assertTrue(own.readText().contains("BlockState state, int moved) { return null; }"), own.readText())
    }

    @Test fun `chunk overrides that inspect the old flag or collide with the new signature fail closed`() {
        val (source, api) = fixture()
        val override = """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.chunk.ChunkAccess;
            abstract class OwnChunk extends ChunkAccess {
                OwnChunk() { super(null, null, null, null, 0L, null, null); }
                @Override public BlockState setBlockState(BlockPos pos, BlockState state, boolean moved) { return moved ? state : null; }
            }
        """.trimIndent()
        val own = put(source, "src/main/java/example/OwnChunk.java", override)
        val variant = pass(source, api)
        assertTrue(variant.errors.any { "project chunk class overriding the removed setBlockState" in it }, variant.errors.joinToString())
        assertEquals(override, own.readText())

        val stub = override.replace("return moved ? state : null;", "return null;")
        own.writeText(stub)
        put(source, "src/main/java/example/ChildChunk.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.state.BlockState;
            abstract class ChildChunk extends OwnChunk {
                public BlockState setBlockState(BlockPos pos, BlockState state, int flags) { return state; }
            }
        """.trimIndent())
        val collision = pass(source, api)
        assertTrue(collision.errors.any { "collides with example.ChildChunk.setBlockState" in it }, collision.errors.joinToString())
        assertEquals(stub, own.readText())
    }

    @Test fun `neighbor updates drop the source position, poi changes are renamed, saves, item use results and access follow 26_1_2`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/World.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            class World {
                void update(ServerLevel world, BlockPos pos, Block block, BlockState from, BlockState to) {
                    world.neighborChanged(pos.west(), block, pos);
                    world.onBlockStateChange(pos, from, to);
                }
                Object save(BlockEntity entity, ServerLevel world) { return entity.saveWithId(world.registryAccess()); }
                InteractionResult use(ItemStack stack, ServerLevel world, Player player) { return stack.getItem().use(world, player, InteractionHand.MAIN_HAND).getResult(); }
                boolean poll(MinecraftServer server) { return server.pollTask(); }
                boolean client(ServerLevel world) { return world.isClientSide; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("world.neighborChanged(pos.west(), block, null);"), output)
        assertTrue(output.contains("world.updatePOIOnBlockStateChange(pos, from, to);"), output)
        assertTrue(output.contains("return com.modporter.generated.example.v2612.world.LegacyBlockEntityData.saveWithId(entity, world.registryAccess());"), output)
        assertTrue(output.contains("return stack.getItem().use(world, player, InteractionHand.MAIN_HAND);"), output)
        assertTrue(output.contains("return server.pollTask();"), output)
        // Level.isClientSide is private in 26.1.2 but api-types.json reads it through its getter: nothing to widen.
        assertTrue(output.contains("return world.isClientSide();"), output)
        assertEquals(listOf("public net.minecraft.server.MinecraftServer pollTask()Z"), widenings.entries(source).map { it.line })
        val data = generated(source, "world/LegacyBlockEntityData.java").readText()
        assertTrue(data.contains("blockEntity.saveWithId(output);") && data.contains("is missing a mapping! This is a bug!"), data)
    }

    @Test fun `a neighbor source with effects keeps its evaluation in the old argument order`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Neighbor.java", """
            package example;
            class Neighbor {
                void update(net.minecraft.world.level.Level world, net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.Block block,
                            net.minecraft.world.level.block.state.BlockState state, java.util.function.BooleanSupplier moved) {
                    world.neighborChanged(pos, block, pos.east());
                    world.neighborChanged(state, pos, block, pos.east(), moved.getAsBoolean());
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertContains(output, "LegacyNeighborUpdates.neighborChanged(world, pos, block, pos.east());")
        assertContains(output, "LegacyNeighborUpdates.neighborChanged(world, state, pos, block, pos.east(), moved.getAsBoolean());")
        val bridge = generated(source, "world/LegacyNeighborUpdates.java").readText()
        assertContains(bridge, "level.neighborChanged(position, block, null);")
        assertContains(bridge, "level.neighborChanged(state, position, block, null, moved);")
    }

    @Test fun `per-stack description ids dispatch through the project's overrides, then vanilla's, and the overrides keep naming stacks`() {
        val (source, api) = fixture()
        val charm = put(source, "src/main/java/example/Charm.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class Charm extends Item {
                @Override
                public String getDescriptionId(ItemStack stack) {
                    return stack.isEmpty() ? super.getDescriptionId(stack) : "item.example.charm.full";
                }
            }
        """.trimIndent())
        val big = put(source, "src/main/java/example/BigCharm.java", """
            package example;
            public class BigCharm extends Charm {
                @Override
                public String getDescriptionId(net.minecraft.world.item.ItemStack stack) {
                    return super.getDescriptionId(stack) + ".big";
                }
            }
        """.trimIndent())
        val user = put(source, "src/main/java/example/Names.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            class Names {
                String name(ItemStack stack) { return stack.getDescriptionId(); }
                String item(Item item, ItemStack stack) { return item.getDescriptionId(stack); }
                String own(Charm charm, ItemStack stack) { return charm.getDescriptionId(stack); }
                java.util.function.Function<ItemStack, String> names() { return ItemStack::getDescriptionId; }
                java.util.function.BiFunction<Item, ItemStack, String> perStack() { return Item::getDescriptionId; }
            }
            interface NamedBy<T> { String apply(T value); }
            class Builder<T extends Item> {
                Builder<T> lang(NamedBy<T> key) { return this; }
                Builder<T> lang(String name) { return this; }
                Builder<T> defaults() { return lang(Item::getDescriptionId); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val helper = "com.modporter.generated.example.v2612.world.LegacyItemDescriptions"
        val output = user.readText()
        assertTrue(output.contains("return $helper.getDescriptionId(stack);"), output)
        assertTrue(output.contains("return $helper.describe(item, stack);"), output)
        assertTrue(output.contains("return charm.getDescriptionId(stack);"), output)
        assertTrue(output.contains("return $helper::getDescriptionId;"), output)
        // An unbound reference binds the overload of its functional target: two parameters are the per-stack id, one
        // parameter (the receiver) is the no-arg id that 26.1.2 Item still declares.
        assertTrue(output.contains("return $helper::describe;"), output)
        assertTrue(output.contains("Builder<T> defaults() { return lang(Item::getDescriptionId); }"), output)
        val root = charm.readText()
        assertEquals(1, Regex("@Override").findAll(root).count(), root)
        assertTrue(root.contains("return stack.isEmpty() ? $helper.vanilla(this, stack) : \"item.example.charm.full\";"), root)
        assertTrue(root.contains("public net.minecraft.network.chat.Component getName(net.minecraft.world.item.ItemStack modporterStack)"), root)
        assertTrue(root.contains("return $helper.name(this, modporterStack);"), root)
        // A deeper project override still overrides the topmost one, which exists in 26.1.2.
        assertTrue(big.readText().contains("@Override") && big.readText().contains("return super.getDescriptionId(stack) + \".big\";"), big.readText())
        val generated = generated(source, "world/LegacyItemDescriptions.java").readText()
        assertTrue(generated.contains("if (item instanceof example.Charm described) {"), generated)
        assertFalse(generated.contains("BigCharm"), generated)
        assertTrue(generated.contains("\"item.minecraft.lodestone_compass\"") && generated.contains("item.getDescriptionId() + \".effect.\""), generated)
    }

    @Test fun `description overrides the dispatch cannot name, and stack names it cannot prove, fail closed`() {
        val cases = mapOf(
            "anonymous" to ("""
                package example;
                class Anonymous {
                    net.minecraft.world.item.Item item = new net.minecraft.world.item.Item() {
                        @Override public String getDescriptionId(net.minecraft.world.item.ItemStack stack) { return "x"; }
                    };
                }
            """ to "anonymous or local item override"),
            "hidden" to ("""
                package example;
                class Hidden extends net.minecraft.world.item.Item {
                    @Override public String getDescriptionId(net.minecraft.world.item.ItemStack stack) { return "x"; }
                }
            """ to "is not public"),
            "head" to ("""
                package example;
                public class Head extends net.minecraft.world.item.PlayerHeadItem {
                    @Override public String getDescriptionId(net.minecraft.world.item.ItemStack stack) { return "x"; }
                }
            """ to "inherits its stack name from net.minecraft.world.item.PlayerHeadItem")
        )
        for ((name, case) in cases) {
            val (source, api) = run { temp.resolve(name).createDirectories(); fixtureIn(temp.resolve(name)) }
            put(source, "src/main/java/example/Case.java", case.first.trimIndent())
            val result = pass(source, api)
            assertTrue(result.errors.any { case.second in it }, "$name: " + result.errors.joinToString())
        }
    }

    @Test fun `text component json writes are the platform's own json of the component`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Write.java", """
            package example;
            import net.minecraft.network.chat.Component;
            class Write {
                String write(Component component, net.minecraft.core.HolderLookup.Provider registries) { return Component.Serializer.toJson(component, registries); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("return com.modporter.generated.example.v2612.network.chat.LegacyComponentJson.toJson(component, registries);"), file.readText())
        val json = generated(source, "network/chat/LegacyComponentJson.java").readText()
        assertTrue(json.contains("new GsonBuilder().disableHtmlEscaping().create()") && json.contains("public static String toJson(Component component"), json)
    }

    @Test fun `required access transformer entries are appended once, and a module without an access transformer fails closed`() {
        val module = temp.resolve("module").createDirectories()
        val at = put(module, "src/main/resources/META-INF/accesstransformer.cfg", "public net.minecraft.server.MinecraftServer nextTickTimeNanos\n")
        widenings.record(module, Neo2612AccessWidenings.Entry("public net.minecraft.server.MinecraftServer pollTask()Z", "pollTask is protected in 26.1.2"))
        val result = Neo2612AccessTransformerPass(widenings = widenings).apply(module)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals("public net.minecraft.server.MinecraftServer nextTickTimeNanos\npublic net.minecraft.server.MinecraftServer pollTask()Z # ModPorter 26.1.2: pollTask is protected in 26.1.2\n", at.readText())
        assertEquals(at.readText(), Neo2612AccessWidenings.append(at.readText(), widenings.entries(module)))

        val bare = temp.resolve("bare").createDirectories()
        widenings.record(bare, Neo2612AccessWidenings.Entry("public net.minecraft.server.MinecraftServer pollTask()Z", "pollTask is protected in 26.1.2"))
        val missing = Neo2612AccessTransformerPass(widenings = widenings).apply(bare)
        assertTrue(missing.errors.any { "declares no access transformer file" in it }, missing.errors.joinToString())
    }

    @Test fun `1_21_1 public fields narrowed into 26_1_2 record accessors rewrite reads without AT and refuse writes`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/entity/EntityType.java", "package net.minecraft.world.entity; public class EntityType<T> {}")
        put(api, "net/minecraft/world/level/biome/MobSpawnSettings.java", """
            package net.minecraft.world.level.biome;
            import net.minecraft.world.entity.EntityType;
            public class MobSpawnSettings {
                public static class SpawnerData {
                    public final EntityType<?> type = null;
                }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/item/enchantment/EnchantmentInstance.java", """
            package net.minecraft.world.item.enchantment;
            public class EnchantmentInstance {
                public int level;
            }
        """.trimIndent())
        val reader = put(source, "src/main/java/example/Reader.java", """
            package example;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.item.enchantment.EnchantmentInstance;
            import net.minecraft.world.level.biome.MobSpawnSettings;
            class Reader {
                EntityType<?> entity(MobSpawnSettings.SpawnerData spawner) { return spawner.type; }
                int level(EnchantmentInstance inst) { return inst.level; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val rewritten = reader.readText()
        assertTrue(rewritten.contains("return spawner.type();"), rewritten)
        assertTrue(rewritten.contains("return inst.level();"), rewritten)
        assertTrue(widenings.entries(source).isEmpty(), widenings.entries(source).toString())

        val (badSource, badApi) = fixtureIn(temp.resolve("write-record").createDirectories())
        put(badApi, "net/minecraft/world/item/enchantment/EnchantmentInstance.java", """
            package net.minecraft.world.item.enchantment;
            public class EnchantmentInstance { public int level; }
        """.trimIndent())
        put(badSource, "src/main/java/example/Writer.java", """
            package example;
            import net.minecraft.world.item.enchantment.EnchantmentInstance;
            class Writer {
                void bump(EnchantmentInstance inst) { inst.level++; }
            }
        """.trimIndent())
        val bad = pass(badSource, badApi)
        assertTrue(bad.errors.any { "has no 26.1.2 record setter" in it }, bad.errors.joinToString())
    }
}
