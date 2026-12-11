package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.tools.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Closed, single-file composition of separately authenticated native factory roles. */
public final class Forge1192ReviewedCanonicalRegistryFactories {
    private static final String ROOT="src/main/java", REG="net.minecraft.core.Registry", RS="net.minecraft.core.registries.Registries";
    private static final String RK="net.minecraft.resources.ResourceKey", RL="net.minecraft.resources.ResourceLocation";
    private static final String TK="net.minecraft.tags.TagKey", DR="net.minecraftforge.registries.DeferredRegister";
    private static final String CODEC="com.mojang.serialization.Codec", JSR="766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7";
    private static final String OLD_IMPORT="import "+RS+";";
    private static final List<String> ORIGINAL=List.of("bc1d837ca81baa00f0bbefd9576a710739476eb1d4abbc28ab7a28db2dd9a996",
        "6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef",JSR);
    private static final List<String> TARGET=List.of("65da91eba74508b6dbdeaf8dc8ce728cfdd278dbfcb9b4537933dd75fc635e53",
        "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d",JSR);

    private enum Form {
        ITEM(TK,RL,"net.minecraft.world.item.Item",false),
        CHUNK_GENERATOR(DR,"java.lang.String","net.minecraft.world.level.chunk.ChunkGenerator",true);

        final String factory, second, leaf;
        final boolean codec;
        Form(String factory,String second,String leaf,boolean codec) {
            this.factory=factory;this.second=second;this.leaf=leaf;this.codec=codec;
        }
        boolean spelled(String method) {
            return method.equals(factory+".create")||method.equals(factory.substring(factory.lastIndexOf('.')+1)+".create");
        }
        String targetField() {return REG+"."+name()+"_REGISTRY";}
        String nativeNominal() {
            return RK+"<"+REG+"<"+(codec?CODEC+"<? extends "+leaf+">":leaf)+">>";
        }
    }

    private record Span(int begin,int end) {}
    private record Site(Form form,Span method,Span field) {}
    private record Edit(Span removed,String replacement) {}
    private Forge1192ReviewedCanonicalRegistryFactories(){}

    public static final class Draft {
        private final String file,before,after;
        private final List<Site> sites;
        private final List<Probe> original,target;
        private Draft(String file,String before,String after,List<Site> sites,List<Probe> original,List<Probe> target) {
            this.file=file;this.before=before;this.after=after;
            this.sites=List.copyOf(sites);this.original=List.copyOf(original);this.target=List.copyOf(target);
        }
        public String forTargetCompilerOnly(){return after;}
        public List<Probe> originalProbes(){return original;}
        public List<Probe> targetProbes(){return target;}
    }

    private static String sha(String s) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch (java.security.NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }

    public static Optional<Draft> analyze(String file,String before)throws IOException {
        if(!file.matches("src/main/java/(?:[A-Za-z0-9_$]+/)*[A-Za-z0-9_$]+[.]java")||
            before.length()>256000||before.contains("\\u"))return Optional.empty();
        var javac=ToolProvider.getSystemJavaCompiler();if(javac==null)return Optional.empty();
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var source=new SimpleJavaFileObject(URI.create("string:///Candidate.java"),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignored){return before;}
        };
        var sites=new ArrayList<Site>();
        var mentions=new ArrayList<Span>();
        var edits=new ArrayList<Edit>();
        try(var manager=javac.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)) {
            var task=(JavacTask)javac.getTask(null,manager,diagnostics,List.of("--release","17","-proc:none"),null,List.of(source));
            var unit=task.parse().iterator().next();
            if(diagnostics.getDiagnostics().stream().anyMatch(x->x.getKind()==Diagnostic.Kind.ERROR))return Optional.empty();
            var positions=Trees.instance(task).getSourcePositions();
            for(var entry:unit.getImports()) {
                String imported=entry.getQualifiedIdentifier().toString();
                if(entry.isStatic()&&imported.startsWith(RS+"."))return Optional.empty();
                if(entry.isStatic()||!imported.equals(RS))continue;
                int start=Math.toIntExact(positions.getStartPosition(unit,entry));
                int end=Math.toIntExact(positions.getEndPosition(unit,entry));
                if(start<0||end<=start||end>before.length()||!before.substring(start,end).equals(OLD_IMPORT))return Optional.empty();
                if(end<before.length()&&before.charAt(end)=='\r')end++;
                if(end<before.length()&&before.charAt(end)=='\n')end++;
                edits.add(new Edit(new Span(start,end),""));
            }
            if(edits.size()>1)return Optional.empty();
            new TreePathScanner<Void,Void>() {
                Span span(Tree n) {
                    int a=Math.toIntExact(positions.getStartPosition(unit,n)),b=Math.toIntExact(positions.getEndPosition(unit,n));
                    if(a<0||b<=a||b>before.length())throw new IllegalArgumentException("unmapped tree");
                    return new Span(a,b);
                }
                String text(Span s){return before.substring(s.begin,s.end);}
                @Override public Void visitImport(ImportTree tree,Void v){return null;}
                @Override public Void visitIdentifier(IdentifierTree tree,Void v){
                    if(tree.getName().contentEquals("Registries"))mentions.add(span(tree));return super.visitIdentifier(tree,v);
                }
                @Override public Void visitMemberSelect(MemberSelectTree tree,Void v){
                    if(tree.getIdentifier().contentEquals("Registries"))mentions.add(span(tree));return super.visitMemberSelect(tree,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree tree,Void v){
                    if(tree.getMethodSelect() instanceof MemberSelectTree m&&m.getIdentifier().contentEquals("create")&&
                        tree.getTypeArguments().isEmpty()&&tree.getArguments().size()==2&&tree.getArguments().get(0) instanceof MemberSelectTree f) {
                        Span method=span(m),field=span(f);
                        for(Form form : Form.values()) {
                            if(form.spelled(text(method)) && f.getIdentifier().contentEquals(form.name()) &&
                                (text(field).equals(RS+"."+form.name())||!edits.isEmpty()&&text(field).equals("Registries."+form.name())))
                                sites.add(new Site(form,method,field));
                        }
                    }
                    return super.visitMethodInvocation(tree,v);
                }
            }.scan(unit,null);
        } catch(IllegalArgumentException|ArithmeticException e){return Optional.empty();}
        if(sites.size()!=Form.values().length||sites.stream().map(Site::form).distinct().count()!=Form.values().length||
            mentions.stream().anyMatch(m->sites.stream().noneMatch(s->m.begin>=s.field.begin&&m.end<=s.field.end)))return Optional.empty();
        sites.forEach(s->edits.add(new Edit(s.field,s.form.targetField())));
        edits.sort(Comparator.comparingInt(e->e.removed.begin));
        var out=new StringBuilder();int cursor=0;
        for(var e:edits) {
            if(e.removed.begin<cursor)return Optional.empty();
            out.append(before,cursor,e.removed.begin).append(e.replacement);
            cursor=e.removed.end;
        }
        String after=out.append(before,cursor,before.length()).toString();
        var from=new ArrayList<Probe>();
        var to=new ArrayList<Probe>();
        String raw=sha(before),proposed=sha(after);
        for(var s:sites) {
            String factory=before.substring(s.method.begin,s.method.end),field=before.substring(s.field.begin,s.field.end);
            var signature=List.of(RK,s.form.second);
            from.add(Probe.qualifiedStatic(file,raw,s.method.begin,factory,s.form.factory,"create",signature));
            from.add(Probe.qualifiedStaticField(file,raw,s.field.begin,field,RS,s.form.name()));
            to.add(Probe.qualifiedStatic(file,proposed,mapped(s.method.begin,edits),factory,s.form.factory,"create",signature));
            to.add(Probe.qualifiedStaticField(file,proposed,mapped(s.field.begin,edits),s.form.targetField(),REG,s.form.name()+"_REGISTRY"));
        }
        return Optional.of(new Draft(file,before,after,sites,from,to));
    }

    private static int mapped(int at,List<Edit> edits) {
        int result=at;
        for(var e:edits)if(e.removed.end<=at)result+=e.replacement.length()-(e.removed.end-e.removed.begin);
        return result;
    }

    public static List<Owner> owners(List<Artifact> artifacts,boolean original) {
        List<String> pins=original?ORIGINAL:TARGET;
        if(!artifacts.stream().map(Artifact::sha256).toList().equals(pins))throw new IllegalArgumentException("unpinned canonical registry composition classpath");
        var names=new LinkedHashSet<>(List.of(REG,RK,TK,DR,CODEC,Form.ITEM.leaf,Form.CHUNK_GENERATOR.leaf));
        if(original)names.add(RS);
        return names.stream().map(n->new Owner(n,n.equals(CODEC)?pins.get(1):pins.get(0))).toList();
    }

    public static boolean certifies(Draft d,String source,Result original,Result target) {
        if(!d.before.equals(source)||!covers(d,original,true)||!covers(d,target,false))return false;
        var x=original.exactJavaSourceHashes();var y=target.exactJavaSourceHashes();
        return x.keySet().equals(y.keySet())&&x.entrySet().stream().allMatch(e->e.getKey().equals(d.file)||e.getValue().equals(y.get(e.getKey())));
    }

    private static boolean covers(Draft d,Result result,boolean original) {
        List<String> pins=original?ORIGINAL:TARGET;
        var probes=original?d.original:d.target;
        if(!result.effectiveJavaRoots().equals(List.of(ROOT))||!result.orderedClasspathArtifactSha256().equals(pins)||
            !sha(original?d.before:d.after).equals(result.exactJavaSourceHashes().get(d.file))||
            result.proven().size()!=probes.size())return false;
        for(int i=0;i<probes.size();i++) {
            Probe q=probes.get(i);Form form=d.sites.get(i/2).form;
            if(result.proven().stream().noneMatch(p->p.site().equals(q)&&p.authenticatedOwnerJarSha256().equals(pins.get(0))&&
                p.erasedReturnOrFieldType().equals(q.method()?form.factory:RK)&&
                (q.method()||p.fullyPinnedNominalType().filter(form.nativeNominal()::equals).isPresent())))return false;
        }
        return true;
    }
}
