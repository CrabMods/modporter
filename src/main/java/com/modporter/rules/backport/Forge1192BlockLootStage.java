package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Result;
import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.lang.model.element.Modifier;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/**
 * Conservative compiler staging of the direct stock slab-builder slice.
 * It deliberately refuses public/protected provider ABI, arbitrary known-block
 * queries, other callbacks and non-stock/future feature sets. No ordinary Apply
 * until the entire owning emitted loot-provider contract is witnessed.
 */
final class Forge1192BlockLootStage {
    static final String OLD="net.minecraft.data.loot.BlockLootSubProvider";
    static final String TARGET="com.modporter.compat.loot.forge1192.ScopedBlockLoot1192";
    private static final String FLAG="net.minecraft.world.flag.FeatureFlags";
    private static final String REGISTRY="net.minecraft.world.flag.FeatureFlagRegistry";
    private static final String BLOCKS="net.minecraft.world.level.block.Blocks";
    private static final String BLOCK="net.minecraft.world.level.block.Block";
    private static final String RESISTANT="java.util.Set<net.minecraft.world.item.Item>";
    private record Edit(int from,int to,String text) {}
    record Draft(String file,String source,String output,List<Probe> sourceProbes,List<Probe> targetProbes) {
        Draft { sourceProbes=List.copyOf(sourceProbes);targetProbes=List.copyOf(targetProbes); }
        void checkCompiler(Result original, Result target) {
            require(original.exactJavaSourceHashes().equals(Map.of(file,hash(source))) &&
                target.exactJavaSourceHashes().equals(Map.of(file,hash(output))) &&
                original.proven().stream().map(p->p.site()).toList().equals(sourceProbes) &&
                target.proven().stream().map(p->p.site()).toList().equals(targetProbes),
                "Closed block-loot compiler proof differs from staged output");
        }
    }

    static Draft stage(String path,String source) throws IOException {
        require(path.matches("src/main/java/(?:[A-Za-z_$][A-Za-z0-9_$]*/)+[A-Za-z_$][A-Za-z0-9_$]*\\.java") &&
            source.length()<=64_000 && !source.contains("\\u"),"Out-of-scope Java source");
        var compiler=ToolProvider.getSystemJavaCompiler();
        var file=new SimpleJavaFileObject(URI.create("mem:///"+path),javax.tools.JavaFileObject.Kind.SOURCE) {
            public CharSequence getCharContent(boolean ignore){return source;}
        };
        try(var fm=compiler.getStandardFileManager(null,Locale.ROOT,StandardCharsets.UTF_8)){
            var task=(JavacTask)compiler.getTask(null,fm,null,List.of("--release","17","-proc:none"),null,List.of(file));
            var u=task.parse().iterator().next();
            var positions=Trees.instance(task).getSourcePositions();
            java.util.function.ToIntFunction<Tree> begin=n->(int)positions.getStartPosition(u,n);
            java.util.function.ToIntFunction<Tree> end=n->(int)positions.getEndPosition(u,n);
            java.util.function.Function<Tree,String> raw=n->source.substring(begin.applyAsInt(n),end.applyAsInt(n));
            require(u.getImports().isEmpty() && u.getPackageName()!=null && u.getTypeDecls().size()==1 &&
                u.getTypeDecls().get(0) instanceof ClassTree,"Expected one canonical direct block loot class");
            var type=(ClassTree)u.getTypeDecls().get(0);
            require(type.getKind()==Tree.Kind.CLASS && type.getModifiers().getFlags().equals(Set.of(Modifier.FINAL)) &&
                type.getModifiers().getAnnotations().isEmpty() && type.getExtendsClause()!=null &&
                type.getExtendsClause().toString().equals(OLD) && type.getImplementsClause().isEmpty() &&
                type.getTypeParameters().isEmpty() && type.getMembers().size()==3 &&
                path.equals("src/main/java/"+u.getPackageName().toString().replace('.','/')+"/"+type.getSimpleName()+".java"),
                "Public/open/foreign BlockLoot provider ABI or unknown members");
            var edits=new ArrayList<Edit>();
            var orig=new ArrayList<Probe>();
            String sha=hash(source);
            var seen=new LinkedHashSet<String>();
            var known=new ArrayList<String>();
            require(type.getMembers().stream().allMatch(n->n instanceof MethodTree),"Unknown block-loot declarations");
            var methods=type.getMembers().stream().map(n->(MethodTree)n).toList();
            var ctor=methods.stream().filter(m->m.getName().contentEquals("<init>")).findFirst().orElseThrow();
            require(ctor.getModifiers().getFlags().isEmpty() && ctor.getModifiers().getAnnotations().isEmpty() &&
                ctor.getParameters().size()==1 && ctor.getParameters().get(0).getType().toString().equals(RESISTANT) &&
                ctor.getBody().getStatements().size()==1,"Public constructor or unsupported resistance input");
            var arg=ctor.getParameters().get(0).getName().toString();
            var sup=call(ctor.getBody().getStatements().get(0));
            require(sup.getMethodSelect().toString().equals("super") && sup.getArguments().size()==2 &&
                sup.getArguments().get(0) instanceof IdentifierTree &&
                sup.getArguments().get(0).toString().equals(arg) &&
                sup.getArguments().get(1) instanceof MethodInvocationTree,"Expected direct reviewed super constructor");
            var all=(MethodInvocationTree)sup.getArguments().get(1);
            require(all.getArguments().isEmpty() && all.getMethodSelect() instanceof MemberSelectTree &&
                all.getMethodSelect().toString().equals(FLAG+".REGISTRY.allFlags"),"Custom feature registry/flags are out of scope");
            var reg=((MemberSelectTree)all.getMethodSelect()).getExpression();
            orig.add(Probe.qualifiedStaticField(path,sha,begin.applyAsInt(reg),raw.apply(reg),FLAG,"REGISTRY"));
            var method=all.getMethodSelect();
            orig.add(new Probe(path,sha,begin.applyAsInt(method),end.applyAsInt(method),raw.apply(method),
                REGISTRY,"allFlags",true,false,List.of()));
            edits.add(new Edit(begin.applyAsInt(type.getExtendsClause()),end.applyAsInt(type.getExtendsClause()),TARGET));
            edits.add(new Edit(end.applyAsInt(sup.getArguments().get(0)),end.applyAsInt(all),""));

            var gen=one(methods,"generate","void");
            for(var stmt:gen.getBody().getStatements()){
                var add=call(stmt);
                require(add.getMethodSelect().toString().equals("this.add") && add.getArguments().size()==2 &&
                    add.getArguments().get(1) instanceof MemberReferenceTree,"Unsupported provider callback");
                var block=add.getArguments().get(0);
                require(block instanceof MemberSelectTree m && m.getExpression().toString().equals(BLOCKS)
                    && m.getIdentifier().toString().endsWith("_SLAB") && seen.add(block.toString()),
                    "Expected distinct stock slab keys");
                orig.add(Probe.qualifiedStaticField(path,sha,begin.applyAsInt(block),raw.apply(block),
                    BLOCKS,((MemberSelectTree)block).getIdentifier().toString()));
                var ref=add.getArguments().get(1);
                require(raw.apply(ref).equals("this::createSlabItemTable"),"Noncanonical or overridden slab reference");
                orig.add(Probe.boundThisMethodReference(path,sha,begin.applyAsInt(ref),OLD,"createSlabItemTable",List.of(BLOCK)));
                edits.add(new Edit(begin.applyAsInt(ref),end.applyAsInt(ref),"this::scopedSlab"));
            }
            var registry=one(methods,"getKnownBlocks","Iterable<"+BLOCK+">");
            require(registry.getBody().getStatements().size()==1 &&
                registry.getBody().getStatements().get(0) instanceof ReturnTree r &&
                r.getExpression() instanceof MethodInvocationTree,"Known blocks must be the declared closed list");
            var list=(MethodInvocationTree)((ReturnTree)registry.getBody().getStatements().get(0)).getExpression();
            require(list.getMethodSelect().toString().equals("java.util.List.of"),"Unknown registered block closure");
            for(var block:list.getArguments()){
                require(block instanceof MemberSelectTree,"Unknown registered block role");
                known.add(block.toString());
                orig.add(Probe.qualifiedStaticField(path,sha,begin.applyAsInt(block),raw.apply(block),BLOCKS,
                    ((MemberSelectTree)block).getIdentifier().toString()));
            }
            require(!seen.isEmpty() && seen.size()<=32 && known.equals(List.copyOf(seen)),
                "Unknown order, duplicate block or missing native output");
            for(var e:edits) require(e.from()>=0 && e.from()<=e.to() && e.to()<=source.length(),"Invalid source span");
            edits.sort(Comparator.comparingInt(Edit::from).reversed());
            StringBuilder out=new StringBuilder(source);
            int prev=source.length();
            for(var e:edits){require(e.to()<=prev,"Overlapping edit");out.replace(e.from(),e.to(),e.text());prev=e.from();}
            String rendered=out.toString();
            var target=new ArrayList<Probe>();
            for(int at=rendered.indexOf("this::scopedSlab");at>=0;at=rendered.indexOf("this::scopedSlab",at+1))
                target.add(Probe.boundThisMethodReference(path,hash(rendered),at,TARGET,"scopedSlab",List.of(BLOCK)));
            return new Draft(path,source,rendered,orig,target);
        }
    }
    private static MethodTree one(List<MethodTree> methods,String name,String returnType){
        var m=methods.stream().filter(x->x.getName().contentEquals(name)).findFirst().orElseThrow();
        require(m.getModifiers().getFlags().equals(Set.of(Modifier.PROTECTED)) && m.getModifiers().getAnnotations().size()==1 &&
            m.getModifiers().getAnnotations().get(0).getAnnotationType().toString().equals("Override") &&
            m.getBody()!=null && m.getReturnType().toString().equals(returnType) && m.getParameters().isEmpty(),
            "Unclosed ordinary provider override");
        return m;
    }
    private static MethodInvocationTree call(StatementTree stmt){
        require(stmt instanceof ExpressionStatementTree e && e.getExpression() instanceof MethodInvocationTree,"Expected native method expression");
        return (MethodInvocationTree)((ExpressionStatementTree)stmt).getExpression();
    }
    private static String hash(String source) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    private static void require(boolean b,String why){if(!b)throw new IllegalArgumentException(why);}
}
