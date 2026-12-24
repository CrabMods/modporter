package com.modporter.probe1201;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Universal client-side Forge 1.20.1 probe verifying loaded target mods, models,
 * entity renderers, native inputs, custom dimension travel, and live FBO rendering without real windows.
 */
public final class ClientWorldProbe1201 {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private enum Stage {
        CONNECTING,
        SETTLING_WORLD,
        RELOADING_DATAPACKS,
        VISITING_DIMENSIONS,
        SETTLING_SCREENSHOT,
        CAPTURE_SCREENSHOT,
        DONE
    }

    private static Stage stage = Stage.CONNECTING;
    private static boolean connectIssued = false;
    private static int connectWaitTicks = 0;
    private static int menuTicks = 0;
    private static int waitTicks = 0;
    private static final List<String> pendingDimensions = new ArrayList<>();
    private static String activeTargetDim = null;
    private static int dimWaitTicks = 0;
    private static final JsonArray visitedDimensions = new JsonArray();
    private static final JsonArray loadedTargetModIds = new JsonArray();
    private static final JsonArray failures = new JsonArray();
    private static JsonObject creativeTabs = new JsonObject();
    private static JsonObject creativeTabsAfterReload = null;
    private static boolean reloadCommandSent = false;
    private static boolean serverReloadCompleted = false;
    private static boolean recipesUpdatedAfterReload = false;
    private static boolean tagsUpdatedAfterReload = false;
    private static int recipesUpdatedCountAfterReload = 0;
    private static int tagsUpdatedCountAfterReload = 0;
    private static int reloadTotalWaitTicks = 0;
    private static int postSyncSettleTicks = 0;
    private static JsonObject datapackReloadSyncObj = null;
    private static int checkedBlocks = 0;
    private static int checkedItems = 0;
    private static int checkedEntities = 0;
    private static int inputActionsExecuted = 0;
    private static int screenshotWidth = 0;
    private static int screenshotHeight = 0;
    private static int screenshotDistinctPixels = 0;

    private ClientWorldProbe1201() {}

    private static String clientMode() {
        return System.getProperty("modporter.probe.mode", "").trim();
    }

    private static boolean isClientMode() {
        String m = clientMode();
        return "client".equals(m) || "client-reopen".equals(m);
    }

    @SubscribeEvent
    public static void onRecipesUpdated(net.minecraftforge.client.event.RecipesUpdatedEvent event) {
        if (!isClientMode() || !reloadCommandSent) {
            return;
        }
        recipesUpdatedAfterReload = true;
        recipesUpdatedCountAfterReload++;
    }

    @SubscribeEvent
    public static void onTagsUpdated(net.minecraftforge.event.TagsUpdatedEvent event) {
        if (!isClientMode() || !reloadCommandSent) {
            return;
        }
        if (event.getUpdateCause() == net.minecraftforge.event.TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED) {
            tagsUpdatedAfterReload = true;
            tagsUpdatedCountAfterReload++;
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !isClientMode() || stage == Stage.DONE) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (stage == Stage.CONNECTING) {
            if (!connectIssued && (mc.screen instanceof TitleScreen
                    || mc.screen instanceof net.minecraft.client.gui.screens.AccessibilityOnboardingScreen)) {
                // The initial resource reload can replace the connection screen before its first tick.
                if (mc.getOverlay() != null) {
                    menuTicks = 0;
                    return;
                }
                if (++menuTicks < 30) return;
                connectIssued = true;
                connectWaitTicks = 0;
                String port = System.getProperty("modporter.probe.serverPort", "25565").trim();
                ServerAddress addr = ServerAddress.parseString("127.0.0.1:" + port);
                ServerData data = new ServerData("ModPorterProbe", "127.0.0.1:" + port, false);
                ConnectScreen.startConnecting(mc.screen, mc, addr, data, false);
            } else if (mc.player != null && mc.level != null && mc.screen == null) {
                stage = Stage.SETTLING_WORLD;
                waitTicks = 0;
                if (Boolean.getBoolean("modporter.probe.playerPlacement")) {
                    try {
                        Files.createFile(Paths.get(System.getProperty("modporter.probe.statePath") + ".joined"));
                    } catch (java.io.IOException e) {
                        failures.add("Unable to signal placement readiness: " + e);
                    }
                } else {
                    loadPendingDimensions();
                }
            } else if (connectIssued) {
                connectWaitTicks++;
                if (connectWaitTicks == 1 || connectWaitTicks % 100 == 0) {
                    System.out.println("Client login tick " + connectWaitTicks + " on "
                        + (mc.screen == null ? "world" : mc.screen.getClass().getName()));
                }
                if (mc.screen != null
                        && !(mc.screen instanceof ConnectScreen)
                        && !(mc.screen instanceof TitleScreen)
                        && !(mc.screen instanceof net.minecraft.client.gui.screens.AccessibilityOnboardingScreen)
                        && !(mc.screen instanceof net.minecraft.client.gui.screens.ReceivingLevelScreen)
                        && !(mc.screen instanceof net.minecraft.client.gui.screens.ProgressScreen)) {
                    failures.add("Client blocked/disconnected during connect on "
                        + mc.screen.getClass().getName() + ": " + mc.screen.getNarrationMessage().getString());
                    captureAndFinish(mc);
                } else if (connectWaitTicks > 1200) {
                    String screenDesc = mc.screen == null
                        ? "null"
                        : mc.screen.getClass().getName() + " " + mc.screen.getNarrationMessage().getString();
                    failures.add("Timed out connecting to server after 1200 ticks; screen=" + screenDesc);
                    captureAndFinish(mc);
                }
            }
            return;
        }

        if (mc.player == null || mc.level == null) {
            return;
        }

        if (stage == Stage.SETTLING_WORLD) {
            waitTicks++;
            if (waitTicks < 45) {
                return;
            }
            if (Boolean.getBoolean("modporter.probe.playerPlacement")) {
                if (!Files.isRegularFile(Paths.get(System.getProperty("modporter.probe.statePath") + ".placed"))) {
                    if (waitTicks < 600) return;
                    failures.add("Timed out waiting for player placement");
                } else {
                    loadPendingDimensions();
                }
            }
            runContentAndInputAudit(mc);
            if (Boolean.getBoolean("modporter.probe.verifyDatapackReload") && "client".equals(clientMode())) {
                String sp = System.getProperty("modporter.probe.statePath", "").trim();
                if (!sp.isEmpty()) {
                    try {
                        Files.deleteIfExists(Paths.get(sp + ".reloaded"));
                    } catch (Exception ignored) {
                    }
                }
                reloadCommandSent = true;
                serverReloadCompleted = false;
                recipesUpdatedAfterReload = false;
                tagsUpdatedAfterReload = false;
                recipesUpdatedCountAfterReload = 0;
                tagsUpdatedCountAfterReload = 0;
                reloadTotalWaitTicks = 0;
                postSyncSettleTicks = 0;
                datapackReloadSyncObj = null;
                mc.player.connection.sendCommand("reload");
                stage = Stage.RELOADING_DATAPACKS;
                waitTicks = 0;
            } else if (!pendingDimensions.isEmpty()) {
                stage = Stage.VISITING_DIMENSIONS;
                activeTargetDim = null;
                dimWaitTicks = 0;
            } else {
                mc.player.connection.sendCommand("tp @s 100 121 94 0 20");
                stage = Stage.SETTLING_SCREENSHOT;
                waitTicks = 0;
            }
            return;
        }

        if (stage == Stage.RELOADING_DATAPACKS) {
            reloadTotalWaitTicks++;
            String sp = System.getProperty("modporter.probe.statePath", "").trim();
            if (!sp.isEmpty() && Files.isRegularFile(Paths.get(sp + ".reloaded"))) {
                serverReloadCompleted = true;
            }
            boolean allSynced = serverReloadCompleted && recipesUpdatedAfterReload && tagsUpdatedAfterReload && mc.getOverlay() == null;
            if (!allSynced) {
                postSyncSettleTicks = 0;
                if (reloadTotalWaitTicks > 600) {
                    failures.add("Timed out waiting for /reload sync: server=" + serverReloadCompleted
                        + " recipes=" + recipesUpdatedAfterReload + " tags=" + tagsUpdatedAfterReload);
                    JsonObject sync = new JsonObject();
                    sync.addProperty("commandSent", reloadCommandSent);
                    sync.addProperty("serverReloadCompleted", serverReloadCompleted);
                    sync.addProperty("recipesUpdatedAfterReload", recipesUpdatedAfterReload);
                    sync.addProperty("tagsUpdatedAfterReload", tagsUpdatedAfterReload);
                    sync.addProperty("recipesUpdatedCountAfterReload", recipesUpdatedCountAfterReload);
                    sync.addProperty("tagsUpdatedCountAfterReload", tagsUpdatedCountAfterReload);
                    sync.addProperty("waitTicks", reloadTotalWaitTicks);
                    sync.addProperty("postSyncSettleTicks", postSyncSettleTicks);
                    sync.addProperty("capturedAfterSync", false);
                    datapackReloadSyncObj = sync;
                    if (!pendingDimensions.isEmpty()) {
                        stage = Stage.VISITING_DIMENSIONS;
                        activeTargetDim = null;
                        dimWaitTicks = 0;
                    } else {
                        mc.player.connection.sendCommand("tp @s 100 121 94 0 20");
                        stage = Stage.SETTLING_SCREENSHOT;
                        waitTicks = 0;
                    }
                }
                return;
            }
            postSyncSettleTicks++;
            if (postSyncSettleTicks < 10) {
                return;
            }
            JsonObject sync = new JsonObject();
            sync.addProperty("commandSent", reloadCommandSent);
            sync.addProperty("serverReloadCompleted", serverReloadCompleted);
            sync.addProperty("recipesUpdatedAfterReload", recipesUpdatedAfterReload);
            sync.addProperty("tagsUpdatedAfterReload", tagsUpdatedAfterReload);
            sync.addProperty("recipesUpdatedCountAfterReload", recipesUpdatedCountAfterReload);
            sync.addProperty("tagsUpdatedCountAfterReload", tagsUpdatedCountAfterReload);
            sync.addProperty("waitTicks", reloadTotalWaitTicks);
            sync.addProperty("postSyncSettleTicks", postSyncSettleTicks);
            sync.addProperty("capturedAfterSync", true);
            datapackReloadSyncObj = sync;
            Set<String> targets = ModporterProbe1201Mod.resolveTargetNamespaces();
            creativeTabsAfterReload = captureCreativeTabs(mc, targets);
            if (!creativeTabsAfterReload.equals(creativeTabs)) {
                failures.add("Creative tabs changed after /reload");
            }
            if (!pendingDimensions.isEmpty()) {
                stage = Stage.VISITING_DIMENSIONS;
                activeTargetDim = null;
                dimWaitTicks = 0;
            } else {
                mc.player.connection.sendCommand("tp @s 100 121 94 0 20");
                stage = Stage.SETTLING_SCREENSHOT;
                waitTicks = 0;
            }
            return;
        }

        if (stage == Stage.VISITING_DIMENSIONS) {
            handleDimensionVisit(mc);
            return;
        }

        if (stage == Stage.SETTLING_SCREENSHOT) {
            waitTicks++;
            if (waitTicks >= 30) {
                stage = Stage.CAPTURE_SCREENSHOT;
            }
        }
    }

    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !isClientMode() || stage != Stage.CAPTURE_SCREENSHOT) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        captureAndFinish(mc);
    }

    private static void loadPendingDimensions() {
        pendingDimensions.clear();
        String statePathRaw = System.getProperty("modporter.probe.statePath", "").trim();
        if (statePathRaw.isEmpty()) {
            return;
        }
        Path p = Paths.get(statePathRaw);
        if (!Files.isRegularFile(p)) {
            return;
        }
        try {
            JsonObject obj = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement el : obj.getAsJsonArray("dimensions")) {
                pendingDimensions.add(el.getAsString());
            }
        } catch (Exception e) {
            failures.add("Failed reading statePath dimensions: " + e.getMessage());
        }
    }

    private static void runContentAndInputAudit(Minecraft mc) {
        Set<String> targets = ModporterProbe1201Mod.resolveTargetNamespaces();
        for (String ns : targets) {
            if (ModList.get().isLoaded(ns)) {
                loadedTargetModIds.add(ns);
            } else {
                failures.add("Target mod ID not loaded on client: " + ns);
            }
        }

        BakedModel missing = mc.getModelManager().getMissingModel();

        for (Block block : ForgeRegistries.BLOCKS.getValues()) {
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
            if (id == null || !targets.contains(id.getNamespace()) || block == Blocks.AIR) {
                continue;
            }
            checkedBlocks++;
            if (block.defaultBlockState().getRenderShape() == RenderShape.MODEL) {
                BakedModel model = mc.getBlockRenderer().getBlockModel(block.defaultBlockState());
                if (model == null || model == missing) {
                    failures.add("Missing block model for " + id);
                }
            }
        }

        for (Item item : ForgeRegistries.ITEMS.getValues()) {
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
            if (id == null || !targets.contains(id.getNamespace())) {
                continue;
            }
            checkedItems++;
            BakedModel model = mc.getItemRenderer().getItemModelShaper().getItemModel(item);
            if (model == null || model == missing) {
                failures.add("Missing item model for " + id);
            }
            mc.player.getInventory().selected = checkedItems % 9;
            mc.player.getInventory().setItem(mc.player.getInventory().selected, new ItemStack(item));
            mc.player.swing(InteractionHand.MAIN_HAND);
            KeyMapping.click(mc.options.keyAttack.getKey());
            KeyMapping.click(mc.options.keyUse.getKey());
            mc.options.keyShift.setDown(true);
            mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND);
            mc.options.keyShift.setDown(false);
            KeyMapping.click(mc.options.keyHotbarSlots[checkedItems % 9].getKey());
            inputActionsExecuted += 6;
        }

        for (EntityType<?> entityType : ForgeRegistries.ENTITY_TYPES.getValues()) {
            ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(entityType);
            if (id == null || !targets.contains(id.getNamespace()) || entityType.getCategory() == MobCategory.MISC) {
                continue;
            }
            checkedEntities++;
            if (mc.getEntityRenderDispatcher().renderers.get(entityType) == null) {
                failures.add("Missing client EntityRenderer for " + id);
            }
        }

        creativeTabs = captureCreativeTabs(mc, targets);
    }

    private static JsonObject captureCreativeTabs(Minecraft mc, Set<String> targets) {
        JsonObject tabsObj = new JsonObject();
        try {
            CreativeModeTabs.tryRebuildTabContents(
                mc.player.connection.enabledFeatures(),
                mc.player.canUseGameMasterBlocks(),
                mc.level.registryAccess()
            );
            for (Map.Entry<ResourceKey<CreativeModeTab>, CreativeModeTab> entry : BuiltInRegistries.CREATIVE_MODE_TAB.entrySet()) {
                ResourceLocation tabId = entry.getKey().location();
                CreativeModeTab tab = entry.getValue();
                Set<String> displayIds = new TreeSet<>();
                Set<String> searchIds = new TreeSet<>();
                Set<String> targetDisplayIds = new TreeSet<>();
                Set<String> targetSearchIds = new TreeSet<>();
                for (ItemStack stack : tab.getDisplayItems()) {
                    ResourceLocation itemId = ForgeRegistries.ITEMS.getKey(stack.getItem());
                    if (itemId == null) continue;
                    String s = itemId.toString();
                    displayIds.add(s);
                    if (targets.contains(itemId.getNamespace())) targetDisplayIds.add(s);
                }
                for (ItemStack stack : tab.getSearchTabDisplayItems()) {
                    ResourceLocation itemId = ForgeRegistries.ITEMS.getKey(stack.getItem());
                    if (itemId == null) continue;
                    String s = itemId.toString();
                    searchIds.add(s);
                    if (targets.contains(itemId.getNamespace())) targetSearchIds.add(s);
                }
                if (targets.contains(tabId.getNamespace()) || !targetDisplayIds.isEmpty() || !targetSearchIds.isEmpty()) {
                    JsonObject rec = new JsonObject();
                    rec.addProperty("title", tab.getDisplayName().getString());
                    rec.addProperty("displayCount", displayIds.size());
                    rec.addProperty("searchCount", searchIds.size());
                    JsonArray dispArr = new JsonArray();
                    JsonArray searchArr = new JsonArray();
                    JsonArray tgtDispArr = new JsonArray();
                    JsonArray tgtSearchArr = new JsonArray();
                    if (targets.contains(tabId.getNamespace())) {
                        for (String s : displayIds) dispArr.add(s);
                        for (String s : searchIds) searchArr.add(s);
                    } else {
                        for (String s : targetDisplayIds) dispArr.add(s);
                        for (String s : targetSearchIds) searchArr.add(s);
                    }
                    for (String s : targetDisplayIds) tgtDispArr.add(s);
                    for (String s : targetSearchIds) tgtSearchArr.add(s);
                    rec.add("displayItemIds", dispArr);
                    rec.add("searchTabItemIds", searchArr);
                    rec.add("targetDisplayItemIds", tgtDispArr);
                    rec.add("targetSearchTabItemIds", tgtSearchArr);
                    tabsObj.add(tabId.toString(), rec);
                }
            }
        } catch (Exception e) {
            failures.add("Creative tab capture failed: " + e.getMessage());
        }
        return tabsObj;
    }

    private static void handleDimensionVisit(Minecraft mc) {
        String currentDim = mc.level.dimension().location().toString();
        if (activeTargetDim == null) {
            if (pendingDimensions.isEmpty()) {
                if (!"minecraft:overworld".equals(currentDim)) {
                    activeTargetDim = "minecraft:overworld";
                    mc.player.connection.sendCommand("execute in minecraft:overworld run tp @s 100 121 94 0 20");
                    dimWaitTicks = 0;
                    return;
                }
                stage = Stage.SETTLING_SCREENSHOT;
                waitTicks = 0;
                return;
            }
            activeTargetDim = pendingDimensions.remove(0);
            mc.player.connection.sendCommand("execute in " + activeTargetDim + " run tp @s 0 120 0");
            dimWaitTicks = 0;
            return;
        }

        dimWaitTicks++;
        if (activeTargetDim.equals(currentDim)) {
            if (!"minecraft:overworld".equals(activeTargetDim)) {
                visitedDimensions.add(activeTargetDim);
            }
            activeTargetDim = null;
            if (pendingDimensions.isEmpty() && "minecraft:overworld".equals(currentDim)) {
                mc.player.connection.sendCommand("tp @s 100 121 94 0 20");
                stage = Stage.SETTLING_SCREENSHOT;
                waitTicks = 0;
            }
        } else if (dimWaitTicks > 160) {
            failures.add("Timed out teleporting to dimension " + activeTargetDim + " (stayed in " + currentDim + ")");
            activeTargetDim = null;
            if (pendingDimensions.isEmpty()) {
                mc.player.connection.sendCommand("execute in minecraft:overworld run tp @s 100 121 94 0 20");
                stage = Stage.SETTLING_SCREENSHOT;
                waitTicks = 0;
            }
        }
    }

    private static void captureAndFinish(Minecraft mc) {
        stage = Stage.DONE;
        String screenshotRaw = System.getProperty("modporter.probe.screenshot", "client-screenshot.png").trim();
        Path screenshotPath = Paths.get(screenshotRaw).toAbsolutePath();
        try (NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            Files.createDirectories(screenshotPath.getParent());
            image.writeToFile(screenshotPath.toFile());
            screenshotWidth = image.getWidth();
            screenshotHeight = image.getHeight();
            Set<Integer> colors = new HashSet<>();
            int stepX = Math.max(1, screenshotWidth / 32);
            int stepY = Math.max(1, screenshotHeight / 32);
            for (int y = 0; y < screenshotHeight; y += stepY) {
                for (int x = 0; x < screenshotWidth; x += stepX) {
                    colors.add(image.getPixelRGBA(x, y));
                }
            }
            screenshotDistinctPixels = colors.size();
            if (screenshotWidth <= 0 || screenshotHeight <= 0 || screenshotDistinctPixels < 4) {
                failures.add("Rendered FBO screenshot invalid/uniform: " + screenshotWidth + "x" + screenshotHeight +
                    " distinct=" + screenshotDistinctPixels);
            }
        } catch (Exception e) {
            failures.add("Screenshot capture failed: " + e.getMessage());
        }

        writeClientReceipt();
        String doneFlag = System.getProperty("modporter.probe.clientDoneFlag", "").trim();
        if (!doneFlag.isEmpty()) {
            try {
                Path p = Paths.get(doneFlag).toAbsolutePath();
                Files.createDirectories(p.getParent());
                Files.writeString(p, "done\n", StandardCharsets.UTF_8);
            } catch (Exception ignored) {
            }
        }
        if (mc.level != null) {
            mc.level.disconnect();
        }
        mc.stop();
    }

    private static void writeClientReceipt() {
        String raw = System.getProperty("modporter.probe.receiptPath", "client-receipt.json").trim();
        Path receiptPath = Paths.get(raw).toAbsolutePath();
        JsonObject root = new JsonObject();
        root.addProperty("phase", clientMode().isEmpty() ? "client" : clientMode());
        root.addProperty("passed", failures.isEmpty());
        root.add("loadedTargetModIds", loadedTargetModIds);
        root.addProperty("checkedBlockCount", checkedBlocks);
        root.addProperty("checkedItemCount", checkedItems);
        root.addProperty("checkedEntityCount", checkedEntities);
        root.addProperty("inputActionsExecuted", inputActionsExecuted);
        root.addProperty("screenshotWidth", screenshotWidth);
        root.addProperty("screenshotHeight", screenshotHeight);
        root.addProperty("screenshotDistinctPixels", screenshotDistinctPixels);
        root.add("visitedDimensions", visitedDimensions);
        root.add("creativeTabs", creativeTabs);
        if (creativeTabsAfterReload != null) {
            root.add("creativeTabsAfterReload", creativeTabsAfterReload);
        }
        if (datapackReloadSyncObj != null) {
            root.add("datapackReloadSync", datapackReloadSyncObj);
        }
        root.add("failures", failures);
        try {
            Files.createDirectories(receiptPath.getParent());
            Files.writeString(receiptPath, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to write client receipt: " + receiptPath, e);
        }
    }
}
