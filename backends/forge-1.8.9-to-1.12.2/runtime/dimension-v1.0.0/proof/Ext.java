package external;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldProviderSurface;

public final class Ext {
    public static int oldCalls, newCalls;
    public static int raw(WorldProvider x) { return x.getDimensionId(); }

    // All four classes are compiled only with the original Forge 1.8.9 SDK.
    public static class Override extends WorldProviderSurface {
        public int getDimensionId() {
            oldCalls++;
            int value = super.getDimensionId();
            if (dimensionId != value) throw new AssertionError("wrong raw field");
            return Integer.rotateLeft(value, 9) ^ 795;
        }
        public int getDimension() { newCalls++; return 37; }
    }
    public static final class Grandchild extends Override {
        public int getDimensionId() { oldCalls++; return super.getDimensionId() - 1; }
    }
    public static final class Shadow extends WorldProviderSurface {
        public int getDimension() { newCalls++; return ~dimensionId; }
    }
    public static final class Explode extends WorldProviderSurface {
        public int getDimensionId() {
            oldCalls++;
            int raw = super.getDimensionId();
            if (raw < 0) throw new ArithmeticException("original");
            return raw;
        }
    }
    public static WorldProvider[] instances() {
        return new WorldProvider[]{new WorldProviderSurface(),new Override(),new Grandchild(),new Shadow(),new Explode()};
    }
}
