package com.modporter.runtime.forge1122.legacy.ai;
import com.modporter.runtime.forge1122.legacy.LegacyMeleeRuntimeAbi;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityCreature;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.ai.EntityAIBase;
import net.minecraft.pathfinding.Path;
import net.minecraft.util.math.BlockPos;

public class LegacyMeleeAttackGoal extends EntityAIBase {
    protected final EntityCreature attacker;
    private final double speed;
    private final boolean longMemory;
    private Class<? extends Entity> targetClass;
    private Path path;
    private int attackCooldown;
    private int pathDelay;
    private double lastX, lastY, lastZ;

    public LegacyMeleeAttackGoal(String abi, EntityCreature attacker, double speed, boolean longMemory) {
        LegacyMeleeRuntimeAbi.requireMeleeTask(abi);
        LegacyMeleeSwing.validateActor(attacker);
        this.attacker = attacker;
        this.speed = speed;
        this.longMemory = longMemory;
        setMutexBits(3);
    }

    public LegacyMeleeAttackGoal(String abi, EntityCreature attacker, Class<? extends Entity> targetClass,
                                 double speed, boolean longMemory) {
        this(abi, attacker, speed, longMemory);
        this.targetClass = targetClass;
    }

    @Override public boolean shouldExecute() {
        EntityLivingBase target = attacker.getAttackTarget();
        if (target == null || !target.isEntityAlive()) return false;
        if (targetClass != null && !targetClass.isAssignableFrom(target.getClass())) return false;
        path = attacker.getNavigator().getPathToEntityLiving(target);
        return path != null;
    }

    @Override public boolean shouldContinueExecuting() {
        EntityLivingBase target = attacker.getAttackTarget();
        if (target == null || !target.isEntityAlive()) return false;
        return longMemory ? attacker.isWithinHomeDistanceFromPosition(new BlockPos(target))
                          : !attacker.getNavigator().noPath();
    }

    @Override public void startExecuting() {
        attacker.getNavigator().setPath(path, speed);
        pathDelay = 0;
    }

    @Override public void resetTask() {
        attacker.getNavigator().clearPath();
    }

    @Override public void updateTask() {
        EntityLivingBase target = attacker.getAttackTarget();
        attacker.getLookHelper().setLookPositionWithEntity(target, 30.0F, 30.0F);
        double distanceSq = attacker.getDistanceSq(target.posX, target.getEntityBoundingBox().minY, target.posZ);
        double reachSq = getAttackReachSq(target);
        --pathDelay;

        if ((longMemory || attacker.getEntitySenses().canSee(target)) && pathDelay <= 0
                && ((lastX == 0.0D && lastY == 0.0D && lastZ == 0.0D)
                    || target.getDistanceSq(lastX, lastY, lastZ) >= 1.0D
                    || attacker.getRNG().nextFloat() < 0.05F)) {
            lastX = target.posX;
            lastY = target.getEntityBoundingBox().minY;
            lastZ = target.posZ;
            pathDelay = 4 + attacker.getRNG().nextInt(7);
            if (distanceSq > 1024.0D) pathDelay += 10;
            else if (distanceSq > 256.0D) pathDelay += 5;
            if (!attacker.getNavigator().tryMoveToEntityLiving(target, speed)) pathDelay += 15;
        }

        attackCooldown = Math.max(attackCooldown - 1, 0);
        if (distanceSq <= reachSq && attackCooldown <= 0) {
            attackCooldown = 20;
            LegacyMeleeSwing.afterLegacyGoalChecks(attacker);
            attacker.attackEntityAsMob(target);
        }
    }

    protected double getAttackReachSq(EntityLivingBase target) {
        return (attacker.width * 2.0F) * (attacker.width * 2.0F) + target.width;
    }
}
