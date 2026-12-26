package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.JavaParser
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612ItemProvenance
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ContainerContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, path: String, value: String) = root.resolve(path).also { it.parent.createDirectories(); it.writeText(value) }

    @Test fun `item data in a forwarded saved data factory is bound to storage and the matching writer`() {
        val (_, api) = fixture()
        put(api, "net/minecraft/world/level/saveddata/SavedData.java", """
            package net.minecraft.world.level.saveddata;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.core.HolderLookup.Provider;
            public abstract class SavedData {
                public abstract CompoundTag save(CompoundTag tag, Provider provider);
                public static class Factory<T extends SavedData> {
                    public Factory(java.util.function.Supplier<T> create, java.util.function.BiFunction<CompoundTag, Provider, T> load) {}
                }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/storage/DimensionDataStorage.java", """
            package net.minecraft.world.level.storage;
            import net.minecraft.world.level.saveddata.SavedData;
            public class DimensionDataStorage {
                public <T extends SavedData> T computeIfAbsent(SavedData.Factory<T> factory, String name) { return null; }
            }
        """.trimIndent())
        for (variant in listOf("verified", "wrongKey", "otherCaller")) {
            val source = temp.resolve(variant).createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            val file = put(source, "src/main/java/example/Checklist.java", """
                package example;
                import net.minecraft.world.level.saveddata.SavedData;
                import net.minecraft.world.level.storage.DimensionDataStorage;
                import net.minecraft.core.HolderLookup.Provider;
                import net.minecraft.nbt.CompoundTag;
                import net.minecraft.world.item.ItemStack;
                public class Checklist extends SavedData {
                    private ItemStack stack;
                    static Checklist get(DimensionDataStorage storage, String id) {
                        return storage.computeIfAbsent(new SavedData.Factory<>(Checklist::new,
                            (tag, provider) -> Checklist.load(provider, tag, id)), id);
                    }
                    private static Checklist load(Provider provider, CompoundTag input, String id) {
                        Checklist result = new Checklist();
                        result.stack = ItemStack.parseOptional(provider, input.getCompound("item"));
                        return result;
                    }
                    ${if (variant == "otherCaller") "static Checklist fromNetwork(Provider p, CompoundTag external) { return load(p, external, \"x\"); }" else ""}
                    public CompoundTag save(CompoundTag tag, Provider provider) {
                        tag.put("${if (variant == "wrongKey") "wrong" else "item"}", stack.save(provider, new CompoundTag()));
                        return tag;
                    }
                }
            """.trimIndent())
            val result = pass(source, api)
            if (variant == "verified") {
                assertTrue(result.errors.isEmpty(), result.errors.joinToString())
                assertTrue(result.notes.any { "SavedData.Factory deserializer" in it.text }, result.notes.joinToString())
                assertFalse("ItemStack.parseOptional(provider," in file.readText())
            } else {
                assertTrue(result.errors.any { "proven item data provenance" in it }, "$variant: ${result.errors}")
            }
        }
    }

    @Test fun `paired item saves follow literal key overrides without allowing a colliding write`() {
        val (_, api) = fixture()
        put(api, "net/minecraft/world/level/block/entity/BlockEntity.java", """
            package net.minecraft.world.level.block.entity;
            import net.minecraft.core.HolderLookup.Provider;
            import net.minecraft.nbt.CompoundTag;
            public class BlockEntity {
                protected void loadAdditional(CompoundTag tag, Provider registry) {}
                protected void saveAdditional(CompoundTag tag, Provider registry) {}
            }
        """.trimIndent())
        fun run(name: String, childKey: String): com.modporter.core.pipeline.PassResult {
            val source = temp.resolve(name).createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            put(source, "src/main/java/example/Slot.java", """
                package example;
                import net.minecraft.core.HolderLookup.Provider;
                import net.minecraft.nbt.CompoundTag;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.level.block.entity.BlockEntity;
                class Slot extends BlockEntity {
                    ItemStack content;
                    protected String key() { return "Item"; }
                    @Override protected void loadAdditional(CompoundTag tag, Provider registry) {
                        super.loadAdditional(tag, registry);
                        content = ItemStack.parseOptional(registry, tag.getCompound(key()));
                    }
                    @Override protected void saveAdditional(CompoundTag tag, Provider registry) {
                        super.saveAdditional(tag, registry);
                        tag.put(key(), content.save(registry, new CompoundTag()));
                    }
                }
                class RecordPlayer extends Slot {
                    @Override protected String key() { return "DiscItem"; }
                    @Override protected void saveAdditional(CompoundTag tag, Provider registry) {
                        super.saveAdditional(tag, registry);
                        tag.putInt("$childKey", 1);
                    }
                }
            """.trimIndent())
            return pass(source, api)
        }
        val supported = run("paired-key", "ticks")
        assertTrue(supported.errors.isEmpty(), supported.errors.joinToString("\n"))
        assertTrue(supported.notes.any { "same source key selector pairs the item read and save" in it.text })
        val colliding = run("colliding-key", "DiscItem")
        assertTrue(colliding.errors.any { "no proven item data provenance" in it }, colliding.errors.joinToString("\n"))

        // Literal prefix key (`"Slot" + i`) pairs item loadAdditional and saveAdditional, while colliding prefix write refuses.
        fun runPrefix(name: String, extraKey: String): com.modporter.core.pipeline.PassResult {
            val source = temp.resolve(name).createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            put(source, "src/main/java/example/PrefixSlots.java", """
                package example;
                import net.minecraft.core.HolderLookup.Provider;
                import net.minecraft.nbt.CompoundTag;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.level.block.entity.BlockEntity;
                class PrefixSlots extends BlockEntity {
                    ItemStack[] items = new ItemStack[2];
                    @Override protected void loadAdditional(CompoundTag tag, Provider registry) {
                        super.loadAdditional(tag, registry);
                        for (int i = 0; i < 2; i++) {
                            items[i] = ItemStack.parseOptional(registry, tag.getCompound("Slot" + i));
                        }
                    }
                    @Override protected void saveAdditional(CompoundTag tag, Provider registry) {
                        super.saveAdditional(tag, registry);
                        tag.putInt("$extraKey", 1);
                        for (int i = 0; i < 2; i++) {
                            tag.put("Slot" + i, items[i].save(registry, new CompoundTag()));
                        }
                    }
                }
            """.trimIndent())
            return pass(source, api)
        }
        val prefixOk = runPrefix("paired-prefix", "Count")
        assertTrue(prefixOk.errors.isEmpty(), prefixOk.errors.joinToString("\n"))
        assertTrue(prefixOk.notes.any { "literal key prefix \"Slot\"" in it.text }, prefixOk.notes.joinToString("\n"))
        val prefixBad = runPrefix("colliding-prefix", "SlotExtra")
        assertTrue(prefixBad.errors.any { "no proven item data provenance" in it }, prefixBad.errors.joinToString("\n"))
    }

    @Test fun `a freshly written native registry id and unit count use the current item codec`() {
        val (source, api) = fixture()
        val compound = api.resolve("net/minecraft/nbt/CompoundTag.java")
        compound.writeText(compound.readText().trimEnd().dropLast(1) + """
            public void putString(String key, String value) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/core/registries/BuiltInRegistries.java", """
            package net.minecraft.core.registries;
            public class BuiltInRegistries {
                public static final Items ITEM = new Items();
                public static class Items {
                    public net.minecraft.resources.ResourceLocation getKey(Object item) { return null; }
                }
            }
        """.trimIndent())
        put(source, "src/main/java/example/ItemRead.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class ItemRead {
                ItemStack read(HolderLookup.Provider registry, Object item) {
                    var saved = new CompoundTag();
                    saved.putString("id", BuiltInRegistries.ITEM.getKey(item).toString());
                    saved.putInt("count", 1);
                    return ItemStack.parseOptional(registry, saved);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(result.notes.any { "native item registry id and a literal unit count" in it.text })
    }

    @Test fun `an inherited reader keeps the receiver bound across its virtual call`() {
        val (_, api) = fixture()
        fun migrate(name: String, networkReceiver: String): com.modporter.core.pipeline.PassResult {
            val source = temp.resolve(name).createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            put(source, "src/main/java/example/SharedReader.java", """
                package example;
                import net.minecraft.core.HolderLookup.Provider;
                import net.minecraft.nbt.CompoundTag;
                public class SharedReader {
                    public void readClient(Provider registries, CompoundTag tag) { this.read(registries, tag); }
                    protected void read(Provider registries, CompoundTag tag) {}
                }
            """.trimIndent())
            put(source, "src/main/java/example/OwnedReader.java", """
                package example;
                import net.minecraft.core.HolderLookup.Provider;
                import net.minecraft.nbt.CompoundTag;
                import net.minecraft.world.item.ItemStack;
                public class OwnedReader extends SharedReader {
                    @Override protected void read(Provider registries, CompoundTag tag) {
                        ItemStack.parseOptional(registries, tag.getCompound("OwnedStack"));
                    }
                    public void roundTrip(Provider registries, ItemStack stack) {
                        CompoundTag tag = new CompoundTag();
                        tag.put("OwnedStack", stack.save(registries, new CompoundTag()));
                        readClient(registries, tag);
                    }
                }
            """.trimIndent())
            put(source, "src/main/java/example/SiblingReader.java", """
                package example;
                import net.minecraft.core.HolderLookup.Provider;
                import net.minecraft.network.FriendlyByteBuf;
                public class SiblingReader extends SharedReader {
                    static void receive($networkReceiver reader, Provider registries, FriendlyByteBuf buffer) {
                        reader.readClient(registries, buffer.readNbt());
                    }
                }
            """.trimIndent())
            return pass(source, api)
        }
        val sibling = migrate("known-sibling", "SiblingReader")
        assertTrue(sibling.errors.isEmpty(), sibling.errors.joinToString())
        assertTrue(sibling.notes.any { "OwnedStack" in it.text && "unmarked item compounds are 1.21.1 data" in it.text })
        val shared = migrate("unknown-subtype", "SharedReader")
        assertTrue(shared.errors.any { "FriendlyByteBuf#readNbt" in it }, shared.errors.joinToString())
    }

    @Test fun `a block entity's inherited save reader checks writers of its actual holder family`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/level/block/entity/BlockEntity.java", """
            package net.minecraft.world.level.block.entity;
            import net.minecraft.core.HolderLookup.Provider;
            import net.minecraft.nbt.CompoundTag;
            public class BlockEntity {
                protected void loadAdditional(CompoundTag data, Provider registries) {}
                protected void saveAdditional(CompoundTag data, Provider registries) {}
                public CompoundTag getUpdateTag(Provider registries) { return new CompoundTag(); }
            }
        """.trimIndent())
        val original = """
            package example;
            import net.minecraft.core.HolderLookup.Provider;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.entity.BlockEntity;
            class SyncedHolder extends BlockEntity {
                @Override public CompoundTag getUpdateTag(Provider registries) { return writeClient(new CompoundTag(), registries); }
                public CompoundTag writeClient(CompoundTag data, Provider registries) { saveAdditional(data, registries); return data; }
            }
            class BaseHolder extends SyncedHolder {
                @Override protected void loadAdditional(CompoundTag data, Provider registries) { read(data, registries); }
                @Override protected final void saveAdditional(CompoundTag data, Provider registries) { write(data, false, registries); }
                @Override public final CompoundTag writeClient(CompoundTag data, Provider registries) { write(data, true, registries); return data; }
                protected void read(CompoundTag data, Provider registries) {}
                protected void write(CompoundTag data, boolean client, Provider registries) {}
            }
            class StackHolder extends BaseHolder {
                ItemStack stack;
                @Override protected void read(CompoundTag data, Provider registries) {
                    stack = ItemStack.parseOptional(registries, data.getCompound("Shared"));
                }
                @Override protected void write(CompoundTag data, boolean client, Provider registries) {
                    data.put("Shared", stack.save(registries, new CompoundTag()));
                }
            }
            class OtherHolder extends BaseHolder {
                @Override protected void write(CompoundTag data, boolean client, Provider registries) {
                    data.put("Shared", new CompoundTag());
                }
            }
            class OtherSubclass extends OtherHolder {
                @Override protected void write(CompoundTag data, boolean client, Provider registries) {
                    super.write(data, client, registries);
                }
            }
            class OtherCodec {
                java.util.function.Consumer<CompoundTag> encoder() { return this::write; }
                void write(CompoundTag data) {}
                void writeList(CompoundTag data) { data.put("Shared", new net.minecraft.nbt.ListTag()); }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/Holders.java", original)
        fun proof(): Neo2612ItemProvenance.Mode {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config))
            solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
            solver.add(ReflectionTypeSolver())
            val unit = JavaParser(config).parse(file).result.orElseThrow()
            val site = unit.findAll(MethodCallExpr::class.java).single { it.nameAsString == "parseOptional" }
            return Neo2612ItemProvenance(listOf(unit)).prove(source, unit, site, site.getArgument(1), null,
                Neo2612ItemProvenance.Shape.ITEM, solver).mode
        }
        assertEquals(Neo2612ItemProvenance.Mode.LEGACY, proof())

        val sameFamily = original.replace("class OtherHolder extends BaseHolder", "class OtherHolder extends StackHolder")
        file.writeText(sameFamily)
        val failed = assertFailsWith<IllegalArgumentException> { proof() }
        assertContains(failed.message.orEmpty(), "writes \"Shared\" without the item data marker")
        assertEquals(sameFamily, file.readText())

        val foreignUse = original.replace("class OtherHolder extends BaseHolder {", """class OtherHolder extends BaseHolder {
            public void supplied(CompoundTag foreign, Provider registries) { write(foreign, false, registries); }
        """.trimEnd())
        file.writeText(foreignUse)
        assertContains(assertFailsWith<IllegalArgumentException> { proof() }.message.orEmpty(), "writes \"Shared\" without the item data marker")

        val untyped = original.replace("data.getCompound(\"Shared\")", "(CompoundTag) data.get(\"Shared\")")
        file.writeText(untyped)
        assertContains(assertFailsWith<IllegalArgumentException> { proof() }.message.orEmpty(), "new net.minecraft.nbt.ListTag()")
    }

    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        val declarations = mapOf(
            "net/minecraft/nbt/Tag.java" to "package net.minecraft.nbt; public interface Tag {}",
            "net/minecraft/nbt/CompoundTag.java" to """
                package net.minecraft.nbt;
                public class CompoundTag implements Tag {
                    public Tag get(String key) { return null; }
                    public ListTag getList(String key, int type) { return new ListTag(); }
                    public CompoundTag getCompound(String key) { return new CompoundTag(); }
                    public Tag put(String key, Tag value) { return value; }
                    public void putInt(String key, int value) {}
                    public CompoundTag copy() { return this; }
                }
            """.trimIndent(),
            "net/minecraft/nbt/ListTag.java" to "package net.minecraft.nbt; public class ListTag implements Tag { public CompoundTag getCompound(int index) { return new CompoundTag(); } }",
            "net/minecraft/core/NonNullList.java" to "package net.minecraft.core; public class NonNullList<T> extends java.util.ArrayList<T> {}",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/core/component/DataComponentType.java" to "package net.minecraft.core.component; public class DataComponentType<T> {}",
            "net/minecraft/world/item/component/CustomData.java" to "package net.minecraft.world.item.component; public class CustomData { public static final CustomData EMPTY = new CustomData(); public net.minecraft.nbt.CompoundTag copyTag() { return new net.minecraft.nbt.CompoundTag(); } }",
            "net/minecraft/core/component/DataComponents.java" to "package net.minecraft.core.component; public class DataComponents { public static final DataComponentType<net.minecraft.world.item.component.CustomData> BLOCK_ENTITY_DATA = new DataComponentType<>(); " +
                "public static final DataComponentType<net.minecraft.world.item.component.CustomData> CUSTOM_DATA = new DataComponentType<>(); }",
            "net/minecraft/world/level/material/Fluid.java" to "package net.minecraft.world.level.material; public class Fluid {}",
            "net/neoforged/neoforge/fluids/FluidStack.java" to """
                package net.neoforged.neoforge.fluids;
                public final class FluidStack implements net.minecraft.core.component.DataComponentHolder {
                    public static final FluidStack EMPTY = new FluidStack(null, 0);
                    public FluidStack(net.minecraft.world.level.material.Fluid fluid, int amount) {}
                    public static java.util.Optional<FluidStack> parse(net.minecraft.core.HolderLookup.Provider registries, net.minecraft.nbt.Tag tag) { return java.util.Optional.empty(); }
                    public static FluidStack parseOptional(net.minecraft.core.HolderLookup.Provider registries, net.minecraft.nbt.CompoundTag tag) { return EMPTY; }
                    public net.minecraft.nbt.Tag save(net.minecraft.core.HolderLookup.Provider registries, net.minecraft.nbt.Tag prefix) { return prefix; }
                    public net.minecraft.nbt.Tag saveOptional(net.minecraft.core.HolderLookup.Provider registries) { return new net.minecraft.nbt.CompoundTag(); }
                    public FluidStack copy() { return this; }
                    public net.minecraft.world.level.material.Fluid getFluid() { return null; }
                }
            """.trimIndent(),
            "net/minecraft/network/FriendlyByteBuf.java" to """
                package net.minecraft.network;
                public class FriendlyByteBuf {
                    public net.minecraft.nbt.CompoundTag readNbt() { return null; }
                    public FriendlyByteBuf writeNbt(net.minecraft.nbt.Tag tag) { return this; }
                    public int readInt() { return 0; }
                    public FriendlyByteBuf writeInt(int value) { return this; }
                }
            """.trimIndent(),
            "net/minecraft/network/codec/StreamCodec.java" to """
                package net.minecraft.network.codec;
                public interface StreamCodec<B, V> {
                    interface Encoder<B, V> { void encode(B buffer, V value); }
                    interface Decoder<B, V> { V decode(B buffer); }
                    static <B, V> StreamCodec<B, V> of(Encoder<B, V> encoder, Decoder<B, V> decoder) { return null; }
                }
            """.trimIndent(),
            "net/minecraft/network/protocol/common/custom/CustomPacketPayload.java" to "package net.minecraft.network.protocol.common.custom; public interface CustomPacketPayload {}",
            "net/minecraft/network/syncher/EntityDataAccessor.java" to "package net.minecraft.network.syncher; public class EntityDataAccessor<T> {}",
            "net/minecraft/network/syncher/EntityDataSerializers.java" to "package net.minecraft.network.syncher; public class EntityDataSerializers { public static final Object COMPOUND_TAG = null; }",
            "net/minecraft/network/syncher/SynchedEntityData.java" to """
                package net.minecraft.network.syncher;
                public class SynchedEntityData {
                    public static <T> EntityDataAccessor<T> defineId(Class<?> owner, Object serializer) { return new EntityDataAccessor<>(); }
                    public <T> T get(EntityDataAccessor<T> accessor) { return null; }
                    public <T> void set(EntityDataAccessor<T> accessor, T value) {}
                    public static class Builder { public <T> Builder define(EntityDataAccessor<T> accessor, T value) { return this; } }
                }
            """.trimIndent(),
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public abstract class Entity {
                    protected final net.minecraft.network.syncher.SynchedEntityData entityData = new net.minecraft.network.syncher.SynchedEntityData();
                    protected abstract void defineSynchedData(net.minecraft.network.syncher.SynchedEntityData.Builder builder);
                    protected abstract void readAdditionalSaveData(net.minecraft.nbt.CompoundTag tag);
                    protected abstract void addAdditionalSaveData(net.minecraft.nbt.CompoundTag tag);
                    public net.minecraft.core.HolderLookup.Provider registryAccess() { return null; }
                }
            """.trimIndent(),
            "net/minecraft/core/component/DataComponentHolder.java" to "package net.minecraft.core.component; public interface DataComponentHolder { default <T> T getOrDefault(DataComponentType<T> type, T fallback) { return fallback; } }",
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                public class ItemStack implements net.minecraft.core.component.DataComponentHolder {
                    public static ItemStack parseOptional(net.minecraft.core.HolderLookup.Provider registries, net.minecraft.nbt.CompoundTag tag) { return new ItemStack(); }
                    public net.minecraft.nbt.Tag save(net.minecraft.core.HolderLookup.Provider registries, net.minecraft.nbt.Tag tag) { return tag; }
                }
            """.trimIndent(),
            "net/minecraft/world/ContainerHelper.java" to """
                package net.minecraft.world;
                public class ContainerHelper {
                    public static void loadAllItems(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> stacks, net.minecraft.core.HolderLookup.Provider registries) {}
                    public static net.minecraft.nbt.CompoundTag saveAllItems(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> stacks, net.minecraft.core.HolderLookup.Provider registries) { return tag; }
                }
            """.trimIndent(),
            "net/minecraft/world/level/block/entity/BlockEntity.java" to """
                package net.minecraft.world.level.block.entity;
                public class BlockEntity { public net.minecraft.nbt.CompoundTag saveWithFullMetadata(net.minecraft.core.HolderLookup.Provider registries) { return new net.minecraft.nbt.CompoundTag(); } }
            """.trimIndent(),
            "net/minecraft/world/level/block/entity/ChestBlockEntity.java" to
                "package net.minecraft.world.level.block.entity; public class ChestBlockEntity extends BlockEntity {}"
        )
        declarations.forEach { (path, value) -> put(api, path, value) }
        return source to api
    }

    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `container helpers preserve input arguments and inherited component access`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Handler.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.core.component.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            import net.minecraft.world.ContainerHelper;
            class Handler {
                void read(ItemStack stack, NonNullList<ItemStack> items, HolderLookup.Provider registries) {
                    CompoundTag tag = stack.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, CustomData.EMPTY).copyTag();
                    ContainerHelper.saveAllItems(tag, items, registries);
                    ContainerHelper.saveAllItems(stack.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, CustomData.EMPTY).copyTag(), items, registries);
                    CompoundTag own = new CompoundTag();
                    ContainerHelper.saveAllItems(own, items, registries);
                    ContainerHelper.loadAllItems(own, items, registries);
                    ItemStack parsed = ItemStack.parseOptional(registries, own.getList("Items", 10).getCompound(0));
                    parsed.save(registries, tag);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("LegacyNbt.blockEntityTag(stack)"), output)
        assertTrue(output.contains("LegacyNbt.loadAllItems(own, items, registries)"), output)
        assertTrue(output.contains("LegacyNbt.saveAllItems(tag, items, registries)"), output)
        assertTrue(output.contains("LegacyNbt.saveAllItems(com.modporter.generated.example.v2612.nbt.LegacyNbt.blockEntityTag(stack), items, registries)"), output)
        assertTrue(output.contains("LegacyNbt.parseOptionalItem(registries, "), output)
        assertTrue(output.contains("LegacyNbt.saveItem(parsed, registries, tag)"), output)
        // Each read names its provenance proof in the report.
        assertTrue(result.notes.any { it.section == "26.1.2 item data provenance" && "every project write of \"Items\" marks its items" in it.text }, result.notes.joinToString())
    }

    @Test fun `item data stored on a stack's block entity data follows its block entity type at run time`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Tooltip.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.core.component.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            import net.minecraft.world.ContainerHelper;
            class Tooltip {
                void read(ItemStack stack, NonNullList<ItemStack> items, HolderLookup.Provider registries) {
                    CompoundTag tag = stack.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, CustomData.EMPTY).copyTag();
                    ContainerHelper.loadAllItems(tag, items, registries);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("LegacyNbt.loadAllItems(tag, items, registries, com.modporter.generated.example.v2612.nbt.LegacyNbt.blockEntityDataVersion(stack))"),
            file.readText())
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/nbt/LegacyNbt.java").readText()
        assertTrue(helper.contains("private static final String MOD_ID = \"example\";") && helper.contains("public static int blockEntityDataVersion(ItemStack stack)"), helper)
        // Another mod's block entity data is read in the 26.1.2 format, as a native 26.1.2 reader does (never a run-time throw),
        // and the site's report note says so.
        val version = helper.substringAfter("public static int blockEntityDataVersion(ItemStack stack)").substringBefore("\n    }")
        assertFalse("throw" in version, version)
        assertTrue(version.trimEnd().endsWith("return currentDataVersion();"), version)
        assertTrue(result.notes.any { it.section == "26.1.2 item data provenance" && "another mod's types: read in the 26.1.2 format" in it.text }, result.notes.joinToString())
        // A stack whose components the method changes before the read has no single writer type.
        val source2 = temp.resolve("second/input").createDirectories()
        put(source2, "gradle.properties", "mod_id=example\n")
        put(source2, "src/main/java/example/Tooltip.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.core.component.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            import net.minecraft.world.ContainerHelper;
            class Tooltip {
                void read(ItemStack stack, ItemStack other, NonNullList<ItemStack> items, HolderLookup.Provider registries) {
                    CompoundTag tag = stack.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, CustomData.EMPTY).copyTag();
                    stack = other;
                    ContainerHelper.loadAllItems(tag, items, registries);
                }
            }
        """.trimIndent())
        val failed = pass(source2, api)
        assertTrue(failed.errors.any { "has no proven item data provenance" in it && "not a stable local or parameter" in it }, failed.errors.joinToString())
    }

    @Test fun `Catnip compound list callbacks carry the proven item data of each entry`() {
        val (source, api) = fixture()
        put(api, "net/createmod/catnip/nbt/NBTHelper.java", """
            package net.createmod.catnip.nbt;
            import java.util.function.*;
            import net.minecraft.nbt.*;
            public class NBTHelper {
                public static <T> ListTag writeCompoundList(Iterable<T> values, Function<T, CompoundTag> save) { return new ListTag(); }
                public static void iterateCompoundList(ListTag values, Consumer<CompoundTag> read) {}
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Archive.java", """
            package example;
            import java.util.*;
            import net.createmod.catnip.nbt.NBTHelper;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class Archive {
                void relay(List<ItemStack> source, List<ItemStack> destination, HolderLookup.Provider registries) {
                    CompoundTag tag = new CompoundTag();
                    tag.put("SavedItemCopies", NBTHelper.writeCompoundList(source, stack -> (CompoundTag) stack.save(registries, new CompoundTag())));
                    NBTHelper.iterateCompoundList(tag.getList("SavedItemCopies", 10), value -> destination.add(ItemStack.parseOptional(registries, value)));
                    Wrapped wrapped = new Wrapped(source.get(0));
                    tag.put("WrappedItem", wrapped.serializeNBT(registries));
                    destination.add(ItemStack.parseOptional(registries, tag.getCompound("WrappedItem")));
                }
            }
            class Wrapped {
                private final ItemStack held;
                Wrapped(ItemStack held) { this.held = held; }
                CompoundTag serializeNBT(HolderLookup.Provider registries) {
                    return (CompoundTag) held.save(registries, new CompoundTag());
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertContains(output, "LegacyNbt.saveItem(stack, registries, new CompoundTag())")
        assertContains(output, "LegacyNbt.parseOptionalItem(registries, value)")
        assertContains(output, "LegacyNbt.saveItem(held, registries, new CompoundTag())")
    }

    @Test fun `an entity spawn NBT read carries its source writer's compound through the buffer`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/network/FriendlyByteBuf.java", """
            package net.minecraft.network;
            import net.minecraft.nbt.*;
            public class FriendlyByteBuf {
                public CompoundTag readNbt() { return null; }
                public FriendlyByteBuf writeNbt(Tag tag) { return this; }
                public int writerIndex() { return 0; }
                public FriendlyByteBuf writerIndex(int position) { return this; }
            }
        """.trimIndent())
        put(api, "net/minecraft/network/RegistryFriendlyByteBuf.java", "package net.minecraft.network; public class RegistryFriendlyByteBuf extends FriendlyByteBuf {}")
        put(api, "net/neoforged/neoforge/entity/IEntityWithComplexSpawn.java", """
            package net.neoforged.neoforge.entity;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            public interface IEntityWithComplexSpawn {
                void writeSpawnData(RegistryFriendlyByteBuf output);
                void readSpawnData(RegistryFriendlyByteBuf input);
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Cargo.java", """
            package example;
            import net.minecraft.network.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.entity.IEntityWithComplexSpawn;
            abstract class Cargo extends Entity implements IEntityWithComplexSpawn {
                ItemStack held;
                @Override public void writeSpawnData(RegistryFriendlyByteBuf output) {
                    CompoundTag payload = new CompoundTag();
                    payload.put("HeldCargo", held.save(this.registryAccess(), new CompoundTag()));
                    encode(payload, output);
                }
                @Override public void readSpawnData(RegistryFriendlyByteBuf input) {
                    CompoundTag payload = input.readNbt();
                    if (payload != null) held = ItemStack.parseOptional(this.registryAccess(), payload.getCompound("HeldCargo"));
                }
                private static final int LIMIT = 1024;
                private static void encode(CompoundTag payload, FriendlyByteBuf output) {
                    int before = output.writerIndex();
                    output.writeNbt(payload);
                    if (output.writerIndex() > Cargo.LIMIT) {
                        output.writerIndex(before);
                        output.writeNbt(null);
                    }
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertContains(file.readText(), "LegacyNbt.parseOptionalItem(this.registryAccess(),")
        assertTrue(result.notes.any { "entity spawn round trip: Cargo#writeSpawnData" in it.text && "size-limit rollback sends null" in it.text })
    }

    @Test fun `stream elements of a custom data list are traced to their list`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/core/component/DataComponents.java", "package net.minecraft.core.component; public class DataComponents { " +
            "public static final DataComponentType<net.minecraft.world.item.component.CustomData> BLOCK_ENTITY_DATA = new DataComponentType<>(); " +
            "public static final DataComponentType<net.minecraft.world.item.component.CustomData> CUSTOM_DATA = new DataComponentType<>(); }")
        put(api, "net/minecraft/nbt/ListTag.java", "package net.minecraft.nbt; public class ListTag implements Tag { public CompoundTag getCompound(int index) { return new CompoundTag(); } " +
            "public java.util.stream.Stream<Tag> stream() { return java.util.stream.Stream.empty(); } public boolean add(Tag tag) { return true; } }")
        val file = put(source, "src/main/java/example/Bundle.java", """
            package example;
            import java.util.stream.Stream;
            import net.minecraft.core.*;
            import net.minecraft.core.component.*;
            import net.minecraft.nbt.*;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            class Bundle {
                Stream<ItemStack> read(ItemStack bundle, HolderLookup.Provider registries) {
                    CompoundTag root = bundle.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
                    ListTag list = root.getList("Items", 10);
                    return list.stream().map(CompoundTag.class::cast).map(tag -> ItemStack.parseOptional(registries, tag));
                }
                void write(ItemStack stack, CompoundTag root, HolderLookup.Provider registries) {
                    ListTag list = new ListTag();
                    CompoundTag entry = new CompoundTag();
                    stack.save(registries, entry);
                    list.add(entry);
                    root.put("Items", list);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("LegacyNbt.parseOptionalItem(registries, tag)"), file.readText())
    }

    @Test fun `a key the project also writes without the item marker fails closed`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Mixed.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class Mixed {
                void write(CompoundTag tag, CompoundTag raw) { tag.put("Held", raw); }
                ItemStack read(HolderLookup.Provider registries) {
                    CompoundTag tag = new CompoundTag();
                    return ItemStack.parseOptional(registries, tag.getCompound("Held"));
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.any { "writes \"Held\" without the item data marker" in it }, result.errors.joinToString())
    }

    @Test fun `local compound assignments on both branches must prove item provenance`() {
        val (_, api) = fixture()
        for (unknown in listOf(false, true)) {
            val source = temp.resolve("local-branches-$unknown").createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            val other = if (unknown) "network.readNbt()" else "new CompoundTag()"
            val original = """
                package example;
                import net.minecraft.core.HolderLookup;
                import net.minecraft.nbt.CompoundTag;
                import net.minecraft.network.FriendlyByteBuf;
                import net.minecraft.world.item.ItemStack;
                class Branches {
                    void write(CompoundTag destination, ItemStack item, HolderLookup.Provider registries) {
                        destination.put("Held", item.save(registries, new CompoundTag()));
                    }
                    ItemStack read(boolean legacy, FriendlyByteBuf network, HolderLookup.Provider registries) {
                        CompoundTag selected;
                        if (legacy) selected = new CompoundTag();
                        else selected = $other;
                        return ItemStack.parseOptional(registries, selected.getCompound("Held"));
                    }
                }
            """.trimIndent()
            val file = put(source, "src/main/java/example/Branches.java", original)
            val result = pass(source, api)
            if (unknown) {
                assertTrue(result.errors.any { "readNbt" in it && "proven item data provenance" in it }, result.errors.joinToString())
                assertEquals(original, file.readText())
            } else {
                assertTrue(result.errors.isEmpty(), result.errors.joinToString())
                assertContains(file.readText(), "LegacyNbt.parseOptionalItem(registries, selected.getCompoundOrEmpty(\"Held\"))")
            }
        }
    }

    @Test fun `data a vanilla block entity just saved is read without the 1_21_1 fixer`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Copy.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.ContainerHelper;
            import net.minecraft.world.level.block.entity.ChestBlockEntity;
            class Copy {
                void copy(ChestBlockEntity chest, NonNullList<ItemStack> items, HolderLookup.Provider registries) {
                    ContainerHelper.loadAllItems(chest.saveWithFullMetadata(registries), items, registries);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("LegacyNbt.loadAllCurrentItems(chest.saveWithFullMetadata(registries), items, registries)"), file.readText())
    }

    @Test fun `a project method's compound is proven through every project caller`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Store.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.ContainerHelper;
            class Store {
                CompoundTag field = new CompoundTag();
                static void read(CompoundTag tag, NonNullList<ItemStack> items, HolderLookup.Provider registries) {
                    ContainerHelper.loadAllItems(tag.getCompound("Inventory"), items, registries);
                }
                void fresh(NonNullList<ItemStack> items, HolderLookup.Provider registries) {
                    CompoundTag inventory = new CompoundTag();
                    ContainerHelper.saveAllItems(inventory, items, registries);
                    CompoundTag tag = new CompoundTag();
                    tag.put("Inventory", inventory);
                    read(tag, items, registries);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("LegacyNbt.loadAllItems(tag.getCompoundOrEmpty(\"Inventory\"), items, registries)"), file.readText())
        // A caller passing a field (whose writers are not proven) makes the read fail closed.
        val source2 = temp.resolve("second/input").createDirectories()
        put(source2, "gradle.properties", "mod_id=example\n")
        put(source2, "src/main/java/example/Store.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.ContainerHelper;
            class Store {
                CompoundTag field = new CompoundTag();
                static void read(CompoundTag tag, NonNullList<ItemStack> items, HolderLookup.Provider registries) {
                    ContainerHelper.loadAllItems(tag, items, registries);
                }
                void use(NonNullList<ItemStack> items, HolderLookup.Provider registries) { read(this.field, items, registries); }
            }
        """.trimIndent())
        val failed = pass(source2, api)
        assertTrue(failed.errors.any { "has no proven item data provenance" in it && "`this.field` is a non-private field" in it }, failed.errors.joinToString())
    }

    @Test fun `fluid stack reads upgrade unmarked components from 1_21_1 only where every writer is the port's marked save`() {
        val (source, api) = fixture()
        put(api, "net/createmod/catnip/nbt/NBTHelper.java", """
            package net.createmod.catnip.nbt;
            import java.util.function.Consumer;
            import java.util.function.Function;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.nbt.ListTag;
            public class NBTHelper {
                public static <T> ListTag writeCompoundList(Iterable<T> values, Function<T, CompoundTag> save) { return new ListTag(); }
                public static void iterateCompoundList(ListTag values, Consumer<CompoundTag> read) {}
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Tube.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            import net.minecraft.world.level.material.Fluid;
            import net.neoforged.neoforge.fluids.FluidStack;
            class Tube {
                static FluidStack get(ItemStack stack, HolderLookup.Provider registries) {
                    CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
                    return FluidStack.parseOptional(registries, tag.getCompound("fluid"));
                }
                static void set(CompoundTag tag, Fluid fluid, HolderLookup.Provider registries) {
                    FluidStack stack = new FluidStack(fluid, 100);
                    tag.put("fluid", fluid == null ? FluidStack.EMPTY.saveOptional(registries) : stack.copy().save(registries, new CompoundTag()));
                }
            }
        """.trimIndent())
        // A stack held in a field may carry data components from any fluid handler: the port's write marks it (option a).
        put(source, "src/main/java/example/Pool.java", """
            package example;
            import java.util.List;
            import net.createmod.catnip.nbt.NBTHelper;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.neoforged.neoforge.fluids.FluidStack;
            class Pool extends BlockEntity {
                private FluidStack fluid = FluidStack.EMPTY;
                private final List<FluidStack> overflow = new java.util.ArrayList<>();
                void fill(FluidStack resource) { fluid = resource.copy(); }
                protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
                    tag.put("PoolFluid", fluid.saveOptional(registries));
                    tag.put("Overflow", NBTHelper.writeCompoundList(overflow, entry -> CompoundTag.class.cast(entry.saveOptional(registries))));
                }
                protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
                    fluid = FluidStack.parseOptional(registries, tag.getCompound("PoolFluid"));
                    NBTHelper.iterateCompoundList(tag.getList("Overflow", 10), entry -> overflow.add(FluidStack.parseOptional(registries, entry)));
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("LegacyFluidNbt.parseOptional(registries, tag.getCompoundOrEmpty(\"fluid\"))"), output)
        assertTrue(output.contains("LegacyFluidNbt.saveOptional(FluidStack.EMPTY, registries)"), output)
        assertTrue(output.contains("LegacyFluidNbt.save(stack.copy(), registries, new CompoundTag())"), output)
        val pool = source.resolve("src/main/java/example/Pool.java").readText()
        assertTrue(pool.contains("LegacyFluidNbt.parseOptional(registries, tag.getCompoundOrEmpty(\"PoolFluid\"))"), pool)
        assertContains(pool, "LegacyFluidNbt.parseOptional(registries, entry)")
        assertContains(pool, "LegacyFluidNbt.saveOptional(entry, registries)")
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/nbt/LegacyFluidNbt.java").readText()
        // The generated reads upgrade an unmarked compound's components through the vanilla DATA_COMPONENTS fixer chain from
        // 1.21.1, and the writes mark what they save (the chain's equality with the item stack fixer: data round 6 probe).
        for (expected in listOf("Tried to load invalid fluid", "References.DATA_COMPONENTS", "new com.mojang.serialization.Dynamic<>(NbtOps.INSTANCE, components), version, current)",
                "LEGACY_DATA_VERSION = 3955", "\"modporter:data_version\"", "return mark(FluidStack.CODEC.encode(", "parseOptionalCurrent", "4649 TridentAnimationFix"))
            assertTrue(helper.contains(expected), expected)
        assertTrue(result.notes.any { it.section == "26.1.2 fluid data provenance" && "DATA_COMPONENTS fixer from 3955" in it.text &&
            "the port saves marked" in it.text && "PoolFluid" in it.text }, result.notes.joinToString())
        // A key some project code fills from a codec the port does not mark fails closed.
        val source2 = temp.resolve("second/input").createDirectories()
        put(source2, "gradle.properties", "mod_id=example\n")
        put(source2, "src/main/java/example/Pool.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.neoforged.neoforge.fluids.FluidStack;
            class Pool extends BlockEntity {
                private FluidStack fluid = FluidStack.EMPTY;
                protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) { tag.put("PoolFluid", saveWithFullMetadata(registries)); }
                protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) { fluid = FluidStack.parseOptional(registries, tag.getCompound("PoolFluid")); }
            }
        """.trimIndent())
        val failed = pass(source2, api)
        assertTrue(failed.errors.any { "has no proven fluid data provenance" in it && "the project writes \"PoolFluid\"" in it }, failed.errors.joinToString())
    }

    @Test fun `fluid compounds of synched entity data take the port's saves, an unchanged default and their own earlier writes`() {
        val (source, api) = fixture()
        val entity = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.syncher.EntityDataAccessor;
            import net.minecraft.network.syncher.EntityDataSerializers;
            import net.minecraft.network.syncher.SynchedEntityData;
            import net.minecraft.world.entity.Entity;
            import net.neoforged.neoforge.fluids.FluidStack;
            public class Blob extends Entity {
                private static final EntityDataAccessor<CompoundTag> DATA_FLUID = SynchedEntityData.defineId(Blob.class, EntityDataSerializers.COMPOUND_TAG);
                public void setFluid(FluidStack fluid) {
                    CompoundTag tag = (CompoundTag) fluid.saveOptional(this.registryAccess());
                    entityData.set(DATA_FLUID, tag);
                }
                public FluidStack getFluid() { return FluidStack.parseOptional(this.registryAccess(), entityData.get(DATA_FLUID)); }
                protected void defineSynchedData(SynchedEntityData.Builder builder) { builder.define(DATA_FLUID, new CompoundTag()); }
                protected void readAdditionalSaveData(CompoundTag tag) { entityData.set(DATA_FLUID, tag.getCompound("fluid")); }
                protected void addAdditionalSaveData(CompoundTag tag) { tag.put("fluid", entityData.get(DATA_FLUID).copy()); }
            }
        """.trimIndent()
        val blob = put(source, "src/main/java/example/Blob.java", entity)
        // Item custom data under the same key, written by a save and by nothing else of its holder.
        put(source, "src/main/java/example/Tube.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;
            import net.minecraft.world.level.material.Fluid;
            import net.neoforged.neoforge.fluids.FluidStack;
            class Tube {
                static FluidStack get(ItemStack stack, HolderLookup.Provider registries) {
                    CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
                    return FluidStack.parseOptional(registries, tag.getCompound("fluid"));
                }
                static void set(CompoundTag tag, Fluid fluid, HolderLookup.Provider registries) {
                    tag.put("fluid", (CompoundTag) new FluidStack(fluid, 100).save(registries, new CompoundTag()));
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = blob.readText()
        assertTrue(output.contains("LegacyFluidNbt.parseOptional(this.registryAccess(), entityData.get(DATA_FLUID))"), output)
        assertTrue(output.contains("LegacyFluidNbt.saveOptional(fluid, this.registryAccess())"), output)
        // 1.21.1 EntityDataSerializers.COMPOUND_TAG, removed in 26.1.2: the generated serializer this mod registers.
        assertTrue(output.contains("SynchedEntityData.defineId(Blob.class, com.modporter.generated.example.v2612.nbt.LegacyEntityDataSerializers.COMPOUND_TAG)"), output)
        val serializers = source.resolve("src/main/java/com/modporter/generated/example/v2612/nbt/LegacyEntityDataSerializers.java").readText()
        for (expected in listOf("@EventBusSubscriber(modid = \"example\")", "return ByteBufCodecs.TRUSTED_COMPOUND_TAG;", "return value.copy();",
                "event.register(NeoForgeRegistries.Keys.ENTITY_DATA_SERIALIZERS", "Identifier.fromNamespaceAndPath(\"example\", \"legacy_compound_tag\")"))
            assertTrue(serializers.contains(expected), expected)
        assertTrue(result.notes.any { it.section == "26.1.2 fluid data provenance" && "Blob.java" in it.text && "defaults to `new CompoundTag()`" in it.text &&
            "the value read back from \"fluid\" of the same holder" in it.text }, result.notes.joinToString())
        // A get that lets project code change the synched compound, or a save held in a local the project changes, fails closed.
        for ((name, edited, reason) in listOf(
            Triple("changed", entity.replace("public FluidStack getFluid() {", "void top() { entityData.get(DATA_FLUID).putInt(\"amount\", 1); }\n    public FluidStack getFluid() {"),
                "every get of it only copies it"),
            Triple("local", entity.replace("entityData.set(DATA_FLUID, tag);", "tag.putInt(\"amount\", 1);\n        entityData.set(DATA_FLUID, tag);"), "may change it"))) {
            val other = temp.resolve("$name/input").createDirectories()
            put(other, "gradle.properties", "mod_id=example\n")
            put(other, "src/main/java/example/Blob.java", edited)
            val failed = pass(other, api)
            assertTrue(failed.errors.any { "has no proven fluid data provenance" in it && (reason in it || name == "changed") }, "$name: " + failed.errors.joinToString())
        }
    }

    @Test fun `a linked library ancestor is transparent only when its 26_1_2 bytecode declares no data method`() {
        val (_, api) = fixture()
        put(api, "example/lib/SyncedBlockEntity.java", "package example.lib; public class SyncedBlockEntity extends net.minecraft.world.level.block.entity.BlockEntity {}")
        val board = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            public class Board extends example.lib.SyncedBlockEntity {
                private ItemStack held;
                protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) { tag.put("held", held.save(registries, new CompoundTag())); }
                protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) { held = ItemStack.parseOptional(registries, tag.getCompound("held")); }
            }
        """.trimIndent()
        fun library(name: String, method: String?): Path {
            // The class file the ported library jar holds (only its declarations matter to the check).
            val file = javassist.bytecode.ClassFile(false, "example.lib.SyncedBlockEntity", "net.minecraft.world.level.block.entity.BlockEntity")
            file.addMethod(javassist.bytecode.MethodInfo(file.constPool, "inventoryChanged", "()V").also { it.accessFlags = javassist.bytecode.AccessFlag.PROTECTED })
            if (method != null) file.addMethod(javassist.bytecode.MethodInfo(file.constPool, method.substringBefore('('), "(" + method.substringAfter('('))
                .also { it.accessFlags = javassist.bytecode.AccessFlag.PUBLIC })
            val bytes = java.io.ByteArrayOutputStream().also { file.write(java.io.DataOutputStream(it)) }.toByteArray()
            val jar = temp.resolve("$name-lib.jar")
            java.util.zip.ZipOutputStream(jar.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("example/lib/SyncedBlockEntity.class")); zip.write(bytes); zip.closeEntry()
            }
            return jar
        }
        fun port(name: String, jar: Path?): com.modporter.core.pipeline.PassResult {
            val source = temp.resolve("$name/input").createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            put(source, "src/main/java/example/Board.java", board)
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            val nbt = com.modporter.rules.neoforge1211to2612.Neo2612NbtContracts().apply { if (jar != null) libraries = listOf(listOf("example.lib.") to jar) }
            return Neo2612ApiTypesPass(context, { config }, { solver }, nbt = nbt).apply(source)
        }
        val transparent = port("plain", library("plain", null))
        assertTrue(transparent.errors.isEmpty(), transparent.errors.joinToString())
        assertTrue(transparent.notes.any { "the linked library ancestors of Board are transparent: example.lib.SyncedBlockEntity (plain-lib.jar)" in it.text &&
            "BlockEntity writes no item data under \"held\"" in it.text }, transparent.notes.joinToString())
        val overriding = port("override", library("override", "getUpdateTag(Ljava/lang/Object;)Ljava/lang/Object;"))
        assertTrue(overriding.errors.any { "whose 26.1.2 bytecode (override-lib.jar) declares getUpdateTag(Ljava/lang/Object;)Ljava/lang/Object;" in it }, overriding.errors.joinToString())
        val unlinked = port("unlinked", null)
        assertTrue(unlinked.errors.any { "extends example.lib.SyncedBlockEntity, whose 26.1.2 item data keys are not evidenced" in it }, unlinked.errors.joinToString())
        val missing = port("missing", library("missing", null).also { java.util.zip.ZipOutputStream(it.outputStream()).use { zip -> zip.putNextEntry(java.util.zip.ZipEntry("other.txt")); zip.closeEntry() } })
        assertTrue(missing.errors.any { "which its 26.1.2 jar missing-lib.jar does not hold" in it }, missing.errors.joinToString())
    }

    @Test fun `a linked library update tag and packet pass only in exactly the vanilla shape, and block entity components stay vanilla data`() {
        val (_, api) = fixture()
        put(api, "example/lib/SyncedBlockEntity.java", "package example.lib; public class SyncedBlockEntity extends net.minecraft.world.level.block.entity.BlockEntity {}")
        val board = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            public class Board extends example.lib.SyncedBlockEntity {
                private ItemStack held;
                protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) { tag.put("held", held.save(registries, new CompoundTag())); }
                protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) { held = ItemStack.parseOptional(registries, tag.getCompound("held")); }
            }
        """.trimIndent()
        val self = "example.lib.SyncedBlockEntity"
        val provider = "(Lnet/minecraft/core/HolderLookup\$Provider;)Lnet/minecraft/nbt/CompoundTag;"
        val packet = "Lnet/minecraft/network/protocol/game/ClientboundBlockEntityDataPacket;"
        // MMLib 1.3.16 SyncedBlockEntity as javac compiled it for 26.1.2 (javap of the port candidate): getUpdateTag, the
        // covariant getUpdatePacket and its synthetic bridge.
        fun library(name: String, tagOwner: String = self, tagMethod: String = "saveWithoutMetadata", tagPadding: Boolean = false,
                    bridge: Boolean = true, bridgeTarget: String = "getUpdatePacket"): Path {
            val file = javassist.bytecode.ClassFile(false, self, "net.minecraft.world.level.block.entity.BlockEntity")
            val pool = file.constPool
            fun method(name: String, descriptor: String, flags: Int, stack: Int, locals: Int, body: javassist.bytecode.Bytecode.() -> Unit) =
                file.addMethod(javassist.bytecode.MethodInfo(pool, name, descriptor).also { info ->
                    info.accessFlags = flags
                    info.codeAttribute = javassist.bytecode.Bytecode(pool, stack, locals).apply(body).toCodeAttribute()
                })
            method("getUpdateTag", provider, javassist.bytecode.AccessFlag.PUBLIC, 2, 2) {
                addAload(0); addAload(1); addInvokevirtual(tagOwner, tagMethod, provider)
                if (tagPadding) { addOpcode(javassist.bytecode.Opcode.DUP); addOpcode(javassist.bytecode.Opcode.POP) }
                addOpcode(javassist.bytecode.Opcode.ARETURN)
            }
            method("getUpdatePacket", "()$packet", javassist.bytecode.AccessFlag.PUBLIC, 1, 1) {
                addAload(0); addInvokestatic("net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket", "create",
                    "(Lnet/minecraft/world/level/block/entity/BlockEntity;)$packet"); addOpcode(javassist.bytecode.Opcode.ARETURN)
            }
            if (bridge) method("getUpdatePacket", "()Lnet/minecraft/network/protocol/Packet;", javassist.bytecode.AccessFlag.PUBLIC or
                    javassist.bytecode.AccessFlag.BRIDGE or javassist.bytecode.AccessFlag.SYNTHETIC, 1, 1) {
                addAload(0); addInvokevirtual(self, bridgeTarget, "()$packet"); addOpcode(javassist.bytecode.Opcode.ARETURN)
            }
            val bytes = java.io.ByteArrayOutputStream().also { file.write(java.io.DataOutputStream(it)) }.toByteArray()
            val jar = temp.resolve("$name-lib.jar")
            java.util.zip.ZipOutputStream(jar.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("example/lib/SyncedBlockEntity.class")); zip.write(bytes); zip.closeEntry()
            }
            return jar
        }
        fun port(name: String, jar: Path, source: String = board): com.modporter.core.pipeline.PassResult {
            val root = temp.resolve("$name/input").createDirectories()
            put(root, "gradle.properties", "mod_id=example\n")
            put(root, "src/main/java/example/Board.java", source)
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            val nbt = com.modporter.rules.neoforge1211to2612.Neo2612NbtContracts().apply { libraries = listOf(listOf("example.lib.") to jar) }
            return Neo2612ApiTypesPass(context, { config }, { solver }, nbt = nbt).apply(root)
        }
        val exact = port("exact", library("exact"))
        assertTrue(exact.errors.isEmpty(), exact.errors.joinToString())
        assertTrue(exact.notes.any { "the linked library ancestors of Board are transparent: example.lib.SyncedBlockEntity (exact-lib.jar) declares only " +
            "getUpdateTag$provider, getUpdatePacket()$packet, getUpdatePacket()Lnet/minecraft/network/protocol/Packet; of those methods" in it.text &&
            "saveWithoutMetadata resolves to the final 26.1.2 BlockEntity#saveWithoutMetadata(Provider)" in it.text &&
            "BlockEntity writes no item data under \"held\"" in it.text }, exact.notes.joinToString())
        // The methodref may name the class itself or a superclass up to BlockEntity, which resolves to BlockEntity's.
        assertTrue(port("platform-owner", library("platform-owner", tagOwner = "net.minecraft.world.level.block.entity.BlockEntity")).errors.isEmpty())
        // Anything else keeps the fail-closed result.
        for ((name, jar, reason) in listOf(
            Triple("other-save", library("other-save", tagMethod = "saveCustomOnly"), "declares getUpdateTag$provider"),
            Triple("padded", library("padded", tagPadding = true), "declares getUpdateTag$provider"),
            Triple("foreign-owner", library("foreign-owner", tagOwner = "example.lib.Other"), "calls saveWithoutMetadata on example.lib.Other"),
            Triple("no-bridge", library("no-bridge", bridge = false), "declares getUpdatePacket()$packet"),
            Triple("bridge-elsewhere", library("bridge-elsewhere", bridgeTarget = "createPacket"), ", getUpdatePacket()Lnet/minecraft/network/protocol/Packet;, which may write"))) {
            val failed = port(name, jar)
            assertTrue(failed.errors.any { "has no proven item data provenance" in it && reason in it }, "$name: " + failed.errors.joinToString())
        }
        // A project class of the chain declaring saveWithoutMetadata would take the library update tag's call.
        val overriding = port("project-save", library("project-save"), board.replace("    private ItemStack held;",
            "    private ItemStack held;\n    public CompoundTag saveWithoutMetadata(HolderLookup.Provider registries, int version) { return new CompoundTag(); }"))
        assertTrue(overriding.errors.any { "Board declares saveWithoutMetadata, which the linked library update tag of Board would call" in it }, overriding.errors.joinToString())
        // 26.1.2 BlockEntity#saveWithoutMetadata stores "components" after saveAdditional: a project read of it fails closed.
        val components = port("components", library("components"), board.replace("\"held\"", "\"components\""))
        assertTrue(components.errors.any { "has no proven item data provenance" in it &&
            "26.1.2 net.minecraft.world.level.block.entity.BlockEntity stores its own item data under \"components\" after Board#saveAdditional returns" in it &&
            "BlockEntity.java:155-158" in it }, components.errors.joinToString())
    }

    @Test fun `an update tag built from the platform's empty update tag and the project's own item writes is project data`() {
        // Aether AbstractAetherFurnaceBlockEntity: handleUpdateTag reads "Items" from the update tag its getUpdateTag builds from
        // super.getUpdateTag (BlockEntity's empty compound) and ContainerHelper#saveAllItems; the furnace's own "Items" are in its save.
        val (source, api) = fixture()
        put(api, "net/minecraft/world/level/block/entity/BlockEntity.java", """
            package net.minecraft.world.level.block.entity;
            public class BlockEntity {
                public net.minecraft.nbt.CompoundTag saveWithFullMetadata(net.minecraft.core.HolderLookup.Provider registries) { return new net.minecraft.nbt.CompoundTag(); }
                public net.minecraft.nbt.CompoundTag getUpdateTag(net.minecraft.core.HolderLookup.Provider registries) { return new net.minecraft.nbt.CompoundTag(); }
                public void handleUpdateTag(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/block/entity/BaseContainerBlockEntity.java",
            "package net.minecraft.world.level.block.entity; public abstract class BaseContainerBlockEntity extends BlockEntity {}")
        put(api, "net/minecraft/world/level/block/entity/AbstractFurnaceBlockEntity.java", """
            package net.minecraft.world.level.block.entity;
            public abstract class AbstractFurnaceBlockEntity extends BaseContainerBlockEntity {
                protected net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> items = new net.minecraft.core.NonNullList<>();
            }
        """.trimIndent())
        val oven = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.NonNullList;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.ContainerHelper;
            public abstract class Oven extends net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity {
                @Override
                public void handleUpdateTag(CompoundTag tag, HolderLookup.Provider registries) {
                    this.items = new NonNullList<>();
                    ContainerHelper.loadAllItems(tag, this.items, registries);
                }
                @Override
                public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
                    CompoundTag tag = super.getUpdateTag(registries);
                    ContainerHelper.saveAllItems(tag, this.items, registries);
                    return tag;
                }
            }
        """.trimIndent()
        fun port(name: String, vararg files: Pair<String, String>): com.modporter.core.pipeline.PassResult {
            val root = temp.resolve("$name/input").createDirectories()
            put(root, "gradle.properties", "mod_id=example\n")
            files.forEach { (file, text) -> put(root, "src/main/java/example/$file.java", text) }
            return pass(root, api)
        }
        val accepted = port("accepted", "Oven" to oven,
            "BlastOven" to "package example; public abstract class BlastOven extends Oven {}")
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertTrue(accepted.notes.any { "the update tag it reads is the holder's getUpdateTag on the server" in it.text &&
            "Oven: Oven#getUpdateTag starts from super.getUpdateTag, where the platform getUpdateTag of net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity " +
            "returns `new CompoundTag()`" in it.text && "BlastOven: Oven#getUpdateTag starts from" in it.text }, accepted.notes.joinToString())
        // An update tag that holds the holder's save, or one the project hands to handleUpdateTag itself, keeps the save model.
        val saved = oven.replace("CompoundTag tag = super.getUpdateTag(registries);", "CompoundTag tag = this.saveWithFullMetadata(registries);")
        for ((name, files, reason) in listOf(
            Triple("save", arrayOf("Oven" to saved), "writes item data under \"Items\" and Oven declares no saveAdditional"),
            Triple("subclass", arrayOf("Oven" to oven, "BlastOven" to "package example; public abstract class BlastOven extends Oven { " +
                "@Override public net.minecraft.nbt.CompoundTag getUpdateTag(net.minecraft.core.HolderLookup.Provider registries) { return saveWithFullMetadata(registries); } }"),
                "writes item data under \"Items\" and Oven declares no saveAdditional"),
            Triple("caller", arrayOf("Oven" to oven.replace("    @Override\n    public CompoundTag getUpdateTag",
                "    void sync(CompoundTag other, HolderLookup.Provider registries) { this.handleUpdateTag(other, registries); }\n    @Override\n    public CompoundTag getUpdateTag")),
                "the project calls Oven#handleUpdateTag itself"))) {
            val failed = port(name, *files)
            assertTrue(failed.errors.any { "has no proven item data provenance" in it && reason in it }, "$name: " + failed.errors.joinToString())
        }
    }

    @Test fun `an unscoped call whose arguments do not resolve binds to the project methods of its enclosing class`() {
        // HotBath DirtinessEffectRules: `parse(file.getValue())` in a lambda over `entrySet().stream().sorted(Map.Entry.comparingByKey())`
        // of a Map keyed by a jar type; the lambda parameter's type does not resolve, but the call can only bind to the class's own parse.
        val (_, api) = fixture()
        // Read class files without the JDK's shared jar cache, which would hold the jar open past the temporary directory's
        // cleanup on Windows (as Neo2612DeferredAdvancementsTest does).
        javassist.ClassPool.cacheOpenedJarFile = false
        val classes = temp.resolve("jar-classes").createDirectories()
        val stubs = temp.resolve("jar-src")
        put(stubs, "net/minecraft/resources/ResourceLocation.java",
            "package net.minecraft.resources; public class ResourceLocation implements Comparable<ResourceLocation> { public int compareTo(ResourceLocation other) { return 0; } }")
        put(stubs, "com/google/gson/JsonElement.java", "package com.google.gson; public abstract class JsonElement {}")
        val compiler = assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), stubs.resolve("net/minecraft/resources/ResourceLocation.java").toString(),
            stubs.resolve("com/google/gson/JsonElement.java").toString()))
        val jar = temp.resolve("stubs.jar")
        java.util.zip.ZipOutputStream(jar.outputStream()).use { zip ->
            java.nio.file.Files.walk(classes).use { paths -> paths.filter { it.isRegularFile() }.toList() }.forEach { file ->
                zip.putNextEntry(java.util.zip.ZipEntry(classes.relativize(file).toString().replace('\\', '/'))); zip.write(file.readBytes()); zip.closeEntry()
            }
        }
        fun port(name: String, body: String): com.modporter.core.pipeline.PassResult {
            val root = temp.resolve("$name/input").createDirectories()
            put(root, "gradle.properties", "mod_id=example\n")
            put(root, "src/main/java/example/Rules.java", """
                package example;
                import java.util.*;
                import com.google.gson.JsonElement;
                import net.minecraft.resources.ResourceLocation;
                public class Rules {
                    private static List<String> rules = List.of();
                    protected void apply(Map<ResourceLocation, JsonElement> files) {
                        List<String> next = new ArrayList<>();
                        $body
                        rules = List.copyOf(next);
                    }
                    private static List<String> parse(JsonElement json) { return List.of(); }
                }
            """.trimIndent())
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JarTypeSolver(jar)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
            solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
        }
        val result = port("stream", "files.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(file -> next.addAll(parse(file.getValue())));")
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
    }

    @Test fun `a parameter proven through its callers is proven once and a proof that needs itself fails closed`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Relay.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class Relay {
                static ItemStack a(CompoundTag tag, HolderLookup.Provider registries) { return ItemStack.parseOptional(registries, tag.getCompound("stack")); }
                static ItemStack b(CompoundTag tag, HolderLookup.Provider registries) { return a(tag, registries); }
                static ItemStack c(CompoundTag tag, HolderLookup.Provider registries) { return b(tag, registries); }
                static void both(ItemStack held, HolderLookup.Provider registries) {
                    CompoundTag tag = new CompoundTag();
                    tag.put("stack", CompoundTag.class.cast(held.save(registries, new CompoundTag())));
                    b(tag, registries); c(tag, registries); c(tag, registries);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        // b's compound comes from c and c's from b: no caller outside the cycle proves where it comes from.
        val source2 = temp.resolve("cycle/input").createDirectories()
        put(source2, "gradle.properties", "mod_id=example\n")
        put(source2, "src/main/java/example/Relay.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class Relay {
                static ItemStack b(CompoundTag tag, HolderLookup.Provider registries, int n) { return n > 0 ? c(tag, registries, n - 1) : ItemStack.parseOptional(registries, tag.getCompound("stack")); }
                static ItemStack c(CompoundTag tag, HolderLookup.Provider registries, int n) { return b(tag, registries, n); }
            }
        """.trimIndent())
        val failed = pass(source2, api)
        assertTrue(failed.errors.any { "has no proven item data provenance" in it && "returns to itself through its project callers" in it &&
            "no project call outside that cycle (Relay#b(tag), Relay#c(tag)) passes it a compound" in it }, failed.errors.joinToString())
    }

    @Test fun `a sibling's super call adds no provenance edge to an unrelated override`() {
        val (source, api) = fixture()
        val projectFile = put(source, "src/main/java/example/ReadPaths.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class Parent {
                ItemStack read(CompoundTag tag, HolderLookup.Provider registries) { return null; }
            }
            class Target extends Parent {
                @Override ItemStack read(CompoundTag tag, HolderLookup.Provider registries) {
                    return ItemStack.parseOptional(registries, tag.getCompound("stack"));
                }
                void own(ItemStack held, HolderLookup.Provider registries) {
                    CompoundTag tag = new CompoundTag();
                    tag.put("stack", held.save(registries, new CompoundTag()));
                    read(tag, registries);
                }
            }
            class Sibling extends Parent {
                void pass(Parent receiver, CompoundTag external, HolderLookup.Provider registries) {
                    super.read(external, registries);
                }
            }
        """.trimIndent())
        val before = projectFile.readText()
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(projectFile.readText().contains("super.read(external, registries);"))

        val virtual = temp.resolve("virtual").createDirectories()
        put(virtual, "gradle.properties", "mod_id=example\n")
        put(virtual, "src/main/java/example/ReadPaths.java", before.replace("super.read(external, registries)", "receiver.read(external, registries)"))
        val refused = pass(virtual, api)
        assertTrue(refused.errors.any { "has no proven item data provenance" in it && "Sibling#pass" in it }, refused.errors.joinToString())
    }

    @Test fun `a parameter cycle passing its compound unchanged is proven by induction over its entries`() {
        val (_, api) = fixture()
        // The held compound goes round Holder#set -> Bench#pass -> Holder#set unchanged (the same reference, or a copy) at
        // the read's key path; the cycle's entries (Bench#fill, Bench#refill) are proven as any caller.
        val holder = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class Holder {
                private CompoundTag data;
                void set(CompoundTag tag) { data = tag; }
                CompoundTag get() { return data; }
                ItemStack read(HolderLookup.Provider registries) { return ItemStack.parseOptional(registries, data.getCompound("stack")); }
            }
        """.trimIndent()
        val bench = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class Bench {
                static void pass(Holder to, CompoundTag tag) { to.set(tag); }
                static void back(Holder from, Holder to) { pass(to, from.get().copy()); }
                static void round(Holder from, Holder to) { to.set(from.get()); }
                static void fill(Holder to, ItemStack held, HolderLookup.Provider registries) {
                    CompoundTag tag = new CompoundTag();
                    tag.put("stack", held.save(registries, new CompoundTag()));
                    pass(to, tag);
                }
                static void refill(Holder to) { pass(to, new CompoundTag()); }
            }
        """.trimIndent()
        fun port(name: String, holderSource: String, benchSource: String): com.modporter.core.pipeline.PassResult {
            val source = temp.resolve("$name/input").createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            put(source, "src/main/java/example/Holder.java", holderSource)
            put(source, "src/main/java/example/Bench.java", benchSource)
            return pass(source, api)
        }
        val proven = port("proven", holder, bench)
        assertTrue(proven.errors.isEmpty(), proven.errors.joinToString())
        assertTrue(proven.notes.any { it.section == "26.1.2 item data provenance" && "src/main/java/example/Holder.java:9`" in it.text &&
            "by induction over the project call cycle Holder#set(tag) -> Bench#pass(tag)" in it.text && "at the same key path \"stack\"" in it.text &&
            "entries `pass(to, tag)` (Bench.java:12), `pass(to, new CompoundTag())` (Bench.java:14)" in it.text &&
            "unmarked item compounds are 1.21.1 data" in it.text }, proven.notes.joinToString())
        // An edge that reads below the compound it received transforms it: the cycle is no identity transfer and fails closed.
        val transformed = port("transformed", holder, bench.replace("pass(to, from.get().copy());", "pass(to, from.get().getCompound(\"inner\"));"))
        assertTrue(transformed.errors.any { "has no proven item data provenance" in it &&
            "the proof of Holder#set(tag) returns to itself through its project callers with the key path \"stack\" changed to \"inner\"\"stack\"" in it &&
            "transforms the compound it passes" in it }, transformed.errors.joinToString())
        // Every entry is proven individually under the existing rules: one of a different provenance, or a member passed as
        // a method reference, fails closed.
        val mixed = port("mixed", holder, bench.replace("static void refill(Holder to) { pass(to, new CompoundTag()); }",
            "static void refill(Holder to, net.minecraft.world.level.block.entity.ChestBlockEntity chest, HolderLookup.Provider registries) { pass(to, chest.saveWithFullMetadata(registries)); }"))
        assertTrue(mixed.errors.any { "has no proven item data provenance" in it && "different provenances on different paths" in it }, mixed.errors.joinToString())
        val escaped = port("escaped", holder, bench.replace("static void refill(Holder to) {", "static java.util.function.BiConsumer<Holder, CompoundTag> PASS = Bench::pass;\n    static void refill(Holder to) {"))
        assertTrue(escaped.errors.any { "has no proven item data provenance" in it && "Bench#pass is passed as `Bench::pass`" in it }, escaped.errors.joinToString())
    }

    @Test fun `a payload's network round trip and an entity's synched data carry their compound's provenance`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Packet.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.FriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
            public class Packet implements CustomPacketPayload {
                public static final StreamCodec<FriendlyByteBuf, Packet> STREAM_CODEC = StreamCodec.of((buf, packet) -> packet.write(buf), Packet::new);
                private final int kind;
                private final CompoundTag tag;
                public Packet(int kind) { this(kind, new CompoundTag()); }
                public Packet(int kind, CompoundTag tag) { this.kind = kind; this.tag = tag; }
                public Packet(FriendlyByteBuf buf) {
                    this.kind = buf.readInt();
                    this.tag = buf.readNbt();
                }
                public void write(FriendlyByteBuf buf) {
                    buf.writeInt(kind);
                    buf.writeNbt(tag);
                }
                public void handle(Holder holder) { holder.restore(tag); }
            }
        """.trimIndent())
        val holder = put(source, "src/main/java/example/Holder.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.syncher.EntityDataAccessor;
            import net.minecraft.network.syncher.SynchedEntityData;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            public class Holder extends Entity {
                private static final EntityDataAccessor<CompoundTag> HELD = SynchedEntityData.defineId(Holder.class, null);
                private ItemStack held;
                protected void defineSynchedData(SynchedEntityData.Builder builder) { builder.define(HELD, new CompoundTag()); }
                protected void readAdditionalSaveData(CompoundTag tag) { entityData.set(HELD, tag.getCompound("data")); }
                protected void addAdditionalSaveData(CompoundTag tag) { tag.put("data", entityData.get(HELD)); }
                public Packet sync() { return new Packet(0, entityData.get(HELD)); }
                public Packet clear() { return new Packet(1); }
                public void store(HolderLookup.Provider registries) { entityData.get(HELD).put("stack", held.save(registries, new CompoundTag())); }
                public void restore(CompoundTag tag) { held = ItemStack.parseOptional(registryAccess(), tag.getCompound("stack")); }
                public void show() { restore(entityData.get(HELD)); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(holder.readText().contains("LegacyNbt.parseOptionalItem(registryAccess(), tag.getCompoundOrEmpty(\"stack\"))"), holder.readText())
        assertTrue(result.notes.any { it.section == "26.1.2 item data provenance" && "network round trip: Packet sends `tag`" in it.text &&
            "synched entity data `HELD`" in it.text }, result.notes.joinToString())
        // An encoder that writes the field's compound twice breaks the one-NBT pairing and fails closed.
        val source2 = temp.resolve("second/input").createDirectories()
        put(source2, "gradle.properties", "mod_id=example\n")
        put(source2, "src/main/java/example/Packet.java", source.resolve("src/main/java/example/Packet.java").readText()
            .replace("buf.writeNbt(tag);", "buf.writeNbt(tag); buf.writeNbt(tag);").replace("com.modporter.generated.example.v2612.nbt.LegacyNbt", "LegacyNbt"))
        put(source2, "src/main/java/example/Holder.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            public class Holder {
                private ItemStack held;
                public void restore(CompoundTag tag) { held = ItemStack.parseOptional(null, tag.getCompound("stack")); }
            }
        """.trimIndent())
        val failed = pass(source2, api)
        assertTrue(failed.errors.any { "has no proven item data provenance" in it && "does not write `tag` with its only NBT write" in it }, failed.errors.joinToString())
    }

    @Test fun `a private field's compound is proven through every assignment, null and returned parameters included`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Sync.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.ContainerHelper;
            class Sync {
                private CompoundTag held;
                void set(CompoundTag held) { this.held = held; }
                void clear() { set(null); }
                CompoundTag save(CompoundTag out) { out.put("held", held); return out; }
                void load(CompoundTag tag) { set(tag.getCompound("held")); }
                void copy(Sync other) { other.load(save(new CompoundTag())); }
                void fill(NonNullList<ItemStack> items, HolderLookup.Provider registries) {
                    CompoundTag fresh = new CompoundTag();
                    ContainerHelper.saveAllItems(fresh, items, registries);
                    set(fresh);
                }
                void read(NonNullList<ItemStack> items, HolderLookup.Provider registries) {
                    if (held != null) ContainerHelper.loadAllItems(held, items, registries);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("LegacyNbt.loadAllItems(held, items, registries)"), file.readText())
        // A field assigned from a source without a proof (here a reassigned parameter) keeps failing closed.
        val source2 = temp.resolve("second/input").createDirectories()
        put(source2, "gradle.properties", "mod_id=example\n")
        put(source2, "src/main/java/example/Sync.java", """
            package example;
            import net.minecraft.core.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.ContainerHelper;
            class Sync {
                private CompoundTag held;
                void set(CompoundTag held, CompoundTag other) { if (other != null) held = other; this.held = held; }
                void fill(NonNullList<ItemStack> items, HolderLookup.Provider registries) { set(new CompoundTag(), null); }
                void read(NonNullList<ItemStack> items, HolderLookup.Provider registries) { ContainerHelper.loadAllItems(held, items, registries); }
            }
        """.trimIndent())
        val failed = pass(source2, api)
        assertTrue(failed.errors.any { "has no proven item data provenance" in it && "a parameter its method reassigns" in it }, failed.errors.joinToString())
    }

    @Test fun `local tag directly initialized from ItemStack saveOptional marks list entries while unmarked local fails closed`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/nbt/Tag.java", "package net.minecraft.nbt; public interface Tag {}")
        put(api, "net/minecraft/nbt/CompoundTag.java", """
            package net.minecraft.nbt;
            public class CompoundTag implements Tag {
                public CompoundTag getCompound(String key) { return new CompoundTag(); }
                public ListTag getList(String key, int type) { return new ListTag(); }
                public void put(String key, Tag value) {}
                public void putByte(String key, byte value) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/nbt/ListTag.java", """
            package net.minecraft.nbt;
            public class ListTag implements Tag {
                public boolean add(Tag tag) { return true; }
                public CompoundTag getCompound(int i) { return new CompoundTag(); }
                public int size() { return 0; }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.*;
            public class ItemStack {
                public Tag save(HolderLookup.Provider registries, Tag tag) { return tag; }
                public Tag saveOptional(HolderLookup.Provider registries) { return new CompoundTag(); }
                public static ItemStack parseOptional(HolderLookup.Provider registries, CompoundTag tag) { return new ItemStack(); }
            }
        """.trimIndent())
        put(source, "src/main/java/example/Pouch.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.*;
            import net.minecraft.world.item.ItemStack;
            public class Pouch {
                CompoundTag write(ItemStack stack, HolderLookup.Provider registries) {
                    CompoundTag tag = new CompoundTag();
                    ListTag list = new ListTag();
                    Tag saved = stack.saveOptional(registries);
                    list.add(saved);
                    tag.put("Items", list);
                    return tag;
                }
                ItemStack read(ItemStack stack, HolderLookup.Provider registries) {
                    CompoundTag tag = write(stack, registries);
                    return ItemStack.parseOptional(registries, tag.getList("Items", 10).getCompound(0));
                }
            }
        """.trimIndent())
        val ok = pass(source, api)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString())

        val sourceBad = temp.resolve("bad-local-tag/input").createDirectories()
        put(sourceBad, "gradle.properties", "mod_id=example\n")
        put(sourceBad, "src/main/java/example/BadPouch.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.*;
            import net.minecraft.world.item.ItemStack;
            public class BadPouch {
                CompoundTag write(HolderLookup.Provider registries) {
                    CompoundTag tag = new CompoundTag();
                    ListTag list = new ListTag();
                    Tag raw = new CompoundTag();
                    list.add(raw);
                    tag.put("Items", list);
                    return tag;
                }
                ItemStack read(HolderLookup.Provider registries) {
                    return ItemStack.parseOptional(registries, write(registries).getList("Items", 10).getCompound(0));
                }
            }
        """.trimIndent())
        val bad = pass(sourceBad, api)
        assertTrue(bad.errors.any { "without the item data marker" in it }, bad.errors.joinToString())
    }
}
