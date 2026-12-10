// SPDX-License-Identifier: Apache-2.0
package com.modporter.validation;

import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@EventBusSubscriber(modid = ExactJarValidationMod.MOD_ID)
public final class VanillaCommandBaseline {
    private static boolean started;
    private static boolean stopRequested;
    private static boolean saved;
    private static int worldLoads;
    private static int ticks;
    private static List<String> mods = List.of();
    private static boolean active() { return Boolean.getBoolean("exactJarValidation.commandBaseline"); }
    @SubscribeEvent public static void load(LevelEvent.Load event) {
        if (active() && event.getLevel() instanceof ServerLevel level && level.dimension().equals(Level.OVERWORLD)) worldLoads++;
    }
    @SubscribeEvent public static void start(ServerStartedEvent event) {
        if (!active()) return;
        mods = ModList.get().getMods().stream().map(mod -> mod.getModId()).sorted().toList();
        if (!Set.copyOf(mods).equals(Set.of("minecraft", "neoforge", ExactJarValidationMod.MOD_ID))) throw new IllegalStateException("Baseline contains an unexpected mod: " + mods);
        started = true;
        ExactJarValidationMod.LOGGER.info("[VanillaCommandBaseline] Only SDK and validation controller loaded: {}", mods);
    }
    @SubscribeEvent public static void tick(ServerTickEvent.Post event) {
        if (!active() || !started || stopRequested) return;
        if (++ticks >= 20) { stopRequested = true; event.getServer().halt(false); }
    }
    @SubscribeEvent public static void save(LevelEvent.Save event) {
        if (active() && stopRequested && event.getLevel() instanceof ServerLevel level && level.dimension().equals(Level.OVERWORLD)) saved = true;
    }
    @SubscribeEvent public static void stop(ServerStoppedEvent event) {
        if (!active()) return;
        try {
            Path runtime = Path.of(System.getProperty("modporter.runtimeDirectory"));
            boolean passed = started && stopRequested && saved && worldLoads == 1 && Files.isRegularFile(runtime.resolve("vanilla_baseline/level.dat"));
            var receipt = new LinkedHashMap<String,Object>();
            receipt.put("schemaVersion", 1);
            receipt.put("scope", "vanilla command-warning baseline; target candidate absent");
            receipt.put("sessionId", System.getenv("MINECRAFT_MOD_TEST_SESSION_ID"));
            receipt.put("processId", ProcessHandle.current().pid());
            receipt.put("processStartCount", 1);
            receipt.put("worldLoadCount", worldLoads);
            receipt.put("loadedModIds", mods);
            receipt.put("targetModAbsent", !mods.contains("constructionwand"));
            receipt.put("controlledStop", stopRequested);
            receipt.put("overworldSavedAfterStop", saved);
            receipt.put("ticks", ticks);
            receipt.put("passed", passed);
            Path path = Path.of(System.getProperty("exactJarValidation.commandBaselineReceipt"));
            Files.writeString(path, new GsonBuilder().setPrettyPrinting().create().toJson(receipt), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            if (!passed) throw new IllegalStateException("Baseline startup/save/stop was incomplete");
        } catch (Exception failure) { throw new IllegalStateException("Cannot seal baseline receipt", failure); }
    }
}
