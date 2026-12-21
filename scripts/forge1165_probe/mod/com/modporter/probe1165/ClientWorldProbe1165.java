package com.modporter.probe1165;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.GameSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.MainMenuScreen;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.model.IBakedModel;
import net.minecraft.client.renderer.texture.NativeImage;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityClassification;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.item.ItemEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.Hand;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockRayTraceResult;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.util.Direction;
import net.minecraft.util.registry.DynamicRegistries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.GameRules;
import net.minecraft.world.GameType;
import net.minecraft.world.World;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.gen.settings.DimensionGeneratorSettings;
import net.minecraft.world.server.ServerWorld;
import net.minecraft.util.datafix.codec.DatapackCodec;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Single-session hidden client verifier: creates/loads one local world from MainMenuScreen,
 * checks models & entity renderers, dispatches all 6 player inputs + bound block placement,
 * captures one FBO PNG screenshot, writes receipt JSON, and cleanly shuts down.
 */
public final class ClientWorldProbe1165 {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static ClientWorldProbe1165 instance;

    private final String targetModId;
    private final Path receiptPath;
    private final Path screenshotPath;
    private boolean launchTriggered;
    private int worldTicks;
    private boolean inspectedModelsAndWorld;
    private boolean inputsDispatched;
    private boolean screenshotTaken;
    private boolean shuttingDown;

    private final List<String> missingBlockModels = new ArrayList<>();
    private final List<String> missingItemModels = new ArrayList<>();
    private final List<String> inputsExecuted = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();
    private final List<String> rendererTypes = new ArrayList<>();
    private boolean blockPlacedOk;

    private ClientWorldProbe1165() {
        this.targetModId = System.getProperty("modporter.probe.targetModId", "").trim();
        this.receiptPath = Paths.get(System.getProperty("modporter.probe.receipt", "client-probe.json"));
        this.screenshotPath = Paths.get(System.getProperty("modporter.probe.screenshot", "screenshots/probe-client.png"));
    }

    public static synchronized void install() {
        if (instance == null) {
            instance = new ClientWorldProbe1165();
            MinecraftForge.EVENT_BUS.register(instance);
        }
    }

    public static void onClientSetup() {
        ModporterProbe1165Mod.LOGGER.info("MODPORTER1165_CLIENT_SETUP");
    }

    @SubscribeEvent
    public void onGuiOpen(GuiOpenEvent event) {
        if (launchTriggered || shuttingDown) return;
        if (event.getGui() instanceof MainMenuScreen) {
            launchTriggered = true;
            Minecraft mc = Minecraft.getInstance();
            mc.enqueue(() -> {
                try {
                    DynamicRegistries.Impl registries = DynamicRegistries.func_239770_b_();
                    WorldSettings settings = new WorldSettings(
                        "modporter-1165-probe",
                        GameType.CREATIVE,
                        false,
                        Difficulty.NORMAL,
                        true,
                        new GameRules(),
                        DatapackCodec.VANILLA_CODEC
                    );
                    DimensionGeneratorSettings dimSettings = DimensionGeneratorSettings.func_242752_a(registries);
                    mc.createWorld("modporter-1165-probe", settings, registries, dimSettings);
                } catch (Throwable t) {
                    failures.add("Failed launching single-player world: " + t.getMessage());
                    finishAndShutdown(mc);
                }
            });
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || shuttingDown) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.world == null || mc.player == null) return;

        worldTicks++;
        if (!inspectedModelsAndWorld && worldTicks >= 5) {
            inspectedModelsAndWorld = true;
            inspectRegistriesModelsAndPlace(mc);
        } else if (!inputsDispatched && worldTicks >= 12) {
            inputsDispatched = true;
            dispatchSixInputs(mc);
        } else if (screenshotTaken && worldTicks >= 20) {
            finishAndShutdown(mc);
        } else if (worldTicks >= 120 && !shuttingDown) {
            failures.add("Timed out waiting for client FBO screenshot capture");
            finishAndShutdown(mc);
        }
    }

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        if (!inputsDispatched || screenshotTaken || shuttingDown) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.world == null || mc.player == null) return;
        screenshotTaken = true;
        try {
            Framebuffer fb = mc.getFramebuffer();
            NativeImage image = ScreenShotHelper.createScreenshot(fb.framebufferWidth, fb.framebufferHeight, fb);
            try {
                if (screenshotPath.getParent() != null) Files.createDirectories(screenshotPath.getParent());
                image.write(screenshotPath);
            } finally {
                image.close();
            }
        } catch (Throwable t) {
            failures.add("Screenshot capture failed: " + t.getMessage());
        }
    }

    private void inspectRegistriesModelsAndPlace(Minecraft mc) {
        if (!targetModId.isEmpty() && !ModList.get().isLoaded(targetModId)) {
            failures.add("Target mod not loaded in client ModList: " + targetModId);
        }

        IBakedModel missingModel = mc.getModelManager().getMissingModel();
        for (Block block : ForgeRegistries.BLOCKS.getValues()) {
            ResourceLocation id = block.getRegistryName();
            if (id == null || !targetModId.equals(id.getNamespace())) continue;
            IBakedModel baked = mc.getBlockRendererDispatcher().getModelForState(block.getDefaultState());
            if (baked == null || baked == missingModel) {
                missingBlockModels.add(id.toString());
            }
        }

        for (Item item : ForgeRegistries.ITEMS.getValues()) {
            ResourceLocation id = item.getRegistryName();
            if (id == null || !targetModId.equals(id.getNamespace())) continue;
            IBakedModel baked = mc.getItemRenderer().getItemModelWithOverrides(new ItemStack(item), mc.world, mc.player);
            if (baked == null || baked == missingModel) {
                missingItemModels.add(id.toString());
            }
        }

        // Verify bound right-click block placement & living entity renderers on integrated server
        IntegratedServer integrated = mc.getIntegratedServer();
        ServerWorld serverWorld = integrated != null ? integrated.getWorld(World.OVERWORLD) : null;

        BlockItem firstBlockItem = null;
        Item firstAnyItem = null;
        for (Item item : ForgeRegistries.ITEMS.getValues()) {
            ResourceLocation id = item.getRegistryName();
            if (id == null || !targetModId.equals(id.getNamespace())) continue;
            if (firstAnyItem == null) firstAnyItem = item;
            if (firstBlockItem == null && item instanceof BlockItem) firstBlockItem = (BlockItem) item;
        }

        BlockPos playerPos = mc.player.getPosition();
        BlockPos placePos = playerPos.offset(Direction.NORTH, 2).down();
        if (firstBlockItem != null && (mc.playerController == null || serverWorld == null)) {
            failures.add("No integrated world or controller for bound placement");
        } else if (firstBlockItem != null) {
            // A random spawn can put the clicked face under a hill or inside foliage.
            // Prepare only the support and one empty destination in this fresh probe world.
            BlockPos targetPos = placePos.up();
            net.minecraft.block.BlockState before = mc.world.getBlockState(targetPos);
            integrated.runImmediately(() -> {
                serverWorld.setBlockState(placePos, Blocks.STONE.getDefaultState(), 3);
                serverWorld.setBlockState(targetPos, Blocks.AIR.getDefaultState(), 3);
            });
            mc.world.setBlockState(placePos, Blocks.STONE.getDefaultState(), 3);
            mc.world.setBlockState(targetPos, Blocks.AIR.getDefaultState(), 3);
            if (!mc.world.isAirBlock(targetPos) || mc.world.getBlockState(placePos).getBlock() != Blocks.STONE) {
                failures.add("Cannot prepare bound placement at " + targetPos);
            }
            mc.player.setHeldItem(Hand.MAIN_HAND, new ItemStack(firstBlockItem));
            BlockRayTraceResult hit = new BlockRayTraceResult(
                new Vector3d(placePos.getX() + 0.5, placePos.getY() + 1.0, placePos.getZ() + 0.5),
                Direction.UP,
                placePos,
                false
            );
            net.minecraft.util.ActionResultType action = mc.playerController.func_217292_a(mc.player, mc.world, Hand.MAIN_HAND, hit);
            ModporterProbe1165Mod.LOGGER.info("MODPORTER1165_PLACEMENT item={} target={} before={} action={} observed={}",
                firstBlockItem.getRegistryName(), targetPos, before, action, mc.world.getBlockState(targetPos));
            blockPlacedOk = mc.world.getBlockState(targetPos).getBlock() == firstBlockItem.getBlock();
            if (!blockPlacedOk) {
                failures.add("Client bound placement failed for block item " + firstBlockItem.getRegistryName());
            }
        } else {
            blockPlacedOk = true; // No block items in mod
        }

        if (firstAnyItem != null && serverWorld != null) {
            Item itemToDrop = firstAnyItem;
            java.util.concurrent.atomic.AtomicReference<ItemEntity> placed = new java.util.concurrent.atomic.AtomicReference<>();
            integrated.runImmediately(() -> {
                ItemEntity drop = new ItemEntity(serverWorld, playerPos.getX() + 1.5, playerPos.getY() + 0.5,
                    playerPos.getZ() - 1.5, new ItemStack(itemToDrop));
                serverWorld.addEntity(drop);
                placed.set(drop);
            });
            EntityRenderer<?> dropRenderer = mc.getRenderManager().getRenderer(placed.get());
            if (dropRenderer == null) {
                failures.add("Missing ItemEntity renderer");
            }
        }

        for (EntityType<?> et : ForgeRegistries.ENTITIES.getValues()) {
            ResourceLocation id = et.getRegistryName();
            if (id == null || !targetModId.equals(id.getNamespace())) continue;
            if (et.getClassification() == EntityClassification.MISC) continue;
            Entity clientEnt = et.create(mc.world);
            if (clientEnt != null) {
                EntityRenderer<?> renderer = mc.getRenderManager().getRenderer(clientEnt);
                if (renderer == null) {
                    failures.add("Missing client EntityRenderer for " + id);
                } else {
                    rendererTypes.add(id + "->" + renderer.getClass().getName());
                }
            }
            if (serverWorld != null) {
                // ServerChunkProvider iterates the live entity map while computing mob density.
                // Never mutate it from the render thread.
                integrated.runImmediately(() -> {
                    Entity serverEnt = et.create(serverWorld);
                    if (serverEnt != null) {
                        serverEnt.setPosition(playerPos.getX() - 1.5, playerPos.getY(), playerPos.getZ() - 2.5);
                        serverWorld.addEntity(serverEnt);
                    }
                });
            }
        }
    }

    private void dispatchSixInputs(Minecraft mc) {
        GameSettings gs = mc.gameSettings;
        List<Map.Entry<String, KeyBinding>> bindings = Arrays.asList(
            new java.util.AbstractMap.SimpleEntry<>("forward", gs.keyBindForward),
            new java.util.AbstractMap.SimpleEntry<>("jump", gs.keyBindJump),
            new java.util.AbstractMap.SimpleEntry<>("sneak", gs.keyBindSneak),
            new java.util.AbstractMap.SimpleEntry<>("inventory", gs.keyBindInventory),
            new java.util.AbstractMap.SimpleEntry<>("attack", gs.keyBindAttack),
            new java.util.AbstractMap.SimpleEntry<>("use", gs.keyBindUseItem)
        );
        for (Map.Entry<String, KeyBinding> entry : bindings) {
            KeyBinding kb = entry.getValue();
            KeyBinding.setKeyBindState(kb.getKey(), true);
            KeyBinding.onTick(kb.getKey());
            KeyBinding.setKeyBindState(kb.getKey(), false);
            inputsExecuted.add(entry.getKey());
            if ("inventory".equals(entry.getKey()) && mc.currentScreen != null) {
                mc.displayGuiScreen(null);
            }
        }
    }

    private void finishAndShutdown(Minecraft mc) {
        shuttingDown = true;
        if (!missingBlockModels.isEmpty()) {
            failures.add("Missing baked block models: " + missingBlockModels);
        }
        if (!missingItemModels.isEmpty()) {
            failures.add("Missing baked item models: " + missingItemModels);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("role", "client");
        out.put("targetModId", targetModId);
        out.put("loaded", targetModId.isEmpty() || ModList.get().isLoaded(targetModId));
        out.put("worldTicks", worldTicks);
        out.put("blockPlacedOk", blockPlacedOk);
        out.put("missingBlockModels", missingBlockModels);
        out.put("missingItemModels", missingItemModels);
        out.put("rendererTypes", rendererTypes);
        out.put("inputsDispatched", inputsExecuted);
        out.put("screenshotTaken", screenshotTaken);
        out.put("screenshotPath", screenshotPath.toAbsolutePath().toString());
        out.put("failures", failures);
        out.put("passed", failures.isEmpty() && screenshotTaken && inputsExecuted.size() == 6);

        try {
            if (receiptPath.getParent() != null) Files.createDirectories(receiptPath.getParent());
            Files.write(receiptPath, GSON.toJson(out).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            ModporterProbe1165Mod.LOGGER.error("Failed writing client probe receipt", t);
        }
        ModporterProbe1165Mod.LOGGER.info("MODPORTER1165_CLIENT_DONE passed={} failures={}",
            failures.isEmpty() && screenshotTaken, failures.size());
        mc.shutdown();
    }
}
