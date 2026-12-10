package portable.fixture;
import java.util.*;
import java.util.stream.Stream;

/** Legacy author decision envelope, before connecting it to modern runtime biomes. */
public final class LegacyConfigPolicy {
    public enum Realm { NETHER, END, OVERWORLD, UNRESOLVED }
    private LegacyConfigPolicy() {}
    public static List<String> legacyTypes(String raw) {
        return Stream.of(raw.split(",")).map(t -> t.toUpperCase(Locale.ENGLISH)).toList();
    }
    public static boolean feature(boolean enabled, boolean isFeature, Set<String> biomeTypes, Set<String> allowed, Set<String> denied) {
        return enabled && isFeature && Collections.disjoint(biomeTypes, denied)
            && (allowed.isEmpty() || !Collections.disjoint(biomeTypes, allowed));
    }
    public static boolean spawn(int weight, Set<String> biomeTypes, List<String> allowed, Realm requested, Realm actual) {
        return weight>0 && requested!=Realm.UNRESOLVED && actual==requested && !Collections.disjoint(biomeTypes,allowed);
    }
}
