package com.modporter.runtime.forge1122.ieep;

import java.util.HashMap;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.FMLLog;

/**
 * The transformed Entity owns the only reference to its private property table.
 * Its instance bridges and lifecycle sites load the field themselves. Nothing
 * here recovers, looks up, or stores a table by entity key.
 */
@SuppressWarnings("deprecation")
public final class LegacyEntityProperties {
    private LegacyEntityProperties() {}

    public interface IExtendedEntityProperties {
        void init(Entity entity, World world);
        void saveNBTData(NBTTagCompound root);
        void loadNBTData(NBTTagCompound root);
    }

    public static String register(HashMap<String, IExtendedEntityProperties> table,
                                  String key, IExtendedEntityProperties callback) {
        if (key == null) {
            FMLLog.warning("Someone is attempting to register extended properties using a null identifier.  " +
                    "This is not allowed.  Aborting.  This may have caused instability.");
            return "";
        }
        if (callback == null) {
            FMLLog.warning("Someone is attempting to register null extended properties.  " +
                    "This is not allowed.  Aborting.  This may have caused instability.");
            return "";
        }
        String actual = key;
        int suffix = 1;
        while (table.containsKey(actual)) actual = String.format("%s%d", key, suffix++);
        if (actual != key) {
            FMLLog.info("An attempt was made to register exended properties using an existing key.  " +
                    "The duplicate identifier (%s) has been remapped to %s.", key, actual);
        }
        table.put(actual, callback);
        return actual;
    }

    public static IExtendedEntityProperties find(HashMap<String, IExtendedEntityProperties> table, String key) {
        return table.get(key);
    }

    public static void init(HashMap<String, IExtendedEntityProperties> table, Entity entity, World world) {
        for (IExtendedEntityProperties callback : table.values()) callback.init(entity, world);
    }

    public static void save(HashMap<String, IExtendedEntityProperties> table, NBTTagCompound root) {
        for (String key : table.keySet()) {
            try {
                table.get(key).saveNBTData(root);
            } catch (Throwable failure) {
                FMLLog.severe("Failed to save extended properties for %s.  This is a mod issue.", key);
                failure.printStackTrace();
            }
        }
    }

    public static void read(HashMap<String, IExtendedEntityProperties> table, NBTTagCompound root) {
        for (String key : table.keySet()) {
            try {
                table.get(key).loadNBTData(root);
            } catch (Throwable failure) {
                FMLLog.severe("Failed to load extended properties for %s.  This is a mod issue.", key);
                failure.printStackTrace();
            }
        }
    }
}
