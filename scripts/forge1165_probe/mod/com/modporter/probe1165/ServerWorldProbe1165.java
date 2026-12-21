package com.modporter.probe1165;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityClassification;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.server.ServerWorld;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Dedicated `--nogui` server world verifier: checks ModList, registries, FakePlayer block/tile
 * placement, living entity spawn + server tick, save persistence, and second-launch reopen.
 */
public final class ServerWorldProbe1165 {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int TICKS_PER_ENTITY = 4;
    private static final int MIN_INITIAL_TICKS = 25;
    private static ServerWorldProbe1165 active;

    private final MinecraftServer server;
    private final String targetModId;
    private final String phase;
    private final Path receiptPath;
    private final Path statePath;
    private int ticks;
    private boolean initialized;
    private boolean finished;
    private final List<Map<String, Object>> placedBlocks = new ArrayList<>();
    private final List<Map<String, Object>> selfClearedBlocks = new ArrayList<>();
    private final List<Map<String, Object>> spawnedEntities = new ArrayList<>();
    private final List<EntityType<?>> pendingEntities = new ArrayList<>();
    private int nextEntityIndex;
    private Entity activeEntity;
    private String activeEntityId;
    private UUID activeEntityUuid;
    private int activeEntitySpawnTick = -1;
    private boolean waitingCleanupTick;
    private int aliveEntities;
    private BlockPos entityPadPos;
    private final List<String> failures = new ArrayList<>();

    private ServerWorldProbe1165(MinecraftServer server, String targetModId, String phase, Path receiptPath, Path statePath) {
        this.server = server;
        this.targetModId = targetModId;
        this.phase = phase;
        this.receiptPath = receiptPath;
        this.statePath = statePath;
    }

    public static synchronized void attach(MinecraftServer server) {
        if (active != null) return;
        String target = System.getProperty("modporter.probe.targetModId", "").trim();
        String phase = System.getProperty("modporter.probe.phase", "initial").trim();
        Path receipt = Paths.get(System.getProperty("modporter.probe.receipt", "server-probe.json"));
        Path state = Paths.get(System.getProperty("modporter.probe.stateFile", "server-state.json"));
        active = new ServerWorldProbe1165(server, target, phase, receipt, state);
        MinecraftForge.EVENT_BUS.register(active);
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || finished) return;
        ServerWorld world = server.getWorld(World.OVERWORLD);
        if (world == null) return;

        if (!initialized) {
            initialized = true;
            if (!targetModId.isEmpty() && !ModList.get().isLoaded(targetModId)) {
                failures.add("Target mod not loaded: " + targetModId);
            }
            if ("reopen".equalsIgnoreCase(phase)) {
                verifyReopen(world);
            } else {
                setupInitialWorld(world);
            }
        }

        ticks++;
        if ("reopen".equalsIgnoreCase(phase)) {
            // A custom provider may read already generated chunks for several ticks
            // after reopen. Keep the world alive long enough to exercise new generation.
            boolean hasCustomWorld = false;
            for (ServerWorld loaded : server.getWorlds()) {
                if (loaded.getDimensionKey().getLocation().getNamespace().equals(targetModId)) hasCustomWorld = true;
            }
            if (ticks >= (hasCustomWorld ? 120 : MIN_INITIAL_TICKS)) {
                completeAndShutdown(world);
            }
            return;
        }

        if (waitingCleanupTick) {
            waitingCleanupTick = false;
            spawnNextEntity(world);
        } else if (activeEntity != null) {
            if (ticks - activeEntitySpawnTick >= TICKS_PER_ENTITY) {
                Entity found = world.getEntityByUuid(activeEntityUuid);
                if (found == null || !found.isAlive()) {
                    failures.add("Spawned entity died or vanished: " + activeEntityId);
                } else {
                    aliveEntities++;
                }
                clearEntityTestArea(world, found != null ? found : activeEntity, entityPadPos);
                activeEntity = null;
                activeEntityId = null;
                activeEntityUuid = null;
                if (nextEntityIndex < pendingEntities.size()) {
                    waitingCleanupTick = true;
                }
            }
        } else if (nextEntityIndex < pendingEntities.size()) {
            spawnNextEntity(world);
        }

        if (activeEntity == null && !waitingCleanupTick && nextEntityIndex >= pendingEntities.size() && ticks >= MIN_INITIAL_TICKS) {
            writeStateFile();
            completeAndShutdown(world);
        }
    }

    private void setupInitialWorld(ServerWorld world) {
        FakePlayer fakePlayer = FakePlayerFactory.getMinecraft(world);
        BlockPos origin = world.getSpawnPoint();
        fakePlayer.setPosition(origin.getX() + 2.5, 81.0, origin.getZ() + 2.5);

        int idx = 0;
        int targetBlocksCount = 0;
        for (Block block : ForgeRegistries.BLOCKS.getValues()) {
            ResourceLocation id = block.getRegistryName();
            if (id == null || !targetModId.equals(id.getNamespace())) continue;
            targetBlocksCount++;
            BlockPos basePos = new BlockPos(origin.getX() + 4 + idx * 2, 80, origin.getZ() + 4);
            world.getChunk(basePos);
            world.setBlockState(basePos.down(), Blocks.STONE.getDefaultState(), 3);
            world.setBlockState(basePos, Blocks.AIR.getDefaultState(), 3);
            BlockState defaultState = block.getDefaultState();
            boolean placed = world.setBlockState(basePos, defaultState, 3);
            BlockState actual = world.getBlockState(basePos);
            boolean hasTile = defaultState.hasTileEntity();
            if (!placed) {
                failures.add("Failed placing block " + id);
            } else if (actual.getBlock() == block) {
                TileEntity te = hasTile ? world.getTileEntity(basePos) : null;
                if (hasTile && te == null) {
                    failures.add("Missing TileEntity after placement for " + id);
                }
                Map<String, Object> rec = new LinkedHashMap<>();
                rec.put("id", id.toString());
                rec.put("x", basePos.getX());
                rec.put("y", basePos.getY());
                rec.put("z", basePos.getZ());
                rec.put("hasTileEntity", hasTile);
                rec.put("tilePresent", te != null);
                placedBlocks.add(rec);
            } else {
                Map<String, Object> clearedRec = new LinkedHashMap<>();
                clearedRec.put("id", id.toString());
                ResourceLocation actualId = actual.getBlock().getRegistryName();
                clearedRec.put("actualId", actualId != null ? actualId.toString() : "unknown");
                clearedRec.put("x", basePos.getX());
                clearedRec.put("y", basePos.getY());
                clearedRec.put("z", basePos.getZ());
                selfClearedBlocks.add(clearedRec);
            }
            idx++;
        }
        if (targetBlocksCount > 0 && placedBlocks.isEmpty()) {
            failures.add("No blocks persisted after placement for " + targetModId);
        }

        entityPadPos = new BlockPos(origin.getX() + 4, 80, origin.getZ() + 96);
        for (EntityType<?> type : ForgeRegistries.ENTITIES.getValues()) {
            ResourceLocation id = type.getRegistryName();
            if (id == null || !targetModId.equals(id.getNamespace())) continue;
            if (type.getClassification() == EntityClassification.MISC) continue;
            pendingEntities.add(type);
        }

        writeStateFile();
        if (!pendingEntities.isEmpty()) {
            spawnNextEntity(world);
        }
    }

    private void prepareEntityPad(ServerWorld world, BlockPos padPos) {
        world.getChunk(padPos);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                world.setBlockState(padPos.add(dx, -1, dz), Blocks.STONE.getDefaultState(), 3);
                for (int dy = 0; dy <= 6; dy++) {
                    world.setBlockState(padPos.add(dx, dy, dz), Blocks.AIR.getDefaultState(), 3);
                }
            }
        }
    }

    private void spawnNextEntity(ServerWorld world) {
        while (nextEntityIndex < pendingEntities.size()) {
            EntityType<?> type = pendingEntities.get(nextEntityIndex++);
            ResourceLocation id = type.getRegistryName();
            prepareEntityPad(world, entityPadPos);
            Entity entity = type.create(world);
            if (entity == null) {
                failures.add("EntityType.create returned null for " + id);
                continue;
            }
            entity.forceSpawn = true;
            entity.setPosition(entityPadPos.getX() + 0.5, entityPadPos.getY() + 0.1, entityPadPos.getZ() + 0.5);
            Map<String, Object> rec = new LinkedHashMap<>();
            rec.put("id", id.toString());
            rec.put("uuid", entity.getUniqueID().toString());
            rec.put("living", entity instanceof LivingEntity);
            spawnedEntities.add(rec);
            boolean added = world.addEntity(entity);
            if (!added) {
                failures.add("World.addEntity failed for " + id);
                continue;
            }
            activeEntity = entity;
            activeEntityId = id.toString();
            activeEntityUuid = entity.getUniqueID();
            activeEntitySpawnTick = ticks;
            return;
        }
    }

    private void clearEntityTestArea(ServerWorld world, Entity primary, BlockPos padPos) {
        if (primary != null) {
            if (!primary.removed) {
                primary.remove();
            }
            world.removeEntity(primary);
        }
        for (Entity nearby : world.getEntitiesWithinAABB(Entity.class, new AxisAlignedBB(padPos).grow(64.0D, 64.0D, 64.0D))) {
            if (!(nearby instanceof PlayerEntity) && nearby != primary) {
                if (!nearby.removed) {
                    nearby.remove();
                }
                world.removeEntity(nearby);
            }
        }
    }

    private void writeStateFile() {
        // Write persisted placement manifest so reopen phase can verify exact blocks & tile entities
        try {
            Map<String, Object> stateData = new LinkedHashMap<>();
            stateData.put("placedBlocks", placedBlocks);
            stateData.put("spawnedEntities", spawnedEntities);
            if (statePath.getParent() != null) Files.createDirectories(statePath.getParent());
            Files.write(statePath, GSON.toJson(stateData).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            failures.add("Failed writing server state file: " + e.getMessage());
        }
    }

    private void verifyReopen(ServerWorld world) {
        try {
            if (!Files.isRegularFile(statePath)) {
                failures.add("Missing state file for reopen verification: " + statePath);
                return;
            }
            String raw = new String(Files.readAllBytes(statePath), StandardCharsets.UTF_8);
            Map<String, Object> stateData = GSON.fromJson(raw, new TypeToken<Map<String, Object>>() {}.getType());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> savedBlocks = (List<Map<String, Object>>) stateData.get("placedBlocks");
            if (savedBlocks != null) {
                for (Map<String, Object> entry : savedBlocks) {
                    String id = String.valueOf(entry.get("id"));
                    int x = ((Number) entry.get("x")).intValue();
                    int y = ((Number) entry.get("y")).intValue();
                    int z = ((Number) entry.get("z")).intValue();
                    boolean hasTile = Boolean.TRUE.equals(entry.get("hasTileEntity"));
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = world.getBlockState(pos);
                    ResourceLocation actualId = state.getBlock().getRegistryName();
                    if (!id.equals(String.valueOf(actualId))) {
                        failures.add("Reopen block mismatch at " + pos + ": expected " + id + " got " + actualId);
                    }
                    if (hasTile && world.getTileEntity(pos) == null) {
                        failures.add("Reopen TileEntity missing at " + pos + " for " + id);
                    }
                    placedBlocks.add(entry);
                }
            }
        } catch (Exception e) {
            failures.add("Reopen verification error: " + e.getMessage());
        }
    }

    private void completeAndShutdown(ServerWorld world) {
        finished = true;
        List<String> regBlocks = new ArrayList<>();
        for (Block b : ForgeRegistries.BLOCKS.getValues()) {
            if (b.getRegistryName() != null && targetModId.equals(b.getRegistryName().getNamespace())) {
                regBlocks.add(b.getRegistryName().toString());
            }
        }
        List<String> regItems = new ArrayList<>();
        for (Item it : ForgeRegistries.ITEMS.getValues()) {
            if (it.getRegistryName() != null && targetModId.equals(it.getRegistryName().getNamespace())) {
                regItems.add(it.getRegistryName().toString());
            }
        }
        List<String> regEntities = new ArrayList<>();
        for (EntityType<?> et : ForgeRegistries.ENTITIES.getValues()) {
            if (et.getRegistryName() != null && targetModId.equals(et.getRegistryName().getNamespace())) {
                regEntities.add(et.getRegistryName().toString());
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("role", "server");
        out.put("phase", phase);
        out.put("targetModId", targetModId);
        out.put("loaded", targetModId.isEmpty() || ModList.get().isLoaded(targetModId));
        out.put("worldLoaded", true);
        out.put("ticksExecuted", ticks);
        out.put("registeredBlocks", regBlocks);
        out.put("registeredItems", regItems);
        out.put("registeredEntities", regEntities);
        out.put("placedBlocks", placedBlocks);
        out.put("selfClearedBlocks", selfClearedBlocks);
        out.put("spawnedEntitiesCount", spawnedEntities.size());
        out.put("aliveEntitiesCount", aliveEntities);
        out.put("failures", failures);
        out.put("passed", failures.isEmpty());

        try {
            if (receiptPath.getParent() != null) Files.createDirectories(receiptPath.getParent());
            Files.write(receiptPath, GSON.toJson(out).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            ModporterProbe1165Mod.LOGGER.error("Failed writing server probe receipt", e);
        }
        ModporterProbe1165Mod.LOGGER.info("MODPORTER1165_SERVER_{}_DONE passed={} failures={}",
            phase.toUpperCase(), failures.isEmpty(), failures.size());
        server.initiateShutdown(false);
    }
}
