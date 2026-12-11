package com.modporter.rules.forge1182to1192;

// Fresh original javac symbol attribution, not a caller-supplied author certificate.
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.nio.file.*;
import java.util.*;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.jar.JarFile;
import javax.lang.model.element.TypeElement;
import javax.tools.*;

public final class TypedDictionaryProof {
    private static final String OLD = "net.minecraftforge.common.BiomeDictionary";
    private static final String OLD_TYPE = OLD + ".Type";
    private static final String HOLDER_EVENT = "net.minecraftforge.event.world.BiomeLoadingEvent";
    private static final String NEW = "com.modporter.compat.forge1182.BiomeDictionary";
    private static void demand(boolean truth, String reason) {
        if (!truth) throw new IllegalArgumentException(reason);
    }
    private static String declaration(Element e) {
        return e instanceof TypeElement t ? t.getQualifiedName().toString() : "";
    }
    static record Edit(String file, long begin, long end, String replacement, String sourceSha) {}
    public static String textSha(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
    private static final class Snapshot extends SimpleJavaFileObject {
        final String body;
        Snapshot(Path source, String body) {
            super(source.toUri(), Kind.SOURCE);
            this.body=body;
        }
        @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return body; }
    }
    private static Edit nativeImportEdit(CompilationUnitTree unit, ImportTree i, Trees trees, String source, String rel) {
        var node = i.getQualifiedIdentifier();
        var original = trees.getElement(TreePath.getPath(unit,node));
        demand(original instanceof TypeElement && declaration(original).equals(OLD) &&
            trees.getPath(original) == null, "not the exact binary original native type " + rel);
        long begin = trees.getSourcePositions().getStartPosition(unit,node);
        long end = trees.getSourcePositions().getEndPosition(unit,node);
        demand(begin >= 0 && end >= begin && end <= source.length() &&
            source.substring((int)begin,(int)end).equals(OLD),
            "noncanonical old import owner spelling " + rel);
        return new Edit(rel,begin,end,NEW,textSha(source));
    }


    // Inspect declared binary member signatures, independent of a same-named authored type.
    private static boolean carriesLegacy(javax.lang.model.type.TypeMirror value,
            Set<javax.lang.model.type.TypeMirror> seen, int depth) {
        if (value == null || !seen.add(value)) return false;
        if (depth > 64) return true;
        var test = (java.util.function.Predicate<javax.lang.model.type.TypeMirror>) t -> carriesLegacy(t, seen, depth+1);
        return switch (value.getKind()) {
            case ARRAY -> test.test(((javax.lang.model.type.ArrayType)value).getComponentType());
            case DECLARED, ERROR -> {
                var d = (javax.lang.model.type.DeclaredType)value;
                yield RESOURCE_DOMAIN.contains(declaration(d.asElement())) || test.test(d.getEnclosingType())
                    || d.getTypeArguments().stream().anyMatch(test);
            }
            case EXECUTABLE -> {
                var e = (javax.lang.model.type.ExecutableType)value;
                yield test.test(e.getReturnType()) || test.test(e.getReceiverType())
                    || e.getParameterTypes().stream().anyMatch(test) || e.getThrownTypes().stream().anyMatch(test)
                    || e.getTypeVariables().stream().anyMatch(test);
            }
            case TYPEVAR -> {
                var t = (javax.lang.model.type.TypeVariable)value;
                yield test.test(t.getUpperBound()) || test.test(t.getLowerBound());
            }
            case WILDCARD -> {
                var t = (javax.lang.model.type.WildcardType)value;
                yield test.test(t.getExtendsBound()) || test.test(t.getSuperBound());
            }
            case INTERSECTION -> ((javax.lang.model.type.IntersectionType)value).getBounds().stream().anyMatch(test);
            case UNION -> ((javax.lang.model.type.UnionType)value).getAlternatives().stream().anyMatch(test);
            default -> false;
        };
    }
    private static boolean carriesLegacy(javax.lang.model.type.TypeMirror value) {
        return carriesLegacy(value, Collections.newSetFromMap(new IdentityHashMap<>()), 0);
    }
    private static boolean isBinaryForeignMember(Trees tree, Element member) {
        if (member == null) return false;
        if (!(member.getEnclosingElement() instanceof TypeElement owner) || tree.getPath(owner) != null) return false;
        return !RESOURCE_DOMAIN.contains(declaration(owner)) &&
            (member.getKind().isField() || member.getKind() == ElementKind.METHOD || member.getKind() == ElementKind.CONSTRUCTOR);
    }
    private static void demandLocalLegacyBoundary(Trees tree, Element member, String rel) {
        demand(!isBinaryForeignMember(tree, member) || !carriesLegacy(member.asType()),
            "foreign binary member exposes the original dictionary type " + rel + " " + member);
    }

    static String sha(Path f)throws Exception{
        var d=MessageDigest.getInstance("SHA-256");
        try(var input=Files.newInputStream(f)){ byte[] b=new byte[65536]; for(int n;(n=input.read(b))>=0;)d.update(b,0,n); }
        return HexFormat.of().formatHex(d.digest());
    }
    private static final String PUBLISHER_OLD_FORGE="05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c";
    // Complete official named output from the separately verified historical ForgeGradle toolchain.
    private static final String COMPLETE_403_NAMED="3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5";
    private static final String COMPLETE_403_OUTER="28e46b6c11a2da8c6879a3df5089de69d454bccaf1344765751086a69fb10df7";
    private static final String COMPLETE_403_INFO="36c7190a9346483cd81cfe33f32fd8a6f8a3984995bd885991478c060e704390";
    private static final String COMPLETE_403_TYPE="a745b5a184c7ceb8cfb55d91f4405124f77e82ac6cafcaadc76aca1b4606fd4d";
    private static String classSha(JarFile jar,String entry)throws Exception{
        var digest=MessageDigest.getInstance("SHA-256");
        try(var in=jar.getInputStream(jar.getJarEntry(entry))){
            var b=new byte[65536];
            for(int n;(n=in.read(b))>=0;)digest.update(b,0,n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    private static final Set<String> MAPPING=Set.of("getTypes","hasType","getBiomes","addTypes","hasAnyType","areSimilar");
    private static final Set<String> TYPE_API=Set.of("getType","hasType","getAll","getName","toString");
    private static final Set<String> RESOURCE_DOMAIN=Set.of(OLD,OLD_TYPE);
    private static String methodDeclaration(Element member) {
        return member instanceof ExecutableElement call ? declaration(call.getEnclosingElement()) : "";
    }
    public static void main(String[] args) throws Exception {
        for(Edit e:prove(Path.of(args[0]),Path.of(args[1])))System.out.printf("CERTIFIED_TYPED_EDIT\t%s\t%d\t%d\t%s%n",e.file,e.begin,e.end,e.replacement);
    }
    public static List<Edit> prove(Path src,Path manifest)throws Exception {
        return prove(src,manifest,null);
    }
    static List<Edit> prove(Path src,Path manifest,String immutableOriginalGraph)throws Exception {
        demand(Files.isDirectory(src,LinkOption.NOFOLLOW_LINKS),"bad original source root");
        Path root=src.toRealPath();
        demand(root.equals(src.toAbsolutePath().normalize()),"ambiguous original root");
        demand(Files.isRegularFile(manifest,LinkOption.NOFOLLOW_LINKS)&&Files.size(manifest)<=65536,"unverified original classpath manifest");
        List<Path> source;
        try (var walk = Files.walk(root)) {
            var all = walk.sorted().toList();
            demand(all.stream().noneMatch(Files::isSymbolicLink), "ambiguous authored symbolic path");
            source = all.stream().filter(p -> p.getFileName().toString().endsWith(".java"))
                .filter(Files::isRegularFile).toList();
        }
        demand(!source.isEmpty() && source.size() <= 2500, "no or unbounded authored inputs");
        var snapshots = new LinkedHashMap<Path,Snapshot>();
        long sourceBytes = 0;
        for(var file:source) {
            long size = Files.size(file);
            sourceBytes += size;
            demand(size <= 4_000_000 && sourceBytes <= 32_000_000, "unbounded original Java snapshot");
            var contents = Files.readString(file,StandardCharsets.UTF_8);
            demand(contents.getBytes(StandardCharsets.UTF_8).length==size, "source changed while being snapped");
            snapshots.put(file,new Snapshot(file,contents));
        }
        if(immutableOriginalGraph!=null) {
            var graph=new LinkedHashMap<Path,String>();
            snapshots.forEach((file,contents)->graph.put(file,textSha(contents.body)));
            demand(immutableOriginalGraph.equals(OriginalRegistrySourceFingerprint.fromExactSnapshots(root,graph)),
                "dictionary source graph changed before full compiler attribution");
        }
        List<Path> jars=new ArrayList<>();
        int oldOwnerCount=0; long total=0;
        for(String row:Files.readAllLines(manifest)) {
            String[] fields=row.split("\t",2);
            demand(fields.length==2&&fields[0].matches("[a-f0-9]{64}"),"unverified origin checksum");
            Path jar=Path.of(fields[1]);
            demand(jar.isAbsolute()&&Files.isRegularFile(jar,LinkOption.NOFOLLOW_LINKS)&&
                   jar.toRealPath().equals(jar.normalize())&&!jars.contains(jar),"bad or duplicate old dependency");
            total+=Files.size(jar);demand(total<=450_000_000,"original dependency closure too large");
            demand(sha(jar).equals(fields[0]),"changed old dependency checksum");
            try(JarFile j=new JarFile(jar.toFile(),false)){
                demand(j.size()<100000,"unsupported old dependency format");
                demand(j.getManifest() == null || j.getManifest().getMainAttributes().getValue(java.util.jar.Attributes.Name.CLASS_PATH) == null,
                    "original dependency has an unauthenticated manifest Class-Path");
                var family=OLD.replace('.','/');
                var files=j.stream().map(java.util.jar.JarEntry::getName)
                    .filter(x->x.endsWith(family+".class")||(x.contains(family+"$")&&x.endsWith(".class"))).toList();
                if(!files.isEmpty()) {
                    var outer=OLD.replace('.','/')+".class";
                    var inner=OLD.replace('.','/')+"$Type.class";
                    var info=family+"$BiomeInfo.class";
                    demand(files.size()==3&&Set.copyOf(files).equals(Set.of(outer,inner,info)),"old Forge dictionary owner shadow");
                    if(fields[0].equals(COMPLETE_403_NAMED)){
                        demand(jars.isEmpty()&&j.getJarEntry("net/minecraft/resources/ResourceKey.class")!=null&&
                            j.getJarEntry("net/minecraft/world/level/biome/Biome.class")!=null&&
                            j.getJarEntry(HOLDER_EVENT.replace('.','/')+".class")!=null&&
                            COMPLETE_403_OUTER.equals(classSha(j,outer))&&COMPLETE_403_TYPE.equals(classSha(j,inner))&&
                            COMPLETE_403_INFO.equals(classSha(j,info)),
                            "incomplete or misordered complete named old Forge dictionary role");
                    } else demand(fields[0].equals(PUBLISHER_OLD_FORGE),"old Forge dictionary owner shadow");
                    oldOwnerCount++;
                }
            }
            jars.add(jar);
        }
        demand(jars.size()<=100&&oldOwnerCount==1,"one exact authenticated original Forge owner required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        JavaCompiler tool = ToolProvider.getSystemJavaCompiler();
        demand(tool != null, "JDK compiler is required");
        // Never execute Gradle or annotation processors. No generated/sourcepath dependencies.
        try (var manager = tool.getStandardFileManager(diagnostics, Locale.ROOT, java.nio.charset.StandardCharsets.UTF_8)) {
            manager.setLocationFromPaths(StandardLocation.CLASS_PATH, jars);
            manager.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var compile = (JavacTask)tool.getTask(null, manager, diagnostics,
                List.of("--release","17","-proc:none","-implicit:none"),
                null, snapshots.values());
            var parsed = new ArrayList<CompilationUnitTree>();
            compile.parse().forEach(parsed::add);
            var inferredLambdaParameters = Collections.newSetFromMap(new IdentityHashMap<VariableTree,Boolean>());
            for (var unit : parsed) {
                new TreeScanner<Void,Void>() {
                    @Override public Void visitLambdaExpression(LambdaExpressionTree lambda,Void v) {
                        for (var parameter : lambda.getParameters()) {
                            if (parameter.getType() == null) inferredLambdaParameters.add(parameter);
                        }
                        return super.visitLambdaExpression(lambda,v);
                    }
                }.scan(unit,null);
            }
            compile.analyze();
            var failures = diagnostics.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR).toList();
            if (!failures.isEmpty()) {
                for (var d : failures.stream().limit(10).toList()) System.err.println("UNPROVEN_ORIGINAL_BINDING " + d);
                throw new IllegalArgumentException("unresolved input or incomplete original classpath (" + failures.size() + " errors)");
            }
            Trees semantics = Trees.instance(compile);
                var edits = new ArrayList<Edit>();
            var holds = new TreeSet<String>();
            for (var unit : parsed) {
                Path path = Path.of(unit.getSourceFile().toUri()).toRealPath();
                demand(path.startsWith(root), "non-source-root compiler unit");
                String rel = root.relativize(path).toString();
                demand(!rel.contains("\t") && !rel.contains("\n"), "unprintable authored path");
                boolean hasDirect = false;
                for (ImportTree i : unit.getImports()) {
                    String imported = i.getQualifiedIdentifier().toString();
                    if (imported.equals(HOLDER_EVENT)) holds.add(rel);
                    if (imported.startsWith(OLD + ".") || imported.equals("net.minecraftforge.common.*"))
                        demand(false,"unproven old wildcard/member import " + rel);
                    if (!imported.equals(OLD)) continue;
                    demand(!hasDirect && !i.isStatic(),"ambiguous original import " + rel);
                    hasDirect = true;
                    edits.add(nativeImportEdit(unit,i,semantics,snapshots.get(path).body,rel));
                }
                final boolean direct = hasDirect;
                new TreePathScanner<Void,Void>() {
                    @Override public Void visitImport(ImportTree tree, Void unused) { return null; }
                    @Override public Void visitClass(ClassTree kind, Void unused) {
                        demand(!Set.of(OLD, NEW).contains(declaration(semantics.getElement(getCurrentPath()))),
                            "same-name authored dictionary owner " + rel);
                        return super.visitClass(kind,unused);
                    }
                    private void check(Element e, String spelling) {
                        demandLocalLegacyBoundary(semantics,e,rel);
                        String type = declaration(e);
                        if (type.equals(HOLDER_EVENT)) holds.add(rel);
                        if (spelling.equals("BiomeDictionary")) {
                            demand(direct && type.equals(OLD), "shadowed or unsupported BiomeDictionary binding " + rel);
                        }
                        if (e != null && e.getSimpleName().contentEquals("fromVanilla") &&
                            declaration(e.getEnclosingElement()).equals(OLD_TYPE)) {
                            demand(false,"unproved historical category producer " + rel);
                        }
                    }
                    void checkMethod(Element e){
                        demandLocalLegacyBoundary(semantics,e,rel);
                        String owner=methodDeclaration(e);
                        String name=e==null?"":e.getSimpleName().toString();
                        if(owner.equals(OLD)) demand(MAPPING.contains(name),"unsupported direct dictionary method "+rel+" "+name);
                        if(owner.equals(OLD_TYPE)) demand(TYPE_API.contains(name),"unsupported dictionary Type method "+rel+" "+name);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree call,Void v){
                        var selectedPath = new TreePath(getCurrentPath(),call.getMethodSelect());
                        var callee = semantics.getElement(selectedPath);
                        checkMethod(callee);
                        if(callee != null && callee.getSimpleName().contentEquals("getClass") &&
                            call.getMethodSelect() instanceof MemberSelectTree m) {
                            var receiver = new TreePath(selectedPath,m.getExpression());
                            demand(!carriesLegacy(semantics.getTypeMirror(receiver)),
                                "old dictionary class identity explicitly observed " + rel);
                        }
                        return super.visitMethodInvocation(call,v);
                    }
                    @Override public Void visitNewClass(NewClassTree call,Void v){
                        demandLocalLegacyBoundary(semantics,semantics.getElement(getCurrentPath()),rel);
                        return super.visitNewClass(call,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree r,Void v){
                        checkMethod(semantics.getElement(getCurrentPath()));
                        return super.visitMemberReference(r,v);
                    }
                    @Override public Void visitIdentifier(IdentifierTree id, Void v) {
                        check(semantics.getElement(getCurrentPath()),id.getName().toString());
                        return super.visitIdentifier(id,v);
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree member, Void v) {
                        Element target = semantics.getElement(getCurrentPath());
                        if (member.getIdentifier().contentEquals("class")) {
                            Element subject = semantics.getElement(new TreePath(getCurrentPath(),member.getExpression()));
                            demand(!Set.of(OLD,OLD_TYPE).contains(declaration(subject)),
                                   "old class identity is observed outside known static API " + rel);
                        }
                        if (declaration(target).equals(OLD)) {
                            // javac reifies the inferred type on an implicit lambda parameter after analyze().
                            // It is not an authored fully-qualified reference and has no replaceable source span.
                            var qp=getCurrentPath();
                            if(semantics.getSourcePositions().getEndPosition(unit,member)<0) {
                                for(var t=qp; t.getParentPath()!=null; t=t.getParentPath()) {
                                    var upper=t.getParentPath();
                                    var parent=upper.getLeaf();
                                    if(parent instanceof VariableTree variable &&
                                       variable.getType()==t.getLeaf() &&
                                       inferredLambdaParameters.contains(variable) &&
                                       upper.getParentPath()!=null &&
                                       upper.getParentPath().getLeaf() instanceof LambdaExpressionTree lambda &&
                                       lambda.getParameters().stream().anyMatch(x->x==variable)) return null;
                                    if(!(parent instanceof MemberSelectTree))break;
                                }
                            }
                            demand(false,"unproved fully qualified usage " + rel);
                        }
                        check(target,member.getIdentifier().toString());
                        return super.visitMemberSelect(member,v);
                    }
                }.scan(unit,null);
            }
            // The production pass still emits historical HOLD separately; no event text is edited.
            return List.copyOf(edits);
        }
    }
}

