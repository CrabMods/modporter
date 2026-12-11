package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Position;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** Candidate site planner only. Both compiler certificates are mandatory. */
public final class Forge1192ReviewedParticleRegister {
    private static final String OWNER = "net.minecraftforge.client.event.RegisterParticleProvidersEvent";
    private static final String ENGINE = "net.minecraft.client.particle.ParticleEngine";
    private static final String TYPE = "net.minecraft.core.particles.ParticleType";
    private static final String LEGACY = "register";
    private static final Map<String,String> KIND = Map.of(
        "registerSpriteSet", ENGINE + ".SpriteParticleRegistration",
        "registerSpecial", "net.minecraft.client.particle.ParticleProvider");
    private record Site(int receiver, int receiverEnd, int name, int end, int line, String method) {}
    public record Plan(String source, int firstLine, List<Probe> modern, List<Probe> target) {}
    private Forge1192ReviewedParticleRegister() {}

    private static CompilationUnit parse(String text) {
        require(text.indexOf('\r') < 0 && !text.contains("\\u"), "Invalid particle source representation");
        var result = new JavaParser(new ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)).parse(text);
        require(result.isSuccessful(), "Invalid particle Java source");
        return result.getResult().orElseThrow();
    }

    public static void checkUnselected(String text) {
        var unit = parse(text);
        require(unit.findAll(MethodCallExpr.class).stream().noneMatch(c -> KIND.containsKey(c.getNameAsString()))
            && unit.findAll(MethodReferenceExpr.class).stream().noneMatch(c -> KIND.containsKey(c.getIdentifier())),
            "Unselected modern particle registration");
    }

    public static Plan stage(String path, String text) {
        var unit = parse(text);
        require(unit.findAll(MethodReferenceExpr.class).stream().noneMatch(c -> KIND.containsKey(c.getIdentifier())),
            "Particle registration method references are outside this scope");
        var sites = new ArrayList<Site>();
        for (var call : unit.findAll(MethodCallExpr.class)) {
            var method = call.getNameAsString();
            if (!KIND.containsKey(method)) continue;
            require(call.getTypeArguments().isEmpty() && call.getArguments().size() == 2,
                "Unsupported particle registration arity or type arguments");
            if (!(call.getScope().orElse(null) instanceof ObjectCreationExpr ctor)
                || ctor.getAnonymousClassBody().isPresent() || ctor.getTypeArguments().isPresent()
                || ctor.getScope().isPresent() || ctor.getArguments().size() != 1)
                throw new IllegalArgumentException("Particle registration requires a fresh exact native event");
            var r = offset(text, ctor.getBegin().orElseThrow());
            var re = offset(text, ctor.getEnd().orElseThrow()) + 1;
            var n = offset(text, call.getName().getBegin().orElseThrow());
            var e = offset(text, call.getName().getEnd().orElseThrow()) + 1;
            require(re <= n && text.substring(n,e).equals(method), "Invalid particle registration span");
            sites.add(new Site(r,re,n,e,call.getBegin().orElseThrow().line,method));
        }
        require(!sites.isEmpty() && sites.size() <= 16, "Expected a bounded set of native particle calls");
        sites.sort(Comparator.comparingInt(Site::receiver));
        var output = new StringBuilder();
        var count = 0;
        for (var site : sites) {
            require(site.receiver >= count, "Overlapping particle registrations");
            output.append(text,count,site.name).append(LEGACY);
            count = site.end;
        }
        var target = output.append(text,count,text.length()).toString();
        var front = new ArrayList<Probe>();
        var back = new ArrayList<Probe>();
        int delta = 0;
        String beforeHash = sha(text), afterHash = sha(target);
        for (var site : sites) {
            var args = List.of(TYPE, KIND.get(site.method));
            front.add(Probe.constructor(path,beforeHash,site.receiver,text.substring(site.receiver,site.receiverEnd),OWNER,List.of(ENGINE)));
            front.add(new Probe(path,beforeHash,site.receiver,site.end,text.substring(site.receiver,site.end),OWNER,site.method,true,false,args));
            back.add(Probe.constructor(path,afterHash,site.receiver + delta,text.substring(site.receiver,site.receiverEnd),OWNER,List.of(ENGINE)));
            int end = site.name + delta + LEGACY.length();
            back.add(new Probe(path,afterHash,site.receiver + delta,end,target.substring(site.receiver + delta,end),OWNER,LEGACY,true,false,args));
            delta += LEGACY.length() - site.method.length();
        }
        return new Plan(target, sites.get(0).line, List.copyOf(front), List.copyOf(back));
    }

    private static int offset(String text, Position p) {
        int n = 0;
        for (int i=1; i<p.line; ++i) {
            n = text.indexOf('\n',n)+1;
            require(n > 0,"Invalid particle source line");
        }
        return n + p.column - 1;
    }

    private static String sha(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
