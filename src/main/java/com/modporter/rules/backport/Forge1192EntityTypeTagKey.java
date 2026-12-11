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

public final class Forge1192EntityTypeTagKey {
    private static final String ROOT="src/main/java", REG="net.minecraft.core.Registry", RS="net.minecraft.core.registries.Registries",
        RK="net.minecraft.resources.ResourceKey", RL="net.minecraft.resources.ResourceLocation", TK="net.minecraft.tags.TagKey";
    private static final String OLD_IMPORT="import "+RS+";";
    private static final String ENTITY="net.minecraft.world.entity.EntityType";
    private static final String STRUCTURE="net.minecraft.world.level.levelgen.structure.Structure";
    public enum Scope {
        ENTITY_TYPE(ENTITY,ENTITY+"<?>"), STRUCTURE(Forge1192EntityTypeTagKey.STRUCTURE,Forge1192EntityTypeTagKey.STRUCTURE);
        final String owner, nominal;
        Scope(String owner,String nominal){this.owner=owner;this.nominal=RK+"<"+REG+"<"+nominal+">>";}
    }
    private Forge1192EntityTypeTagKey(){}
    private record Span(int a,int b){}
    private record Site(String role,Span factory,Span field){}
    private record Edit(Span removed,String replacement){}
    public static final class Draft {
        private final String after;
        private final List<Probe> from,to;
        private final int line;
        private Draft(String after,List<Probe> from,List<Probe> to,int line){
            this.after=after;this.from=List.copyOf(from);this.to=List.copyOf(to);this.line=line;
        }
        public String target(){return after;}
        public List<Probe> original(){return from;}
        public List<Probe> legacy(){return to;}
        public int firstLine(){return line;}
    }
    private static String sha(String s){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static Optional<Draft> analyze(String path,String before,Scope scope)throws IOException {
        if(!path.matches("src/main/java/(?:[A-Za-z0-9_$]+/)*[A-Za-z0-9_$]+[.]java")||before.length()>256000||before.contains("\\u"))return Optional.empty();
        var compiler=ToolProvider.getSystemJavaCompiler();if(compiler==null)return Optional.empty();
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var file=new SimpleJavaFileObject(URI.create("string:///Probe.java"),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignored){return before;}
        };
        var sites=new ArrayList<Site>();var other=new ArrayList<Span>();var edits=new ArrayList<Edit>();
        try(var manager=compiler.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)){
            var task=(JavacTask)compiler.getTask(null,manager,diagnostics,List.of("--release","17","-proc:none"),null,List.of(file));
            var unit=task.parse().iterator().next();
            if(diagnostics.getDiagnostics().stream().anyMatch(d->d.getKind()==Diagnostic.Kind.ERROR))return Optional.empty();
            var positions=Trees.instance(task).getSourcePositions();
            for(var i:unit.getImports()){
                String q=i.getQualifiedIdentifier().toString();
                if(i.isStatic()&&q.startsWith(RS+"."))return Optional.empty();
                if(i.isStatic()||!q.equals(RS))continue;
                int a=Math.toIntExact(positions.getStartPosition(unit,i)),b=Math.toIntExact(positions.getEndPosition(unit,i));
                if(a<0||b<=a||b>before.length()||!before.substring(a,b).equals(OLD_IMPORT))return Optional.empty();
                if(b<before.length()&&before.charAt(b)=='\r')b++;
                if(b<before.length()&&before.charAt(b)=='\n')b++;
                edits.add(new Edit(new Span(a,b),""));
            }
            if(edits.size()>1)return Optional.empty();
            new TreePathScanner<Void,Void>(){
                Span span(Tree n){int a=Math.toIntExact(positions.getStartPosition(unit,n)),b=Math.toIntExact(positions.getEndPosition(unit,n));
                    if(a<0||b<=a||b>before.length())throw new IllegalArgumentException("unmapped source");return new Span(a,b);}
                String text(Span s){return before.substring(s.a,s.b);}
                @Override public Void visitImport(ImportTree n,Void v){return null;}
                @Override public Void visitIdentifier(IdentifierTree n,Void v){
                    if(n.getName().contentEquals("Registries"))other.add(span(n));return super.visitIdentifier(n,v);}
                @Override public Void visitMemberSelect(MemberSelectTree n,Void v){
                    if(n.getIdentifier().contentEquals("Registries"))other.add(span(n));return super.visitMemberSelect(n,v);}
                @Override public Void visitMethodInvocation(MethodInvocationTree n,Void v){
                    if(n.getMethodSelect() instanceof MemberSelectTree call&&call.getIdentifier().contentEquals("create")&&
                       n.getTypeArguments().isEmpty()&&n.getArguments().size()==2&&n.getArguments().get(0) instanceof MemberSelectTree f){
                        Span m=span(call), a=span(f);String r=f.getIdentifier().toString();
                        if(r.equals(scope.name())&&(text(m).equals(TK+".create")||text(m).equals("TagKey.create"))&&
                            (text(a).equals(RS+"."+r)||!edits.isEmpty()&&text(a).equals("Registries."+r)))sites.add(new Site(r,m,a));
                    }
                    return super.visitMethodInvocation(n,v);
                }
            }.scan(unit,null);
        }catch(IllegalArgumentException|ArithmeticException e){return Optional.empty();}
        if(sites.isEmpty()||sites.size()>16||other.stream().anyMatch(r->sites.stream().noneMatch(s->r.a>=s.field.a&&r.b<=s.field.b)))return Optional.empty();
        sites.forEach(s->edits.add(new Edit(s.field,REG+"."+s.role+"_REGISTRY")));
        edits.sort(Comparator.comparingInt(e->e.removed.a));
        var out=new StringBuilder();int cursor=0;
        for(var e:edits){if(e.removed.a<cursor)return Optional.empty();out.append(before,cursor,e.removed.a).append(e.replacement);cursor=e.removed.b;}
        String after=out.append(before,cursor,before.length()).toString();
        List<Probe> from=new ArrayList<>(),to=new ArrayList<>();
        for(var s:sites){
            String factory=before.substring(s.factory.a,s.factory.b),field=before.substring(s.field.a,s.field.b);
            from.add(Probe.qualifiedStatic(path,sha(before),s.factory.a,factory,TK,"create",List.of(RK,RL)));
            from.add(Probe.qualifiedStaticField(path,sha(before),s.field.a,field,RS,s.role));
            to.add(Probe.qualifiedStatic(path,sha(after),mapped(s.factory.a,edits),factory,TK,"create",List.of(RK,RL)));
            to.add(Probe.qualifiedStaticField(path,sha(after),mapped(s.field.a,edits),REG+"."+s.role+"_REGISTRY",REG,s.role+"_REGISTRY"));
        }
        return Optional.of(new Draft(after,from,to,1+(int)before.substring(0,sites.get(0).factory.a).chars().filter(x->x=='\n').count()));
    }
    private static int mapped(int at,List<Edit> edits){
        int out=at;for(var e:edits)if(e.removed.b<=at)out+=e.replacement.length()-(e.removed.b-e.removed.a);return out;
    }
    public static Draft stage(String file,String source)throws IOException {
        return stage(file,source,Scope.ENTITY_TYPE);
    }
    public static Draft stage(String file,String source,Scope scope)throws IOException {
        return analyze(file,source,scope).orElseThrow(()->new IllegalArgumentException("No closed exact "+scope.name()+" tag factory"));
    }
    public static List<Owner> owners(List<Artifact> artifacts,boolean legacy){
        return owners(artifacts,legacy,Scope.ENTITY_TYPE);
    }
    public static List<Owner> owners(List<Artifact> artifacts,boolean legacy,Scope scope){
        var types=new LinkedHashSet<>(List.of(REG,RK,TK,scope.owner));if(!legacy)types.add(RS);
        return types.stream().map(n->new Owner(n,artifacts.get(0).sha256())).toList();
    }
    public static boolean complete(List<SpanProof> proofs,List<Probe> sites) {
        return complete(proofs,sites,Scope.ENTITY_TYPE);
    }
    public static boolean complete(List<SpanProof> proofs,List<Probe> sites,Scope scope) {
        return proofs.size()==sites.size()&&proofs.stream().allMatch(x->sites.contains(x.site())&&
            x.erasedReturnOrFieldType().equals(x.site().method()?TK:RK)&&
            (x.site().method()||x.fullyPinnedNominalType().filter(scope.nominal::equals).isPresent()));
    }
}
