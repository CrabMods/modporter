import com.modporter.rules.backport.effects.InfiniteEffectCommandSite;
import java.util.Set;
public class InfiniteEffectCommandSiteProbe {
    public static void main(String[] args) {
        var existing=Set.of("minecraft:night_vision","minecraft:regeneration","sample_registry:effect");
        String[][] cases={
          {"effect give @p minecraft:night_vision infinite","minecraft:night_vision"},
          {"execute in sample_world:dimension run effect give @p night_vision infinite","minecraft:night_vision"},
          {"execute as @e[nbt={Tags:[\"one two\"]}] at @s run effect give @s regeneration infinite 1 false","minecraft:regeneration"},
          {"effect give @a sample_registry:effect infinite 255 true","sample_registry:effect"},
          {"# effect give @p night_vision infinite",""},
          {"say effect give @p night_vision infinite",""},
          {"execute run say run effect give @p night_vision infinite",""},
          {"execute if entity @p run effect give @p night_vision infinite",""},
          {"effect give @p missing_registry:effect infinite",""},
          {"effect give @p night_vision 1000000",""},
          {"effect clear @p night_vision",""},
          {"effect give @e[bad night_vision infinite",""},
          {"effect give @p night_vision infinite 256",""},
          {"effect give @p night_vision infinite 1 maybe",""},
          {"effect give @p night_vision infinite trailing invalid extra",""},
          {"/effect give @p night_vision infinite",""},
          {"modporter_effect give @p night_vision infinite",""},
        };
        for(var test:cases) {
            var actual=InfiniteEffectCommandSite.find(test[0],existing::contains);
            if(!actual.map(InfiniteEffectCommandSite.Site::existingEffectId).orElse("").equals(test[1]))
                throw new AssertionError(java.util.Arrays.toString(test));
            if(actual.isPresent()){
                var s=actual.get();
                if(!test[0].substring(s.commandStart(),s.commandEnd()).equals("effect"))
                    throw new AssertionError("wrong tool call-site slice "+s);
            }
        }
        System.out.println("STRUCTURAL_INFINITE_EFFECT_CALLSITE_PLAN_PASS 4 positive / 13 negative, explicit registry only; no production rewrite mounted");
    }
}
