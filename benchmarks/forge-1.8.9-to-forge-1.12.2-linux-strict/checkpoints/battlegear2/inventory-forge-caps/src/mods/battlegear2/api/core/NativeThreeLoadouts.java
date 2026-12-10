package mods.battlegear2.api.core;

import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.EnumHand;
import java.util.Objects;

/**
 * Author's three battle pairs projected into the actual 1.12.2 held slots.
 * Inactive pairs are held here, active pairs solely by vanilla inventory.
 * Caller must run on the owning player's thread. Persistence, network requests,
 * container actions, cloning and death are separate and not installed by this class.
 */
public final class NativeThreeLoadouts {
    private final InventoryPlayer inv;
    private final ItemStack[] held = new ItemStack[NativeLegacyBattleInventory.PAIRS*2];
    private int active = -1;
    private int parkedHotbar = -1;
    private ItemStack parkedMain = ItemStack.EMPTY;
    private ItemStack parkedOff = ItemStack.EMPTY;

    public NativeThreeLoadouts(InventoryPlayer inventory) {
        inv = Objects.requireNonNull(inventory, "inventory");
        if (inv.offHandInventory.size() != 1)
            throw new IllegalArgumentException("Expected stock 1.12.2 one physical offhand");
        java.util.Arrays.fill(held, ItemStack.EMPTY);
    }

    public int activePair() { return active; }
    public int projectionSlot() { return parkedHotbar; }

    /**
     * Transfers ownership of an already removed stack to an inactive pair and
     * returns the old owned stack. Passing a copy/user-provided stack is the
     * caller's responsibility, not a reason to duplicate an inventory slot here.
     */
    public ItemStack exchangeInactive(int pair, EnumHand hand, ItemStack detached) {
        final int offset = NativeLegacyBattleInventory.slot(pair, hand);
        Objects.requireNonNull(detached, "native empty stack sentinel required");
        if (pair == active) throw new IllegalStateException("Use the physical hands for the active battle pair");
        ItemStack before = held[offset];
        held[offset] = detached;
        return before;
    }

    public void activate(int pair) {
        final int main = NativeLegacyBattleInventory.slot(pair, EnumHand.MAIN_HAND);
        final int off = NativeLegacyBattleInventory.slot(pair, EnumHand.OFF_HAND);
        final int hotbar = safeHotbar();
        if (active == pair && parkedHotbar == hotbar) return;
        detach();
        final ItemStack useMain = held[main];
        final ItemStack useOff = held[off];
        parkedMain = inv.mainInventory.set(hotbar, useMain);
        parkedOff = inv.offHandInventory.set(0, useOff);
        held[main] = ItemStack.EMPTY;
        held[off] = ItemStack.EMPTY;
        parkedHotbar = hotbar;
        active = pair;
        inv.markDirty();
    }

    /** Reproject the same pair after vanilla changes its legal hotbar selection. */
    public void afterVanillaHeldSlotChanged() {
        if (active >= 0) activate(active);
    }

    /** Moving a dropped/mutated stack back into the battle pair uses the actual physical slot at detach time. */
    public void deactivate() { detach(); }

    private void detach() {
        if (active < 0) return;
        final int main = NativeLegacyBattleInventory.slot(active, EnumHand.MAIN_HAND);
        final int off = NativeLegacyBattleInventory.slot(active, EnumHand.OFF_HAND);
        held[main] = inv.mainInventory.set(parkedHotbar, parkedMain);
        held[off] = inv.offHandInventory.set(0, parkedOff);
        parkedMain = ItemStack.EMPTY;
        parkedOff = ItemStack.EMPTY;
        parkedHotbar = -1;
        active = -1;
        inv.markDirty();
    }

    /**
     * Write coherent ordinary and battle images without altering live hand ownership.
     * Invoke only with this owner on its own thread and write both together later.
     * The target vanilla NBT slot 150 belongs to native offhand, not a legacy pair.
     */
    public NBTTagCompound captureSaveImage() { return captureSaveImage(inv.writeToNBT(new NBTTagList())); }

    public NBTTagCompound captureSaveImage(NBTTagList vanilla) {
        NBTTagCompound out = new NBTTagCompound();
        if (active >= 0) {
            NBTTagList corrected = new NBTTagList();
            for (int i = 0; i < vanilla.tagCount(); i++) {
                NBTTagCompound rec = vanilla.getCompoundTagAt(i);
                int slot = Byte.toUnsignedInt(rec.getByte("Slot"));
                if (slot != parkedHotbar && slot != 150) corrected.appendTag(rec.copy());
            }
            addStack(corrected, parkedHotbar, parkedMain);
            addStack(corrected, 150, parkedOff);
            vanilla = corrected;
        }
        out.setTag("Inventory", vanilla);
        NBTTagCompound battle = new NBTTagCompound();
        battle.setInteger("Version", 1);
        NBTTagList equipped = new NBTTagList();
        for (EnumHand hand : EnumHand.values()) {
            for (int pair = 0; pair < NativeLegacyBattleInventory.PAIRS; pair++) {
                int slot = NativeLegacyBattleInventory.slot(pair, hand);
                ItemStack stack = pair != active ? held[slot]
                        : hand == EnumHand.MAIN_HAND ? inv.mainInventory.get(parkedHotbar)
                        : inv.offHandInventory.get(0);
                addStack(equipped, slot, stack);
            }
        }
        battle.setTag("Pairs", equipped);
        out.setTag("Battlegear", battle);
        return out;
    }

    /**
     * Loads only the new, versioned battle record. Never pass vanilla Inventory
     * (whose native offhand slot would collide with 1.8.9) to a legacy decoder.
     * Restore vanilla separately through its real 1.12.2 reader and start inactive.
     */
    public void readInactiveBattleImage(NBTTagCompound battle) {
        if (active >= 0) throw new IllegalStateException("Cannot replace active battle owner");
        if (!battle.hasKey("Version", 3) || battle.getInteger("Version") != 1
                || !battle.hasKey("Pairs", 9))
            throw new IllegalArgumentException("Unrecognized battle image");
        NBTTagList all = (NBTTagList) battle.getTag("Pairs");
        if (all.tagCount() > held.length || (all.tagCount() > 0 && all.getTagType() != 10))
            throw new IllegalArgumentException("Invalid battle record list");
        ItemStack[] decoded = new ItemStack[held.length];
        java.util.Arrays.fill(decoded, ItemStack.EMPTY);
        for (int i = 0; i < all.tagCount(); ++i) {
            NBTTagCompound record = all.getCompoundTagAt(i);
            int slot = Byte.toUnsignedInt(record.getByte("Slot"));
            if (!record.hasKey("Slot", 1) || slot >= decoded.length || !decoded[slot].isEmpty())
                throw new IllegalArgumentException("Invalid or duplicate battle coordinate");
            ItemStack value = new ItemStack(record);
            if (value.isEmpty()) throw new IllegalArgumentException("Unresolved authored battle item; preserve the save");
            decoded[slot] = value;
        }
        System.arraycopy(decoded, 0, held, 0, decoded.length);
    }

    /** Reads one owned mutable stack; the active pair has no duplicate parked copy. */
    public ItemStack nativeStack(int pair,EnumHand hand) {
        final int slot=NativeLegacyBattleInventory.slot(pair,hand);
        if (pair!=active)return held[slot];
        return hand==EnumHand.MAIN_HAND?inv.mainInventory.get(parkedHotbar):inv.offHandInventory.get(0);
    }

    public ItemStack replaceNativeStack(int pair,EnumHand hand,ItemStack value) {
        if (pair!=active)return exchangeInactive(pair,hand,value);
        return hand==EnumHand.MAIN_HAND?inv.mainInventory.set(parkedHotbar,value):inv.offHandInventory.set(0,value);
    }

    public ItemStack ordinaryMainAt(int slot) {
        return active>=0 && slot==parkedHotbar?parkedMain:inv.mainInventory.get(slot);
    }

    public ItemStack ordinaryOffhand() {
        return active>=0?parkedOff:inv.offHandInventory.get(0);
    }

    private static void addStack(NBTTagList out, int writeSlot, ItemStack stack) {
        if (stack.isEmpty()) return;
        NBTTagCompound tag = new NBTTagCompound();
        tag.setByte("Slot", (byte) writeSlot);
        stack.writeToNBT(tag);
        out.appendTag(tag);
    }

    private int safeHotbar() {
        int slot = inv.currentItem;
        if (slot < 0 || slot >= InventoryPlayer.getHotbarSize() || slot >= inv.mainInventory.size())
            throw new IllegalStateException("Vanilla hotbar index out of bounds");
        return slot;
    }
}
