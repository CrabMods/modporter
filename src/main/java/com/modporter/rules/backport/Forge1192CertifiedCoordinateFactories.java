package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Result;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.SpanProof;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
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
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/** Private unregistered coordinate factory/constructor draft. No file writes. */
public final class Forge1192CertifiedCoordinateFactories {
    private static final String ROOT = "src/main/java";
    private static final String BLOCK = "net.minecraft.core.BlockPos";
    private static final String POSITION = "net.minecraft.core.Position";
    private static final String SDK_FROM = "72b7831c02dcb4b13beb4efdf7c91b2a086394d23291a3b4b6f1ec525a8e1345";
    private static final String SDK_TO = "7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53";
    private static final String JSR305 = "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7";
    private static final List<String> POSITION_ARG = List.of(POSITION);
    private static final List<String> TRIPLE_ARGS = List.of("double","double","double");

    private record Range(int start,int end) {}
    private record Site(Range call,Range method,List<Range> args) {}
    private record Patch(int at,int end,String value) {}

    public static final class Draft {
        private final String path, original, staged;
        private final List<Probe> input, output;

        private Draft(String path,String original,String staged,List<Probe> input,List<Probe> output) {
            this.path=path;
            this.original=original;
            this.staged=staged;
            this.input=List.copyOf(input);
            this.output=List.copyOf(output);
        }
        public List<Probe> inputQueries(){return input;}
        public List<Probe> outputQueries(){return output;}
        public String stagedForTargetCompiler(){return staged;}
    }

    private Forge1192CertifiedCoordinateFactories() {}

    private static String sha(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    // Cast contexts are not equivalent to invocation contexts for Java poly expressions.
    // Until argument subtrees have their own pairwise binding proof, do not change
    // the target typing of calls, lambdas, conditionals, switch expressions or new.
    private static boolean standaloneArgument(Tree tree) {
        return switch (tree.getKind()) {
            case IDENTIFIER, BOOLEAN_LITERAL, CHAR_LITERAL, INT_LITERAL, LONG_LITERAL,
                 FLOAT_LITERAL, DOUBLE_LITERAL, STRING_LITERAL, NULL_LITERAL -> true;
            case PARENTHESIZED -> standaloneArgument(((ParenthesizedTree) tree).getExpression());
            case MEMBER_SELECT -> standaloneArgument(((MemberSelectTree) tree).getExpression());
            default -> false;
        };
    }

    public static Optional<Draft> analyze(String path,String source) throws IOException {
        if (!path.startsWith(ROOT+"/") || !path.endsWith(".java") || path.contains("..") ||
            path.indexOf('\\')>=0 || source.length() > 256_000) return Optional.empty();
        var compiler=ToolProvider.getSystemJavaCompiler();
        if(compiler==null)return Optional.empty();
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var in=new SimpleJavaFileObject(URI.create("string:///Probe.java"),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignored){return source;}
        };
        var all=new ArrayList<Site>();
        boolean[] unsupportedArgument={false};
        try(var files=compiler.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)){
            var task=(JavacTask)compiler.getTask(null,files,diagnostics,List.of("--release","17","-proc:none"),null,List.of(in));
            var tree=task.parse().iterator().next();
            if(diagnostics.getDiagnostics().stream().anyMatch(e->e.getKind()==Diagnostic.Kind.ERROR))return Optional.empty();
            var trees=Trees.instance(task);
            new TreePathScanner<Void,Void>(){
                Range range(Tree node){
                    long start=trees.getSourcePositions().getStartPosition(tree,node);
                    long end=trees.getSourcePositions().getEndPosition(tree,node);
                    if(start<0||end<=start||end>source.length())throw new IllegalArgumentException("unstable parser range");
                    return new Range((int)start,(int)end);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree node,Void unused) {
                    if(node.getMethodSelect() instanceof MemberSelectTree select &&
                        select.getIdentifier().contentEquals("containing") && node.getTypeArguments().isEmpty() &&
                        (node.getArguments().size()==1||node.getArguments().size()==3)){
                        Range method=range(select);
                        String token=source.substring(method.start,method.end);
                        if(token.equals("BlockPos.containing") || token.equals(BLOCK+".containing")) {
                            if (node.getArguments().stream().allMatch(Forge1192CertifiedCoordinateFactories::standaloneArgument))
                                all.add(new Site(range(node),method,node.getArguments().stream().map(this::range).toList()));
                            else unsupportedArgument[0]=true;
                        }
                    }
                    return super.visitMethodInvocation(node,unused);
                }
            }.scan(tree,null);
        } catch(IllegalArgumentException e) {return Optional.empty();}
        if(unsupportedArgument[0]||all.isEmpty()||all.size()>128)return Optional.empty();
        all.sort(Comparator.comparingInt(s->s.call.start));
        StringBuilder out=new StringBuilder();
        List<Probe> input=new ArrayList<>();
        List<Range> rewritten=new ArrayList<>();
        int end=0;
        String inputSha=sha(source);
        for(Site s:all){
            if(s.call.start<end||s.call.start!=s.method.start)return Optional.empty();
            out.append(source,end,s.call.start);
            int at=out.length();
            List<String> descriptor=s.args.size()==1?POSITION_ARG:TRIPLE_ARGS;
            String selector=source.substring(s.method.start,s.method.end);
            input.add(Probe.qualifiedStatic(path,inputSha,s.method.start,selector,BLOCK,"containing",descriptor));
            StringBuilder emit=new StringBuilder(source.substring(s.call.start,s.call.end));
            List<Patch> edits=new ArrayList<>();
            edits.add(new Patch(0,s.method.end-s.call.start,"new "+BLOCK));
            for(Range arg:s.args){
                String type=s.args.size()==1?POSITION:"double";
                edits.add(new Patch(arg.start-s.call.start,arg.start-s.call.start,"("+type+") ("));
                edits.add(new Patch(arg.end-s.call.start,arg.end-s.call.start,")"));
            }
            edits.sort(Comparator.comparingInt(Patch::at).reversed());
            for(Patch p:edits)emit.replace(p.at,p.end,p.value);
            out.append(emit);
            rewritten.add(new Range(at,out.length()));
            end=s.call.end;
        }
        String staged=out.append(source,end,source.length()).toString();
        String afterSha=sha(staged);
        List<Probe> target=new ArrayList<>();
        for(int i=0;i<rewritten.size();i++){
            Range r=rewritten.get(i);
            target.add(Probe.constructor(path,afterSha,r.start,staged.substring(r.start,r.end),BLOCK,input.get(i).erasedParameters()));
        }
        return Optional.of(new Draft(path,source,staged,input,target));
    }

    public static Optional<String> release(Draft d,String exactCurrentSource,Result source,Result target) {
        if(!d.original.equals(exactCurrentSource)||!scope(d,source,d.original,SDK_FROM)
            ||!scope(d,target,d.staged,SDK_TO)||!all(d.input,source.proven(),SDK_FROM)
            ||!all(d.output,target.proven(),SDK_TO))return Optional.empty();
        var original=source.exactJavaSourceHashes();
        var staged=target.exactJavaSourceHashes();
        if(!original.keySet().equals(staged.keySet())||original.entrySet().stream().anyMatch(e->
            !e.getKey().equals(d.path)&&!e.getValue().equals(staged.get(e.getKey()))))return Optional.empty();
        return Optional.of(d.staged);
    }
    private static boolean scope(Draft d,Result snapshot,String text,String sdk){
        return List.of(ROOT).equals(snapshot.effectiveJavaRoots())&&
            List.of(sdk,JSR305).equals(snapshot.orderedClasspathArtifactSha256())&&
            sha(text).equals(snapshot.exactJavaSourceHashes().get(d.path));
    }
    private static boolean all(List<Probe> queries,List<SpanProof> stamps,String sdk){
        return queries.stream().allMatch(q->stamps.stream().anyMatch(p->
            p.site().equals(q)&&p.authenticatedOwnerJarSha256().equals(sdk)&&p.erasedReturnOrFieldType().equals(BLOCK)));
    }
}
