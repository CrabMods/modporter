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

public final class Forge1192ReviewedChunkCodecRegister {
    private static final String ROOT="src/main/java", REG="net.minecraft.core.Registry", RS="net.minecraft.core.registries.Registries",
        RK="net.minecraft.resources.ResourceKey", DR="net.minecraftforge.registries.DeferredRegister", CODEC="com.mojang.serialization.Codec";
    private static final String OLD_IMPORT="import "+RS+";";
    private static final String JSR="766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7";
    private static final List<String> ORIGINAL=List.of("5a27e6611b3dec5c85f210f9eefaf9564571c77989ea5e418c078f70a8eb368c",
        "6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef",JSR);
    private static final List<String> TARGET=List.of("4d8e6bbf9b409ebfc9c8191866dcc464d75a0abe125dee96be3a11acc1b63a28",
        "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d",JSR);
    private static final Map<String,String> ROLES=Map.of("CHUNK_GENERATOR","net.minecraft.world.level.chunk.ChunkGenerator");
    private Forge1192ReviewedChunkCodecRegister(){}
    private record Span(int a,int b){}
    private record Site(String role,Span factory,Span field){}
    private record Edit(Span removed,String replacement){}
    public static final class Draft {
        private final String file, before, after;
        private final List<Site> sites;
        private final List<Probe> from,to;
        private Draft(String file,String before,String after,List<Site> sites,List<Probe> from,List<Probe> to){
            this.file=file;this.before=before;this.after=after;this.sites=List.copyOf(sites);
            this.from=List.copyOf(from);this.to=List.copyOf(to);
        }
        public String forTargetCompilerOnly(){return after;}
        public List<Probe> originalProbes(){return from;}
        public List<Probe> targetProbes(){return to;}
    }
    private static String sha(String s){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public static Optional<Draft> analyze(String path,String before)throws IOException {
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
                        if(ROLES.containsKey(r)&&(text(m).equals(DR+".create")||text(m).equals("DeferredRegister.create"))&&
                            (text(a).equals(RS+"."+r)||!edits.isEmpty()&&text(a).equals("Registries."+r)))sites.add(new Site(r,m,a));
                    }
                    return super.visitMethodInvocation(n,v);
                }
            }.scan(unit,null);
        }catch(IllegalArgumentException|ArithmeticException e){return Optional.empty();}
        if(sites.size()!=1||other.stream().anyMatch(r->sites.stream().noneMatch(s->r.a>=s.field.a&&r.b<=s.field.b)))return Optional.empty();
        sites.forEach(s->edits.add(new Edit(s.field,REG+"."+s.role+"_REGISTRY")));
        edits.sort(Comparator.comparingInt(e->e.removed.a));
        var out=new StringBuilder();int cursor=0;
        for(var e:edits){if(e.removed.a<cursor)return Optional.empty();out.append(before,cursor,e.removed.a).append(e.replacement);cursor=e.removed.b;}
        String after=out.append(before,cursor,before.length()).toString();
        List<Probe> from=new ArrayList<>(),to=new ArrayList<>();
        for(var s:sites){
            String factory=before.substring(s.factory.a,s.factory.b),field=before.substring(s.field.a,s.field.b);
            from.add(Probe.qualifiedStatic(path,sha(before),s.factory.a,factory,DR,"create",List.of(RK,"java.lang.String")));
            from.add(Probe.qualifiedStaticField(path,sha(before),s.field.a,field,RS,s.role));
            to.add(Probe.qualifiedStatic(path,sha(after),mapped(s.factory.a,edits),factory,DR,"create",List.of(RK,"java.lang.String")));
            to.add(Probe.qualifiedStaticField(path,sha(after),mapped(s.field.a,edits),REG+"."+s.role+"_REGISTRY",REG,s.role+"_REGISTRY"));
        }
        return Optional.of(new Draft(path,before,after,sites,from,to));
    }
    private static int mapped(int at,List<Edit> edits){
        int out=at;for(var e:edits)if(e.removed.b<=at)out+=e.replacement.length()-(e.removed.b-e.removed.a);return out;
    }
    public static List<Owner> owners(Draft d,List<Artifact> artifacts,boolean modern){
        var cp=modern?ORIGINAL:TARGET;
        if(!artifacts.stream().map(Artifact::sha256).toList().equals(cp))throw new IllegalArgumentException("unpinned ChunkGenerator codec registration classpath");
        var types=new LinkedHashSet<>(List.of(REG,RK,DR,CODEC));if(modern)types.add(RS);
        d.sites.forEach(s->types.add(ROLES.get(s.role)));
        return types.stream().map(n->new Owner(n,n.equals(CODEC)?cp.get(1):cp.get(0))).toList();
    }
    /** Certify the exact source and target registrations against their whole Java graphs. */
    public static boolean certifies(Draft d,String source,Result a,Result b){
        if(!d.before.equals(source)||!covers(d,a,true)||!covers(d,b,false))return false;
        var x=a.exactJavaSourceHashes();var y=b.exactJavaSourceHashes();
        return x.keySet().equals(y.keySet())&&x.entrySet().stream().allMatch(e->e.getKey().equals(d.file)||e.getValue().equals(y.get(e.getKey())));
    }
    private static boolean covers(Draft d,Result x,boolean modern){
        var cp=modern?ORIGINAL:TARGET;var probes=modern?d.from:d.to;
        if(!x.effectiveJavaRoots().equals(List.of(ROOT))||!x.orderedClasspathArtifactSha256().equals(cp)
           ||!sha(modern?d.before:d.after).equals(x.exactJavaSourceHashes().get(d.file))||x.proven().size()!=probes.size())return false;
        for(int i=0;i<probes.size();i++){
            final Probe q=probes.get(i);
            final String nominal=RK+"<"+REG+"<"+CODEC+"<? extends "+ROLES.get(d.sites.get(i/2).role)+">>>";
            if(x.proven().stream().noneMatch(p->p.site().equals(q)&&p.authenticatedOwnerJarSha256().equals(cp.get(0))
               &&p.erasedReturnOrFieldType().equals(q.method()?DR:RK)
               &&(q.method()||p.fullyPinnedNominalType().filter(nominal::equals).isPresent())))return false;
        }
        return true;
    }
}
