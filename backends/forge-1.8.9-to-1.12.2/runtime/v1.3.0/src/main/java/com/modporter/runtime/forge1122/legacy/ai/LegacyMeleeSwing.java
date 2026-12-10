package com.modporter.runtime.forge1122.legacy.ai;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraft.entity.EntityCreature;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.init.MobEffects;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.server.SPacketAnimation;
import net.minecraft.util.EnumHand;
import net.minecraft.world.WorldServer;
import net.minecraftforge.registries.IRegistryDelegate;

final class LegacyMeleeSwing {
    private static final Field STACK_DELEGATE = stackDelegate();
    private static final Field RAW_STACK_COUNT = rawStackCount();
    private static final ClassValue<Boolean> DISPATCH_VERIFIED = new ClassValue<Boolean>() {
        @Override protected Boolean computeValue(Class<?> actor) {
            verifySlot(actor, EntityLivingBase.class, "swingArm", "func_184609_a", EnumHand.class);
            verifySlot(actor, EntityLivingBase.class, "getHeldItem", "func_184586_b", EnumHand.class);
            verifySlot(actor, EntityLivingBase.class, "getHeldItemMainhand", "func_184614_ca");
            verifySlot(actor, EntityLiving.class, "getItemStackFromSlot", "func_184582_a", EntityEquipmentSlot.class);
            return Boolean.TRUE;
        }
    };

    static void validateActor(EntityCreature actor) {
        DISPATCH_VERIFIED.get(actor.getClass());
    }

    private static void verifySlot(Class<?> actor, Class<?> declaredBy, String named, String srg, Class<?>... args) {
        try {
            Method inherited;
            try { inherited = actor.getMethod(srg, args); }
            catch (NoSuchMethodException unmapped) { inherited = actor.getMethod(named, args); }
            if (inherited.getDeclaringClass() != declaredBy)
                throw new LinkageError("MODPORTER_MELEE_DOMAIN_HOLD: unverified override " + actor.getName() + "." + named);
        } catch (ReflectiveOperationException | SecurityException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: missing native melee dispatch " + named, failure);
        }
    }

    private static Field rawStackCount() {
        try {
            Field f;
            try { f = ItemStack.class.getDeclaredField("field_77994_a"); }
            catch (NoSuchFieldException unmapped) { f = ItemStack.class.getDeclaredField("stackSize"); }
            if (f.getType() != Integer.TYPE)
                throw new LinkageError("MODPORTER_ABI_MISMATCH: legacy held stack raw count layout");
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | SecurityException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: missing raw held stack count", failure);
        }
    }

    private static void requireRepresentableCount(ItemStack held) {
        try {
            if (RAW_STACK_COUNT.getInt(held) < 0)
                throw new LinkageError("MODPORTER_MELEE_DOMAIN_HOLD: negative legacy held count requires raw typed callback adaptation");
        } catch (IllegalAccessException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: inaccessible raw held stack count", failure);
        }
    }
    private static Field stackDelegate() {
        try {
            Field f = ItemStack.class.getDeclaredField("delegate"); // Forge-added name, not MCP.
            if (!IRegistryDelegate.class.equals(f.getType()))
                throw new LinkageError("MODPORTER_ABI_MISMATCH: ItemStack Forge delegate layout");
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | SecurityException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: missing ItemStack Forge registry delegate", failure);
        }
    }

    private static Item underlyingItem(ItemStack stack) {
        try {
            IRegistryDelegate<?> delegate = (IRegistryDelegate<?>) STACK_DELEGATE.get(stack);
            if (delegate == null) return null;
            return (Item) delegate.get();
        } catch (IllegalAccessException | ClassCastException failure) {
            throw new LinkageError("MODPORTER_ABI_MISMATCH: incompatible ItemStack Forge registry delegate", failure);
        }
    }

    // Only after native dispatch ownership and representable held state have been verified.
    static void afterLegacyGoalChecks(EntityCreature actor) {
        ItemStack held = actor.getHeldItemMainhand();
        if (held == ItemStack.EMPTY) return;
        if (!held.isEmpty()) {
            actor.swingArm(EnumHand.MAIN_HAND);
            return;
        }
        requireRepresentableCount(held);
        Item item = underlyingItem(held);
        if (item != null && item.onEntitySwing(actor, held)) return;
        // The hook may now have made held nonempty or changed the held item.
        // Never dispatch through swingArm here: it rereads held and would invoke another hook.
        if (!actor.isSwingInProgress || actor.swingProgressInt >= animationLength(actor) / 2
                                    || actor.swingProgressInt < 0) {
            actor.swingProgressInt = -1;
            actor.isSwingInProgress = true;
            actor.swingingHand = EnumHand.MAIN_HAND;
            if (actor.world instanceof WorldServer) {
                WorldServer world = (WorldServer) actor.world;
                world.getEntityTracker().sendToTracking(actor, new SPacketAnimation(actor, 0));
            }
        }
    }

    private static int animationLength(EntityCreature e) {
        if (e.isPotionActive(MobEffects.HASTE))
            return 6 - (1 + e.getActivePotionEffect(MobEffects.HASTE).getAmplifier());
        if (e.isPotionActive(MobEffects.MINING_FATIGUE))
            return 6 + (1 + e.getActivePotionEffect(MobEffects.MINING_FATIGUE).getAmplifier()) * 2;
        return 6;
    }
}
