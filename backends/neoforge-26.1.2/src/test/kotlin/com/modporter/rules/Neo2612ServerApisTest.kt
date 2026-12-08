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

/** Removed server, player and command members: exact transports and precise fail-closed gates. */
class Neo2612ServerApisTest {
    @TempDir lateinit var temp: Path
    private val mixins = Neo2612GeneratedMixins()
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    private fun fixture(base: Path = temp): Pair<Path, Path> {
        val source = base.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = base.resolve("api")
        mapOf(
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { static Component literal(String text) { return null; } }",
            "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer {}",
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public class Level {
                    public boolean isClientSide;
                    public net.minecraft.server.MinecraftServer getServer() { return null; }
                    public net.minecraft.core.BlockPos getSharedSpawnPos() { return null; }
                    public long getDayTime() { return 0L; }
                }
            """.trimIndent(),
            "net/minecraft/server/level/ServerLevel.java" to """
                package net.minecraft.server.level;
                public class ServerLevel extends net.minecraft.world.level.Level {
                    public void setWeatherParameters(int clear, int rain, boolean raining, boolean thundering) {}
                }
            """.trimIndent(),
            "net/minecraft/world/level/GameRules.java" to """
                package net.minecraft.world.level;
                public class GameRules {
                    public static final Object RULE_DOMOBSPAWNING = null;
                }
            """.trimIndent(),
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public class Entity {
                    public net.minecraft.world.level.Level level() { return null; }
                    public net.minecraft.server.MinecraftServer getServer() { return null; }
                    protected int getPermissionLevel() { return 0; }
                    public boolean hasPermissions(int level) { return false; }
                    public boolean hurt(net.minecraft.world.damagesource.DamageSource source, float damage) { return false; }
                    public boolean isInvulnerableTo(net.minecraft.world.damagesource.DamageSource source) { return false; }
                    protected void markHurt() {}
                }
            """.trimIndent(),
            "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource {}",
            "net/minecraft/world/entity/player/Player.java" to """
                package net.minecraft.world.entity.player;
                public class Player extends net.minecraft.world.entity.Entity {
                    public void displayClientMessage(net.minecraft.network.chat.Component message, boolean overlay) {}
                }
            """.trimIndent(),
            "net/minecraft/server/level/ServerPlayer.java" to """
                package net.minecraft.server.level;
                public class ServerPlayer extends net.minecraft.world.entity.player.Player {
                    @Override public void displayClientMessage(net.minecraft.network.chat.Component message, boolean overlay) {}
                    public void sendSystemMessage(net.minecraft.network.chat.Component message, boolean overlay) {}
                    @Override protected int getPermissionLevel() { return 0; }
                }
            """.trimIndent(),
            "net/neoforged/neoforge/common/util/FakePlayer.java" to """
                package net.neoforged.neoforge.common.util;
                public class FakePlayer extends net.minecraft.server.level.ServerPlayer {
                    @Override public net.minecraft.server.MinecraftServer getServer() { return null; }
                }
            """.trimIndent(),
            "net/minecraft/commands/SharedSuggestionProvider.java" to "package net.minecraft.commands; public interface SharedSuggestionProvider { boolean hasPermission(int level); }",
            "net/minecraft/commands/CommandSourceStack.java" to """
                package net.minecraft.commands;
                public class CommandSourceStack implements SharedSuggestionProvider {
                    @Override public boolean hasPermission(int level) { return false; }
                    public CommandSourceStack withPermission(int level) { return this; }
                }
            """.trimIndent(),
            "net/minecraft/world/BossEvent.java" to """
                package net.minecraft.world;
                public abstract class BossEvent {
                    public enum BossBarColor { PINK }
                    public enum BossBarOverlay { PROGRESS }
                }
            """.trimIndent(),
            "net/minecraft/server/level/ServerBossEvent.java" to """
                package net.minecraft.server.level;
                public class ServerBossEvent extends net.minecraft.world.BossEvent {
                    public ServerBossEvent(net.minecraft.network.chat.Component name, net.minecraft.world.BossEvent.BossBarColor color, net.minecraft.world.BossEvent.BossBarOverlay overlay) {}
                }
            """.trimIndent(),
            "net/minecraft/world/level/chunk/LevelChunk.java" to "package net.minecraft.world.level.chunk; public class LevelChunk {}",
            "net/minecraft/world/level/dimension/DimensionType.java" to "package net.minecraft.world.level.dimension; public final class DimensionType { public Object effectsLocation() { return null; } }",
            "net/minecraft/world/level/NaturalSpawner.java" to """
                package net.minecraft.world.level;
                public final class NaturalSpawner {
                    public static class SpawnState {}
                    public static void spawnForChunk(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, SpawnState state, boolean friendlies, boolean enemies, boolean passives) {}
                }
            """.trimIndent(),
            "net/minecraft/server/level/TicketType.java" to """
                package net.minecraft.server.level;
                public class TicketType<T> {
                    public static <T> TicketType<T> create(String name, java.util.Comparator<T> comparator, int timeout) { return null; }
                }
            """.trimIndent(),
            "net/minecraft/world/item/DyeColor.java" to "package net.minecraft.world.item; public enum DyeColor { WHITE }",
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                public class LivingEntity extends Entity {
                    public boolean isDamageSourceBlocked(net.minecraft.world.damagesource.DamageSource source) { return false; }
                }
            """.trimIndent(),
            "net/minecraft/world/entity/animal/Animal.java" to """
                package net.minecraft.world.entity.animal;
                public class Animal extends net.minecraft.world.entity.LivingEntity {}
            """.trimIndent(),
            "net/minecraft/world/entity/animal/Sheep.java" to """
                package net.minecraft.world.entity.animal;
                public class Sheep extends Animal {
                    protected net.minecraft.world.item.DyeColor getOffspringColor(Animal first, Animal second) {
                        return net.minecraft.world.item.DyeColor.WHITE;
                    }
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

    private val helper = "com.modporter.generated.example.v2612.server.LegacyServerApis"

    @Test fun `entity servers, server player messages, permission levels and boss event ids move to their 26_1_2 equivalents`() {
        val (source, api) = fixture()
        val calls = put(source, "src/main/java/example/Calls.java", """
            package example;
            import net.minecraft.commands.CommandSourceStack;
            import net.minecraft.network.chat.Component;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerBossEvent;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.BossEvent;
            import net.minecraft.world.entity.Entity;
            public class Calls {
                public static final int CONFIG_LEVEL = 3;
                MinecraftServer server(ServerPlayer player, Entity entity) {
                    player.getServer();
                    return entity.getServer();
                }
                void tell(ServerPlayer player, boolean overlay) {
                    player.displayClientMessage(Component.literal("hi"), overlay);
                }
                boolean allowed(CommandSourceStack source, ServerPlayer player, net.minecraft.world.entity.player.Player other) {
                    return source.hasPermission(2) && source.hasPermission(CONFIG_LEVEL) && player.hasPermissions(Calls.CONFIG_LEVEL) && other.hasPermissions(4);
                }
                CommandSourceStack elevated(CommandSourceStack source) {
                    return source.withPermission(4);
                }
                ServerBossEvent bar(Component name) {
                    return new ServerBossEvent(name, BossEvent.BossBarColor.PINK, BossEvent.BossBarOverlay.PROGRESS);
                }
            }
        """.trimIndent())
        val portal = put(source, "src/main/java/example/Portal.java", """
            package example;
            public class Portal extends net.minecraft.world.entity.Entity {
                Object own() {
                    return getServer() == null ? super.getServer() : null;
                }
            }
        """.trimIndent())
        val fake = put(source, "src/main/java/example/Fake.java", """
            package example;
            public class Fake extends net.neoforged.neoforge.common.util.FakePlayer {
                Object own() {
                    return super.getServer();
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = calls.readText()
        assertTrue(output.contains("$helper.getServer(player);") && output.contains("return $helper.getServer(entity);"), output)
        assertTrue(output.contains("player.sendSystemMessage(Component.literal(\"hi\"), overlay);"), output)
        assertTrue(output.contains("return source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER) && " +
            "source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_ADMIN) && " +
            "player.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_ADMIN) && " +
            "other.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_OWNER);"), output)
        assertTrue(output.contains("return source.withPermission(net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(" +
            "net.minecraft.server.permissions.PermissionLevel.OWNERS));"), output)
        assertTrue(output.contains("return new ServerBossEvent($helper.createInsecureUUID(), name, BossEvent.BossBarColor.PINK, BossEvent.BossBarOverlay.PROGRESS);"), output)
        assertTrue(portal.readText().contains("return $helper.getServer(this) == null ? this.level().getServer() : null;"), portal.readText())
        assertTrue(fake.readText().contains("return net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();"), fake.readText())
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText()
        assertTrue(generated.contains("package com.modporter.generated.example.v2612.server;") && generated.contains("entity instanceof FakePlayer") &&
            generated.contains("return entity.level().getServer();") && generated.contains("Mth.createInsecureUUID(RANDOM)"), generated)
    }

    @Test fun `permission checks inside brigadier requirement lambdas take their 26_1_2 form`() {
        val (source, api) = fixture()
        put(api, "com/mojang/brigadier/Command.java", "package com.mojang.brigadier; public interface Command<S> { int run(Object context); }")
        put(api, "com/mojang/brigadier/builder/ArgumentBuilder.java", """
            package com.mojang.brigadier.builder;
            public abstract class ArgumentBuilder<S, T extends ArgumentBuilder<S, T>> {
                public T then(ArgumentBuilder<S, ?> argument) { return null; }
                public T requires(java.util.function.Predicate<S> requirement) { return null; }
                public T executes(com.mojang.brigadier.Command<S> command) { return null; }
            }
        """.trimIndent())
        put(api, "com/mojang/brigadier/builder/LiteralArgumentBuilder.java", """
            package com.mojang.brigadier.builder;
            public class LiteralArgumentBuilder<S> extends ArgumentBuilder<S, LiteralArgumentBuilder<S>> {}
        """.trimIndent())
        put(api, "com/mojang/brigadier/CommandDispatcher.java", """
            package com.mojang.brigadier;
            public class CommandDispatcher<S> { public void register(com.mojang.brigadier.builder.LiteralArgumentBuilder<S> command) {} }
        """.trimIndent())
        put(api, "net/minecraft/commands/Commands.java", """
            package net.minecraft.commands;
            public class Commands {
                public static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> literal(String name) { return null; }
            }
        """.trimIndent())
        val commands = put(source, "src/main/java/example/Cmds.java", """
            package example;
            import com.mojang.brigadier.CommandDispatcher;
            import net.minecraft.commands.CommandSourceStack;
            import net.minecraft.commands.Commands;
            class Cmds {
                static final int LEVEL = 3;
                static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
                    dispatcher.register(Commands.literal("iwm")
                        .then(Commands.literal("mob").requires(source -> source.hasPermission(2)).then(Commands.literal("on")))
                        .then(Commands.literal("cfg").requires((stack) -> stack.hasPermission(LEVEL))));
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = commands.readText()
        assertTrue(output.contains("requires(source -> source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))") &&
            output.contains("requires((stack) -> stack.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_ADMIN))"), output)
    }

    @Test fun `operator changes take their 26_1_2 form and plain entities keep the inherited 1_21_1 damage handling`() {
        val (source, api) = fixture()
        put(api, "com/mojang/authlib/GameProfile.java", "package com.mojang.authlib; public class GameProfile {}")
        put(api, "net/minecraft/server/players/PlayerList.java", """
            package net.minecraft.server.players;
            public class PlayerList {
                public void op(com.mojang.authlib.GameProfile profile) {}
                public void deop(com.mojang.authlib.GameProfile profile) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/world/damagesource/DamageSource.java", "package net.minecraft.world.damagesource; public class DamageSource {}")
        val ops = put(source, "src/main/java/example/Ops.java", """
            package example;
            import com.mojang.authlib.GameProfile;
            import net.minecraft.server.players.PlayerList;
            class Ops {
                void toggle(PlayerList list, GameProfile profile) {
                    list.op(profile);
                    list.deop(profile);
                }
            }
        """.trimIndent())
        val portal = put(source, "src/main/java/example/Plain.java", """
            package example;
            import net.minecraft.world.entity.Entity;
            public class Plain extends Entity {
                private int age;
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = ops.readText()
        assertTrue(output.contains("list.op(new net.minecraft.server.players.NameAndId(profile));") && output.contains("$helper.deop(list, profile);"), output)
        val plain = portal.readText().replace(Regex("\\s+"), " ")
        assertTrue(plain.contains("@Override public boolean hurtServer(net.minecraft.server.level.ServerLevel level, net.minecraft.world.damagesource.DamageSource source, " +
            "float damage) { if (this.isInvulnerableToBase(source)) { return false; } this.markHurt(); return false; }") &&
            plain.contains("@Override public boolean hurtClient(net.minecraft.world.damagesource.DamageSource source) { if (this.isInvulnerableToBase(source)) {"), plain)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText()
        assertTrue(generated.contains("public static void deop(PlayerList list, GameProfile profile) {") &&
            generated.contains("EventHooks.onPermissionChanged(id, LevelBasedPermissionSet.forLevel(PermissionLevel.ALL), list)") && generated.contains("list.sendPlayerPermissionLevel(player);"), generated)
        val notes = result.notes.filter { it.section == "26.1.2 operator lists" }.map { it.text }
        assertEquals(2, notes.size, notes.joinToString(" | "))
        assertTrue(notes.all { "ops.json is written only when the list changes" in it }, notes.joinToString(" | "))
    }

    @Test fun `an entity overriding the removed invulnerability check fails closed`() {
        val (source, api) = fixture()
        put(api, "net/minecraft/world/damagesource/DamageSource.java", "package net.minecraft.world.damagesource; public class DamageSource {}")
        put(source, "src/main/java/example/Guarded.java", """
            package example;
            import net.minecraft.world.damagesource.DamageSource;
            public class Guarded extends net.minecraft.world.entity.Entity {
                public boolean isInvulnerableTo(DamageSource source) { return true; }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.any { "virtual isInvulnerableTo" in it && "old default damage body cannot be transported" in it }, result.errors.joinToString())
    }

    @Test fun `shared spawn reads and chunk spawning follow 26_1_2 and every site is listed in the report`() {
        val (source, api) = fixture()
        val world = put(source, "src/main/java/example/World.java", """
            package example;
            import net.minecraft.world.level.NaturalSpawner;
            class World {
                Object spawn(net.minecraft.server.level.ServerLevel level) {
                    return level.getSharedSpawnPos();
                }
                void mobs(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk, NaturalSpawner.SpawnState state) {
                    NaturalSpawner.spawnForChunk(level, chunk, state, true, true, false);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = world.readText()
        assertTrue(output.contains("return level.getRespawnData().pos();"), output)
        assertTrue(output.contains("NaturalSpawner.spawnForChunk(level, chunk, state, net.minecraft.world.level.NaturalSpawner.getFilteredSpawningCategories(state, true, true, false));"), output)
        val spawn = result.notes.filter { it.section == "26.1.2 shared spawn positions" }.map { it.text }
        assertTrue(spawn.single().startsWith("`src/main/java/example/World.java:5` `level.getSharedSpawnPos()`") && "world border" in spawn.single(), spawn.joinToString(" | "))
        val spawning = result.notes.filter { it.section == "26.1.2 natural spawning" }.map { it.text }
        assertTrue(spawning.single().startsWith("`src/main/java/example/World.java:8` `NaturalSpawner.spawnForChunk(level, chunk, state, true, true, false)`"), spawning.joinToString(" | "))
    }

    @Test fun `levels without an exact check, changed server members, removed types and overrides fail closed`() {
        val cases = mapOf(
            "level" to ("""
                package example;
                class Level0 { boolean any(net.minecraft.commands.CommandSourceStack source) { return source.hasPermission(0); } }
            """ to "only a constant level 1..4"),
            "entity" to ("""
                package example;
                class EntityLevel { boolean any(net.minecraft.world.entity.Entity entity) { return entity.hasPermissions(2); } }
            """ to "only a Player receiver"),
            "spawner" to ("""
                package example;
                class Spawner {
                    net.minecraft.world.level.NaturalSpawner.SpawnState state() { return null; }
                    void run(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk) {
                        net.minecraft.world.level.NaturalSpawner.spawnForChunk(level, chunk, state(), true, true, false);
                    }
                }
            """ to "it must be a variable"),
            "weather" to ("""
                package example;
                class Weather extends net.minecraft.server.level.ServerLevel { @Override public void setWeatherParameters(int clear, int rain, boolean raining, boolean thundering) {} }
            """ to "ServerLevel#setWeatherParameters"),
            "rules" to ("""
                package example;
                import net.minecraft.world.level.GameRules;
                class Rules { Object rule() { return GameRules.RULE_DOMOBSPAWNING; } }
            """ to "net.minecraft.world.level.gamerules.GameRules"),
            "ticket" to ("""
                package example;
                class Tickets { static final net.minecraft.server.level.TicketType<String> TICKET = null; }
            """ to "1.21.1 TicketType<T>"),
            "override" to ("""
                package example;
                class Own extends net.minecraft.world.entity.Entity {
                    @Override public net.minecraft.server.MinecraftServer getServer() { return null; }
                }
            """ to "overrides 1.21.1 Entity#getServer"),
            "effects" to ("""
                package example;
                class Effects { Object of(net.minecraft.world.level.dimension.DimensionType type) { return type.effectsLocation(); } }
            """ to "1.21.1 DimensionType#effectsLocation()"),
            "effectsReference" to ("""
                package example;
                class EffectsReference { java.util.function.Function<net.minecraft.world.level.dimension.DimensionType, Object> of() { return net.minecraft.world.level.dimension.DimensionType::effectsLocation; } }
            """ to "removed DimensionType#effectsLocation"),
            "levels" to ("""
                package example;
                class Leveled extends net.minecraft.server.level.ServerPlayer {
                    @Override protected int getPermissionLevel() { return 4; }
                }
            """ to "overrides 1.21.1 Entity#getPermissionLevel")
        )
        for ((name, case) in cases) {
            val (source, api) = fixture(temp.resolve(name).createDirectories())
            put(source, "src/main/java/example/Case.java", case.first.trimIndent())
            val result = pass(source, api)
            assertTrue(result.errors.any { case.second in it }, "$name: " + result.errors.joinToString())
        }
    }

    @Test fun `sheep offspring color and shield block checks rewrite and fail closed on overrides or references`() {
        val (source, api) = fixture()
        val herd = put(source, "src/main/java/example/Herd.java", """
            package example;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.animal.Animal;
            import net.minecraft.world.entity.animal.Sheep;
            import net.minecraft.world.item.DyeColor;
            public class Herd extends Sheep {
                DyeColor mix(Animal first, Animal second, Sheep other) {
                    return first != null ? getOffspringColor(first, second) : other.getOffspringColor(first, second);
                }
                boolean blocked(LivingEntity target, DamageSource source) {
                    return target.isDamageSourceBlocked(source);
                }
            }
        """.trimIndent())
        val shieldBoss = put(source, "src/main/java/example/ShieldBoss.java", """
            package example;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.LivingEntity;
            public class ShieldBoss extends LivingEntity {
                @Override public boolean hurt(DamageSource source, float amount) {
                    if (this.isDamageSourceBlocked(source)) {
                        return false;
                    }
                    if (!this.level().isClientSide && this.level() instanceof ServerLevel) {
                        this.markHurt();
                    }
                    return super.hurt(source, amount);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val shieldText = shieldBoss.readText()
        assertFalse(shieldText.contains("isDamageSourceBlocked"), shieldText)
        assertTrue(shieldText.contains("hurtServer(") && shieldText.contains("hurtClientWithAmount("), shieldText)
        val rewritten = herd.readText()
        assertTrue(rewritten.contains("$helper.offspringColor(first, second)"), rewritten)
        assertTrue(rewritten.contains("$helper.offspringColor(other, first, second)"), rewritten)
        assertTrue(rewritten.contains("$helper.damageSourceBlocked(target, source)"), rewritten)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText()
        assertTrue(generated.contains("public static net.minecraft.world.item.DyeColor offspringColor(") && generated.contains("DyeColor.getMixedColor("), generated)
        assertTrue(generated.contains("public static boolean damageSourceBlocked(") && generated.contains("BlocksAttacks"), generated)
        assertTrue(generated.contains("set.contains(source.typeHolder())"), generated)

        val failures = mapOf(
            "offspringOverride" to """
                package example;
                class BadSheep extends net.minecraft.world.entity.animal.Sheep {
                    @Override protected net.minecraft.world.item.DyeColor getOffspringColor(net.minecraft.world.entity.animal.Animal a, net.minecraft.world.entity.animal.Animal b) { return null; }
                }
            """,
            "blockedOverride" to """
                package example;
                class BadLiving extends net.minecraft.world.entity.LivingEntity {
                    @Override public boolean isDamageSourceBlocked(net.minecraft.world.damagesource.DamageSource s) { return true; }
                }
            """,
            "blockedRef" to """
                package example;
                class BadRef {
                    java.util.function.BiPredicate<net.minecraft.world.entity.LivingEntity, net.minecraft.world.damagesource.DamageSource> fn() {
                        return net.minecraft.world.entity.LivingEntity::isDamageSourceBlocked;
                    }
                }
            """
        )
        for ((name, code) in failures) {
            val (badSource, badApi) = fixture(temp.resolve(name).createDirectories())
            put(badSource, "src/main/java/example/Bad.java", code.trimIndent())
            val bad = pass(badSource, badApi)
            assertTrue(bad.errors.isNotEmpty(), "$name expected fail-closed error")
        }
    }

    @Test fun `FlyingMob ParticleStatus ToastComponent getToasts and critereon migrate cleanly`() {
        val (source, api) = fixture(temp.resolve("moves").createDirectories())
        mapOf(
            "net/minecraft/world/entity/FlyingMob.java" to "package net.minecraft.world.entity; public abstract class FlyingMob {}",
            "net/minecraft/client/ParticleStatus.java" to "package net.minecraft.client; public enum ParticleStatus { ALL }",
            "net/minecraft/client/gui/components/toasts/ToastComponent.java" to "package net.minecraft.client.gui.components.toasts; public class ToastComponent {}",
            "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; public class Minecraft { public net.minecraft.client.gui.components.toasts.ToastComponent getToasts() { return null; } }",
            "net/minecraft/advancements/critereon/BlockPredicate.java" to "package net.minecraft.advancements.critereon; public class BlockPredicate {}"
        ).forEach { (name, value) -> put(api, name, value) }
        val mob = put(source, "src/main/java/example/CustomFlyer.java", """
            package example;
            import net.minecraft.advancements.critereon.BlockPredicate;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.ParticleStatus;
            import net.minecraft.client.gui.components.toasts.ToastComponent;
            import net.minecraft.world.entity.FlyingMob;
            public abstract class CustomFlyer extends FlyingMob {
                ParticleStatus status = ParticleStatus.ALL;
                ToastComponent toasts(Minecraft mc) { return mc.getToasts(); }
                BlockPredicate pred;
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val rewritten = mob.readText()
        assertTrue(rewritten.contains("extends LegacyFlyingMob"), rewritten)
        assertTrue(rewritten.contains("net.minecraft.server.level.ParticleStatus"), rewritten)
        assertTrue(rewritten.contains("ToastManager toasts(Minecraft mc) {\n        return mc.getToastManager();") || rewritten.contains("mc.getToastManager()"), rewritten)
        assertTrue(rewritten.contains("net.minecraft.advancements.criterion.BlockPredicate"), rewritten)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/entity/LegacyFlyingMob.java").readText()
        assertTrue(generated.contains("public abstract class LegacyFlyingMob extends Mob"), generated)
    }

    @Test fun `fromOptions GameProfile and FoliageColor constants migrate cleanly`() {
        val (source, api) = fixture(temp.resolve("a7-deltas").createDirectories())
        mapOf(
            "net/minecraft/core/HolderSet.java" to "package net.minecraft.core; public interface HolderSet<T> { interface Named<T> extends HolderSet<T> {} }",
            "net/minecraft/world/level/storage/loot/functions/EnchantWithLevelsFunction.java" to """
                package net.minecraft.world.level.storage.loot.functions;
                public class EnchantWithLevelsFunction {
                    public static class Builder {
                        public Builder fromOptions(net.minecraft.core.HolderSet<?> tag) { return this; }
                    }
                }
            """,
            "com/mojang/authlib/GameProfile.java" to """
                package com.mojang.authlib;
                public class GameProfile {
                    public java.util.UUID getId() { return null; }
                    public Object getProperties() { return null; }
                }
            """,
            "net/minecraft/world/level/FoliageColor.java" to """
                package net.minecraft.world.level;
                public class FoliageColor {
                    public static int getDefaultColor() { return 0; }
                    public static int getEvergreenColor() { return 0; }
                }
            """
        ).forEach { (name, value) -> put(api, name, value) }
        val user = put(source, "src/main/java/example/Deltas.java", """
            package example;
            import com.mojang.authlib.GameProfile;
            import net.minecraft.core.HolderSet;
            import net.minecraft.world.level.FoliageColor;
            import net.minecraft.world.level.storage.loot.functions.EnchantWithLevelsFunction;
            class Deltas {
                EnchantWithLevelsFunction.Builder loot(EnchantWithLevelsFunction.Builder b, HolderSet.Named<?> s) {
                    return b.fromOptions(s);
                }
                java.util.UUID id(GameProfile p) { return p.getId(); }
                Object props(GameProfile p) { return p.getProperties(); }
                int color() { return FoliageColor.getDefaultColor() + FoliageColor.getEvergreenColor(); }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = user.readText()
        assertTrue(text.contains("return b.withOptions(s);"), text)
        assertTrue(text.contains("return p.id();"), text)
        assertTrue(text.contains("return p.properties();"), text)
        assertTrue(text.contains("FoliageColor.FOLIAGE_DEFAULT + FoliageColor.FOLIAGE_EVERGREEN"), text)
    }

    @Test fun `dynamic Player#hasPermissions delegates to LegacyServerApis while non-player Entity refuses`() {
        val (source, api) = fixture()
        val calls = put(source, "src/main/java/example/DynPerms.java", """
            package example;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.entity.player.Player;
            class DynPerms extends Player {
                boolean check(Player other, ServerPlayer sp, int level) {
                    return other.hasPermissions(level) && sp.hasPermissions(5) && this.hasPermissions(level);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = calls.readText()
        assertTrue(out.contains("$helper.hasPermissions(other, level)") &&
            out.contains("$helper.hasPermissions(sp, 5)") &&
            out.contains("$helper.hasPermissions(this, level)"), out)
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerApis.java").readText()
        assertTrue(generated.contains("public static boolean hasPermissions(Player player, int level)"), generated)

        val (badSource, badApi) = fixture(temp.resolve("bad-dyn-perms").createDirectories())
        put(badSource, "src/main/java/example/BadDynPerms.java", """
            package example;
            class BadDynPerms {
                boolean check(net.minecraft.world.entity.Entity e, int level) { return e.hasPermissions(level); }
            }
        """.trimIndent())
        val badResult = pass(badSource, badApi)
        assertTrue(badResult.errors.any { "which non-player entities lack" in it }, badResult.errors.joinToString())
    }
}
