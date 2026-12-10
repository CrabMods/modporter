package mods.battlegear2.api.core;

import net.minecraft.entity.player.EntityPlayer;

/**
 * Author's independent offhand swing track. Stock 1.12.2 swingArm(EnumHand)
 * shares a single swingingHand/progress, so it cannot replace this state.
 * The lengths are resolved by the eventual native hook using target potion state;
 * the renderer/network integration should not change the original timing.
 */
public final class NativeOffhandSwingState {
    private int phase;
    private boolean swinging;
    private float previous;
    private float current;

    public void swing(int nativeLength) {
        requireLength(nativeLength);
        if (!swinging || phase >= nativeLength / 2 || phase < 0) {
            phase = -1;
            swinging = true;
        }
    }

    /** Advance exactly once after vanilla main-hand update; caller owns special-action countdown. */
    public void tick(int nativeLength, int specialTicks) {
        requireLength(nativeLength);
        previous = current;
        if (swinging) {
            if (++phase >= nativeLength) {
                phase = 0;
                swinging = false;
            }
        } else {
            phase = 0;
        }
        current = (float)phase / nativeLength;
        if (specialTicks > 0) {
            phase = 0;
            swinging = false;
            current = 0;
        }
    }

    /** Original core patch suppresses both swings during the special-action charge. */
    public void suppressVanillaMainIfCharging(EntityPlayer player, int specialTicks) {
        if (specialTicks > 0) {
            player.isSwingInProgress = false;
            player.swingProgressInt = 0;
            player.swingProgress = 0;
        }
    }

    public float interpolate(float partialTicks) {
        float delta = current - previous;
        if (delta < 0) delta += 1F;
        return previous + delta * partialTicks;
    }

    private static void requireLength(int ticks) {
        if (ticks <= 0) throw new IllegalArgumentException("Positive swing duration required");
    }
}
