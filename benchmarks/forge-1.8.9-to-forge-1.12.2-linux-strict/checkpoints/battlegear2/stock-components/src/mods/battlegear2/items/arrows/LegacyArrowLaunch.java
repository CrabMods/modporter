package mods.battlegear2.items.arrows;

import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.projectile.EntityArrow;
import net.minecraft.util.math.MathHelper;

/** Original 1.8.9 shooter construction geometry with the actual 1.12.2 native arrow. */
public final class LegacyArrowLaunch {
    private LegacyArrowLaunch() {}

    public static EntityArrow prepare(EntityArrow arrow,EntityLivingBase shooter,float charge) {
        float yaw=shooter.rotationYaw,pitch=shooter.rotationPitch;
        float y=yaw / 180.0F * (float)Math.PI, p=pitch / 180.0F * (float)Math.PI;
        arrow.setLocationAndAngles(shooter.posX - (double)(MathHelper.cos(y)*0.16F),
                shooter.posY + (double)shooter.getEyeHeight() - 0.10000000149011612D,
                shooter.posZ - (double)(MathHelper.sin(y)*0.16F), yaw, pitch);
        arrow.shoot((double)(-MathHelper.sin(y)*MathHelper.cos(p)),(double)-MathHelper.sin(p),
                (double)(MathHelper.cos(y)*MathHelper.cos(p)),charge*1.5F,1.0F);
        return arrow;
    }
}
