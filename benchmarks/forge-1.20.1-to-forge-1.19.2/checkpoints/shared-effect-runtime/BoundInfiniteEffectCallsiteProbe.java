import com.modporter.rules.backport.effects.BoundInfiniteEffectCallsite;
import java.nio.file.*;
import java.util.*;
public class BoundInfiniteEffectCallsiteProbe {
    public static void main(String[] args) throws Exception {
        var bytes=Files.readAllBytes(Path.of(args[0]));
        var plan=BoundInfiniteEffectCallsite.bind(bytes,args[1]);
        var ids=Set.of("minecraft:night_vision","unrelated_namespace:existing");
        String a="execute in any_dim:world run effect give @p minecraft:night_vision infinite";
        String b="  effect give @s unrelated_namespace:existing infinite 2 true  ";
        if(!plan.rewrite(a,ids::contains).orElseThrow().equals("execute in any_dim:world run modporter_effect give_infinite @p minecraft:night_vision"))
          throw new AssertionError(a);
        var out=plan.rewrite(b,ids::contains).orElseThrow();
        if(!out.equals("  modporter_effect give_infinite @s unrelated_namespace:existing 2 true  "))throw new AssertionError(out);
        if(plan.rewrite(out,ids::contains).isPresent()||plan.rewrite("effect give @p night_vision 42",ids::contains).isPresent())
            throw new AssertionError("transformation is not idempotent or rewrites a finite effect");
        bytes[0]^=1;
        try { BoundInfiniteEffectCallsite.bind(bytes,args[1]);throw new AssertionError("untrusted artifact acquired a rewrite capability"); }
        catch(IllegalArgumentException expected) { }
        System.out.println("DIGEST_BOUND_FORGE1192_CALLSITE_REWRITE_PASS execute_prefix_existing_ID_options_preserved finite_unchanged idempotent");
    }
}
