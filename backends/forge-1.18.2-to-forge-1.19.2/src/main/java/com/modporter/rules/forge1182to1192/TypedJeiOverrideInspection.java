package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.*;
import javax.tools.*;

/** Experimental read-only proof. Never commits edits or trusts a supplied compiler report. */
final class TypedJeiOverrideInspection {
    private static final String OLD = "d3242c25c4536ed545e03492b5c924cc552f64bbecf33c8d3fe6e793cee83acf";
    private static final String TARGET = "4ca677c4d7b8234da2071b3e93424a2e1eedd06906c20f55ff22a078cfd6e3b2";
    private static final String ROLE = "mezz/jei/api/recipe/category/IRecipeCategory.class";
    record Operand(Path path, String sha256) {}
    record Edit(Path file, int start, int end, String sourceSha256) {}
    record Inspection(List<Edit> edits, int beforeErrors, int afterErrors) {
        Inspection { edits = List.copyOf(edits); }
    }
    private Inspection memo;
    private Inputs memoKey;
    private record Inputs(Map<String,String> oldSources, Map<String,String> targetSources,
                          List<Operand> oldPath, List<Operand> targetPath, String javaVersion) {}

    synchronized Inspection inspect(Map<String,String> oldSources, Map<String,String> targetSources,
                                    List<Operand> oldClasspath, List<Operand> targetClasspath) throws Exception {
        Inputs key = new Inputs(freeze(oldSources), freeze(targetSources), verify(oldClasspath,OLD),
            verify(targetClasspath,TARGET), System.getProperty("java.runtime.version"));
        if (key.equals(memoKey)) return memo;
        memo = null;
        memoKey = null;
        var old = bind(key.oldSources, join(key.oldPath));
        var result = reconcile(key.targetSources, join(key.targetPath), old);
        verify(key.oldPath, OLD);
        verify(key.targetPath, TARGET);
        memoKey=key;
        return memo=result;
    }

    // Caller is responsible for issuing a complete compiler source inventory. A map alone is not an authority.
    static Map<String,String> freeze(Map<String,String> source) {
        var result=new TreeMap<String,String>();
        source.forEach((p,s)-> {
            Path path=Path.of(p);
            if (p.isEmpty() || !p.matches("[A-Za-z0-9_.$/-]+[.]java") || path.isAbsolute() ||
                !p.equals(path.normalize().toString()) || p.startsWith("../")) throw new IllegalArgumentException("noncanonical graph path");
            if (p.endsWith("/IRecipeCategory.java") || p.equals("IRecipeCategory.java")) throw new IllegalArgumentException("source peer in API role");
            result.put(p,Objects.requireNonNull(s));
        });
        if(result.isEmpty()) throw new IllegalArgumentException("missing source graph");
        return Collections.unmodifiableMap(result);
    }

    private List<Operand> verify(List<Operand> source,String expected) throws Exception {
        var unique=new HashSet<Path>();
        var result=new ArrayList<Operand>();
        int roles=0;
        for(var row:source){
            Path path=row.path.toAbsolutePath().normalize(), real=path.toRealPath();
            if (!path.equals(real) || !Files.isRegularFile(real) || !unique.add(real) || path.toString().contains(java.io.File.pathSeparator))
                throw new IllegalArgumentException("ambiguous compiler operand");
            var d=MessageDigest.getInstance("SHA-256");
            try (var in=new java.security.DigestInputStream(Files.newInputStream(real),d)) { in.transferTo(java.io.OutputStream.nullOutputStream()); }
            var actual=HexFormat.of().formatHex(d.digest());
            if(!actual.equals(row.sha256)) throw new IllegalArgumentException("compiler operand digest changed");
            try(var jar=new JarFile(real.toFile(),false)){
                var attrs=jar.getManifest()==null?null:jar.getManifest().getMainAttributes();
                if(attrs!=null && attrs.getValue("Class-Path")!=null) throw new IllegalArgumentException("implicit compiler operand");
                long n=jar.stream().filter(e->e.getName().equals(ROLE)||e.getName().endsWith("/"+ROLE)).count();
                if(n!=0){
                    if(n!=1 || !actual.equals(expected) || jar.getEntry(ROLE)==null) throw new IllegalArgumentException("foreign JEI API role");
                    roles++;
                }
            }
            result.add(new Operand(real,actual));
        }
        if(roles!=1) throw new IllegalArgumentException("missing JEI API role");
        return List.copyOf(result);
    }
    private static String join(List<Operand> operands){
        return String.join(java.io.File.pathSeparator,operands.stream().map(x->x.path.toString()).toList());
    }
    private record OldProof(Key key,int start,int end,String sourceSha) {}
    private static Map<Key,OldProof> bind(Map<String,String> files,String cp) throws Exception {
        var compiler=ToolProvider.getSystemJavaCompiler();
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var rows=new HashMap<Key,OldProof>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)) {
            var objects=new ArrayList<Source>();
            files.forEach((p,t)->objects.add(new Source(p,t)));
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,
                List.of("-proc:none","--release","17","-sourcepath","","-classpath",cp),null,objects);
            var units=new ArrayList<CompilationUnitTree>();
            task.parse().forEach(units::add);
            task.analyze();
            require(diagnostics.getDiagnostics().stream().noneMatch(d->d.getKind()==Diagnostic.Kind.ERROR),"old source attribution failed");
            var trees=Trees.instance(task);
            Elements elements=task.getElements();
            Types types=task.getTypes();
            for(var unit:units){
                String path=unit.getSourceFile().toUri().getPath().substring(1), source=files.get(path);
                var pos=trees.getSourcePositions();
                new TreePathScanner<Void,Void>() {
                    @Override public Void visitMethod(MethodTree node,Void none){
                        var symbol=trees.getElement(getCurrentPath());
                        if(!(symbol instanceof ExecutableElement method)||!method.getParameters().isEmpty()||
                           !(method.getEnclosingElement() instanceof TypeElement owner)) return super.visitMethod(node,none);
                        String name=method.getSimpleName().toString();
                        if(!name.equals("getUid")&&!name.equals("getRecipeClass")) return super.visitMethod(node,none);
                        var mods=new TreePath(getCurrentPath(),node.getModifiers());
                        for(var ann:node.getModifiers().getAnnotations()){
                            var a=new TreePath(mods,ann);
                            var tag=trees.getElement(new TreePath(a,ann.getAnnotationType()));
                            if (!(tag instanceof TypeElement mark)||!mark.getQualifiedName().contentEquals("java.lang.Override")) continue;
                            var obligations=new TreeSet<String>();
                            Deque<TypeMirror> rest=new ArrayDeque<>(types.directSupertypes(owner.asType()));
                            var seen=new HashSet<TypeElement>();
                            while(!rest.isEmpty()){
                                var t=rest.removeFirst();
                                require(t.getKind()!=TypeKind.ERROR,"unknown original parent");
                                if(!(types.asElement(t) instanceof TypeElement parent)||!seen.add(parent)) continue;
                                for(var member:parent.getEnclosedElements()){
                                    if(member instanceof ExecutableElement peer && elements.overrides(method,peer,owner))
                                        obligations.add(parent.getQualifiedName()+"#"+peer.getSimpleName()+"()"+types.erasure(peer.getReturnType()));
                                }
                                rest.addAll(types.directSupertypes(t));
                            }
                            TypeElement api=elements.getTypeElement("mezz.jei.api.recipe.category.IRecipeCategory");
                            require(api!=null&&trees.getPath(api)==null,"JEI authority resolved to project source");
                            String ret=name.equals("getUid")?"net.minecraft.resources.ResourceLocation":"java.lang.Class";
                            if(!obligations.equals(Set.of("mezz.jei.api.recipe.category.IRecipeCategory#"+name+"()"+ret))) continue;
                            long x=pos.getStartPosition(unit,ann),y=pos.getEndPosition(unit,ann);
                            if(x<0||y<x||y>source.length()||!source.substring((int)x,(int)y).equals("@Override")) continue;
                            var key=new Key(path,owner.getQualifiedName().toString(),name);
                            require(rows.put(key,new OldProof(key,(int)x,(int)y,hash(source)))==null,"duplicate old binding");
                        }
                        return super.visitMethod(node,none);
                    }
                }.scan(unit,null);
            }
        }
        return Map.copyOf(rows);
    }

    private static Inspection reconcile(Map<String,String> files,String cp,Map<Key,OldProof> old) throws Exception {
        for(var p:old.values()) require(files.containsKey(p.key.path)&&hash(files.get(p.key.path)).equals(p.sourceSha),
            "selected old source no longer byte-identical");
        if(old.isEmpty()) return new Inspection(List.of(),0,0);
        var before=compile(files,cp,old.keySet());
        require(before.spans.keySet().equals(old.keySet()),"target annotation binding changed");
        var expected=new ArrayList<>(before.errors);
        var counterfactual=new TreeMap<>(files);
        var edits=new ArrayList<Edit>();
        for(var p:before.spans.values().stream().sorted(Comparator.comparing((Span s)->s.key.path).thenComparingInt(s->s.start)).toList()){
            var prior=old.get(p.key);
            require(prior.start==p.start&&prior.end==p.end,"target annotation span drift");
            var match=expected.stream().filter(x->x.path.equals(p.key.path)&&x.code.equals(invalid)&&
                x.position>=p.start&&x.position<p.end).toList();
            require(match.size()==1,"not exactly one target invalid Override diagnostic");
            expected.remove(match.get(0));
            counterfactual.put(p.key.path,mask(counterfactual.get(p.key.path),p.start,p.end));
            edits.add(new Edit(Path.of(p.key.path),p.start,p.end,p.sha));
        }
        var after=compile(counterfactual,cp,old.keySet());
        require(after.spans.isEmpty()&&expected.equals(after.errors),"target diagnostic complement changed");
        return new Inspection(edits,before.errors.size(),after.errors.size());
    }
    static String mask(String source,int start,int end) {
        require(start>=0&&end>=start&&end<=source.length()&&source.substring(start,end).equals("@Override"),"stale annotation");
        return source.substring(0,start)+" ".repeat(end-start)+source.substring(end);
    }

    record Key(String path, String owner, String method) {}
    record Span(Key key,int start,int end,String sha) {}
    record Diag(String path,String code,long start,long end,long position,String message) {}
    record Result(Map<Key,Span> spans, List<Diag> errors) {}
    static final String invalid = "compiler.err.method.does.not.override.superclass";
    static class Source extends SimpleJavaFileObject {
        final String path,text;
        Source(String p,String t) {
            super(URI.create("project:///" + p), Kind.SOURCE); path=p; text=t;
        }
        @Override public CharSequence getCharContent(boolean ignore) { return text; }
    }
    static void require(boolean value,String why) { if (!value) throw new IllegalArgumentException(why); }
    static String hash(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }
    static Result compile(Map<String,String> files,String cp, Set<Key> requested) throws Exception {
        var c=ToolProvider.getSystemJavaCompiler();
        var d=new DiagnosticCollector<JavaFileObject>();
        var spans=new HashMap<Key,Span>();
        try(var m=c.getStandardFileManager(d,Locale.ROOT,StandardCharsets.UTF_8)) {
            var objects=new ArrayList<Source>();
            files.forEach((p,t)->objects.add(new Source(p,t)));
            var task=(JavacTask)c.getTask(null,m,d,List.of("-proc:none","--release","17","-sourcepath","","-Xmaxerrs","2000","-classpath",cp),null,objects);
            var units=new ArrayList<CompilationUnitTree>();
            task.parse().forEach(units::add);
            task.analyze();
            var trees=Trees.instance(task);
            var pos=trees.getSourcePositions();
            for(var u:units) {
                String p=u.getSourceFile().toUri().getPath().substring(1), source=files.get(p);
                new TreePathScanner<Void,Void>() {
                    @Override public Void visitMethod(MethodTree n,Void none) {
                        var symbol=trees.getElement(getCurrentPath());
                        if (!(symbol instanceof ExecutableElement method) || !method.getParameters().isEmpty()
                            || !(method.getEnclosingElement() instanceof TypeElement owner)) return super.visitMethod(n,none);
                        Key key=new Key(p,owner.getQualifiedName().toString(),method.getSimpleName().toString());
                        if (!requested.contains(key)) return super.visitMethod(n,none);
                        var mods=new TreePath(getCurrentPath(),n.getModifiers());
                        for(var a:n.getModifiers().getAnnotations()) {
                            var sym=trees.getElement(new TreePath(new TreePath(mods,a),a.getAnnotationType()));
                            if (!(sym instanceof TypeElement tag) || !tag.getQualifiedName().contentEquals("java.lang.Override")) continue;
                            long begin=pos.getStartPosition(u,a),end=pos.getEndPosition(u,a);
                            require(begin>=0 && end>=begin && end<=source.length() &&
                                source.substring((int)begin,(int)end).equals("@Override"),"unexpected annotation spelling");
                            require(spans.put(key,new Span(key,(int)begin,(int)end,hash(source)))==null,"ambiguous method");
                        }
                        return super.visitMethod(n,none);
                    }
                }.scan(u,null);
            }
        }
        var errors=new ArrayList<Diag>();
        for (var e:d.getDiagnostics()) if(e.getKind()==Diagnostic.Kind.ERROR){
            String p=e.getSource()==null?"":e.getSource().toUri().getPath().substring(1);
            errors.add(new Diag(p,e.getCode(),e.getStartPosition(),e.getEndPosition(),e.getPosition(),e.getMessage(Locale.ROOT)));
        }
        return new Result(spans,errors);
    }

}
