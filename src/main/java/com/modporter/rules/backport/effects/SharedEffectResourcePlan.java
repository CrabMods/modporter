package com.modporter.rules.backport.effects;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Route-scoped project-independent resource plan. No writes occur until every input is validated. */
public final class SharedEffectResourcePlan {
    public static final String VERSION="1.0.1";
    public static final String GROUP="com.modporter.compat";
    public static final String ARTIFACT="effect-runtime-forge1192";
    public static final String SHA256="804c257e5e2321b125b6dacca23a04c9e90b9a6811b78ddaeb7559a68bd3a512";
    public static final String FILE_NAME="modporter-effect-runtime-forge1192-"+VERSION+".jar";
    public static final String NESTED_PATH="META-INF/jarjar/"+FILE_NAME;

    // Extracted from actual Forge 43.5.0 Minecraft 1.19.2 named MobEffects.register calls.
    // Named carrier SHA 8dbe02fed6deadc7704b43950b28608c263087daf3e90d767b05c9a4803df8ce.
    // The rule never registers an existing effect or guesses a custom target registry.
    private static final Set<String> VANILLA_IDS=Set.of(
        "speed","slowness","haste","mining_fatigue","strength","instant_health","instant_damage",
        "jump_boost","nausea","regeneration","resistance","fire_resistance","water_breathing",
        "invisibility","blindness","night_vision","hunger","weakness","poison","wither","health_boost",
        "absorption","saturation","glowing","levitation","luck","unluck","slow_falling","conduit_power",
        "dolphins_grace","bad_omen","hero_of_the_village","darkness");
    private static final Pattern RESOURCE=Pattern.compile("data/[a-z0-9_.-]+/functions/(?:[a-z0-9_.-]+/)*[a-z0-9_.-]+\\.mcfunction");
    public record Line(int number,String before,String after) {}
    public record Rewrite(String path,String content,List<Line> lines) {
        public Rewrite { lines=List.copyOf(lines); }
    }
    public record Plan(boolean required, List<Rewrite> rewrites, List<String> errors, byte[] artifact) {
        public Plan {
            rewrites=List.copyOf(rewrites); errors=List.copyOf(errors);
            artifact=artifact==null?null:artifact.clone();
        }
        @Override public byte[] artifact() { return artifact==null?null:artifact.clone(); }
    }
    private SharedEffectResourcePlan() {}
    public static boolean isFunctionPath(String path) {
        return RESOURCE.matcher(path).matches() && List.of(path.split("/")).stream().noneMatch(x -> x.equals("..") || x.equals("."));
    }
    private static boolean vanillaEffect(String id) {
        return id.startsWith("minecraft:") && VANILLA_IDS.contains(id.substring("minecraft:".length()));
    }
    public static Plan inspect(Map<String,String> resources, Supplier<byte[]> release) {
        var inputs=resources.entrySet().stream().sorted(Map.Entry.comparingByKey()).filter(e->isFunctionPath(e.getKey())).toList();
        var review=new ArrayList<String>();
        boolean required=false;
        for(var input:inputs) {
            int line=0;
            for(String row:input.getValue().split("\\r\\n|[\\r\\n]",-1)) {
                line++;
                if (InfiniteEffectCommandSite.usesSharedRuntime(row)) required=true;
                if (!InfiniteEffectCommandSite.requiresReview(row)) continue;
                required=true;
                if (InfiniteEffectCommandSite.find(row,SharedEffectResourcePlan::vanillaEffect).isEmpty()) {
                    review.add(input.getKey()+":"+line+": unsupported infinite effect command shape or unverified target registry ID");
                }
            }
        }
        if (!review.isEmpty()) return new Plan(true,List.of(),review,null);
        if (!required) return new Plan(false,List.of(),List.of(),null);
        byte[] canonical;
        BoundInfiniteEffectCallsite binding;
        try {
            byte[] resolved=release.get();
            if (resolved==null) throw new IllegalArgumentException("resolved runtime is missing");
            canonical=CanonicalRuntimeArtifact.verifiedCopy(resolved,SHA256);
            binding=BoundInfiniteEffectCallsite.bind(canonical,SHA256);
        } catch (RuntimeException failure) {
            return new Plan(true,List.of(),List.of("Exact Forge 1.19.2 runtime "+GROUP+":"+ARTIFACT+":"+VERSION+" is required: "+failure.getMessage()),null);
        }
        var changes=new ArrayList<Rewrite>();
        for(var input:inputs) {
            String original=input.getValue();
            var output=new StringBuilder(original.length());
            var lines=new ArrayList<Line>();
            // Preserve every original line delimiter byte; only the call-site payload is changed.
            var endings=Pattern.compile("\\r\\n|[\\r\\n]").matcher(original);
            int start=0, number=1;
            while(endings.find()) {
                append(original.substring(start,endings.start()),number++,binding,lines,output);
                output.append(endings.group());
                start=endings.end();
            }
            append(original.substring(start),number,binding,lines,output);
            if (!lines.isEmpty()) changes.add(new Rewrite(input.getKey(),output.toString(),lines));
        }
        return new Plan(true,changes,List.of(),canonical);
    }
    private static void append(String line,int n,BoundInfiniteEffectCallsite binding,List<Line> changes,StringBuilder out) {
        String next=binding.rewrite(line,SharedEffectResourcePlan::vanillaEffect).orElse(line);
        if (!line.equals(next)) changes.add(new Line(n,line,next));
        out.append(next);
    }
}
