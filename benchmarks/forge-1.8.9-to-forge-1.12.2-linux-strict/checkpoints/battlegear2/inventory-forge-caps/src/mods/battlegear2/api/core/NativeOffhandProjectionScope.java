package mods.battlegear2.api.core;

import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.Multimap;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.entity.ai.attributes.AbstractAttributeMap;
import net.minecraft.entity.ai.attributes.AttributeModifier;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.ItemStack;

/**
 * Benchmark-only scoped projection for old offhand attacks authored against a
 * hotswapped main hand. Must be entered on the authoritative server player thread,
 * outside inventory resync; it is not a replacement for native right-click handling.
 */
public final class NativeOffhandProjectionScope {
    private static final ThreadLocal<EntityPlayer> ATTACKER = new ThreadLocal<>();
    private NativeOffhandProjectionScope() { }

    public static boolean isProjected(EntityPlayer p) {
        return ATTACKER.get() == p;
    }

    public static <V> V apply(EntityPlayer p, Supplier<V> attack) {
        Objects.requireNonNull(p,"player");
        Objects.requireNonNull(attack,"attack");
        if (p.world.isRemote || ATTACKER.get()!=null)
            throw new IllegalStateException("Offhand projection must be an isolated authoritative server operation");
        final int protectedHotbar=p.inventory.currentItem;
        if (protectedHotbar < 0 || protectedHotbar >= net.minecraft.entity.player.InventoryPlayer.getHotbarSize()
                || protectedHotbar >= p.inventory.mainInventory.size() || p.inventory.offHandInventory.size()!=1)
            throw new IllegalStateException("Expected native hotbar and offhand coordinates");
        final ItemStack main=p.inventory.mainInventory.get(protectedHotbar),off=p.inventory.offHandInventory.get(0);
        if (off.isEmpty()) throw new IllegalArgumentException("No native offhand weapon");
        if (main == off && !main.isEmpty()) throw new IllegalStateException("Two hands must not share mutable stacks");
        final AbstractAttributeMap attrs=p.getAttributeMap();
        final Multimap<String, AttributeModifier> originalMain=modifiers(main,EntityEquipmentSlot.MAINHAND);
        final Multimap<String, AttributeModifier> originalOff=modifiers(off,EntityEquipmentSlot.OFFHAND);
        final Multimap<String, AttributeModifier> projected = modifiers(off, EntityEquipmentSlot.MAINHAND);
        ATTACKER.set(p);
        try {
            attrs.removeAttributeModifiers(originalMain);
            attrs.removeAttributeModifiers(originalOff);
            p.inventory.mainInventory.set(protectedHotbar,off);
            p.inventory.offHandInventory.set(0,main);
            try {
                attrs.applyAttributeModifiers(projected);
                return attack.get();
            } finally {
                // A callback can consume the projected stack. Keep that actual
                // result even on failure, and never resurrect the earlier copy.
                final ItemStack actualOff=p.inventory.mainInventory.get(protectedHotbar);
                final ItemStack actualMain=p.inventory.offHandInventory.get(0);
                p.inventory.mainInventory.set(protectedHotbar,actualMain);
                p.inventory.offHandInventory.set(0,actualOff);
                p.inventory.currentItem=protectedHotbar;
                p.inventory.markDirty();
                attrs.removeAttributeModifiers(projected);
            }
        } finally {
            // Normal vanilla equipment sync owns the subsequent modifier diff.
            // Restore its pre-projection image without leaking temporary modifiers.
            try {
                attrs.applyAttributeModifiers(originalMain);
                attrs.applyAttributeModifiers(originalOff);
            } finally {
                ATTACKER.remove();
            }
        }
    }

    private static Multimap<String, AttributeModifier> modifiers(ItemStack item, EntityEquipmentSlot slot) {
        return item.isEmpty()?ImmutableMultimap.of():ImmutableMultimap.copyOf(item.getAttributeModifiers(slot));
    }
}
