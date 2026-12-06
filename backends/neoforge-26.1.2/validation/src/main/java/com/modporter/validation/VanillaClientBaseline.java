// SPDX-License-Identifier: Apache-2.0
package com.modporter.validation;

import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

@EventBusSubscriber(modid = ExactJarValidationMod.MOD_ID, value = Dist.CLIENT)
public final class VanillaClientBaseline {
    private static int ticks;
    private static int titleTicks;
    private static int readyTicks;
    private static int worldLoads;
    private static boolean opened;
    private static volatile boolean stopRequested;
    private static volatile boolean saved;
    private static boolean active() { return Boolean.getBoolean("exactJarValidation.clientBaseline"); }
    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (!active() || stopRequested) return;
        Minecraft client = Minecraft.getInstance();
        if (++ticks > 2400) throw new IllegalStateException("Client baseline timed out");
        if (!opened) {
            if (!(client.screen instanceof TitleScreen) || client.getOverlay() != null) { titleTicks = 0; return; }
            if (++titleTicks < 10) return;
            var mods = ModList.get().getMods().stream().map(mod -> mod.getModId()).collect(java.util.stream.Collectors.toSet());
            if (!mods.equals(Set.of("minecraft", "neoforge", ExactJarValidationMod.MOD_ID))) throw new IllegalStateException("Client baseline contains an unexpected mod: " + mods);
            opened = true;
            client.createWorldOpenFlows().openWorld("vanilla_client_baseline", () -> { throw new IllegalStateException("Baseline world was declined"); });
        } else if (client.level == null || client.player == null || client.screen != null) {
            ClientValidationHarness.advanceOwnedWorldPrompt(client);
            readyTicks = 0;
        } else if (++readyTicks >= 40) {
            stopRequested = true;
            client.stop();
        }
    }
    @SubscribeEvent public static void load(LevelEvent.Load event) {
        if (active() && event.getLevel() instanceof ClientLevel) worldLoads++;
    }
    @SubscribeEvent public static void save(LevelEvent.Save event) {
        if (active() && stopRequested && event.getLevel() instanceof ServerLevel level && level.dimension().equals(Level.OVERWORLD)) saved = true;
    }
    @SubscribeEvent public static void stopped(ServerStoppedEvent event) {
        if (!active() || !stopRequested) return;
        try {
            var mods = ModList.get().getMods().stream().map(mod -> mod.getModId()).sorted().toList();
            var receipt = new LinkedHashMap<String,Object>();
            receipt.put("scope", "SDK client baseline; target candidate absent");
            receipt.put("sessionId", System.getenv("MINECRAFT_MOD_TEST_SESSION_ID"));
            receipt.put("processId", ProcessHandle.current().pid());
            receipt.put("processStartCount", 1); receipt.put("worldLoadCount", worldLoads);
            receipt.put("loadedModIds", mods); receipt.put("targetModAbsent", !mods.contains("constructionwand"));
            receipt.put("controlledStop", stopRequested); receipt.put("overworldSavedAfterStop", saved);
            receipt.put("passed", worldLoads == 1 && saved && Set.copyOf(mods).equals(Set.of("minecraft", "neoforge", ExactJarValidationMod.MOD_ID)));
            Files.writeString(Path.of(System.getProperty("exactJarValidation.clientBaselineReceipt")), new GsonBuilder().setPrettyPrinting().create().toJson(receipt), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (Exception failure) { throw new IllegalStateException("Cannot seal client baseline receipt", failure); }
    }
}
