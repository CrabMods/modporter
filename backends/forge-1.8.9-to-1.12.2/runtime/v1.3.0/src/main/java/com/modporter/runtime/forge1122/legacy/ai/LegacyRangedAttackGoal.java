package com.modporter.runtime.forge1122.legacy.ai;

import com.modporter.runtime.forge1122.legacy.LegacyRuntimeAbi;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.ai.EntityAIBase;
import net.minecraft.util.math.MathHelper;

/** Legacy ranged scheduling using the destination world's real navigation and senses. */
public final class LegacyRangedAttackGoal extends EntityAIBase {
    private final EntityLiving actor;
    private final LegacyRangedAttackMob attack;
    private final double navigationSpeed;
    private final int intervalMin;
    private final int intervalMax;
    private final float radius, radiusSquared;
    private EntityLivingBase target; private int visibleRun;
    private int countdown = -1;

    public LegacyRangedAttackGoal(String abi, LegacyRangedAttackMob actor, double navigationSpeed, int interval, float radius) {
        this(abi, actor, navigationSpeed, interval, interval, radius);
    }

    public LegacyRangedAttackGoal(String abi, LegacyRangedAttackMob actor, double navigationSpeed, int intervalMin, int intervalMax, float radius) {
        LegacyRuntimeAbi.requireLegacyRangedTask(abi);
        if (!(actor instanceof EntityLivingBase)) {
            throw new IllegalArgumentException("ArrowAttackGoal requires Mob implements RangedAttackMob");
        }
        this.actor = (EntityLiving) actor;
        this.attack = actor;
        this.navigationSpeed = navigationSpeed;
        this.intervalMin = intervalMin;
        this.intervalMax = intervalMax;
        this.radius = radius;
        this.radiusSquared = radius * radius;
        this.setMutexBits(3);
    }

    @Override public boolean shouldExecute() {
        EntityLivingBase candidate = actor.getAttackTarget();
        if (candidate == null) return false;
        target = candidate;
        return true;
    }

    @Override public boolean shouldContinueExecuting() {
        return shouldExecute() || !actor.getNavigator().noPath();
    }

    @Override public void resetTask() {
        target = null;
        visibleRun = 0;
        countdown = -1;
    }

    @Override public void updateTask() {
        double distance = actor.getDistanceSq(target.posX, target.getEntityBoundingBox().minY, target.posZ);
        boolean visible = actor.getEntitySenses().canSee(target);
        visibleRun = visible ? visibleRun + 1 : 0;
        if (distance > radiusSquared || visibleRun < 20) {
            actor.getNavigator().tryMoveToEntityLiving(target, navigationSpeed);
        } else {
            actor.getNavigator().clearPath();
        }
        actor.getLookHelper().setLookPositionWithEntity(target, 30.0F, 30.0F);

        int remaining = --countdown;
        if (remaining == 0) {
            if (distance > radiusSquared || !visible) return;
            float scale = MathHelper.sqrt(distance) / radius;
            attack.attackEntityWithRangedAttack(target, MathHelper.clamp(scale, 0.1F, 1.0F));
            countdown = scaledDelay(scale);
        } else if (remaining < 0) {
            countdown = scaledDelay(MathHelper.sqrt(distance) / radius);
        }
    }

    private int scaledDelay(float scale) {
        return MathHelper.floor(scale * (intervalMax - intervalMin) + intervalMin);
    }
}
