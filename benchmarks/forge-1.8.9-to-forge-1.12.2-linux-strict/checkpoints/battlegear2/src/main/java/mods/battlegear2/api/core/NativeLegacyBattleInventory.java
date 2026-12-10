package mods.battlegear2.api.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.EnumHand;

/**
 * Decode only the author-owned six legacy battle slot coordinates.
 * Does not modify the player inventory or interpret unknown addon slots.
 */
public final class NativeLegacyBattleInventory {
    public static final int PAIRS = 3;
    public static final int LEGACY_OFFSET = 150;

    private NativeLegacyBattleInventory() { }

    public static int slot(int loadout, EnumHand hand) {
        if (loadout < 0 || loadout >= PAIRS || hand == null)
            throw new IllegalArgumentException("Invalid battle loadout or hand");
        return loadout + (hand == EnumHand.OFF_HAND ? PAIRS : 0);
    }

    public static Readback split(NBTTagList inventory) {
        NBTTagCompound[] slots = new NBTTagCompound[PAIRS * 2];
        List<NBTTagCompound> nonBattle = new ArrayList<>();
        for (int i = 0; i < inventory.tagCount(); ++i) {
            NBTTagCompound record = inventory.getCompoundTagAt(i);
            if (!record.hasKey("Slot", 1)) {
                nonBattle.add(record.copy());
                continue;
            }
            final int old = Byte.toUnsignedInt(record.getByte("Slot"));
            if (old < LEGACY_OFFSET || old >= LEGACY_OFFSET + PAIRS * 2) {
                nonBattle.add(record.copy());
                continue;
            }
            int slot = old - LEGACY_OFFSET;
            if (slots[slot] != null)
                throw new IllegalArgumentException("Conflicting legacy Battlegear Slot " + old + "; inventory left unchanged");
            slots[slot] = record.copy();
        }
        return new Readback(slots, nonBattle);
    }

    public static final class Readback {
        private final NBTTagCompound[] slots;
        private final List<NBTTagCompound> other;
        private Readback(NBTTagCompound[] slots, List<NBTTagCompound> other) {
            this.slots = slots;
            this.other = Collections.unmodifiableList(other);
        }
        /** Return a lossless copy; old item names are not automatically assumed resolvable. */
        public NBTTagCompound record(int loadout, EnumHand hand) {
            NBTTagCompound value = slots[slot(loadout, hand)];
            return value == null ? null : value.copy();
        }
        /** Includes native slots, unknown addon slots, and malformed coordinate records. */
        public NBTTagList untouched() {
            NBTTagList out = new NBTTagList();
            for (NBTTagCompound rec : other) out.appendTag(rec.copy());
            return out;
        }
    }
}
