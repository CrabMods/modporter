package com.modporter.validation;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Client ticks only poll the server thread. The player always belongs to the one isolated integrated server. */
abstract class ModPorterDimensionGate {
    private static final Logger LOG = LoggerFactory.getLogger("ModPorterDimensions");
    private static final Gson JSON = new Gson();
    private static final Set<String> VANILLA = Set.of(
        "minecraft:overworld", "minecraft:the_nether", "minecraft:the_end");
    private final JsonObject policy = JsonParser.parseString(new String(Base64.getDecoder().decode(
        System.getProperty("modporter.dimensionPolicy")), StandardCharsets.UTF_8)).getAsJsonObject();
    private final Map<String, ServerLevel> destinations = new TreeMap<>();
    private final Map<String, Object> visits = new LinkedHashMap<>();
    private final Map<UUID, Integer> firstMobTicks = new HashMap<>();
    private final Map<String, Object> tickedMobs = new TreeMap<>();
    private MinecraftServer server;
    private UUID playerId;
    private ServerLevel home;
    private double homeX, homeY, homeZ;
    private float homeYaw, homePitch;
    private boolean flying;
    private boolean previousSpawning;
    private ServerLevel destination;
    private int stableSince = -1;
    private int entryTick;
    private int searchStep;
    private int column;
    private CompletableFuture<Boolean> surfaceReady;
    private int visibleTicks;
    private volatile String expectedLevel;
    private CompletableFuture<Boolean> pending;
    private Map<String, Object> receipt;

    abstract String id(Level level);
    abstract int minY(ServerLevel level);
    abstract boolean spawning(ServerLevel level);
    abstract void spawning(ServerLevel level, boolean enabled);
    abstract boolean move(ServerPlayer player, ServerLevel level, double x, double y, double z, float yaw, float pitch);

    final boolean expects(Level loaded) {
        return id(loaded).equals(expectedLevel);
    }

    final Map<String, Object> evidence() {
        if (receipt == null) throw new IllegalStateException("Dimension visits did not finish");
        return receipt;
    }

    final boolean tick(Minecraft minecraft) {
        if (pending != null) {
            if (!pending.isDone()) return false;
            boolean finished = pending.join();
            pending = null;
            if (finished) {
                if (minecraft.player == null || minecraft.level == null ||
                        !playerId.equals(minecraft.player.getUUID()) || !id(home).equals(id(minecraft.level))) {
                    throw new IllegalStateException("Player did not return to the original client level");
                }
                receipt = Map.of("schema", policy.get("schema").getAsString(),
                    "player", playerId.toString(), "origin", id(home),
                    "dimensions", List.copyOf(destinations.keySet()), "visits", visits,
                    "returned", true, "spawningRestored", true);
                LOG.info("[ModPorterDimensions] PASS {}", JSON.toJson(receipt));
                return true;
            }
        }
        if (receipt != null) return true;
        if (server == null) {
            server = minecraft.getSingleplayerServer();
            if (server == null || minecraft.player == null || minecraft.level == null ||
                    !minecraft.level.dimension().equals(Level.OVERWORLD)) {
                throw new IllegalStateException("Dimension gate needs an integrated overworld player");
            }
            playerId = minecraft.player.getUUID();
        }
        if (server != minecraft.getSingleplayerServer()) {
            throw new IllegalStateException("Integrated server changed during dimension visits");
        }
        if (minecraft.player != null && !playerId.equals(minecraft.player.getUUID())) {
            throw new IllegalStateException("Client player changed during dimension visits");
        }
        String current = expectedLevel;
        boolean ready = current != null && minecraft.screen == null && minecraft.player != null &&
            minecraft.level != null && current.equals(id(minecraft.level)) &&
            minecraft.level.isLoaded(minecraft.player.blockPosition()) && minecraft.player.isAlive();
        visibleTicks = ready ? visibleTicks + 1 : 0;
        if (visibleTicks == 1) LOG.info("[ModPorterDimensions] CLIENT {}", current);
        int observedTicks = visibleTicks;
        pending = server.submit(() -> advance(observedTicks));
        return false;
    }

    private boolean advance(int clientReadyTicks) {
        ServerPlayer player = server.getPlayerList().getPlayer(playerId);
        if (player == null || !player.isAlive()) throw new IllegalStateException("Server player is unavailable");
        if (home == null) {
            home = server.overworld();
            if (player.level() != home) throw new IllegalStateException("Unexpected starting dimension");
            for (ServerLevel level : server.getAllLevels()) {
                if (!VANILLA.contains(id(level))) destinations.put(id(level), level);
            }
            LOG.info("[ModPorterDimensions] BEGIN {}", JSON.toJson(destinations.keySet()));
            if (destinations.isEmpty()) return true;
            homeX = player.getX();
            homeY = player.getY();
            homeZ = player.getZ();
            homeYaw = player.getYRot();
            homePitch = player.getXRot();
            flying = player.getAbilities().flying;
            return enterNext(player);
        }
        if (destination == null) {
            if (player.level() != home || player.getAbilities().flying != flying) {
                throw new IllegalStateException("Original player state was not restored");
            }
            return clientReadyTicks >= 10 && home.isPositionEntityTicking(player.blockPosition());
        }

        int tick = server.getTickCount();
        if (tick - entryTick > policy.get("timeoutServerTicks").getAsInt()) {
            throw new IllegalStateException("Dimension did not stabilize or required natural mobs did not tick in "
                + id(destination) + ", observed " + tickedMobs.keySet());
        }
        if (surfaceReady != null) {
            if (!surfaceReady.isDone()) return false;
            if (!surfaceReady.join()) throw new IllegalStateException("Destination chunk unavailable in " + id(destination));
            surfaceReady = null;
            int x = searchStep * 192 + 8;
            int z = column * 32 + 8;
            int y = destination.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            if (y <= minY(destination) && column < 5) {
                requestSurface(++column);
                return false;
            }
            if (y <= minY(destination)) y = minY(destination) + 64;
            if (!player.getAbilities().mayfly) throw new IllegalStateException("Expected the owned creative player");
            player.getAbilities().flying = true;
            if (!move(player, destination, x + 0.5, y + 1.0, z + 0.5, homeYaw, homePitch)) {
                throw new IllegalStateException("Failed to enter " + expectedLevel);
            }
            player.onUpdateAbilities();
            return false;
        }
        if (player.level() != destination || !spawning(destination)) {
            throw new IllegalStateException("Lost destination or natural spawning in " + id(destination));
        }
        if (clientReadyTicks == 0 || !destination.isPositionEntityTicking(player.blockPosition())) {
            stableSince = -1;
            return false;
        }
        if (stableSince < 0) stableSince = tick;
        observeNaturalMobs();
        int elapsed = tick - stableSince;
        if (elapsed < policy.get("minimumServerTicks").getAsInt() || clientReadyTicks < 20) return false;
        var required = policy.getAsJsonObject("naturalMobs").getAsJsonArray(id(destination));
        if (required != null) {
            for (var mob : required) {
                if (!tickedMobs.containsKey(mob.getAsString())) {
                    if (elapsed >= 220 && searchStep < 4) {
                        searchStep++;
                        requestSurface(0);
                        stableSince = -1;
                    }
                    return false;
                }
            }
        }
        String key = id(destination);
        visits.put(key, Map.of("serverDimension", id(player.level()), "clientDimension", expectedLevel,
            "serverTicks", elapsed, "clientTicks", clientReadyTicks, "naturalSpawning", true,
            "entityTickingChunk", true, "naturalMobs", new TreeMap<>(tickedMobs)));
        LOG.info("[ModPorterDimensions] SERVER {}", key);
        spawning(destination, previousSpawning);
        if (spawning(destination) != previousSpawning) throw new IllegalStateException("Mob spawning was not restored");
        return enterNext(player);
    }

    private boolean enterNext(ServerPlayer player) {
        destination = destinations.values().stream().filter(level -> !visits.containsKey(id(level))).findFirst().orElse(null);
        visibleTicks = 0;
        stableSince = -1;
        if (destination == null) {
            expectedLevel = id(home);
            if (!move(player, home, homeX, homeY, homeZ, homeYaw, homePitch)) {
                throw new IllegalStateException("Returning to the original dimension failed");
            }
            player.getAbilities().flying = flying;
            player.onUpdateAbilities();
            return false;
        }
        firstMobTicks.clear();
        tickedMobs.clear();
        expectedLevel = id(destination);
        previousSpawning = spawning(destination);
        spawning(destination, true);
        entryTick = server.getTickCount();
        searchStep = 0;
        requestSurface(0);
        return false;
    }

    private void requestSurface(int index) {
        // ServerChunkCache#getChunkFuture waits synchronously when invoked by the server thread.
        // Its off-thread path schedules the work on the native chunk executor. Poll the future
        // from the same visit without blocking a server tick or excluding generation from the audit.
        column = index;
        int cx = searchStep * 12;
        int cz = index * 2;
        var chunks = destination.getChunkSource();
        surfaceReady = CompletableFuture.supplyAsync(() -> chunks.getChunkFuture(cx, cz,
                net.minecraft.world.level.chunk.status.ChunkStatus.FULL, true))
            .thenCompose(request -> request)
            .thenApply(result -> result.isSuccess());
    }

    private void observeNaturalMobs() {
        for (var entity : destination.getAllEntities()) {
            if (!(entity instanceof Mob mob) || !mob.isAlive() || !mob.isEffectiveAi() || mob.isNoAi() ||
                    !destination.isPositionEntityTicking(mob.blockPosition()) || mob.getSpawnType() == null) continue;
            String reason = mob.getSpawnType().name();
            if (!reason.equals("NATURAL") && !reason.equals("CHUNK_GENERATION")) continue;
            String type = BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).toString();
            if (tickedMobs.containsKey(type)) continue;
            int start = firstMobTicks.computeIfAbsent(mob.getUUID(), ignored -> mob.tickCount);
            int ticks = mob.tickCount - start;
            if (ticks >= policy.get("minimumMobTicks").getAsInt()) {
                tickedMobs.put(type, Map.of("uuid", mob.getUUID().toString(), "ticks", ticks,
                    "spawnReason", reason, "aiEnabled", true));
            }
        }
    }
}
