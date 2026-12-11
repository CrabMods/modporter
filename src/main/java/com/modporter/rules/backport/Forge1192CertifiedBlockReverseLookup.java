package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Result;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Private scoped static built-in BLOCK reverse lookup draft. Not another general registry mapper. */
public final class Forge1192CertifiedBlockReverseLookup {
    private static final String ROOT = "src/main/java";
    private static final String BUILT_INS = "net.minecraft.core.registries.BuiltInRegistries";
    private static final String REGISTRY = "net.minecraft.core.Registry";
    private static final String DEFAULTED = "net.minecraft.core.DefaultedRegistry";
    private static final String BLOCK = "net.minecraft.world.level.block.Block";
    private static final String LOCATION = "net.minecraft.resources.ResourceLocation";
    private static final String EXACT_TYPE = DEFAULTED + "<" + BLOCK + ">";
    private static final String SOURCE_SDK = "640015baa925f401cef8eda737851d0baebf5d43654e8bd843f48f51d08f6303";
    private static final String TARGET_SDK = "7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53";
    private static final String JSR = "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7";
    private static final String SOURCE_DFU = "6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef";
    private static final String TARGET_DFU = "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d";
    private static final String OLD = "BuiltInRegistries.BLOCK";
    private static final String NEW = REGISTRY+".BLOCK";

    private Forge1192CertifiedBlockReverseLookup() {}

    private record Range(int begin, int end) {}
    private record Site(int fieldBegin, int fieldEnd, int methodEnd) {}
    private record Edit(int oldBegin, int oldEnd, String text) {}
    private record RawProbe(int begin, String field, String method) {}

    public static final class Draft {
        private final String file, original, staged;
        private final List<Probe> originalProbes, targetProbes;
        private Draft(String file, String original, String staged, List<Probe> originalProbes, List<Probe> targetProbes) {
            this.file=file;this.original=original;this.staged=staged;
            this.originalProbes=List.copyOf(originalProbes);this.targetProbes=List.copyOf(targetProbes);
        }
        public String forTargetCompilerOnly(){return staged;}
        public List<Probe> originalProbes(){return originalProbes;}
        public List<Probe> targetProbes(){return targetProbes;}
    }

    private static List<String> cp(boolean original) {
        return original ? List.of(SOURCE_SDK,SOURCE_DFU,JSR) : List.of(TARGET_SDK,TARGET_DFU,JSR);
    }
    private static String sha(String s) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch (java.security.NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }
    private static List<Probe> probes(String file, String text, List<RawProbe> sites, boolean original) {
        String digest=sha(text);
        List<Probe> list=new ArrayList<>();
        for (RawProbe site : sites) {
            list.add(Probe.qualifiedStaticField(file,digest,site.begin,site.field,original?BUILT_INS:REGISTRY,"BLOCK"));
            list.add(new Probe(file,digest,site.begin,site.begin+site.method.length(),site.method,DEFAULTED,
                               "getKey",true,false,List.of("java.lang.Object")));
        }
        return list;
    }
    public static Optional<Draft> analyze(String path,String source) throws IOException {
        if (!path.startsWith(ROOT+"/") || !path.endsWith(".java") || path.contains("..") ||
            path.indexOf('\\')>=0 || source.length()>256_000) return Optional.empty();
        var javac=ToolProvider.getSystemJavaCompiler();
        if (javac==null)return Optional.empty();
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var file=new SimpleJavaFileObject(URI.create("string:///Candidate.java"),JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return source;}
        };
        List<Site> sites=new ArrayList<>();
        List<Range> ownerRefs=new ArrayList<>();
        List<Edit> removedImports=new ArrayList<>();
        try (var manager=javac.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)){
            var task=(JavacTask)javac.getTask(null,manager,diagnostics,List.of("--release","17","-proc:none"),null,List.of(file));
            var unit=task.parse().iterator().next();
            if (diagnostics.getDiagnostics().stream().anyMatch(d->d.getKind()==Diagnostic.Kind.ERROR))return Optional.empty();
            var positions=Trees.instance(task).getSourcePositions();
            for(var i:unit.getImports()) {
                String owner=i.getQualifiedIdentifier().toString();
                if(i.isStatic()&&owner.startsWith(BUILT_INS+"."))return Optional.empty();
                if(i.isStatic() || !owner.equals(BUILT_INS))continue;
                int a=Math.toIntExact(positions.getStartPosition(unit,i)), b=Math.toIntExact(positions.getEndPosition(unit,i));
                if(a<0||b<=a||b>source.length()||!source.substring(a,b).equals("import "+BUILT_INS+";"))
                    return Optional.empty();
                if(b<source.length()&&source.charAt(b)=='\r')b++;
                if(b<source.length()&&source.charAt(b)=='\n')b++;
                removedImports.add(new Edit(a,b,""));
            }
            if(removedImports.size()>1)return Optional.empty();
            new TreePathScanner<Void,Void>() {
                int begin(Tree t){return Math.toIntExact(positions.getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(positions.getEndPosition(unit,t));}
                @Override public Void visitImport(ImportTree node,Void context) { return null; }
                @Override public Void visitIdentifier(IdentifierTree node,Void context) {
                    if(node.getName().contentEquals("BuiltInRegistries"))ownerRefs.add(new Range(begin(node),end(node)));
                    return super.visitIdentifier(node,context);
                }
                @Override public Void visitMemberSelect(MemberSelectTree node,Void context) {
                    if(node.getIdentifier().contentEquals("BuiltInRegistries"))ownerRefs.add(new Range(begin(node),end(node)));
                    return super.visitMemberSelect(node,context);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree node,Void context){
                    if(node.getMethodSelect() instanceof MemberSelectTree method &&
                        method.getIdentifier().contentEquals("getKey") && node.getTypeArguments().isEmpty() &&
                        node.getArguments().size()==1 && method.getExpression() instanceof MemberSelectTree field &&
                        field.getIdentifier().contentEquals("BLOCK")){
                        int a=begin(field),b=end(field),c=end(method);
                        if(a<0||b<=a||c<=b||c>source.length())throw new IllegalArgumentException("Invalid source positions");
                        String token=source.substring(a,b);
                        if ((token.equals(OLD) || token.equals(BUILT_INS+".BLOCK")) &&
                            source.substring(b,c).equals(".getKey")) {
                            if(token.equals(OLD)&&removedImports.isEmpty())
                                throw new IllegalArgumentException("Require exact BuiltInRegistries type import");
                            sites.add(new Site(a,b,c));
                        }
                    }
                    return super.visitMethodInvocation(node,context);
                }
            }.scan(unit,null);
        } catch(IllegalArgumentException|ArithmeticException e){return Optional.empty();}
        if(sites.isEmpty()||sites.size()>128 || ownerRefs.stream().anyMatch(r ->
            sites.stream().noneMatch(s->r.begin>=s.fieldBegin && r.end<=s.fieldEnd))) return Optional.empty();
        List<Edit> edits=new ArrayList<>(removedImports);
        sites.forEach(s->edits.add(new Edit(s.fieldBegin,s.fieldEnd,NEW)));
        edits.sort(Comparator.comparingInt(Edit::oldBegin));
        var text=new StringBuilder();
        int cursor=0;
        List<RawProbe> post=new ArrayList<>();
        for(Edit e:edits){
            if(e.oldBegin<cursor)return Optional.empty();
            text.append(source,cursor,e.oldBegin);
            if(!e.text.isEmpty())post.add(new RawProbe(text.length(),NEW,NEW+".getKey"));
            text.append(e.text);cursor=e.oldEnd;
        }
        String staged=text.append(source,cursor,source.length()).toString();
        sites.sort(Comparator.comparingInt(Site::fieldBegin));
        List<RawProbe> pre=sites.stream().map(s->new RawProbe(s.fieldBegin,
             source.substring(s.fieldBegin,s.fieldEnd),source.substring(s.fieldBegin,s.methodEnd))).toList();
        return Optional.of(new Draft(path,source,staged,probes(path,source,pre,true),probes(path,staged,post,false)));
    }
    public static List<Owner> owners(List<Artifact> artifacts, boolean original){
        List<String> expected=cp(original);
        if(!artifacts.stream().map(Artifact::sha256).toList().equals(expected))
            throw new IllegalArgumentException("BLOCK reverse lookup requires exact scoped ordered artifacts");
        return List.of(original?BUILT_INS:REGISTRY,DEFAULTED,BLOCK).stream().map(n->new Owner(n,expected.get(0))).toList();
    }
    /** Validate a planned source graph only. This class has no writes or CLI integration. */
    public static boolean certifies(Draft d,String exactCurrentSource,Result source,Result target){
        if(!d.original.equals(exactCurrentSource)||!scope(d,source,d.original,true)||!scope(d,target,d.staged,false))return false;
        var before=source.exactJavaSourceHashes();var after=target.exactJavaSourceHashes();
        return before.keySet().equals(after.keySet())&&
             before.entrySet().stream().allMatch(e->e.getKey().equals(d.file)||e.getValue().equals(after.get(e.getKey())))&&
             covers(d.originalProbes,source,true)&&covers(d.targetProbes,target,false);
    }
    private static boolean scope(Draft d,Result result,String s,boolean original){
        return result.effectiveJavaRoots().equals(List.of(ROOT))&&
               result.orderedClasspathArtifactSha256().equals(cp(original))&&sha(s).equals(result.exactJavaSourceHashes().get(d.file));
    }
    private static boolean covers(List<Probe> probes,Result result,boolean original){
        return result.proven().size()==probes.size()&&probes.stream().allMatch(q->result.proven().stream().anyMatch(p->
            p.site().equals(q)&&p.authenticatedOwnerJarSha256().equals(cp(original).get(0))&&
            p.erasedReturnOrFieldType().equals(q.method()?LOCATION:DEFAULTED)&&
            (q.method()||p.fullyPinnedNominalType().filter(EXACT_TYPE::equals).isPresent())));
    }
}

