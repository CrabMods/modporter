package mods.battlegear2.api.core;

import mods.battlegear2.api.shield.IShield;
import net.minecraft.entity.Entity;
import net.minecraft.entity.IProjectile;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.util.DamageSource;
import java.util.function.DoubleSupplier;

/** Author shield hit gates on the actual 1.12 main/offhand and source API. No damage mutation here. */
public final class NativeShieldDecision {
    private NativeShieldDecision() { }

    public static boolean wouldBlock(EntityPlayer player, ItemStack physicalOffhand, DamageSource source) {
        if (physicalOffhand.isEmpty() || !(physicalOffhand.getItem() instanceof IShield)) return false;
        IShield shield = (IShield) physicalOffhand.getItem();
        if (!shield.canBlock(physicalOffhand, source)) return false;
        Entity owner = source.getTrueSource(); // author used getEntity(), not projectile location
        if (owner == null) return true;
        float yaw = yaw(owner.posX - player.posX, owner.posZ - player.posZ, player.rotationYaw, Math::random);
        return within(yaw, shield.getBlockAngle(physicalOffhand));
    }

    public static IProjectile projectileToCatch(DamageSource source) {
        Entity direct = source.getImmediateSource();
        return source.isProjectile() && direct instanceof IProjectile ? (IProjectile) direct : null;
    }

    public static int durabilityDamage(float incoming, float reduction) {
        return reduction < incoming ? Math.round(incoming - reduction) : 0;
    }

    public static boolean within(float yaw, float angle) { return yaw < angle && yaw > -angle; }

    public static float yaw(double dx, double dz, float playerYaw, DoubleSupplier random) {
        if (!Double.isFinite(dx) || !Double.isFinite(dz) || !Float.isFinite(playerYaw)) return Float.NaN;
        // Same original near-coincident jitter and angular calculations.
        while (dx * dx + dz * dz < 1.0E-4D) {
            dx = (random.getAsDouble() - random.getAsDouble()) * 0.01D;
            dz = (random.getAsDouble() - random.getAsDouble()) * 0.01D;
        }
        float yaw = (float)(Math.atan2(dz, dx) * 180.0D / Math.PI) - playerYaw;
        yaw -= 90.0F;
        // Bound abnormal angles without changing the original ordinary normalization.
        if (Math.abs(yaw) > 360.0F * 1024.0F) yaw %= 360.0F;
        while (yaw < -180.0F) yaw += 360.0F;
        while (yaw >= 180.0F) yaw -= 360.0F;
        return yaw;
    }
}
