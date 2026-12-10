package mods.battlegear2.api.core;

import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.ItemStack;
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

    private int safeHotbar() {
        int slot = inv.currentItem;
        if (slot < 0 || slot >= InventoryPlayer.getHotbarSize() || slot >= inv.mainInventory.size())
            throw new IllegalStateException("Vanilla hotbar index out of bounds");
        return slot;
    }
}
