package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.*;

/** Recover the older native bonemeal predicate descriptor without deleting the authored public reader API. */
public final class Forge1192ConstantBonemealBridge {
    private static final String READ = "net.minecraft.world.level.LevelReader";
    private static final String GET = "net.minecraft.world.level.BlockGetter";
    private static final String BLOCK = "net.minecraft.world.level.block.state.BlockState";
    private static final String POS = "net.minecraft.core.BlockPos";
    private static final String NATIVE = "net.minecraft.world.level.block.BonemealableBlock";
    private static final String METHOD = "isValidBonemealTarget";
    private static final List<String> PINNED = List.of(READ, GET, BLOCK, POS, NATIVE);
    private Forge1192ConstantBonemealBridge() {}

    public record Plan(String output, String owner, boolean result, int line) {}
    private static List<String> args(String first) { return List.of(first, POS, BLOCK, "boolean"); }

    public static Plan draft(String file, String source) throws Exception {
        need(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java") && !source.contains("\\"),
             "Expected one plain attributed bonemeal declaration");
        var tc = ToolProvider.getSystemJavaCompiler();
        need(tc != null, "Full Java compiler required");
        var d = new DiagnosticCollector<JavaFileObject>();
        try (var fm = tc.getStandardFileManager(d, Locale.ROOT, StandardCharsets.UTF_8)) {
            var task = (JavacTask) tc.getTask(null, fm, d, List.of("--release","17","-proc:none"), null,List.of(new Unit(file,source)));
            var unit = task.parse().iterator().next();
            need(unit.getPackageName() != null && unit.getTypeDecls().size() == 1 && unit.getTypeDecls().get(0) instanceof ClassTree,
                 "Expected a single reviewed authored class");
            var type = (ClassTree) unit.getTypeDecls().get(0);
            need(type.getKind() == Tree.Kind.CLASS, "Bonemeal bridge requires an authored class declaration");
            var pos = Trees.instance(task).getSourcePositions();
            var matches = type.getMembers().stream().filter(x -> x instanceof MethodTree m && m.getName().contentEquals(METHOD)).toList();
            need(matches.size() == 1 && d.getDiagnostics().stream().noneMatch(x -> x.getKind() == Diagnostic.Kind.ERROR),
                 "An existing overload, invalid syntax, or missing bonemeal callback is outside the profile");
            var method = (MethodTree) matches.get(0);
            var ann = method.getModifiers().getAnnotations();
            need(ann.size() == 1 && Set.of("Override","java.lang.Override").contains(ann.get(0).getAnnotationType().toString()) &&
                ann.get(0).getArguments().isEmpty() && method.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC)) &&
                method.getParameters().size() == 4 && method.getTypeParameters().isEmpty() && method.getThrows().isEmpty() &&
                method.getBody() != null && method.getBody().getStatements().size() == 1 &&
                method.getBody().getStatements().get(0) instanceof ReturnTree r && r.getExpression() instanceof LiteralTree l &&
                l.getValue() instanceof Boolean,
                "Only the original public native callback whose whole body returns a Boolean literal is supported");
            boolean result=(Boolean)((LiteralTree)((ReturnTree)method.getBody().getStatements().get(0)).getExpression()).getValue();
            int a=(int)pos.getStartPosition(unit,ann.get(0)), b=(int)pos.getEndPosition(unit,ann.get(0));
            need(a>=0 && b>a && b<=source.length(), "Original Override annotation has no exact span");
            String add = """
                @java.lang.Override
                public boolean isValidBonemealTarget(net.minecraft.world.level.BlockGetter $mpGetter, net.minecraft.core.BlockPos $mpPos, net.minecraft.world.level.block.state.BlockState $mpState, boolean $mpClient) {
                    if ($mpGetter == null || $mpGetter instanceof net.minecraft.world.level.LevelReader) {
                        return this.isValidBonemealTarget((net.minecraft.world.level.LevelReader)$mpGetter, $mpPos, $mpState, $mpClient);
                    }
                    return %s;
                }
                """.formatted(result);
            return new Plan(source.substring(0,a)+add+source.substring(b), unit.getPackageName()+"."+type.getSimpleName(),
                result,1+(int)source.substring(0,a).chars().filter(n -> n=='\n').count());
        }
    }

    public static void prove(Map<String, byte[]> frozen, List<Artifact> cp, String file, Plan plan, boolean target) throws Exception {
        verifyJars(cp, true);
        var tc=ToolProvider.getSystemJavaCompiler();
        var d=new DiagnosticCollector<JavaFileObject>();
        try(var fm=tc.getStandardFileManager(d, Locale.ROOT, StandardCharsets.UTF_8)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp.stream().map(Artifact::path).toList());
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            var units = frozen.entrySet().stream().filter(e -> e.getKey().endsWith(".java")).map(e ->
                new Unit(e.getKey(), new String(e.getValue(),StandardCharsets.UTF_8))).toList();
            var task=(JavacTask)tc.getTask(null,fm,d,List.of("--release","17","-proc:none","-implicit:none"),null,units);
            var all=new ArrayList<CompilationUnitTree>();
            task.parse().forEach(all::add);
            task.analyze();
            var failures=d.getDiagnostics().stream().filter(x -> x.getKind()==Diagnostic.Kind.ERROR).toList();
            need(failures.isEmpty(),"Incomplete bonemeal compiler input role: "+
                 failures.stream().limit(2).map(x->x.getMessage(Locale.ROOT)).toList());
            Trees trees=Trees.instance(task); Elements elements=task.getElements(); Types types=task.getTypes();
            TypeElement blockApi=binary(elements,trees,NATIVE);
            TypeElement level=binary(elements,trees,READ), getter=binary(elements,trees,GET);
            binary(elements,trees,POS); binary(elements,trees,BLOCK);
            need(types.isSubtype(level.asType(),getter.asType()),"Native LevelReader/BlockGetter relationship differs");
            TypeElement authored=elements.getTypeElement(plan.owner());
            need(authored!=null && trees.getPath(authored)!=null &&
                trees.getPath(authored).getCompilationUnit().getSourceFile().toUri().equals(URI.create("mem:///"+file)) &&
                authored.getInterfaces().stream().anyMatch(i->i instanceof DeclaredType v && v.asElement().equals(blockApi)),
                "Authored class does not directly implement the exact native bonemeal interface");
            ExecutableElement stock=method(blockApi,types,args(target?GET:READ));
            ExecutableElement retained=method(authored,types,args(READ));
            need(trees.getPath(stock)==null && trees.getPath(retained)!=null,"Wrong native or authored bonemeal method");
            if (!target) {
                need(elements.overrides(retained,stock,authored),"Original declaration does not override the authentic modern callback");
                need(retained.getAnnotationMirrors().size()==1 && retained.getAnnotationMirrors().get(0).getAnnotationType().toString().equals("java.lang.Override"),
                   "Not the platform Override annotation");
            } else {
                ExecutableElement override=method(authored,types,args(GET));
                var tree=trees.getPath(override);
                need(tree!=null && elements.overrides(override,stock,authored) && !elements.overrides(retained,stock,authored),
                    "Both native legacy override and retained public modern signature are required");
                int[] seen={0};
                new TreePathScanner<Void,Void>() {
                    @Override public Void visitMethodInvocation(MethodInvocationTree node,Void none) {
                        need(trees.getElement(getCurrentPath()).equals(retained),
                             "Legacy bridge must virtually invoke the same retained source declaration");
                        seen[0]++;
                        return super.visitMethodInvocation(node,none);
                    }
                }.scan(tree,null);
                need(seen[0]==1,"Legacy bridge must use one virtual call");
            }
            // Other authored source cannot already shadow the target virtual descriptor.
            int[] targetDecls={0};
            for(var unit:all) new TreePathScanner<Void,Void>() {
                @Override public Void visitMethod(MethodTree node,Void none) {
                    var symbol=trees.getElement(getCurrentPath());
                    if(symbol instanceof ExecutableElement e && e.getSimpleName().contentEquals(METHOD) && descriptor(e,types).equals(args(GET)))
                        targetDecls[0]++;
                    return super.visitMethod(node,none);
                }
            }.scan(unit,null);
            need(targetDecls[0]==(target?1:0),"An authored legacy BlockGetter overload intersects the reviewed bridge");
        }
        verifyJars(cp, false);
    }

    private static TypeElement binary(Elements e,Trees t,String name) {
        TypeElement x=e.getTypeElement(name);
        need(x!=null && t.getPath(x)==null && x.getQualifiedName().contentEquals(name),"Unproved binary native role "+name);
        return x;
    }

    private static List<String> descriptor(ExecutableElement e, Types types) {
        return e.getParameters().stream().map(x -> types.erasure(x.asType()).toString()).toList();
    }

    private static ExecutableElement method(TypeElement type,Types types,List<String> formal) {
        var methods=type.getEnclosedElements().stream().filter(x -> x instanceof ExecutableElement e &&
            e.getSimpleName().contentEquals(METHOD) && e.getModifiers().contains(Modifier.PUBLIC) && !e.getModifiers().contains(Modifier.STATIC) &&
            descriptor(e,types).equals(formal) && e.getReturnType().toString().equals("boolean")).map(e -> (ExecutableElement)e).toList();
        need(methods.size()==1,"Missing exact bonemeal declaration "+type+" "+formal);
        return methods.get(0);
    }

    private static void verifyJars(List<Artifact> cp, boolean provenance) throws Exception {
        var unique=new HashSet<java.nio.file.Path>();
        long total=0;
        for(int i=0;i<cp.size();i++){
            var a=cp.get(i); var p=a.path();
            total+=Files.size(p);
            need(Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS) && p.toRealPath().equals(p) &&
                p.getFileName().toString().endsWith(".jar") && unique.add(p) && total<=450_000_000,"Invalid bonemeal compiler classpath role");
            var md=MessageDigest.getInstance("SHA-256");
            try(var f=new DigestInputStream(Files.newInputStream(p),md)){ f.transferTo(OutputStream.nullOutputStream()); }
            need(HexFormat.of().formatHex(md.digest()).equals(a.sha256()),"Bonemeal compiler bytes changed");
            if(provenance)try(var z=new JarFile(p.toFile(),false)){
                need(z.getManifest()==null || z.getManifest().getMainAttributes().getValue("Class-Path")==null,"Compiler role imports an unpinned manifest classpath");
                for(var owner:PINNED){
                    String className=owner.replace('.','/')+".class";
                    int n=0;
                    for(var it=z.entries();it.hasMoreElements();){
                        String name=it.nextElement().getName();
                        if(name.replaceFirst("^META-INF/versions/[0-9]+/","").equals(className)){
                            need(i==0 && name.equals(className),"Shadow of a pinned native bonemeal declaration");
                            n++;
                        }
                    }
                    need(n==(i==0?1:0),"Missing or ambiguous pinned bonemeal declaration");
                }
            }
        }
    }

    private static final class Unit extends SimpleJavaFileObject {
        private final String body;
        Unit(String path,String body){super(URI.create("mem:///"+path),Kind.SOURCE);this.body=body;}
        @Override public CharSequence getCharContent(boolean ignored){return body;}
    }
    private static void need(boolean value,String why){if(!value)throw new IllegalArgumentException(why);}
}
