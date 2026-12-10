package com.modporter.rules.backport.effects;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Conservative .mcfunction command call-site recognizer. No project, mod or effect IDs are baked in. */
public final class InfiniteEffectCommandSite {
    private static final Pattern ID = Pattern.compile("(?:[a-z0-9_.-]+:)?[a-z0-9/_.-]+");
    private record Token(String text, int start, int end) {}
    public record Site(int commandStart, int commandEnd, int verbEnd, int durationStart, int durationEnd, String target, String existingEffectId) {}
    private InfiniteEffectCommandSite() {}

    /** Only emit a rewrite plan when the exact target registry is supplied and already owns the effect. */
    public static Optional<Site> find(String line, Predicate<String> existingTargetEffect) {
        var tokens = tokens(line);
        if (tokens.isEmpty()) return Optional.empty();
        int i = 0;
        // Closed recognized execute wrappers; unknown, conditional and nested language constructs are not guessed.
        if (tokens.get(0).text().equals("execute")) {
            i = 1;
            while (i + 1 < tokens.size()) {
                var stage = tokens.get(i).text();
                if (!stage.equals("as") && !stage.equals("at") && !stage.equals("in")) break;
                var argument = tokens.get(i+1).text();
                if (stage.equals("in") ? !ID.matcher(argument).matches() : !target(argument)) return Optional.empty();
                i += 2;
            }
            if (i >= tokens.size() || !tokens.get(i).text().equals("run")) return Optional.empty();
            i++;
        }
        int arguments=tokens.size()-i;
        if (arguments<5 || arguments>7) return Optional.empty();
        if (!tokens.get(i).text().equals("effect") || !tokens.get(i+1).text().equals("give")
                || !tokens.get(i+4).text().equals("infinite")) return Optional.empty();
        String target = tokens.get(i+2).text(), effect = tokens.get(i+3).text();
        if (!target(target) || !ID.matcher(effect).matches()) return Optional.empty();
        if (!effect.contains(":")) effect="minecraft:"+effect;
        if (!existingTargetEffect.test(effect)) return Optional.empty();
        if (arguments>=6) {
            String amp=tokens.get(i+5).text();
            if (!amp.matches("[0-9]{1,3}") || Integer.parseInt(amp)>255) return Optional.empty();
        }
        if (arguments==7 && !tokens.get(i+6).text().matches("(?:true|false)")) return Optional.empty();
        return Optional.of(new Site(tokens.get(i).start(),tokens.get(i).end(),tokens.get(i+1).end(),tokens.get(i+4).start(),tokens.get(i+4).end(),target,effect));
    }

    /** A structurally plausible command that must not be silently left invalid on 1.19.2. */
    public static boolean requiresReview(String line) {
        var tokens=tokens(line);
        int start=invocation(tokens,"effect","give");
        return start>=0 && start+4<tokens.size() && tokens.get(start+4).text().equals("infinite");
    }

    /** True only for the compatibility command, not for strings nested in selector NBT. */
    public static boolean usesSharedRuntime(String line) {
        return invocation(tokens(line),"modporter_effect","give_infinite")>=0;
    }

    private static int invocation(List<Token> tokens, String root, String verb) {
        if (tokens.size()<2) return -1;
        if (tokens.get(0).text().equals(root) && tokens.get(1).text().equals(verb)) return 0;
        if (tokens.get(0).text().equals("execute")) {
            for (int i=1;i+2<tokens.size();i++) {
                if (tokens.get(i).text().equals("run") && tokens.get(i+1).text().equals(root)
                    && tokens.get(i+2).text().equals(verb)) return i+1;
            }
        }
        return -1;
    }

    private static boolean target(String s) {
        return s.matches("[a-zA-Z0-9_.+-]{1,40}") || s.matches("@[pares](?:\\[.*\\])?");
    }
    private static List<Token> tokens(String line) {
        if (line.isBlank() || line.stripLeading().startsWith("#") || line.indexOf('\r')>=0 || line.indexOf('\n')>=0)
            return List.of();
        List<Token> result=new ArrayList<>();
        List<Character> nesting=new ArrayList<>();
        int start=-1; char quote=0; boolean escape=false;
        for(int i=0;i<line.length();i++){
            char c=line.charAt(i);
            if (quote!=0) {
                if(escape) escape=false;
                else if(c=='\\')escape=true;
                else if(c==quote)quote=0;
                continue;
            }
            if ((c==' '||c=='\t')&&nesting.isEmpty()) {
                if(start>=0){ result.add(new Token(line.substring(start,i),start,i)); start=-1; }
                continue;
            }
            if(start<0)start=i;
            if(c=='"'||c=='\'')quote=c;
            else if(c=='['||c=='{')nesting.add(c);
            else if(c==']'||c=='}'){
                int j=nesting.size()-1;
                if(j<0 || nesting.remove(j)!=(c==']'?'[':'{'))return List.of();
            }
        }
        if(quote!=0||!nesting.isEmpty())return List.of();
        if(start>=0)result.add(new Token(line.substring(start),start,line.length()));
        return result;
    }
}
