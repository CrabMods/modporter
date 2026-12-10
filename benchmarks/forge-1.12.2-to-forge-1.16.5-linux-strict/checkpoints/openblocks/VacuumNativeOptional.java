import java.util.concurrent.atomic.AtomicInteger;
import net.minecraftforge.common.util.LazyOptional;
public final class VacuumNativeOptional {
  static <T> LazyOptional<T> expose(boolean canAccess, T handler, AtomicInteger resolved) {
    return canAccess ? LazyOptional.of(() -> {resolved.incrementAndGet(); return handler;}) : LazyOptional.empty();
  }
  public static void main(String[] args) {
    Object expected = new Object();
    AtomicInteger resolved = new AtomicInteger(), invalidated = new AtomicInteger();
    LazyOptional<Object> denied = expose(false, expected, resolved);
    if(denied.isPresent() || denied.resolve().isPresent() || resolved.get()!=0) throw new AssertionError("denied/null contract");
    LazyOptional<Object> granted = expose(true, expected, resolved);
    granted.addListener(o -> invalidated.incrementAndGet());
    if(!granted.isPresent() || granted.orElseThrow(AssertionError::new)!=expected || resolved.get()!=1) throw new AssertionError("grant identity or resolution");
    granted.invalidate();
    if(granted.isPresent() || granted.resolve().isPresent() || invalidated.get()!=1) throw new AssertionError("native invalidation notification");
    System.out.println("AUTHENTIC_FORGE36_2_42_LAZYOPTIONAL_PASS denied=absent approved=identity lazyResolutions=1 invalidations=1");
  }
}
