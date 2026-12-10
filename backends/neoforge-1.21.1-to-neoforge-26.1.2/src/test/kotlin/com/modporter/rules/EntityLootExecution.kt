// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Executes emitted entity-loot support against deterministic Java 17 SDK boundaries.
 * The fixture transplants the emitted EntityType cache member into its target stub; it does not weave Sponge Mixins.
 * Only the private vanilla-resource reader is replaced, so codec/resource I/O has an explicit deterministic boundary.
 */
internal object EntityLootExecution {
    private const val PKG = "com.modporter.generated.example.v2612.entityloot"
    private const val PREFIX = "modporter\$example\$entityLoot\$"

    fun verify(root: Path, generated: Map<String, String>, mixins: Map<String, String>) {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val renderedMixins = mixins.mapValues { (_, source) -> source.replace("@PACKAGE@", "generated.mixin") }
        for ((name, source) in renderedMixins) {
            val result = parser.parse(source)
            assertTrue(result.isSuccessful, "$name:\n${result.problems.joinToString("\n")}")
        }

        val typeUnit = parser.parse(renderedMixins.getValue("LegacyEntityLootTypeMixin")).result.orElseThrow()
        val cacheField = typeUnit.findAll(FieldDeclaration::class.java).single {
            it.variables.any { variable -> variable.nameAsString == "${PREFIX}cachedKey" }
        }.toString()
        val cacheMethod = typeUnit.findAll(MethodDeclaration::class.java).single {
            it.nameAsString == "${PREFIX}defaultKey"
        }.toString()

        val helperPath = generated.keys.single { it.replace('\\', '/').endsWith("/LegacyEntityLoot.java") }
        val helperUnit = parser.parse(generated.getValue(helperPath)).also {
            assertTrue(it.isSuccessful, it.problems.joinToString("\n"))
        }.result.orElseThrow()
        val vanilla = helperUnit.findAll(MethodDeclaration::class.java).single { it.nameAsString == "vanilla" }
        vanilla.setBody(StaticJavaParser.parseBlock("{ return new JsonElement(expected); }"))

        val sources = sdk(cacheField, cacheMethod).toMutableMap()
        sources.putAll(generated)
        sources[helperPath] = helperUnit.toString()
        for ((name, source) in renderedMixins) sources["generated/mixin/$name.java"] = source
        sources["probe/Driver.java"] = DRIVER

        assertEquals(
            "keys=entities/player,entities/sheep/red,entities/sheep,example/override|" +
                "mutable=WOOL,MEAT;glm=1;perCall=true|frozen=holder-cache,holder-isolation|" +
                "transient=rebuild,mutation-visible|guard=refused|custom=same",
            execute(root, sources)
        )
    }

    private fun sdk(cacheField: String, cacheMethod: String): Map<String, String> = buildMap {
        put("com/google/gson/JsonElement.java", """
            package com.google.gson;
            public final class JsonElement {
                private final String value;
                public JsonElement(String value) { this.value = value; }
                public String value() { return this.value; }
                @Override public boolean equals(Object other) { return other instanceof JsonElement element && this.value.equals(element.value); }
                @Override public int hashCode() { return this.value.hashCode(); }
            }
        """)
        put("com/google/gson/JsonParser.java", """
            package com.google.gson;
            public final class JsonParser {
                private JsonParser() {}
                public static JsonElement parseString(String value) { return new JsonElement(value); }
            }
        """)
        put("com/mojang/serialization/JsonOps.java", """
            package com.mojang.serialization;
            public final class JsonOps { public static final JsonOps INSTANCE = new JsonOps(); private JsonOps() {} }
        """)
        put("com/mojang/serialization/DataResult.java", """
            package com.mojang.serialization;
            public final class DataResult<T> {
                private final T value;
                public DataResult(T value) { this.value = value; }
                public T getOrThrow() { return this.value; }
            }
        """)
        put("org/spongepowered/asm/mixin/Mixin.java", """
            package org.spongepowered.asm.mixin;
            public @interface Mixin { Class<?>[] value() default {}; String[] targets() default {}; }
        """)
        put("org/spongepowered/asm/mixin/Unique.java", "package org.spongepowered.asm.mixin; public @interface Unique {}")
        put("org/spongepowered/asm/mixin/gen/Accessor.java", "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value() default \"\"; }")
        put("net/minecraft/core/Registry.java", "package net.minecraft.core; public interface Registry<T> {}")
        put("net/minecraft/resources/Identifier.java", """
            package net.minecraft.resources;
            import java.util.Objects;
            public final class Identifier {
                private final String namespace;
                private final String path;
                public Identifier(String namespace, String path) { this.namespace = namespace; this.path = path; }
                public static Identifier withDefaultNamespace(String path) { return new Identifier("minecraft", path); }
                public Identifier withPrefix(String prefix) { return new Identifier(this.namespace, prefix + this.path); }
                public String getNamespace() { return this.namespace; }
                public String getPath() { return this.path; }
                @Override public boolean equals(Object other) {
                    return other instanceof Identifier id && this.namespace.equals(id.namespace) && this.path.equals(id.path);
                }
                @Override public int hashCode() { return Objects.hash(this.namespace, this.path); }
                @Override public String toString() { return this.namespace + ":" + this.path; }
            }
        """)
        put("net/minecraft/resources/ResourceKey.java", """
            package net.minecraft.resources;
            import java.util.Objects;
            import net.minecraft.core.Registry;
            public final class ResourceKey<T> {
                private final Identifier identifier;
                public ResourceKey(Identifier identifier) { this.identifier = identifier; }
                public static <T> ResourceKey<T> create(ResourceKey<? extends Registry<T>> registry, Identifier id) { return new ResourceKey<>(id); }
                public Identifier identifier() { return this.identifier; }
                @Override public boolean equals(Object other) { return other instanceof ResourceKey<?> key && this.identifier.equals(key.identifier); }
                @Override public int hashCode() { return Objects.hash(this.identifier); }
                @Override public String toString() { return this.identifier.toString(); }
            }
        """)
        put("net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            import net.minecraft.core.Registry;
            import net.minecraft.resources.Identifier;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.storage.loot.LootTable;
            public final class Registries {
                public static final ResourceKey<Registry<LootTable>> LOOT_TABLE = new ResourceKey<>(new Identifier("minecraft", "loot_table"));
                private Registries() {}
            }
        """)
        put("net/minecraft/core/registries/BuiltInRegistries.java", """
            package net.minecraft.core.registries;
            import net.minecraft.resources.Identifier;
            import net.minecraft.world.entity.EntityType;
            public final class BuiltInRegistries {
                public static final EntityTypeRegistry ENTITY_TYPE = new EntityTypeRegistry();
                public static final class EntityTypeRegistry {
                    private int calls;
                    public Identifier getKey(EntityType<?> type) { this.calls++; return type.registeredName(); }
                    public int calls() { return this.calls; }
                }
                private BuiltInRegistries() {}
            }
        """)
        put("net/minecraft/world/entity/EntityType.java", """
            package net.minecraft.world.entity;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.Identifier;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.storage.loot.LootTable;
            import org.spongepowered.asm.mixin.Unique;
            public class EntityType<T> implements $PKG.LegacyEntityLootTypeAccess {
                private final Identifier registeredName;
                public EntityType(Identifier registeredName) { this.registeredName = registeredName; }
                public Identifier registeredName() { return this.registeredName; }
                $cacheField
                $cacheMethod
            }
        """)
        put("net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.storage.loot.LootTable;
            public class Entity {
                private final EntityType<?> type;
                public Entity(EntityType<?> type) { this.type = type; }
                public EntityType<?> getType() { return this.type; }
                public java.util.Optional<ResourceKey<LootTable>> getLootTable() { return java.util.Optional.empty(); }
            }
        """)
        put("net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public class LivingEntity extends Entity { public LivingEntity(EntityType<?> type) { super(type); } }
        """)
        put("net/minecraft/world/entity/Mob.java", """
            package net.minecraft.world.entity;
            import java.util.Optional;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.storage.loot.LootTable;
            public class Mob extends LivingEntity implements $PKG.LegacyEntityLootMobAccess {
                private Optional<ResourceKey<LootTable>> legacyOverride = Optional.empty();
                public Mob(EntityType<?> type) { super(type); }
                public void setLegacyOverride(Optional<ResourceKey<LootTable>> value) { this.legacyOverride = value; }
                @Override public Optional<ResourceKey<LootTable>> ${PREFIX}override() { return this.legacyOverride; }
            }
        """)
        put("net/minecraft/world/entity/player/Player.java", """
            package net.minecraft.world.entity.player;
            public final class Player extends net.minecraft.world.entity.LivingEntity {
                public Player(net.minecraft.world.entity.EntityType<?> type) { super(type); }
            }
        """)
        put("net/minecraft/world/item/DyeColor.java", """
            package net.minecraft.world.item;
            public enum DyeColor {
                RED("red"), BLUE("blue");
                private final String name;
                DyeColor(String name) { this.name = name; }
                public String getName() { return this.name; }
            }
        """)
        put("net/minecraft/world/entity/animal/sheep/Sheep.java", """
            package net.minecraft.world.entity.animal.sheep;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.item.DyeColor;
            public final class Sheep extends Mob {
                private boolean sheared;
                private DyeColor color;
                public Sheep(EntityType<?> type, DyeColor color, boolean sheared) { super(type); this.color = color; this.sheared = sheared; }
                public boolean isSheared() { return this.sheared; }
                public void setSheared(boolean value) { this.sheared = value; }
                public DyeColor getColor() { return this.color; }
                public void setColor(DyeColor value) { this.color = value; }
            }
        """)
        put("net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack {
                private final String name;
                public ItemStack(String name) { this.name = name; }
                public String name() { return this.name; }
                @Override public String toString() { return this.name; }
            }
        """)
        put("net/minecraft/world/level/storage/loot/LootParams.java", """
            package net.minecraft.world.level.storage.loot;
            public final class LootParams {
                private int globalModifiers;
                public void applyGlobalModifiers() { this.globalModifiers++; }
                public int globalModifiers() { return this.globalModifiers; }
            }
        """)
        put("net/minecraft/world/level/storage/loot/LootPool.java", """
            package net.minecraft.world.level.storage.loot;
            import java.util.function.Consumer;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
            import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
            public final class LootPool {
                private final String item;
                private final NestedLootTable nested;
                private LootPool(String item, NestedLootTable nested) { this.item = item; this.nested = nested; }
                public static LootPool named(String item) { return new LootPool(item, null); }
                public static Builder lootPool() { return new Builder(); }
                public String kind() { return this.item == null ? "INLINE" : this.item; }
                public void roll(Consumer<ItemStack> output) {
                    if (this.item != null) output.accept(new ItemStack(this.item));
                    else this.nested.roll(output);
                }
                public static final class Builder {
                    private NestedLootTable nested;
                    public Builder setRolls(ConstantValue rolls) { return this; }
                    public Builder add(NestedLootTable nested) { this.nested = nested; return this; }
                    public LootPool build() { return new LootPool(null, this.nested); }
                }
            }
        """)
        put("net/minecraft/world/level/storage/loot/entries/NestedLootTable.java", """
            package net.minecraft.world.level.storage.loot.entries;
            import java.util.function.Consumer;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.storage.loot.LootTable;
            public final class NestedLootTable {
                private final LootTable table;
                private NestedLootTable(LootTable table) { this.table = table; }
                public static NestedLootTable inlineLootTable(LootTable table) { return new NestedLootTable(table); }
                public void roll(Consumer<ItemStack> output) { this.table.rollRaw(output); }
            }
        """)
        put("net/minecraft/world/level/storage/loot/providers/number/ConstantValue.java", """
            package net.minecraft.world.level.storage.loot.providers.number;
            public final class ConstantValue {
                private final float value;
                private ConstantValue(float value) { this.value = value; }
                public static ConstantValue exactly(float value) { return new ConstantValue(value); }
            }
        """)
        put("net/minecraft/world/level/storage/loot/LootTable.java", """
            package net.minecraft.world.level.storage.loot;
            import com.google.gson.JsonElement;
            import com.mojang.serialization.DataResult;
            import java.util.ArrayList;
            import java.util.List;
            import java.util.function.Consumer;
            import net.minecraft.resources.Identifier;
            import net.minecraft.world.item.ItemStack;
            public class LootTable implements $PKG.LegacyEntityLootTableAccess {
                public static final LootTable EMPTY = new LootTable("empty", true, List.of());
                public static final DirectCodec DIRECT_CODEC = new DirectCodec();
                private final List<LootPool> pools;
                private final String codecValue;
                private boolean frozen;
                private Object paramSet;
                private Identifier randomSequence;
                private Identifier lootTableId;
                public LootTable(String codecValue, boolean frozen, List<LootPool> pools) {
                    this.codecValue = codecValue; this.frozen = frozen; this.pools = new ArrayList<>(pools); this.paramSet = "params";
                }
                public static Builder lootTable() { return new Builder(); }
                public boolean isFrozen() { return this.frozen; }
                public void freeze() { this.frozen = true; }
                public Object getParamSet() { return this.paramSet; }
                public void addPool(LootPool pool) { this.pools.add(pool); }
                public void setLootTableId(Identifier id) { this.lootTableId = id; }
                public Identifier randomSequence() { return this.randomSequence; }
                public Identifier lootTableId() { return this.lootTableId; }
                public int poolCount() { return this.pools.size(); }
                public String poolKinds() { return String.join(",", this.pools.stream().map(LootPool::kind).toList()); }
                public String codecValue() { return this.codecValue; }
                @Override public List<LootPool> ${PREFIX}pools() { return this.pools; }
                public void getRandomItems(LootParams params, Consumer<ItemStack> output) {
                    params.applyGlobalModifiers();
                    rollRaw(output);
                }
                public void rollRaw(Consumer<ItemStack> output) { for (LootPool pool : this.pools) pool.roll(output); }
                public static final class Builder {
                    private Object paramSet;
                    private Identifier randomSequence;
                    public Builder setParamSet(Object paramSet) { this.paramSet = paramSet; return this; }
                    public Builder setRandomSequence(Identifier randomSequence) { this.randomSequence = randomSequence; return this; }
                    public LootTable build() {
                        LootTable table = new LootTable("view", false, List.of());
                        table.paramSet = this.paramSet; table.randomSequence = this.randomSequence; return table;
                    }
                }
                public static final class DirectCodec {
                    public DataResult<LootTable> parse(Object ops, JsonElement raw) {
                        return new DataResult<>(new LootTable(raw.value(), false, List.of()));
                    }
                    public DataResult<JsonElement> encodeStart(Object ops, LootTable table) {
                        return new DataResult<>(new JsonElement(table.codecValue()));
                    }
                }
            }
        """)
        put("net/minecraft/server/ReloadableServerRegistries.java", """
            package net.minecraft.server;
            import com.mojang.serialization.JsonOps;
            import java.util.HashMap;
            import java.util.Map;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.storage.loot.LootTable;
            public final class ReloadableServerRegistries {
                public static class Holder {
                    private final Map<ResourceKey<LootTable>, LootTable> tables = new HashMap<>();
                    private final Lookup lookup = new Lookup();
                    public void put(ResourceKey<LootTable> key, LootTable table) { this.tables.put(key, table); }
                    public LootTable getLootTable(ResourceKey<LootTable> key) { return this.tables.get(key); }
                    public Lookup lookup() { return this.lookup; }
                }
                public static final class Lookup {
                    public Object createSerializationContext(JsonOps ops) { return new Object(); }
                }
            }
        """)
    }

    private val DRIVER = """
        package probe;
        import java.util.ArrayList;
        import java.util.List;
        import java.util.Optional;
        import net.minecraft.core.registries.BuiltInRegistries;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.resources.Identifier;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.server.ReloadableServerRegistries;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.entity.Mob;
        import net.minecraft.world.entity.animal.sheep.Sheep;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.item.DyeColor;
        import net.minecraft.world.level.storage.loot.LootParams;
        import net.minecraft.world.level.storage.loot.LootPool;
        import net.minecraft.world.level.storage.loot.LootTable;
        public final class Driver {
            private static final class DerivedHolder extends ReloadableServerRegistries.Holder {}
            private static final String MAIN_HASH = "9b318fad39f79226914f78c563c7a164bbddec6be0b96e11ad7668c312bf3de6";
            private static final String RED_HASH = "f0290fe3c83547793b1b52c4b60969d4b7072606ea68d577ede18989a705c2c8";
            private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
            private static ResourceKey<LootTable> key(String path) {
                return ResourceKey.create(Registries.LOOT_TABLE, Identifier.withDefaultNamespace(path));
            }
            private static String path(ResourceKey<LootTable> key) { return key.identifier().getPath(); }
            private static LootTable table(String codec, boolean frozen, LootPool... pools) {
                LootTable table = new LootTable(codec, false, List.of(pools));
                if (frozen) table.freeze();
                return table;
            }
            private static ReloadableServerRegistries.Holder holder(LootTable main, LootTable red) {
                ReloadableServerRegistries.Holder holder = new ReloadableServerRegistries.Holder();
                holder.put(key("entities/sheep"), main);
                holder.put(key("entities/sheep/red"), red);
                return holder;
            }
            public static String run() {
                EntityType<Player> playerType = new EntityType<>(Identifier.withDefaultNamespace("player"));
                Player player = new Player(playerType);
                ResourceKey<LootTable> playerKey = $PKG.LegacyEntityLoot.getLootTable(player);
                ResourceKey<LootTable> playerAgain = $PKG.LegacyEntityLoot.getLootTable(player);
                check(playerKey == playerAgain, "EntityType key was not cached");
                check(path(playerKey).equals("entities/player"), "player type fallback");
                check(BuiltInRegistries.ENTITY_TYPE.calls() == 1, "registry key cache boundary");

                EntityType<Sheep> sheepType = new EntityType<>(Identifier.withDefaultNamespace("sheep"));
                Sheep sheep = new Sheep(sheepType, DyeColor.RED, false);
                ResourceKey<LootTable> red = $PKG.LegacyEntityLoot.getLootTable(sheep);
                sheep.setColor(DyeColor.BLUE);
                sheep.setSheared(true);
                check(path(red).equals("entities/sheep/red"), "colour was not captured before state change");
                ResourceKey<LootTable> sheared = $PKG.LegacyEntityLoot.getLootTable(sheep);
                check(path(sheared).equals("entities/sheep"), "sheared sheep did not use type key");

                ResourceKey<LootTable> override = ResourceKey.create(Registries.LOOT_TABLE, new Identifier("example", "override"));
                Sheep overrideSheep = new Sheep(sheepType, DyeColor.RED, false);
                overrideSheep.setLegacyOverride(Optional.of(override));
                check($PKG.LegacyEntityLoot.getLootTable(overrideSheep) == override, "explicit Mob override lost identity");

                LootTable mutableMain = table(MAIN_HASH, false, LootPool.named("MEAT"), LootPool.named("TARGET_EXTRA"));
                LootTable mutableRed = table(RED_HASH, false, LootPool.named("WOOL"));
                ReloadableServerRegistries.Holder mutableHolder = holder(mutableMain, mutableRed);
                LootTable mutableView = $PKG.LegacyEntityLoot.getLootTable(mutableHolder, key("entities/sheep/red"));
                LootTable mutableAgain = $PKG.LegacyEntityLoot.getLootTable(mutableHolder, key("entities/sheep/red"));
                check(mutableView != mutableAgain, "unfrozen tables must receive per-call views");
                check(!mutableRed.isFrozen() && !mutableView.isFrozen(), "view creation froze an unfrozen table");
                check(mutableRed.poolCount() == 1 && mutableMain.poolCount() == 2, "registered target tables were mutated");
                check(mutableView.poolCount() == 2 && mutableView.poolKinds().equals("WOOL,INLINE"), "old colour pool structure");
                List<String> drops = new ArrayList<>();
                LootParams params = new LootParams();
                mutableView.getRandomItems(params, stack -> drops.add(stack.name()));
                check(drops.equals(List.of("WOOL", "MEAT")), "wool/mutton order: " + drops);
                check(params.globalModifiers() == 1, "nested main applied an extra global modifier");

                LootTable frozenMain = table(MAIN_HASH, true, LootPool.named("MEAT"), LootPool.named("TARGET_EXTRA"));
                LootTable frozenRed = table(RED_HASH, true, LootPool.named("WOOL"));
                ReloadableServerRegistries.Holder firstReload = holder(frozenMain, frozenRed);
                ReloadableServerRegistries.Holder secondReload = holder(frozenMain, frozenRed);
                LootTable firstView = $PKG.LegacyEntityLoot.getLootTable(firstReload, key("entities/sheep/red"));
                LootTable firstAgain = $PKG.LegacyEntityLoot.getLootTable(firstReload, key("entities/sheep/red"));
                LootTable secondView = $PKG.LegacyEntityLoot.getLootTable(secondReload, key("entities/sheep/red"));
                check(firstView == firstAgain, "frozen table view was not cached in holder");
                check(firstView != secondView, "view cache crossed reload holders");
                check(firstView.isFrozen() && secondView.isFrozen(), "frozen source did not produce frozen views");

                LootTable mutableBaselineMain = table(MAIN_HASH, false, LootPool.named("MEAT"), LootPool.named("TARGET_EXTRA"));
                LootTable frozenColour = table(RED_HASH, true, LootPool.named("WOOL"));
                ReloadableServerRegistries.Holder transientHolder = holder(mutableBaselineMain, frozenColour);
                LootTable transientFirst = $PKG.LegacyEntityLoot.getLootTable(transientHolder, key("entities/sheep/red"));
                LootTable transientSecond = $PKG.LegacyEntityLoot.getLootTable(transientHolder, key("entities/sheep/red"));
                check(transientFirst != transientSecond, "frozen colour cached a view depending on mutable main");
                mutableBaselineMain.addPool(LootPool.named("LATE"));
                boolean mutationVisible = false;
                try { $PKG.LegacyEntityLoot.getLootTable(transientHolder, key("entities/sheep/red")); }
                catch (IllegalStateException expected) { mutationVisible = expected.getMessage().startsWith("Pinned sheep pool shape changed:"); }
                check(mutationVisible, "mutable main mutation was hidden by a cached colour view");

                DerivedHolder derivedHolder = new DerivedHolder();
                derivedHolder.put(key("entities/sheep"), frozenMain);
                derivedHolder.put(key("entities/sheep/red"), frozenRed);
                boolean holderGuard = false;
                try { $PKG.LegacyEntityLoot.getLootTable(derivedHolder, key("entities/sheep/red")); }
                catch (IllegalStateException expected) { holderGuard = expected.getMessage().startsWith("Untransported loot registry lookup override:"); }
                check(holderGuard, "derived Holder crossed the exact runtime guard");

                LootTable custom = table("pack-override", true, LootPool.named("CUSTOM"));
                ReloadableServerRegistries.Holder customHolder = holder(frozenMain, custom);
                check($PKG.LegacyEntityLoot.getLootTable(customHolder, key("entities/sheep/red")) == custom,
                    "custom target table instance was replaced");

                return "keys=" + path(playerKey) + "," + path(red) + "," + path(sheared) + "," + override.identifier().getNamespace() + "/" + override.identifier().getPath() +
                    "|mutable=" + String.join(",", drops) + ";glm=" + params.globalModifiers() + ";perCall=" + (mutableView != mutableAgain) +
                    "|frozen=holder-cache,holder-isolation|transient=rebuild,mutation-visible|guard=refused|custom=same";
            }
        }
    """

    private fun execute(root: Path, sources: Map<String, String>): String {
        val classes = root.resolve("classes").createDirectories()
        val files = sources.map { (path, text) ->
            root.resolve(path).also { file -> file.parent.createDirectories(); file.writeText(text.trimIndent()) }
        }
        val output = ByteArrayOutputStream()
        assertEquals(
            0,
            assertNotNull(ToolProvider.getSystemJavaCompiler()).run(
                null,
                output,
                output,
                *(listOf("-proc:none", "--release", "17", "-encoding", "UTF-8", "-d", classes.toString()) + files.map(Path::toString)).toTypedArray()
            ),
            output.toString("UTF-8")
        )
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("probe.Driver").getMethod("run").invoke(null).toString()
        }
    }
}
