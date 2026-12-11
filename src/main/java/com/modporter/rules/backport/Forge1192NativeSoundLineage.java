package com.modporter.rules.backport;

import com.github.javaparser.JavaParser;
import com.github.javaparser.Position;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.Node;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.IntStream;

public final class Forge1192NativeSoundLineage {
    private static final String OLD_OWNER = SoundLineageSyntax.LEGACY;
    private static final String NEW_OWNER = SoundLineageSyntax.LOADER;
    private static final String KEY = "net.minecraft.resources.ResourceKey";
    private static final String LOCATION = "net.minecraft.resources.ResourceLocation";
    private static final String SOUND = SoundLineageSyntax.SOUND;
    private static final String HOLDER = SoundLineageSyntax.HOLDER;

    public record Plan(String target, int firstLine, List<Probe> original, List<Probe> legacy) {}
    private record Edit(int from, int to, String text) {}

    private Forge1192NativeSoundLineage() {}

    public static List<Owner> owners(List<Artifact> artifacts, boolean target) {
        var names = new ArrayList<>(List.of(OLD_OWNER, KEY, LOCATION, SOUND, HOLDER, HOLDER+"$Reference"));
        if (!target) names.add(NEW_OWNER);
        return names.stream().map(it -> new Owner(it, artifacts.get(0).sha256())).toList();
    }

    public static Plan stage(String file, String source) {
        if (source.indexOf('\r')>=0) throw new IllegalArgumentException("Expected LF Java in reviewed sound-holder scope");
        var unit = parse(source);
        var matches = unit.findAll(MethodDeclaration.class).stream()
            .map(method -> SoundLineageSyntax.inspect(unit, method)).flatMap(java.util.Optional::stream).toList();
        if (matches.size()!=1) throw new IllegalArgumentException("Expected one closed private native sound-holder lineage");
        var match = matches.get(0);
        var edits = new ArrayList<Edit>();
        for (var selector : match.fields()) {
            Node from = selector.getScope();
            edits.add(new Edit(position(source, from.getBegin().orElseThrow()), position(source, from.getEnd().orElseThrow())+1, OLD_OWNER));
        }
        // The selected caller may import the original owner; any other unresolved original owner is
        // deliberately rejected by the complete target compiler, not rewritten by a global sweep.
        unit.getImports().stream().filter(i -> !i.isStatic()&&!i.isAsterisk()&&i.getNameAsString().equals(NEW_OWNER))
            .forEach(i -> edits.add(new Edit(position(source,i.getBegin().orElseThrow()),position(source,i.getEnd().orElseThrow())+1,"")));
        edits.sort(Comparator.comparingInt(Edit::from).reversed());
        var targetBuilder = new StringBuilder(source);
        for (var e : edits) targetBuilder.replace(e.from(),e.to(),e.text());
        String target = targetBuilder.toString();
        var normalized = target;
        for (var field : match.fields()) {
            String text = field.getScope().toString();
            if (text.equals(OLD_OWNER)) throw new IllegalArgumentException("Unchanged scope");
        }
        // Probes for target are found in exact replacement positions; any additional old field
        // user-authored access also prevents this closed one-file profile from claiming equivalence.
        var sourceProbes = probes(file,source,match,NEW_OWNER);
        var parsedTarget = parse(target);
        var targetFields = parsedTarget.findAll(com.github.javaparser.ast.expr.FieldAccessExpr.class).stream()
            .filter(f -> f.getNameAsString().equals("SOUND_EVENT")&&f.getScope().toString().equals(OLD_OWNER)).toList();
        if(targetFields.size()!=3) throw new IllegalArgumentException("Unexpected additional sound registry access");
        var targetCalls = targetFields.stream().map(f -> {
            if (!(f.getParentNode().orElse(null) instanceof com.github.javaparser.ast.expr.MethodCallExpr call)
                || call.getScope().orElse(null)!=f) throw new IllegalArgumentException("Unexpected target sound registry consumption");
            return call;
        }).toList();
        var targetMatch = new SoundLineageSyntax.Plan(targetFields,targetCalls,match.unchangedLocation());
        return new Plan(normalized,match.fields().get(0).getBegin().orElseThrow().line,sourceProbes,
            probes(file,target,targetMatch,OLD_OWNER));
    }

    private static CompilationUnit parse(String input) {
        return new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
            .parse(input).getResult().orElseThrow(() -> new IllegalArgumentException("Invalid reviewed sound-holder Java source"));
    }
    private static List<Probe> probes(String file,String source,SoundLineageSyntax.Plan m,String owner) {
        var hash=hash(source);
        var result=new ArrayList<Probe>();
        var names=List.of("get","getResourceKey","getHolderOrThrow");
        var parameters=List.of(LOCATION,"java.lang.Object",KEY);
        for(int i=0;i<m.fields().size();i++) {
            var field=m.fields().get(i); var call=m.nativeCalls().get(i);
            if(!call.getNameAsString().equals(names.get(i))) throw new IllegalArgumentException("Unexpected sound method ordering");
            int a=position(source,field.getBegin().orElseThrow());
            int b=position(source,field.getEnd().orElseThrow())+1;
            result.add(Probe.qualifiedStaticField(file,hash,a,source.substring(a,b),owner,"SOUND_EVENT"));
            int z=position(source,call.getName().getEnd().orElseThrow())+1;
            result.add(new Probe(file,hash,a,z,source.substring(a,z),OLD_OWNER,names.get(i),true,false,List.of(parameters.get(i))));
        }
        return List.copyOf(result);
    }
    private static int position(String s, Position p) {
        int off=0;
        for(int l=1;l<p.line;l++) {
            int n=s.indexOf('\n',off);
            if(n<0) throw new IllegalArgumentException("Sound lineage source positions drift");
            off=n+1;
        }
        return off+p.column-1;
    }
    private static String hash(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch(NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
