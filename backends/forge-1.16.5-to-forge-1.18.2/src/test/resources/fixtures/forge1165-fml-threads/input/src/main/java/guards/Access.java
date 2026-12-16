package guards;

import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.fml.common.thread.EffectiveSide;

public final class Access {
    public static int mask() {
        int result = 0;
        if (EffectiveSide.get() == LogicalSide.SERVER) result |= 1;
        if (LogicalSide.CLIENT == EffectiveSide.get()) result |= 2;
        if (EffectiveSide.get() != LogicalSide.CLIENT) result |= 4;
        if (LogicalSide.SERVER != net.minecraftforge.fml.common.thread.EffectiveSide.get()) result |= 8;
        if (EffectiveSide.get().isClient()) result |= 16;
        if (EffectiveSide.get().isServer()) result |= 32;
        return result;
    }
}
