package com.modporter.runtime.forge1122.legacy.ai;

import net.minecraft.entity.EntityLivingBase;

public interface LegacyRangedAttackMob {
    void attackEntityWithRangedAttack(EntityLivingBase target, float distanceFactor);
}
