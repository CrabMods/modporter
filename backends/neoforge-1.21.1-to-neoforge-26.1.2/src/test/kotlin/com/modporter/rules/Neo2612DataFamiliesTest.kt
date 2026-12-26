package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Game rules, saved data and entity compound data: exact 26.1.2 transports and precise fail-closed gates. */
class Neo2612DataFamiliesTest {
    @TempDir lateinit var temp: Path
    private val mixins = Neo2612GeneratedMixins()
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    @Test fun `fresh world creation carries an explicit source rule edit into the integrated server`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/Difficulty.java", "package net.minecraft.world; public enum Difficulty { NORMAL }")
        put(api, "net/minecraft/world/level/GameType.java", "package net.minecraft.world.level; public enum GameType { CREATIVE }")
        put(api, "net/minecraft/world/level/WorldDataConfiguration.java", """
            package net.minecraft.world.level;
            public class WorldDataConfiguration { public static final WorldDataConfiguration DEFAULT = new WorldDataConfiguration(); }
        """.trimIndent())
        put(api, "net/minecraft/world/level/LevelSettings.java", """
            package net.minecraft.world.level;
            public class LevelSettings {
                public LevelSettings(String name, GameType mode, boolean hardcore, net.minecraft.world.Difficulty difficulty,
                                     boolean cheats, GameRules rules, WorldDataConfiguration config) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/client/gui/screens/worldselection/WorldOpenFlows.java", """
            package net.minecraft.client.gui.screens.worldselection;
            public class WorldOpenFlows {
                public void createFreshLevel(String id, net.minecraft.world.level.LevelSettings settings,
                                             Long seed, java.util.function.Function<Object, Object> dimensions, Object parent) {}
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/FreshWorld.java", """
            package example;
            import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
            import net.minecraft.world.Difficulty;
            import net.minecraft.world.level.*;
            class FreshWorld {
                void open(WorldOpenFlows flows) {
                    GameRules rules = new GameRules();
                    rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
                    LevelSettings settings = new LevelSettings("Creative", GameType.CREATIVE, false,
                        Difficulty.NORMAL, true, rules, WorldDataConfiguration.DEFAULT);
                    flows.createFreshLevel("creative", settings, 5L, registry -> registry, null);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val printed = file.readText()
        assertContains(printed, "new net.minecraft.world.level.gamerules.GameRules(net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS)")
        assertContains(printed, "rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, false, null)")
        assertContains(printed, "LegacyFreshWorldRules.Settings settings")
        assertContains(printed, "LegacyFreshWorldRules.create(flows, \"creative\", settings")
        val registered = mixins.registered(source).single { it.name == "LegacyFreshWorldRulesMixin" }
        assertContains(registered.source, "rulesFor(access.getLevelId(), args.get(3))")
    }

    @Test fun `Curios equip function checks target attachment and resolves its type when run`() {
        val main = temp.resolve("resources")
        val file = put(main, "data/example/function/dev/equip.mcfunction",
            "# preserve this line\r\n" +
                "execute unless data entity @p ForgeCaps.\"curios:inventory\".Curios[{Identifier:\"example_gloves\"}].StacksHandler.Stacks.Items[0] run curios replace example_gloves 0 @p with example:gloves[minecraft:unbreakable={}]\r\n")
        val plan = mutableMapOf<Path, String>()
        val notes = com.modporter.rules.neoforge1211to2612.Neo2612CuriosFunctions.migrate(main, { it.readText() }) { path, text -> plan[path] = text }
        val helper = main.resolve("data/example/function/modporter/curios/dev/equip/2.mcfunction")
        assertEquals(1, notes.size)
        assertEquals("\$curios replace \$(slot) 0 @p with example:gloves[minecraft:unbreakable={}]\n", plan[helper])
        val path = "\"neoforge:attachments\".\"curios:inventory\".Curios[].\"example_gloves\".Stacks"
        assertEquals("# preserve this line\r\nexecute if data entity @p $path unless data entity @p $path.Items[{Slot:0b}] " +
            "run function example:modporter/curios/dev/equip/2 {slot:\"example_gloves\"}\r\n", plan[file])
        plan.forEach { (output, text) -> output.parent.createDirectories(); output.writeText(text) }
        assertTrue(com.modporter.rules.neoforge1211to2612.Neo2612CuriosFunctions.migrate(main, { it.readText() }) { _, _ ->
            error("A second migration must leave the function tree unchanged")
        }.isEmpty())
    }

    @Test fun `smithing accessory mixin keeps its legacy mannequin on the native render state`() {
        val unit = com.github.javaparser.StaticJavaParser.parse("""
            import net.minecraft.client.gui.screens.inventory.SmithingScreen;
            import net.minecraft.world.entity.decoration.ArmorStand;
            import net.minecraft.world.item.ItemStack;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(SmithingScreen.class)
            class PreviewMixin {
                @Shadow @javax.annotation.Nullable private ArmorStand armorStandPreview;
                @Inject(at = @At("HEAD"), method = "updateArmorStandPreview(Lnet/minecraft/world/item/ItemStack;)V", cancellable = true)
                private void preview(ItemStack stack, CallbackInfo ci) {
                    if (this.armorStandPreview != null && !stack.isEmpty()) {
                        draw(this.armorStandPreview, stack);
                        ci.cancel();
                    }
                }
                private void draw(ArmorStand stand, ItemStack stack) {}
            }
        """.trimIndent())
        val actions = com.modporter.rules.neoforge1211to2612.Neo2612SmithingPreview.plan(unit, "example.LegacyVanillaLayers")
        assertEquals(1, actions.size)
        actions.forEach { it() }
        val migrated = com.github.javaparser.StaticJavaParser.parse(unit.toString()).toString()
        assertContains(migrated, "ArmorStandRenderState armorStandPreview")
        assertContains(migrated, "setRenderData(example.LegacyVanillaLayers.ENTITY, this.modporterSmithingStand)")
        assertContains(migrated, "draw(this.modporterSmithingStand, stack)")
        assertTrue(migrated.indexOf("leftHandItemState.clear()") < migrated.indexOf("ci.cancel()"))
        assertFalse("Nullable private ArmorStandRenderState" in migrated, migrated)
    }

    @Test fun `Cumulus worker screen retires only an unread duplicate cube map`() {
        val title = """
            package example;
            import net.minecraft.client.renderer.CubeMap;
            class MenuScreen {
                public final CubeMap CUBE_MAP = new CubeMap(EXAMPLE_CUBE);
            }
        """.trimIndent()
        val menu = com.github.javaparser.StaticJavaParser.parse("""
            package example;
            import net.minecraft.client.renderer.CubeMap;
            import com.aetherteam.cumulus.api.Menu;
            class Menus {
                static final Menu EXAMPLE = new Menu(ICON, LABEL, new MenuScreen(), new Menu.Properties().panorama(new CubeMap(EXAMPLE_CUBE)));
            }
        """.trimIndent())
        val unit = com.github.javaparser.StaticJavaParser.parse(title)
        val actions = com.modporter.rules.neoforge1211to2612.Neo2612CumulusCubeMap.plan(unit, listOf(unit, menu))
        assertEquals(1, actions.size)
        actions.forEach { it() }
        assertFalse("new CubeMap" in unit.toString())
        assertContains(menu.toString(), "panorama(new CubeMap(EXAMPLE_CUBE))")

        val retained = com.github.javaparser.StaticJavaParser.parse(title.replace("CUBE_MAP = new CubeMap(EXAMPLE_CUBE);",
            "CUBE_MAP = new CubeMap(EXAMPLE_CUBE); CubeMap renderInput() { return this.CUBE_MAP; }"))
        assertTrue(com.modporter.rules.neoforge1211to2612.Neo2612CumulusCubeMap.plan(retained, listOf(retained, menu)).isEmpty())
    }

    private fun fixture(base: Path = temp): Pair<Path, Path> {
        val source = base.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = base.resolve("api")
        mapOf(
            "net/minecraft/server/MinecraftServer.java" to """
                package net.minecraft.server;
                public class MinecraftServer { public net.minecraft.world.level.GameRules getGameRules() { return null; } }
            """.trimIndent(),
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public class Level {
                    public GameRules getGameRules() { return null; }
                    public boolean isClientSide() { return false; }
                }
            """.trimIndent(),
            "net/minecraft/server/level/ServerLevel.java" to """
                package net.minecraft.server.level;
                public class ServerLevel extends net.minecraft.world.level.Level {
                    public net.minecraft.world.level.storage.DimensionDataStorage getDataStorage() { return null; }
                }
            """.trimIndent(),
            "net/minecraft/world/level/GameRules.java" to """
                package net.minecraft.world.level;
                public class GameRules {
                    public static final Key<BooleanValue> RULE_DOFIRETICK = null;
                    public static final Key<BooleanValue> RULE_DOMOBSPAWNING = null;
                    public static final Key<BooleanValue> RULE_DAYLIGHT = null;
                    public static final Key<BooleanValue> RULE_DISABLE_RAIDS = null;
                    public static final Key<IntegerValue> RULE_RANDOMTICKING = null;
                    public static <T extends Value<T>> Key<T> register(String id, Category category, Type<T> type) { return null; }
                    public <T extends Value<T>> T getRule(Key<T> key) { return null; }
                    public boolean getBoolean(Key<BooleanValue> key) { return false; }
                    public int getInt(Key<IntegerValue> key) { return 0; }
                    public void assignFrom(GameRules other, net.minecraft.server.MinecraftServer server) {}
                    public static final class Key<T extends Value<T>> {}
                    public static class Type<T extends Value<T>> {}
                    public enum Category { UPDATES }
                    public abstract static class Value<T extends Value<T>> {}
                    public static class BooleanValue extends Value<BooleanValue> {
                        public static Type<BooleanValue> create(boolean value) { return null; }
                        public static Type<BooleanValue> create(boolean value, java.util.function.BiConsumer<net.minecraft.server.MinecraftServer, BooleanValue> callback) { return null; }
                        public boolean get() { return false; }
                        public void set(boolean value, net.minecraft.server.MinecraftServer server) {}
                    }
                    public static class IntegerValue extends Value<IntegerValue> {
                        public int get() { return 0; }
                        public void set(int value, net.minecraft.server.MinecraftServer server) {}
                    }
                }
            """.trimIndent(),
            "net/minecraft/nbt/Tag.java" to "package net.minecraft.nbt; public interface Tag {}",
            "net/minecraft/nbt/CompoundTag.java" to """
                package net.minecraft.nbt;
                public class CompoundTag implements Tag {
                    public void putInt(String key, int value) {}
                    public void remove(String key) {}
                    public int getInt(String key) { return 0; }
                    public boolean contains(String key) { return false; }
                }
            """.trimIndent(),
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/util/datafix/DataFixTypes.java" to "package net.minecraft.util.datafix; public enum DataFixTypes { LEVEL, UNKNOWN }",
            "net/minecraft/world/level/saveddata/SavedData.java" to """
                package net.minecraft.world.level.saveddata;
                public abstract class SavedData {
                    public abstract net.minecraft.nbt.CompoundTag save(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries);
                    public void setDirty() {}
                    public static class Factory<T extends SavedData> {
                        public Factory(java.util.function.Supplier<T> constructor, java.util.function.BiFunction<net.minecraft.nbt.CompoundTag, net.minecraft.core.HolderLookup.Provider, T> deserializer) {}
                        public Factory(java.util.function.Supplier<T> constructor, java.util.function.BiFunction<net.minecraft.nbt.CompoundTag, net.minecraft.core.HolderLookup.Provider, T> deserializer, net.minecraft.util.datafix.DataFixTypes type) {}
                    }
                }
            """.trimIndent(),
            "net/minecraft/world/level/saveddata/maps/MapItemSavedData.java" to """
                package net.minecraft.world.level.saveddata.maps;
                public class MapItemSavedData extends net.minecraft.world.level.saveddata.SavedData {
                    @Override public net.minecraft.nbt.CompoundTag save(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries) { return tag; }
                    public static MapItemSavedData load(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.HolderLookup.Provider registries) { return null; }
                    public int centerX;
                }
            """.trimIndent(),
            "net/minecraft/world/level/storage/DimensionDataStorage.java" to """
                package net.minecraft.world.level.storage;
                import net.minecraft.world.level.saveddata.SavedData;
                public class DimensionDataStorage {
                    public <T extends SavedData> T computeIfAbsent(SavedData.Factory<T> factory, String name) { return null; }
                    public <T extends SavedData> T get(SavedData.Factory<T> factory, String name) { return null; }
                    public void set(String name, SavedData data) {}
                    public void save() {}
                }
            """.trimIndent(),
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.nbt.CompoundTag;
                public abstract class Entity {
                    public boolean save(CompoundTag tag) { return true; }
                    public void load(CompoundTag tag) {}
                    protected abstract void readAdditionalSaveData(CompoundTag tag);
                    protected void addAdditionalSaveData(CompoundTag tag) {}
                }
            """.trimIndent(),
            "net/minecraft/world/entity/EntityType.java" to """
                package net.minecraft.world.entity;
                public class EntityType<T extends Entity> {
                    public T create(net.minecraft.world.level.Level level) { return null; }
                    public static class Builder<T extends Entity> {
                        public static <T extends Entity> Builder<T> of() { return null; }
                        public EntityType<T> build(String name) { return null; }
                    }
                }
            """.trimIndent(),
            "net/neoforged/neoforge/registries/DeferredRegister.java" to """
                package net.neoforged.neoforge.registries;
                public class DeferredRegister<T> {
                    public <I extends T> Object register(String name, java.util.function.Supplier<? extends I> supplier) { return null; }
                    public <I extends T> Object register(String name, java.util.function.Function<Object, ? extends I> function) { return null; }
                }
            """.trimIndent()
        ).forEach { (path, value) -> put(api, path, value) }
        return source to api
    }

    private fun pass(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(source)
    }

    private val target = "net.minecraft.world.level.gamerules.GameRules"

    @Test fun `vanilla game rule reads and writes move to their registered 26_1_2 rules`() {
        val (source, api) = fixture()
        val rules = put(source, "src/main/java/example/Rules.java", """
            package example;
            import net.minecraft.world.level.GameRules;
            class Rules {
                boolean read(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.Level any, net.minecraft.server.MinecraftServer server) {
                    level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
                    level.getGameRules().assignFrom(server.getGameRules(), server);
                    int speed = server.getGameRules().getInt(GameRules.RULE_RANDOMTICKING);
                    return level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).get() && any.getGameRules().getBoolean(GameRules.RULE_DISABLE_RAIDS) && speed > 0;
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = rules.readText()
        val helper = "com.modporter.generated.example.v2612.gamerules.LegacyGameRules"
        assertTrue(output.contains("level.getGameRules().set($target.SPAWN_MOBS, false, server);"), output)
        assertTrue(output.contains("level.getGameRules().setAll(server.getGameRules(), server);"), output)
        assertTrue(output.contains("int speed = server.getGameRules().get($target.RANDOM_TICK_SPEED).intValue();"), output)
        assertTrue(output.contains("return level.getGameRules().get($target.SPAWN_MOBS).booleanValue() && (!$helper.of(any).get($target.RAIDS).booleanValue()) && speed > 0;"), output)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/gamerules/LegacyGameRules.java").readText()
        assertTrue(generated.contains("server.getGameRules()") && generated.contains("new GameRules(key.enabledFeatures())"), generated)
        val notes = result.notes.filter { it.section == "26.1.2 game rules" }.map { it.text }
        assertTrue(notes.size == 2 && notes.any { "GameRuleRegistryFix.java:64" in it } && notes.any { "setAll" in it }, notes.joinToString(" | "))
    }

    @Test fun `all callers must pass the same level after its client side early return`() {
        for (guarded in listOf(true, false)) {
            val (source, api) = fixture()
            val original = """
                package example;
                import net.minecraft.world.level.Level;
                import net.minecraft.world.level.GameRules;
                class Case {
                    void tick(Level level, Level other) {
                        if (${if (guarded) "level" else "other"}.isClientSide()) { return; }
                        readTime(level);
                    }
                    private boolean readTime(Level level) {
                        return level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT);
                    }
                }
            """.trimIndent()
            val file = put(source, "src/main/java/example/Case.java", original)
            val result = pass(source, api)
            if (guarded) {
                assertTrue(result.errors.isEmpty(), result.errors.joinToString())
                assertContains(file.readText(), "GameRules.ADVANCE_TIME")
            } else {
                assertTrue(result.errors.any { "possibly client-side read" in it }, result.errors.joinToString())
                assertEquals(original, file.readText())
            }
        }
    }

    @Test fun `mod rules, changed rules, client daylight reads and out of range writes fail closed`() {
        val cases = mapOf(
            "register" to ("""
                package example;
                import net.minecraft.world.level.GameRules;
                class Case { static final Object RULE = GameRules.register("modRule", GameRules.Category.UPDATES, GameRules.BooleanValue.create(true)); }
            """ to "declared outside the @Mod class"),
            "fire" to ("""
                package example;
                import net.minecraft.world.level.GameRules;
                class Case { boolean fire(net.minecraft.server.level.ServerLevel level) { return level.getGameRules().getBoolean(GameRules.RULE_DOFIRETICK); } }
            """ to "fire_spread_radius_around_player"),
            "daylight" to ("""
                package example;
                import net.minecraft.world.level.GameRules;
                class Case { boolean day(net.minecraft.world.level.Level level) { return level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT); } }
            """ to "possibly client-side read of doDaylightCycle"),
            "range" to ("""
                package example;
                import net.minecraft.world.level.GameRules;
                class Case { void set(net.minecraft.server.level.ServerLevel level, int speed) { level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(speed, null); } }
            """ to "Codec.intRange"),
            "value" to ("""
                package example;
                import net.minecraft.world.level.GameRules;
                class Case { Object rule() { return GameRules.RULE_DOMOBSPAWNING; } }
            """ to "net.minecraft.world.level.gamerules.GameRules")
        )
        for ((name, case) in cases) {
            val (source, api) = fixture(temp.resolve(name).createDirectories())
            put(source, "src/main/java/example/Case.java", case.first.trimIndent())
            val result = pass(source, api)
            assertTrue(result.errors.any { case.second in it }, "$name: " + result.errors.joinToString())
        }
    }

    @Test fun `saved data refuses a source-only data fix enum member`() {
        val (source, api) = fixture()
        val file = put(source, "src/main/java/example/Unmapped.java", """
            package example;
            import net.minecraft.world.level.saveddata.SavedData;
            import net.minecraft.util.datafix.DataFixTypes;
            public abstract class Unmapped extends SavedData {
                static SavedData.Factory<Unmapped> factory() {
                    return new SavedData.Factory<>(() -> null, (tag, registries) -> null, DataFixTypes.UNKNOWN);
                }
            }
        """.trimIndent())
        val original = file.readText()
        val result = pass(source, api)
        assertTrue(result.errors.any { "saved data fix type" in it }, result.errors.joinToString())
        assertEquals(original, file.readText())
    }

    @Test fun `saved data keeps its 1_21_1 file and compound through the generated storage and mixin`() {
        val (source, api) = fixture()
        val data = put(source, "src/main/java/example/Data.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.saveddata.SavedData;
            public class Data extends SavedData {
                private static final SavedData.Factory<Data> FACTORY = new SavedData.Factory<>(
                        Data::new, Data::load);
                private static final SavedData.Factory<Data> LEVEL = new SavedData.Factory<>(
                        Data::new, Data::load, net.minecraft.util.datafix.DataFixTypes.LEVEL);
                int value;
                static Data load(CompoundTag tag, HolderLookup.Provider registries) { Data data = new Data(); data.value = tag.getInt("value"); return data; }
                @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) { tag.putInt("value", value); return tag; }
                static Data get(net.minecraft.server.level.ServerLevel level) {
                    return level.getDataStorage().computeIfAbsent(new SavedData.Factory<>(Data::new, Data::load), "exampleData");
                }
                static void put(net.minecraft.server.level.ServerLevel level, Data data) { level.getDataStorage().set("exampleData", data); }
                void backup(HolderLookup.Provider registries) { Backup.write(this, registries); }
            }
        """.trimIndent())
        val backup = put(source, "src/main/java/example/Backup.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.saveddata.SavedData;
            public class Backup {
                public static <T extends SavedData> void write(T data, HolderLookup.Provider registries) {
                    data.save(new CompoundTag(), registries);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = data.readText()
        val pkg = "com.modporter.generated.example.v2612.saveddata"
        assertTrue(output.contains("public class Data extends $pkg.LegacySavedData {"), output)
        assertTrue(output.contains("$pkg.LegacySavedData.Factory<Data> FACTORY = new $pkg.LegacySavedData.Factory<>(Data::new, Data::load);"), output)
        assertTrue(output.contains("Data::new, Data::load, net.minecraft.util.datafix.DataFixTypes.LEVEL)"), output)
        assertTrue(output.contains("return $pkg.LegacySavedDataStorage.computeIfAbsent(level.getDataStorage(), new $pkg.LegacySavedData.Factory<>(Data::new, Data::load), \"exampleData\");"), output)
        assertTrue(output.contains("$pkg.LegacySavedDataStorage.set(level.getDataStorage(), \"exampleData\", data);"), output)
        val backupOutput = backup.readText()
        assertTrue(backupOutput.contains("<T extends SavedData & $pkg.LegacyPersistentData> void write(T data,"), backupOutput)
        assertTrue(backupOutput.contains("data.save(new CompoundTag(), registries);"), backupOutput)
        val folder = source.resolve("src/main/java/com/modporter/generated/example/v2612/saveddata")
        assertTrue(folder.resolve("LegacySavedData.java").readText().contains("public abstract CompoundTag save(CompoundTag tag, HolderLookup.Provider registries);"))
        val storage = folder.resolve("LegacySavedDataStorage.java").readText()
        assertTrue(storage.contains("private static final String NAMESPACE = \"example\";") && storage.contains("world.resolve(\"DIM-1\")"), storage)
        val mixin = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacySavedDataFileMixin.java").readText()
        assertTrue(mixin.contains("@Mixin(SavedDataStorage.class)") && mixin.contains("$pkg.LegacySavedDataStorage.legacyFile(id, this.level, this.dataFolder)"), mixin)
        val notes = result.notes.filter { it.section == "1.21.1 saved data files" }.map { it.text }
        assertTrue(notes.size == 2 && notes.all { "<\"exampleData\">.dat" in it }, notes.joinToString(" | "))
    }

    @Test fun `the generic saved data writer refuses callers that may pass platform data`() {
        val (source, api) = fixture()
        val original = """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.saveddata.SavedData;
            import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
            class Backup {
                static <T extends SavedData> void write(T data, HolderLookup.Provider registries) {
                    data.save(new CompoundTag(), registries);
                }
                void fromPlatform(MapItemSavedData data, HolderLookup.Provider registries) { write(data, registries); }
            }
        """.trimIndent()
        val backup = put(source, "src/main/java/example/Backup.java", original)
        val result = pass(source, api)
        assertTrue(result.errors.any { "only a project data class keeps" in it }, result.errors.joinToString())
        assertEquals(original, backup.readText())
    }

    @Test fun `project map data keeps its 1_21_1 file and keys through the map data transport`() {
        val (source, api) = fixture()
        val maze = put(source, "src/main/java/example/MazeData.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.level.saveddata.SavedData;
            import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
            public class MazeData extends MapItemSavedData {
                public int yCenter;
                public static MazeData load(CompoundTag nbt, HolderLookup.Provider registries) {
                    MapItemSavedData data = MapItemSavedData.load(nbt, registries);
                    MazeData maze = new MazeData();
                    maze.centerX = data.centerX;
                    maze.yCenter = nbt.getInt("yCenter");
                    return maze;
                }
                @Override public CompoundTag save(CompoundTag nbt, HolderLookup.Provider registries) {
                    CompoundTag ret = super.save(nbt, registries);
                    ret.putInt("yCenter", this.yCenter);
                    return ret;
                }
                static MazeData get(net.minecraft.server.level.ServerLevel level, String name) {
                    return level.getDataStorage().get(new SavedData.Factory<>(() -> null, MazeData::load), name);
                }
                static void put(net.minecraft.server.level.ServerLevel level, MazeData data, String name) { level.getDataStorage().set(name, data); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.saveddata"
        val output = maze.readText().replace(Regex("\\s+"), " ")
        assertTrue(output.contains("public class MazeData extends MapItemSavedData implements $pkg.LegacyPersistentData {") &&
            output.contains("MapItemSavedData data = $pkg.LegacyMapItemSavedData.load(nbt, registries);") &&
            output.contains("CompoundTag ret = $pkg.LegacyMapItemSavedData.save(this, nbt, registries);") &&
            output.contains("$pkg.LegacySavedDataStorage.get(level.getDataStorage(), new ") && output.contains("$pkg.LegacySavedDataStorage.set(level.getDataStorage(), name, data)"), output)
        val folder = source.resolve("src/main/java/com/modporter/generated/example/v2612/saveddata")
        val transport = folder.resolve("LegacyMapItemSavedData.java").readText()
        assertTrue(transport.contains("DataFixTypes.SAVED_DATA_MAP_DATA.update(") && transport.contains("LEGACY_DATA_VERSION = 3955") &&
            transport.contains("MapItemSavedData.CODEC.parse(ops, canonical)"), transport)
        assertTrue(folder.resolve("LegacySavedDataStorage.java").readText().contains("<T extends SavedData & LegacyPersistentData>"))
    }

    @Test fun `vanilla saved data subclasses and other storage members fail closed`() {
        val cases = mapOf(
            "map" to ("""
                package example;
                class Case extends net.minecraft.world.level.saveddata.maps.MapItemSavedData {}
            """ to "inherits the 1.21.1 MapItemSavedData#save"),
            "save" to ("""
                package example;
                class Case { void save(net.minecraft.world.level.storage.DimensionDataStorage storage) { storage.save(); } }
            """ to "DimensionDataStorage#save has no 26.1.2 counterpart")
        )
        for ((name, case) in cases) {
            val (source, api) = fixture(temp.resolve(name).createDirectories())
            put(source, "src/main/java/example/Case.java", case.first.trimIndent())
            val result = pass(source, api)
            assertTrue(result.errors.any { case.second in it }, "$name: " + result.errors.joinToString())
        }
    }

    @Test fun `simple container lists retain insertion order and reject unrelated item writers`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/nbt/ListTag.java", "package net.minecraft.nbt; public class ListTag implements Tag {}")
        put(api, "net/minecraft/nbt/CompoundTag.java", """
            package net.minecraft.nbt;
            public class CompoundTag implements Tag {
                public ListTag getList(String name, int type) { return null; }
                public Tag put(String key, Tag data) { return data; }
            }
        """)
        put(api, "net/minecraft/world/SimpleContainer.java", """
            package net.minecraft.world;
            import net.minecraft.nbt.ListTag;
            import net.minecraft.core.HolderLookup;
            public class SimpleContainer {
                public ListTag createTag(HolderLookup.Provider provider) { return null; }
                public void fromTag(ListTag tag, HolderLookup.Provider provider) {}
            }
        """)
        val text = """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.world.SimpleContainer;
            public abstract class Collector extends net.minecraft.world.entity.Entity {
                abstract SimpleContainer storage();
                abstract HolderLookup.Provider access();
                @Override protected void readAdditionalSaveData(CompoundTag tag) { readBag(tag, access()); }
                @Override protected void addAdditionalSaveData(CompoundTag tag) { writeBag(tag, access()); }
                public void readBag(CompoundTag tag, HolderLookup.Provider lookup) {
                    storage().fromTag(tag.getList("Bag", 10), lookup);
                }
                public void writeBag(CompoundTag tag, HolderLookup.Provider lookup) {
                    tag.put("Bag", storage().createTag(lookup));
                }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/Collector.java", text)
        val bad = text.replace("storage().createTag(lookup)", "new net.minecraft.nbt.ListTag()")
        file.writeText(bad)
        val rejected = pass(source, api)
        assertTrue(rejected.errors.any { "provenance" in it }, rejected.errors.joinToString())
        assertEquals(bad, file.readText())
        file.writeText(text)
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue("LegacyEntityNbt.loadContainer(storage()," in output, output)
        assertTrue("LegacyEntityNbt.saveContainer(storage(), lookup)" in output, output)
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/entity/LegacyEntityNbt.java").readText()
        assertTrue("container instanceof PlayerEnderChestContainer" in helper && "container.addItem(stack)" in helper, helper)
        assertTrue("entries.add(markItem(ItemStack.CODEC.encodeStart" in helper, helper)
        assertTrue("parseItem(registries, entries.getCompoundOrEmpty(index), legacy)" in helper, helper)
    }

    @Test fun `entity compound data, creation and registered builders keep their 1_21_1 effect`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public class Registries { public static final Object ENTITY_TYPE = new Object(); }
        """.trimIndent())
        put(api, "net/neoforged/neoforge/registries/RegisterEvent.java", """
            package net.neoforged.neoforge.registries;
            public class RegisterEvent { public void register(Object key, Object id, java.util.function.Supplier<?> value) {} }
        """.trimIndent())
        val portal = put(source, "src/main/java/example/Portal.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            public class Portal extends net.minecraft.world.entity.Entity {
                int life;
                void capture(Portal[] portals, int index, CompoundTag out) {
                    portals[index++].addAdditionalSaveData(out);
                }
                void captureList(java.util.List<Portal> portals, int index, CompoundTag out) {
                    portals.get(index++).addAdditionalSaveData(out);
                }
                @Override protected void readAdditionalSaveData(CompoundTag compound) { this.life = compound.getInt("Life"); }
                @Override protected void addAdditionalSaveData(CompoundTag compound) {
                    super.addAdditionalSaveData(compound);
                    if (life == 0) compound.remove("Life" + life++);
                    if (life < 0) return;
                    compound.putInt("Life", life);
                }
                Object copy(net.minecraft.world.entity.EntityType<?> type, net.minecraft.world.level.Level level, CompoundTag tag) {
                    net.minecraft.world.entity.Entity created = type.create(level);
                    if (this.save(tag)) created.load(tag);
                    return created;
                }
            }
        """.trimIndent())
        val types = put(source, "src/main/java/example/Types.java", """
            package example;
            import net.minecraft.world.entity.EntityType;
            import net.neoforged.neoforge.registries.DeferredRegister;
            class Types {
                static final String MODID = "example";
                static final DeferredRegister<EntityType<?>> TYPES = new DeferredRegister<>();
                static final Object PORTAL = TYPES.register("portal", () -> EntityType.Builder.<Portal>of().build(MODID + ":portal"));
                Object entry;
                void dynamic(net.neoforged.neoforge.registries.RegisterEvent event, net.minecraft.resources.ResourceLocation id) {
                    event.register(net.minecraft.core.registries.Registries.ENTITY_TYPE, id, () -> {
                        this.entry = EntityType.Builder.<Portal>of().build(id.toString());
                        return this.entry;
                    });
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val helper = "com.modporter.generated.example.v2612.entity.LegacyEntityNbt"
        val output = portal.readText()
        assertTrue(output.split("portals[index++]").size == 2 && "final var modporterEntity" in output, output)
        assertTrue("ResourceKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE, id)" in types.readText(), types.readText())
        assertTrue(output.contains("protected void readAdditionalSaveData(net.minecraft.world.level.storage.ValueInput input) {") &&
            output.contains("CompoundTag compound = $helper.tag(input);"), output)
        assertTrue(output.contains("protected void addAdditionalSaveData(net.minecraft.world.level.storage.ValueOutput output) {") &&
            output.contains("CompoundTag compound = new CompoundTag();") && output.contains("} finally {") && output.contains("output.store(compound);"), output)
        assertTrue(output.contains("$helper.discard(output, compound, \"Life\" + life++);"), output)
        assertTrue("$helper.writeParent(compound, output, super::addAdditionalSaveData);" in output, output)
        assertEquals(1, output.split("life++").size - 1)
        assertEquals(1, output.split("portals.get(index++)").size - 1)
        assertTrue("final var modporterEntity" in output && "= portals.get(index++);" in output, output)
        assertTrue(output.contains("type.create(level, net.minecraft.world.entity.EntitySpawnReason.LOAD)"), output)
        assertTrue(output.contains("if ($helper.saveEntity(this, tag)) $helper.loadEntity(created, tag);"), output)
        assertTrue(types.readText().replace(Regex("\\s+"), " ").contains("TYPES.register(\"portal\", modporterEntityTypeId -> EntityType.Builder.<Portal>of().build(" +
            "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE, modporterEntityTypeId)))"), types.readText())
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/entity/LegacyEntityNbt.java").readText()
        assertTrue(generated.contains("com.modporter.generated.example.v2612.mixin.LegacyFoodDataAccessor"), generated)
        // Lead decision 3: written stacks carry their data version; unmarked (1.21.1) stacks run the vanilla ITEM_STACK fixer from 3955.
        assertTrue(generated.contains("private static final String DATA_VERSION = \"modporter:data_version\";") && generated.contains("LEGACY_DATA_VERSION = 3955") &&
            generated.contains("References.ITEM_STACK") && generated.contains("markItem(ItemStack.CODEC.encode(") &&
            generated.contains("ItemStack.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), upgradeItem(tag, legacy))") &&
            generated.contains("legacy ? LEGACY_DATA_VERSION : currentDataVersion()"), generated)
    }

    @Test fun `project data naming the item data version key fails closed`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Case.java", """
            package example;
            class Case { void put(net.minecraft.nbt.CompoundTag tag) { tag.putInt("modporter:data_version", 1); } }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.any { "names the key modporter:data_version" in it }, result.errors.joinToString())
    }

    @Test fun `a mod rule is a registered 26_1_2 rule with its callback, world value and client reads`() {
        val (source, api) = fixture()
        put(api, "net/neoforged/fml/common/Mod.java", "package net.neoforged.fml.common; public @interface Mod { String value(); }")
        val mod = put(source, "src/main/java/example/ExampleMod.java", """
            package example;
            import net.minecraft.world.level.GameRules;
            @net.neoforged.fml.common.Mod("example")
            public class ExampleMod {
                public static final GameRules.Key<GameRules.BooleanValue> ENFORCED = GameRules.register("tfEnforcedProgression", GameRules.Category.UPDATES, GameRules.BooleanValue.create(true, (server, enforced) -> ExampleMod.send(enforced.get())));
                static void send(boolean value) {}
            }
        """.trimIndent())
        val reader = put(source, "src/main/java/example/Reader.java", """
            package example;
            class Reader {
                boolean read(net.minecraft.world.level.Level level) { return level.getGameRules().getBoolean(ExampleMod.ENFORCED); }
                void write(net.minecraft.world.level.Level level, boolean value) { level.getGameRules().getRule(ExampleMod.ENFORCED).set(value, null); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.gamerules"
        assertTrue(mod.readText().replace(Regex("\\s+"), " ").contains("public static final net.minecraft.world.level.gamerules.GameRule<Boolean> ENFORCED = " +
            "$pkg.LegacyModGameRules.registerBoolean(\"tfEnforcedProgression\", \"tf_enforced_progression\", " +
            "net.minecraft.world.level.gamerules.GameRuleCategory.UPDATES, true, (server, enforced) -> ExampleMod.send(enforced));"), mod.readText())
        val read = reader.readText().replace(Regex("\\s+"), " ")
        assertTrue(read.contains("return $pkg.LegacyGameRules.of(level).get(ExampleMod.ENFORCED).booleanValue();") &&
            read.contains("$pkg.LegacyGameRules.of(level).set(ExampleMod.ENFORCED, value, null);"), read)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/gamerules/LegacyModGameRules.java").readText()
        assertTrue(generated.contains("@EventBusSubscriber(modid = \"example\")") && generated.contains("GameRuleChangedEvent"), generated)
        val registered = mixins.registered(source).map { it.name }
        assertTrue(listOf("LegacyGameRuleFileMixin", "LegacyGameRuleLanguageMixin", "LegacyGameRuleCommandMixin", "LegacyGameRuleRecreateMixin").all { it in registered },
            registered.toString())
        // The 1.21.1 name stays a /gamerule literal with the 1.21.1 feedback, and re-creation migrates the stored value.
        assertTrue(generated.contains("Commands.literal(rule.legacyId())") && generated.contains("\"commands.gamerule.query\", rule.legacyId()") &&
            generated.contains("\"commands.gamerule.set\", rule.legacyId()"), generated)
        val recreate = mixins.registered(source).single { it.name == "LegacyGameRuleRecreateMixin" }
        assertTrue(recreate.target == "net.minecraft.world.level.storage.LevelStorageSource" && recreate.source.contains("type == GameRuleMap.TYPE") &&
            recreate.source.contains("$pkg.LegacyModGameRules.migrate(data)"), recreate.source)
        assertTrue(mixins.registered(source).single { it.name == "LegacyGameRuleCommandMixin" }.source.contains("$pkg.LegacyModGameRules.commandAliases(base)"))
    }

    @Test fun `function gamerule commands take the GameRuleRegistryFix ids and values, mod rules keep their literal`() {
        val (source, api) = fixture()
        put(api, "net/neoforged/fml/common/Mod.java", "package net.neoforged.fml.common; public @interface Mod { String value(); }")
        put(source, "src/main/java/example/ExampleMod.java", """
            package example;
            import net.minecraft.world.level.GameRules;
            @net.neoforged.fml.common.Mod("example")
            public class ExampleMod {
                public static final GameRules.Key<GameRules.BooleanValue> ENFORCED = GameRules.register("tfEnforcedProgression", GameRules.Category.UPDATES, GameRules.BooleanValue.create(true));
            }
        """.trimIndent())
        val function = put(source, "src/main/resources/data/example/function/dev_new_world.mcfunction",
            "gamerule doDaylightCycle false\r\n# gamerule doFireTick false\r\n  gamerule disableRaids true\r\ngamerule randomTickSpeed -1\r\n" +
                "gamerule keepInventory\r\ngamerule tfEnforcedProgression false\r\nexecute in example:dim run teleport ~ 128 ~\r\n")
        val functions = com.modporter.rules.neoforge1211to2612.Neo2612GameRuleFunctions()
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins, gameRuleFunctions = functions).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val written = mutableMapOf<Path, String>()
        val notes = functions.migrate(source, source.resolve("src/main/resources"), { it.readText() }) { file, text -> written[file] = text }
        assertEquals("gamerule advance_time false\r\n# gamerule doFireTick false\r\n  gamerule raids false\r\ngamerule random_tick_speed 0\r\n" +
            "gamerule keep_inventory\r\ngamerule tfEnforcedProgression false\r\nexecute in example:dim run teleport ~ 128 ~\r\n", written[function])
        val texts = notes.map { it.text }
        assertEquals(5, texts.size, texts.joinToString(" | "))
        assertTrue(texts.any { "GameRuleRegistryFix.java:58" in it && "advance_time" in it } && texts.any { "convertBooleanInverted" in it && "becomes `gamerule raids false`" in it } &&
            texts.any { "below the 26.1.2 minimum 0" in it && "ServerLevel.java:508" in it } && texts.any { "example:tf_enforced_progression" in it && "LegacyGameRuleCommandMixin" in it },
            texts.joinToString(" | "))
        // Anything without a proven 26.1.2 form fails closed: folded/removed and unknown rules, nested and macro commands,
        // inverted queries and out-of-range values without a proof, and a below-minimum value the project itself reads.
        val failing = mapOf(
            "gamerule doFireTick false" to "fire_spread_radius_around_player",
            "gamerule spawnChunkRadius 4" to "26.1.2 removed",
            "gamerule someOtherModRule true" to "names no 1.21.1 vanilla rule",
            "execute as @a run gamerule keepInventory true" to "inside another command",
            "\$gamerule keepInventory \$(value)" to "macro line",
            "gamerule disableRaids" to "would be negated",
            "gamerule maxEntityCramming -1" to "outside the 26.1.2 range",
            "gamerule keepInventory yes" to "not a literal true/false",
            "gamerule keepInventory \\" to "continues over several lines")
        for ((line, expected) in failing) {
            put(source, "src/main/resources/data/example/function/case.mcfunction", "$line\nsay done\n")
            val failure = assertFailsWith<IllegalArgumentException>(line) {
                functions.migrate(source, source.resolve("src/main/resources"), { it.readText() }) { _, _ -> }
            }
            assertTrue(expected in failure.message.orEmpty(), "$line: ${failure.message}")
        }
        put(source, "src/main/resources/data/example/function/case.mcfunction", "say done\n")
        functions.reader(source, "randomTickSpeed", "Reader.java")
        val failure = assertFailsWith<IllegalArgumentException> {
            functions.migrate(source, source.resolve("src/main/resources"), { it.readText() }) { _, _ -> }
        }
        assertTrue("the project itself reads or hooks the rule" in failure.message.orEmpty(), failure.message)
    }

    @Test fun `serializable data attachments keep their 21_1 compound through the generated serializer`() {
        val (source, api) = fixture()
        put(api, "net/neoforged/neoforge/common/util/INBTSerializable.java", """
            package net.neoforged.neoforge.common.util;
            public interface INBTSerializable<T extends net.minecraft.nbt.Tag> {
                T serializeNBT(net.minecraft.core.HolderLookup.Provider provider);
                void deserializeNBT(net.minecraft.core.HolderLookup.Provider provider, T nbt);
            }
        """.trimIndent())
        put(api, "net/neoforged/neoforge/attachment/IAttachmentHolder.java", "package net.neoforged.neoforge.attachment; public interface IAttachmentHolder {}")
        put(api, "net/neoforged/neoforge/attachment/IAttachmentSerializer.java",
            "package net.neoforged.neoforge.attachment; public interface IAttachmentSerializer<S extends net.minecraft.nbt.Tag, T> {}")
        put(api, "net/neoforged/neoforge/attachment/AttachmentType.java", """
            package net.neoforged.neoforge.attachment;
            import java.util.function.*;
            import net.neoforged.neoforge.common.util.INBTSerializable;
            public class AttachmentType<T> {
                public static <S extends net.minecraft.nbt.Tag, T extends INBTSerializable<S>> Builder<T> serializable(Supplier<T> supplier) { return null; }
                public static <S extends net.minecraft.nbt.Tag, T extends INBTSerializable<S>> Builder<T> serializable(Function<IAttachmentHolder, T> constructor) { return null; }
                public static <T> Builder<T> builder(Supplier<T> supplier) { return null; }
                public static class Builder<T> {
                    public Builder<T> serialize(IAttachmentSerializer<?, T> serializer) { return this; }
                    public Builder<T> copyOnDeath() { return this; }
                    public AttachmentType<T> build() { return null; }
                }
            }
        """.trimIndent())
        val data = put(source, "src/main/java/example/Data.java", """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.neoforged.neoforge.common.util.INBTSerializable;
            public class Data implements INBTSerializable<CompoundTag> {
                public CompoundTag serializeNBT(HolderLookup.Provider provider) { return new CompoundTag(); }
                public void deserializeNBT(HolderLookup.Provider provider, CompoundTag nbt) {}
            }
        """.trimIndent())
        val types = put(source, "src/main/java/example/Attachments.java", """
            package example;
            import java.util.function.Supplier;
            import net.neoforged.neoforge.attachment.AttachmentType;
            class Attachments {
                static final Supplier<AttachmentType<Data>> PLAIN = () -> AttachmentType.serializable(Data::new).copyOnDeath().build();
                static final Supplier<AttachmentType<Data>> TYPED = () -> AttachmentType.<net.minecraft.nbt.CompoundTag, Data>serializable(holder -> new Data()).build();
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.attachment"
        assertTrue(data.readText().contains("import $pkg.INBTSerializable;"), data.readText())
        val output = types.readText().replace(Regex("\\s+"), " ")
        assertTrue(output.contains("$pkg.LegacyAttachments.serializable(Data::new).copyOnDeath().build()") &&
            output.contains("$pkg.LegacyAttachments.<Data>serializable(holder -> new Data()).build()"), output)
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/attachment/LegacyAttachments.java").readText()
        assertTrue(helper.contains("output.store(tag);") && helper.contains("input.read(WHOLE)") && helper.contains("RegistryOps.HolderLookupAdapter"), helper)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/attachment/INBTSerializable.java").readText()
            .contains("public interface INBTSerializable<T extends Tag>"))
        assertEquals(2, result.notes.count { it.section == "26.1.2 data attachments" }, result.notes.joinToString())
        // A 21.1 serializer of its own (a tag with registries) has no exact 26.1.2 saved form.
        val source2 = temp.resolve("second/input").createDirectories()
        put(source2, "gradle.properties", "mod_id=example\n")
        put(source2, "src/main/java/example/Custom.java", """
            package example;
            class Custom implements net.neoforged.neoforge.attachment.IAttachmentSerializer<net.minecraft.nbt.CompoundTag, String> {}
        """.trimIndent())
        val failed = pass(source2, api)
        assertTrue(failed.errors.any { "implements the 21.1 IAttachmentSerializer<S, T>" in it }, failed.errors.joinToString())
    }

    @Test fun `a mod rule named like a 26_1_2 vanilla rule id fails closed`() {
        val (source, api) = fixture()
        put(api, "net/neoforged/fml/common/Mod.java", "package net.neoforged.fml.common; public @interface Mod { String value(); }")
        put(source, "src/main/java/example/ExampleMod.java", """
            package example;
            import net.minecraft.world.level.GameRules;
            @net.neoforged.fml.common.Mod("example")
            public class ExampleMod {
                public static final GameRules.Key<GameRules.BooleanValue> PVP = GameRules.register("pvp", GameRules.Category.UPDATES, GameRules.BooleanValue.create(true));
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.any { "cannot stay a /gamerule literal" in it && "minecraft:pvp" in it }, result.errors.joinToString())
    }

    private fun registrateShape(source: Path, api: Path, extra: String = ""): Path {
        put(api, "net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public class ResourceKey<T> {}")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public class ResourceLocation { public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; } }
        """.trimIndent())
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public class Registries { public static final net.minecraft.resources.ResourceKey<Object> ENTITY_TYPE = null; public static final net.minecraft.resources.ResourceKey<Object> ITEM = null; }
        """.trimIndent())
        put(source, "src/main/java/example/reg/BuilderCallback.java", """
            package example.reg;
            public interface BuilderCallback {
                <T> Object accept(String name, net.minecraft.resources.ResourceKey<?> type, AbstractBuilder<?> builder, java.util.function.Supplier<? extends T> creator);
            }
        """.trimIndent())
        put(source, "src/main/java/example/reg/AbstractBuilder.java", """
            package example.reg;
            public abstract class AbstractBuilder<T> {
                private final Registrate owner;
                private final String name;
                private final BuilderCallback callback;
                private final net.minecraft.resources.ResourceKey<?> registryKey;
                public AbstractBuilder(Registrate owner, String name, BuilderCallback callback, net.minecraft.resources.ResourceKey<?> registryKey) {
                    this.owner = owner;
                    this.name = name;
                    this.callback = callback;
                    this.registryKey = registryKey;
                }
                protected abstract T createEntry();
                public Object register() { return callback.accept(name, registryKey, this, this::createEntry); }
                public Registrate getOwner() { return this.owner; }
                public String getName() { return this.name; }
            }
        """.trimIndent())
        put(source, "src/main/java/example/reg/Registrate.java", """
            package example.reg;
            public class Registrate {
                private final String modid;
                public Registrate(String modid) { this.modid = modid; }
                public String getModid() { return this.modid; }
                protected <T> Object accept(String name, net.minecraft.resources.ResourceKey<?> type, AbstractBuilder<?> builder, java.util.function.Supplier<? extends T> creator) {
                    return new Object[] { net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(modid, name), type, creator };
                }
                public <E extends net.minecraft.world.entity.Entity> EntityBuilder<E> entity(String name) { return new EntityBuilder<>(this, name, this::accept); }
            }
        """.trimIndent())
        return put(source, "src/main/java/example/reg/EntityBuilder.java", """
            package example.reg;
            import net.minecraft.world.entity.EntityType;
            public class EntityBuilder<E extends net.minecraft.world.entity.Entity> extends AbstractBuilder<EntityType<E>> {
                public EntityBuilder(Registrate owner, String name, BuilderCallback callback) {
                    super(owner, name, callback, net.minecraft.core.registries.Registries.ENTITY_TYPE);
                }
                @Override protected EntityType<E> createEntry() {
                    EntityType.Builder<E> builder = EntityType.Builder.<E>of();
                    return builder.build(getName());
                }
                $extra
            }
        """.trimIndent())
    }

    @Test fun `a builder library's registered entity type builds with the key of its registration flow`() {
        val (source, api) = fixture()
        val builder = registrateShape(source, api)
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(builder.readText().replace(Regex("\\s+"), " ").contains("return com.modporter.generated.example.v2612.entity.LegacyEntityTypeKeys.build(builder, " +
            "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE, " +
            "net.minecraft.resources.Identifier.fromNamespaceAndPath(getOwner().getModid(), getName())));"), builder.readText())
        val guard = source.resolve("src/main/java/com/modporter/generated/example/v2612/entity/LegacyEntityTypeKeys.java").readText()
        assertTrue(guard.contains("BuiltInRegistries.ENTITY_TYPE.addCallback") && guard.contains("throw new IllegalStateException"), guard)
    }

    @Test fun `a builder whose entry is also created outside its registration fails closed`() {
        val (source, api) = fixture()
        registrateShape(source, api, "EntityType<E> peek() { return createEntry(); }")
        val result = pass(source, api)
        assertTrue(result.errors.any { "registration flow is not proven" in it && "is called directly" in it }, result.errors.joinToString())
    }

    @Test fun `entity writers that read their compound fail closed`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Case.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            public class Case extends net.minecraft.world.entity.Entity {
                @Override protected void readAdditionalSaveData(CompoundTag compound) {}
                @Override protected void addAdditionalSaveData(CompoundTag compound) { if (!compound.contains("Pos")) compound.putInt("X", 1); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.any { "wrote the base entity keys" in it }, result.errors.joinToString())
    }

    @Test fun `saved data backup mixin guards null cleanup prefix before immutable set lookup`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/BackupData.java", """
            package example;
            import java.io.File;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.saveddata.SavedData;
            public class BackupData extends SavedData {
                @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) { return tag; }
                public void save(File file, HolderLookup.Provider registries) { saveWithDatOld(file, registries); }
                private void saveWithDatOld(File file, HolderLookup.Provider registries) {}
                public static BackupData load(CompoundTag tag, HolderLookup.Provider registries) { return new BackupData(); }
                public static BackupData open(net.minecraft.server.level.ServerLevel level) {
                    return level.getDataStorage().computeIfAbsent(new SavedData.Factory<>(BackupData::new, BackupData::load), "backupData");
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val backupMixin = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacySavedDataBackupMixin.java").readText()
        assertTrue(backupMixin.contains("private static final Set<String> BACKUP_IDS = Set.of(\"backupData\");"), backupMixin)
        assertTrue(backupMixin.contains("if (name == null || !BACKUP_IDS.contains(name)) {"), backupMixin)
    }

    @Test fun `entity save overrides non-base reads cast receivers and deferred entity builder helper convert while invalid forms fail closed`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/entity/Entity.java", api.resolve("net/minecraft/world/entity/Entity.java").readText().replace(
            "public boolean save(net.minecraft.nbt.CompoundTag tag) { return true; }",
            """
            public boolean save(net.minecraft.nbt.CompoundTag tag) { return true; }
            public boolean saveAsPassenger(net.minecraft.nbt.CompoundTag tag) { return true; }
            public net.minecraft.nbt.CompoundTag saveWithoutId(net.minecraft.nbt.CompoundTag tag) { return tag; }
            """.trimIndent()
        ))
        val eagle = put(source, "src/main/java/example/Bird.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.entity.Entity;
            public class Bird extends Entity {
                @Override public boolean save(CompoundTag compound) {
                    compound.putString("id", "bird");
                    super.save(compound);
                    return true;
                }
                @Override public boolean saveAsPassenger(CompoundTag compound) {
                    return super.saveAsPassenger(compound);
                }
                @Override protected void readAdditionalSaveData(CompoundTag compound) {}
                @Override protected void addAdditionalSaveData(CompoundTag compound) {
                    if (compound.contains("CustomOnlyKey")) {
                        compound.putInt("Seen", 1);
                    }
                }
                static void loadInto(Entity entity, CompoundTag tag) {
                    ((Bird) entity).readAdditionalSaveData(tag);
                }
            }
        """.trimIndent())
        val reg = put(source, "src/main/java/example/Entities.java", """
            package example;
            import net.minecraft.world.entity.EntityType;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class Entities {
                static final DeferredRegister<EntityType<?>> REG = null;
                static final Object BIRD = REG.register("bird", () -> make(EntityType.Builder.of(), "bird"));
                private static EntityType make(EntityType.Builder builder, String name) {
                    return builder.build(name);
                }
            }
        """.trimIndent())
        val accepted = pass(source, api)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val birdText = eagle.readText()
        assertTrue(birdText.contains("public boolean save(net.minecraft.world.level.storage.ValueOutput output)"), birdText)
        assertTrue(birdText.contains("writeParentReturn(compound, output, super::save)"), birdText)
        assertTrue(birdText.contains("writeParentReturn(compound, output, super::saveAsPassenger)"), birdText)
        assertTrue(birdText.contains("final var modporterEntity"), birdText)
        val regText = reg.readText()
        assertTrue(regText.contains("make(EntityType.Builder builder, net.minecraft.resources.Identifier name)"), regText)
        assertTrue(regText.contains("Registries.ENTITY_TYPE, name"), regText)
        assertTrue(regText.contains("modporterEntityTypeId -> make("), regText)

        // Negative: reading caller compound inside save(CompoundTag) override fails closed.
        eagle.deleteExisting()
        reg.deleteExisting()
        put(source, "src/main/java/example/BadSave.java", """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.entity.Entity;
            public class BadSave extends Entity {
                @Override public boolean save(CompoundTag compound) {
                    if (compound.contains("Pos")) return false;
                    return super.save(compound);
                }
            }
        """.trimIndent())
        val refused = pass(source, api)
        assertTrue(refused.errors.any { "reads its caller compound" in it }, refused.errors.joinToString())
    }
}
