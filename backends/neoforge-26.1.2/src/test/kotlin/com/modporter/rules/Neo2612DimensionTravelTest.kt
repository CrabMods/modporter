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

/** Dimension travel: 1.21.1 DimensionTransition and changeDimension carried to 26.1.2 TeleportTransition with 1.21.1 semantics. */
class Neo2612DimensionTravelTest {
    @TempDir lateinit var temp: Path
    private val mixins = Neo2612GeneratedMixins()
    private fun put(root: Path, name: String, source: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(source) }

    private fun fixture(base: Path = temp): Pair<Path, Path> {
        val source = base.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = base.resolve("api")
        mapOf(
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/world/phys/Vec3.java" to "package net.minecraft.world.phys; public class Vec3 { public static final Vec3 ZERO = new Vec3(); public double x; }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}",
            "net/minecraft/world/level/portal/DimensionTransition.java" to """
                package net.minecraft.world.level.portal;
                import net.minecraft.server.level.ServerLevel;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.phys.Vec3;
                // The 1.21.1 record's constructors and accessors, as a class the fixture solver binds without record support.
                public final class DimensionTransition {
                    public static final DimensionTransition.PostDimensionTransition DO_NOTHING = entity -> {};
                    public static final DimensionTransition.PostDimensionTransition PLACE_PORTAL_TICKET = entity -> {};
                    public DimensionTransition(ServerLevel newLevel, Vec3 pos, Vec3 speed, float yRot, float xRot, boolean missingRespawnBlock, DimensionTransition.PostDimensionTransition post) {}
                    public DimensionTransition(ServerLevel newLevel, Vec3 pos, Vec3 speed, float yRot, float xRot, DimensionTransition.PostDimensionTransition post) { this(newLevel, pos, speed, yRot, xRot, false, post); }
                    public DimensionTransition(ServerLevel newLevel, Entity entity, DimensionTransition.PostDimensionTransition post) { this(newLevel, null, null, 0.0F, 0.0F, false, post); }
                    public ServerLevel newLevel() { return null; }
                    public Vec3 pos() { return null; }
                    public Vec3 speed() { return null; }
                    public DimensionTransition.PostDimensionTransition postDimensionTransition() { return null; }
                    public static DimensionTransition missingRespawnBlock(ServerLevel level, Entity entity, DimensionTransition.PostDimensionTransition post) { return null; }
                    public boolean missingRespawnBlock() { return false; }
                    @FunctionalInterface
                    public interface PostDimensionTransition { void onTransition(Entity entity); }
                }
            """.trimIndent(),
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public class Entity {
                    public Entity changeDimension(net.minecraft.world.level.portal.DimensionTransition transition) { return this; }
                    public boolean canChangeDimensions(net.minecraft.world.level.Level from, net.minecraft.world.level.Level to) { return true; }
                    public void teleportTo(double x, double y, double z) {}
                }
            """.trimIndent(),
            "net/minecraft/server/level/ServerPlayer.java" to """
                package net.minecraft.server.level;
                public class ServerPlayer extends net.minecraft.world.entity.Entity {
                    @Override public net.minecraft.world.entity.Entity changeDimension(net.minecraft.world.level.portal.DimensionTransition transition) { return this; }
                    public net.minecraft.world.level.portal.DimensionTransition findRespawnPositionAndUseSpawnBlock(boolean use, net.minecraft.world.level.portal.DimensionTransition.PostDimensionTransition post) { return null; }
                    @Override public void teleportTo(double x, double y, double z) {}
                }
            """.trimIndent(),
            "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends Entity {}",
            "net/minecraft/world/level/block/Portal.java" to """
                package net.minecraft.world.level.block;
                public interface Portal {
                    net.minecraft.world.level.portal.DimensionTransition getPortalDestination(net.minecraft.server.level.ServerLevel level, net.minecraft.world.entity.Entity entity, net.minecraft.core.BlockPos pos);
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

    private val helper = "com.modporter.generated.example.v2612.server.LegacyDimensions"

    @Test fun `project transitions are marked, changeDimension dispatches, and records, accessors and portal destinations move to 26_1_2`() {
        val (source, api) = fixture()
        val travel = put(source, "src/main/java/example/Travel.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.block.Portal;
            import net.minecraft.world.level.portal.DimensionTransition;
            import net.minecraft.world.phys.Vec3;
            public class Travel implements Portal {
                Entity go(Entity entity, ServerLevel level, Vec3 pos) {
                    return entity.changeDimension(new DimensionTransition(level, pos, Vec3.ZERO, 1.0F, 2.0F, DimensionTransition.PLACE_PORTAL_TICKET));
                }
                DimensionTransition full(ServerLevel level, Vec3 pos) {
                    return new DimensionTransition(level, pos, Vec3.ZERO, 1.0F, 2.0F, true, DimensionTransition.DO_NOTHING);
                }
                double read(DimensionTransition transition) {
                    transition.postDimensionTransition();
                    return transition.pos().x + transition.speed().x;
                }
                boolean allowed(Entity entity, ServerLevel from, ServerLevel to) {
                    return entity.canChangeDimensions(from, to);
                }
                @Override
                public DimensionTransition getPortalDestination(ServerLevel level, Entity entity, BlockPos pos) {
                    if (entity == null) {
                        return null;
                    }
                    return full(level, null);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = travel.readText()
        assertTrue(output.contains("import net.minecraft.world.level.portal.TeleportTransition;"), output)
        assertTrue(output.contains("return $helper.changeDimension(entity, $helper.mark(new TeleportTransition(level, pos, Vec3.ZERO, 1.0F, 2.0F, TeleportTransition.PLACE_PORTAL_TICKET)));"), output)
        assertTrue(output.contains("return $helper.mark(new TeleportTransition(level, pos, Vec3.ZERO, 1.0F, 2.0F, true, false, java.util.Set.of(), TeleportTransition.DO_NOTHING));"), output)
        assertTrue(output.contains("transition.postTeleportTransition();") && output.contains("return transition.position().x + transition.deltaMovement().x;"), output)
        assertTrue(output.contains("return entity.canTeleport(from, to);"), output)
        assertTrue(output.contains("return null;") && output.contains("return $helper.mark(full(level, null));"), output)
        assertEquals(setOf("LegacyTeleportConnectionMixin", "LegacyTeleportPlayerMixin", "LegacyDimensionEntityMixin", "LegacyDimensionPearlMixin"),
            mixins.registered(source).map { it.name }.toSet())
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyDimensions.java").readText()
        assertTrue(generated.contains("return entity.teleport(LegacyServerPlayers.mark(transition));") && !generated.contains("instanceof example"), generated)
        val entityMixin = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyDimensionEntityMixin.java").readText()
        assertTrue(entityMixin.contains("com.modporter.generated.example.v2612.server.LegacyDimensions.changeDimension(passenger, transition)"), entityMixin)
        assertTrue(entityMixin.contains("target.snapTo(transition.position().x, transition.position().y, transition.position().z, transition.yRot(), target.getXRot());"), entityMixin)
        val base = result.notes.filter { it.section == "26.1.2 dimension-change base methods" }.map { it.text }
        assertEquals(3, base.size, base.joinToString(" | "))
        assertTrue(base.any { it.startsWith("`src/main/java/example/Travel.java:10` `entity.changeDimension(new DimensionTransition(") && "untracks waypoints" in it }, base.joinToString(" | "))
        assertTrue(base.any { it.startsWith("`src/main/java/example/Travel.java:20` `entity.canChangeDimensions(from, to)`") && "seen the credits" in it }, base.joinToString(" | "))
        assertTrue(base.any { "getPortalDestination(ServerLevel level, Entity entity, BlockPos pos)" in it && "isAllowedToEnterPortal" in it }, base.joinToString(" | "))
    }

    @Test fun `a respawn lookup takes the 26_1_2 respawn position, is marked for the 1_21_1 dimension change and is listed in the report`() {
        val (source, api) = fixture()
        val respawn = put(source, "src/main/java/example/Respawn.java", """
            package example;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.level.portal.DimensionTransition;
            class Respawn {
                void home(ServerPlayer player) {
                    DimensionTransition transition = player.findRespawnPositionAndUseSpawnBlock(true, DimensionTransition.DO_NOTHING);
                    if (!transition.missingRespawnBlock()) {
                        player.changeDimension(transition);
                    }
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = respawn.readText()
        assertTrue(output.contains("TeleportTransition transition = $helper.mark(player.findRespawnPositionAndUseSpawnBlock(true, TeleportTransition.DO_NOTHING));"), output)
        assertTrue(output.contains("if (!transition.missingRespawnBlock()) {") && output.contains("$helper.changeDimension(player, transition);"), output)
        val notes = result.notes.filter { it.section == "26.1.2 respawn positions" }.map { it.text }
        assertEquals(1, notes.size, notes.joinToString(" | "))
        assertTrue(notes.single().startsWith("`src/main/java/example/Respawn.java:6` `player.findRespawnPositionAndUseSpawnBlock(true, DimensionTransition.DO_NOTHING)`") &&
            "lead decision 1" in notes.single(), notes.single())
    }

    @Test fun `a project changeDimension override stays a dispatched method and its super call keeps the 1_21_1 semantics`() {
        val (source, api) = fixture()
        val floating = put(source, "src/main/java/example/Floating.java", """
            package example;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.portal.DimensionTransition;
            public class Floating extends Entity {
                @Override
                public Entity changeDimension(DimensionTransition transition) {
                    return transition == null ? null : super.changeDimension(transition);
                }
            }
        """.trimIndent())
        val heavy = put(source, "src/main/java/example/Heavy.java", """
            package example;
            public class Heavy extends Floating {
                @Override
                public net.minecraft.world.entity.Entity changeDimension(net.minecraft.world.level.portal.DimensionTransition transition) {
                    return null;
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val root = floating.readText()
        // Floating extends Entity itself, so it also gains the inherited 1.21.1 damage handling (Neo2612EntityHurtDefaults).
        assertFalse(Regex("@Override\\s+public Entity changeDimension").containsMatchIn(root), root)
        assertTrue(root.contains("public Entity changeDimension(TeleportTransition transition) {"), root)
        assertTrue(root.contains("return transition == null ? null : super.teleport($helper.mark(transition));"), root)
        assertTrue(heavy.readText().contains("@Override"), heavy.readText())
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyDimensions.java").readText()
        assertTrue(generated.contains("if (entity instanceof example.Floating overriding) {") && generated.contains("return overriding.changeDimension(transition);"), generated)
        assertFalse(generated.contains("example.Heavy"), generated)
        assertTrue(mixins.registered(source).map { it.name }.containsAll(listOf("LegacyDimensionOverrideMixin", "LegacyDimensionPearlOwnerMixin")))
        val passengers = result.notes.filter { it.section == "26.1.2 passenger transitions" }.map { it.text }
        assertEquals(1, passengers.size, passengers.joinToString(" | "))
        assertTrue(passengers.single().startsWith("`src/main/java/example/Floating.java:5` `public Entity changeDimension(DimensionTransition transition)`") &&
            "example.Floating overrides" in passengers.single(), passengers.single())
        assertTrue(result.notes.any { it.section == "26.1.2 dimension-change base methods" && it.text.startsWith("`src/main/java/example/Floating.java:7` `super.changeDimension(transition)`") },
            result.notes.joinToString(" | "))
    }

    @Test fun `three-argument teleports whose receiver can be a server player are listed in the report`() {
        val (source, api) = fixture()
        put(source, "src/main/java/example/Moves.java", """
            package example;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.Mob;
            class Moves extends Mob {
                void move(ServerPlayer player, Entity entity, Mob mob) {
                    player.teleportTo(1.0, 2.0, 3.0);
                    entity.teleportTo(4.0,
                        5.0, 6.0);
                    mob.teleportTo(7.0, 8.0, 9.0);
                    teleportTo(10.0, 11.0, 12.0);
                }
            }
        """.trimIndent())
        val result = pass(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val notes = result.notes.filter { it.section == "26.1.2 player teleports" }.map { it.text }
        assertEquals(2, notes.size, notes.joinToString(" | "))
        assertTrue(notes[0].startsWith("`src/main/java/example/Moves.java:7` `player.teleportTo(1.0, 2.0, 3.0)`") &&
            "static type net.minecraft.server.level.ServerPlayer" in notes[0], notes[0])
        assertTrue(notes[1].startsWith("`src/main/java/example/Moves.java:8` `entity.teleportTo(4.0, 5.0, 6.0)`") &&
            "static type net.minecraft.world.entity.Entity" in notes[1], notes[1])
    }

    @Test fun `spawn-position transitions, respawn lookups, player overrides and hidden overrides fail closed`() {
        val cases = mapOf(
            "spawn" to ("""
                package example;
                class Spawn {
                    Object make(net.minecraft.server.level.ServerLevel level, net.minecraft.world.entity.Entity entity) {
                        return new net.minecraft.world.level.portal.DimensionTransition(level, entity, net.minecraft.world.level.portal.DimensionTransition.DO_NOTHING);
                    }
                }
            """ to "reads the overworld's shared spawn"),
            "missing" to ("""
                package example;
                class Missing {
                    Object make(net.minecraft.server.level.ServerLevel level, net.minecraft.world.entity.Entity entity) {
                        return net.minecraft.world.level.portal.DimensionTransition.missingRespawnBlock(level, entity, net.minecraft.world.level.portal.DimensionTransition.DO_NOTHING);
                    }
                }
            """ to "missingRespawnBlock reads the overworld's shared spawn"),
            "player" to ("""
                package example;
                public class Player extends net.minecraft.server.level.ServerPlayer {
                    @Override public net.minecraft.world.entity.Entity changeDimension(net.minecraft.world.level.portal.DimensionTransition transition) { return null; }
                }
            """ to "overrides ServerPlayer#changeDimension"),
            "hidden" to ("""
                package example;
                class Hidden extends net.minecraft.world.entity.Entity {
                    @Override public net.minecraft.world.entity.Entity changeDimension(net.minecraft.world.level.portal.DimensionTransition transition) { return null; }
                }
            """ to "is not public")
        )
        for ((name, case) in cases) {
            val (source, api) = fixture(temp.resolve(name).createDirectories())
            put(source, "src/main/java/example/Case.java", case.first.trimIndent())
            val result = pass(source, api)
            assertTrue(result.errors.any { case.second in it }, "$name: " + result.errors.joinToString())
        }
    }
}
