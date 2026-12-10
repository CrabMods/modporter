import java.util.Random;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.LegacyRandomSource;

public class ExactPerBlockOreXp {
    private static final class CountingRandom extends Random {
        int draws;
        CountingRandom(long seed) { super(seed); }
        @Override public int nextInt(int bound) {
            ++draws;
            return super.nextInt(bound);
        }
    }
    private record Range(int min, int max) {}
    private static final class OldBlockExperience {
        private final CountingRandom random;
        private final Range xp;
        OldBlockExperience(Range xp, long seed) {
            this.random = new CountingRandom(seed);
            this.xp = xp;
        }
        int drop(RandomSource caller, int fortune, int silkTouch) {
            if (silkTouch != 0) return 0;
            return xp.min + random.nextInt(xp.max - xp.min + 1);
        }
    }
    public static void main(String[] args) {
        int draws = 0, skipped = 0, isolation = 0, sameBounds = 0, defaultZero = 0;
        Range[] providers = {new Range(0, 0), new Range(2, 5), new Range(3, 7),
            new Range(0, 1 << 30), new Range(5, 5)};
        for (Range provider : providers) {
            for (long seed : new long[]{0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, 873493L}) {
                var instanceA = new OldBlockExperience(provider, seed);
                var instanceB = new OldBlockExperience(provider, seed + 31L);
                var oldA = new Random(seed);
                var oldB = new Random(seed + 31L);
                RandomSource nativeA = new LegacyRandomSource(seed);
                RandomSource caller = new LegacyRandomSource(seed + 97L);
                RandomSource referenceCaller = new LegacyRandomSource(seed + 97L);
                for (int tick=0; tick<128; tick++) {
                    final int silk = tick % 5 == 0 ? 1 : tick % 11 == 0 ? -1 : 0;
                    int beforeA = instanceA.random.draws;
                    int beforeB = instanceB.random.draws;
                    int gotA = instanceA.drop(caller, tick % 8, silk);
                    if (instanceB.random.draws != beforeB) throw new AssertionError("cross-block draw");
                    int gotB = instanceB.drop(caller, (tick + 3) % 8, silk);
                    if (caller.nextLong() != referenceCaller.nextLong()) throw new AssertionError("consumed caller RNG");
                    ++isolation;
                    if (silk != 0) {
                        if (gotA != 0 || gotB != 0 || instanceA.random.draws != beforeA || instanceB.random.draws != beforeB)
                            throw new AssertionError("Silk Touch consumed RNG or yielded XP");
                        skipped += 2;
                        continue;
                    }
                    int min = provider.min;
                    int max = provider.max;
                    int referenceA = min + oldA.nextInt(max - min + 1);
                    int referenceB = min + oldB.nextInt(max - min + 1);
                    if (gotA != referenceA || gotB != referenceB || gotA != Mth.randomBetweenInclusive(nativeA, min, max) ||
                        gotA < min || gotA > max || gotB < min || gotB > max ||
                        instanceA.random.draws != beforeA + 1 || instanceB.random.draws != beforeB + 1)
                        throw new AssertionError("legacy provider draw diverged");
                    draws += 2;
                    if (min == max) sameBounds += 2;
                    if (min == 0 && max == 0) defaultZero += 2;
                }
                if (instanceA.random.nextLong() != oldA.nextLong() || instanceB.random.nextLong() != oldB.nextLong())
                    throw new AssertionError("old RNG advancement differs");
            }
        }
        System.out.printf("NATIVE_ORE_XP_MODEL uniform_draws=%d silk_no_draws=%d default_zero_consumes=%d caller_and_peer_isolation=%d uniform_equal_endpoints_draws=%d%n",
            draws, skipped, defaultZero, isolation, sameBounds);
    }
}
