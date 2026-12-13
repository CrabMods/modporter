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

class Neo2612GeneralContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    @Test fun `container user dispatch preserves the player override and ignores non-player users`() {
        val (source, api) = fixture()
        val container = put(api, "net/minecraft/world/Container.java", """
            package net.minecraft.world;
            public interface Container {
                default void stopOpen(net.minecraft.world.entity.player.Player player) {}
            }
        """.trimIndent())
        val player = put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player {}")
        val file = put(source, "src/main/java/example/Store.java", """
            package example;
            import net.minecraft.world.Container;
            import net.minecraft.world.entity.player.Player;
            public class Store implements Container {
                int calls;
                @Override public void stopOpen(Player player) { calls++; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertContains(output, "void stopOpen(Player player) { calls++; }")
        assertContains(output, "this.stopOpen((net.minecraft.world.entity.player.Player) containerUser);")

        val user = put(api, "net/minecraft/world/entity/ContainerUser.java", "package net.minecraft.world.entity; public interface ContainerUser {}")
        player.writeText("package net.minecraft.world.entity.player; public class Player implements net.minecraft.world.entity.ContainerUser {}")
        container.writeText(container.readText().replace("net.minecraft.world.entity.player.Player", "net.minecraft.world.entity.ContainerUser"))
        val classes = temp.resolve("classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            *(listOf("-d", classes.toString()) + listOf(file, player, container, user).map { it.toString() }).toTypedArray()), diagnostics.toString("UTF-8"))
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            val storeType = loader.loadClass("example.Store")
            val instance = storeType.getConstructor().newInstance()
            val userType = loader.loadClass("net.minecraft.world.entity.ContainerUser")
            val end = loader.loadClass("net.minecraft.world.Container").getMethod("stopOpen", userType)
            val count = storeType.getDeclaredField("calls").also { it.isAccessible = true }
            end.invoke(instance, java.lang.reflect.Proxy.newProxyInstance(loader, arrayOf(userType)) { _, _, _ -> null })
            assertEquals(0, count.getInt(instance))
            end.invoke(instance, loader.loadClass("net.minecraft.world.entity.player.Player").getConstructor().newInstance())
            assertEquals(1, count.getInt(instance))
        }
    }

    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}",
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { interface Reference<T> extends Holder<T> {} }",
            "net/minecraft/core/HolderSet.java" to "package net.minecraft.core; public interface HolderSet<T> { interface Named<T> extends HolderSet<T> {} }",
            "net/minecraft/core/Registry.java" to """
                package net.minecraft.core;
                import net.minecraft.resources.*; import net.minecraft.tags.TagKey;
                public interface Registry<T> {
                    T get(ResourceKey<T> key); T get(ResourceLocation id); T getOrThrow(ResourceKey<T> key);
                    java.util.Optional<Holder.Reference<T>> getHolder(ResourceKey<T> key);
                    default Holder.Reference<T> getHolderOrThrow(ResourceKey<T> key) { return null; }
                    java.util.Optional<HolderSet.Named<T>> getTag(TagKey<T> key);
                    java.util.stream.Stream<TagKey<T>> getTagNames();
                    java.util.stream.Stream<Holder.Reference<T>> holders();
                }""".trimIndent(),
            "net/minecraft/core/MappedRegistry.java" to """
                package net.minecraft.core;
                import net.minecraft.resources.*; import net.minecraft.tags.TagKey;
                public abstract class MappedRegistry<T> implements Registry<T> { public T get(ResourceKey<T> key) { return null; } }""".trimIndent(),
            "net/minecraft/core/RegistryAccess.java" to """
                package net.minecraft.core;
                import net.minecraft.resources.ResourceKey;
                public interface RegistryAccess {
                    <E> java.util.Optional<Registry<E>> registry(ResourceKey<? extends Registry<? extends E>> key);
                    default <E> Registry<E> registryOrThrow(ResourceKey<? extends Registry<? extends E>> key) { return null; }
                }""".trimIndent(),
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos { public int getX() { return 0; } }",
            "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 {}",
            "net/minecraft/world/level/LevelHeightAccessor.java" to """
                package net.minecraft.world.level;
                public interface LevelHeightAccessor {
                    int getHeight(); int getMinBuildHeight();
                    default int getMaxBuildHeight() { return getMinBuildHeight() + getHeight(); }
                    default int getMinSection() { return 0; } default int getMaxSection() { return 0; }
                }""".trimIndent(),
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public abstract class Level implements LevelHeightAccessor {
                    public net.minecraft.core.RegistryAccess registryAccess() { return null; }
                    public net.minecraft.world.level.storage.LevelData getLevelData() { return null; }
                    public boolean isRaining() { return false; }
                }""".trimIndent(),
            "net/minecraft/world/level/storage/LevelData.java" to """
                package net.minecraft.world.level.storage;
                public interface LevelData {
                    net.minecraft.core.BlockPos getSpawnPos(); float getSpawnAngle();
                    boolean isThundering(); boolean isRaining(); void setRaining(boolean raining);
                }""".trimIndent(),
            "net/minecraft/world/level/storage/ServerLevelData.java" to """
                package net.minecraft.world.level.storage;
                public interface ServerLevelData extends LevelData { void setThundering(boolean value); int getRainTime(); void setClearWeatherTime(int time); }""".trimIndent(),
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public class Entity {
                    public void moveTo(double x, double y, double z, float yRot, float xRot) {}
                    public void moveTo(double x, double y, double z) {}
                    public void absMoveTo(double x, double y, double z, float yRot, float xRot) {}
                    public net.minecraft.world.level.Level level() { return null; }
                    public net.minecraft.nbt.CompoundTag saveWithoutId(net.minecraft.nbt.CompoundTag tag) { return tag; }
                }""".trimIndent(),
            "net/minecraft/world/entity/EntityType.java" to """
                package net.minecraft.world.entity;
                public class EntityType<T> {
                    public static Entity loadEntityRecursive(net.minecraft.nbt.CompoundTag tag, net.minecraft.world.level.Level level, java.util.function.Function<Entity, Entity> fn) { return null; }
                }""".trimIndent(),
            "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public abstract class ServerLevel extends net.minecraft.world.level.Level {}",
            "net/minecraft/server/level/ServerPlayer.java" to """
                package net.minecraft.server.level;
                public class ServerPlayer extends net.minecraft.world.entity.Entity { public ServerLevel serverLevel() { return null; } }""".trimIndent(),
            "net/minecraft/world/level/ChunkPos.java" to """
                package net.minecraft.world.level;
                public class ChunkPos {
                    public final int x; public final int z;
                    public ChunkPos(int x, int z) { this.x = x; this.z = z; }
                    public ChunkPos(net.minecraft.core.BlockPos pos) { this(0, 0); }
                    public ChunkPos(long packed) { this(0, 0); }
                    public long toLong() { return 0L; }
                    public static long asLong(int x, int z) { return 0L; }
                }""".trimIndent(),
            "net/minecraft/world/level/chunk/ChunkAccess.java" to "package net.minecraft.world.level.chunk; public abstract class ChunkAccess { public void setUnsaved(boolean unsaved) {} }",
            "net/minecraft/world/level/chunk/LevelChunk.java" to "package net.minecraft.world.level.chunk; public class LevelChunk extends ChunkAccess {}",
            "net/minecraft/nbt/Tag.java" to "package net.minecraft.nbt; public interface Tag { default String getAsString() { return \"\"; } }",
            "net/minecraft/nbt/NumericTag.java" to "package net.minecraft.nbt; public abstract class NumericTag implements Tag { public abstract int getAsInt(); public abstract long getAsLong(); }",
            "net/minecraft/nbt/IntTag.java" to "package net.minecraft.nbt; public class IntTag extends NumericTag { public int getAsInt() { return 0; } public long getAsLong() { return 0L; } }",
            "net/minecraft/nbt/StringTag.java" to "package net.minecraft.nbt; public class StringTag implements Tag { public String getAsString() { return \"\"; } }",
            "net/minecraft/Util.java" to "package net.minecraft; public class Util { public static long getNanos() { return 0L; } }",
            "com/google/gson/Gson.java" to "package com.google.gson; public class Gson {}",
            "net/minecraft/util/GsonHelper.java" to """
                package net.minecraft.util;
                public class GsonHelper {
                    public static <T> T fromJson(com.google.gson.Gson gson, String json, Class<T> type, boolean lenient) { return null; }
                    public static <T> T fromJson(com.google.gson.Gson gson, String json, Class<T> type) { return null; }
                }""".trimIndent(),
            "net/minecraft/world/level/block/state/StateHolder.java" to """
                package net.minecraft.world.level.block.state;
                public abstract class StateHolder<O, S> { public java.util.Map<Object, Comparable<?>> getValues() { return null; } }""".trimIndent(),
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState extends StateHolder<Object, BlockState> {}",
            "net/minecraft/nbt/CompoundTag.java" to """
                package net.minecraft.nbt;
                public class CompoundTag implements Tag {
                    public byte[] getByteArray(String key) { return new byte[0]; } public int[] getIntArray(String key) { return new int[0]; }
                    public void putUUID(String key, java.util.UUID value) {} public java.util.UUID getUUID(String key) { return null; }
                    public boolean hasUUID(String key) { return false; }
                }""".trimIndent(),
            "net/minecraft/world/entity/vehicle/Boat.java" to "package net.minecraft.world.entity.vehicle; public class Boat extends net.minecraft.world.entity.Entity { public boolean isUnderWater() { return false; } }",
            "net/minecraft/world/entity/vehicle/ChestBoat.java" to "package net.minecraft.world.entity.vehicle; public class ChestBoat extends Boat {}",
            "net/minecraft/world/entity/animal/WaterAnimal.java" to "package net.minecraft.world.entity.animal; public abstract class WaterAnimal extends net.minecraft.world.entity.Entity {}",
            "net/neoforged/fml/common/EventBusSubscriber.java" to """
                package net.neoforged.fml.common;
                public @interface EventBusSubscriber { String modid() default ""; Bus bus() default Bus.GAME; enum Bus { GAME, MOD } }""".trimIndent(),
            "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
            "net/neoforged/fml/LogicalSide.java" to "package net.neoforged.fml; public enum LogicalSide { CLIENT, SERVER }",
            "net/neoforged/neoforge/common/util/LogicalSidedProvider.java" to """
                package net.neoforged.neoforge.common.util;
                public class LogicalSidedProvider<T> {
                    public static final LogicalSidedProvider<java.util.concurrent.Executor> WORKQUEUE = null;
                    public T get(net.neoforged.fml.LogicalSide side) { return null; }
                }""".trimIndent(),
            "net/neoforged/neoforge/common/util/TriState.java" to "package net.neoforged.neoforge.common.util; public enum TriState { TRUE, DEFAULT, FALSE; public boolean isTrue() { return this == TRUE; } }",
            "net/minecraft/network/protocol/common/custom/CustomPacketPayload.java" to """
                package net.minecraft.network.protocol.common.custom;
                public interface CustomPacketPayload { final class Type<T extends CustomPacketPayload> {} }""".trimIndent(),
            "net/minecraft/network/codec/StreamCodec.java" to "package net.minecraft.network.codec; public interface StreamCodec<B, V> {}",
            "net/minecraft/network/RegistryFriendlyByteBuf.java" to "package net.minecraft.network; public class RegistryFriendlyByteBuf {}",
            "net/neoforged/neoforge/network/handling/IPayloadContext.java" to "package net.neoforged.neoforge.network.handling; public interface IPayloadContext {}",
            "net/neoforged/neoforge/network/handling/IPayloadHandler.java" to """
                package net.neoforged.neoforge.network.handling;
                public interface IPayloadHandler<T extends net.minecraft.network.protocol.common.custom.CustomPacketPayload> { void handle(T payload, IPayloadContext context); }""".trimIndent(),
            "net/neoforged/neoforge/network/handling/DirectionalPayloadHandler.java" to """
                package net.neoforged.neoforge.network.handling;
                public record DirectionalPayloadHandler<T extends net.minecraft.network.protocol.common.custom.CustomPacketPayload>(IPayloadHandler<T> clientSide, IPayloadHandler<T> serverSide) implements IPayloadHandler<T> {
                    public void handle(T payload, IPayloadContext context) {}
                }""".trimIndent(),
            "net/neoforged/neoforge/network/registration/PayloadRegistrar.java" to """
                package net.neoforged.neoforge.network.registration;
                import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
                import net.neoforged.neoforge.network.handling.IPayloadHandler;
                public class PayloadRegistrar {
                    public <T extends CustomPacketPayload> PayloadRegistrar playToServer(CustomPacketPayload.Type<T> type,
                        net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, T> codec, IPayloadHandler<T> handler) { return this; }
                    public <T extends CustomPacketPayload> PayloadRegistrar playBidirectional(CustomPacketPayload.Type<T> type,
                        net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, T> codec, IPayloadHandler<T> handler) { return this; }
                }""".trimIndent()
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

    @Test fun `strict stack lists keep element and collection semantics and item arguments unwrap only the holder`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public class ItemStack {
                public static final net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, java.util.List<ItemStack>> LIST_STREAM_CODEC = null;
                public static final net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, java.util.List<ItemStack>> OPTIONAL_LIST_STREAM_CODEC = null;
                public Item getItem() { return null; }
            }
        """.trimIndent())
        put(api, "net/minecraft/commands/arguments/item/ItemInput.java", """
            package net.minecraft.commands.arguments.item;
            public class ItemInput { public net.minecraft.world.item.Item getItem() { return null; } }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Stacks.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.commands.arguments.item.ItemInput;
            import static net.minecraft.world.item.ItemStack.LIST_STREAM_CODEC;
            class Stacks {
                static class Local { static Object LIST_STREAM_CODEC; }
                static ItemInput input() { return null; }
                Object[] use(ItemStack stack) {
                    return new Object[]{ ItemStack.LIST_STREAM_CODEC, LIST_STREAM_CODEC, Local.LIST_STREAM_CODEC,
                        ItemStack.OPTIONAL_LIST_STREAM_CODEC, input().getItem(), stack.getItem() };
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val text = file.readText()
        assertEquals(2, text.split("LegacyItemStackCodecs.LIST_STREAM_CODEC").size - 1, text)
        assertTrue("input().item().value()" in text && "stack.getItem()" in text, text)
        assertTrue("Local.LIST_STREAM_CODEC" in text && "ItemStack.OPTIONAL_LIST_STREAM_CODEC" in text, text)
        assertFalse("import static net.minecraft.world.item.ItemStack.LIST_STREAM_CODEC" in text, text)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/network/LegacyItemStackCodecs.java").readText()
        assertTrue("ItemStack.STREAM_CODEC.apply(ByteBufCodecs.collection(NonNullList::createWithCapacity))" in generated)
    }

    @Test fun `registry lookups follow the target names and keep the value-returning overloads`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Lookups.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.resources.*;
            import net.minecraft.tags.TagKey;
            class Lookups {
                Object run(RegistryAccess access, ResourceKey<Registry<String>> registry, ResourceKey<String> key, TagKey<String> tag, MappedRegistry<String> mapped) {
                    Registry<String> values = access.registryOrThrow(registry);
                    Object value = values.get(key);
                    Object direct = mapped.get(key);
                    values.getHolder(key); values.getHolderOrThrow(key); values.getTag(tag); values.getTagNames(); values.holders();
                    access.registry(registry);
                    return values.getOrThrow(key);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("access.lookupOrThrow(registry)"), output)
        assertTrue(output.contains("values.getValue(key)"), output)
        assertTrue(output.contains("mapped.getValue(key)"), output)
        assertTrue(output.contains("values.get(key); values.getOrThrow(key); values.get(tag); values.listTagIds(); values.listElements();"), output)
        assertTrue(output.contains("access.lookup(registry)"), output)
        assertTrue(output.contains("return values.getValueOrThrow(key);"), output)
    }

    @Test fun `virtual renames follow overrides and transport exclusive height bounds`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Heights.java", """
            package example;
            import net.minecraft.world.level.LevelHeightAccessor;
            import net.minecraft.server.level.*;
            import net.minecraft.world.entity.Entity;
            class Heights implements LevelHeightAccessor {
                public int getHeight() { return 16; }
                @Override public int getMinBuildHeight() { return -64; }
                @Override public int getMaxBuildHeight() { java.util.function.IntSupplier s = () -> { return 7; }; if (getHeight() > 0) return getMinBuildHeight() + 384; return s.getAsInt(); }
                int top(ServerLevel level, ServerPlayer player) { return level.getMaxBuildHeight() - 1 + player.serverLevel().getMinBuildHeight() + getMaxSection(); }
                static class Mover extends Entity {
                    @Override public void moveTo(double x, double y, double z, float yRot, float xRot) { super.moveTo(x, y, z, yRot, xRot); }
                    void go() { moveTo(1, 2, 3); absMoveTo(1, 2, 3, 0f, 0f); }
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("public int getMinY() { return -64; }"), output)
        assertTrue(output.contains("public int getMaxY() { java.util.function.IntSupplier s = () -> { return 7; }; if (getHeight() > 0) return ((getMinY() + 384) - 1); return ((s.getAsInt()) - 1); }"), output)
        assertTrue(output.contains("return (level.getMaxY() + 1) - 1 + player.level().getMinY() + (getMaxSectionY() + 1);"), output)
        assertTrue(output.contains("public void snapTo(double x, double y, double z, float yRot, float xRot) { super.snapTo(x, y, z, yRot, xRot); }"), output)
        assertTrue(output.contains("snapTo(1, 2, 3); absSnapTo(1, 2, 3, 0f, 0f);"), output)
    }

    @Test fun `chunk positions tags and moved types use the target forms`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Chunks.java", """
            package example;
            import net.minecraft.Util;
            import net.minecraft.core.BlockPos;
            import net.minecraft.nbt.*;
            import net.minecraft.world.level.ChunkPos;
            import net.minecraft.world.level.chunk.LevelChunk;
            class Chunks {
                long run(BlockPos pos, LevelChunk chunk, IntTag number, StringTag text) {
                    ChunkPos chunkPos = new ChunkPos(pos);
                    ChunkPos unpacked = new ChunkPos(chunkPos.toLong());
                    chunk.setUnsaved(true);
                    chunk.setUnsaved(false);
                    String value = text.getAsString();
                    return chunkPos.x + unpacked.z + ChunkPos.asLong(1, 2) + number.getAsInt() + Util.getNanos();
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("ChunkPos chunkPos = ChunkPos.containing(pos);"), output)
        assertTrue(output.contains("ChunkPos unpacked = ChunkPos.unpack(chunkPos.pack());"), output)
        assertTrue(output.contains("chunk.markUnsaved();"), output)
        assertTrue(output.contains("chunk.tryMarkSaved();"), output)
        assertTrue(output.contains("String value = com.modporter.generated.example.v2612.nbt.LegacyTagStrings.getAsString(text);"), output)
        assertTrue(output.contains("return chunkPos.x() + unpacked.z() + ChunkPos.pack(1, 2) + number.intValue() + Util.getNanos();"), output)
        assertTrue(output.contains("import net.minecraft.util.Util;"), output)
    }

    @Test fun `compound arrays keep their empty default and UUID accessors keep the 1_21_1 encoding`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/nbt/IntArrayTag.java", "package net.minecraft.nbt; public class IntArrayTag implements Tag {}")
        put(api, "net/minecraft/nbt/NbtUtils.java", """
            package net.minecraft.nbt;
            public class NbtUtils {
                public static IntArrayTag createUUID(java.util.UUID value) { return null; }
                public static java.util.UUID loadUUID(Tag value) { return null; }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Values.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.nbt.NbtUtils;
            import static net.minecraft.nbt.NbtUtils.loadUUID;
            class Values {
                CompoundTag tag() { return new CompoundTag(); }
                int run(CompoundTag tag, java.util.UUID id) {
                    if (!id.equals(loadUUID(NbtUtils.createUUID(id)))) return -1;
                    tag().putUUID("Owner", id);
                    if (tag.hasUUID("Owner") && tag.getUUID("Owner").equals(id)) return tag.getByteArray("Blocks").length;
                    return tag().getIntArray("Ids").length;
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val helper = "com.modporter.generated.example.v2612.nbt.LegacyNbtUuids"
        assertTrue(output.contains("if (!id.equals($helper.loadUUID($helper.createUUID(id)))) return -1;"), output)
        assertFalse(output.contains("import static net.minecraft.nbt.NbtUtils.loadUUID;"), output)
        assertTrue(output.contains("$helper.putUUID(tag(), \"Owner\", id);"), output)
        assertTrue(output.contains("if ($helper.hasUUID(tag, \"Owner\") && $helper.getUUID(tag, \"Owner\").equals(id)) return tag.getByteArray(\"Blocks\").orElseGet(() -> new byte[0]).length;"), output)
        assertTrue(output.contains("return tag().getIntArray(\"Ids\").orElseGet(() -> new int[0]).length;"), output)
        val generated = source.resolve("src/main/java/${helper.replace('.', '/')}.java").readText()
        assertTrue(generated.contains("tag.put(key, createUUID(value));"), generated)
        assertTrue(generated.contains("return loadUUID(tag.get(key));"), generated)
        assertTrue(generated.contains("return new IntArrayTag(UUIDUtil.uuidToIntArray(value));"), generated)
    }

    @Test fun `server level weather and spawn reads keep the 1_21_1 owners`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Weather.java", """
            package example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.storage.*;
            class Weather {
                ServerLevel world() { return null; }
                int run(Level client) {
                    ServerLevelData info = (ServerLevelData) world().getLevelData();
                    if (info.isRaining()) { info.setThundering(true); info.setClearWeatherTime(0); return info.getRainTime(); }
                    world().getLevelData().setRaining(false);
                    client.getLevelData().setRaining(false);
                    LevelData data = world().getLevelData();
                    return data.getSpawnPos().getX() + (int) data.getSpawnAngle();
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val helper = "com.modporter.generated.example.v2612.level.LegacyLevelWeather"
        assertTrue(output.replace(Regex("\\s+"), " ").contains("var modporterWeatherLevel = world(); ServerLevelData info = (ServerLevelData) modporterWeatherLevel.getLevelData();"), output)
        assertTrue(output.contains("if ($helper.isRaining(modporterWeatherLevel, info)) { $helper.setThundering(modporterWeatherLevel, info, true); " +
            "$helper.setClearWeatherTime(modporterWeatherLevel, info, 0); return $helper.getRainTime(modporterWeatherLevel, info); }"), output)
        assertTrue(output.contains("$helper.setRaining(world(), false);"), output)
        // The fallback family retains the separate client boolean without competing with the server owner.
        assertTrue(output.contains("com.modporter.generated.example.v2612.weather.LegacyWeatherData.setRaining(client.getLevelData(), false);"), output)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/weather/LegacyWeatherData.java").toFile().isFile)
        assertTrue(output.contains("return data.getRespawnData().pos().getX() + (int) data.getRespawnData().yaw();"), output)
        val generated = source.resolve("src/main/java/${helper.replace('.', '/')}.java").readText()
        assertTrue(generated.startsWith("// SPDX-License-Identifier: Apache-2.0"), generated)
        assertTrue(generated.contains("if (!(data instanceof DerivedLevelData)) {"), generated)
    }

    @Test fun `lenient json reads and state property maps keep their 1_21_1 results`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Reads.java", """
            package example;
            import net.minecraft.util.GsonHelper;
            import net.minecraft.world.level.block.state.BlockState;
            class Reads {
                Object run(com.google.gson.Gson gson, String text, BlockState state) {
                    Object strict = GsonHelper.fromJson(gson, text, Object.class);
                    Object lenient = GsonHelper.fromJson(gson, text, Object.class, true);
                    return state.getValues().keySet();
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("Object strict = GsonHelper.fromJson(gson, text, Object.class);"), output)
        assertTrue(output.contains("Object lenient = com.modporter.generated.example.v2612.util.LegacyGsonHelper.fromJson(gson, text, Object.class, true);"), output)
        assertTrue(output.contains("return com.modporter.generated.example.v2612.block.LegacyStateValues.values(state).keySet();"), output)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/util/LegacyGsonHelper.java").readText()
            .contains("json.setStrictness(lenient ? Strictness.LENIENT : Strictness.LEGACY_STRICT);"))
    }

    @Test fun `entity compounds keep their 1_21_1 save and load contracts`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Entities.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.entity.*;
            class Entities {
                Entity run(Entity entity, net.minecraft.server.level.ServerLevel level, java.util.function.Function<Entity, Entity> post) {
                    CompoundTag tag = entity.saveWithoutId(new CompoundTag());
                    EntityType.loadEntityRecursive(tag, level, post);
                    return EntityType.loadEntityRecursive(tag, level, loaded -> loaded);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("CompoundTag tag = com.modporter.generated.example.v2612.entity.LegacyEntityData.saveWithoutId(entity, new CompoundTag());"), output)
        assertTrue(output.contains("EntityType.loadEntityRecursive(tag, level, net.minecraft.world.entity.EntitySpawnReason.LOAD, (post)::apply);"), output)
        assertTrue(output.contains("return EntityType.loadEntityRecursive(tag, level, net.minecraft.world.entity.EntitySpawnReason.LOAD, loaded -> loaded);"), output)
    }

    @Test fun `entity kind tests accept the same entities`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Kinds.java", """
            package example;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.animal.WaterAnimal;
            import net.minecraft.world.entity.vehicle.Boat;
            class Kinds {
                boolean run(Entity entity) {
                    if (entity instanceof Boat boat && !boat.isUnderWater()) return true;
                    return entity instanceof WaterAnimal || entity instanceof net.minecraft.world.entity.vehicle.ChestBoat;
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("entity instanceof AbstractBoat boat"), output)
        assertTrue(output.contains("import net.minecraft.world.entity.vehicle.boat.AbstractBoat;"), output)
        assertTrue(output.contains("(entity instanceof net.minecraft.world.entity.animal.fish.WaterAnimal || entity instanceof net.minecraft.world.entity.animal.AgeableWaterCreature)"), output)
        // The api-types.json ChestBoat delta renames a qualified reference in place, keeping it qualified.
        assertTrue(output.contains("entity instanceof net.minecraft.world.entity.vehicle.boat.AbstractChestBoat;"), output)
        assertTrue(output.contains("import net.minecraft.world.entity.vehicle.boat.AbstractChestBoat;"), output)
        assertFalse(output.contains("import net.minecraft.world.entity.vehicle.Boat;"), output)
        assertFalse(output.contains("import net.minecraft.world.entity.animal.WaterAnimal;"), output)
    }

    @Test fun `native input and clipboard injections keep their cancellable actions and handle snapshots`() {
        val (source, api) = fixture()
        val input = put(source, "src/main/java/example/InputHooks.java", """
            package example;
            import com.mojang.blaze3d.platform.InputConstants;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(InputConstants.class) class InputHooks {
                @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
                static void poll(long pointer, int key, CallbackInfoReturnable<Boolean> ci) {
                    if (pointer != 0) ci.setReturnValue(false);
                }
                @Inject(method = "other", at = @At("HEAD")) static void untouched(long pointer, CallbackInfo ci) {}
            }
        """)
        val audio = put(source, "src/main/java/example/AudioHooks.java", """
            package example;
            import com.mojang.blaze3d.audio.Listener;
            import org.lwjgl.openal.AL10;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.Redirect;
            @Mixin(Listener.class) class AudioHooks {
                @Redirect(method = "setGain", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/AL10;alListenerf(IF)V"))
                private void gain(int key, float value) {
                    boolean quiet = Demo.enabled();
                    AL10.alListenerf(key, quiet ? 0.0f : value);
                    if (quiet) { Demo.observed++; }
                }
            }
        """)
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = input.readText()
        assertTrue("poll(com.mojang.blaze3d.platform.Window modporterWindow," in text, text)
        assertTrue("long pointer = modporterWindow.handle();" in text && "ci.setReturnValue(false)" in text, text)
        assertTrue("untouched(long pointer," in text, text)
        val gain = audio.readText()
        assertTrue("method = \"reset\"" in gain && "CallbackInfo modporterCallback" in gain, gain)
        assertTrue(gain.indexOf("if (quiet)") in 0 until gain.indexOf("AL10.alListenerf(AL10.AL_GAIN, 0.0F);"), gain)
        assertTrue("Demo.observed++" in gain, gain)
    }

    @Test fun `window redirect forwards the backend and keeps the original custom branch guarded`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/WindowHooks.java", """
            package example;
            import com.mojang.blaze3d.platform.Window;
            import net.neoforged.fml.loading.ImmediateWindowHandler;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Redirect;
            import java.util.function.*;
            @Mixin(Window.class)
            public class WindowHooks {
                static boolean custom;
                @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/neoforged/fml/loading/ImmediateWindowHandler;setupMinecraftWindow(Ljava/util/function/IntSupplier;Ljava/util/function/IntSupplier;Ljava/util/function/Supplier;Ljava/util/function/LongSupplier;)J"))
                private long open(IntSupplier w, IntSupplier h, Supplier<String> title, LongSupplier monitor) {
                    if (!custom) return ImmediateWindowHandler.setupMinecraftWindow(w, h, title, monitor);
                    return use(w.getAsInt(), h.getAsInt(), title.get(), monitor.getAsLong());
                }
                private long use(int w, int h, String s, long m) { return m; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = com.github.javaparser.StaticJavaParser.parse(file.readText()).toString()
        for (part in listOf("method = \"createWindow\"", ";createGlfwWindow(IILjava/lang/String;JLcom/mojang/blaze3d/systems/GpuBackend;)J",
            "int w, int h, String title, long monitor", "Window.createGlfwWindow(w, h, title, monitor, modporterBackend)",
            "modporterBackend.setWindowHints()", "return use(w, h, title, monitor);")) assertContains(output, part)
        assertFalse("setupMinecraftWindow(" in output, output)
    }

    @Test fun `cycle button moves a proven stable initial value only and screen reinitialization keeps dimensions`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/client/gui/screens/Screen.java", """
            package net.minecraft.client.gui.screens;
            public class Screen {
                protected Object minecraft;
                public final void init(Object mc, int width, int height) {}
            }""".trimIndent())
        put(api, "net/minecraft/client/gui/components/CycleButton.java", """
            package net.minecraft.client.gui.components;
            public class CycleButton {
                public static CycleButton builder(java.util.function.Function<String,String> f) { return new CycleButton(); }
                public CycleButton displayOnlyValue() { return this; }
                public CycleButton withValues(java.util.List<String> values) { return this; }
                public CycleButton withInitialValue(String s) { return this; }
            }""".trimIndent())
        val file = put(source, "src/main/java/example/Selector.java", """
            package example;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.gui.components.CycleButton;
            class Selector extends Screen {
                Object create(java.util.List<String> all) {
                    this.init(this.minecraft, 320, 240);
                    final String first = all.get(0);
                    return CycleButton.builder(String::trim).displayOnlyValue().withValues(all).withInitialValue(first);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = com.github.javaparser.StaticJavaParser.parse(file.readText()).toString()
        assertContains(output, "this.init(320, 240)")
        assertContains(output, "CycleButton.builder(String::trim, first).displayOnlyValue().withValues(all)")
        assertFalse("withInitialValue(first)" in output, output)
    }

    @Test fun `constructor cycle widgets capture initial values after their options and retain explicit button colors`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/client/gui/GuiGraphics.java", "package net.minecraft.client.gui; public class GuiGraphics {}")
        put(api, "net/minecraft/client/gui/Font.java", "package net.minecraft.client.gui; public class Font {}")
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public interface Component {}")
        put(api, "net/minecraft/client/gui/components/AbstractButton.java", """
            package net.minecraft.client.gui.components;
            public class AbstractButton {
                public void renderString(net.minecraft.client.gui.GuiGraphics g, net.minecraft.client.gui.Font font, int color) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/client/gui/components/CycleButton.java", """
            package net.minecraft.client.gui.components;
            public class CycleButton {
                public static class Builder<T> {
                    public Builder(java.util.function.Function<T, net.minecraft.network.chat.Component> label) {}
                    public Builder<T> withValues(T... values) { return this; }
                    public Builder<T> withInitialValue(T initial) { return this; }
                }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/OptionButton.java", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.components.CycleButton;
            import net.minecraft.client.gui.components.AbstractButton;
            class OptionButton extends AbstractButton {
                Font font;
                int color;
                Object make(java.util.function.Supplier<Boolean> source, Boolean[] options) {
                    return new CycleButton.Builder<Boolean>(value -> null).withValues(options).withInitialValue(source.get());
                }
                public void renderWidget(GuiGraphics g, int x, int y, float tick) {
                    this.renderString(g, font, color);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = com.github.javaparser.StaticJavaParser.parse(file.readText()).toString()
        assertContains(text, "java.util.List.<Boolean>of(options), source.get()")
        assertEquals(1, text.split("source.get()").size - 1)
        assertContains(text, "() -> initial")
        assertFalse("withInitialValue" in text)
        assertContains(text, "this.modporterButtonLabel(g, font, color)")
        assertContains(text, "graphics.centeredText(font, label, center, baseline, argb)")
        assertContains(text, "graphics.disableScissor()")
    }

    @Test fun `selection lists forward the original body and row geometry to the target hooks`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/client/gui/GuiGraphics.java", "package net.minecraft.client.gui; public class GuiGraphics {}")
        put(api, "net/minecraft/client/gui/components/ContainerObjectSelectionList.java", """
            package net.minecraft.client.gui.components;
            public class ContainerObjectSelectionList<E> {
                public abstract static class Entry<E> {
                    public abstract void render(net.minecraft.client.gui.GuiGraphics g, int i, int y, int x, int w, int h, int mx, int my, boolean over, float tick);
                }
            }
        """.trimIndent())
        val nested = put(source, "src/main/java/example/Options.java", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.ContainerObjectSelectionList;
            class Options extends ContainerObjectSelectionList<Options.Row> {
                abstract static class Row extends Entry<Row> {}
                abstract class Widget<V> extends Row {
                    @Override public void render(GuiGraphics g, int i, int y, int x, int w, int h, int mx, int my, boolean over, float tick) {
                        System.out.println(x + y + w + h);
                    }
                }
                class Toggle extends Widget<Boolean> {}
            }
        """.trimIndent())
        put(api, "net/minecraft/client/gui/components/ObjectSelectionList.java", """
            package net.minecraft.client.gui.components;
            import net.minecraft.client.gui.GuiGraphics;
            public class ObjectSelectionList<E> {
                public int getMaxScroll() { return 0; }
                public double getScrollAmount() { return 0; }
                protected int getMaxPosition() { return 0; }
                protected boolean isSelectedItem(int i) { return true; }
                protected void renderListBackground(GuiGraphics g) {}
                protected void renderListSeparators(GuiGraphics g) {}
                protected void renderSelection(GuiGraphics g, int t, int w, int h, int a, int b) {}
                protected void renderDecorations(GuiGraphics g, int x, int y) {}
                public static class Entry<E> {
                    public void render(GuiGraphics g, int i, int t, int l, int w, int h, int x, int y, boolean hover, float partial) {}
                }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Rows.java", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.ObjectSelectionList;
            public class Rows extends ObjectSelectionList<Rows.Cell> {
                @Override protected void renderListBackground(GuiGraphics g) { super.renderListBackground(g); }
                @Override protected void renderListSeparators(GuiGraphics g) {}
                @Override protected void renderDecorations(GuiGraphics g, int x, int y) {
                    int a = this.getMaxScroll() + this.getMaxPosition() - (int)this.getScrollAmount();
                }
                @Override protected void renderSelection(GuiGraphics g, int t, int w, int h, int a, int b) {}
                public class Cell extends ObjectSelectionList.Entry<Cell> {
                    @Override public void render(GuiGraphics g, int i, int t, int l, int w, int h, int x, int y, boolean hover, float partial) {
                        if (Rows.this.isSelectedItem(i)) System.out.println(t + l + w + h);
                    }
                }
            }
            class Other { int getMaxScroll() { return 1; } int retained() { return this.getMaxScroll(); } }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = com.github.javaparser.StaticJavaParser.parse(file.readText()).toString()
        val nestedText = nested.readText()
        assertEquals(1, nestedText.split("void extractContent(").size - 1, nestedText)
        assertContains(nestedText, "this.getContentHeight()")
        assertContains(nestedText, "System.out.println(x + y + w + h)")
        for (part in listOf("extractListBackground(", "super.extractListBackground(g)", "extractListSeparators(",
            "extractSelection(", "this.renderSelection(g, entry.getContentY()", "this.list.children().indexOf(this)",
            "this.getContentHeight()", "extractContent(", "this.maxScrollAmount()", "this.contentHeight() - 4",
            "this.scrollAmount()", "super.extractScrollbar(g, x, y)", "this.renderDecorations(g, x, y)",
            "java.util.Objects.equals(this.getSelected()", "System.out.println(t + l + w + h)", "return this.getMaxScroll()")) {
            assertContains(output, part)
        }
    }

    @Test fun `synchronous screenshot pixels and dynamic image registration retain native values`() {
        val (source, api) = fixture()
        mapOf(
            "com/mojang/blaze3d/pipeline/RenderTarget.java" to "package com.mojang.blaze3d.pipeline; public class RenderTarget {}",
            "com/mojang/blaze3d/platform/NativeImage.java" to "package com.mojang.blaze3d.platform; public class NativeImage { public int getPixelRGBA(int x, int y) { return 0; } }",
            "net/minecraft/client/Screenshot.java" to "package net.minecraft.client; public class Screenshot { public static com.mojang.blaze3d.platform.NativeImage takeScreenshot(com.mojang.blaze3d.pipeline.RenderTarget t) { return null; } }",
            "net/minecraft/client/renderer/texture/DynamicTexture.java" to "package net.minecraft.client.renderer.texture; public class DynamicTexture { public DynamicTexture(com.mojang.blaze3d.platform.NativeImage image) {} public DynamicTexture(int width, int height, boolean zero) {} }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public Object getItemHolder() { return null; } }",
            "net/minecraft/client/renderer/texture/TextureManager.java" to "package net.minecraft.client.renderer.texture; public class TextureManager { public Object register(String name, DynamicTexture image) { return null; } }"
        ).forEach { (path, code) -> put(api, path, code) }
        val file = put(source, "src/main/java/example/Images.java", """
            package example;
            import net.minecraft.client.Screenshot;
            import net.minecraft.client.renderer.texture.DynamicTexture;
            import net.minecraft.client.renderer.texture.TextureManager;
            import com.mojang.blaze3d.platform.NativeImage;
            import com.mojang.blaze3d.pipeline.RenderTarget;
            class Images {
                Object apply(RenderTarget target, TextureManager textures) {
                    NativeImage src = Screenshot.takeScreenshot(target);
                    int pixel = src.getPixelRGBA(1, 2);
                    DynamicTexture texture = new DynamicTexture(src);
                    DynamicTexture pixels = new DynamicTexture(16 * 4, 64, true);
                    Object holder = new net.minecraft.world.item.ItemStack().getItemHolder();
                    return textures.register("thumbnail", texture);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val code = com.github.javaparser.StaticJavaParser.parse(file.readText()).toString()
        assertContains(code, "LegacyClientImages.takeScreenshot(target)")
        assertContains(code, "net.minecraft.util.ARGB.toABGR(src.getPixel(1, 2))")
        assertContains(code, "new DynamicTexture(() -> \"dynamic\", src)")
        assertContains(code, "new DynamicTexture(\"dynamic\", 16 * 4, 64, true)")
        assertContains(code, ".typeHolder()")
        assertContains(code, "LegacyClientImages.register(textures, \"thumbnail\", texture)")
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyClientImages.java").readText()
        for (part in listOf("encoder.createFence()", "encoder.mapBuffer", "height - y - 1", "manager.register(id, texture)")) {
            assertContains(helper, part)
        }
    }

    @Test fun `guarded setup restores an orphan screen listener exactly once and respects manual and automatic owners`() {
        val (source, api) = fixture()
        mapOf(
            "net/neoforged/api/distmarker/Dist.java" to "package net.neoforged.api.distmarker; public enum Dist { CLIENT, DEDICATED_SERVER }",
            "net/neoforged/bus/api/IEventBus.java" to "package net.neoforged.bus.api; public interface IEventBus { <T> void addListener(java.util.function.Consumer<T> hook); }",
            "net/neoforged/fml/loading/FMLLoader.java" to "package net.neoforged.fml.loading; public class FMLLoader { public static net.neoforged.api.distmarker.Dist getDist(){ return null; } }",
            "net/neoforged/fml/event/lifecycle/FMLClientSetupEvent.java" to "package net.neoforged.fml.event.lifecycle; public class FMLClientSetupEvent {}",
            "net/neoforged/neoforge/client/event/RegisterMenuScreensEvent.java" to "package net.neoforged.neoforge.client.event; public class RegisterMenuScreensEvent {}"
        ).forEach { (path, body) -> put(api, path, body) }
        val clients = listOf("Orphan", "Manual", "Automatic", "Local")
        for (client in clients) {
            val annotation = if (client == "Automatic") "@net.neoforged.fml.common.EventBusSubscriber" else ""
            val event = if (client == "Local") "String" else "RegisterMenuScreensEvent"
            put(source, "src/main/java/example/$client.java", """
                package example;
                import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
                import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
                import net.neoforged.bus.api.SubscribeEvent;
                $annotation
                public class $client {
                    public static void start(FMLClientSetupEvent e) {}
                    @SubscribeEvent public static void screens($event e) {}
                }
            """.trimIndent())
        }
        val anchors = clients.joinToString("\n") { "bus.addListener(example.$it::start);" }
        val file = put(source, "src/main/java/example/Demo.java", """
            package example;
            import net.neoforged.bus.api.IEventBus;
            public class Demo {
                public Demo(IEventBus bus) {
                    if (net.neoforged.fml.loading.FMLLoader.getDist() == net.neoforged.api.distmarker.Dist.CLIENT) {
                        $anchors
                        bus.addListener(example.Manual::screens);
                    }
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = com.github.javaparser.StaticJavaParser.parse(file.readText())
        val guard = output.findFirst(com.github.javaparser.ast.stmt.IfStmt::class.java).orElseThrow()
        val calls = guard.thenStmt.toString()
        for (name in clients) {
            assertEquals(if (name in setOf("Orphan", "Manual")) 1 else 0,
                Regex("example\\.$name::screens").findAll(calls).count(), calls)
        }
    }

    @Test fun `nested registrations follow bound client sends and preserve server and mixed flows`() {
        val (source, api) = fixture()
        put(api, "net/neoforged/neoforge/network/PacketDistributor.java", """
            package net.neoforged.neoforge.network;
            import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
            public class PacketDistributor {
                public static void sendToPlayer(Object player, CustomPacketPayload payload, CustomPacketPayload... more) {}
                public static void sendToServer(CustomPacketPayload payload, CustomPacketPayload... more) {}
            }
        """.trimIndent())
        val types = listOf("Display", "Request", "Both", "Unknown")
        val declarations = types.joinToString("\n") { name -> """
            public static class $name implements CustomPacketPayload {
                public static final CustomPacketPayload.Type<$name> TYPE = null;
                public static final net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, $name> STREAM_CODEC = null;
            }""" }
        put(source, "src/main/java/example/serverbound/Messages.java", """
            package example.serverbound;
            import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
            public class Messages { $declarations }
        """.trimIndent())
        put(source, "src/main/java/example/Sender.java", """
            package example;
            import example.serverbound.Messages;
            import net.neoforged.neoforge.network.PacketDistributor;
            class Sender {
                void send(Object player) {
                    PacketDistributor.sendToPlayer(player, new Messages.Display());
                    PacketDistributor.sendToPlayer(player, new Messages.Both());
                    PacketDistributor.sendToServer(new Messages.Both());
                    PacketDistributor.sendToServer(new Messages.Request());
                    // PacketDistributor.sendToPlayer(player, new Messages.Unknown());
                }
            }
        """.trimIndent())
        val registrations = types.joinToString("\n") { name ->
            "r.playToServer(Messages.$name.TYPE, Messages.$name.STREAM_CODEC, (payload, context) -> {});"
        }
        val file = put(source, "src/main/java/example/Registry.java", """
            package example;
            import example.serverbound.*;
            import net.neoforged.neoforge.network.registration.PayloadRegistrar;
            class Registry {
                static void register(PayloadRegistrar r) { $registrations }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val printed = com.github.javaparser.StaticJavaParser.parse(file.readText()).toString()
        assertContains(printed, "r.playToClient(Messages.Display.TYPE,")
        for (name in types.drop(1)) assertContains(printed, "r.playToServer(Messages.$name.TYPE,")
    }

    @Test fun `loader utilities and payload registrations keep their routing`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Loader.java", """
            package example;
            import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
            import net.neoforged.fml.LogicalSide;
            import net.neoforged.fml.common.EventBusSubscriber;
            import net.neoforged.neoforge.common.util.LogicalSidedProvider;
            import net.neoforged.neoforge.common.util.TriState;
            import net.neoforged.neoforge.network.handling.DirectionalPayloadHandler;
            import net.neoforged.neoforge.network.registration.PayloadRegistrar;
            @EventBusSubscriber(modid = "example", bus = EventBusSubscriber.Bus.MOD)
            class Loader {
                record Ping() implements CustomPacketPayload {}
                static void handle(Ping payload, net.neoforged.neoforge.network.handling.IPayloadContext context) {}
                static void register(PayloadRegistrar registrar, CustomPacketPayload.Type<Ping> type, net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, Ping> codec) {
                    registrar.playBidirectional(type, codec, new DirectionalPayloadHandler<>((payload, context) -> { }, Loader::handle))
                        .playBidirectional(type, codec, Loader::handle);
                }
                static Object queue(TriState state) {
                    return state == TriState.FALSE ? null : LogicalSidedProvider.WORKQUEUE.get(LogicalSide.SERVER);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("@EventBusSubscriber(modid = \"example\")"), output)
        assertTrue(output.contains("java.util.Objects.requireNonNull(net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer()"), output)
        assertFalse(output.contains("import net.neoforged.neoforge.common.util.LogicalSidedProvider;"), output)
        assertTrue(output.contains("import net.minecraft.util.TriState;"), output)
        val helper = "com.modporter.generated.example.v2612.network.LegacyPayloadRegistration"
        assertTrue(output.replace(Regex("\\s+"), "").contains(
            "$helper.playBidirectional($helper.playBidirectional(registrar,type,codec,(payload,context)->{},Loader::handle),type,codec,Loader::handle)"), output)
        assertTrue(source.resolve("src/main/java/${helper.replace('.', '/')}.java").readText().contains("return registrar.playBidirectional(type, codec, serverSide, clientSide);"))
    }

    @Test fun `tri state order and bypassed entity saves fail closed`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Order.java", """
            package example;
            import net.neoforged.neoforge.common.util.TriState;
            class Order { int run(TriState state) { return state.ordinal(); } }
        """.trimIndent())
        put(source, "src/main/java/example/Saved.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            class Saved extends net.minecraft.world.entity.Entity {
                @Override public CompoundTag saveWithoutId(CompoundTag tag) { return super.saveWithoutId(tag); }
                CompoundTag copy(net.minecraft.world.entity.Entity other) { return other.saveWithoutId(new CompoundTag()); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.any { it.contains("TriState constant order differs") }, result.errors.joinToString())
        assertTrue(result.errors.any { it.contains("overrides saveWithoutId(CompoundTag)") }, result.errors.joinToString())
    }
}
