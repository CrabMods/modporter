import java.util.*;
import java.util.function.Supplier;

/** Real JVM class initialization order, independent of when Forge first loads SoundEvent. */
public final class SupplierClassInitOrderSmoke {
    private static final List<String> trace=new ArrayList<>();
    private static final IllegalStateException thrown=new IllegalStateException("location failed");
    private static String location(boolean fail) {
        trace.add("argument"); if(fail)throw thrown; return "one";
    }
    static final class Old {
        static {trace.add("class-init");}
        private Old(String id){trace.add("constructor/"+id);}
        static Old create(String id){return new Old(id);}
    }
    static final class Inline {
        static {trace.add("class-init");}
        Inline(String id){trace.add("constructor/"+id);}
    }
    static final class Scoped {
        static {trace.add("class-init");}
        Scoped(String id){trace.add("constructor/"+id);}
    }
    static List<String> throwsSame(Supplier<?> supplier){
        trace.clear();
        try {supplier.get();throw new AssertionError("unexpected success");}
        catch(IllegalStateException observed){if(observed!=thrown)throw new AssertionError("changed exception",observed);}
        return List.copyOf(trace);
    }
    static List<String> succeedsOnce(Supplier<?> supplier){
        trace.clear();supplier.get();return List.copyOf(trace);
    }
    public static void main(String[] args){
        var original=throwsSame(()->Old.create(location(true)));
        var inline=throwsSame(()->new Inline(location(true)));
        var fixed=throwsSame(()->{String input=location(true);return new Scoped(input);});
        if(!original.equals(List.of("argument"))||!fixed.equals(original)||!inline.equals(List.of("class-init","argument")))
            throw new AssertionError("wrong authentic JVM cold class order");
        var oldResult=succeedsOnce(()->Old.create(location(false)));
        var newResult=succeedsOnce(()->{String input=location(false);return new Scoped(input);});
        if(!oldResult.equals(List.of("argument","class-init","constructor/one"))||!newResult.equals(oldResult))
            throw new AssertionError("wrong successful argument lifecycle");
        System.out.println("REAL_JVM_COLD_EXCEPTION_ORIGINAL_AND_FIXED "+fixed);
        System.out.println("REAL_JVM_COLD_EXCEPTION_BAD_INLINE "+inline);
        System.out.println("REAL_JVM_ONE_EVAL_THEN_CLASS_THEN_CTOR "+newResult);
    }
}
