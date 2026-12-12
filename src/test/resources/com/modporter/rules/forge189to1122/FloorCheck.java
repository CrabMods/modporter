package cohort;
import net.minecraft.util.MathHelper;
public final class FloorCheck {
    private static int counter;
    private static double tap(double x) { counter++; return x; }
    private static void run(double v) {
        int a = MathHelper.floor_double(tap(v));
        int b = MathHelper.floor_float((float)v);
        int c = MathHelper.clamp_int(a, -17, 236);
        int d = MathHelper.ceiling_float_int((float)v);
        System.out.println(Long.toHexString(Double.doubleToRawLongBits(v))+":"+a+":"+b+":"+c+":"+d+":"+counter);
    }
    public static void main(String[] argv) {
        double[] samples = {0.0, -0.0, 1.0, -1.0, 0.5, -0.5, Double.MIN_VALUE, -Double.MIN_VALUE,
            Double.MAX_VALUE, -Double.MAX_VALUE, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE - 0.5, Integer.MAX_VALUE + 0.5,
            16777217.0, -16777217.0, Math.nextAfter(-1.0, 0), Math.nextAfter(1.0, 0)};
        for (double v : samples) run(v);
        java.util.Random r = new java.util.Random(0x1f22a11L);
        for (int i=0; i<8192; ++i) {
            run(Double.longBitsToDouble(r.nextLong()));
            run(r.nextInt() + r.nextDouble() - 0.5);
        }
        if (counter != 16405) throw new AssertionError(counter);
    }
}
