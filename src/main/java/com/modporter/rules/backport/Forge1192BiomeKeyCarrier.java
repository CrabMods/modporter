package com.modporter.rules.backport;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/** Closed, no-write planning of direct typed resource-key factory inputs only. */
public final class Forge1192BiomeKeyCarrier {
    private static final String OLD="net.minecraft.core.registries.Registries";
    private static final String NEW="net.minecraft.core.Registry";
    private static final String FACTORY="net.minecraft.resources.ResourceKey";
    public record Planned(String before, String expected, List<Forge1192BiomeRoleProof.TypeBindings> required) {}
    private record Edit(int start,int end,String text) {}
    private record Site(int fieldStart, String field, int methodStart, String method,
                        Forge1192BiomeRoleProof.Role role) {}

    private Forge1192BiomeKeyCarrier() {}

    public static Planned stage(String path,String input) throws IOException {
        require(path.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&input.length()<1_000_000,
            "Invalid reviewed Java source carrier");
        var src=new SimpleJavaFileObject(URI.create("string:///"+path),javax.tools.JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return input;}
        };
        var compiler=ToolProvider.getSystemJavaCompiler();
        require(compiler!=null,"Native role proof requires a full JDK");
        var errors=new DiagnosticCollector<javax.tools.JavaFileObject>();
        try(var manager=compiler.getStandardFileManager(errors,null,StandardCharsets.UTF_8)){
            var task=(JavacTask)compiler.getTask(null,manager,errors,List.of("-proc:none","--release","17"),null,List.of(src));
            var parsed=task.parse().iterator();
            require(parsed.hasNext(),"No reviewed Java compilation unit");
            var unit=parsed.next();
            require(!parsed.hasNext()&&errors.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),"Unparsed original Java source");
            var pos=Trees.instance(task).getSourcePositions();
            return stage(path,input,unit,pos);
        }
    }

    private static Planned stage(String path,String input,CompilationUnitTree unit,SourcePositions pos) {
        var importing=unit.getImports().stream().filter(x->!x.isStatic()&&x.getQualifiedIdentifier().toString().equals(OLD)).toList();
        require(importing.size()<=1,"Duplicate native Registries import");
        var occurrences=new ArrayList<Integer>();var chosenSymbols=new ArrayList<Integer>();var sites=new ArrayList<Site>();
        new TreeScanner<Void,Void>(){
            @Override public Void visitIdentifier(IdentifierTree node,Void v){
                if(node.getName().contentEquals("Registries"))occurrences.add(start(node));
                return super.visitIdentifier(node,v);
            }
            @Override public Void visitMemberSelect(MemberSelectTree node,Void v){
                if(node.toString().equals(OLD)&&unit.getImports().stream().noneMatch(x->x.getQualifiedIdentifier()==node))
                    occurrences.add(start(node));
                return super.visitMemberSelect(node,v);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree m,Void v){
                if(m.getArguments().size()!=2 || !(m.getMethodSelect() instanceof MemberSelectTree f) ||
                    !f.getIdentifier().contentEquals("create") || !(m.getArguments().get(0) instanceof MemberSelectTree field))
                    return super.visitMethodInvocation(m,v);
                String methodOwner=f.getExpression().toString(), qualifier=field.getExpression().toString();
                if(!(methodOwner.equals("ResourceKey")||methodOwner.equals(FACTORY))
                    || !(qualifier.equals(OLD)||(!importing.isEmpty()&&qualifier.equals("Registries"))))
                    return super.visitMethodInvocation(m,v);
                var role=role(field.getIdentifier().toString());
                if(role!=null){
                   sites.add(new Site(start(field),text(field),start(f),text(f),role));
                   chosenSymbols.add(start(field.getExpression()));
                }
                return super.visitMethodInvocation(m,v);
            }
            private int start(Tree t){return Math.toIntExact(pos.getStartPosition(unit,t));}
            private String text(Tree t){return input.substring(start(t),Math.toIntExact(pos.getEndPosition(unit,t)));}
        }.scan(unit,null);
        require(!sites.isEmpty()&&sites.size()<=32,"No bounded direct biome ResourceKey.create sites");
        require(occurrences.size()==chosenSymbols.size()&&chosenSymbols.containsAll(occurrences),
            "Original native Registries has other escaping or unsupported uses");
        var edits=new ArrayList<Edit>();
        for(var site:sites)edits.add(new Edit(site.fieldStart,site.fieldStart+site.field.length(),NEW+"."+site.role.targetMember()));
        for(var declaration:importing)
            edits.add(new Edit(Math.toIntExact(pos.getStartPosition(unit,declaration)),Math.toIntExact(pos.getEndPosition(unit,declaration)),""));
        edits.sort(Comparator.comparingInt(Edit::start));
        var result=new StringBuilder();int last=0;
        for(var e:edits){
            require(e.start>=last&&e.end<=input.length(),"Overlapping reviewed biome sites");
            result.append(input,last,e.start).append(e.text);last=e.end;
        }
        result.append(input,last,input.length());
        String projected=result.toString();
        String shaFrom=sha(input),shaTo=sha(projected);
        return new Planned(input,projected,sites.stream().map(site -> Forge1192BiomeRoleProof.bindings(
            site.role,path,shaFrom,site.fieldStart,site.field,site.methodStart,site.method,
            shaTo,shift(edits,site.fieldStart),NEW+"."+site.role.targetMember(),shift(edits,site.methodStart),site.method)).toList());
    }

    private static Forge1192BiomeRoleProof.Role role(String name) {
        for(var r:Forge1192BiomeRoleProof.Role.values())if(r.name().equals(name))return r;
        return null;
    }
    private static int shift(List<Edit> edits,int at) {
        return at+edits.stream().filter(x->x.end<=at).mapToInt(x->x.text.length()-(x.end-x.start)).sum();
    }
    private static String sha(String s) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException ex){throw new AssertionError(ex);}
    }
    private static void require(boolean ok,String reason){if(!ok)throw new IllegalArgumentException(reason);}
}
