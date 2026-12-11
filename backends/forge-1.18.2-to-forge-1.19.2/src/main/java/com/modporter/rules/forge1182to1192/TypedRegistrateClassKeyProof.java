package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Review source-bound historic Registrate Class→ResourceKey choices. No executor or source writes. */
public final class TypedRegistrateClassKeyProof {
    private static final String A="com.tterrag.registrate.AbstractRegistrate";
    private static final String ENTRY="com.tterrag.registrate.util.entry.RegistryEntry";
    private static final String SUPPLIER="com.tterrag.registrate.util.nullness.NonNullSupplier";
    private static final String OLD_REGISTRATE="c3cec932f65b3a533d5cec10ab3752cfe8d840cb28877a99e072fa8f28bb9f35";
    private static final String TARGET_REGISTRATE="e0d4c9129459c53273b09a78b14d253cbe3f3e4cd1362ddc961a16446fe77003";
    private static final String TARGET_FORGE="d3a7bf19f214dccbce1bcea3e2fd67ac4d342d519461efcab29dc53d9af301b4";
    private static final String OLD_FORGE="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    private static final String REGISTRY="net.minecraft.core.Registry.";
    private static final Map<String,String> TARGET_KEYS=Map.of(
        "net.minecraft.world.entity.ai.attributes.Attribute","ATTRIBUTE_REGISTRY",
        "net.minecraft.world.item.alchemy.Potion","POTION_REGISTRY");
    private TypedRegistrateClassKeyProof() {}
    /** Mapping selection is deliberately smaller than the historic Registrate overload's type domain. */
    static Optional<String> targetKeyForKnownNativeClass(String oldNativeClass) {
        return Optional.ofNullable(TARGET_KEYS.get(oldNativeClass)).map(field->REGISTRY+field);
    }
    public record Edit(String path,String sourceSha,long start,long end,String before,String after) {}
    public record Plan(List<Edit> edits,List<String> unsupported) {
        public Plan { edits=List.copyOf(edits);unsupported=List.copyOf(unsupported); }
    }
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "nonphysical classpath operand");
        return p;
    }
    private static String sha(byte[] b)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));}
    private static String sha(Path p)throws Exception{var d=MessageDigest.getInstance("SHA-256");try(var f=Files.newInputStream(p)){var b=new byte[65536];for(int read;(read=f.read(b))>=0;)d.update(b,0,read);}return HexFormat.of().formatHex(d.digest());}
    private static String q(Element e){return e instanceof TypeElement t?t.getQualifiedName().toString():"";}
    // A package-like prefix in an expression is reclassified as a value or type
    // when javac finds a nearer declaration. Fully qualified spelling alone is
    // not proof that a generated field access refers to the intended binary.
    static boolean sourceMayShadowPackagePrefix(Trees trees, Elements elements, TreePath site, String prefix) {
        var scope = trees.getScope(site);
        if (scope == null) return true;
        Set<TypeElement> inspected = new HashSet<>();
        for (; scope != null; scope = scope.getEnclosingScope()) {
            for (var element : scope.getLocalElements()) {
                if (canShadowPackagePrefix(element, prefix)) return true;
            }
            var enclosing = scope.getEnclosingClass();
            if (enclosing != null && inspected.add(enclosing)) {
                for (var element : elements.getAllMembers(enclosing)) {
                    if (canShadowPackagePrefix(element, prefix)) return true;
                }
                var pkg = elements.getPackageOf(enclosing).getQualifiedName();
                if (elements.getTypeElement(pkg.length() == 0 ? prefix : pkg + "." + prefix) != null)
                    return true;
            }
        }
        return false;
    }
    private static boolean canShadowPackagePrefix(Element element, String prefix) {
        return element.getSimpleName().contentEquals(prefix) && (element instanceof VariableElement
                || element instanceof TypeElement || element instanceof TypeParameterElement);
    }
    private static boolean binary(Trees t,Element e,String fqn){return fqn.equals(q(e))&&t.getPath(e)==null;}
    private static String erasure(Types model,TypeMirror ty){
        var erased=model.erasure(ty);return erased instanceof DeclaredType n?q(n.asElement()):erased.toString();
    }
    private static boolean descriptor(Types m,ExecutableElement e){
        return e.getParameters().size()==3&&e.getSimpleName().contentEquals("simple")&&
            erasure(m,e.getReturnType()).equals(ENTRY)&&
            erasure(m,e.getParameters().get(0).asType()).equals("java.lang.String")&&
            erasure(m,e.getParameters().get(1).asType()).equals("java.lang.Class")&&
            erasure(m,e.getParameters().get(2).asType()).equals(SUPPLIER);
    }
    private static final class Snapshot extends SimpleJavaFileObject {
        final Path path; final String text,sha;
        Snapshot(Path p)throws Exception{super(p.toUri(),Kind.SOURCE);path=p;
            byte[] raw=Files.readAllBytes(p);text=new String(raw,StandardCharsets.UTF_8);
            require(Arrays.equals(raw,text.getBytes(StandardCharsets.UTF_8)),"invalid Java encoding");sha=sha(raw);
        }
        @Override public CharSequence getCharContent(boolean unused){return text;}
    }
    public static Plan inspect(Path root, Path verifiedManifest,String operatorManifestSha,Path targetForge,Path targetRegistrate)throws Exception {
        return inspect(root,verifiedManifest,operatorManifestSha,targetForge,targetRegistrate,null);
    }
    static Plan inspect(Path root, Path verifiedManifest,String operatorManifestSha,Path targetForge,
                        Path targetRegistrate,String immutableOriginalGraph)throws Exception {
        require(root.isAbsolute()&&root.toRealPath().equals(root)&&Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS),"unverified original root");
        require(Files.size(physical(verifiedManifest))<=65_536&&sha(verifiedManifest).equals(operatorManifestSha),"unverified original manifest");
        require(sha(physical(targetForge)).equals(TARGET_FORGE)&&sha(physical(targetRegistrate)).equals(TARGET_REGISTRATE),"unreviewed target native consumer pair");
        var cp=new ArrayList<Path>();
        int oldOwner=0,oldForge=0;long classBytes=0;
        for(String row:Files.readAllLines(verifiedManifest)){
            var fields=row.split("\\t",2);
            require(fields.length==2&&fields[0].matches("[a-f0-9]{64}"),"bad original classpath row");
            Path p=physical(Path.of(fields[1]));classBytes+=Files.size(p);
            require(cp.size()<100&&classBytes<450_000_000&&fields[0].equals(sha(p)),"changed or excessive classpath");
            for(var other:cp)require(!Files.isSameFile(p,other),"duplicate original artifact");
            cp.add(p);
            if(fields[0].equals(OLD_FORGE))oldForge++;
            try(var jar=new JarFile(p.toFile(),false)){
                require(jar.getManifest()==null||jar.getManifest().getMainAttributes().getValue("Class-Path")==null,
                    "implicit classpath");
                if(jar.getJarEntry(A.replace('.','/')+".class")!=null){
                    require(fields[0].equals(OLD_REGISTRATE),"unapproved Registrate binary origin");
                    oldOwner++;
                }
            }
        }
        require(oldOwner==1&&oldForge==1,"exact historic Registrate/Forge origins required");
        Map<Path,Snapshot> files=new LinkedHashMap<>();long srcBytes=0;
        try(var paths=Files.walk(root)){
            for(var p:paths.sorted().limit(12001).toList()){
                require(!Files.isSymbolicLink(p),"symbolic source path");
                if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||!p.toString().endsWith(".java"))continue;
                var size=Files.size(p);srcBytes+=size;
                require(size<=4_000_000&&srcBytes<=32_000_000&&files.size()<2500,"unbounded original sources");
                files.put(p,new Snapshot(p));
            }
        }
        require(!files.isEmpty(),"missing Java project");
        if(immutableOriginalGraph!=null){
            var graph=new LinkedHashMap<Path,String>();
            files.forEach((file,snapshot)->graph.put(file,snapshot.sha));
            require(immutableOriginalGraph.equals(OriginalRegistrySourceFingerprint.fromExactSnapshots(root,graph)),
                "Registrate source graph changed before full compiler attribution");
        }
        var d=new DiagnosticCollector<JavaFileObject>();var c=ToolProvider.getSystemJavaCompiler();
        var edits=new ArrayList<Edit>();var holds=new ArrayList<String>();
        try(var manager=c.getStandardFileManager(d,Locale.ROOT,StandardCharsets.UTF_8)){
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            var task=(JavacTask)c.getTask(null,manager,d,List.of("--release","17","-proc:none","-implicit:none"),null,files.values());
            var units=new ArrayList<CompilationUnitTree>();task.parse().forEach(units::add);task.analyze();
            boolean ok=d.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR);
            require(ok,"original named source attribution did not close");
            var t=Trees.instance(task);var model=task.getTypes();var symbols=task.getElements();
            for(var unit:units){
                var snapshot=files.get(Path.of(unit.getSourceFile().toUri()));var rel=root.relativize(snapshot.path).toString();
                new TreePathScanner<Void,Void>(){
                    @Override public Void visitMethodInvocation(MethodInvocationTree node,Void unused){
                        var here=getCurrentPath();
                        var selected=t.getElement(new TreePath(here,node.getMethodSelect()));
                        if(!(selected instanceof ExecutableElement m)||!binary(t,m.getEnclosingElement(),A)||!descriptor(model,m))
                            return super.visitMethodInvocation(node,unused);
                        var args=node.getArguments();
                        if(args.size()!=3||!(args.get(1) instanceof MemberSelectTree literal)||!literal.getIdentifier().contentEquals("class"))
                            return super.visitMethodInvocation(node,unused);
                        var location=new TreePath(here,literal);
                        var type=t.getElement(new TreePath(location,literal.getExpression()));
                        var fqn=q(type);
                        String field=targetKeyForKnownNativeClass(fqn).orElse(null);
                        if(field==null||!binary(t,type,fqn)){holds.add(rel+": unsupported registration class "+fqn);return super.visitMethodInvocation(node,unused);}
                        if (sourceMayShadowPackagePrefix(t, symbols, location, "net") ||
                                !binary(t, symbols.getTypeElement("net.minecraft.core.Registry"), "net.minecraft.core.Registry")) {
                            holds.add(rel + ": generated native registry key qualifier may be shadowed");
                            return super.visitMethodInvocation(node,unused);
                        }
                        var pos=t.getSourcePositions();long b=pos.getStartPosition(unit,literal),e=pos.getEndPosition(unit,literal);
                        require(b>=0&&e>b&&e<=snapshot.text.length(),"registration literal lost authored span");
                        String old=snapshot.text.substring((int)b,(int)e);
                        String simple=fqn.substring(fqn.lastIndexOf('.')+1);
                        require(old.equals(simple+".class")||old.equals(fqn+".class"),"preserve noncanonical source literal");
                        edits.add(new Edit(rel,snapshot.sha,b,e,old,field));
                        return super.visitMethodInvocation(node,unused);
                    }
                }.scan(unit,null);
            }
        }
        require(sha(verifiedManifest).equals(operatorManifestSha),"manifest changed during attribution");
        return new Plan(edits,holds);
    }
}
