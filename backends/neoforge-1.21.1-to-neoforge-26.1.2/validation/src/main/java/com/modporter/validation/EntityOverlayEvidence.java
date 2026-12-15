package com.modporter.validation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/** Exercise the providers actually registered by the target. Optional overlay
 * APIs are linked only in the profiles that install them. */
final class EntityOverlayEvidence {
    private static final String ENTITY = "golems:golem";
    private static final String MATERIAL = "golems:coal";
    private record Subject(int id, UUID uuid) {}
    private volatile Subject subject;
    private final Map<String, Object> results = new LinkedHashMap<>();
    private final List<String> overlays = List.of(System.getProperty(
        "exactJarValidation.runtimeIntegrations", "").split(";")).stream()
        .filter(id -> id.equals("jade") || id.equals("theoneprobe")).distinct().toList();

    boolean required(String modId) {
        return !overlays.isEmpty() && "golems".equals(modId);
    }

    void prepare(Entity entity) {
        if (!ENTITY.equals(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString())) return;
        try {
            // A bare command summon has no material. Use an actual registered
            // variant so the mod has game data to display.
            entity.getClass().getMethod("setGolemId", Identifier.class).invoke(entity, Identifier.parse(MATERIAL));
            subject = new Subject(entity.getId(), entity.getUUID());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot create the coal golem overlay subject", failure);
        }
    }

    void inspect(Minecraft client) {
        Subject current = subject;
        if (current == null || results.size() == overlays.size() || client.level == null || client.player == null) return;
        Entity entity = client.level.getEntity(current.id());
        if (entity == null || !entity.isAlive() || !current.uuid().equals(entity.getUUID())) return;
        try {
            var material = (Optional<?>) entity.getClass().getMethod("getGolemId").invoke(entity);
            if (material.isEmpty() || !MATERIAL.equals(material.get().toString())) return;
            for (String overlay : overlays) {
                if (results.containsKey(overlay)) continue;
                var proof = overlay.equals("jade") ? jade(client, entity) : probe(client, entity);
                results.put(overlay, proof);
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Registered entity overlay failed for " + ENTITY, failure);
        }
    }

    Map<String, Object> result() {
        if (subject == null || !results.keySet().containsAll(overlays)) {
            throw new IllegalStateException("No client observation of the registered coal golem overlays " + overlays);
        }
        return Map.of("entity", ENTITY, "material", MATERIAL, "uuid", subject.uuid().toString(), "providers", Map.copyOf(results));
    }

    private static Object provider(List<?> providers, Class<?> contract, String getter, String id, Entity entity)
            throws ReflectiveOperationException {
        Object found = null;
        for (Object candidate : providers) {
            if (!id.equals(String.valueOf(contract.getMethod(getter).invoke(candidate)))) continue;
            if (found != null || !entity.getClass().getProtectionDomain().getCodeSource().getLocation().equals(
                    candidate.getClass().getProtectionDomain().getCodeSource().getLocation())) {
                throw new IllegalStateException("Duplicate or foreign overlay provider " + id);
            }
            found = candidate;
        }
        if (found == null) throw new IllegalStateException("Missing registered overlay provider " + id);
        return found;
    }

    private static Map<String, Object> jade(Minecraft client, Entity entity) throws ReflectiveOperationException {
        Class<?> jade = Class.forName("snownee.jade.Jade");
        Class<?> registration = Class.forName("snownee.jade.impl.WailaClientRegistration");
        Object registry = registration.getMethod("instance").invoke(null);
        Object lookup = registration.getField("entityComponentProviders").get(registry);
        var providers = (List<?>) Class.forName("snownee.jade.impl.lookup.HierarchyLookup")
            .getMethod("get", Class.class).invoke(lookup, entity.getClass());
        String uid = "golems:jade_entity_provider";
        Object component = provider(providers, Class.forName("snownee.jade.api.IJadeProvider"), "getUid", uid, entity);
        Class<?> builder = Class.forName("snownee.jade.impl.EntityAccessorImpl$Builder");
        Object instance = builder.getConstructor().newInstance();
        builder.getMethod("level", Level.class).invoke(instance, client.level);
        builder.getMethod("player", Player.class).invoke(instance, client.player);
        builder.getMethod("entity", Supplier.class).invoke(instance, (Supplier<Entity>) () -> entity);
        builder.getMethod("hit", Supplier.class).invoke(instance, (Supplier<EntityHitResult>) () -> new EntityHitResult(entity));
        Object accessor = builder.getMethod("build").invoke(instance);
        Object config = jade.getMethod("config").invoke(null);
        Object plugin = config.getClass().getMethod("plugin").invoke(config);
        Object tooltip = Class.forName("snownee.jade.impl.Tooltip").getConstructor().newInstance();
        Class.forName("snownee.jade.api.IComponentProvider").getMethod("appendTooltip",
            Class.forName("snownee.jade.api.ITooltip"), Class.forName("snownee.jade.api.Accessor"),
            Class.forName("snownee.jade.api.config.IPluginConfig")).invoke(component, tooltip, accessor, plugin);
        int rows = (int) tooltip.getClass().getMethod("size").invoke(tooltip);
        if (rows < 1) throw new IllegalStateException("Jade returned no golem description");
        return Map.of("uid", uid, "rows", rows);
    }

    private static Map<String, Object> probe(Minecraft client, Entity entity) throws ReflectiveOperationException {
        Object api = Class.forName("mcjty.theoneprobe.TheOneProbe").getField("theOneProbeImp").get(null);
        Class<?> providerType = Class.forName("mcjty.theoneprobe.api.IProbeInfoEntityProvider");
        var providers = (List<?>) api.getClass().getMethod("getEntityProviders").invoke(api);
        Object component = provider(providers, providerType, "getID", "golems", entity);
        Class<?> mode = Class.forName("mcjty.theoneprobe.api.ProbeMode");
        Class<?> info = Class.forName("mcjty.theoneprobe.api.IProbeInfo");
        Class<?> hit = Class.forName("mcjty.theoneprobe.api.IProbeHitEntityData");
        Object target = Class.forName("mcjty.theoneprobe.apiimpl.ProbeHitEntityData")
            .getConstructor(Vec3.class).newInstance(entity.position());
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String name : List.of("NORMAL", "EXTENDED")) {
            Object panel = api.getClass().getMethod("create").invoke(api);
            int before = ((List<?>) info.getMethod("getElements").invoke(panel)).size();
            providerType.getMethod("addProbeEntityInfo", mode, info, Player.class, Level.class, Entity.class, hit)
                .invoke(component, mode.getField(name).get(null), panel, client.player, client.level, entity, target);
            int added = ((List<?>) info.getMethod("getElements").invoke(panel)).size() - before;
            if (added < 1) throw new IllegalStateException("Empty The One Probe description in " + name);
            counts.put(name, added);
        }
        return Map.of("uid", "golems", "rows", counts);
    }
}
