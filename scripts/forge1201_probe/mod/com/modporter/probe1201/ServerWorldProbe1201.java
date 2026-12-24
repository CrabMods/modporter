package com.modporter.probe1201;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Universal server-side probe for Forge 1.20.1 strict world & save-reopen verification.
 */
public final class ServerWorldProbe1201 {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int PAD_BASE_X = 100;
    private static final int PAD_BASE_Y = 120;
    private static final int PAD_BASE_Z = 100;

    private static final boolean PLAYER_PLACEMENT = Boolean.getBoolean("modporter.probe.playerPlacement");
    private static int playerPlacements = 0;
    private static boolean initialized = false;
    private static boolean completed = false;
    private static boolean clientJoined = false;
    private static int ticksAfterSetup = 0;
    private static int datapackReloadCompletedCount = 0;

    private static JsonArray placedBlockRecords = new JsonArray();
    private static JsonArray verifiedEntityRecords = new JsonArray();
    private static JsonArray verifiedItemRecords = new JsonArray();
    private static JsonArray verifiedDimensionRecords = new JsonArray();
    private static JsonArray loadedTargetModIds = new JsonArray();
    private static JsonArray failures = new JsonArray();
    private static int verifiedBlockEntities = 0;
    private static int registeredBlockEntityTypes = 0;

    private ServerWorldProbe1201() {}

    private static int countTrueBooleans(BlockState state) {
        int count = 0;
        for (Property<?> prop : state.getProperties()) {
            if (prop instanceof BooleanProperty bp && Boolean.TRUE.equals(state.getValue(bp))) {
                count++;
            }
        }
        return count;
    }

    private static BlockState clearAllBooleans(BlockState state) {
        BlockState cleared = state;
        for (Property<?> prop : state.getProperties()) {
            if (prop instanceof BooleanProperty bp) {
                cleared = cleared.setValue(bp, Boolean.FALSE);
            }
        }
        return cleared;
    }

    private static String mode() {
        return System.getProperty("modporter.probe.mode", "").trim();
    }

    private static boolean isServerMode() {
        String m = mode();
        return "server-initial".equals(m) || "server-reopen".equals(m);
    }

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        if (!isServerMode()) {
            return;
        }
        initialized = false;
        completed = false;
        clientJoined = false;
        ticksAfterSetup = 0;
        datapackReloadCompletedCount = 0;
        String statePathRaw = System.getProperty("modporter.probe.statePath", "").trim();
        if (!statePathRaw.isEmpty()) {
            try {
                Files.deleteIfExists(Paths.get(statePathRaw + ".reloaded"));
            } catch (Exception ignored) {
            }
        }
        failures = new JsonArray();
    }

    @SubscribeEvent
    public static void onDatapackSync(net.minecraftforge.event.OnDatapackSyncEvent event) {
        if (!isServerMode() || event.getPlayer() != null) {
            return;
        }
        datapackReloadCompletedCount++;
        String statePathRaw = System.getProperty("modporter.probe.statePath", "").trim();
        if (!statePathRaw.isEmpty()) {
            try {
                Path p = Paths.get(statePathRaw + ".reloaded").toAbsolutePath();
                Files.createDirectories(p.getParent());
                Files.writeString(p, "{\"reloadCount\":" + datapackReloadCompletedCount + "}\n", StandardCharsets.UTF_8);
            } catch (Exception e) {
                failures.add("Unable to write datapack reload marker: " + e.getMessage());
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        String m = mode();
        boolean reopenWait = "server-reopen".equals(m) && Boolean.getBoolean("modporter.probe.waitForClient");
        if (!"server-initial".equals(m) && !reopenWait) {
            return;
        }
        if (event.getEntity() instanceof ServerPlayer sp) {
            sp.getServer().getPlayerList().op(sp.getGameProfile());
            sp.getAbilities().mayfly = true;
            sp.getAbilities().flying = true;
            sp.onUpdateAbilities();
            sp.setNoGravity(true);
            sp.setDeltaMovement(0.0, 0.0, 0.0);
            sp.setPos(PAD_BASE_X + 2.0, PAD_BASE_Y + 1.0, PAD_BASE_Z - 6.0);
            sp.teleportTo(PAD_BASE_X + 2.0, PAD_BASE_Y + 1.0, PAD_BASE_Z - 6.0);
            sp.setYRot(0.0f);
            sp.setXRot(15.0f);
            clientJoined = true;
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !isServerMode() || completed) {
            return;
        }
        MinecraftServer server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return;
        }
        ServerLevel overworld = server.overworld();
        if (overworld == null) {
            return;
        }

        if ("server-initial".equals(mode())) {
            handleInitialMode(server, overworld);
        } else if ("server-reopen".equals(mode())) {
            handleReopenMode(server, overworld);
        }
    }

    private static void handleInitialMode(MinecraftServer server, ServerLevel overworld) {
        if (!initialized) {
            if (PLAYER_PLACEMENT && (!clientJoined ||
                    !Files.isRegularFile(Paths.get(System.getProperty("modporter.probe.statePath") + ".joined")))) {
                if (ticksAfterSetup++ == 0) writeMarkerFile("modporter.probe.readyFlag");
                return;
            }
            initialized = true;
            ticksAfterSetup = 0;
            runInitialWorldSetup(server, overworld);
            savePlacedState();
            server.saveEverything(true, true, true);
            writeMarkerFile(PLAYER_PLACEMENT ? "modporter.probe.placedFlag" : "modporter.probe.readyFlag");
        }
        ticksAfterSetup++;
        boolean waitForClient = Boolean.parseBoolean(System.getProperty("modporter.probe.waitForClient", "true"));
        String clientDoneFlag = System.getProperty("modporter.probe.clientDoneFlag", "").trim();
        boolean clientDone = !waitForClient || (!clientDoneFlag.isEmpty() && Files.exists(Paths.get(clientDoneFlag)));
        int maxWaitTicks = Integer.getInteger("modporter.probe.maxServerWaitTicks", 2400);
        if (!clientDone && ticksAfterSetup < maxWaitTicks) {
            return;
        }
        if (waitForClient && !clientDone) {
            failures.add("Timed out waiting for clientDoneFlag at " + clientDoneFlag);
        }
        savePlacedState();
        server.saveEverything(true, true, true);
        writeReceipt("server-initial", clientJoined);
        completed = true;
        server.halt(false);
    }

    private static void handleReopenMode(MinecraftServer server, ServerLevel overworld) {
        if (!initialized) {
            initialized = true;
            ticksAfterSetup = 0;
            verifyReopenedWorld(server, overworld);
            if (Boolean.parseBoolean(System.getProperty("modporter.probe.waitForClient", "false"))) {
                writeMarkerFile("modporter.probe.readyFlag");
            }
        }
        ticksAfterSetup++;
        boolean waitForClient = Boolean.parseBoolean(System.getProperty("modporter.probe.waitForClient", "false"));
        if (waitForClient) {
            String clientDoneFlag = System.getProperty("modporter.probe.clientDoneFlag", "").trim();
            boolean clientDone = !clientDoneFlag.isEmpty() && Files.exists(Paths.get(clientDoneFlag));
            int maxWaitTicks = Integer.getInteger("modporter.probe.maxServerWaitTicks", 2400);
            if (!clientDone && ticksAfterSetup < maxWaitTicks) {
                return;
            }
            if (!clientDone) {
                failures.add("Timed out waiting for reopen clientDoneFlag at " + clientDoneFlag);
            }
            writeReceipt("server-reopen", clientJoined);
            completed = true;
            server.halt(false);
            return;
        }
        if (ticksAfterSetup >= 20) {
            writeReceipt("server-reopen", false);
            completed = true;
            server.halt(false);
        }
    }

    private static void runInitialWorldSetup(MinecraftServer server, ServerLevel overworld) {
        server.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        Set<String> targets = ModporterProbe1201Mod.resolveTargetNamespaces();
        boolean clientOnly = Boolean.getBoolean("modporter.probe.clientOnly");
        placedBlockRecords = new JsonArray();
        verifiedEntityRecords = new JsonArray();
        verifiedItemRecords = new JsonArray();
        verifiedDimensionRecords = new JsonArray();
        loadedTargetModIds = new JsonArray();
        verifiedBlockEntities = 0;
        registeredBlockEntityTypes = 0;

        for (String ns : targets) {
            if (net.minecraftforge.fml.ModList.get().isLoaded(ns)) {
                loadedTargetModIds.add(ns);
            } else if (!clientOnly) {
                failures.add("Target mod ID not loaded at runtime: " + ns);
            }
        }
        for (net.minecraft.world.level.block.entity.BlockEntityType<?> beType : ForgeRegistries.BLOCK_ENTITY_TYPES.getValues()) {
            ResourceLocation beId = ForgeRegistries.BLOCK_ENTITY_TYPES.getKey(beType);
            if (beId != null && targets.contains(beId.getNamespace())) {
                registeredBlockEntityTypes++;
            }
        }

        // 1. Place all target blocks & inspect BlockEntities
        int idx = 0;
        for (Block block : ForgeRegistries.BLOCKS.getValues()) {
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
            if (id == null || !targets.contains(id.getNamespace()) || block == Blocks.AIR) {
                continue;
            }
            int x = PAD_BASE_X + (idx % 16) * 4;
            int z = PAD_BASE_Z + (idx / 16) * 4;
            int y = PAD_BASE_Y;
            idx++;
            BlockPos pos = new BlockPos(x, y, z);
            overworld.getChunkAt(pos);
            overworld.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            BlockPos placePos = pos.above();
            overworld.setBlock(placePos.above(), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            BlockState targetState = block.defaultBlockState();
            overworld.setBlock(placePos, targetState, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            BlockState actualState = overworld.getBlockState(placePos);
            if (actualState.getBlock() != block) {
                BlockState allFalse = clearAllBooleans(targetState);
                if (!allFalse.equals(targetState)) {
                    overworld.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
                    overworld.setBlock(placePos, allFalse, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                    actualState = overworld.getBlockState(placePos);
                }
                if (actualState.getBlock() != block) {
                    List<BlockState> candidates = new ArrayList<>(block.getStateDefinition().getPossibleStates());
                    candidates.sort(Comparator.comparingInt(ServerWorldProbe1201::countTrueBooleans));
                    int tried = 0;
                    for (BlockState cand : candidates) {
                        if (cand.equals(targetState) || cand.equals(allFalse)) {
                            continue;
                        }
                        if (tried >= 32) {
                            break;
                        }
                        tried++;
                        overworld.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
                        overworld.setBlock(placePos, cand, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                        actualState = overworld.getBlockState(placePos);
                        if (actualState.getBlock() == block) {
                            break;
                        }
                    }
                }
            }
            boolean blockMatch = actualState.getBlock() == block;

            if (PLAYER_PLACEMENT && blockMatch) {
                ServerPlayer placer = server.getPlayerList().getPlayers().get(0);
                block.setPlacedBy(overworld, placePos, actualState, placer, new ItemStack(block));
                playerPlacements++;
            }
            String savedDimension = null;
            boolean hasBlockEntity = false;
            boolean blockEntityOk = true;
            if (block instanceof EntityBlock entityBlock) {
                BlockEntity be = overworld.getBlockEntity(placePos);
                if (be == null) {
                    try {
                        be = entityBlock.newBlockEntity(placePos, actualState);
                    } catch (Throwable t) {
                        blockEntityOk = false;
                        failures.add("EntityBlock.newBlockEntity threw for " + id + ": " + t.getMessage());
                    }
                    if (be != null) {
                        overworld.setBlockEntity(be);
                        be = overworld.getBlockEntity(placePos);
                    }
                }
                if (be != null) {
                    hasBlockEntity = true;
                    CompoundTag saved = be.saveWithFullMetadata();
                    blockEntityOk = saved != null && !saved.isEmpty();
                    if (PLAYER_PLACEMENT && saved != null && saved.contains("dimension", 8)) {
                        savedDimension = saved.getString("dimension");
                    }
                    if (blockEntityOk) {
                        verifiedBlockEntities++;
                    } else {
                        failures.add("BlockEntity unserializable for " + id);
                    }
                }
            }
            if (!blockMatch) {
                failures.add("Placed block mismatch for " + id + ": found " + ForgeRegistries.BLOCKS.getKey(actualState.getBlock()));
            }
            boolean ephemeralLight = block instanceof net.minecraft.world.level.block.LightBlock
                && block.getClass() != net.minecraft.world.level.block.LightBlock.class;
            JsonObject rec = new JsonObject();
            rec.addProperty("id", id.toString());
            rec.addProperty("x", placePos.getX());
            rec.addProperty("y", placePos.getY());
            rec.addProperty("z", placePos.getZ());
            if (savedDimension != null) rec.addProperty("savedDimension", savedDimension);
            rec.addProperty("entityBlock", hasBlockEntity);
            rec.addProperty("ephemeralLight", ephemeralLight);
            placedBlockRecords.add(rec);
        }

        if (registeredBlockEntityTypes > 0 && verifiedBlockEntities == 0) {
            failures.add("Target mod registered " + registeredBlockEntityTypes + " BlockEntityType(s) but instantiated zero BlockEntities");
        }

        // 2. Verify all target items can instantiate ItemStack & serialize NBT
        for (Item item : ForgeRegistries.ITEMS.getValues()) {
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
            if (id == null || !targets.contains(id.getNamespace())) {
                continue;
            }
            ItemStack stack = new ItemStack(item);
            CompoundTag nbt = stack.save(new CompoundTag());
            if (stack.isEmpty() || nbt.isEmpty()) {
                failures.add("Failed to instantiate/save ItemStack for " + id);
            }
            verifiedItemRecords.add(id.toString());
        }

        // 3. Verify all non-misc target entities instantiate & stay alive
        int entityIdx = 0;
        for (EntityType<?> entityType : ForgeRegistries.ENTITY_TYPES.getValues()) {
            ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(entityType);
            if (id == null || !targets.contains(id.getNamespace())) {
                continue;
            }
            if (entityType.getCategory() == MobCategory.MISC) {
                continue;
            }
            double ex = PAD_BASE_X + (entityIdx % 8) * 3 + 0.5;
            double ez = PAD_BASE_Z - 12.0 - (entityIdx / 8) * 3 + 0.5;
            entityIdx++;
            BlockPos floorPos = new BlockPos((int) Math.floor(ex), PAD_BASE_Y - 1, (int) Math.floor(ez));
            overworld.getChunkAt(floorPos);
            overworld.setBlock(floorPos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            Entity entity = entityType.create(overworld);
            if (!(entity instanceof LivingEntity living)) {
                continue;
            }
            living.setPos(ex, PAD_BASE_Y, ez);
            if (living instanceof net.minecraft.world.entity.Mob mob) {
                mob.setPersistenceRequired();
            }
            boolean added = overworld.addFreshEntity(living);
            boolean alive = added && !living.isRemoved() && living.isAlive();
            if (!alive) {
                failures.add("Failed to spawn living entity " + id);
            }
            verifiedEntityRecords.add(id.toString());
        }

        // 4. Verify all non-vanilla server dimensions
        for (ResourceKey<Level> key : server.levelKeys()) {
            if ("minecraft".equals(key.location().getNamespace())) {
                continue;
            }
            ServerLevel dimLevel = server.getLevel(key);
            if (dimLevel == null) {
                failures.add("Custom dimension missing ServerLevel: " + key.location());
                continue;
            }
            dimLevel.getChunkAt(new BlockPos(0, 64, 0));
            verifiedDimensionRecords.add(key.location().toString());
        }
    }

    private static void verifyReopenedWorld(MinecraftServer server, ServerLevel overworld) {
        server.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
        placedBlockRecords = new JsonArray();
        verifiedDimensionRecords = new JsonArray();
        verifiedBlockEntities = 0;

        Path statePath = Paths.get(System.getProperty("modporter.probe.statePath", "modporter-probe-state.json"));
        if (!Files.isRegularFile(statePath)) {
            failures.add("Missing persisted state file on reopen: " + statePath);
            return;
        }
        try {
            JsonObject state = JsonParser.parseString(Files.readString(statePath, StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement elem : state.getAsJsonArray("placedBlocks")) {
                JsonObject rec = elem.getAsJsonObject();
                String id = rec.get("id").getAsString();
                int x = rec.get("x").getAsInt();
                int y = rec.get("y").getAsInt();
                int z = rec.get("z").getAsInt();
                boolean expectBe = rec.get("entityBlock").getAsBoolean();
                boolean ephemeralLightFlag = rec.has("ephemeralLight") && rec.get("ephemeralLight").getAsBoolean();
                BlockPos pos = new BlockPos(x, y, z);
                overworld.getChunkAt(pos);
                BlockState actual = overworld.getBlockState(pos);
                ResourceLocation actualId = ForgeRegistries.BLOCKS.getKey(actual.getBlock());
                ResourceLocation expectedKey = ResourceLocation.tryParse(id);
                Block expectedBlock = expectedKey != null ? ForgeRegistries.BLOCKS.getValue(expectedKey) : null;
                boolean isCustomLightBlock = ephemeralLightFlag
                    && expectedBlock instanceof net.minecraft.world.level.block.LightBlock
                    && expectedBlock.getClass() != net.minecraft.world.level.block.LightBlock.class;
                if (actualId == null || (!id.equals(actualId.toString())
                        && !(isCustomLightBlock && (actual.isAir() || actual.getBlock() == Blocks.WATER)))) {
                    failures.add("Reopen block persistence mismatch at " + pos + ": expected " + id + ", got " + actualId);
                }
                if (expectBe) {
                    if (overworld.getBlockEntity(pos) == null) {
                        failures.add("Reopen BlockEntity missing at " + pos + " for " + id);
                    } else {
                        if (rec.has("savedDimension") && !rec.get("savedDimension").getAsString().equals(
                                overworld.getBlockEntity(pos).saveWithFullMetadata().getString("dimension"))) {
                            failures.add("Block entity dimension changed on reopen at " + pos);
                        }
                        verifiedBlockEntities++;
                    }
                }
                placedBlockRecords.add(rec);
            }
            for (JsonElement dimElem : state.getAsJsonArray("dimensions")) {
                String dimId = dimElem.getAsString();
                boolean found = false;
                for (ResourceKey<Level> key : server.levelKeys()) {
                    if (dimId.equals(key.location().toString()) && server.getLevel(key) != null) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    failures.add("Custom dimension failed to reload on reopen: " + dimId);
                } else {
                    verifiedDimensionRecords.add(dimId);
                }
            }
        } catch (Exception e) {
            failures.add("Failed reading state file on reopen: " + e.getMessage());
        }
    }

    private static void savePlacedState() {
        Path statePath = Paths.get(System.getProperty("modporter.probe.statePath", "modporter-probe-state.json")).toAbsolutePath();
        JsonObject root = new JsonObject();
        root.add("placedBlocks", placedBlockRecords);
        root.add("items", verifiedItemRecords);
        root.add("entities", verifiedEntityRecords);
        root.add("dimensions", verifiedDimensionRecords);
        try {
            Files.createDirectories(statePath.getParent());
            Files.writeString(statePath, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Exception e) {
            failures.add("Unable to write statePath: " + e.getMessage());
        }
    }

    private static void writeMarkerFile(String propName) {
        String raw = System.getProperty(propName, "").trim();
        if (raw.isEmpty()) {
            return;
        }
        try {
            Path p = Paths.get(raw).toAbsolutePath();
            Files.createDirectories(p.getParent());
            Files.writeString(p, "ready\n", StandardCharsets.UTF_8);
        } catch (Exception e) {
            failures.add("Unable to write marker " + propName + ": " + e.getMessage());
        }
    }

    private static void writeReceipt(String phase, boolean observedClientJoin) {
        String raw = System.getProperty("modporter.probe.receiptPath", phase + "-receipt.json").trim();
        Path receiptPath = Paths.get(raw).toAbsolutePath();
        JsonObject root = new JsonObject();
        root.addProperty("phase", phase);
        root.addProperty("passed", failures.isEmpty());
        root.addProperty("clientJoined", observedClientJoin);
        root.addProperty("playerPlacements", playerPlacements);
        root.addProperty("clientOnlyTarget", Boolean.getBoolean("modporter.probe.clientOnly"));
        root.addProperty("placedBlockCount", placedBlockRecords.size());
        root.addProperty("verifiedBlockEntityCount", verifiedBlockEntities);
        root.addProperty("registeredBlockEntityTypeCount", registeredBlockEntityTypes);
        root.addProperty("verifiedItemCount", verifiedItemRecords.size());
        root.addProperty("verifiedEntityCount", verifiedEntityRecords.size());
        root.addProperty("verifiedDimensionCount", verifiedDimensionRecords.size());
        root.addProperty("datapackReloadCompletedCount", datapackReloadCompletedCount);
        JsonArray targetArray = new JsonArray();
        for (String id : ModporterProbe1201Mod.resolveTargetNamespaces()) {
            targetArray.add(id);
        }
        root.add("targetModIds", targetArray);
        root.add("loadedTargetModIds", loadedTargetModIds);
        root.add("dimensions", verifiedDimensionRecords);
        root.add("failures", failures);
        try {
            Files.createDirectories(receiptPath.getParent());
            Files.writeString(receiptPath, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to write server receipt: " + receiptPath, e);
        }
    }
}
